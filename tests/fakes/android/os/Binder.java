// SPDX-License-Identifier: MIT

package android.os;

import java.io.FileDescriptor;
import java.util.ArrayList;
import java.util.List;

/** Both ends of a call are in this process. A call without a local interface goes over a Parcel. */
public class Binder implements IBinder {
    private IInterface mOwner;
    private String mDescriptor;
    private boolean mVintf;
    private boolean mDead;
    private final List<DeathRecipient> mDeath = new ArrayList<>();

    public Binder() { }

    public Binder(String descriptor) {
        mDescriptor = descriptor;
    }

    public void attachInterface(IInterface owner, String descriptor) {
        mOwner = owner;
        mDescriptor = descriptor;
    }

    public IInterface queryLocalInterface(String descriptor) {
        return descriptor.equals(mDescriptor) ? mOwner : null;
    }

    public String getInterfaceDescriptor() {
        return mDescriptor;
    }

    public final void markVintfStability() {
        mVintf = true;
    }

    public final boolean isVintf() {
        return mVintf;
    }

    public final boolean transact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (mDead) throw new DeadObjectException();
        data.setDataPosition(0);
        boolean known = onTransact(code, data, reply, flags);
        if (reply != null) reply.setDataPosition(0);
        return known;
    }

    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code != INTERFACE_TRANSACTION) return false;
        reply.writeString(mDescriptor);
        return true;
    }

    public String getTransactionName(int code) {
        return null;
    }

    public int getMaxTransactionId() {
        return 0;
    }

    public void linkToDeath(DeathRecipient recipient, int flags) throws DeadObjectException {
        if (mDead) throw new DeadObjectException();
        mDeath.add(recipient);
    }

    public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
        if (!mDeath.remove(recipient)) throw new java.util.NoSuchElementException();
        return true;
    }

    public void die() {
        mDead = true;
        for (DeathRecipient recipient : List.copyOf(mDeath)) recipient.binderDied();
    }

    public int deathRecipients() {
        return mDeath.size();
    }

    public boolean pingBinder() {
        return !mDead;
    }

    public boolean isBinderAlive() {
        return !mDead;
    }

    public void dump(FileDescriptor fd, String[] args) { }

    public void dumpAsync(FileDescriptor fd, String[] args) { }

    public void shellCommand(FileDescriptor in, FileDescriptor out, FileDescriptor err,
            String[] args, ShellCallback callback, ResultReceiver result) { }

    public static long clearCallingIdentity() {
        return 0;
    }

    public static void restoreCallingIdentity(long token) { }

    public static int getCallingUid() {
        return 1001;
    }

    public static int getCallingPid() {
        return 1;
    }
}
