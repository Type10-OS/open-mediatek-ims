// SPDX-License-Identifier: MIT

package org.type10.mediatekims.radio;

import static org.type10.mediatekims.radio.CallInfo.toInt;

import android.content.Context;
import android.hardware.radio.RadioIndicationType;
import android.hardware.radio.RadioResponseInfo;
import android.hardware.radio.RadioResponseType;
import android.hardware.radio.voice.Dial;
import android.hardware.radio.voice.IRadioVoice;
import android.hardware.radio.voice.UusInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.IServiceCallback;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsConferenceState;
import android.telephony.ims.ImsStreamMediaProfile;
import android.util.SparseArray;

import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExIms;
import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExImsIndication;
import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExImsResponse;
import vendor.mediatek.hardware.mtkradioex.ims.ImsConfParticipant;
import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoice;
import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoiceIndication;
import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoiceResponse;
import vendor.mediatek.hardware.mtkradioex.voice.IncomingCallNotification;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.IntConsumer;

/**
 * The vendor's radio service for one SIM slot. Only this package knows its interfaces: requests and
 * events have Android's types or types of this service.
 *
 * All state belongs to the handler's thread, on which every method is called but
 * {@link #isConnected}.
 */
public final class Radio {
    /** Instead of the error of an answer: there is none in time, or no radio service. */
    public static final int NO_ANSWER = -1;

    /** Events of the modem, on the handler's thread. There are none while not connected. */
    public interface Listener {
        void onConnected();

        /**
         * The connection has ended, by itself or with {@link #reconnect}. {@link #onConnected}
         * follows once the radio service is there.
         */
        void onLost();

        /**
         * The modem wants a network up or down. {@link #confirmNetwork} answers.
         *
         * @param name an access point type, such as "ims"
         */
        void onNetworkWanted(int id, boolean up, String name);

        /** Networks asked for so far are void. Also sent when an app connects. */
        void onNetworksReset();

        void onRegistration(boolean registered);

        /**
         * The modem keeps this call waiting until {@link #answerNotice}.
         *
         * @param overIms false for a call of 2G or 3G, which belongs to Android's ordinary path
         */
        void onIncomingNotice(int id, int sequence, boolean overIms);

        void onCallInfo(CallInfo call);

        /** The network has answered the INVITE of a call with this SIP code. */
        void onSipAnswer(int id, int code);

        /** Whether this call has joined the conference that {@link #merge} has asked for. */
        void onMergeResult(int id, boolean joined);

        /**
         * Everyone else who is in the conference now. Each row has a pair of user and endpoint of
         * its own; the user is the number, and empty if it is hidden.
         */
        void onParticipants(ImsConferenceState participants);

        /** The other side has made this call part of a conference. */
        void onOtherConference(int id);

        /**
         * The network that carries the calls.
         *
         * @param ims false on 2G and 3G
         * @param type NETWORK_TYPE of TelephonyManager, or NETWORK_TYPE_UNKNOWN
         */
        void onCallNetwork(boolean ims, int type);

        /**
         * The codec of the call that is not held.
         *
         * @param quality AUDIO_QUALITY of ImsStreamMediaProfile; NONE if the codec is not known
         */
        void onCodec(int quality);

        /** The time after an emergency call, in which its other side can call back. */
        void onCallbackMode(boolean on);
    }

    /** Marks requests as coming from the IMS app. */
    private static final int CLIENT = 1;

    private static final int NETWORK_DOWN = 0, NETWORK_UP = 1;
    private static final int REGISTERED = 1;
    private static final int FEATURE_VOICE = 0, TECHNOLOGY_LTE = 13;
    private static final int ALLOW_CALL = 0, REFUSE_CALL = 1;
    private static final int CONTROL_HOLD = 0, CONTROL_RESUME = 1;
    private static final int MEMBER_REMOVE = 0, NO_CALL = 0;

    // Values of econfResultIndication.
    private static final int MEMBER_JOINED = 0, MEMBER_SUCCESS = 0;

    // Values of sipCallProgressIndicator.
    private static final int SIP_RECEIVED = 1, SIP_ANSWER = 1, SIP_INVITE = 1;

    /** Domain of callRatIndication: 2G or 3G. */
    private static final int DOMAIN_ORDINARY = 0;

    // Undeclared IMS events. A text message comes with one of cdmaNewSmsEx to newSmsEx.
    // videoCapabilityIndicator follows each step of a call.
    private static final int FIRST_TEXT_EVENT = 3, LAST_TEXT_EVENT = 5, VIDEO_EVENT = 24;
    /** More than any interface has. The highest numbers ask a binder for its version. */
    private static final int LAST_EVENT = 254;

    /** Limit of a wake lock, for a thread that hangs. An event is handled within milliseconds. */
    private static final long AWAKE_MS = 5000;

    /** For the answer to a request. Some take seconds. */
    private static final long ANSWER_MS = 5000;

    /** From the loss of a connection to one more attempt. */
    private static final long RETRY_MS = 1000;

    private static final IntConsumer NOTHING = error -> { };

    private final Handler mHandler;
    private final SlotLog mLog;
    /**
     * Held once for each event until it is handled, once while an incoming call waits for the
     * radio service to take the approval or refusal, and from a loss to the next attempt.
     */
    private final PowerManager.WakeLock mAwake;
    private final List<String> mNames;
    private final Arrival mArrival = new Arrival(this);
    private final IBinder.DeathRecipient mDeath = this::onDied;
    /** What to do with the answers to come, by serial number. Each is also its timer's token. */
    private final SparseArray<IntConsumer> mAnswers = new SparseArray<>();

    // Null while not connected.
    private volatile IMtkRadioExIms mIms;
    private IMtkRadioExVoice mMtkVoice;
    private IRadioVoice mVoice;

    private List<IBinder> mServices = List.of();
    /** Null before the start and after the end. */
    private Listener mListener;
    private int mSerial;

    public Radio(Context context, Handler handler, int slot, SlotLog log) {
        mHandler = handler;
        mLog = log;
        int number = slot + 1;
        // The radio service has a second instance of the standard interface, for the IMS app.
        mNames = List.of(IMtkRadioExIms.DESCRIPTOR + "/slot" + number,
                IMtkRadioExVoice.DESCRIPTOR + "/slot" + number,
                IRadioVoice.DESCRIPTOR + "/imsSlot" + number);
        mAwake = context.getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MediatekIms:event");
    }

    /**
     * Connects to the radio service as soon as it is there, and again after each loss. This takes
     * it over from any other client.
     */
    public void start(Listener listener) {
        mListener = listener;
        if (!ServiceManager.isDeclared(mNames.get(0))) mLog.info("NO RADIO SERVICE FOR IMS");
        try {
            // Reports also what is there already.
            for (String name : mNames) ServiceManager.registerForNotifications(name, mArrival);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    private void connect() {
        if (mListener == null || isConnected()) return;
        List<IBinder> services = new ArrayList<>();
        for (String name : mNames) {
            IBinder service = ServiceManager.checkService(name);
            if (service == null) return;
            services.add(service);
        }
        mServices = services;
        mIms = IMtkRadioExIms.Stub.asInterface(services.get(0));
        mMtkVoice = IMtkRadioExVoice.Stub.asInterface(services.get(1));
        mVoice = IRadioVoice.Stub.asInterface(services.get(2));
        try {
            for (IBinder service : mServices) service.linkToDeath(mDeath, 0);
            setCallbacks();
            send("setImsBearerNotification", this::askForNetworks);
            send("setImsRegistrationReport",
                    serial -> mIms.setImsRegistrationReport(serial, CLIENT));
        } catch (RemoteException e) {
            onDied();
            return;
        }
        mListener.onConnected();
    }

    private void setCallbacks() throws RemoteException {
        mIms.setResponseFunctionsMtk(new ImsAnswers(), new ImsEvents());
        mMtkVoice.setResponseFunctionsMtkIms(new MtkVoiceAnswers(), new MtkVoiceEvents());
        VoiceCallbacks.Listener listener = new VoiceListener();
        mVoice.setResponseFunctions(VoiceCallbacks.answers(listener),
                VoiceCallbacks.events(listener));
    }

    /** Leaves the modem as it is, and the radio service to others. */
    public void stop() {
        mArrival.mRadio = null;
        mListener = null;
        disconnect();
    }

    private void disconnect() {
        for (IBinder service : mServices) unlink(service);
        mServices = List.of();
        mIms = null;
        mMtkVoice = null;
        mVoice = null;
        mAnswers.clear();
    }

    private void unlink(IBinder service) {
        try {
            service.unlinkToDeath(mDeath, 0);
        } catch (NoSuchElementException e) {
            // It died before it was linked.
        }
    }

    /** Every part of the service reports its death. */
    private void onDied() {
        mHandler.post(this::reconnect);
    }

    /** Ends the connection and starts another one a moment later. */
    public void reconnect() {
        if (!isConnected()) return;
        // For a radio service that goes on, or that was back before the news of its end. The time
        // of the handler stands still while the phone sleeps, and there are no calls until then.
        mAwake.acquire(AWAKE_MS);
        mHandler.postDelayed(() -> {
            try {
                connect();
            } finally {
                mAwake.release();
            }
        }, RETRY_MS);
        disconnect();
        mListener.onLost();
    }

    /** On any thread. */
    public boolean isConnected() {
        return mIms != null;
    }

    /** For dumpsys. */
    public void dump(PrintWriter out) {
        for (String name : mNames) {
            out.println("  " + name + ": " + (ServiceManager.checkService(name) != null
                    ? "running" : ServiceManager.isDeclared(name) ? "not running"
                    : "not declared"));
        }
        out.println("  connected: " + isConnected() + ", open requests: " + mAnswers.size());
    }

    // Requests. A callback gets the error of the answer: 0 for none, or NO_ANSWER. It
    // gets nothing if the connection ends meanwhile.

    /** Whether the modem is to register for calls over LTE. */
    public void switchVoice(boolean on, IntConsumer then) {
        request("setImsCfgFeatureValue " + on, serial -> mIms.setImsCfgFeatureValue(serial,
                FEATURE_VOICE, TECHNOLOGY_LTE, on ? 1 : 0, 1, CLIENT), then);
    }

    /** The modem answers with the networks it waits for, also those it asked for earlier. */
    public void askForNetworks() {
        request("setImsBearerNotification", this::askForNetworks);
    }

    private void askForNetworks(int serial) throws RemoteException {
        mIms.setImsBearerNotification(serial, 1, CLIENT);
    }

    public void confirmNetwork(int id, boolean up) {
        request("imsBearerStateConfirm", serial -> mIms.imsBearerStateConfirm(serial, id,
                up ? NETWORK_UP : NETWORK_DOWN, 0, CLIENT));
    }

    /** Lets a call ring or refuses it. */
    public void answerNotice(int id, int sequence, boolean allow) {
        // The radio service holds no wake lock for a request that is on its way to it.
        mAwake.acquire(AWAKE_MS);
        request("setCallIndication", serial -> mMtkVoice.setCallIndication(serial,
                allow ? ALLOW_CALL : REFUSE_CALL, id, sequence, 0, CLIENT),
                error -> mAwake.release());
    }

    /** @param callerId whether to show the own number: ImsCallProfile.OIR, the same as Dial.CLIR */
    public void dial(String number, int callerId, IntConsumer then) {
        Dial dial = describe(number, callerId);
        request("dial", serial -> mVoice.dial(serial, dial), then);
    }

    /**
     * Dials with what Android knows about the emergency number. Categories and routing have the
     * same values in both interfaces.
     *
     * @param callerId as for {@link #dial}
     */
    public void emergencyDial(String number, int callerId, ImsCallProfile profile,
            IntConsumer then) {
        Dial dial = describe(number, callerId);
        mLog.info("emergency dial, routing " + profile.getEmergencyCallRouting());
        request("emergency dial", serial -> mVoice.emergencyDial(serial, dial,
                profile.getEmergencyServiceCategories(),
                profile.getEmergencyUrns().toArray(new String[0]),
                profile.getEmergencyCallRouting(), profile.hasKnownUserIntentEmergency(), false),
                then);
    }

    private static Dial describe(String number, int callerId) {
        Dial dial = new Dial();
        dial.address = number;
        dial.clir = callerId;
        dial.uusInfo = new UusInfo[0];
        return dial;
    }

    public void leaveCallbackMode(IntConsumer then) {
        request("leave callback mode", serial -> mVoice.exitEmergencyCallbackMode(serial), then);
    }

    /** Answers the call that rings or waits. */
    public void answer() {
        request("answer", serial -> mVoice.acceptCall(serial));
    }

    public void hangUp(int id, IntConsumer then) {
        request("hang-up", serial -> mVoice.hangup(serial, id), then);
    }

    /** The radio service refuses this while another hold or resume is open. */
    public void hold(int id, IntConsumer then) {
        request("hold", serial -> mIms.controlCall(serial, CONTROL_HOLD, id, CLIENT), then);
    }

    /** As {@link #hold}. */
    public void resume(int id, IntConsumer then) {
        request("resume", serial -> mIms.controlCall(serial, CONTROL_RESUME, id, CLIENT), then);
    }

    /**
     * Merges the two calls, or adds the call that is not in the conference yet.
     *
     * @param time for the answer, which comes only when most of it is done
     */
    public void merge(long time, IntConsumer then) {
        request("merge", serial -> mVoice.conference(serial), time, then);
    }

    /** @param user as in {@link Listener#onParticipants}, for one participant only */
    public void removeParticipant(int conference, String user, IntConsumer then) {
        request("removal", serial -> mIms.controlImsConferenceCallMember(serial, MEMBER_REMOVE,
                conference, user, NO_CALL, CLIENT), then);
    }

    public void startKey(char key) {
        request("key", serial -> mVoice.startDtmf(serial, String.valueOf(key)));
    }

    public void stopKey() {
        request("key end", serial -> mVoice.stopDtmf(serial));
    }

    /** Sends a key of a fixed length. */
    public void sendKey(char key, IntConsumer then) {
        request("digit", serial -> mVoice.sendDtmf(serial, String.valueOf(key)), then);
    }

    private interface Request {
        void send(int serial) throws RemoteException;
    }

    private void request(String name, Request request) {
        request(name, request, NOTHING);
    }

    private void request(String name, Request request, IntConsumer then) {
        request(name, request, ANSWER_MS, then);
    }

    private void request(String name, Request request, long time, IntConsumer then) {
        if (!isConnected()) {
            mLog.info(name + " without a radio service");
            then.accept(NO_ANSWER);
            return;
        }
        try {
            send(name, request, time, then);
        } catch (RemoteException e) {
            // An emergency call has no time to wait for an answer that does not come.
            finish(mSerial, NO_ANSWER);
        }
    }

    private void send(String name, Request request) throws RemoteException {
        send(name, request, ANSWER_MS, NOTHING);
    }

    private void send(String name, Request request, long time, IntConsumer then)
            throws RemoteException {
        int serial = ++mSerial;
        IntConsumer answer = error -> {
            mLog.info(name + " error " + error);
            then.accept(error);
        };
        mAnswers.put(serial, answer);
        mHandler.postDelayed(() -> finish(serial, NO_ANSWER), answer, time);
        request.send(serial);
    }

    /** A later answer finds nothing to do. */
    private void finish(int serial, int error) {
        IntConsumer answer = mAnswers.removeReturnOld(serial);
        if (answer == null) return;
        mHandler.removeCallbacksAndMessages(answer);
        answer.accept(error);
    }

    // From here on binder threads. The radio service holds a wake lock until events and answers of
    // the kind that asks for it are acknowledged, also after a disconnect. From then on this
    // service holds one of its own, until the handler's thread has handled the event.

    private interface Acknowledgement {
        void send() throws RemoteException;
    }

    private void onAnswer(RadioResponseInfo info, Acknowledgement acknowledgement)
            throws RemoteException {
        if (info.type == RadioResponseType.SOLICITED_ACK_EXP) acknowledgement.send();
        mHandler.post(() -> finish(info.serial, info.error));
    }

    private void onEvent(int kind, Acknowledgement acknowledgement, Runnable event)
            throws RemoteException {
        mAwake.acquire(AWAKE_MS);
        acknowledge(kind, acknowledgement);
        mHandler.post(() -> {
            try {
                if (isConnected()) event.run();
            } finally {
                mAwake.release();
            }
        });
    }

    private static void acknowledge(int kind, Acknowledgement acknowledgement)
            throws RemoteException {
        if (kind == RadioIndicationType.UNSOLICITED_ACK_EXP) acknowledgement.send();
    }

    /**
     * The kind of an event that is not declared, or -1 if this is not one.
     *
     * @param event numbered as in the AIDL files
     */
    private static int undeclaredKind(int event, Parcel data, String descriptor) {
        if (event < 0 || event > LAST_EVENT) return -1;
        data.setDataPosition(0);
        data.enforceInterface(descriptor);
        return data.readInt();
    }

    /** Android's service manager keeps this until the process ends, but not the radio with it. */
    private static final class Arrival extends IServiceCallback.Stub {
        /** Null after the end. */
        private volatile Radio mRadio;

        Arrival(Radio radio) {
            mRadio = radio;
        }

        @Override
        public void onRegistration(String name, IBinder service) {
            Radio radio = mRadio;
            if (radio != null) radio.mHandler.post(radio::connect);
        }
    }

    private final class ImsAnswers extends IMtkRadioExImsResponse.Stub {
        private final Acknowledgement mAcknowledgement = mIms::responseAcknowledgementMtk;

        private void handle(RadioResponseInfo info) throws RemoteException {
            onAnswer(info, mAcknowledgement);
        }

        @Override
        public void imsBearerStateConfirmResponse(RadioResponseInfo info) throws RemoteException {
            handle(info);
        }

        @Override
        public void setImsBearerNotificationResponse(RadioResponseInfo info)
                throws RemoteException {
            handle(info);
        }

        @Override
        public void setImsRegistrationReportResponse(RadioResponseInfo info)
                throws RemoteException {
            handle(info);
        }

        @Override
        public void controlCallResponse(RadioResponseInfo info) throws RemoteException {
            handle(info);
        }

        @Override
        public void controlImsConferenceCallMemberResponse(RadioResponseInfo info)
                throws RemoteException {
            handle(info);
        }

        @Override
        public void setImsCfgFeatureValueResponse(RadioResponseInfo info) throws RemoteException {
            handle(info);
        }
    }

    private final class ImsEvents extends IMtkRadioExImsIndication.Stub {
        private final Acknowledgement mAcknowledgement = mIms::responseAcknowledgementMtk;

        private void handle(int kind, Runnable event) throws RemoteException {
            onEvent(kind, mAcknowledgement, event);
        }

        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (super.onTransact(code, data, reply, flags)) return true;
            int event = code - FIRST_CALL_TRANSACTION;
            int kind = undeclaredKind(event, data, DESCRIPTOR);
            if (kind < 0) return false;
            acknowledge(kind, mAcknowledgement);
            if (event >= FIRST_TEXT_EVENT && event <= LAST_TEXT_EVENT) {
                // This service can neither store it nor tell the network that it has arrived.
                mLog.warn("TEXT OFFERED, not handled");
            } else if (event != VIDEO_EVENT) {
                mLog.info("other IMS event " + event);
            }
            return true;
        }

        @Override
        public void imsBearerStateNotify(int kind, int network, int up, String name)
                throws RemoteException {
            handle(kind, () -> {
                if (name == null) {
                    mLog.info("unexpected network request");
                    return;
                }
                mListener.onNetworkWanted(network, up == NETWORK_UP, name);
            });
        }

        @Override
        public void imsBearerInit(int kind) throws RemoteException {
            handle(kind, () -> {
                mLog.info("networks reset by the modem");
                mListener.onNetworksReset();
            });
        }

        @Override
        public void imsRegistrationInfo(int kind, int state, int services)
                throws RemoteException {
            handle(kind, () -> {
                mLog.info("registration state " + state + " capability " + services);
                mListener.onRegistration(state == REGISTERED);
            });
        }

        @Override
        public void callInfoIndication(int kind, String[] fields) throws RemoteException {
            handle(kind, () -> {
                if (!CallInfo.isReadable(fields)) {
                    mLog.info("unexpected call description");
                    return;
                }
                CallInfo call = new CallInfo(fields);
                mLog.info(call.toString());
                mListener.onCallInfo(call);
            });
        }

        @Override
        public void callmodChangeIndicator(int kind, String call, String mode, String third,
                String fourth, String fifth) throws RemoteException {
            handle(kind, () -> {
                mLog.info("call " + toInt(call) + " has mode " + toInt(mode));
                if (CallInfo.isInOtherConference(toInt(mode))) {
                    mListener.onOtherConference(toInt(call));
                }
            });
        }

        @Override
        public void econfResultIndication(int kind, String conference, String action,
                String number, String result, String cause, String call) throws RemoteException {
            handle(kind, () -> {
                mLog.info("conference " + toInt(conference) + " call " + toInt(call) + " action "
                        + toInt(action) + " result " + toInt(result) + " cause " + toInt(cause));
                if (toInt(action) == MEMBER_JOINED) {
                    mListener.onMergeResult(toInt(call), toInt(result) == MEMBER_SUCCESS);
                }
            });
        }

        @Override
        public void imsConferenceInfoIndication(int kind, ImsConfParticipant[] participants)
                throws RemoteException {
            handle(kind, () -> {
                mLog.info("participants: " + participants.length);
                mListener.onParticipants(describe(participants));
            });
        }

        /**
         * Android takes rows with the same user and endpoint for one. It does not show those who
         * have left.
         */
        private static ImsConferenceState describe(ImsConfParticipant[] participants) {
            ImsConferenceState state = new ImsConferenceState();
            for (ImsConfParticipant participant : participants) {
                if (ImsConferenceState.STATUS_DISCONNECTED.equals(participant.status)) continue;
                Bundle row = new Bundle();
                row.putString(ImsConferenceState.USER, participant.address);
                row.putString(ImsConferenceState.DISPLAY_TEXT, participant.name);
                row.putString(ImsConferenceState.STATUS, participant.status);
                String endpoint = participant.endpoint;
                for (int i = 2; state.mParticipants.putIfAbsent(
                        participant.address + ' ' + endpoint, row) != null; i++) {
                    endpoint = participant.endpoint + '#' + i;
                }
                row.putString(ImsConferenceState.ENDPOINT, endpoint);
            }
            return state;
        }

        @Override
        public void sipCallProgressIndicator(int kind, String call, String direction,
                String message, String method, String code, String text) throws RemoteException {
            handle(kind, () -> onSip(toInt(call), toInt(direction), toInt(message),
                    toInt(method), toInt(code)));
        }

        /**
         * This phone's own answers, and those to other requests within the call, say nothing about
         * whether the network connects it.
         */
        private void onSip(int id, int direction, int message, int method, int code) {
            if (message != SIP_ANSWER) return;
            boolean received = direction == SIP_RECEIVED;
            mLog.info("call " + id + " SIP " + code + (received ? "" : " sent"));
            if (received && method == SIP_INVITE) mListener.onSipAnswer(id, code);
        }

        @Override
        public void speechCodecInfoIndication(int kind, int codec) throws RemoteException {
            handle(kind, () -> {
                mLog.info("codec " + codec);
                mListener.onCodec(audioQuality(codec));
            });
        }

        private static int audioQuality(int codec) {
            return switch (codec < 128 ? codec : codec & 0xf0) {
                case 6 -> ImsStreamMediaProfile.AUDIO_QUALITY_AMR;
                case 7, 33 -> ImsStreamMediaProfile.AUDIO_QUALITY_AMR_WB;
                case 23, 0x80 -> ImsStreamMediaProfile.AUDIO_QUALITY_EVS_NB;
                case 24, 0x90 -> ImsStreamMediaProfile.AUDIO_QUALITY_EVS_WB;
                case 25, 0xa0 -> ImsStreamMediaProfile.AUDIO_QUALITY_EVS_SWB;
                case 32, 0xb0 -> ImsStreamMediaProfile.AUDIO_QUALITY_EVS_FB;
                default -> ImsStreamMediaProfile.AUDIO_QUALITY_NONE;
            };
        }

        @Override
        public void callRatIndication(int kind, int domain, int technology)
                throws RemoteException {
            handle(kind, () -> {
                mLog.info("call network: domain " + domain + " technology " + technology);
                mListener.onCallNetwork(domain != DOMAIN_ORDINARY, networkType(technology));
            });
        }

        private static int networkType(int technology) {
            return switch (technology) {
                case 1 -> TelephonyManager.NETWORK_TYPE_LTE;
                case 2 -> TelephonyManager.NETWORK_TYPE_IWLAN;
                case 3 -> TelephonyManager.NETWORK_TYPE_NR;
                default -> TelephonyManager.NETWORK_TYPE_UNKNOWN;
            };
        }
    }

    private final class MtkVoiceAnswers extends IMtkRadioExVoiceResponse.Stub {
        private final Acknowledgement mAcknowledgement = mMtkVoice::responseAcknowledgementMtk;

        @Override
        public void setCallIndicationResponse(RadioResponseInfo info) throws RemoteException {
            onAnswer(info, mAcknowledgement);
        }
    }

    private final class MtkVoiceEvents extends IMtkRadioExVoiceIndication.Stub {
        private final Acknowledgement mAcknowledgement = mMtkVoice::responseAcknowledgementMtk;

        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (super.onTransact(code, data, reply, flags)) return true;
            int event = code - FIRST_CALL_TRANSACTION;
            int kind = undeclaredKind(event, data, DESCRIPTOR);
            if (kind < 0) return false;
            acknowledge(kind, mAcknowledgement);
            mLog.info("other call event " + event);
            return true;
        }

        @Override
        public void incomingCallIndication(int kind, IncomingCallNotification call)
                throws RemoteException {
            onEvent(kind, mAcknowledgement, () -> onNotice(call));
        }

        private void onNotice(IncomingCallNotification call) {
            int id = toInt(call.call), sequence = toInt(call.sequence);
            if (id < 0 || sequence < 0) {
                mLog.info("unexpected call description");
                return;
            }
            mListener.onIncomingNotice(id, sequence, CallInfo.isIms(toInt(call.mode)));
        }
    }

    private final class VoiceListener implements VoiceCallbacks.Listener {
        private final Acknowledgement mAcknowledgement = mVoice::responseAcknowledgement;

        @Override
        public void onVoiceAnswer(RadioResponseInfo info) throws RemoteException {
            onAnswer(info, mAcknowledgement);
        }

        @Override
        public void onVoiceEvent(int kind, int event) throws RemoteException {
            switch (event) {
                case VoiceCallbacks.CALLBACK_MODE_BEGINS -> onCallbackMode(kind, true);
                case VoiceCallbacks.CALLBACK_MODE_ENDS -> onCallbackMode(kind, false);
                default -> acknowledge(kind, mAcknowledgement);
            }
        }

        private void onCallbackMode(int kind, boolean on) throws RemoteException {
            onEvent(kind, mAcknowledgement, () -> {
                mLog.info("emergency callback mode " + (on ? "begins" : "ends"));
                mListener.onCallbackMode(on);
            });
        }
    }
}
