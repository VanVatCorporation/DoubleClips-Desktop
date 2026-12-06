package com.vanvatcorporation.doubleclips.data.editing;

import java.util.Locale;

/**
 * A clip's audio effects that are plain per-clip maths: gain (dB), pan, separate left / right volume and fades. One definition
 * for the preview mixer (AudioEngine) and the export's FFmpeg graph, and the same numbers iOS / Android write in the clip JSON:
 * {@code audioGainDb}, {@code audioPan}, {@code audioVolumeL}, {@code audioVolumeR}, {@code audioFadeIn}, {@code audioFadeOut}.
 * Every field at its default (0 dB, centre, 1, 1, 0, 0) changes nothing, so old projects sound as before.
 *
 * <p>Order: the clip's own volume (plain or keyed) and these effects multiply; the gain applies to both channels, pan is a balance
 * (centre keeps both channels as they are; towards one side the other channel falls to 0), left / right volume scale each channel.
 */
public final class AudioFx {

    public static final float GAIN_MIN_DB = -30f, GAIN_MAX_DB = 30f;
    public static final float CHANNEL_MAX = 2f;

    private AudioFx() {}

    public static boolean isDefault(Clip clip) {
        return clip.audioGainDb == 0f && clip.audioPan == 0f && clip.audioVolumeL == 1f && clip.audioVolumeR == 1f
                && clip.audioFadeIn <= 0f && clip.audioFadeOut <= 0f;
    }

    /** Whether the channels differ from the plain stereo (gain, pan or L / R volume), i.e. a pan filter is needed. */
    public static boolean hasChannelFx(Clip clip) {
        return clip.audioGainDb != 0f || clip.audioPan != 0f || clip.audioVolumeL != 1f || clip.audioVolumeR != 1f;
    }

    public static float gainLinear(Clip clip) {
        float db = Math.max(GAIN_MIN_DB, Math.min(GAIN_MAX_DB, clip.audioGainDb));
        return (float) Math.pow(10.0, db / 20.0);
    }

    private static float pan(Clip clip) { return Math.max(-1f, Math.min(1f, clip.audioPan)); }

    /** The left channel's multiplier: gain x balance x left volume. */
    public static float left(Clip clip) {
        float p = pan(clip);
        return gainLinear(clip) * (p > 0f ? 1f - p : 1f) * Math.max(0f, Math.min(CHANNEL_MAX, clip.audioVolumeL));
    }

    /** The right channel's multiplier. */
    public static float right(Clip clip) {
        float p = pan(clip);
        return gainLinear(clip) * (p < 0f ? 1f + p : 1f) * Math.max(0f, Math.min(CHANNEL_MAX, clip.audioVolumeR));
    }

    /** The fade-in and fade-out in seconds, each kept inside the clip and the two inside each other. */
    public static float[] fades(Clip clip) {
        float dur = Math.max(0f, clip.duration);
        float in = Math.max(0f, Math.min(clip.audioFadeIn, dur));
        float out = Math.max(0f, Math.min(clip.audioFadeOut, dur));
        if (in + out > dur && in + out > 0f) {
            float k = dur / (in + out);
            in *= k;
            out *= k;
        }
        return new float[]{in, out};
    }

    /** The fade's multiplier at {@code localTime} seconds into the clip (0 ... 1, linear, like FFmpeg's afade). */
    public static float fadeAt(Clip clip, double localTime) {
        if (clip.audioFadeIn <= 0f && clip.audioFadeOut <= 0f) return 1f;
        float[] f = fades(clip);
        double g = 1.0;
        if (f[0] > 0f && localTime < f[0]) g = Math.max(0.0, localTime / f[0]);
        double outStart = clip.duration - f[1];
        if (f[1] > 0f && localTime > outStart) g *= Math.max(0.0, (clip.duration - localTime) / f[1]);
        return (float) g;
    }

    /**
     * The FFmpeg stage that applies the effects to a clip's audio, ending with a comma, or "" when there is nothing to do.
     * It goes after the trim / speed (the stream starts at 0 and is as long as the clip) and before the delay.
     */
    public static String ffmpegStage(Clip clip) {
        if (isDefault(clip)) return "";
        StringBuilder sb = new StringBuilder("asetpts=PTS-STARTPTS,");
        if (hasChannelFx(clip)) {
            sb.append(String.format(Locale.US, "aformat=channel_layouts=stereo,pan=stereo|c0=%.6f*c0|c1=%.6f*c1,", left(clip), right(clip)));
        }
        float[] f = fades(clip);
        if (f[0] > 0f) sb.append(String.format(Locale.US, "afade=t=in:st=0:d=%.4f,", f[0]));
        if (f[1] > 0f) sb.append(String.format(Locale.US, "afade=t=out:st=%.4f:d=%.4f,", Math.max(0f, clip.duration - f[1]), f[1]));
        return sb.toString();
    }
}
