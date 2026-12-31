// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Clock;
import android.os.PowerManager;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.ImsStreamMediaProfile;

import org.type10.mediatekims.FakePhone.Call;

import java.util.List;

/** Calls that move to 3G, and what the modem says of their network and codec. */
final class MoveTest extends TestCase {
    void testMoveTo3g() throws Exception {
        for (boolean endsFirst : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = activeCall(phone);
            srvccStarted(phone);
            if (endsFirst) phone.radio.ended(1);
            Clock.run(300);
            phone.feature.notifySrvccCompleted();
            Clock.run(1);
            if (!endsFirst) phone.radio.ended(1);
            Clock.run(30_000);
            // Android has the call on its ordinary path now: no end, no hang-up.
            same("active", call.last());
            same(List.of(), phone.radio.requests);
        }
    }

    void testMoveTo3gFailsOrIsCancelled() throws Exception {
        for (boolean cancelled : new boolean[] {false, true}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = activeCall(phone);
            srvccStarted(phone);
            phone.radio.ended(1);
            Clock.run(1);
            same("active", call.last());
            if (cancelled) phone.feature.notifySrvccCanceled();
            else phone.feature.notifySrvccFailed();
            Clock.run(1);
            same("ended 510", call.last());
        }
    }

    /** The modem reports the new network first, and Android the start of the move after that. */
    void testWaitForTheMoveBeginsAnewWithAndroidsNotice() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(15_000);
        srvccStarted(phone);
        Clock.run(15_000);
        same("active", call.last());
        Clock.run(6000);
        same("ended 510", call.last());
    }

    void testMoveTo3gWithoutResult() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        srvccStarted(phone);
        phone.radio.ended(1);
        Clock.run(21_000);
        same("ended 510", call.last());
    }

    void testHangUpDuringTheMove() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        srvccStarted(phone);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        phone.radio.ended(1);
        Clock.run(1);
        same("ended 501", call.last());
    }

    /** The firmware's order: call network, start and end of the move, then calls of Android. */
    void testMoveTo3gWhileDialling() throws Exception {
        for (boolean ringing : new boolean[] {false, true}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = phone.dial(NUMBER);
            phone.radio.assigned(1);
            if (ringing) phone.radio.alerting(1, true);
            phone.radio.network(0, -1);
            srvccStarted(phone);
            phone.feature.notifySrvccCompleted();
            Clock.run(1);
            String last = call.last();
            phone.radio.status(1, 132, 0, 0, 0);
            phone.radio.status(1, 133, 0, 0, 16);
            Clock.run(30_000);
            // Android has the call: no end, no hang-up.
            same(ringing ? "alerting" : "dialing", last);
            same(last, call.last());
            same(List.of("dial"), phone.radio.requests);
            activeCall(phone);
        }
    }

    /** The end on this side is not the end of the call, also before Android knows of the move. */
    void testEndBeforeAndroidKnowsOfTheMove() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(1);
        srvccStarted(phone);
        phone.feature.notifySrvccCompleted();
        Clock.run(30_000);
        same("dialing", call.last());
    }

    void testMoveWhileDiallingThatAndroidDoesNotTakeOver() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.network(0, -1);
        Clock.run(19_000);
        same("dialing", call.last());
        Clock.run(2000);
        // Not one of the reasons for which Android dials again.
        same("ended " + ImsReasonInfo.CODE_LOCAL_CALL_TERMINATED, call.last());
        logged("CALL LEFT IMS, NOT TAKEN OVER", true);
    }

    /** The end that is held back does not clear up what the modem does with the call. */
    void testEndedCallThatAndroidDoesNotTakeOver() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(21_000);
        same("ended 510", call.last());
    }

    /** The modem gives the id of an ended call to the next one. */
    void testNextCallHasTheIdOfTheEndThatIsHeldBack() throws Exception {
        for (boolean incoming : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call old = activeCall(phone);
            phone.radio.network(0, -1);
            phone.radio.ended(1);
            Clock.run(1);
            same("active", old.last());
            Call next;
            if (incoming) {
                phone.radio.incoming(1, 100, 20);
                phone.radio.ringing(1);
                Clock.run(1);
                next = phone.calls.get(1);
                same(List.of("ringing"), next.events);
            } else {
                next = phone.dial(NUMBER);
                phone.radio.assigned(1);
                Clock.run(1);
                same(List.of("dialing"), next.events);
            }
            same("ended 510", old.last());
            phone.radio.active(1);
            Clock.run(30_000);
            same("active", next.last());
        }
    }

    /** Neither a return to IMS nor a failed move may end a call that goes on. */
    void testCallThatStaysOnIms() throws Exception {
        for (boolean fails : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = activeCall(phone);
            phone.radio.network(0, -1);
            Clock.run(100);
            if (fails) {
                srvccStarted(phone);
                phone.feature.notifySrvccFailed();
            } else {
                phone.radio.network(1, 1);
            }
            Clock.run(30_000);
            same("active", call.last());
            phone.radio.ended(1);
            Clock.run(1);
            same("ended 510", call.last());
        }
    }

    /** Otherwise Android would show the call for 20 s after its end. */
    void testEndAfterTheReturnToImsIsNotHeldBack() throws Exception {
        for (boolean endsFirst : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = activeCall(phone);
            phone.radio.network(0, -1);
            if (endsFirst) phone.radio.ended(1);
            phone.radio.network(1, 1);
            if (!endsFirst) phone.radio.ended(1);
            Clock.run(1);
            same("ended 510", call.last());
        }
    }

    void testCallAfterAHangUpDuringTheMove() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.network(0, -1);
        Clock.run(1);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        phone.radio.status(1, 133, 0, 0, 16);
        Clock.run(1);
        same("ended 501", call.last());
        Call next = activeCall(phone);
        phone.radio.ended(1);
        Clock.run(1);
        // The old move does not hold this end back.
        same("ended 510", next.last());
    }

    void testHangUpOfACallWhoseEndIsHeldBack() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(1);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same("ended 501", call.last());
        // Sent all the same: the modem may still have the call.
        same(List.of("hangup 1"), phone.radio.requests);
        Clock.run(30_000);
    }

    void testMoveBeforeTheCallHasItsId() throws Exception {
        for (boolean idFirst : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = phone.dial(NUMBER);
            phone.radio.network(0, -1);
            if (idFirst) phone.radio.assigned(1);
            srvccStarted(phone);
            phone.feature.notifySrvccCompleted();
            Clock.run(1);
            if (!idFirst) phone.radio.assigned(1);
            phone.radio.status(1, 133, 0, 0, 16);
            Clock.run(30_000);
            same(idFirst ? "dialing" : "", call.last());
            same(List.of("dial"), phone.radio.requests);
        }
    }

    void testBothCallsMove() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        Call second = ringingCall(phone);
        phone.radio.network(0, -1);
        phone.radio.ended(2);
        srvccStarted(phone);
        phone.feature.notifySrvccCompleted();
        Clock.run(1);
        phone.radio.ended(1);
        Clock.run(30_000);
        same("active", first.last());
        same("ringing", second.last());
        activeCall(phone);
    }

    void testMoveGoesOnAfterTheEndOfOneCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        Call second = ringingCall(phone);
        srvccStarted(phone);
        second.call.reject(ImsReasonInfo.CODE_USER_DECLINE);
        Clock.run(1);
        phone.radio.ended(2);
        phone.radio.ended(1);
        phone.feature.notifySrvccCompleted();
        Clock.run(30_000);
        same("ended " + ImsReasonInfo.CODE_USER_DECLINE, second.last());
        same("active", first.last());
    }

    void testCallNetworkReportedAfterTheMove() throws Exception {
        FakePhone phone = new FakePhone().start();
        activeCall(phone);
        srvccStarted(phone);
        phone.feature.notifySrvccCompleted();
        Clock.run(1);
        phone.radio.network(0, -1);
        Clock.run(1);
        Call next = activeCall(phone);
        Clock.run(30_000);
        same("active", next.last());
    }

    void testRadioServiceDiesDuringTheMove() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(1);
        phone.radio.die();
        Clock.run(1);
        same("ended " + ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, call.last());
        Clock.run(30_000);
        same(0, PowerManager.holds());
    }

    void testAndroidLearnsTheNetworkOfACall() throws Exception {
        FakePhone phone = new FakePhone().start();
        same(TelephonyManager.NETWORK_TYPE_LTE, ringingCall(phone).call.getNetworkType());
        phone.radio.ended(2);
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        Clock.run(1);
        same(TelephonyManager.NETWORK_TYPE_LTE, call.call.getNetworkType());
        phone.radio.network(1, 3);
        phone.radio.active(1);
        Clock.run(1);
        same(TelephonyManager.NETWORK_TYPE_NR, call.call.getNetworkType());
        same(0, call.updates);
        // The second changes nothing, and the third is of an unknown kind.
        for (int technology : new int[] {2, 2, 9}) phone.radio.network(1, technology);
        Clock.run(1);
        same(TelephonyManager.NETWORK_TYPE_IWLAN, call.call.getNetworkType());
        same(1, call.updates);
        same("active", call.last());
        // What else is known of the call is still there.
        same(ImsCallProfile.CALL_TYPE_VOICE, call.call.getCallProfile().getCallType());
        same(1, call.call.getCallProfile().getCallExtraInt(ImsCallProfile.EXTRA_OIR));
    }

    void testCodecs() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        int updates = 0;
        int[][] codecs = {
                {6, ImsStreamMediaProfile.AUDIO_QUALITY_AMR},
                {7, ImsStreamMediaProfile.AUDIO_QUALITY_AMR_WB},
                {23, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_NB},
                {33, ImsStreamMediaProfile.AUDIO_QUALITY_AMR_WB},
                {24, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_WB},
                {25, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_SWB},
                {32, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_FB},
                {0x81, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_NB},
                {0x92, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_WB},
                {0xa3, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_SWB},
                {0xb4, ImsStreamMediaProfile.AUDIO_QUALITY_EVS_FB},
                {99, ImsStreamMediaProfile.AUDIO_QUALITY_NONE}};
        for (int[] codec : codecs) {
            phone.radio.codec(codec[0]);
            phone.radio.codec(codec[0]);
            Clock.run(1);
            same(codec[1], call.codec());
            same(++updates, call.updates);
        }
        same(TelephonyManager.NETWORK_TYPE_LTE, call.call.getNetworkType());
        same("active", call.last());
    }

    /** The modem names no call. */
    void testCodecBelongsToTheCallThatIsNotHeld() throws Exception {
        FakePhone phone = new FakePhone().start();
        int none = ImsStreamMediaProfile.AUDIO_QUALITY_NONE;
        int amr = ImsStreamMediaProfile.AUDIO_QUALITY_AMR;
        int evs = ImsStreamMediaProfile.AUDIO_QUALITY_EVS_SWB;
        Call first = activeCall(phone);
        Call second = ringingCall(phone);
        phone.radio.codec(6);
        Clock.run(1);
        same(List.of(amr, none), List.of(first.codec(), second.codec()));
        first.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        phone.radio.active(2);
        phone.radio.codec(25);
        Clock.run(1);
        same(List.of(amr, evs), List.of(first.codec(), second.codec()));
    }

    /** Android would stop its own ringing tone. */
    void testCodecBeforeTheAnswerIsReportedWithIt() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.alerting(1, false);
        Clock.run(1);
        phone.radio.codec(25);
        Clock.run(1);
        same(0, call.updates);
        same(List.of("dialing", "alerting, own tone"), call.events);
        phone.radio.active(1);
        Clock.run(1);
        same(ImsStreamMediaProfile.AUDIO_QUALITY_EVS_SWB,
                call.call.getCallProfile().getMediaProfile().getAudioQuality());
        same(0, call.updates);
    }

    void testCallNetworkThatChangesNothing() throws Exception {
        FakePhone phone = new FakePhone().start();
        // A call of Android's ordinary path.
        phone.radio.network(0, -1);
        Clock.run(1);
        Call call = activeCall(phone);
        phone.radio.network(1, 1);
        phone.radio.ended(1);
        Clock.run(1);
        same("ended 510", call.last());
        Clock.run(30_000);
    }
}
