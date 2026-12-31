// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.ims;

import android.hardware.radio.RadioResponseInfo;

/** Answers to IMtkRadioExIms, see there. */
@VintfStability
oneway interface IMtkRadioExImsResponse {
    void imsBearerStateConfirmResponse(in RadioResponseInfo info) = 0;
    void setImsBearerNotificationResponse(in RadioResponseInfo info) = 1;
    void setImsRegistrationReportResponse(in RadioResponseInfo info) = 10;
    void controlCallResponse(in RadioResponseInfo info) = 28;
    void controlImsConferenceCallMemberResponse(in RadioResponseInfo info) = 29;
    void setImsCfgFeatureValueResponse(in RadioResponseInfo info) = 36;
}
