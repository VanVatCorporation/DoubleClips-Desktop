package com.vanvatcorporation.doubleclips.scene3d;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The shapes of a 3D scene, and models read from .obj and .glb files. The same file on Android and desktop; iOS: Scene3DMesh.swift. */
public final class Mesh3d {
    /** Biggest model that is opened: more would make every frame slow. */
    public static final int MAX_TRIANGLES = 1_000_000;

    /** A picture as 0xAARRGGBB, with ever smaller copies of itself for objects far away. */
    public static final class Texture {
        public final int w, h;
        public final int[] argb;
        public final boolean seeThrough;
        final Texture smaller;
        public Texture(int w, int h, int[] argb) {
            this.w = w; this.h = h; this.argb = argb;
            boolean clear = false;
            for (int p : argb) if (p >>> 24 < 250) { clear = true; break; }
            seeThrough = clear;
            smaller = w > 1 && h > 1 ? half() : null;
        }
        private Texture half() {
            int nw = w / 2, nh = h / 2;
            int[] out = new int[nw * nh];
            for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) {
                int a = 0, r = 0, g = 0, b = 0;
                for (int i = 0; i < 4; i++) {
                    int p = argb[(y * 2 + (i >> 1)) * w + x * 2 + (i & 1)];
                    a += p >>> 24; r += p >> 16 & 255; g += p >> 8 & 255; b += p & 255;
                }
                out[y * nw + x] = a / 4 << 24 | r / 4 << 16 | g / 4 << 8 | b / 4;
            }
            return new Texture(nw, nh, out);
        }
    }

    /** Turns a picture file's bytes into pixels; the platform's own reader. */
    public interface ImageReader { Texture read(byte[] file) throws IOException; }

    /** Triangles with one colour or texture. */
    public static final class Part {
        float[] pos, nor, uv;
        int[] tri;
        int node = -1;
        float[] color = {1, 1, 1, 1};
        Texture texture;
        boolean bothSides;
    }

    /** A place in a .glb file's tree, and what its animation does to it. */
    static final class Joint {
        int parent = -1;
        float[] t = {0, 0, 0}, r = {0, 0, 0, 1}, s = {1, 1, 1}, matrix;
        Curve ct, cr, cs;
    }
    static final class Curve {
        float[] time, value;
        boolean step;
        /** The value at a time; a turn (4 numbers) goes the short way round. */
        void at(float at, float[] out) {
            int n = out.length, i = 0;
            while (i < time.length - 1 && time[i + 1] <= at) i++;
            int j = Math.min(i + 1, time.length - 1);
            float f = j == i || step || at <= time[i] ? 0 : (at - time[i]) / Math.max(1e-6f, time[j] - time[i]);
            float dot = 0;
            for (int c = 0; c < n; c++) dot += value[i * n + c] * value[j * n + c];
            float sign = n == 4 && dot < 0 ? -1 : 1, len = 0;
            for (int c = 0; c < n; c++) { out[c] = value[i * n + c] * (1 - f) + sign * value[j * n + c] * f; len += out[c] * out[c]; }
            if (n == 4 && len > 0) { len = (float) Math.sqrt(len); for (int c = 0; c < 4; c++) out[c] /= len; }
        }
    }

    public final List<Part> parts = new ArrayList<>();
    Joint[] joints = {};
    /** Seconds of the model's own animation; 0 = none. */
    public float animation;
    /** Puts a model of any size in the middle, 2 units large. Shapes: null. */
    float[] fit;

    // ---- shapes ----

    private static final Map<String, Mesh3d> SHAPES = new HashMap<>();

    public static synchronized Mesh3d shape(String kind) {
        Mesh3d m = SHAPES.get(kind);
        if (m == null) SHAPES.put(kind, m = make(kind));
        return m;
    }

    private static final class Maker {
        final List<float[]> v = new ArrayList<>();
        final List<Integer> t = new ArrayList<>();
        int add(float x, float y, float z, float nx, float ny, float nz, float u, float w) {
            v.add(new float[]{x, y, z, nx, ny, nz, u, w});
            return v.size() - 1;
        }
        void quad(int a, int b, int c, int d) { tri(a, b, c); tri(a, c, d); }
        void tri(int a, int b, int c) { t.add(a); t.add(b); t.add(c); }
        Mesh3d done(boolean bothSides) {
            Part p = new Part();
            int n = v.size();
            p.pos = new float[n * 3]; p.nor = new float[n * 3]; p.uv = new float[n * 2]; p.tri = new int[t.size()];
            for (int i = 0; i < n; i++) {
                float[] a = v.get(i);
                System.arraycopy(a, 0, p.pos, i * 3, 3);
                System.arraycopy(a, 3, p.nor, i * 3, 3);
                System.arraycopy(a, 6, p.uv, i * 2, 2);
            }
            for (int i = 0; i < p.tri.length; i++) p.tri[i] = t.get(i);
            p.bothSides = bothSides;
            Mesh3d m = new Mesh3d();
            m.parts.add(p);
            return m;
        }
    }

    private static Mesh3d make(String kind) {
        Maker m = new Maker();
        final int around = 48;
        switch (kind) {
            case "sphere":
                for (int y = 0; y <= 24; y++) for (int x = 0; x <= around; x++) {
                    double a = Math.PI * 2 * x / around, b = Math.PI * y / 24;
                    float nx = (float) (Math.sin(a) * Math.sin(b)), ny = (float) Math.cos(b), nz = (float) (Math.cos(a) * Math.sin(b));
                    m.add(nx, ny, nz, nx, ny, nz, x / (float) around, y / 24f);
                }
                for (int y = 0; y < 24; y++) for (int x = 0; x < around; x++) {
                    int i = y * (around + 1) + x;
                    m.quad(i, i + around + 1, i + around + 2, i + 1);
                }
                return m.done(false);
            case "cylinder": case "cone": {
                float top = kind.equals("cone") ? 0f : 1f, slope = kind.equals("cone") ? 0.4472f : 0f, out = kind.equals("cone") ? 0.8944f : 1f;
                for (int x = 0; x <= around; x++) {
                    double a = Math.PI * 2 * x / around;
                    float s = (float) Math.sin(a), c = (float) Math.cos(a);
                    m.add(s * top, 1, c * top, s * out, slope, c * out, x / (float) around, 0);
                    m.add(s, -1, c, s * out, slope, c * out, x / (float) around, 1);
                }
                for (int x = 0; x < around; x++) m.quad(x * 2, x * 2 + 1, x * 2 + 3, x * 2 + 2);
                for (int side = 0; side < (top > 0 ? 2 : 1); side++) {
                    float y = side == 0 ? -1 : 1;
                    int mid = m.add(0, y, 0, 0, y, 0, 0.5f, 0.5f);
                    for (int x = 0; x <= around; x++) {
                        double a = Math.PI * 2 * x / around;
                        float s = (float) Math.sin(a), c = (float) Math.cos(a);
                        m.add(s, y, c, 0, y, 0, 0.5f + s / 2, 0.5f + c * y / 2);
                    }
                    for (int x = 1; x <= around; x++) if (side == 0) m.tri(mid, mid + x + 1, mid + x); else m.tri(mid, mid + x, mid + x + 1);
                }
                return m.done(false);
            }
            case "torus":
                for (int y = 0; y <= 24; y++) for (int x = 0; x <= around; x++) {
                    double a = Math.PI * 2 * x / around, b = Math.PI * 2 * y / 24;
                    float sa = (float) Math.sin(a), ca = (float) Math.cos(a), sb = (float) Math.sin(b), cb = (float) Math.cos(b), r = 0.72f + 0.28f * cb;
                    m.add(ca * r, sa * r, 0.28f * sb, ca * cb, sa * cb, sb, x / (float) around * 3f, y / 24f);
                }
                for (int y = 0; y < 24; y++) for (int x = 0; x < around; x++) {
                    int i = y * (around + 1) + x;
                    m.quad(i, i + 1, i + around + 2, i + around + 1);
                }
                return m.done(false);
            case "plane":
                m.quad(m.add(-1, 1, 0, 0, 0, 1, 0, 0), m.add(-1, -1, 0, 0, 0, 1, 0, 1), m.add(1, -1, 0, 0, 0, 1, 1, 1), m.add(1, 1, 0, 0, 0, 1, 1, 0));
                return m.done(true);
            case "pyramid":
                for (int s = 0; s < 4; s++) {
                    double a = Math.PI / 2 * s;
                    float c = (float) Math.cos(a), n = (float) Math.sin(a);
                    float[] nor = {n * 0.8944f, 0.4472f, c * 0.8944f};
                    m.tri(m.add(0, 1, 0, nor[0], nor[1], nor[2], 0.5f, 0), m.add(-c + n, -1, n + c, nor[0], nor[1], nor[2], 0, 1),
                            m.add(c + n, -1, -n + c, nor[0], nor[1], nor[2], 1, 1));
                }
                m.quad(m.add(-1, -1, 1, 0, -1, 0, 0, 0), m.add(-1, -1, -1, 0, -1, 0, 0, 1), m.add(1, -1, -1, 0, -1, 0, 1, 1), m.add(1, -1, 1, 0, -1, 0, 1, 0));
                return m.done(false);
            default: {   // box
                float[][] f = {{0, 0, 1, 1, 0, 0}, {0, 0, -1, -1, 0, 0}, {1, 0, 0, 0, 0, -1}, {-1, 0, 0, 0, 0, 1}, {0, 1, 0, 1, 0, 0}, {0, -1, 0, 1, 0, 0}};
                for (float[] s : f) {   // normal, then "right"; up = normal x right
                    float ux = s[1] * s[5] - s[2] * s[4], uy = s[2] * s[3] - s[0] * s[5], uz = s[0] * s[4] - s[1] * s[3];
                    int[] q = new int[4];
                    float[][] c = {{-1, 1, 0, 0}, {-1, -1, 0, 1}, {1, -1, 1, 1}, {1, 1, 1, 0}};
                    for (int i = 0; i < 4; i++) q[i] = m.add(s[0] + s[3] * c[i][0] + ux * c[i][1], s[1] + s[4] * c[i][0] + uy * c[i][1],
                            s[2] + s[5] * c[i][0] + uz * c[i][1], s[0], s[1], s[2], c[i][2], c[i][3]);
                    m.quad(q[0], q[1], q[2], q[3]);
                }
                return m.done(false);
            }
        }
    }

    // ---- models ----

    public static Mesh3d read(String name, byte[] file, ImageReader images) throws IOException {
        try {
            Mesh3d m = name.toLowerCase(java.util.Locale.ROOT).endsWith(".obj") ? obj(file) : glb(file, images);
            int triangles = 0;
            for (Part p : m.parts) triangles += p.tri.length / 3;
            if (triangles == 0) throw new IOException("This model has no triangles.");
            if (triangles > MAX_TRIANGLES) throw new IOException("This model is too detailed.");
            m.fitInside();
            return m;
        } catch (RuntimeException broken) {
            throw new IOException("This model file could not be read.", broken);
        }
    }

    private void fitInside() {
        float[] lo = {1e30f, 1e30f, 1e30f}, hi = {-1e30f, -1e30f, -1e30f}, q = new float[3];
        float[][] at = place(0);
        for (Part p : parts) for (int i = 0; i < p.pos.length; i += 3) {
            float[] m = p.node < 0 ? null : at[p.node];
            for (int c = 0; c < 3; c++) q[c] = m == null ? p.pos[i + c] : m[c] * p.pos[i] + m[4 + c] * p.pos[i + 1] + m[8 + c] * p.pos[i + 2] + m[12 + c];
            for (int c = 0; c < 3; c++) { lo[c] = Math.min(lo[c], q[c]); hi[c] = Math.max(hi[c], q[c]); }
        }
        float size = Math.max(hi[0] - lo[0], Math.max(hi[1] - lo[1], hi[2] - lo[2])), s = size > 0 ? 2f / size : 1f;
        fit = new float[]{s, 0, 0, 0, 0, s, 0, 0, 0, 0, s, 0, -s * (lo[0] + hi[0]) / 2, -s * (lo[1] + hi[1]) / 2, -s * (lo[2] + hi[2]) / 2, 1};
    }

    /** Where every joint is at a time of the model's animation. */
    float[][] place(float time) {
        float[][] out = new float[joints.length][];
        for (int i = 0; i < joints.length; i++) place(i, time, out, 0);
        return out;
    }
    private float[] place(int i, float time, float[][] out, int depth) {
        if (out[i] != null) return out[i];
        Joint j = joints[i];
        float[] m = j.matrix;
        if (m == null || j.ct != null || j.cr != null || j.cs != null) {
            float[] t = j.t.clone(), r = j.r.clone(), s = j.s.clone();
            if (j.ct != null) j.ct.at(time, t);
            if (j.cr != null) j.cr.at(time, r);
            if (j.cs != null) j.cs.at(time, s);
            float x = r[0], y = r[1], z = r[2], w = r[3];
            m = new float[]{(1 - 2 * (y * y + z * z)) * s[0], 2 * (x * y + z * w) * s[0], 2 * (x * z - y * w) * s[0], 0,
                    2 * (x * y - z * w) * s[1], (1 - 2 * (x * x + z * z)) * s[1], 2 * (y * z + x * w) * s[1], 0,
                    2 * (x * z + y * w) * s[2], 2 * (y * z - x * w) * s[2], (1 - 2 * (x * x + y * y)) * s[2], 0, t[0], t[1], t[2], 1};
        }
        if (j.parent >= 0 && depth < 200) m = Raster3d.mul(place(j.parent, time, out, depth + 1), m);
        return out[i] = m;
    }

    private static Mesh3d obj(byte[] file) throws IOException {
        FloatList p = new FloatList(), n = new FloatList(), t = new FloatList(), op = new FloatList(), on = new FloatList(), ot = new FloatList();
        IntList tri = new IntList();
        Map<Long, Integer> seen = new HashMap<>();
        java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.ByteArrayInputStream(file), StandardCharsets.UTF_8));
        boolean normals = true;
        for (String line; (line = in.readLine()) != null; ) {
            String[] w = line.trim().split("\\s+");
            if (w[0].equals("v")) for (int i = 1; i <= 3; i++) p.add(Float.parseFloat(w[i]));
            else if (w[0].equals("vn")) for (int i = 1; i <= 3; i++) n.add(Float.parseFloat(w[i]));
            else if (w[0].equals("vt")) { t.add(Float.parseFloat(w[1])); t.add(w.length > 2 ? 1 - Float.parseFloat(w[2]) : 0); }
            else if (w[0].equals("f")) {
                int first = -1, last = -1;
                for (int i = 1; i < w.length; i++) {
                    String[] c = w[i].split("/");
                    int a = index(c, 0, p.size / 3), b = index(c, 1, t.size / 2), d = index(c, 2, n.size / 3);
                    long key = (long) a << 42 ^ (long) (b + 1) << 21 ^ (d + 1);
                    Integer at = seen.get(key);
                    if (at == null) {
                        at = op.size / 3;
                        seen.put(key, at);
                        for (int k = 0; k < 3; k++) { op.add(p.a[a * 3 + k]); on.add(d < 0 ? 0 : n.a[d * 3 + k]); }
                        ot.add(b < 0 ? 0 : t.a[b * 2]); ot.add(b < 0 ? 0 : t.a[b * 2 + 1]);
                        if (d < 0) normals = false;
                    }
                    if (first < 0) first = at;
                    else { if (last >= 0) { tri.add(first); tri.add(last); tri.add(at); } last = at; }
                }
                if (tri.size / 3 > MAX_TRIANGLES) throw new IOException("This model is too detailed.");
            }
        }
        Part part = new Part();
        part.pos = op.done(); part.uv = ot.done(); part.tri = tri.done(); part.nor = on.done();
        if (!normals) part.nor = smooth(part.pos, part.tri);
        part.bothSides = true;
        Mesh3d m = new Mesh3d();
        m.parts.add(part);
        return m;
    }
    private static int index(String[] c, int at, int count) {
        if (at >= c.length || c[at].isEmpty()) return -1;
        int i = Integer.parseInt(c[at]);
        return i < 0 ? count + i : i - 1;
    }

    /** Normals for a model without any: the average of the faces around each corner. */
    private static float[] smooth(float[] p, int[] tri) {
        float[] n = new float[p.length];
        for (int i = 0; i < tri.length; i += 3) {
            int a = tri[i] * 3, b = tri[i + 1] * 3, c = tri[i + 2] * 3;
            float ux = p[b] - p[a], uy = p[b + 1] - p[a + 1], uz = p[b + 2] - p[a + 2], vx = p[c] - p[a], vy = p[c + 1] - p[a + 1], vz = p[c + 2] - p[a + 2];
            float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            for (int k : new int[]{a, b, c}) { n[k] += nx; n[k + 1] += ny; n[k + 2] += nz; }
        }
        return n;   // made one long when a frame is drawn
    }

    private static Mesh3d glb(byte[] file, ImageReader images) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        if (file.length < 20 || b.getInt(0) != 0x46546C67) throw new IOException("This isn't a .glb or .obj model.");
        int jsonLength = b.getInt(12);
        JsonObject g = new JsonParser().parse(new String(file, 20, jsonLength, StandardCharsets.UTF_8)).getAsJsonObject();
        int bin = 20 + jsonLength + 8;
        if (g.has("extensionsRequired")) for (JsonElement e : g.getAsJsonArray("extensionsRequired"))
            if (e.getAsString().contains("draco") || e.getAsString().contains("meshopt")) throw new IOException("This model is packed in a way the app can't open. Export it without compression.");
        Mesh3d m = new Mesh3d();
        Map<Integer, Texture> pictures = new HashMap<>();
        JsonArray nodes = list(g, "nodes"), meshes = list(g, "meshes");
        m.joints = new Joint[nodes.size()];
        for (int i = 0; i < m.joints.length; i++) m.joints[i] = new Joint();
        for (int i = 0; i < m.joints.length; i++) {
            JsonObject o = nodes.get(i).getAsJsonObject();
            Joint j = m.joints[i];
            if (o.has("matrix")) j.matrix = floats(o.getAsJsonArray("matrix"));
            if (o.has("translation")) j.t = floats(o.getAsJsonArray("translation"));
            if (o.has("rotation")) j.r = floats(o.getAsJsonArray("rotation"));
            if (o.has("scale")) j.s = floats(o.getAsJsonArray("scale"));
            for (JsonElement c : list(o, "children")) m.joints[c.getAsInt()].parent = i;
            if (!o.has("mesh")) continue;
            for (JsonElement e : list(meshes.get(o.get("mesh").getAsInt()).getAsJsonObject(), "primitives")) {
                JsonObject p = e.getAsJsonObject(), at = p.getAsJsonObject("attributes");
                if (p.has("mode") && p.get("mode").getAsInt() != 4 || !at.has("POSITION")) continue;
                Part part = new Part();
                part.node = i;
                part.pos = numbers(g, b, bin, at.get("POSITION").getAsInt());
                int count = part.pos.length / 3;
                if (p.has("indices")) {
                    float[] f = numbers(g, b, bin, p.get("indices").getAsInt());
                    part.tri = new int[f.length / 3 * 3];
                    for (int k = 0; k < part.tri.length; k++) part.tri[k] = Math.min(count - 1, (int) f[k]);
                } else {
                    part.tri = new int[count / 3 * 3];
                    for (int k = 0; k < part.tri.length; k++) part.tri[k] = k;
                }
                part.nor = at.has("NORMAL") ? numbers(g, b, bin, at.get("NORMAL").getAsInt()) : smooth(part.pos, part.tri);
                part.uv = at.has("TEXCOORD_0") ? numbers(g, b, bin, at.get("TEXCOORD_0").getAsInt()) : new float[count * 2];
                if (p.has("material")) {
                    JsonObject mat = list(g, "materials").get(p.get("material").getAsInt()).getAsJsonObject();
                    part.bothSides = mat.has("doubleSided") && mat.get("doubleSided").getAsBoolean();
                    if (mat.has("pbrMetallicRoughness")) {
                        JsonObject pbr = mat.getAsJsonObject("pbrMetallicRoughness");
                        if (pbr.has("baseColorFactor")) {
                            part.color = floats(pbr.getAsJsonArray("baseColorFactor"));
                            for (int c = 0; c < 3; c++) part.color[c] = (float) Math.pow(part.color[c], 1 / 2.2);   // the file's colours are linear
                        }
                        if (pbr.has("baseColorTexture")) {
                            JsonObject tex = list(g, "textures").get(pbr.getAsJsonObject("baseColorTexture").get("index").getAsInt()).getAsJsonObject();
                            if (tex.has("source")) part.texture = picture(g, file, bin, tex.get("source").getAsInt(), pictures, images);
                        }
                    }
                    if (!mat.has("alphaMode") || mat.get("alphaMode").getAsString().equals("OPAQUE")) part.color[3] = 1;
                }
                m.parts.add(part);
            }
        }
        if (g.has("animations") && list(g, "animations").size() > 0) {
            JsonObject a = list(g, "animations").get(0).getAsJsonObject();
            JsonArray samplers = list(a, "samplers");
            for (JsonElement e : list(a, "channels")) {
                JsonObject target = e.getAsJsonObject().getAsJsonObject("target"), s = samplers.get(e.getAsJsonObject().get("sampler").getAsInt()).getAsJsonObject();
                String path = target.get("path").getAsString();
                if (!target.has("node") || path.equals("weights")) continue;
                Curve c = new Curve();
                String how = s.has("interpolation") ? s.get("interpolation").getAsString() : "LINEAR";
                c.step = how.equals("STEP");
                c.time = numbers(g, b, bin, s.get("input").getAsInt());
                c.value = numbers(g, b, bin, s.get("output").getAsInt());
                if (c.time.length == 0) continue;
                int size = path.equals("rotation") ? 4 : 3;
                if (how.equals("CUBICSPLINE")) {   // only the values between the tangents
                    float[] v = new float[c.time.length * size];
                    for (int k = 0; k < c.time.length; k++) System.arraycopy(c.value, (k * 3 + 1) * size, v, k * size, size);
                    c.value = v;
                }
                m.animation = Math.max(m.animation, c.time[c.time.length - 1]);
                Joint j = m.joints[target.get("node").getAsInt()];
                if (path.equals("translation")) j.ct = c; else if (path.equals("rotation")) j.cr = c; else j.cs = c;
            }
        }
        return m;
    }

    private static JsonArray list(JsonObject o, String key) { return o.has(key) ? o.getAsJsonArray(key) : new JsonArray(); }
    private static float[] floats(JsonArray a) {
        float[] f = new float[a.size()];
        for (int i = 0; i < f.length; i++) f[i] = a.get(i).getAsFloat();
        return f;
    }
    private static int number(JsonObject o, String key) { return o.has(key) ? o.get(key).getAsInt() : 0; }

    private static float[] numbers(JsonObject g, ByteBuffer b, int bin, int accessor) {
        JsonObject a = list(g, "accessors").get(accessor).getAsJsonObject();
        String type = a.get("type").getAsString();
        int count = a.get("count").getAsInt(), kind = a.get("componentType").getAsInt();
        int width = type.equals("SCALAR") ? 1 : type.equals("VEC2") ? 2 : type.equals("VEC3") ? 3 : 4, bytes = kind <= 5121 ? 1 : kind <= 5123 ? 2 : 4;
        // The extra number of a VEC4 colour or tangent is never asked for, so every number of the type is kept.
        if (count < 0 || (long) count * width > MAX_TRIANGLES * 9L) throw new IllegalArgumentException("too big");
        float[] out = new float[count * width];
        if (!a.has("bufferView")) return out;
        JsonObject view = list(g, "bufferViews").get(a.get("bufferView").getAsInt()).getAsJsonObject();
        int start = bin + number(view, "byteOffset") + number(a, "byteOffset"), stride = number(view, "byteStride");
        if (stride == 0) stride = width * bytes;
        boolean unit = a.has("normalized") && a.get("normalized").getAsBoolean();
        for (int i = 0; i < count; i++) for (int c = 0; c < width; c++) {
            int at = start + i * stride + c * bytes;
            float v;
            switch (kind) {
                case 5120: v = b.get(at); if (unit) v = Math.max(-1, v / 127f); break;
                case 5121: v = b.get(at) & 255; if (unit) v /= 255f; break;
                case 5122: v = b.getShort(at); if (unit) v = Math.max(-1, v / 32767f); break;
                case 5123: v = b.getShort(at) & 65535; if (unit) v /= 65535f; break;
                case 5125: v = b.getInt(at) & 0xFFFFFFFFL; break;
                default: v = b.getFloat(at);
            }
            out[i * width + c] = v;
        }
        return out;
    }

    private static Texture picture(JsonObject g, byte[] file, int bin, int image, Map<Integer, Texture> done, ImageReader images) {
        if (done.containsKey(image)) return done.get(image);
        Texture t = null;
        JsonObject o = list(g, "images").get(image).getAsJsonObject();
        if (o.has("bufferView") && images != null) {
            JsonObject view = list(g, "bufferViews").get(o.get("bufferView").getAsInt()).getAsJsonObject();
            int start = bin + number(view, "byteOffset");
            try { t = images.read(java.util.Arrays.copyOfRange(file, start, start + number(view, "byteLength"))); } catch (IOException noPicture) { /* plain colour */ }
        }
        done.put(image, t);
        return t;
    }

    private static final class FloatList {
        float[] a = new float[1024]; int size;
        void add(float f) { if (size == a.length) a = java.util.Arrays.copyOf(a, size * 2); a[size++] = f; }
        float[] done() { return java.util.Arrays.copyOf(a, size); }
    }
    private static final class IntList {
        int[] a = new int[1024]; int size;
        void add(int f) { if (size == a.length) a = java.util.Arrays.copyOf(a, size * 2); a[size++] = f; }
        int[] done() { return java.util.Arrays.copyOf(a, size); }
    }
}
