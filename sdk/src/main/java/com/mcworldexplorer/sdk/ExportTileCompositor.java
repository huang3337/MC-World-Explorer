package com.mcworldexplorer.sdk;

import java.util.Objects;

/**
 * Shared CPU UV normalization, RGB tint multiplication, and Porter-Duff {@code source-over}
 * dual-layer overlay compositing helpers for OBJ and glTF exporters.
 */
final class ExportTileCompositor {

    private ExportTileCompositor() {
    }

    record Rect(int x0, int y0, int x1, int y1) {
        int width() {
            return x1 - x0;
        }

        int height() {
            return y1 - y0;
        }
    }

    /**
     * Quantized affine mapping from base local UV {@code (u, v)} in {@code [0,1]^2} to overlay local UV,
     * evaluated at canonical corners {@code (0,0)}, {@code (1,0)}, and {@code (0,1)} so both triangles of a
     * rotated/flipped overlay quad produce identical keys and share one baked tile.
     */
    record OverlayMapping(int c00u, int c00v, int c10u, int c10v, int c01u, int c01v) {
        private static final int SCALE = 1024;
        static final OverlayMapping IDENTITY = new OverlayMapping(0, 0, SCALE, 0, 0, SCALE);

        static OverlayMapping fromTriangles(
                float bu0, float bv0, float bu1, float bv1, float bu2, float bv2,
                float ou0, float ov0, float ou1, float ov1, float ou2, float ov2) {
            float du1 = bu1 - bu0;
            float dv1 = bv1 - bv0;
            float du2 = bu2 - bu0;
            float dv2 = bv2 - bv0;
            float det = du1 * dv2 - du2 * dv1;
            if (Math.abs(det) <= 1e-6f) {
                return IDENTITY;
            }
            float p00u = eval(0.0f, 0.0f, bu0, bv0, dv2, du2, du1, dv1, det, ou0, ou1, ou2);
            float p00v = eval(0.0f, 0.0f, bu0, bv0, dv2, du2, du1, dv1, det, ov0, ov1, ov2);
            float p10u = eval(1.0f, 0.0f, bu0, bv0, dv2, du2, du1, dv1, det, ou0, ou1, ou2);
            float p10v = eval(1.0f, 0.0f, bu0, bv0, dv2, du2, du1, dv1, det, ov0, ov1, ov2);
            float p01u = eval(0.0f, 1.0f, bu0, bv0, dv2, du2, du1, dv1, det, ou0, ou1, ou2);
            float p01v = eval(0.0f, 1.0f, bu0, bv0, dv2, du2, du1, dv1, det, ov0, ov1, ov2);
            return new OverlayMapping(
                    Math.round(p00u * SCALE), Math.round(p00v * SCALE),
                    Math.round(p10u * SCALE), Math.round(p10v * SCALE),
                    Math.round(p01u * SCALE), Math.round(p01v * SCALE));
        }

        private static float eval(
                float u, float v, float bu0, float bv0,
                float dv2, float du2, float du1, float dv1, float det,
                float o0, float o1, float o2) {
            float b1 = ((u - bu0) * dv2 - (v - bv0) * du2) / det;
            float b2 = (du1 * (v - bv0) - dv1 * (u - bu0)) / det;
            float b0 = 1.0f - b1 - b2;
            return b0 * o0 + b1 * o1 + b2 * o2;
        }

        float mapU(float u, float v) {
            float raw = (c00u + u * (c10u - c00u) + v * (c01u - c00u)) / (float) SCALE;
            return Math.clamp(raw, 0.0f, 1.0f);
        }

        float mapV(float u, float v) {
            float raw = (c00v + u * (c10v - c00v) + v * (c01v - c00v)) / (float) SCALE;
            return Math.clamp(raw, 0.0f, 1.0f);
        }
    }

    static Rect pixelRect(
            float u0, float v0, float u1, float v1, float u2, float v2, int atlasW, int atlasH) {
        float minU = Math.min(u0, Math.min(u1, u2));
        float maxU = Math.max(u0, Math.max(u1, u2));
        float minV = Math.min(v0, Math.min(v1, v2));
        float maxV = Math.max(v0, Math.max(v1, v2));
        int x0 = Math.clamp((int) Math.floor(minU * atlasW + 1e-4f), 0, atlasW - 1);
        int y0 = Math.clamp((int) Math.floor(minV * atlasH + 1e-4f), 0, atlasH - 1);
        int x1 = Math.clamp((int) Math.ceil(maxU * atlasW - 1e-4f), x0 + 1, atlasW);
        int y1 = Math.clamp((int) Math.ceil(maxV * atlasH - 1e-4f), y0 + 1, atlasH);
        return new Rect(x0, y0, x1, y1);
    }

    static float normalizeCoord(float value, float min, float max) {
        float span = max - min;
        if (span <= 1e-7f) {
            return 0.5f;
        }
        return Math.clamp((value - min) / span, 0.0f, 1.0f);
    }

    static int multiplyRgb(int argb, int rgb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (((argb >>> 16) & 0xFF) * ((rgb >>> 16) & 0xFF) + 127) / 255;
        int g = (((argb >>> 8) & 0xFF) * ((rgb >>> 8) & 0xFF) + 127) / 255;
        int b = ((argb & 0xFF) * (rgb & 0xFF) + 127) / 255;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Exact CPU counterpart of {@code /v05/shaders/voxel.frag} Porter-Duff {@code source-over} compositing.
     */
    static int compositeSourceOver(int baseArgb, int topArgb) {
        float baseA = ((baseArgb >>> 24) & 0xFF) / 255.0f;
        float topA = ((topArgb >>> 24) & 0xFF) / 255.0f;
        float outA = topA + baseA * (1.0f - topA);
        if (outA <= 0.0f) {
            return 0;
        }
        float baseR = ((baseArgb >>> 16) & 0xFF) / 255.0f;
        float baseG = ((baseArgb >>> 8) & 0xFF) / 255.0f;
        float baseB = (baseArgb & 0xFF) / 255.0f;
        float topR = ((topArgb >>> 16) & 0xFF) / 255.0f;
        float topG = ((topArgb >>> 8) & 0xFF) / 255.0f;
        float topB = (topArgb & 0xFF) / 255.0f;

        float invTop = 1.0f - topA;
        float outR = (topR * topA + baseR * baseA * invTop) / outA;
        float outG = (topG * topA + baseG * baseA * invTop) / outA;
        float outB = (topB * topA + baseB * baseA * invTop) / outA;

        int a = Math.clamp(Math.round(outA * 255.0f), 0, 255);
        int r = Math.clamp(Math.round(outR * 255.0f), 0, 255);
        int g = Math.clamp(Math.round(outG * 255.0f), 0, 255);
        int b = Math.clamp(Math.round(outB * 255.0f), 0, 255);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    static int[] renderBakedPixels(
            int[] sourcePixels,
            int sourceW,
            int bx0, int by0, int bx1, int by1, int baseRgb,
            boolean hasOverlay,
            int ox0, int oy0, int ox1, int oy1, int overlayRgb,
            OverlayMapping mapping) {
        Objects.requireNonNull(sourcePixels, "sourcePixels");
        Objects.requireNonNull(mapping, "mapping");
        int bw = bx1 - bx0;
        int bh = by1 - by0;
        int ow = hasOverlay ? (ox1 - ox0) : 0;
        int oh = hasOverlay ? (oy1 - oy0) : 0;
        int w = hasOverlay ? Math.max(bw, ow) : bw;
        int h = hasOverlay ? Math.max(bh, oh) : bh;

        int[] baked = new int[w * h];
        for (int dy = 0; dy < h; dy++) {
            float v = (dy + 0.5f) / h;
            int sy = by0 + Math.min(bh - 1, (int) (v * bh));
            for (int dx = 0; dx < w; dx++) {
                float u = (dx + 0.5f) / w;
                int sx = bx0 + Math.min(bw - 1, (int) (u * bw));
                int base = multiplyRgb(sourcePixels[sy * sourceW + sx], baseRgb);
                if (hasOverlay) {
                    float ou = mapping.mapU(u, v);
                    float ov = mapping.mapV(u, v);
                    int ox = ox0 + Math.min(ow - 1, (int) (ou * ow));
                    int oy = oy0 + Math.min(oh - 1, (int) (ov * oh));
                    int top = multiplyRgb(sourcePixels[oy * sourceW + ox], overlayRgb);
                    baked[dy * w + dx] = compositeSourceOver(base, top);
                } else {
                    baked[dy * w + dx] = base;
                }
            }
        }
        return baked;
    }
}
