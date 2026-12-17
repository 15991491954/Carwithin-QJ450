package com.example.carwithin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import com.example.carwithin.vendor.media.H264Decoder
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class InstrumentDecoderCallbackTest {
    @Test fun surfaceRebindInterruptsOldDecoderStarvation() {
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
        var session: Any? = null
        val texture = android.graphics.SurfaceTexture(0)
        val surface = android.view.Surface(texture)
        try {
            assertTrue(connected.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                val active = checkNotNull(service)
                val type = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession")
                val current = type.declaredConstructors.single { it.parameterCount == 8 }.apply { isAccessible = true }
                    .newInstance(active, 20, 1920, 848, false, null, false, 20)
                session = current
                set(active, "source", current)
                type.getDeclaredMethod("enableInstrument", Boolean::class.javaPrimitiveType).invoke(current, true)
                val old = field(current, "instrumentDecoder")
                (current as H264Decoder.Listener).onInputStarved(1)
                val ip = InetAddress.getByName("127.0.0.1") as Inet4Address
                lateinit var output: InstrumentOutput
                output = InstrumentOutput(active, P2pController.Route(null, "lo", ip, ip, null),
                    InstrumentModel.QJ_SAISAI450_5.profile!!, null, OutputDisplayArea(),
                    onStatus = {}, onLog = {}, onFinished = {}, onTransportLost = {},
                    onDecodePathChanged = { current.javaClass.getDeclaredMethod("refreshInstrumentPath", InstrumentOutput::class.java).invoke(current, output) })
                set(active, "output", output)
                output.gpuBridge.attach(surface)
                assertNotSame(old, field(current, "instrumentDecoder"))
                val recovery = field(current, "keyFrameRecovery") as KeyFrameRecovery
                assertNull("new decoder IDR was attributed to old starvation", recovery.onKeyFrame(android.os.SystemClock.elapsedRealtime()))
            }
            instrumentation.waitForIdleSync()
            assertTrue("missing interrupted wait diagnostic", DiagnosticLog.snapshot().any {
                it.contains("饥饿等待中止") && it.contains("重绑") && it.contains("decoder=")
            })
        } finally {
            instrumentation.runOnMainSync {
                session?.let { it.javaClass.getDeclaredMethod("close").invoke(it) }
                service?.let { set(it, "source", null); (field(it, "output") as? InstrumentOutput)?.stop(); set(it, "output", null) }
                context.unbindService(connection)
            }
            surface.release()
            texture.release()
        }
    }

    @Test fun replacedDecoderFailureCannotStopCurrentOutput() = checkFailure(true)
    @Test fun currentDecoderFailureStillStopsOutput() = checkFailure(false)

    private fun checkFailure(replaceBeforeDispatch: Boolean) {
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
        var session: Any? = null
        try {
            assertTrue("service did not bind", connected.await(5, TimeUnit.SECONDS))
            val active = checkNotNull(service)
            instrumentation.runOnMainSync {
                val type = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession")
                session = type.declaredConstructors.single { it.parameterCount == 8 }.apply { isAccessible = true }
                    .newInstance(active, 20, 1920, 848, false, null, false, 20)
                val source = checkNotNull(session)
                val decoder = H264Decoder(source as H264Decoder.Listener, 20, null, true)
                set(source, "instrumentDecoder", decoder)
                set(active, "source", source)
                val address = InetAddress.getByName("127.0.0.1") as Inet4Address
                val output = InstrumentOutput(active, P2pController.Route(null, "lo", address, address, null),
                    InstrumentModel.QJ_SAISAI450_5.profile!!, null, OutputDisplayArea(),
                    onStatus = {}, onLog = {}, onFinished = {}, onTransportLost = {})
                set(active, "output", output)
                source.onDecoderError("controlled failure")
                if (replaceBeforeDispatch) {
                    decoder.release()
                    set(source, "instrumentDecoder", H264Decoder(source, 20, null, true))
                }
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val output = field(active, "output")
                if (replaceBeforeDispatch) assertNotNull("old decoder stopped the replacement output", output)
                else assertNull("current decoder failure did not stop output", output)
            }
        } finally {
            instrumentation.runOnMainSync {
                service?.let { active ->
                    (field(active, "output") as? InstrumentOutput)?.stop()
                    set(active, "output", null)
                    set(active, "source", null)
                }
                session?.let { source -> source.javaClass.getDeclaredMethod("close").apply { isAccessible = true }.invoke(source) }
                context.unbindService(connection)
            }
            instrumentation.waitForIdleSync()
        }
    }

    private fun field(value: Any, key: String): Any? =
        value.javaClass.getDeclaredField(key).apply { isAccessible = true }.get(value)

    private fun set(value: Any, key: String, content: Any?) {
        value.javaClass.getDeclaredField(key).apply { isAccessible = true }.set(value, content)
    }
}
