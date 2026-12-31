// SPDX-License-Identifier: MIT

package android.os;

import java.util.ArrayList;
import java.util.List;

/** Counted wake locks, each hold of which ends by itself in virtual time. */
public final class PowerManager {
    public static final int PARTIAL_WAKE_LOCK = 1;

    private static final List<WakeLock> LOCKS = new ArrayList<>();

    /** How many holds keep the phone awake. */
    public static int holds() {
        return LOCKS.stream().mapToInt(lock -> lock.mHolds).sum();
    }

    public static void reset() {
        LOCKS.clear();
    }

    public WakeLock newWakeLock(int level, String tag) {
        WakeLock lock = new WakeLock();
        LOCKS.add(lock);
        return lock;
    }

    public static final class WakeLock {
        private final Runnable mTimeout = () -> release(true);
        private int mHolds;
        /** Those without a release so far, also if they have timed out. */
        private int mUnreleased;

        public void acquire(long timeout) {
            mHolds++;
            mUnreleased++;
            Clock.add(null, mTimeout, mTimeout, timeout);
        }

        public void release() {
            release(false);
        }

        /** As in Android's class. */
        private void release(boolean timeout) {
            if (mHolds > 0) mHolds--;
            if (!timeout) mUnreleased--;
            if (mHolds == 0) Clock.remove(null, mTimeout);
            if (mUnreleased < 0) throw new RuntimeException("released too often");
        }
    }
}
