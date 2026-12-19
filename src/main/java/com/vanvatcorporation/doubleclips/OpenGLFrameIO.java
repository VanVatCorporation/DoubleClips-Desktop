package com.vanvatcorporation.doubleclips;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything the OpenGL export worker does that is NOT OpenGL: getting decoded
 * frames in (video and still images) and pushing composited frames out to an
 * encoder. All of it goes through ffmpeg subprocesses, because the JVM has no
 * MediaCodec.
 * <p>
 * Split out of OpenGLExportWorker so it has no LWJGL dependency: it can be
 * exercised on a machine with no GPU/display (only needs an ffmpeg binary).
 * <p>
 * This is the desktop counterpart of Android OpenGLEditNative's ClipFrameSource /
 * ImageFrameSource / ExportEncoder, and is written to reproduce the same frame
 * SELECTION rules as Android's ClipFrameSource.advanceToTime():
 * <ul>
 *   <li>the frame shown at a target source time is the one with the greatest
 *       presentation time &lt;= that time (so a 25 fps source inside a 30 fps
 *       export repeats frames instead of running fast);</li>
 *   <li>if the source runs out before the clip does, the LAST frame is held
 *       (FFmpeg's tpad stop_mode=clone equivalent) rather than the clip
 *       vanishing;</li>
 *   <li>targets are non-decreasing (export only moves forward) - speed changes
 *       and keyframed speed are expressed purely through the target times
 *       OpenGLEdit computes, so nothing here knows about speed.</li>
 * </ul>
 */
public final class OpenGLFrameIO {

    private OpenGLFrameIO() {}


    /**
     * Drains a subprocess's stderr on a daemon thread, keeping only the last few
     * KB. Nothing is printed while the process is healthy; the tail is available
     * afterwards for the caller to report when something actually went wrong
     * (a decoder that produced no frames, an encoder that exited non-zero).
     * Also stops an unread stderr pipe from ever filling and stalling ffmpeg.
     */
    static final class StderrTail {
        private final StringBuilder tail = new StringBuilder();
        private static final int MAX = 4000;

        StderrTail(Process process) {
            Thread t = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (tail) {
                            tail.append(line).append('\n');
                            if (tail.length() > MAX) tail.delete(0, tail.length() - MAX);
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "OpenGLFrameIO-stderr");
            t.setDaemon(true);
            t.start();
        }

        String get() {
            synchronized (tail) {
                return tail.toString().trim();
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Probing
    // ─────────────────────────────────────────────────────────────────────

    private static final Pattern FPS_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*fps");
    private static final Pattern TBR_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*tbr");

    /**
     * Video frame rate of the first video stream, read from the banner of
     * {@code ffmpeg -i file} (the app only bundles ffmpeg, not ffprobe).
     * Returns {@code fallback} if it can't be determined.
     */
    public static double probeFrameRate(String ffmpegPath, String path, double fallback) {
        try {
            ProcessBuilder pb = new ProcessBuilder(ffmpegPath, "-hide_banner", "-nostdin", "-i", path);
            pb.redirectErrorStream(true);
            Process process = pb.start();
            double result = fallback;
            boolean found = false;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (found || !line.contains("Video:") || line.contains("attached pic")) continue;
                    Matcher m = FPS_PATTERN.matcher(line);
                    boolean matched = m.find();
                    if (!matched) {
                        m = TBR_PATTERN.matcher(line);
                        matched = m.find();
                    }
                    if (matched) {
                        double v = Double.parseDouble(m.group(1));
                        if (v > 0.5 && v < 1000) {
                            result = v;
                            found = true;
                        }
                    }
                }
            }
            process.waitFor(10, TimeUnit.SECONDS);
            process.destroy();
            return result;
        } catch (IOException | RuntimeException e) {
            return fallback;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallback;
        }
    }

    /** What the frames of a video stream are made of, read from ffmpeg's stream line: pixel format and colour space. */
    static final class VideoColor {
        final String pixelFormat;   // "yuv420p", "yuv420p10le", "rgb24"... ("" when unknown)
        final String colorSpace;    // "bt709", "bt2020nc"... (null when the file doesn't say)

        VideoColor(String pixelFormat, String colorSpace) {
            this.pixelFormat = pixelFormat;
            this.colorSpace = colorSpace;
        }

        /** 4:2:0 YUV without alpha: decoded as yuv420p it loses nothing, so the frames can travel as YUV (see YuvFrames). */
        boolean isYuv420() {
            return pixelFormat.matches("(yuvj?420p(9|1[0246])?(le|be)?|nv12|nv21|p0(10|12|16)(le|be)?)");
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, VideoColor> COLOR_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /** The pixel format and colour space of the first video stream (one ffmpeg run per file, then cached). */
    static VideoColor probeColor(String ffmpegPath, String path) {
        File f = new File(path);
        String key = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
        VideoColor cached = COLOR_CACHE.get(key);
        if (cached != null) return cached;
        VideoColor result = new VideoColor("", null);
        try {
            ProcessBuilder pb = new ProcessBuilder(ffmpegPath, "-hide_banner", "-nostdin", "-i", path);
            pb.redirectErrorStream(true);
            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (result.pixelFormat.isEmpty() && line.contains("Video:") && !line.contains("attached pic")) {
                        result = parseColor(line.substring(line.indexOf("Video:") + 6));
                    }
                }
            }
            process.waitFor(10, TimeUnit.SECONDS);
            process.destroy();
        } catch (IOException | RuntimeException e) {
            return result;               // not cached: try again next time
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return result;
        }
        COLOR_CACHE.put(key, result);
        return result;
    }

    /** " h264 (High) (avc1 / 0x..), yuv420p(tv, bt709, progressive), 1920x1080 ..." -> yuv420p + bt709. */
    static VideoColor parseColor(String afterVideo) {
        List<String> parts = new ArrayList<>();
        int depth = 0, start = 0;
        for (int i = 0; i < afterVideo.length(); i++) {
            char c = afterVideo.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            else if (c == ',' && depth == 0) {
                parts.add(afterVideo.substring(start, i).trim());
                start = i + 1;
            }
        }
        parts.add(afterVideo.substring(start).trim());
        if (parts.size() < 2) return new VideoColor("", null);
        String token = parts.get(1);
        int open = token.indexOf('(');
        String format = (open < 0 ? token : token.substring(0, open)).trim();
        String space = null;
        if (open >= 0 && token.endsWith(")")) {
            for (String word : token.substring(open + 1, token.length() - 1).split(",")) {
                String w = word.trim();
                if (w.equals("tv") || w.equals("pc") || w.isEmpty()) continue;
                String first = w.split("/")[0];
                if (first.startsWith("bt") || first.startsWith("smpte") || first.equals("fcc") || first.equals("gbr")) space = first;
                break;
            }
        }
        return new VideoColor(format.toLowerCase(Locale.ROOT), space);
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Video in
    // ─────────────────────────────────────────────────────────────────────

    /**
     * One clip's decode stream: a single ffmpeg process emitting raw RGBA frames
     * on a regular grid at the source's own frame rate, read on demand.
     * <p>
     * The clip is decoded at {@code width x height} regardless of the file's real
     * resolution - the same way Android stretches whatever SurfaceTexture holds
     * onto the clip's quad - so the frame buffer size is always exactly
     * width*height*4 and a stale/mismatched Clip.width/height can't skew rows.
     */
    public static final class ClipFrameSource {
        // Either the in-process decoder (lib) or an ffmpeg process with its pipe (process, channel, stderr); the other is null.
        private final LibavFrameSource lib;
        private final Process process;
        private final ReadableByteChannel channel;
        private final int width, height;
        private final double sourceFps;
        /** Absolute source frame index of the first frame in the decoded stream. */
        private final long baseFrame;

        // LWJGL hands a buffer's memory address straight to native OpenGL, which
        // REQUIRES a direct buffer (a heap buffer can be moved by the GC, giving
        // an unexplained native crash mid-export). Two are used so that a
        // trailing PARTIAL frame at EOF - which is read into 'next' - can never
        // corrupt 'current', the last complete frame that gets held.
        private ByteBuffer current;
        private ByteBuffer next;
        /**
         * The frame before {@code current}, kept only after {@link #keepPrevious()} (a clip with optical flow draws between two
         * frames). A third buffer, so rotating never touches the two that matter.
         */
        private ByteBuffer previous;
        private boolean previousValid = false;

        private final StderrTail stderr;
        /** Bytes of one frame: RGBA (w*h*4), or yuv420p when {@link #yuv} is set. */
        private final int frameBytes;
        /** Non-null when the frames travel as YUV 4:2:0 (see YuvFrames): every buffer of this stream is registered with it. */
        private final YuvFrames.Info yuv;
        private long framesRead = 0;
        private boolean ended = false;
        private boolean hasFrame = false;
        private boolean changed = false;

        /**
         * @param firstTargetSec  the first source time that will be requested; the
         *                        decode is seeked there (like Android's seek to the
         *                        nearest earlier sync frame) instead of decoding
         *                        everything before it
         * @param fallbackFps     frame rate to assume if the file's can't be probed
         */
        public ClipFrameSource(String ffmpegPath, String inputPath, int width, int height,
                               double firstTargetSec, double fallbackFps) throws IOException {
            this(ffmpegPath, inputPath, width, height, firstTargetSec, fallbackFps, false, false);
        }

        /**
         * Preview variant. {@code knownFps} true means {@code fallbackFps} is the source's real,
         * already-probed rate, so the ffmpeg probe (a whole extra process per open) is skipped;
         * {@code hwaccel} adds {@code -hwaccel auto} (ffmpeg falls back to software by itself).
         */
        public ClipFrameSource(String ffmpegPath, String inputPath, int width, int height,
                               double firstTargetSec, double fallbackFps,
                               boolean knownFps, boolean hwaccel) throws IOException {
            this(ffmpegPath, inputPath, null, width, height, firstTargetSec, fallbackFps, knownFps, hwaccel);
        }

        /**
         * {@code maskPath}: the cut-out mask video of Remove Background (white = keep, as long as the file and on its time), joined to
         * the picture as its alpha with {@code alphamerge} while decoding; null = the picture as it is.
         */
        public ClipFrameSource(String ffmpegPath, String inputPath, String maskPath, int width, int height,
                               double firstTargetSec, double fallbackFps,
                               boolean knownFps, boolean hwaccel) throws IOException {
            if (!new File(inputPath).isFile()) {
                throw new IOException("Input file not found: " + inputPath);
            }
            long openStart = System.nanoTime();
            this.width = Math.max(1, width);
            this.height = Math.max(1, height);
            // The file's header read in-process when the libraries are there (no ffmpeg process for every clip opened).
            LibavFrameSource.Probe probe = LibavFrameSource.available() ? LibavFrameSource.probe(inputPath) : null;
            this.sourceFps = knownFps && fallbackFps > 0
                    ? fallbackFps
                    : probe != null && probe.fps > 0 ? probe.fps
                    : probeFrameRate(ffmpegPath, inputPath, fallbackFps > 0 ? fallbackFps : 30.0);
            // Start the stream on the source frame that is on screen at firstTargetSec
            // (the greatest frame with pts <= target, Android's rule), not on the first
            // frame after it: a plain "-ss target" drops that frame whenever the target
            // falls between two source frames, which would show every frame one late.
            // Seeking half a frame early keeps it despite timestamp rounding.
            this.baseFrame = Math.max(0L, (long) Math.floor(Math.max(0.0, firstTargetSec) * sourceFps + 1e-4));

            final boolean masked = maskPath != null && new File(maskPath).isFile();
            // A 4:2:0 source travels as yuv420p (1.5 bytes a pixel instead of 4, and no RGB conversion on the CPU: the GPU does it).
            // A cut-out (it gets an alpha) and anything that isn't 4:2:0 (RGB, 4:4:4, alpha video) stay RGBA, exactly as before.
            VideoColor color = masked ? null
                    : probe != null && !probe.pixelFormat.isEmpty() ? new VideoColor(probe.pixelFormat, probe.colorSpace)
                    : probeColor(ffmpegPath, inputPath);
            boolean yuvOut = color != null && color.isYuv420();
            // In-process decoding when FFmpeg's libraries are there (no process per open/seek, no pipe per frame, hardware decoding).
            // A cut-out joins a mask video while decoding (alphamerge): that stays with the ffmpeg process, as does anything the
            // libraries refuse.
            LibavFrameSource inProcess = null;
            if (!masked && LibavFrameSource.available()) {
                try {
                    inProcess = new LibavFrameSource(inputPath, this.width, this.height, yuvOut, sourceFps, baseFrame, true);
                } catch (IOException | RuntimeException e) {
                    System.err.println("LOG In-process decoding refused " + new File(inputPath).getName() + ", using the ffmpeg process: " + e.getMessage());
                }
            }
            this.lib = inProcess;
            YuvFrames.Matrix matrix = color != null ? YuvFrames.matrixOf(color.colorSpace) : YuvFrames.Matrix.BT601;
            // A rotated file decoded in-process is stored sideways in its frames; the GPU turns it upright (YuvFrames.Info.transform).
            this.yuv = !yuvOut ? null : lib != null ? lib.yuvInfo(matrix) : new YuvFrames.Info(this.width, this.height, matrix);
            this.frameBytes = yuv != null ? yuv.frameBytes() : this.width * this.height * 4;
            this.current = ByteBuffer.allocateDirect(frameBytes).order(ByteOrder.nativeOrder());
            this.next = ByteBuffer.allocateDirect(frameBytes).order(ByteOrder.nativeOrder());
            if (yuv != null) {
                YuvFrames.register(current, yuv);
                YuvFrames.register(next, yuv);
            }

            if (lib != null) {
                this.process = null;
                this.stderr = null;
                this.channel = null;
                countOpen(openStart);
                return;
            }

            List<String> command = new ArrayList<>();
            command.add(ffmpegPath);
            command.add("-hide_banner");
            command.add("-loglevel");
            command.add("error");
            command.add("-nostdin");
            if (hwaccel) {
                command.add("-hwaccel");
                command.add("auto");
            }
            if (this.baseFrame > 0) {
                command.add("-ss");
                command.add(String.format(Locale.US, "%.6f", (this.baseFrame - 0.5) / sourceFps));
            }
            command.add("-i");
            command.add(inputPath);
            if (masked) {
                // the mask video is on the file's own time: sought to the same place (software decoding, it is a plain 8-bit grey picture)
                if (this.baseFrame > 0) {
                    command.add("-ss");
                    command.add(String.format(Locale.US, "%.6f", (this.baseFrame - 0.5) / sourceFps));
                }
                command.add("-i");
                command.add(maskPath);
            }
            command.add("-an");
            command.add("-sn");
            command.add(masked ? "-filter_complex" : "-vf");
            // fps on the SOURCE's own rate with round=down: each grid slot holds the
            // latest source frame at or before it, i.e. "greatest pts <= target".
            // settb + setpts: half a millisecond added to every timestamp, before the fps filter. A file whose timestamps are
            // rounded to the millisecond (every .mkv, OBS recordings...) has frame k a hair EARLIER than k / fps, and round=down then
            // files it under slot k - 1: frames came out duplicated and skipped (1,1,2,4,4,5,7...). The shift keeps every frame in
            // its own slot and changes nothing for files with exact timestamps. (setpts works on integers of the stream's
            // timebase, so the timebase is made 1 / 1000000 first.)
            if (masked) {
                // both streams go through the same frame grid, then the mask becomes the picture's alpha (straight, not premultiplied)
                command.add(String.format(Locale.US,
                        "[0:v]scale=%1$d:%2$d,settb=1/1000000,setpts=PTS+500,fps=fps=%3$.5f:round=down[pic];"
                                + "[1:v]scale=%1$d:%2$d,format=gray,settb=1/1000000,setpts=PTS+500,fps=fps=%3$.5f:round=down[matte];"
                                + "[pic][matte]alphamerge",
                        this.width, this.height, sourceFps));
            } else {
                command.add(String.format(Locale.US, "scale=%d:%d,settb=1/1000000,setpts=PTS+500,fps=fps=%.5f:round=down", this.width, this.height, sourceFps));
            }
            command.add("-pix_fmt");
            command.add(yuv != null ? "yuv420p" : "rgba");   // yuv420p: limited range, the source's own matrix (see YuvFrames)
            command.add("-f");
            command.add("rawvideo");
            command.add("pipe:1");

            ProcessBuilder pb = new ProcessBuilder(command);
            this.process = pb.start();
            this.stderr = new StderrTail(process);
            InputStream stdout = process.getInputStream();
            this.channel = Channels.newChannel(stdout);
            countOpen(openStart);
        }

        /** Opening on the render thread holds the export up; a pre-open in the background (clip-pre-open threads) doesn't. */
        private static void countOpen(long openStart) {
            if (!Thread.currentThread().getName().startsWith("clip-pre-open")) OPEN_NANOS.addAndGet(System.nanoTime() - openStart);
        }

        /** Time spent opening clips (probe, open, seek set-up), for the export's timing report. */
        public static final java.util.concurrent.atomic.AtomicLong OPEN_NANOS = new java.util.concurrent.atomic.AtomicLong();

        /**
         * Makes {@link #frame()} hold the frame that belongs on screen at
         * {@code targetSourceSec}. Returns false only if no frame has ever been
         * decoded for this clip. Targets must be non-decreasing.
         */
        public boolean advanceToTime(double targetSourceSec) {
            changed = false;
            long wantedIndex = (long) Math.floor(targetSourceSec * sourceFps + 1e-4) - baseFrame;
            if (wantedIndex < 0) wantedIndex = 0;
            if (planned) planIndex(wantedIndex);            // normally planned long ago (planTime); never waits for a frame nobody makes
            // Frame index i is the (i+1)-th frame in the stream.
            while (!ended && framesRead < wantedIndex + 1) {
                readOneFrame();
            }
            return hasFrame;
        }

        private void readOneFrame() {
            try {
                next.clear();
                if (lib != null) {
                    if (!lib.nextSlot(next, current)) {
                        ended = true; // end of the file - 'current' is untouched
                        return;
                    }
                } else while (next.hasRemaining()) {
                    int n = channel.read(next);
                    if (n < 0) {
                        ended = true; // EOF - a partial trailing frame is discarded, 'current' is untouched
                        return;
                    }
                }
                if (previous != null) {
                    // current -> previous, next -> current, the old previous becomes the scratch buffer
                    ByteBuffer recycled = previous;
                    previous = current;
                    previousValid = hasFrame;
                    current = next;
                    next = recycled;
                } else {
                    ByteBuffer tmp = current;
                    current = next;
                    next = tmp;
                }
                framesRead = planned ? lib.lastSlot() - baseFrame + 1 : framesRead + 1;
                hasFrame = true;
                changed = true;
            } catch (IOException e) {
                ended = true;
            }
        }

        /**
         * Keeps the frame before the current one too, see {@link #previousFrame()}. Call right after opening, before the
         * first {@link #advanceToTime}; costs one more frame-sized buffer.
         */
        private boolean readsAhead = false;

        /** Optical flow draws between a frame and the next: this stream is read one frame further than the time. */
        public void setReadsAhead(boolean ahead) { readsAhead = ahead; }
        public boolean readsAhead() { return readsAhead; }

        private boolean planned = false;

        /**
         * The times this stream will be asked for are announced with {@link #planTime}: it then decodes only those frames and jumps
         * over the rest, which is what makes a sped-up clip fast. Call before the first frame, after {@link #keepPrevious()}.
         */
        public void usePlan(double exportFps) {
            if (lib == null) return;                        // the ffmpeg process hands out every frame
            planned = true;
            lib.setNearKeyframeFrom(FastSpeedup.minStep(exportFps));
            lib.setPlanned();
        }

        /** One more time {@link #advanceToTime} will be called with (non-decreasing, any thread). */
        public void planTime(double sourceSec) {
            if (planned) planIndex(Math.max(0L, (long) Math.floor(sourceSec * sourceFps + 1e-4) - baseFrame));
        }

        private void planIndex(long index) {
            if (previous != null && index > 0) lib.plan(baseFrame + index - 1);     // the frame before it is read too
            lib.plan(baseFrame + index);
        }

        /** Starts decoding ahead now (a clip opened before it is needed: its first frames are ready when it starts). */
        public void prime() {
            if (lib != null) lib.start();
        }

        public void keepPrevious() {
            if (lib != null) lib.setCpuOnly();      // the two frames are read on the CPU too (scene cuts): pixels, not GPU frames
            if (previous == null) {
                previous = ByteBuffer.allocateDirect(frameBytes).order(ByteOrder.nativeOrder());
                if (yuv != null) YuvFrames.register(previous, yuv);
                previousValid = false;
            }
        }

        /** Was {@link #keepPrevious()} called (so a frame can ever be kept)? */
        public boolean hasKeptPrevious() {
            return previous != null;
        }

        /** True when {@link #previousFrame()} holds a decoded frame (needs {@link #keepPrevious()} and two frames read). */
        public boolean hasPrevious() {
            return previous != null && previousValid;
        }

        /** The frame before {@link #frame()}, in the stream's format (see {@link #frame()}). Valid until the next advanceToTime(). */
        public ByteBuffer previousFrame() {
            previous.clear();
            return previous;
        }

        /** True if the last advanceToTime() decoded a new frame (so the GL texture needs re-uploading). */
        public boolean frameChanged() {
            return changed;
        }

        /**
         * The frame to draw, top row first: width*height*4 bytes of RGBA, or - when {@code YuvFrames.info(frame)} says so - a
         * yuv420p frame. Valid until the next advanceToTime().
         */
        public ByteBuffer frame() {
            current.clear();
            return current;
        }

        public int getWidth() { return width; }
        public int getHeight() { return height; }
        public double getSourceFps() { return sourceFps; }

        /** Absolute source frame index of the frame {@link #frame()} holds, or -1 before the first frame. */
        public long currentFrameIndex() {
            return hasFrame ? baseFrame + framesRead - 1 : -1L;
        }

        /** True once the decode stream hit EOF (or died); no further frames will arrive. */
        public boolean hasEnded() { return ended; }

        /** ffmpeg's recent error output for this decode (empty when healthy). */
        public String errorTail() {
            return lib != null ? lib.errorTail() : stderr.get();
        }

        public void close() {
            if (lib != null) {
                LibavFrameSource.releaseFrame(current);
                LibavFrameSource.releaseFrame(next);
                LibavFrameSource.releaseFrame(previous);
                lib.close();
            } else {
                // Kill first, then close the pipe: closing first makes ffmpeg log a
                // spurious "Broken pipe" on its way out.
                process.destroy();
                try {
                    channel.close();
                } catch (IOException ignored) {
                }
            }
            YuvFrames.unregister(current);
            YuvFrames.unregister(next);
            YuvFrames.unregister(previous);
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Still image in
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Decodes an image to width*height RGBA (top row first) in a direct buffer.
     * Like Android's ImageFrameSource it is decoded once and reused every frame
     * the clip is active; it is scaled to the clip's own size so it stretches
     * onto the clip's quad the same way.
     */
    public static ByteBuffer decodeImageRgba(String ffmpegPath, String path, int width, int height) throws IOException {
        if (!new File(path).isFile()) {
            throw new IOException("Image file not found: " + path);
        }
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        List<String> command = List.of(
                ffmpegPath, "-hide_banner", "-loglevel", "error", "-nostdin",
                "-i", path,
                "-frames:v", "1",
                "-vf", "scale=" + w + ":" + h,
                "-pix_fmt", "rgba",
                "-f", "rawvideo",
                "pipe:1");
        ProcessBuilder pb = new ProcessBuilder(command);
        Process process = pb.start();
        StderrTail err = new StderrTail(process);
        ByteBuffer buffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        try (ReadableByteChannel channel = Channels.newChannel(process.getInputStream())) {
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) {
                    String detail = err.get();
                    throw new IOException("Could not decode image: " + path + (detail.isEmpty() ? "" : " (" + detail + ")"));
                }
            }
        } finally {
            process.destroy();
        }
        buffer.clear();
        return buffer;
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Video out
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Streaming ffmpeg encoder fed raw RGBA frames on stdin. Video only - audio
     * is mixed separately and muxed on afterwards (same as Android).
     */
    /** Where finished frames go: the ffmpeg process ({@link VideoEncoder}) or the in-process encoder (LibavVideoEncoder). */
    public interface VideoSink {
        void startAsync(int frameBytes, int buffers);

        ByteBuffer acquire() throws IOException, InterruptedException;

        void submit(ByteBuffer frame) throws IOException;

        void finish() throws IOException, InterruptedException;

        void abort();

        String errorTail();
    }

    public static final class VideoEncoder implements VideoSink {
        private final Process process;
        private final WritableByteChannel channel;
        private final StderrTail stderr;

        public VideoEncoder(String ffmpegPath, int width, int height, int frameRate,
                            String encoderArgs, String outputPath) throws IOException {
            this(ffmpegPath, width, height, frameRate, encoderArgs, outputPath, false);
        }

        /**
         * {@code yuvInput}: the frames are already yuv420p, BT.709 limited range, top row first (converted and flipped on the GPU,
         * see GlYuv.Reader), so ffmpeg only encodes them; the file is tagged BT.709. Otherwise RGBA bottom-first frames, flipped
         * and converted by ffmpeg as before.
         */
        public VideoEncoder(String ffmpegPath, int width, int height, int frameRate,
                            String encoderArgs, String outputPath, boolean yuvInput) throws IOException {
            List<String> command = new ArrayList<>(yuvInput ? List.of(
                    ffmpegPath,
                    "-hide_banner", "-loglevel", "error", "-nostats",
                    "-f", "rawvideo",
                    "-pix_fmt", "yuv420p",
                    "-color_range", "tv", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709",
                    "-video_size", width + "x" + height,
                    "-framerate", String.valueOf(frameRate),
                    "-i", "pipe:0",
                    "-an",
                    "-pix_fmt", "yuv420p",
                    "-color_range", "tv", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709"
            ) : List.of(
                    ffmpegPath,
                    "-hide_banner", "-loglevel", "error", "-nostats",
                    "-f", "rawvideo",
                    "-pix_fmt", "rgba",
                    "-video_size", width + "x" + height,
                    "-framerate", String.valueOf(frameRate),
                    "-i", "pipe:0",
                    "-an",
                    // glReadPixels returns rows bottom-first (OpenGL window-coordinate
                    // convention); every video/image pixel format expects top-first.
                    // Cheaper to let ffmpeg's own optimized filter flip it than to
                    // reverse rows in Java.
                    "-vf", "vflip",
                    "-pix_fmt", "yuv420p"
            ));
            for (String part : encoderArgs.trim().split("\\s+")) {
                if (!part.isEmpty()) command.add(part);
            }
            command.add("-y");
            command.add(outputPath);

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            this.process = pb.start();
            this.stderr = new StderrTail(process);
            this.channel = Channels.newChannel(process.getOutputStream());
        }

        /** Writes one whole frame (the buffer's full capacity). Its position/limit are left untouched. */
        public void writeFrame(ByteBuffer frame) throws IOException {
            writeFrame(frame, frame.capacity());
        }

        /** Writes the first {@code length} bytes of {@code frame}. Its position/limit are left untouched. */
        public void writeFrame(ByteBuffer frame, int length) throws IOException {
            ByteBuffer view = frame.duplicate();
            view.clear().limit(length);
            while (view.hasRemaining()) {
                channel.write(view);
            }
        }

        // ---- writing on a thread of its own ----------------------------------------------------------
        // The export loop hands a finished frame over and goes on drawing the next one while this thread pushes it into ffmpeg
        // (the pipe blocks whenever the encoder is behind). Frames travel in pooled buffers: acquire(), fill, submit().

        private static final ByteBuffer END = ByteBuffer.allocate(0);
        private java.util.concurrent.BlockingQueue<ByteBuffer> freeFrames, queued;
        private Thread writer;
        private volatile Throwable writeFailure;
        private volatile long writtenFrames;

        /** Starts the writer thread with {@code buffers} frames of {@code frameBytes} each (call once, before acquire()). */
        public void startAsync(int frameBytes, int buffers) {
            freeFrames = new java.util.concurrent.LinkedBlockingQueue<>();
            queued = new java.util.concurrent.LinkedBlockingQueue<>();
            for (int i = 0; i < buffers; i++) freeFrames.add(ByteBuffer.allocateDirect(frameBytes).order(ByteOrder.nativeOrder()));
            writer = new Thread(() -> {
                try {
                    while (true) {
                        ByteBuffer frame = queued.take();
                        if (frame == END) return;
                        try {
                            writeFrame(frame, frame.limit() > 0 ? frame.limit() : frame.capacity());
                        } finally {
                            freeFrames.add(frame);
                        }
                        writtenFrames++;
                    }
                } catch (InterruptedException ignored) {
                    // aborted
                } catch (IOException | RuntimeException e) {
                    writeFailure = e;
                    freeFrames.add(END);            // wakes a waiting acquire()
                }
            }, "encoder-writer");
            writer.setDaemon(true);
            writer.start();
        }

        private void throwIfFailed() throws IOException {
            Throwable t = writeFailure;
            if (t == null) return;
            String detail = stderr.get();
            throw new IOException("Encoder stopped accepting frames at frame " + writtenFrames
                    + (detail.isEmpty() ? "" : ":\n" + detail), t);
        }

        /** A free frame buffer to fill (waits while every buffer is still queued for the encoder). */
        public ByteBuffer acquire() throws IOException, InterruptedException {
            throwIfFailed();
            ByteBuffer frame = freeFrames.take();
            if (frame == END) throwIfFailed();
            return frame;
        }

        /** Queues a filled buffer for the encoder (its position..limit, or the whole buffer). */
        public void submit(ByteBuffer frame) throws IOException {
            throwIfFailed();
            queued.add(frame);
        }

        /** Closes the input, waits for ffmpeg to finish the file, and throws if it reported a failure. */
        public void finish() throws IOException, InterruptedException {
            if (writer != null) {
                queued.add(END);
                writer.join();
                throwIfFailed();
            }
            try {
                channel.close();
            } catch (IOException ignored) {
            }
            int exit = process.waitFor();
            if (exit != 0) {
                String detail = stderr.get();
                throw new IOException("Video encoder (ffmpeg) exited with code " + exit
                        + (detail.isEmpty() ? "" : ":\n" + detail));
            }
        }

        /** ffmpeg's recent error output (empty when healthy). */
        public String errorTail() {
            return stderr.get();
        }

        /** Failure/cancel path: stop without waiting for a clean finish. */
        public void abort() {
            if (writer != null) writer.interrupt();
            process.destroy();
            try {
                channel.close();
            } catch (IOException ignored) {
            }
        }
    }
}
