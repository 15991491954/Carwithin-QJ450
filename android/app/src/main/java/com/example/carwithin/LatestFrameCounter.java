package com.example.carwithin;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** SurfaceTexture frame bookkeeping: onFrameAvailable on a callback thread, take()/latched() on the encoder thread. */
final class LatestFrameCounter {
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong(), latched = new AtomicLong(), total = new AtomicLong();
    private final AtomicLong submittedWindow = new AtomicLong(), submittedTotal = new AtomicLong();
    private final AtomicLong replacedWindow = new AtomicLong(), replacedTotal = new AtomicLong();
    /** Encoder thread only: a fresh latched picture has not yet been submitted. */
    private boolean pendingFreshPicture;

    void onFrameAvailable() { pending.incrementAndGet(); }

    /** Number of updateTexImage calls to make now (callbacks received since the last take). */
    int take() { return pending.getAndSet(0); }

    /**
     * Records one latch of n callbacks. fresh=false: the decoder timestamp did not change (a late callback for a
     * buffer already latched), so it is neither a new picture nor a dropped frame.
     */
    synchronized void latched(int n, boolean fresh) {
        if (n <= 0 || !fresh) return;
        if (pendingFreshPicture) {
            replacedWindow.incrementAndGet();
            replacedTotal.incrementAndGet();
        }
        pendingFreshPicture = true;
        latched.incrementAndGet();
        total.incrementAndGet();
        dropped.addAndGet(n - 1);
    }

    long drainDropped() { return dropped.getAndSet(0); }
    long drainLatched() { return latched.getAndSet(0); }
    /** Fresh pictures latched since creation (never reset). */
    long totalLatched() { return total.get(); }
    long drainReplaced() { return replacedWindow.getAndSet(0); }
    long totalReplaced() { return replacedTotal.get(); }

    /** 编码线程每次把画面送入编码器时调用。fresh=true 表示这幅画面此前没有送过编码器。 */
    synchronized void submitted(boolean fresh) {
        if (!fresh) return;
        pendingFreshPicture = false;
        submittedWindow.incrementAndGet();
        submittedTotal.incrementAndGet();
    }

    long drainSubmitted() { return submittedWindow.getAndSet(0); }

    /** 已送入编码器的新画面数（不复位），与 CPU 路径 VideoPreview.updates 口径相同。 */
    long totalSubmitted() { return submittedTotal.get(); }
}
