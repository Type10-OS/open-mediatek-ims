// SPDX-License-Identifier: MIT

package vendor.mediatek.hardware.mtkradioex.ims;

import vendor.mediatek.hardware.mtkradioex.ims.ImsConfParticipant;

/** Events from the modem, see IMtkRadioExIms. kind is a RadioIndicationType. */
@VintfStability
oneway interface IMtkRadioExImsIndication {
    void imsBearerStateNotify(int kind, int network, int up, String name) = 0;
    void imsBearerInit(int kind) = 1;
    void imsRegistrationInfo(int kind, int state, int services) = 13;
    /**
     * State of a call: 0 call id, 1 event, 2 tone from the network, 3 traffic channel, 4 direction,
     * 5 mode, 6 number, 7 number type, 8 the caller's P-Asserted-Identity, 9 cause.
     * Modes: 20 IMS, 22 a conference that this phone hosts, 24 a call in one that the other side
     * hosts, each one higher with video; lower ones are 2G and 3G. A dialled call has none yet with
     * event 130.
     */
    void callInfoIndication(int kind, in String[] state) = 28;
    /** The mode of a call has changed, see callInfoIndication. The last three are not known. */
    void callmodChangeIndicator(int kind, String call, String mode, String third, String fourth,
            String fifth) = 29;
    /**
     * The result for one call of a conference. conference is the id of the call that hosts it.
     * action: 0 the call has joined, unlike in controlImsConferenceCallMember. result: 0 success.
     */
    void econfResultIndication(int kind, String conference, String action, String number,
            String result, String cause, String call) = 30;
    /**
     * A SIP message of a call. direction: 0 sent, 1 received. message: 0 request, 1 answer.
     * method: 1 INVITE; an answer has the method of its request. code: 0 for most requests.
     */
    void sipCallProgressIndicator(int kind, String call, String direction, String message,
            String method, String code, String text) = 31;
    /**
     * Everyone else in the conference, but not of which one. Never empty. Those who have left can
     * still be in it, see the status.
     */
    void imsConferenceInfoIndication(int kind, in ImsConfParticipant[] participants) = 32;
    /**
     * The codec of the call that is not held, at its answer or before, and each time it is resumed.
     * 6 is AMR, 7 and 33 AMR-WB, 23 to 25 and 32 EVS (NB, WB, SWB, FB); from 128 on, the upper four
     * bits are 8 to 11 for the same four kinds of EVS.
     */
    void speechCodecInfoIndication(int kind, int codec) = 37;
    /**
     * The network that carries a call. domain: 0 for 2G or 3G, 1 for IMS. technology: 1 LTE,
     * 2 Wi-Fi, 3 5G, and -1 with domain 0.
     */
    void callRatIndication(int kind, int domain, int technology) = 40;
}
