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
    @Test fun failureOfAnExistingManualSearchEndsLoadingWithoutRetryEligibility() = withService { service ->
        source(service)
        set(service, "autoOutput", true)
        service.javaClass.getDeclaredMethod("beginInstrumentStartup").apply { isAccessible = true }.invoke(service)
        assertNotNull(service.state.value.instrumentStartup)
        val controller = field(service, "p2p")!!
        (field(controller, "listener") as P2pController.Listener).connectionFailed()
        assertNull("failed manual search left loading active", service.state.value.instrumentStartup)
    }

    @Test fun loadingWaitsForActualFirstFrameAndIgnoresOldOutput() {
        lateinit var firstListener: MirrorSession.Listener
        lateinit var currentListener: MirrorSession.Listener
        val release = CountDownLatch(1)
        withService(afterIdle = { service ->
            firstListener.firstFrameSent()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertNotNull(service.state.value.instrumentStartup)
            }
            currentListener.firstFrameSent()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertNull(service.state.value.instrumentStartup)
            }
            release.countDown()
        }) { service ->
            source(service)
            val address = InetAddress.getByName("127.0.0.1") as Inet4Address
            set(service, "route", P2pController.Route(Target("qj5inch-test", "02:00:00:00:00:01"), "lo", address, address, null))
            // Keep networking out of this service callback test. Its executor remains serial.
            val sender = field(service, "sender") as java.util.concurrent.ExecutorService
            sender.execute { release.await(8, TimeUnit.SECONDS) }
            try {
                service.startOutput(false)
                val output = field(service, "output")!!
                val session = field(output, "session")!!
                firstListener = field(session, "listener") as MirrorSession.Listener
                assertNotNull(service.state.value.instrumentStartup)
                service.pauseOutput()
                assertNull(service.state.value.instrumentStartup)
                service.startOutput(false)
                currentListener = field(field(field(service, "output")!!, "session")!!, "listener") as MirrorSession.Listener
                assertNotNull(service.state.value.instrumentStartup)
            } catch (error: Throwable) { release.countDown(); throw error }
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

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

    private fun withService(afterIdle: (ProjectionService) -> Unit = {}, block: (ProjectionService) -> Unit) {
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
            afterIdle(service)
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
