package com.vanvatcorporation.doubleclips.scene3d;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.Function;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * The pictures of 3D scene clips: reads a clip's scene and the files it uses (once), and draws it at a moment. The same file on Android
 * and desktop. Not for several threads at a time: each preview, export and editor has its own.
 */
public final class Scene3dSource implements Raster3d.Files {
    private final Function<String, File> find;
    private final Mesh3d.ImageReader images;
    private final java.util.function.Consumer<String> log;
    private final Map<String, Object> files = new HashMap<>();   // a Mesh3d, a Texture, or MISSING
    private final Map<String, Long> stamps = new HashMap<>();
    private static final Object MISSING = new Object();

    private final Map<String, Scene3d> scenes = new java.util.LinkedHashMap<String, Scene3d>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Scene3d> e) { return size() > 16; }
    };

    /** @param find a file of the project by its name */
    public Scene3dSource(Function<String, File> find, Mesh3d.ImageReader images, java.util.function.Consumer<String> log) {
        this.find = find;
        this.images = images;
        this.log = log;
    }

    public Scene3d scene(String config) {
        String key = config == null ? "" : config;
        Scene3d s = scenes.get(key);
        if (s == null) scenes.put(key, s = Scene3d.parse(key));
        return s;
    }

    /** Does the scene look the same at every moment? Then one picture is enough. */
    public boolean still(Scene3d s) {
        for (Scene3d.Node n : s.nodes) {
            if (n.hidden) continue;
            if (!n.k.isEmpty()) return false;
            if (n.kind.equals("model") && n.file != null) {
                Mesh3d m = model(n.file);
                if (m != null && m.animation > 0) return false;
            }
        }
        return true;
    }

    public byte[] render(String config, float time, int w, int h) { return Raster3d.render(scene(config), time, w, h, this); }

    @Override public Mesh3d model(String name) { return (Mesh3d) file(name, true); }
    @Override public Mesh3d.Texture texture(String name) { return (Mesh3d.Texture) file(name, false); }

    private Object file(String name, boolean model) {
        String key = (model ? "m:" : "t:") + name;
        File f = find.apply(name);
        long stamp = f == null ? 0 : f.lastModified() ^ f.length();
        Object known = files.get(key);
        if (known == null || stamps.get(key) != stamp) {
            stamps.put(key, stamp);
            known = MISSING;
            try {
                if (f != null && f.isFile()) known = model ? Mesh3d.read(name, bytes(f), images) : images.read(bytes(f));
                if (known == null) known = MISSING;
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                if (log != null) log.accept("3D scene: " + name + ": " + e.getMessage());
            }
            files.put(key, known);
        }
        return known == MISSING ? null : known;
    }

    private static byte[] bytes(File f) throws IOException {
        if (f.length() > 200_000_000L) throw new IOException("This file is too big.");
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) f.length() + 1);
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    // ---- pictures for FFmpeg ----

    /** Where FFmpeg finds a clip's pictures: clips with the same name don't share them. */
    public static File framesFolder(String projectPath, int track, float startTime) {
        return new File(new File(projectPath, "temp_scenes"), "scene_" + track + "_" + Math.round(startTime * 1000));
    }

    /**
     * Writes the scene from {@code from} on as frame_00000.png, frame_00001.png, ... False = cancelled. Only files of this naming are
     * replaced or removed in the folder.
     */
    public boolean writeFrames(String config, File folder, float from, double seconds, int frameRate, int w, int h,
                               DoubleConsumer progress, BooleanSupplier cancelled) throws IOException {
        removeFrames(folder);
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Couldn't make " + folder.getName());
        int count = (int) Math.ceil(seconds * frameRate) + 1;
        byte[] same = still(scene(config)) ? png(render(config, from, w, h), w, h) : null;
        for (int i = 0; i < count; i++) {
            if (cancelled.getAsBoolean()) return false;
            byte[] png = same != null ? same : png(render(config, from + i / (float) frameRate, w, h), w, h);
            try (OutputStream out = new java.io.FileOutputStream(new File(folder, String.format(java.util.Locale.ROOT, "frame_%05d.png", i)))) { out.write(png); }
            progress.accept((i + 1) / (double) count);
        }
        return true;
    }
    public static void removeFrames(File folder) {
        File[] old = folder.listFiles((d, n) -> n.matches("frame_\\d{5,}\\.png"));
        if (old != null) for (File f : old) f.delete();
        folder.delete();   // only when nothing else is in it
    }

    /** A quick .png: hardly packed, which takes a fraction of the usual time. */
    static byte[] png(byte[] rgba, int w, int h) throws IOException {
        byte[] raw = new byte[(w * 4 + 1) * h];
        for (int y = 0; y < h; y++) {   // each row as the difference to the pixel on the left: plain areas become zeros
            int o = y * (w * 4 + 1), s = y * w * 4;
            raw[o] = 1;
            for (int x = 0; x < w * 4; x++) raw[o + 1 + x] = (byte) (rgba[s + x] - (x < 4 ? 0 : rgba[s + x - 4]));
        }
        Deflater d = new Deflater(Deflater.BEST_SPEED);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream packed = new ByteArrayOutputStream(raw.length / 8);
        byte[] buffer = new byte[65536];
        while (!d.finished()) packed.write(buffer, 0, d.deflate(buffer));
        d.end();
        ByteArrayOutputStream out = new ByteArrayOutputStream(packed.size() + 64);
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});
        chunk(out, "IHDR", new byte[]{(byte) (w >> 24), (byte) (w >> 16), (byte) (w >> 8), (byte) w, (byte) (h >> 24), (byte) (h >> 16), (byte) (h >> 8), (byte) h, 8, 6, 0, 0, 0});
        chunk(out, "IDAT", packed.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }
    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        byte[] name = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(data);
        int n = data.length, c = (int) crc.getValue();
        out.write(new byte[]{(byte) (n >> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n});
        out.write(name);
        out.write(data);
        out.write(new byte[]{(byte) (c >> 24), (byte) (c >> 16), (byte) (c >> 8), (byte) c});
    }
}
