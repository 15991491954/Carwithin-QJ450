package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLocksTest {
    private class FakeHandle : LockHandle {
        var acquisitions = 0
        var releases = 0
        override fun acquire() { acquisitions++ }
        override fun release() { releases++ }
    }

    @Test
    fun acquireIsIdempotentWhileHeld() {
        val screen = FakeHandle()
        val wifi = FakeHandle()
        val locks = SessionLocks(screen, wifi)

        locks.acquire()
        locks.acquire()

        assertEquals(1, screen.acquisitions)
        assertEquals(1, wifi.acquisitions)
        assertTrue(locks.isHeld())
    }

    @Test
    fun releaseIsIdempotentAndAllowsReacquire() {
        val screen = FakeHandle()
        val wifi = FakeHandle()
        val locks = SessionLocks(screen, wifi)

        locks.acquire()
        locks.release()
        locks.release()

        assertEquals(1, screen.releases)
        assertEquals(1, wifi.releases)
        assertFalse(locks.isHeld())

        locks.acquire()
        assertEquals(2, screen.acquisitions)
        assertEquals(2, wifi.acquisitions)
    }

    @Test
    fun releaseBeforeAcquireDoesNotReleaseUnheldLocks() {
        val screen = FakeHandle()
        val wifi = FakeHandle()
        val locks = SessionLocks(screen, wifi)

        locks.release()

        assertEquals(0, screen.releases)
        assertEquals(0, wifi.releases)
    }
}
