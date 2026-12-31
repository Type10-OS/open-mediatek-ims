// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.voice;

import vendor.mediatek.hardware.mtkradioex.voice.IncomingCallNotification;

/** Call events from the modem, see IMtkRadioExVoice. kind is a RadioIndicationType. */
@VintfStability
oneway interface IMtkRadioExVoiceIndication {
    void incomingCallIndication(int kind, in IncomingCallNotification call) = 7;
}
