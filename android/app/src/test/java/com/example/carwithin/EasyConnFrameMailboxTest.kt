package com.example.carwithin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyConnFrameMailboxTest {
    @Test fun concurrentConsumerCannotChangeAnAlreadyCapturedOverflow() {
        val mailbox = EasyConnFrameMailbox()
        mailbox.offer(frame(0x65), true)
        repeat(10) { mailbox.offer(frame(0x41), false) }
        val event = mailbox.offer(frame(0x41), false, 0L)!!
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            executor.submit { repeat(100) { mailbox.takeEntry() } }.get(2, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(12, event.depth)
            assertEquals(60L, event.bytes)
            assertEquals(12, mailbox.droppedAfterOverflow())
        } finally { executor.shutdownNow() }
    }
    @Test fun overflowSnapshotCapturesQueueBeforeClearAndSurvivesLaterChanges() {
        val mailbox = EasyConnFrameMailbox()
        mailbox.offer(frame(0x65), true)
        repeat(10) { assertNull(mailbox.offer(frame(0x41), false, 0L)) }
        val event = mailbox.offer(frame(0x41), false, 0L)!!
        assertEquals(12, event.depth)
        assertEquals(60L, event.bytes)
        assertTrue(event.oldestAgeNs >= 0)
        assertFalse(event.waitingForKeyFrame)
        assertEquals(1, event.sequence)
        assertEquals(0, mailbox.pendingFrames())
        mailbox.offer(frame(0x65), true)
        repeat(10) { mailbox.offer(frame(0x41), false) }
        val next = mailbox.offer(frame(0x41), false, 0L)!!
        assertEquals(2, next.sequence)
        assertEquals(12, event.depth)
        assertTrue(mailbox.takeKeyFrameRequest())
    }
    private fun frame(tag: Int) = byteArrayOf(0, 0, 0, 1, tag.toByte())

    @Test
    fun deltaFramesAreNotReleasedBeforeFirstKeyFrame() {
        val mailbox = EasyConnFrameMailbox()
        mailbox.offer(frame(0x41), false)
        assertNull(mailbox.take())
        assertEquals(1, mailbox.droppedBeforeKey())
    }

    @Test
    fun pendingKeyFrameIsNotOverwrittenByFollowingDeltaFrame() {
        val mailbox = EasyConnFrameMailbox()
        val idr = frame(0x65)
        val delta = frame(0x41)

        mailbox.offer(idr, true)
        mailbox.offer(delta, false)

        assertArrayEquals("A pending IDR must survive later delta frames", idr, mailbox.take())
        assertArrayEquals(delta, mailbox.take())
        assertNull(mailbox.take())
    }

    /** Regression: 2026-12-11 logs showed ~28% of P frames overwritten, which corrupts every later frame until the next IDR. */
    @Test
    fun consecutiveDeltaFramesAreAllDeliveredInOrder() {
        val mailbox = EasyConnFrameMailbox()
        val key = frame(0x65)
        val first = frame(0x41)
        val second = frame(0x42)
        val third = frame(0x43)

        mailbox.offer(key, true)
        assertArrayEquals(key, mailbox.take())
        mailbox.offer(first, false)
        mailbox.offer(second, false)
        mailbox.offer(third, false)

        assertArrayEquals(first, mailbox.take())
        assertArrayEquals(second, mailbox.take())
        assertArrayEquals(third, mailbox.take())
        assertNull(mailbox.take())
        assertEquals(0, mailbox.droppedFrames())
    }

    /** Regression: an older pending delta must never be sent after a newer IDR (reference order would be broken). */
    @Test
    fun newKeyFrameDiscardsOlderPendingFramesAndNothingOlderFollowsIt() {
        val mailbox = EasyConnFrameMailbox()
        mailbox.offer(frame(0x65), true)
        mailbox.offer(frame(0x41), false)
        val newer = frame(0x66)
        mailbox.offer(newer, true)

        assertArrayEquals(newer, mailbox.take())
        assertNull(mailbox.take())
        assertEquals(2, mailbox.supersededByKey())
    }

    @Test
    fun overflowDropsWholeBacklogRequestsKeyFrameAndWaitsForIt() {
        val mailbox = EasyConnFrameMailbox()
        mailbox.offer(frame(0x65), true)
        for (i in 0 until EasyConnFrameMailbox.MAX_PENDING_FRAMES) mailbox.offer(frame(0x41), false)

        assertNull("Backlog over the limit is discarded as a whole", mailbox.take())
        assertEquals(1, mailbox.overflowResets())
        assertTrue(mailbox.takeKeyFrameRequest())
        assertFalse("The request is consumed once", mailbox.takeKeyFrameRequest())

        mailbox.offer(frame(0x42), false)
        assertNull("Deltas after an overflow are dropped until the next IDR", mailbox.take())

        val recovery = frame(0x67)
        mailbox.offer(recovery, true)
        val after = frame(0x43)
        mailbox.offer(after, false)
        assertArrayEquals(recovery, mailbox.take())
        assertArrayEquals(after, mailbox.take())
    }

    @Test
    fun entriesCarryTheirSourceArrivalTimeInOrder() {
        val mailbox = EasyConnFrameMailbox()
        val key = frame(0x65)
        val delta = frame(0x41)
        mailbox.offer(key, true, 1_000L)
        mailbox.offer(delta, false, 2_000L)

        val first = mailbox.takeEntry()!!
        assertArrayEquals(key, first.data)
        assertEquals(1_000L, first.sourceNs)
        assertTrue(first.offeredNs > 0)
        assertEquals(2_000L, mailbox.takeEntry()!!.sourceNs)
        assertNull(mailbox.takeEntry())
    }

    @Test
    fun statisticsSeparateKeyAndDeltaFrames() {
        val mailbox = EasyConnFrameMailbox()
        mailbox.offer(frame(0x65), true)
        mailbox.offer(frame(0x41), false)
        mailbox.offer(frame(0x42), false)

        assertEquals(1, mailbox.keyFramesOffered())
        assertEquals(2, mailbox.deltaFramesOffered())
        assertEquals(3, mailbox.maxPending())
    }
}
