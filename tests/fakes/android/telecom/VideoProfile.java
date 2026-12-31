// SPDX-License-Identifier: MIT

package android.telecom;

/** Only asked whether a call is a video call. */
public class VideoProfile {
    public static boolean isVideo(int state) {
        return (state & 3) != 0;
    }
}
