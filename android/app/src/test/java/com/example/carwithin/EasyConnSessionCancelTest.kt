package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyConnSessionCancelTest {
    @Test
    fun aCancelledSessionStopsWaitingForItsSixtySecondDeadline() {
        assertTrue(TailingConnection.shouldAbortSessionWait(false, true))
    }

    @Test
    fun aClosedSessionAlsoStopsWaiting() {
        assertTrue(TailingConnection.shouldAbortSessionWait(true, false))
    }

    @Test
    fun anActiveSessionKeepsWaiting() {
        assertFalse(TailingConnection.shouldAbortSessionWait(false, false))
    }
}
