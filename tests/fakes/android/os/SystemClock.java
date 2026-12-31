// SPDX-License-Identifier: MIT

package android.os;

public final class SystemClock {
    public static long elapsedRealtime() {
        return Clock.now;
    }

    public static long uptimeMillis() {
        return Clock.now;
    }
}
