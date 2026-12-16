package com.example.carwithin

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/** Prefer a sole physical output. Multiple outputs follow the user's system route. */
internal fun qjPhysicalOutputIndex(outputTypes: List<Int>): Int? {
    val externalTypes = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY)
    val external = outputTypes.indices.filter { outputTypes[it] in externalTypes }
    return if (external.isEmpty()) outputTypes.indexOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).takeIf { it >= 0 }
        else external.singleOrNull()
}

internal class BrowserAudioFeed {
    private val listeners = mutableSetOf<ArrayBlockingQueue<ByteArray>>()

    @Synchronized fun join() = ArrayBlockingQueue<ByteArray>(12).also { listeners.add(it) }
    @Synchronized fun leave(queue: ArrayBlockingQueue<ByteArray>) { listeners.remove(queue) }

    @Synchronized
    fun send(rate: Int, channels: Int, pcm: ByteArray) {
        if (listeners.isEmpty()) return
        val packet = ByteBuffer.allocate(12 + pcm.size).putInt(rate).putInt(channels)
            .putInt(pcm.size).put(pcm).array()
        listeners.forEach { queue ->
            if (!queue.offer(packet)) {
                queue.poll()
                queue.offer(packet)
            }
        }
    }
}

internal class CarLifeAudio(
    private val browser: BrowserAudioFeed?,
    private val navigation: Boolean,
    private val excludeFromCapture: Boolean = false,
    private val physicalOutput: (() -> AudioDeviceInfo?)? = null,
    private val qj450: Boolean = false,
    private val phoneUsage: Int = if (navigation) AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        else AudioAttributes.USAGE_MEDIA,
) {
    private var rate = 0
    private var channels = 0
    private var track: PhoneAudioOutput? = null
    private val draining = ArrayDeque<PhoneAudioOutput>()
    private var codec: MediaCodec? = null
    private var closed = false
    private var reportedFailure = false
    private val stats = if (qj450) AudioPlaybackStats() else null

    @Synchronized
    fun configure(sampleRate: Int, channelConfig: Int, sampleFormat: Int) {
        if (closed) return
        val count = when (channelConfig) {
            1, AudioFormat.CHANNEL_OUT_MONO -> 1
            2, AudioFormat.CHANNEL_OUT_STEREO -> 2
            else -> 0
        }
        if (sampleRate !in rates || count == 0 || sampleFormat !in listOf(16, AudioFormat.ENCODING_PCM_16BIT)) {
            reset()
            Log.w("CarWithinAudio", "不支持的音频参数: ${sampleRate}/${channelConfig}/${sampleFormat}")
            return
        }
        if (qj450 && rate == sampleRate && channels == count && track?.isClosed != true) return
        if (rate != 0 || track != null || codec != null) reset()
        channels = count
        rate = sampleRate
        reportedFailure = false
        Log.i("CarWithinAudio", "CarLife ${if (navigation) "导航" else "媒体"}音频已协商: ${rate} Hz / ${channels} 声道")
    }

    @Synchronized
    fun accept(bytes: ByteArray, aac: Boolean) {
        if (closed || rate == 0 || bytes.isEmpty() || bytes.size > 65536) return
        stats?.input(android.os.SystemClock.elapsedRealtime(), bytes.size, aac)
        try {
            if (aac) decode(bytes) else play(bytes)
        } catch (failure: Exception) {
            stats?.failed()
            if (!reportedFailure) {
                Log.w("CarWithinAudio", "CarLife 音频播放失败", failure)
                reportedFailure = true
            }
        }
    }

    private fun decode(bytes: ByteArray) {
        val decoder = codec ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { next ->
            try {
                val index = rates.indexOf(rate)
                val config = byteArrayOf((16 or (index shr 1)).toByte(),
                    (((index and 1) shl 7) or (channels shl 3)).toByte())
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
                format.setInteger(MediaFormat.KEY_IS_ADTS, 1)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(config))
                next.configure(format, null, null, 0)
                next.start()
                codec = next
            } catch (failure: Exception) {
                next.release()
                throw failure
            }
        }
        val input = decoder.dequeueInputBuffer(5000)
        if (input >= 0) {
            val buffer = checkNotNull(decoder.getInputBuffer(input))
            buffer.clear()
            val size = if (bytes.size <= buffer.remaining()) bytes.size else 0
            if (size > 0) buffer.put(bytes)
            decoder.queueInputBuffer(input, 0, size, System.nanoTime() / 1000, 0)
        }
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                val outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (outputRate !in rates || outputChannels !in 1..2) return
                if (rate != outputRate || channels != outputChannels) {
                    track?.close()
                    track = null
                    rate = outputRate
                    channels = outputChannels
                }
                continue
            }
            if (index < 0) return
            try {
                decoder.getOutputBuffer(index)?.let { data ->
                    if (info.size > 0) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        play(ByteArray(info.size).also { data.get(it) })
                    }
                }
            } finally { decoder.releaseOutputBuffer(index, false) }
        }
    }

    private fun play(pcm: ByteArray) {
        if (pcm.size % (channels * 2) != 0) return
        if (browser != null) {
            browser.send(rate, channels, pcm)
            return
        }
        val player = track?.takeUnless { qj450 && it.isClosed } ?: createOutput().also { track = it }
        player.send(pcm)
    }

    private fun createOutput(): PhoneAudioOutput {
        draining.removeAll { it.isClosed }
        // Bound queued prompts if the phone sends directions faster than they can play.
        if (draining.size >= 4) draining.removeFirst().close()
        return PhoneAudioOutput(createTrack(), qj450, draining.lastOrNull(), prebuffer = qj450 && !navigation, stats = stats)
    }

    private fun createTrack(): AudioTrack {
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "不支持的输出格式" }
        val attributes = AudioAttributes.Builder().setUsage(phoneUsage)
        // CarWith captures the source mix. Keep our replay out of that same mix.
        if (excludeFromCapture && Build.VERSION.SDK_INT >= 29) {
            attributes.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }
        val output = AudioTrack.Builder()
            .setAudioAttributes(attributes.build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(mask).build())
            .setBufferSizeInBytes(if (qj450 && Build.VERSION.SDK_INT >= 31) maxOf(min * 3, rate * channels)
                else maxOf(min, rate * channels * 2 / 10))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        if (qj450 && Build.VERSION.SDK_INT >= 31) runCatching { output.setStartThresholdInFrames(1) }
        runCatching { physicalOutput?.invoke() }.getOrNull()?.let { device ->
            val accepted = runCatching { output.setPreferredDevice(device) }.getOrDefault(false)
            Log.i("CarWithinAudio", "本机音频输出偏好类型 ${device.type}，系统接受：$accepted")
        }
        stats?.output(output.sampleRate, output.channelCount, output.audioAttributes.usage, output.routedDevice?.type ?: -1)
        return output
    }

    @Synchronized
    fun refreshRoute() {
        if (closed) return
        val output = physicalOutput ?: return
        runCatching {
            val device = output()
            track?.route(device)
            draining.forEach { it.route(device) }
        }.onFailure { Log.w("CarWithinAudio", "刷新手机音频输出失败", it) }
    }

    @Synchronized
    fun endPrompt() {
        if (!qj450 || !navigation) return reset()
        stats?.endInput()
        track?.let {
            draining.addLast(it)
            it.finish()
        }
        track = null
        codec?.release()
        codec = null
        rate = 0
    }

    @Synchronized
    fun pause() {
        stats?.endInput()
        draining.forEach { it.close() }
        draining.clear()
        track?.close()
        track = null
    }

    @Synchronized
    fun reset() {
        pause()
        codec?.release()
        codec = null
        rate = 0
    }

    @Synchronized
    fun close() {
        closed = true
        reset()
    }

    fun drainTimings(): String = stats?.drain() ?: "未启用"

    private companion object {
        val rates = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}


/** AudioTrack backpressure stays off the CarLife socket thread. */
private class PhoneAudioOutput(
    private val track: AudioTrack,
    private val qj450: Boolean,
    previous: PhoneAudioOutput?,
    private val prebuffer: Boolean,
    private val stats: AudioPlaybackStats?,
) : AutoCloseable {
    private val queue = ArrayBlockingQueue<ByteArray>(if (qj450) 32 else 12)
    @Volatile private var closed = false
    @Volatile private var finishing = false
    private var playedFrames = 0L
    private var lastRoute = -1
    private var lastUnderruns = 0
    val isClosed get() = closed
    private val worker: Thread = Thread({ play(previous) }, "CarWithin phone audio").apply { start() }

    fun finish() {
        finishing = true
        queue.offer(ByteArray(0))
    }

    fun route(device: AudioDeviceInfo?) {
        if (!closed) runCatching { track.setPreferredDevice(device) }
    }

    fun send(pcm: ByteArray) {
        if (closed) return
        if (!queue.offer(pcm)) {
            if (queue.poll()?.isNotEmpty() == true) stats?.dropped()
            queue.offer(pcm)
        }
    }

    private fun play(previous: PhoneAudioOutput?) {
        try {
            if (qj450) runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
            previous?.worker?.join()
            if (closed) return
            if (prebuffer) {
                playMusic()
                return
            }
            track.play()
            var framesWritten = 0L
            while (!closed) {
                if (finishing && queue.isEmpty()) {
                    awaitPlayback(framesWritten)
                    return
                }
                val frame = queue.take()
                if (frame.isEmpty()) continue
                val written = write(frame)
                if (written < 0) return
                if (qj450) framesWritten += written / (track.channelCount * 2)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: IllegalStateException) {
            if (!closed) {
                stats?.failed()
                Log.w("CarWithinAudio", "手机音频输出异常", failure)
            }
        } finally {
            closed = true
            runCatching { recordUnderruns() }
            track.release()
        }
    }

    /** Prime music before playing. Navigation keeps its ordered playback-head drain. */
    private fun playMusic() {
        val frameBytes = track.channelCount * 2
        val capacity = track.bufferSizeInFrames * frameBytes
        val target = minOf(track.sampleRate * frameBytes * 150 / 1000, capacity / 2).coerceAtLeast(frameBytes)
        var buffered = 0
        var playing = false
        var framesWritten = 0L
        while (!closed) {
            val packet = when {
                playing -> queue.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS)
                buffered > 0 -> queue.poll(120, java.util.concurrent.TimeUnit.MILLISECONDS)
                else -> queue.take()
            }
            if (packet == null) {
                if (playing) {
                    val played = track.playbackHeadPosition.toLong() and 0xffffffffL
                    // Do not discard audio still buffered in the device when input becomes quiet.
                    if (played >= framesWritten) {
                        track.stop()
                        stats?.rebuffered()
                        playing = false
                        buffered = 0
                        framesWritten = 0
                    }
                } else if (buffered > 0) {
                    track.play()
                    playing = true
                }
                continue
            }
            if (packet.isEmpty()) continue
            // A stopped AudioTrack cannot consume a blocking write larger than its buffer.
            if (!playing && buffered + packet.size >= capacity) {
                track.play()
                playing = true
            }
            val written = write(packet)
            if (written < 0 || closed) return
            framesWritten += written / frameBytes
            if (!playing) {
                buffered += written
                if (buffered >= target) {
                    track.play()
                    playing = true
                }
            }
        }
    }

    private fun write(frame: ByteArray): Int {
        var written = 0
        while (!closed && written < frame.size) {
            val count = track.write(frame, written, frame.size - written, AudioTrack.WRITE_BLOCKING)
            if (count <= 0) {
                if (!closed) {
                    stats?.failed()
                    Log.w("CarWithinAudio", "手机 AudioTrack 写入失败: $count")
                }
                return -1
            }
            written += count
            if (!qj450) break
        }
        val route = track.routedDevice?.type ?: -1
        if (route != lastRoute) {
            lastRoute = route
            stats?.output(track.sampleRate, track.channelCount, track.audioAttributes.usage, route)
            Log.i("CarWithinAudio", "手机音频路由类型 $route，写入 $written / ${frame.size} 字节")
        }
        recordUnderruns()
        return written
    }

    private fun recordUnderruns() {
        if (stats == null) return
        val count = runCatching { track.underrunCount }.getOrNull() ?: return
        stats.underrun(count - lastUnderruns)
        lastUnderruns = count
    }

    // Wait only on the audio worker. Bound the wait if a disconnected device stops advancing.
    private fun awaitPlayback(framesWritten: Long) {
        if (framesWritten == 0L || closed) return
        if (Build.VERSION.SDK_INT < 31 && framesWritten < track.bufferSizeInFrames) {
            val padding = ByteArray((track.bufferSizeInFrames - framesWritten.toInt()) * track.channelCount * 2)
            track.write(padding, 0, padding.size, AudioTrack.WRITE_NON_BLOCKING)
        }
        val timeout = android.os.SystemClock.elapsedRealtime() + 1000L + 1000L * track.bufferSizeInFrames / track.sampleRate
        while (!closed) {
            playedFrames = track.playbackHeadPosition.toLong() and 0xffffffffL
            if (playedFrames >= framesWritten) return
            if (android.os.SystemClock.elapsedRealtime() >= timeout) {
                Log.w("CarWithinAudio", "导航语音播放超时，已播放 $playedFrames / $framesWritten 帧")
                return
            }
            Thread.sleep(10)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        // Pausing unblocks a pending blocking write before the worker releases the track.
        runCatching { track.pause() }
        worker.interrupt()
    }
}
