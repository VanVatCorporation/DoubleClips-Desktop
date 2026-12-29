package com.vanvatcorporation.doubleclips.scene3d;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty;
import com.vanvatcorporation.doubleclips.data.editing.EasingType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A 3D scene clip's scene, kept as text in the clip's {@code sceneConfig}: a camera, lights and objects. Every number of a node (place,
 * turn, size, opacity, ...) is a named value that can have keyframes in the clip's local time. The same file on Android and desktop;
 * iOS: Scene3D.swift reads and writes the same JSON.
 */
public final class Scene3d {
    public static final int VERSION = 2, MAX_NODES = 200;

    public static final class Key {
        public float t, v;
        public String e = "EASE_IN_OUT_SINE";
        public Key() { }
        public Key(float t, float v, String e) { this.t = t; this.v = v; this.e = e; }
    }

    /** One number of a node: its name in the file, its label, its default and what a slider for it covers. */
    public static final class Channel {
        public final String id, label, group;
        public final float def, min, max;
        Channel(String id, String label, String group, float def, float min, float max) {
            this.id = id; this.label = label; this.group = group; this.def = def; this.min = min; this.max = max;
        }
    }

    public static final class Node {
        /** camera, ambient, sun, point; box, sphere, cylinder, cone, pyramid, torus, plane; model. */
        public String kind = "box";
        public String name = "";
        public String color = "#FFFFFF";
        /** The file name of a picture in the project, put on the object; null = plain colour. */
        public String texture;
        /** The file name of a model in the project (.glb, .obj), for kind "model". */
        public String file;
        public boolean hidden;
        /** A sun light's shadows. */
        public Boolean shadow;
        /** Values that aren't their channel's default. */
        public Map<String, Float> v = new LinkedHashMap<>();
        /** Keyframes, by channel, in time order. */
        public Map<String, List<Key>> k = new LinkedHashMap<>();

        public Node() { }
        public Node(String kind, String name) { this.kind = kind; this.name = name; }

        public boolean isCamera() { return "camera".equals(kind); }
        public boolean isLight() { return "ambient".equals(kind) || "sun".equals(kind) || "point".equals(kind); }
        public boolean isObject() { return !isCamera() && !isLight(); }

        public float base(String id) {
            Float f = v.get(id);
            return f != null ? f : defaultOf(kind, id);
        }
        public boolean animated(String id) { List<Key> keys = k.get(id); return keys != null && !keys.isEmpty(); }

        /** The value at a local time: its keyframes, else its plain value. */
        public float at(String id, float time) {
            List<Key> keys = k.get(id);
            if (keys == null || keys.isEmpty()) return base(id);
            Key a = keys.get(0);
            if (time <= a.t) return a.v;
            for (int i = 1; i < keys.size(); i++) {
                Key b = keys.get(i);
                if (time < b.t) return a.v + (b.v - a.v) * ease((time - a.t) / Math.max(1e-5f, b.t - a.t), a.e);
                a = b;
            }
            return a.v;
        }

        /** Index of the channel's keyframe at that time (within half a frame), or -1. */
        public int keyAt(String id, float time, int frameRate) {
            List<Key> keys = k.get(id);
            if (keys != null) for (int i = 0; i < keys.size(); i++) if (Math.abs(keys.get(i).t - time) <= 0.5f / Math.max(1, frameRate)) return i;
            return -1;
        }

        /** A new value at a time: an animated channel gets (or changes) a keyframe there, any other just changes. */
        public void set(String id, float value, float time, int frameRate) {
            if (animated(id)) putKey(id, time, value, null, frameRate); else setBase(id, value);
        }
        public void setBase(String id, float value) {
            if (value == defaultOf(kind, id)) v.remove(id); else v.put(id, value);
        }
        public void putKey(String id, float time, float value, String easing, int frameRate) {
            time = Math.max(0f, Math.round(time * frameRate) / (float) Math.max(1, frameRate));
            List<Key> keys = k.get(id);
            if (keys == null) k.put(id, keys = new ArrayList<>());
            int i = keyAt(id, time, frameRate);
            if (i >= 0) { keys.get(i).v = value; if (easing != null) keys.get(i).e = easing; return; }
            int at = 0;
            while (at < keys.size() && keys.get(at).t < time) at++;
            keys.add(at, new Key(time, value, easing != null ? easing : at > 0 ? keys.get(at - 1).e : "EASE_IN_OUT_SINE"));
        }
        /** Takes the keyframe away; the last one leaves its value behind. */
        public void removeKey(String id, int index) {
            List<Key> keys = k.get(id);
            if (keys == null || index < 0 || index >= keys.size()) return;
            float left = keys.remove(index).v;
            if (keys.isEmpty()) { k.remove(id); setBase(id, left); }
        }
        /** The diamond: a keyframe at that time with the value shown there, or none any more. */
        public void toggleKey(String id, float time, int frameRate) {
            int i = keyAt(id, time, frameRate);
            if (i >= 0) removeKey(id, i); else putKey(id, time, at(id, time), null, frameRate);
        }
    }

    public int version = VERSION;
    /** The colour behind everything; null = see-through, the tracks below show. */
    public String background;
    public List<Node> nodes = new ArrayList<>();

    // ---- the numbers of each kind ----

    private static final Channel[] PLACE = {
            new Channel("px", "Position X", "Position", 0, -10, 10), new Channel("py", "Position Y", "Position", 0, -10, 10), new Channel("pz", "Position Z", "Position", 0, -10, 10)};
    private static final Channel[] OBJECT = join(PLACE,
            new Channel("rx", "Rotation X", "Rotation", 0, -360, 360), new Channel("ry", "Rotation Y", "Rotation", 0, -360, 360), new Channel("rz", "Rotation Z", "Rotation", 0, -360, 360),
            new Channel("sx", "Scale X", "Scale", 1, 0, 5), new Channel("sy", "Scale Y", "Scale", 1, 0, 5), new Channel("sz", "Scale Z", "Scale", 1, 0, 5),
            new Channel("opacity", "Opacity", "Material", 1, 0, 1), new Channel("shine", "Shine", "Material", 0.3f, 0, 1),
            new Channel("glow", "Glow", "Material", 0, 0, 1), new Channel("tile", "Texture repeat", "Material", 1, 1, 20));
    private static final Channel[] CAMERA = {
            new Channel("px", "Position X", "Position", 0, -20, 20), new Channel("py", "Position Y", "Position", 1.5f, -20, 20), new Channel("pz", "Position Z", "Position", 6, -20, 20),
            new Channel("tx", "Look at X", "Look at", 0, -20, 20), new Channel("ty", "Look at Y", "Look at", 0, -20, 20), new Channel("tz", "Look at Z", "Look at", 0, -20, 20),
            new Channel("fov", "Field of view", "Lens", 45, 10, 120), new Channel("roll", "Roll", "Lens", 0, -180, 180)};
    private static final Channel[] SUN = {
            new Channel("px", "Position X", "Position", 3, -20, 20), new Channel("py", "Position Y", "Position", 5, -20, 20), new Channel("pz", "Position Z", "Position", 4, -20, 20),
            new Channel("power", "Brightness", "Light", 0.8f, 0, 3)};
    private static final Channel[] POINT = {
            new Channel("px", "Position X", "Position", 0, -20, 20), new Channel("py", "Position Y", "Position", 2, -20, 20), new Channel("pz", "Position Z", "Position", 2, -20, 20),
            new Channel("power", "Brightness", "Light", 1, 0, 5), new Channel("range", "Reach", "Light", 8, 0.5f, 40)};
    private static final Channel[] AMBIENT = {new Channel("power", "Brightness", "Light", 0.35f, 0, 1)};
    private static final Channel[] MODEL = join(OBJECT, new Channel("play", "Animation speed", "Model", 1, 0, 4));

    private static Channel[] join(Channel[] a, Channel... b) {
        Channel[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
    public static Channel[] channels(String kind) {
        switch (kind) {
            case "camera": return CAMERA;
            case "sun": return SUN;
            case "point": return POINT;
            case "ambient": return AMBIENT;
            case "model": return MODEL;
            default: return OBJECT;
        }
    }
    static float defaultOf(String kind, String id) {
        for (Channel c : channels(kind)) if (c.id.equals(id)) return c.def;
        return 0f;
    }

    public static final String[] SHAPES = {"box", "sphere", "cylinder", "cone", "pyramid", "torus", "plane"};
    public static final String[] SHAPE_NAMES = {"Box", "Ball", "Cylinder", "Cone", "Pyramid", "Ring", "Flat square"};
    public static final String[] MOTIONS = {"Spin", "Float", "Swing", "Grow in", "Fly in", "Bounce", "Orbit camera"};

    /** The project files the scene uses: pictures and models, each once. */
    public java.util.Set<String> files() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (Node n : nodes) {
            if (n.texture != null && !n.texture.isEmpty()) out.add(n.texture);
            if (n.file != null && !n.file.isEmpty()) out.add(n.file);
        }
        return out;
    }
    public void renameFile(String from, String to) {
        for (Node n : nodes) {
            if (from.equals(n.texture)) n.texture = to;
            if (from.equals(n.file)) n.file = to;
        }
    }

    /** A new scene: the camera, soft light, a sun and one box. */
    public static Scene3d fresh() {
        Scene3d s = new Scene3d();
        s.nodes.add(new Node("camera", "Camera"));
        s.nodes.add(new Node("ambient", "Soft light"));
        s.nodes.add(new Node("sun", "Sun"));
        Node box = new Node("box", "Box");
        box.color = "#4C8DFF";
        box.setBase("ry", 30);
        s.nodes.add(box);
        return s;
    }

    public Node camera() {
        for (Node n : nodes) if (n.isCamera()) return n;
        return new Node("camera", "Camera");
    }

    /**
     * Puts a ready-made motion on a node as keyframes over a clip of {@code length} seconds. Like the timeline's keyframe presets it
     * starts from the plain values, so a second one of the same kind replaces the first. "Orbit camera" (the last) moves the camera.
     */
    public void applyMotion(int which, Node n, float length, int frameRate) {
        float end = Math.max(0.1f, length);
        String soft = "EASE_IN_OUT_SINE";
        if (which == 6) {
            Node cam = camera();
            float dx = cam.base("px") - cam.base("tx"), dz = cam.base("pz") - cam.base("tz"), r = (float) Math.hypot(dx, dz);
            double a0 = Math.atan2(dx, dz);
            cam.k.remove("px"); cam.k.remove("pz");
            for (int i = 0; i <= 24; i++) {
                double a = a0 + Math.PI * 2 * i / 24;
                cam.putKey("px", end * i / 24, cam.base("tx") + r * (float) Math.sin(a), "LINEAR", frameRate);
                cam.putKey("pz", end * i / 24, cam.base("tz") + r * (float) Math.cos(a), "LINEAR", frameRate);
            }
            return;
        }
        if (n == null || !n.isObject()) return;
        switch (which) {
            case 0:
                n.k.remove("ry");
                n.putKey("ry", 0, n.base("ry"), "LINEAR", frameRate);
                n.putKey("ry", end, n.base("ry") + 360f * Math.max(1, Math.round(end / 4f)), "LINEAR", frameRate);
                break;
            case 1: case 2: {
                String id = which == 1 ? "py" : "rz";
                float by = which == 1 ? 0.25f : 15f;
                int half = Math.max(1, Math.min(60, Math.round(end / 1.2f)));
                n.k.remove(id);
                for (int i = 0; i <= half; i++) n.putKey(id, end * i / half, n.base(id) + (i % 2 == 0 ? -by : by), soft, frameRate);
                break;
            }
            case 3:
                for (String id : new String[]{"sx", "sy", "sz"}) {
                    n.k.remove(id);
                    n.putKey(id, 0, 0f, "EASE_OUT_BACK", frameRate);
                    n.putKey(id, Math.min(0.8f, end), n.base(id), "EASE_OUT_BACK", frameRate);
                }
                break;
            case 4:
                n.k.remove("pz"); n.k.remove("opacity");
                n.putKey("pz", 0, n.base("pz") - 12f, "EASE_OUT_CUBIC", frameRate);
                n.putKey("pz", Math.min(1f, end), n.base("pz"), "EASE_OUT_CUBIC", frameRate);
                n.putKey("opacity", 0, 0f, "LINEAR", frameRate);
                n.putKey("opacity", Math.min(0.4f, end), n.base("opacity"), "LINEAR", frameRate);
                break;
            default:
                n.k.remove("py");
                n.putKey("py", 0, n.base("py") + 5f, "EASE_OUT_BOUNCE", frameRate);
                n.putKey("py", Math.min(1.2f, end), n.base("py"), "EASE_OUT_BOUNCE", frameRate);
        }
    }

    // ---- text ----

    private static final Gson GSON = new Gson();

    public String toJson() { return GSON.toJson(this); }
    public Scene3d copy() { return parse(toJson()); }

    /** Reads a clip's scene. Never fails: what can't be read is a new scene, and the first Android experiment's cubes are taken over. */
    public static Scene3d parse(String json) {
        try {
            JsonElement root = json == null || json.trim().isEmpty() ? null : new JsonParser().parse(json);
            if (root == null || !root.isJsonObject()) return fresh();
            JsonObject o = root.getAsJsonObject();
            if (!o.has("version")) return old(o);
            Scene3d s = GSON.fromJson(o, Scene3d.class);
            List<Node> good = new ArrayList<>();
            if (s.nodes != null) for (Node n : s.nodes) {
                if (n == null || n.kind == null || good.size() >= MAX_NODES) continue;
                if (n.name == null) n.name = "";
                if (n.v == null) n.v = new LinkedHashMap<>();
                if (n.k == null) n.k = new LinkedHashMap<>();
                n.v.values().removeAll(java.util.Collections.singleton(null));
                n.k.values().removeAll(java.util.Collections.singleton(null));
                for (List<Key> keys : n.k.values()) {
                    keys.removeAll(java.util.Collections.singleton(null));
                    java.util.Collections.sort(keys, (a, b) -> Float.compare(a.t, b.t));
                }
                good.add(n);
            }
            s.nodes = good;
            if (s.nodes.isEmpty()) return fresh();
            return s;
        } catch (RuntimeException broken) {
            return fresh();
        }
    }

    private static Scene3d old(JsonObject o) {
        Scene3d s = fresh();
        JsonArray objects = o.has("objects") && o.get("objects").isJsonArray() ? o.getAsJsonArray("objects") : new JsonArray();
        if (objects.size() == 0) return s;
        s.nodes.remove(s.nodes.size() - 1);
        for (JsonElement e : objects) {
            JsonObject c = e.getAsJsonObject();
            Node n = new Node("box", "Box");
            float size = c.has("size") ? c.get("size").getAsFloat() : 1f;
            for (String id : new String[]{"sx", "sy", "sz"}) n.setBase(id, size);
            if (c.has("position")) for (int i = 0; i < 3; i++) n.setBase(PLACE[i].id, c.getAsJsonArray("position").get(i).getAsFloat());
            if (c.has("material") && c.getAsJsonObject("material").has("color")) n.color = c.getAsJsonObject("material").get("color").getAsString();
            s.nodes.add(n);
        }
        return s;
    }

    static float ease(float t, String easing) {
        EasingType type;
        try { type = EasingType.valueOf(easing); } catch (RuntimeException unknown) { type = EasingType.LINEAR; }
        return AnimatedProperty.ease(t, type);
    }

    /** "#RRGGBB" as r, g, b in 0 ... 1; white when it isn't one. */
    public static float[] rgb(String hex) {
        if (hex == null || !hex.matches("#[0-9a-fA-F]{6,8}")) return new float[]{1, 1, 1};
        int c = (int) Long.parseLong(hex.substring(hex.length() - 6), 16);
        return new float[]{(c >> 16 & 255) / 255f, (c >> 8 & 255) / 255f, (c & 255) / 255f};
    }
}
