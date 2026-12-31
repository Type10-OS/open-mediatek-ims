// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Clock;
import android.os.IMessenger;
import android.os.Message;
import android.os.Messenger;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.ImsStreamMediaProfile;

import org.type10.mediatekims.FakePhone.Call;

import java.util.ArrayList;
import java.util.List;

/** During a call: hang-up, keys, hold and what Android learns. */
final class OngoingCallTest extends TestCase {
    void testRemoteHangUp() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.ended(1);
        phone.radio.ended(1);
        Clock.run(1);
        same(List.of("dialing", "alerting", "active", "ended 510"), call.events);
        Clock.run(30_000);
        same(List.of(), phone.radio.requests);
    }

    /** The modem may give the id to another call as soon as the first request ends this one. */
    void testSecondHangUpIsNotSent() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        call.call.terminate(ImsReasonInfo.CODE_USER_DECLINE);
        Clock.run(1);
        same(List.of("hangup 1"), phone.radio.requests);
        phone.radio.ended(1);
        Clock.run(1);
        same("ended 501", call.last());
    }

    /** Android has been told already that the user has ended the call. */
    void testEventsAfterAHangUpAreNotReported() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        Clock.run(1);
        // Android knows no reason.
        call.call.terminate(ImsReasonInfo.CODE_UNSPECIFIED);
        Clock.run(1);
        phone.radio.alerting(1, true);
        phone.radio.active(1);
        Clock.run(1);
        same(List.of("dialing"), call.events);
        phone.radio.ended(1);
        Clock.run(1);
        same(List.of("dialing", "ended " + ImsReasonInfo.CODE_USER_TERMINATED), call.events);
    }

    void testLateReportOfRingingAfterTheAnswer() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.alerting(1, true);
        Clock.run(1);
        same("active", call.last());
    }

    void testNoAnswerToTheHangUp() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(2500);
        same("active", call.last());
        Clock.run(2000);
        same("ended " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR, call.last());
    }

    /** Otherwise the call would go on in the modem, and the user could no longer end it. */
    void testRefusedHangUpIsSentAgain() throws Exception {
        for (boolean emergency : new boolean[] {false, true}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = activeCall(phone);
            phone.radio.refusesHangUp = true;
            call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(100);
            same(List.of("hangup 1 refused"), phone.radio.requests);
            phone.radio.refusesHangUp = false;
            // One on Android's ordinary path can have got the id.
            phone.telecom.emergency = emergency;
            Clock.run(500);
            same(emergency ? List.of("hangup 1 refused") : List.of("hangup 1 refused", "hangup 1"),
                    phone.radio.requests);
            phone.radio.ended(1);
            Clock.run(1);
            same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, call.last());
        }
    }

    void testHangUpThatIsAlwaysRefused() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.refusesHangUp = true;
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(60_000);
        same("ended " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR, call.last());
        same(6, phone.radio.requests.size());
    }

    /** The hold may take 10 s, the end 3 s from the hang-up. */
    void testHangUpDuringAHoldHasItsOwnTime() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.hold();
        Clock.run(8000);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(2500);
        same("active", call.last());
        Clock.run(2000);
        same("ended " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR, call.last());
    }

    void testKeys() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.startDtmf('5');
        call.call.stopDtmf();
        call.call.sendDtmf('#', null);
        Clock.run(1);
        same(List.of("key 5", "key end", "digit #"), phone.radio.requests);
        logged("key 5", false);
        logged("digit #", false);
    }

    /** A touch beside the keys makes the Dialer release all twelve. */
    void testOnlyAPressedKeyIsReleased() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.stopDtmf();
        call.call.startDtmf('5');
        call.call.stopDtmf();
        call.call.stopDtmf();
        Clock.run(1);
        same(List.of("key 5", "key end"), phone.radio.requests);
    }

    /** A message that notes its arrival as a 7. */
    private static Message result(List<Integer> sent) {
        Message result = Message.obtain();
        result.what = 7;
        result.replyTo = new Messenger(new IMessenger.Stub() {
            @Override
            public void send(Message message) {
                sent.add(message.what);
            }
        });
        return result;
    }

    /** Android sends the next digit only after this. */
    void testDigitIsReportedAsSent() throws Exception {
        FakePhone phone = new FakePhone().start();
        List<Integer> sent = new ArrayList<>();
        Message result = result(sent);
        Call call = activeCall(phone);
        call.call.sendDtmf('#', result);
        same(List.of(), sent);
        Clock.run(1);
        same(List.of(7), sent);
        // Also if the radio service is gone by then.
        phone.radio.die();
        call.call.sendDtmf('#', result);
        Clock.run(1);
        same(List.of(7, 7), sent);
    }

    void testDigitWithoutAnAnswer() throws Exception {
        FakePhone phone = new FakePhone().start();
        List<Integer> sent = new ArrayList<>();
        phone.radio.slow.add("digit");
        activeCall(phone).call.sendDtmf('#', result(sent));
        Clock.run(1000);
        same(List.of(), sent);
        Clock.run(5000);
        same(List.of(7), sent);
    }

    void testNoTimerWithoutARequestOrACall() throws Exception {
        FakePhone phone = new FakePhone().start();
        same(true, Clock.isIdle());
        Call call = activeCall(phone);
        call.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        Clock.run(1);
        same(true, Clock.isIdle());
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        phone.radio.ended(1);
        Clock.run(1);
        same(true, Clock.isIdle());
    }

    void testMuteAsksNothingOfTheRadio() throws Exception {
        FakePhone phone = new FakePhone().start();
        activeCall(phone).call.setMute(true);
        Clock.run(1);
        same(List.of(), phone.radio.requests);
    }

    void testHoldAndResume() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.hold();
        Clock.run(1);
        same(List.of("control 1 131"), phone.radio.requests);
        same("active", call.last());
        phone.radio.held(1);
        phone.radio.held(1);
        Clock.run(1);
        same("held", call.last());
        call.call.resume();
        Clock.run(1);
        phone.radio.active(1);
        phone.radio.active(1);
        Clock.run(20_000);
        same(List.of("dialing", "alerting", "active", "held", "active again"), call.events);
        same(List.of("control 1 131", "control 1 132"), phone.radio.requests);
    }

    /** A SIP request and the answer to it. sent is 1 if the phone has sent the request. */
    private static void exchange(FakePhone phone, int id, int sent, int method) throws Exception {
        phone.radio.sip(id, 1 - sent, 0, method, 0);
        phone.radio.sip(id, sent, 1, method, 200);
    }

    /** With all that the modem reports meanwhile, of which most changes nothing. */
    void testSecondCallAndSwap() throws Exception {
        FakePhone phone = new FakePhone().start();
        int invite = 1, update = 3, acknowledge = 6, reliable = 13;
        Call first = phone.dial(NUMBER);
        phone.radio.assigned(3);
        phone.radio.sip(3, 0, 0, invite, 0);
        phone.radio.sip(3, 100);
        phone.radio.sip(3, 183);
        phone.radio.network(1, 1);
        exchange(phone, 3, 1, reliable);
        exchange(phone, 3, 1, update);
        phone.radio.sip(3, 183);
        phone.radio.alerting(3, true);
        Clock.run(20);
        phone.radio.codec(6);
        Clock.run(4000);
        phone.radio.sip(3, 200);
        phone.radio.sip(3, 0, 0, acknowledge, 0);
        phone.radio.active(3);
        for (int i = 0; i < 2; i++) phone.radio.status(3, 6, 0, 20, 0);
        Clock.run(2000);

        phone.radio.sip(0, 1, 0, invite, 0);
        phone.radio.incoming(4, 50, 20);
        Clock.run(20);
        phone.radio.sip(4, 0, 1, invite, 183);
        phone.radio.ringing(4);
        exchange(phone, 4, 0, reliable);
        exchange(phone, 4, 0, update);
        phone.radio.sip(4, 0, 1, invite, 180);
        Clock.run(1000);
        Call second = phone.calls.get(1);
        first.call.hold();
        Clock.run(100);
        exchange(phone, 3, 1, invite);
        phone.radio.held(3);
        Clock.run(20);
        second.call.accept(ImsCallProfile.CALL_TYPE_VOICE);
        Clock.run(5);
        phone.radio.sip(4, 0, 1, invite, 200);
        phone.radio.active(4);
        for (int i = 0; i < 2; i++) phone.radio.status(4, 6, 0, 20, 0);
        phone.radio.codec(6);
        Clock.run(3000);

        second.call.hold();
        Clock.run(100);
        exchange(phone, 4, 1, invite);
        phone.radio.held(4);
        Clock.run(5);
        first.call.resume();
        Clock.run(100);
        exchange(phone, 3, 1, invite);
        for (int i = 0; i < 2; i++) phone.radio.active(3);
        phone.radio.codec(6);
        Clock.run(20_000);
        same(List.of("dial", "allow 1 4 50", "control 3 131", "answer", "control 4 131",
                "control 3 132"), phone.radio.requests);
        same(List.of("dialing", "alerting", "active", "held", "active again"), first.events);
        same(List.of("ringing", "active", "held"), second.events);
        for (Call call : phone.calls) {
            same(ImsStreamMediaProfile.AUDIO_QUALITY_AMR, call.codec());
        }
        // The first codec came before the answer.
        same(List.of(0, 1), List.of(first.updates, second.updates));
    }

    /** An answered call is reported by two events, also a moment late. */
    void testLateReportOfTheAnswerDoesNotResumeAHeldCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        phone.radio.status(1, 6, 0, 20, 0);
        Clock.run(1);
        same("held", call.last());
    }

    void testSwapWaitsForTheAnswerToTheHold() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        first.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        Call second = phone.dial(NUMBER);
        phone.radio.assigned(2);
        phone.radio.active(2);
        Clock.run(1);
        phone.radio.requests.clear();
        phone.radio.slow.add("control");
        second.call.hold();
        Clock.run(1);
        phone.radio.held(2);
        first.call.resume();
        Clock.run(1);
        same(List.of("control 2 131"), phone.radio.requests);
        phone.radio.answer();
        Clock.run(1);
        same(List.of("control 2 131", "control 1 132"), phone.radio.requests);
        phone.radio.active(1);
        phone.radio.answer();
        Clock.run(20_000);
        same("active again", first.last());
        same("held", second.last());
    }

    /** The radio service has taken a hold request and never answers it. */
    void testMissingAnswerToAHoldDoesNotBlockTheNextRequest() throws Exception {
        for (boolean held : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = activeCall(phone);
            phone.radio.slow.add("control");
            call.call.hold();
            Clock.run(1);
            if (held) phone.radio.held(1);
            Clock.run(6000);
            same(held ? "held" : "not held", call.last());
            if (held) call.call.resume();
            else call.call.hold();
            Clock.run(1);
            String next = held ? "control 1 132" : "control 1 131";
            same(List.of("control 1 131", next), phone.radio.requests);
            // The radio service has refused it, and the old answer comes after all.
            same(held ? "not resumed" : "not held", call.last());
            phone.radio.answer();
            phone.radio.slow.clear();
            if (held) call.call.resume();
            else call.call.hold();
            Clock.run(1);
            phone.radio.status(1, held ? 132 : 131, 0, 20, 0);
            Clock.run(20_000);
            same(held ? "active again" : "held", call.last());
        }
    }

    void testWaitingHoldOfAnEndedCallIsDropped() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        phone.radio.slow.add("control");
        first.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        Clock.run(1);
        first.call.resume();
        Clock.run(1);
        phone.radio.ended(1);
        phone.radio.answer();
        Clock.run(20_000);
        same("ended 510", first.last());
        same(List.of("control 1 131"), phone.radio.requests);
        // It does not hold up the requests of the next call either.
        activeCall(phone).call.hold();
        Clock.run(1);
        same(List.of("control 1 131"), phone.radio.requests);
    }

    /** Android answers the second call only after a hold that failed for this reason. */
    void testCallEndsWhileItIsHeldForAnother() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        ringingCall(phone);
        first.call.hold();
        Clock.run(1);
        phone.radio.ended(1);
        Clock.run(1);
        same(List.of("dialing", "alerting", "active", "not held", "ended 510"), first.events);
        same(ImsReasonInfo.CODE_LOCAL_CALL_TERMINATED, first.holdFailure);
    }

    /** Neither does Android take it over to 3G: the end has its own reason, at the latest then. */
    void testEndHeldBackOfACallThatIsHeldForAnother() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        ringingCall(phone);
        first.call.hold();
        Clock.run(1);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(9000);
        same("not held", first.last());
        Clock.run(1000);
        same("ended 510", first.last());
    }

    /** As before, but the end comes just before the hold request. */
    void testCallThatHasEndedIsHeldForAnother() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        ringingCall(phone);
        phone.radio.ended(1);
        // A request to resume the call has no result.
        first.call.getCallSession().resume(new ImsStreamMediaProfile());
        first.call.hold();
        Clock.run(1000);
        same(List.of("dialing", "alerting", "active", "ended 510", "not held"), first.events);
        same(ImsReasonInfo.CODE_LOCAL_CALL_TERMINATED, first.holdFailure);
        same(List.of(), phone.radio.requests);
        same(true, Clock.isIdle());
    }

    /** Android has forgotten the call, and may be holding or answering another one by then. */
    void testHoldOfAnEndedCallHasNoLateResult() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.ended(1);
        call.call.hold();
        Clock.run(1);
        same(true, Clock.isIdle());
        Clock.run(20_000);
        same("ended 510", call.last());
        same(List.of(), phone.radio.requests);
    }

    /** The modem never reports the end of the first call. */
    void testNextCallHasTheIdOfACallThatWasHungUp() throws Exception {
        for (boolean incoming : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call old = activeCall(phone);
            old.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            Call next;
            if (incoming) {
                phone.radio.ringing(1);
                Clock.run(1);
                next = phone.calls.get(1);
            } else {
                next = phone.dial(NUMBER);
                phone.radio.assigned(1);
            }
            phone.radio.active(1);
            Clock.run(10_000);
            same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, old.last());
            same("active", next.last());
        }
    }

    void testCallEndsWhileItIsHeld() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.hold();
        Clock.run(1);
        phone.radio.ended(1);
        Clock.run(1);
        same(List.of("dialing", "alerting", "active", "ended 510"), call.events);
    }

    void testHoldRefusedAfterAHangUp() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.slow.add("control");
        call.call.hold();
        Clock.run(1);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        phone.radio.nextError = 2;
        phone.radio.answer();
        Clock.run(1);
        same("active", call.last());
        phone.radio.ended(1);
        Clock.run(20_000);
        same("ended 501", call.last());
    }

    void testHoldRefusedOrUnanswered() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.nextError = 2;
        call.call.hold();
        Clock.run(1);
        same("not held", call.last());
        call.call.hold();
        Clock.run(11_000);
        same(List.of("dialing", "alerting", "active", "not held", "not held"), call.events);
        // The call itself goes on.
        phone.radio.ended(1);
        Clock.run(1);
        same("ended 510", call.last());
    }

    void testHoldBeforeTheAnswerOrAfterAHangUpIsRefused() throws Exception {
        for (boolean answered : new boolean[] {false, true}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = phone.dial(NUMBER);
            phone.radio.assigned(1);
            if (answered) {
                phone.radio.active(1);
                call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            }
            call.call.hold();
            Clock.run(1000);
            same("not held", call.last());
            same(answered ? List.of("dial", "hangup 1") : List.of("dial"), phone.radio.requests);
        }
    }

    /** The first request goes on. */
    void testSecondHoldBeforeTheFirstIsDoneIsRefused() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.hold();
        call.call.getCallSession().hold(new ImsStreamMediaProfile());
        Clock.run(1000);
        same(List.of("control 1 131"), phone.radio.requests);
        same("not held", call.last());
        phone.radio.held(1);
        Clock.run(1);
        same("held", call.last());
    }

    void testEachAnswerFindsItsRequest() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.slow.add("control");
        call.call.hold();
        call.call.startDtmf('5');
        Clock.run(1);
        same("active", call.last());
        phone.radio.nextError = 2;
        phone.radio.answer();
        Clock.run(1);
        same("not held", call.last());
    }

    void testHeldByTheOtherSide() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.status(1, 135, 0, 20, 0);
        phone.radio.status(1, 136, 0, 20, 0);
        Clock.run(1);
        same("resumed by other", call.last());
        same("held by other", call.events.get(call.events.size() - 2));
    }
}
