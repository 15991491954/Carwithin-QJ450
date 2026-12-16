package com.example.carwithin.vendor.media

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class QjBitmapRowsTest {
    private val rows = QjBitmapRows()

    @Test fun oddCropAndTightInterleavedLastRow() {
        val y = ByteBuffer.wrap(ByteArray(12) { 128.toByte() })
        val u = ByteBuffer.wrap(byteArrayOf(80, 0, -36, 0, 80))
        val v = ByteBuffer.wrap(byteArrayOf(-36, 0, 80, 0, -36))
        val colors = IntArray(4)
        assertEquals(128, rows.convert(y, 6, 1, u, 6, 2, v, 6, 2, 1, 1, 4, 1, colors))
        assertEquals(listOf(true, false, false, true), colors.map { (it ushr 16 and 255) > (it and 255) })
        assertEquals(listOf(0, 0, 0), listOf(y.position(), u.position(), v.position()))
    }

    @Test fun differentRowStridesAndReusedBuffers() {
        val y = ByteBuffer.wrap(byteArrayOf(16, 16, 0, -21, -21))
        val uv = ByteBuffer.wrap(byteArrayOf(-128))
        val colors = IntArray(4)
        repeat(2) {
            assertEquals(125, rows.convert(y, 3, 1, uv, 2, 1, uv, 3, 1, 0, 0, 2, 2, colors))
            assertArrayEquals(intArrayOf(0xff000000.toInt(), 0xff000000.toInt(), -1, -1), colors)
        }
    }
}
