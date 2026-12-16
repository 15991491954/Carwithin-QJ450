package com.example.carwithin

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

/** Used by one CarLife session. Call feed, attach and close under that session's lock. */
internal class SurfaceAvcDecoder(
    private val callbackHandler: Handler,
    private val readOutput: (MediaCodec, MediaCodec.BufferInfo) -> Int = { decoder, info -> decoder.dequeueOutputBuffer(info, 0) },
) {
    private var surface: Surface? = null
    private var codec: MediaCodec? = null
    @Volatile private var activeDecoder: MediaCodec? = null
    private val rendered = AtomicLong()
    private val failures = PreviewDecodeFailures()
    val framesRendered: Long get() = rendered.get()
    /** 停用后不再请求关键帧，避免每 3 秒重发 HU_VIDEO_START。 */
    val needsKeyFrame: Boolean get() = surface?.isValid == true && codec == null && !failures.disabled
    var dropped = 0L
        private set
    var width = 0
        private set
    var height = 0
        private set

    /** 返回 true 表示预览解码此前因连续失败已停用，这次换上了新 Surface 并恢复。传 null 只关闭解码器，不恢复。 */
    fun attach(next: Surface?): Boolean {
        if (next === surface) return false
        closeCodec()
        surface = next
        return failures.onSurfaceChanged(hasSurface = next != null)
    }

    /** 返回 null 表示正常。预览出错时只关闭预览解码器并返回错误说明，异常不向外传出，仪表输出不受影响。 */
    fun feed(data: ByteArray, key: Boolean, sps: ByteArray?, pps: ByteArray?, pts: Long, w: Int, h: Int): String? {
        if (failures.disabled) return null
        return try {
            feedOrThrow(data, key, sps, pps, pts, w, h)
            null
        } catch (failure: Exception) {
            val cleanupFailures = releaseCodec()
            val stopped = failures.onFailure()
            val cleanupDetail = cleanupFailures.takeIf { it.isNotEmpty() }
                ?.joinToString(prefix = "；预览解码器清理异常：") { it.toString() }
                .orEmpty()
            "$failure$cleanupDetail（连续第 ${failures.consecutive} 次" + (if (stopped) "，预览解码已停用，换新预览画面后恢复）" else "）")
        }
    }

    private fun feedOrThrow(data: ByteArray, key: Boolean, sps: ByteArray?, pps: ByteArray?, pts: Long, w: Int, h: Int) {
        val output = surface?.takeIf { it.isValid } ?: return
        if (codec == null) {
            if (!key || sps == null || pps == null) return
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                decoder.configure(format, output, null, 0)
                decoder.setOnFrameRenderedListener({ instance, _, _ ->
                    if (activeDecoder === instance) rendered.incrementAndGet()
                }, callbackHandler)
                decoder.start()
                codec = decoder
                activeDecoder = decoder
                width = w
                height = h
            } catch (failure: Exception) {
                cleanupPreviewCodec(stop = {}, release = { decoder.release() })
                    .filter { it !== failure }
                    .forEach(failure::addSuppressed)
                throw failure
            }
        }
        val decoder = checkNotNull(codec)
        drain(decoder)
        val index = decoder.dequeueInputBuffer(10_000)
        if (index < 0) {
            dropped++
            closeCodec()
            return
        }
        val buffer = checkNotNull(decoder.getInputBuffer(index))
        buffer.clear()
        check(buffer.remaining() >= data.size) { "CarLife 视频帧大于解码缓冲区" }
        buffer.put(data)
        decoder.queueInputBuffer(index, 0, data.size, pts, 0)
        drain(decoder)
    }

    private fun drain(decoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = readOutput(decoder, info)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                width = size(format, MediaFormat.KEY_WIDTH, "crop-left", "crop-right")
                height = size(format, MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom")
                continue
            }
            if (index < 0) return
            decoder.releaseOutputBuffer(index, info.size > 0)
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) failures.onSuccess()
        }
    }

    private fun size(format: MediaFormat, dimension: String, start: String, end: String): Int {
        if (!format.containsKey(end)) return format.getInteger(dimension)
        return format.getInteger(end) + 1 - if (format.containsKey(start)) format.getInteger(start) else 0
    }

    fun closeCodec() { releaseCodec() }

    private fun releaseCodec(): List<Throwable> {
        val decoder = codec ?: return emptyList()
        codec = null
        activeDecoder = null
        return cleanupPreviewCodec(stop = { decoder.stop() }, release = { decoder.release() })
    }
}
