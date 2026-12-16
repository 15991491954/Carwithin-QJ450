package com.example.carwithin;

import java.util.ArrayDeque;

/**
 * Ordered frame queue for EasyConn pull mode (the instrument fetches one frame per 0x72 request).
 *
 * <p>H.264 P frames reference the previous frame, so every frame after an IDR is delivered in
 * encoder order; none is skipped. A newer IDR resets references, so frames still pending before
 * it are discarded and the IDR is sent next. If the instrument stops pulling and the backlog
 * reaches {@link #MAX_PENDING_FRAMES}, the whole backlog is discarded, later P frames are dropped
 * until the next IDR, and a one-shot key-frame request is raised for the encoder.
 */
final class EasyConnFrameMailbox {
    /** About 0.4 s at 30 fps. Normal pulls (~30/s) keep the backlog at 0–3 frames. */
    static final int MAX_PENDING_FRAMES = 12;

    /** A queued encoded frame. sourceNs = CarLife arrival (elapsedRealtimeNanos, 0 = unknown); offeredNs = System.nanoTime() at queueing. */
    static final class Entry {
        final byte[] data;
        final long sourceNs;
        final long offeredNs;
        Entry(byte[] data, long sourceNs, long offeredNs) { this.data = data; this.sourceNs = sourceNs; this.offeredNs = offeredNs; }
    }

    private final ArrayDeque<Entry> pending = new ArrayDeque<>();
    private boolean hasSeenKeyFrame;
    private boolean waitingForKeyFrame;
    private boolean keyFrameRequested;
    private int keyFramesOffered;
    private int deltaFramesOffered;
    private int droppedBeforeKey;
    private int supersededByKey;
    private int droppedAfterOverflow;
    private int overflowResets;
    private int maxPending;
    static final class Overflow {
        final long atNs, bytes, oldestAgeNs;
        final int depth, sequence;
        final boolean waitingForKeyFrame;
        Overflow(long atNs, long bytes, long oldestAgeNs, int depth, int sequence, boolean waiting) {
            this.atNs=atNs; this.bytes=bytes; this.oldestAgeNs=oldestAgeNs;
            this.depth=depth; this.sequence=sequence; this.waitingForKeyFrame=waiting;
        }
    }

    synchronized void offer(byte[] frame, boolean keyFrame) { offer(frame, keyFrame, 0L); }

    synchronized Overflow offer(byte[] frame, boolean keyFrame, long sourceNs) {
        if (frame == null || frame.length == 0) return null;
        Entry entry = new Entry(frame, sourceNs, System.nanoTime());
        if (keyFrame) {
            keyFramesOffered++;
            supersededByKey += pending.size();
            pending.clear();
            hasSeenKeyFrame = true;
            waitingForKeyFrame = false;
            pending.addLast(entry);
        } else {
            deltaFramesOffered++;
            if (!hasSeenKeyFrame) { droppedBeforeKey++; return null; }
            if (waitingForKeyFrame) { droppedAfterOverflow++; return null; }
            pending.addLast(entry);
            if (pending.size() >= MAX_PENDING_FRAMES) {
                long bytes=0;
                for (Entry queued:pending) bytes+=queued.data.length;
                Overflow event=new Overflow(entry.offeredNs,bytes,entry.offeredNs-pending.getFirst().offeredNs,
                    pending.size(),overflowResets+1,waitingForKeyFrame);
                droppedAfterOverflow += pending.size();
                pending.clear();
                waitingForKeyFrame = true;
                keyFrameRequested = true;
                overflowResets++;
                maxPending = Math.max(maxPending, MAX_PENDING_FRAMES);
                return event;
            }
        }
        maxPending = Math.max(maxPending, pending.size());
        return null;
    }

    synchronized byte[] take() {
        Entry entry = pending.pollFirst();
        return entry == null ? null : entry.data;
    }

    synchronized Entry takeEntry() { return pending.pollFirst(); }

    /** True once after an overflow, so the encoder can produce a recovery IDR. */
    synchronized boolean takeKeyFrameRequest() {
        boolean requested = keyFrameRequested;
        keyFrameRequested = false;
        return requested;
    }

    synchronized int pendingFrames() { return pending.size(); }
    synchronized int droppedFrames() { return droppedBeforeKey + supersededByKey + droppedAfterOverflow; }
    synchronized int droppedBeforeKey() { return droppedBeforeKey; }
    synchronized int supersededByKey() { return supersededByKey; }
    synchronized int droppedAfterOverflow() { return droppedAfterOverflow; }
    synchronized int overflowResets() { return overflowResets; }
    synchronized int keyFramesOffered() { return keyFramesOffered; }
    synchronized int deltaFramesOffered() { return deltaFramesOffered; }
    synchronized int maxPending() { return maxPending; }

    /** One-line statistics for the diagnostic log. */
    synchronized String summary() {
        return "编码输出 关键帧" + keyFramesOffered + "/增量帧" + deltaFramesOffered
            + "；待发 " + pending.size() + "（峰值 " + maxPending + "）"
            + "；丢弃：首个关键帧前 " + droppedBeforeKey
            + "，被新关键帧取代 " + supersededByKey
            + "，积压溢出 " + droppedAfterOverflow + "（重置 " + overflowResets + " 次）";
    }
}
