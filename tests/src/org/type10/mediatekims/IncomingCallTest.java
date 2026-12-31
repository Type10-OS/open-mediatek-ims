// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Clock;
import android.os.PowerManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.ImsStreamMediaProfile;

import com.android.ims.internal.IImsCallSession;

import org.type10.mediatekims.FakePhone.Call;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Incoming calls. */
final class IncomingCallTest extends TestCase {
    void testAnswerAndReject() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = ringingCall(phone);
        same("5550100", call.number);
        call.call.accept(ImsCallProfile.CALL_TYPE_VOICE);
        Clock.run(1);
        same(List.of("answer"), phone.radio.requests);
        phone.radio.active(2);
        phone.radio.status(2, 6, 0, 20, 0);
        phone.radio.ended(2);
        Clock.run(1);
        same(List.of("ringing", "active", "ended 510"), call.events);

        phone.radio.requests.clear();
        Call second = ringingCall(phone);
        second.call.reject(ImsReasonInfo.CODE_USER_DECLINE);
        Clock.run(1);
        same(List.of("hangup 2"), phone.radio.requests);
        phone.radio.ended(2);
        Clock.run(1);
        same("ended 504", second.last());
    }

    /** The radio service lets the phone sleep once an event is acknowledged. */
    void testStaysAwakeUntilTheCallRings() throws Exception {
        FakePhone phone = new FakePhone().start();
        same(0, PowerManager.holds());
        phone.radio.unguarded = 0;
        phone.radio.slow.add("allow");
        phone.radio.incoming(2, 100, 20);
        same(1, PowerManager.holds());
        Clock.run(1);
        // The approval is still on its way.
        same(List.of("allow 1 2 100"), phone.radio.requests);
        same(1, PowerManager.holds());
        // An event that is handled meanwhile leaves the phone awake.
        phone.radio.network(1, 1);
        same(2, PowerManager.holds());
        Clock.run(1);
        same(1, PowerManager.holds());
        phone.radio.answer();
        Clock.run(1);
        same(0, PowerManager.holds());
        phone.radio.ringing(2);
        same(1, PowerManager.holds());
        Clock.run(1);
        same(List.of("ringing"), phone.calls.get(0).events);
        same(0, PowerManager.holds());
        same(0, phone.radio.unguarded);
    }

    void testSecondReportOfARingingCallIsIgnored() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = ringingCall(phone);
        phone.radio.ringing(2);
        Clock.run(1);
        same(List.of("ringing"), call.events);
        same(1, phone.calls.size());
        same(List.of(), phone.radio.requests);
    }

    void testDoesNotStayAwakeWithoutAnAnswer() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.slow.add("allow");
        phone.radio.incoming(2, 100, 20);
        Clock.run(6000);
        same(0, PowerManager.holds());
    }

    void testCallerGivesUp() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = ringingCall(phone);
        phone.radio.sip(2, 487);
        phone.radio.ended(2);
        Clock.run(1);
        // Not declined: Android shows it as missed.
        same("ended 510", call.last());
    }

    /** The answer would go to any other call that rings, also on Android's ordinary path. */
    void testAnswerAfterTheEndIsNotSent() throws Exception {
        FakePhone phone = new FakePhone().start();
        IImsCallSession call = ringingCall(phone).call.getCallSession().getSession();
        phone.radio.ended(2);
        call.accept(ImsCallProfile.CALL_TYPE_VOICE, new ImsStreamMediaProfile());
        Clock.run(1);
        same(List.of(), phone.radio.requests);
    }

    void testCallerGivesUpBeforeRinging() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.incoming(1, 100, 20);
        phone.radio.ended(1);
        Clock.run(10_000);
        same(0, phone.calls.size());
        same(List.of("allow 1 1 100"), phone.radio.requests);
        activeCall(phone);
    }

    /** The modem has delivered it all the same. */
    void testRegistrationIsLostBeforeAnAllowedCallRings() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.incoming(2, 100, 20);
        phone.radio.registration(0);
        phone.radio.ringing(2);
        Clock.run(1);
        same(List.of("allow 1 2 100"), phone.radio.requests);
        same(List.of("ringing"), phone.calls.get(0).events);
    }

    void testHiddenNumber() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.incoming(1, 100, 20);
        phone.radio.status(1, 0, 0, 20, 0, "");
        Clock.run(1);
        same("", phone.calls.get(0).number);
        same(ImsCallProfile.OIR_PRESENTATION_RESTRICTED, phone.calls.get(0).call.getCallProfile()
                .getCallExtraInt(ImsCallProfile.EXTRA_OIR));
    }

    /** Android reads it when the call is announced, and never again. */
    void testCallersNumberVerifiedByTheNetwork() throws Exception {
        String address = "sip:5550100;verstat=TN-Validation-%s;cpc=ordinary@ims.example;user=phone";
        String passed = address.formatted("Passed"), failed = address.formatted("Failed");
        int none = ImsCallProfile.VERIFICATION_STATUS_NOT_VERIFIED;
        Map<String, Integer> cases = new HashMap<>(Map.of(
                passed, ImsCallProfile.VERIFICATION_STATUS_PASSED,
                "\"Caller\" <" + passed + ">", ImsCallProfile.VERIFICATION_STATUS_PASSED,
                failed, ImsCallProfile.VERIFICATION_STATUS_FAILED,
                "sip:5550100;verstat=No-TN-Validation@ims.example", none,
                "sip:5550100@ims.example", none,
                "", none,
                // A name chosen by the caller.
                "\"<" + passed + "\" <sip:5550100@ims.example>", none,
                "\"" + passed + "\" <" + failed + ">",
                ImsCallProfile.VERIFICATION_STATUS_FAILED));
        cases.put(null, none);
        for (Map.Entry<String, Integer> c : cases.entrySet()) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            phone.radio.status(1, 0, 0, 20, 0, "5550100", c.getKey());
            Clock.run(1);
            Call call = phone.calls.get(0);
            same(c.getValue(), call.verification);
            phone.radio.active(1);
            phone.radio.codec(25);
            Clock.run(1);
            same(c.getValue(), call.call.getCallProfile().getCallerNumberVerificationStatus());
            logged("ims.example", false);
        }
    }

    void testUnreadableEventsAreDropped() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.malformed();
        Clock.run(1);
        same(List.of(), phone.radio.requests);
        same(0, phone.calls.size());
        same(0, PowerManager.holds());
        // Nor are they about a call that still waits for its id.
        Call call = phone.dial(NUMBER);
        phone.radio.malformed();
        phone.radio.assigned(1);
        Clock.run(1);
        same(List.of("dialing"), call.events);
    }

    void testCallNotTakenByAndroidIsHungUp() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.takesCalls = false;
        phone.radio.incoming(1, 100, 20);
        phone.radio.ringing(1);
        Clock.run(1);
        same(List.of("allow 1 1 100", "hangup 1"), phone.radio.requests);
        phone.radio.ended(1);
        Clock.run(10_000);
    }

    void testCallBeforeAndroidListensIsHungUp() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.feature.setListener(null);
        phone.radio.incoming(1, 100, 20);
        phone.radio.ringing(1);
        Clock.run(1);
        same(List.of("allow 1 1 100", "hangup 1"), phone.radio.requests);
    }

    void testSecondOutgoingCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        first.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        Clock.run(1);
        Call second = phone.dial(NUMBER);
        phone.radio.assigned(2);
        phone.radio.alerting(2, true);
        phone.radio.active(2);
        Clock.run(1);
        same(List.of("dialing", "alerting", "active"), second.events);
        same("held", first.last());
        same(List.of("control 1 131", "dial"), phone.radio.requests);
        // The end of one leaves the other.
        phone.radio.status(2, 133, 0, 20, 17);
        Clock.run(1);
        same("ended 510", second.last());
        same("held", first.last());
    }

    void testThirdCallRefused() throws Exception {
        FakePhone phone = new FakePhone().start();
        activeCall(phone);
        ringingCall(phone);
        phone.radio.incoming(3, 101, 20);
        // The modem may show it all the same.
        phone.radio.ringing(3);
        Clock.run(1);
        same(List.of("allow 0 3 101", "hangup 3"), phone.radio.requests);
        same(2, phone.calls.size());
        same("failed " + ImsReasonInfo.CODE_LOCAL_CALL_EXCEEDED + " 0", phone.dial(NUMBER).last());
    }

    void testCallRefusedWhileTheOtherSlotHasOne() throws Exception {
        FakePhone phone = new FakePhone().start();
        FakeRadio second = phone.insertSecondSim();
        activeCall(phone);
        second.incoming(1, 100, 20);
        // The modem may show it all the same.
        second.ringing(1);
        Clock.run(1);
        same(List.of("allow 0 1 100", "hangup 1"), second.requests);
        same(1, phone.calls.size());
        second.ended(1);
        phone.radio.ended(1);
        Clock.run(1);
        second.requests.clear();
        second.incoming(1, 101, 20);
        second.ringing(1);
        Clock.run(1);
        same(List.of("allow 1 1 101"), second.requests);
        same(List.of("ringing"), phone.calls.get(1).events);
    }

    /** Both are allowed before the first one rings. */
    void testCallsOnBothSlotsAtOnce() throws Exception {
        FakePhone phone = new FakePhone().start();
        FakeRadio second = phone.insertSecondSim();
        phone.radio.incoming(1, 100, 20);
        second.incoming(1, 100, 20);
        Clock.run(1);
        phone.radio.ringing(1);
        second.ringing(1);
        Clock.run(1);
        same(List.of("allow 1 1 100"), phone.radio.requests);
        same(List.of("allow 1 1 100", "hangup 1"), second.requests);
        same(1, phone.calls.size());
    }

    /** Also without a registration: such calls are then the only ones. */
    void testCallOf3gIsAllowedButNotShown() throws Exception {
        for (boolean registered : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone();
            phone.radio.registers = registered;
            phone.start();
            phone.radio.incoming(1, 100, 0);
            phone.radio.status(1, 0, 0, 0, 0);
            phone.radio.status(1, 132, 0, 0, 0);
            phone.radio.status(1, 133, 0, 0, 16);
            Clock.run(1);
            same(List.of("allow 1 1 100"), phone.radio.requests);
            same(0, phone.calls.size());
        }
    }

    void testVideoRefused() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        call.call.getCallSession().update(ImsCallProfile.CALL_TYPE_VT, new ImsStreamMediaProfile());
        Clock.run(1000);
        same("not updated", call.last());
        same(List.of(), phone.radio.requests);
    }
}
