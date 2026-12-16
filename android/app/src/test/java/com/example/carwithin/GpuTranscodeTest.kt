package com.example.carwithin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuTranscodeTest {
    @Test
    fun onlyQj450UsesGpuInAutoAndGpuModes() {
        assertTrue(usesGpuTranscode(InstrumentModel.QJ_SAISAI450_5, InstrumentTranscodeMode.AUTO))
        assertTrue(usesGpuTranscode(InstrumentModel.QJ_SAISAI450_5, InstrumentTranscodeMode.GPU))
        assertFalse(usesGpuTranscode(InstrumentModel.QJ_SAISAI450_5, InstrumentTranscodeMode.COMPAT))
        assertFalse(usesGpuTranscode(InstrumentModel.QJ_SRT550, InstrumentTranscodeMode.GPU))
        assertFalse(usesGpuTranscode(InstrumentModel.QJ_SAISA_450, InstrumentTranscodeMode.AUTO))
        assertFalse(usesGpuTranscode(InstrumentModel.NINEBOT_FIVE, InstrumentTranscodeMode.AUTO))
    }

    @Test
    fun modeDecodesAndCycles() {
        assertEquals(InstrumentTranscodeMode.AUTO, InstrumentTranscodeMode.decode(null))
        assertEquals(InstrumentTranscodeMode.AUTO, InstrumentTranscodeMode.decode("bogus"))
        assertEquals(InstrumentTranscodeMode.COMPAT, InstrumentTranscodeMode.decode("COMPAT"))
        assertEquals(InstrumentTranscodeMode.GPU, InstrumentTranscodeMode.AUTO.next())
        assertEquals(InstrumentTranscodeMode.COMPAT, InstrumentTranscodeMode.GPU.next())
        assertEquals(InstrumentTranscodeMode.AUTO, InstrumentTranscodeMode.COMPAT.next())
    }

    @Test
    fun fallbackMessageNamesStep() {
        assertEquals("显卡转码不可用（SurfaceTexture：boom），本次投屏改用兼容方式", gpuFallbackMessage("SurfaceTexture", "boom"))
    }

    private val qj = StreamProfile.easyConnQianjiang(800, 400, 30, 3500000)
    private fun area(srcW: Int, srcH: Int, w: Int, h: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        GpuFrameGeometry.pictureArea(qj, srcW, srcH, w, h, l, t, r, b)

    @Test
    fun geometryMatchesCpuDrawForQj450Canvases() {
        assertArrayEquals(floatArrayOf(1.509f, 0f, 798.491f, 352f), area(1920, 848, 800, 352), 0.01f)
        assertArrayEquals(floatArrayOf(0f, 3.333f, 800f, 356.667f), area(1920, 848, 800, 480, b = 120), 0.01f)
        assertArrayEquals(floatArrayOf(87.111f, 0f, 712.889f, 352f), area(1920, 1080, 800, 352), 0.01f)
        assertArrayEquals(floatArrayOf(0f, 0f, 800f, 352f), area(1600, 704, 800, 352), 0.01f)
        // 与 CPU 路径同一公式：显示区域偏移 + profile.rect(可用区域)
        val usable = qj.rect(1920, 848, 760, 300)
        assertArrayEquals(floatArrayOf(10f + usable[0], 20f + usable[1], 10f + usable[2], 20f + usable[3]),
            area(1920, 848, 800, 352, l = 10, t = 20, r = 30, b = 32), 0.001f)
    }

    @Test
    fun ndcFlipsYAndScissorUsesBottomOrigin() {
        assertArrayEquals(floatArrayOf(-1f, 1f - 356.667f / 240f, 1f, 1f - 3.333f / 240f),
            GpuFrameGeometry.ndc(floatArrayOf(0f, 3.333f, 800f, 356.667f), 800, 480), 0.001f)
        assertArrayEquals(floatArrayOf(-1f, -1f, 1f, 1f), GpuFrameGeometry.ndc(floatArrayOf(0f, 0f, 800f, 352f), 800, 352), 0.0001f)
        assertArrayEquals(intArrayOf(0, 120, 800, 360), GpuFrameGeometry.scissor(800, 480, 0, 0, 0, 120))
        assertArrayEquals(intArrayOf(10, 32, 760, 300), GpuFrameGeometry.scissor(800, 352, 10, 20, 30, 32))
    }

    @Test
    fun latestFrameCounterKeepsOnlyNewest() {
        val c = LatestFrameCounter()
        repeat(3) { c.onFrameAvailable() }
        assertEquals(3, c.take())
        c.latched(3, true)
        assertEquals(2, c.drainDropped())
        assertEquals(0, c.take())
        c.latched(0, true)
        assertEquals(0, c.drainDropped())
        c.onFrameAvailable()
        assertEquals(1, c.take())
        c.latched(1, true)
        assertEquals(0, c.drainDropped())
        assertEquals(2, c.drainLatched())
        assertEquals(0, c.drainLatched())
        assertEquals(2, c.totalLatched())
    }

    @Test
    fun lateCallbackWithSameTimestampIsNotANewPicture() {
        val c = LatestFrameCounter()
        c.onFrameAvailable()
        c.latched(c.take(), false)
        assertEquals(0, c.drainLatched())
        assertEquals(0, c.drainDropped())
        assertEquals(0, c.totalLatched())
    }

    @Test
    fun replacedFrameCountTracksUnsubmittedFreshPicturesAcrossWindows() {
        val c = LatestFrameCounter()
        c.onFrameAvailable()
        c.latched(c.take(), true) // The first window ends while this picture is still pending.
        assertEquals(1, c.drainLatched())
        assertEquals(0, c.drainReplaced())

        c.onFrameAvailable()
        c.latched(c.take(), true) // This picture truly replaces the still-pending first picture.
        assertEquals(1, c.drainLatched())
        assertEquals(1, c.drainReplaced())

        c.submitted(true) // Only the newest pending picture is sent to the encoder.
        assertEquals(0, c.drainReplaced())
        assertEquals(1, c.totalReplaced())
    }

    @Test
    fun replacedFrameCountTracksSeveralPicturesBeforeTheLatestSubmission() {
        val c = LatestFrameCounter()
        c.onFrameAvailable(); c.latched(c.take(), true) // A is pending.
        c.onFrameAvailable(); c.latched(c.take(), true) // B replaces A.
        c.onFrameAvailable(); c.latched(c.take(), true) // C replaces B.
        assertEquals(2, c.totalReplaced())
        assertEquals(2, c.drainReplaced())

        c.submitted(true) // C is submitted; it is not counted as replaced.
        c.onFrameAvailable(); c.latched(c.take(), true) // D is now pending, not replacing C.
        assertEquals(2, c.totalReplaced())
        assertEquals(0, c.drainReplaced())
    }

    @Test
    fun repeatedTimestampDoesNotReplacePendingFreshPicture() {
        val c = LatestFrameCounter()
        c.onFrameAvailable()
        c.latched(c.take(), true)
        c.onFrameAvailable()
        c.latched(c.take(), false)
        assertEquals(0, c.drainReplaced())
        c.submitted(true)
        assertEquals(0, c.totalReplaced())
    }

    @Test
    fun bridgeNotifiesAttachAndDetach() {
        val events = mutableListOf<String?>()
        val bridge = GpuDecodeBridge<String> { events += it }
        bridge.attach("s1")
        assertEquals("s1", bridge.surface)
        bridge.detach("s1")
        assertNull(bridge.surface)
        assertEquals(listOf("s1", null), events)
    }

    @Test
    fun bridgeIgnoresStaleDetach() {
        val events = mutableListOf<String?>()
        val bridge = GpuDecodeBridge<String> { events += it }
        bridge.attach("s1")
        bridge.attach("s2")
        bridge.detach("s1")
        assertEquals("s2", bridge.surface)
        assertEquals(listOf("s1", "s2"), events)
    }

    @Test
    fun bridgeReportsDecoderFailureOnceForCurrentSurface() {
        val bridge = GpuDecodeBridge<String> { }
        bridge.attach("s1")
        assertTrue(bridge.reportFailure("s1", "configure failed"))
        assertEquals("configure failed", bridge.takeFailure())
        assertNull(bridge.takeFailure())
    }

    @Test
    fun bridgeDropsFailureForWithdrawnSurface() {
        val bridge = GpuDecodeBridge<String> { }
        bridge.attach("s1")
        bridge.detach("s1")
        assertFalse(bridge.reportFailure("s1", "late"))
        assertNull(bridge.takeFailure())
    }

    @Test
    fun attachingNewSurfaceClearsOldFailure() {
        val bridge = GpuDecodeBridge<String> { }
        bridge.attach("s1")
        bridge.reportFailure("s1", "old")
        bridge.attach("s2")
        assertNull(bridge.takeFailure())
    }

    @Test
    fun newPictureCountFollowsSubmissionsNotLatches() {
        val c = LatestFrameCounter()
        repeat(600) { c.onFrameAvailable(); c.latched(c.take(), true) }
        repeat(304) { c.submitted(true) }
        repeat(50) { c.submitted(false) }
        assertEquals(600, c.totalLatched())
        assertEquals(304, c.totalSubmitted())
        assertEquals(304, c.drainSubmitted())
        assertEquals(0, c.drainSubmitted())
        assertEquals(304, c.totalSubmitted())
    }
}
