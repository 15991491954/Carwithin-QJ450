package com.example.carwithin;

import java.util.Locale;

/** Thread-safe average/max accumulator for one diagnostic window (milliseconds). */
public final class LatencyStats {
    private long count;
    private long sum;
    private long max;

    public synchronized void add(long valueMs) {
        if (valueMs < 0) return;
        count++;
        sum += valueMs;
        if (valueMs > max) max = valueMs;
    }

    /** Records elapsed time between monotonic nanosecond timestamps. */
    public synchronized void addElapsed(long startedAtNs, long completedAtNs) {
        if (completedAtNs < startedAtNs) return;
        add((completedAtNs - startedAtNs) / 1_000_000L);
    }

    public synchronized long count() { return count; }

    public synchronized long max() { return max; }

    public synchronized String describe() {
        if (count == 0) return "无";
        return String.format(Locale.ROOT, "均%.0f/最大%d ms（%d帧）", sum * 1.0 / count, max, count);
    }

    /** Describes the window and starts a new one. */
    public synchronized String drain() {
        String text = describe();
        count = 0;
        sum = 0;
        max = 0;
        return text;
    }
}
