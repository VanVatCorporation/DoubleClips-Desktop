package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.google.gson.annotations.Expose;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;

/**
 * Trigger markers (Advanced editing, experimental): the moments a script can react to, shown in a strip above the timeline ruler.
 *   clip        a clip starts (Script clips do not count); clips that start together are one marker
 *   transition  a clip starts with a transition from the clip before it on its track (instead of "clip")
 *   playhead    a marker the user put at the playhead; the only kind that is saved ({@code Timeline.triggers})
 * Scripts read them with timeline.triggers and timeline.lastTrigger(type), see {@link ScriptFrame}. Same rules in Triggers.swift (iOS).
 */
public final class Triggers {
    private Triggers() {}

    public static final String CLIP = "clip", TRANSITION = "transition", PLAYHEAD = "playhead";

    /** A marker the user made. */
    public static final class Marker implements Serializable {
        @Expose public float time;
        @Expose public String name;
        public Marker() {}
        public Marker(float time, String name) { this.time = time; this.name = name; }
    }

    public static final class Trigger {
        public final float time;
        public final String type, name;
        Trigger(float time, String type, String name) { this.time = time; this.type = type; this.name = name == null ? "" : name; }
    }

    private static int ms(float time) { return Math.round(time * 1000); }

    /** Every trigger of the timeline, in time order. */
    public static List<Trigger> of(Timeline timeline) {
        TreeMap<Integer, Trigger> starts = new TreeMap<>();
        if (timeline == null) return new ArrayList<>();
        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;
            List<Clip> clips = new ArrayList<>();
            for (Clip c : track.clips) if (c != null && c.type != ClipType.SCRIPT && c.duration > 0) clips.add(c);
            Collections.sort(clips, (x, y) -> Float.compare(x.startTime, y.startTime));
            Clip before = null;
            for (Clip c : clips) {
                boolean joined = before != null && before.endTransitionEnabled && before.endTransition != null
                        && Math.abs(c.startTime - (before.startTime + before.duration)) <= TransitionTiming.ADJACENT_TOLERANCE_SECONDS;
                Trigger there = starts.get(ms(c.startTime));
                if (there == null || (joined && there.type.equals(CLIP)))
                    starts.put(ms(c.startTime), new Trigger(c.startTime, joined ? TRANSITION : CLIP, c.getClipName()));
                before = c;
            }
        }
        List<Trigger> out = new ArrayList<>(starts.values());
        if (timeline.triggers != null) for (Marker m : timeline.triggers) if (m != null) out.add(new Trigger(m.time, PLAYHEAD, m.name));
        Collections.sort(out, (x, y) -> Integer.compare(ms(x.time), ms(y.time)));   // stable: a marker comes after the clip it sits on
        return out;
    }

    /** The markers after pressing the button at `time`: the one there is taken away, or a new one is added. Null when none is left. */
    public static List<Marker> toggled(List<Marker> now, float time, float fps) {
        List<Marker> out = new ArrayList<>();
        boolean removed = false;
        int highest = 0;
        if (now != null) for (Marker m : now) {
            if (m == null) continue;
            if (Math.abs(m.time - time) <= 0.5f / Math.max(1, fps)) { removed = true; continue; }
            out.add(m);
            if (m.name != null && m.name.matches("Marker \\d{1,6}")) highest = Math.max(highest, Integer.parseInt(m.name.substring(7)));
        }
        if (!removed) out.add(new Marker(time, "Marker " + (highest + 1)));
        Collections.sort(out, (x, y) -> Float.compare(x.time, y.time));
        return out.isEmpty() ? null : out;
    }

    /** The last trigger of this type (null = any) at or before t, or null. */
    static Trigger last(List<Trigger> all, String type, float t) {
        Trigger found = null;
        for (Trigger x : all) {
            if (ms(x.time) > ms(t)) break;
            if (type == null || x.type.equals(type)) found = x;
        }
        return found;
    }
}
