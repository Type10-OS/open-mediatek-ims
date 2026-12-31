// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.os.Clock;
import android.os.ServiceManager;

import org.type10.mediatekims.FakePhone.Call;

/** What dumpsys shows. */
final class DumpTest extends TestCase {
    private static void dumped(FakePhone phone, String line, boolean expected) {
        same(expected, phone.dump().lines().anyMatch(line::equals));
    }

    void testDump() throws Exception {
        FakePhone phone = new FakePhone();
        phone.radio.registers = false;
        phone.start();
        String service = "  vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExIms/slot1: ";
        dumped(phone, service + "running", true);
        dumped(phone, "  VoLTE switch: true, in the modem: true", true);
        dumped(phone, "  registered: false", true);
        dumped(phone, "  networks: [ims up]", true);
        dumped(phone, "  calls: []", true);
        phone.radio.registration(1);
        Clock.run(1);
        Call first = activeCall(phone);
        first.call.hold();
        Clock.run(1);
        phone.radio.held(1);
        phone.radio.requests.clear();
        ringingCall(phone);
        phone.radio.sip(2, 487);
        dumped(phone, "  registered: true", true);
        dumped(phone, "  calls: [call 1 out ESTABLISHED held codec 0, "
                + "call 2 in NEGOTIATING codec 0]", true);
        same(true, phone.dump().contains(" - call 1 event 131 mode 20 cause 0\n"));
        // Slot 1 has no SIM, and nothing is known of it.
        same(true, phone.dump().contains("\nslot 1\n"));
        dumped(phone, "  VoLTE switch: null, in the modem: null", true);
        phone.radio.die();
        Clock.run(1);
        dumped(phone, service + "not running", true);
        dumped(phone, "  connected: false, open requests: 0", true);
        dumped(phone, "  VoLTE switch: true, in the modem: null", true);
        ServiceManager.declared = false;
        dumped(phone, service + "not declared", true);
        noPrivateData(phone.dump().lines().toList());
    }

    void testDumpShowsTheLastLines() throws Exception {
        FakePhone phone = new FakePhone().start();
        for (int i = 0; i < 300; i++) phone.radio.network(1, i);
        Clock.run(1);
        same(200L, phone.dump().lines().filter(line -> line.contains(" - ")).count());
        same(true, phone.dump().contains("technology 299"));
    }
}
