package com.example.carwithin

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarLifeAudioTest {
    @Test fun diagnosticsIncludeInputAndOutputAfterPlaybackAndClose() {
        val audio = CarLifeAudio(null, navigation = false, qj450 = true)
        try {
            audio.configure(16000, 1, 16)
            audio.accept(ByteArray(4800), false)
            val track = field(field(audio, "track"), "track") as android.media.AudioTrack
            awaitCondition { track.playbackHeadPosition >= 2400 }
            audio.close()
            val text = audio.javaClass.getDeclaredMethod("drainTimings").invoke(audio) as String
            org.junit.Assert.assertTrue(text, text.contains("输入1包/4800字节"))
            org.junit.Assert.assertTrue(text, text.contains("16000 Hz/1声道/用途1"))
            org.junit.Assert.assertTrue(text, text.contains("输出设备="))
            org.junit.Assert.assertTrue(text, text.contains("队列丢弃0包"))
        } finally { audio.close() }
    }

    @Test fun musicPrimesSmallPacketsAndRebuffersAfterInputStops() {
        val audio = CarLifeAudio(null, navigation = false, qj450 = true)
        try {
            audio.configure(16000, 1, 16)
            audio.accept(ByteArray(320), false)
            val player = field(audio, "track")
            val track = field(player, "track") as android.media.AudioTrack
            Thread.sleep(40)
            assertEquals("music started before its prebuffer", android.media.AudioTrack.PLAYSTATE_STOPPED, track.playState)
            awaitCondition { track.playbackHeadPosition >= 160 }
            awaitCondition { track.playState == android.media.AudioTrack.PLAYSTATE_STOPPED }
            audio.accept(ByteArray(320), false)
            Thread.sleep(40)
            assertEquals("music resumed without priming", android.media.AudioTrack.PLAYSTATE_STOPPED, track.playState)
            audio.accept(ByteArray(4480), false)
            awaitCondition { track.playbackHeadPosition >= 2400 }
            org.junit.Assert.assertSame(player, field(audio, "track"))
        } finally { audio.close() }
    }

    @Test fun largeMusicPacketDoesNotBlockBeforePlaybackStarts() {
        val audio = CarLifeAudio(null, navigation = false, qj450 = true)
        try {
            audio.configure(16000, 1, 16)
            audio.accept(ByteArray(64000), false)
            val player = field(audio, "track")
            val track = field(player, "track") as android.media.AudioTrack
            awaitCondition { track.playbackHeadPosition >= 32000 }
        } finally { audio.close() }
    }

    @Test fun pauseCancelsMusicWhileWaitingForItsPrebuffer() {
        val audio = CarLifeAudio(null, navigation = false, qj450 = true)
        try {
            audio.configure(16000, 1, 16)
            audio.accept(ByteArray(320), false)
            val worker = field(field(audio, "track"), "worker") as Thread
            audio.pause()
            worker.join(1000)
            org.junit.Assert.assertFalse(worker.isAlive)
        } finally { audio.close() }
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val until = android.os.SystemClock.elapsedRealtime() + 4000
        while (!condition() && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(5)
        org.junit.Assert.assertTrue("audio condition timed out", condition())
    }

    @Test fun repeatedFormatBeforeNextPacketPreservesFinishingPrompt() {
        val audio = CarLifeAudio(null, navigation = true, qj450 = true)
        try {
            audio.configure(16000, 1, 16)
            audio.accept(ByteArray(64000), false)
            val first = field(audio, "track")
            val worker = field(first, "worker") as Thread
            audio.endPrompt()
            audio.configure(16000, 1, 16)
            audio.configure(16000, 1, 16)
            org.junit.Assert.assertTrue("previous prompt was cancelled by a repeated format", worker.isAlive)
            org.junit.Assert.assertEquals(false, field(first, "closed"))
            audio.accept(ByteArray(2560), false)
            val second = field(audio, "track")
            audio.endPrompt()
            worker.join(5000)
            (field(second, "worker") as Thread).join(3000)
            org.junit.Assert.assertTrue((field(first, "playedFrames") as Long) >= 32000L)
            org.junit.Assert.assertTrue((field(second, "playedFrames") as Long) >= 1280L)
        } finally { audio.close() }
    }

    @Test fun routeRefreshReachesActiveAndFinishingPlayers() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(android.media.AudioManager::class.java)
        val speaker = manager.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            .first { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        var device: android.media.AudioDeviceInfo? = speaker
        val audio = CarLifeAudio(null, navigation = true, physicalOutput = { device }, qj450 = true)
        try {
            val players = List(2) { index ->
                audio.configure(16000, 1, 16)
                audio.accept(ByteArray(64000), false)
                val player = field(audio, "track")
                if (index == 0) audio.endPrompt()
                player
            }
            players.forEach { assertEquals(speaker.id, (field(it, "track") as android.media.AudioTrack).preferredDevice?.id) }
            device = null
            audio.refreshRoute()
            players.forEach { assertNull((field(it, "track") as android.media.AudioTrack).preferredDevice) }
            device = speaker
            audio.refreshRoute()
            players.forEach { assertEquals(speaker.id, (field(it, "track") as android.media.AudioTrack).preferredDevice?.id) }
        } finally { audio.close() }
        audio.refreshRoute()
    }

    @Test fun pauseCancelsPlayingAndQueuedPrompts() {
        val audio = CarLifeAudio(null, navigation = true, qj450 = true)
        try {
            val workers = List(2) {
                audio.configure(16000, 1, 16)
                audio.accept(ByteArray(64000), false)
                val worker = field(field(audio, "track"), "worker") as Thread
                audio.endPrompt()
                worker
            }
            Thread.sleep(100)
            audio.pause()
            workers.forEach { it.join(1000) }
            org.junit.Assert.assertTrue(workers.none { it.isAlive })
        } finally { audio.close() }
    }

    private fun field(value: Any, key: String): Any =
        checkNotNull(value.javaClass.getDeclaredField(key).apply { isAccessible = true }.get(value))

    @Test fun backToBackShortPromptsFinishInOrder() {
        val audio = CarLifeAudio(null, navigation = true, qj450 = true)
        try {
            val players = List(2) {
                audio.configure(16000, 1, 16)
                audio.accept(ByteArray(2560), false)
                val player = field(audio, "track")
                audio.endPrompt()
                player
            }
            val workers = players.map { field(it, "worker") as Thread }
            val second = field(players.last(), "track") as android.media.AudioTrack
            val deadline = android.os.SystemClock.elapsedRealtime() + 3000
            while (workers.first().isAlive && android.os.SystemClock.elapsedRealtime() < deadline) {
                val playing = second.playState == android.media.AudioTrack.PLAYSTATE_PLAYING
                org.junit.Assert.assertFalse("prompts overlapped", playing && workers.first().isAlive)
                workers.first().join(5)
            }
            workers.forEach { it.join(3000) }
            org.junit.Assert.assertTrue(workers.none { it.isAlive })
            // A marker listener may be dispatched after AudioTrack.release() has removed it.
            players.forEach {
                val frames = field(it, "playedFrames") as Long
                org.junit.Assert.assertTrue("only $frames of 1280 frames played", frames >= 1280L)
            }
        } finally { audio.close() }
    }

    @Test fun singlePacketNavigationStartsAndEndMarkerReleasesWorker() {
        val audio = CarLifeAudio(null, navigation = true, qj450 = true)
        try {
            audio.configure(16000, 1, 16)
            audio.accept(ByteArray(2560), false)
            val player = field(audio, "track")
            val track = field(player, "track") as android.media.AudioTrack
            val worker = field(player, "worker") as Thread
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                val until = android.os.SystemClock.elapsedRealtime() + 1500
                while (track.playbackHeadPosition == 0 && android.os.SystemClock.elapsedRealtime() < until)
                    Thread.sleep(10)
                org.junit.Assert.assertTrue("short prompt did not advance", track.playbackHeadPosition > 0)
            }
            audio.endPrompt()
            worker.join(1500)
            org.junit.Assert.assertFalse(worker.isAlive)
            org.junit.Assert.assertTrue((field(player, "playedFrames") as Long) >= 1280L)
        } finally { audio.close() }
    }

    @Test fun deadPlayerRebuiltAndValidRepeatedFormatReused() {
        val audio = CarLifeAudio(null, navigation = false, qj450 = true)
        val frame = ByteArray(4096)
        try {
            audio.configure(44100, 2, 16)
            repeat(10) { audio.accept(frame, false) }
            val first = field(audio, "track")
            audio.configure(44100, 2, 16)
            org.junit.Assert.assertSame(first, field(audio, "track"))
            val worker = field(first, "worker") as Thread
            worker.interrupt()
            worker.join(1500)
            org.junit.Assert.assertFalse(worker.isAlive)
            audio.accept(frame, false)
            val second = field(audio, "track")
            org.junit.Assert.assertNotSame(first, second)
            audio.pause()
            audio.accept(frame, false)
            org.junit.Assert.assertNotSame(second, field(audio, "track"))
        } finally { audio.close() }
    }

    @Test
    fun invalidFormatDiscardsPcmUntilValidFormatRecovers() {
        val browser = BrowserAudioFeed()
        val packets = browser.join()
        val audio = CarLifeAudio(browser, navigation = false)

        try {
            val pcm = byteArrayOf(1, 2, 3, 4)
            audio.configure(44100, 2, 16)
            audio.accept(pcm, aac = false)
            assertEquals(44100, ByteBuffer.wrap(checkNotNull(packets.poll())).int)

            audio.configure(44100, 2, 8)
            audio.accept(pcm, aac = false)
            assertNull("Invalid configuration must discard PCM", packets.poll())

            audio.configure(16000, 1, 16)
            audio.accept(pcm, aac = false)
            val packet = ByteBuffer.wrap(checkNotNull(packets.poll()))
            assertEquals(16000, packet.int)
            assertEquals(1, packet.int)
            assertEquals(pcm.size, packet.int)
            assertArrayEquals(pcm, ByteArray(packet.remaining()).also { packet.get(it) })
        } finally {
            audio.close()
            browser.leave(packets)
        }
    }
}
