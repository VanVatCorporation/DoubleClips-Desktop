package com.vanvatcorporation.doubleclips;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Decoded frames that arrive as planar YUV 4:2:0 (limited range) instead of RGBA: Y plane (w x h), then U and V
 * (ceil(w/2) x ceil(h/2) each), top row first. That is 1.5 bytes a pixel instead of 4 through the pipe and the upload, and ffmpeg
 * no longer converts every pixel to RGB on the CPU: the GPU does it while uploading ({@code GlYuv.upload}).
 * <p>
 * The frame buffers of a decode stream are registered here with their colour matrix, so the code that hands frames around
 * (always as a plain ByteBuffer, see {@code OpenGLTimelineExporter.Compositor}) doesn't change: whoever uploads or reads a frame
 * asks {@link #info} what it holds. A buffer that isn't registered is RGBA, as before. Pure Java (no GL), so the CPU-side
 * code (scene-cut detection) can use it too.
 */
public final class YuvFrames {

    private YuvFrames() {}

    /** The YCbCr matrix of the source (Kr, Kb); ffmpeg keeps it when it outputs yuv420p, and converts the range to limited. */
    public enum Matrix {
        BT601(0.299, 0.114), BT709(0.2126, 0.0722), BT2020(0.2627, 0.0593);

        public final double kr, kb;

        Matrix(double kr, double kb) {
            this.kr = kr;
            this.kb = kb;
        }
    }

    public static final class Info {
        /** The size of the planes as stored (before {@link #transform}). */
        public final int width, height;
        /** The size of the picture once oriented (= width x height unless the file is rotated 90 / 270 degrees). */
        public final int outWidth, outHeight;
        public final Matrix matrix;
        /**
         * Where pixel (x, y) of the ORIENTED picture is stored: sx = t[0] x + t[1] y + t[2], sy = t[3] x + t[4] y + t[5].
         * A file with a rotation tag (every portrait phone video) is decoded as stored and turned upright on the GPU while the
         * planes are converted to RGB (GlYuv), which costs nothing; ffmpeg's command line used to rotate it on the CPU.
         */
        public final int[] transform;

        public Info(int width, int height, Matrix matrix) {
            this(width, height, width, height, matrix, IDENTITY);
        }

        public Info(int width, int height, int outWidth, int outHeight, Matrix matrix, int[] transform) {
            this.width = width;
            this.height = height;
            this.outWidth = outWidth;
            this.outHeight = outHeight;
            this.matrix = matrix;
            this.transform = transform;
        }

        public int chromaWidth() { return (width + 1) / 2; }
        public int chromaHeight() { return (height + 1) / 2; }
        public int lumaBytes() { return width * height; }
        public int chromaBytes() { return chromaWidth() * chromaHeight(); }
        public int frameBytes() { return lumaBytes() + 2 * chromaBytes(); }
    }

    static final int[] IDENTITY = {1, 0, 0, 0, 1, 0};

    /** Bytes of one yuv420p frame (rawvideo, no padding). */
    public static int frameBytes(int width, int height) {
        return width * height + 2 * ((width + 1) / 2) * ((height + 1) / 2);
    }

    private static final Map<ByteBuffer, Info> FRAMES = Collections.synchronizedMap(new IdentityHashMap<>());

    static void register(ByteBuffer buffer, Info info) {
        if (buffer != null) FRAMES.put(buffer, info);
    }

    static void unregister(ByteBuffer buffer) {
        if (buffer != null) FRAMES.remove(buffer);
    }

    /** What {@code buffer} holds when it is a YUV frame, or null for RGBA (anything not registered). Pass the buffer itself, not a duplicate. */
    public static Info info(ByteBuffer buffer) {
        return buffer == null ? null : FRAMES.get(buffer);
    }

    /** Matrix from the colour-space word of ffmpeg's stream line ("bt709", "bt2020nc", "smpte170m"...); untagged = BT.601, like ffmpeg. */
    static Matrix matrixOf(String colorSpace) {
        if (colorSpace == null) return Matrix.BT601;
        String c = colorSpace.toLowerCase(java.util.Locale.ROOT);
        if (c.startsWith("bt709")) return Matrix.BT709;
        if (c.startsWith("bt2020")) return Matrix.BT2020;
        return Matrix.BT601;
    }
}
