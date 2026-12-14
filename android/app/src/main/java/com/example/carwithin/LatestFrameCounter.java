package com.example.carwithin;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** SurfaceTexture frame bookkeeping: onFrameAvailable on a callback thread, take() on the encoder thread. */
final class LatestFrameCounter {
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong(), latched = new AtomicLong(), total = new AtomicLong();

    void onFrameAvailable() { pending.incrementAndGet(); }

    /** Number of updateTexImage calls to make now; only the last frame is kept, the rest count as dropped. */
    int take() {
        int n = pending.getAndSet(0);
        if (n > 0) {
            latched.incrementAndGet();
            total.incrementAndGet();
            dropped.addAndGet(n - 1);
        }
        return n;
    }

    long drainDropped() { return dropped.getAndSet(0); }
    long drainLatched() { return latched.getAndSet(0); }
    /** Fresh pictures latched since creation (never reset). */
    long totalLatched() { return total.get(); }
}
