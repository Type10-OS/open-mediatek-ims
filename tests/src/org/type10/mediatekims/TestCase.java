// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import static org.type10.mediatekims.FakePhone.LTE;

import android.os.Clock;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.aidl.ISrvccStartedCallback;
import android.util.Log;

import org.type10.mediatekims.FakePhone.Call;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** What the tests share. Each test method is a test of its own. */
abstract class TestCase {
    static final String NUMBER = "5550123";
    static final Map<FakeRadio.Service, Integer> NONE_WAITING = Map.of(
            FakeRadio.Service.IMS, 0, FakeRadio.Service.CALLS, 0,
            FakeRadio.Service.STANDARD_CALLS, 0);

    static void same(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected " + expected + ", got " + actual);
        }
    }

    /** All numbers of the tests begin alike, also that of the subscription. */
    static void noPrivateData(List<String> lines) {
        for (String line : lines) {
            if (line.contains("55501") || line.contains("Caller") || line.contains("ims.example")
                    || line.contains(TelephonyManager.EMERGENCY)) {
                throw new AssertionError("private data: " + line);
            }
        }
    }

    static void logged(String part, boolean expected) {
        same(expected, Log.LINES.stream().anyMatch(line -> line.contains(part)));
    }

    /** An outgoing call with the id 1 that has been answered. */
    static Call activeCall(FakePhone phone) throws Exception {
        Call call = phone.dial(NUMBER);
        phone.radio.assigned(1);
        phone.radio.alerting(1, true);
        phone.radio.active(1);
        phone.radio.status(1, 6, 0, 20, 0);
        phone.radio.status(1, 6, 0, 20, 0);
        Clock.run(1);
        same(List.of("dialing", "alerting", "active"), call.events);
        phone.radio.requests.clear();
        return call;
    }

    /** A call that rings, with the id 2. */
    static Call ringingCall(FakePhone phone) throws Exception {
        phone.radio.incoming(2, 100, 20);
        Clock.run(1);
        same("allow 1 2 100", phone.radio.requests.remove(0));
        phone.radio.ringing(2);
        Clock.run(1);
        Call call = phone.calls.get(phone.calls.size() - 1);
        same(List.of("ringing"), call.events);
        return call;
    }

    static void switchVolte(FakePhone phone, boolean on) throws Exception {
        FakePhone.switchVoice(phone.feature, on, LTE);
        Clock.run(1);
    }

    /** How often the modem was told so. */
    static int switched(FakeRadio radio, boolean on) {
        return Collections.frequency(radio.connection, on ? "feature [0, 13, 1, 1]"
                : "feature [0, 13, 0, 1]");
    }

    /** A call that has failed after 5 s without an id. */
    static FakePhone failedCall() throws Exception {
        FakePhone.reset();
        FakePhone phone = new FakePhone().start();
        Call call = phone.dial(NUMBER);
        Clock.run(6000);
        same("failed " + ImsReasonInfo.CODE_LOCAL_INTERNAL_ERROR + " 0", call.last());
        phone.radio.requests.clear();
        return phone;
    }

    static void srvccStarted(FakePhone phone) throws Exception {
        phone.feature.notifySrvccStarted(new ISrvccStartedCallback.Default());
        Clock.run(1);
    }
}
