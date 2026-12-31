// SPDX-License-Identifier: MIT

package org.type10.mediatekims.radio;

import android.hardware.radio.RadioResponseInfo;
import android.hardware.radio.voice.IRadioVoiceIndication;
import android.hardware.radio.voice.IRadioVoiceResponse;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Callbacks of the standard voice interface. Of its 53 methods only the common first argument is of
 * interest: the answer's result, or the event's type; of two events also which one it is. The
 * numbers are those of all versions of the interface so far.
 */
final class VoiceCallbacks {
    /** Called on binder threads. */
    interface Listener {
        void onVoiceAnswer(RadioResponseInfo info) throws RemoteException;

        /**
         * @param kind a RadioIndicationType
         * @param event numbered as in the AIDL file
         */
        void onVoiceEvent(int kind, int event) throws RemoteException;
    }

    // Events: the time after an emergency call, in which its other side can call back.
    static final int CALLBACK_MODE_BEGINS = 6, CALLBACK_MODE_ENDS = 7;

    /** The one answer that has a plain serial number instead of a result. */
    private static final int ACKNOWLEDGE_REQUEST = 1;

    private VoiceCallbacks() { }

    static IRadioVoiceResponse answers(Listener listener) {
        IBinder binder = new Callback(IRadioVoiceResponse.DESCRIPTOR,
                IRadioVoiceResponse.VERSION, IRadioVoiceResponse.HASH) {
            @Override
            void handle(int method, Parcel data) throws RemoteException {
                if (method == ACKNOWLEDGE_REQUEST) return;
                RadioResponseInfo info = data.readTypedObject(RadioResponseInfo.CREATOR);
                if (info != null) listener.onVoiceAnswer(info);
            }
        };
        return new IRadioVoiceResponse.Default() {
            @Override
            public IBinder asBinder() {
                return binder;
            }
        };
    }

    static IRadioVoiceIndication events(Listener listener) {
        IBinder binder = new Callback(IRadioVoiceIndication.DESCRIPTOR,
                IRadioVoiceIndication.VERSION, IRadioVoiceIndication.HASH) {
            @Override
            void handle(int method, Parcel data) throws RemoteException {
                listener.onVoiceEvent(data.readInt(), method);
            }
        };
        return new IRadioVoiceIndication.Default() {
            @Override
            public IBinder asBinder() {
                return binder;
            }
        };
    }

    private abstract static class Callback extends Binder {
        private static final int GET_VERSION = FIRST_CALL_TRANSACTION + 16777214;
        private static final int GET_HASH = FIRST_CALL_TRANSACTION + 16777213;

        private final String mDescriptor;
        private final int mVersion;
        private final String mHash;

        Callback(String descriptor, int version, String hash) {
            mDescriptor = descriptor;
            mVersion = version;
            mHash = hash;
            markVintfStability();
            attachInterface(null, descriptor);
        }

        abstract void handle(int method, Parcel data) throws RemoteException;

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code < FIRST_CALL_TRANSACTION || code > LAST_CALL_TRANSACTION) {
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(mDescriptor);
            if (code == GET_VERSION) {
                reply.writeNoException();
                reply.writeInt(mVersion);
            } else if (code == GET_HASH) {
                reply.writeNoException();
                reply.writeString(mHash);
            } else {
                handle(code - FIRST_CALL_TRANSACTION, data);
            }
            return true;
        }
    }
}
