// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.hardware.radio.RadioIndicationType;
import android.hardware.radio.RadioResponseInfo;
import android.hardware.radio.RadioResponseType;
import android.hardware.radio.voice.Dial;
import android.hardware.radio.voice.IRadioVoice;
import android.hardware.radio.voice.IRadioVoiceIndication;
import android.hardware.radio.voice.IRadioVoiceResponse;
import android.os.Binder;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.ServiceManager;

import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExIms;
import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExImsIndication;
import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExImsResponse;
import vendor.mediatek.hardware.mtkradioex.ims.ImsConfParticipant;
import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoice;
import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoiceIndication;
import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoiceResponse;
import vendor.mediatek.hardware.mtkradioex.voice.IncomingCallNotification;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The radio service of one slot. Its events and answers reach the service over a Parcel. */
final class FakeRadio {
    enum Service { IMS, CALLS, STANDARD_CALLS }

    /** Of the other side. */
    static final String NUMBER = "5550100";
    static final String ADDRESS = "sip:" + NUMBER + "@ims.example";

    /** What the service has asked for, without the registration requests. */
    final List<String> requests = new ArrayList<>();
    final List<String> dialled = new ArrayList<>();
    final List<String> network = new ArrayList<>();
    /** The requests with which the service connects and registers. */
    final List<String> connection = new ArrayList<>();
    /** Error of the next answer. */
    int nextError;
    int acks;
    /** What still waits for an acknowledgement. Below 0 if there were too many. */
    final Map<Service, Integer> unacknowledged = new EnumMap<>(Map.of(
            Service.IMS, 0, Service.CALLS, 0, Service.STANDARD_CALLS, 0));
    /** Whether answers ask for an acknowledgement. */
    boolean answersWantAcks = true;
    /** Events acknowledged while no wake lock was held. */
    int unguarded;
    /** Requests by name that get no answer before the test calls {@link #answer}. */
    final Set<String> slow = new HashSet<>();
    /** The answers that are still to come. */
    private final Deque<Answer> mOpen = new ArrayDeque<>();
    /** A hold or resume request is open. */
    private boolean mControls;
    /** Ends as soon as a client connects. */
    boolean diesOnConnect;
    /** Cannot take the next request for registration reports, but goes on. */
    boolean failsOnce;
    /** Cannot take the next request to dial. */
    boolean dialFails;
    /** Asking it to dial is a fault. */
    boolean dialThrows;
    /** Asking it to hang up is a fault. */
    boolean hangUpThrows;
    /** Answers each request to hang up with an error. */
    boolean refusesHangUp;
    /** Registers as soon as VoLTE is switched on and the network is up. */
    boolean registers = true;
    private boolean mFirstClient = true;
    private boolean mSwitchedOn;
    private boolean mNetworkUp;

    private final Voice mVoice = new Voice();
    private final MtkVoice mMtkVoice = new MtkVoice();
    private final Ims mIms = new Ims();
    private IMtkRadioExImsResponse mImsResponse;
    private IMtkRadioExImsIndication mImsEvents;
    private IMtkRadioExVoiceIndication mMtkVoiceEvents;
    private IMtkRadioExVoiceResponse mMtkVoiceResponse;
    IRadioVoiceResponse voiceResponse;
    IRadioVoiceIndication voiceEvents;

    void publish(int slot) throws RemoteException {
        ServiceManager.addService(IMtkRadioExIms.DESCRIPTOR + "/slot" + slot, mIms);
        ServiceManager.addService(IMtkRadioExVoice.DESCRIPTOR + "/slot" + slot, mMtkVoice);
        ServiceManager.addService(IRadioVoice.DESCRIPTOR + "/imsSlot" + slot, mVoice.binder);
    }

    void die() {
        for (Binder service : List.of(mIms, mMtkVoice, mVoice.binder)) {
            ServiceManager.removeService(service);
            service.die();
        }
    }

    boolean hasVoiceClient() {
        return voiceResponse != null;
    }

    int deathRecipients() {
        return mIms.deathRecipients() + mMtkVoice.deathRecipients()
                + mVoice.binder.deathRecipients();
    }

    // Events of the modem.

    /** The call that was dialled last has its id. */
    void assigned(int id) throws RemoteException {
        status(id, 130, 0, 0, 0);
    }

    /** A call comes in. */
    void ringing(int id) throws RemoteException {
        status(id, 0, 0, 20, 0);
    }

    /** The other end rings. */
    void alerting(int id, boolean networkTone) throws RemoteException {
        status(id, 2, networkTone ? 1 : 0, 20, 0);
    }

    void active(int id) throws RemoteException {
        status(id, 132, 0, 20, 0);
    }

    void held(int id) throws RemoteException {
        status(id, 131, 0, 20, 0);
    }

    /** Either side has hung up. */
    void ended(int id) throws RemoteException {
        status(id, 133, 0, 20, 16);
    }

    /** The modem has made a conference. */
    void hosted(int id) throws RemoteException {
        status(id, 130, 0, 22, 0, "", "");
    }

    /** What the modem reports of a conference that has the network's sound. */
    void hostActive(int id) throws RemoteException {
        status(id, 132, 0, 22, 0, "", "");
        for (int i = 0; i < 2; i++) status(id, 6, 0, 22, 0, "", "");
    }

    /** The result for a call that was to join the conference. */
    void result(int host, int call, int result) throws RemoteException {
        result(host, call, 0, result);
    }

    void result(int host, int call, int action, int result) throws RemoteException {
        mImsEvents.econfResultIndication(wantsAck(Service.IMS), "" + host, "" + action, NUMBER,
                "" + result, "0", "" + call);
    }

    /** Who else is in the conference, by number. */
    void participants(String... numbers) throws RemoteException {
        participants(0, numbers);
    }

    /** @param left how many of them, from the first one on, have left */
    void participants(int left, String... numbers) throws RemoteException {
        ImsConfParticipant[] all = new ImsConfParticipant[numbers.length];
        for (int i = 0; i < all.length; i++) {
            all[i] = new ImsConfParticipant();
            all[i].address = numbers[i];
            all[i].endpoint = ADDRESS;
            all[i].entity = ADDRESS;
            all[i].name = "Caller";
            all[i].status = i < left ? "disconnected" : "connected";
        }
        mImsEvents.imsConferenceInfoIndication(wantsAck(Service.IMS), all);
    }

    void mode(int id, int mode) throws RemoteException {
        mImsEvents.callmodChangeIndicator(wantsAck(Service.IMS), "" + id, "" + mode, "0", "0",
                "0");
    }

    /** Any event, with the numbers of the interface. Mode 20 is IMS, 0 is 2G or 3G. */
    void status(int id, int event, int tone, int mode, int cause) throws RemoteException {
        status(id, event, tone, mode, cause, NUMBER);
    }

    void status(int id, int event, int tone, int mode, int cause, String number)
            throws RemoteException {
        status(id, event, tone, mode, cause, number, "\"Caller\" <" + ADDRESS + ">");
    }

    void status(int id, int event, int tone, int mode, int cause, String number,
            String identity) throws RemoteException {
        mImsEvents.callInfoIndication(wantsAck(Service.IMS), new String[] {
                "" + id, "" + event, "" + tone, "1", "0", "" + mode, number, "129", identity,
                "" + cause});
    }

    /** An answer of the network to the INVITE. */
    void sip(int id, int code) throws RemoteException {
        sip(id, 1, 1, 1, code);
    }

    void sip(int id, int direction, int message, int method, int code) throws RemoteException {
        mImsEvents.sipCallProgressIndicator(RadioIndicationType.UNSOLICITED, "" + id,
                "" + direction, "" + message, "" + method, "" + code, ADDRESS);
    }

    void network(int domain, int technology) throws RemoteException {
        mImsEvents.callRatIndication(wantsAck(Service.IMS), domain, technology);
    }

    void codec(int codec) throws RemoteException {
        mImsEvents.speechCodecInfoIndication(wantsAck(Service.IMS), codec);
    }

    void incoming(int id, int sequence, int mode) throws RemoteException {
        incoming("" + id, "" + sequence, "" + mode);
    }

    private void incoming(String id, String sequence, String mode) throws RemoteException {
        IncomingCallNotification call = new IncomingCallNotification();
        call.call = id;
        call.number = NUMBER;
        call.sequence = sequence;
        call.mode = mode;
        mMtkVoiceEvents.incomingCallIndication(wantsAck(Service.CALLS), call);
    }

    /** Events of calls that cannot be read. */
    void malformed() throws RemoteException {
        incoming("", "100", "20");
        incoming("1", "x", "20");
        mImsEvents.callInfoIndication(wantsAck(Service.IMS), new String[] {"1", "0"});
        mImsEvents.callInfoIndication(wantsAck(Service.IMS), new String[] {
                "", "133", "0", "1", "0", "20", NUMBER, "129", "", "16"});
    }

    void networkWanted(int id, int up) throws RemoteException {
        networkWanted(id, up, "ims");
    }

    void networkWanted(int id, int up, String name) throws RemoteException {
        mImsEvents.imsBearerStateNotify(RadioIndicationType.UNSOLICITED, id, up, name);
    }

    void registration(int state) throws RemoteException {
        mImsEvents.imsRegistrationInfo(RadioIndicationType.UNSOLICITED, state, 5);
    }

    private void register() throws RemoteException {
        if (registers && mSwitchedOn && mNetworkUp) registration(1);
    }

    void reset() throws RemoteException {
        mNetworkUp = false;
        mImsEvents.imsBearerInit(RadioIndicationType.UNSOLICITED);
    }

    void text() throws RemoteException {
        undeclared(mImsEvents.asBinder(), IMtkRadioExImsIndication.DESCRIPTOR, 5,
                wantsAck(Service.IMS));
    }

    /** Events of each service that the service under test has no use for. */
    void unusedEvents() throws RemoteException {
        for (int number : new int[] {11, 24}) {
            undeclared(mImsEvents.asBinder(), IMtkRadioExImsIndication.DESCRIPTOR, number,
                    wantsAck(Service.IMS));
        }
        undeclared(mMtkVoiceEvents.asBinder(), IMtkRadioExVoiceIndication.DESCRIPTOR, 8,
                wantsAck(Service.CALLS));
        voiceEvents.callStateChanged(wantsAck(Service.STANDARD_CALLS));
    }

    /** The time after an emergency call begins or ends. */
    void callbackMode(boolean on) throws RemoteException {
        int kind = wantsAck(Service.STANDARD_CALLS);
        if (on) voiceEvents.enterEmergencyCallbackMode(kind);
        else voiceEvents.exitEmergencyCallbackMode(kind);
    }

    /** Whether the service answers the question for the version of the event interface. */
    boolean tellsVersion() throws RemoteException {
        Parcel data = Parcel.obtain();
        data.writeInterfaceToken(IMtkRadioExImsIndication.DESCRIPTOR);
        return mImsEvents.asBinder().transact(IBinder.LAST_CALL_TRANSACTION, data,
                Parcel.obtain(), 0);
    }

    private static void undeclared(IBinder events, String descriptor, int number, int kind)
            throws RemoteException {
        Parcel data = Parcel.obtain();
        data.writeInterfaceToken(descriptor);
        data.writeInt(kind);
        events.transact(IBinder.FIRST_CALL_TRANSACTION + number, data, null, 0);
    }

    /** The type of an event of this service that asks for an acknowledgement. */
    private int wantsAck(Service service) {
        unacknowledged.merge(service, 1, Integer::sum);
        return RadioIndicationType.UNSOLICITED_ACK_EXP;
    }

    /** Every request says that it comes from the IMS app. */
    private static void checkClient(int client) {
        if (client != 1) throw new AssertionError("client " + client);
    }

    private interface Answer {
        void send() throws RemoteException;
    }

    private void answer(String request, Answer answer) throws RemoteException {
        if (slow.contains(request)) {
            mOpen.add(answer);
        } else {
            answer.send();
        }
    }

    /** Answers the oldest open request. */
    void answer() throws RemoteException {
        mOpen.remove().send();
    }

    private RadioResponseInfo info(Service service, int serial) {
        RadioResponseInfo info = new RadioResponseInfo();
        info.serial = serial;
        info.type = RadioResponseType.SOLICITED;
        if (answersWantAcks) {
            unacknowledged.merge(service, 1, Integer::sum);
            info.type = RadioResponseType.SOLICITED_ACK_EXP;
        }
        info.error = nextError;
        nextError = 0;
        return info;
    }

    private final class Ims extends IMtkRadioExIms.Stub {
        @Override
        public void setResponseFunctionsMtk(IMtkRadioExImsResponse response,
                IMtkRadioExImsIndication events) throws RemoteException {
            if (!((Binder) response.asBinder()).isVintf()
                    || !((Binder) events.asBinder()).isVintf()) {
                throw new AssertionError("callback without VINTF stability");
            }
            if (diesOnConnect) {
                die();
                throw new DeadObjectException();
            }
            connection.add("IMS callbacks");
            // As from another process.
            mImsResponse = IMtkRadioExImsResponse.Stub.asInterface(new Remote(response));
            mImsEvents = IMtkRadioExImsIndication.Stub.asInterface(new Remote(events));
            // The modem has started with the radio service. The app gets this a moment later on a
            // phone. A later client gets nothing.
            if (mFirstClient) reset();
            mFirstClient = false;
        }

        @Override
        public void setImsBearerNotification(int serial, int enable, int client)
                throws RemoteException {
            checkClient(client);
            network.add("notify");
            connection.add("networks " + enable);
            mImsResponse.setImsBearerNotificationResponse(info(Service.IMS, serial));
            networkWanted(2, 1);
        }

        @Override
        public void imsBearerStateConfirm(int serial, int aid, int action, int status, int client)
                throws RemoteException {
            checkClient(client);
            if (status != 0) throw new AssertionError("status " + status);
            network.add("confirm " + aid + " " + action);
            nextError = 6;
            mImsResponse.imsBearerStateConfirmResponse(info(Service.IMS, serial));
            mNetworkUp = action == 1;
            register();
        }

        @Override
        public void setImsRegistrationReport(int serial, int client) throws RemoteException {
            checkClient(client);
            if (failsOnce) {
                failsOnce = false;
                throw new RemoteException();
            }
            connection.add("report");
            mImsResponse.setImsRegistrationReportResponse(info(Service.IMS, serial));
        }

        @Override
        public void setImsCfgFeatureValue(int serial, int feature, int type, int value, int last,
                int client) throws RemoteException {
            checkClient(client);
            connection.add("feature " + List.of(feature, type, value, last));
            boolean refused = nextError != 0;
            mImsResponse.setImsCfgFeatureValueResponse(info(Service.IMS, serial));
            if (refused) return;
            mSwitchedOn = value == 1;
            if (mSwitchedOn) register();
            else registration(0);
        }

        @Override
        public void controlCall(int serial, int type, int id, int client) throws RemoteException {
            checkClient(client);
            // The vendor library sends 131 to hold and 132 to resume.
            requests.add("control " + id + " " + (131 + type));
            // As the vendor library does while a request is open.
            if (mControls) {
                nextError = 2;
                mImsResponse.controlCallResponse(info(Service.IMS, serial));
                return;
            }
            mControls = true;
            answer("control", () -> {
                mControls = false;
                mImsResponse.controlCallResponse(info(Service.IMS, serial));
            });
        }

        @Override
        public void controlImsConferenceCallMember(int serial, int action, int conference,
                String number, int call, int client) throws RemoteException {
            checkClient(client);
            requests.add("member " + List.of(action, conference, number, call));
            answer("member", () -> mImsResponse
                    .controlImsConferenceCallMemberResponse(info(Service.IMS, serial)));
        }

        @Override
        public void responseAcknowledgementMtk() {
            acknowledged(Service.IMS);
        }
    }

    /** From here on the radio service no longer keeps the phone awake. */
    private void acknowledged(Service service) {
        acks++;
        unacknowledged.merge(service, -1, Integer::sum);
        if (PowerManager.holds() == 0) unguarded++;
    }

    private final class MtkVoice extends IMtkRadioExVoice.Stub {
        @Override
        public void setResponseFunctionsMtkIms(IMtkRadioExVoiceResponse response,
                IMtkRadioExVoiceIndication events) {
            connection.add("call callbacks");
            mMtkVoiceResponse = IMtkRadioExVoiceResponse.Stub.asInterface(new Remote(response));
            mMtkVoiceEvents = IMtkRadioExVoiceIndication.Stub.asInterface(new Remote(events));
        }

        @Override
        public void setCallIndication(int serial, int mode, int id, int sequence, int cause,
                int client) throws RemoteException {
            checkClient(client);
            if (cause != 0) throw new AssertionError("cause " + cause);
            // Logged by the vendor library the other way round: approve=1.
            requests.add("allow " + (1 - mode) + " " + id + " " + sequence);
            answer("allow", () ->
                    mMtkVoiceResponse.setCallIndicationResponse(info(Service.CALLS, serial)));
        }

        @Override
        public void responseAcknowledgementMtk() {
            acknowledged(Service.CALLS);
        }
    }

    private final class Voice extends IRadioVoice.Default {
        final Binder binder = new Binder();

        Voice() {
            binder.attachInterface(this, DESCRIPTOR);
        }

        @Override
        public IBinder asBinder() {
            return binder;
        }

        @Override
        public void setResponseFunctions(IRadioVoiceResponse response,
                IRadioVoiceIndication events) {
            if (!((Binder) response.asBinder()).isVintf()
                    || !((Binder) events.asBinder()).isVintf()) {
                throw new AssertionError("callback without VINTF stability");
            }
            connection.add("standard call callbacks");
            voiceResponse = IRadioVoiceResponse.Stub.asInterface(response.asBinder());
            voiceEvents = IRadioVoiceIndication.Stub.asInterface(events.asBinder());
        }

        @Override
        public void dial(int serial, Dial dial) throws RemoteException {
            if (dialFails) {
                dialFails = false;
                throw new DeadObjectException();
            }
            if (dialThrows) throw new IllegalStateException();
            requests.add("dial");
            dialled.add(dial.address + " " + dial.clir);
            // A Parcel takes no null here.
            if (dial.uusInfo.length != 0) throw new AssertionError("user-to-user information");
            voiceResponse.acknowledgeRequest(serial);
            answer("dial", () ->
                    voiceResponse.dialResponse(info(Service.STANDARD_CALLS, serial)));
        }

        @Override
        public void emergencyDial(int serial, Dial dial, int categories, String[] urns,
                int routing, boolean knownIntent, boolean testing) throws RemoteException {
            if (dialFails) {
                dialFails = false;
                throw new DeadObjectException();
            }
            if (dialThrows) throw new IllegalStateException();
            requests.add("emergency dial");
            dialled.add(dial.address + " " + dial.clir + " " + categories + " " + List.of(urns)
                    + " " + routing + " " + knownIntent + " " + testing);
            if (dial.uusInfo.length != 0) throw new AssertionError("user-to-user information");
            voiceResponse.acknowledgeRequest(serial);
            answer("dial", () ->
                    voiceResponse.emergencyDialResponse(info(Service.STANDARD_CALLS, serial)));
        }

        @Override
        public void exitEmergencyCallbackMode(int serial) throws RemoteException {
            requests.add("leave callback mode");
            answer("leave callback mode", () -> voiceResponse
                    .exitEmergencyCallbackModeResponse(info(Service.STANDARD_CALLS, serial)));
        }

        @Override
        public void acceptCall(int serial) throws RemoteException {
            requests.add("answer");
            voiceResponse.acceptCallResponse(info(Service.STANDARD_CALLS, serial));
        }

        @Override
        public void hangup(int serial, int id) throws RemoteException {
            if (hangUpThrows) throw new IllegalStateException();
            requests.add("hangup " + id + (refusesHangUp ? " refused" : ""));
            if (refusesHangUp) nextError = 2;
            voiceResponse.hangupConnectionResponse(info(Service.STANDARD_CALLS, serial));
        }

        @Override
        public void conference(int serial) throws RemoteException {
            requests.add("merge");
            answer("merge", () ->
                    voiceResponse.conferenceResponse(info(Service.STANDARD_CALLS, serial)));
        }

        @Override
        public void startDtmf(int serial, String key) throws RemoteException {
            requests.add("key " + key);
            voiceResponse.startDtmfResponse(info(Service.STANDARD_CALLS, serial));
        }

        @Override
        public void stopDtmf(int serial) throws RemoteException {
            requests.add("key end");
            voiceResponse.stopDtmfResponse(info(Service.STANDARD_CALLS, serial));
        }

        @Override
        public void sendDtmf(int serial, String key) throws RemoteException {
            requests.add("digit " + key);
            answer("digit", () ->
                    voiceResponse.sendDtmfResponse(info(Service.STANDARD_CALLS, serial)));
        }

        @Override
        public void responseAcknowledgement() {
            acknowledged(Service.STANDARD_CALLS);
        }
    }

    /** Hides the local interface of a binder, so that generated code uses a Parcel. */
    private static final class Remote extends Binder {
        private final Binder mTarget;

        Remote(android.os.IInterface target) {
            mTarget = (Binder) target.asBinder();
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            return mTarget.transact(code, data, reply, flags);
        }
    }
}
