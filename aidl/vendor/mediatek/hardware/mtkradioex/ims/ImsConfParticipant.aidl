// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.ims;

/** Someone in a conference. status: connected, on-hold or disconnected. */
@VintfStability
parcelable ImsConfParticipant {
    String address;
    String endpoint;
    String entity;
    String name;
    String status;
}
