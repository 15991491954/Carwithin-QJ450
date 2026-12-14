package com.example.carwithin;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * 赛450 显卡转码：仪表解码器输出到这里的 SurfaceTexture（外部纹理），编码线程按与 CPU 路径相同的几何
 * 绘制到编码器 Surface，并叠加电池卡片纹理。只能在编码线程（GpuEncoderSurface 的 EGL 上下文）上构造、调用、关闭；
 * 唯一例外是帧到达回调，它在独立的回调线程上只做计数。
 */
final class GpuDecodeTarget implements AutoCloseable {
    private static final String PRECISION = "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n";
    private static final String VERTEX = "uniform mat4 uTex;attribute vec2 aPosition;attribute vec2 aUv;varying vec2 vUv;"
        + "void main(){gl_Position=vec4(aPosition,0.0,1.0);vUv=(uTex*vec4(aUv,0.0,1.0)).xy;}";
    // 片元精度优先 highp：1920 宽来源用 mediump 纹理坐标会损失亚像素精度，影响清晰度。
    private static final String OES = "#extension GL_OES_EGL_image_external : require\n" + PRECISION
        + "uniform samplerExternalOES uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}";
    private static final String RGBA = PRECISION
        + "uniform sampler2D uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}";

    private static final class Program {
        final int id, position, uv, sampler, matrix;
        Program(int id) {
            this.id = id;
            position = GLES20.glGetAttribLocation(id, "aPosition");
            uv = GLES20.glGetAttribLocation(id, "aUv");
            sampler = GLES20.glGetUniformLocation(id, "uTexture");
            matrix = GLES20.glGetUniformLocation(id, "uTex");
            if (position < 0 || uv < 0 || matrix < 0) throw new IllegalStateException("GL attributes");
        }
    }

    private final GpuEncoderSurface encoder;
    final LatestFrameCounter frames = new LatestFrameCounter();
    /** 每 5 秒诊断：取帧（updateTexImage）耗时、绘制+交换耗时。 */
    final LatencyStats latchTime = new LatencyStats(), drawTime = new LatencyStats();
    private final HandlerThread callbacks = new HandlerThread("CarWithin-GpuFrames");
    private Program oes, card;
    private int oesTexture, cardTexture;
    private SurfaceTexture texture;
    private Surface surface;
    private final float[] matrix = new float[16], identity = new float[16];
    private final FloatBuffer quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private boolean hasPicture, cardVisible;
    private long timestampNs, latchedAtNs;

    GpuDecodeTarget(GpuEncoderSurface encoder) {
        this.encoder = encoder;
        callbacks.start();
        try {
            oes = new Program(GpuEncoderSurface.program(VERTEX, OES));
            card = new Program(GpuEncoderSurface.program(VERTEX, RGBA));
            int[] names = new int[2];
            GLES20.glGenTextures(2, names, 0);
            oesTexture = names[0];
            cardTexture = names[1];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture);
            linearClamp(GLES11Ext.GL_TEXTURE_EXTERNAL_OES); // GL_LINEAR、无 mipmap，与 Skia 双线性一致
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cardTexture);
            linearClamp(GLES20.GL_TEXTURE_2D);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            texture = new SurfaceTexture(oesTexture);
            // 回调放在独立线程：不依赖主线程，主线程卡顿时也不会延误取帧。
            texture.setOnFrameAvailableListener(t -> frames.onFrameAvailable(), new Handler(callbacks.getLooper()));
            surface = new Surface(texture);
            Matrix.setIdentityM(identity, 0);
            Matrix.setIdentityM(matrix, 0);
            GpuEncoderSurface.check("decode target setup");
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    Surface surface() { return surface; }
    boolean hasPicture() { return hasPicture; }
    /** 当前画面的解码器时间戳（= CarLife 到达时刻，elapsedRealtime ns）。 */
    long timestampNs() { return timestampNs; }
    long latchedAtNs() { return latchedAtNs; }

    /** 取出全部已到达帧，只保留最新一帧（旧帧丢弃，解码器输出不会因队列满而停住）。返回 true 表示有新画面。 */
    boolean latch() {
        int n = frames.take();
        if (n == 0) return false;
        long started = SystemClock.elapsedRealtimeNanos();
        for (int i = 0; i < n; i++) texture.updateTexImage();
        texture.getTransformMatrix(matrix);
        long timestamp = texture.getTimestamp();
        long now = SystemClock.elapsedRealtimeNanos();
        latchTime.addElapsed(started, now);
        // 解码器 pts 严格递增：时间戳不变说明是迟到的回调、并没有新画面，不算新画面（避免“新画面”帧率虚高）。
        boolean fresh = !hasPicture || timestamp != timestampNs;
        frames.latched(n, fresh);
        if (!fresh) return false;
        timestampNs = timestamp;
        latchedAtNs = now;
        hasPicture = true;
        return true;
    }

    /** 电池卡片（编码画布尺寸、透明背景）。null 表示隐藏。只在卡片变化时调用。 */
    void setCard(Bitmap bitmap) {
        cardVisible = bitmap != null;
        if (bitmap == null) return;
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cardTexture);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        GpuEncoderSurface.check("card upload");
    }

    /** ndc = GpuFrameGeometry.ndc(画面矩形)；scissor = 可用区域（显示区域以内）。 */
    void draw(float[] ndc, int[] scissor, long ptsUs) {
        long started = SystemClock.elapsedRealtimeNanos();
        GLES20.glViewport(0, 0, encoder.width(), encoder.height());
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glScissor(scissor[0], scissor[1], scissor[2], scissor[3]);
        setQuad(ndc[0], ndc[1], ndc[2], ndc[3], false);
        drawQuad(oes, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture, matrix);
        if (cardVisible) {
            // Bitmap 为预乘 alpha，首行在上：翻转 v。
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            setQuad(-1f, -1f, 1f, 1f, true);
            drawQuad(card, GLES20.GL_TEXTURE_2D, cardTexture, identity);
            GLES20.glDisable(GLES20.GL_BLEND);
        }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GpuEncoderSurface.check("gpu draw");
        encoder.present(ptsUs);
        drawTime.addElapsed(started, SystemClock.elapsedRealtimeNanos());
    }

    private void setQuad(float x0, float y0, float x1, float y1, boolean flipV) {
        float v0 = flipV ? 1f : 0f, v1 = flipV ? 0f : 1f;
        quad.position(0);
        quad.put(new float[]{x0, y0, 0f, v0, x1, y0, 1f, v0, x0, y1, 0f, v1, x1, y1, 1f, v1}).position(0);
    }

    private void drawQuad(Program program, int target, int name, float[] textureMatrix) {
        GLES20.glUseProgram(program.id);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(target, name);
        GLES20.glUniform1i(program.sampler, 0);
        GLES20.glUniformMatrix4fv(program.matrix, 1, false, textureMatrix, 0);
        quad.position(0);
        GLES20.glVertexAttribPointer(program.position, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(program.position);
        quad.position(2);
        GLES20.glVertexAttribPointer(program.uv, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(program.uv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(program.position);
        GLES20.glDisableVertexAttribArray(program.uv);
        GLES20.glBindTexture(target, 0);
    }

    private static void linearClamp(int target) {
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    @Override
    public void close() {
        if (surface != null) { surface.release(); surface = null; }
        if (texture != null) {
            texture.setOnFrameAvailableListener(null);
            texture.release();
            texture = null;
        }
        if (oesTexture != 0 || cardTexture != 0) GLES20.glDeleteTextures(2, new int[]{oesTexture, cardTexture}, 0);
        oesTexture = 0;
        cardTexture = 0;
        if (oes != null) GLES20.glDeleteProgram(oes.id);
        if (card != null) GLES20.glDeleteProgram(card.id);
        oes = null;
        card = null;
        callbacks.quitSafely();
    }
}
