package com.example.carwithin.vendor.media

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class QjBitmapRowsTest {
    private val rows = QjBitmapRows()

    @Test fun halveOnlyWhenBothDimensionsCoverNegotiatedCanvasAndCropIsAligned() {
        val target = H264Decoder.BitmapTarget(800, 352)
        assertTrue(target.canHalve(0, 0, 1920, 848))
        assertTrue(target.canHalve(0, 0, 1600, 704))
        assertFalse(target.canHalve(0, 0, 1280, 560))
        assertFalse(target.canHalve(0, 0, 1920, 702))
        assertFalse(target.canHalve(1, 0, 1920, 848))
        assertFalse(target.canHalve(0, 0, 1920, 847))
        assertFalse(H264Decoder.BitmapTarget(800, 400).canHalve(0, 0, 1600, 704))
    }

    @Test fun everySinglePixelStrokeSurvivesTwoByTwoFilter() {
        val uv = ByteBuffer.wrap(ByteArray(4) { 128.toByte() })
        for (horizontal in listOf(true, false)) for (position in 0..3) {
            val y = ByteBuffer.wrap(ByteArray(16) { index ->
                val axis = if (horizontal) index / 4 else index % 4
                if (axis == position) 235.toByte() else 16
            })
            val colors = IntArray(4)
            val brightness = rows.convert(y, 4, 1, uv, 2, 1, uv, 2, 1, 0, 0, 4, 4, colors, true)
            assertEquals(70, brightness)
            for (index in colors.indices) {
                val axis = if (horizontal) index / 2 else index % 2
                val level = colors[index] and 255
                if (axis == position / 2) assertTrue(level in 126..129) else assertEquals(0, level)
            }
        }
    }

    @Test fun oddCropAndTightInterleavedLastRow() {
        val y = ByteBuffer.wrap(ByteArray(12) { 128.toByte() })
        val u = ByteBuffer.wrap(byteArrayOf(80, 0, -36, 0, 80))
        val v = ByteBuffer.wrap(byteArrayOf(-36, 0, 80, 0, -36))
        val colors = IntArray(4)
        assertEquals(128, rows.convert(y, 6, 1, u, 6, 2, v, 6, 2, 1, 1, 4, 1, colors, false))
        assertEquals(listOf(true, false, false, true), colors.map { (it ushr 16 and 255) > (it and 255) })
        assertEquals(listOf(0, 0, 0), listOf(y.position(), u.position(), v.position()))
    }

    @Test fun differentRowStridesAndReusedBuffers() {
        val y = ByteBuffer.wrap(byteArrayOf(16, 16, 0, -21, -21))
        val uv = ByteBuffer.wrap(byteArrayOf(-128))
        val colors = IntArray(4)
        repeat(2) {
            assertEquals(125, rows.convert(y, 3, 1, uv, 2, 1, uv, 3, 1, 0, 0, 2, 2, colors, false))
            assertArrayEquals(intArrayOf(0xff000000.toInt(), 0xff000000.toInt(), -1, -1), colors)
        }
    }
}
