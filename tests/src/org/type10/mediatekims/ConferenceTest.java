// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Clock;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;

import com.android.ims.internal.IImsCallSession;

import org.type10.mediatekims.FakePhone.Call;

import java.util.List;

/** Calls that are merged, and the conference that comes of it. The modem gives it the id 3. */
final class ConferenceTest extends TestCase {
    private static final String OTHER = "5550144";
    /** The end of a call that has become a part of the conference. */
    private static final String JOINED =
            "ended " + ImsReasonInfo.CODE_LOCAL_ENDED_BY_CONFERENCE_MERGE;
    private static final int REFUSED = 1;

    private FakePhone mPhone;
    private FakeRadio mRadio;
    /** Dialled, with the id 1. */
    private Call mHeld;
    /** Has come in, with the id 2. */
    private Call mActive;

    /** The modem answers the request to merge only when the test says so. */
    private void twoCalls() throws Exception {
        FakePhone.reset();
        mPhone = new FakePhone().start();
        mRadio = mPhone.radio;
        mHeld = activeCall(mPhone);
        mActive = ringingCall(mPhone);
        mHeld.call.hold();
        Clock.run(1);
        mRadio.held(1);
        Clock.run(1);
        mActive.call.accept(ImsCallProfile.CALL_TYPE_VOICE);
        Clock.run(1);
        mRadio.active(2);
        Clock.run(1);
        mRadio.requests.clear();
        mRadio.slow.add("merge");
    }

    private void merge() throws Exception {
        mActive.call.merge(mHeld.call);
        Clock.run(1);
        same(List.of("merge"), mRadio.requests);
        mRadio.requests.clear();
    }

    /** The conference is there, and nobody in it. */
    private void mergeBegun() throws Exception {
        twoCalls();
        merge();
        mRadio.hosted(3);
        Clock.run(250);
        mRadio.held(2);
        Clock.run(700);
        mRadio.status(3, 2, 0, 22, 0, "", "");
        mRadio.sip(3, 200);
        mRadio.hostActive(3);
        mRadio.codec(6);
        Clock.run(1400);
    }

    private void joined(int id) throws Exception {
        mRadio.result(3, id, 0);
        mRadio.ended(id);
    }

    private void conference() throws Exception {
        mergeBegun();
        joined(1);
        mRadio.answer();
        joined(2);
        Clock.run(1000);
        mRadio.participants(NUMBER, OTHER);
        Clock.run(1);
        same("conference", mActive.last());
        same(JOINED, mHeld.last());
        same(List.of(NUMBER, OTHER), mActive.participants);
    }

    private void refuse() throws Exception {
        mRadio.nextError = 2;
        mRadio.answer();
        Clock.run(1);
    }

    private void nothingIsLeft() {
        same(true, mPhone.dump().contains("  calls: []\n"));
        same(true, Clock.isIdle());
    }

    /** In every order that a modem was seen to use, from the merge to the end of the conference. */
    void testRecordedOrders() throws Exception {
        for (int order = 0; order < 3; order++) {
            mergeBegun();
            if (order == 0) {
                joined(1);
                Clock.run(370);
                mRadio.answer();
                joined(2);
            } else if (order == 1) {
                joined(1);
                Clock.run(290);
                mRadio.ended(2);
                Clock.run(27);
                mRadio.answer();
                Clock.run(1);
                mRadio.result(3, 2, 0);
            } else {
                mRadio.ended(1);
                mRadio.ended(2);
                mRadio.result(3, 2, 0);
                mRadio.result(3, 1, 0);
                Clock.run(1);
                mRadio.answer();
            }
            Clock.run(150);
            same(List.of("ringing", "active", "conference"), mActive.events);
            same(List.of("dialing", "alerting", "active", "held", JOINED), mHeld.events);
            same(true, mActive.call.isMultiparty());
            mRadio.participants(NUMBER, OTHER);
            Clock.run(1000);
            same(List.of(NUMBER, OTHER), mActive.participants);
            Clock.run(20_000);
            mRadio.participants(OTHER);
            Clock.run(1);
            same(List.of(OTHER), mActive.participants);

            mActive.call.hold();
            Clock.run(200);
            mRadio.participants(OTHER);
            mRadio.status(3, 131, 0, 22, 0, "", "");
            Clock.run(1);
            same("held", mActive.last());
            mActive.call.resume();
            Clock.run(200);
            mRadio.hostActive(3);
            Clock.run(1);
            same("active again", mActive.last());
            mActive.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(300);
            mRadio.status(3, 133, 0, 22, 16, "", "");
            Clock.run(1);
            same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, mActive.last());
            same(List.of("control 3 131", "control 3 132", "hangup 3"), mRadio.requests);
            nothingIsLeft();
        }
    }

    /** The end of a call says that it has joined, once the modem has carried out the request. */
    void testMissingResults() throws Exception {
        mergeBegun();
        mRadio.ended(1);
        mRadio.ended(2);
        Clock.run(1);
        same("active", mActive.last());
        mRadio.answer();
        Clock.run(1);
        same("conference", mActive.last());
        same(JOINED, mHeld.last());
    }

    /** The modem gives a free id to the new call, and resumes the conference by itself. */
    void testCallIsAdded() throws Exception {
        for (boolean held : new boolean[] {true, false}) {
            conference();
            mRadio.requests.clear();
            mActive.call.hold();
            Clock.run(1);
            mRadio.status(3, 131, 0, 22, 0, "", "");
            Clock.run(1);
            Call added = mPhone.dial(OTHER);
            mRadio.assigned(1);
            mRadio.active(1);
            Clock.run(1);
            Call foreground = added, background = mActive;
            if (!held) {
                added.call.hold();
                Clock.run(1);
                mRadio.held(1);
                Clock.run(1);
                mActive.call.resume();
                Clock.run(1);
                mRadio.hostActive(3);
                Clock.run(1);
                foreground = mActive;
                background = added;
            }
            mRadio.requests.clear();
            foreground.call.merge(background.call);
            // Android passes this on once there is a conference.
            foreground.call.getCallSession().hold(null);
            Clock.run(170);
            mRadio.answer();
            mRadio.result(3, 1, 0);
            mRadio.ended(1);
            Clock.run(30);
            mRadio.participants(NUMBER, OTHER);
            Clock.run(330);
            mRadio.hostActive(3);
            Clock.run(1000);
            same(JOINED, added.last());
            same(1L, added.events.stream().filter(JOINED::equals).count());
            same(2L, mActive.events.stream().filter("conference"::equals).count());
            same(false, mActive.call.isOnHold());
            same(List.of(NUMBER, OTHER), mActive.participants);
            same(List.of("merge"), mRadio.requests);
        }
    }

    void testCallCannotBeAdded() throws Exception {
        conference();
        mActive.call.hold();
        Clock.run(1);
        mRadio.status(3, 131, 0, 22, 0, "", "");
        Call added = mPhone.dial(OTHER);
        mRadio.assigned(1);
        mRadio.active(1);
        Clock.run(1);
        mRadio.requests.clear();
        added.call.merge(mActive.call);
        Clock.run(1);
        refuse();
        same("not merged", mActive.last());
        same("active", added.last());
        same(true, mActive.call.isMultiparty());
        same(List.of("merge"), mRadio.requests);
        mRadio.ended(1);
        mRadio.status(3, 133, 0, 22, 16, "", "");
        Clock.run(200);
        same("ended 510", added.last());
        same("ended 510", mActive.last());
        nothingIsLeft();
    }

    /** The other call is still there, held, and not a part of the conference. */
    void testOnlyOneCallJoins() throws Exception {
        for (int joins = 1; joins <= 2; joins++) {
            mergeBegun();
            mRadio.result(3, 3 - joins, REFUSED);
            joined(joins);
            refuse();
            Call host = joins == 1 ? mHeld : mActive, other = joins == 1 ? mActive : mHeld;
            same(true, host.call.isMultiparty());
            same(false, other.call.isMultiparty());
            same(false, other.isOver());
            same(true, other.call.isOnHold());
            host.call.hold();
            Clock.run(1);
            mRadio.status(3, 131, 0, 22, 0, "", "");
            Clock.run(1);
            other.call.resume();
            Clock.run(1);
            mRadio.active(3 - joins);
            Clock.run(1000);
            same("active again", other.last());
            same(List.of("control 3 131", "control " + (3 - joins) + " 132"), mRadio.requests);
        }
    }

    /** The modem may have held the active call before it gives up. That one is heard again. */
    void testRefused() throws Exception {
        for (boolean hosted : new boolean[] {false, true}) {
            if (hosted) {
                mergeBegun();
                mRadio.result(3, 1, REFUSED);
                mRadio.result(3, 2, REFUSED);
                Clock.run(1);
                // The answer to this merge must not end the next one.
                same("not merged", mActive.last());
                same(List.of("hangup 3"), mRadio.requests);
                mRadio.status(3, 133, 0, 22, 16, "", "");
                refuse();
                Clock.run(500);
                same(List.of("hangup 3", "control 2 132"), mRadio.requests);
                mRadio.active(2);
                Clock.run(1);
            } else {
                twoCalls();
                merge();
                refuse();
                Clock.run(500);
                same(List.of(), mRadio.requests);
            }
            same(List.of("ringing", "active", "not merged"), mActive.events);
            same("held", mHeld.last());
            same(1L, mActive.events.stream().filter("not merged"::equals).count());
            mRadio.requests.clear();
            mActive.call.hold();
            Clock.run(1);
            mRadio.held(2);
            Clock.run(1);
            mHeld.call.resume();
            Clock.run(1);
            same(List.of("control 2 131", "control 1 132"), mRadio.requests);
            mRadio.active(1);
            mRadio.ended(2);
            Clock.run(200);
            same("active again", mHeld.last());
            same("ended 510", mActive.last());
        }
    }

    /** What Android has to know if the active call is held after that, and is not heard again. */
    void testNotResumedAfterARefusal() throws Exception {
        for (int step = 0; step < 5; step++) {
            mergeBegun();
            refuse();
            mRadio.status(3, 133, 0, 22, 16, "", "");
            mRadio.requests.clear();
            switch (step) {
                case 0 -> mRadio.nextError = 2;
                case 1 -> mRadio.active(1);
                case 2 -> mPhone.telecom.emergency = true;
                case 3 -> mRadio.active(2);
                default -> { }
            }
            Clock.run(501);
            boolean asked = step == 0 || step == 4;
            same(asked ? List.of("control 2 132") : List.of(), mRadio.requests);
            // Both calls would wait for the same request.
            if (step == 4) mActive.call.hold();
            Clock.run(9000);
            same(step == 4 ? "not held" : step == 3 ? "not merged" : "held", mActive.last());
            same(step == 1 ? "active again" : "held", mHeld.last());
            Clock.run(1000);
            same(step == 3 ? "not merged" : "held", mActive.last());
        }
    }

    /** It is as good as one in time. */
    void testLateAnswer() throws Exception {
        for (boolean accepted : new boolean[] {true, false}) {
            mergeBegun();
            mRadio.ended(1);
            mRadio.ended(2);
            Clock.run(5000);
            same("active", mActive.last());
            if (accepted) mRadio.answer();
            else refuse();
            Clock.run(1);
            same(accepted ? "conference" : "not merged", mActive.last());
        }
    }

    void testNoResult() throws Exception {
        for (boolean hosted : new boolean[] {false, true}) {
            if (hosted) {
                mergeBegun();
            } else {
                twoCalls();
                merge();
            }
            Clock.run(7000);
            same("active", mActive.last());
            Clock.run(3500);
            same(true, mActive.events.contains("not merged"));
            // Android does not know the conference, now or later.
            if (!hosted) mRadio.hosted(3);
            Clock.run(1);
            same(hosted ? List.of("hangup 3", "control 2 132") : List.of("hangup 3"),
                    mRadio.requests);
            mRadio.status(3, 133, 0, 22, 16, "", "");
            mRadio.ended(1);
            mRadio.ended(2);
            Clock.run(1);
            same("ended 510", mActive.last());
            same("ended 510", mHeld.last());
            nothingIsLeft();
        }
    }

    void testConferenceEndsBeforeACallHasJoined() throws Exception {
        mergeBegun();
        mRadio.status(3, 133, 0, 22, 16, "", "");
        Clock.run(1000);
        same(List.of("ringing", "active", "not merged"), mActive.events);
        same("held", mHeld.last());
        same(List.of("control 2 132"), mRadio.requests);
    }

    /** Android does not know it, and the calls can still join it. */
    void testConferenceThatIsNotWantedStays() throws Exception {
        for (boolean emergency : new boolean[] {true, false}) {
            mergeBegun();
            mRadio.refusesHangUp = true;
            if (emergency) {
                Call call = mPhone.dialEmergency();
                mRadio.assigned(4);
                mRadio.active(4);
                Clock.run(1);
                mRadio.hostActive(3);
                Clock.run(10_000);
                same("active", call.last());
                same(List.of("hangup 3 refused", "emergency dial"), mRadio.requests);
                same(3, mPhone.calls.size());
                mRadio.ended(4);
                mPhone.telecom.emergency = false;
            } else {
                Clock.run(12_000);
                mActive.call.merge(mHeld.call);
                Clock.run(1000);
                same(false, mRadio.requests.contains("merge"));
            }
            joined(1);
            joined(2);
            mRadio.refusesHangUp = false;
            Clock.run(1000);
            same("hangup 3", mRadio.requests.get(mRadio.requests.size() - 1));
            mRadio.status(3, 133, 0, 22, 16, "", "");
            Clock.run(10_000);
            same(1L, mRadio.requests.stream().filter("hangup 3"::equals).count());
            nothingIsLeft();
        }
    }

    /** Android would show nobody that the end is not a part of the merge. */
    void testCallEndsDuringAMergeThatFails() throws Exception {
        twoCalls();
        merge();
        mRadio.ended(1);
        Clock.run(1);
        refuse();
        same("not merged", mActive.last());
        same("held", mHeld.last());
        // Android does not know yet that there is nothing to resume, and the id is free.
        mHeld.call.resume();
        mHeld.call.getCallSession().terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(200);
        same("ended 510", mHeld.last());
        same(List.of(), mRadio.requests);
        mActive.call.hold();
        Clock.run(1);
        same(List.of("control 2 131"), mRadio.requests);
    }

    /** Android waits for the answer, although the news of the end was on its way. */
    void testCallEndsJustBeforeTheMerge() throws Exception {
        for (int id = 1; id <= 2; id++) {
            twoCalls();
            mRadio.ended(id);
            mActive.call.merge(mHeld.call);
            Clock.run(1000);
            same(List.of(), mRadio.requests);
            same(true, mActive.events.contains("not merged"));
            same(true, (id == 1 ? mHeld : mActive).isOver());
            same(false, mActive.call.isCallSessionMergePending());
            same(false, mHeld.call.isCallSessionMergePending());
        }
    }

    /** Android does not let the user do so before the merge is over. */
    void testUserEndsACallDuringTheMerge() throws Exception {
        mergeBegun();
        mActive.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("hangup 3", "hangup 2"), mRadio.requests);
        mRadio.status(3, 133, 0, 22, 16, "", "");
        mRadio.ended(2);
        Clock.run(1000);
        same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, mActive.last());
        same("held", mHeld.last());
        same(false, mHeld.call.isCallSessionMergePending());
    }

    void testUserEndsTheConferenceRightAfterTheMerge() throws Exception {
        mergeBegun();
        joined(1);
        joined(2);
        mRadio.answer();
        Clock.run(1);
        mActive.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("hangup 3"), mRadio.requests);
        mRadio.status(3, 133, 0, 22, 16, "", "");
        Clock.run(1000);
        same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, mActive.last());
        nothingIsLeft();
    }

    /** Android may be making room for an emergency call. */
    void testNoWaitForAnEndThatAndroidHasAskedFor() throws Exception {
        for (boolean ended : new boolean[] {true, false}) {
            mergeBegun();
            joined(1);
            joined(2);
            mRadio.answer();
            Clock.run(300);
            if (ended) mRadio.status(3, 133, 0, 22, 16, "", "");
            Clock.run(1);
            same("conference", mActive.last());
            mActive.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            if (!ended) mRadio.status(3, 133, 0, 22, 16, "", "");
            Clock.run(1);
            same(true, mActive.isOver());
            same(ended ? List.of() : List.of("hangup 3"), mRadio.requests);
        }
    }

    /** Android does not listen to the conference yet, and would show it for ever. */
    void testConferenceEndsRightAfterTheMerge() throws Exception {
        mergeBegun();
        joined(1);
        joined(2);
        mRadio.answer();
        mRadio.participants(NUMBER, OTHER);
        mRadio.status(3, 133, 0, 22, 16, "", "");
        Clock.run(900);
        same("conference", mActive.last());
        Clock.run(100);
        same("ended 510", mActive.last());
        nothingIsLeft();
    }

    /** Its dialling waits for nothing, and whoever is connected stays so. */
    void testEmergencyCallDuringAMerge() throws Exception {
        for (int step = 0; step < 3; step++) {
            for (boolean here : new boolean[] {true, false}) {
                if (step == 0) {
                    twoCalls();
                    merge();
                } else {
                    mergeBegun();
                }
                if (step == 2) joined(1);
                Clock.run(1);
                Call emergency = mPhone.dialEmergency(here ? mPhone.feature : mPhone.secondSlot);
                Clock.run(1);
                same(false, mActive.call.isCallSessionMergePending());
                same(false, mHeld.call.isCallSessionMergePending());
                same(step < 2, mActive.events.contains("not merged"));
                same(step == 2, mHeld.events.contains("conference"));
                same(here, mRadio.requests.contains("emergency dial"));
                same(step == 1, mRadio.requests.contains("hangup 3"));
                same(false, mRadio.requests.contains("hangup 1"));
                same(false, mRadio.requests.contains("hangup 2"));
                // A conference that comes late does not take the place of the emergency call.
                if (step > 0 || !here) continue;
                mRadio.hosted(3);
                mRadio.assigned(4);
                mRadio.active(4);
                Clock.run(1);
                same("active", emergency.last());
                same("hangup 3", mRadio.requests.get(mRadio.requests.size() - 1));
            }
        }
    }

    void testNoMergeDuringAnEmergencyCall() throws Exception {
        twoCalls();
        mPhone.telecom.emergency = true;
        mActive.call.merge(mHeld.call);
        Clock.run(1000);
        same("not merged", mActive.last());
        same(List.of(), mRadio.requests);
    }

    /** Android would first end the calls, which it cannot do then, and not dial. */
    void testNoMergeIfCallsAreNotHeldForAnEmergencyCall() throws Exception {
        for (int step = 0; step < 2; step++) {
            twoCalls();
            mPhone.configs.holdsForEmergencyCall = step == 0 ? false : null;
            mActive.call.merge(mHeld.call);
            Clock.run(1000);
            same("not merged", mActive.last());
            same(List.of(), mRadio.requests);
        }
    }

    /** The request names no call: the modem could take that one. */
    void testNoMergeWhileTheModemMayHaveAnotherCall() throws Exception {
        for (boolean emergency : new boolean[] {true, false}) {
            FakePhone.reset();
            mPhone = new FakePhone().start();
            mRadio = mPhone.radio;
            Call old = emergency ? mPhone.dialEmergency() : mPhone.dial(NUMBER);
            mRadio.assigned(1);
            mRadio.active(1);
            Clock.run(1);
            old.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            mPhone.telecom.emergency = false;
            Clock.run(6000);
            same(true, old.isOver());
            Call held = heldCall(2);
            Call active = mPhone.dial(OTHER);
            mRadio.assigned(3);
            mRadio.active(3);
            Clock.run(1);
            same(false, merges(active, held));
            mRadio.ended(1);
            Clock.run(1);
            same(true, merges(active, held));
        }
    }

    /** A call out that has been answered and is held. */
    private Call heldCall(int id) throws Exception {
        Call call = mPhone.dial(NUMBER);
        mRadio.assigned(id);
        mRadio.active(id);
        Clock.run(1);
        call.call.hold();
        Clock.run(1);
        mRadio.held(id);
        Clock.run(1);
        return call;
    }

    private boolean merges(Call active, Call held) throws Exception {
        mRadio.requests.clear();
        active.call.merge(held.call);
        Clock.run(1000);
        boolean asked = mRadio.requests.contains("merge");
        if (!asked) same("not merged", active.last());
        return asked;
    }

    void testNoMergeAfterACallThatWasNotTakenOver() throws Exception {
        FakePhone.reset();
        mPhone = new FakePhone().start();
        mRadio = mPhone.radio;
        Call lost = activeCall(mPhone);
        mRadio.network(0, -1);
        Clock.run(21_000);
        same("ended " + ImsReasonInfo.CODE_LOCAL_CALL_TERMINATED, lost.last());
        mRadio.network(1, 1);
        Call held = heldCall(2);
        Call active = mPhone.dial(OTHER);
        mRadio.assigned(3);
        mRadio.active(3);
        Clock.run(1);
        same(false, merges(active, held));
        mRadio.ended(1);
        Clock.run(1);
        same(true, merges(active, held));
    }

    /** The modem may still give the call an id, and connect it. */
    void testNoMergeAfterACallWithoutAnId() throws Exception {
        FakePhone.reset();
        mPhone = new FakePhone().start();
        mRadio = mPhone.radio;
        Call held = heldCall(1);
        Call lost = mPhone.dial(OTHER);
        Clock.run(6000);
        same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " 0", lost.last());
        mRadio.requests.clear();
        Call active = ringingCall(mPhone);
        active.call.accept(ImsCallProfile.CALL_TYPE_VOICE);
        Clock.run(1);
        mRadio.active(2);
        Clock.run(1);
        same(false, merges(active, held));
    }

    /** The id of the call comes while nobody listens. */
    void testNoMergeAfterAFaultWhileDialling() throws Exception {
        FakePhone.reset();
        mPhone = new FakePhone().start();
        mRadio = mPhone.radio;
        mPhone.dial(NUMBER);
        Clock.run(1);
        mPhone.connectivity.fault = NUMBER;
        mRadio.networkWanted(5, 1, "emergency");
        Clock.run(1);
        mPhone.connectivity.fault = null;
        android.util.Log.LINES.removeIf(line -> line.contains("FAULT"));
        Clock.run(10_000);
        Call held = heldCall(2);
        Call active = mPhone.dial(OTHER);
        mRadio.assigned(3);
        mRadio.active(3);
        Clock.run(1);
        same(false, merges(active, held));
    }

    /** The modem has not reported the end of a conference that nobody wanted. */
    void testMergeAfterTheRadioWasOff() throws Exception {
        mergeBegun();
        refuse();
        same(List.of("hangup 3"), mRadio.requests);
        mPhone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
        Clock.run(10_000);
        mPhone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_ON);
        Clock.run(1);
        Call held = heldCall(1);
        Call active = mPhone.dial(OTHER);
        mRadio.assigned(2);
        mRadio.active(2);
        Clock.run(1);
        same(true, merges(active, held));
    }

    /** One that has joined before is over, whatever comes to it. */
    void testOldCallDoesNotEndTheNextMerge() throws Exception {
        conference();
        mActive.call.hold();
        Clock.run(1);
        mRadio.status(3, 131, 0, 22, 0, "", "");
        Call added = mPhone.dial(OTHER);
        mRadio.assigned(1);
        mRadio.active(1);
        Clock.run(1);
        added.call.merge(mActive.call);
        Clock.run(1);
        IImsCallSession.Stub.asInterface(mHeld.session)
                .terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same("active", added.last());
        joined(1);
        mRadio.answer();
        Clock.run(1);
        same(JOINED, added.last());
    }

    void testRadioServiceEndsDuringAMerge() throws Exception {
        for (int step = 0; step < 4; step++) {
            if (step == 0) {
                twoCalls();
                merge();
            } else {
                mergeBegun();
            }
            if (step > 1) joined(1);
            if (step > 2) joined(2);
            Clock.run(1);
            mRadio.die();
            Clock.run(10_000);
            same(true, mActive.last().startsWith("ended "));
            same(true, mHeld.last().startsWith("ended "));
            nothingIsLeft();
        }
    }

    /** What the modem has begun is not left to itself. */
    void testFaultOrResetDuringAMerge() throws Exception {
        for (boolean fault : new boolean[] {true, false}) {
            mergeBegun();
            if (fault) {
                mPhone.connectivity.fault = NUMBER;
                mRadio.networkWanted(5, 1, "emergency");
                Clock.run(1);
                mPhone.connectivity.fault = null;
                same(List.of("hangup 3", "hangup 1", "hangup 2"), mRadio.requests);
                android.util.Log.LINES.removeIf(line -> line.contains("FAULT"));
            } else {
                mRadio.reset();
            }
            Clock.run(10_000);
            same(true, mActive.last().startsWith("ended "));
            same(true, mHeld.last().startsWith("ended "));
            nothingIsLeft();
        }
    }

    void testMoveTo3g() throws Exception {
        mergeBegun();
        srvccStarted(mPhone);
        same(List.of("ringing", "active", "not merged", "held"), mActive.events);
        mActive.call.merge(mHeld.call);
        Clock.run(1000);
        same(List.of("hangup 3"), mRadio.requests);
        mPhone.feature.notifySrvccCompleted();
        Clock.run(30_000);
        nothingIsLeft();

        conference();
        srvccStarted(mPhone);
        mPhone.feature.notifySrvccCompleted();
        mRadio.status(3, 133, 0, 22, 16, "", "");
        Clock.run(30_000);
        same("conference", mActive.last());
        nothingIsLeft();
    }

    void testParticipantIsRemoved() throws Exception {
        conference();
        mActive.call.removeParticipants(new String[] {OTHER});
        Clock.run(1);
        same(List.of("member [0, 3, " + OTHER + ", 0]"), mRadio.requests);
        same(List.of(NUMBER, OTHER), mActive.participants);
        mRadio.result(3, 2, 1, 0);
        mRadio.participants(NUMBER);
        Clock.run(1);
        same(List.of(NUMBER), mActive.participants);
        // Nobody else is taken for the one who has gone.
        mActive.call.removeParticipants(new String[] {OTHER});
        Clock.run(1);
        same(1, mRadio.requests.size());
        mRadio.nextError = 2;
        mActive.call.removeParticipants(new String[] {NUMBER});
        Clock.run(1);
        same("conference", mActive.last());
        same(List.of(NUMBER), mActive.participants);
    }

    void testSameOrHiddenNumbers() throws Exception {
        for (String number : List.of(NUMBER, "")) {
            conference();
            mRadio.participants(number, number, OTHER);
            Clock.run(1);
            same(3, mActive.participants.size());
            mActive.call.removeParticipants(new String[] {number});
            Clock.run(1);
            same(List.of(), mRadio.requests);
            mRadio.participants(number, OTHER);
            Clock.run(1);
            mActive.call.removeParticipants(new String[] {number});
            Clock.run(1);
            same(number.isEmpty() ? 0 : 1, mRadio.requests.size());
        }
    }

    /** The list can still name someone who has left. */
    void testSomeoneHasLeftAndComesAgain() throws Exception {
        conference();
        mRadio.participants(1, NUMBER, OTHER, NUMBER);
        Clock.run(1);
        same(List.of(NUMBER, OTHER), mActive.participants);
        mActive.call.removeParticipants(new String[] {NUMBER});
        Clock.run(1);
        same(List.of("member [0, 3, " + NUMBER + ", 0]"), mRadio.requests);
        mRadio.participants(1, NUMBER, OTHER);
        mActive.call.removeParticipants(new String[] {NUMBER});
        Clock.run(1);
        same(1, mRadio.requests.size());
    }

    /** Only a conference of this phone has participants here. */
    void testParticipantsWithoutAConference() throws Exception {
        twoCalls();
        mRadio.participants(NUMBER, OTHER);
        mActive.call.removeParticipants(new String[] {OTHER});
        Clock.run(1);
        same(List.of(), mActive.participants);
        same(List.of(), mRadio.requests);
    }

    void testConferenceOfTheOtherSide() throws Exception {
        for (boolean byItself : new boolean[] {true, false}) {
            twoCalls();
            for (int i = 0; i < 2; i++) {
                if (byItself) mRadio.mode(2, 24);
                else mRadio.status(2, 6, 0, 24, 0);
            }
            mRadio.mode(1, 20);
            mRadio.mode(7, 24);
            Clock.run(1);
            same(List.of("ringing", "active", "in a conference"), mActive.events);
            same(true, mActive.call.isMultiparty());
            same(false, mHeld.call.isMultiparty());
            // The request names no call, and the modem has no conference to add one to.
            mActive.call.merge(mHeld.call);
            Clock.run(1000);
            same("not merged", mActive.last());
            same(List.of(), mRadio.requests);
            mRadio.ended(2);
            Clock.run(1);
            same("ended 510", mActive.last());
        }
    }

    void testEmergencyCallInAConferenceOfTheOtherSide() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.status(1, 132, 0, 24, 0);
        phone.radio.mode(1, 24);
        Clock.run(1);
        same("active", call.last());
        same(false, call.call.isMultiparty());
    }

    void testDump() throws Exception {
        mergeBegun();
        same(true, mPhone.dump().contains("call 3 out ESTABLISHED conference merging codec 1]"));
        joined(1);
        joined(2);
        mRadio.participants(NUMBER, OTHER);
        Clock.run(1);
        same(true, mPhone.dump().contains("  calls: [call 3 out ESTABLISHED conference codec 1]"));
        same(true, mPhone.dump().contains("conference 3 call 1 action 0 result 0 cause 0\n"));
        same(true, mPhone.dump().contains("participants: 2\n"));
        noPrivateData(mPhone.dump().lines().toList());
    }
}
