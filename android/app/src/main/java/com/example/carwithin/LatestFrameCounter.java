package com.example.carwithin;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** SurfaceTexture frame bookkeeping: onFrameAvailable on a callback thread, take()/latched() on the encoder thread. */
final class LatestFrameCounter {
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong(), latched = new AtomicLong(), total = new AtomicLong();

    void onFrameAvailable() { pending.incrementAndGet(); }

    /** Number of updateTexImage calls to make now (callbacks received since the last take). */
    int take() { return pending.getAndSet(0); }

    /**
     * Records one latch of n callbacks. fresh=false: the decoder timestamp did not change (a late callback for a
     * buffer already latched), so it is neither a new picture nor a dropped frame.
     */
    void latched(int n, boolean fresh) {
        if (n <= 0 || !fresh) return;
        latched.incrementAndGet();
        total.incrementAndGet();
        dropped.addAndGet(n - 1);
    }

    long drainDropped() { return dropped.getAndSet(0); }
    long drainLatched() { return latched.getAndSet(0); }
    /** Fresh pictures latched since creation (never reset). */
    long totalLatched() { return total.get(); }
}
