package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Canonical JSON: object keys sorted at every depth, compact, UTF-8. The same content always gives the same bytes, so the same
 * hash: that is what makes versions comparable, a clip that did not change cost nothing, and a merge line up field by field.
 */
public final class Canon {
    private Canon() {}

    private static final Gson OUT = new GsonBuilder().disableHtmlEscaping().create();

    public static JsonElement sorted(JsonElement e) {
        if (e == null || e.isJsonNull() || e.isJsonPrimitive()) return e;
        if (e.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement x : e.getAsJsonArray()) out.add(sorted(x));
            return out;
        }
        JsonObject src = e.getAsJsonObject();
        List<String> keys = new ArrayList<>(src.keySet());
        Collections.sort(keys);
        JsonObject out = new JsonObject();
        for (String k : keys) out.add(k, sorted(src.get(k)));
        return out;
    }

    public static String text(JsonElement e) {
        return OUT.toJson(sorted(e));
    }

    public static String hash(JsonElement e) {
        return sha256(text(e));
    }

    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256(byte[] bytes) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder b = new StringBuilder(d.length * 2);
            for (byte x : d) b.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Deep equality of two JSON values (null-safe). */
    public static boolean same(JsonElement a, JsonElement b) {
        if (a == null || a.isJsonNull()) return b == null || b.isJsonNull();
        if (b == null || b.isJsonNull()) return false;
        return text(a).equals(text(b));
    }

    /** The keys of an object, or none. */
    public static java.util.Set<String> keys(JsonObject o) {
        return o == null ? java.util.Collections.emptySet() : o.keySet();
    }

    static JsonObject copy(JsonObject o) {
        return o == null ? new JsonObject() : o.deepCopy();
    }

    public static String str(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return null;
        return o.get(key).getAsString();
    }

    static <K, V> V first(Map<K, V> m, K key) { return m.get(key); }
}
