// SPDX-License-Identifier: MIT

package android.os;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class ServiceManager {
    private static final Map<String, IBinder> SERVICES = new HashMap<>();
    private static final Map<String, List<IServiceCallback>> CALLBACKS = new HashMap<>();
    /** Whether the phone's manifest names the services of the tests. */
    public static boolean declared;

    public static void reset() {
        SERVICES.clear();
        CALLBACKS.clear();
        declared = true;
    }

    public static void addService(String name, IBinder service) throws RemoteException {
        SERVICES.put(name, service);
        for (IServiceCallback callback : CALLBACKS.getOrDefault(name, List.of())) {
            callback.onRegistration(name, service);
        }
    }

    /** Android does this by itself when the process of a service ends. */
    public static void removeService(IBinder service) {
        SERVICES.values().remove(service);
    }

    public static void registerForNotifications(String name, IServiceCallback callback)
            throws RemoteException {
        CALLBACKS.computeIfAbsent(name, key -> new ArrayList<>()).add(callback);
        if (SERVICES.containsKey(name)) callback.onRegistration(name, SERVICES.get(name));
    }

    public static boolean isDeclared(String name) {
        return declared;
    }

    public static IBinder checkService(String name) {
        return SERVICES.get(name);
    }

    public static IBinder getService(String name) {
        return SERVICES.get(name);
    }
}
