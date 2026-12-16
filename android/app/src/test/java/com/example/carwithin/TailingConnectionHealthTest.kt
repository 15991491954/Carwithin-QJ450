package com.example.carwithin

import java.io.EOFException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TailingConnectionHealthTest {
    @Test
    fun qianjiangEncoderHealthCheckRequiresQianjiangProfileAndConnection() {
        assertEquals(true, TailingConnection.shouldCheckEncoderHealth(true, true))
        assertEquals(false, TailingConnection.shouldCheckEncoderHealth(true, false))
        assertEquals(false, TailingConnection.shouldCheckEncoderHealth(false, true))
    }

    @Test
    fun qianjiangVideoChannelFailureIsReportedByHealthCheck() {
        val eof = EOFException("TCP 10920 EOF")
        assertSame(eof, TailingConnection.sessionProblem(eof, true, "EasyConn"))
    }

    @Test
    fun closedQianjiangSessionWithoutRecordedFailureIsReportedStopped() {
        assertEquals("EasyConn会话已停止", TailingConnection.sessionProblem(null, true, "EasyConn")!!.message)
    }

    @Test
    fun healthyQianjiangSessionHasNoHealthProblem() {
        assertNull(TailingConnection.sessionProblem(null, false, "EasyConn"))
    }

    @Test
    fun videoPumpFailureIncludesPortCountersAndOriginalCause() {
        val eof = EOFException("仪表 TCP 连接已关闭")
        val wrapped = TailingConnection.videoPumpFailure(eof, 10920, 0, 0, 0)
        assertTrue(wrapped.message!!.contains("TCP 10920"))
        assertTrue(wrapped.message!!.contains("拉帧"))
        assertTrue(wrapped.message!!.contains("仪表 TCP 连接已关闭"))
        assertSame(eof, wrapped.cause)
    }

    @Test
    fun videoPumpFailurePreservesTheFailureAlreadyRecordedForTheSession() {
        val eof = EOFException("仪表 TCP 连接已关闭")
        val wrapped = TailingConnection.videoPumpFailure(eof, 10920, 0, 0, 0)
        val recorded = TailingConnection.sessionProblem(wrapped, true, "EasyConn")
        assertSame(wrapped, recorded)
        assertSame(eof, recorded!!.cause)
        assertTrue(recorded.message!!.contains("TCP 10920"))
    }

    @Test
    fun qianjiangStartupFailureTakesPrecedenceOverCancellation() {
        val eof = EOFException("TCP 10921 EOF")
        assertSame(eof, TailingConnection.startupProblem(eof, true, true, "EasyConn", true))
    }

    @Test
    fun qianjiangUserCancellationWithoutFailureRemainsCancellation() {
        assertEquals("EasyConn会话已取消", TailingConnection.startupProblem(null, true, false, "EasyConn", true)!!.message)
    }

    @Test
    fun qianjiangReadySessionHasNoStartupProblem() {
        assertNull(TailingConnection.startupProblem(null, false, false, "EasyConn", true))
    }

    @Test
    fun otherProfilesKeepExistingCancellationPrecedence() {
        val eof = EOFException("TCP 10921 EOF")
        assertEquals("EasyConn会话已取消", TailingConnection.startupProblem(eof, true, true, "EasyConn", false)!!.message)
    }
}
