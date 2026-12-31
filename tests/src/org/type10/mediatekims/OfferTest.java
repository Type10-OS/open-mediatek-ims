// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import static android.telephony.ims.feature.MmTelFeature.PROCESS_CALL_CSFB;
import static android.telephony.ims.feature.MmTelFeature.PROCESS_CALL_IMS;

import static org.type10.mediatekims.FakePhone.LTE;
import static org.type10.mediatekims.FakePhone.SUB_ID;

import android.os.Binder;
import android.os.Clock;
import android.os.IBinder;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.ImsRegistrationAttributes;
import android.telephony.ims.aidl.IImsCapabilityCallback;
import android.telephony.ims.aidl.IImsMmTelFeature;
import android.telephony.ims.aidl.IImsRegistrationCallback;
import android.telephony.ims.feature.ImsFeature;
import android.telephony.ims.feature.MmTelFeature.MmTelCapabilities;
import android.telephony.ims.stub.ImsRegistrationImplBase;

import org.type10.mediatekims.FakePhone.Call;

import java.util.ArrayList;
import java.util.List;

/** What Android is offered, and the VoLTE switch. */
final class OfferTest extends TestCase {
    /** But not an emergency call, see EmergencyTest. */
    void testSlotWithoutASimLeavesCallsToAndroid() throws Exception {
        FakeRadio radio = new FakeRadio();
        radio.publish(2);
        IImsMmTelFeature empty = new FakePhone().start().secondSlot;
        same(ImsFeature.STATE_READY, empty.getFeatureState());
        same(MmTelCapabilities.CAPABILITY_TYPE_NONE, empty.queryCapabilityStatus());
        same(PROCESS_CALL_CSFB, empty.shouldProcessCall(new String[] {NUMBER}));
        // Nothing registers it.
        same(0, switched(radio, true));
    }

    void testRegistrationOfASlotIsNotThatOfTheOther() throws Exception {
        FakePhone phone = new FakePhone().start();
        same(ImsRegistrationImplBase.REGISTRATION_TECH_LTE,
                phone.controller.getRegistration(0, SUB_ID).getRegistrationTechnology());
        same(ImsRegistrationImplBase.REGISTRATION_TECH_NONE,
                phone.controller.getRegistration(1, -1).getRegistrationTechnology());
    }

    void testRegistrationIsReportedToAndroid() throws Exception {
        FakePhone phone = new FakePhone().start();
        List<String> reports = new ArrayList<>();
        phone.controller.getRegistration(0, SUB_ID).addRegistrationCallback(
                new IImsRegistrationCallback.Default() {
                    @Override
                    public IBinder asBinder() {
                        return new Binder();
                    }

                    @Override
                    public void onRegistered(ImsRegistrationAttributes attributes) {
                        reports.add("registered " + attributes.getRegistrationTechnology());
                    }

                    @Override
                    public void onDeregistered(ImsReasonInfo reason, int action, int technology) {
                        reports.add("not registered");
                    }
                });
        phone.radio.registration(1);
        phone.radio.registration(0);
        phone.radio.registration(1);
        phone.radio.reset();
        Clock.run(1000);
        // The first is the state at the time of asking.
        String registered = "registered " + ImsRegistrationImplBase.REGISTRATION_TECH_LTE;
        same(List.of(registered, "not registered", registered, "not registered", registered),
                reports);
    }

    void testCallsAreOffered() throws Exception {
        FakePhone phone = new FakePhone().start();
        same(true, phone.ready());
        same(true, phone.hasVoice());
        same(PROCESS_CALL_IMS, phone.ask(NUMBER));
        phone.radio.registration(0);
        Clock.run(1);
        same(false, phone.hasVoice());
        same(PROCESS_CALL_CSFB, phone.ask(NUMBER));
    }

    void testNotReadyBeforeRegistration() throws Exception {
        FakePhone phone = new FakePhone();
        phone.radio.registers = false;
        phone.start();
        same(true, phone.ready());
        same(false, phone.hasVoice());
        same(PROCESS_CALL_CSFB, phone.ask(NUMBER));
        phone.radio.incoming(1, 7, 20);
        Clock.run(1);
        same(List.of("allow 0 1 7"), phone.radio.requests);
    }

    /** Whether the service says that voice is on for this network. */
    private static boolean isVoiceOn(FakePhone phone, int technology) throws Exception {
        List<Boolean> answers = new ArrayList<>();
        phone.feature.queryCapabilityConfiguration(MmTelCapabilities.CAPABILITY_TYPE_VOICE,
                technology, new IImsCapabilityCallback.Default() {
                    @Override
                    public void onQueryCapabilityConfiguration(int capability, int network,
                            boolean on) {
                        answers.add(on);
                    }
                });
        return answers.get(0);
    }

    void testVolteSwitch() throws Exception {
        FakePhone phone = new FakePhone().start();
        for (boolean on : new boolean[] {false, true}) {
            phone.radio.connection.clear();
            switchVolte(phone, on);
            same(1, switched(phone.radio, on));
            same(on, isVoiceOn(phone, LTE));
            same(on, phone.hasVoice());
            same(on ? LTE : ImsRegistrationImplBase.REGISTRATION_TECH_NONE,
                    phone.controller.getRegistration(0, SUB_ID).getRegistrationTechnology());
            same(on ? PROCESS_CALL_IMS : PROCESS_CALL_CSFB, phone.ask(NUMBER));
            // Android repeats its request.
            switchVolte(phone, on);
            same(1, phone.radio.connection.size());
        }
    }

    void testVolteSwitchedOffIsKeptByTheNextConnection() throws Exception {
        FakePhone phone = new FakePhone();
        phone.volte = false;
        phone.start();
        same(1, switched(phone.radio, false));
        FakeRadio radio = new FakeRadio();
        radio.publish(1);
        phone.radio.die();
        // The radio service is away.
        switchVolte(phone, true);
        switchVolte(phone, false);
        Clock.run(3000);
        same(List.of(1, 0), List.of(switched(radio, false), switched(radio, true)));
        same(false, phone.hasVoice());
    }

    void testVolteSwitchThatTheModemDoesNotTakeIsSentAgain() throws Exception {
        FakePhone phone = new FakePhone().start();
        phone.radio.nextError = 2;
        switchVolte(phone, false);
        switchVolte(phone, false);
        switchVolte(phone, false);
        same(2, switched(phone.radio, false));
    }

    /** Android need not repeat its request then. */
    void testVolteSwitchRefusedWhileTheRadioIsOff() throws Exception {
        FakePhone phone = new FakePhone();
        phone.volte = null;
        phone.start();
        phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
        phone.radio.nextError = 1;
        switchVolte(phone, true);
        same(false, phone.hasVoice());
        // Android can switch the radio on to dial an emergency call: nothing for the modem then.
        for (boolean emergency : new boolean[] {true, false}) {
            phone.telecom.emergency = emergency;
            phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
            phone.telephony.power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_ON);
            Clock.run(1);
            same(!emergency, phone.hasVoice());
        }
        same(2, switched(phone.radio, true));
    }

    /** The modem then keeps the switch as it was. */
    void testVolteSwitchBeforeAndroidHasAsked() throws Exception {
        FakePhone phone = new FakePhone();
        phone.volte = null;
        phone.start();
        FakePhone.switchVoice(phone.feature, false,
                ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN);
        Clock.run(1);
        same(List.of(0, 0), List.of(switched(phone.radio, false), switched(phone.radio, true)));
        phone.radio.registration(1);
        Clock.run(1);
        same(true, phone.hasVoice());
    }

    /** What the modem does with the calls that go on is its decision. */
    void testCallsGoOnWhenVolteIsSwitchedOff() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call first = activeCall(phone);
        Call second = ringingCall(phone);
        switchVolte(phone, false);
        same(false, phone.hasVoice());
        same(List.of(), phone.radio.requests);
        first.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        second.call.accept(ImsCallProfile.CALL_TYPE_VOICE);
        Clock.run(1);
        phone.radio.active(2);
        Clock.run(1);
        same("held", first.last());
        same("active", second.last());
        // One ends, the other one moves.
        phone.radio.ended(1);
        phone.radio.network(0, -1);
        srvccStarted(phone);
        phone.radio.ended(2);
        phone.feature.notifySrvccCompleted();
        Clock.run(30_000);
        same("ended 510", first.last());
        same("active", second.last());
        same(List.of("control 1 131", "answer"), phone.radio.requests);
    }

    void testCallWithoutAnIdWhenVolteIsSwitchedOff() throws Exception {
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        switchVolte(phone, false);
        phone.radio.assigned(1);
        phone.radio.active(1);
        Clock.run(1);
        same("active", call.last());
        // Android dials the next one on its ordinary path.
        same("failed " + ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED + " 1",
                phone.dial(NUMBER).last());
        same(List.of("dial"), phone.radio.requests);
    }

    /** Until the modem has left the network, calls come this way and no other. */
    void testIncomingCallWhileVolteIsBeingSwitchedOff() throws Exception {
        FakePhone phone = new FakePhone().start();
        switchVolte(phone, false);
        phone.radio.registration(1);
        Clock.run(1);
        same(false, phone.hasVoice());
        ringingCall(phone);
    }

    /** On the phone the two come on different threads: here the switch comes during the report. */
    void testVolteSwitchedOffDuringAReportOfTheRegistration() throws Exception {
        FakePhone phone = new FakePhone();
        phone.radio.registers = false;
        phone.start();
        List<Integer> reports = new ArrayList<>();
        phone.feature.addCapabilityCallback(new IImsCapabilityCallback.Stub() {
            @Override
            public void onQueryCapabilityConfiguration(int capability, int network, boolean on) { }

            @Override
            public void onChangeCapabilityConfigurationError(int capability, int network,
                    int reason) { }

            @Override
            public void onCapabilitiesStatusChanged(int capabilities) {
                if (capabilities != 0) {
                    try {
                        FakePhone.switchVoice(phone.feature, false, LTE);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                reports.add(capabilities);
            }
        });
        phone.radio.registration(1);
        Clock.run(1);
        same(List.of(0, MmTelCapabilities.CAPABILITY_TYPE_VOICE, 0), reports);
        same(false, phone.hasVoice());
    }

    void testSwitchForWifiCallingLeavesVolteOn() throws Exception {
        FakePhone phone = new FakePhone().start();
        int wifi = ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN;
        FakePhone.switchVoice(phone.feature, false, wifi);
        Clock.run(1);
        same(false, isVoiceOn(phone, wifi));
        same(0, switched(phone.radio, false));
        same(true, phone.hasVoice());
        same(PROCESS_CALL_IMS, phone.ask(NUMBER));
    }
}
