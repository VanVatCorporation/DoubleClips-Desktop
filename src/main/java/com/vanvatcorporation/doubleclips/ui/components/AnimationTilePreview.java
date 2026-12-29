package com.vanvatcorporation.doubleclips.ui.components;

import com.vanvatcorporation.doubleclips.ClipAnimation;
import com.vanvatcorporation.doubleclips.ClipAnimationFrame;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;

/**
 * The picture on an In / Out animation tile: a sample card drawn by a small software renderer with the animation's own channels
 * at a progress (move, scale, rotate, fade, saturation, brightness, contrast, exposure). Blur, warp and edge channels are not
 * drawn here, so those animations show their motion only; the tile is a hint of the animation, the preview shows the real one.
 */
public final class AnimationTilePreview {
    public static final int W = 96, H = 84;
    private static final int LOOP_FRAMES = 20;

    private AnimationTilePreview() {}

    /** The tile still: the animation half way through. */
    public static Image still(ClipAnimation animation) {
        return frame(animation, 0.5f);
    }

    /** The loop: the animation runs once, then the card rests for a moment. Out animations are played the same way (0 -> 1). */
    public static Image[] loop(ClipAnimation animation) {
        Image[] frames = new Image[LOOP_FRAMES];
        int run = LOOP_FRAMES * 3 / 4;
        for (int i = 0; i < LOOP_FRAMES; i++) {
            float p = i < run ? i / (float) (run - 1) : 1f;
            frames[i] = frame(animation, p);
        }
        return frames;
    }

    public static Image frame(ClipAnimation animation, float progress) {
        ClipAnimationFrame f = animation == null ? ClipAnimationFrame.NEUTRAL : animation.evaluate(progress);
        WritableImage image = new WritableImage(W, H);
        int[] px = new int[W * H];
        final float cardW = W * 0.5f, cardH = H * 0.5f;
        final float cx = W / 2f + f.offsetX() * W, cy = H / 2f + f.offsetY() * W * 0.0f + f.offsetY() * H;
        final float s = Math.max(f.scale(), 0.001f);
        final double a = Math.toRadians(f.rotationDegrees());
        final float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
        final float opacity = Math.max(0f, Math.min(1f, f.opacity()));
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int bg = ((x / 8 + y / 8) & 1) == 0 ? 0x26262B : 0x2E2E34;
                // Inverse map: screen -> card (rotate back, unscale).
                float dx = x + 0.5f - cx, dy = y + 0.5f - cy;
                float u = (dx * cos + dy * sin) / s, v = (-dx * sin + dy * cos) / s;
                int rgb = bg;
                if (Math.abs(u) <= cardW / 2f && Math.abs(v) <= cardH / 2f) {
                    float fx = u / cardW + 0.5f, fy = v / cardH + 0.5f;
                    float r = 0.95f - 0.55f * fy, g = 0.45f + 0.25f * fx, b = 0.25f + 0.65f * fy;
                    float ddx = fx - 0.7f, ddy = fy - 0.3f;
                    if (ddx * ddx + ddy * ddy < 0.02f) { r = 1f; g = 0.95f; b = 0.6f; }      // a "sun", so rotation reads
                    float lum = 0.299f * r + 0.587f * g + 0.114f * b;
                    float sat = f.saturation();
                    r = lum + (r - lum) * sat; g = lum + (g - lum) * sat; b = lum + (b - lum) * sat;
                    float con = f.contrast(), br = f.brightness() * 0.1f, ex = f.exposure();
                    r = ((r - 0.5f) * con + 0.5f + br) * ex;
                    g = ((g - 0.5f) * con + 0.5f + br) * ex;
                    b = ((b - 0.5f) * con + 0.5f + br) * ex;
                    int cr = clamp(r), cg = clamp(g), cb = clamp(b);
                    int br0 = (bg >> 16) & 255, bg0 = (bg >> 8) & 255, bb0 = bg & 255;
                    rgb = (Math.round(br0 + (cr - br0) * opacity) << 16) | (Math.round(bg0 + (cg - bg0) * opacity) << 8)
                            | Math.round(bb0 + (cb - bb0) * opacity);
                }
                px[y * W + x] = 0xFF000000 | rgb;
            }
        }
        image.getPixelWriter().setPixels(0, 0, W, H, javafx.scene.image.PixelFormat.getIntArgbInstance(), px, 0, W);
        return image;
    }

    private static int clamp(float v) { return Math.max(0, Math.min(255, Math.round(v * 255f))); }
}
