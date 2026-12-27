package com.vanvatcorporation.doubleclips.vcs;


import com.vanvatcorporation.doubleclips.i18n.I18n;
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
                case CLIP_ADDED: return I18n.f("Added clip \"%s\"", n);
                case CLIP_REMOVED: return I18n.f("Removed clip \"%s\"", n);
                case CLIP_MOVED_TRACK: return I18n.f("Moved clip \"%s\" to another track", n);
                case CLIP_CHANGED: return I18n.f("Changed \"%s\": %s", n, String.join(", ", fields));
                case TRACK_ADDED: return I18n.t("Added a track");
                case TRACK_REMOVED: return I18n.t("Removed a track");
                case TRACK_CHANGED: return I18n.f("Changed a track (%s)", String.join(", ", fields));
                default: return I18n.f("Changed the canvas settings: %s", String.join(", ", fields));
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
            List<String> fields = a.hash.equals(b.hash) ? List.of() : changedClipFields(a.json, b.json);
            if (!fields.isEmpty()) out.add(new Change(Kind.CLIP_CHANGED, b.uid, b.name(), fields));
            if (!String.valueOf(otc.get(b.uid)).equals(String.valueOf(ntc.get(b.uid)))) out.add(new Change(Kind.CLIP_MOVED_TRACK, b.uid, b.name(), null));
        }
        for (Map.Entry<String, Snap.ClipSnap> e : oc.entrySet()) if (!nc.containsKey(e.getKey())) out.add(new Change(Kind.CLIP_REMOVED, e.getKey(), e.getValue().name(), null));

        if (!Canon.same(older.settings, newer.settings) && !(older.settings.size() == 0 && older.tracks.isEmpty() && older.clipsById().isEmpty())) {
            out.add(new Change(Kind.SETTINGS_CHANGED, "", null, changedFields(older.settings, newer.settings)));
        }
        return out;
    }

    /**
     * The fields of a clip that differ. A version saved before a field existed doesn't have it: that is the value the field gets when
     * the version is loaded, not a change.
     */
    public static List<String> changedClipFields(JsonObject a, JsonObject b) {
        List<String> raw = changedFields(a, b);
        if (raw.isEmpty()) return raw;
        try {
            JsonObject loadedA = ClipSnapshot.capture(ClipSnapshot.create(a)), loadedB = ClipSnapshot.capture(ClipSnapshot.create(b));
            List<String> out = new ArrayList<>();
            for (String k : raw) {
                // As loaded, the new field may also sit deeper (in a keyframe). A field this app doesn't know: as the versions have it.
                boolean known = loadedA.has(k) || loadedB.has(k);
                if (!known || !Canon.same(loadedA.get(k), loadedB.get(k))) out.add(k);
            }
            return out;
        } catch (RuntimeException e) {
            return raw;   // a clip this app can't read: what the versions say
        }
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
