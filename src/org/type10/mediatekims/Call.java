// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.RemoteException;
import android.os.SystemClock;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsCallSessionListener;
import android.telephony.ims.ImsConferenceState;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.ImsStreamMediaProfile;
import android.telephony.ims.stub.ImsCallSessionImplBase;

import org.type10.mediatekims.radio.CallInfo;
import org.type10.mediatekims.radio.CallInfo.Event;
import org.type10.mediatekims.radio.Radio;
import org.type10.mediatekims.radio.SlotLog;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * One call: passes Android's requests to the radio service, and the modem's events to Android.
 *
 * Android calls the public methods on binder threads. All other methods and the state belong to the
 * handler's thread.
 */
final class Call extends ImsCallSessionImplBase {
    /** For the modem to give a new call its id. */
    private static final long ANSWER_MS = 5000;
    /**
     * For the end of an ordinary call. Telecom may be making room for an emergency call, which it
     * does not count yet, and gives that one up after 5 s.
     */
    private static final long END_MS = 3000;
    private static final long HOLD_MS = 10_000;
    /** For the hold of an emergency call. A second one may wait, but if it fails, this one ends. */
    private static final long EMERGENCY_HOLD_MS = 3000;
    /**
     * For the id of an emergency call. Too short, and it is dialled twice; too long, and the user
     * waits. Without an answer to the request it ends after 5 s.
     */
    private static final long EMERGENCY_ID_MS = 10_000;
    /** For the end of a call, or the hold of an ordinary one, for which an emergency call waits. */
    private static final long URGENT_MS = 1000;
    private static final long REFUSE_MS = 200;
    static final long HANG_UP_AGAIN_MS = 500;
    /** For the modem to resume a call by itself after a merge that has failed. */
    private static final long RESUME_MS = 500;
    /** For Android to take a call that it is shown. Until then a hang-up is not the user's. */
    static final long SHOW_MS = 1000;
    private static final long MAX_SHOW_MS = 4000;

    private static final int SIP_RINGING = 180, SIP_OK = 200;

    private final Calls mCalls;
    private final Handler mHandler;
    private final SlotLog mLog;
    private final Radio mRadio;
    private final boolean mIncoming;
    private final Runnable mTimeout = this::onTimeout;
    private final Runnable mShow = this::show;
    private final Runnable mResumeAgain = this::resumeAgain;

    /** Android may be reading it on another thread: a change makes a new one. */
    private volatile ImsCallProfile mProfile;
    private volatile ImsCallSessionListener mListener;
    private volatile int mState = State.IDLE;
    private volatile int mId = -1;
    /** Dialled as an emergency call, or to an emergency number. */
    private boolean mEmergency;
    /**
     * Android has been told that the call has begun, and does not dial it again. For an emergency
     * call only once the network answers: until then Android can still dial on its ordinary path.
     */
    private boolean mBegun;
    /** The feature through which Android knows the call. */
    private VoiceFeature mFeature;
    /** Android does not know this emergency call, or has not taken it yet. */
    private boolean mDetached;
    /** Android has hung up such a call by itself. */
    private boolean mRefused;
    /** When it was shown last, and how long after that it is shown again. */
    private long mShownAt;
    private long mShowDelay = SHOW_MS;
    /** Of an outgoing call. */
    private String mNumber;
    private boolean mAnswered;
    private boolean mHeld;
    /** As Android knows it. Different only during a merge, and for a moment after it. */
    private boolean mShownHeld;
    /** A key of this call is pressed. */
    private boolean mKeyDown;
    /** The event that an open request waits for: HELD or ACTIVE, else null. */
    private Event mAsked;
    /** Why the user or Android has ended the call, else 0. */
    private int mHangUpReason;
    /** Why the network does not connect the call, else 0. */
    private int mSipCode;
    /** Of an emergency call: another one has begun after it, and may wait for its end. */
    private boolean mIsWaitedFor;
    /** The modem carries the call over 2G or 3G. */
    private boolean mLeftIms;
    /** A conference. Android asks for it on binder threads. */
    private volatile boolean mMultiparty;
    /** Before this time, Android still handles a merge, and could miss the end of the call. */
    private long mReadyAt;
    /** The call has ended, but Android is not told before that time. */
    private boolean mGone;
    /** An end that may turn out to be a move to 3G, or that Android must not learn of yet. */
    private ImsReasonInfo mHeldBack;
    /** The modem may have started anew, without the call. */
    private boolean mMayBeGone;

    Call(Calls calls, Handler handler, SlotLog log, Radio radio, ImsCallProfile profile,
            boolean incoming) {
        mCalls = calls;
        mHandler = handler;
        mLog = log;
        mRadio = radio;
        mIncoming = incoming;
        mBegun = incoming;
        mFeature = calls.feature();
        // The modem need not name the network of an incoming call.
        profile.setCallExtraInt(ImsCallProfile.EXTRA_CALL_NETWORK_TYPE,
                TelephonyManager.NETWORK_TYPE_LTE);
        mProfile = profile;
    }

    @Override
    public void setListener(ImsCallSessionListener listener) {
        mListener = listener;
    }

    @Override
    public String getCallId() {
        return mId < 0 ? null : String.valueOf(mId);
    }

    @Override
    public ImsCallProfile getCallProfile() {
        return mProfile;
    }

    @Override
    public ImsCallProfile getLocalCallProfile() {
        return mProfile;
    }

    @Override
    public ImsCallProfile getRemoteCallProfile() {
        return mProfile;
    }

    @Override
    public int getState() {
        return mState;
    }

    @Override
    public boolean isInCall() {
        return mState == State.ESTABLISHED;
    }

    @Override
    public boolean isMultiparty() {
        return mMultiparty;
    }

    @Override
    public void start(String callee, ImsCallProfile profile) {
        mHandler.post(() -> {
            if (mState != State.IDLE) return;
            try {
                mCalls.dial(this, callee, profile);
            } catch (RuntimeException e) {
                leaveToAndroid(profile.getServiceType() == ImsCallProfile.SERVICE_TYPE_EMERGENCY
                        ? ImsReasonInfo.EXTRA_CODE_CALL_RETRY_EMERGENCY
                        : ImsReasonInfo.EXTRA_CODE_CALL_RETRY_NORMAL);
                throw e;
            }
        });
    }

    @Override
    public void accept(int callType, ImsStreamMediaProfile profile) {
        mHandler.post(() -> {
            // The request names no call: later it could answer another one.
            if (mState == State.NEGOTIATING) mRadio.answer();
        });
    }

    @Override
    public void reject(int reason) {
        mHandler.post(() -> hangUp(reason));
    }

    @Override
    public void terminate(int reason) {
        mHandler.post(() -> {
            // Android ends the calls of a feature that it has removed, and one that it is shown but
            // finds no phone account for. That is not the user: an emergency call goes on.
            if (mEmergency && mDetached && (mListener == null
                    || SystemClock.elapsedRealtime() < mShownAt + SHOW_MS)) {
                mRefused = true;
                return;
            }
            // Android has the call, and may be making room for an emergency call.
            mReadyAt = 0;
            if (mGone) reportEnd();
            else hangUp(reason);
        });
    }

    @Override
    public void hold(ImsStreamMediaProfile profile) {
        mHandler.post(() -> control(Event.HELD));
    }

    @Override
    public void resume(ImsStreamMediaProfile profile) {
        mHandler.post(() -> control(Event.ACTIVE));
    }

    @Override
    public void startDtmf(char c) {
        mHandler.post(() -> {
            mKeyDown = true;
            mRadio.startKey(c);
        });
    }

    /** The Dialer also reports the release of keys that nobody has pressed. */
    @Override
    public void stopDtmf() {
        mHandler.post(() -> {
            if (mKeyDown) mRadio.stopKey();
            mKeyDown = false;
        });
    }

    /** Digits dialled after the number: Android waits for result before the next one. */
    @Override
    public void sendDtmf(char c, Message result) {
        Message done = result == null ? null : Message.obtain(result);
        mHandler.post(() -> mRadio.sendKey(c, error -> {
            try {
                if (done != null && done.replyTo != null) done.replyTo.send(done);
            } catch (RemoteException e) {
                // The phone process is gone.
            }
        }));
    }

    // setMute: nothing to do. The radio service ignores it, and Android mutes the microphone.

    @Override
    public void merge() {
        mHandler.post(() -> {
            // Also if this call has ended: until the answer, Android shows both calls.
            if (!mCalls.conference().merge(this)) {
                mHandler.postDelayed(this::reportMergeFailed, REFUSE_MS);
            }
        });
    }

    @Override
    public void removeParticipants(String[] users) {
        mHandler.post(() -> {
            for (String user : users) mCalls.conference().remove(this, user);
        });
    }

    @Override
    public void update(int callType, ImsStreamMediaProfile profile) {
        refuse(listener -> listener.callSessionUpdateFailed(unavailable()));
    }

    /** Not at once: Android notes its request only after the call to this session. */
    private void refuse(Consumer<ImsCallSessionListener> answer) {
        mHandler.postDelayed(() -> {
            if (mState != State.TERMINATED) report(answer);
        }, REFUSE_MS);
    }

    // From here on the handler's thread.

    private void report(Consumer<ImsCallSessionListener> event) {
        if (mListener == null) return;
        try {
            event.accept(mListener);
        } catch (RuntimeException e) {
            // The phone process has ended. Android then removes the feature.
            mLog.info("call " + mId + ": NO CONTACT WITH ANDROID");
        }
    }

    /** For dumpsys. */
    @Override
    public String toString() {
        return "call " + mId + (mIncoming ? " in " : mEmergency ? " emergency " : " out ")
                + State.toString(mState) + (mMultiparty ? " conference" : "")
                + (isMerging() ? " merging" : "") + (mHeld ? " held" : "")
                + (mLeftIms ? " moving" : "")
                + " codec " + mProfile.getMediaProfile().getAudioQuality();
    }

    int id() {
        return mId;
    }

    boolean isEmergency() {
        return mEmergency;
    }

    boolean hasBegun() {
        return mBegun;
    }

    boolean isHungUp() {
        return mHangUpReason != 0;
    }

    boolean isHeld() {
        return mHeld;
    }

    boolean isRinging() {
        return mIncoming && !mAnswered;
    }

    /** @param emergency also if the profile describes an ordinary call */
    void dial(String number, ImsCallProfile profile, boolean emergency) {
        mState = State.INITIATED;
        mNumber = number;
        mEmergency = emergency;
        mHandler.postDelayed(mTimeout, emergency ? EMERGENCY_ID_MS : ANSWER_MS);
        int callerId = profile.getCallExtraInt(ImsCallProfile.EXTRA_OIR,
                ImsCallProfile.OIR_DEFAULT);
        if (profile.getServiceType() == ImsCallProfile.SERVICE_TYPE_EMERGENCY) {
            mRadio.emergencyDial(number, callerId, profile, this::onDialled);
        } else {
            mRadio.dial(number, callerId, this::onDialled);
        }
    }

    private void onDialled(int error) {
        if (error == 0) {
            mCalls.onDialled();
        } else if (mId < 0) {
            if (error == Radio.NO_ANSWER) mCalls.onNoId(this);
            end(new ImsReasonInfo(ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR, error));
        }
    }

    /** Waits so long for the modem, unless an emergency call may be waiting for this one. */
    private void limit(long time) {
        boolean urgent = mEmergency ? mIsWaitedFor && mHangUpReason != 0
                : mCalls.isInEmergencyCall();
        mHandler.removeCallbacks(mTimeout);
        mHandler.postDelayed(mTimeout, urgent ? Math.min(time, URGENT_MS) : time);
    }

    /** An emergency call begins, and may wait for an open request to this one. */
    void hurry() {
        mIsWaitedFor = true;
        if (mHangUpReason != 0 || mAsked != null && !mEmergency) limit(URGENT_MS);
    }

    /** Android then dials the ordinary way. retry is one of EXTRA_CODE_CALL_RETRY. */
    void leaveToAndroid(int retry) {
        end(new ImsReasonInfo(ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED, retry));
    }

    void onId(int id) {
        mId = id;
        if (!mEmergency) begin();
        if (mHangUpReason != 0) {
            // The time for the end runs since Android has asked for it.
            sendHangUp();
            return;
        }
        mHandler.removeCallbacks(mTimeout);
        mState = State.NEGOTIATING;
    }

    private void begin() {
        if (mBegun) return;
        mBegun = true;
        mCalls.onBegun(this);
        report(listener -> listener.callSessionInitiating(mProfile));
    }

    void hangUp(int reason) {
        finishMerge();
        if (mState == State.TERMINATED || mHangUpReason != 0 || mGone) return;
        if (mState == State.IDLE) {
            end(reason);
            return;
        }
        mHangUpReason = reason == ImsReasonInfo.CODE_UNSPECIFIED
                ? ImsReasonInfo.CODE_USER_TERMINATED : reason;
        mState = State.TERMINATING;
        // The modem may still have a call whose end it has reported, but another emergency call may
        // have got the id by now.
        boolean mayBeAnother = isIdFree() && mCalls.isInEmergencyCallBut(this);
        if (mId >= 0 && !mayBeAnother) sendHangUp();
        // The modem does not report the end again.
        if (mHeldBack != null || mayBeAnother) end(mHangUpReason);
        else limit(mEmergency ? ANSWER_MS : END_MS);
    }

    /**
     * Sent again after a refusal, or the call would go on unseen. But not if there can be another
     * emergency call by then, which may have got the id.
     */
    private void sendHangUp() {
        mRadio.hangUp(mId, error -> {
            if (error == 0) return;
            mHandler.postDelayed(() -> {
                if (mState == State.TERMINATING && !mCalls.isInEmergencyCallBut(this)) sendHangUp();
            }, HANG_UP_AGAIN_MS);
        });
    }

    void end(int reason) {
        end(new ImsReasonInfo(reason, 0));
    }

    private void end(ImsReasonInfo reason) {
        if (mState == State.TERMINATED) return;
        long wait = mReadyAt - SystemClock.elapsedRealtime();
        if (wait > 0) {
            // The modem can give the id to another call at once.
            mGone = true;
            mCalls.remove(this);
            mAsked = null;
            mHeldBack = reason;
            limit(wait);
            return;
        }
        mLog.info((mId >= 0 ? "call " + mId + " ended" : "not dialled") + ", reason "
                + reason.getCode());
        forget();
        if (mEmergency && !mBegun) mCalls.onUnanswered(mNumber);
        if (mBegun) {
            report(listener -> listener.callSessionTerminated(reason));
        } else if (mEmergency && mHangUpReason == 0) {
            mLog.info("EMERGENCY CALL, left to Android");
            report(listener -> listener.callSessionInitiatingFailed(new ImsReasonInfo(
                    ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED,
                    ImsReasonInfo.EXTRA_CODE_CALL_RETRY_EMERGENCY)));
        } else {
            report(listener -> listener.callSessionInitiatingFailed(reason));
        }
    }

    /** Forgets the call without telling Android. */
    void forget() {
        mHandler.removeCallbacks(mTimeout);
        mHandler.removeCallbacks(mShow);
        mHandler.removeCallbacks(mResumeAgain);
        mState = State.TERMINATED;
        mCalls.remove(this);
    }

    /**
     * A call that Android has dialled on its ordinary path, and cannot see there.
     *
     * @param emergency also if it only may be one
     */
    void adopt(int id, String number, boolean emergency) {
        mId = id;
        mState = State.NEGOTIATING;
        mNumber = number;
        mEmergency = emergency;
        detach();
        show();
    }

    /** Android forgets the calls of that feature. An emergency call goes on without it. */
    void onFeatureRemoved(VoiceFeature feature) {
        if (!mEmergency || mFeature != feature) return;
        mLog.info("call " + mId + " GOES ON WITHOUT ANDROID");
        mShowDelay = SHOW_MS;
        detach();
    }

    /** Android listens to one more feature. */
    void onFeatureReady() {
        if (mListener == null) show();
    }

    /** Android has taken over the calls of that feature. One shown elsewhere stays there. */
    void onMoved(VoiceFeature feature) {
        if (mListener == null || mFeature == feature) forget();
    }

    private void detach() {
        mHandler.removeCallbacks(mShow);
        mDetached = true;
        // Android cannot dial it again.
        mBegun = true;
        mListener = null;
    }

    /**
     * Shows to Android a call that it does not know, so that the user can end it. Android can drop
     * it without a word, or hang it up, as long as it has no phone account for the slot. So this is
     * repeated until Telecom has the call.
     */
    private void show() {
        if (!mDetached || isOver()) return;
        if (mListener != null && !mRefused && mFeature.isShown(mNumber)) {
            mLog.info("call " + mId + " shown");
            mDetached = false;
            return;
        }
        // Else Android would keep the one that it has dropped.
        report(listener -> listener.callSessionTerminated(
                new ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED, 0)));
        detach();
        mRefused = false;
        mShownAt = SystemClock.elapsedRealtime();
        mHandler.postDelayed(mShow, mShowDelay);
        mShowDelay = Math.min(2 * mShowDelay, MAX_SHOW_MS);
        mFeature = mCalls.display();
        mProfile.setCallExtra(ImsCallProfile.EXTRA_OI, mNumber);
        // Else Telecom drops the number, and does not take it for an emergency call.
        mProfile.setCallExtraInt(ImsCallProfile.EXTRA_OIR,
                ImsCallProfile.OIR_PRESENTATION_NOT_RESTRICTED);
        if (!mFeature.announce(this, mId, true)) {
            mLog.info("call " + mId + " NOT TAKEN BY ANDROID");
            return;
        }
        if (mAnswered) report(listener -> listener.callSessionInitiated(mProfile));
        if (mHeld) report(listener -> listener.callSessionHeld(mProfile));
    }

    /** Holds or resumes the call. event is the one that the modem then reports. */
    private void control(Event event) {
        if (mState == State.TERMINATED) {
            if (event == Event.HELD && mCalls.isRinging()) {
                mHandler.postDelayed(this::reportEndedWhileHeld, REFUSE_MS);
            }
            return;
        }
        if (!mAnswered || mAsked != null || mHangUpReason != 0 || isMerging() || mGone) {
            refuse(failure(event));
            return;
        }
        mAsked = event;
        limit(mEmergency ? EMERGENCY_HOLD_MS : HOLD_MS);
        mCalls.queueControl(() -> sendControl(event));
    }

    private void sendControl(Event event) {
        if (!waitsFor(event)) {
            mCalls.nextControl();
            return;
        }
        IntConsumer then = error -> {
            // An error after a hang-up is no news.
            if (error != 0 && waitsFor(event)) onControlFailed();
            mCalls.nextControl();
        };
        if (event == Event.HELD) {
            mRadio.hold(mId, then);
        } else {
            mRadio.resume(mId, then);
        }
    }

    private boolean waitsFor(Event event) {
        return mAsked == event && mState == State.ESTABLISHED;
    }

    private void onControlFailed() {
        Event event = mAsked;
        settled();
        mLog.info("call " + mId + (event == Event.HELD ? " NOT HELD" : " NOT RESUMED"));
        if (mHeld == mShownHeld) report(failure(event));
        else reportHold();
    }

    private static Consumer<ImsCallSessionListener> failure(Event event) {
        return event == Event.HELD
                ? listener -> listener.callSessionHoldFailed(unavailable())
                : listener -> listener.callSessionResumeFailed(unavailable());
    }

    private void settled() {
        mAsked = null;
        mHandler.removeCallbacks(mTimeout);
        mHandler.removeCallbacks(mResumeAgain);
    }

    private void onTimeout() {
        if (mAsked != null && mHangUpReason == 0) {
            onControlFailed();
            return;
        }
        if (mHeldBack != null) {
            reportEnd();
            return;
        }
        // It may still go on in the modem.
        mLog.info("NO ANSWER FROM THE MODEM");
        if (mId < 0) mCalls.onNoId(this);
        else mCalls.onNoEnd(mId);
        end(ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR);
    }

    /** The network has answered the INVITE. Below 300 it still tries to connect the call. */
    void onSipAnswer(int code) {
        if (code >= 300) mSipCode = code;
        else if (mHangUpReason == 0 && (code == SIP_RINGING || code >= SIP_OK)) begin();
    }

    void onEvent(CallInfo info) {
        Event event = info.event;
        if (event == Event.ENDED) {
            onEnded(info.cause);
            return;
        }
        if (mHangUpReason != 0) return;
        switch (event) {
            case ALERTING -> onAlerting(info.networkTone);
            case CONNECTED -> onAnswered();
            case ACTIVE -> {
                onAnswered();
                onResumed();
            }
            case HELD -> onHeld();
            case HELD_BY_OTHER ->
                    report(listener -> listener.callSessionHoldReceived(mProfile));
            case RESUMED_BY_OTHER ->
                    report(listener -> listener.callSessionResumeReceived(mProfile));
            default -> { }
        }
        if (info.inOtherConference) onOtherConference();
    }

    private void onAlerting(boolean networkTone) {
        if (mAnswered || mIncoming) return;
        begin();
        // Android plays its own ringing tone if there is no sound from the network.
        ImsStreamMediaProfile sound = sound(mProfile.getMediaProfile().getAudioQuality(),
                networkTone ? ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE
                        : ImsStreamMediaProfile.DIRECTION_INACTIVE);
        report(listener -> listener.callSessionProgressing(sound));
    }

    private static ImsStreamMediaProfile sound(int quality, int direction) {
        return new ImsStreamMediaProfile(quality, direction,
                ImsStreamMediaProfile.VIDEO_QUALITY_NONE,
                ImsStreamMediaProfile.DIRECTION_INVALID);
    }

    private void onAnswered() {
        if (mAnswered) return;
        begin();
        mAnswered = true;
        mState = State.ESTABLISHED;
        report(listener -> listener.callSessionInitiated(mProfile));
    }

    /** @param type NETWORK_TYPE of TelephonyManager */
    void onNetwork(int type) {
        describe(type, mProfile.getMediaProfile().getAudioQuality());
    }

    /** @param quality AUDIO_QUALITY of ImsStreamMediaProfile */
    void onCodec(int quality) {
        describe(mProfile.getCallExtraInt(ImsCallProfile.EXTRA_CALL_NETWORK_TYPE), quality);
    }

    private void describe(int network, int quality) {
        ImsCallProfile old = mProfile;
        if (network == old.getCallExtraInt(ImsCallProfile.EXTRA_CALL_NETWORK_TYPE)
                && quality == old.getMediaProfile().getAudioQuality()) {
            return;
        }
        ImsCallProfile profile = new ImsCallProfile(old.getServiceType(), old.getCallType(),
                new Bundle(old.getCallExtras()), sound(quality,
                        ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE));
        profile.setCallExtraInt(ImsCallProfile.EXTRA_CALL_NETWORK_TYPE, network);
        profile.setCallerNumberVerificationStatus(old.getCallerNumberVerificationStatus());
        mProfile = profile;
        // Before the answer, Android gets it with the next event.
        if (isInCall()) report(listener -> listener.callSessionUpdated(profile));
    }

    private void onHeld() {
        if (!mAnswered || mHeld) return;
        mHeld = true;
        settled();
        reportHold();
    }

    /** The modem reports this twice. */
    private void onResumed() {
        if (!mHeld) return;
        mHeld = false;
        settled();
        reportHold();
    }

    /** Android expects no news of the call until a merge is over. */
    private void reportHold() {
        if (isMerging() || mHeld == mShownHeld) return;
        mShownHeld = mHeld;
        report(mHeld ? listener -> listener.callSessionHeld(mProfile)
                : listener -> listener.callSessionResumed(mProfile));
    }

    private void onEnded(int cause) {
        if (mAsked == Event.HELD && mHangUpReason == 0 && mCalls.isRinging()) {
            mAsked = null;
            reportEndedWhileHeld();
        }
        ImsReasonInfo reason = new ImsReasonInfo(mHangUpReason != 0 ? mHangUpReason
                : EndCause.of(mAnswered, mIncoming, mSipCode, cause), Math.max(cause, 0));
        if (isMerging()) {
            mHeldBack = reason;
            mCalls.conference().check();
        } else if (mCalls.isMoving() && mHangUpReason == 0) {
            mHeldBack = reason;
            // Android can still dial an emergency call, but the user waits.
            if (!mBegun) limit(ANSWER_MS);
        } else {
            end(reason);
        }
    }

    /** Android holds the call to answer another one. Only this makes it go on. */
    private void reportEndedWhileHeld() {
        report(listener -> listener.callSessionHoldFailed(
                new ImsReasonInfo(ImsReasonInfo.CODE_LOCAL_CALL_TERMINATED, 0)));
    }

    /**
     * Android shows it as a conference from then on, and does not go back. Not an emergency call:
     * what Android would do with that is not established.
     */
    void onOtherConference() {
        if (mMultiparty || isMerging() || mEmergency || !mAnswered || isOver()) return;
        mMultiparty = true;
        report(listener -> listener.callSessionMultipartyStateChanged(true));
    }

    /** The conference of this slot. Android does not know it before {@link #reportMerged}. */
    void host(int id) {
        mId = id;
        mState = State.ESTABLISHED;
        mBegun = true;
        mAnswered = true;
        mMultiparty = true;
    }

    /** Connected, and without an open request. An emergency call stays as it is. */
    boolean mayMerge() {
        return mState == State.ESTABLISHED && mAsked == null && !isOver() && !mEmergency;
    }

    private boolean isMerging() {
        return mCalls.conference().isMerging(this);
    }

    /** Ends the wait for a merge in which this call takes part. */
    void finishMerge() {
        if (isMerging()) mCalls.conference().finish();
    }

    /** The modem ends the call, or has done so. */
    void onJoined() {
        if (mHeldBack == null) {
            mHeldBack = new ImsReasonInfo(ImsReasonInfo.CODE_LOCAL_ENDED_BY_CONFERENCE_MERGE, 0);
        }
    }

    /** The merge is over. Android takes the state of the call for granted. */
    void onMerged(boolean held) {
        if (mHeldBack != null) {
            mReadyAt = 0;
            reportEnd();
            return;
        }
        waitForAndroid();
        mHeld = held;
        mShownHeld = held;
    }

    /** Android learns only now what has happened to the call meanwhile. */
    void onNotMerged() {
        waitForAndroid();
        if (mHeldBack != null) {
            reportEnd();
        } else if (mHeld && !mShownHeld && mayResume()) {
            mAsked = Event.ACTIVE;
            limit(HOLD_MS);
            mHandler.postDelayed(mResumeAgain, RESUME_MS);
        } else {
            reportHold();
        }
    }

    private void waitForAndroid() {
        mReadyAt = SystemClock.elapsedRealtime() + REFUSE_MS;
    }

    /**
     * The modem has held the call for a merge that has failed. Android cannot resume it: with two
     * held calls it takes the other one.
     */
    private void resumeAgain() {
        if (!waitsFor(Event.ACTIVE)) return;
        if (mayResume()) mCalls.queueControl(() -> sendControl(Event.ACTIVE));
        else onControlFailed();
    }

    private boolean mayResume() {
        return !mCalls.isMoving() && !mCalls.isInEmergencyCallBut(this)
                && mCalls.all().stream().allMatch(call -> call == this || call.mHeld);
    }

    /** @param host the new conference, or null if there was one before */
    void reportMerged(Call host) {
        // Android listens to it only a moment later.
        if (host != null) host.mReadyAt = SystemClock.elapsedRealtime() + SHOW_MS;
        report(listener -> listener.callSessionMergeComplete(host));
    }

    void reportMergeFailed() {
        report(listener -> listener.callSessionMergeFailed(unavailable()));
    }

    void reportParticipants(ImsConferenceState participants) {
        report(listener -> listener.callSessionConferenceStateUpdated(participants));
    }

    void reportRemoval(boolean done) {
        report(done ? ImsCallSessionListener::callSessionRemoveParticipantsRequestDelivered
                : listener -> listener.callSessionRemoveParticipantsRequestFailed(unavailable()));
    }

    void setLeftIms(boolean left) {
        mLeftIms = left;
    }

    void onModemReset() {
        mMayBeGone = true;
    }

    /** Whether the modem can have given the id to another call. */
    boolean isIdFree() {
        return isHeldBack() || mMayBeGone;
    }

    /** The modem has reported the end, or has been asked for it. */
    boolean isOver() {
        return isHeldBack() || isHungUp();
    }

    /** The modem has reported the end, and Android does not know it yet. */
    boolean isHeldBack() {
        return mHeldBack != null;
    }

    /** Reports an end that was held back, or that the modem has not reported. */
    void reportEnd() {
        end(mHeldBack != null ? mHeldBack : new ImsReasonInfo(mHangUpReason, 0));
    }

    /** Android has not taken the call over to 3G. */
    void onNotMoved() {
        if (mLeftIms) mLog.info("CALL LEFT IMS, NOT TAKEN OVER");
        if (mHeldBack != null) {
            reportEnd();
        } else if (mLeftIms && !mEmergency) {
            // The modem may still have the call: not a reason for which Android dials again.
            mCalls.onNoEnd(mId);
            end(ImsReasonInfo.CODE_LOCAL_CALL_TERMINATED);
        }
    }

    private static ImsReasonInfo unavailable() {
        return new ImsReasonInfo(ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, 0);
    }
}
