package com.vanvatcorporation.doubleclips.data.editing;

import com.vanvatcorporation.doubleclips.constants.Constants;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;

import java.util.ArrayList;
import java.util.List;

/**
 * The two curves a clip shows on the timeline itself, the way other editors do: OPACITY as a line across the picture of a video / image /
 * text clip, VOLUME as a line across the waveform of a video (with sound) or audio clip. This class is the maths and the edits behind them,
 * so the timeline view only draws and drags.
 *
 * <p>The curves are the clip's real properties, nothing new is stored: a clip that is not keyframed has one flat line (the plain
 * {@code valueOpacity} / {@code valueVolume}); a keyframed one has a point per keyframe that holds the property, and the line follows the
 * same interpolation as the preview and the export ({@link AnimatedProperty#getValueAtTime}, {@link VolumeCurve#gainAt}).
 * Keyframe times are seconds into the clip on the timeline ("local time").
 */
public final class ClipCurve {

    private ClipCurve() {}

    public enum Channel {
        OPACITY(ValueType.Opacity, 0f, 1f, "Opacity"),
        VOLUME(ValueType.Volume, 0f, 2f, "Volume");

        public final ValueType type;
        /** The lowest and highest value the line can be dragged to (the top of its band is {@code max}). */
        public final float min, max;
        public final String label;

        Channel(ValueType type, float min, float max, String label) {
            this.type = type;
            this.min = min;
            this.max = max;
            this.label = label;
        }

        public float clamp(float v) {
            if (Float.isNaN(v)) return min;
            return Math.max(min, Math.min(max, v));
        }
    }

    /** Which curves the clip shows (opacity first, as it is drawn above the volume). */
    public static List<Channel> channelsOf(Clip clip) {
        List<Channel> list = new ArrayList<>(2);
        if (clip == null || clip.type == null) return list;
        switch (clip.type) {
            case VIDEO -> {
                list.add(Channel.OPACITY);
                if (clip.isClipHasAudio) list.add(Channel.VOLUME);
            }
            case IMAGE, TEXT, SCENE_3D -> list.add(Channel.OPACITY);
            case AUDIO -> list.add(Channel.VOLUME);
            default -> { }
        }
        return list;
    }

    /**
     * Is this keyframe already shown as a point on one of the clip's curves, and nothing else? Such a keyframe gets no diamond of
     * its own on the clip (it would sit on top of the point). A keyframe that holds anything else, or every property, keeps its diamond.
     */
    public static boolean drawnAsCurvePoint(Clip clip, Keyframe k) {
        if (k == null || k.channels == null || k.channels.isEmpty()) return false;
        List<Channel> shown = channelsOf(clip);
        for (String name : k.channels) {
            boolean ok = false;
            for (Channel c : shown) if (c.type.channelName().equals(name)) { ok = true; break; }
            if (!ok) return false;
        }
        return true;
    }

    public static float plain(Clip clip, Channel ch) {
        return ch == Channel.VOLUME ? VolumeCurve.plain(clip) : clip.videoProperties.valueOpacity;
    }

    public static void setPlain(Clip clip, Channel ch, float value) {
        if (ch == Channel.VOLUME) clip.videoProperties.valueVolume = value;
        else clip.videoProperties.valueOpacity = value;
    }

    public static boolean animated(Clip clip, Channel ch) {
        if (clip.keyframes == null) return false;
        return ch == Channel.VOLUME ? VolumeCurve.isAnimated(clip) : clip.keyframes.isAnimated(ch.type);
    }

    /** The curve's value {@code local} seconds into the clip. */
    public static float valueAt(Clip clip, Channel ch, float local) {
        float global = clip.startTime + local;
        float v;
        if (ch == Channel.VOLUME) {
            v = VolumeCurve.gainAt(clip, global);
        } else {
            v = animated(clip, ch) ? clip.keyframes.getValueAtTime(clip, global, ch.type) : plain(clip, ch);
        }
        return Float.isNaN(v) || Float.isInfinite(v) ? 1f : v;
    }

    /** The keyframes that make the curve's points, in time order (empty when it is a flat line). */
    public static List<Keyframe> points(Clip clip, Channel ch) {
        if (!animated(clip, ch)) return new ArrayList<>();
        List<Keyframe> list = clip.keyframes.keyframesHolding(ch.type);
        list.sort((a, b) -> Float.compare(a.getLocalTime(), b.getLocalTime()));
        return list;
    }

    public static float pointValue(Clip clip, Channel ch, Keyframe k) {
        if (k.value == null) return plain(clip, ch);
        return k.value.getValue(ch.type);
    }

    public static void setPointValue(Clip clip, Channel ch, Keyframe k, float value) {
        if (k.value == null) return;
        k.value.setValue(ch.clamp(value), ch.type);
    }

    /**
     * Adds a point at {@code local} seconds on the curve, where the line is now (so the picture does not change). A flat curve starts
     * being animated by it.
     */
    public static Keyframe addPoint(Clip clip, Channel ch, float local, int fps) {
        if (clip.keyframes == null) return null;
        local = Math.max(0f, Math.min(clip.duration, local));
        float global = clip.startTime + local;
        float value = valueAt(clip, ch, local);
        if (!animated(clip, ch)) {
            if (ch == Channel.VOLUME) {
                // Old "all properties" keyframes never meant a volume: they let go of it first (as the Audio panel's diamond does).
                for (Keyframe k : new ArrayList<>(clip.keyframes.keyframes)) {
                    if (!k.holds(ValueType.Volume)) continue;
                    k.setHolds(ValueType.Volume, false);
                    if (k.holdsNothing()) clip.keyframes.keyframes.remove(k);
                }
                clip.volumeKeyed = true;
            }
            value = plain(clip, ch);
        }
        return clip.keyframes.setKey(clip, global, ch.type, value, fps);
    }

    /** Takes a point off the curve; the last one leaves the line flat at the value it had. */
    public static void removePoint(Clip clip, Channel ch, Keyframe key) {
        if (clip.keyframes == null || key == null || !key.holds(ch.type)) return;
        boolean last = clip.keyframes.holderCount(ch.type) == 1;
        if (last) setPlain(clip, ch, pointValue(clip, ch, key));
        key.setHolds(ch.type, false);
        if (key.holdsNothing()) clip.keyframes.keyframes.remove(key);
        if (last && ch == Channel.VOLUME) clip.volumeKeyed = false;
    }

    /** Moves a point in time, never past its neighbours on the same curve nor out of the clip. */
    public static void movePoint(Clip clip, Channel ch, Keyframe key, float local, int fps) {
        List<Keyframe> pts = points(clip, ch);
        float gap = (float) Constants.TRACK_CLIPS_MINIMUM_KEYFRAME_SPACE_SECONDS * 2f;
        float lo = 0f, hi = clip.duration;
        int i = pts.indexOf(key);
        if (i > 0) lo = pts.get(i - 1).getLocalTime() + gap;
        if (i >= 0 && i < pts.size() - 1) hi = pts.get(i + 1).getLocalTime() - gap;
        if (hi < lo) hi = lo;
        key.setLocalTime(Math.max(lo, Math.min(hi, local)));
        clip.keyframes.sortKeyframe();
    }

    /** What an edit changes, for one undo step: the keyframes with their values, the static look and the "volume is keyed" flag. */
    public static final class Snap {
        private final KeyframesSnapshot keys;
        private final boolean volumeKeyed;

        private Snap(KeyframesSnapshot keys, boolean volumeKeyed) {
            this.keys = keys;
            this.volumeKeyed = volumeKeyed;
        }

        public static Snap of(Clip clip) {
            return new Snap(KeyframesSnapshot.of(clip), clip.volumeKeyed);
        }

        public void restore(Clip clip) {
            keys.restore(clip);
            clip.volumeKeyed = volumeKeyed;
        }
    }
}
