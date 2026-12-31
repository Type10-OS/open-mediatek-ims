// SPDX-License-Identifier: MIT

package android.os;

/** None is set. Android's own classes ask for them. */
public class SystemProperties {
    public static String get(String key) {
        return "";
    }

    public static String get(String key, String other) {
        return other;
    }

    public static long getLong(String key, long other) {
        return other;
    }

    public static int getInt(String key, int other) {
        return other;
    }

    public static boolean getBoolean(String key, boolean other) {
        return other;
    }
}
