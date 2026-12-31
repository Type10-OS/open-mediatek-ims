// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.content.Context;
import android.os.Bundle;
import android.telecom.TelecomManager;
import android.telephony.CarrierConfigManager;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsCallSessionListener;
import android.telephony.ims.SrvccCall;
import android.telephony.ims.feature.CapabilityChangeRequest;
import android.telephony.ims.feature.CapabilityChangeRequest.CapabilityPair;
import android.telephony.ims.feature.MmTelFeature;
import android.telephony.ims.stub.ImsCallSessionImplBase;
import android.telephony.ims.stub.ImsEcbmImplBase;
import android.telephony.ims.stub.ImsRegistrationImplBase;

import org.type10.mediatekims.radio.SlotLog;

import java.util.List;
import java.util.function.Consumer;

/**
 * Calling over IMS as Android sees it, for one slot: tells Android whether it is possible, and
 * decides which calls the service carries. Android offers calls only to a feature that is ready.
 *
 * Android calls it on binder threads.
 */
final class VoiceFeature extends MmTelFeature {
    private final TelephonyManager mTelephony;
    private final TelecomManager mTelecom;
    private final CarrierConfigManager mConfigs;
    private final int mSubId;
    private final Slot mSlot;
    private final SlotLog mLog;
    /**
     * Android keeps its listener in it. The only way to report the callback mode: Android 17
     * ignores the same events on its ordinary path.
     */
    private final ImsEcbmImplBase mCallbackMode = new ImsEcbmImplBase() {
        @Override
        public void exitEmergencyCallbackMode() {
            mSlot.leaveCallbackMode();
        }
    };
    /** Android's switch for calls over LTE. Null until Android has set it. */
    private volatile Boolean mVoiceOn;

    VoiceFeature(Context context, Slot slot, int subId, SlotLog log) {
        mTelephony = context.getSystemService(TelephonyManager.class);
        mTelecom = context.getSystemService(TelecomManager.class);
        mConfigs = context.getSystemService(CarrierConfigManager.class);
        mSubId = subId;
        mSlot = slot;
        mLog = log;
        setFeatureState(STATE_READY);
    }

    Boolean voiceSwitch() {
        return mVoiceOn;
    }

    /**
     * Tells Android whether calls are possible now. Only on the slot's handler, so that the last
     * report is always the current one.
     */
    void reportVoice() {
        boolean voice = mayCall();
        if (voice == queryCapabilityStatus().isCapable(MmTelCapabilities.CAPABILITY_TYPE_VOICE)) {
            return;
        }
        mLog.info("calls over LTE " + (voice ? "ready" : "not ready"));
        notifyCapabilitiesStatusChanged(new MmTelCapabilities(voice
                ? MmTelCapabilities.CAPABILITY_TYPE_VOICE
                : MmTelCapabilities.CAPABILITY_TYPE_NONE));
    }

    /** Android asks this before every call it could place over IMS. */
    @Override
    public int shouldProcessCall(String[] numbers) {
        for (String number : numbers) {
            if (isEmergency(number)) {
                boolean carry = mSlot.mayCallEmergency();
                mLog.info("EMERGENCY CALL, " + (carry ? "to be carried" : "left to Android"));
                mSlot.tellCalls(calls -> calls.onEmergencyCall(number));
                return carry ? PROCESS_CALL_IMS : PROCESS_CALL_CSFB;
            }
        }
        return mayCall() ? PROCESS_CALL_IMS : PROCESS_CALL_CSFB;
    }

    @Override
    public ImsEcbmImplBase getEcbm() {
        return mCallbackMode;
    }

    void reportCallbackMode(boolean on) {
        try {
            if (on) mCallbackMode.enteredEcbm();
            else mCallbackMode.exitedEcbm();
        } catch (RuntimeException e) {
            // The phone process has ended.
        }
    }

    @Override
    public ImsCallProfile createCallProfile(int callSessionType, int callType) {
        return new ImsCallProfile(callSessionType, ImsCallProfile.CALL_TYPE_VOICE);
    }

    @Override
    public ImsCallSessionImplBase createCallSession(ImsCallProfile profile) {
        return mSlot.calls().create(profile);
    }

    @Override
    public boolean queryCapabilityConfiguration(int capability, int radioTech) {
        return isVoiceOn() && isVoice(capability, radioTech);
    }

    @Override
    public void changeEnabledCapabilities(CapabilityChangeRequest request,
            CapabilityCallbackProxy callback) {
        Boolean voiceOn = mVoiceOn;
        for (CapabilityPair pair : request.getCapabilitiesToDisable()) {
            if (isVoice(pair.getCapability(), pair.getRadioTech())) voiceOn = false;
        }
        for (CapabilityPair pair : request.getCapabilitiesToEnable()) {
            if (isVoice(pair.getCapability(), pair.getRadioTech())) voiceOn = true;
        }
        mVoiceOn = voiceOn;
        mSlot.onVoiceSwitch();
    }

    private boolean isVoiceOn() {
        return !Boolean.FALSE.equals(mVoiceOn);
    }

    private static boolean isVoice(int capability, int radioTech) {
        return capability == MmTelCapabilities.CAPABILITY_TYPE_VOICE
                && radioTech == ImsRegistrationImplBase.REGISTRATION_TECH_LTE;
    }

    /** No calls are reported to Android: this radio service moves them itself. */
    @Override
    public void notifySrvccStarted(Consumer<List<SrvccCall>> consumer) {
        mSlot.tellCalls(Calls::onHandoverStarted);
    }

    @Override
    public void notifySrvccCompleted() {
        mSlot.tellCalls(calls -> calls.onHandoverCompleted(this));
    }

    @Override
    public void notifySrvccFailed() {
        mSlot.tellCalls(Calls::onHandoverFailed);
    }

    @Override
    public void notifySrvccCanceled() {
        mSlot.tellCalls(Calls::onHandoverFailed);
    }

    /** Android listens from now on. */
    @Override
    public void onFeatureReady() {
        mSlot.onFeatureReady();
    }

    @Override
    public void onFeatureRemoved() {
        mSlot.stop();
    }

    // Used by Slot and Calls.

    /** Whether Android places calls over LTE. */
    boolean mayCall() {
        return mSlot.isRegistered() && isVoiceOn();
    }

    boolean hasSim() {
        return mSlot.hasSim();
    }

    /** On any failure the answer is yes: such a call is never hung up by itself. */
    boolean isEmergency(String number) {
        try {
            return mTelephony.isEmergencyNumber(number);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * Whether Android has an emergency call, also one on its ordinary path, about which it need not
     * have asked here. On any failure the answer is yes.
     */
    boolean isInEmergencyCall() {
        try {
            return mTelecom.isInEmergencyCall();
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * Whether Android holds the calls of this operator to dial an emergency call, and does not end
     * them. On any failure the answer is no.
     */
    boolean holdsForEmergencyCall() {
        String key = CarrierConfigManager.KEY_ALLOW_HOLD_CALL_DURING_EMERGENCY_BOOL;
        try {
            return mConfigs.getConfigForSubId(mSubId, key).getBoolean(key);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Whether Telecom has the emergency call with this number. Of another number, yes. */
    boolean isShown(String number) {
        return !isEmergency(number) || isInEmergencyCall();
    }

    /**
     * Shows a call to Android. False if Android does not take it.
     *
     * @param unknown for a call that goes on, and does not ring
     */
    boolean announce(ImsCallSessionImplBase call, int id, boolean unknown) {
        Bundle extras = new Bundle();
        extras.putBoolean(EXTRA_IS_UNKNOWN_CALL, unknown);
        try {
            ImsCallSessionListener listener = notifyIncomingCall(call, String.valueOf(id), extras);
            if (listener == null) return false;
            call.setListener(listener);
            return true;
        } catch (RuntimeException e) {
            // Android does not listen yet, or the phone process has ended.
            return false;
        }
    }
}
