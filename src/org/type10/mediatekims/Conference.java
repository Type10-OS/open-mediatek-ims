// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Handler;
import android.telephony.ims.ImsConferenceState;
import android.telephony.ims.ImsReasonInfo;

import org.type10.mediatekims.radio.Radio;
import org.type10.mediatekims.radio.SlotLog;

import java.util.ArrayList;
import java.util.List;

/**
 * The conference of a slot, and the merge that makes it or adds a call to it. The modem gives the
 * conference an id like that of a call, says of each call whether it has joined, and ends those
 * that have. Android compares the states of the calls in the moment in which the merge completes.
 *
 * All state belongs to the handler's thread.
 */
final class Conference {
    /** For the whole merge. Until its end, Android lets the user hang up neither call. */
    private static final long MERGE_MS = 10_000;

    private final Calls mCalls;
    private final Handler mHandler;
    private final SlotLog mLog;
    private final Radio mRadio;
    private final Runnable mTimeout = this::onTimeout;
    private final Runnable mShowParticipants = this::showParticipants;
    private final Runnable mHangUpAgain = this::hangUpAgain;

    /** Null while there is no conference. */
    private Call mHost;
    /** The last list, or null. */
    private ImsConferenceState mParticipants;

    /** The calls that are to join; empty without a merge. */
    private List<Call> mMerging = List.of();
    /** Those of them without a result. */
    private List<Call> mOpen = List.of();
    /** The one that has got Android's request, and gets the answer. */
    private Call mAsked;
    /** The modem has carried out the request. */
    private boolean mAccepted;
    private boolean mJoined;
    /** The id of the last conference that was not to be. */
    private int mUnwanted;

    Conference(Calls calls, Handler handler, SlotLog log, Radio radio) {
        mCalls = calls;
        mHandler = handler;
        mLog = log;
        mRadio = radio;
    }

    /**
     * False if there is nothing to merge now. The request names no call: not while the modem can
     * have one that is not known here. Nor if Android ends all calls before it dials an emergency
     * call: until the merge is over it could not, and would not dial.
     */
    boolean merge(Call asked) {
        List<Call> calls = mCalls.all();
        if (!mMerging.isEmpty() || calls.size() != 2 || !calls.contains(asked)
                || mCalls.isMoving() || mCalls.isInEmergencyCallBut(asked)
                || mCalls.hasUnended() || !mCalls.feature().holdsForEmergencyCall()
                || !calls.stream().allMatch(call -> call.mayMerge()
                        && (call == mHost || !call.isMultiparty()))) {
            mLog.info("NOTHING TO MERGE");
            return false;
        }
        List<Call> merging = calls.stream().filter(call -> call != mHost).toList();
        mMerging = merging;
        mOpen = new ArrayList<>(merging);
        mAsked = asked;
        mAccepted = false;
        mJoined = false;
        mHandler.postDelayed(mTimeout, MERGE_MS);
        mRadio.merge(MERGE_MS, error -> {
            // A missing answer says nothing, and a late one belongs to an earlier merge.
            if (mMerging != merging || error == Radio.NO_ANSWER) return;
            mAccepted = error == 0;
            if (mAccepted) check();
            else finish();
        });
        return true;
    }

    /** The modem has made a conference. No call has joined it yet. */
    void onHost(int id) {
        if (mMerging.isEmpty() || mHost != null) {
            discard(id);
            return;
        }
        mHost = mCalls.addHost(id);
        mParticipants = null;
    }

    boolean isMerging(Call call) {
        return !mMerging.isEmpty() && (call == mHost || mMerging.contains(call));
    }

    void onResult(int id, boolean joined) {
        for (Call call : mOpen) {
            if (call.id() != id) continue;
            mOpen.remove(call);
            if (joined) {
                mJoined = true;
                call.onJoined();
            }
            check();
            return;
        }
    }

    /**
     * Ends the merge once nothing is missing. The end of a call can come before its result, and has
     * to be the same if the modem has carried out the request.
     */
    void check() {
        if (mHost != null && mHost.isOver()
                || mOpen.stream().allMatch(call -> mAccepted && call.isHeldBack())) {
            finish();
        }
    }

    private void onTimeout() {
        mLog.info("NO RESULT OF THE MERGE");
        finish();
    }

    /** Ends the merge, if there is one, with the calls that have joined by now. */
    void finish() {
        if (mMerging.isEmpty()) return;
        mHandler.removeCallbacks(mTimeout);
        List<Call> calls = mMerging;
        boolean joined = mJoined || mAccepted && calls.stream().anyMatch(Call::isHeldBack);
        mMerging = List.of();
        mOpen = List.of();
        if (joined && mHost != null && !mHost.isOver()) complete(calls);
        else fail(calls);
    }

    /** Android takes a call that has not joined for held. */
    private void complete(List<Call> calls) {
        mLog.info("MERGED");
        calls.forEach(call -> call.onMerged(true));
        mHost.onMerged(false);
        if (isFirst(calls)) {
            mAsked.reportMerged(mHost);
            mHandler.postDelayed(mShowParticipants, Call.SHOW_MS);
        } else {
            mAsked.reportMerged(null);
        }
    }

    private void fail(List<Call> calls) {
        mLog.info("NOT MERGED");
        mAsked.reportMergeFailed();
        Call host = mHost;
        if (host != null && isFirst(calls)) {
            host.forget();
            if (!host.isOver()) discard(host.id());
            host = null;
        }
        calls.forEach(Call::onNotMerged);
        if (host != null) host.onNotMerged();
    }

    /**
     * Hangs up a conference that Android does not know, and nobody else could end. The modem can
     * still join the calls to it. The id is certain: its mode has shown what it is.
     */
    private void discard(int id) {
        mLog.info("CONFERENCE " + id + " NOT WANTED");
        mUnwanted = id;
        mCalls.onNoEnd(id);
        hangUp();
    }

    private void hangUp() {
        mRadio.hangUp(mUnwanted, error -> {
            if (error != 0) mHandler.postDelayed(mHangUpAgain, Call.HANG_UP_AGAIN_MS);
        });
    }

    /** For as long as it exists, but not during an emergency call. */
    private void hangUpAgain() {
        if (!mCalls.isUnended(mUnwanted)) return;
        if (mCalls.isInEmergencyCall()) mHandler.postDelayed(mHangUpAgain, Call.HANG_UP_AGAIN_MS);
        else hangUp();
    }

    void onRadioLost() {
        mHandler.removeCallbacks(mHangUpAgain);
    }

    /** Else a call was to join a conference that Android knows. */
    private static boolean isFirst(List<Call> calls) {
        return calls.size() > 1;
    }

    /** A new conference gets Android's listener a moment after the merge, and shows it then. */
    void onParticipants(ImsConferenceState participants) {
        mParticipants = participants;
        if (!mHandler.hasCallbacks(mShowParticipants)) showParticipants();
    }

    private void showParticipants() {
        if (mHost != null && mParticipants != null) mHost.reportParticipants(mParticipants);
    }

    /**
     * Removes a participant. Not if the number is hidden or there twice: the modem could take
     * another one.
     */
    void remove(Call host, String user) {
        boolean known = host == mHost && mParticipants != null && !user.isEmpty()
                && mParticipants.mParticipants.values().stream()
                        .filter(row -> user.equals(row.getString(ImsConferenceState.USER)))
                        .count() == 1;
        if (!known) {
            mLog.info("PARTICIPANT NOT REMOVED");
            host.reportRemoval(false);
            return;
        }
        mRadio.removeParticipant(host.id(), user, error -> host.reportRemoval(error == 0));
    }

    /** The call has ended for this service. */
    void onRemoved(Call call) {
        if (call != mHost) return;
        mHost = null;
        mParticipants = null;
        finish();
    }
}
