// SPDX-License-Identifier: MIT

package android.os;

public final class Message {
    public int what;
    public Messenger replyTo;
    Runnable callback;

    public static Message obtain() {
        return new Message();
    }

    public static Message obtain(Message original) {
        Message copy = new Message();
        copy.what = original.what;
        copy.replyTo = original.replyTo;
        return copy;
    }
}
