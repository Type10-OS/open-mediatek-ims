// SPDX-License-Identifier: MIT

package android.os;

public class Handler {
    public interface Callback {
        boolean handleMessage(Message message);
    }

    public Handler() { }

    public Handler(Looper looper) { }

    public Handler(Looper looper, Callback callback) { }

    public void handleMessage(Message message) { }

    public void dispatchMessage(Message message) {
        message.callback.run();
    }

    public final boolean post(Runnable run) {
        return postDelayed(run, 0);
    }

    public final boolean postDelayed(Runnable run, long delay) {
        return postDelayed(run, run, delay);
    }

    public final boolean postDelayed(Runnable run, Object token, long delay) {
        Message message = new Message();
        message.callback = run;
        Clock.add(this, token, () -> dispatchMessage(message), delay);
        return true;
    }

    public final void removeCallbacks(Runnable run) {
        Clock.remove(this, run);
    }

    public final void removeCallbacksAndMessages(Object token) {
        Clock.remove(this, token);
    }

    public final boolean hasCallbacks(Runnable run) {
        return Clock.has(this, run);
    }

    public final Looper getLooper() {
        return Looper.getMainLooper();
    }
}
