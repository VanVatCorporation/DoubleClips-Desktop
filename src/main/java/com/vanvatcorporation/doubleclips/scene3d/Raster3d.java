package com.vanvatcorporation.doubleclips.scene3d;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Draws a {@link Scene3d} at any moment, on the processor: small tiles shared out over the cores, four samples a pixel for smooth edges,
 * lights with highlights, and one sun's shadows. The same picture everywhere: the same file on Android and desktop, the same maths in
 * iOS's Scene3DRaster.swift. Uses no graphics card, so it can run beside (and inside) any preview or export.
 */
public final class Raster3d {
    private static final int TILE = 64, SHADOW = 2048;
    /** One corner: x, y on screen, depth, 1/w, then divided by w: normal, place in the world, texture place. */
    private static final int CORNER = 12;
    private static final float[] SX = {0.375f, 0.875f, 0.125f, 0.625f}, SY = {0.125f, 0.375f, 0.625f, 0.875f};
    private static final float NEAR = 0.05f, FAR = 500f;

    /** Finds a scene's files; the platform's own. Null = missing, the object is drawn plain (a model: not at all). */
    public interface Files {
        Mesh3d model(String name);
        Mesh3d.Texture texture(String name);
    }

    private static final int CORES = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() - 1));
    private static ExecutorService pool;
    private static synchronized ExecutorService pool() {
        if (pool == null) pool = Executors.newFixedThreadPool(CORES, r -> {
            Thread t = new Thread(r, "scene3d");
            t.setDaemon(true);
            return t;
        });
        return pool;
    }

    private static final class Material {
        float r, g, b, a, shine, glow, tile;
        Mesh3d.Texture texture;
        boolean blend;
    }
    private static final class Light {
        int kind;   // 0 sun, 1 point
        float x, y, z, r, g, b, range;
        boolean shadow;
    }

    private final int w, h;
    private float[] tri = new float[CORNER * 3 * 256];
    private int[] triMaterial = new int[256];
    private int tris;
    private final List<Material> materials = new ArrayList<>();
    private final List<Light> lights = new ArrayList<>();
    private float ambientR, ambientG, ambientB, eyeX, eyeY, eyeZ;
    private float[] shadowMap, shadowMatrix;
    private float shadowBias;

    private Raster3d(int w, int h) { this.w = w; this.h = h; }

    /** The scene at a local time, w * h * 4 bytes: r, g, b, a, top row first; the colours aren't multiplied by the alpha. */
    public static byte[] render(Scene3d scene, float time, int w, int h, Files files) {
        return new Raster3d(w, h).draw(scene, time, files);
    }

    private static final class Drawn {
        Scene3d.Node node;
        Mesh3d mesh;
        float[] world;
        float distance, opacity;
    }

    /** An object's place, turn and size as a matrix. */
    public static float[] matrixOf(Scene3d.Node n, float t) {
        double x = Math.toRadians(n.at("rx", t)), y = Math.toRadians(n.at("ry", t)), z = Math.toRadians(n.at("rz", t));
        float cx = (float) Math.cos(x), sx = (float) Math.sin(x), cy = (float) Math.cos(y), sy = (float) Math.sin(y), cz = (float) Math.cos(z), sz = (float) Math.sin(z);
        float a = n.at("sx", t), b = n.at("sy", t), c = n.at("sz", t);
        return new float[]{(cy * cz + sy * sx * sz) * a, cx * sz * a, (-sy * cz + cy * sx * sz) * a, 0,
                (-cy * sz + sy * sx * cz) * b, cx * cz * b, (sy * sz + cy * sx * cz) * b, 0,
                sy * cx * c, -sx * c, cy * cx * c, 0, n.at("px", t), n.at("py", t), n.at("pz", t), 1};
    }

    /** From the world to the screen (before dividing by w) for a camera. */
    public static float[] cameraMatrix(Scene3d.Node cam, float t, float aspect) {
        float[] view = look(cam.at("px", t), cam.at("py", t), cam.at("pz", t), cam.at("tx", t), cam.at("ty", t), cam.at("tz", t), cam.at("roll", t));
        float f = (float) (1 / Math.tan(Math.toRadians(Math.max(1, Math.min(170, cam.at("fov", t)))) / 2));
        // The field of view is that of the picture's shorter side, so a tall picture doesn't cut the scene's sides off.
        float fx = aspect >= 1 ? f / aspect : f, fy = aspect >= 1 ? f : f * aspect;
        return mul(new float[]{fx, 0, 0, 0, 0, fy, 0, 0, 0, 0, (FAR + NEAR) / (NEAR - FAR), -1, 0, 0, 2 * FAR * NEAR / (NEAR - FAR), 0}, view);
    }

    private static float[] look(float ex, float ey, float ez, float tx, float ty, float tz, float roll) {
        float zx = ex - tx, zy = ey - ty, zz = ez - tz, l = (float) Math.sqrt(zx * zx + zy * zy + zz * zz);
        if (l < 1e-5f) { zz = 1; zx = zy = 0; l = 1; }
        zx /= l; zy /= l; zz /= l;
        float ux = 0, uy = 1, uz = 0;
        if (Math.abs(zy) > 0.9999f) { uy = 0; uz = zy > 0 ? -1 : 1; }
        float xx = uy * zz - uz * zy, xy = uz * zx - ux * zz, xz = ux * zy - uy * zx;
        l = (float) Math.sqrt(xx * xx + xy * xy + xz * xz);
        xx /= l; xy /= l; xz /= l;
        float yx = zy * xz - zz * xy, yy = zz * xx - zx * xz, yz = zx * xy - zy * xx;
        if (roll != 0) {
            float c = (float) Math.cos(Math.toRadians(roll)), s = (float) Math.sin(Math.toRadians(roll));
            float ax = xx * c + yx * s, ay = xy * c + yy * s, az = xz * c + yz * s;
            yx = yx * c - xx * s; yy = yy * c - xy * s; yz = yz * c - xz * s;
            xx = ax; xy = ay; xz = az;
        }
        return new float[]{xx, yx, zx, 0, xy, yy, zy, 0, xz, yz, zz, 0,
                -(xx * ex + xy * ey + xz * ez), -(yx * ex + yy * ey + yz * ez), -(zx * ex + zy * ey + zz * ez), 1};
    }

    public static float[] mul(float[] a, float[] b) {
        float[] o = new float[16];
        for (int c = 0; c < 4; c++) for (int r = 0; r < 4; r++)
            o[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3];
        return o;
    }

    private byte[] draw(Scene3d scene, float t, Files files) {
        Scene3d.Node cam = scene.camera();
        float[] camera = cameraMatrix(cam, t, w / (float) h);
        eyeX = cam.at("px", t); eyeY = cam.at("py", t); eyeZ = cam.at("pz", t);

        List<Drawn> objects = new ArrayList<>();
        Light caster = null;
        for (Scene3d.Node n : scene.nodes) {
            if (n.hidden || n.isCamera()) continue;
            if (n.isLight()) {
                float power = Math.max(0, n.at("power", t));
                float[] c = Scene3d.rgb(n.color);
                if (n.kind.equals("ambient")) { ambientR += c[0] * power; ambientG += c[1] * power; ambientB += c[2] * power; continue; }
                Light l = new Light();
                l.kind = n.kind.equals("point") ? 1 : 0;
                l.x = n.at("px", t); l.y = n.at("py", t); l.z = n.at("pz", t);
                l.r = c[0] * power; l.g = c[1] * power; l.b = c[2] * power;
                if (l.kind == 1) l.range = Math.max(0.01f, n.at("range", t));
                else {
                    float len = (float) Math.sqrt(l.x * l.x + l.y * l.y + l.z * l.z);
                    if (len < 1e-5f) { l.y = 1; len = 1; }
                    l.x /= len; l.y /= len; l.z /= len;
                    if (caster == null && power > 0 && !Boolean.FALSE.equals(n.shadow)) { caster = l; l.shadow = true; }
                }
                lights.add(l);
                continue;
            }
            Drawn d = new Drawn();
            d.node = n;
            d.opacity = Math.max(0, Math.min(1, n.at("opacity", t)));
            if (d.opacity <= 0) continue;
            d.mesh = n.kind.equals("model") ? (n.file == null || files == null ? null : files.model(n.file)) : Mesh3d.shape(n.kind);
            if (d.mesh == null) continue;
            d.world = matrixOf(n, t);
            float dx = d.world[12] - eyeX, dy = d.world[13] - eyeY, dz = d.world[14] - eyeZ;
            d.distance = dx * dx + dy * dy + dz * dz;
            if (d.mesh.fit != null) d.world = mul(d.world, d.mesh.fit);
            objects.add(d);
        }
        // Solid things first, then the see-through ones from the back to the front.
        java.util.Collections.sort(objects, (a, b) -> {
            boolean ga = a.opacity < 1, gb = b.opacity < 1;
            return ga != gb ? (ga ? 1 : -1) : ga ? Float.compare(b.distance, a.distance) : 0;
        });
        if (caster != null) shadows(objects, caster, t);
        for (int pass = 0; pass < 2; pass++) for (Drawn d : objects) corners(d, t, files, camera, pass == 1);
        return tiles(scene.background == null ? null : Scene3d.rgb(scene.background));
    }

    /** {@code see}: only the see-through parts, otherwise only the solid ones. */
    private void corners(Drawn d, float t, Files files, float[] camera, boolean see) {
        Scene3d.Node n = d.node;
        Mesh3d.Texture own = n.texture == null || files == null ? null : files.texture(n.texture);
        float[] c = Scene3d.rgb(n.color);
        float[][] joints = d.mesh.joints.length == 0 ? null : d.mesh.place(d.mesh.animation <= 0 ? 0 : t * n.at("play", t) % d.mesh.animation);
        for (Mesh3d.Part p : d.mesh.parts) {
            Material m = new Material();
            m.r = c[0] * p.color[0]; m.g = c[1] * p.color[1]; m.b = c[2] * p.color[2]; m.a = d.opacity * p.color[3];
            m.shine = n.at("shine", t); m.glow = n.at("glow", t); m.tile = n.at("tile", t);
            m.texture = own != null ? own : p.texture;
            m.blend = m.a < 0.999f || m.texture != null && m.texture.seeThrough;
            if (m.blend != see) continue;
            int material = materials.size();
            materials.add(m);
            float[] world = p.node < 0 || joints == null ? d.world : mul(d.world, joints[p.node]);
            // Normals go through the inverse transpose: the cofactors.
            float a0 = world[0], a1 = world[1], a2 = world[2], b0 = world[4], b1 = world[5], b2 = world[6], c0 = world[8], c1 = world[9], c2 = world[10];
            float n0 = b1 * c2 - b2 * c1, n1 = b2 * c0 - b0 * c2, n2 = b0 * c1 - b1 * c0, n3 = c1 * a2 - c2 * a1, n4 = c2 * a0 - c0 * a2, n5 = c0 * a1 - c1 * a0,
                    n6 = a1 * b2 - a2 * b1, n7 = a2 * b0 - a0 * b2, n8 = a0 * b1 - a1 * b0;
            boolean mirrored = a0 * n0 + a1 * n1 + a2 * n2 < 0;
            float turn = mirrored ? -1 : 1;
            float[] all = mul(camera, world);
            int count = p.pos.length / 3;
            float[] v = new float[count * CORNER];   // x, y, z, w in clip space, normal, world, texture
            for (int i = 0; i < count; i++) {
                float x = p.pos[i * 3], y = p.pos[i * 3 + 1], z = p.pos[i * 3 + 2];
                int o = i * CORNER;
                for (int k = 0; k < 4; k++) v[o + k] = all[k] * x + all[4 + k] * y + all[8 + k] * z + all[12 + k];
                float nx = p.nor[i * 3], ny = p.nor[i * 3 + 1], nz = p.nor[i * 3 + 2];
                float ox = (n0 * nx + n3 * ny + n6 * nz) * turn, oy = (n1 * nx + n4 * ny + n7 * nz) * turn, oz = (n2 * nx + n5 * ny + n8 * nz) * turn;
                float len = (float) Math.sqrt(ox * ox + oy * oy + oz * oz);
                if (len > 0) { ox /= len; oy /= len; oz /= len; }
                v[o + 4] = ox; v[o + 5] = oy; v[o + 6] = oz;
                for (int k = 0; k < 3; k++) v[o + 7 + k] = world[k] * x + world[4 + k] * y + world[8 + k] * z + world[12 + k];
                v[o + 10] = p.uv[i * 2] * m.tile; v[o + 11] = p.uv[i * 2 + 1] * m.tile;
            }
            float[] poly = new float[CORNER * 4];
            for (int i = 0; i + 2 < p.tri.length; i += 3) {
                int a = p.tri[i] * CORNER, b = p.tri[i + 1] * CORNER, e = p.tri[i + 2] * CORNER;
                boolean ia = v[a + 3] > NEAR, ib = v[b + 3] > NEAR, ie = v[e + 3] > NEAR;
                if (ia && ib && ie) add(v, a, v, b, v, e, material, p.bothSides, mirrored);
                else if (ia || ib || ie) {   // cut at the plane just before the camera
                    int[] c3 = {a, b, e};
                    int made = 0;
                    for (int k = 0; k < 3; k++) {
                        int from = c3[k], to = c3[(k + 1) % 3];
                        boolean in = v[from + 3] > NEAR, out = v[to + 3] > NEAR;
                        if (in) System.arraycopy(v, from, poly, CORNER * made++, CORNER);
                        if (in != out) {
                            float f = (NEAR - v[from + 3]) / (v[to + 3] - v[from + 3]);
                            for (int q = 0; q < CORNER; q++) poly[CORNER * made + q] = v[from + q] + (v[to + q] - v[from + q]) * f;
                            made++;
                        }
                    }
                    for (int k = 2; k < made; k++) add(poly, 0, poly, CORNER * (k - 1), poly, CORNER * k, material, p.bothSides, mirrored);
                }
            }
        }
    }

    private void add(float[] a, int ai, float[] b, int bi, float[] c, int ci, int material, boolean both, boolean mirrored) {
        if (tris == triMaterial.length) {
            triMaterial = Arrays.copyOf(triMaterial, tris * 2);
            tri = Arrays.copyOf(tri, tri.length * 2);
        }
        int o = tris * CORNER * 3;
        put(a, ai, o); put(b, bi, o + CORNER); put(c, ci, o + CORNER * 2);
        float x0 = tri[o], y0 = tri[o + 1], x1 = tri[o + CORNER], y1 = tri[o + CORNER + 1], x2 = tri[o + CORNER * 2], y2 = tri[o + CORNER * 2 + 1];
        float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
        if (area == 0 || area != area) return;
        boolean front = area < 0 != mirrored;   // corners go anticlockwise, and y points down on the screen
        if (!front) {
            if (!both) return;
            for (int k = 0; k < 3; k++) for (int q = 4; q < 7; q++) tri[o + k * CORNER + q] = -tri[o + k * CORNER + q];   // the back's normal
        }
        if (area < 0) for (int q = 0; q < CORNER; q++) { float s = tri[o + CORNER + q]; tri[o + CORNER + q] = tri[o + CORNER * 2 + q]; tri[o + CORNER * 2 + q] = s; }
        if (Math.max(x0, Math.max(x1, x2)) < 0 || Math.min(x0, Math.min(x1, x2)) > w || Math.max(y0, Math.max(y1, y2)) < 0 || Math.min(y0, Math.min(y1, y2)) > h) return;
        triMaterial[tris++] = material;
    }
    private void put(float[] v, int i, int o) {
        float q = 1 / v[i + 3];
        tri[o] = (v[i] * q * 0.5f + 0.5f) * w;
        tri[o + 1] = (0.5f - v[i + 1] * q * 0.5f) * h;
        tri[o + 2] = v[i + 2] * q;
        tri[o + 3] = q;
        for (int k = 4; k < CORNER; k++) tri[o + k] = v[i + k] * q;
    }

    // ---- shadows ----

    private void shadows(List<Drawn> objects, Light sun, float t) {
        // The world's corners, to fit the sun's picture around everything.
        List<float[]> worlds = new ArrayList<>();
        List<Mesh3d.Part> parts = new ArrayList<>();
        float[] lo = {1e30f, 1e30f, 1e30f}, hi = {-1e30f, -1e30f, -1e30f};
        for (Drawn d : objects) {
            if (d.opacity < 0.5f) continue;
            float[][] joints = d.mesh.joints.length == 0 ? null : d.mesh.place(d.mesh.animation <= 0 ? 0 : t * d.node.at("play", t) % d.mesh.animation);
            for (Mesh3d.Part p : d.mesh.parts) {
                float[] m = p.node < 0 || joints == null ? d.world : mul(d.world, joints[p.node]), out = new float[p.pos.length];
                for (int i = 0; i < p.pos.length; i += 3) for (int k = 0; k < 3; k++) {
                    float q = m[k] * p.pos[i] + m[4 + k] * p.pos[i + 1] + m[8 + k] * p.pos[i + 2] + m[12 + k];
                    out[i + k] = q;
                    if (q < lo[k]) lo[k] = q;
                    if (q > hi[k]) hi[k] = q;
                }
                worlds.add(out);
                parts.add(p);
            }
        }
        if (worlds.isEmpty()) return;
        float cx = (lo[0] + hi[0]) / 2, cy = (lo[1] + hi[1]) / 2, cz = (lo[2] + hi[2]) / 2;
        float r = Math.max(0.01f, (float) Math.sqrt((hi[0] - lo[0]) * (hi[0] - lo[0]) + (hi[1] - lo[1]) * (hi[1] - lo[1]) + (hi[2] - lo[2]) * (hi[2] - lo[2])) / 2 * 1.02f);
        float[] view = look(cx + sun.x * r, cy + sun.y * r, cz + sun.z * r, cx, cy, cz, 0);
        // x, y: places in the map; z: how far from the sun.
        float s = SHADOW / (2 * r);
        shadowMatrix = mul(new float[]{s, 0, 0, 0, 0, -s, 0, 0, 0, 0, -1, 0, SHADOW / 2f, SHADOW / 2f, 0, 1}, view);
        shadowMap = new float[SHADOW * SHADOW];
        shadowBias = 3f * 2 * r / SHADOW;
        Arrays.fill(shadowMap, 1e30f);
        float[] m = shadowMatrix;
        for (int j = 0; j < worlds.size(); j++) {
            float[] v = worlds.get(j);
            for (int i = 0; i < v.length; i += 3) {
                float x = v[i], y = v[i + 1], z = v[i + 2];
                for (int k = 0; k < 3; k++) v[i + k] = m[k] * x + m[4 + k] * y + m[8 + k] * z + m[12 + k];
            }
        }
        final int bands = CORES;
        parallel(bands, band -> {
            int top = SHADOW * band / bands, bottom = SHADOW * (band + 1) / bands;
            for (int j = 0; j < worlds.size(); j++) {
                float[] v = worlds.get(j);
                int[] idx = parts.get(j).tri;
                for (int i = 0; i + 2 < idx.length; i += 3) shade(v, idx[i] * 3, idx[i + 1] * 3, idx[i + 2] * 3, top, bottom);
            }
        });
    }
    private void shade(float[] v, int a, int b, int c, int top, int bottom) {
        float x0 = v[a], y0 = v[a + 1], x1 = v[b], y1 = v[b + 1], x2 = v[c], y2 = v[c + 1];
        int from = Math.max(top, (int) Math.floor(Math.min(y0, Math.min(y1, y2)))), to = Math.min(bottom - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
        if (from > to) return;
        float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
        if (Math.abs(area) < 1e-9f) return;
        int left = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2)))), right = Math.min(SHADOW - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
        float inv = 1 / area, z0 = v[a + 2], z1 = v[b + 2], z2 = v[c + 2];
        for (int y = from; y <= to; y++) for (int x = left; x <= right; x++) {
            float px = x + 0.5f, py = y + 0.5f;
            float l1 = ((px - x0) * (y2 - y0) - (x2 - x0) * (py - y0)) * inv, l2 = ((x1 - x0) * (py - y0) - (px - x0) * (y1 - y0)) * inv, l0 = 1 - l1 - l2;
            if (l0 < 0 || l1 < 0 || l2 < 0) continue;
            float z = l0 * z0 + l1 * z1 + l2 * z2;
            int o = y * SHADOW + x;
            if (z < shadowMap[o]) shadowMap[o] = z;
        }
    }
    /** How much of the sun reaches a place: 0 ... 1, soft at the edge. */
    private float lit(float x, float y, float z) {
        float[] m = shadowMatrix;
        float u = m[0] * x + m[4] * y + m[8] * z + m[12] - 0.5f, v = m[1] * x + m[5] * y + m[9] * z + m[13] - 0.5f, d = m[2] * x + m[6] * y + m[10] * z + m[14] - shadowBias * 0.5f;
        int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
        float fu = u - iu, fv = v - iv, sum = 0;
        for (int j = -1; j <= 2; j++) for (int i = -1; i <= 2; i++) {
            int xx = iu + i, yy = iv + j;
            float weight = (i == -1 ? 1 - fu : i == 2 ? fu : 1) * (j == -1 ? 1 - fv : j == 2 ? fv : 1);
            if (xx < 0 || yy < 0 || xx >= SHADOW || yy >= SHADOW || shadowMap[yy * SHADOW + xx] >= d) sum += weight;
        }
        return sum / 9f;
    }

    // ---- pixels ----

    private interface Job { void run(int index); }
    private static void parallel(int count, Job job) {
        AtomicInteger next = new AtomicInteger();
        Runnable work = () -> { for (int i; (i = next.getAndIncrement()) < count; ) job.run(i); };
        List<Future<?>> others = new ArrayList<>();
        for (int i = 1; i < Math.min(CORES, count); i++) others.add(pool().submit(work));
        work.run();
        boolean interrupted = false;
        for (Future<?> f : others) while (true) {
            try { f.get(); break; }
            catch (InterruptedException e) { interrupted = true; }   // the picture is always finished: the others still write into it
            catch (java.util.concurrent.ExecutionException e) { throw new IllegalStateException(e.getCause()); }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private byte[] tiles(float[] back) {
        final byte[] out = new byte[w * h * 4];
        final int across = (w + TILE - 1) / TILE, down = (h + TILE - 1) / TILE, count = across * down;
        final int[] start = new int[count + 1];
        for (int pass = 0; ; pass++) {
            // Which triangles touch which tile, in drawing order: first how many, then which.
            int[] at = pass == 0 ? null : start.clone();
            if (pass == 1) which = new int[start[count]];
            for (int i = 0; i < tris; i++) {
                int o = i * CORNER * 3;
                float x0 = tri[o], x1 = tri[o + CORNER], x2 = tri[o + CORNER * 2], y0 = tri[o + 1], y1 = tri[o + CORNER + 1], y2 = tri[o + CORNER * 2 + 1];
                int l = Math.max(0, (int) Math.min(x0, Math.min(x1, x2)) / TILE), r = Math.min(across - 1, (int) Math.max(x0, Math.max(x1, x2)) / TILE);
                int u = Math.max(0, (int) Math.min(y0, Math.min(y1, y2)) / TILE), d = Math.min(down - 1, (int) Math.max(y0, Math.max(y1, y2)) / TILE);
                for (int y = u; y <= d; y++) for (int x = l; x <= r; x++) if (pass == 0) start[y * across + x + 1]++; else which[at[y * across + x]++] = i;
            }
            if (pass == 1) break;
            for (int i = 0; i < count; i++) start[i + 1] += start[i];
        }
        parallel(count, i -> tile(i % across * TILE, i / across * TILE, start[i], start[i + 1], back, out));
        return out;
    }
    private int[] which;

    private static final ThreadLocal<float[][]> BUFFERS = new ThreadLocal<>();

    private void tile(int left, int top, int from, int to, float[] back, byte[] out) {
        int width = Math.min(TILE, w - left), height = Math.min(TILE, h - top);
        if (from == to) {
            if (back != null) for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                int o = ((top + y) * w + left + x) * 4;
                for (int k = 0; k < 3; k++) out[o + k] = (byte) Math.round(back[k] * 255);
                out[o + 3] = (byte) 255;
            }
            return;
        }
        float[][] buffers = BUFFERS.get();
        if (buffers == null) BUFFERS.set(buffers = new float[][]{new float[TILE * TILE * 4], new float[TILE * TILE * 16]});
        float[] depth = buffers[0], color = buffers[1];   // the colours are multiplied by their alpha here
        Arrays.fill(depth, 1f);
        if (back == null) Arrays.fill(color, 0f);
        else for (int i = 0; i < color.length; i += 4) { color[i] = back[0]; color[i + 1] = back[1]; color[i + 2] = back[2]; color[i + 3] = 1; }
        float[] px = new float[4], edge = new float[12];

        for (int n = from; n < to; n++) {
            int o = which[n] * CORNER * 3, p = o + CORNER, q = p + CORNER;
            Material m = materials.get(triMaterial[which[n]]);
            float x0 = tri[o] - left, y0 = tri[o + 1] - top, x1 = tri[p] - left, y1 = tri[p + 1] - top, x2 = tri[q] - left, y2 = tri[q + 1] - top;
            float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0), inv = 1 / area;
            int l = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2)))), r = Math.min(width - 1, (int) Math.max(x0, Math.max(x1, x2)));
            int u = Math.max(0, (int) Math.floor(Math.min(y0, Math.min(y1, y2)))), d = Math.min(height - 1, (int) Math.max(y0, Math.max(y1, y2)));
            // Each corner's share grows by these a pixel to the right / down.
            float ax = (y1 - y2) * inv, ay = (x2 - x1) * inv, ac = (x1 * y2 - x2 * y1) * inv;
            float bx = (y2 - y0) * inv, by = (x0 - x2) * inv, bc = (x2 * y0 - x0 * y2) * inv;
            float cx = -ax - bx, cy = -ay - by, cc = 1 - ac - bc;
            // A pixel's sample on a shared edge belongs to one triangle only (the top left rule).
            boolean ka = ax > 0 || ax == 0 && ay > 0, kb = bx > 0 || bx == 0 && by > 0, kc = cx > 0 || cx == 0 && cy > 0;
            for (int s = 0; s < 4; s++) { edge[s] = ax * SX[s] + ay * SY[s]; edge[4 + s] = bx * SX[s] + by * SY[s]; edge[8 + s] = cx * SX[s] + cy * SY[s]; }
            float z0 = tri[o + 2], z1 = tri[p + 2], z2 = tri[q + 2];
            Mesh3d.Texture texture = m.texture == null ? null : level(m.texture, o, p, q, Math.abs(area));
            for (int y = u; y <= d; y++) for (int x = l; x <= r; x++) {
                float la = ax * x + ay * y + ac, lb = bx * x + by * y + bc, lc = cx * x + cy * y + cc;
                int i = (y * TILE + x) * 4, mask = 0;
                for (int s = 0; s < 4; s++) {
                    float ea = la + edge[s], eb = lb + edge[4 + s], ec = lc + edge[8 + s];
                    if (ea < 0 || eb < 0 || ec < 0 || ea == 0 && !ka || eb == 0 && !kb || ec == 0 && !kc) continue;
                    float z = ea * z0 + eb * z1 + ec * z2;
                    if (z < -1 || z > 1 || z >= depth[i + s]) continue;
                    depth[i + s] = z;
                    mask |= 1 << s;
                }
                if (mask == 0) continue;
                // The colour is worked out once, in the middle of the pixel (or the nearest place inside the triangle).
                float fa = Math.max(0, la + (ax + ay) * 0.5f), fb = Math.max(0, lb + (bx + by) * 0.5f), fc = Math.max(0, lc + (cx + cy) * 0.5f), sum = fa + fb + fc;
                fa /= sum; fb /= sum; fc /= sum;
                color(m, texture, o, p, q, fa, fb, fc, px);
                float keep = 1 - px[3];
                for (int s = 0; s < 4; s++) if ((mask & 1 << s) != 0) {
                    int c = (i + s) * 4;
                    color[c] = px[0] + color[c] * keep; color[c + 1] = px[1] + color[c + 1] * keep;
                    color[c + 2] = px[2] + color[c + 2] * keep; color[c + 3] = px[3] + color[c + 3] * keep;
                }
            }
        }
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int c = (y * TILE + x) * 16, o = ((top + y) * w + left + x) * 4;
            float a = color[c + 3] + color[c + 7] + color[c + 11] + color[c + 15];
            if (a <= 0) continue;
            for (int k = 0; k < 3; k++) out[o + k] = (byte) (int) (Math.min(1, (color[c + k] + color[c + 4 + k] + color[c + 8 + k] + color[c + 12 + k]) / a) * 255 + 0.5f);
            out[o + 3] = (byte) (int) (Math.min(1, a / 4) * 255 + 0.5f);
        }
    }

    /** The copy of a texture whose pixels are about as large as the screen's on this triangle. */
    private Mesh3d.Texture level(Mesh3d.Texture t, int o, int p, int q, float area) {
        float u0 = tri[o + 10] / tri[o + 3], v0 = tri[o + 11] / tri[o + 3], u1 = tri[p + 10] / tri[p + 3], v1 = tri[p + 11] / tri[p + 3], u2 = tri[q + 10] / tri[q + 3], v2 = tri[q + 11] / tri[q + 3];
        float texels = Math.abs((u1 - u0) * (v2 - v0) - (u2 - u0) * (v1 - v0)) * t.w * t.h;
        while (t.smaller != null && texels > area * 2.5f) { t = t.smaller; texels /= 4; }
        return t;
    }

    private void color(Material m, Mesh3d.Texture texture, int o, int p, int q, float fa, float fb, float fc, float[] out) {
        float w = 1 / (tri[o + 3] * fa + tri[p + 3] * fb + tri[q + 3] * fc);
        fa *= w; fb *= w; fc *= w;
        float r = m.r, g = m.g, b = m.b, a = m.a;
        if (texture != null) {
            float u = tri[o + 10] * fa + tri[p + 10] * fb + tri[q + 10] * fc, v = tri[o + 11] * fa + tri[p + 11] * fb + tri[q + 11] * fc;
            u = (u - (float) Math.floor(u)) * texture.w - 0.5f; v = (v - (float) Math.floor(v)) * texture.h - 0.5f;
            int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
            float fu = u - iu, fv = v - iv;
            int x0 = iu < 0 ? iu + texture.w : iu, x1 = iu + 1 >= texture.w ? 0 : iu + 1, y0 = (iv < 0 ? iv + texture.h : iv) * texture.w, y1 = (iv + 1 >= texture.h ? 0 : iv + 1) * texture.w;
            int c0 = texture.argb[y0 + x0], c1 = texture.argb[y0 + x1], c2 = texture.argb[y1 + x0], c3 = texture.argb[y1 + x1];
            float w0 = (1 - fu) * (1 - fv) / 255, w1 = fu * (1 - fv) / 255, w2 = (1 - fu) * fv / 255, w3 = fu * fv / 255;
            r *= (c0 >> 16 & 255) * w0 + (c1 >> 16 & 255) * w1 + (c2 >> 16 & 255) * w2 + (c3 >> 16 & 255) * w3;
            g *= (c0 >> 8 & 255) * w0 + (c1 >> 8 & 255) * w1 + (c2 >> 8 & 255) * w2 + (c3 >> 8 & 255) * w3;
            b *= (c0 & 255) * w0 + (c1 & 255) * w1 + (c2 & 255) * w2 + (c3 & 255) * w3;
            a *= (c0 >>> 24) * w0 + (c1 >>> 24) * w1 + (c2 >>> 24) * w2 + (c3 >>> 24) * w3;
        }
        float nx = tri[o + 4] * fa + tri[p + 4] * fb + tri[q + 4] * fc, ny = tri[o + 5] * fa + tri[p + 5] * fb + tri[q + 5] * fc, nz = tri[o + 6] * fa + tri[p + 6] * fb + tri[q + 6] * fc;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 0) { nx /= len; ny /= len; nz /= len; }
        float x = tri[o + 7] * fa + tri[p + 7] * fb + tri[q + 7] * fc, y = tri[o + 8] * fa + tri[p + 8] * fb + tri[q + 8] * fc, z = tri[o + 9] * fa + tri[p + 9] * fb + tri[q + 9] * fc;
        float ex = eyeX - x, ey = eyeY - y, ez = eyeZ - z;
        len = (float) Math.sqrt(ex * ex + ey * ey + ez * ez);
        ex /= len; ey /= len; ez /= len;
        float lr = ambientR, lg = ambientG, lb = ambientB, sr = 0, sg = 0, sb = 0;
        for (int i = 0; i < lights.size(); i++) {
            Light l = lights.get(i);
            float dx = l.x, dy = l.y, dz = l.z, power = 1;
            if (l.kind == 1) {
                dx -= x; dy -= y; dz -= z;
                float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (dist >= l.range) continue;
                dx /= dist; dy /= dist; dz /= dist;
                float f = dist / l.range;
                power = (1 - f * f) * (1 - f * f);
            }
            float face = nx * dx + ny * dy + nz * dz;
            if (face <= 0) continue;
            if (l.shadow && shadowMap != null) { power = lit(x + nx * shadowBias, y + ny * shadowBias, z + nz * shadowBias); if (power <= 0) continue; }
            lr += l.r * face * power; lg += l.g * face * power; lb += l.b * face * power;
            if (m.shine > 0) {
                float hx = dx + ex, hy = dy + ey, hz = dz + ez, hl = (float) Math.sqrt(hx * hx + hy * hy + hz * hz), half = hl > 0 ? (nx * hx + ny * hy + nz * hz) / hl : 0;
                if (half > 0) {
                    half *= half; half *= half; half *= half; half *= half; half *= half;   // to the 32nd
                    half *= m.shine * power;
                    sr += l.r * half; sg += l.g * half; sb += l.b * half;
                }
            }
        }
        lr += m.glow; lg += m.glow; lb += m.glow;
        out[0] = Math.min(1, r * lr + sr) * a; out[1] = Math.min(1, g * lg + sg) * a; out[2] = Math.min(1, b * lb + sb) * a;
        out[3] = a;
    }
}
