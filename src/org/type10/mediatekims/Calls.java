// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Handler;
import android.telephony.TelephonyManager;
import android.telephony.emergency.EmergencyNumber;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;

import org.type10.mediatekims.radio.CallInfo;
import org.type10.mediatekims.radio.CallInfo.Event;
import org.type10.mediatekims.radio.Radio;
import org.type10.mediatekims.radio.SlotLog;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The voice calls of one SIM slot: which call an event of the modem belongs to, whether there is
 * room for another one, the order of requests, and the move of all calls to 3G. The modem does the
 * signalling, the network and the voice. An emergency call goes before all others.
 *
 * All state belongs to the handler's thread.
 */
final class Calls {
    private static final int MAX_CALLS = 2;
    private static final long HANDOVER_MS = 20_000;
    private static final int NO_ID = -1;

    private final Handler mHandler;
    private final SlotLog mLog;
    private final Radio mRadio;
    private final VoiceFeature mFeature;
    /** The feature through which Android can show a call that it does not know. */
    private final Supplier<VoiceFeature> mDisplay;
    private final List<Call> mCalls = new ArrayList<>();
    /** The calls of all slots. */
    private final List<Call> mAllCalls;
    private final Conference mConference;
    /** Hold and resume requests, the open one first: the radio service refuses a second one. */
    private final ArrayDeque<Runnable> mControls = new ArrayDeque<>();
    private final Runnable mHandoverTimeout = () -> endHandover("no result");

    /** The call that waits for its id. An emergency call stays here until the network answers. */
    private Call mDialing;
    /** Calls that have failed without an id, and for which one can still come. */
    private int mLateIds;
    /**
     * An emergency call has failed so, since the modem has started: its id can still come, and no
     * late one is hung up.
     */
    private boolean mLateEmergency;
    /** Ids of calls that are over for the service, but that the modem can still have. Or NO_ID. */
    private final Set<Integer> mUnended = new HashSet<>();
    /** The number of the last emergency call until the network answers a call, or null. */
    private String mUnanswered;
    /** Calls are moving to 3G. Only while there are calls. */
    private boolean mHandover;
    /** What waits for the end of an emergency call here, or null. */
    private Runnable mAfterEmergency;

    Calls(Handler handler, SlotLog log, Radio radio, VoiceFeature feature,
            Supplier<VoiceFeature> display, List<Call> allCalls) {
        mHandler = handler;
        mLog = log;
        mRadio = radio;
        mFeature = feature;
        mDisplay = display;
        mAllCalls = allCalls;
        mConference = new Conference(this, handler, log, radio);
    }

    /** On any thread. */
    Call create(ImsCallProfile profile) {
        return new Call(this, mHandler, mLog, mRadio, profile, false);
    }

    /**
     * Android is about to dial an emergency call, here or on its ordinary path. The next id can be
     * that call's: another one that still waits for its own must not take it, and hang it up.
     */
    void onEmergencyCall(String number) {
        mUnanswered = number;
        // Until a merge is over, Android ends none of its calls to make room.
        for (Call call : List.copyOf(mAllCalls)) call.finishMerge();
        if (mDialing == null || !mDialing.isEmergency() || mDialing.isHungUp()) expectNoId();
        for (Call call : mCalls) call.hurry();
    }

    void onHandoverStarted() {
        mLog.info("move to 3G started");
        beginHandover();
    }

    /**
     * Android has moved the calls of that feature to the ordinary path. The modem still ends the calls of this service:
     * not news.
     */
    void onHandoverCompleted(VoiceFeature feature) {
        mLog.info("MOVED TO 3G, " + mCalls.size() + " calls");
        mConference.finish();
        for (Call call : List.copyOf(mCalls)) call.onMoved(feature);
        // What there is under these ids is Android's now.
        mUnended.clear();
    }

    /** The calls stay on IMS. */
    void onHandoverFailed() {
        for (Call call : mCalls) call.setLeftIms(false);
        endHandover("failed");
    }

    // Events of the modem.

    void onCallInfo(CallInfo info) {
        Call call = find(info.id);
        boolean begins = info.event == Event.ID_ASSIGNED
                || info.event == Event.INCOMING && info.overIms;
        // From now on the id is free, or that of another call.
        if (begins || info.event == Event.INCOMING || info.event == Event.ENDED) {
            mUnended.remove(info.id);
        }
        // Of an emergency call whose id was not reported, or came while there was no connection.
        boolean late = (info.event == Event.ALERTING || info.event == Event.ACTIVE)
                && !info.hostsConference && (mUnanswered != null || mLateEmergency);
        if (call != null && (begins && isFree(call) || late && call.isHeldBack())) {
            // The modem gives a free id to the next call at once, also to one of Android's ordinary
            // path: the old call is over, and a request for it would reach the new one.
            call.reportEnd();
            call = null;
        }
        if (call != null) {
            call.onEvent(info);
        } else if (info.event == Event.ID_ASSIGNED && info.hostsConference) {
            mConference.onHost(info.id);
        } else if (info.event == Event.INCOMING && begins) {
            onIncoming(info);
        } else if (begins) {
            onId(info);
        } else if (late) {
            adopt(info).onEvent(info);
        } else {
            mLog.info("call " + info.id + " is not ours");
        }
    }

    /** Whether the modem can give the id of this call to another one. */
    private boolean isFree(Call call) {
        return call.isOver() || call.isIdFree() || mDialing != null && mDialing != call;
    }

    private void onId(CallInfo info) {
        if (mDialing != null && mDialing.isEmergency()) {
            // An earlier id was that of a call dialled before.
            mDialing.onId(info.id);
            return;
        }
        if (mLateIds == 0) {
            Call call = mDialing;
            mDialing = null;
            if (call != null) call.onId(info.id);
            else adopt(info);
            return;
        }
        mLateIds--;
        // Android has forgotten the call, and may have dialled another one on its ordinary path: in
        // an emergency, or without a registration. It need not have asked this service.
        if (mLateEmergency || isInEmergencyCall() || !mFeature.mayCall()) {
            adopt(info);
        } else {
            mLog.info("call " + info.id + " GOT ITS ID TOO LATE");
            onNoEnd(info.id);
            mRadio.hangUp(info.id, error -> { });
        }
    }

    /**
     * Shows Android a call of another path, perhaps an emergency call. Its events come here
     * only while the radio service still counts a call as an IMS call, such as one that never got an id.
     * Then it hides every call from Android's ordinary path, and Android gives up what it has
     * dialled there.
     */
    private Call adopt(CallInfo info) {
        mLog.info("call " + info.id + " IS HIDDEN FROM ANDROID");
        // Android joins a call with the one it has dialled to the same number, on any slot. That
        // must not be another call that goes on.
        String number = mAllCalls.stream().anyMatch(Call::isEmergency) ? ""
                : mUnanswered != null ? mUnanswered : info.number;
        Call call = create(new ImsCallProfile(ImsCallProfile.SERVICE_TYPE_NORMAL,
                ImsCallProfile.CALL_TYPE_VOICE));
        // One that is certainly not ends like any other, so that nobody hangs up a later call with
        // the same id.
        boolean emergency = mUnanswered != null || isInEmergencyCallBut(call)
                || mFeature.isEmergency(number);
        add(call);
        call.adopt(info.id, number, emergency);
        return call;
    }

    /** A conference that the modem has made of several calls: a call of its own. */
    Call addHost(int id) {
        Call host = create(new ImsCallProfile(ImsCallProfile.SERVICE_TYPE_NORMAL,
                ImsCallProfile.CALL_TYPE_VOICE));
        add(host);
        host.host(id);
        return host;
    }

    private void onIncoming(CallInfo info) {
        boolean room = mayRing();
        Call call = new Call(this, mHandler, mLog, mRadio, incomingProfile(info), true);
        add(call);
        call.onId(info.id);
        if (!room || !mFeature.announce(call, info.id, false)) {
            mLog.info("call " + info.id + " not taken by Android");
            call.hangUp(ImsReasonInfo.CODE_USER_IGNORE);
        }
    }

    private static ImsCallProfile incomingProfile(CallInfo info) {
        ImsCallProfile profile = new ImsCallProfile(ImsCallProfile.SERVICE_TYPE_NORMAL,
                ImsCallProfile.CALL_TYPE_VOICE);
        profile.setCallExtra(ImsCallProfile.EXTRA_OI, info.number);
        profile.setCallExtraInt(ImsCallProfile.EXTRA_OIR, info.number.isEmpty()
                ? ImsCallProfile.OIR_PRESENTATION_RESTRICTED
                : ImsCallProfile.OIR_PRESENTATION_NOT_RESTRICTED);
        profile.setCallerNumberVerificationStatus(info.verification);
        return profile;
    }

    /** The network has answered the INVITE of a call. */
    void onSipAnswer(int id, int code) {
        Call call = find(id);
        if (call != null) call.onSipAnswer(code);
    }

    void onOtherConference(int id) {
        Call call = find(id);
        if (call != null) call.onOtherConference();
    }

    /**
     * On 2G or 3G a call is Android's. The radio service reports a completed move to Android, which
     * takes the call over. The wait for that has a limit, because this side may never get an end.
     */
    void onCallNetwork(boolean ims, int type) {
        for (Call call : mCalls) {
            call.setLeftIms(!ims);
            if (type != TelephonyManager.NETWORK_TYPE_UNKNOWN) call.onNetwork(type);
        }
        if (ims) endHandover("back on IMS");
        else beginHandover();
    }

    void onCodec(int quality) {
        for (Call call : mCalls) {
            if (!call.isHeld() && !call.isRinging()) call.onCodec(quality);
        }
    }

    /** The modem has no calls with the radio off. */
    void onRadioOff() {
        endAll(ImsReasonInfo.CODE_RADIO_OFF);
        mUnended.clear();
    }

    /** The radio service is gone, and the modem's calls with it. */
    void onRadioLost() {
        // After a fault of this service the modem goes on, and gives the id to nobody.
        if (mDialing != null || mLateIds > 0) onNoEnd(NO_ID);
        endAll(ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE);
        mControls.clear();
        mConference.onRadioLost();
    }

    /**
     * Hangs up in the modem what would go on there unseen, but no emergency call. An id whose end
     * the modem has reported can be another call's by now.
     */
    void hangUpAll() {
        mConference.finish();
        for (Call call : List.copyOf(mCalls)) {
            if (call.isOver() || call.isEmergency()) continue;
            call.hangUp(ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE);
        }
    }

    /** @param previous the calls of the same slot before Android has created a new feature */
    void follow(Calls previous) {
        mLateEmergency = previous.mLateEmergency;
        mUnended.addAll(previous.mUnended);
        mUnanswered = previous.mUnanswered;
    }

    /** Runs it at once, or after the end of an emergency call of this slot. */
    void afterEmergencyCall(Runnable then) {
        if (mCalls.stream().anyMatch(Call::isEmergency)) mAfterEmergency = then;
        else then.run();
    }

    /** It can have shown calls of any slot. */
    void onFeatureRemoved() {
        for (Call call : List.copyOf(mAllCalls)) call.onFeatureRemoved(mFeature);
    }

    /** It can show calls of any slot, also those that began before it. */
    void onFeatureReady() {
        for (Call call : List.copyOf(mAllCalls)) call.onFeatureReady();
    }

    /** The modem has no calls any more, and none that could still get an id. */
    void endAll(int reason) {
        mConference.finish();
        for (Call call : List.copyOf(mCalls)) call.end(reason);
        expectNoId();
    }

    /**
     * The modem may have started anew, without its calls. An emergency call that the network has
     * answered is left to the modem and the user; for an earlier one Android is still able to dial.
     */
    void onNetworksReset() {
        for (Call call : mCalls) call.onModemReset();
        mConference.finish();
        for (Call call : List.copyOf(mCalls)) {
            if (!call.isEmergency() || !call.hasBegun()) {
                call.end(ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE);
            }
        }
        expectNoId();
        mLateEmergency = false;
        mUnended.clear();
    }

    /**
     * Whether another incoming call can be shown. Not while another slot has a call, nor during an
     * emergency call.
     */
    boolean mayRing() {
        return mCalls.size() < MAX_CALLS && mCalls.containsAll(mAllCalls) && !isInEmergencyCall();
    }

    /** On either slot, and on Android's ordinary path. */
    boolean isInEmergencyCall() {
        return mAllCalls.stream().anyMatch(Call::isEmergency) || mFeature.isInEmergencyCall();
    }

    /**
     * Whether there can be another emergency call than this one. Telecom counts all that Android
     * has dialled, but this one too.
     */
    boolean isInEmergencyCallBut(Call call) {
        return mLateEmergency || (call.isEmergency()
                ? mUnanswered != null
                        || mAllCalls.stream().anyMatch(each -> each != call && each.isEmergency())
                : isInEmergencyCall());
    }

    private Call find(int id) {
        for (Call call : mCalls) {
            if (call.id() == id) return call;
        }
        return null;
    }

    private void beginHandover() {
        if (mCalls.isEmpty()) return;
        mHandover = true;
        mHandler.removeCallbacks(mHandoverTimeout);
        mHandler.postDelayed(mHandoverTimeout, HANDOVER_MS);
        mConference.finish();
    }

    private void stopHandover() {
        mHandover = false;
        mHandler.removeCallbacks(mHandoverTimeout);
    }

    private void endHandover(String why) {
        if (!mHandover) return;
        mLog.info("move to 3G: " + why);
        stopHandover();
        for (Call call : List.copyOf(mCalls)) call.onNotMoved();
    }

    /** For dumpsys. */
    @Override
    public String toString() {
        return mCalls.toString();
    }

    // Used by Call, from here on the handler's thread.

    /** On any thread. */
    VoiceFeature feature() {
        return mFeature;
    }

    VoiceFeature display() {
        return mDisplay.get();
    }

    Conference conference() {
        return mConference;
    }

    List<Call> all() {
        return List.copyOf(mCalls);
    }

    /** Lets the modem dial a new call, or hands it back to Android. */
    void dial(Call call, String number, ImsCallProfile profile) {
        boolean asEmergency = profile.getServiceType() == ImsCallProfile.SERVICE_TYPE_EMERGENCY;
        if (asEmergency && profile.isEmergencyCallTesting()) {
            // The vendor's library drops the mark, and the modem would dial.
            mLog.info("TEST OF AN EMERGENCY NUMBER, refused");
            call.end(ImsReasonInfo.CODE_LOCAL_CALL_DECLINE);
            return;
        }
        if (asEmergency && !mFeature.hasSim() && profile.getEmergencyCallRouting()
                == EmergencyNumber.EMERGENCY_CALL_ROUTING_UNKNOWN) {
            // The radio service would have the modem dial an ordinary call, which needs a SIM.
            profile.setEmergencyCallRouting(EmergencyNumber.EMERGENCY_CALL_ROUTING_EMERGENCY);
        }
        // Android dials an emergency number that the operator does not list as an ordinary call.
        boolean emergency = asEmergency || mFeature.isEmergency(number);
        if (emergency) expectNoId();
        if (!asEmergency && (!mFeature.mayCall() || !isPhoneNumber(profile))) {
            call.leaveToAndroid(emergency ? ImsReasonInfo.EXTRA_CODE_CALL_RETRY_EMERGENCY
                    : ImsReasonInfo.EXTRA_CODE_CALL_RETRY_NORMAL);
        } else if (!emergency && (mDialing != null || mCalls.size() >= MAX_CALLS)) {
            call.end(ImsReasonInfo.CODE_LOCAL_CALL_EXCEEDED);
        } else {
            // The id of the emergency call that failed can come before the answer to this request.
            if (mLateEmergency && mLateIds == 0) mLateIds = 1;
            add(call);
            mDialing = call;
            call.dial(number, profile, emergency);
        }
    }

    /** False for a code to the network, such as USSD. */
    private static boolean isPhoneNumber(ImsCallProfile profile) {
        return profile.getCallExtraInt(ImsCallProfile.EXTRA_DIALSTRING,
                ImsCallProfile.DIALSTRING_NORMAL) == ImsCallProfile.DIALSTRING_NORMAL;
    }

    private void expectNoId() {
        mDialing = null;
        mLateIds = 0;
    }

    /** The modem has the request. It gives the id right after this. */
    void onDialled() {
        mLateIds = 0;
    }

    /** The call fails for want of an id. */
    void onNoId(Call call) {
        if (mDialing != call) return;
        mLateIds++;
        if (call.isEmergency()) mLateEmergency = true;
    }

    /** The call ends without news of that from the modem. */
    void onNoEnd(int id) {
        mUnended.add(id);
    }

    boolean isUnended(int id) {
        return mUnended.contains(id);
    }

    /** Whether the modem can have a call that is over here, or has failed for want of an id. */
    boolean hasUnended() {
        return !mUnended.isEmpty() || mLateIds > 0;
    }

    /** An emergency call has ended for Android before the network has answered. */
    void onUnanswered(String number) {
        mUnanswered = number;
    }

    /** The network has answered: the call has its own id. */
    void onBegun(Call call) {
        mUnanswered = null;
        if (mDialing == call) mDialing = null;
    }

    boolean isMoving() {
        return mHandover;
    }

    boolean isRinging() {
        return mCalls.stream().anyMatch(Call::isRinging);
    }

    private void add(Call call) {
        mCalls.add(call);
        mAllCalls.add(call);
    }

    void remove(Call call) {
        mAllCalls.remove(call);
        if (mDialing == call) mDialing = null;
        mConference.onRemoved(call);
        if (mCalls.remove(call) && mCalls.isEmpty()) stopHandover();
        if (mAfterEmergency != null) {
            Runnable then = mAfterEmergency;
            mAfterEmergency = null;
            mHandler.post(() -> afterEmergencyCall(then));
        }
    }

    /** Runs the request once those before it are finished. It ends with {@link #nextControl}. */
    void queueControl(Runnable request) {
        mControls.add(request);
        if (mControls.size() == 1) request.run();
    }

    void nextControl() {
        mControls.poll();
        if (!mControls.isEmpty()) mControls.peek().run();
    }
}
