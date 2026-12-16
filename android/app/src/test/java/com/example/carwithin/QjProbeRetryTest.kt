package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class QjProbeRetryTest {
    @Test fun retryIsSpacedAndNeverExtendsTheDeadline() {
        val retry = QjProbeRetry(1000)
        assertFalse(retry.shouldProbe(2999))
        assertTrue(retry.shouldProbe(3000))
        retry.attempted(3000)
        assertFalse(retry.shouldProbe(4999))
        assertTrue(retry.shouldProbe(5000))
        assertFalse(retry.shouldProbe(61000))
    }
    @Test fun acceptedWakeOrAnyCallbackSuppressesFutureProbes() {
        val retry = QjProbeRetry(0)
        retry.progress()
        assertFalse(retry.shouldProbe(2000))
        assertFalse(retry.shouldProbe(40000))
    }
}
