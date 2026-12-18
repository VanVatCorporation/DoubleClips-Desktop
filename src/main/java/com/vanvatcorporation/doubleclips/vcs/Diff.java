package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What differs between two versions, by clip id and by field. A version of null means an empty timeline. */
public final class Diff {
    private Diff() {}

    public enum Kind { CLIP_ADDED, CLIP_REMOVED, CLIP_CHANGED, CLIP_MOVED_TRACK, TRACK_ADDED, TRACK_REMOVED, TRACK_CHANGED, SETTINGS_CHANGED }

    public static final class Change {
        public final Kind kind;
        /** The clip or track id ("" for settings). */
        public final String uid;
        public final String name;
        /** The fields that differ, for a changed clip. */
        public final List<String> fields;

        Change(Kind kind, String uid, String name, List<String> fields) {
            this.kind = kind; this.uid = uid; this.name = name; this.fields = fields;
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("kind", kind.name());
            o.addProperty("id", uid);
            if (name != null) o.addProperty("name", name);
            if (fields != null && !fields.isEmpty()) {
                JsonArray f = new JsonArray();
                fields.forEach(f::add);
                o.add("fields", f);
            }
            return o;
        }

        /** One line for a list ("Changed 'Intro': startTime, duration"). */
        public String describe() {
            String n = name == null || name.isEmpty() ? uid : name;
            switch (kind) {
                case CLIP_ADDED: return "Added clip \"" + n + "\"";
                case CLIP_REMOVED: return "Removed clip \"" + n + "\"";
                case CLIP_MOVED_TRACK: return "Moved clip \"" + n + "\" to another track";
                case CLIP_CHANGED: return "Changed \"" + n + "\": " + String.join(", ", fields);
                case TRACK_ADDED: return "Added a track";
                case TRACK_REMOVED: return "Removed a track";
                case TRACK_CHANGED: return "Changed a track (" + String.join(", ", fields) + ")";
                default: return "Changed the canvas settings: " + String.join(", ", fields);
            }
        }
    }

    public static List<Change> between(Snap older, Snap newer) {
        if (older == null) older = new Snap();
        if (newer == null) newer = new Snap();
        List<Change> out = new ArrayList<>();

        Map<String, Snap.TrackSnap> ot = new java.util.LinkedHashMap<>(), nt = new java.util.LinkedHashMap<>();
        for (Snap.TrackSnap t : older.tracks) ot.put(t.uid, t);
        for (Snap.TrackSnap t : newer.tracks) nt.put(t.uid, t);
        for (String id : nt.keySet()) {
            if (!ot.containsKey(id)) out.add(new Change(Kind.TRACK_ADDED, id, null, null));
            else if (ot.get(id).muted != nt.get(id).muted) out.add(new Change(Kind.TRACK_CHANGED, id, null, List.of("muted")));
        }
        for (String id : ot.keySet()) if (!nt.containsKey(id)) out.add(new Change(Kind.TRACK_REMOVED, id, null, null));

        Map<String, Snap.ClipSnap> oc = older.clipsById(), nc = newer.clipsById();
        Map<String, String> otc = older.trackOfClip(), ntc = newer.trackOfClip();
        for (Map.Entry<String, Snap.ClipSnap> e : nc.entrySet()) {
            Snap.ClipSnap a = oc.get(e.getKey()), b = e.getValue();
            if (a == null) { out.add(new Change(Kind.CLIP_ADDED, b.uid, b.name(), null)); continue; }
            if (!a.hash.equals(b.hash)) out.add(new Change(Kind.CLIP_CHANGED, b.uid, b.name(), changedFields(a.json, b.json)));
            if (!String.valueOf(otc.get(b.uid)).equals(String.valueOf(ntc.get(b.uid)))) out.add(new Change(Kind.CLIP_MOVED_TRACK, b.uid, b.name(), null));
        }
        for (Map.Entry<String, Snap.ClipSnap> e : oc.entrySet()) if (!nc.containsKey(e.getKey())) out.add(new Change(Kind.CLIP_REMOVED, e.getKey(), e.getValue().name(), null));

        if (!Canon.same(older.settings, newer.settings) && !(older.settings.size() == 0 && older.tracks.isEmpty() && older.clipsById().isEmpty())) {
            out.add(new Change(Kind.SETTINGS_CHANGED, "", null, changedFields(older.settings, newer.settings)));
        }
        return out;
    }

    /** The top-level keys whose values differ. */
    public static List<String> changedFields(JsonObject a, JsonObject b) {
        Set<String> keys = new LinkedHashSet<>(Canon.keys(a));
        keys.addAll(Canon.keys(b));
        List<String> out = new ArrayList<>();
        for (String k : keys) {
            JsonElement x = a == null ? null : a.get(k), y = b == null ? null : b.get(k);
            if (!Canon.same(x, y)) out.add(k);
        }
        java.util.Collections.sort(out);
        return out;
    }

    public static JsonArray toJson(List<Change> changes, int max) {
        JsonArray arr = new JsonArray();
        for (int i = 0; i < changes.size() && i < max; i++) arr.add(changes.get(i).toJson());
        return arr;
    }
}
