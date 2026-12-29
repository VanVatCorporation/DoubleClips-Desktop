package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.EasingType;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframeChannels;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;

import java.util.ArrayList;
import java.util.List;

/** A {@link SpeedCurve} on a clip: written as its Speed keyframes and read back from them. */
public final class SpeedCurveKeys {

    private SpeedCurveKeys() {}

    /** The seconds of footage the clip plays. */
    public static double footage(Clip clip) { return Math.max(0, clip.originalDuration - clip.startClipTrim - clip.endClipTrim); }

    /** The clip's curve, or null when its speed doesn't change over time. */
    public static SpeedCurve read(Clip clip) {
        if (!clip.keyframes.isAnimated(ValueType.Speed)) return null;
        List<Float> times = new ArrayList<>();
        for (Keyframe k : clip.keyframes.keyframesHolding(ValueType.Speed)) times.add(k.getLocalTime());
        var map = clip.timeMap();
        return SpeedCurve.fromKeys(times, map::speedAt, map::sourceOffset, clip.duration, footage(clip));
    }

    /** Gives the clip this curve (null = plain 1x) in place of any speed it had, and the timeline length that goes with it. */
    public static void write(Clip clip, SpeedCurve curve, int frameRate) {
        List<Keyframe> left = new ArrayList<>();
        for (Keyframe original : clip.keyframes.keyframes) {
            Keyframe k = new Keyframe(original);   // undo snapshots hold the old objects
            k.setHolds(ValueType.Speed, false);
            if (!KeyframeChannels.holdsNothing(k.channels)) left.add(k);
        }
        clip.keyframes.keyframes.clear();
        clip.keyframes.keyframes.addAll(left);
        clip.videoProperties.valueSpeed = 1f;
        if (curve != null) {
            for (float[] key : curve.keys(footage(clip))) {
                float time = frameRate > 0 ? Math.round(key[0] * frameRate) / (float) frameRate : key[0];   // keyframes live on the frame grid
                Keyframe k = clip.keyframes.getKeyframeAtTime(clip, clip.startTime + time);
                if (k == null) {
                    k = new Keyframe(time, clip.keyframes.resolve(clip, clip.startTime + time), EasingType.EASE_IN_OUT_SINE);
                    k.setLocalFrame(Math.round(time * frameRate));
                    k.channels = new ArrayList<>();
                    clip.keyframes.keyframes.add(k);
                    clip.keyframes.sortKeyframe();
                }
                k.setHolds(ValueType.Speed, true);
                k.value.setValue(key[1], ValueType.Speed);
            }
        }
        clip.refitDuration();
    }
}
