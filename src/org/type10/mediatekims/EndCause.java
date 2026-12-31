// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.telephony.ims.ImsReasonInfo;

/** Why a call has ended, in Android's terms, if it was not ended on this phone. */
final class EndCause {
    private EndCause() { }

    /**
     * @param sip last SIP answer of 300 or more, or 0
     * @param cause 3GPP TS 24.008 cause, or -1
     */
    static int of(boolean answered, boolean incoming, int sip, int cause) {
        // An incoming call that was not answered counts as missed.
        if (answered || incoming) return ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE;
        int code = ofSip(sip);
        return code != ImsReasonInfo.CODE_UNSPECIFIED ? code : ofCause(cause);
    }

    private static int ofSip(int sip) {
        return switch (sip) {
            case 403 -> ImsReasonInfo.CODE_SIP_FORBIDDEN;
            case 404, 484, 604 -> ImsReasonInfo.CODE_SIP_NOT_FOUND;
            case 408 -> ImsReasonInfo.CODE_TIMEOUT_NO_ANSWER;
            case 410, 480 -> ImsReasonInfo.CODE_SIP_NOT_REACHABLE;
            case 486, 600 -> ImsReasonInfo.CODE_SIP_BUSY;
            case 487 -> ImsReasonInfo.CODE_SIP_REQUEST_CANCELLED;
            case 603 -> ImsReasonInfo.CODE_SIP_USER_REJECTED;
            default -> {
                if (sip >= 600) yield ImsReasonInfo.CODE_SIP_GLOBAL_ERROR;
                if (sip >= 500) yield ImsReasonInfo.CODE_SIP_SERVER_ERROR;
                // Also 380 for an emergency number that only the network knows. The reason for that
                // could make Android dial the same way again.
                if (sip < 400 && sip >= 300) yield ImsReasonInfo.CODE_SIP_REDIRECTED;
                // 401 and 407 ask for authentication, 422 for another timer: not the end.
                yield ImsReasonInfo.CODE_UNSPECIFIED;
            }
        };
    }

    private static int ofCause(int cause) {
        return switch (cause) {
            case 1, 28 -> ImsReasonInfo.CODE_SIP_NOT_FOUND;
            case 16, 31 -> ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE;
            case 17 -> ImsReasonInfo.CODE_SIP_BUSY;
            case 18, 19 -> ImsReasonInfo.CODE_TIMEOUT_NO_ANSWER;
            case 20, 27 -> ImsReasonInfo.CODE_SIP_NOT_REACHABLE;
            case 21 -> ImsReasonInfo.CODE_SIP_USER_REJECTED;
            case 34, 38, 41, 42, 44, 47 -> ImsReasonInfo.CODE_SIP_SERVICE_UNAVAILABLE;
            default -> ImsReasonInfo.CODE_UNSPECIFIED;
        };
    }
}
