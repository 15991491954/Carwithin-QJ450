# 赛450 仪表显卡转换 实施计划

> 依据：`docs/superpowers/specs/2026-12-14-qj450-bitmap-conversion-design.md`（第 4 节）。
> 执行方式：按任务顺序逐个完成，每个任务先写测试、确认失败、再实现、确认通过、提交。

**目标：** 赛450（`QJ_SAISAI450_5`）的仪表转码改为“解码器 → SurfaceTexture → 编码线程显卡绘制 → 编码器”，CarLife 接收线程不再做逐像素转换和整幅复制。

**架构：** 编码线程在已有 `GpuEncoderSurface` 的 EGL 上下文里创建外部纹理和 `SurfaceTexture`，经 `GpuDecodeBridge` 交给 `CarLifeSession`；`CarLifeSession` 以该 Surface 重建仪表解码器。编码线程每轮取出全部已到达帧、只用最新一帧，按与现有 `draw()` 相同的几何绘制，再叠加电池卡片纹理。任何一步失败都退回现有 CPU 路径（兼容方式）。

**不改动：** 兼容方式的 CPU 转换代码（`H264Decoder.render()`、`VideoPreview.update()/draw()`）、CarLife 协议、仪表协议、编码器参数、发帧队列、手机预览、局域网浏览器、其他车型。

**测试约束：** 单元测试是纯 JUnit（无 Android 桩），所以只有纯 Kotlin/Java 逻辑可测：模式选择、几何、最新帧计数、电池卡片变化判断。显卡与解码器绑定只能实车验证。

---

## 文件清单

| 文件 | 动作 | 职责 |
|---|---|---|
| `InstrumentTranscode.kt` | 新建 | 转码方式枚举、存储编码、是否启用显卡的判断 |
| `GpuFrameGeometry.java` | 新建 | 由画布、显示区域、来源尺寸算出画面矩形、NDC 顶点、裁剪框（纯 Java） |
| `LatestFrameCounter.java` | 新建 | `onFrameAvailable` 计数、取帧时统计丢弃数（纯 Java，线程安全） |
| `GpuDecodeBridge.kt` | 新建 | 编码线程与 CarLife 会话之间交换解码 Surface，携带失败退回状态 |
| `GpuDecodeTarget.java` | 新建 | 外部纹理 + SurfaceTexture + OES 着色器 + 电池卡片纹理，只在编码线程使用 |
| `GpuEncoderSurface.java` | 修改 | 暴露 `makeCurrent`/`present(pts)`，供 `GpuDecodeTarget` 复用上下文 |
| `vendor/media/H264Decoder.java` | 修改 | 新增 Surface 输出模式（`render=true`），记录 `releaseOutputBuffer` 耗时 |
| `MirrorSession.java` | 修改 | `FrameSource.gpu()` 默认 null；`gpu!=null && source.gpu()!=null` 时走新分支 |
| `InstrumentOutput.kt`（`VideoPreview`） | 修改 | `source()` 提供 `gpu()` 实现；电池卡片变化序号 |
| `ProjectionService.kt` | 修改 | 读写转码方式；`CarLifeSession` 按桥接状态创建解码器；日志 |
| `MainActivity.kt` | 修改 | 诊断页“仪表转码方式”行 |
| `app/build.gradle.kts` | 修改 | versionCode 28 / versionName 1.0.33 |
| `docs/debugging-ledger.md` | 修改 | 记录本次改动 |

路径前缀：`android/app/src/main/java/com/example/carwithin/`，测试在 `android/app/src/test/java/com/example/carwithin/`。

---

## 任务 1：转码方式选择

**测试** `InstrumentTranscodeTest.kt`：

```kotlin
package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class InstrumentTranscodeTest {
    @Test fun onlyQj450UsesGpuInAutoAndGpuModes() {
        assertTrue(usesGpuTranscode(InstrumentModel.QJ_SAISAI450_5, InstrumentTranscodeMode.AUTO))
        assertTrue(usesGpuTranscode(InstrumentModel.QJ_SAISAI450_5, InstrumentTranscodeMode.GPU))
        assertFalse(usesGpuTranscode(InstrumentModel.QJ_SAISAI450_5, InstrumentTranscodeMode.COMPAT))
        assertFalse(usesGpuTranscode(InstrumentModel.QJ_SRT550, InstrumentTranscodeMode.GPU))
        assertFalse(usesGpuTranscode(InstrumentModel.NINEBOT_FIVE, InstrumentTranscodeMode.AUTO))
    }
    @Test fun decodeFallsBackToAuto() {
        assertEquals(InstrumentTranscodeMode.AUTO, InstrumentTranscodeMode.decode(null))
        assertEquals(InstrumentTranscodeMode.AUTO, InstrumentTranscodeMode.decode("bogus"))
        assertEquals(InstrumentTranscodeMode.COMPAT, InstrumentTranscodeMode.decode("COMPAT"))
    }
    @Test fun fallbackReasonNamesStep() {
        assertEquals("显卡转码不可用（SurfaceTexture：boom），本次投屏改用兼容方式",
            gpuFallbackMessage("SurfaceTexture", "boom"))
    }
}
```

运行 `.\gradlew :app:testDebugUnitTest --tests '*InstrumentTranscodeTest'`，确认编译失败。

**实现** `InstrumentTranscode.kt`：

```kotlin
package com.example.carwithin

internal enum class InstrumentTranscodeMode(val title: String) {
    AUTO("自动"), GPU("显卡"), COMPAT("兼容");
    fun next() = entries[(ordinal + 1) % entries.size]
    companion object {
        fun decode(value: String?) = entries.find { it.name == value } ?: AUTO
    }
}

/** 只有赛450 启用显卡转码；兼容方式即 1.0.32 的 CPU 路径。 */
internal fun usesGpuTranscode(model: InstrumentModel, mode: InstrumentTranscodeMode) =
    model == InstrumentModel.QJ_SAISAI450_5 && mode != InstrumentTranscodeMode.COMPAT

internal fun gpuFallbackMessage(step: String, error: String?) =
    "显卡转码不可用（$step：${error.orEmpty()}），本次投屏改用兼容方式"
```

说明：AUTO 与 GPU 行为相同（失败都会退回，保证不中断投屏）；GPU 选项只用于在日志里区分用户是否手动指定。

测试通过后提交：`feat: add instrument transcode mode selection`。

---

## 任务 2：画面几何（与现有 draw() 一致）

现有 `VideoPreview.source().draw()` 的几何：
`usable = 画布 − 显示区域`，`bounds = profile.rect(srcW, srcH, usableW, usableH)`，画面矩形 = `显示区域.left/top + bounds`，裁剪到可用区域。显卡路径用同一公式，并调用同一个 `profile.rect()`。

**测试** `GpuFrameGeometryTest.kt`：

```kotlin
package com.example.carwithin

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class GpuFrameGeometryTest {
    private val qj = StreamProfile.easyConnQianjiang(800, 400, 30, 3500000)
    private fun area(srcW: Int, srcH: Int, w: Int, h: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        GpuFrameGeometry.pictureArea(qj, srcW, srcH, w, h, l, t, r, b)

    @Test fun newMeter1920x848() = assertArrayEquals(floatArrayOf(1.509f, 0f, 798.491f, 352f), area(1920, 848, 800, 352), 0.01f)
    @Test fun meter2023Bottom120() = assertArrayEquals(floatArrayOf(0f, 3.333f, 800f, 356.667f), area(1920, 848, 800, 480, b = 120), 0.01f)
    @Test fun vivo1920x1080() = assertArrayEquals(floatArrayOf(87.111f, 0f, 712.889f, 352f), area(1920, 1080, 800, 352), 0.01f)
    @Test fun realme1600x704() = assertArrayEquals(floatArrayOf(0f, 0f, 800f, 352f), area(1600, 704, 800, 352), 0.01f)

    @Test fun ndcFlipsYAndScissorUsesBottomOrigin() {
        // 画面矩形 (0,3.333)-(800,356.667)，画布 800×480
        assertArrayEquals(floatArrayOf(-1f, 1f - 356.667f / 240f, 1f, 1f - 3.333f / 240f),
            GpuFrameGeometry.ndc(floatArrayOf(0f, 3.333f, 800f, 356.667f), 800, 480), 0.001f)
        // 裁剪框 = 可用区域：x=0, y=下120, w=800, h=360
        assertArrayEquals(intArrayOf(0, 120, 800, 360), GpuFrameGeometry.scissor(800, 480, 0, 0, 0, 120))
    }
}
```

**实现** `GpuFrameGeometry.java`（与 `StreamProfile` 同包，可调用包内 `rect(int,int,int,int)`）：

```java
package com.example.carwithin;

/** Pure geometry for the GPU instrument path; mirrors VideoPreview.source().draw(). */
final class GpuFrameGeometry {
    private GpuFrameGeometry() {}

    /** Picture rect in canvas pixels (top-left origin): left, top, right, bottom. */
    static float[] pictureArea(StreamProfile profile, int srcW, int srcH, int canvasW, int canvasH,
                               int left, int top, int right, int bottom) {
        int usableW = canvasW - left - right, usableH = canvasH - top - bottom;
        float[] b = profile.rect(srcW, srcH, usableW, usableH);
        return new float[]{left + b[0], top + b[1], left + b[2], top + b[3]};
    }

    /** NDC x0, y0(bottom), x1, y1(top). */
    static float[] ndc(float[] area, int canvasW, int canvasH) {
        return new float[]{area[0] / canvasW * 2f - 1f, 1f - area[3] / canvasH * 2f,
            area[2] / canvasW * 2f - 1f, 1f - area[1] / canvasH * 2f};
    }

    /** glScissor x, y, w, h (bottom-left origin) for the usable area. */
    static int[] scissor(int canvasW, int canvasH, int left, int top, int right, int bottom) {
        return new int[]{left, bottom, canvasW - left - right, canvasH - top - bottom};
    }
}
```

提交：`feat: add GPU instrument frame geometry`。

---

## 任务 3：最新帧优先计数

**测试** `LatestFrameCounterTest.kt`：

```kotlin
package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class LatestFrameCounterTest {
    @Test fun takesAllPendingAndCountsDropped() {
        val c = LatestFrameCounter()
        repeat(3) { c.onFrameAvailable() }
        assertEquals(3, c.take())      // 编码线程调用 updateTexImage 3 次，只保留最后一帧
        assertEquals(2, c.drainDropped())
        assertEquals(0, c.take())      // 无新帧：重复上一帧，不计为新画面
        assertEquals(0, c.drainDropped())
    }
    @Test fun singleFrameDropsNothing() {
        val c = LatestFrameCounter()
        c.onFrameAvailable()
        assertEquals(1, c.take())
        assertEquals(0, c.drainDropped())
        assertEquals(1, c.drainLatched())
    }
}
```

**实现** `LatestFrameCounter.java`：

```java
package com.example.carwithin;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** onFrameAvailable runs on the decoder side; take() on the encoder thread. */
final class LatestFrameCounter {
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong(), latched = new AtomicLong();
    void onFrameAvailable() { pending.incrementAndGet(); }
    /** Number of updateTexImage calls to make now; only the last one is kept. */
    int take() {
        int n = pending.getAndSet(0);
        if (n > 0) { latched.incrementAndGet(); dropped.addAndGet(n - 1); }
        return n;
    }
    long drainDropped() { return dropped.getAndSet(0); }
    long drainLatched() { return latched.getAndSet(0); }
}
```

提交：`feat: add latest-frame counter for SurfaceTexture`。

---

## 任务 4：解码 Surface 桥接

**测试** `GpuDecodeBridgeTest.kt`（Surface 用泛型参数，避免 Android 依赖）：

```kotlin
package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class GpuDecodeBridgeTest {
    @Test fun attachNotifiesAndDetachClears() {
        val events = mutableListOf<String?>()
        val bridge = GpuDecodeBridge<String> { events += it }
        bridge.attach("s1")
        assertEquals("s1", bridge.surface)
        bridge.detach("s1")
        assertNull(bridge.surface)
        assertEquals(listOf("s1", null), events)
    }
    @Test fun staleDetachIsIgnored() {
        val bridge = GpuDecodeBridge<String> {}
        bridge.attach("s1"); bridge.attach("s2"); bridge.detach("s1")
        assertEquals("s2", bridge.surface)
    }
}
```

**实现** `GpuDecodeBridge.kt`：

```kotlin
package com.example.carwithin

/** Encoder thread publishes its decode Surface; the CarLife session rebinds its instrument decoder. */
internal class GpuDecodeBridge<S : Any>(private val onChanged: (S?) -> Unit) {
    @Volatile var surface: S? = null
        private set
    fun attach(value: S) { synchronized(this) { surface = value }; onChanged(value) }
    fun detach(value: S) {
        val changed = synchronized(this) { (surface === value).also { if (it) surface = null } }
        if (changed) onChanged(null)
    }
}
```

提交：`feat: add GPU decode surface bridge`。

---

## 任务 5：解码器 Surface 输出模式

`H264Decoder.java` 修改（兼容模式代码不动，只加分支）：

1. 新字段 `private final android.view.Surface output;` 与 `releaseTime = new LatencyStats()`；新构造：
   ```java
   public H264Decoder(Listener listener, int maxBitmapFps, android.view.Surface output) {
       this.listener = listener; this.bitmapFrameRateGate = new BitmapFrameRateGate(maxBitmapFps); this.output = output;
   }
   ```
   现有两个构造改为调用它并传 `null`。
2. `startDecoder`：`codec.configure(format, output, null, 0);`（`output==null` 时与现在相同）。
3. `drain()` 在 `bufferInfo.size > 0` 分支内：
   ```java
   if (output != null) {
       long releaseStarted = android.os.SystemClock.elapsedRealtimeNanos();
       codec.releaseOutputBuffer(index, true);
       releaseTime.addElapsed(releaseStarted, android.os.SystemClock.elapsedRealtimeNanos());
       frameIndex++; lastOutputAtMs = android.os.SystemClock.elapsedRealtime();
       continue;
   }
   ```
   放在 `decodeLatency.add(...)` 之后、位图闸门之前；变量名以现有循环为准（现有为 `output`，与新字段重名，把局部变量改名为 `index`）。`size==0` 的缓冲仍走原来的 `releaseOutputBuffer(index, false)`。
4. `drainTimings()`：`output != null` 时返回 `"到达→解出 " + decodeLatency.drain() + "，显卡输出 releaseOutputBuffer " + releaseTime.drain() + "，输入等待 " + inputWait.drain() + "，输入饥饿恢复 ..."`（去掉 YUV→位图与闸门两项）；否则原样。
5. 兼容路径修正统计（规格 4.6）：`convertTime.add(...)` 只在 `shouldRender` 为真时执行，闸门跳过数保持单独列出。
6. `resetCodecAfterInputStarvation()` 不变：下次关键帧重新 `startDecoder`，仍以同一 Surface 配置。

单元测试：现有 `H264Decoder` 相关测试（`containsIdrForRecovery`）保持通过。提交：`feat: add surface output mode to instrument decoder`。

---

## 任务 6：显卡绘制目标

`GpuEncoderSurface.java` 增加（不改现有 `submit`）：

```java
int width(){return width;} int height(){return height;}
void present(long ptsUs){
    require(EGLExt.eglPresentationTimeANDROID(display,window,ptsUs*1000),"eglPresentationTimeANDROID");
    require(EGL14.eglSwapBuffers(display,window),"eglSwapBuffers");
}
static void check(String operation){checkGl(operation);}
static int compile(String vertex,String fragment){ /* 复用 shader()+link，失败抛 IllegalStateException */ }
```

新建 `GpuDecodeTarget.java`（只在编码线程构造、调用、关闭）：

```java
package com.example.carwithin;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.view.Surface;
import java.nio.*;

final class GpuDecodeTarget implements AutoCloseable {
    private static final String VERTEX = "uniform mat4 uTex;attribute vec2 aPosition;attribute vec2 aUv;varying vec2 vUv;"
        + "void main(){gl_Position=vec4(aPosition,0.0,1.0);vUv=(uTex*vec4(aUv,0.0,1.0)).xy;}";
    private static final String OES = "#extension GL_OES_EGL_image_external : require\n"
        + "precision mediump float;uniform samplerExternalOES uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}";
    private static final String RGBA = "precision mediump float;uniform sampler2D uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}";

    private final GpuEncoderSurface encoder;
    final LatestFrameCounter frames = new LatestFrameCounter();
    private final int oesProgram, cardProgram, oesTexture, cardTexture;
    private final SurfaceTexture texture;
    final Surface surface;
    private final float[] matrix = new float[16], identity = new float[16];
    private final FloatBuffer quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private boolean hasPicture, cardVisible;
    private long timestampNs, latchedAtNs;
    final LatencyStats latchDrawSwap = new LatencyStats();

    GpuDecodeTarget(GpuEncoderSurface encoder, int decodeWidth, int decodeHeight) {
        this.encoder = encoder;
        oesProgram = GpuEncoderSurface.compile(VERTEX, OES);
        cardProgram = GpuEncoderSurface.compile(VERTEX, RGBA);
        int[] names = new int[2]; GLES20.glGenTextures(2, names, 0);
        oesTexture = names[0]; cardTexture = names[1];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture);
        linearClamp(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);   // GL_LINEAR，不用 mipmap，与 Skia 双线性一致
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cardTexture);
        linearClamp(GLES20.GL_TEXTURE_2D);
        texture = new SurfaceTexture(oesTexture);
        texture.setDefaultBufferSize(decodeWidth, decodeHeight);
        texture.setOnFrameAvailableListener(t -> frames.onFrameAvailable());
        surface = new Surface(texture);
        Matrix.setIdentityM(identity, 0);
        GpuEncoderSurface.check("decode target setup");
    }

    /** 取出全部已到达帧，只保留最新一帧。返回 true 表示有新画面。 */
    boolean latch() {
        int n = frames.take();
        for (int i = 0; i < n; i++) texture.updateTexImage();
        if (n == 0) return false;
        texture.getTransformMatrix(matrix);
        timestampNs = texture.getTimestamp();   // 解码器 pts（CarLife 到达，elapsedRealtime）×1000
        latchedAtNs = android.os.SystemClock.elapsedRealtimeNanos();
        hasPicture = true;
        return true;
    }
    boolean hasPicture() { return hasPicture; }
    long timestampNs() { return timestampNs; }
    long latchedAtNs() { return latchedAtNs; }

    /** 电池卡片变化时上传；null 表示隐藏。 */
    void setCard(Bitmap card) {
        cardVisible = card != null;
        if (card == null) return;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cardTexture);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, card, 0);
    }

    void draw(float[] ndc, int[] scissor, long ptsUs) {
        int w = encoder.width(), h = encoder.height();
        GLES20.glViewport(0, 0, w, h);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glClearColor(0, 0, 0, 1); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glScissor(scissor[0], scissor[1], scissor[2], scissor[3]);
        quad(ndc[0], ndc[1], ndc[2], ndc[3]);
        drawQuad(oesProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture, matrix);
        if (cardVisible) {
            // 卡片 Bitmap 与编码画布同尺寸、透明背景，已按可用区域绘制；Bitmap 首行在上，翻转 uv。
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            quadFlipped();
            drawQuad(cardProgram, GLES20.GL_TEXTURE_2D, cardTexture, identity);
            GLES20.glDisable(GLES20.GL_BLEND);
        }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GpuEncoderSurface.check("gpu draw");
        encoder.present(ptsUs);
    }

    // quad(...)：写入 4 个顶点 (x0,y0,0,0)(x1,y0,1,0)(x0,y1,0,1)(x1,y1,1,1)
    // quadFlipped()：全屏 (-1,-1,0,1)(1,-1,1,1)(-1,1,0,0)(1,1,1,0)
    // drawQuad(program,target,tex,m)：useProgram、绑定纹理到 unit 0、设 uTex/uTexture、设顶点属性、glDrawArrays(TRIANGLE_STRIP,0,4)
    // linearClamp(target)：MIN/MAG=GL_LINEAR，WRAP=CLAMP_TO_EDGE

    public void close() {
        surface.release(); texture.release();
        GLES20.glDeleteTextures(2, new int[]{oesTexture, cardTexture}, 0);
        GLES20.glDeleteProgram(oesProgram); GLES20.glDeleteProgram(cardProgram);
    }
}
```

要点：
- `SurfaceTexture` 不传 Looper 时回调在任意线程，回调只做 `AtomicInteger` 加一，不碰 GL。
- `updateTexImage` 必须在编码线程（EGL 上下文所在线程）调用。
- 解码尺寸取 CarLife 协商尺寸（`state.width/height`）；尺寸变化由 `getTransformMatrix` 处理裁剪与对齐。

本任务无单元测试（依赖 GL）。`:app:assembleDebug` 通过后提交：`feat: add GPU decode target`。

---

## 任务 7：FrameSource 显卡接口与 VideoPreview 实现

`MirrorSession.FrameSource` 增加（默认 null，其他来源不受影响）：

```java
interface Gpu {
    /** 编码线程上调用：GpuDecodeTarget 已建好，交给 CarLife 会话绑定。 */
    void attach(GpuDecodeTarget target);
    void detach(GpuDecodeTarget target);
    /** 有新卡片（或卡片隐藏）时返回非 null 的结果；未变化返回 null。 */
    CardUpdate cardUpdate(int canvasWidth, int canvasHeight);
    /** 画面矩形计算所需：来源尺寸与显示区域（已 bounded）。 */
    int[] layoutInputs(int canvasWidth, int canvasHeight);   // srcW, srcH, left, top, right, bottom
    StreamProfile profile();
}
record CardUpdate(android.graphics.Bitmap bitmap) {}   // bitmap==null 表示隐藏
default Gpu gpu() { return null; }
```

`VideoPreview` 修改：
- 新增 `@Volatile var gpuBridge: GpuDecodeBridge<android.view.Surface>? = null`、`@Volatile var gpuSourceSize: Pair<Int,Int>`（由 `ProjectionService` 在 CarLife 协商后设置）、`private var cardSerial = 0L`（`setBatteryCard` 中 `cardSerial++`，原有 `serial++` 保留）。
- `source(profile, displayArea, gpuEnabled: Boolean = false)`：`gpuEnabled` 为 true 时 `gpu()` 返回实现，否则 null（兼容路径完全不变）。
- `cardUpdate`：比较 `cardSerial` 与上次值，不变返回 null；变化时把 `drawBatteryCard()` 画到一张画布尺寸、透明的复用 Bitmap（先 `eraseColor(TRANSPARENT)`），可用区域与 `draw()` 相同；卡片隐藏返回 `CardUpdate(null)`。
- 电池卡片变化判断抽成纯函数便于测试：`internal fun cardChanged(last: Long, current: Long) = last != current`（测试：相同不重画、不同重画，并在 `InstrumentTranscodeTest` 中补一项）。

`InstrumentOutput` 构造增加参数 `gpuTranscode: Boolean`，传给 `preview?.source(profile, displayArea, gpuTranscode)`。

提交：`feat: expose GPU frame source from VideoPreview`。

---

## 任务 8：MirrorSession 显卡分支

在 `run()` 中，编码器与 `gpu` 创建成功后：

```java
MirrorSession.FrameSource.Gpu gpuSource = gpu != null ? source.gpu() : null;
GpuDecodeTarget target = null;
if (gpuSource != null) {
    try {
        int[] in = gpuSource.layoutInputs(width, height);
        target = new GpuDecodeTarget(gpu, in[0], in[1]);
        gpuSource.attach(target);
        listener.log("转码方式=显卡（解码器 → SurfaceTexture → OpenGL → 编码器）");
    } catch (RuntimeException e) {
        if (target != null) { target.close(); target = null; }
        listener.log("显卡转码不可用（SurfaceTexture：" + e.getMessage() + "），本次投屏改用兼容方式");
    }
}
if (gpuSource != null && target == null) gpuSource = null;
if (target == null) listener.log("转码方式=兼容（CPU 位图）");
```

主循环中，在 `FramePacing.shouldSubmit(...)` 之前：

```java
boolean gpuFresh = false;
if (target != null) {
    long t0 = SystemClock.elapsedRealtimeNanos();
    gpuFresh = target.latch();
    ...
}
```

`shouldSubmit` 的 `fresh` 参数在显卡分支用 `gpuFresh || pendingFresh`（`pendingFresh`：已取出但还没提交的新画面，提交后清零）。提交时显卡分支替换 `source.draw()+gpu.submit()`：

```java
if (target != null) {
    if (!target.hasPicture()) { /* 未有首帧：不提交 */ }
    else {
        CardUpdate card = gpuSource.cardUpdate(width, height);
        if (card != null) target.setCard(card.bitmap());
        int[] in = gpuSource.layoutInputs(width, height);
        float[] area = GpuFrameGeometry.pictureArea(gpuSource.profile(), in[0], in[1], width, height, in[2], in[3], in[4], in[5]);
        target.draw(GpuFrameGeometry.ndc(area, width, height), GpuFrameGeometry.scissor(width, height, in[2], in[3], in[4], in[5]), pts);
        // Pending：captured = target.timestampNs()，ready = target.latchedAtNs()，fresh = pendingFresh
    }
}
```

其余（`inFlight`、输出出队、发帧、统计）完全复用现有代码。`freshFrames()` 统计改用显卡分支自己的计数（每次 `latch()` 为 true 加一）。

运行中退回：显卡分支 `try/catch (RuntimeException)` 包住 `latch/draw`；出错时写 `gpuFallbackMessage("运行中", e.getMessage())`，`gpuSource.detach(target); target.close(); target=null; gpuSource=null;`，之后循环自动走原来的 `source.draw()` 路径（CarLife 会话收到 detach 后改回位图解码器并请求关键帧）。

10 秒统计行（现有 `nextStats` 块）在 `target != null` 时追加：
`显卡取帧 N 次，丢弃旧帧 D 帧，取帧+绘制+交换 平均/最大 X/Y ms`（`target.frames.drainLatched()/drainDropped()`、`target.latchDrawSwap.drain()`）。

`finally` 中在 `gpu.close()` 之前：`if (target != null) { gpuSource.detach(target); target.close(); }`。

`:app:assembleDebug` 通过后提交：`feat: GPU transcode branch in MirrorSession`。

---

## 任务 9：ProjectionService 接线

1. 状态与设置：`ProjectionState` 增加 `transcodeMode: InstrumentTranscodeMode = AUTO`；启动时 `InstrumentTranscodeMode.decode(settings.getString("instrument_transcode_mode", null))`；新增
   ```kotlin
   internal fun cycleTranscodeMode() {
       val next = state.value.transcodeMode.next()
       settings.edit().putString("instrument_transcode_mode", next.name).apply()
       mutableState.update { it.copy(transcodeMode = next) }
       record("仪表转码方式：${next.title}（下次开始投屏生效）")
   }
   ```
2. 桥接：`private val gpuBridge = GpuDecodeBridge<Surface> { main.post { source?.rebindInstrument() } }`；`preview.gpuBridge = gpuBridge`。
3. `startOutput()`：`val gpuTranscode = !testPattern && usesGpuTranscode(model, settings.transcodeMode)`，传给 `InstrumentOutput(..., gpuTranscode = gpuTranscode)`。
4. `CarLifeSession`：
   - `onVideoInit` 中设置 `preview.gpuSourceSize = width to height`。
   - 解码器工厂统一为 `private fun newInstrumentDecoder() = gpuBridge.surface?.let { H264Decoder(this, instrumentDecodeFps, it) } ?: H264Decoder(this, instrumentDecodeFps)`，替换 `enableInstrument` 与 `onDecoderError` 恢复中的两处 `H264Decoder(this, instrumentDecodeFps)`。
   - 新增：
     ```kotlin
     @Synchronized fun rebindInstrument() {
         if (instrumentDecoder == null || closed) return
         instrumentDecoder?.release()
         instrumentDecoder = newInstrumentDecoder()
         instrumentDecoder?.let { instrumentDecoderRecoveries = it.inputStarvationRecoveries }
         instrumentWaitingForKey = true
         receiver.execute { requestFrame() }
     }
     ```
     （显卡模式不调用 `preview.clear()`；`onBitmap` 在 Surface 模式不会被调用。）
   - `drainTimings()` 中“位图转换限制 N FPS”仅在非 Surface 模式输出，Surface 模式写“转码=显卡”。
5. 时序覆盖（已核对的生命周期）：
   - 先 CarLife、后投屏：`startOutput` → `enableInstrument(true)` 建位图解码器 → 编码线程 `attach` → `rebindInstrument` 改为 Surface 解码器。
   - 先投屏、后 CarLife：`connectCarLifeSource` → `enableInstrument(true)` 时 `gpuBridge.surface` 已存在，直接建 Surface 解码器。
   - 停止投屏：编码线程 `finally` 中 `detach` → `rebindInstrument`；随后 `stopOutput` 调 `enableInstrument(browserUsesJpeg)` 正常释放或改回位图。
   - 三星重连 / CarLife 会话替换：新会话 `enableInstrument` 读取当前 `gpuBridge.surface`。
   - 输入饥饿恢复：`H264Decoder` 内部重启仍使用构造时的 Surface；“输入缓冲区超时/恢复失败”路径用 `newInstrumentDecoder()`。

提交：`feat: wire GPU transcode into projection service`。

---

## 任务 10：诊断页

`MainActivity.kt` 诊断页 `Group("CarLife")` 中“仅连接 CarLife”之后加：

```kotlin
Rule()
Setting(Icons.Outlined.Settings, Indigo, "仪表转码方式", trailing = {
    Text(state.transcodeMode.title, color = MaterialTheme.colorScheme.primary)
}, enabled = service != null) { service?.cycleTranscodeMode() }
Text("仅钱江 赛450 5 寸生效。自动=先用显卡，失败自动改用兼容；兼容=1.0.32 的 CPU 方式。下次开始投屏生效。",
    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
```

（`Setting` 的参数顺序以现有调用为准。）提交：`feat: diagnostics transcode mode switch`。

---

## 任务 11：版本、验证、记录

1. `app/build.gradle.kts`：`versionCode = 28`、`versionName = "1.0.33"`。
2. `.\gradlew :app:testDebugUnitTest` 全部通过；`.\gradlew :app:assembleDebug` 成功。
3. `docs/debugging-ledger.md` 追加条目：改动、测试数、仍未验证项（显卡路径实车帧率、清晰度、色差、`releaseOutputBuffer` 是否阻塞）。
4. 提交：`chore: release 1.0.33 with QJ450 GPU transcode`。

## 实车验收（规格 4.9，1920×848、CarLife 20 FPS）

1. 日志“转码方式=显卡”，无“改用兼容方式”。
2. 性能面板“新画面”约 15–20 FPS（1.0.32 约 7）。
3. 无 1 秒以上中断；`显卡输出 releaseOutputBuffer` 最大远低于 100 ms。
4. 同地点拍照对比 1.0.32，文字清晰度不低、颜色无明显偏差。
5. 2023 款下 120 px 位置一致，电池卡片正常。
6. 不满足时诊断页切“兼容”即恢复 1.0.32 行为。

---

## 实施时的审查修正（2026-12-14 实施）

实施前复核计划，发现并修正以下问题（代码以实际实现为准）：

1. **Surface 释放时序。** 原计划 detach 后由主线程异步重建解码器，编码线程可能先释放 Surface，解码器写入已释放的 Surface 会报错并被当作“仪表转码失败”停掉投屏。改为：`GpuDecodeBridge` 在编码线程上**同步**调用 `CarLifeSession.rebindInstrument()`（持会话锁，与 `onVideoFrame` 互斥），返回时旧解码器已释放，编码线程随后才释放 Surface。`source` 改为 `@Volatile`。
2. **帧到达回调线程。** 编码线程没有 Looper，`SurfaceTexture` 回调会落到主线程，主线程卡顿时会延误取帧。改为独立 `HandlerThread`，回调只做计数。
3. **清晰度：着色器精度。** 片元着色器用 `mediump` 时，1920 宽来源的纹理坐标精度约 1 像素，会让画面发软。改为支持时用 `highp`。
4. **来源尺寸。** 画面位置按解码器输出格式（已去对齐补边）计算，协商尺寸只作初值；接口改为传 `Surface`，避免 Kotlin 引用包内 Java 类型。
5. **运行中退回后的 GL 状态。** 退回前关闭裁剪/混合、禁用顶点数组、清除残留 GL 错误，避免原位图路径被裁剪或误报错误。
6. **解码器恢复路径加锁。** “输入缓冲区超时/恢复失败”的重建原在主线程无锁修改解码器，改为与 `rebindInstrument` 共用同一个同步方法。
7. **统计。** 显卡路径的“来源帧”改用取帧计数；运行中退回后为兼容路径计数加偏移，避免统计停住。