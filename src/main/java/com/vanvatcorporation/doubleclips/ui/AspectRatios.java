package com.vanvatcorporation.doubleclips.ui;

import java.util.List;
import java.util.Locale;

/**
 * The canvas's aspect ratio, paired with its resolution: the resolution ("1080p") is the SHORTER side, the aspect ratio the
 * shape. Changing one keeps the other:
 * <ul>
 *   <li>a new aspect ratio keeps the shorter side and recomputes the longer one (1920 x 1080 at 9:16 becomes 1080 x 1920);</li>
 *   <li>a new resolution keeps the shape (see EditorWindow#resolutionMenu), so the ratio shown stays the same.</li>
 * </ul>
 * Shared by the chip under the player (the popular ratios) and the Video settings dialog (any size, typed).
 */
final class AspectRatios {

    /** A named ratio: {@code w : h}, e.g. 16 : 9 or 2.35 : 1. */
    static final class Preset {
        final String label;
        final double w, h;

        Preset(String label, double w, double h) {
            this.label = label;
            this.w = w;
            this.h = h;
        }

        double ratio() {
            return w / h;
        }
    }

    /** Wide first, then tall, then square (the order the menus list them in). */
    static final List<Preset> LANDSCAPE = List.of(
            new Preset("16:9", 16, 9), new Preset("4:3", 4, 3), new Preset("21:9", 21, 9),
            new Preset("2.35:1", 2.35, 1), new Preset("1.85:1", 1.85, 1), new Preset("2:1", 2, 1));
    static final List<Preset> PORTRAIT = List.of(
            new Preset("9:16", 9, 16), new Preset("3:4", 3, 4), new Preset("4:5", 4, 5));
    static final Preset SQUARE = new Preset("1:1", 1, 1);

    private AspectRatios() {}

    static List<Preset> all() {
        java.util.ArrayList<Preset> list = new java.util.ArrayList<>(LANDSCAPE);
        list.addAll(PORTRAIT);
        list.add(SQUARE);
        return list;
    }

    /** The preset this canvas is (within 0.5 %, sizes are rounded to even pixels), or null. */
    static Preset presetOf(int width, int height) {
        if (width <= 0 || height <= 0) return null;
        double r = width / (double) height;
        for (Preset p : all()) {
            if (Math.abs(r / p.ratio() - 1.0) < 0.005) return p;
        }
        return null;
    }

    /** "16:9" for a known ratio; "5:2" when the reduced fraction is short; otherwise "1.43:1" (or "1:1.43" when tall). */
    static String label(int width, int height) {
        if (width <= 0 || height <= 0) return "?";
        Preset p = presetOf(width, height);
        if (p != null) return p.label;
        int g = gcd(width, height);
        int a = width / g, b = height / g;
        if (a <= 32 && b <= 32) return a + ":" + b;
        return width >= height
                ? String.format(Locale.US, "%.2f:1", width / (double) height)
                : String.format(Locale.US, "1:%.2f", height / (double) width);
    }

    /**
     * The canvas at ratio {@code p} with the same shorter side as {@code width x height} (the resolution stays), both sides
     * even and at least {@link VideoSettingsDialog#MIN_SIDE}: { width, height }.
     */
    static int[] withRatio(Preset p, int width, int height) {
        return withRatio(p.ratio(), Math.min(width, height));
    }

    static int[] withRatio(double ratio, int shortSide) {
        int s = even(Math.max(VideoSettingsDialog.MIN_SIDE, shortSide));
        if (ratio >= 1.0) return new int[]{even((int) Math.round(s * ratio)), s};
        return new int[]{s, even((int) Math.round(s / ratio))};
    }

    private static int even(int v) {
        v = Math.max(VideoSettingsDialog.MIN_SIDE, v);
        return v - (v % 2);
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int t = a % b;
            a = b;
            b = t;
        }
        return Math.max(1, a);
    }
}
