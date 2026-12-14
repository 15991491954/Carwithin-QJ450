package com.example.carwithin;

/** Pure geometry for the GPU instrument path; mirrors VideoPreview.source().draw(). */
final class GpuFrameGeometry {
    private GpuFrameGeometry() {}

    /** Picture rect in canvas pixels (top-left origin): left, top, right, bottom. Margins must already be bounded. */
    static float[] pictureArea(StreamProfile profile, int srcW, int srcH, int canvasW, int canvasH,
                               int left, int top, int right, int bottom) {
        int usableW = canvasW - left - right, usableH = canvasH - top - bottom;
        float[] b = profile.rect(srcW, srcH, usableW, usableH);
        return new float[]{left + b[0], top + b[1], left + b[2], top + b[3]};
    }

    /** NDC x0, y0 (bottom), x1, y1 (top) of a top-left-origin pixel rect. */
    static float[] ndc(float[] area, int canvasW, int canvasH) {
        return new float[]{area[0] / canvasW * 2f - 1f, 1f - area[3] / canvasH * 2f,
            area[2] / canvasW * 2f - 1f, 1f - area[1] / canvasH * 2f};
    }

    /** glScissor x, y, w, h (bottom-left origin) of the usable area. */
    static int[] scissor(int canvasW, int canvasH, int left, int top, int right, int bottom) {
        return new int[]{left, bottom, canvasW - left - right, canvasH - top - bottom};
    }
}
