package com.vanvatcorporation.doubleclips.data.editing;

import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Keyframe presets: a motion put on a clip as ordinary keyframes. The ready-made ones start from the clip's own look and only replace the
 * properties they move; the user's own are a clip's saved keyframes and replace all of them. Both are stretched to the clip's length.
 * The same list, maths and files on Android, desktop and iOS (KeyframePresets.swift).
 */
public final class KeyframePresets {
    private KeyframePresets() { }

    public static final String[] BUILT_IN = {"Slow zoom in", "Slow zoom out", "Pan left", "Pan right", "Fade in and out", "Pulse", "Sway", "Shake", "Drop in"};
    private static final String SUFFIX = ".keys.json";

    /** Collects one preset's keyframes. {@code times}: the clip's own value is multiplied, else added to. */
    private static final class Maker {
        final Clip clip;
        final int frameRate;
        final VideoProperties look;
        Maker(Clip clip, int frameRate, Set<ValueType> moved) {
            this.clip = clip;
            this.frameRate = frameRate;
            look = clip.videoProperties;   // not the keyframed look: a second preset replaces the first instead of adding to it
            for (ValueType type : moved) {
                for (Keyframe k : new ArrayList<>(clip.keyframes.keyframes)) {
                    if (!k.holds(type)) continue;
                    k.setHolds(type, false);
                    if (k.holdsNothing()) clip.keyframes.keyframes.remove(k);
                }
            }
        }
        void key(ValueType type, float at, float change, boolean times, EasingType easing) {
            at = Math.max(0f, Math.min(at, clip.duration));
            float own = look.getValue(type), value = times ? own * change : own + change;
            clip.keyframes.setKey(clip, clip.startTime + at, type, value, frameRate).easing = easing;
        }
        void scale(float at, float by, EasingType easing) {
            key(ValueType.ScaleX, at, by, true, easing);
            key(ValueType.ScaleY, at, by, true, easing);
        }
    }

    public static boolean suits(Clip clip) { return clip != null && clip.type != ClipType.AUDIO && clip.type != ClipType.EFFECT; }

    /** Puts ready-made motion number {@code which} on the clip. */
    public static void applyBuiltIn(int which, Clip clip, int canvasW, int canvasH, int frameRate) {
        final float end = clip.duration;
        final EasingType soft = EasingType.EASE_IN_OUT_SINE;
        Set<ValueType> moved = which <= 1 || which == 5 ? EnumSet.of(ValueType.ScaleX, ValueType.ScaleY)
                : which <= 3 ? EnumSet.of(ValueType.PosX, ValueType.ScaleX, ValueType.ScaleY)
                : which == 4 ? EnumSet.of(ValueType.Opacity) : which == 6 ? EnumSet.of(ValueType.Rot)
                : which == 7 ? EnumSet.of(ValueType.PosX, ValueType.PosY) : EnumSet.of(ValueType.PosY);
        Maker m = new Maker(clip, frameRate, moved);
        if (which != 4) clip.motionTracking = null;   // the motion it made is replaced
        switch (which) {
            case 0: m.scale(0, 1f, soft); m.scale(end, 1.25f, soft); break;
            case 1: m.scale(0, 1.25f, soft); m.scale(end, 1f, soft); break;
            case 2: case 3: {
                float way = (which == 2 ? 1 : -1) * 0.08f * canvasW;
                m.scale(0, 1.2f, soft);                        // room to move without showing an edge
                m.key(ValueType.PosX, 0, way, false, soft);
                m.key(ValueType.PosX, end, -way, false, soft);
                break;
            }
            case 4: {
                float fade = Math.min(0.5f, end / 3f);
                m.key(ValueType.Opacity, 0, 0f, true, soft);
                m.key(ValueType.Opacity, fade, 1f, true, soft);
                m.key(ValueType.Opacity, end - fade, 1f, true, soft);
                m.key(ValueType.Opacity, end, 0f, true, soft);
                break;
            }
            case 5: {
                int beats = beats(end, 1f);
                for (int i = 0; i <= beats * 2; i++) m.scale(end * i / (beats * 2), i % 2 == 0 ? 1f : 1.1f, soft);
                break;
            }
            case 6: {
                int beats = beats(end, 2f);
                for (int i = 0; i <= beats * 4; i++) m.key(ValueType.Rot, end * i / (beats * 4), i % 2 == 0 ? 0f : i % 4 == 1 ? 3f : -3f, false, soft);
                break;
            }
            case 7: {
                float shake = Math.min(0.8f, end);
                float[] x = {0, 1, -0.8f, 0.6f, -0.9f, 0.5f, -0.3f, 0.2f, 0}, y = {0, -0.6f, 0.9f, -0.7f, 0.4f, -0.5f, 0.3f, -0.1f, 0};
                for (int i = 0; i < x.length; i++) {
                    m.key(ValueType.PosX, shake * i / (x.length - 1), x[i] * 0.02f * canvasW, false, EasingType.LINEAR);
                    m.key(ValueType.PosY, shake * i / (x.length - 1), y[i] * 0.02f * canvasW, false, EasingType.LINEAR);
                }
                break;
            }
            default:
                m.key(ValueType.PosY, 0, -canvasH, false, EasingType.EASE_OUT_BOUNCE);
                m.key(ValueType.PosY, Math.min(0.9f, end), 0f, false, EasingType.EASE_OUT_BOUNCE);
        }
    }

    /** How often a motion of about {@code length} seconds fits; at most 30 times, so a long clip isn't buried in keyframes. */
    private static int beats(float end, float length) { return Math.max(1, Math.min(30, Math.round(end / length))); }

    // ---- the user's own ----

    /** Every saved preset, by name. */
    public static List<File> saved(File folder) {
        List<File> out = new ArrayList<>();
        File[] files = folder.listFiles((d, n) -> n.endsWith(SUFFIX));
        if (files != null) for (File f : files) out.add(f);
        out.sort((a, b) -> nameOf(a).compareToIgnoreCase(nameOf(b)));
        return out;
    }

    public static String nameOf(File preset) { return preset.getName().substring(0, preset.getName().length() - SUFFIX.length()); }

    /** Saves the clip's keyframes under a name; a taken name gets " (1)". */
    public static void save(File folder, String name, Clip clip) throws IOException {
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").trim();
        if (safe.isEmpty() || safe.startsWith(".")) safe = "Preset";
        if (safe.length() > 60) safe = safe.substring(0, 60).trim();
        JsonObject o = new JsonParser().parse(KeyframeClipboard.toText(clip)).getAsJsonObject();
        o.addProperty("duration", clip.duration);
        folder.mkdirs();
        File file = new File(folder, safe + SUFFIX);
        for (int i = 1; file.exists(); i++) file = new File(folder, safe + " (" + i + ")" + SUFFIX);
        Files.write(file.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** A saved preset's keyframes for a clip of that length, or null when the file can't be read. */
    public static List<Keyframe> load(File file, float duration) {
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            List<Keyframe> keys = KeyframeClipboard.parse(text);
            if (keys == null) return null;
            JsonObject o = new JsonParser().parse(text).getAsJsonObject();
            float from = o.has("duration") ? o.get("duration").getAsFloat() : 0f;
            if (from > 0.01f) for (Keyframe k : keys) k.setLocalTime(k.getLocalTime() * duration / from);
            return keys;
        } catch (IOException | RuntimeException damaged) {
            return null;
        }
    }
}
