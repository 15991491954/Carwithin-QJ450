package com.example.carwithin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import com.example.carwithin.vendor.carlife.CarLifeLink
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class IndependentCarLifeCanvasTest {
    @Test fun independentBaiduRequestsExactCanvasForAllQjWideChoices() = withService { service ->
        val sizes = listOf(800 to 352) + QjWideCanvas.entries
            .filter { it != QjWideCanvas.CURRENT }.map { it.width to it.height }
        sizes.forEach { size ->
            withSession(service, LocalCarLifeHost.BAIDU_CARLIFE, size) { _, link ->
                assertResolutionFeature(link, expected = true)
            }
        }
    }

    @Test fun independentBaiduKeepsTheStandardCanvasHandshake() = withService { service ->
        withSession(service, LocalCarLifeHost.BAIDU_CARLIFE, 848 to 480) { _, link ->
            assertResolutionFeature(link, expected = false)
        }
    }

    @Test fun otherHostsKeepTheirOwnProtocolTraitsAfterBaiduSession() = withService { service ->
        withSession(service, LocalCarLifeHost.BAIDU_CARLIFE, 1920 to 848) { _, link ->
            assertResolutionFeature(link, expected = true)
        }
        (LocalCarLifeHost.entries.filter { it != LocalCarLifeHost.BAIDU_CARLIFE } + null).forEach { host ->
            withSession(service, host, 1920 to 848) { _, link ->
                assertResolutionFeature(link, expected = host == LocalCarLifeHost.XIAOMI)
                assertEquals(host?.officialDeviceInfo ?: false, field(link, "officialDeviceInfo"))
                assertEquals(host?.defersChannels ?: false, field(link, "deferredChannels"))
                assertEquals(host?.protocolMinor ?: 0, field(link, "protocolMinor"))
            }
        }
    }

    @Test fun hostAdjustedSizeStillReachesPreviewAndServiceState() = withService { service ->
        withSession(service, LocalCarLifeHost.BAIDU_CARLIFE, 1920 to 848) { source, link ->
            assertResolutionFeature(link, expected = true)
            source.javaClass.getDeclaredMethod("onVideoInit", Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(source, 1920, 1080, 20)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertSame(source, field(service, "source"))
            assertEquals(1920 to 1080, field(source, "canvas"))
            assertEquals(1920, service.state.value.width)
            assertEquals(1080, service.state.value.height)
            assertNull("Canvas negotiation must not create an instrument decoder", field(source, "instrumentDecoder"))
        }
    }

    private fun assertResolutionFeature(link: CarLifeLink, expected: Boolean) {
        val wire = ByteArrayOutputStream()
        val socket = object : Socket() {
            override fun isConnected() = true
            override fun getOutputStream(): OutputStream = wire
        }
        val channel = Class.forName("com.example.carwithin.vendor.carlife.CarLifeLink\$Channel")
            .enumConstants!!.single { it.toString() == "CMD" }
        @Suppress("UNCHECKED_CAST")
        val sockets = field(link, "sockets") as MutableMap<Any, Socket>
        sockets[channel] = socket
        link.javaClass.getDeclaredMethod("askContentEncryption").apply { isAccessible = true }.invoke(link)
        val input = DataInputStream(ByteArrayInputStream(wire.toByteArray()))
        val length = input.readUnsignedShort()
        assertEquals(0, input.readUnsignedShort())
        assertEquals(98386, input.readInt())
        val payload = ByteArray(length).also(input::readFully)
        assertEquals(-1, input.read())
        assertEquals(8, payload[0].toInt())
        assertEquals(if (expected) 2 else 1, payload[1].toInt())
        val body = payload.toString(Charsets.UTF_8)
        assertTrue(body.contains("CONTENT_ENCRYPTION"))
        assertEquals(body, expected, body.contains("DISABLE_RESOLUTION_OPTION"))
    }

    private fun withSession(service: ProjectionService, host: LocalCarLifeHost?, size: Pair<Int, Int>,
                            block: (Any, CarLifeLink) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var source: Any
        instrumentation.runOnMainSync {
            val type = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession")
            source = type.declaredConstructors.single { it.parameterCount == 8 }.apply { isAccessible = true }
                .newInstance(service, 20, size.first, size.second, false, host, false, 20)
            set(service, "source", source)
        }
        try {
            block(source, field(source, "link") as CarLifeLink)
        } finally {
            instrumentation.runOnMainSync {
                set(service, "source", null)
                source.javaClass.getDeclaredMethod("close").invoke(source)
            }
            instrumentation.waitForIdleSync()
        }
    }

    private fun withService(block: (ProjectionService) -> Unit) {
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
        var originalState: ProjectionState? = null
        try {
            assertTrue(bound.await(5, TimeUnit.SECONDS))
            val active = checkNotNull(service)
            instrumentation.runOnMainSync {
                @Suppress("UNCHECKED_CAST")
                val state = field(active, "mutableState") as MutableStateFlow<ProjectionState>
                originalState = state.value
                state.value = state.value.copy(model = InstrumentModel.QJ_SAISAI450_5)
            }
            block(active)
        } finally {
            instrumentation.runOnMainSync {
                service?.let { active ->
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
