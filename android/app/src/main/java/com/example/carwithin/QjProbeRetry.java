package com.example.carwithin;

/** One startup wait budget. All times use the same monotonic millisecond clock. */
final class QjProbeRetry {
    final long deadline;
    private long nextProbe;
    private boolean progressed;

    QjProbeRetry(long now) { deadline = now + 60_000; nextProbe = now + 2_000; }
    synchronized boolean shouldProbe(long now) { return !progressed && now >= nextProbe && now < deadline; }
    synchronized void attempted(long now) { nextProbe = now + 2_000; }
    synchronized void progress() { progressed = true; }
}
