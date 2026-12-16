package com.example.carwithin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioTrack
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class CarLifeAudioRoutingTest {
    @Test fun xiaomiReplayUsesUncapturedNavigationUsageOnlyForQj450() {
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
        try {
            assertTrue(connected.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                val active = checkNotNull(service)
                val originalModel = active.state.value.model
                try {
                    val models = listOf(InstrumentModel.QJ_SAISAI450_5, InstrumentModel.NINEBOT_FIVE)
                    for (model in models) for (host in LocalCarLifeHost.entries) {
                        active.selectModel(model)
                        val type = Class.forName("com.example.carwithin.ProjectionService\$CarLifeSession")
                        val session = type.declaredConstructors.single { it.parameterCount == 8 }
                            .apply { isAccessible = true }
                            .newInstance(active, 20, 1920, 848, false, host, false, 20)
                        try {
                            val audio = field(session, "mediaAudio") as CarLifeAudio
                            audio.configure(44100, 2, 16)
                            audio.accept(ByteArray(4096), false)
                            val track = field(checkNotNull(field(audio, "track")), "track") as AudioTrack
                            val xiaomiQj = model == InstrumentModel.QJ_SAISAI450_5 && host == LocalCarLifeHost.XIAOMI
                            assertEquals("$model / $host", if (xiaomiQj) AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                                else AudioAttributes.USAGE_MEDIA, track.audioAttributes.usage)
                            val physical = host == LocalCarLifeHost.VIVO_JOVI ||
                                host == LocalCarLifeHost.XIAOMI && !xiaomiQj ||
                                host == LocalCarLifeHost.OPPO && model == InstrumentModel.QJ_SAISAI450_5
                            assertEquals("physical output for $model / $host", physical, field(session, "physicalOutput") != null)
                            assertEquals(if (xiaomiQj || physical) AudioAttributes.ALLOW_CAPTURE_BY_NONE
                                else AudioAttributes.ALLOW_CAPTURE_BY_ALL, track.audioAttributes.allowedCapturePolicy)
                        } finally {
                            type.getDeclaredMethod("close").apply { isAccessible = true }.invoke(session)
                        }
                    }
                } finally { active.selectModel(originalModel) }
            }
        } finally {
            instrumentation.runOnMainSync { context.unbindService(connection) }
            instrumentation.waitForIdleSync()
        }
    }

    private fun field(value: Any, name: String): Any? =
        value.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(value)
}
