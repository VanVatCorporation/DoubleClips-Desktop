package com.vanvatcorporation.doubleclips.scene3d;

/** What a hand does to a 3D scene in its editor: picking, moving, turning, sizing, looking around. The same on Android, desktop and iOS (Scene3DEdit.swift). */
public final class Scene3dEdit {
    public static final int MOVE = 0, TURN = 1, SIZE = 2;

    private Scene3dEdit() { }

    /** Where a place of the world is on a w x h picture: x, y; null = behind the camera. */
    public static float[] project(Scene3d s, float t, float x, float y, float z, float w, float h) {
        float[] m = Raster3d.cameraMatrix(s.camera(), t, w / h);
        float q = m[3] * x + m[7] * y + m[11] * z + m[15];
        if (q < 0.05f) return null;
        return new float[]{((m[0] * x + m[4] * y + m[8] * z + m[12]) / q * 0.5f + 0.5f) * w, (0.5f - (m[1] * x + m[5] * y + m[9] * z + m[13]) / q * 0.5f) * h};
    }

    /** The object (its place in {@code nodes}) drawn at a point, or -1. */
    public static int pick(Scene3d s, float t, float px, float py, float w, float h, Raster3d.Files files) {
        float[] camera = Raster3d.cameraMatrix(s.camera(), t, w / h);
        int best = -1;
        float bestDepth = Float.MAX_VALUE;
        for (int n = 0; n < s.nodes.size(); n++) {
            Scene3d.Node node = s.nodes.get(n);
            if (!node.isObject() || node.hidden) continue;
            Mesh3d mesh = node.kind.equals("model") ? (node.file == null ? null : files.model(node.file)) : Mesh3d.shape(node.kind);
            if (mesh == null) continue;
            float[] world = Raster3d.matrixOf(node, t);
            if (mesh.fit != null) world = Raster3d.mul(world, mesh.fit);
            float[][] joints = mesh.joints.length == 0 ? null : mesh.place(mesh.animation <= 0 ? 0 : t * node.at("play", t) % mesh.animation);
            for (Mesh3d.Part p : mesh.parts) {
                float[] m = Raster3d.mul(camera, p.node < 0 || joints == null ? world : Raster3d.mul(world, joints[p.node]));
                float[] v = new float[p.pos.length];   // x, y on the picture, depth
                for (int i = 0; i < v.length; i += 3) {
                    float x = p.pos[i], y = p.pos[i + 1], z = p.pos[i + 2], q = m[3] * x + m[7] * y + m[11] * z + m[15];
                    v[i] = ((m[0] * x + m[4] * y + m[8] * z + m[12]) / q * 0.5f + 0.5f) * w - px;
                    v[i + 1] = (0.5f - (m[1] * x + m[5] * y + m[9] * z + m[13]) / q * 0.5f) * h - py;
                    v[i + 2] = q;
                }
                for (int i = 0; i + 2 < p.tri.length; i += 3) {
                    int a = p.tri[i] * 3, b = p.tri[i + 1] * 3, c = p.tri[i + 2] * 3;
                    if (v[a + 2] < 0.05f || v[b + 2] < 0.05f || v[c + 2] < 0.05f) continue;
                    float ab = v[a] * v[b + 1] - v[b] * v[a + 1], bc = v[b] * v[c + 1] - v[c] * v[b + 1], ca = v[c] * v[a + 1] - v[a] * v[c + 1];
                    if ((ab < 0 || bc < 0 || ca < 0) && (ab > 0 || bc > 0 || ca > 0)) continue;
                    float area = ab + bc + ca;
                    if (area == 0) continue;
                    float depth = (bc * v[a + 2] + ca * v[b + 2] + ab * v[c + 2]) / area;
                    if (depth < bestDepth) { bestDepth = depth; best = n; }
                }
            }
        }
        return best;
    }

    /** A drag of dx, dy pixels on a w x h picture: moves (in the camera's plane, under the finger), turns or sizes the node; null or the camera: looks around. */
    public static void drag(Scene3d s, Scene3d.Node n, int mode, float dx, float dy, float w, float h, float t, int fps) {
        Scene3d.Node cam = s.camera();
        if (n == null || n.isCamera() || n.kind.equals("ambient")) { orbit(cam, dx, dy, t, fps); return; }
        if (mode == TURN && n.isObject()) {
            n.set("ry", n.at("ry", t) + dx * 0.5f, t, fps);
            n.set("rx", n.at("rx", t) + dy * 0.5f, t, fps);
        } else if (mode == SIZE && n.isObject()) {
            float by = (float) Math.exp((dx - dy) / Math.max(1f, Math.min(w, h)) * 2.5);
            for (String id : new String[]{"sx", "sy", "sz"}) n.set(id, Math.max(0.01f, n.at(id, t) * by), t, fps);
        } else {
            float[] m = Raster3d.cameraMatrix(cam, t, w / h);
            float x = n.at("px", t), y = n.at("py", t), z = n.at("pz", t), depth = m[3] * x + m[7] * y + m[11] * z + m[15];
            float k = 2 * Math.max(0.1f, depth) * (float) Math.tan(Math.toRadians(cam.at("fov", t)) / 2) / Math.min(w, h);
            float[] r = {m[0], m[4], m[8]}, u = {m[1], m[5], m[9]};
            float rl = (float) Math.sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2]), ul = (float) Math.sqrt(u[0] * u[0] + u[1] * u[1] + u[2] * u[2]);
            String[] ids = {"px", "py", "pz"};
            float[] at = {x, y, z};
            for (int i = 0; i < 3; i++) n.set(ids[i], at[i] + (r[i] / rl * dx - u[i] / ul * dy) * k, t, fps);
        }
    }

    private static void orbit(Scene3d.Node cam, float dx, float dy, float t, int fps) {
        double x = cam.at("px", t) - cam.at("tx", t), y = cam.at("py", t) - cam.at("ty", t), z = cam.at("pz", t) - cam.at("tz", t);
        double r = Math.max(0.05, Math.sqrt(x * x + y * y + z * z)), yaw = Math.atan2(x, z) - Math.toRadians(dx * 0.4), up = Math.asin(Math.max(-1, Math.min(1, y / r))) + Math.toRadians(dy * 0.4);
        up = Math.max(-1.55, Math.min(1.55, up));
        place(cam, r * Math.cos(up) * Math.sin(yaw), r * Math.sin(up), r * Math.cos(up) * Math.cos(yaw), t, fps);
    }

    /** Brings the camera closer ({@code by} below 1) to what it looks at, or takes it away. */
    public static void zoom(Scene3d s, float by, float t, int fps) {
        Scene3d.Node cam = s.camera();
        double x = cam.at("px", t) - cam.at("tx", t), y = cam.at("py", t) - cam.at("ty", t), z = cam.at("pz", t) - cam.at("tz", t), r = Math.sqrt(x * x + y * y + z * z);
        if (r < 1e-4) return;
        double k = Math.max(0.3, Math.min(200, r * by)) / r;
        place(cam, x * k, y * k, z * k, t, fps);
    }
    private static void place(Scene3d.Node cam, double x, double y, double z, float t, int fps) {
        cam.set("px", cam.at("tx", t) + (float) x, t, fps);
        cam.set("py", cam.at("ty", t) + (float) y, t, fps);
        cam.set("pz", cam.at("tz", t) + (float) z, t, fps);
    }

    /** The times of a node's keyframes, in order, each once. */
    public static float[] keyTimes(Scene3d.Node n) {
        java.util.TreeSet<Float> all = new java.util.TreeSet<>();
        for (java.util.List<Scene3d.Key> keys : n.k.values()) for (Scene3d.Key k : keys) all.add(k.t);
        float[] out = new float[all.size()];
        int i = 0;
        for (float f : all) out[i++] = f;
        return out;
    }

    /** A name that isn't taken: "Box", "Box 2", ... */
    public static String freeName(Scene3d s, String name) {
        for (int i = 1; ; i++) {
            String tryIt = i == 1 ? name : name + " " + i;
            boolean taken = false;
            for (Scene3d.Node n : s.nodes) if (tryIt.equals(n.name)) { taken = true; break; }
            if (!taken) return tryIt;
        }
    }
}
