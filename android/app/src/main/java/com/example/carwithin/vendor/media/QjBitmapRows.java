package com.example.carwithin.vendor.media;

import java.nio.ByteBuffer;

/** Reusable YUV_420_888 scanlines for one dashboard decoder. Adapted from CarWithin 765cde2. */
final class QjBitmapRows {
    private byte[] yRow = new byte[0];
    private byte[] nextRow = new byte[0];
    private byte[] uRow = new byte[0];
    private byte[] vRow = new byte[0];

    int convert(ByteBuffer y, int yStride, int yStep,
                ByteBuffer u, int uStride, int uStep,
                ByteBuffer v, int vStride, int vStep,
                int left, int top, int width, int height, int[] pixels, boolean halve) {
        // The last row may end at the last sample, with no trailing padding.
        int yBytes = (width - 1) * yStep + 1;
        int lastChroma = ((left & 1) + width - 1) >> 1;
        int uBytes = lastChroma * uStep + 1;
        int vBytes = lastChroma * vStep + 1;
        if (yRow.length < yBytes) yRow = new byte[yBytes];
        if (halve && nextRow.length < yBytes) nextRow = new byte[yBytes];
        if (uRow.length < uBytes) uRow = new byte[uBytes];
        if (vRow.length < vBytes) vRow = new byte[vBytes];
        ByteBuffer luma = y.duplicate();
        ByteBuffer blue = u.duplicate();
        ByteBuffer red = v.duplicate();
        int previousChromaRow = -1;
        long sum = 0;
        int index = 0;
        int step = halve ? 2 : 1;
        for (int row = top; row < top + height; row += step) {
            luma.position(row * yStride + left * yStep);
            luma.get(yRow, 0, yBytes);
            if (halve) {
                luma.position((row + 1) * yStride + left * yStep);
                luma.get(nextRow, 0, yBytes);
            }
            int chromaRow = row >> 1;
            if (chromaRow != previousChromaRow) {
                blue.position(chromaRow * uStride + (left >> 1) * uStep);
                red.position(chromaRow * vStride + (left >> 1) * vStep);
                blue.get(uRow, 0, uBytes);
                red.get(vRow, 0, vBytes);
                previousChromaRow = chromaRow;
            }
            for (int x = 0; x < width; x += step) {
                int offset = x * yStep;
                int brightness = yRow[offset] & 255;
                if (halve) {
                    // All four luma samples share the same chroma in an aligned YUV 4:2:0 block.
                    brightness += (yRow[offset + yStep] & 255) + (nextRow[offset] & 255)
                            + (nextRow[offset + yStep] & 255);
                }
                int chroma = ((left & 1) + x) >> 1;
                sum += brightness;
                if (halve) brightness = (brightness + 2) >> 2;
                pixels[index++] = H264Decoder.yuv2rgb(brightness, uRow[chroma * uStep] & 255, vRow[chroma * vStep] & 255);
            }
        }
        return (int) (sum / ((long) width * height));
    }
}
