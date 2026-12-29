package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** One saved version: who, when, why, which tree, and what came before it. Its id is the hash of its own content. */
public final class Commit {
    public String id;
    public final List<String> parents = new ArrayList<>();
    /** The person ("@alan") who made it. */
    public String author = "";
    /** The AI app it was made through ("Claude"), or null. Shown as "@alan via Claude". */
    public String via;
    public String message = "";
    public long timeMs;
    /** Hash of the tree object. */
    public String tree = "";
    /** What changed against the first parent, as {@link Diff.Change} JSON (kept short: at most 200). */
    public JsonArray changes = new JsonArray();

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("type", "commit");
        JsonArray p = new JsonArray();
        parents.forEach(p::add);
        o.add("parents", p);
        o.addProperty("author", author);
        if (via != null) o.addProperty("via", via);
        o.addProperty("message", message);
        o.addProperty("time", timeMs);
        o.addProperty("tree", tree);
        o.add("changes", changes);
        return o;
    }

    /** Hash of the content: the id. */
    public static String idOf(JsonObject json) {
        return Canon.hash(json);
    }

    public static Commit fromJson(String id, JsonObject o) {
        Commit c = new Commit();
        c.id = id;
        for (JsonElement p : o.getAsJsonArray("parents")) c.parents.add(p.getAsString());
        c.author = Canon.str(o, "author") == null ? "" : Canon.str(o, "author");
        c.via = Canon.str(o, "via");
        c.message = Canon.str(o, "message") == null ? "" : Canon.str(o, "message");
        c.timeMs = o.has("time") ? o.get("time").getAsLong() : 0;
        c.tree = Canon.str(o, "tree");
        if (o.has("changes") && o.get("changes").isJsonArray()) c.changes = o.getAsJsonArray("changes");
        return c;
    }

    public String shortId() { return id == null ? "" : id.substring(0, Math.min(8, id.length())); }

    /** "@alan" or "@alan via Claude". */
    public String who() {
        String a = author == null || author.isEmpty() ? "unknown" : author;
        return via == null || via.isEmpty() ? a : a + " via " + via;
    }
}
