// SPDX-License-Identifier: MIT

package android.os;

import java.util.PriorityQueue;

/** Virtual time, and everything that waits for it. One thread does all the work. */
public final class Clock {
    private record Task(long time, long order, Handler handler, Object token, Runnable run)
            implements Comparable<Task> {
        @Override
        public int compareTo(Task other) {
            return time != other.time ? Long.compare(time, other.time)
                    : Long.compare(order, other.order);
        }
    }

    private static final PriorityQueue<Task> TASKS = new PriorityQueue<>();
    private static long sOrder;
    public static long now;

    public static void add(Handler handler, Object token, Runnable run, long delay) {
        TASKS.add(new Task(now + Math.max(delay, 0), sOrder++, handler, token, run));
    }

    public static void remove(Handler handler, Object token) {
        TASKS.removeIf(task -> task.handler == handler && (token == null || task.token == token));
    }

    public static boolean has(Handler handler, Object token) {
        return TASKS.stream().anyMatch(task -> task.handler == handler && task.token == token);
    }

    /** Runs what is due in the next milliseconds. */
    public static void run(long milliseconds) {
        long end = now + milliseconds;
        while (!TASKS.isEmpty() && TASKS.peek().time <= end) {
            Task task = TASKS.poll();
            now = task.time;
            task.run.run();
        }
        now = end;
    }

    /** Nothing waits for its time. */
    public static boolean isIdle() {
        return TASKS.isEmpty();
    }

    public static void reset() {
        TASKS.clear();
        now = 100_000;
    }
}
