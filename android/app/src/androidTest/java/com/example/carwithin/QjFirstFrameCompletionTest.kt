package com.example.carwithin

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket

class QjFirstFrameCompletionTest {
    @Test fun pullIdleReplyDoesNotCompleteStartup() = checkFrame(push = false, hasFrame = false, failFlush = false)
    @Test fun pullFlushFailureDoesNotCompleteStartup() = checkFrame(push = false, hasFrame = true, failFlush = true)
    @Test fun pushFlushFailureDoesNotCompleteStartup() = checkFrame(push = true, hasFrame = true, failFlush = true)
    @Test fun pullCompletesAfterFlush() = checkFrame(push = false, hasFrame = true, failFlush = false)
    @Test fun pushCompletesAfterFlush() = checkFrame(push = true, hasFrame = true, failFlush = false)

    private fun checkFrame(push: Boolean, hasFrame: Boolean, failFlush: Boolean) {
        var completed = 0
        var flushed = false
        val bytes = ByteArrayOutputStream()
        val stream = object : java.io.OutputStream() {
            override fun write(value: Int) { bytes.write(value) }
            override fun flush() {
                if (failFlush) throw IOException("injected flush failure")
                flushed = true
            }
        }
        val socket = object : Socket() {
            override fun getOutputStream() = stream
            override fun getInputStream() = ByteArrayInputStream(TailingProtocol.auxiliary(0x72, 1, null))
        }
        val local = InetAddress.getByName("127.0.0.1") as Inet4Address
        val connection = TailingConnection(InstrumentationRegistry.getInstrumentation().targetContext,
            P2pController.Route(null, "lo", local, local, null), InstrumentModel.QJ_SAISAI450_5.profile,
            object : MirrorSession.Listener {
                override fun log(message: String) = Unit
                override fun stats(message: String) = Unit
                override fun finished() = Unit
                override fun firstFrameSent() {
                    assertTrue("completion preceded flush", flushed)
                    assertTrue(bytes.size() > 4)
                    completed++
                }
            })
        try {
            set(connection, "video", socket)
            set(connection, "pushMode", push)
            if (hasFrame) {
                try { connection.sendAvc(byteArrayOf(0, 0, 0, 1, 0x65), true) }
                catch (error: IOException) { assertTrue(failFlush); assertTrue(push) }
            }
            if (!push) connection.javaClass.getDeclaredMethod("easyConnVideoPump", Socket::class.java)
                .apply { isAccessible = true }.invoke(connection, socket)
            assertEquals(if (hasFrame && !failFlush) 1 else 0, completed)
            assertEquals(completed.toLong(), connection.instrumentFramesSent())
        } finally { connection.close(); socket.close() }
    }

    private fun set(target: Any, name: String, value: Any) = target.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.set(target, value)
}
