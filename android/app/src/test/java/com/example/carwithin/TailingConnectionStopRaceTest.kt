package com.example.carwithin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
    fun userStopRecordedBeforeChannelFailureKeepsFailureEmpty() {
        val connection = newConnection()
        val failureField = TailingConnection::class.java.getDeclaredField("failure").apply {
            isAccessible = true
        }
        val fail = TailingConnection::class.java.getDeclaredMethod("fail", Exception::class.java).apply {
            isAccessible = true
        }

        try {
            connection.cancelVideoRead()
            fail.invoke(connection, IOException("TCP 10920 后续错误"))
            assertNull(failureField.get(connection))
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

        val failure = runCatching { invokeReadLoop(connection, "easyConnControl", socket) }.exceptionOrNull()
        assertEquals(0, reply.size())
        assertTrue(failure is IOException)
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

        val failure = runCatching { invokeReadLoop(connection, "easyConnMedia", socket) }.exceptionOrNull()
        assertEquals(0, reply.size())
        assertTrue(failure is IOException)
    }

    @Test
    fun controlRequestStoppedAfterReadCannotStartOtaOrReply() {
        var connection: TailingConnection? = null
        connection = newConnection { step, _ ->
            if (step == "EasyConn 控制命令") connection?.close()
        }
        val reply = ByteArrayOutputStream()
        val socket = socketForRequest(TailingProtocol.message(0x104a0, 4, null), reply)

        val active = checkNotNull(connection)
        val failure = runCatching { invokeReadLoop(active, "easyConnControl", socket) }.exceptionOrNull()
        assertEquals(0, reply.size())
        assertTrue(failure is IOException)
        assertEquals(null, field(active, "otaFtp"))
    }

    @Test
    fun mediaConfigurationStoppedAfterReadDoesNotUpdateSessionOrReply() {
        var connection: TailingConnection? = null
        connection = newConnection { step, _ ->
            if (step == "EasyConn 媒体配置") connection?.close()
        }
        val config = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(800.toShort()).putShort(400.toShort()).putInt(0).putInt(2).array()
        val reply = ByteArrayOutputStream()
        val socket = socketForRequest(TailingProtocol.auxiliary(16, 42, config), reply)

        val active = checkNotNull(connection)
        val failure = runCatching { invokeReadLoop(active, "easyConnMedia", socket) }.exceptionOrNull()
        assertEquals(0, reply.size())
        assertEquals(0, active.mediaWidth())
        assertEquals(0, active.mediaBitrate())
        assertTrue(failure is IOException)
    }

    @Test
    fun closePublishesStoppedStateInsideSessionLifecycleLock() {
        val connection = newConnection()
        val sessionStateLock = field(connection, "sessionStateLock")!!
        val closedField = TailingConnection::class.java.getDeclaredField("closed").apply {
            isAccessible = true
        }
        val closeStarted = CountDownLatch(1)
        val closeFinished = CountDownLatch(1)
        val closeThread = Thread {
            closeStarted.countDown()
            connection.close()
            closeFinished.countDown()
        }

        synchronized(sessionStateLock) {
            closeThread.start()
            assertTrue(closeStarted.await(1, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
            while (closeThread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.yield()
            }
            assertEquals(Thread.State.BLOCKED, closeThread.state)
            assertEquals(false, closedField.get(connection))
            assertEquals(1L, closeFinished.count)
        }

        closeThread.join(1_000)
        assertEquals(Thread.State.TERMINATED, closeThread.state)
        assertEquals(true, closedField.get(connection))
    }

    @Test
    fun mediaConfigurationCommitSharesStopLock() {
        val configurationLogged = CountDownLatch(1)
        val connection = newConnection { step, _ ->
            if (step == "EasyConn 媒体配置") configurationLogged.countDown()
        }
        val sessionStateLock = field(connection, "sessionStateLock")!!
        val config = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(800.toShort()).putShort(400.toShort()).putInt(0).putInt(2).array()
        val reply = ByteArrayOutputStream()
        val socket = socketForRequest(TailingProtocol.auxiliary(16, 42, config), reply)
        val failure = AtomicReference<Throwable?>()
        val mediaThread = Thread {
            failure.set(runCatching { invokeReadLoop(connection, "easyConnMedia", socket) }.exceptionOrNull())
        }

        try {
            synchronized(sessionStateLock) {
                mediaThread.start()
                assertTrue(configurationLogged.await(1, TimeUnit.SECONDS))
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
                while (mediaThread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    Thread.yield()
                }
                assertEquals(Thread.State.BLOCKED, mediaThread.state)
                assertEquals(0, connection.mediaWidth())
                assertEquals(0, connection.mediaBitrate())
                assertEquals(0, reply.size())
                connection.cancelVideoRead()
            }

            mediaThread.join(1_000)
            assertEquals(Thread.State.TERMINATED, mediaThread.state)
            assertEquals(0, connection.mediaWidth())
            assertEquals(0, connection.mediaBitrate())
            assertEquals(0, reply.size())
            assertTrue(failure.get() is IOException)
        } finally {
            connection.close()
            mediaThread.join(1_000)
        }
    }

    private fun newConnection(onStep: (String, String) -> Unit = { _, _ -> }): TailingConnection {
        val listener = object : MirrorSession.Listener {
            override fun log(message: String) {}
            override fun stats(message: String) {}
            override fun finished() {}
            override fun step(step: String, result: String) { onStep(step, result) }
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
        return socketForRequest(input, reply)
    }

    private fun socketForRequest(request: ByteArray, reply: ByteArrayOutputStream): Socket =
        socketForRequest(ByteArrayInputStream(request), reply)

    private fun socketForRequest(input: ByteArrayInputStream, reply: ByteArrayOutputStream): Socket =
        object : Socket() {
            override fun setSoTimeout(timeout: Int) {}
            override fun getInputStream() = input
            override fun getOutputStream() = reply
        }

    private fun field(value: Any, name: String): Any? =
        value.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(value)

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
