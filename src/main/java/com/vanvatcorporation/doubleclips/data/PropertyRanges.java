package com.vanvatcorporation.doubleclips.data;

import java.util.prefs.Preferences;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;

/** The slider ranges of the properties pane's Simple mode (editable in Settings). */
public final class PropertyRanges {

    public enum Range {
        /** Position is not in pixels here: {@code max} is how many canvas widths / heights the slider reaches each way. */
        POSITION("position", "Position (x canvas size, both ways)", -2, 2, 0),
        ROTATION("rotation", "Rotation", -360, 360, 1),
        SCALE("scale", "Scale", 0, 5, 2),
        PIVOT("pivot", "Pivot", 0, 1, 2),
        PERSPECTIVE("perspective", "Perspective", -1, 1, 2),
        OPACITY("opacity", "Opacity", 0, 1, 2),
        SPEED("speed", "Speed", 0.1f, 5, 2),
        HUE("hue", "Hue", -180, 180, 0),
        SATURATION("saturation", "Saturation", 0, 3, 2),
        BRIGHTNESS("brightness", "Brightness", -1, 1, 2),
        TEMPERATURE("temperature", "Temperature", 1000, 12000, 0),
        VOLUME("volume", "Audio Volume", 0, 2, 2),
        FONT_SIZE("font_size", "Font Size", 1, 200, 0);

        public final String key, label;
        public final float defaultMin, defaultMax;
        public final int decimals;

        Range(String key, String label, float min, float max, int decimals) {
            this.key = key;
            this.label = label;
            this.defaultMin = min;
            this.defaultMax = max;
            this.decimals = decimals;
        }

        public float min() { return this == POSITION ? -max() : PREFS.getFloat("range_" + key + "_min", defaultMin); }
        public float max() { return PREFS.getFloat("range_" + key + "_max", defaultMax); }
    }

    private static final Preferences PREFS = Preferences.userNodeForPackage(AppSettings.class);

    /** Bumped on every change, so an open properties pane can rebuild. */
    public static final IntegerProperty revision = new SimpleIntegerProperty();

    private PropertyRanges() {}

    /** Keeps the pair only when it is a usable range. */
    public static boolean set(Range r, float min, float max) {
        if (r == Range.POSITION) min = -max;
        if (!Float.isFinite(min) || !Float.isFinite(max) || min >= max) return false;
        if (min == r.min() && max == r.max()) return true;
        PREFS.putFloat("range_" + r.key + "_min", min);
        PREFS.putFloat("range_" + r.key + "_max", max);
        revision.set(revision.get() + 1);
        return true;
    }

    public static void reset() {
        for (Range r : Range.values()) {
            PREFS.remove("range_" + r.key + "_min");
            PREFS.remove("range_" + r.key + "_max");
        }
        revision.set(revision.get() + 1);
    }

    /** Where a slider ends that goes further in Advanced. A value past the simple end already keeps its place on the slider. */
    public static float max(float simple, float advanced, float value) {
        float far = Math.max(simple, advanced);
        return isAdvanced() ? far : value > simple ? Math.min(value, far) : simple;
    }

    public static boolean isAdvanced() { return PREFS.getBoolean("properties_advanced", false); }
    public static void setAdvanced(boolean v) { PREFS.putBoolean("properties_advanced", v); }
    public static boolean isUniformScale() { return PREFS.getBoolean("properties_uniform_scale", true); }
    public static void setUniformScale(boolean v) { PREFS.putBoolean("properties_uniform_scale", v); }
}
