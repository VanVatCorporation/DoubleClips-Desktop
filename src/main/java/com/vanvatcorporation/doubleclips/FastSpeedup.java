package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.AppSettings;

/**
 * Settings > "Fast speedup": from this speed on ("30x" unless changed) an export may show the keyframe nearest to the exact
 * frame, when one is within a quarter of an output frame. That is the only frame it has to decode, so it is much faster.
 * Slower clips, and every clip when the setting is 0, always show the exact frame.
 */
public final class FastSpeedup {
    /** Hands the setting to the export worker, a process of its own ({@link OpenGLEditNative#exportTimeline}). */
    static final String PROPERTY = "doubleclips.fastSpeedup";

    private FastSpeedup() {}

    /** The speed, 0 = never. */
    static float speed() {
        String given = System.getProperty(PROPERTY);
        if (given != null) {
            try {
                return AppSettings.clampFastSpeedup(Float.parseFloat(given));
            } catch (NumberFormatException ignored) {
                // the setting, then
            }
        }
        return AppSettings.getInstance().getFastSpeedup();
    }

    /** The same as source seconds one output frame moves on: from here on a keyframe may stand in. Infinity = never. */
    static double minStep(double exportFps) {
        float speed = speed();
        return speed <= 0 || exportFps <= 0 ? Double.POSITIVE_INFINITY : speed / exportFps;
    }
}
