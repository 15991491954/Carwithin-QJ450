package com.example.carwithin.vendor.media;

import java.nio.ByteBuffer;

/** Reusable YUV_420_888 scanlines for one dashboard decoder. Adapted from CarWithin 765cde2. */
final class QjBitmapRows {
    private byte[] yRow = new byte[0];
    private byte[] uRow = new byte[0];
    private byte[] vRow = new byte[0];

    int convert(ByteBuffer y, int yStride, int yStep,
                ByteBuffer u, int uStride, int uStep,
                ByteBuffer v, int vStride, int vStep,
                int left, int top, int width, int height, int[] pixels) {
        // The last row may end at the last sample, with no trailing padding.
        int yBytes = (width - 1) * yStep + 1;
        int lastChroma = ((left & 1) + width - 1) >> 1;
        int uBytes = lastChroma * uStep + 1;
        int vBytes = lastChroma * vStep + 1;
        if (yRow.length < yBytes) yRow = new byte[yBytes];
        if (uRow.length < uBytes) uRow = new byte[uBytes];
        if (vRow.length < vBytes) vRow = new byte[vBytes];
        ByteBuffer luma = y.duplicate();
        ByteBuffer blue = u.duplicate();
        ByteBuffer red = v.duplicate();
        int previousChromaRow = -1;
        long sum = 0;
        int index = 0;
        for (int row = top; row < top + height; row++) {
            luma.position(row * yStride + left * yStep);
            luma.get(yRow, 0, yBytes);
            int chromaRow = row >> 1;
            if (chromaRow != previousChromaRow) {
                blue.position(chromaRow * uStride + (left >> 1) * uStep);
                red.position(chromaRow * vStride + (left >> 1) * vStep);
                blue.get(uRow, 0, uBytes);
                red.get(vRow, 0, vBytes);
                previousChromaRow = chromaRow;
            }
            for (int x = 0; x < width; x++) {
                int brightness = yRow[x * yStep] & 255;
                int chroma = ((left & 1) + x) >> 1;
                sum += brightness;
                pixels[index++] = H264Decoder.yuv2rgb(brightness, uRow[chroma * uStep] & 255, vRow[chroma * vStep] & 255);
            }
        }
        return (int) (sum / ((long) width * height));
    }
}
