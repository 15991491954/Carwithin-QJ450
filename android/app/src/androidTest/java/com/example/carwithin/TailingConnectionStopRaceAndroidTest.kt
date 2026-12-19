package com.example.carwithin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TailingConnectionStopRaceAndroidTest {
    @Test
    fun videoPullCompletedAfterStopDoesNotConsumeQueuedFrame() {
        val listener = object : MirrorSession.Listener {
            override fun log(message: String) {}
            override fun stats(message: String) {}
            override fun finished() {}
        }
        val connection = TailingConnection(
            null,
            null,
            requireNotNull(InstrumentModel.QJ_SAISAI450_5.profile),
            listener,
        )
        val mailboxField = TailingConnection::class.java.getDeclaredField("frameMailbox").apply {
            isAccessible = true
        }
        val mailbox = mailboxField.get(connection) as EasyConnFrameMailbox
        mailbox.offer(byteArrayOf(0, 0, 0, 1, 0x65), true)
        assertEquals(1, mailbox.pendingFrames())

        var readCompleted = false
        val reply = ByteArrayOutputStream()
        val request = TailingProtocol.auxiliary(114, 42, null)
        val input = object : ByteArrayInputStream(request) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, length)
                if (available() == 0) {
                    connection.cancelVideoRead()
                    readCompleted = true
                }
                return count
            }
        }
        val socket = object : Socket() {
            override fun isClosed() = false
            override fun setSoTimeout(timeout: Int) {}
            override fun getInputStream() = input
            override fun getOutputStream() = reply
        }
        val pump = TailingConnection::class.java
            .getDeclaredMethod("easyConnVideoPump", Socket::class.java)
            .apply { isAccessible = true }

        try {
            pump.invoke(connection, socket)
        } catch (error: InvocationTargetException) {
            throw error.targetException as Exception
        } finally {
            connection.close()
        }

        assertTrue(readCompleted)
        assertEquals(0, reply.size())
        assertEquals(1, mailbox.pendingFrames())
    }
}
