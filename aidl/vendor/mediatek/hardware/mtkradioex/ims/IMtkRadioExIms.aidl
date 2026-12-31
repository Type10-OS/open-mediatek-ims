// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.ims;

import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExImsIndication;
import vendor.mediatek.hardware.mtkradioex.ims.IMtkRadioExImsResponse;

/**
 * IMS requests to the vendor radio service, one instance per SIM slot. Only what is used here is
 * declared; the numbers are those of the vendor's interface, version 1. A transaction code is one
 * higher.
 *
 * request is repeated in the answer. client is 1 for the IMS app.
 */
@VintfStability
oneway interface IMtkRadioExIms {
    /** Answers imsBearerStateNotify with its id and state; result 0 is success. */
    void imsBearerStateConfirm(int request, int network, int up, int result, int client) = 0;
    void setImsBearerNotification(int request, int on, int client) = 1;
    void setImsRegistrationReport(int request, int client) = 11;
    /** action: 0 holds the call, 1 resumes it. */
    void controlCall(int request, int action, int call, int client) = 23;
    /**
     * action: 0 removes someone from the conference, 1 adds a call. conference is the id of the
     * call that hosts it; call is below 1 for someone known only by the number. There is no answer
     * if action or client has another value.
     */
    void controlImsConferenceCallMember(int request, int action, int conference, String number,
            int call, int client) = 24;
    /** technology is Android's network type; last is 1 for the last of several settings. */
    void setImsCfgFeatureValue(int request, int feature, int technology, int on, int last,
            int client) = 38;
    void responseAcknowledgementMtk() = 56;
    void setResponseFunctionsMtk(IMtkRadioExImsResponse answers,
            IMtkRadioExImsIndication events) = 57;
}
