package com.example.carwithin

import android.content.*
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.net.Inet4Address
import java.net.InetAddress

class InstrumentOutputResumeTest {
    @Test fun resumeRestoresIntentAndLateRouteLossSchedulesRecovery() = withService { service ->
        source(service)
        val address = InetAddress.getByName("127.0.0.1") as Inet4Address
        val route = P2pController.Route(Target("qj5inch-test", "02:00:00:00:00:01"), "lo", address, address, null)
        set(service, "route", route)
        set(service, "manualInstrumentDisconnect", true)
        val output = InstrumentOutput(service, route, InstrumentModel.QJ_SAISAI450_5.profile!!, null,
            OutputDisplayArea(), onStatus = {}, onLog = {}, onFinished = {}, onTransportLost = {})
        set(service, "output", output)
        service.requestInstrumentOutput()
        assertTrue(field(service, "autoOutput") as Boolean)
        assertFalse(field(service, "manualInstrumentDisconnect") as Boolean)
        service.requestInstrumentOutput()
        assertSame(output, field(service, "output"))
        // Permission availability is independent of the emulator's unsupported P2P hardware.
        set(service, "canReconnectVehicleWifi", true)
        val controller = field(service, "p2p")!!
        (field(controller, "listener") as P2pController.Listener).route(null)
        assertEquals(1, (field(service, "qjRecovery") as QjRouteRecovery).attempts)
        service.pauseOutput()
        assertFalse(field(service, "autoOutput") as Boolean)
        assertEquals(0, (field(service, "qjRecovery") as QjRouteRecovery).attempts)
    }
    @Test fun missingTargetDoesNotLeaveAnAutomaticOutputRequest() = withService { service ->
        service.getSharedPreferences("projection", 0).edit()
            .remove("target_name_QJ_SAISAI450_5").remove("target_mac_QJ_SAISAI450_5").commit()
        source(service)
        service.requestInstrumentOutput()
        assertFalse(field(service, "autoOutput") as Boolean)
        assertTrue(service.state.value.output.contains("选择仪表"))
    }

    @Test fun requestWithoutCarLifeAndPausedRequestCannotStartLater() = withService { service ->
        service.requestInstrumentOutput()
        assertFalse(field(service, "autoOutput") as Boolean)
        assertNull(field(service, "output"))
        source(service)
        service.pauseOutput()
        assertFalse(field(service, "autoOutput") as Boolean)
        assertNull(field(service, "output"))
    }

    private fun source(service: ProjectionService) {
        val type = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession")
        val source = type.declaredConstructors.single { it.parameterCount == 8 }.apply { isAccessible = true }
            .newInstance(service, 20, 1920, 848, false, null, false, 20)
        set(service, "source", source)
        @Suppress("UNCHECKED_CAST")
        val state = field(service, "mutableState") as MutableStateFlow<ProjectionState>
        state.value = state.value.copy(model = InstrumentModel.QJ_SAISAI450_5, carLifeRunning = true)
    }

    private fun withService(block: (ProjectionService) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val ready = CountDownLatch(1)
        lateinit var service: ProjectionService
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = (binder as ProjectionService.LocalBinder).service
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { block(service) }
        } finally {
            instrumentation.runOnMainSync { service.stopCarLife(); context.unbindService(connection) }
            instrumentation.waitForIdleSync()
        }
    }

    private fun field(value: Any, name: String): Any? = value.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(value)
    private fun set(value: Any, name: String, content: Any?) = value.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.set(value, content)
}
