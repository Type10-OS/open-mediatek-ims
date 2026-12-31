// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import static android.telephony.ims.feature.MmTelFeature.PROCESS_CALL_IMS;

import static org.type10.mediatekims.FakePhone.SUB_ID;

import android.hardware.radio.RadioIndicationType;
import android.hardware.radio.voice.IRadioVoice;
import android.net.NetworkCapabilities;
import android.net.TelephonyNetworkSpecifier;
import android.os.Clock;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.ServiceManager;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsReasonInfo;

import org.type10.mediatekims.FakePhone.Call;

import java.util.List;

/** The connection to the radio service and the networks of the modem. */
final class RadioTest extends TestCase {
    void testRequestsOfTheConnection() throws Exception {
        FakePhone phone = new FakePhone().start();
        same(List.of("IMS callbacks", "call callbacks", "standard call callbacks", "networks 1",
                "report", "feature [0, 13, 1, 1]",
                // The modem resets the networks when an app connects.
                "networks 1"), phone.radio.connection);
        same(List.of("notify", "notify", "confirm 2 1"), phone.radio.network);
    }

    /** Until then the radio service keeps the phone awake. */
    void testEachServiceGetsItsAcknowledgements() throws Exception {
        FakePhone phone = new FakePhone().start();
        for (boolean wanted : new boolean[] {true, false}) {
            phone.radio.answersWantAcks = wanted;
            phone.radio.unusedEvents();
            logged("other IMS event 11", true);
            // This one would fill the log.
            logged("other IMS event 24", false);
            Call first = activeCall(phone);
            Call second = ringingCall(phone);
            first.call.hold();
            Clock.run(1);
            same(NONE_WAITING, phone.radio.unacknowledged);
            phone.radio.ended(1);
            phone.radio.ended(2);
            Clock.run(1);
        }
    }

    void testQuestionForTheVersionIsNoEvent() throws Exception {
        same(false, new FakePhone().start().radio.tellsVersion());
    }

    void testEachSlotHasItsOwnRadioService() throws Exception {
        FakePhone phone = new FakePhone().start();
        int requests = phone.radio.connection.size();
        FakeRadio second = phone.insertSecondSim();
        same(true, second.hasVoiceClient());
        same(requests, phone.radio.connection.size());
    }

    void testNetworkFollowsTheModem() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.network.clear();
        // The network is up already: only the id is new.
        phone.radio.networkWanted(3, 1);
        Clock.run(1);
        same(List.of("confirm 3 1"), phone.radio.network);
        phone.radio.networkWanted(3, 0);
        Clock.run(1);
        same(List.of("confirm 3 1", "confirm 3 0"), phone.radio.network);
        same(0, phone.connectivity.requests.size());
        phone.radio.networkWanted(4, 1);
        Clock.run(100);
        same(List.of("confirm 3 1", "confirm 3 0", "confirm 4 1"), phone.radio.network);
        same(1, phone.connectivity.requests.size());
    }

    void testNetworksThatTheModemAsksFor() throws Exception {
        FakePhone phone = new FakePhone().start();
        TelephonyNetworkSpecifier sim =
                new TelephonyNetworkSpecifier.Builder().setSubscriptionId(SUB_ID).build();
        same(true, phone.connectivity.last.hasCapability(NetworkCapabilities.NET_CAPABILITY_IMS));
        same(sim, phone.connectivity.last.getNetworkSpecifier());
        phone.radio.networkWanted(3, 1, "emergency");
        Clock.run(1);
        same(true, phone.connectivity.last.hasCapability(NetworkCapabilities.NET_CAPABILITY_EIMS));
        same(sim, phone.connectivity.last.getNetworkSpecifier());
        phone.radio.networkWanted(4, 1, "default");
        Clock.run(1);
        same(2, phone.connectivity.requests.size());
    }

    void testLostNetworkIsConfirmedWhenItReturns() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.network.clear();
        phone.connectivity.requests.get(0).onLost(null);
        phone.radio.networkWanted(3, 1);
        Clock.run(1);
        same(List.of(), phone.radio.network);
        phone.connectivity.requests.get(0).onAvailable(null);
        Clock.run(1);
        same(List.of("confirm 3 1"), phone.radio.network);
    }

    /** The network came up just when the modem gave it back. */
    void testNetworkThatIsNoLongerWantedIsNotConfirmed() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.network.clear();
        phone.radio.networkWanted(3, 0);
        phone.connectivity.requests.get(0).onAvailable(null);
        Clock.run(1);
        same(List.of("confirm 3 0"), phone.radio.network);
    }

    void testRefusedNetworkIsAskedForAgain() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.network.clear();
        phone.connectivity.requests.remove(0).onUnavailable();
        Clock.run(1);
        phone.radio.networkWanted(3, 1);
        Clock.run(1);
        same(List.of(), phone.radio.network);
        Clock.run(100);
        same(List.of("confirm 3 1"), phone.radio.network);
    }

    void testRadioServiceRestarts() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        FakeRadio old = phone.radio;
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        old.die();
        Clock.run(3000);
        same("ended " + ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, call.last());
        same(0, old.deathRecipients());
        same(3, radio.deathRecipients());
        same(true, phone.hasVoice());
        same(PROCESS_CALL_IMS, phone.ask(NUMBER));
        phone.dial(NUMBER);
        same(List.of("dial"), radio.requests);
    }

    void testRadioServiceStartsLater() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.die();
        Clock.run(5000);
        same(0, phone.connectivity.requests.size());
        same(true, phone.telephony.power == null);
        // It is not asked for again and again.
        same(true, Clock.isIdle());
        new FakeRadio().publish(1);
        // The network takes 40 ms.
        Clock.run(50);
        same(true, phone.hasVoice());
    }

    void testPhoneWithoutSuchARadioService() throws Exception {
        for (boolean declared : new boolean[] {true, false}) {
            FakePhone.reset();
            ServiceManager.declared = declared;
            new FakePhone().start();
            logged("NO RADIO SERVICE FOR IMS", !declared);
        }
    }

    void testConnectsOnlyToAllPartsOfTheRadioService() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.die();
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        String name = IRadioVoice.DESCRIPTOR + "/imsSlot1";
        IBinder voice = ServiceManager.checkService(name);
        ServiceManager.removeService(voice);
        Clock.run(3000);
        same(List.of(), radio.connection);
        ServiceManager.addService(name, voice);
        Clock.run(50);
        same(true, phone.hasVoice());
    }

    /** The radio power is news only while the service is connected. */
    void testRadioSwitchedOnWhileTheRadioServiceIsAway() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        phone.radio.die();
        Clock.run(3000);
        same(phone.radio.connection, radio.connection);
    }

    /** The old radio service has taken a hold request and never answers it. */
    void testHoldAfterARestartOfTheRadioService() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.slow.add("control");
        activeCall(phone).call.hold();
        Clock.run(1);
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        phone.radio.die();
        Clock.run(3000);
        Call call = phone.dial(NUMBER);
        radio.assigned(1);
        radio.active(1);
        Clock.run(1);
        call.call.hold();
        Clock.run(1);
        same(List.of("dial", "control 1 131"), radio.requests);
    }

    /** Its time would run out during a request to the new one, and let the next one go. */
    void testRequestToTheOldRadioServiceIsForgotten() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.slow.add("control");
        activeCall(phone).call.hold();
        Clock.run(1);
        FakeRadio radio = new FakeRadio();
        radio.slow.add("control");
        radio.publish(1);
        phone.radio.die();
        Clock.run(3000);
        Call call = phone.dial(NUMBER);
        radio.assigned(1);
        radio.active(1);
        Clock.run(1);
        call.call.hold();
        Clock.run(1);
        radio.held(1);
        Clock.run(1);
        call.call.resume();
        Clock.run(3000);
        same(List.of("dial", "control 1 131"), radio.requests);
    }

    /** The radio service goes on, so that no news of its death follows. */
    void testConnectsAgainIfARequestOfTheConnectionFails() throws Exception {
        FakePhone phone = new FakePhone();
        phone.radio.failsOnce = true;
        phone.start();
        same(true, phone.radio.connection.contains("report"));
        same(true, phone.hasVoice());
        same(3, phone.radio.deathRecipients());
    }

    void testRadioServiceDiesWhileConnecting() throws Exception {
        FakePhone phone = new FakePhone();
        phone.radio.diesOnConnect = true;
        phone.start();
        same(false, phone.hasVoice());
        same(0, phone.radio.deathRecipients());
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        Clock.run(2000);
        same(true, phone.hasVoice());
        same(3, radio.deathRecipients());
    }

    /** Events and the news of the death come on different threads. */
    void testEventsAfterTheDeathOfTheRadioServiceAreDropped() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.die();
        phone.radio.ringing(1);
        phone.radio.registration(1);
        Clock.run(1);
        same(0, phone.calls.size());
        same(false, phone.hasVoice());
        // Also not after the next attempt to connect.
        Clock.run(1000);
        same(0, PowerManager.holds());
    }

    void testModemResetAndRadioOff() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        Object network = phone.connectivity.requests.get(0);
        phone.radio.reset();
        Clock.run(1000);
        same(false, phone.connectivity.requests.contains(network));
        same(1, phone.connectivity.requests.size());
        same("ended " + ImsReasonInfo.CODE_LOCAL_SERVICE_UNAVAILABLE, call.last());
        same(true, phone.hasVoice());
        call = activeCall(phone);
        phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
        Clock.run(1);
        same("ended " + ImsReasonInfo.CODE_RADIO_OFF, call.last());
        call = activeCall(phone);
        phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_UNAVAILABLE);
        Clock.run(1);
        same("ended " + ImsReasonInfo.CODE_RADIO_OFF, call.last());
        phone.radio.network.clear();
        phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_ON);
        phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_ON);
        Clock.run(1);
        same(List.of("notify", "confirm 2 1"), phone.radio.network);
    }

    void testOfferedTextIsLeftAlone() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = activeCall(phone);
        int waiting = phone.radio.unacknowledged.get(FakeRadio.Service.IMS);
        phone.radio.text();
        Clock.run(1000);
        logged("TEXT OFFERED, not handled", true);
        same(waiting, phone.radio.unacknowledged.get(FakeRadio.Service.IMS));
        same("active", call.last());
        same(List.of(), phone.radio.requests);
    }

    void testStandardCallbacks() throws Exception {
        FakePhone phone = new FakePhone().start();
        same(5, phone.radio.voiceResponse.getInterfaceVersion());
        same(android.hardware.radio.voice.IRadioVoiceIndication.HASH,
                phone.radio.voiceEvents.getInterfaceHash());
        int acks = phone.radio.acks;
        phone.radio.voiceEvents.callStateChanged(RadioIndicationType.UNSOLICITED_ACK_EXP);
        phone.radio.voiceEvents.srvccStateNotify(RadioIndicationType.UNSOLICITED, 1);
        same(acks + 1, phone.radio.acks);
        Parcel reply = Parcel.obtain();
        phone.radio.voiceEvents.asBinder().transact(IBinder.INTERFACE_TRANSACTION, Parcel.obtain(),
                reply, 0);
        same(android.hardware.radio.voice.IRadioVoiceIndication.DESCRIPTOR, reply.readString());
    }
}
