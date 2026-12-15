package com.example.carwithin.vendor.media;

import java.util.concurrent.atomic.AtomicLong;

/** CPU 位图路径的转换统计。取不到 Image 的帧单独计数，不进入转换耗时。 */
final class BitmapConversionStats {
    private final com.example.carwithin.LatencyStats convertTime = new com.example.carwithin.LatencyStats();
    private final AtomicLong unavailable = new AtomicLong(), unavailableTotal = new AtomicLong();

    void onConverted(long elapsedMs) { convertTime.add(elapsedMs); }

    /** 返回 true 表示本解码器第一次取图失败，调用方写一条告警。 */
    boolean onImageUnavailable() {
        unavailable.incrementAndGet();
        return unavailableTotal.incrementAndGet() == 1;
    }

    String drain() {
        return "YUV→位图（仅实际转换帧） " + convertTime.drain() + "，取图失败 " + unavailable.getAndSet(0) + " 帧";
    }

    long unavailableTotal() { return unavailableTotal.get(); }
}
