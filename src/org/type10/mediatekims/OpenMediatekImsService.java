// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.telephony.SubscriptionManager;
import android.telephony.ims.ImsService;
import android.telephony.ims.feature.MmTelFeature;
import android.telephony.ims.stub.ImsRegistrationImplBase;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Carries voice calls over the carrier's IMS network, emergency calls too. No texts.
 *
 * Android creates a feature for every slot, and removes it when the SIM changes or the phone
 * process ends. It calls the service on binder threads.
 */
public class OpenMediatekImsService extends ImsService {
    // Both belong to the process: Android ends the service with the phone process, and the next one
    // has to find an emergency call that goes on.
    /** The calls of all slots, on the main thread. */
    static final List<Call> sCalls = new ArrayList<>();
    /** By number. A slot that Android has removed stays until the next one. */
    static final Map<Integer, Slot> sSlots = new ConcurrentHashMap<>();

    /** By slot. Android asks for it apart from the feature. */
    private final Map<Integer, ImsRegistrationImplBase> mRegistrations = new ConcurrentHashMap<>();

    @Override
    public MmTelFeature createMmTelFeatureForSubscription(int slot, int subId) {
        return createSlot(slot, subId).feature();
    }

    /** For a slot without a SIM, or with a locked one. It cannot register. */
    @Override
    public MmTelFeature createEmergencyOnlyMmTelFeature(int slot) {
        return createSlot(slot, SubscriptionManager.INVALID_SUBSCRIPTION_ID).feature();
    }

    private Slot createSlot(int slot, int subId) {
        Slot created = new Slot(this, slot, subId, getRegistrationForSubscription(slot, subId),
                sSlots, sCalls);
        created.start(sSlots.put(slot, created));
        return created;
    }

    /** Android calls it on the main thread, to which the state of the slots belongs. */
    @Override
    protected void dump(FileDescriptor fd, PrintWriter out, String[] args) {
        for (Slot slot : sSlots.values()) slot.dump(out);
    }

    @Override
    public ImsRegistrationImplBase getRegistrationForSubscription(int slot, int subId) {
        return mRegistrations.computeIfAbsent(slot, key -> new ImsRegistrationImplBase());
    }
}
