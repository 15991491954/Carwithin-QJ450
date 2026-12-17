package com.example.carwithin

import com.example.carwithin.vendor.carlife.CarLifeLink
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class CarLifeReadTimingTest {
    @Test fun readBoundaryPrecedesBlockedCallbackAndReadResumesAfterRelease() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val link = CarLifeLink(object : CarLifeLink.Callback {
            override fun onState(state: String) = Unit
            override fun onVideoInit(width: Int, height: Int, fps: Int) = Unit
            override fun onClosed(reason: String) = Unit
            override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
                entered.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
            }
        }, 320, 240, 20)
        set(link, "running", true)
        set(link, "videoStarted", true)
        val channel = Class.forName("com.example.carwithin.vendor.carlife.CarLifeLink\$Channel")
        val video = checkNotNull(channel.enumConstants).single { it.toString() == "VIDEO" }
        val loop = link.javaClass.getDeclaredMethod("readLoop", channel, Socket::class.java, Int::class.javaPrimitiveType).apply { isAccessible = true }
        ServerSocket(0).use { server ->
            Socket("127.0.0.1", server.localPort).use { peer ->
                server.accept().use { input ->
                    val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
                    val reader = Thread { try { loop.invoke(link, video, input, 0) } catch (error: Throwable) { failure.set(error) } }
                    try {
                        reader.start()
                        peer.getOutputStream().write(ByteBuffer.allocate(13).putInt(1).putInt(42).putInt(131073).put(0x65.toByte()).array())
                        assertTrue(entered.await(3, TimeUnit.SECONDS))
                        assertTrue(number(link, "videoReadStartedAt") > 0)
                        assertTrue(number(link, "videoReadCompletedAt") >= number(link, "videoReadStartedAt"))
                        assertTrue(number(link, "videoCallbackStartedAt") >= number(link, "videoReadCompletedAt"))
                        assertEquals(0L, number(link, "videoCallbackCompletedAt"))
                        release.countDown()
                        peer.shutdownOutput()
                        reader.join(3000)
                        assertFalse(reader.isAlive)
                        assertNull(failure.get())
                        assertTrue(number(link, "videoCallbackCompletedAt") >= number(link, "videoCallbackStartedAt"))
                        assertTrue(link.drainVideoTimings().contains("完整视频读取"))
                    } finally { release.countDown(); input.close(); reader.join(3000) }
                }
            }
        }
    }

    private fun number(value: Any, name: String) = value.javaClass.getDeclaredField(name).apply { isAccessible = true }.getLong(value)
    private fun set(value: Any, name: String, content: Any) = value.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(value, content)
}
