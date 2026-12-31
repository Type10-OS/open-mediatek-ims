// SPDX-License-Identifier: MIT

package org.type10.mediatekims.radio;

import android.telephony.ims.ImsCallProfile;

/** What the modem reports about a call. */
public final class CallInfo {
    public enum Event {
        INCOMING(0),
        /** The other end rings. */
        ALERTING(2),
        /** Reported with ACTIVE when a call is answered. */
        CONNECTED(6),
        /** The call that was dialled last has its id. */
        ID_ASSIGNED(130),
        HELD(131),
        ACTIVE(132),
        ENDED(133),
        HELD_BY_OTHER(135),
        RESUMED_BY_OTHER(136),
        /** Says only that there is such a call. */
        OTHER(-1);

        private final int mNumber;

        Event(int number) {
            mNumber = number;
        }

        private static Event of(int number) {
            for (Event event : values()) {
                if (event.mNumber == number) return event;
            }
            return OTHER;
        }
    }

    /** Number of texts that describe a call. */
    private static final int FIELDS = 10;

    /** Lowest call mode of IMS. */
    private static final int FIRST_IMS_MODE = 20;

    // Call modes of a conference, each also with video.
    private static final int HOST = 22, HOST_VIDEO = 23, MEMBER = 24, MEMBER_VIDEO = 25;

    public final int id;
    public final Event event;
    /** The network sends the ringing tone. */
    public final boolean networkTone;
    /** False on 2G and 3G, where calls belong to Android's ordinary calling path. */
    public final boolean overIms;
    /** This is a conference that the modem has made of calls of this phone. */
    public final boolean hostsConference;
    /** The other side has made the call part of a conference. */
    public final boolean inOtherConference;
    /** The other side's number; empty if it is hidden. */
    public final String number;
    /** Whether the network has verified that number: VERIFICATION_STATUS of ImsCallProfile. */
    public final int verification;
    /** 3GPP TS 24.008 cause of the end; 0 or -1 if there is none. */
    public final int cause;

    private final int mEventNumber;
    private final int mMode;

    /** Whether the texts describe a call. Without an id it could be taken for any other one. */
    static boolean isReadable(String[] fields) {
        return fields.length >= FIELDS && toInt(fields[0]) >= 0;
    }

    /** @param fields see callInfoIndication in IMtkRadioExImsIndication.aidl */
    CallInfo(String[] fields) {
        id = toInt(fields[0]);
        mEventNumber = toInt(fields[1]);
        event = Event.of(mEventNumber);
        networkTone = toInt(fields[2]) != 0;
        mMode = toInt(fields[5]);
        overIms = isIms(mMode);
        hostsConference = mMode == HOST || mMode == HOST_VIDEO;
        inOtherConference = isInOtherConference(mMode);
        number = text(fields[6]);
        verification = verification(text(fields[8]));
        cause = toInt(fields[9]);
    }

    /**
     * The network adds its result to the address, see verstat in 3GPP TS 24.229. The caller
     * chooses the name before it, which can hold the same text.
     */
    private static int verification(String identity) {
        String address = identity.substring(identity.lastIndexOf('<') + 1);
        if (address.contains(";verstat=TN-Validation-Passed")) {
            return ImsCallProfile.VERIFICATION_STATUS_PASSED;
        }
        return address.contains(";verstat=TN-Validation-Failed")
                ? ImsCallProfile.VERIFICATION_STATUS_FAILED
                : ImsCallProfile.VERIFICATION_STATUS_NOT_VERIFIED;
    }

    private static String text(String field) {
        return field == null ? "" : field;
    }

    static boolean isIms(int mode) {
        return mode >= FIRST_IMS_MODE;
    }

    static boolean isInOtherConference(int mode) {
        return mode == MEMBER || mode == MEMBER_VIDEO;
    }

    /** A number from the modem, or -1. */
    static int toInt(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** For the log: without the other side's number. */
    @Override
    public String toString() {
        return "call " + id + " event " + mEventNumber + " mode " + mMode + " cause " + cause;
    }
}
