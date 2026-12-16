package com.example.carwithin.vendor.media

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class QjBitmapRowsTest {
    private val rows = QjBitmapRows()

    @Test fun rowSamplingMatchesOriginalPixelsAcrossCropsAndPlaneLayouts() {
        val random = java.util.Random(450)
        repeat(200) {
            val left = random.nextInt(4)
            val top = random.nextInt(4)
            val width = 1 + random.nextInt(12)
            val height = 1 + random.nextInt(10)
            val yStep = 1 + random.nextInt(2)
            val uStep = 1 + random.nextInt(2)
            val vStep = 1 + random.nextInt(2)
            val yStride = (left + width) * yStep + random.nextInt(4)
            val chromaWidth = (left + width + 1) / 2
            val uStride = chromaWidth * uStep + random.nextInt(4)
            val vStride = chromaWidth * vStep + random.nextInt(4)
            fun plane(stride: Int, step: Int, x: Int, y: Int): ByteBuffer {
                val bytes = ByteArray(y * stride + x * step + 1)
                random.nextBytes(bytes)
                return ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); rewind() }
            }
            val y = plane(yStride, yStep, left + width - 1, top + height - 1)
            val u = plane(uStride, uStep, (left + width - 1) / 2, (top + height - 1) / 2)
            val v = plane(vStride, vStep, (left + width - 1) / 2, (top + height - 1) / 2)
            val colors = IntArray(width * height)
            val brightness = rows.convert(y, yStride, yStep, u, uStride, uStep, v, vStride, vStep,
                left, top, width, height, colors, false)
            var sum = 0L
            val expected = IntArray(width * height) { index ->
                val sourceX = left + index % width
                val sourceY = top + index / width
                val luma = y.get(sourceY * yStride + sourceX * yStep).toInt() and 255
                sum += luma
                H264Decoder.yuv2rgb(luma,
                    u.get(sourceY / 2 * uStride + sourceX / 2 * uStep).toInt() and 255,
                    v.get(sourceY / 2 * vStride + sourceX / 2 * vStep).toInt() and 255)
            }
            assertArrayEquals(expected, colors)
            assertEquals((sum / colors.size).toInt(), brightness)
            assertEquals(listOf(0, 0, 0), listOf(y.position(), u.position(), v.position()))
        }
    }

    @Test fun halvedAlignedCropUsesAllFourLumaSamplesAndMatchingChroma() {
        val y = ByteBuffer.wrap(ByteArray(48) { (16 + it * 4).toByte() })
        val u = ByteBuffer.wrap(ByteArray(11) { (64 + it * 7).toByte() })
        val v = ByteBuffer.wrap(ByteArray(11) { (180 - it * 5).toByte() })
        val colors = IntArray(4)
        rows.convert(y, 8, 1, u, 4, 1, v, 4, 1, 2, 2, 4, 4, colors, true)
        val expected = IntArray(4) { index ->
            val x = 2 + index % 2 * 2
            val row = 2 + index / 2 * 2
            val luma = ((y.get(row * 8 + x).toInt() and 255) +
                (y.get(row * 8 + x + 1).toInt() and 255) +
                (y.get((row + 1) * 8 + x).toInt() and 255) +
                (y.get((row + 1) * 8 + x + 1).toInt() and 255) + 2) / 4
            H264Decoder.yuv2rgb(luma, u.get(row / 2 * 4 + x / 2).toInt() and 255,
                v.get(row / 2 * 4 + x / 2).toInt() and 255)
        }
        assertArrayEquals(expected, colors)
    }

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
