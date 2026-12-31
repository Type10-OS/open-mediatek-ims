// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.Resources;
import android.net.ConnectivityManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Clock;
import android.os.DeadObjectException;
import android.os.DeadSystemRuntimeException;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.telecom.TelecomManager;
import android.telephony.CarrierConfigManager;
import android.telephony.TelephonyManager;
import android.telephony.emergency.EmergencyNumber;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsCallSession;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.aidl.IImsCallSessionListener;
import android.telephony.ims.aidl.IImsMmTelFeature;
import android.telephony.ims.aidl.IImsServiceController;
import android.telephony.ims.aidl.IImsServiceControllerListener;
import android.telephony.ims.feature.CapabilityChangeRequest;
import android.telephony.ims.feature.ImsFeature;
import android.telephony.ims.feature.MmTelFeature;
import android.telephony.ims.stub.ImsRegistrationImplBase;

import com.android.ims.ImsCall;
import com.android.ims.ImsException;
import com.android.ims.internal.ConferenceParticipant;
import com.android.ims.internal.IImsCallSession;
import com.android.ims.internal.IImsEcbmListener;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * The phone process: binds the service through Android's own ImsService classes, and holds each
 * call in Android's own ImsCall.
 */
final class FakePhone {
    static final int SUB_ID = 5550199;
    /** Android was to dial a call again that had begun already. */
    static boolean sDialledTwice;
    static final int LTE = ImsRegistrationImplBase.REGISTRATION_TECH_LTE;

    final FakeRadio radio = new FakeRadio();
    final ConnectivityManager connectivity = new ConnectivityManager();
    final TelephonyManager telephony = new TelephonyManager();
    final TelecomManager telecom = new TelecomManager();
    final CarrierConfigManager configs = new CarrierConfigManager();
    final List<Call> calls = new ArrayList<>();
    IImsServiceController controller;
    IImsMmTelFeature feature;
    /** Of the second slot, which has no SIM at first. */
    IImsMmTelFeature secondSlot;
    OpenMediatekImsService service;
    /** Whether Android shows the callback mode, at each report. */
    final List<Boolean> callbackMode = new ArrayList<>();
    boolean takesCalls = true;

    /** What Android has for the calls that it is shown while they go on. */
    enum Accounts {
        READY,
        /** It drops them without a word. */
        MISSING,
        /** It hangs them up. */
        STALE
    }

    Accounts accounts = Accounts.READY;
    /** Emergency calls on Android's ordinary path. */
    int ordinaryEmergencyDials;
    /** Android's VoLTE switch. Null if it asks for nothing. */
    Boolean volte = true;
    Binder process;
    private boolean mAlive = true;
    /** Whether there is a SIM, by slot. */
    private final boolean[] mSims = {true, false};

    /** A call as Android sees it. */
    static final class Call {
        final List<String> events = new ArrayList<>();
        ImsCall call;
        IImsMmTelFeature feature;
        String number;
        /** As announced. */
        int verification;
        int holdFailure;
        /** The service's side. */
        IBinder session;
        /** Android holds it, but Telecom does not know it. */
        boolean hidden;
        /** The user has hung up. */
        boolean ending;
        /**
         * ImsCall takes one that is being hung up for ended when it hears of the end of a merge.
         * Android has forgotten the call when its own end follows.
         */
        boolean endsTwice;
        /** Reports of a new profile while the call goes on. */
        int updates;
        /** Who else is in the conference, with what Android asks for to remove someone. */
        List<String> participants = List.of();

        /** What Android shows as HD, if it is one of the wideband codecs. */
        int codec() throws ImsException {
            return call.getLocalCallProfile().getMediaProfile().getAudioQuality();
        }

        String last() {
            return events.isEmpty() ? "" : events.get(events.size() - 1);
        }

        boolean isAnswered() {
            return events.contains("active");
        }

        boolean isOver() {
            return events.stream().anyMatch(event -> event.startsWith("ended")
                    || event.startsWith("failed") || event.equals("lost"));
        }
    }

    static void reset() {
        Clock.reset();
        PowerManager.reset();
        ServiceManager.reset();
        OpenMediatekImsService.sCalls.clear();
        OpenMediatekImsService.sSlots.clear();
    }

    FakePhone start() throws RemoteException {
        radio.publish(1);
        bind();
        Clock.run(3000);
        return this;
    }

    /** Android binds the service, and creates the features. */
    void bind() throws RemoteException {
        process = new Binder();
        Binder current = process;
        service = new OpenMediatekImsService() {
            {
                attachBaseContext(new Base());
            }
        };
        service.onCreate();
        controller = IImsServiceController.Stub.asInterface(
                service.onBind(new Intent("android.telephony.ims.ImsService")));
        controller.setListener(new IImsServiceControllerListener.Default() {
            @Override
            public IBinder asBinder() {
                return current;
            }
        });
        feature = create(0);
        secondSlot = create(1);
    }

    private IImsMmTelFeature create(int slot) throws RemoteException {
        IImsMmTelFeature created = mSims[slot]
                ? controller.createMmTelFeature(slot, SUB_ID + slot)
                : controller.createEmergencyOnlyMmTelFeature(slot);
        listen(created);
        if (mSims[slot] && volte != null) switchVoice(created, volte, LTE);
        return created;
    }

    /** Android ends the service with the phone process, but not the service's process. */
    void restart() throws RemoteException {
        end();
        reportEnd();
        service.onDestroy();
        for (Call call : calls) {
            if (!call.isOver()) lose(call);
        }
        Clock.run(1);
        mAlive = true;
        bind();
        Clock.run(1);
    }

    /** A SIM is taken out or put in, or its subscription changes. */
    void changeSim(int slot, boolean present) throws RemoteException, ImsException {
        IImsMmTelFeature old = slot == 0 ? feature : secondSlot;
        controller.removeImsFeature(slot, ImsFeature.FEATURE_MMTEL, true);
        // Android ends the calls that it has lost, as if the user did so.
        for (Call call : calls) {
            if (call.feature == old && !call.isOver()) {
                call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
                lose(call);
            }
        }
        mSims[slot] = present;
        if (slot == 0) feature = create(0);
        else secondSlot = create(1);
        Clock.run(1);
    }

    private void lose(Call call) {
        call.events.add("lost");
        if (TelephonyManager.EMERGENCY.equals(call.number)) telecom.emergency = false;
    }

    /** For each slot with a SIM, or for the first one if there is none. */
    private boolean hasAccount(IImsMmTelFeature feature) {
        int slot = feature == secondSlot ? 1 : 0;
        return accounts != Accounts.MISSING && (mSims[slot] || slot == 0 && !mSims[1]);
    }

    /** What Android does with a feature that is ready. */
    private void listen(IImsMmTelFeature feature) throws RemoteException {
        feature.setListener(new Listener(feature));
        feature.getEcbmInterface().setListener(new IImsEcbmListener.Stub() {
            @Override
            public void enteredECBM() throws RemoteException {
                report(true);
            }

            @Override
            public void exitedECBM() throws RemoteException {
                report(false);
            }

            private void report(boolean on) throws RemoteException {
                if (!mAlive) throw new DeadObjectException();
                callbackMode.add(on);
            }
        });
    }

    /** Android's switch for calls over one network, such as LTE or Wi-Fi. */
    static void switchVoice(IImsMmTelFeature feature, boolean on, int technology)
            throws RemoteException {
        CapabilityChangeRequest request = new CapabilityChangeRequest();
        int voice = MmTelFeature.MmTelCapabilities.CAPABILITY_TYPE_VOICE;
        if (on) request.addCapabilitiesToEnableForTech(voice, technology);
        else request.addCapabilitiesToDisableForTech(voice, technology);
        feature.changeCapabilitiesConfiguration(request, null);
    }

    /** Puts a SIM into the second slot, as Android does it. */
    FakeRadio insertSecondSim() throws RemoteException {
        controller.removeImsFeature(1, ImsFeature.FEATURE_MMTEL, true);
        Clock.run(1);
        FakeRadio second = new FakeRadio();
        second.publish(2);
        mSims[1] = true;
        secondSlot = create(1);
        Clock.run(3000);
        return second;
    }

    /** What dumpsys shows. */
    String dump() {
        StringWriter text = new StringWriter();
        PrintWriter out = new PrintWriter(text);
        service.dump(null, out, null);
        out.flush();
        return text.toString();
    }

    /** The phone process ends. The service hears of it only with {@link #reportEnd}. */
    void end() {
        mAlive = false;
    }

    void reportEnd() {
        process.die();
    }

    /** A listener that ends with the phone process. */
    private IImsCallSessionListener inProcess(ImsCallSession session) {
        IImsCallSessionListener listener = session.getIImsCallSessionListenerProxy();
        return (IImsCallSessionListener) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {IImsCallSessionListener.class}, (proxy, method, args) -> {
                    if (!mAlive) throw new DeadObjectException();
                    return method.invoke(listener, args);
                });
    }

    boolean ready() throws RemoteException {
        return feature.getFeatureState() == ImsFeature.STATE_READY;
    }

    boolean hasVoice() throws RemoteException {
        return feature.queryCapabilityStatus()
                == MmTelFeature.MmTelCapabilities.CAPABILITY_TYPE_VOICE;
    }

    int ask(String... numbers) throws RemoteException {
        return feature.shouldProcessCall(numbers);
    }

    /**
     * Android dials an emergency call: here if the service wants to carry it, else on its ordinary
     * path. Null in the second case.
     */
    Call dialEmergency(IImsMmTelFeature feature) throws RemoteException, ImsException {
        telecom.emergency = true;
        String number = TelephonyManager.EMERGENCY;
        if (feature.shouldProcessCall(new String[] {number}) == MmTelFeature.PROCESS_CALL_CSFB) {
            ordinaryEmergencyDials++;
            return null;
        }
        return dial(feature, number, emergencyProfile(EmergencyNumber
                .EMERGENCY_NUMBER_SOURCE_NETWORK_SIGNALING));
    }

    Call dialEmergency() throws RemoteException, ImsException {
        return dialEmergency(feature);
    }

    /** What Android knows about the emergency number. */
    static ImsCallProfile emergencyProfile(int source) {
        ImsCallProfile profile = new ImsCallProfile(ImsCallProfile.SERVICE_TYPE_EMERGENCY,
                ImsCallProfile.CALL_TYPE_VOICE);
        profile.setCallExtraInt(ImsCallProfile.EXTRA_OIR, ImsCallProfile.OIR_DEFAULT);
        profile.setEmergencyCallInfo(new EmergencyNumber(TelephonyManager.EMERGENCY, "", "",
                EmergencyNumber.EMERGENCY_SERVICE_CATEGORY_AMBULANCE, List.of("urn:service:sos"),
                source, EmergencyNumber.EMERGENCY_CALL_ROUTING_EMERGENCY), true);
        return profile;
    }

    Call dial(String number) throws RemoteException, ImsException {
        return dial(number, ImsCallProfile.SERVICE_TYPE_NORMAL);
    }

    Call dial(String number, int serviceType) throws RemoteException, ImsException {
        ImsCallProfile profile = feature.createCallProfile(serviceType,
                ImsCallProfile.CALL_TYPE_VOICE);
        profile.setCallExtraInt(ImsCallProfile.EXTRA_OIR, 1);
        return dial(number, profile);
    }

    Call dial(String number, ImsCallProfile profile) throws RemoteException, ImsException {
        return dial(feature, number, profile);
    }

    Call dial(IImsMmTelFeature feature, String number, ImsCallProfile profile)
            throws RemoteException, ImsException {
        Call call = new Call();
        call.feature = feature;
        call.number = number;
        call.call = new ImsCall(service, profile);
        call.call.setListener(new CallListener(call));
        calls.add(call);
        IImsCallSession session = feature.createCallSession(profile);
        call.session = session.asBinder();
        ImsCallSession held = new ImsCallSession(session);
        session.setListener(inProcess(held));
        call.call.start(held, number);
        Clock.run(1);
        return call;
    }

    private final class Listener extends MmTelFeature.Listener {
        private final IImsMmTelFeature mFeature;

        Listener(IImsMmTelFeature feature) {
            mFeature = feature;
        }

        @Override
        public IImsCallSessionListener onIncomingCall(IImsCallSession session, String id,
                Bundle extras) {
            if (!mAlive) throw new DeadSystemRuntimeException();
            if (!takesCalls) return null;
            try {
                Call call = new Call();
                call.feature = mFeature;
                call.session = session.asBinder();
                ImsCallProfile profile = session.getCallProfile();
                call.number = profile.getCallExtra(ImsCallProfile.EXTRA_OI);
                call.verification = profile.getCallerNumberVerificationStatus();
                call.call = new ImsCall(service, profile);
                call.call.setListener(new CallListener(call));
                ImsCallSession held = new ImsCallSession(session);
                call.call.attachSession(held);
                calls.add(call);
                boolean found = extras.getBoolean(MmTelFeature.EXTRA_IS_UNKNOWN_CALL);
                call.events.add(found ? "found" : "ringing");
                if (found) find(call);
                return inProcess(held);
            } catch (RemoteException | ImsException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** PstnIncomingCallNotifier.addNewUnknownCall */
    private void find(Call call) throws RemoteException {
        call.hidden = !hasAccount(call.feature) || accounts == Accounts.STALE;
        // Telecom, Call.setHandle
        if (call.call.getCallProfile().getCallExtraInt(ImsCallProfile.EXTRA_OIR)
                != ImsCallProfile.OIR_PRESENTATION_NOT_RESTRICTED) {
            call.number = "";
        }
        if (accounts == Accounts.STALE) {
            Clock.add(null, call, () -> call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED),
                    0);
        }
        if (!call.hidden && TelephonyManager.EMERGENCY.equals(call.number)) {
            telecom.emergency = true;
        }
    }

    private final class CallListener extends ImsCall.Listener {
        private final Call mCall;

        CallListener(Call call) {
            mCall = call;
        }

        private void add(String event) {
            mCall.events.add(event);
        }

        @Override
        public void onCallInitiating(ImsCall call) {
            add("dialing");
        }

        @Override
        public void onCallProgressing(ImsCall call) {
            // ImsPhoneCall.isLocalTone
            add(call.getCallProfile().mMediaProfile.mAudioDirection == 0
                    ? "alerting, own tone" : "alerting");
        }

        @Override
        public void onCallStarted(ImsCall call) {
            add("active");
        }

        @Override
        public void onCallStartFailed(ImsCall call, ImsReasonInfo reason) {
            if (reason.getCode() == ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED) {
                if (mCall.events.contains("dialing")) sDialledTwice = true;
                if (reason.getExtraCode() == ImsReasonInfo.EXTRA_CODE_CALL_RETRY_EMERGENCY) {
                    ordinaryEmergencyDials++;
                }
            }
            add("failed " + reason.getCode() + " " + reason.getExtraCode());
        }

        @Override
        public void onCallTerminated(ImsCall call, ImsReasonInfo reason) {
            if (call.getCallSession().getState() == ImsCallSession.State.TERMINATING) {
                mCall.endsTwice = true;
            }
            add("ended " + reason.getCode());
        }

        @Override
        public void onCallHeld(ImsCall call) {
            add("held");
        }

        @Override
        public void onCallHoldFailed(ImsCall call, ImsReasonInfo reason) {
            mCall.holdFailure = reason.getCode();
            add("not held");
        }

        @Override
        public void onCallResumed(ImsCall call) {
            add("active again");
        }

        @Override
        public void onCallResumeFailed(ImsCall call, ImsReasonInfo reason) {
            add("not resumed");
        }

        @Override
        public void onCallUpdated(ImsCall call) {
            mCall.updates++;
        }

        @Override
        public void onCallUpdateFailed(ImsCall call, ImsReasonInfo reason) {
            add("not updated");
        }

        @Override
        public void onCallHoldReceived(ImsCall call) {
            add("held by other");
        }

        @Override
        public void onCallResumeReceived(ImsCall call) {
            add("resumed by other");
        }

        @Override
        public void onCallMergeFailed(ImsCall call, ImsReasonInfo reason) {
            add("not merged");
        }

        /** The other call ends or stays. */
        @Override
        public void onCallMerged(ImsCall call, ImsCall peer, boolean swap) {
            add("conference");
        }

        @Override
        public void onConferenceParticipantsStateChanged(ImsCall call,
                List<ConferenceParticipant> participants) {
            mCall.participants = participants.stream()
                    .map(each -> each.getHandle().toString()).sorted().toList();
        }

        @Override
        public void onMultipartyStateChanged(ImsCall call, boolean multiparty) {
            add("in a conference");
        }
    }

    private final class Base extends ContextWrapper {
        Base() {
            super(null);
        }

        @Override
        public Object getSystemService(String name) {
            return switch (name) {
                case "connectivity" -> connectivity;
                case "phone" -> telephony;
                case "telecom" -> telecom;
                case "carrier_config" -> configs;
                case "power" -> new PowerManager();
                default -> throw new AssertionError(name);
            };
        }

        @Override
        public String getSystemServiceName(Class<?> type) {
            if (type == ConnectivityManager.class) return "connectivity";
            if (type == TelephonyManager.class) return "phone";
            if (type == TelecomManager.class) return "telecom";
            if (type == CarrierConfigManager.class) return "carrier_config";
            if (type == PowerManager.class) return "power";
            throw new AssertionError(type);
        }

        @Override
        public Executor getMainExecutor() {
            return run -> Clock.add(null, run, run, 0);
        }

        @Override
        public Resources getResources() {
            return new Resources();
        }
    }
}
