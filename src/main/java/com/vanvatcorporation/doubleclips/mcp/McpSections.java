package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.AnimationChoices;
import com.vanvatcorporation.doubleclips.ClipAnimation;
import com.vanvatcorporation.doubleclips.ClipAnimationAssets;
import com.vanvatcorporation.doubleclips.ClipPreset;
import com.vanvatcorporation.doubleclips.ColorGrade;
import com.vanvatcorporation.doubleclips.EffectCatalog;
import com.vanvatcorporation.doubleclips.SharedPackage;
import com.vanvatcorporation.doubleclips.SpeedCurve;
import com.vanvatcorporation.doubleclips.SpeedCurveKeys;
import com.vanvatcorporation.doubleclips.TransitionStyleApply;
import com.vanvatcorporation.doubleclips.TransitionStyleCatalog;
import com.vanvatcorporation.doubleclips.TransitionTiming;
import com.vanvatcorporation.doubleclips.VelocityEffect;
import com.vanvatcorporation.doubleclips.VoiceFilter;
import com.vanvatcorporation.doubleclips.data.editing.*;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import com.vanvatcorporation.doubleclips.ui.components.TransitionTiles;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static com.vanvatcorporation.doubleclips.mcp.McpArgs.*;

/**
 * Everything a clip can be set to, in named sections. A section is written in exactly the form it is read in, so an AI can take what
 * it learned from one clip and give it to another. Reading leaves out what is at its default; writing changes only the settings
 * given (a list is replaced as a whole), and null takes a feature off.
 *
 * <p>Out of reach on purpose: FFmpeg commands and file paths a project file can hold.
 */
final class McpSections {
    private McpSections() {}

    static final List<String> ALL = Collections.unmodifiableList(Arrays.asList("properties", "keyframes", "speed", "animations", "transition",
            "effect", "masks", "blend", "color", "chroma", "text", "audio", "motion", "background", "flags"));

    /** What a section needs to know besides the clip. */
    static final class Place {
        final McpEditor editor;
        final Timeline timeline;
        Place(McpEditor editor) { this(editor, editor.mcpTimeline()); }
        /** For clips of another timeline than the open one (a saved style). */
        Place(McpEditor editor, Timeline timeline) { this.editor = editor; this.timeline = timeline; }
        int fps() { return editor.mcpVideoSettings().frameRate; }
        Clip next(Clip c) { return nextOf(timeline, c); }
    }

    /** Clips this close touch: a transition can join them (as in the editor). */
    static final float TOUCHING = 0.05f;

    static Clip nextOf(Timeline tl, Clip c) {
        if (!c.canTransition() || c.trackIndex < 0 || c.trackIndex >= tl.tracks.size()) return null;
        Clip next = null;
        for (Clip o : tl.tracks.get(c.trackIndex).clips) {
            if (o == c || !o.canTransition() || Math.abs(o.startTime - (c.startTime + c.duration)) > TOUCHING) continue;
            if (next == null || o.startTime < next.startTime) next = o;
        }
        return next;
    }

    static boolean visual(Clip c) { return c.type != ClipType.AUDIO && c.type != ClipType.EFFECT; }
    static boolean sounds(Clip c) { return c.type == ClipType.AUDIO || (c.type == ClipType.VIDEO && c.isClipHasAudio()); }
    static boolean timed(Clip c) { return c.type == ClipType.VIDEO || c.type == ClipType.AUDIO; }

    // ── all of them ───────────────────────────────────────────────────────────────────────────────────

    /** The sections that say something about this clip. */
    static JsonObject read(Clip c, Place at) {
        JsonObject o = new JsonObject();
        for (String s : ALL) {
            JsonElement e = read(c, s, at);
            if (e != null) o.add(s, e);
        }
        return o;
    }

    static JsonElement read(Clip c, String section, Place at) {
        switch (section) {
            case "properties": return readProperties(c);
            case "keyframes": return readKeyframes(c);
            case "speed": return readSpeed(c);
            case "animations": return readAnimations(c);
            case "transition": return at.next(c) == null ? null : readTransition(c);
            case "effect": return readEffect(c);
            case "masks": return readMasks(c);
            case "blend": return c.blendMode == null || c.blendMode == ClipBlendMode.NORMAL ? null : new com.google.gson.JsonPrimitive(c.blendMode.name().toLowerCase(Locale.ROOT));
            case "color": return readColor(c);
            case "chroma": return readChroma(c);
            case "text": return readText(c);
            case "audio": return readAudio(c);
            case "motion": return readMotion(c);
            case "background": return readBackground(c);
            case "flags": return readFlags(c);
            default: throw bad("Unknown section \"" + section + "\". Sections: " + String.join(", ", ALL) + ".");
        }
    }

    static void write(Clip c, String section, JsonElement v, Place at) {
        switch (section) {
            case "properties": writeProperties(c, object(v, section)); break;
            case "keyframes": writeKeyframes(c, object(v, section), at.fps()); break;
            case "speed": writeSpeed(c, object(v, section), at.fps()); break;
            case "animations": writeAnimations(c, object(v, section)); break;
            case "transition": writeTransition(c, v, at); break;
            case "effect": writeEffect(c, v); break;
            case "masks": writeMasks(c, v); break;
            case "blend": writeBlend(c, v); break;
            case "color": writeColor(c, v); break;
            case "chroma": writeChroma(c, v); break;
            case "text": writeText(c, object(v, section), at); break;
            case "audio": writeAudio(c, object(v, section), at); break;
            case "motion": writeMotion(c, object(v, section)); break;
            case "background": writeBackground(c, v); break;
            case "flags": writeFlags(c, object(v, section)); break;
            default: throw bad("Unknown section \"" + section + "\". Sections: " + String.join(", ", ALL) + ".");
        }
    }

    /** Can this kind of clip have the section at all? */
    static boolean fits(Clip c, String section) {
        switch (section) {
            case "properties": case "flags": case "keyframes": return true;
            case "speed": return timed(c);
            case "text": return c.type == ClipType.TEXT;
            case "audio": return sounds(c);
            case "color": case "background": return c.type == ClipType.VIDEO || c.type == ClipType.IMAGE;
            case "effect": return c.type != ClipType.AUDIO;
            case "motion": return visual(c);
            default: return visual(c);
        }
    }

    private static void need(Clip c, String section, String who) {
        if (!fits(c, section)) throw bad("\"" + section + "\" is only for " + who + "; this is a " + String.valueOf(c.type).toLowerCase(Locale.ROOT) + " clip.");
    }

    // ── properties, keyframes, speed ──────────────────────────────────────────────────────────────────

    private static final VideoProperties PLAIN = new VideoProperties();

    static ValueType property(String name) {
        ValueType t = ValueType.fromChannelName(name);
        if (t == null) throw bad("Unknown property \"" + name + "\". Call list_options for the names.");
        return t;
    }

    /** Refuses what no picture or sound can be. */
    static float checked(ValueType t, float v) {
        switch (t) {
            case Opacity: return range(t, v, 0, 1);
            case Speed: return range(t, v, SpeedCurve.MIN, SpeedCurve.MAX);
            case Volume: case AudioLeft: case AudioRight: return range(t, v, 0, 10);
            case CropZoom: return range(t, v, 1, 100);
            case CropRatio: return range(t, v, 0.01f, 100);
            case AudioPan: return range(t, v, -1, 1);
            case AudioPitch: return range(t, v, -12, 12);
            case AudioGain: return range(t, v, -60, 30);
            case MotionBlur: case MotionBlend: return range(t, v, 0, 100);
            default:
                if (t.isChroma()) return range(t, v, 0, ChromaKey.SCALE_MAX);
                return range(t, v, -1000000, 1000000);
        }
    }

    private static float range(ValueType t, float v, float min, float max) {
        if (!(v >= min && v <= max)) throw bad("\"" + t.channelName() + "\" must be " + r(min) + " to " + r(max) + ".");
        return v;
    }

    private static JsonObject readProperties(Clip c) {
        JsonObject o = new JsonObject();
        for (ValueType t : ValueType.CHANNELS) {
            if (t.isChroma() || t == ValueType.Speed || c.keyframes.isAnimated(t)) continue;
            float v = c.videoProperties.getValue(t);
            if (v != PLAIN.getValue(t)) o.addProperty(t.channelName(), r(v));
        }
        if (c.videoProperties.flipH) o.addProperty("mirrorHorizontal", true);
        if (c.videoProperties.flipV) o.addProperty("mirrorVertical", true);
        return o.size() == 0 ? null : o;
    }

    private static void writeProperties(Clip c, JsonObject o) {
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            if (e.getKey().equals("mirrorHorizontal")) { c.videoProperties.flipH = bool(o, e.getKey(), false); continue; }
            if (e.getKey().equals("mirrorVertical")) { c.videoProperties.flipV = bool(o, e.getKey(), false); continue; }
            ValueType t = property(e.getKey());
            if (t.isChroma()) throw bad("Chroma key values belong in the \"chroma\" section.");
            if (c.keyframes.isAnimated(t)) throw bad("\"" + e.getKey() + "\" has keyframes on this clip. Change them in \"keyframes\" (an empty list takes them off).");
            c.videoProperties.setValue(checked(t, number(e.getValue(), e.getKey(), -1e7f, 1e7f)), t);
            if (t == ValueType.Speed) c.refitDuration();
        }
    }

    static JsonObject readKeyframes(Clip c) {
        JsonObject all = new JsonObject();
        if (c.keyframes == null) return null;
        for (ValueType t : ValueType.CHANNELS) {
            if (!c.keyframes.isAnimated(t)) continue;
            JsonArray keys = new JsonArray();
            for (Keyframe k : c.keyframes.keyframesHolding(t)) keys.add(key(k.getLocalTime(), k.value.getValue(t), k.easing));
            all.add(t.channelName(), keys);
        }
        return all.size() == 0 ? null : all;
    }

    private static JsonObject key(double at, double value, EasingType easing) {
        JsonObject k = new JsonObject();
        k.addProperty("at", r(at));
        k.addProperty("value", r(value));
        if (easing != null && easing != EasingType.LINEAR) k.addProperty("easing", easing.name());
        return k;
    }

    /** Each property given gets exactly these keyframes; the others stay. */
    private static void writeKeyframes(Clip c, JsonObject o, int fps) {
        boolean speed = false;
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            ValueType t = property(e.getKey());
            if (t == ValueType.Speed && !timed(c)) throw bad("Only video and audio clips have a speed.");
            JsonArray keys = array(e.getValue(), e.getKey(), 2000);
            List<Keyframe> old = c.keyframes.keyframesHolding(t);
            if (!old.isEmpty()) c.videoProperties.setValue(old.get(0).value.getValue(t), t);   // what stays when they are all taken off
            for (Keyframe k : new ArrayList<>(old)) {
                k.setHolds(t, false);
                if (k.holdsNothing()) c.keyframes.keyframes.remove(k);
            }
            // speed changes the clip's length, so its keyframes may lie anywhere up to the slowest play
            float room = t == ValueType.Speed ? Math.max(c.duration, (float) SpeedCurveKeys.footage(c) / SpeedCurve.MIN) : c.duration;
            float length = c.duration;
            if (t == ValueType.Speed) c.duration = room;
            for (JsonElement x : keys) {
                JsonObject k = object(x, e.getKey());
                only(k, e.getKey(), "at", "value", "easing");
                if (!has(k, "at") || !has(k, "value")) throw bad("A keyframe of \"" + e.getKey() + "\" needs \"at\" (seconds from the clip's start) and \"value\".");
                float at = Math.min(c.duration, num(k, "at", 0, 0, room + 0.05f));
                Keyframe made = c.keyframes.setKey(c, c.startTime + at, t, checked(t, num(k, "value", 0, -1e7f, 1e7f)), fps);
                made.easing = oneOf(k, "easing", EasingType.LINEAR, EasingType.class);
            }
            if (t == ValueType.Speed) { c.duration = length; speed = true; }
            if (t == ValueType.Volume && keys.size() > 0) c.volumeKeyed = true;
        }
        if (speed) c.refitDuration();
    }

    private static JsonObject readSpeed(Clip c) {
        if (!timed(c)) return null;
        JsonObject o = new JsonObject();
        SpeedCurve curve = SpeedCurveKeys.read(c);
        if (curve != null) {
            if (!"custom".equals(curve.presetId())) o.addProperty("preset", curve.presetId());
            JsonArray points = new JsonArray();
            // the last keyframe lies on the frame grid, often just past the clip's end: its own speed, or it would drift with every copy
            List<Keyframe> keys = c.keyframes.keyframesHolding(ValueType.Speed);
            Keyframe last = keys.get(keys.size() - 1);
            for (int i = 0; i < curve.count(); i++) {
                boolean end = i == curve.count() - 1 && Math.abs(last.getLocalTime() - c.duration) < 0.05f;
                points.add(pair(curve.x(i), end ? last.value.getValue(ValueType.Speed) : curve.y(i)));
            }
            o.add("curve", points);
        } else if (c.videoProperties.valueSpeed != 1f) {
            o.addProperty("speed", r(c.videoProperties.valueSpeed));
        }
        if (c.velocityEffect != null) o.addProperty("velocityEffect", c.velocityEffect);
        return o.size() == 0 ? null : o;
    }

    private static JsonArray pair(double a, double b) {
        JsonArray p = new JsonArray();
        p.add(r(a));
        p.add(r(b));
        return p;
    }

    private static void writeSpeed(Clip c, JsonObject o, int fps) {
        need(c, "speed", "video and audio clips");
        only(o, "speed", "speed", "preset", "curve", "velocityEffect");
        if ((has(o, "speed") ? 1 : 0) + (has(o, "curve") || has(o, "preset") ? 1 : 0) > 1) throw bad("Give either \"speed\" (steady) or a curve.");
        if (has(o, "speed")) {
            SpeedCurveKeys.write(c, null, fps);
            c.videoProperties.valueSpeed = num(o, "speed", 1, SpeedCurve.MIN, SpeedCurve.MAX);
            c.refitDuration();
        } else if (has(o, "curve")) {
            JsonArray points = array(o.get("curve"), "curve", SpeedCurve.MAX_POINTS);
            if (points.size() < 2) throw bad("\"curve\" needs at least 2 points [position 0 to 1 in the footage, speed].");
            float[] p = new float[points.size() * 2];
            for (int i = 0; i < points.size(); i++) {
                JsonArray one = array(points.get(i), "curve", 2);
                if (one.size() != 2) throw bad("A point of \"curve\" is [position 0 to 1, speed].");
                p[i * 2] = number(one.get(0), "position", 0, 1);
                p[i * 2 + 1] = number(one.get(1), "speed", SpeedCurve.MIN, SpeedCurve.MAX);
                if (i > 0 && p[i * 2] < p[i * 2 - 2] + SpeedCurve.GAP / 2) throw bad("The points of \"curve\" must be in order and at least 0.02 apart.");
            }
            if (p[0] > 0.001f || p[p.length - 2] < 0.999f) throw bad("\"curve\" must start at position 0 and end at position 1.");
            SpeedCurveKeys.write(c, SpeedCurve.of(p), fps);
        } else if (has(o, "preset")) {
            SpeedCurveKeys.write(c, SpeedCurve.preset(choice(o, "preset", null, Arrays.asList(SpeedCurve.presetIds()))), fps);
        }
        if (o.has("velocityEffect")) {
            String id = str(o, "velocityEffect", "none");
            if (id.isEmpty() || id.equalsIgnoreCase("none")) c.velocityEffect = null;
            else c.velocityEffect = choice(o, "velocityEffect", null, Arrays.asList(VelocityEffect.IDS));
        }
    }

    // ── animations, transition, effect ────────────────────────────────────────────────────────────────

    private static final String[] SLOTS = {"in", "out", "text_in", "text_out", "text_loop"};

    static AnimationClip slot(Clip c, String slot) {
        switch (slot) {
            case "in": return c.inAnimation;
            case "out": return c.outAnimation;
            case "text_in": return c.textInAnimation;
            case "text_out": return c.textOutAnimation;
            default: return c.textLoopAnimation;
        }
    }

    private static JsonObject readAnimations(Clip c) {
        JsonObject o = new JsonObject();
        for (String s : SLOTS) {
            AnimationClip a = slot(c, s);
            if (a == null || AnimationChoices.NONE.equalsIgnoreCase(AnimationChoices.normalize(a.type))) continue;
            JsonObject one = new JsonObject();
            one.addProperty("type", a.type);
            one.addProperty("duration", r(a.duration));
            if (a.strength != 1f) one.addProperty("strength", r(a.strength));
            o.add(s, one);
        }
        return o.size() == 0 ? null : o;
    }

    private static void writeAnimations(Clip c, JsonObject o) {
        need(c, "animations", "clips with a picture");
        only(o, "animations", SLOTS);
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            String s = e.getKey();
            JsonObject a = e.getValue().isJsonNull() ? new JsonObject() : object(e.getValue(), s);
            only(a, s, "type", "duration", "strength");
            String type = AnimationChoices.normalize(str(a, "type", null));
            boolean none = AnimationChoices.NONE.equalsIgnoreCase(type);
            AnimationClip made;
            if (s.startsWith("text_")) {
                if (c.type != ClipType.TEXT) throw bad("Only a text clip has \"" + s + "\".");
                ClipAnimation.Direction d = direction(s.substring(5));
                SharedPackage.TextAnimation t = none ? null : textAnimation(type, d, s);
                made = none ? null : new AnimationClip(type, num(a, "duration", t.defaultSeconds(d), 0.05f, 600));
                if (made != null) made.strength = num(a, "strength", 1, 0, EffectCatalog.STRENGTH_MAX);
                c.setTextAnimation(d, made);
                continue;
            }
            if (!none && AnimationChoices.indexOf(AnimationChoices.choices(direction(s), null), type) < 0) {
                throw bad("Unknown animation \"" + type + "\" for " + s + ". Call list_animations.");
            }
            made = new AnimationClip(none ? AnimationChoices.NONE : type, none ? 0.5f : num(a, "duration", Math.max(0.1f, AnimationChoices.defaultDurationOf(type)), 0.05f, 600));
            made.strength = num(a, "strength", 1, 0, EffectCatalog.STRENGTH_MAX);
            if (s.equals("in")) c.inAnimation = made; else c.outAnimation = made;   // a combo is an "in" that lasts the whole clip
        }
    }

    /** A text animation that has this direction. Loads the bundled and installed ones first: nothing else may have done so yet. */
    static SharedPackage.TextAnimation textAnimation(String type, ClipAnimation.Direction d, String slot) {
        ClipAnimationAssets.loadAll(); // no-op after the first call
        SharedPackage.TextAnimation t = SharedPackage.textAnimation(type);
        if (t == null || t.part(d) == null) throw bad("Unknown animation \"" + type + "\" for " + slot + ". Call list_animations.");
        return t;
    }

    static ClipAnimation.Direction direction(String json) {
        for (ClipAnimation.Direction d : ClipAnimation.Direction.values()) if (d.json.equals(json)) return d;
        throw bad("Unknown animation slot \"" + json + "\".");
    }

    private static JsonObject readTransition(Clip c) {
        TransitionClip t = c.endTransition;
        if (t == null || t.effect == null || t.effect.style == null || t.effect.style.equalsIgnoreCase("none")) return null;
        JsonObject o = new JsonObject();
        o.addProperty("style", t.effect.style);
        o.addProperty("duration", r(t.duration));
        o.addProperty("mode", t.timing().name().toLowerCase(Locale.ROOT));
        if (t.custom) o.addProperty("offset", r(t.offsetSeconds()));
        if (t.strength() != 1f) o.addProperty("strength", r(t.strength()));
        return o;
    }

    private static void writeTransition(Clip c, JsonElement v, Place at) {
        need(c, "transition", "clips with a picture");
        Clip next = at.next(c);
        if (v == null || v.isJsonNull()) {
            if (c.endTransition != null && c.endTransition.effect != null) c.endTransition.effect.style = "none";
            return;
        }
        if (next == null) throw bad("No clip starts where this one ends on its track, so there is nothing to blend into. Move the clips together first.");
        JsonObject o = object(v, "transition");
        only(o, "transition", "style", "duration", "mode", "offset", "strength");
        TransitionClip t = c.endTransition == null ? new TransitionClip(c, next, 0.5f) : c.endTransition;
        if (has(o, "style")) {
            List<TransitionStyleCatalog.Entry> all = TransitionTiles.entries(null);
            int i = TransitionStyleCatalog.indexOf(all, str(o, "style", ""));
            if (i < 0) throw bad("Unknown transition \"" + str(o, "style", "") + "\". Call list_transitions.");
            TransitionStyleApply.apply(t, all.get(i));
        }
        TransitionTiming.Mode mode = oneOf(o, "mode", t.timing(), TransitionTiming.Mode.class);
        float offset = num(o, "offset", t.offsetSeconds(), -60, 60);
        if (has(o, "offset") && mode != TransitionTiming.Mode.CUSTOM) throw bad("\"offset\" only counts with mode \"custom\".");
        t.setTiming(mode, mode == TransitionTiming.Mode.CUSTOM ? TransitionTiming.clampOffset(offset, c.duration, next.duration) : 0f);
        float most = t.maxDuration(c.duration, next.duration);
        t.duration = Math.min(num(o, "duration", t.duration, 0.03f, 60), most);
        t.trackIndex = c.trackIndex;
        t.startTime = next.startTime - t.duration / 2;
        if (has(o, "strength") && t.effect != null) t.effect.setIntensity(num(o, "strength", 1, 0, EffectCatalog.STRENGTH_MAX));
        if (t.effect != null) { t.effect.duration = t.duration; t.effect.startTime = t.startTime; }
        c.endTransition = t;
        c.endTransitionEnabled = true;
    }

    private static JsonObject readEffect(Clip c) {
        EffectTemplate f = c.type == ClipType.EFFECT ? c.effect : c.clipEffect;
        if (f == null || f.style == null || f.style.isEmpty()) return null;
        JsonObject o = new JsonObject();
        o.addProperty("id", f.style);
        if (f.intensity() != 1f) o.addProperty("strength", r(f.intensity()));
        if (c.type != ClipType.EFFECT) {
            if (f.offset != null && f.offset != 0) o.addProperty("from", r(f.offset));
            if (f.duration > 0) o.addProperty("length", r(f.duration));
        }
        return o;
    }

    private static void writeEffect(Clip c, JsonElement v) {
        need(c, "effect", "clips with a picture and effect clips");
        if (v == null || v.isJsonNull()) {
            if (c.type == ClipType.EFFECT) throw bad("An effect clip needs its effect. Delete the clip instead.");
            c.clipEffect = null;
            return;
        }
        JsonObject o = object(v, "effect");
        only(o, "effect", "id", "strength", "from", "length");
        EffectTemplate old = c.type == ClipType.EFFECT ? c.effect : c.clipEffect;
        String id = str(o, "id", old == null ? null : old.style);
        EffectCatalog.Style style = id == null ? null : EffectCatalog.find(id);
        if (style == null) throw bad(id == null ? "\"effect\" needs an \"id\" from list_effects." : "Unknown effect \"" + id + "\". Call list_effects.");
        EffectTemplate f = old == null ? new EffectTemplate(style.key, 0f, 0f) : new EffectTemplate(old);
        f.style = style.key;
        if (has(o, "strength")) {
            if (!style.hasIntensity()) throw bad("\"" + style.title + "\" has no strength.");
            f.setIntensity(num(o, "strength", 1, style.intensityMin, EffectCatalog.STRENGTH_MAX));
        }
        if (c.type == ClipType.EFFECT) {
            if (has(o, "from") || has(o, "length")) throw bad("An effect clip shows its effect for its whole length: move or trim the clip.");
            f.duration = c.duration;
            c.effect = f;
        } else {
            f.offset = (double) num(o, "from", f.offset == null ? 0f : f.offset.floatValue(), 0, c.duration);
            f.duration = num(o, "length", f.duration, 0, 36000);
            c.clipEffect = f;
        }
    }

    // ── masks, blend, chroma, background ──────────────────────────────────────────────────────────────

    private static JsonArray readMasks(Clip c) {
        if (!c.hasMasks()) return null;
        JsonArray all = new JsonArray();
        for (ClipMask m : c.masks) {
            JsonObject o = new JsonObject();
            o.addProperty("shape", m.shape.name().toLowerCase(Locale.ROOT));
            if (m.mode != ClipMask.Mode.ADD) o.addProperty("mode", m.mode.name().toLowerCase(Locale.ROOT));
            for (ClipMask.Param p : ClipMask.Param.values()) o.addProperty(p.raw, r(p.get(m)));
            if (m.invert) o.addProperty("invert", true);
            JsonObject keys = new JsonObject();
            for (ClipMask.Param p : ClipMask.Param.values()) {
                if (!m.isAnimated(p)) continue;
                JsonArray list = new JsonArray();
                for (ClipMask.MaskKeyframe k : m.keys) if (k.values.containsKey(p.raw)) list.add(key(k.time, k.values.get(p.raw), k.easing));
                keys.add(p.raw, list);
            }
            if (keys.size() > 0) o.add("keyframes", keys);
            all.add(o);
        }
        return all;
    }

    private static void writeMasks(Clip c, JsonElement v) {
        need(c, "masks", "clips with a picture");
        if (v == null || v.isJsonNull()) { c.masks = null; return; }
        List<ClipMask> made = new ArrayList<>();
        for (JsonElement x : array(v, "masks", 16)) {
            JsonObject o = object(x, "mask");
            only(o, "mask", "shape", "mode", "x", "y", "width", "height", "rotation", "feather", "roundness", "invert", "keyframes");
            ClipMask m = new ClipMask(oneOf(o, "shape", ClipMask.Shape.CIRCLE, ClipMask.Shape.class));
            m.mode = oneOf(o, "mode", ClipMask.Mode.ADD, ClipMask.Mode.class);
            for (ClipMask.Param p : ClipMask.Param.values()) {
                if (!has(o, p.raw)) continue;
                boolean size = p == ClipMask.Param.WIDTH || p == ClipMask.Param.HEIGHT;   // a shape without this side stores 0
                p.set(m, num(o, p.raw, 0, size ? 0 : p.min, p.max));
            }
            m.invert = bool(o, "invert", false);
            if (has(o, "keyframes")) {
                for (Map.Entry<String, JsonElement> e : object(o.get("keyframes"), "keyframes").entrySet()) {
                    ClipMask.Param p = ClipMask.Param.byRaw(e.getKey());
                    if (p == null) throw bad("A mask has no \"" + e.getKey() + "\" to animate.");
                    for (JsonElement y : array(e.getValue(), e.getKey(), 500)) {
                        JsonObject k = object(y, e.getKey());
                        only(k, e.getKey(), "at", "value", "easing");
                        float at = num(k, "at", 0, 0, c.duration + 0.05f);
                        m.setKey(p, at, num(k, "value", 0, p.min, p.max), 0);
                        EasingType easing = oneOf(k, "easing", EasingType.LINEAR, EasingType.class);
                        for (ClipMask.MaskKeyframe mk : m.keys) if (Math.abs(mk.time - at) < 0.0005f) mk.easing = easing;
                    }
                }
            }
            made.add(m);
        }
        c.masks = made.isEmpty() ? null : made;
    }

    private static void writeBlend(Clip c, JsonElement v) {
        need(c, "blend", "clips with a picture");
        JsonObject o = new JsonObject();
        o.add("blend", v);
        ClipBlendMode m = oneOf(o, "blend", ClipBlendMode.NORMAL, ClipBlendMode.class);
        c.blendMode = m == ClipBlendMode.NORMAL ? null : m;
    }

    private static final String[] CHROMA = {"intensity", "shadow", "feather", "cleanUp"};

    private static JsonArray readChroma(Clip c) {
        if (c.chromaKeys == null || c.chromaKeys.isEmpty()) return null;
        JsonArray all = new JsonArray();
        for (ChromaKey k : c.chromaKeys) {
            JsonObject o = new JsonObject();
            o.addProperty("color", k.color);
            for (int i = 0; i < CHROMA.length; i++) o.addProperty(CHROMA[i], r(k.get(i)));
            if (!k.enabled) o.addProperty("enabled", false);
            all.add(o);
        }
        return all;
    }

    private static void writeChroma(Clip c, JsonElement v) {
        need(c, "chroma", "clips with a picture");
        List<ChromaKey> made = new ArrayList<>();
        if (v != null && !v.isJsonNull()) for (JsonElement x : array(v, "chroma", ChromaKey.MAX_KEYS)) {
            JsonObject o = object(x, "chroma");
            only(o, "chroma", "color", "intensity", "shadow", "feather", "cleanUp", "enabled");
            ChromaKey k = new ChromaKey();
            k.color = color(o, "color", ChromaKey.DEFAULT_COLOR, false);
            for (int i = 0; i < CHROMA.length; i++) k.set(i, num(o, CHROMA[i], k.get(i), 0, ChromaKey.SCALE_MAX));
            k.enabled = bool(o, "enabled", true);
            made.add(k);
        }
        for (int i = made.size(); i < ChromaKey.MAX_KEYS; i++) for (int p = 0; p < ChromaKey.PARAM_COUNT; p++) {
            ValueType t = ValueType.chroma(i, p);   // keyframes of a colour that is gone must not wait for the next one
            for (Keyframe k : new ArrayList<>(c.keyframes.keyframesHolding(t))) {
                k.setHolds(t, false);
                if (k.holdsNothing()) c.keyframes.keyframes.remove(k);
            }
        }
        c.chromaKeys = made.isEmpty() ? null : made;
    }

    private static JsonObject readBackground(Clip c) {
        if (!c.removeBackground) return null;
        JsonObject o = new JsonObject();
        o.addProperty("remove", true);
        if (c.removeBackgroundFeather != 0) o.addProperty("feather", r(c.removeBackgroundFeather));
        if (c.removeBackgroundShift != 0) o.addProperty("edge", r(c.removeBackgroundShift));
        if (c.removeBackgroundSharpness != 0) o.addProperty("sharpness", r(c.removeBackgroundSharpness));
        if (c.removeBackgroundWhole) o.addProperty("wholeFile", true);
        if (c.removeBackgroundStrokes != null) o.addProperty("paintedByHand", true);
        return o;
    }

    private static void writeBackground(Clip c, JsonElement v) {
        need(c, "background", "video and image clips");
        JsonObject o = v == null || v.isJsonNull() ? new JsonObject() : object(v, "background");
        only(o, "background", "remove", "feather", "edge", "sharpness", "wholeFile", "paintedByHand");
        boolean on = bool(o, "remove", o.size() > 0);
        if (on != c.removeBackground) c.removeBackgroundStrokes = null;
        c.removeBackground = on;
        c.removeBackgroundFeather = num(o, "feather", c.removeBackgroundFeather, 0, 100);
        c.removeBackgroundShift = num(o, "edge", c.removeBackgroundShift, -100, 100);
        c.removeBackgroundSharpness = num(o, "sharpness", c.removeBackgroundSharpness, 0, 100);
        c.removeBackgroundWhole = bool(o, "wholeFile", c.removeBackgroundWhole);
    }

    // ── color ─────────────────────────────────────────────────────────────────────────────────────────

    private static final String[] CURVES = {"luma", "red", "green", "blue"};
    private static final String[] WHEELS = {"shadows", "midtones", "highlights", "offset"};
    private static final String[] MEASURED = {"auto", "balance", "match"};

    private static float[] measured(ColorGrade g, String which) { return which.equals("auto") ? g.auto : which.equals("balance") ? g.balance : g.match; }

    private static JsonObject readColor(Clip c) {
        ColorGrade g = c.colorGrade;
        if (g == null) return null;
        JsonObject o = new JsonObject();
        if (!g.enabled) o.addProperty("enabled", false);
        JsonObject sliders = new JsonObject(), keys = new JsonObject();
        for (String s : ColorGrade.SLIDERS) {
            if (g.isKeyed(s)) {
                JsonArray list = new JsonArray();
                for (float[] k : g.keys.get(s)) list.add(key(k[0], k[1], null));
                keys.add(s, list);
            } else if (g.get(s) != 0) sliders.addProperty(s, r(g.get(s)));
        }
        if (sliders.size() > 0) o.add("sliders", sliders);
        if (keys.size() > 0) o.add("keyframes", keys);
        if (g.hsl != null) {
            JsonObject hsl = new JsonObject();
            for (int i = 0; i < ColorGrade.HUES.length && i * 3 + 2 < g.hsl.length; i++) {
                if (g.hsl[i * 3] != 0 || g.hsl[i * 3 + 1] != 0 || g.hsl[i * 3 + 2] != 0) hsl.add(ColorGrade.HUES[i], list(g.hsl, i * 3, 3));
            }
            if (hsl.size() > 0) o.add("hsl", hsl);
        }
        if (g.curves != null) {
            JsonObject curves = new JsonObject();
            for (int i = 0; i < CURVES.length && i < g.curves.length; i++) {
                if (g.curves[i] == null || g.curves[i].length == 0) continue;
                JsonArray points = new JsonArray();
                for (int k = 0; k + 1 < g.curves[i].length; k += 2) points.add(pair(g.curves[i][k], g.curves[i][k + 1]));
                curves.add(CURVES[i], points);
            }
            if (curves.size() > 0) o.add("curves", curves);
        }
        if (g.primary != null) o.add("wheels", wheels(g.primary));
        if (g.log != null) o.add("logWheels", wheels(g.log));
        if (g.wheels != 100) o.addProperty("wheelStrength", r(g.wheels));
        for (String m : MEASURED) if (measured(g, m) != null) o.add(m, list(measured(g, m), 0, measured(g, m).length));
        if (g.lut != null) {
            JsonObject lut = new JsonObject();
            lut.addProperty("name", g.lut.name);
            lut.addProperty("amount", r(g.lut.amount));
            if (g.lut.protectSkin) lut.addProperty("protectSkin", true);
            o.add("lut", lut);
        }
        if (g.hdr != null) {
            JsonObject hdr = new JsonObject();
            hdr.addProperty("from", g.hdr.from);
            hdr.addProperty("opacity", r(g.hdr.opacity));
            hdr.addProperty("nits", r(g.hdr.nits));
            o.add("hdr", hdr);
        }
        if (g.mask != null) {
            JsonObject m = new JsonObject();
            m.addProperty("type", g.mask.type);
            m.addProperty("x", r(g.mask.x));
            m.addProperty("y", r(g.mask.y));
            m.addProperty("width", r(g.mask.w));
            m.addProperty("height", r(g.mask.h));
            m.addProperty("rotation", r(g.mask.rotation));
            m.addProperty("feather", r(g.mask.feather));
            m.addProperty("invert", g.mask.invert);
            o.add("mask", m);
        }
        return o.size() == 0 ? null : o;
    }

    private static JsonArray list(float[] a, int from, int count) {
        JsonArray out = new JsonArray();
        for (int i = from; i < from + count; i++) out.add(r(a[i]));
        return out;
    }

    private static JsonObject wheels(float[] a) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < WHEELS.length && i * 4 + 3 < a.length; i++) o.add(WHEELS[i], list(a, i * 4, 4));
        return o;
    }

    private static float[] numbers(JsonElement e, String what, int count, float min, float max) {
        JsonArray a = array(e, what, count);
        if (a.size() != count) throw bad("\"" + what + "\" needs " + count + " numbers.");
        float[] out = new float[count];
        for (int i = 0; i < count; i++) out[i] = number(a.get(i), what, min, max);
        return out;
    }

    private static float[] writeWheels(float[] old, JsonElement v, String what) {
        if (v.isJsonNull()) return null;
        JsonObject o = object(v, what);
        only(o, what, WHEELS);
        float[] a = old == null ? new float[16] : old.clone();
        for (int i = 0; i < WHEELS.length; i++) if (has(o, WHEELS[i])) System.arraycopy(numbers(o.get(WHEELS[i]), WHEELS[i], 4, -1, 1), 0, a, i * 4, 4);
        return a;
    }

    private static void writeColor(Clip c, JsonElement v) {
        need(c, "color", "video and image clips");
        if (v == null || v.isJsonNull()) { c.colorGrade = null; return; }
        JsonObject o = object(v, "color");
        only(o, "color", "enabled", "sliders", "keyframes", "hsl", "curves", "wheels", "logWheels", "wheelStrength", "auto", "balance", "match", "lut", "hdr", "mask");
        ColorGrade g = c.colorGrade == null ? new ColorGrade() : ColorGrade.copy(c.colorGrade);
        g.enabled = bool(o, "enabled", true);
        if (has(o, "sliders")) {
            JsonObject s = object(o.get("sliders"), "sliders");
            only(s, "sliders", ColorGrade.SLIDERS);
            for (String k : s.keySet()) { g.reset(k); g.set(k, num(s, k, 0, ColorGrade.min(k), 100)); }
        }
        if (has(o, "keyframes")) {
            JsonObject s = object(o.get("keyframes"), "keyframes");
            only(s, "color keyframes", ColorGrade.SLIDERS);
            for (String k : s.keySet()) {
                float plain = g.get(k);
                JsonArray keys = array(s.get(k), k, 500);
                g.reset(k);
                if (keys.size() == 0) g.set(k, plain);
                for (JsonElement x : keys) {
                    JsonObject key = object(x, k);
                    only(key, k, "at", "value");
                    g.putKey(k, num(key, "at", 0, 0, c.duration + 0.05f), num(key, "value", 0, ColorGrade.min(k), 100), 0.001);
                }
            }
        }
        if (o.has("hsl")) {
            if (o.get("hsl").isJsonNull()) g.hsl = null;
            else {
                JsonObject s = object(o.get("hsl"), "hsl");
                only(s, "hsl", ColorGrade.HUES);
                if (g.hsl == null) g.hsl = new float[ColorGrade.HUES.length * 3];
                for (int i = 0; i < ColorGrade.HUES.length; i++) if (has(s, ColorGrade.HUES[i])) System.arraycopy(numbers(s.get(ColorGrade.HUES[i]), ColorGrade.HUES[i], 3, -100, 100), 0, g.hsl, i * 3, 3);
            }
        }
        if (o.has("curves")) {
            if (o.get("curves").isJsonNull()) g.curves = null;
            else {
                JsonObject s = object(o.get("curves"), "curves");
                only(s, "curves", CURVES);
                if (g.curves == null) g.curves = new float[][]{{}, {}, {}, {}};
                for (int i = 0; i < CURVES.length; i++) {
                    if (!s.has(CURVES[i])) continue;
                    JsonArray points = s.get(CURVES[i]).isJsonNull() ? new JsonArray() : array(s.get(CURVES[i]), CURVES[i], 32);
                    TreeMap<Float, Float> sorted = new TreeMap<>();
                    for (JsonElement p : points) { float[] xy = numbers(p, CURVES[i], 2, 0, 1); sorted.put(xy[0], xy[1]); }
                    float[] flat = new float[sorted.size() * 2];
                    int n = 0;
                    for (Map.Entry<Float, Float> e : sorted.entrySet()) { flat[n++] = e.getKey(); flat[n++] = e.getValue(); }
                    g.curves[i] = flat;
                }
            }
        }
        if (o.has("wheels")) g.primary = writeWheels(g.primary, o.get("wheels"), "wheels");
        if (o.has("logWheels")) g.log = writeWheels(g.log, o.get("logWheels"), "logWheels");
        g.wheels = num(o, "wheelStrength", g.wheels, 0, 100);
        // measured on a picture by the editor: an AI can pass on what it read, or take it off
        if (o.has("auto")) g.auto = o.get("auto").isJsonNull() ? null : numbers(o.get("auto"), "auto", 5, -1000, 1000);
        if (o.has("balance")) g.balance = o.get("balance").isJsonNull() ? null : numbers(o.get("balance"), "balance", 4, -1000, 1000);
        if (o.has("match")) g.match = o.get("match").isJsonNull() ? null : numbers(o.get("match"), "match", 13, -1000, 1000);
        if (o.has("lut")) {
            if (o.get("lut").isJsonNull()) g.lut = null;
            else {
                JsonObject s = object(o.get("lut"), "lut");
                only(s, "lut", "name", "amount", "protectSkin");
                if (g.lut == null) throw bad("This clip has no LUT. The user imports one in the Adjust tab; copy_look can bring one over from a clip that has it.");
                g.lut.amount = num(s, "amount", g.lut.amount, 0, 100);
                g.lut.protectSkin = bool(s, "protectSkin", g.lut.protectSkin);
            }
        }
        if (o.has("hdr")) {
            if (o.get("hdr").isJsonNull()) g.hdr = null;
            else {
                JsonObject s = object(o.get("hdr"), "hdr");
                only(s, "hdr", "from", "opacity", "nits");
                if (g.hdr == null) g.hdr = new ColorGrade.Hdr();
                g.hdr.from = choice(s, "from", g.hdr.from, Arrays.asList("hlg", "pq"));
                g.hdr.opacity = num(s, "opacity", g.hdr.opacity, 0, 100);
                g.hdr.nits = num(s, "nits", g.hdr.nits, 50, 10000);
            }
        }
        if (o.has("mask")) {
            if (o.get("mask").isJsonNull()) g.mask = null;
            else {
                JsonObject s = object(o.get("mask"), "mask");
                only(s, "mask", "type", "x", "y", "width", "height", "rotation", "feather", "invert");
                if (g.mask == null) g.mask = new ColorGrade.Mask();
                g.mask.type = choice(s, "type", g.mask.type, Arrays.asList(ColorGrade.Mask.TYPES));
                g.mask.x = num(s, "x", g.mask.x, -2, 3);
                g.mask.y = num(s, "y", g.mask.y, -2, 3);
                g.mask.w = num(s, "width", g.mask.w, 0, 5);
                g.mask.h = num(s, "height", g.mask.h, 0, 5);
                g.mask.rotation = num(s, "rotation", g.mask.rotation, -360, 360);
                g.mask.feather = num(s, "feather", g.mask.feather, 0, 100);
                g.mask.invert = bool(s, "invert", g.mask.invert);
            }
        }
        c.colorGrade = g.isNeutral() ? null : g;
    }

    // ── text ──────────────────────────────────────────────────────────────────────────────────────────

    private static final String[] TEXT = {"content", "fontSize", "font", "fontFile", "bold", "italic", "color", "align", "letterSpacing", "lineSpacing",
            "outlineWidth", "outlineColor", "shadowBlur", "shadowX", "shadowY", "shadowColor", "backgroundColor", "backgroundPadding", "backgroundRadius",
            "wrapWidth", "animateBy", "stagger", "order"};

    private static JsonObject readText(Clip c) {
        if (c.type != ClipType.TEXT) return null;
        TextStyleData s = c.effectiveTextStyle();
        JsonObject o = new JsonObject();
        o.addProperty("content", c.textContent);
        o.addProperty("fontSize", r(c.fontSize));
        if (s.fontName != null && !s.fontName.isEmpty()) o.addProperty("font", s.fontName);
        if (s.fontFile != null) o.addProperty("fontFile", s.fontFile);
        if (s.bold) o.addProperty("bold", true);
        if (s.italic) o.addProperty("italic", true);
        o.addProperty("color", s.colorHex);
        o.addProperty("align", s.alignment);
        if (s.letterSpacing != 0) o.addProperty("letterSpacing", r(s.letterSpacing));
        if (s.lineSpacing != 0) o.addProperty("lineSpacing", r(s.lineSpacing));
        if (s.outlineWidth != 0) { o.addProperty("outlineWidth", r(s.outlineWidth)); o.addProperty("outlineColor", s.outlineColorHex); }
        if (s.shadowBlur != 0 || s.shadowOffsetX != 0 || s.shadowOffsetY != 0) {
            o.addProperty("shadowBlur", r(s.shadowBlur));
            o.addProperty("shadowX", r(s.shadowOffsetX));
            o.addProperty("shadowY", r(s.shadowOffsetY));
            o.addProperty("shadowColor", s.shadowColorHex);
        }
        if (s.backgroundColorHex != null && !s.backgroundColorHex.endsWith("00") || s.backgroundPadding != 0) {
            o.addProperty("backgroundColor", s.backgroundColorHex);
            o.addProperty("backgroundPadding", r(s.backgroundPadding));
            o.addProperty("backgroundRadius", r(s.backgroundRadius));
        }
        if (s.wrapWidth != 0) o.addProperty("wrapWidth", r(s.wrapWidth));
        if (s.unitMode != null) o.addProperty("animateBy", s.unitMode.toLowerCase(Locale.ROOT));
        if (s.stagger != 0) o.addProperty("stagger", r(s.stagger));
        if (s.unitOrder != null) o.addProperty("order", s.unitOrder.toLowerCase(Locale.ROOT));
        return o;
    }

    private static void writeText(Clip c, JsonObject o, Place at) {
        need(c, "text", "text clips");
        only(o, "text", TEXT);
        if (has(o, "content")) c.textContent = str(o, "content", "");
        c.fontSize = num(o, "fontSize", c.fontSize, 1, 2000);
        TextStyleData s = c.editableTextStyle();
        if (o.has("font")) {
            String f = str(o, "font", "").trim();
            if (!ClipPreset.isPlain(f)) throw bad("\"font\" must be a font family's name.");
            s.fontName = f;
            s.fontFile = null;      // an imported file would win over the family
        }
        if (o.has("fontFile")) {
            String f = str(o, "fontFile", "");
            if (f.isEmpty()) s.fontFile = null;
            else {
                if (!McpTimelineTools.fonts(at.editor).contains(f)) throw bad("The project has no font file \"" + f + "\". list_options shows the ones it has.");
                s.fontFile = f;
            }
        }
        s.bold = bool(o, "bold", s.bold);
        s.italic = bool(o, "italic", s.italic);
        s.colorHex = color(o, "color", s.colorHex, true);
        s.alignment = choice(o, "align", s.alignment, Arrays.asList("left", "center", "right"));
        s.letterSpacing = num(o, "letterSpacing", s.letterSpacing, -200, 1000);
        s.lineSpacing = num(o, "lineSpacing", s.lineSpacing, -500, 1000);
        s.outlineWidth = num(o, "outlineWidth", s.outlineWidth, 0, 200);
        s.outlineColorHex = color(o, "outlineColor", s.outlineColorHex, true);
        s.shadowBlur = num(o, "shadowBlur", s.shadowBlur, 0, 500);
        s.shadowOffsetX = num(o, "shadowX", s.shadowOffsetX, -1000, 1000);
        s.shadowOffsetY = num(o, "shadowY", s.shadowOffsetY, -1000, 1000);
        s.shadowColorHex = color(o, "shadowColor", s.shadowColorHex, true);
        s.backgroundColorHex = color(o, "backgroundColor", s.backgroundColorHex, true);
        s.backgroundPadding = num(o, "backgroundPadding", s.backgroundPadding, 0, 1000);
        s.backgroundRadius = num(o, "backgroundRadius", s.backgroundRadius, 0, 1000);
        s.wrapWidth = num(o, "wrapWidth", s.wrapWidth, -1, 20000);
        if (o.has("animateBy")) {
            String m = choice(o, "animateBy", "none", Arrays.asList("none", "character", "word", "line"));
            s.unitMode = m.equals("none") ? null : m.toUpperCase(Locale.ROOT);
        }
        s.stagger = num(o, "stagger", s.stagger, 0, 0.95f);
        if (o.has("order")) {
            String m = choice(o, "order", "forward", Arrays.asList("forward", "reverse", "center_out", "random"));
            s.unitOrder = m.equals("forward") ? null : m.toUpperCase(Locale.ROOT);
        }
        s.clearPreset();
    }

    // ── audio, motion, flags ──────────────────────────────────────────────────────────────────────────

    private static JsonObject readAudio(Clip c) {
        if (!sounds(c)) return null;
        JsonObject o = new JsonObject();
        if (c.audioFadeIn != 0) o.addProperty("fadeIn", r(c.audioFadeIn));
        if (c.audioFadeOut != 0) o.addProperty("fadeOut", r(c.audioFadeOut));
        if (c.audioNormalize) o.addProperty("normalize", true);
        if (c.audioDuck) o.addProperty("duckOthersDb", r(c.audioDuckDb));
        if (c.audioDenoise) o.addProperty("noiseReductionDb", r(c.audioDenoiseDb));
        if (VoiceCleanup.mode(c) != null) o.addProperty("voiceCleanup", c.voiceCleanup);
        if (c.voiceFilter != null) {
            o.addProperty("voiceFilter", c.voiceFilter);
            o.addProperty("voiceFilterStrength", r(c.voiceFilterAmount));
        }
        if (c.audioAdjustPitch) o.addProperty("pitchFollowsSpeed", true);
        return o.size() == 0 ? null : o;
    }

    private static void writeAudio(Clip c, JsonObject o, Place at) {
        need(c, "audio", "clips with sound");
        only(o, "audio", "fadeIn", "fadeOut", "normalize", "duckOthersDb", "noiseReductionDb", "voiceCleanup", "voiceFilter", "voiceFilterStrength", "pitchFollowsSpeed");
        c.audioFadeIn = num(o, "fadeIn", c.audioFadeIn, 0, 3600);
        c.audioFadeOut = num(o, "fadeOut", c.audioFadeOut, 0, 3600);
        if (o.has("normalize")) {
            boolean on = bool(o, "normalize", false);
            if (!on) { c.audioNormalize = false; c.audioNormalizeDb = 0; }
            else if (!normalize(c, at.editor)) throw bad("There is nothing to measure for \"normalize\" yet (the preview sound is still being made, it is silent, or the clip is over 20 minutes).");
        }
        if (o.has("duckOthersDb")) {
            c.audioDuck = !o.get("duckOthersDb").isJsonNull();
            c.audioDuckDb = num(o, "duckOthersDb", c.audioDuckDb, -30, 0);
        }
        if (o.has("noiseReductionDb")) {
            c.audioDenoise = !o.get("noiseReductionDb").isJsonNull();
            c.audioDenoiseDb = num(o, "noiseReductionDb", c.audioDenoiseDb, AudioDenoise.MIN_DB, AudioDenoise.MAX_DB);
        }
        if (o.has("voiceCleanup")) {
            String m = choice(o, "voiceCleanup", "none", Arrays.asList("none", VoiceCleanup.ECHO, VoiceCleanup.ENHANCE));
            c.voiceCleanup = m.equals("none") ? null : m;
        }
        if (o.has("voiceFilter")) {
            String id = str(o, "voiceFilter", "none");
            if (id.equals("none")) c.voiceFilter = null;
            else {
                if (VoiceFilter.find(id) == null) throw bad("Unknown voice filter \"" + id + "\". list_options shows them.");
                c.voiceFilter = id;
            }
        }
        c.voiceFilterAmount = num(o, "voiceFilterStrength", c.voiceFilterAmount, 0, 1);
        c.audioAdjustPitch = bool(o, "pitchFollowsSpeed", c.audioAdjustPitch);
    }

    /** Measures the clip's loudest sample and sets the gain for it; false when there is nothing to measure. */
    static boolean normalize(Clip c, McpEditor e) {
        double seconds = c.timeMap().sourceOffset(c.duration);
        if (seconds > 1200 || e.mcpProject() == null) return false;
        float db = AudioNormalize.measureGainDb(new java.io.File(c.getAbsolutePreviewPath(e.mcpProject(), ".wav")), c.startClipTrim, seconds);
        if (Float.isNaN(db)) return false;
        c.audioNormalize = true;
        c.audioNormalizeDb = db;
        return true;
    }

    private static JsonObject readMotion(Clip c) {
        JsonObject o = new JsonObject();
        if (c.opticalFlow != null) {
            ClipOpticalFlow f = c.opticalFlow;
            JsonObject s = new JsonObject();
            if (!f.enabled) s.addProperty("enabled", false);
            s.addProperty("method", f.method().name().toLowerCase(Locale.ROOT));
            s.addProperty("fps", r(f.fps));
            if (f.method() == ClipOpticalFlow.Method.GLITCH) {
                s.addProperty("search", f.searchMethod().id);
                if (f.staysInPlace()) s.addProperty("staysInPlace", true);
                if (f.adaptsEdges()) s.addProperty("adaptsEdges", true);
            }
            o.add("smoothSlowMo", s);
        }
        if (c.motionBlur != null) {
            JsonObject b = new JsonObject();
            if (!c.motionBlur.enabled) b.addProperty("enabled", false);
            b.addProperty("direction", c.motionBlur.direction().name().toLowerCase(Locale.ROOT));
            b.addProperty("passes", c.motionBlur.effectivePasses());
            o.add("motionBlur", b);
        }
        if (c.motionTracking != null) o.addProperty("followsTrackedObject", true);
        return o.size() == 0 ? null : o;
    }

    private static void writeMotion(Clip c, JsonObject o) {
        need(c, "motion", "clips with a picture");
        only(o, "motion", "smoothSlowMo", "motionBlur", "followsTrackedObject");
        if (o.has("smoothSlowMo")) {
            if (o.get("smoothSlowMo").isJsonNull()) c.opticalFlow = null;
            else {
                if (c.type != ClipType.VIDEO) throw bad("\"smoothSlowMo\" is only for video clips.");
                JsonObject s = object(o.get("smoothSlowMo"), "smoothSlowMo");
                only(s, "smoothSlowMo", "enabled", "method", "fps", "search", "staysInPlace", "adaptsEdges");
                ClipOpticalFlow f = c.opticalFlow == null ? new ClipOpticalFlow() : new ClipOpticalFlow(c.opticalFlow);
                f.enabled = bool(s, "enabled", true);
                f.setMethod(oneOf(s, "method", f.method(), ClipOpticalFlow.Method.class));
                f.fps = num(s, "fps", f.fps, 1, 480);
                if (has(s, "search")) {
                    List<String> ids = new ArrayList<>();
                    for (ClipOpticalFlow.Search x : ClipOpticalFlow.Search.values()) ids.add(x.id);
                    f.search = choice(s, "search", f.search, ids);
                }
                if (has(s, "staysInPlace")) f.setStaysInPlace(bool(s, "staysInPlace", false));
                if (has(s, "adaptsEdges")) f.setAdaptsEdges(bool(s, "adaptsEdges", false));
                c.opticalFlow = f;
            }
        }
        if (o.has("motionBlur")) {
            if (o.get("motionBlur").isJsonNull()) c.motionBlur = null;
            else {
                JsonObject s = object(o.get("motionBlur"), "motionBlur");
                only(s, "motionBlur", "enabled", "direction", "passes");
                ClipMotionBlur b = c.motionBlur == null ? new ClipMotionBlur() : new ClipMotionBlur(c.motionBlur);
                b.enabled = bool(s, "enabled", true);
                b.setDirection(oneOf(s, "direction", b.direction(), ClipMotionBlur.Direction.class));
                b.passes = Math.round(num(s, "passes", b.passes, 1, 32));
                c.motionBlur = b;
            }
        }
    }

    private static JsonObject readFlags(Clip c) {
        JsonObject o = new JsonObject();
        if (c.isMute) o.addProperty("muted", true);
        if (c.isReverse) o.addProperty("reversed", true);
        if (c.isLockedForTemplate) o.addProperty("lockedForTemplate", true);
        if (c.allowTemplateStyle) o.addProperty("templateMayChangeStyle", true);
        return o.size() == 0 ? null : o;
    }

    private static void writeFlags(Clip c, JsonObject o) {
        only(o, "flags", "muted", "reversed", "lockedForTemplate", "templateMayChangeStyle");
        c.isMute = bool(o, "muted", c.isMute);
        boolean reversed = bool(o, "reversed", c.isReverse);
        if (reversed && !timed(c)) throw bad("Only video and audio clips can play backwards.");
        c.isReverse = reversed;
        c.isLockedForTemplate = bool(o, "lockedForTemplate", c.isLockedForTemplate);
        if (has(o, "templateMayChangeStyle") && c.type != ClipType.TEXT) throw bad("\"templateMayChangeStyle\" is only for text clips.");
        c.allowTemplateStyle = bool(o, "templateMayChangeStyle", c.allowTemplateStyle);
    }

    /** What the editor has to make in the background after these sections changed (a reversed or cleaned copy, a cut-out). */
    static boolean needsMediaWork(String section) { return section.equals("flags") || section.equals("audio") || section.equals("background"); }

    // ── from one clip to another ──────────────────────────────────────────────────────────────────────

    /** Gives {@code to} a section of {@code from}, with everything in it (a LUT and the exact values too). */
    static void copy(Clip from, Clip to, String section, Place at) {
        Clip f = new Clip(from);     // copies share nothing with the original
        switch (section) {
            case "blend": to.blendMode = f.blendMode; return;
            case "color": to.colorGrade = f.colorGrade; return;
            case "masks": to.masks = f.masks; return;
            case "effect": if (from.type != ClipType.EFFECT && to.type != ClipType.EFFECT) { to.clipEffect = f.clipEffect; return; } break;
            case "chroma": to.chromaKeys = f.chromaKeys; return;
            case "motion": to.motionBlur = f.motionBlur; if (to.type == ClipType.VIDEO) to.opticalFlow = f.opticalFlow; return;
            case "text": to.textStyle = new TextStyleData(f.effectiveTextStyle()); to.fontSize = f.fontSize; return;   // its words stay
            default: break;
        }
        JsonElement v = read(from, section, at);
        if (section.equals("properties")) {
            JsonObject all = new JsonObject();
            for (ValueType t : ValueType.CHANNELS) if (!t.isChroma() && t != ValueType.Speed && !from.keyframes.isAnimated(t) && !to.keyframes.isAnimated(t)) to.videoProperties.setValue(from.videoProperties.getValue(t), t);
            to.videoProperties.flipH = from.videoProperties.flipH;
            to.videoProperties.flipV = from.videoProperties.flipV;
            v = all;
        } else if (section.equals("animations")) {
            JsonObject all = v == null ? new JsonObject() : v.getAsJsonObject();
            for (String s : SLOTS) if (!all.has(s) && (!s.startsWith("text_") || to.type == ClipType.TEXT)) all.add(s, com.google.gson.JsonNull.INSTANCE);
            if (to.type != ClipType.TEXT) for (String s : SLOTS) if (s.startsWith("text_")) all.remove(s);
            v = all;
        } else if (section.equals("keyframes")) {
            JsonObject all = v == null ? new JsonObject() : v.getAsJsonObject();
            all.remove("speed");
            for (Map.Entry<String, JsonElement> e : all.entrySet()) {      // a shorter clip keeps the part that fits
                JsonArray fit = new JsonArray();
                for (JsonElement k : e.getValue().getAsJsonArray()) if (k.getAsJsonObject().get("at").getAsFloat() <= to.duration) fit.add(k);
                e.setValue(fit);
            }
            for (ValueType t : ValueType.CHANNELS) if (t != ValueType.Speed && to.keyframes.isAnimated(t) && !all.has(t.channelName())) all.add(t.channelName(), new JsonArray());
            v = all;
        } else if (section.equals("speed")) {
            JsonObject all = v == null ? new JsonObject() : v.getAsJsonObject();
            all.remove("preset");
            if (!all.has("curve") && !all.has("speed")) all.addProperty("speed", 1);
            if (!all.has("velocityEffect")) all.addProperty("velocityEffect", "none");
            v = all;
        } else if (section.equals("audio") || section.equals("flags")) {
            JsonObject all = new JsonObject();
            if (section.equals("flags")) { all.addProperty("muted", from.isMute); if (timed(to)) all.addProperty("reversed", from.isReverse); }
            else {
                to.audioDuck = f.audioDuck; to.audioDuckDb = f.audioDuckDb;
                to.audioDenoise = f.audioDenoise; to.audioDenoiseDb = f.audioDenoiseDb;
                to.voiceFilter = f.voiceFilter; to.voiceFilterAmount = f.voiceFilterAmount;
                to.voiceCleanup = f.voiceCleanup;
                to.audioFadeIn = f.audioFadeIn; to.audioFadeOut = f.audioFadeOut;
                to.audioAdjustPitch = f.audioAdjustPitch;
                if (f.audioNormalize) normalize(to, at.editor); else { to.audioNormalize = false; to.audioNormalizeDb = 0; }
            }
            v = all;
        }
        write(to, section, v, at);
    }

    /** Names for list_options. */
    static Map<String, List<String>> choices() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        List<String> properties = new ArrayList<>();
        for (ValueType t : ValueType.CHANNELS) if (!t.isChroma()) properties.add(t.channelName());
        properties.add("chroma channels: " + ValueType.chroma(0, 0).channelName() + ", " + ValueType.chroma(0, 1).channelName() + ", " + ValueType.chroma(0, 2).channelName()
                + ", " + ValueType.chroma(0, 3).channelName() + " (0 = the first colour, up to " + (ChromaKey.MAX_KEYS - 1) + "; keyframes only)");
        m.put("properties", properties);
        m.put("easings", Arrays.asList(names(EasingType.class).toUpperCase(Locale.ROOT).split(", ")));
        m.put("blendModes", Arrays.asList(names(ClipBlendMode.class).split(", ")));
        m.put("maskShapes", Arrays.asList(names(ClipMask.Shape.class).split(", ")));
        m.put("transitionModes", Arrays.asList(names(TransitionTiming.Mode.class).split(", ")));
        m.put("colorSliders", Arrays.asList(ColorGrade.SLIDERS));
        m.put("speedCurves", Arrays.asList(SpeedCurve.presetIds()));
        m.put("velocityEffects", Arrays.asList(VelocityEffect.IDS));
        List<String> voices = new ArrayList<>();
        for (VoiceFilter f : VoiceFilter.ALL) voices.add(f.id);
        m.put("voiceFilters", voices);
        return m;
    }
}
