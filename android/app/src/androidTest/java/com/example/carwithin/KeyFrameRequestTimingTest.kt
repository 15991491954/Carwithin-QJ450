package com.example.carwithin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.example.carwithin.vendor.carlife.CarLifeLink
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class KeyFrameRequestTimingTest {
    @Test fun slowSendHasItsOwnDurationBeforeNotificationDelay() = withSession { source, link ->
        val flushEntered = CountDownLatch(1)
        val releaseFlush = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val wire = commandSocket(link) {
            flushEntered.countDown()
            check(releaseFlush.await(5, TimeUnit.SECONDS))
        }
        val worker = Executors.newSingleThreadExecutor()
        val reason = "slow-send-${SystemClock.elapsedRealtimeNanos()}"
        try {
            val running = worker.submit {
                try { request(source, reason) } finally { returned.countDown() }
            }
            assertTrue(flushEntered.await(3, TimeUnit.SECONDS))
            // The main thread can process work while the real send waits in flush.
            InstrumentationRegistry.getInstrumentation().runOnMainSync {}
            assertFalse(returned.await(300, TimeUnit.MILLISECONDS))
            releaseFlush.countDown()
            running.get(3, TimeUnit.SECONDS)
            val timings = requestTimings(reason)
            assertTrue("controlled send delay was lost", timings.callMs >= 250)
            assertEquals(timings.returnedAt - timings.startedAt, timings.callMs)
            assertEquals(timings.notifiedAt - timings.returnedAt, timings.notificationMs)
            assertSingleVideoStart(wire)
        } finally {
            releaseFlush.countDown()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
    }

    @Test fun mainQueueDelayIsMeasuredAfterSendReturns() = withSession { source, link ->
        val wire = commandSocket(link) {}
        val mainEntered = CountDownLatch(1)
        val releaseMain = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val reason = "main-delay-${SystemClock.elapsedRealtimeNanos()}"
        try {
            Handler(Looper.getMainLooper()).post {
                mainEntered.countDown()
                check(releaseMain.await(5, TimeUnit.SECONDS))
            }
            assertTrue(mainEntered.await(3, TimeUnit.SECONDS))
            worker.submit { request(source, reason) }.get(3, TimeUnit.SECONDS)
            assertFalse("request log escaped the blocked main queue", DiagnosticLog.snapshot().any { it.contains(reason) })
            assertFalse(releaseMain.await(300, TimeUnit.MILLISECONDS))
            releaseMain.countDown()
            val timings = requestTimings(reason)
            assertTrue("controlled main queue delay was lost", timings.notificationMs >= 250)
            assertEquals(timings.returnedAt - timings.startedAt, timings.callMs)
            assertEquals(timings.notifiedAt - timings.returnedAt, timings.notificationMs)
            assertSingleVideoStart(wire)
        } finally {
            releaseMain.countDown()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
    }

    private data class Timings(val startedAt: Long, val returnedAt: Long, val notifiedAt: Long,
                               val callMs: Long, val notificationMs: Long)

    private fun requestTimings(reason: String): Timings {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val lines = DiagnosticLog.snapshot().filter { it.contains(reason) }
        assertEquals("missing or duplicated request log", 1, lines.size)
        val line = lines.single()
        assertTrue(line, line.contains("已发送=true"))
        fun value(label: String): Long {
            val match = Regex("${Regex.escape(label)}=([0-9]+)ms").find(line)
            assertNotNull("missing $label in $line", match)
            return checkNotNull(match).groupValues[1].toLong()
        }
        return Timings(value("请求开始elapsed"), value("请求返回elapsed"), value("通知处理elapsed"),
            value("请求调用耗时"), value("通知延迟"))
    }

    private fun assertSingleVideoStart(wire: ByteArrayOutputStream) {
        val bytes = wire.toByteArray()
        assertEquals("request count or payload changed", 8, bytes.size)
        assertEquals(98313, ByteBuffer.wrap(bytes, 4, 4).int)
    }

    private fun request(source: Any, reason: String) =
        source.javaClass.getDeclaredMethod("requestFrame", String::class.java).invoke(source, reason)

    private fun commandSocket(link: CarLifeLink, flush: () -> Unit): ByteArrayOutputStream {
        val wire = ByteArrayOutputStream()
        val output = object : OutputStream() {
            override fun write(value: Int) = wire.write(value)
            override fun write(bytes: ByteArray, offset: Int, length: Int) = wire.write(bytes, offset, length)
            override fun flush() = flush.invoke()
        }
        val socket = object : Socket() {
            override fun isConnected() = true
            override fun getOutputStream(): OutputStream = output
        }
        val channel = Class.forName("com.example.carwithin.vendor.carlife.CarLifeLink\$Channel")
            .enumConstants!!.single { it.toString() == "CMD" }
        @Suppress("UNCHECKED_CAST")
        val sockets = field(link, "sockets") as MutableMap<Any, Socket>
        sockets[channel] = socket
        set(link, "videoStarted", true)
        return wire
    }

    private fun withSession(block: (Any, CarLifeLink) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val bound = CountDownLatch(1)
        var service: ProjectionService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = (binder as ProjectionService.LocalBinder).service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE))
        var source: Any? = null
        var originalState: ProjectionState? = null
        try {
            assertTrue(bound.await(5, TimeUnit.SECONDS))
            val active = checkNotNull(service)
            instrumentation.runOnMainSync {
                @Suppress("UNCHECKED_CAST")
                val state = field(active, "mutableState") as MutableStateFlow<ProjectionState>
                originalState = state.value
                state.value = state.value.copy(model = InstrumentModel.QJ_SAISAI450_5)
                val type = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession")
                source = type.declaredConstructors.single { it.parameterCount == 8 }.apply { isAccessible = true }
                    .newInstance(active, 20, 64, 64, false, null, false, 20)
                set(active, "source", source)
            }
            val current = checkNotNull(source)
            block(current, field(current, "link") as CarLifeLink)
        } finally {
            instrumentation.runOnMainSync {
                source?.let { it.javaClass.getDeclaredMethod("close").invoke(it) }
                service?.let { active ->
                    set(active, "source", null)
                    @Suppress("UNCHECKED_CAST")
                    val state = field(active, "mutableState") as MutableStateFlow<ProjectionState>
                    originalState?.let { state.value = it }
                }
                context.unbindService(connection)
            }
            instrumentation.waitForIdleSync()
        }
    }

    private fun field(value: Any, name: String): Any? =
        value.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(value)

    private fun set(value: Any, name: String, content: Any?) =
        value.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(value, content)
}
