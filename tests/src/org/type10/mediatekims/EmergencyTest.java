// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import static android.telephony.ims.feature.MmTelFeature.PROCESS_CALL_IMS;

import android.net.NetworkCapabilities;
import android.os.Binder;
import android.os.Clock;
import android.telephony.TelephonyManager;
import android.telephony.emergency.EmergencyNumber;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.aidl.IImsMmTelFeature;
import android.util.Log;

import org.type10.mediatekims.FakePhone.Call;

import java.util.Collections;
import java.util.List;

/**
 * Emergency calls, against the rule that nothing prevents, delays, hangs up or hides one. Until the
 * network answers, every failure hands the call to Android's ordinary path; after that none does.
 */
final class EmergencyTest extends TestCase {
    /** Android dials the call on its ordinary path. */
    private static final String LEFT = "failed "
            + ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED + " "
            + ImsReasonInfo.EXTRA_CODE_CALL_RETRY_EMERGENCY;

    /** The states in which Android can dial an emergency call. */
    private enum Phone {
        REGISTERED, NOT_REGISTERED, VOLTE_OFF, WITHOUT_SIM;

        /** The feature that Android asks. */
        IImsMmTelFeature mFeature;
        FakePhone mPhone;
        FakeRadio mRadio;

        void start() throws Exception {
            FakePhone.reset();
            mPhone = new FakePhone();
            mPhone.radio.registers = this != NOT_REGISTERED;
            if (this == VOLTE_OFF) mPhone.volte = false;
            FakeRadio second = new FakeRadio();
            second.publish(2);
            mPhone.start();
            boolean first = this != WITHOUT_SIM;
            mFeature = first ? mPhone.feature : mPhone.secondSlot;
            mRadio = first ? mPhone.radio : second;
            same(this == REGISTERED, mPhone.hasVoice() && first);
        }

        Call dial() throws Exception {
            return mPhone.dialEmergency(mFeature);
        }

        /** Has its id, and nothing from the network. */
        Call assigned() throws Exception {
            Call call = dial();
            mRadio.assigned(1);
            Clock.run(1);
            return call;
        }
    }

    private interface Event {
        void happens(Phone phone) throws Exception;
    }

    void testCarriedInEveryState() throws Exception {
        for (Phone phone : Phone.values()) {
            phone.start();
            Call call = phone.dial();
            phone.mRadio.assigned(1);
            phone.mRadio.sip(1, 100);
            phone.mRadio.sip(1, 183);
            Clock.run(1);
            // Android could no longer dial it itself.
            same(List.of(), call.events);
            phone.mRadio.alerting(1, true);
            phone.mRadio.active(1);
            Clock.run(600_000);
            same(List.of("dialing", "alerting", "active"), call.events);
            same(true, phone.mPhone.dump().contains("call 1 emergency ESTABLISHED"));
            phone.mRadio.ended(1);
            Clock.run(1);
            same("ended 510", call.last());
            same(List.of("emergency dial"), phone.mRadio.requests);
            same(0, phone.mPhone.ordinaryEmergencyDials);
        }
        logged("EMERGENCY CALL, to be carried", true);
    }

    void testRequestHasWhatAndroidKnows() throws Exception {
        FakePhone phone = new FakePhone().start();
        ImsCallProfile profile = FakePhone.emergencyProfile(0);
        profile.setCallExtraInt(ImsCallProfile.EXTRA_OIR, 2);
        phone.dial(TelephonyManager.EMERGENCY, profile);
        same(List.of(TelephonyManager.EMERGENCY + " 2 "
                + EmergencyNumber.EMERGENCY_SERVICE_CATEGORY_AMBULANCE + " [urn:service:sos] "
                + EmergencyNumber.EMERGENCY_CALL_ROUTING_EMERGENCY + " true false"),
                phone.radio.dialled);
    }

    void testLeftToAndroidWithoutARadioService() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.die();
        Clock.run(1);
        same(true, phone.dialEmergency() == null);
        logged("EMERGENCY CALL, left to Android", true);
        // Lost after the question.
        same(LEFT, phone.dial(TelephonyManager.EMERGENCY, FakePhone.emergencyProfile(
                EmergencyNumber.EMERGENCY_NUMBER_SOURCE_SIM)).last());
        // No id of that call can come any more.
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        radio.slow.add("dial");
        Clock.run(3000);
        Call next = phone.dial(NUMBER);
        radio.assigned(1);
        Clock.run(1);
        same("dialing", next.last());
    }

    void testFailureBeforeTheNetworkAnswersIsAndroidsToDial() throws Exception {
        Event[] events = {
                phone -> phone.mRadio.die(),
                phone -> phone.mRadio.reset(),
                phone -> phone.mRadio.ended(1),
                phone -> phone.mRadio.status(1, 133, 0, 0, 47),
                phone -> {
                    phone.mRadio.sip(1, 503);
                    phone.mRadio.ended(1);
                }};
        for (Phone phone : Phone.values()) {
            for (Event event : events) {
                phone.start();
                Call call = phone.assigned();
                event.happens(phone);
                Clock.run(1);
                same(List.of(LEFT), call.events);
                same(1, phone.mPhone.ordinaryEmergencyDials);
                same(List.of("emergency dial"), phone.mRadio.requests);
            }
        }
    }

    /** Android reports the power of any slot without a SIM as that of this one. */
    void testRadioPowerDoesNotCountWithoutASim() throws Exception {
        Phone phone = Phone.WITHOUT_SIM;
        phone.start();
        Call call = phone.assigned();
        phone.mPhone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
        Clock.run(1);
        same(List.of(), call.events);
    }

    void testRadioSwitchedOffBeforeTheNetworkAnswers() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
        Clock.run(1);
        same(List.of(LEFT), call.events);
    }

    void testDialRefused() throws Exception {
        for (Phone phone : Phone.values()) {
            phone.start();
            phone.mRadio.nextError = 2;
            same(List.of(LEFT), phone.dial().events);
            // The request does not reach the radio service.
            phone.start();
            phone.mRadio.dialFails = true;
            same(List.of(LEFT), phone.dial().events);
        }
    }

    /** Until its answer, the radio service may not have the request. */
    void testLimitsWithoutAnId() throws Exception {
        for (boolean answered : new boolean[] {true, false}) {
            for (Phone phone : Phone.values()) {
                phone.start();
                if (!answered) phone.mRadio.slow.add("dial");
                Call call = phone.dial();
                Clock.run(answered ? 9_990 : 4_990);
                same(List.of(), call.events);
                Clock.run(20);
                same(List.of(LEFT), call.events);
            }
        }
    }

    /** The modem has the call then, and only its end or the user ends it. */
    void testNoLimitWithAnId() throws Exception {
        for (Phone phone : Phone.values()) {
            phone.start();
            Call call = phone.assigned();
            Clock.run(600_000);
            same(List.of(), call.events);
            phone.mRadio.active(1);
            Clock.run(1);
            same("active", call.last());
            same(List.of("emergency dial"), phone.mRadio.requests);
        }
    }

    void testMissingAnswerToTheDiallingAfterTheId() throws Exception {
        for (Phone phone : Phone.values()) {
            phone.start();
            phone.mRadio.slow.add("dial");
            Call call = phone.assigned();
            Clock.run(60_000);
            same(List.of(), call.events);
        }
    }

    void testNeverDialledAgainOnceItRings() throws Exception {
        Event[] begins = {
                phone -> phone.mRadio.sip(1, 180),
                phone -> phone.mRadio.sip(1, 200),
                phone -> phone.mRadio.alerting(1, false),
                phone -> phone.mRadio.active(1),
                phone -> phone.mRadio.status(1, 6, 0, 20, 0)};
        Event[] ends = {phone -> phone.mRadio.die(), phone -> phone.mRadio.ended(1)};
        for (Event begin : begins) {
            for (Event end : ends) {
                Phone phone = Phone.NOT_REGISTERED;
                phone.start();
                Call call = phone.assigned();
                begin.happens(phone);
                Clock.run(1);
                same("dialing", call.events.get(0));
                end.happens(phone);
                Clock.run(1);
                same(true, call.last().startsWith("ended "));
                same(0, phone.mPhone.ordinaryEmergencyDials);
            }
        }
    }

    void testGoesOnWhenTheModemResetsItsNetworks() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.alerting(1, true);
        phone.radio.reset();
        phone.radio.active(1);
        Clock.run(1);
        same("active", call.last());
        same(List.of("emergency dial"), phone.radio.requests);
    }

    void testEndedByTheUserIsNotDialledAgain() throws Exception {
        for (Phone phone : Phone.values()) {
            // Before the id, after it, and while it rings.
            for (int progress = 0; progress < 3; progress++) {
                phone.start();
                Call call = phone.dial();
                if (progress > 0) phone.mRadio.assigned(1);
                if (progress > 1) phone.mRadio.alerting(1, true);
                Clock.run(1);
                call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
                Clock.run(1);
                if (progress == 0) phone.mRadio.assigned(1);
                Clock.run(1);
                same(List.of("emergency dial", "hangup 1"), phone.mRadio.requests);
                // Nothing that comes now changes it.
                phone.mRadio.sip(1, 200);
                phone.mRadio.ended(1);
                Clock.run(1);
                same((progress > 1 ? "ended " : "failed ") + ImsReasonInfo.CODE_USER_TERMINATED,
                        call.last().replace(" 16", ""));
                same(0, phone.mPhone.ordinaryEmergencyDials);
            }
        }
    }

    void testEndedByTheUserWithoutAnAnswer() throws Exception {
        for (boolean id : new boolean[] {true, false}) {
            Phone phone = Phone.WITHOUT_SIM;
            phone.start();
            Call call = id ? phone.assigned() : phone.dial();
            Clock.run(1000);
            call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(4_990);
            same(List.of(), call.events);
            Clock.run(20);
            same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " 0", call.last());
            same(0, phone.mPhone.ordinaryEmergencyDials);
        }
    }

    /** Android and the modem may do so as long as they like. */
    void testUnverifiedNumberIsNeverHungUp() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.telephony.broken = true;
        same(PROCESS_CALL_IMS, phone.ask(NUMBER));
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        same("active", call.last());
        fault(phone);
        Clock.run(5000);
        same("active", call.last());
        same(List.of("dial"), phone.radio.requests);
        // One that the service does not dial is Android's.
        phone.radio.registration(0);
        same(LEFT, phone.dial(NUMBER).last());
    }

    private static void fault(FakePhone phone) throws Exception {
        phone.connectivity.fault = "";
        phone.radio.networkWanted(5, 1, "emergency");
        Clock.run(1);
        phone.connectivity.fault = null;
        expectFault();
    }

    private static void expectFault() {
        logged("FAULT java.lang.IllegalStateException", true);
        Log.LINES.removeIf(line -> line.contains("FAULT"));
    }

    void testFaultOnlyDropsTheEvent() throws Exception {
        Phone phone = Phone.REGISTERED;
        phone.start();
        Call held = activeCall(phone.mPhone);
        Call call = phone.dial();
        phone.mRadio.assigned(2);
        Clock.run(1);
        // The one of Telecom can be over before ours is.
        phone.mPhone.telecom.emergency = false;
        fault(phone.mPhone);
        Clock.run(5000);
        phone.mRadio.active(2);
        Clock.run(1);
        same("active", call.last());
        same("active", held.last());
        same(List.of("emergency dial"), phone.mRadio.requests);
        same(1, Collections.frequency(phone.mRadio.connection, "IMS callbacks"));
    }

    void testFaultWhileDiallingLeavesTheCallToAndroid() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.dialThrows = true;
        same(List.of(LEFT), phone.dialEmergency().events);
        expectFault();
        phone.telecom.emergency = false;
        same("failed " + ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED + " "
                + ImsReasonInfo.EXTRA_CODE_CALL_RETRY_NORMAL, phone.dial(NUMBER).last());
        expectFault();
    }

    /** The slot is about to start anew, and has not done so yet. */
    void testEmergencyCallRightAfterAFault() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.connectivity.fault = "";
        phone.radio.networkWanted(5, 1, "emergency");
        phone.feature.createCallSession(FakePhone.emergencyProfile(0)).start(
                TelephonyManager.EMERGENCY, FakePhone.emergencyProfile(0));
        Clock.run(5000);
        expectFault();
        same(List.of("emergency dial"), phone.radio.requests);
        same(1, Collections.frequency(phone.radio.connection, "IMS callbacks"));
    }

    void testIncomingCallsAreRefusedOnBothSlots() throws Exception {
        // Ours, and one on Android's ordinary path.
        for (boolean ours : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            FakeRadio second = phone.insertSecondSim();
            if (ours) phone.dialEmergency();
            phone.telecom.emergency = !ours;
            phone.radio.requests.clear();
            for (FakeRadio radio : List.of(phone.radio, second)) {
                radio.incoming(5, 100, 20);
                radio.incoming(6, 101, 0);
                // The modem may show it all the same.
                radio.ringing(5);
                Clock.run(1);
                same(List.of("allow 0 5 100", "allow 0 6 101", "hangup 5"), radio.requests);
            }
            same(ours ? 1 : 0, phone.calls.size());
        }
    }

    /** Whatever the other calls do. */
    void testDialledAtAnyTime() throws Exception {
        for (int others = 0; others < 3; others++) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            if (others > 0) activeCall(phone);
            if (others > 1) ringingCall(phone);
            phone.radio.requests.clear();
            phone.dial(NUMBER);
            Call call = phone.dialEmergency();
            phone.radio.assigned(3);
            phone.radio.alerting(3, true);
            Clock.run(1);
            same(List.of("dialing", "alerting"), call.events);
        }
    }

    /** The modem gives the ids in the order of the requests, but need not give all of them. */
    void testLastIdBelongsToTheEmergencyCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.slow.add("dial");
        Call ours = phone.dial(NUMBER);
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.assigned(2);
        phone.radio.active(2);
        phone.radio.ended(1);
        Clock.run(1);
        same("active", call.last());
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(5000);
        same(List.of("dial", "emergency dial", "hangup 2"), phone.radio.requests);
        same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " 0", ours.last());
    }

    /** The late id can be that of the emergency call, and the user has to see that it goes on. */
    void testLateIdAfterAnEmergencyCallIsNotHungUp() throws Exception {
        for (boolean answered : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            if (!answered) phone.radio.slow.add("dial");
            phone.dialEmergency();
            Clock.run(answered ? 10_010 : 5010);
            phone.telecom.emergency = false;
            phone.radio.slow.add("dial");
            Call next = phone.dial(NUMBER);
            phone.radio.assigned(1);
            Clock.run(1);
            phone.radio.answer();
            if (!answered) phone.radio.answer();
            phone.radio.assigned(2);
            phone.radio.active(2);
            Clock.run(1);
            same("active", next.last());
            same("found", last(phone).last());
            next.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            same(List.of("emergency dial", "dial", "hangup 2"), phone.radio.requests);
        }
    }

    /**
     * The radio service lists no call for Android's ordinary path while it still counts one of
     * ours, so Android gives up the call that it has dialled there. Only this service hears of it.
     */
    void testCallAfterATimeoutIsShown() throws Exception {
        for (Phone phone : Phone.values()) {
            for (boolean answered : new boolean[] {true, false}) {
                phone.start();
                if (!answered) phone.mRadio.slow.add("dial");
                phone.dial();
                Clock.run(answered ? 10_010 : 5010);
                same(1, phone.mPhone.ordinaryEmergencyDials);
                phone.mPhone.telecom.emergency = false;
                phone.mRadio.status(1, 130, 0, 0, 0);
                phone.mRadio.status(1, 2, 1, 0, 0);
                phone.mRadio.status(1, 132, 0, 0, 0);
                Clock.run(1);
                Call found = last(phone.mPhone);
                same(List.of("found", "alerting", "active"), found.events);
                // With this number Android joins it with the call that it has dialled.
                same(TelephonyManager.EMERGENCY + " false", found.number + " " + found.hidden);
                Clock.run(600_000);
                same(2, phone.mPhone.calls.size());
                found.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
                Clock.run(1);
                same(List.of("emergency dial", "hangup 1"), phone.mRadio.requests);
                phone.mRadio.status(1, 133, 0, 0, 16);
                Clock.run(1);
                same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, found.last());
            }
        }
    }

    /** The reset alone does not make the radio service forget the call. */
    void testCallAfterAResetIsShown() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.reset();
        Clock.run(1);
        same(1, phone.ordinaryEmergencyDials);
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        same(List.of("found", "active"), last(phone).events);
        same(TelephonyManager.EMERGENCY, last(phone).number);
    }

    /** The radio service does not report the id of a call that it does not count any more. */
    void testCallWithoutAReportedIdIsShown() throws Exception {
        for (int event : new int[] {2, 132}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            phone.dialEmergency();
            Clock.run(10_010);
            phone.radio.status(1, 131, 0, 20, 0);
            phone.radio.ended(1);
            Clock.run(1);
            same(1, phone.calls.size());
            phone.radio.status(1, event, 1, 20, 0);
            Clock.run(1);
            same(List.of("found", event == 2 ? "alerting" : "active"), last(phone).events);
        }
        // Nobody has dialled an emergency call.
        FakePhone.reset();
        FakePhone phone = new FakePhone().start();
        phone.radio.active(1);
        Clock.run(1);
        same(0, phone.calls.size());
    }

    /** An ordinary call has no id yet when only the connection is lost. */
    void testIdThatCameWithoutAConnection() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dial(NUMBER);
        fault(phone);
        same(true, phone.dialEmergency() == null);
        phone.radio.assigned(1);
        Clock.run(2000);
        phone.radio.status(1, 132, 0, 0, 0);
        Clock.run(1);
        same(List.of("found", "active"), last(phone).events);
        same(TelephonyManager.EMERGENCY, last(phone).number);
    }

    /** The modem has started anew without a word, and Android still shows the old call. */
    void testIdOfACallThatHasGoneWithoutAWord() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call old = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.radio.reset();
        Clock.run(1);
        same("active", old.last());
        Call next = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        same(true, old.isOver());
        same("active", next.last());
        Clock.run(10_000);
        same(0, phone.ordinaryEmergencyDials);
    }

    /** It has the id of a call whose end is held back, and that id was not reported again. */
    void testLateCallWhileAnEndIsHeldBack() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        Clock.run(10_010);
        Call ordinary = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(1);
        same("active", ordinary.last());
        phone.radio.active(1);
        Clock.run(1);
        same("ended 510", ordinary.last());
        same(List.of("found", "active"), last(phone).events);
    }

    /** The modem can repeat the call by itself, or Android can have dialled another one. */
    void testNewIdAfterItHasRung() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.sip(1, 180);
        phone.radio.assigned(2);
        phone.radio.active(2);
        Clock.run(1);
        same(List.of("dialing"), first.events);
        same(List.of("found", "active"), last(phone).events);
        // Android would join it with the first, which can still go on.
        same("", last(phone).number);
        phone.radio.ended(1);
        Clock.run(1);
        same("active", last(phone).last());
        same(0, phone.ordinaryEmergencyDials);
        same(List.of("emergency dial"), phone.radio.requests);
    }

    /** A second one on the ordinary path, while the first has outlived its SIM. */
    void testSecondEmergencyCallAfterTheSimHasChanged() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.changeSim(0, true);
        Clock.run(1000);
        same(true, phone.dialEmergency() == null);
        phone.radio.assigned(2);
        phone.radio.active(2);
        Clock.run(1);
        same(3, phone.calls.size());
        for (Call call : phone.calls.subList(1, 3)) {
            same(List.of("found", "active"), call.events);
        }
        phone.radio.ended(1);
        phone.radio.ended(2);
        Clock.run(1000);
        same(2, Collections.frequency(phone.radio.connection, "IMS callbacks"));
    }

    /** With this number Android joins it with its own call, also after a change of the SIM. */
    void testNumberOfALateCall() throws Exception {
        for (boolean changed : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            // A number that only the network counts as one for emergencies.
            String number = changed ? TelephonyManager.EMERGENCY : NUMBER;
            phone.dial(phone.feature, number, new ImsCallProfile(
                    ImsCallProfile.SERVICE_TYPE_EMERGENCY, ImsCallProfile.CALL_TYPE_VOICE));
            Clock.run(10_010);
            if (changed) phone.changeSim(0, true);
            Clock.run(1000);
            phone.radio.status(1, 130, 0, 0, 0);
            Clock.run(1);
            same("found " + number, last(phone).last() + " " + last(phone).number);
        }
    }

    /** Android would put it in the place of the one that goes on there. */
    void testLateCallHasNoNumberDuringAnotherOnTheOtherSlot() throws Exception {
        FakePhone phone = new FakePhone().start();
        FakeRadio second = phone.insertSecondSim();
        phone.dialEmergency();
        Clock.run(10_010);
        Call next = phone.dialEmergency(phone.secondSlot);
        second.assigned(1);
        second.active(1);
        phone.radio.assigned(1);
        Clock.run(1);
        same("found ", last(phone).last() + " " + last(phone).number);
        same("active", next.last());
    }

    void testIdReportedTwice() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(30_000);
        same(List.of("dialing", "active"), call.events);
        same(1, phone.calls.size());
    }

    /** The other one can have the id by now. */
    void testEndHeldBackWithAnotherEmergencyCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.radio.assigned(2);
        phone.radio.active(2);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(1);
        first.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("emergency dial"), phone.radio.requests);
        same("active", last(phone).last());
    }

    /** One that nobody has dialled through the service, with the number that the modem names. */
    void testCallOfAndroidsOrdinaryPathIsShown() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.telecom.emergency = true;
        phone.radio.assigned(1);
        phone.radio.alerting(1, true);
        phone.radio.active(1);
        Clock.run(30_000);
        same(List.of("found", "alerting", "active"), last(phone).events);
        same(FakeRadio.NUMBER, last(phone).number);
        phone.radio.ended(1);
        Clock.run(1);
        same(List.of(), phone.radio.requests);
        same(1, phone.calls.size());
    }

    /** Else it could stay after the end in the modem, and the next call get its id. */
    void testOrdinaryCallThatIsShownEndsWithAReset() throws Exception {
        for (boolean emergency : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            phone.telecom.emergency = emergency;
            phone.radio.assigned(1);
            phone.radio.active(1);
            Clock.run(1);
            same("active", last(phone).last());
            phone.telecom.emergency = false;
            phone.radio.reset();
            Clock.run(1);
            same(!emergency, last(phone).isOver());
        }
    }

    /** Only Android's profile marks it, and it has failed; or only the modem names the number. */
    void testCallThatMayBeAnEmergencyCallOutlivesAReset() throws Exception {
        for (boolean failed : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            if (failed) {
                phone.radio.nextError = 2;
                phone.dial(phone.feature, NUMBER, new ImsCallProfile(
                        ImsCallProfile.SERVICE_TYPE_EMERGENCY, ImsCallProfile.CALL_TYPE_VOICE));
            }
            phone.radio.status(1, 130, 0, 0, 0, failed ? NUMBER : TelephonyManager.EMERGENCY);
            phone.radio.active(1);
            Clock.run(1);
            phone.telecom.emergency = false;
            phone.radio.reset();
            Clock.run(1);
            same("active", last(phone).last());
        }
    }

    /** Another one can be on Android's ordinary path, and have the id by now. */
    void testHangUpOfACallThatMayBeGone() throws Exception {
        for (boolean another : new boolean[] {true, false}) {
            for (boolean reset : new boolean[] {true, false}) {
                FakePhone.reset();
                FakePhone phone = new FakePhone().start();
                Call call = phone.dialEmergency();
                phone.radio.assigned(1);
                phone.radio.active(1);
                if (reset) {
                    phone.radio.reset();
                } else {
                    phone.radio.network(0, -1);
                    phone.radio.ended(1);
                }
                Clock.run(1);
                same("active", call.last());
                if (another) phone.ask(TelephonyManager.EMERGENCY);
                call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
                Clock.run(1);
                same(another ? List.of("emergency dial") : List.of("emergency dial", "hangup 1"),
                        phone.radio.requests);
                same(another || !reset, call.isOver());
                Clock.run(5000);
                same(true, call.isOver());
            }
        }
    }

    /** The modem gives an id only to a new call. */
    void testNewCallWithTheIdOfOneThatMayBeGone() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call old = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.radio.reset();
        phone.ask(TelephonyManager.EMERGENCY);
        phone.radio.assigned(1);
        Clock.run(1);
        same(true, old.isOver());
        same("found", last(phone).last());
        Clock.run(1000);
        last(phone).call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("emergency dial", "hangup 1"), phone.radio.requests);
    }

    /** The number of an emergency call is not given to a later one. */
    void testNumberIsForgottenWithTheNextCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.ended(1);
        Clock.run(1);
        activeCall(phone);
        phone.radio.assigned(2);
        Clock.run(1);
        same("found " + FakeRadio.NUMBER, last(phone).last() + " " + last(phone).number);
    }

    /**
     * The end of the first is held back when the user ends it, and an emergency call that Android
     * has given up can have the id by then.
     */
    void testEndHeldBackAfterALateEmergencyCall() throws Exception {
        for (boolean late : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = phone.dialEmergency();
            if (late) {
                Clock.run(10_010);
                phone.radio.slow.add("dial");
                call = phone.dialEmergency();
            }
            phone.radio.assigned(1);
            phone.radio.active(1);
            phone.radio.network(0, -1);
            phone.radio.ended(1);
            Clock.run(1);
            phone.radio.requests.clear();
            call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            same(late ? List.of() : List.of("hangup 1"), phone.radio.requests);
        }
    }

    /** One of long ago, or only a question about one, does not hold back an ordinary hang-up. */
    void testHangUpDuringAMoveLongAfterAnEmergencyCall() throws Exception {
        for (boolean dialled : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            if (dialled) {
                phone.dialEmergency().call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
                phone.radio.assigned(1);
                phone.radio.ended(1);
            } else {
                phone.ask(TelephonyManager.EMERGENCY);
            }
            Clock.run(1);
            phone.telecom.emergency = false;
            phone.radio.requests.clear();
            Call call = ringingCall(phone);
            phone.radio.active(2);
            phone.radio.network(0, -1);
            phone.radio.ended(2);
            Clock.run(1);
            same("active", call.last());
            call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            same(List.of("hangup 2"), phone.radio.requests);
        }
    }

    /** The user ends the next call before it has an id, and the SIM has changed in between. */
    void testLateIdIsNotTakenForThatOfTheNextCall() throws Exception {
        for (boolean changed : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            phone.dialEmergency();
            Clock.run(10_010);
            phone.telecom.emergency = false;
            if (changed) phone.changeSim(0, true);
            Clock.run(100);
            phone.radio.slow.add("dial");
            phone.dial(NUMBER).call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            phone.radio.assigned(1);
            Clock.run(1);
            phone.radio.answer();
            phone.radio.assigned(2);
            Clock.run(1);
            same(List.of("emergency dial", "dial", "hangup 2"), phone.radio.requests);
        }
    }

    /** The modem can give the emergency call its id after all, and has none for the next call. */
    void testLateIdIsNotHungUpUntilTheModemStartsAnew() throws Exception {
        Event reset = phone -> phone.mRadio.reset();
        for (Event event : List.<Event>of(phone -> { }, phone -> phone.mPhone.changeSim(0, true),
                reset)) {
            Phone phone = Phone.REGISTERED;
            phone.start();
            phone.dial();
            Clock.run(10_010);
            phone.mPhone.telecom.emergency = false;
            event.happens(phone);
            Clock.run(100);
            phone.mPhone.dial(NUMBER);
            Clock.run(5000);
            phone.mRadio.requests.clear();
            phone.mRadio.assigned(1);
            Clock.run(1);
            same(event == reset ? List.of("hangup 1") : List.of(), phone.mRadio.requests);
            same(event != reset, last(phone.mPhone).last().equals("found"));
        }
    }

    /** Telecom waits for the end of the IMS call before Android dials. */
    void testErrorOfACallDialledBeforeTheEmergencyCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.slow.add("dial");
        Call ours = phone.dial(NUMBER);
        phone.ask(TelephonyManager.EMERGENCY);
        phone.radio.nextError = 2;
        phone.radio.answer();
        Clock.run(1);
        same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " 2", ours.last());
    }

    /** On Android's ordinary path: the id belongs to the emergency call, or may do so. */
    void testEmergencyCallWhileOursWaitsForItsId() throws Exception {
        for (boolean asked : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call ours = phone.dial(NUMBER);
            ours.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            phone.radio.registration(0);
            if (asked) phone.ask(TelephonyManager.EMERGENCY);
            else same(LEFT, phone.dial(TelephonyManager.EMERGENCY).last());
            phone.radio.assigned(1);
            phone.radio.active(1);
            phone.radio.ended(1);
            Clock.run(30_000);
            // Neither does the time without an id make the next one ours.
            phone.radio.assigned(1);
            Clock.run(1);
            same(List.of("dial"), phone.radio.requests);
        }
    }

    /** With a SIM the modem has to know the number, as on Android's ordinary path. */
    void testUnknownRouting() throws Exception {
        for (Phone phone : Phone.values()) {
            for (int routing : new int[] {EmergencyNumber.EMERGENCY_CALL_ROUTING_UNKNOWN,
                    EmergencyNumber.EMERGENCY_CALL_ROUTING_NORMAL}) {
                phone.start();
                ImsCallProfile profile = FakePhone.emergencyProfile(
                        EmergencyNumber.EMERGENCY_NUMBER_SOURCE_DATABASE);
                profile.setEmergencyCallRouting(routing);
                phone.mPhone.dial(phone.mFeature, TelephonyManager.EMERGENCY, profile);
                int sent = phone == Phone.WITHOUT_SIM
                        && routing == EmergencyNumber.EMERGENCY_CALL_ROUTING_UNKNOWN
                        ? EmergencyNumber.EMERGENCY_CALL_ROUTING_EMERGENCY : routing;
                same("" + sent, phone.mRadio.dialled.get(0).split(" ")[4]);
                logged("emergency dial, routing " + sent, true);
            }
        }
    }

    /** Android asks again while it already has one, and then takes its ordinary path. */
    void testQuestionLeavesAnEmergencyCallItsId() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.ask(TelephonyManager.EMERGENCY);
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        same("active", call.last());
    }

    /** The user ends one that has no id, and Android dials the next on its ordinary path. */
    void testNextEmergencyCallIsNotTakenForTheOneThatTheUserHasEnded() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        phone.ask(TelephonyManager.EMERGENCY);
        phone.radio.assigned(1);
        Clock.run(10_000);
        same(List.of("emergency dial"), phone.radio.requests);
        same(true, call.isOver());
    }

    /** Android dials it only after the end of the IMS call, and that must not take longer than ever. */
    void testEmergencyCallThatWaitsForTheEndOfOurs() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call ours = phone.dial(NUMBER);
        phone.telecom.emergency = true;
        ours.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        phone.radio.assigned(1);
        Clock.run(1);
        same(List.of("dial", "hangup 1"), phone.radio.requests);
        phone.radio.ended(1);
        Clock.run(1);
        same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, ours.last());
    }

    /**
     * Telecom ends or refuses the IMS call before it lets Android dial. It waits 5 s for that, does not
     * count the emergency call yet, and gives that one up if ours is still there.
     */
    void testOrdinaryCallEndsBeforeTelecomGivesTheEmergencyCallUp() throws Exception {
        // Without an id, with a late one, with one, answered, and ringing.
        for (int state = 0; state < 5; state++) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call ours = state == 3 ? activeCall(phone) : state == 4 ? ringingCall(phone)
                    : phone.dial(NUMBER);
            if (state == 2) phone.radio.assigned(1);
            Clock.run(1);
            if (state == 4) ours.call.reject(ImsReasonInfo.CODE_USER_DECLINE);
            else ours.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(2900);
            if (state == 1) phone.radio.assigned(1);
            // Telecom has started its own 5 s before Android asks this service.
            Clock.run(1600);
            same(state + " true", state + " " + ours.isOver());
            same(state == 0 ? 0 : 1, Collections.frequency(phone.radio.requests,
                    state == 4 ? "hangup 2" : "hangup 1"));
        }
    }

    /** Android holds or ends the IMS call first, and the modem does not answer. */
    void testEmergencyCallWaitsAtMostASecondForAnother() throws Exception {
        for (boolean before : new boolean[] {true, false}) {
            for (boolean hold : new boolean[] {true, false}) {
                FakePhone.reset();
                FakePhone phone = new FakePhone().start();
                Call ours = activeCall(phone);
                if (!before) phone.telecom.emergency = true;
                if (hold) ours.call.hold();
                else ours.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
                Clock.run(before ? 500 : 990);
                // Android had asked for it already.
                if (before) {
                    phone.ask(TelephonyManager.EMERGENCY);
                    Clock.run(990);
                }
                same("active", ours.last());
                Clock.run(20);
                same(hold ? "not held" : "ended " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR,
                        ours.last());
            }
        }
    }

    /** Only while there is an emergency call. Later a weak network may need longer. */
    void testResumeAfterAnEmergencyCallHasItsUsualTime() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call ours = activeCall(phone);
        ours.call.hold();
        phone.radio.held(1);
        Clock.run(1);
        phone.dialEmergency().call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        phone.radio.assigned(2);
        phone.radio.ended(2);
        Clock.run(1);
        phone.telecom.emergency = false;
        ours.call.resume();
        Clock.run(9000);
        same("held", ours.last());
        phone.radio.active(1);
        Clock.run(1);
        same("active again", ours.last());
    }

    /**
     * Telecom refuses a second one only while the first is dialled. Later Android holds the first,
     * and ends it if that fails. The first is worth more time than an ordinary call.
     */
    void testSecondEmergencyCallWaitsAtMostFourSecondsForTheFirst() throws Exception {
        for (boolean before : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call first = phone.dialEmergency();
            phone.radio.assigned(1);
            phone.radio.active(1);
            Clock.run(1);
            if (!before) phone.ask(TelephonyManager.EMERGENCY);
            first.call.hold();
            if (before) phone.ask(TelephonyManager.EMERGENCY);
            Clock.run(2990);
            same("active", first.last());
            Clock.run(20);
            same("not held", first.last());
            first.call.terminate(ImsReasonInfo.CODE_UNSPECIFIED);
            Clock.run(990);
            same("not held", first.last());
            Clock.run(20);
            same(true, first.isOver());
        }
    }

    /** The user has ended the first, and dials the second at once. */
    void testSecondEmergencyCallWaitsAtMostASecondForTheEndOfTheFirst() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        first.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(500);
        phone.ask(TelephonyManager.EMERGENCY);
        Clock.run(990);
        same("active", first.last());
        Clock.run(20);
        same(true, first.isOver());
    }

    /** The IMS call has ended in the modem, but Android shows it until the move to 3G is settled. */
    void testEmergencyCallHasTheIdOfTheEndThatIsHeldBack() throws Exception {
        for (boolean idFirst : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call ours = activeCall(phone);
            phone.radio.network(0, -1);
            phone.radio.ended(1);
            Clock.run(1);
            same("active", ours.last());
            phone.telecom.emergency = true;
            if (idFirst) phone.radio.assigned(1);
            ours.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            same(idFirst ? "ended 510" : "ended 501", ours.last());
            if (!idFirst) phone.radio.assigned(1);
            phone.radio.status(1, 132, 0, 0, 0);
            Clock.run(30_000);
            same(List.of(), phone.radio.requests);
        }
    }

    /** The modem may move the call to 3G, and Android may never hear of it. */
    void testMoveTo3g() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.radio.network(0, -1);
        Clock.run(600_000);
        same("active", call.last());
        phone.radio.ended(1);
        Clock.run(1);
        same("ended 510", call.last());
        same(List.of("emergency dial"), phone.radio.requests);
    }

    void testEndDuringAMoveBeforeTheNetworkAnswers() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(4_990);
        same(List.of(), call.events);
        Clock.run(20);
        same(List.of(LEFT), call.events);
    }

    void testEndedByTheUserDuringAMove() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(1);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("emergency dial", "hangup 1"), phone.radio.requests);
        same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, call.last());
    }

    /** The modem would dial: the vendor's library drops the mark of a test. */
    void testTestOfAnEmergencyNumberIsNotDialled() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(TelephonyManager.EMERGENCY, FakePhone.emergencyProfile(
                EmergencyNumber.EMERGENCY_NUMBER_SOURCE_TEST));
        same("failed " + ImsReasonInfo.CODE_LOCAL_CALL_DECLINE + " 0", call.last());
        same(List.of(), phone.radio.requests);
        same(0, phone.ordinaryEmergencyDials);
    }

    /** The operator does not list the number, but another list does. */
    void testOrdinaryCallToAnEmergencyNumber() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(TelephonyManager.EMERGENCY,
                ImsCallProfile.SERVICE_TYPE_NORMAL);
        same(List.of("dial"), phone.radio.requests);
        phone.radio.assigned(1);
        phone.radio.ended(1);
        Clock.run(1);
        same(List.of(LEFT), call.events);
    }

    void testEmergencyNetworkOfASlotWithoutASim() throws Exception {
        Phone phone = Phone.WITHOUT_SIM;
        phone.start();
        phone.assigned();
        phone.mRadio.networkWanted(7, 1, "emergency");
        Clock.run(100);
        same(true, phone.mPhone.connectivity.last.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_EIMS));
        // Android serves a request that names no slot from that of the call.
        same(true, phone.mPhone.connectivity.last.getNetworkSpecifier() == null);
        same(true, phone.mRadio.network.contains("confirm 7 1"));
    }

    /** Also one on Android's ordinary path. */
    void testVolteStaysOnInTheModemDuringAnEmergencyCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.telecom.emergency = true;
        switchVolte(phone, false);
        same(0, switched(phone.radio, false));
        same(false, phone.hasVoice());
        phone.telecom.emergency = false;
        switchVolte(phone, false);
        same(1, switched(phone.radio, false));
        // Only the switch to "off" waits.
        phone.telecom.emergency = true;
        phone.radio.connection.clear();
        switchVolte(phone, true);
        same(1, switched(phone.radio, true));
        // Ours, of which Telecom need not know any more.
        phone.dialEmergency();
        phone.telecom.emergency = false;
        switchVolte(phone, false);
        same(0, switched(phone.radio, false));
    }

    /** What makes Android forget its calls and create new features. */
    private interface Change {
        void happens(FakePhone phone) throws Exception;
    }

    private static final List<Change> CHANGES = List.of(phone -> phone.changeSim(0, true),
            phone -> phone.changeSim(0, false), FakePhone::restart,
            phone -> {
                phone.changeSim(0, false);
                phone.changeSim(0, true);
            });

    private static Call last(FakePhone phone) {
        return phone.calls.get(phone.calls.size() - 1);
    }

    /** Android ends its calls then, as if the user did so. */
    void testGoesOnWhenTheSimChangesOrThePhoneProcessEnds() throws Exception {
        for (Change change : CHANGES) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call ordinary = activeCall(phone);
            ordinary.call.hold();
            Clock.run(1);
            phone.radio.held(1);
            phone.dialEmergency();
            phone.radio.networkWanted(7, 1, "emergency");
            phone.radio.assigned(2);
            phone.radio.active(2);
            Clock.run(100);
            Object network = phone.connectivity.requests.get(1);
            phone.radio.requests.clear();
            change.happens(phone);
            Clock.run(60_000);
            same(List.of("hangup 1"), phone.radio.requests);
            same(1, Collections.frequency(phone.radio.connection, "IMS callbacks"));
            same(true, phone.connectivity.requests.contains(network));
            same(true, phone.dump().contains("call 2 emergency ESTABLISHED"));
            // Another one takes Android's ordinary path meanwhile.
            same(true, phone.dialEmergency() == null);

            // The user finds it in Android, and ends it.
            Call found = last(phone);
            same(List.of("found", "active"), found.events);
            same(TelephonyManager.EMERGENCY, found.number);
            found.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            same(List.of("hangup 1", "hangup 2"), phone.radio.requests);
            phone.radio.ended(2);
            Clock.run(1);
            same("ended " + ImsReasonInfo.CODE_USER_TERMINATED, found.last());

            // Only now does the slot belong to the next one.
            same(2, Collections.frequency(phone.radio.connection, "IMS callbacks"));
            same(false, phone.connectivity.requests.contains(network));
            phone.telecom.emergency = false;
            Clock.run(100);
            if (change != CHANGES.get(1)) same(true, phone.hasVoice());
        }
    }

    /** Android has forgotten the call, and cannot dial it again. */
    void testSimChangesBeforeTheNetworkAnswers() throws Exception {
        for (Change change : CHANGES) {
            for (boolean id : new boolean[] {true, false}) {
                FakePhone.reset();
                FakePhone phone = new FakePhone().start();
                phone.dialEmergency();
                if (id) phone.radio.assigned(1);
                Clock.run(1);
                change.happens(phone);
                if (!id) phone.radio.assigned(1);
                Call found = last(phone);
                same(List.of("found"), found.events);
                phone.radio.alerting(1, true);
                phone.radio.ended(1);
                Clock.run(1);
                same(List.of("found", "alerting", "ended 510"), found.events);
                same(0, phone.ordinaryEmergencyDials);
                same(List.of("emergency dial"), phone.radio.requests);
            }
        }
    }

    /** Android tells its present feature of the move, and the radio service may report no end. */
    void testMoveTo3gAfterTheSimHasChanged() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.changeSim(0, true);
        srvccStarted(phone);
        phone.feature.notifySrvccCompleted();
        Clock.run(1);
        same(2, Collections.frequency(phone.radio.connection, "IMS callbacks"));
        same(List.of("found", "active"), last(phone).events);
        same(List.of("emergency dial"), phone.radio.requests);
    }

    /** Android takes over only the calls that it knows through that slot. */
    void testMoveTo3gOfACallShownThroughTheOtherSlot() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.insertSecondSim();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        phone.changeSim(0, false);
        srvccStarted(phone);
        phone.feature.notifySrvccCompleted();
        Clock.run(60_000);
        same(List.of("found", "active"), last(phone).events);
        last(phone).call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("emergency dial", "hangup 1"), phone.radio.requests);
    }

    void testHeldWhenTheSimChanges() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        call.call.hold();
        phone.radio.held(1);
        Clock.run(1);
        phone.changeSim(0, true);
        same(List.of("found", "active", "held"), last(phone).events);
    }

    /** Android removes them before it lets the service go, but this must not depend on it. */
    void testNewServiceWithoutTheRemovalOfTheOldFeatures() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.service.onDestroy();
        phone.bind();
        Clock.run(100);
        same("ended " + ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, call.last());
        same(true, phone.hasVoice());
    }

    void testLateNewsOfTheEndOfThePhoneProcess() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        Binder process = phone.process;
        phone.service.onDestroy();
        phone.bind();
        Clock.run(1);
        process.die();
        Clock.run(1);
        Call found = last(phone);
        same(List.of("found", "active"), found.events);
        // Android itself does so at once, the user later.
        Clock.run(1000);
        found.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("emergency dial", "hangup 1"), phone.radio.requests);
    }

    /**
     * Android has no phone account for the call yet, and drops it without a word, or still has the
     * old one, and hangs it up like the user.
     */
    void testShownUntilTelecomHasIt() throws Exception {
        for (FakePhone.Accounts state : List.of(FakePhone.Accounts.MISSING,
                FakePhone.Accounts.STALE)) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            phone.dialEmergency();
            phone.radio.assigned(1);
            phone.radio.active(1);
            Clock.run(1);
            phone.accounts = state;
            phone.changeSim(0, false);
            Clock.run(2500);
            same(true, last(phone).hidden);
            phone.accounts = FakePhone.Accounts.READY;
            Clock.run(1000);
            Call found = last(phone);
            same("false [found, active]", found.hidden + " " + found.events);
            same(TelephonyManager.EMERGENCY, found.number);
            same(4, phone.calls.size());
            // Android keeps none of the others.
            same(3L, phone.calls.stream().filter(Call::isOver).count());
            Clock.run(60_000);
            same(4, phone.calls.size());
            same(List.of("emergency dial"), phone.radio.requests);
            found.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            same(List.of("emergency dial", "hangup 1"), phone.radio.requests);
        }
    }

    /** Telecom can count another emergency call, and Android have hung up this one. */
    void testShownAgainAlthoughTelecomCountsAnother() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.accounts = FakePhone.Accounts.STALE;
        phone.changeSim(0, false);
        Clock.run(1);
        phone.accounts = FakePhone.Accounts.READY;
        phone.telecom.emergency = true;
        Clock.run(1000);
        same("false [found, active]", last(phone).hidden + " " + last(phone).events);
        same(List.of("emergency dial"), phone.radio.requests);
    }

    /** Only an emergency call has to outlive a hang-up that is Android's own. */
    void testShownOrdinaryCallCanBeEndedAtOnce() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        last(phone).call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("hangup 1"), phone.radio.requests);
    }

    /** Whatever the reason: then the user must still be able to end it. */
    void testEndedByTheUserAlthoughTelecomDoesNotCountIt() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        phone.accounts = FakePhone.Accounts.MISSING;
        phone.changeSim(0, true);
        Clock.run(20_000);
        // Shown at 0, 1, 3, 7 s, and so on.
        same(8, phone.calls.size());
        last(phone).call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        Clock.run(1);
        same(List.of("emergency dial", "hangup 1"), phone.radio.requests);
    }

    /** Android refuses the call as such, for example while the phone process is about to end. */
    void testShownAgainIfAndroidDoesNotTakeIt() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.takesCalls = false;
        phone.changeSim(0, true);
        same(1, phone.calls.size());
        logged("NOT TAKEN BY ANDROID", true);
        phone.takesCalls = true;
        Clock.run(1000);
        same(List.of("found", "active"), last(phone).events);
    }

    /** Android has a phone account only for the slot with a SIM, or for the first one. */
    void testShownThroughASlotThatHasAPhoneAccount() throws Exception {
        for (boolean second : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            FakeRadio radio = phone.insertSecondSim();
            FakeRadio used = second ? radio : phone.radio;
            phone.dialEmergency(second ? phone.secondSlot : phone.feature);
            used.assigned(1);
            used.active(1);
            Clock.run(1);
            // It is shown through the other slot, whose SIM changes, and is then taken out too.
            phone.changeSim(second ? 1 : 0, false);
            same(second ? phone.feature : phone.secondSlot, last(phone).feature);
            Clock.run(1500);
            for (boolean present : new boolean[] {true, false}) {
                phone.changeSim(second ? 0 : 1, present);
                Clock.run(1500);
                Call found = last(phone);
                same("false [found, active]", found.hidden + " " + found.events);
            }
            same(phone.feature, last(phone).feature);
            same(List.of("emergency dial"), used.requests);
            last(phone).call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
            Clock.run(1);
            same(List.of("emergency dial", "hangup 1"), used.requests);
        }
    }

    /** The user has ended it: nothing to show, and the next slot follows its end. */
    void testSimChangesAfterTheUserHasEndedTheCall() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        phone.changeSim(0, true);
        same(1, phone.calls.size());
        Clock.run(5000);
        same("lost", call.last());
        same(2, Collections.frequency(phone.radio.connection, "IMS callbacks"));
    }

    void testRadioServiceEndsAfterTheSimHasChanged() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.dialEmergency();
        phone.radio.assigned(1);
        phone.radio.active(1);
        phone.changeSim(0, true);
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        phone.radio.die();
        Clock.run(1);
        same(true, last(phone).last().startsWith("ended"));
        same(1, Collections.frequency(radio.connection, "IMS callbacks"));
    }

    void testCallbackModeIsReportedToAndroid() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.unguarded = 0;
        phone.radio.callbackMode(true);
        phone.radio.callbackMode(false);
        Clock.run(1);
        same(List.of(true, false), phone.callbackMode);
        same(NONE_WAITING, phone.radio.unacknowledged);
        same(0, phone.radio.unguarded);
        // Without the phone process.
        phone.end();
        phone.radio.callbackMode(true);
        Clock.run(1);
    }

    /** Android dials an ordinary call only after the report, so there has to be one. */
    void testAndroidLeavesTheCallbackMode() throws Exception {
        FakePhone phone = new FakePhone().start();
        for (int error : new int[] {0, 2}) {
            phone.radio.nextError = error;
            phone.feature.getEcbmInterface().exitEmergencyCallbackMode();
            Clock.run(1);
        }
        same(List.of("leave callback mode", "leave callback mode"), phone.radio.requests);
        same(List.of(false, false), phone.callbackMode);
        phone.radio.slow.add("leave callback mode");
        phone.feature.getEcbmInterface().exitEmergencyCallbackMode();
        Clock.run(5000);
        same(3, phone.callbackMode.size());
        phone.radio.die();
        phone.feature.getEcbmInterface().exitEmergencyCallbackMode();
        Clock.run(1);
        same(4, phone.callbackMode.size());
    }
}
