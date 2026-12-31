// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.voice;

/** A call that waits for setCallIndication. Two more texts follow and are skipped when read. */
@VintfStability
parcelable IncomingCallNotification {
    String call;
    String number;
    String numberType;
    String mode;
    String sequence;
}
