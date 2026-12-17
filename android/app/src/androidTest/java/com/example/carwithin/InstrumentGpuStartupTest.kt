package com.example.carwithin

import android.content.*
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.IBinder
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.example.carwithin.vendor.carlife.CarLifeLink
import com.example.carwithin.vendor.media.H264Decoder
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class InstrumentGpuStartupTest {
    @Test fun finishingSourceKeepsSurfaceReleaseBehindDecoderCleanup() = withSession(true) { service, source, output ->
        val texture = android.graphics.SurfaceTexture(false)
        val surface = android.view.Surface(texture)
        val finishDone = CountDownLatch(1)
        val detachEntered = CountDownLatch(1)
        val detachDone = CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val detach = Thread {
            detachEntered.countDown()
            try { output.gpuBridge.detach(surface) } catch (error: Throwable) { failure.set(error) }
            finally { detachDone.countDown() }
        }
        try {
            output.gpuBridge.attach(surface)
            val oldDecoder = field(source, "instrumentDecoder") as H264Decoder
            assertSame(surface, oldDecoder.outputSurface)
            val releasedBeforeCleanup = synchronized(source) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    try {
                        service.javaClass.getDeclaredMethod("finishSource", source.javaClass, String::class.java)
                            .apply { isAccessible = true }.invoke(service, source, "controlled source shutdown")
                    } catch (error: Throwable) { failure.set(error) }
                    finally { finishDone.countDown() }
                }
                val until = SystemClock.elapsedRealtime() + 3000
                while (field(service, "output") != null && SystemClock.elapsedRealtime() < until) Thread.sleep(5)
                assertNull("source finish did not enter output teardown", field(service, "output"))
                detach.start()
                assertTrue(detachEntered.await(1, TimeUnit.SECONDS))
                detachDone.await(250, TimeUnit.MILLISECONDS)
            }
            assertTrue(finishDone.await(3, TimeUnit.SECONDS))
            assertTrue(detachDone.await(3, TimeUnit.SECONDS))
            assertNull(failure.get())
            assertFalse("Surface detach returned while the old decoder was still protected by the session monitor", releasedBeforeCleanup)
            assertNull(field(source, "instrumentDecoder"))
        } finally {
            finishDone.await(3, TimeUnit.SECONDS)
            if (detach.isAlive) detach.join(3000)
            surface.release()
            texture.release()
        }
    }

    @Test fun stoppedGpuDetachReleasesOldDecoderBeforeSurfaceIsFreed() = withSession(true) { service, source, output ->
        val texture = android.graphics.SurfaceTexture(false)
        val surface = android.view.Surface(texture)
        try {
            output.gpuBridge.attach(surface)
            val old = field(source, "instrumentDecoder") as H264Decoder
            assertSame(surface, old.outputSurface)
            set(service, "output", null)
            output.stop()
            output.gpuBridge.detach(surface)
            val current = field(source, "instrumentDecoder") as H264Decoder
            assertNotSame("stopped output detached while decoder retained old Surface", old, current)
            assertNull(current.outputSurface)
        } finally { surface.release(); texture.release() }
    }

    @Test fun bitmapConsumerKeepsFeedActiveDuringGpuDecision() = withSession(true) { service, source, _ ->
        set(service, "browserUsesJpeg", true)
        feed(source, encodedKeyFrame())
        assertTrue((field(source, "instrumentDecoder") as H264Decoder).queuedFrames > 0)
        set(service, "browserUsesJpeg", false)
    }

    @Test fun restartedSourceInheritsCurrentOutputSurface() = withSession(true) { service, old, output ->
        val texture = android.graphics.SurfaceTexture(false)
        val surface = android.view.Surface(texture)
        var next: Any? = null
        try {
            output.gpuBridge.attach(surface)
            outputListener(output).decodePath(true)
            lateinit var current: Any
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                old.javaClass.getDeclaredMethod("close").invoke(old)
                current = old.javaClass.declaredConstructors.single { it.parameterCount == 8 }.apply { isAccessible = true }
                    .newInstance(service, 20, 64, 64, false, null, false, 20)
                next = current
                set(service, "source", current)
                current.javaClass.getDeclaredMethod("enableInstrument", Boolean::class.javaPrimitiveType).invoke(current, true)
            }
            val decoder = field(current, "instrumentDecoder") as H264Decoder
            assertSame(surface, decoder.outputSurface)
            feed(current, encodedKeyFrame())
            assertTrue(decoder.queuedFrames > 0)
            output.gpuBridge.detach(surface)
            assertNull((field(current, "instrumentDecoder") as H264Decoder).outputSurface)
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                next?.let { it.javaClass.getDeclaredMethod("close").invoke(it) }
                set(service, "source", old)
            }
            output.gpuBridge.detach(surface)
            surface.release(); texture.release()
        }
    }

    @Test fun explicitGpuFailureDecisionResumesBitmapFeed() = withSession(true) { _, source, output ->
        val frame = encodedKeyFrame()
        feed(source, frame)
        assertFalse((field(source, "instrumentDecoder") as H264Decoder).isStarted)
        outputListener(output).decodePath(false)
        feed(source, frame)
        val decoder = field(source, "instrumentDecoder") as H264Decoder
        assertFalse(output.gpuDecisionPending)
        assertNull(decoder.outputSurface)
        assertTrue("failed GPU startup left bitmap feed suspended", decoder.queuedFrames > 0)
    }

    @Test fun gpuRebindProducesFramesAndDetachReturnsToBitmap() = withSession(true) { _, source, output ->
        val frame = encodedKeyFrame()
        feed(source, frame)
        val texture = android.graphics.SurfaceTexture(false).apply { setDefaultBufferSize(64, 64) }
        val surface = android.view.Surface(texture)
        try {
            output.gpuBridge.attach(surface)
            outputListener(output).decodePath(true)
            val gpuDecoder = field(source, "instrumentDecoder") as H264Decoder
            assertSame(surface, gpuDecoder.outputSurface)
            val until = SystemClock.elapsedRealtime() + 3000
            while (gpuDecoder.decodedFrames == 0L && SystemClock.elapsedRealtime() < until) { feed(source, frame); Thread.sleep(50) }
            assertTrue("GPU decoder never queued", gpuDecoder.queuedFrames > 0)
            assertTrue("GPU decoder never produced output", gpuDecoder.decodedFrames > 0)
            output.gpuBridge.detach(surface)
            outputListener(output).decodePath(false)
            feed(source, frame)
            val bitmap = field(source, "instrumentDecoder") as H264Decoder
            assertNotSame(gpuDecoder, bitmap)
            assertNull(bitmap.outputSurface)
            assertTrue("runtime GPU fallback left bitmap feed suspended", bitmap.queuedFrames > 0)
        } finally { output.gpuBridge.detach(surface); surface.release(); texture.release() }
    }

    @Test fun stoppedOutputCannotChangeReplacementDecoder() = withSession(true) { service, source, old ->
        val ip = InetAddress.getByName("127.0.0.1") as Inet4Address
        val replacement = InstrumentOutput(service, P2pController.Route(null, "lo", ip, ip, null),
            InstrumentModel.QJ_SAISAI450_5.profile!!, field(service, "preview") as VideoPreview, OutputDisplayArea(),
            onStatus = {}, onLog = {}, onFinished = {}, onTransportLost = {}, gpuTranscode = true)
        old.stop()
        set(service, "output", replacement)
        val currentDecoder = field(source, "instrumentDecoder")
        val texture = android.graphics.SurfaceTexture(false)
        val surface = android.view.Surface(texture)
        try {
            old.gpuBridge.attach(surface)
            outputListener(old).decodePath(false)
            old.gpuBridge.detach(surface)
            assertSame(currentDecoder, field(source, "instrumentDecoder"))
            assertNull(replacement.gpuBridge.surface)
            assertTrue(replacement.gpuDecisionPending)
            feed(source, encodedKeyFrame())
            assertFalse((currentDecoder as H264Decoder).isStarted)
        } finally { replacement.stop(); surface.release(); texture.release() }
    }

    private fun outputListener(output: InstrumentOutput): MirrorSession.Listener =
        field(checkNotNull(field(output, "session")), "listener") as MirrorSession.Listener

    @Test fun pendingGpuDoesNotCreateTemporaryBitmapCodec() = withSession(true) { service, source, _ ->
        val frame = encodedKeyFrame()
        feed(source, frame)
        val decoder = field(source, "instrumentDecoder") as H264Decoder
        assertTrue("raw CarLife frame and parameter sets were lost", field(source, "hasPicture") as Boolean)
        assertNotNull(field(source, "sps"))
        assertNotNull(field(source, "pps"))
        assertFalse("GPU decision pending but temporary bitmap codec was started", decoder.isStarted)
        assertEquals(0L, decoder.queuedFrames)
        assertSame(source, field(service, "source"))
    }

    @Test fun explicitCompatibilityStillStartsBitmapDecoder() = withSession(false) { _, source, _ ->
        feed(source, encodedKeyFrame())
        val decoder = field(source, "instrumentDecoder") as H264Decoder
        assertTrue("compatibility path did not create its codec", decoder.isStarted)
        assertTrue(decoder.queuedFrames > 0)
    }

    private fun withSession(gpu: Boolean, block: (ProjectionService, Any, InstrumentOutput) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val connected = CountDownLatch(1)
        var service: ProjectionService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = (binder as ProjectionService.LocalBinder).service
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE))
        var source: Any? = null
        var originalState: ProjectionState? = null
        try {
            assertTrue(connected.await(5, TimeUnit.SECONDS))
            val active = checkNotNull(service)
            instrumentation.runOnMainSync {
                @Suppress("UNCHECKED_CAST")
                val state = field(active, "mutableState") as kotlinx.coroutines.flow.MutableStateFlow<ProjectionState>
                originalState = state.value
                state.value = state.value.copy(model = InstrumentModel.QJ_SAISAI450_5)
            }
            val type = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession")
            val session = type.declaredConstructors.single { it.parameterCount == 8 }.apply { isAccessible = true }
                .newInstance(active, 20, 64, 64, false, null, false, 20)
            source = session
            val ip = InetAddress.getByName("127.0.0.1") as Inet4Address
            lateinit var output: InstrumentOutput
            output = InstrumentOutput(active, P2pController.Route(null, "lo", ip, ip, null),
                InstrumentModel.QJ_SAISAI450_5.profile!!, field(active, "preview") as VideoPreview, OutputDisplayArea(),
                onStatus = {}, onLog = {}, onFinished = {}, onTransportLost = {}, gpuTranscode = gpu,
                onDecodePathChanged = {
                    field(active, "source")?.let { current ->
                        current.javaClass.getDeclaredMethod("refreshInstrumentPath", InstrumentOutput::class.java).invoke(current, output)
                    }
                })
            instrumentation.runOnMainSync {
                set(active, "source", session)
                set(active, "output", output)
                session.javaClass.getDeclaredMethod("enableInstrument", Boolean::class.javaPrimitiveType).invoke(session, true)
            }
            block(active, session, output)
        } finally {
            instrumentation.runOnMainSync {
                source?.let { it.javaClass.getDeclaredMethod("close").invoke(it) }
                service?.let { active ->
                    set(active, "source", null)
                    (field(active, "output") as? InstrumentOutput)?.stop()
                    set(active, "output", null)
                    originalState?.let { previous ->
                        @Suppress("UNCHECKED_CAST")
                        val state = field(active, "mutableState") as kotlinx.coroutines.flow.MutableStateFlow<ProjectionState>
                        state.value = previous
                    }
                }
                context.unbindService(connection)
            }
            instrumentation.waitForIdleSync()
        }
    }

    private fun feed(source: Any, frame: ByteArray) = (source as CarLifeLink.Callback).onVideoFrame(frame, 0)
    private fun field(value: Any, name: String): Any? = value.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(value)
    private fun set(value: Any, name: String, content: Any?) = value.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(value, content)

    private fun encodedKeyFrame(): ByteArray {
        val encoder = MediaCodec.createEncoderByType("video/avc")
        try {
            val format = MediaFormat.createVideoFormat("video/avc", 64, 64).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 100000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 20)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            var config = byteArrayOf()
            val info = MediaCodec.BufferInfo()
            val until = SystemClock.elapsedRealtime() + 5000
            while (SystemClock.elapsedRealtime() < until) {
                val input = encoder.dequeueInputBuffer(50000)
                if (input >= 0) {
                    encoder.getInputBuffer(input)!!.apply { clear(); put(ByteArray(64 * 64 * 3 / 2) { 100 }) }
                    encoder.queueInputBuffer(input, 0, 64 * 64 * 3 / 2, SystemClock.elapsedRealtimeNanos() / 1000, 0)
                }
                var slot = encoder.dequeueOutputBuffer(info, 50000)
                while (slot >= 0) {
                    val buffer = encoder.getOutputBuffer(slot)!!.apply { position(info.offset); limit(info.offset + info.size) }
                    val bytes = Avc.annexB(Avc.bytes(buffer))
                    encoder.releaseOutputBuffer(slot, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) config = bytes
                    else if (Avc.hasNal(bytes, 5)) return config + bytes
                    slot = encoder.dequeueOutputBuffer(info, 0)
                }
            }
            error("encoder did not return IDR")
        } finally { runCatching { encoder.stop() }; encoder.release() }
    }
}
