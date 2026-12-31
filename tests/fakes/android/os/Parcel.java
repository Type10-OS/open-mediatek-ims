// SPDX-License-Identifier: MIT

package android.os;

import java.util.ArrayList;
import java.util.List;

/** One item for each four bytes: enough for generated code, which counts sizes in bytes. */
public final class Parcel {
    private final List<Object> mItems = new ArrayList<>();
    private int mPosition;

    public static Parcel obtain() {
        return new Parcel();
    }

    public static Parcel obtain(IBinder binder) {
        return new Parcel();
    }

    public void recycle() { }

    public void markSensitive() { }

    public int dataPosition() {
        return mPosition * 4;
    }

    public int dataSize() {
        return mItems.size() * 4;
    }

    public int dataAvail() {
        return dataSize() - dataPosition();
    }

    public void setDataPosition(int position) {
        mPosition = position / 4;
    }

    private void write(Object item) {
        if (mPosition < mItems.size()) {
            mItems.set(mPosition, item);
        } else {
            mItems.add(item);
        }
        mPosition++;
    }

    private Object read() {
        return mItems.get(mPosition++);
    }

    public void writeInterfaceToken(String name) {
        write(name);
    }

    public void enforceInterface(String name) {
        if (!name.equals(read())) throw new SecurityException("wrong interface");
    }

    public void enforceNoDataAvail() {
        if (dataAvail() > 0) throw new BadParcelableException("data left");
    }

    public void writeNoException() {
        write(0);
    }

    public void readException() {
        if ((Integer) read() != 0) throw new IllegalStateException();
    }

    public void writeInt(int value) {
        write(value);
    }

    public int readInt() {
        return (Integer) read();
    }

    public void writeBoolean(boolean value) {
        write(value ? 1 : 0);
    }

    public boolean readBoolean() {
        return readInt() != 0;
    }

    public void writeString(String value) {
        write(value);
    }

    public String readString() {
        return (String) read();
    }

    public void writeStringArray(String[] values) {
        write(values == null ? null : values.clone());
    }

    public String[] createStringArray() {
        return (String[]) read();
    }

    public void writeStrongInterface(IInterface value) {
        write(value == null ? null : value.asBinder());
    }

    public void writeStrongBinder(IBinder value) {
        write(value);
    }

    public IBinder readStrongBinder() {
        return (IBinder) read();
    }

    public <T extends Parcelable> void writeTypedObject(T value, int flags) {
        writeInt(value == null ? 0 : 1);
        if (value != null) value.writeToParcel(this, flags);
    }

    public <T> T readTypedObject(Parcelable.Creator<T> creator) {
        return readInt() == 0 ? null : creator.createFromParcel(this);
    }

    public <T extends Parcelable> void writeTypedArray(T[] values, int flags) {
        writeInt(values.length);
        for (T value : values) writeTypedObject(value, flags);
    }

    public <T> T[] createTypedArray(Parcelable.Creator<T> creator) {
        T[] values = creator.newArray(readInt());
        for (int i = 0; i < values.length; i++) values[i] = readTypedObject(creator);
        return values;
    }

    public void writeFixedArray(Object value, int flags, int... dimensions) {
        throw new UnsupportedOperationException();
    }
}
