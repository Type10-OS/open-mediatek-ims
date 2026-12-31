// SPDX-License-Identifier: MIT

package android.telephony;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

public class TelephonyManager {
    public static final int RADIO_POWER_OFF = 0;
    public static final int RADIO_POWER_ON = 1;
    public static final int RADIO_POWER_UNAVAILABLE = 2;
    public static final int NETWORK_TYPE_UNKNOWN = 0;
    public static final int NETWORK_TYPE_LTE = 13;
    public static final int NETWORK_TYPE_IWLAN = 18;
    public static final int NETWORK_TYPE_NR = 20;

    /** Made up, so that no test holds a real emergency number. */
    public static final String EMERGENCY = "00000";

    public boolean broken;
    /** Of the SIM that has registered last. */
    public TelephonyCallback.RadioPowerStateListener power;
    private final Map<Integer, TelephonyManager> mSims = new HashMap<>();
    private TelephonyManager mAll = this;

    public TelephonyManager createForSubscriptionId(int subId) {
        return mSims.computeIfAbsent(subId, key -> {
            TelephonyManager sim = new TelephonyManager();
            sim.mAll = this;
            return sim;
        });
    }

    public boolean isEmergencyNumber(String number) {
        if (broken) throw new IllegalStateException("telephony service is null.");
        return EMERGENCY.equals(number);
    }

    public void registerTelephonyCallback(Executor executor, TelephonyCallback callback) {
        TelephonyCallback.RadioPowerStateListener listener =
                (TelephonyCallback.RadioPowerStateListener) callback;
        power = listener;
        mAll.power = listener;
        executor.execute(() -> listener.onRadioPowerStateChanged(RADIO_POWER_ON));
    }

    public void unregisterTelephonyCallback(TelephonyCallback callback) {
        if (mAll.power == power) mAll.power = null;
        power = null;
    }
}
