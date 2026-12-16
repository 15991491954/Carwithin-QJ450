package com.example.carwithin

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real Android encoder and the QJ450 EasyConn sockets, with a local dashboard peer. */
class QjDashboardVideoTest {
    private val local = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val identity = "test-qj450-private-identity"
    private fun connect(port: Int) = Socket(local, port).apply { soTimeout = 8000 }
    private fun Socket.send(bytes: ByteArray) = getOutputStream().write(bytes)

    @Test fun encodedFramesAndManualStop() = stream(false)
    @Test fun videoEofReportsPortAndEndsSession() = stream(true)
    @Test fun wakeServiceOpeningAfterInitialRefusalsStillStreams() = stream(false, true)

    private fun stream(videoEof: Boolean, delayedWake: Boolean = false) {
        val worker = Executors.newSingleThreadExecutor()
        val logs = CopyOnWriteArrayList<String>()
        val events = CopyOnWriteArrayList<String>()
        val refused = CountDownLatch(4)
        val session = MirrorSession(InstrumentationRegistry.getInstrumentation().targetContext,
            P2pController.Route(null, "lo", local, local, null), null, false,
            InstrumentModel.QJ_SAISAI450_5.profile, null, object : MirrorSession.Listener {
                override fun stats(message: String) = Unit
                override fun log(message: String) {
                    logs.add(message)
                    if (message.contains("探测 10930") && message.contains("连接失败")) refused.countDown()
                }
                override fun finished() { events.add("finished") }
                override fun firstFrameSent() { events.add("firstFrame") }
                override fun transportLost(reason: String) { events.add("lost") }
            })
        try {
            val delayedRun = if (delayedWake) worker.submit { session.run() } else null
            if (delayedWake) assertTrue(logs.joinToString("\n"), refused.await(6, TimeUnit.SECONDS))
            ServerSocket(10930, 1, local).apply { soTimeout = 8000 }.use { wake ->
                val running = delayedRun ?: worker.submit { session.run() }
                wake.accept().use { peer ->
                    peer.soTimeout = 4000
                    val request = TailingProtocol.read(peer.getInputStream())
                    assertEquals(0x70000010, request.command())
                    assertTrue(String(request.payload()).contains("com.qianjiang.ranyoumotorcycle"))
                    peer.send(TailingProtocol.message(0x70000011, """{"status":true}"""))
                }
                connect(10922).use { control ->
                    control.send(TailingProtocol.message(0x10010, """{"HUID":"$identity"}"""))
                    assertEquals(0x10011, TailingProtocol.read(control.getInputStream(), true).command())
                    connect(10921).use { media ->
                        connect(10920).use { video ->
                            val config = ByteBuffer.allocate(32).order(LITTLE_ENDIAN)
                                .putShort(800).putShort(352).putInt(0).putInt(2).putInt(2)
                                .putShort(0).putShort(0).putInt(4_194_304)
                                .put(byteArrayOf(0, 0, 1, 0, 0, 0, 0, 0)).array()
                            media.send(TailingProtocol.auxiliary(0x10, 42, config))
                            val reply = TailingProtocol.readAuxiliary(media.getInputStream())
                            assertEquals(0x11, reply.command())
                            assertEquals(42, reply.token())
                            assertArrayEquals(TailingConnection.easyConnQianjiangCaptureReply(config), reply.payload())
                            val extension = """{"supportFunction":0,"HUID":"$identity"}""".toByteArray()
                            media.send(TailingProtocol.auxiliary(0x60, 43, extension))
                            assertEquals(0x61, TailingProtocol.readAuxiliary(media.getInputStream()).command())
                            media.send(TailingProtocol.auxiliary(0x70, 44, null))
                            assertEquals(0x71, TailingProtocol.readAuxiliary(media.getInputStream()).command())

                            var received = 0
                            val deadline = android.os.SystemClock.elapsedRealtime() + 8000
                            while (received < 5 && android.os.SystemClock.elapsedRealtime() < deadline) {
                                video.send(TailingProtocol.auxiliary(0x72, 45, null))
                                val count = ByteBuffer.wrap(TailingProtocol.exact(video.getInputStream(), 4)).order(LITTLE_ENDIAN).int
                                assertTrue("invalid frame length $count", count in 0..2097152)
                                if (count > 0) {
                                    val frame = TailingProtocol.exact(video.getInputStream(), count)
                                    if (received == 0) assertTrue("first frame lacks AVC configuration or IDR",
                                        Avc.hasNal(frame, 7) && Avc.hasNal(frame, 8) && Avc.hasNal(frame, 5))
                                    received++
                                }
                                Thread.sleep(20)
                            }
                            assertEquals(logs.joinToString("\n"), 5, received)
                            if (videoEof) {
                                video.shutdownOutput()
                                assertEquals(-1, video.getInputStream().read())
                            } else session.stop()
                            // Keep control/media alive so video EOF is the first failing boundary.
                            running.get(8, TimeUnit.SECONDS)
                        }
                    }
                }
            }
            assertEquals(logs.joinToString("\n"), listOf("firstFrame", "finished"), events.toList())
            val summary = logs.filter { it.startsWith("EasyConn 命令汇总") }
            assertEquals(1, summary.size)
            assertTrue(summary.single().contains("10922=[0x10010]"))
            assertTrue(summary.single().contains("10921=[0x10, 0x60, 0x70]"))
            assertFalse("identity leaked into log", logs.any { it.contains(identity) })
            assertEquals(logs.joinToString("\n"), videoEof,
                logs.any { it.contains("TCP 10920 视频拉帧通道异常") && it.contains("EOFException") })
        } finally {
            session.stop()
            worker.shutdownNow()
            assertTrue("session worker did not stop", worker.awaitTermination(3, TimeUnit.SECONDS))
        }
    }
}
