// SPDX-License-Identifier: MIT

package dalvik.system;

import java.lang.reflect.Array;

/** Part of Android's own runtime, which the PC does not have. */
public final class VMRuntime {
    public static VMRuntime getRuntime() {
        return new VMRuntime();
    }

    public Object newUnpaddedArray(Class<?> type, int size) {
        return Array.newInstance(type, size);
    }
}
