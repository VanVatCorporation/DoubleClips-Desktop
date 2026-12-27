package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.EditStyle;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.vanvatcorporation.doubleclips.mcp.McpArgs.r;

/**
 * An edit told as a whole, for an AI to learn from: every clip in the order it appears with all its settings, and what repeats - the
 * rhythm of the cuts, which effect lands on them, how texts look. Reads only.
 */
final class McpLearn {
    private McpLearn() {}

    /** Clips described in one answer; the rest is asked for with "first". */
    static final int PAGE = 150;

    static JsonObject clips(Timeline tl, McpSections.Place at, McpIds ids, boolean names, int first) {
        List<Clip> all = EditStyle.inOrder(tl);
        Map<Clip, String> slots = EditStyle.slotsOf(all);
        JsonObject o = new JsonObject();
        JsonArray list = new JsonArray();
        int end = Math.min(all.size(), first - 1 + PAGE);
        for (int i = Math.max(0, first - 1); i < end; i++) {
            Clip c = all.get(i);
            JsonObject one = new JsonObject();
            one.addProperty("n", i + 1);
            if (ids != null) one.addProperty("id", ids.of(c, "c"));
            one.addProperty("type", String.valueOf(c.type).toLowerCase(java.util.Locale.ROOT));
            one.addProperty("track", c.trackIndex);
            one.addProperty("start", r(c.startTime));
            one.addProperty("duration", r(c.duration));
            if (slots.containsKey(c)) {
                one.addProperty("media", slots.get(c));
                if (names) one.addProperty("file", c.getClipName());
                if (names && c.type != ClipType.IMAGE) one.addProperty("fromSecondOfFile", r(c.startClipTrim));
            }
            if (c.groupId != null) one.addProperty("group", c.groupId);
            JsonObject settings = McpSections.read(c, at);
            if (settings.size() > 0) one.add("settings", settings);
            list.add(one);
        }
        o.addProperty("clipCount", all.size());
        o.add("clips", list);
        if (end < all.size()) o.addProperty("more", "Clips " + (end + 1) + " to " + all.size() + " are left: ask again with first = " + (end + 1) + ".");
        return o;
    }

    // ── what repeats ──────────────────────────────────────────────────────────────────────────────────

    static JsonObject patterns(Timeline tl, McpSections.Place at) {
        JsonObject o = new JsonObject();
        List<Clip> all = EditStyle.inOrder(tl);
        List<Clip> shots = shots(tl);
        List<Double> cuts = new ArrayList<>(), lengths = new ArrayList<>();
        for (Clip c : shots) { cuts.add((double) c.startTime); lengths.add((double) c.duration); }

        if (!shots.isEmpty()) {
            JsonObject s = new JsonObject();
            s.addProperty("track", shots.get(0).trackIndex);
            s.addProperty("count", shots.size());
            List<Double> sorted = new ArrayList<>(lengths);
            Collections.sort(sorted);
            s.addProperty("shortestSeconds", r(sorted.get(0)));
            s.addProperty("medianSeconds", r(sorted.get(sorted.size() / 2)));
            s.addProperty("longestSeconds", r(sorted.get(sorted.size() - 1)));
            double beat = beat(lengths);
            if (beat > 0) s.addProperty("lengthsAreMultiplesOfSeconds", r(beat));
            JsonArray pace = new JsonArray();       // cuts per tenth of the video: where it speeds up
            double total = Math.max(0.001, tl.duration);
            for (int i = 0; i < 10; i++) {
                int n = 0;
                for (double c : cuts) if (c >= total * i / 10 && (c < total * (i + 1) / 10 || i == 9)) n++;
                pace.add(n);
            }
            s.add("cutsPerTenthOfTheVideo", pace);
            o.add("mainShots", s);
        }

        TreeMap<String, List<double[]>> transitions = new TreeMap<>(), effects = new TreeMap<>(), animations = new TreeMap<>();
        int joints = 0, graded = 0, pictures = 0, curved = 0, timed = 0, masked = 0, moving = 0;
        TreeMap<String, Integer> blends = new TreeMap<>(), texts = new TreeMap<>(), curves = new TreeMap<>(), types = new TreeMap<>();
        for (Clip c : all) {
            types.merge(String.valueOf(c.type).toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
            if (at.next(c) != null) joints++;
            JsonElement t = McpSections.read(c, "transition", at);
            if (t != null) note(transitions, t.getAsJsonObject().get("style").getAsString(), c.endTransition.duration, 0);
            JsonElement f = McpSections.read(c, "effect", at);
            if (f != null) {
                JsonObject e = f.getAsJsonObject();
                double from = c.startTime + (e.has("from") ? e.get("from").getAsDouble() : 0);
                double length = e.has("length") ? e.get("length").getAsDouble() : c.duration - (from - c.startTime);
                note(effects, e.get("id").getAsString(), length, onCut(from, cuts) ? 1 : 0);
            }
            JsonElement a = McpSections.read(c, "animations", at);
            if (a != null) for (Map.Entry<String, JsonElement> e : a.getAsJsonObject().entrySet()) {
                note(animations, e.getKey() + ": " + e.getValue().getAsJsonObject().get("type").getAsString(), e.getValue().getAsJsonObject().get("duration").getAsDouble(), 0);
            }
            if (c.type == ClipType.VIDEO || c.type == ClipType.IMAGE) { pictures++; if (c.colorGrade != null) graded++; }
            if (McpSections.timed(c)) {
                timed++;
                JsonElement s = McpSections.read(c, "speed", at);
                if (s != null) { curved++; curves.merge(s.getAsJsonObject().has("preset") ? s.getAsJsonObject().get("preset").getAsString() : s.getAsJsonObject().has("curve") ? "own curve" : "steady", 1, Integer::sum); }
            }
            if (c.hasMasks()) masked++;
            if (McpSections.visual(c) && c.hasAnimatedProperties()) moving++;
            JsonElement b = McpSections.read(c, "blend", at);
            if (b != null) blends.merge(b.getAsString(), 1, Integer::sum);
            if (c.type == ClipType.TEXT) {
                JsonObject s = McpSections.read(c, "text", at).getAsJsonObject();
                texts.merge((s.has("font") ? s.get("font").getAsString() : "default font") + ", size " + s.get("fontSize").getAsString() + ", " + s.get("color").getAsString(), 1, Integer::sum);
            }
        }
        o.add("clipTypes", counts(types));
        if (joints > 0) o.addProperty("placesWhereClipsTouch", joints);
        summary(o, "transitions", transitions, false);
        summary(o, "effects", effects, true);
        summary(o, "animations", animations, false);
        if (!texts.isEmpty()) o.add("textLooks", counts(texts));
        if (!blends.isEmpty()) o.add("blendModes", counts(blends));
        if (!curves.isEmpty()) o.add("speeds", counts(curves));
        if (graded > 0) o.addProperty("colorGraded", graded + " of " + pictures + " pictures");
        if (curved > 0) o.addProperty("speedChanged", curved + " of " + timed + " clips");
        if (moving > 0) o.addProperty("clipsWithKeyframes", moving);
        if (masked > 0) o.addProperty("clipsWithMasks", masked);
        return o;
    }

    /** The clips that carry the picture: the video and image clips of the track that shows them longest. */
    static List<Clip> shots(Timeline tl) {
        List<Clip> best = new ArrayList<>();
        double most = 0;
        for (com.vanvatcorporation.doubleclips.data.editing.Track t : tl.tracks) {
            List<Clip> own = new ArrayList<>();
            double seconds = 0;
            for (Clip c : t.clips) if (c.type == ClipType.VIDEO || c.type == ClipType.IMAGE) { own.add(c); seconds += c.duration; }
            if (seconds > most) { most = seconds; best = own; }
        }
        best.sort((a, b) -> Float.compare(a.startTime, b.startTime));
        return best;
    }

    private static boolean onCut(double time, List<Double> cuts) {
        for (double c : cuts) if (Math.abs(c - time) <= 0.1) return true;
        return false;
    }

    /** The longest step (0.25 to 2 s) that at least 8 of 10 lengths are a multiple of, within a frame; 0 = the cuts follow none. */
    static double beat(List<Double> lengths) {
        if (lengths.size() < 5) return 0;
        for (int ms = 2000; ms >= 250; ms -= 5) {
            double step = ms / 1000.0;
            int fit = 0;
            for (double l : lengths) if (l > step / 2 && Math.abs(l - Math.round(l / step) * step) <= 0.02) fit++;
            if (fit < lengths.size() * 0.8) continue;
            double sum = 0;       // the step itself, from the lengths that follow it
            long beats = 0;
            for (double l : lengths) {
                long n = Math.round(l / step);
                if (n > 0 && Math.abs(l - n * step) <= 0.02) { sum += l; beats += n; }
            }
            return sum / beats;
        }
        return 0;
    }

    private static void note(TreeMap<String, List<double[]>> all, String what, double seconds, double onCut) {
        all.computeIfAbsent(what, k -> new ArrayList<>()).add(new double[]{seconds, onCut});
    }

    private static void summary(JsonObject o, String key, TreeMap<String, List<double[]>> all, boolean cuts) {
        if (all.isEmpty()) return;
        JsonObject out = new JsonObject();
        all.forEach((what, uses) -> {
            JsonObject one = new JsonObject();
            double seconds = 0, on = 0;
            for (double[] u : uses) { seconds += u[0]; on += u[1]; }
            one.addProperty("times", uses.size());
            one.addProperty("averageSeconds", r(seconds / uses.size()));
            if (cuts) one.addProperty("startOnACut", (int) on);
            out.add(what, one);
        });
        o.add(key, out);
    }

    private static JsonObject counts(TreeMap<String, Integer> m) {
        JsonObject o = new JsonObject();
        m.forEach(o::addProperty);
        return o;
    }

    static JsonObject canvas(VideoSettings v) {
        JsonObject o = new JsonObject();
        o.addProperty("width", v.videoWidth);
        o.addProperty("height", v.videoHeight);
        o.addProperty("frameRate", v.frameRate);
        return o;
    }
}
