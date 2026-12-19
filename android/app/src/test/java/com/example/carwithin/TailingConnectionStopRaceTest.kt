package com.example.carwithin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class TailingConnectionStopRaceTest {
    @Test
    fun laterChannelFailureDoesNotReplaceTheFirstRecordedCause() {
        val connection = newConnection()
        val firstFailure = IOException("TCP 10920 首先断开")
        val failureField = TailingConnection::class.java.getDeclaredField("failure").apply {
            isAccessible = true
            set(connection, firstFailure)
        }
        val fail = TailingConnection::class.java.getDeclaredMethod("fail", Exception::class.java).apply {
            isAccessible = true
        }

        try {
            fail.invoke(connection, IOException("TCP 10921 后续断开"))
            assertSame(firstFailure, failureField.get(connection))
        } finally {
            connection.close()
        }
    }

    @Test
    fun controlRequestReadAtStopDoesNotProduceAReply() {
        val connection = newConnection()
        val reply = ByteArrayOutputStream()
        val socket = socketClosingSessionAfterRead(
            connection,
            TailingProtocol.message(0x10430, 4, null),
            reply,
        )

        assertThrows(IOException::class.java) { invokeReadLoop(connection, "easyConnControl", socket) }
        assertEquals(0, reply.size())
    }

    @Test
    fun mediaRequestReadAtStopDoesNotProduceAReply() {
        val connection = newConnection()
        val reply = ByteArrayOutputStream()
        val socket = socketClosingSessionAfterRead(
            connection,
            TailingProtocol.auxiliary(64, 42, null),
            reply,
        )

        assertThrows(IOException::class.java) { invokeReadLoop(connection, "easyConnMedia", socket) }
        assertEquals(0, reply.size())
    }

    private fun newConnection(): TailingConnection {
        val listener = object : MirrorSession.Listener {
            override fun log(message: String) {}
            override fun stats(message: String) {}
            override fun finished() {}
        }
        return TailingConnection(
            null,
            null,
            requireNotNull(InstrumentModel.QJ_SAISAI450_5.profile),
            listener,
        )
    }

    private fun socketClosingSessionAfterRead(
        connection: TailingConnection,
        request: ByteArray,
        reply: ByteArrayOutputStream,
    ): Socket {
        val input = object : ByteArrayInputStream(request) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, length)
                if (available() == 0) connection.close()
                return count
            }
        }
        return object : Socket() {
            override fun setSoTimeout(timeout: Int) {}
            override fun getInputStream() = input
            override fun getOutputStream() = reply
        }
    }

    private fun invokeReadLoop(connection: TailingConnection, methodName: String, socket: Socket) {
        val loop = TailingConnection::class.java.getDeclaredMethod(methodName, Socket::class.java)
        loop.isAccessible = true
        try {
            loop.invoke(connection, socket)
        } catch (error: InvocationTargetException) {
            throw error.targetException as Exception
        }
    }
}
