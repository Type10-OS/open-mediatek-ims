// SPDX-License-Identifier: MIT

package android.telecom;

public class TelecomManager {
    /** With an emergency call, on whatever path. */
    public boolean emergency;
    public boolean broken;

    public boolean isInEmergencyCall() {
        if (broken) throw new SecurityException();
        return emergency;
    }
}
