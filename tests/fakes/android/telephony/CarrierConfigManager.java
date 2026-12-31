// SPDX-License-Identifier: MIT

package android.telephony;

import android.os.PersistableBundle;

public class CarrierConfigManager {
    public static final String KEY_ALLOW_HOLD_CALL_DURING_EMERGENCY_BOOL =
            "allow_hold_call_during_emergency_bool";

    /** Null if the phone process does not know the configuration. */
    public Boolean holdsForEmergencyCall = true;

    public PersistableBundle getConfigForSubId(int subId, String... keys) {
        PersistableBundle config = new PersistableBundle();
        if (holdsForEmergencyCall != null) config.putBoolean(keys[0], holdsForEmergencyCall);
        return config;
    }
}
