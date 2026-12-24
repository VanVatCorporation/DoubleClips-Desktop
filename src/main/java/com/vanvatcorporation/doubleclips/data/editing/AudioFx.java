package com.vanvatcorporation.doubleclips.data.editing;

import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;

import java.util.ArrayList;
import java.util.List;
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
    /** A keyed curve is written to FFmpeg as at most this many straight pieces. */
    private static final int MAX_PIECES = 160;
    private static final float MIN_STEP = 0.05f;

    private AudioFx() {}

    // ---- plain values and keys -----------------------------------------------------------------------

    /**
     * The gain / pan / left / right of a project saved by the first audio build live in the clip's own fields
     * ({@code audioGainDb}...); they are values of the clip's properties now (so they can be keyframed). Moves any such value over, once:
     * called by every reader, cheap when there is nothing to move.
     */
    public static void migrate(Clip clip) {
        if (clip == null || clip.videoProperties == null) return;
        if (clip.audioGainDb != 0f) { clip.videoProperties.valueAudioGain = clip.audioGainDb; clip.audioGainDb = 0f; }
        if (clip.audioPan != 0f) { clip.videoProperties.valueAudioPan = clip.audioPan; clip.audioPan = 0f; }
        if (clip.audioVolumeL != 1f) { clip.videoProperties.valueAudioLeft = clip.audioVolumeL; clip.audioVolumeL = 1f; }
        if (clip.audioVolumeR != 1f) { clip.videoProperties.valueAudioRight = clip.audioVolumeR; clip.audioVolumeR = 1f; }
        if (clip.audioPitchSemitones != 0f) { clip.videoProperties.valueAudioPitch = clip.audioPitchSemitones; clip.audioPitchSemitones = 0f; }
    }

    /** Is the property (AudioGain / AudioPan / AudioLeft / AudioRight / AudioPitch) held by at least one keyframe? */
    public static boolean isKeyed(Clip clip, ValueType type) {
        return clip != null && clip.keyframes != null && clip.keyframes.keyframes != null && clip.keyframes.isAnimated(type);
    }

    /** The pitch only follows a curve with two or more keys (a single key is just the value; the keyed pitch is experimental). */
    public static boolean pitchKeyed(Clip clip) {
        return clip != null && clip.keyframes != null && clip.keyframes.keyframes != null && clip.keyframes.holderCount(ValueType.AudioPitch) >= 2;
    }

    public static boolean channelsKeyed(Clip clip) {
        return isKeyed(clip, ValueType.AudioGain) || isKeyed(clip, ValueType.AudioPan)
                || isKeyed(clip, ValueType.AudioLeft) || isKeyed(clip, ValueType.AudioRight);
    }

    /** The property at a global time: through its keys when keyed, else the plain value. Safe on the audio thread. */
    public static float valueAt(Clip clip, ValueType type, float globalTime) {
        migrate(clip);
        float plain = clip.videoProperties.getValue(type);
        if (!isKeyed(clip, type)) return plain;
        try {
            float v = clip.keyframes.getValueAtTime(clip, globalTime, type);
            return Float.isNaN(v) || Float.isInfinite(v) ? plain : v;
        } catch (RuntimeException keyframesChanged) {
            return plain;
        }
    }

    /** The pitch in semitones at a global time, with what the voice filter adds. */
    public static float pitchAt(Clip clip, float globalTime) {
        float filter = com.vanvatcorporation.doubleclips.VoiceFilter.pitch(clip.voiceFilter, clip.voiceFilterAmount);
        return Math.max(-12f, Math.min(12f, ownPitchAt(clip, globalTime) + filter));
    }

    /** The pitch in semitones at a global time: the curve when it has two keys or more, else the single value (the one key's, or the plain). */
    private static float ownPitchAt(Clip clip, float globalTime) {
        migrate(clip);
        if (pitchKeyed(clip)) return Math.max(-12f, Math.min(12f, valueAt(clip, ValueType.AudioPitch, globalTime)));
        if (isKeyed(clip, ValueType.AudioPitch)) {
            try {
                Keyframe k = clip.keyframes.keyframesHolding(ValueType.AudioPitch).get(0);
                if (k.value != null) return Math.max(-12f, Math.min(12f, k.value.getValue(ValueType.AudioPitch)));
            } catch (RuntimeException ignored) { /* fall back to the plain value */ }
        }
        return Math.max(-12f, Math.min(12f, clip.videoProperties.valueAudioPitch));
    }

    /** The clip's pitch as one number (its single value). */
    public static float pitch(Clip clip) { return pitchAt(clip, clip.startTime); }

    public static boolean isDefault(Clip clip) {
        migrate(clip);
        VideoProperties v = clip.videoProperties;
        return v.valueAudioGain == 0f && v.valueAudioPan == 0f && v.valueAudioLeft == 1f && v.valueAudioRight == 1f
                && normalizeLinear(clip) == 1f && !channelsKeyed(clip) && clip.audioFadeIn <= 0f && clip.audioFadeOut <= 0f
                && !AudioDenoise.active(clip) && !com.vanvatcorporation.doubleclips.VoiceFilter.active(clip.voiceFilter, clip.voiceFilterAmount);
    }

    /** Whether the channels differ from the plain stereo (gain, pan or L / R volume, plain or keyed), i.e. a channel stage is needed. */
    public static boolean hasChannelFx(Clip clip) {
        migrate(clip);
        VideoProperties v = clip.videoProperties;
        return v.valueAudioGain != 0f || v.valueAudioPan != 0f || v.valueAudioLeft != 1f || v.valueAudioRight != 1f
                || normalizeLinear(clip) != 1f || channelsKeyed(clip);
    }

    /** The multiplier of the clip's normalize (1 when it is off or measured nothing to change). */
    public static float normalizeLinear(Clip clip) {
        if (clip == null || !clip.audioNormalize || clip.audioNormalizeDb == 0f) return 1f;
        return (float) Math.pow(10.0, Math.max(GAIN_MIN_DB, Math.min(GAIN_MAX_DB, clip.audioNormalizeDb)) / 20.0);
    }

    private static float linearGain(float db) {
        db = Math.max(GAIN_MIN_DB, Math.min(GAIN_MAX_DB, db));
        return (float) Math.pow(10.0, db / 20.0);
    }

    public static float gainLinear(Clip clip) { return linearGain(clip.videoProperties.valueAudioGain); }

    /** The left channel's multiplier at a global time: gain x balance x left volume. */
    public static float left(Clip clip, float globalTime) {
        float p = Math.max(-1f, Math.min(1f, valueAt(clip, ValueType.AudioPan, globalTime)));
        return normalizeLinear(clip) * linearGain(valueAt(clip, ValueType.AudioGain, globalTime)) * (p > 0f ? 1f - p : 1f)
                * Math.max(0f, Math.min(CHANNEL_MAX, valueAt(clip, ValueType.AudioLeft, globalTime)));
    }

    /** The right channel's multiplier at a global time. */
    public static float right(Clip clip, float globalTime) {
        float p = Math.max(-1f, Math.min(1f, valueAt(clip, ValueType.AudioPan, globalTime)));
        return normalizeLinear(clip) * linearGain(valueAt(clip, ValueType.AudioGain, globalTime)) * (p < 0f ? 1f + p : 1f)
                * Math.max(0f, Math.min(CHANNEL_MAX, valueAt(clip, ValueType.AudioRight, globalTime)));
    }

    /** The left channel's multiplier of a clip whose channels are not keyed. */
    public static float left(Clip clip) { return left(clip, clip.startTime); }
    public static float right(Clip clip) { return right(clip, clip.startTime); }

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
     * The voice filter as an FFmpeg stage ending with a comma, "" without one. It goes FIRST in the clip's chain, before the volume and
     * ducking (its saturation depends on how loud the sound is), and takes the noise reduction with it, which comes before it.
     */
    public static String voiceStage(Clip clip) {
        if (!com.vanvatcorporation.doubleclips.VoiceFilter.active(clip.voiceFilter, clip.voiceFilterAmount)) return "";
        return "asetpts=PTS-STARTPTS," + AudioDenoise.ffmpegStage(clip) + com.vanvatcorporation.doubleclips.VoiceFilter.ffmpeg(clip.voiceFilter, clip.voiceFilterAmount, clip.duration);
    }

    /**
     * The FFmpeg stage that applies the effects to a clip's audio, ending with a comma, or "" when there is nothing to do.
     * It goes after the trim / speed (the stream starts at 0 and is as long as the clip) and before the delay.
     */
    public static String ffmpegStage(Clip clip) {
        if (isDefault(clip)) return "";
        StringBuilder sb = new StringBuilder("asetpts=PTS-STARTPTS,");
        if (!com.vanvatcorporation.doubleclips.VoiceFilter.active(clip.voiceFilter, clip.voiceFilterAmount)) sb.append(AudioDenoise.ffmpegStage(clip));   // else in voiceStage
        if (channelsKeyed(clip)) {
            sb.append("aformat=channel_layouts=stereo,aeval=exprs='val(0)*(").append(curve(clip, true)).append(")|val(1)*(")
                    .append(curve(clip, false)).append(")':channel_layout=stereo,");
        } else if (hasChannelFx(clip)) {
            sb.append(String.format(Locale.US, "aformat=channel_layouts=stereo,pan=stereo|c0=%.6f*c0|c1=%.6f*c1,", left(clip), right(clip)));
        }
        float[] f = fades(clip);
        if (f[0] > 0f) sb.append(String.format(Locale.US, "afade=t=in:st=0:d=%.4f,", f[0]));
        if (f[1] > 0f) sb.append(String.format(Locale.US, "afade=t=out:st=%.4f:d=%.4f,", Math.max(0f, clip.duration - f[1]), f[1]));
        return sb.toString();
    }

    /**
     * One channel's multiplier over the clip as a piecewise-linear FFmpeg expression of {@code t} (seconds into the clip, the timeline
     * clock after the trim / speed stage). The four keyed values combine non-linearly (dB, balance), so the curve is sampled in Java at
     * every key and at an even step in between, then written as straight pieces.
     */
    static String curve(Clip clip, boolean leftChannel) {
        final float dur = Math.max(0.001f, clip.duration);
        List<Float> times = new ArrayList<>();
        times.add(0f);
        float step = Math.max(MIN_STEP, dur / (MAX_PIECES - 2));
        for (float t = step; t < dur; t += step) times.add(t);
        times.add(dur);
        for (ValueType type : new ValueType[]{ValueType.AudioGain, ValueType.AudioPan, ValueType.AudioLeft, ValueType.AudioRight}) {
            if (!isKeyed(clip, type)) continue;
            for (Keyframe k : clip.keyframes.keyframesHolding(type)) {
                float lt = k.getLocalTime();
                if (lt > 0f && lt < dur) times.add(lt);
            }
        }
        java.util.Collections.sort(times);
        // The pieces must stay under MAX_PIECES: drop the samples that are too close to the one before.
        List<Float> ts = new ArrayList<>();
        for (float t : times) if (ts.isEmpty() || t - ts.get(ts.size() - 1) > 1e-4f) ts.add(t);
        final boolean reverse = false; // the export turns a reversed clip round FIRST (FFmpegEdit), so the curve runs in clip time
        float[] vals = new float[ts.size()];
        for (int i = 0; i < vals.length; i++) {
            float g = clip.startTime + ts.get(i);
            vals[i] = leftChannel ? left(clip, g) : right(clip, g);
        }
        // A flat sum of pieces (gte * lt * line), not nested if(): FFmpeg's expression parser rejects a deep nest ("Missing ')' or
        // too many args") once a keyed curve has a hundred-odd pieces.
        StringBuilder sb = new StringBuilder();
        String time = reverse ? "(" + VolumeCurve.number(dur) + "-t)" : "t";
        for (int i = 0; i + 1 < ts.size(); i++) {
            double t0 = ts.get(i), t1 = ts.get(i + 1);
            if (sb.length() > 0) sb.append('+');
            sb.append("gte(").append(time).append(',').append(VolumeCurve.number(t0)).append(")*lt(").append(time).append(',').append(VolumeCurve.number(t1))
                    .append(")*(").append(VolumeCurve.number(vals[i])).append('+').append(VolumeCurve.number((vals[i + 1] - vals[i]) / (t1 - t0)))
                    .append("*(").append(time).append('-').append(VolumeCurve.number(t0)).append("))");
        }
        if (sb.length() > 0) sb.append('+');
        sb.append("gte(").append(time).append(',').append(VolumeCurve.number(ts.get(ts.size() - 1))).append(")*").append(VolumeCurve.number(vals[vals.length - 1]));
        return sb.toString();
    }
}
