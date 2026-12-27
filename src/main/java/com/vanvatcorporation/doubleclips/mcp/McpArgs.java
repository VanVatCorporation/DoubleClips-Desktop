package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Reads what an AI sent: a wrong value gives an error that says what is allowed, so the AI can correct itself. */
final class McpArgs {
    private McpArgs() {}

    static McpTools.ToolError bad(String message) { return new McpTools.ToolError(message); }

    static boolean has(JsonObject o, String key) { return o != null && o.has(key) && !o.get(key).isJsonNull(); }

    static String str(JsonObject o, String key, String fallback) {
        if (!has(o, key)) return fallback;
        if (!o.get(key).isJsonPrimitive()) throw bad("\"" + key + "\" must be text.");
        return o.get(key).getAsString();
    }

    static float num(JsonObject o, String key, float fallback, float min, float max) {
        return has(o, key) ? number(o.get(key), key, min, max) : fallback;
    }

    static float number(JsonElement e, String what, float min, float max) {
        double v;
        try { v = e.getAsDouble(); } catch (RuntimeException x) { throw bad("\"" + what + "\" must be a number."); }
        if (Double.isNaN(v) || v < min || v > max) throw bad("\"" + what + "\" must be " + shown(min) + " to " + shown(max) + ".");
        return (float) v;
    }

    private static String shown(float v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }

    static boolean bool(JsonObject o, String key, boolean fallback) {
        if (!has(o, key)) return fallback;
        if (!o.get(key).isJsonPrimitive() || !o.getAsJsonPrimitive(key).isBoolean()) throw bad("\"" + key + "\" must be true or false.");
        return o.get(key).getAsBoolean();
    }

    /** One of {@code allowed}, in any case; returned as it is spelled there. */
    static String choice(JsonObject o, String key, String fallback, List<String> allowed) {
        String s = str(o, key, null);
        if (s == null) return fallback;
        for (String a : allowed) if (a.equalsIgnoreCase(s.trim())) return a;
        throw bad("\"" + key + "\" cannot be \"" + s + "\". Allowed: " + String.join(", ", allowed) + ".");
    }

    static <T extends Enum<T>> T oneOf(JsonObject o, String key, T fallback, Class<T> type) {
        String s = str(o, key, null);
        if (s == null) return fallback;
        for (T t : type.getEnumConstants()) if (t.name().equalsIgnoreCase(s.trim())) return t;
        throw bad("\"" + key + "\" cannot be \"" + s + "\". Allowed: " + names(type) + ".");
    }

    static String names(Class<? extends Enum<?>> type) {
        StringBuilder b = new StringBuilder();
        for (Enum<?> e : type.getEnumConstants()) b.append(b.length() == 0 ? "" : ", ").append(e.name().toLowerCase(Locale.ROOT));
        return b.toString();
    }

    static JsonObject object(JsonElement e, String what) {
        if (e == null || !e.isJsonObject()) throw bad("\"" + what + "\" must be an object.");
        return e.getAsJsonObject();
    }

    static JsonArray array(JsonElement e, String what, int most) {
        if (e == null || !e.isJsonArray()) throw bad("\"" + what + "\" must be a list.");
        if (e.getAsJsonArray().size() > most) throw bad("\"" + what + "\" can have at most " + most + " entries.");
        return e.getAsJsonArray();
    }

    /** A misspelled setting must not be ignored silently. */
    static void only(JsonObject o, String what, String... allowed) {
        for (String k : o.keySet()) {
            if (!Arrays.asList(allowed).contains(k)) throw bad("\"" + what + "\" has no setting \"" + k + "\". It has: " + String.join(", ", allowed) + ".");
        }
    }

    /** #RRGGBB, or with {@code alpha} also #RRGGBBAA. */
    static String color(JsonObject o, String key, String fallback, boolean alpha) {
        String s = str(o, key, null);
        if (s == null) return fallback;
        if (!s.trim().matches(alpha ? "#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?" : "#[0-9a-fA-F]{6}")) {
            throw bad("\"" + key + "\" must be a colour like #FF8800" + (alpha ? " (or #RRGGBBAA)" : "") + ".");
        }
        return s.trim().toUpperCase(Locale.ROOT);
    }

    static double r(double v) { return Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.round(v * 10000.0) / 10000.0; }
}
