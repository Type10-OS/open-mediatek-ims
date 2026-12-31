// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Clock;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsCallSession;
import android.telephony.ims.ImsReasonInfo;

import com.android.ims.internal.IImsCallSession;

import org.type10.mediatekims.FakePhone.Call;

import java.util.List;

/** From dialling to the answer. */
final class OutgoingCallTest extends TestCase {
    void testDialPassesNumberAndCallerIdSetting() throws Exception {
        FakePhone phone = new FakePhone().start();
        activeCall(phone);
        same(List.of(NUMBER + " 1"), phone.radio.dialled);
        logged(NUMBER, false);
    }

    void testOwnRingingTone() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.alerting(1, false);
        Clock.run(1);
        same(List.of("dialing", "alerting, own tone"), call.events);
    }

    void testEndCauses() throws Exception {
        // SIP answer, cause, expected reason
        int[][] cases = {
                {486, 17, ImsReasonInfo.CODE_SIP_BUSY},
                {0, 17, ImsReasonInfo.CODE_SIP_BUSY},
                {600, 16, ImsReasonInfo.CODE_SIP_BUSY},
                {603, 21, ImsReasonInfo.CODE_SIP_USER_REJECTED},
                {480, 0, ImsReasonInfo.CODE_SIP_NOT_REACHABLE},
                {408, 0, ImsReasonInfo.CODE_TIMEOUT_NO_ANSWER},
                {0, 19, ImsReasonInfo.CODE_TIMEOUT_NO_ANSWER},
                {404, 1, ImsReasonInfo.CODE_SIP_NOT_FOUND},
                {0, 1, ImsReasonInfo.CODE_SIP_NOT_FOUND},
                {407, 17, ImsReasonInfo.CODE_SIP_BUSY},
                {380, 16, ImsReasonInfo.CODE_SIP_REDIRECTED},
                {399, 16, ImsReasonInfo.CODE_SIP_REDIRECTED},
                {400, 16, ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE},
                {503, 0, ImsReasonInfo.CODE_SIP_SERVER_ERROR},
                {0, 34, ImsReasonInfo.CODE_SIP_SERVICE_UNAVAILABLE},
                {0, 16, ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE},
                {0, 0, ImsReasonInfo.CODE_UNSPECIFIED}};
        for (int[] c : cases) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = phone.dial(NUMBER);
            phone.radio.assigned(1);
            phone.radio.sip(1, 100);
            if (c[0] != 0) phone.radio.sip(1, c[0]);
            phone.radio.status(1, 133, 0, 20, c[1]);
            Clock.run(1);
            same("ended " + c[2], call.last());
            same(List.of("dial"), phone.radio.requests);
        }
    }

    /** Ends a call that the network has refused as busy, after one more SIP message. */
    private static String endAfterBusy(int direction, int message, int method, int code)
            throws Exception {
        FakePhone.reset();
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.sip(1, 486);
        phone.radio.sip(1, direction, message, method, code);
        phone.radio.ended(1);
        Clock.run(1);
        return call.last();
    }

    void testOnlyTheNetworksAnswerToTheCallCounts() throws Exception {
        String busy = "ended " + ImsReasonInfo.CODE_SIP_BUSY;
        int invite = 1, update = 3;
        same(busy, endAfterBusy(0, 1, update, 500));
        same(busy, endAfterBusy(0, 1, invite, 603));
        same(busy, endAfterBusy(1, 1, update, 500));
        same(busy, endAfterBusy(1, 0, invite, 500));
        same(busy, endAfterBusy(1, 1, invite, 180));
        same("ended " + ImsReasonInfo.CODE_SIP_SERVER_ERROR, endAfterBusy(1, 1, invite, 500));
    }

    void testDialRefusedByTheRadio() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.nextError = 2;
        Call call = phone.dial(NUMBER);
        Clock.run(1);
        same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " 2", call.last());
        Clock.run(20_000);
        activeCall(phone);
    }

    void testNoAnswerToTheDialling() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        Clock.run(6000);
        same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " 0", call.last());
        logged("NO ANSWER FROM THE MODEM", true);
        activeCall(phone);
    }

    /** Its end may follow later, or never. */
    void testDialThatDoesNotReachTheRadioFailsAtOnce() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.dialFails = true;
        Call call = phone.dial(NUMBER);
        same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " -1", call.last());
        activeCall(phone);
    }

    void testMissingAnswerToTheDiallingAfterTheId() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.slow.add("dial");
        Call call = activeCall(phone);
        Clock.run(10_000);
        same("active", call.last());
    }

    void testLateIdIsHungUp() throws Exception {
        FakePhone phone = failedCall();
        phone.radio.assigned(1);
        phone.radio.alerting(1, true);
        phone.radio.ended(1);
        // Only that one. Nobody has dialled the next, and only the service hears of it.
        phone.radio.assigned(2);
        Clock.run(10_000);
        same(List.of("hangup 1"), phone.radio.requests);
        same(2, phone.calls.size());
        same("found", phone.calls.get(1).last());
    }

    /** The answer to the dialling tells whose id comes next. */
    void testLateIdBeforeAndAfterTheNextDialling() throws Exception {
        for (boolean late : new boolean[] {true, false}) {
            FakePhone phone = failedCall();
            phone.radio.slow.add("dial");
            Call next = phone.dial(NUMBER);
            if (late) phone.radio.assigned(1);
            Clock.run(1);
            phone.radio.answer();
            phone.radio.assigned(2);
            phone.radio.active(2);
            Clock.run(10_000);
            same(late ? List.of("dial", "hangup 1") : List.of("dial"), phone.radio.requests);
            same(List.of("dialing", "active"), next.events);
        }
    }

    /** An id that is not certainly ours is left alone. */
    void testLateIdThatCanBeAnotherCalls() throws Exception {
        FakePhone phone = failedCall();
        phone.ask(TelephonyManager.EMERGENCY);
        phone.radio.assigned(1);
        Clock.run(1);
        same(List.of(), phone.radio.requests);

        // Android need not ask before an emergency call.
        phone = failedCall();
        phone.telecom.emergency = true;
        phone.radio.assigned(1);
        Clock.run(1);
        same(List.of(), phone.radio.requests);

        // Without a registration Android dials on its ordinary path.
        phone = failedCall();
        phone.radio.registration(0);
        phone.radio.assigned(1);
        Clock.run(1);
        same(List.of(), phone.radio.requests);
    }

    /** Android dials on its ordinary path then, although the phone is registered. */
    void testLateIdWithVolteSwitchedOff() throws Exception {
        FakePhone phone = failedCall();
        switchVolte(phone, false);
        phone.radio.registration(1);
        phone.radio.assigned(1);
        Clock.run(1);
        same(List.of(), phone.radio.requests);
    }

    void testEachFailedCallCanHaveALateId() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.slow.add("dial");
        for (int i = 0; i < 2; i++) {
            phone.dial(NUMBER);
            Clock.run(6000);
        }
        phone.radio.requests.clear();
        for (int id = 1; id <= 3; id++) phone.radio.assigned(id);
        Clock.run(1);
        same(List.of("hangup 1", "hangup 2"), phone.radio.requests);
    }

    void testRestartedRadioServiceHasNoLateId() throws Exception {
        FakePhone phone = failedCall();
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        phone.radio.die();
        Clock.run(3000);
        radio.assigned(1);
        Clock.run(1);
        same(List.of(), radio.requests);
    }

    /** After that an id is of another call: here one that Android dials on its ordinary path. */
    void testNoLateIdAfterTheModemHasStartedAnew() throws Exception {
        for (boolean reset : new boolean[] {true, false}) {
            FakePhone phone = failedCall();
            if (reset) {
                phone.radio.reset();
            } else {
                phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
                phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_ON);
            }
            Clock.run(1000);
            same(true, phone.hasVoice());
            phone.radio.assigned(1);
            Clock.run(1);
            same(List.of(), phone.radio.requests);
        }
    }

    void testSecondDiallingBeforeTheIdOfTheFirst() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dial(NUMBER);
        same("failed " + ImsReasonInfo.CODE_LOCAL_CALL_EXCEEDED + " 0", phone.dial(NUMBER).last());
        same(List.of("dial"), phone.radio.requests);
    }

    void testCodesToTheNetworkAreLeftToAndroid() throws Exception {
        FakePhone phone = new FakePhone().start();
        ImsCallProfile profile = new ImsCallProfile();
        profile.setCallExtraInt(ImsCallProfile.EXTRA_DIALSTRING, ImsCallProfile.DIALSTRING_USSD);
        same("failed " + ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED + " 1",
                phone.dial("*100#", profile).last());
        same(List.of(), phone.radio.requests);
    }

    void testCallHungUpBeforeItStartsIsNotDialled() throws Exception {
        FakePhone phone = new FakePhone().start();
        ImsCallProfile profile = new ImsCallProfile();
        IImsCallSession call = phone.feature.createCallSession(profile);
        call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        call.start(NUMBER, profile);
        Clock.run(1);
        same(List.of(), phone.radio.requests);
        same(ImsCallSession.State.TERMINATED, call.getState());
    }

    void testHungUpBeforeTheId() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("dial"), phone.radio.requests);
        phone.radio.assigned(1);
        Clock.run(1);
        same(List.of("dial", "hangup 1"), phone.radio.requests);
        phone.radio.ended(1);
        Clock.run(1);
        same("ended 501", call.last());
    }

    void testNotRegisteredLeavesTheCallToAndroid() throws Exception {
        FakePhone phone = new FakePhone().start();
        for (int state : new int[] {0, 2}) {
            phone.radio.registration(1);
            phone.radio.registration(state);
            Clock.run(1);
            same("failed " + ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED + " 1",
                    phone.dial(NUMBER).last());
        }
        same(List.of(), phone.radio.requests);
    }
}
