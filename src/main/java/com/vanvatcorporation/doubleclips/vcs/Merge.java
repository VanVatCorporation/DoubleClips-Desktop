package com.vanvatcorporation.doubleclips.vcs;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A three-way merge by clip id: {@code base} is the version both sides started from, {@code ours} and {@code theirs} what each did.
 * A clip only one side touched takes that side's version; a clip both touched is merged field by field, and a field both changed to
 * different values is a conflict, resolved with OUR value and reported. A clip one side deleted and the other changed is kept (the
 * change wins over the delete, so nothing is lost silently) and reported. Tracks merge by id the same way.
 */
public final class Merge {
    private Merge() {}

    public static final class Conflict {
        public final String uid, name, field, note;
        Conflict(String uid, String name, String field, String note) { this.uid = uid; this.name = name; this.field = field; this.note = note; }
        public String describe() { return "\"" + (name == null || name.isEmpty() ? uid : name) + "\"" + (field == null ? "" : " / " + field) + ": " + note; }
    }

    public static final class Result {
        public final Snap merged;
        public final List<Conflict> conflicts;
        Result(Snap merged, List<Conflict> conflicts) { this.merged = merged; this.conflicts = conflicts; }
    }

    public static Result merge(Snap base, Snap ours, Snap theirs) {
        if (base == null) base = new Snap();
        List<Conflict> conflicts = new ArrayList<>();
        Snap out = new Snap();
        out.settings = mergeFields(base.settings, ours.settings, theirs.settings, conflicts, "", "canvas settings");

        // tracks
        Map<String, Snap.TrackSnap> bt = byId(base), ot = byId(ours), tt = byId(theirs);
        Set<String> trackOrder = new LinkedHashSet<>();
        for (Snap.TrackSnap t : ours.tracks) trackOrder.add(t.uid);
        for (Snap.TrackSnap t : theirs.tracks) trackOrder.add(t.uid);
        Map<String, Snap.TrackSnap> merged = new LinkedHashMap<>();
        for (String id : trackOrder) {
            Snap.TrackSnap b = bt.get(id), o = ot.get(id), t = tt.get(id);
            // deleted by one side, untouched by the other: gone
            if (b != null && o == null && t != null && t.muted == b.muted) continue;
            if (b != null && t == null && o != null && o.muted == b.muted) continue;
            Snap.TrackSnap m = new Snap.TrackSnap();
            m.uid = id;
            boolean bm = b != null && b.muted, om = o != null ? o.muted : (t != null && t.muted), tm = t != null ? t.muted : om;
            m.muted = om == tm ? om : (om == bm ? tm : om);
            merged.put(id, m);
        }
        if (merged.isEmpty() && !trackOrder.isEmpty()) {   // never end up with no track at all
            String id = trackOrder.iterator().next();
            Snap.TrackSnap m = new Snap.TrackSnap();
            m.uid = id;
            merged.put(id, m);
        }

        // clips
        Map<String, Snap.ClipSnap> bc = base.clipsById(), oc = ours.clipsById(), tc = theirs.clipsById();
        Map<String, String> btc = base.trackOfClip(), otc = ours.trackOfClip(), ttc = theirs.trackOfClip();
        Set<String> ids = new LinkedHashSet<>(oc.keySet());
        ids.addAll(tc.keySet());
        ids.addAll(bc.keySet());
        for (String id : ids) {
            Snap.ClipSnap b = bc.get(id), o = oc.get(id), t = tc.get(id);
            JsonObject json;
            String name = (o != null ? o : t != null ? t : b).name();
            if (hashOf(o).equals(hashOf(t))) json = o == null ? null : o.json;
            else if (hashOf(o).equals(hashOf(b))) json = t == null ? null : t.json;
            else if (hashOf(t).equals(hashOf(b))) json = o == null ? null : o.json;
            else if (o == null || t == null) {
                json = (o != null ? o : t).json;
                conflicts.add(new Conflict(id, name, null, I18n.t("deleted on one side and changed on the other: kept the changed one")));
            } else {
                json = mergeFields(b == null ? new JsonObject() : b.json, o.json, t.json, conflicts, id, name);
            }
            if (json == null) continue;

            String trackId = pick(btc.get(id), otc.get(id), ttc.get(id));
            if (trackId != null && otc.get(id) != null && ttc.get(id) != null && !trackId.equals(otc.get(id)) && !trackId.equals(ttc.get(id))) {
                conflicts.add(new Conflict(id, name, "track", I18n.t("moved to different tracks: kept yours")));
                trackId = otc.get(id);
            }
            if (trackId == null || !merged.containsKey(trackId)) {
                String fallback = otc.get(id) != null && merged.containsKey(otc.get(id)) ? otc.get(id)
                        : ttc.get(id) != null && merged.containsKey(ttc.get(id)) ? ttc.get(id) : merged.keySet().iterator().next();
                trackId = fallback;
            }
            JsonObject finalJson = json;
            Snap.ClipSnap placed = Snap.ofJson(finalJson);
            merged.get(trackId).clips.add(placed);
        }
        for (Snap.TrackSnap m : merged.values()) {
            m.clips.sort((x, y) -> {
                int c = Double.compare(num(x.json, "startTime"), num(y.json, "startTime"));
                return c != 0 ? c : x.uid.compareTo(y.uid);
            });
            out.tracks.add(m);
        }
        return new Result(out, conflicts);
    }

    private static Map<String, Snap.TrackSnap> byId(Snap s) {
        Map<String, Snap.TrackSnap> m = new LinkedHashMap<>();
        for (Snap.TrackSnap t : s.tracks) m.put(t.uid, t);
        return m;
    }

    private static String hashOf(Snap.ClipSnap c) { return c == null ? "-" : c.hash; }

    /** Three-way pick of a plain value; null when nobody has it. */
    private static String pick(String b, String o, String t) {
        if (java.util.Objects.equals(o, t)) return o;
        if (java.util.Objects.equals(o, b)) return t;
        if (java.util.Objects.equals(t, b)) return o;
        return o;
    }

    private static double num(JsonObject o, String k) {
        try { return o.has(k) ? o.get(k).getAsDouble() : 0; } catch (RuntimeException e) { return 0; }
    }

    private static JsonObject mergeFields(JsonObject base, JsonObject ours, JsonObject theirs, List<Conflict> conflicts, String uid, String name) {
        JsonObject out = new JsonObject();
        Set<String> keys = new LinkedHashSet<>(Canon.keys(ours));
        keys.addAll(Canon.keys(theirs));
        keys.addAll(Canon.keys(base));
        for (String k : keys) {
            JsonElement b = base == null ? null : base.get(k), o = ours == null ? null : ours.get(k), t = theirs == null ? null : theirs.get(k);
            JsonElement v;
            if (Canon.same(o, t)) v = o;
            else if (Canon.same(o, b)) v = t;
            else if (Canon.same(t, b)) v = o;
            else { v = o; conflicts.add(new Conflict(uid, name, k, I18n.t("changed on both sides: kept yours"))); }
            if (v != null && !v.isJsonNull()) out.add(k, v.deepCopy());
        }
        return out;
    }
}
