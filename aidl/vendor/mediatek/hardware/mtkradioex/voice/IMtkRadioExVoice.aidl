// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.voice;

import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoiceIndication;
import vendor.mediatek.hardware.mtkradioex.voice.IMtkRadioExVoiceResponse;

/** Call requests to the vendor radio service, declared like IMtkRadioExIms. */
@VintfStability
oneway interface IMtkRadioExVoice {
    /** Lets a waiting call ring (refuse 0) or refuses it (1). */
    void setCallIndication(int request, int refuse, int call, int sequence, int cause,
            int client) = 11;
    void responseAcknowledgementMtk() = 24;
    void setResponseFunctionsMtkIms(IMtkRadioExVoiceResponse answers,
            IMtkRadioExVoiceIndication events) = 26;
}
