package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceAvcDecoderCleanupTest {
    @Test
    fun cleanupAttemptsReleaseEvenWhenStopFailsAndReturnsBothErrors() {
        val stopError = IllegalStateException("stop failed")
        val releaseError = IllegalStateException("release failed")
        var releaseAttempted = false
        val errors = cleanupPreviewCodec(
            stop = { throw stopError },
            release = { releaseAttempted = true; throw releaseError },
        )
        assertTrue(releaseAttempted)
        assertEquals(2, errors.size)
        assertSame(stopError, errors[0])
        assertSame(releaseError, errors[1])
    }

    @Test
    fun cleanupDoesNotThrowWhenBothCodecOperationsFail() {
        val errors = cleanupPreviewCodec(
            stop = { throw IllegalStateException("stop failed") },
            release = { throw IllegalStateException("release failed") },
        )
        assertEquals(2, errors.size)
    }
}
