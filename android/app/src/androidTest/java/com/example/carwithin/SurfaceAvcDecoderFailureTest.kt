package com.example.carwithin

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import org.junit.Assert.*
import org.junit.Test

class SurfaceAvcDecoderFailureTest {
    @Test fun successfulInputFollowedByRepeatedDrainFailureDisablesPreview() {
        val frame = encodedKeyFrame()
        var reads = 0
        val decoder = SurfaceAvcDecoder(Handler(Looper.getMainLooper())) { _, _ ->
            reads++
            if (reads % 2 == 0) throw IllegalStateException("injected output drain failure")
            MediaCodec.INFO_TRY_AGAIN_LATER
        }
        SurfaceTexture(false).apply { setDefaultBufferSize(64, 64) }.let { texture ->
            val surface = Surface(texture)
            try {
                decoder.attach(surface)
                repeat(3) { index ->
                    val error = feed(decoder, frame, index)
                    assertNotNull(error)
                    assertTrue(error!!, error.contains("连续第 ${index + 1} 次"))
                }
                assertFalse(decoder.needsKeyFrame)
                assertNull(feed(decoder, frame, 4))
                assertEquals(6, reads)
                assertFalse(decoder.attach(null))
                assertTrue(decoder.attach(surface))
                assertTrue(decoder.needsKeyFrame)
            } finally { decoder.closeCodec(); surface.release(); texture.release() }
        }
    }

    @Test fun delayedHealthyOutputResetsFailuresOnlyAfterARealFrame() {
        val frame = encodedKeyFrame()
        var failFirst = true
        var holdOutput = true
        val decoder = SurfaceAvcDecoder(Handler(Looper.getMainLooper())) { codec, info ->
            if (failFirst) { failFirst = false; throw IllegalStateException("first controlled failure") }
            if (holdOutput) MediaCodec.INFO_TRY_AGAIN_LATER else codec.dequeueOutputBuffer(info, 0)
        }
        val texture = SurfaceTexture(false).apply { setDefaultBufferSize(64, 64) }
        val surface = Surface(texture)
        try {
            decoder.attach(surface)
            assertNotNull(feed(decoder, frame, 0))
            assertNull(feed(decoder, frame, 1))
            assertFalse(decoder.needsKeyFrame)
            holdOutput = false
            val until = SystemClock.elapsedRealtime() + 3000
            while (decoder.framesRendered == 0L && SystemClock.elapsedRealtime() < until) {
                assertNull(feed(decoder, frame, 2))
                Thread.sleep(30)
            }
            assertTrue("healthy codec never rendered", decoder.framesRendered > 0)
            failFirst = true
            val error = feed(decoder, frame, 3)!!
            assertTrue(error, error.contains("连续第 1 次"))
        } finally { decoder.closeCodec(); surface.release(); texture.release() }
    }

    private fun feed(decoder: SurfaceAvcDecoder, frame: ByteArray, index: Int): String? =
        decoder.feed(frame, true, Avc.parameterSet(frame, 7), Avc.parameterSet(frame, 8), index * 50_000L, 64, 64)

    private fun encodedKeyFrame(): ByteArray {
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 64, 64).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 100_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 20)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            var config = byteArrayOf()
            val info = MediaCodec.BufferInfo()
            val until = SystemClock.elapsedRealtime() + 4000
            while (SystemClock.elapsedRealtime() < until) {
                val input = encoder.dequeueInputBuffer(50_000)
                if (input >= 0) {
                    val buffer = encoder.getInputBuffer(input)!!
                    buffer.clear()
                    buffer.put(ByteArray(64 * 64) { 80 })
                    buffer.put(ByteArray(64 * 64 / 2) { 128.toByte() })
                    encoder.queueInputBuffer(input, 0, 64 * 64 * 3 / 2, SystemClock.elapsedRealtimeNanos() / 1000, 0)
                }
                var slot = encoder.dequeueOutputBuffer(info, 50_000)
                while (slot >= 0) {
                    val bytes = Avc.annexB(Avc.bytes(encoder.getOutputBuffer(slot)!!))
                    encoder.releaseOutputBuffer(slot, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) config = bytes
                    else if (Avc.hasNal(bytes, 5)) return config + bytes
                    slot = encoder.dequeueOutputBuffer(info, 0)
                }
            }
            error("encoder did not return an IDR")
        } finally { runCatching { encoder.stop() }; encoder.release() }
    }
}
