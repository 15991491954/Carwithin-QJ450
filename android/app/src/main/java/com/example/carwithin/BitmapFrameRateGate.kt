package com.example.carwithin

/** Limits costly YUV-to-Bitmap conversion without dropping compressed decoder input frames. */
internal class BitmapFrameRateGate(maxFramesPerSecond: Int) {
    private val minimumIntervalUs: Long
    private var lastRenderedPtsUs = Long.MIN_VALUE

    init {
        require(maxFramesPerSecond in 1..60) { "FPS must be between 1 and 60" }
        minimumIntervalUs = 1_000_000L / maxFramesPerSecond
    }

    fun shouldRender(ptsUs: Long): Boolean = lastRenderedPtsUs == Long.MIN_VALUE ||
        (ptsUs > lastRenderedPtsUs && ptsUs - lastRenderedPtsUs >= minimumIntervalUs)

    fun rendered(ptsUs: Long) { lastRenderedPtsUs = ptsUs }
}
