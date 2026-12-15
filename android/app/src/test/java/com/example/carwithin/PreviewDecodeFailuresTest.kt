package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewDecodeFailuresTest {
    @Test
    fun threeConsecutiveFailuresDisablePreviewDecoding() {
        val f = PreviewDecodeFailures()
        assertFalse(f.onFailure())
        assertFalse(f.onFailure())
        assertTrue(f.onFailure())
        assertTrue(f.disabled)
        assertEquals(3, f.consecutive)
    }

    @Test
    fun successClearsTheCountAndNewSurfaceReenables() {
        val f = PreviewDecodeFailures()
        f.onFailure(); f.onFailure(); f.onSuccess()
        assertFalse(f.onFailure())
        f.onFailure(); f.onFailure()
        assertTrue(f.disabled)
        f.onSurfaceChanged(hasSurface = true)
        assertFalse(f.disabled)
    }

    @Test
    fun removingTheSurfaceKeepsPreviewDisabledUntilANewSurfaceArrives() {
        val f = PreviewDecodeFailures()
        repeat(3) { f.onFailure() }
        assertFalse(f.onSurfaceChanged(hasSurface = false))
        assertTrue(f.disabled)
        assertTrue(f.onSurfaceChanged(hasSurface = true))
        assertFalse(f.disabled)
        assertFalse(f.onSurfaceChanged(hasSurface = true))
    }
}
