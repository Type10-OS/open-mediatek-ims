// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.voice;

import android.hardware.radio.RadioResponseInfo;

/** Answers to IMtkRadioExVoice, see there. */
@VintfStability
oneway interface IMtkRadioExVoiceResponse {
    void setCallIndicationResponse(in RadioResponseInfo info) = 10;
}
