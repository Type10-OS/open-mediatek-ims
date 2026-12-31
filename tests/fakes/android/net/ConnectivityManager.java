// SPDX-License-Identifier: MIT

package android.net;

import android.os.Handler;

import java.util.ArrayList;
import java.util.List;

/** Connects a network 40 ms after the request. */
public class ConnectivityManager {
    public final List<NetworkCallback> requests = new ArrayList<>();
    public NetworkRequest last;
    /** The message of the exception with which a request fails, or null. */
    public String fault;

    public static class NetworkCallback {
        public void onAvailable(Network network) { }

        public void onLost(Network network) { }

        public void onUnavailable() { }
    }

    public void requestNetwork(NetworkRequest request, NetworkCallback callback, Handler handler) {
        if (fault != null) throw new IllegalStateException(fault);
        last = request;
        requests.add(callback);
        // Android uses only the thread of the handler.
        new Handler(handler.getLooper()).postDelayed(() -> {
            if (requests.contains(callback)) callback.onAvailable(null);
        }, 40);
    }

    public void unregisterNetworkCallback(NetworkCallback callback) {
        if (!requests.remove(callback)) throw new IllegalArgumentException("not registered");
    }
}
