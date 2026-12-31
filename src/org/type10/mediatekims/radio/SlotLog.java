// SPDX-License-Identifier: MIT

package org.type10.mediatekims.radio;

import android.util.LocalLog;
import android.util.Log;

import java.io.PrintWriter;

/**
 * What happens in one slot, for logcat and dumpsys. People publish both: no phone numbers, names,
 * addresses or subscription ids.
 */
public final class SlotLog {
    private static final String TAG = "MediatekIms";
    /** For dumpsys. A call has about 25. */
    private static final int LINES = 200;

    private final String mPrefix;
    private final LocalLog mLines = new LocalLog(LINES);

    public SlotLog(int slot) {
        mPrefix = "slot " + slot + ": ";
    }

    public void info(String message) {
        add(Log.INFO, message);
    }

    public void warn(String message) {
        add(Log.WARN, message);
    }

    public void error(String message) {
        add(Log.ERROR, message);
    }

    private void add(int priority, String message) {
        Log.println(priority, TAG, mPrefix + message);
        mLines.log(message);
    }

    public void dump(PrintWriter out) {
        mLines.dump("  ", out);
    }
}
