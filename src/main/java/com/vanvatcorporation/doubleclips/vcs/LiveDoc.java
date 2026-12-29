package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A project as a flat map, the form live editing sends around: {@code c/<clip>} and {@code t/<track>} say that a clip / track exists,
 * {@code c/<clip>/@track} where it sits, {@code c/<clip>/videoProperties.valuePosX} one field of it, {@code t/<track>/order} and
 * {@code /muted}, {@code s/<field>} a video setting, {@code m/<clip name>} a media file's entry on the remote. A change is a set of keys
 * (JSON null = remove). Lists (keyframes, masks) are one value.
 */
public final class LiveDoc {
    private LiveDoc() {}

    public static TreeMap<String, JsonElement> flatten(Snap snap) {
        TreeMap<String, JsonElement> out = new TreeMap<>();
        for (String k : snap.settings.keySet()) put(out, "s/" + escape(k), snap.settings.get(k));
        int order = 0;
        for (Snap.TrackSnap t : snap.tracks) {
            String tk = "t/" + t.uid;
            out.put(tk, new JsonPrimitive(1));
            out.put(tk + "/order", new JsonPrimitive(order++));
            out.put(tk + "/muted", new JsonPrimitive(t.muted));
            for (Snap.ClipSnap c : t.clips) {
                String ck = "c/" + c.uid;
                out.put(ck, new JsonPrimitive(1));
                out.put(ck + "/@track", new JsonPrimitive(t.uid));
                for (String f : c.json.keySet()) if (!f.equals("uid")) put(out, ck + "/" + escape(f), c.json.get(f));
            }
        }
        return out;
    }

    private static void put(Map<String, JsonElement> out, String key, JsonElement v) {
        if (v == null || v.isJsonNull()) return;
        if (v.isJsonObject() && v.getAsJsonObject().size() > 0) {
            for (String k : v.getAsJsonObject().keySet()) put(out, key + "." + escape(k), v.getAsJsonObject().get(k));
        } else out.put(key, v);
    }

    private static String escape(String k) { return k.replace("~", "~0").replace(".", "~1").replace("/", "~2"); }
    private static String unescape(String k) { return k.replace("~2", "/").replace("~1", ".").replace("~0", "~"); }

    /** The version a map stands for. Anything that makes no sense in it (a clip on a track that is gone) is put somewhere safe, the same way everywhere. */
    public static Snap build(Map<String, JsonElement> doc) {
        Snap s = new Snap();
        TreeMap<String, JsonObject> clips = new TreeMap<>();
        TreeMap<String, Snap.TrackSnap> tracks = new TreeMap<>();
        Map<String, String> trackOf = new TreeMap<>();
        Map<String, Double> order = new TreeMap<>();
        for (Map.Entry<String, JsonElement> e : new TreeMap<>(doc).entrySet()) {   // sorted: an item comes before its fields
            String k = e.getKey();
            JsonElement v = e.getValue();
            char kind = k.charAt(0);
            String rest = k.substring(2);
            if (kind == 's') { set(s.settings, rest, v); continue; }
            if (kind != 'c' && kind != 't') continue;
            int slash = rest.indexOf('/');
            String id = slash < 0 ? rest : rest.substring(0, slash), field = slash < 0 ? null : rest.substring(slash + 1);
            if (kind == 't') {
                if (field == null) { Snap.TrackSnap t = new Snap.TrackSnap(); t.uid = id; tracks.put(id, t); }
                else if (!tracks.containsKey(id) || !v.isJsonPrimitive()) continue;
                else if (field.equals("muted")) tracks.get(id).muted = v.getAsBoolean();
                else if (field.equals("order") && v.getAsJsonPrimitive().isNumber()) order.put(id, v.getAsDouble());
            } else {
                if (field == null) { JsonObject c = new JsonObject(); c.addProperty("uid", id); clips.put(id, c); }
                else if (!clips.containsKey(id)) continue;
                else if (field.equals("@track")) { if (v.isJsonPrimitive()) trackOf.put(id, v.getAsString()); }
                else if (!field.equals("uid")) set(clips.get(id), field, v);
            }
        }
        List<Snap.TrackSnap> ordered = new ArrayList<>(tracks.values());
        ordered.sort(java.util.Comparator.<Snap.TrackSnap>comparingDouble(t -> order.getOrDefault(t.uid, 1e9)).thenComparing(t -> t.uid));
        if (ordered.isEmpty()) { Snap.TrackSnap t = new Snap.TrackSnap(); t.uid = "main"; ordered.add(t); tracks.put(t.uid, t); }
        for (Map.Entry<String, JsonObject> c : clips.entrySet()) {
            if (!c.getValue().has("type")) continue;   // half a clip: its other fields are still on their way
            Snap.TrackSnap t = tracks.get(trackOf.get(c.getKey()) == null ? "" : trackOf.get(c.getKey()));
            (t == null ? ordered.get(0) : t).clips.add(Snap.ofJson(c.getValue()));
        }
        for (Snap.TrackSnap t : ordered) {
            t.clips.sort(java.util.Comparator.<Snap.ClipSnap>comparingDouble(c -> start(c.json)).thenComparing(c -> c.uid));
            s.tracks.add(t);
        }
        return s;
    }

    private static double start(JsonObject clip) {
        try { return clip.has("startTime") ? clip.get("startTime").getAsDouble() : 0; } catch (RuntimeException e) { return 0; }
    }

    private static void set(JsonObject into, String path, JsonElement v) {
        String[] parts = path.split("\\.", -1);
        JsonObject at = into;
        for (int i = 0; i < parts.length - 1; i++) {
            String p = unescape(parts[i]);
            if (!at.has(p) || !at.get(p).isJsonObject()) at.add(p, new JsonObject());
            at = at.getAsJsonObject(p);
        }
        at.add(unescape(parts[parts.length - 1]), v.deepCopy());
    }

    /** What turns {@code from} into {@code to}. A removed clip is one key, not one per field. */
    public static TreeMap<String, JsonElement> diff(Map<String, JsonElement> from, Map<String, JsonElement> to) {
        TreeMap<String, JsonElement> out = new TreeMap<>();
        for (Map.Entry<String, JsonElement> e : to.entrySet()) if (!same(e.getValue(), from.get(e.getKey()))) out.put(e.getKey(), e.getValue());
        for (String k : from.keySet()) {
            if (to.containsKey(k)) continue;
            String item = itemOf(k);
            if (item != null && !to.containsKey(item)) continue;
            out.put(k, JsonNull.INSTANCE);
        }
        return out;
    }

    /** Numbers are compared as written: a float 0.1 and the text 0.1 that came over the network are the same. */
    private static boolean same(JsonElement a, JsonElement b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) return a.getAsJsonPrimitive().isString() == b.getAsJsonPrimitive().isString() && a.getAsString().equals(b.getAsString());
        return Canon.same(a, b);
    }

    private static boolean isItem(String k) { return (k.startsWith("c/") || k.startsWith("t/")) && k.indexOf('/', 2) < 0; }

    private static String itemOf(String k) {
        if (!k.startsWith("c/") && !k.startsWith("t/")) return null;
        int slash = k.indexOf('/', 2);
        return slash < 0 ? null : k.substring(0, slash);
    }

    /** Carries out a change. The server does exactly the same (LiveHub.Apply), so everybody's map stays equal. */
    public static void apply(TreeMap<String, JsonElement> doc, Map<String, JsonElement> set) {
        for (Map.Entry<String, JsonElement> e : set.entrySet()) {
            if (!isItem(e.getKey())) continue;
            if (e.getValue().isJsonNull()) { doc.remove(e.getKey()); doc.subMap(e.getKey() + "/", e.getKey() + "0").clear(); }   // '0' follows '/'
            else doc.put(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, JsonElement> e : set.entrySet()) {
            if (isItem(e.getKey())) continue;
            String item = itemOf(e.getKey());
            if (item != null && !doc.containsKey(item)) continue;
            if (e.getValue().isJsonNull()) doc.remove(e.getKey()); else doc.put(e.getKey(), e.getValue());
        }
    }

    /** The clips a change touches, by id. */
    public static java.util.Set<String> clipsOf(Map<String, JsonElement> set) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String k : set.keySet()) if (k.startsWith("c/")) { int s = k.indexOf('/', 2); out.add(s < 0 ? k.substring(2) : k.substring(2, s)); }
        return out;
    }
}
