// SPDX-License-Identifier: MIT

package android.system;

/** Part of libcore, which the PC does not have. */
public final class Os {
    public static int getuid() {
        return 1001;
    }

    public static int getpid() {
        return 1;
    }
}
