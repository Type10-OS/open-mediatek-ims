// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.TelephonyNetworkSpecifier;
import android.os.Handler;
import android.telephony.SubscriptionManager;
import android.util.ArrayMap;

import org.type10.mediatekims.radio.Radio;
import org.type10.mediatekims.radio.SlotLog;

import java.util.Map;

/**
 * The networks that a SIM slot holds for the modem, which sends its own traffic over them.
 *
 * All state belongs to the handler's thread.
 */
final class Bearers {
    /** Networks that the modem asks for by name. */
    private static final Map<String, Integer> CAPABILITIES = Map.of(
            "ims", NetworkCapabilities.NET_CAPABILITY_IMS,
            "emergency", NetworkCapabilities.NET_CAPABILITY_EIMS);

    private final ConnectivityManager mConnectivity;
    private final Handler mHandler;
    private final SlotLog mLog;
    private final int mSubId;
    private final Radio mRadio;
    private final Map<String, Bearer> mBearers = new ArrayMap<>();

    Bearers(Context context, Handler handler, SlotLog log, int subId, Radio radio) {
        mConnectivity = context.getSystemService(ConnectivityManager.class);
        mHandler = handler;
        mLog = log;
        mSubId = subId;
        mRadio = radio;
    }

    /** Brings a network up or down for the modem's request with this id, and confirms it. */
    void onWanted(int id, boolean up, String name) {
        Integer capability = CAPABILITIES.get(name);
        if (capability == null) {
            mLog.info("network request ignored");
            return;
        }
        mLog.info("modem wants " + name + " network " + (up ? "up" : "down"));
        if (up) {
            hold(id, name, capability);
        } else {
            release(name);
            mRadio.confirmNetwork(id, false);
        }
    }

    void releaseAll() {
        for (Bearer bearer : mBearers.values()) mConnectivity.unregisterNetworkCallback(bearer);
        mBearers.clear();
    }

    private void hold(int id, String name, int capability) {
        Bearer bearer = mBearers.get(name);
        if (bearer != null) {
            bearer.mId = id;
            if (bearer.mUp) mRadio.confirmNetwork(id, true);
            return;
        }
        bearer = new Bearer(name, id);
        NetworkRequest.Builder request = new NetworkRequest.Builder()
                .addCapability(capability)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        // Without a SIM there is no name for the slot, and Android takes that of the call.
        if (SubscriptionManager.isValidSubscriptionId(mSubId)) {
            request.setNetworkSpecifier(new TelephonyNetworkSpecifier.Builder()
                    .setSubscriptionId(mSubId).build());
        }
        mConnectivity.requestNetwork(request.build(), bearer, mHandler);
        mBearers.put(name, bearer);
    }

    private void release(String name) {
        Bearer bearer = mBearers.remove(name);
        if (bearer != null) mConnectivity.unregisterNetworkCallback(bearer);
    }

    /** For dumpsys. */
    @Override
    public String toString() {
        return mBearers.values().toString();
    }

    private final class Bearer extends ConnectivityManager.NetworkCallback {
        private final String mName;
        /** Of the modem's last request. */
        private int mId;
        private boolean mUp;

        Bearer(String name, int id) {
            mName = name;
            mId = id;
        }

        @Override
        public String toString() {
            return mName + (mUp ? " up" : " not up");
        }

        /** Android uses only the thread of this handler, not its barrier for faults. */
        private void post(Runnable event) {
            mHandler.post(() -> {
                if (mBearers.get(mName) == this) event.run();
            });
        }

        @Override
        public void onAvailable(Network network) {
            post(() -> {
                mLog.info(mName + " network up");
                mUp = true;
                mRadio.confirmNetwork(mId, true);
            });
        }

        @Override
        public void onLost(Network network) {
            post(() -> {
                mLog.info(mName + " network lost");
                mUp = false;
            });
        }

        /** Android has refused the request and dropped it; the modem's next one starts anew. */
        @Override
        public void onUnavailable() {
            post(() -> {
                mLog.info(mName + " network refused");
                mBearers.remove(mName);
            });
        }
    }
}
