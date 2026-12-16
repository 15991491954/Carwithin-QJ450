// Derived from CarNine (c) 2026 xiaolu5hao, Apache-2.0. Modified for CarWithin. See bundled notices.
package com.example.carwithin.vendor.media;

import android.graphics.Bitmap;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaFormat;
import com.example.carwithin.BitmapFrameRateGate;
import com.example.carwithin.DecoderRecoveryGate;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CarLife 车机侧收到的是标准 Annex-B H.264 字节流（首帧前带 SPS/PPS）。
 *
 * <p>这里用 <b>同步 MediaCodec + ByteBuffer 输出</b>（不依赖 Surface），把每帧解成 YUV，
 * 自己转成 {@link Bitmap} 交给界面绘制。之所以不用 Surface：
 * 之前直接渲染到 SurfaceView 时，屏幕全黑（Surface 在布局变化后失效而 MediaCodec 静默丢帧），
 * 软件路径能保证画面一定画得出来，而且顺便能算出平均亮度，用来判断“手机到底有没有在发画面”。
 */
public final class H264Decoder {

    public record BitmapTarget(int width, int height) {
        boolean canHalve(int left, int top, int w, int h) {
            return width > 0 && height > 0 && w / 2 >= width && h / 2 >= height
                    && ((left | top | w | h) & 1) == 0;
        }
    }

    public interface Listener {
        default BitmapTarget bitmapTarget() { return null; }
        void onDecoderReady(int width, int height);

        void onFrameRendered(long totalFrames, int luminance);

        /** 解好的一帧（ARGB_8888）。注意：Bitmap 会被复用，绘制方必须立即拷贝或同步绘制。 */
        void onBitmap(Bitmap bitmap);

        /** Same as {@link #onBitmap(Bitmap)} plus the input pts of the frame (caller-defined clock, µs). */
        default void onBitmap(Bitmap bitmap, long ptsUs) {
            onBitmap(bitmap);
        }

        void onDecoderError(String message);

        /** 不中断解码的异常情况（只在首次出现时回调一次），在 feed 的调用线程上回调，由会话写入诊断日志。 */
        default void onDecoderWarning(String message) {}

        /** 取不到输入缓冲区、解码器已重置并开始等待下一个关键帧时，在 feed 的调用线程上回调。 */
        default void onInputStarved(int recoveries) {}
    }

    private static final int COLOR_FormatYUV420Flexible = 0x7F420888;

    private final Listener listener;
    /** Serializes codec/feed state with session release and bitmap timing snapshots. */
    private final Object codecLock = new Object();

    private MediaCodec codec;
    private MediaCodec.BufferInfo bufferInfo;
    private volatile boolean started;
    private volatile boolean released;
    private int width;
    private int height;

    private byte[] sps;
    private byte[] pps;

    private int[] argb;
    private Bitmap bitmap;
    private volatile long frameIndex;
    private int lastLuma = -1;
    /** Diagnostics: frames handed to the codec and wall time (elapsedRealtime) of the last decoded frame. */
    private volatile long queuedFrames;
    private volatile long lastOutputAtMs;

    /** Diagnostics windows: frame arrival (pts) → decoded output, and YUV→ARGB conversion time. */
    private final com.example.carwithin.LatencyStats decodeLatency = new com.example.carwithin.LatencyStats();
    private final BitmapConversionStats conversion = new BitmapConversionStats();
    /** 最近一次 getOutputImage 失败的原因，仅用于首次失败告警。 */
    private String lastImageFailure = "";
    private final com.example.carwithin.LatencyStats inputWait = new com.example.carwithin.LatencyStats();
    private volatile int inputStarvationRecoveries;
    private final AtomicLong suppressedBitmaps = new AtomicLong();
    private volatile boolean resetForKeyFrame;
    private final DecoderRecoveryGate recoveryGate = new DecoderRecoveryGate();
    private final BitmapFrameRateGate bitmapFrameRateGate;
    private final QjBitmapRows bitmapRows;
    /** 显卡转码模式的输出 Surface（null = CPU 位图模式）。 */
    private final android.view.Surface outputSurface;
    /** 显卡模式：接收线程上 releaseOutputBuffer(render=true) 的耗时，用于确认接收线程不被阻塞。 */
    private final com.example.carwithin.LatencyStats releaseTime = new com.example.carwithin.LatencyStats();

    /** One diagnostic window (resets): decoder latency, conversion time, and bitmap-frame gate counters. */
    public String drainTimings() {
        String conversion = outputSurface != null
            ? "，显卡输出 releaseOutputBuffer " + releaseTime.drain()
            : "，" + this.conversion.drain() + "，位图闸门跳过 " + suppressedBitmaps.getAndSet(0) + " 帧";
        long outputAge = lastOutputAtMs == 0 ? -1 : Math.max(0, android.os.SystemClock.elapsedRealtime() - lastOutputAtMs);
        String result = "到达→解出 " + decodeLatency.drain() + conversion + "，输入等待 " + inputWait.drain()
            + "，输入已入队 " + queuedFrames + "／已解出 " + frameIndex + "，距上次解出 " + outputAge + " ms"
            + "，输入饥饿恢复 " + inputStarvationRecoveries + " 次，关键帧等待期间跳过 " + recoveryGate.skippedFrames()
            + " 帧，等待关键帧恢复=" + resetForKeyFrame;
        return result;
    }

    public long getQueuedFrames() {
        return queuedFrames;
    }

    public long getDecodedFrames() {
        return frameIndex;
    }

    public long getLastOutputAtMs() {
        return lastOutputAtMs;
    }

    public int getInputStarvationRecoveries() { return inputStarvationRecoveries; }
    public long getSkippedFramesWaitingForKey() { return recoveryGate.skippedFrames(); }
    public boolean isWaitingForKeyFrame() { return recoveryGate.isWaitingForKeyFrame(); }

    static boolean containsIdrForRecovery(byte[] data, int offset, int length) {
        if (data == null || offset < 0 || length < 0 || offset > data.length - length) return false;
        int end = offset + length;
        for (int i = offset; i + 3 < end; i++) {
            int nal = -1;
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) nal = i + 3;
            else if (i + 4 < end && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) nal = i + 4;
            if (nal >= 0 && nal < end && (data[nal] & 0x1F) == 5) return true;
        }
        return false;
    }

    private static boolean hasIdr(byte[] data, int offset, int length) {
        return containsIdrForRecovery(data, offset, length);
    }

    public H264Decoder(Listener listener) { this(listener, 30); }

    /** maxBitmapFps bounds CPU YUV→ARGB conversion, independently of compressed H.264 input cadence. */
    public H264Decoder(Listener listener, int maxBitmapFps) {
        this(listener, maxBitmapFps, null);
    }

    /**
     * outputSurface != null：显卡转码模式，解码结果直接 releaseOutputBuffer(render=true) 到该 Surface
     * （SurfaceTexture），不做 YUV→位图、不调用 onBitmap。为 null 时与原有 CPU 路径完全相同。
     */
    public H264Decoder(Listener listener, int maxBitmapFps, android.view.Surface outputSurface) {
        this(listener, maxBitmapFps, outputSurface, false);
    }

    public H264Decoder(Listener listener, int maxBitmapFps, android.view.Surface outputSurface, boolean qj450) {
        bitmapRows = qj450 && outputSurface == null ? new QjBitmapRows() : null;
        this.listener = listener;
        this.bitmapFrameRateGate = new BitmapFrameRateGate(maxBitmapFps);
        this.outputSurface = outputSurface;
    }

    public android.view.Surface getOutputSurface() {
        return outputSurface;
    }

    public boolean isStarted() {
        return started;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public int getLastLuma() {
        return lastLuma;
    }

    /** 送一帧（access unit）进来解码。 */
    public void feed(byte[] data, int offset, int length, long ptsUs, int fallbackWidth, int fallbackHeight) {
        synchronized (codecLock) {
            feedLocked(data, offset, length, ptsUs, fallbackWidth, fallbackHeight);
        }
    }

    private void feedLocked(byte[] data, int offset, int length, long ptsUs, int fallbackWidth, int fallbackHeight) {
        if (released || data == null || length <= 0) {
            return;
        }
        try {
            boolean keyFrame = hasIdr(data, offset, length);
            if (resetForKeyFrame && !keyFrame) {
                recoveryGate.shouldQueue(false);
                return;
            }
            if (!recoveryGate.shouldQueue(keyFrame)) return;
            if (resetForKeyFrame && keyFrame) resetForKeyFrame = false;
            if (!started && !scanConfig(data, offset, length)) return;
            if (!started && !startDecoder(fallbackWidth, fallbackHeight)) return;
            if (!queue(data, offset, length, ptsUs, keyFrame)) return;
            drain();
        } catch (Throwable t) {
            listener.onDecoderError("解码异常：" + t);
            release();
        }
    }

    // ------------------------------------------------------------ 初始化

    private boolean scanConfig(byte[] b, int off, int len) {
        int end = off + len - 4;
        for (int i = off; i < end; i++) {
            int nalStart;
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
                nalStart = i + 3;
            } else if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 0 && b[i + 3] == 1) {
                nalStart = i + 4;
            } else {
                continue;
            }
            if (nalStart >= off + len) {
                break;
            }
            int type = b[nalStart] & 0x1F;
            if (type == 7 && sps == null) {
                sps = sliceWithStartCode(b, i, nalStart, off + len);
            } else if (type == 8 && pps == null) {
                pps = sliceWithStartCode(b, i, nalStart, off + len);
            }
            if (sps != null && pps != null) {
                return true;
            }
        }
        return sps != null && pps != null;
    }

    /** 从起始码到下一个起始码之前的这段 NAL（含起始码）。 */
    private static byte[] sliceWithStartCode(byte[] b, int startCodeAt, int nalAt, int end) {
        int next = end;
        for (int i = nalAt + 1; i < end - 3; i++) {
            if (b[i] == 0 && b[i + 1] == 0 && (b[i + 2] == 1 || (b[i + 2] == 0 && b[i + 3] == 1))) {
                next = i;
                break;
            }
        }
        byte[] out = new byte[next - startCodeAt];
        System.arraycopy(b, startCodeAt, out, 0, out.length);
        return out;
    }

    private boolean startDecoder(int fallbackWidth, int fallbackHeight) {
        try {
            codec = MediaCodec.createDecoderByType("video/avc");
            MediaFormat format = MediaFormat.createVideoFormat("video/avc",
                    Math.max(16, fallbackWidth), Math.max(16, fallbackHeight));
            format.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
            format.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024);
            codec.configure(format, outputSurface, null, 0);
            codec.start();
            bufferInfo = new MediaCodec.BufferInfo();
            started = true;
            width = fallbackWidth;
            height = fallbackHeight;
            listener.onDecoderReady(fallbackWidth, fallbackHeight);
            return true;
        } catch (Throwable t) {
            listener.onDecoderError("解码器启动失败：" + t);
            release();
            return false;
        }
    }

    // ------------------------------------------------------------ 解码

    private boolean queue(byte[] data, int off, int len, long ptsUs, boolean keyFrame) {
        int index = codec.dequeueInputBuffer(1000);
        if (index < 0) {
            long waitStarted = android.os.SystemClock.elapsedRealtimeNanos();
            drain();
            index = codec.dequeueInputBuffer(4000);
            inputWait.addElapsed(waitStarted, android.os.SystemClock.elapsedRealtimeNanos());
        }
        if (index < 0) {
            recoveryGate.onInputStarved();
            inputStarvationRecoveries++;
            resetForKeyFrame = true;
            resetCodecAfterInputStarvation();
            listener.onInputStarved(inputStarvationRecoveries);
            return false;
        }
        if (resetForKeyFrame && !keyFrame) return false;
        if (resetForKeyFrame && keyFrame) resetForKeyFrame = false;
        ByteBuffer in = codec.getInputBuffer(index);
        if (in == null || in.capacity() < len) {
            throw new IllegalStateException("CarLife 视频帧大于解码器输入缓冲区");
        }
        in.clear();
        in.put(data, off, len);
        codec.queueInputBuffer(index, 0, len, ptsUs, 0);
        queuedFrames++;
        recoveryGate.onQueued(hasIdr(data, off, len));
        return true;
    }

    /** Discard all queued decode references; configure a fresh decoder at the next IDR. */
    private void resetCodecAfterInputStarvation() {
        MediaCodec stale = codec;
        codec = null;
        bufferInfo = null;
        started = false;
        if (stale != null) {
            try { stale.stop(); } catch (Throwable ignored) {}
            try { stale.release(); } catch (Throwable ignored) {}
        }
    }

    private void drain() {
        while (true) {
            int output = codec.dequeueOutputBuffer(bufferInfo, 0);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = codec.getOutputFormat();
                width = f.getInteger(MediaFormat.KEY_WIDTH);
                height = f.getInteger(MediaFormat.KEY_HEIGHT);
                if (f.containsKey("crop-right") && f.containsKey("crop-bottom")) {
                    width = f.getInteger("crop-right") - (f.containsKey("crop-left") ? f.getInteger("crop-left") : 0) + 1;
                    height = f.getInteger("crop-bottom") - (f.containsKey("crop-top") ? f.getInteger("crop-top") : 0) + 1;
                }
                android.util.Log.d("CarNine/H264", "输出画布 " + width + "x" + height
                        + " color-format=" + (f.containsKey(MediaFormat.KEY_COLOR_FORMAT) ? f.getInteger(MediaFormat.KEY_COLOR_FORMAT) : -1));
                // 显卡模式：把解码器实际画面尺寸（已去掉对齐补边）交给编码线程计算画面位置。
                if (outputSurface != null) listener.onDecoderReady(width, height);
                continue;
            }
            if (output < 0) {
                return;
            }
            if (bufferInfo.size > 0 && outputSurface != null) {
                long ptsUs = bufferInfo.presentationTimeUs;
                long outNs = android.os.SystemClock.elapsedRealtimeNanos();
                decodeLatency.add((outNs / 1000 - ptsUs) / 1000);
                // 画面交给 SurfaceTexture，时间戳 = pts×1000（CarLife 到达时刻 ns），由编码线程取用。
                codec.releaseOutputBuffer(output, true);
                releaseTime.addElapsed(outNs, android.os.SystemClock.elapsedRealtimeNanos());
                frameIndex++;
                lastOutputAtMs = android.os.SystemClock.elapsedRealtime();
                listener.onFrameRendered(frameIndex, lastLuma);
                continue;
            }
            if (bufferInfo.size > 0) {
                long ptsUs = bufferInfo.presentationTimeUs;
                long outNs = android.os.SystemClock.elapsedRealtimeNanos();
                // pts 由调用方填入帧到达时刻（elapsedRealtime µs），差值即“到达→解出”耗时。
                decodeLatency.add((outNs / 1000 - ptsUs) / 1000);
                if (bitmapFrameRateGate.shouldRender(ptsUs)) {
                    if (render(output, ptsUs)) {
                        bitmapFrameRateGate.rendered(ptsUs);
                        // 只统计实际转换的帧；闸门跳过的帧单独计数（旧统计把跳过帧算进分母，偏低）。
                        conversion.onConverted((android.os.SystemClock.elapsedRealtimeNanos() - outNs) / 1_000_000);
                    } else if (conversion.onImageUnavailable()) {
                        // 取图失败不推进闸门，下一帧立即重试；只在本解码器首次失败时告警，之后看 5 秒诊断行的“取图失败 N 帧”。
                        listener.onDecoderWarning("解码器输出取不到 Image（" + lastImageFailure + "），本帧未转换为位图，仪表画面暂不更新");
                    }
                } else {
                    suppressedBitmaps.incrementAndGet();
                }
                frameIndex++;
                lastOutputAtMs = android.os.SystemClock.elapsedRealtime();
                listener.onFrameRendered(frameIndex, lastLuma);
            }
            codec.releaseOutputBuffer(output, false);
        }
    }

    /** 把 YUV 输出转成 Bitmap（复用同一个 Bitmap，避免每帧分配）。取不到 Image 时返回 false。 */
    private boolean render(int index, long ptsUs) {
        Image image = null;
        lastImageFailure = "";
        try {
            image = codec.getOutputImage(index);
        } catch (Throwable t) {
            lastImageFailure = t.toString();
        }
        if (image == null) {
            if (lastImageFailure.isEmpty()) lastImageFailure = "getOutputImage 返回 null";
            return false;
        }
        try {
            android.graphics.Rect crop = image.getCropRect();
            int w = crop.width();
            int h = crop.height();
            BitmapTarget target = bitmapRows == null ? null : listener.bitmapTarget();
            boolean halve = target != null && target.canHalve(crop.left, crop.top, w, h);
            int outWidth = halve ? w / 2 : w;
            int outHeight = halve ? h / 2 : h;
            ensureBitmap(outWidth, outHeight);
            Image.Plane[] planes = image.getPlanes();
            Image.Plane yp = planes[0];
            Image.Plane up = planes[1];
            Image.Plane vp = planes[2];
            ByteBuffer yb = yp.getBuffer();
            ByteBuffer ub = up.getBuffer();
            ByteBuffer vb = vp.getBuffer();
            int yRowStride = yp.getRowStride();
            int yPixStride = yp.getPixelStride();
            int uRowStride = up.getRowStride();
            int uPixStride = up.getPixelStride();
            int vRowStride = vp.getRowStride();
            int vPixStride = vp.getPixelStride();

            if (bitmapRows != null) {
                lastLuma = bitmapRows.convert(yb, yRowStride, yPixStride, ub, uRowStride, uPixStride,
                        vb, vRowStride, vPixStride, crop.left, crop.top, w, h, argb, halve);
                bitmap.setPixels(argb, 0, outWidth, 0, 0, outWidth, outHeight);
                listener.onBitmap(bitmap, ptsUs);
                return true;
            }
            long sumY = 0;
            int idx = 0;
            for (int y = 0; y < h; y++) {
                int sourceY = crop.top + y;
                int yBase = sourceY * yRowStride;
                int uBase = (sourceY >> 1) * uRowStride;
                int vBase = (sourceY >> 1) * vRowStride;
                for (int x = 0; x < w; x++) {
                    int sourceX = crop.left + x;
                    int Y = yb.get(yBase + sourceX * yPixStride) & 0xFF;
                    int U = ub.get(uBase + (sourceX >> 1) * uPixStride) & 0xFF;
                    int V = vb.get(vBase + (sourceX >> 1) * vPixStride) & 0xFF;
                    sumY += Y;
                    argb[idx++] = yuv2rgb(Y, U, V);
                }
            }
            lastLuma = (int) (sumY / (long) (w * h));
            bitmap.setPixels(argb, 0, w, 0, 0, w, h);
            listener.onBitmap(bitmap, ptsUs);
            return true;
        } finally {
            image.close();
        }
    }

    private void ensureBitmap(int w, int h) {
        if (bitmap == null || bitmap.getWidth() != w || bitmap.getHeight() != h) {
            if (bitmap != null) bitmap.recycle();
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            argb = new int[w * h];
        }
    }

    /** BT.601 limited range YUV → ARGB。 */
    static int yuv2rgb(int y, int u, int v) {
        int c = y - 16;
        if (c < 0) {
            c = 0;
        }
        int d = u - 128;
        int e = v - 128;
        int r = (298 * c + 409 * e + 128) >> 8;
        int g = (298 * c - 100 * d - 208 * e + 128) >> 8;
        int b = (298 * c + 516 * d + 128) >> 8;
        r = clamp(r);
        g = clamp(g);
        b = clamp(b);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    public void release() {
        synchronized (codecLock) {
            releaseLocked();
        }
    }

    private void releaseLocked() {
        released = true;
        if (bitmap != null) {
            bitmap.recycle();
            bitmap = null;
            argb = null;
        }
        started = false;
        if (codec != null) {
            try {
                codec.stop();
            } catch (Throwable ignored) {
            }
            try {
                codec.release();
            } catch (Throwable ignored) {
            }
            codec = null;
        }
    }
}
