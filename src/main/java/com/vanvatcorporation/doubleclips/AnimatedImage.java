package com.vanvatcorporation.doubleclips;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.util.List;
import java.util.Locale;

/**
 * An image file that moves - GIF, animated PNG (APNG), animated WebP - decoded once into RGBA frames, then played by time
 * (looping) in the preview and the OpenGL export. Format-agnostic: whatever FFmpeg can open as a multi-frame image works; this class
 * only decides which still-image files are worth the extra work ({@link #isAnimated}).
 * <p>
 * The frames are resampled to a constant {@link #fps} (frame delays in these formats vary), and kept in memory under a budget
 * (frames x width x height x 4 bytes): a long or large animation lowers the frame rate (never below {@link #MIN_FPS}) and then the size.
 */
public final class AnimatedImage {
    public static final double MAX_FPS = 25, MIN_FPS = 8;
    private static final long BUDGET_BYTES = 192L << 20;
    private static final double MAX_SECONDS = 60;

    public final int width, height, count;
    public final double fps;
    private final ByteBuffer[] frames;

    private AnimatedImage(int w, int h, double fps, ByteBuffer[] frames) {
        this.width = w; this.height = h; this.fps = fps; this.frames = frames; this.count = frames.length;
    }

    /** One loop's length in seconds. */
    public double loopSeconds() { return count / fps; }

    /** The frame to show {@code seconds} into the clip (the animation loops). */
    public int indexAt(double seconds) {
        if (count <= 1) return 0;
        long i = (long) Math.floor(Math.max(0, seconds) * fps + 1e-6);
        return (int) (i % count);
    }

    public ByteBuffer frame(int index) {
        ByteBuffer b = frames[Math.max(0, Math.min(count - 1, index))];
        b.clear();
        return b;
    }

    // ---- detection ---------------------------------------------------------------------------------------

    /** True for a GIF, an animated PNG or an animated WebP that has more than one frame (checked on the file's own bytes). */
    public static boolean isAnimated(String path) {
        if (path == null) return false;
        File f = new File(path);
        if (!f.isFile()) return false;
        String lower = path.toLowerCase(Locale.ROOT);
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            if (lower.endsWith(".gif")) return gifHasManyFrames(r);
            if (lower.endsWith(".png") || lower.endsWith(".apng")) return pngHasAnimationChunk(r);
            if (lower.endsWith(".webp")) {
                byte[] h = new byte[32];
                int n = r.read(h);
                return n >= 21 && h[0] == 'R' && h[1] == 'I' && h[8] == 'W' && h[12] == 'V' && h[13] == 'P' && h[14] == '8' && h[15] == 'X'
                        && (h[20] & 0x02) != 0;
            }
        } catch (IOException ignored) { }
        return false;
    }

    private static boolean gifHasManyFrames(RandomAccessFile r) throws IOException {
        // Count image descriptors (0x2C) by walking the blocks; two are enough.
        byte[] head = new byte[13];
        if (r.read(head) < 13 || head[0] != 'G' || head[1] != 'I' || head[2] != 'F') return false;
        int flags = head[10] & 0xFF;
        if ((flags & 0x80) != 0) r.skipBytes(3 * (1 << ((flags & 7) + 1)));
        int images = 0;
        while (r.getFilePointer() < r.length()) {
            int b = r.read();
            if (b == 0x3B || b < 0) break;
            if (b == 0x21) {            // extension: label, then sub-blocks
                r.read();
                skipSubBlocks(r);
            } else if (b == 0x2C) {     // image descriptor
                byte[] d = new byte[9];
                r.readFully(d);
                if ((d[8] & 0x80) != 0) r.skipBytes(3 * (1 << ((d[8] & 7) + 1)));
                r.read();               // LZW min code size
                skipSubBlocks(r);
                if (++images >= 2) return true;
            } else break;
        }
        return false;
    }

    private static void skipSubBlocks(RandomAccessFile r) throws IOException {
        int size;
        while ((size = r.read()) > 0) r.skipBytes(size);
    }

    private static boolean pngHasAnimationChunk(RandomAccessFile r) throws IOException {
        byte[] sig = new byte[8];
        if (r.read(sig) < 8 || sig[1] != 'P' || sig[2] != 'N' || sig[3] != 'G') return false;
        byte[] c = new byte[8];
        while (r.getFilePointer() + 8 <= r.length()) {
            r.readFully(c);
            long len = ((c[0] & 0xFFL) << 24) | ((c[1] & 0xFF) << 16) | ((c[2] & 0xFF) << 8) | (c[3] & 0xFF);
            String type = new String(c, 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if (type.equals("acTL")) return true;
            if (type.equals("IDAT") || type.equals("IEND")) return false;   // acTL must come before the image data
            r.seek(r.getFilePointer() + len + 4);
        }
        return false;
    }

    // ---- decoding ----------------------------------------------------------------------------------------

    /** Decodes every frame (blocking; run off the render thread). {@code w x h} is the size the still image would be drawn at. */
    public static AnimatedImage load(String ffmpegPath, String path, int w, int h) throws IOException {
        w = Math.max(2, w); h = Math.max(2, h);
        // Pass 1: how long is it? (a tiny decode at the top frame rate; GIF / APNG often report no duration)
        int probeFrames = countFrames(ffmpegPath, path, MAX_FPS);
        if (probeFrames <= 1) throw new IOException("Not an animation: " + path);
        double seconds = Math.min(MAX_SECONDS, probeFrames / MAX_FPS);
        // Pick the frame rate and size that fit the memory budget.
        double fps = MAX_FPS;
        long perFrame = (long) w * h * 4;
        while (perFrame * Math.ceil(seconds * fps) > BUDGET_BYTES && fps > MIN_FPS) fps = Math.max(MIN_FPS, fps - 2);
        while (perFrame * Math.ceil(seconds * fps) > BUDGET_BYTES && w > 16 && h > 16) {
            w = Math.max(2, (int) (w * 0.85)) & ~1; h = Math.max(2, (int) (h * 0.85)) & ~1;
            perFrame = (long) w * h * 4;
        }
        w &= ~1; h &= ~1;
        int expected = (int) Math.max(2, Math.ceil(seconds * fps));
        List<String> cmd = List.of(ffmpegPath, "-hide_banner", "-loglevel", "error", "-nostdin", "-i", path,
                "-t", String.format(Locale.US, "%.3f", seconds),
                "-vf", String.format(Locale.US, "fps=%.3f,scale=%d:%d:flags=bicubic", fps, w, h),
                "-pix_fmt", "rgba", "-f", "rawvideo", "pipe:1");
        Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        java.util.ArrayList<ByteBuffer> list = new java.util.ArrayList<>(expected);
        try (InputStream in = p.getInputStream(); ReadableByteChannel ch = Channels.newChannel(in)) {
            while (true) {
                ByteBuffer b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
                while (b.hasRemaining()) if (ch.read(b) < 0) break;
                if (b.hasRemaining()) break;          // a partial or no frame: the end
                b.clear();
                list.add(b);
                if (list.size() >= expected + 2) break;
            }
        } finally {
            p.destroy();
        }
        if (list.size() < 2) throw new IOException("Could not decode the animation: " + path);
        return new AnimatedImage(w, h, fps, list.toArray(new ByteBuffer[0]));
    }

    private static int countFrames(String ffmpegPath, String path, double fps) throws IOException {
        List<String> cmd = List.of(ffmpegPath, "-hide_banner", "-loglevel", "error", "-nostdin", "-i", path,
                "-t", String.format(Locale.US, "%.1f", MAX_SECONDS),
                "-vf", String.format(Locale.US, "fps=%.3f,scale=16:16", fps), "-pix_fmt", "gray", "-f", "rawvideo", "pipe:1");
        Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        long bytes = 0;
        try (InputStream in = p.getInputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bytes += n;
        } finally {
            p.destroy();
        }
        return (int) (bytes / (16 * 16));
    }
}
