// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Clock;
import android.os.PowerManager;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.feature.ImsFeature;
import android.util.Log;

import org.type10.mediatekims.FakePhone.Call;

import java.util.Collections;
import java.util.List;

/** Faults of the service itself, and the end of a slot or of the phone process. */
final class FaultTest extends TestCase {
    private static void fault(FakePhone phone) throws Exception {
        phone.connectivity.fault = NUMBER;
        phone.radio.networkWanted(5, 1, "emergency");
        Clock.run(1);
        phone.connectivity.fault = null;
        expectFault();
    }

    /** The service survives a fault, so every other one makes the test fail at its end. */
    private static void expectFault() {
        String fault = "FAULT java.lang.IllegalStateException";
        logged(fault, true);
        logged(NUMBER, false);
        Log.LINES.removeIf(line -> line.contains(fault));
    }

    void testFaultStartsTheSlotAnew() throws Exception {
        FakePhone phone = new FakePhone().start();
        FakeRadio second = phone.insertSecondSim();
        List<String> connection = List.copyOf(phone.radio.connection);
        Call call = activeCall(phone);
        fault(phone);
        same(List.of("hangup 1"), phone.radio.requests);
        same("ended " + ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, call.last());
        same(false, phone.hasVoice());
        Clock.run(2000);
        same(true, phone.hasVoice());
        // Without the last request, which followed the start of the modem.
        same(connection.subList(0, connection.size() - 1), phone.radio.connection.subList(
                connection.size(), phone.radio.connection.size()));
        same(connection, second.connection);
        activeCall(phone);
    }

    /** A phone that sleeps in this second would be without calls until something else wakes it. */
    void testStaysAwakeUntilTheSlotHasStartedAnew() throws Exception {
        for (boolean fault : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            if (fault) fault(phone);
            else phone.radio.die();
            Clock.run(500);
            same(1, PowerManager.holds());
            Clock.run(2000);
            same(0, PowerManager.holds());
            same(fault, phone.hasVoice());
        }
    }

    void testFaultWhileTheCallsAreHungUp() throws Exception {
        for (boolean removed : new boolean[] {true, false}) {
            FakePhone.reset();
            FakePhone phone = new FakePhone().start();
            Call call = activeCall(phone);
            phone.radio.hangUpThrows = true;
            if (removed) {
                phone.controller.removeImsFeature(0, ImsFeature.FEATURE_MMTEL, false);
                Clock.run(1);
                expectFault();
            } else {
                fault(phone);
            }
            Clock.run(3000);
            same("ended " + ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, call.last());
            same(removed ? 1 : 2, Collections.frequency(phone.radio.connection, "IMS callbacks"));
            same(!removed, phone.hasVoice());
        }
    }

    void testSecondFaultWithinAMinuteOnlyDropsTheEvent() throws Exception {
        FakePhone phone = new FakePhone().start();
        fault(phone);
        Clock.run(2000);
        Call call = activeCall(phone);
        fault(phone);
        Clock.run(55_000);
        fault(phone);
        Clock.run(1000);
        same("active", call.last());
        same(List.of(), phone.radio.requests);
        Clock.run(2000);
        fault(phone);
        same(List.of("hangup 1"), phone.radio.requests);
    }

    void testFaultOfEveryConnection() throws Exception {
        FakePhone phone = new FakePhone();
        phone.connectivity.fault = "";
        phone.start();
        Clock.run(30_000);
        expectFault();
        same(2, Collections.frequency(phone.radio.connection, "IMS callbacks"));
        same(true, Clock.isIdle());
        // It works again as soon as the fault is gone.
        phone.connectivity.fault = null;
        phone.radio.networkWanted(3, 1);
        Clock.run(100);
        same(true, phone.hasVoice());
    }

    /** Also one on Android's ordinary path, of which this service knows nothing. */
    void testFaultDuringAnEmergencyCallOnlyDropsTheEvent() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.telecom.emergency = true;
        List<String> connection = List.copyOf(phone.radio.connection);
        Object network = phone.connectivity.requests.get(0);
        fault(phone);
        Clock.run(5000);
        same(connection, phone.radio.connection);
        same(true, phone.connectivity.requests.contains(network));
        same(List.of(), phone.radio.requests);
    }

    /** What cannot be asked counts as an emergency call. */
    void testUnknownStateOfTelecomCountsAsEmergencyCall() throws Exception {
        FakePhone phone = failedCall();
        phone.telecom.broken = true;
        phone.radio.assigned(1);
        fault(phone);
        switchVolte(phone, false);
        Clock.run(5000);
        same(List.of(), phone.radio.requests);
        same(1, Collections.frequency(phone.radio.connection, "IMS callbacks"));
        same(0, switched(phone.radio, false));
    }

    void testFaultInAnEventDoesNotKeepThePhoneAwake() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.telecom.emergency = true;
        phone.connectivity.fault = "";
        phone.radio.networkWanted(5, 1, "emergency");
        Clock.run(1);
        expectFault();
        same(0, PowerManager.holds());
    }

    void testNetworkWithoutANameIsNoFault() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        phone.radio.networkWanted(3, 1, null);
        Clock.run(2000);
        same("active", call.last());
    }

    void testRemovedFeatureLetsEverythingGo() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        // Of Android's ordinary path.
        phone.radio.status(2, 0, 0, 0, 0);
        phone.radio.status(2, 132, 0, 0, 0);
        phone.controller.removeImsFeature(0, ImsFeature.FEATURE_MMTEL, false);
        Clock.run(1);
        same("ended " + ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, call.last());
        same(List.of("hangup 1"), phone.radio.requests);
        same(false, phone.hasVoice());
        same(0, phone.radio.deathRecipients());
        same(0, phone.connectivity.requests.size());
        same(true, phone.telephony.power == null);
        // The modem does not know, and goes on. Its events do not keep the phone awake.
        phone.radio.incoming(1, 100, 20);
        phone.radio.ringing(1);
        phone.radio.registration(1);
        phone.radio.unusedEvents();
        Clock.run(10_000);
        same(NONE_WAITING, phone.radio.unacknowledged);
        same(false, phone.hasVoice());
        same(List.of("hangup 1"), phone.radio.requests);
    }

    void testRemovedFeatureHangsUpNoCallThatIsOver() throws Exception {
        FakePhone phone = new FakePhone().start();
        activeCall(phone);
        Call second = ringingCall(phone);
        second.call.reject(ImsReasonInfo.CODE_USER_DECLINE);
        phone.radio.network(0, -1);
        phone.radio.ended(1);
        Clock.run(1);
        phone.controller.removeImsFeature(0, ImsFeature.FEATURE_MMTEL, false);
        Clock.run(1);
        same(List.of("hangup 2"), phone.radio.requests);
    }

    /** Reports about the calls fail before the news of the end arrives, and after it. */
    void testPhoneProcessEndsDuringCalls() throws Exception {
        FakePhone phone = new FakePhone().start();
        activeCall(phone);
        ringingCall(phone);
        phone.end();
        phone.radio.ended(2);
        phone.radio.incoming(2, 101, 20);
        phone.radio.ringing(2);
        Clock.run(1);
        same(2, phone.calls.size());
        same(List.of("allow 1 2 101", "hangup 2"), phone.radio.requests);
        phone.reportEnd();
        Clock.run(1);
        same(List.of("allow 1 2 101", "hangup 2", "hangup 1"), phone.radio.requests);
        same(0, phone.radio.deathRecipients());
        same(0, phone.connectivity.requests.size());
        Clock.run(30_000);
        same(true, Clock.isIdle());
    }

    void testFeatureRemovedWithoutARadioServiceStaysAway() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.die();
        Clock.run(1);
        phone.controller.removeImsFeature(0, ImsFeature.FEATURE_MMTEL, false);
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        Clock.run(5000);
        same(List.of(), radio.connection);
    }
}
