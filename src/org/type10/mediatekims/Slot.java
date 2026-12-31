// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsConferenceState;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.stub.ImsRegistrationImplBase;

import org.type10.mediatekims.radio.CallInfo;
import org.type10.mediatekims.radio.Radio;
import org.type10.mediatekims.radio.SlotLog;

import java.io.PrintWriter;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One SIM slot: follows the connection to its radio service, the registration and the radio power.
 * The modem registers by itself, once VoLTE is switched on and the IMS network is connected.
 *
 * All state belongs to the handler's thread.
 */
final class Slot implements Radio.Listener {
    /** From one start after a fault to the next one. */
    private static final long RESTART_MS = 60_000;

    /** Every event and request of the slot runs here, so that a fault does not end the process. */
    private final Handler mHandler = new Handler(Looper.getMainLooper()) {
        @Override
        public void dispatchMessage(Message message) {
            try {
                super.dispatchMessage(message);
            } catch (RuntimeException e) {
                onFault(e);
            }
        }
    };
    private final int mIndex;
    /** Of the phone, by number. */
    private final Map<Integer, Slot> mSlots;
    private final SlotLog mLog;
    private final ImsRegistrationImplBase mRegistration;
    /** Null for a slot without a SIM: Android would report the power of any such slot. */
    private final TelephonyManager mTelephony;
    private final Radio mRadio;
    private final Bearers mBearers;
    private final VoiceFeature mFeature;
    private final Calls mCalls;
    private final PowerCallback mPowerCallback = new PowerCallback();

    private volatile boolean mRegistered;
    /** The VoLTE switch as sent to the modem. Null if it is not sent yet, or was not taken. */
    private Boolean mVoiceSent;
    /** Last radio power state, or -1 before the first report after connecting. */
    private int mPower = -1;
    /** No start after a fault before this time. */
    private long mNextRestart;
    /** Android has removed the feature. */
    private boolean mStopped;
    /** The radio service is free for the next object of this slot. */
    private boolean mReleased;
    /** That object, which waits for it. */
    private Slot mNext;
    /** The earlier object of this slot, until it is released. */
    private Slot mPrevious;

    /**
     * @param slots all slots by number, each with its last object
     * @param allCalls the calls of all slots, on the handler's thread
     */
    Slot(Context context, int index, int subId, ImsRegistrationImplBase registration,
            Map<Integer, Slot> slots, List<Call> allCalls) {
        mIndex = index;
        mSlots = slots;
        mLog = new SlotLog(index);
        mRegistration = registration;
        mTelephony = SubscriptionManager.isValidSubscriptionId(subId)
                ? context.getSystemService(TelephonyManager.class).createForSubscriptionId(subId)
                : null;
        mRadio = new Radio(context, mHandler, index, mLog);
        mBearers = new Bearers(context, mHandler, mLog, subId, mRadio);
        mFeature = new VoiceFeature(context, this, subId, mLog);
        mCalls = new Calls(mHandler, mLog, mRadio, mFeature, this::display, allCalls);
    }

    // On any thread.

    VoiceFeature feature() {
        return mFeature;
    }

    Calls calls() {
        return mCalls;
    }

    boolean isRegistered() {
        return mRegistered;
    }

    boolean hasSim() {
        return mTelephony != null;
    }

    /** Without regard to the registration, the VoLTE switch and the SIM. */
    boolean mayCallEmergency() {
        return mRadio.isConnected();
    }

    void onVoiceSwitch() {
        mHandler.post(() -> {
            sendVoiceSwitch();
            mFeature.reportVoice();
        });
    }

    /**
     * Android wants to leave the callback mode, and dials an ordinary call only after the report
     * that this is done. The radio service refuses the request if the modem is not in that mode.
     */
    void leaveCallbackMode() {
        mHandler.post(() -> mRadio.leaveCallbackMode(error -> onCallbackMode(false)));
    }

    /**
     * Connects, so that the modem can register, and carry an emergency call without a SIM.
     *
     * @param previous the object that this one replaces, or null
     */
    void start(Slot previous) {
        // Android has done so by now, but without it this slot would wait for ever.
        if (previous != null) previous.stop();
        mHandler.post(() -> {
            mPrevious = previous;
            if (previous == null || previous.mReleased) connect();
            else previous.mNext = this;
        });
    }

    /** Also those of an emergency call that has outlived its feature. */
    void tellCalls(Consumer<Calls> event) {
        mHandler.post(() -> forCalls(event));
    }

    /**
     * Hangs up, and leaves the modem as it is otherwise. An emergency call goes on, and keeps the
     * callbacks and the networks until its end.
     */
    void stop() {
        mHandler.post(() -> {
            if (mStopped) return;
            mStopped = true;
            mLog.info("stopped");
            mCalls.onFeatureRemoved();
            mCalls.hangUpAll();
        });
        // By itself: whatever happens above, the next slot needs the radio service.
        mHandler.post(() -> {
            if (mPrevious == null) mCalls.afterEmergencyCall(this::release);
        });
    }

    void onFeatureReady() {
        mHandler.post(mCalls::onFeatureReady);
    }

    // From here on the handler's thread.

    /** Android has phone accounts for the slots with a SIM, or for the first one without any. */
    private VoiceFeature display() {
        Slot here = mSlots.get(mIndex);
        if (here.mTelephony != null) return here.mFeature;
        return mSlots.values().stream().filter(slot -> slot.mTelephony != null).findFirst()
                .orElse(mSlots.getOrDefault(0, here)).mFeature;
    }

    private void forCalls(Consumer<Calls> event) {
        for (Slot slot = this; slot != null; slot = slot.mPrevious) event.accept(slot.mCalls);
    }

    private void connect() {
        if (mPrevious != null) mCalls.follow(mPrevious.mCalls);
        mPrevious = null;
        if (mStopped) release();
        else mRadio.start(this);
    }

    private void release() {
        mReleased = true;
        if (mNext != null) mNext.mHandler.post(mNext::connect);
        mRadio.stop();
        endConnection();
    }

    @Override
    public void onConnected() {
        mLog.info("connected to the radio service");
        sendVoiceSwitch();
        // Reports the current state at once.
        mPower = -1;
        if (mTelephony != null) {
            mTelephony.registerTelephonyCallback(mHandler::post, mPowerCallback);
        }
    }

    /** Until Android has asked for calls over LTE or against them, the modem is left as it is. */
    private void sendVoiceSwitch() {
        Boolean on = mFeature.voiceSwitch();
        if (on == null || on.equals(mVoiceSent) || !mRadio.isConnected()) return;
        if (!on && mCalls.isInEmergencyCall()) {
            // Android repeats its request from time to time.
            mLog.info("VoLTE stays on during an emergency call");
            return;
        }
        mVoiceSent = on;
        mRadio.switchVoice(on, error -> {
            if (error != 0) mVoiceSent = null;
        });
    }

    @Override
    public void onLost() {
        mLog.info("connection to the radio service ended");
        endConnection();
    }

    /** The modem's calls, registration and networks no longer belong to this service. */
    private void endConnection() {
        mVoiceSent = null;
        if (mTelephony != null) mTelephony.unregisterTelephonyCallback(mPowerCallback);
        mCalls.onRadioLost();
        setRegistered(false);
        mBearers.releaseAll();
    }

    /**
     * The state of the slot is no longer certain: calls could go on unseen. So it starts anew, but
     * not again and again, and not while this could disturb an emergency call on whatever path.
     */
    private void onFault(RuntimeException fault) {
        logFault(fault);
        long now = SystemClock.elapsedRealtime();
        if (now < mNextRestart || mCalls.isInEmergencyCall()) return;
        mNextRestart = now + RESTART_MS;
        mHandler.post(() -> {
            mLog.info("STARTS ANEW");
            mCalls.hangUpAll();
        });
        // By itself: another fault above must not leave the slot as it is.
        mHandler.post(() -> {
            // One that Android had asked for before the fault.
            if (!mCalls.isInEmergencyCall()) mRadio.reconnect();
        });
    }

    /** Without the messages of the exceptions: they can quote a phone number. */
    private void logFault(Throwable fault) {
        StringBuilder text = new StringBuilder("FAULT");
        for (Throwable cause = fault; cause != null; cause = cause.getCause()) {
            text.append(' ').append(cause.getClass().getName());
            for (StackTraceElement line : cause.getStackTrace()) text.append("\n  ").append(line);
        }
        mLog.error(text.toString());
    }

    void dump(PrintWriter out) {
        out.println("slot " + mIndex);
        mRadio.dump(out);
        out.println("  radio power: " + mPower);
        out.println("  VoLTE switch: " + mFeature.voiceSwitch() + ", in the modem: " + mVoiceSent);
        out.println("  registered: " + mRegistered);
        out.println("  networks: " + mBearers);
        out.println("  calls: " + mCalls);
        mLog.dump(out);
        if (mPrevious != null) mPrevious.dump(out);
    }

    private void onPower(int state) {
        if (!mRadio.isConnected() || state == mPower) return;
        boolean first = mPower == -1;
        mPower = state;
        mLog.info("radio power " + state);
        if (state != TelephonyManager.RADIO_POWER_ON) {
            mCalls.onRadioOff();
            return;
        }
        // The modem may have refused it with the radio off. Not now if Android has switched
        // the radio on to dial an emergency call.
        if (!mCalls.isInEmergencyCall()) sendVoiceSwitch();
        if (!first) mRadio.askForNetworks();
    }

    @Override
    public void onRegistration(boolean registered) {
        setRegistered(registered);
    }

    private void setRegistered(boolean registered) {
        if (registered == mRegistered) return;
        mRegistered = registered;
        mLog.info(registered ? "REGISTERED" : "NOT REGISTERED");
        if (registered) {
            mRegistration.onRegistered(ImsRegistrationImplBase.REGISTRATION_TECH_LTE);
        } else {
            mRegistration.onDeregistered(new ImsReasonInfo(ImsReasonInfo.CODE_UNSPECIFIED, 0));
        }
        mFeature.reportVoice();
    }

    @Override
    public void onNetworkWanted(int id, boolean up, String name) {
        mBearers.onWanted(id, up, name);
    }

    @Override
    public void onNetworksReset() {
        mBearers.releaseAll();
        setRegistered(false);
        mCalls.onNetworksReset();
        mRadio.askForNetworks();
    }

    /**
     * The network delivers calls here as long as the modem is registered, also with VoLTE switched
     * off. A call of Android's ordinary path cannot be refused here, but waits for the answer too.
     * Only during an emergency call: Android cannot dial that one again while another call rings.
     */
    @Override
    public void onIncomingNotice(int id, int sequence, boolean overIms) {
        boolean allow = overIms ? mRegistered && mCalls.mayRing() : !mCalls.isInEmergencyCall();
        mLog.info(allow ? "incoming call allowed" : "incoming call refused");
        mRadio.answerNotice(id, sequence, allow);
    }

    @Override
    public void onCallInfo(CallInfo call) {
        mCalls.onCallInfo(call);
    }

    @Override
    public void onSipAnswer(int id, int code) {
        mCalls.onSipAnswer(id, code);
    }

    @Override
    public void onMergeResult(int id, boolean joined) {
        mCalls.conference().onResult(id, joined);
    }

    @Override
    public void onParticipants(ImsConferenceState participants) {
        mCalls.conference().onParticipants(participants);
    }

    @Override
    public void onOtherConference(int id) {
        mCalls.onOtherConference(id);
    }

    @Override
    public void onCallNetwork(boolean ims, int type) {
        mCalls.onCallNetwork(ims, type);
    }

    @Override
    public void onCodec(int quality) {
        mCalls.onCodec(quality);
    }

    @Override
    public void onCallbackMode(boolean on) {
        mFeature.reportCallbackMode(on);
    }

    private final class PowerCallback extends TelephonyCallback
            implements TelephonyCallback.RadioPowerStateListener {
        @Override
        public void onRadioPowerStateChanged(int state) {
            onPower(state);
        }
    }
}
