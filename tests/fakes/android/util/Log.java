// SPDX-License-Identifier: MIT

package android.util;

import java.util.ArrayList;
import java.util.List;

/** Keeps the lines of the service. */
public final class Log {
    public static final int VERBOSE = 2, DEBUG = 3, INFO = 4, WARN = 5, ERROR = 6, ASSERT = 7;
    public static final List<String> LINES = new ArrayList<>();

    private static int line(String tag, String text) {
        if ("MediatekIms".equals(tag)) LINES.add(text);
        if (Boolean.getBoolean("verbose")) {
            System.out.println("      " + android.os.Clock.now + " " + tag + ": " + text);
        }
        return 0;
    }

    public static boolean isLoggable(String tag, int level) {
        return false;
    }

    public static int println(int priority, String tag, String text) {
        return line(tag, text);
    }

    public static int v(String tag, String text) {
        return line(tag, text);
    }

    public static int d(String tag, String text) {
        return line(tag, text);
    }

    public static int i(String tag, String text) {
        return line(tag, text);
    }

    public static int w(String tag, String text) {
        return line(tag, text);
    }

    public static int e(String tag, String text) {
        return line(tag, text);
    }

    public static int v(String tag, String text, Throwable error) {
        return line(tag, text + " " + error);
    }

    public static int d(String tag, String text, Throwable error) {
        return line(tag, text + " " + error);
    }

    public static int i(String tag, String text, Throwable error) {
        return line(tag, text + " " + error);
    }

    public static int w(String tag, String text, Throwable error) {
        return line(tag, text + " " + error);
    }

    public static int e(String tag, String text, Throwable error) {
        return line(tag, text + " " + error);
    }

    public static int w(String tag, Throwable error) {
        return line(tag, "" + error);
    }

    public static int wtf(String tag, String text) {
        throw new AssertionError(tag + ": " + text);
    }

    public static int wtf(String tag, String text, Throwable error) {
        throw new AssertionError(tag + ": " + text, error);
    }
}
