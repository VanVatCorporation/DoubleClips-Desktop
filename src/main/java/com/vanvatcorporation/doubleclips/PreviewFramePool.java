package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * Decoders for the live preview, owned by the preview worker's GL thread (not thread-safe).
 * <p>
 * Unlike the export, which reads every clip strictly forward, the preview is jumped around by the
 * playhead. So decode streams are pooled per source FILE, not per clip:
 * <ul>
 *   <li>A request is served by an open stream that is at, or at most {@link #FORWARD_WINDOW_FRAMES}
 *       behind, the wanted frame (the extra frames are decoded and discarded - cheaper than a new
 *       process). That is what makes normal playback a single steady stream per clip.</li>
 *   <li>Otherwise (a seek, a scrub backwards) an idle stream of the same file is restarted at the new
 *       position, or a new one is opened. Restarting means a fresh ffmpeg with {@code -ss}.</li>
 *   <li>Two clips cut from the same file (a split) get separate streams automatically, because they
 *       ask for different source times.</li>
 * </ul>
 * Frames are decoded at no more than {@link #DECODE_MAX_EDGE} on the long edge (the clip's quad
 * stretches them anyway, see ClipFrameSource), which keeps the pipe and the texture uploads small
 * for 4K sources.
 */
final class PreviewFramePool {

    /** Set by the worker from the preview's own size (the "Preview quality"): decoding bigger than it is drawn is wasted. */
    static volatile int DECODE_MAX_EDGE = 1280;
    static final long FORWARD_WINDOW_FRAMES = 45;
    static final int MAX_VIDEO_STREAMS = 10;
    static final int MAX_IMAGES = 16;
    static final int MAX_TEXTS = 96; // a per-character animation needs one texture per letter
    /** Decoded-but-not-yet-uploaded images kept ready (about 3.7 MB each at the preview size). */
    static final int MAX_PRELOADED_IMAGES = 24;
    /** A stream nobody asked for in this long is closed. */
    static final long IDLE_CLOSE_NANOS = 4_000_000_000L;
    /** Streams being opened in the background at once (see {@link #prefetch}). */
    static final int MAX_PENDING_OPENS = 4;

    private final OpenGLTimelineExporter.Compositor compositor;
    private final ProjectData project;
    private final String fontsDir;
    private final String ffmpegPath;
    private volatile boolean hwaccel;
    private final Consumer<String> log;

    private volatile boolean useProxy;

    private final List<VideoStream> streams = new ArrayList<>();
    private final Map<String, ImageEntry> images = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, Double> fpsCache = new HashMap<>();
    private final Set<Object> reported = new HashSet<>();
    /** Bumped once per rendered frame; a stream stamped with the current value is in use right now. */
    private long frameCounter = 0;
    /** True while the playhead is running: nothing may stall the render loop then. */
    private boolean playing;

    /** Images are decoded off the GL thread (a PNG is an ffmpeg process, 100+ ms), keyed like {@link #images}. */
    private final Map<String, Future<ByteBuffer>> decodes = new LinkedHashMap<>();

    /** Rendered text, one GL texture per distinct style (and render scale). */
    private final Map<String, TextEntry> texts = new LinkedHashMap<>(16, 0.75f, true);
    private int canvasWidth = 1920;
    /** Bitmap pixels per canvas unit: text is rasterised at the preview's own size so it lands pixel-for-pixel. */
    private float renderScale = 1f;
    private final ExecutorService imageLoader = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "PreviewImageLoader");
        t.setDaemon(true);
        return t;
    });

    /**
     * Video streams the playhead will need shortly, opened on these threads (file open, decoder set-up, the seek, and the
     * decode up to the clip's first frame) so none of that stalls the render loop. The render loop adopts one when it gets
     * there; one nobody adopts is closed after {@link #IDLE_CLOSE_NANOS}.
     */
    private final ExecutorService openPool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "preview-open");
        t.setDaemon(true);
        return t;
    });
    private final List<PendingOpen> pendingOpens = new ArrayList<>();
    private static final boolean BACKGROUND_OPEN = !"0".equals(System.getenv("DOUBLECLIPS_PREOPEN"));

    private static final class PendingOpen {
        final String path, mask;
        final int width, height;
        final double fps;
        final boolean keepsPrevious;
        /** The first frame the stream decodes (it was opened at this frame). */
        final long startFrame;
        final CompletableFuture<OpenGLFrameIO.ClipFrameSource> future;
        final long createdNanos = System.nanoTime();

        PendingOpen(String path, String mask, int[] size, double fps, boolean keepsPrevious, long startFrame,
                    CompletableFuture<OpenGLFrameIO.ClipFrameSource> future) {
            this.path = path;
            this.mask = mask;
            this.width = size[0];
            this.height = size[1];
            this.fps = fps;
            this.keepsPrevious = keepsPrevious;
            this.startFrame = startFrame;
            this.future = future;
        }

        /** Closes the source whenever the open finishes (now, if it has). */
        void discard() {
            future.whenComplete((source, error) -> {
                if (source != null) source.close();
            });
        }
    }

    // ── timing (read and reset by the worker's report) ──────────────────
    /** Render-loop time spent opening streams, or waiting for a background open to finish. */
    long openNanos;
    /** Render-loop time spent waiting for decoded frames. */
    long decodeNanos;
    int openedInBackground, openedOnTheSpot;

    private static final class VideoStream {
        final String path;
        /** The cut-out mask video joined to the picture while decoding (Remove Background), null = none. Part of what makes a stream the same. */
        String mask;
        final int width, height;
        final double fps;
        final OpenGLTimelineExporter.Layer layer;
        OpenGLFrameIO.ClipFrameSource source;
        /** First frame index the current source was started at (it has not read a frame yet if currentFrameIndex() < 0). */
        long startFrame;
        long uploadedIndex = Long.MIN_VALUE;
        String lastLoggedErrors = "";
        long lastUsedFrame = -1;
        long lastUsedNanos;
        /** The layer's picture was last made by optical flow (between two frames), not by uploading one decoded frame. */
        boolean lastWasFlow;
        /** Counts the switches from optical flow back to plain frames, so the flow starts afresh instead of trusting a stale layer. */
        long epoch;
        /**
         * The source keeps the frame before the current one (optical flow, motion blur). Such a source hands its frames over in
         * RAM; one that doesn't can keep hardware-decoded frames on the GPU (macOS zero-copy), so only the clips that need it
         * pay for it.
         */
        boolean keepsPrevious;

        VideoStream(String path, int width, int height, double fps, OpenGLTimelineExporter.Layer layer) {
            this.path = path;
            this.width = width;
            this.height = height;
            this.fps = fps;
            this.layer = layer;
        }

        long positionIndex() {
            long cur = source.currentFrameIndex();
            return cur >= 0 ? cur : startFrame - 1;
        }
    }

    private static final class TextEntry {
        final OpenGLTimelineExporter.Layer layer;
        ByteBuffer pixelsUntilUploaded;

        TextEntry(OpenGLTimelineExporter.Layer layer, ByteBuffer pixels) {
            this.layer = layer;
            this.pixelsUntilUploaded = pixels;
        }
    }

    private static final class ImageEntry {
        final OpenGLTimelineExporter.Layer layer;
        ByteBuffer pixelsUntilUploaded;

        ImageEntry(OpenGLTimelineExporter.Layer layer, ByteBuffer pixels) {
            this.layer = layer;
            this.pixelsUntilUploaded = pixels;
        }
    }

    PreviewFramePool(OpenGLTimelineExporter.Compositor compositor, ProjectData project, String ffmpegPath,
                     boolean hwaccel, boolean useProxy, Consumer<String> log) {
        this.compositor = compositor;
        this.project = project;
        this.ffmpegPath = ffmpegPath;
        this.hwaccel = hwaccel;
        this.useProxy = useProxy;
        this.log = log;
        this.fontsDir = TextStyle.fontsDirOf(project);
    }

    /** The project canvas width (text wraps against it) and the preview's pixels per canvas unit. */
    void setCanvas(int canvasWidth, float renderScale) {
        this.canvasWidth = canvasWidth;
        this.renderScale = renderScale > 0f ? renderScale : 1f;
    }

    /** Switching between the proxy and the original files invalidates every open stream. */
    void setUseProxy(boolean useProxy) {
        if (this.useProxy == useProxy) return;
        this.useProxy = useProxy;
        closeAll();
    }

    /** Streams opened from now on use (or don't use) hardware decoding; open ones are left alone. */
    void setHardwareDecode(boolean on) {
        this.hwaccel = on;
    }

    /** Call once at the start of every rendered frame. */
    void beginFrame(boolean playing) {
        frameCounter++;
        this.playing = playing;
    }

    /** Draws one clip into whatever the compositor is pointed at. True if something was drawn. */
    boolean draw(OpenGLEdit.DrawCommand cmd, float outputTimeSeconds) {
        Clip clip = cmd.clip;
        if (clip.type == ClipType.IMAGE) return drawImage(clip, cmd, outputTimeSeconds);
        if (clip.type == ClipType.TEXT) return drawText(clip, cmd, outputTimeSeconds);
        if (clip.type == ClipType.SCENE_3D) return drawScene(clip, cmd);
        if (clip.type != ClipType.VIDEO) return false;
        return drawVideo(clip, cmd, outputTimeSeconds);
    }

    /**
     * Opens (or repositions) the stream a clip will need shortly, WITHOUT reading from it, so the
     * ffmpeg start-up cost is paid before the playhead gets there instead of as a hitch.
     */
    void prefetch(OpenGLEdit.DrawCommand cmd) {
        Clip clip = cmd.clip;
        if (clip.type != ClipType.VIDEO) return;
        try {
            String path = videoPath(clip);
            String mask = maskPath(clip);
            int[] size = decodeSize(clip);
            double target = sourceTimeFor(clip, cmd);
            boolean keepPrevious = needsPrevious(clip);
            int lookahead = clip.hasOpticalFlow() && compositor.supportsOpticalFlow() ? 1 : 0;
            if (!BACKGROUND_OPEN) {
                acquire(path, mask, size, target, lookahead, keepPrevious);
                return;
            }
            double fps = fpsFor(path);
            long wanted = frameAt(target, fps);
            if (findStream(path, mask, size, keepPrevious, wanted + lookahead) != null) return;
            if (findPending(path, mask, size, keepPrevious, wanted, wanted + lookahead) != null) return;
            if (pendingOpens.size() >= MAX_PENDING_OPENS) return;
            final boolean hw = hwaccel;
            CompletableFuture<OpenGLFrameIO.ClipFrameSource> future = CompletableFuture.supplyAsync(() -> {
                try {
                    OpenGLFrameIO.ClipFrameSource source = open(path, mask, size, target, fps, keepPrevious, hw);
                    source.prime(); // decode from the keyframe up to the clip's first frame now, not when it is on screen
                    return source;
                } catch (IOException e) {
                    throw new java.util.concurrent.CompletionException(e);
                }
            }, openPool);
            pendingOpens.add(new PendingOpen(path, mask, size, fps, keepPrevious, wanted, future));
        } catch (IOException | RuntimeException ignored) {
            // reported properly if the clip is actually drawn
        }
    }

    /** Optical flow draws between two frames, motion blur smears along the motion since the frame before. */
    private boolean needsPrevious(Clip clip) {
        return (clip.hasOpticalFlow() || clip.hasMotionBlur()) && compositor.supportsOpticalFlow();
    }

    private static long frameAt(double seconds, double fps) {
        return (long) Math.floor(seconds * fps + 1e-4);
    }

    /** Closes streams nobody has asked for lately. Call once per frame. */
    void trimIdle() {
        long now = System.nanoTime();
        Iterator<PendingOpen> pending = pendingOpens.iterator();
        while (pending.hasNext()) {
            PendingOpen p = pending.next();
            if (now - p.createdNanos > IDLE_CLOSE_NANOS) {
                p.discard();
                pending.remove();
            }
        }
        Iterator<VideoStream> it = streams.iterator();
        while (it.hasNext()) {
            VideoStream s = it.next();
            if (s.lastUsedFrame != frameCounter && now - s.lastUsedNanos > IDLE_CLOSE_NANOS) {
                destroy(s);
                it.remove();
            }
        }
    }

    void closeAll() {
        for (PendingOpen p : pendingOpens) p.discard();
        pendingOpens.clear();
        for (VideoStream s : streams) destroy(s);
        streams.clear();
        for (ImageEntry e : images.values()) compositor.destroyLayer(e.layer);
        images.clear();
        for (AnimEntry a : animations.values()) { if (a.layer != null) compositor.destroyLayer(a.layer); a.future.cancel(true); }
        animations.clear();
        for (TextEntry e : texts.values()) compositor.destroyLayer(e.layer);
        for (SceneEntry e : sceneEntries.values()) if (e.layer != null) compositor.destroyLayer(e.layer);
        sceneEntries.clear();
        texts.clear();
        for (Future<ByteBuffer> f : decodes.values()) f.cancel(true);
        decodes.clear();
    }

    /** The worker is exiting. */
    void shutdown() {
        closeAll();
        imageLoader.shutdownNow();
        openPool.shutdown(); // not shutdownNow: an open in flight finishes, and discard() closes it
    }

    // ── video ────────────────────────────────────────────────────────────

    private boolean drawVideo(Clip clip, OpenGLEdit.DrawCommand cmd, float outputTimeSeconds) {
        String path = videoPath(clip);
        double target = sourceTimeFor(clip, cmd);
        // Optical flow draws the picture between two frames: the stream is kept one frame ahead (the frame after the one the
        // time falls in), with the frame before it kept too.
        final boolean flow = clip.hasOpticalFlow() && compositor.supportsOpticalFlow();
        VideoStream stream;
        try {
            stream = acquire(path, maskPath(clip), decodeSize(clip), target, flow ? 1 : 0, needsPrevious(clip));
        } catch (IOException | RuntimeException e) {
            if (reported.add(clip)) log.accept("Could not open a clip for preview: " + e.getMessage());
            return false;
        }

        stream.lastUsedFrame = frameCounter;
        stream.lastUsedNanos = System.nanoTime();
        long decodeStart = System.nanoTime();
        boolean decoded = stream.source.advanceToTime(flow ? target + 1.0 / stream.fps : target);
        decodeNanos += System.nanoTime() - decodeStart;
        if (!decoded) {
            if (reported.add(clip)) {
                String detail = stream.source.errorTail();
                log.accept("A clip produced no frames in preview (t=" + outputTimeSeconds + "s)"
                        + (detail.isEmpty() ? "" : ": " + detail));
            }
            return false;
        }

        if ((frameCounter & 15) == 0) logDecodeErrors(stream, clip);

        long index = stream.source.currentFrameIndex();
        if (flow) {
            double position = OpticalFlowMath.framePosition(target, stream.fps);
            long first = (long) Math.floor(position);
            // The two frames around the time: the one before the stream's current frame, and the current one. At the end of the
            // file (no frame after the last one) the last frame is simply held below.
            if (stream.source.hasPrevious() && index == first + 1) {
                compositor.drawInterpolated(stream.layer, index + stream.epoch * EPOCH_STEP, stream.source.previousFrame(),
                        stream.source.frame(), position - first, cmd);
                stream.lastWasFlow = true;
                stream.uploadedIndex = Long.MIN_VALUE; // the layer no longer holds one plain decoded frame
                return true;
            }
        }
        // Motion blur without optical flow: the frame smeared along the motion since the frame before it.
        if (!flow && cmd.motionBlurOn && stream.source.hasPrevious() && compositor.supportsOpticalFlow()) {
            compositor.drawMotionBlurred(stream.layer, index + stream.epoch * EPOCH_STEP, stream.source.previousFrame(),
                    stream.source.frame(), cmd);
            stream.lastWasFlow = true;
            stream.uploadedIndex = Long.MIN_VALUE;
            return true;
        }
        if (stream.lastWasFlow) {
            stream.lastWasFlow = false;
            stream.epoch++;
            stream.uploadedIndex = Long.MIN_VALUE;
        }
        ByteBuffer upload = index != stream.uploadedIndex ? stream.source.frame() : null;
        stream.uploadedIndex = index;
        compositor.draw(stream.layer, upload, cmd);
        return true;
    }

    /** Room for the frame index in a flow pair id: the epoch goes above it. */
    private static final long EPOCH_STEP = 1L << 40;

    /**
     * The time in the ORIGINAL file for this draw. A reversed clip's DrawCommand time refers to the
     * pre-reversed intermediate the export builds, which the preview doesn't have, so reversed clips
     * are shown forward for now (reported once) rather than not at all.
     */
    private double sourceTimeFor(Clip clip, OpenGLEdit.DrawCommand cmd) {
        double t = cmd.localSourceTimeSeconds;
        if (clip.isReverse()) {
            ReverseCopy copy = reverseCopyFor(clip);
            if (copy != null) {
                // the clip plays its whole-file reversed copy: time t of the original is time (copyLength - t) in the copy
                return ReverseMap.copyTime(copy.videoLength, clip.originalDuration, clip.endClipTrim, t);
            }
            String name = new File(clip.getAbsolutePath(project)).getName();
            if (reported.add("reverse:" + name)) {
                log.accept("The reversed copy of '" + name + "' isn't ready yet - it plays forward until it is (export is correct)");
            }
            t += clip.startClipTrim;
        }
        return Math.max(0.0, t);
    }

    /** A reversed clip's copy on disk and its VIDEO length (frames / frame rate), see {@link ReverseMap#copyTime}. */
    private static final class ReverseCopy {
        final String path;
        final double videoLength;

        ReverseCopy(String path, double videoLength) {
            this.path = path;
            this.videoLength = videoLength;
        }
    }

    /** Copies already looked at (the length itself is cached by {@link ReverseCopies}); null = unusable. */
    private final Map<String, ReverseCopy> reverseCopies = new HashMap<>();

    /** The reversed copy this clip should play, or null (no copy yet, an unreadable one, or a cut-out clip whose file isn't reversed). */
    private ReverseCopy reverseCopyFor(Clip clip) {
        if (!clip.isReverse() || clip.removeBackground || clip.type != ClipType.VIDEO) return null;
        File dir = new File(project.getProjectPath(), "Clips");
        File file = ReverseManager.copyFileOf(clip, dir);
        if (file == null) return null;
        String key = file.getPath() + "|" + file.lastModified() + "|" + file.length() + "|" + clip.originalDuration;
        if (reverseCopies.containsKey(key)) return reverseCopies.get(key);
        double length = ReverseCopies.videoLength(ffmpegPath, file.getPath());
        ReverseCopy made = null;
        if (ReverseMap.plausibleLength(length, clip.originalDuration)) {
            made = new ReverseCopy(file.getPath(), length);
        } else {
            log.accept("The reversed copy '" + file.getName() + "' is " + length + " s but the clip's file is "
                    + clip.originalDuration + " s - it isn't used");
        }
        reverseCopies.put(key, made);
        return made;
    }

    private String videoPath(Clip clip) {
        ReverseCopy copy = reverseCopyFor(clip);
        if (copy != null) return copy.path;
        if (useProxy && !clip.removeBackground) {
            String proxy = clip.getAbsolutePreviewPath(project, ".mp4");
            if (new File(proxy).isFile()) return proxy;
        }
        return OpenGLTimelineExporter.sourcePathFor(clip, project);
    }

    /** The cut-out mask video of a clip with Remove Background on (joined to its picture while decoding), null = none; not for a reversed copy. */
    private String maskPath(Clip clip) {
        if (reverseCopyFor(clip) != null) return null;
        return clip.getCutoutMaskPath(project);
    }

    private int[] decodeSize(Clip clip) {
        int[] full = FrameFill.decodeSize(clip);
        int cw = full[0], ch = full[1];
        double k = Math.min(1.0, DECODE_MAX_EDGE / (double) Math.max(cw, ch));
        return new int[]{Math.max(1, (int) Math.round(cw * k)), Math.max(1, (int) Math.round(ch * k))};
    }

    private double fpsFor(String path) {
        Double cached = fpsCache.get(path);
        if (cached != null) return cached;
        // The header read in-process when the libraries are there; an ffmpeg process otherwise.
        LibavFrameSource.Probe probe = LibavFrameSource.available() ? LibavFrameSource.probe(path) : null;
        double fps = probe != null && probe.fps > 0 ? probe.fps : OpenGLFrameIO.probeFrameRate(ffmpegPath, path, 30.0);
        fpsCache.put(path, fps);
        return fps;
    }

    /** Can this stream serve a request for these (it is the same file, size and mask, and keeps a previous frame if asked to)? */
    private static boolean sameKind(VideoStream s, String path, String mask, int[] size, boolean keepPrevious) {
        return s.path.equals(path) && java.util.Objects.equals(s.mask, mask) && s.width == size[0] && s.height == size[1]
                && (s.keepsPrevious || !keepPrevious);
    }

    /** An open stream that is at {@code wantedAhead}, or a little behind it (closest wins); null if none. */
    private VideoStream findStream(String path, String mask, int[] size, boolean keepPrevious, long wantedAhead) {
        VideoStream best = null;
        long bestDistance = Long.MAX_VALUE;
        for (VideoStream s : streams) {
            if (!sameKind(s, path, mask, size, keepPrevious)) continue;
            long position = s.positionIndex();
            long distance = wantedAhead - position;
            if (s.source.hasEnded() && s.source.currentFrameIndex() >= 0 && distance >= 0) {
                distance = 0; // ran off the end of the file: hold its last frame
            }
            if (distance < 0 || distance > FORWARD_WINDOW_FRAMES) continue;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = s;
            }
        }
        return best;
    }

    /** A background open that starts at or before {@code wanted} and not too far behind {@code wantedAhead}; null if none. */
    private PendingOpen findPending(String path, String mask, int[] size, boolean keepPrevious, long wanted, long wantedAhead) {
        PendingOpen best = null;
        for (PendingOpen p : pendingOpens) {
            if (!p.path.equals(path) || !java.util.Objects.equals(p.mask, mask) || p.width != size[0] || p.height != size[1]) continue;
            if (keepPrevious && !p.keepsPrevious) continue;
            if (p.startFrame > wanted || wantedAhead - p.startFrame > FORWARD_WINDOW_FRAMES) continue;
            if (best == null || p.startFrame > best.startFrame) best = p;
        }
        return best;
    }

    /** Closes the least recently used streams not in use this frame until there is room for one more. */
    private void makeRoom() {
        while (streams.size() >= MAX_VIDEO_STREAMS) {
            VideoStream lru = null;
            for (VideoStream s : streams) {
                if (s.lastUsedFrame == frameCounter) continue;
                if (lru == null || s.lastUsedNanos < lru.lastUsedNanos) lru = s;
            }
            if (lru == null) break; // everything is in use this very frame: allow the overshoot
            destroy(lru);
            streams.remove(lru);
        }
    }

    private VideoStream addStream(String path, String mask, int[] size, double fps, boolean keepPrevious,
                                  OpenGLFrameIO.ClipFrameSource source, long startFrame) {
        makeRoom();
        VideoStream created;
        try {
            created = new VideoStream(path, size[0], size[1], fps, compositor.createLayer(source.getWidth(), source.getHeight()));
        } catch (RuntimeException e) {
            source.close();
            throw e;
        }
        created.mask = mask;
        created.keepsPrevious = keepPrevious;
        created.source = source;
        created.startFrame = startFrame;
        created.lastUsedNanos = System.nanoTime();
        streams.add(created);
        return created;
    }

    /**
     * @param lookahead     frames the stream has to be AHEAD of the time (1 for optical flow, which reads the frame after the one the
     *                      time falls in); it is still opened at the time itself, so the frame before is decoded too
     * @param keepPrevious  the clip reads the frame before the current one too (optical flow, motion blur)
     */
    private VideoStream acquire(String path, String mask, int[] size, double targetSec, int lookahead, boolean keepPrevious) throws IOException {
        double fps = fpsFor(path);
        long wanted = frameAt(targetSec, fps);
        long wantedAhead = wanted + lookahead;

        // 1. A stream that is at the wanted frame, or a little behind it (closest wins).
        VideoStream best = findStream(path, mask, size, keepPrevious, wantedAhead);
        if (best != null) return best;

        // 2. One opened in the background for this (see prefetch): waiting for it beats opening it here from scratch.
        PendingOpen pending = findPending(path, mask, size, keepPrevious, wanted, wantedAhead);
        if (pending != null) {
            pendingOpens.remove(pending);
            long start = System.nanoTime();
            OpenGLFrameIO.ClipFrameSource source = null;
            try {
                source = pending.future.get();
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException e) {
                // it failed in the background: opened here below, which reports the error properly
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                openNanos += System.nanoTime() - start;
            }
            if (source != null) {
                openedInBackground++;
                return addStream(path, mask, size, fps, pending.keepsPrevious, source, pending.startFrame);
            }
        }

        long start = System.nanoTime();
        try {
            openedOnTheSpot++;
            // 3. Restart an idle stream of the same file (the scrub / seek case).
            VideoStream idle = null;
            for (VideoStream s : streams) {
                if (!sameKind(s, path, mask, size, false)) continue;
                if (s.lastUsedFrame == frameCounter) continue;
                if (idle == null || s.lastUsedNanos < idle.lastUsedNanos) idle = s;
            }
            if (idle != null) {
                idle.source.close();
                idle.source = open(path, mask, size, targetSec, fps, keepPrevious, hwaccel);
                idle.keepsPrevious = keepPrevious;
                idle.startFrame = wanted;
                idle.uploadedIndex = Long.MIN_VALUE;
                idle.lastWasFlow = false;
                idle.epoch++;
                idle.lastUsedNanos = System.nanoTime();
                return idle;
            }

            // 4. Open a new one.
            return addStream(path, mask, size, fps, keepPrevious, open(path, mask, size, targetSec, fps, keepPrevious, hwaccel), wanted);
        } finally {
            openNanos += System.nanoTime() - start;
        }
    }

    /** Any thread (the background opens use it too). */
    private OpenGLFrameIO.ClipFrameSource open(String path, String mask, int[] size, double targetSec, double fps,
                                               boolean keepPrevious, boolean hwaccel) throws IOException {
        // The ffmpeg-process fallback only: hardware decoding only for a stream that starts at the very beginning of the file,
        // i.e. one opened WITHOUT a seek. Seeking into the middle of a clip makes ffmpeg decode and discard the frames before
        // the target, and a hardware decoder (VideoToolbox) fed a stream that starts mid-GOP can leave corrupted reference
        // state - noisy, torn, triangular frames until the next keyframe. Software decoding handles that correctly, so every
        // seeked stream uses it. (In-process decoding seeks properly - flushed decoder - and decides for itself.)
        boolean hardware = hwaccel && frameAt(Math.max(0.0, targetSec), fps) <= 0;
        OpenGLFrameIO.ClipFrameSource source =
                new OpenGLFrameIO.ClipFrameSource(ffmpegPath, path, mask, size[0], size[1], targetSec, fps, true, hardware);
        if (keepPrevious) source.keepPrevious();
        return source;
    }

    /**
     * ffmpeg runs with -loglevel error, so anything on its stderr is a real decode problem (corrupt or
     * missing reference frames, bad slices...). Those are exactly what smeared / displaced bands in
     * the picture look like, so they are written to the log once per distinct message.
     */
    private void logDecodeErrors(VideoStream stream, Clip clip) {
        String tail = stream.source.errorTail();
        if (tail.isEmpty() || tail.equals(stream.lastLoggedErrors)) return;
        stream.lastLoggedErrors = tail;
        String shown = tail.length() > 700 ? tail.substring(tail.length() - 700) : tail;
        log.accept("Decoder reported problems for '" + new File(stream.path).getName() + "': " + shown.replace('\n', '|'));
    }

    private void destroy(VideoStream s) {
        String tail = s.source.errorTail();
        if (!tail.isEmpty() && !tail.equals(s.lastLoggedErrors)) {
            String shown = tail.length() > 700 ? tail.substring(tail.length() - 700) : tail;
            log.accept("Decoder reported problems for '" + new File(s.path).getName() + "': " + shown.replace('\n', '|'));
        }
        s.source.close();
        compositor.destroyLayer(s.layer);
    }

    // ── text ─────────────────────────────────────────────────────────────

    private boolean drawText(Clip clip, OpenGLEdit.DrawCommand cmd, float time) {
        TextStyle style = TextStyle.of(clip, canvasWidth, fontsDir, time);
        boolean unit = cmd.textUnitMode != null && cmd.textUnitIndex >= 0;
        String key = style.key() + '\u0002' + renderScale + (unit ? '\u0003' + cmd.textUnitMode + '\u0003' + cmd.textUnitIndex : "");
        TextEntry entry = texts.get(key);
        if (entry == null) {
            try {
                TextLayoutEngine.Bitmap bitmap = unit
                        ? TextLayoutEngine.renderUnit(style, cmd.textUnitMode, cmd.textUnitIndex, renderScale)
                        : TextLayoutEngine.render(style, renderScale);
                entry = new TextEntry(compositor.createLayer(bitmap.width, bitmap.height), bitmap.rgba);
            } catch (RuntimeException e) {
                if (reported.add(clip)) log.accept("Could not draw a text clip in preview: " + e);
                return false;
            }
            texts.put(key, entry);
            // Typing in the text box makes one new style per keystroke: keep only the recent ones.
            while (texts.size() > MAX_TEXTS) {
                Iterator<Map.Entry<String, TextEntry>> it = texts.entrySet().iterator();
                Map.Entry<String, TextEntry> eldest = it.next();
                if (eldest.getValue() == entry) break;
                compositor.destroyLayer(eldest.getValue().layer);
                it.remove();
            }
        }
        ByteBuffer upload = entry.pixelsUntilUploaded;
        entry.pixelsUntilUploaded = null;
        compositor.draw(entry.layer, upload, cmd);
        return true;
    }

    /** The last picture of a 3D clip, kept while neither the scene nor (when it moves) the moment changes. */
    private static final class SceneEntry {
        OpenGLTimelineExporter.Layer layer;
        int w, h;
        String config;
        float time;
        boolean still;
        long used;
    }
    private final Map<String, SceneEntry> sceneEntries = new LinkedHashMap<>();
    private com.vanvatcorporation.doubleclips.scene3d.Scene3dSource scenes;
    private ByteBuffer scenePixels;

    private boolean drawScene(Clip clip, OpenGLEdit.DrawCommand cmd) {
        if (scenes == null) scenes = com.vanvatcorporation.doubleclips.scene3d.Scenes.source(project.getProjectPath(), log);
        String key = clip.uid != null ? clip.uid : clip.trackIndex + "@" + clip.startTime;
        SceneEntry e = sceneEntries.computeIfAbsent(key, k -> new SceneEntry());
        int w = Math.max(2, Math.round(clip.width * renderScale)), h = Math.max(2, Math.round(clip.height * renderScale));
        String config = clip.sceneConfig == null ? "" : clip.sceneConfig;
        boolean fresh = e.layer == null || e.w != w || e.h != h;
        if (fresh) {
            if (e.layer != null) compositor.destroyLayer(e.layer);
            e.layer = compositor.createLayer(w, h);
            e.w = w;
            e.h = h;
        }
        ByteBuffer upload = null;
        if (fresh || !config.equals(e.config) || !e.still && e.time != cmd.localSourceTimeSeconds) {
            byte[] rgba = scenes.render(config, cmd.localSourceTimeSeconds, w, h);
            if (scenePixels == null || scenePixels.capacity() < rgba.length) scenePixels = ByteBuffer.allocateDirect(rgba.length);
            scenePixels.clear();
            scenePixels.put(rgba).flip();
            upload = scenePixels;
            e.config = config;
            e.time = cmd.localSourceTimeSeconds;
            e.still = scenes.still(scenes.scene(config));
        }
        e.used = frameCounter;
        compositor.draw(e.layer, upload, cmd);
        if (sceneEntries.size() > 6) {
            String oldest = null;
            for (Map.Entry<String, SceneEntry> x : sceneEntries.entrySet()) if (oldest == null || x.getValue().used < sceneEntries.get(oldest).used) oldest = x.getKey();
            if (!oldest.equals(key) && sceneEntries.get(oldest).used < frameCounter) compositor.destroyLayer(sceneEntries.remove(oldest).layer);
        }
        return true;
    }

    // ── images ───────────────────────────────────────────────────────────

    private static String imageKey(String path, int[] size) {
        return path + "@" + size[0] + "x" + size[1];
    }

    /** Starts (once) the background decode of an image; returns its future. */
    private Future<ByteBuffer> startImageDecode(String path, int[] size, String key) {
        Future<ByteBuffer> existing = decodes.get(key);
        if (existing != null) return existing;
        // Make room by forgetting finished decodes nobody has used (oldest first).
        Iterator<Map.Entry<String, Future<ByteBuffer>>> it = decodes.entrySet().iterator();
        while (decodes.size() >= MAX_PRELOADED_IMAGES && it.hasNext()) {
            Map.Entry<String, Future<ByteBuffer>> eldest = it.next();
            if (!eldest.getValue().isDone()) break;
            it.remove();
        }
        final int w = size[0], h = size[1];
        Future<ByteBuffer> future = imageLoader.submit(() -> OpenGLFrameIO.decodeImageRgba(ffmpegPath, path, w, h));
        decodes.put(key, future);
        return future;
    }

    /**
     * Starts decoding every image clip that becomes visible within {@code horizonSeconds}, so a clip that
     * lasts only a few frames is ready when the playhead reaches it instead of being decoded (and
     * missed) at the moment it appears.
     */
    void prefetchImages(Timeline timeline, float fromSeconds, float horizonSeconds) {
        if (timeline == null || timeline.tracks == null) return;
        float to = fromSeconds + horizonSeconds;
        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;
            for (Clip clip : track.clips) {
                if (clip == null || clip.type != ClipType.IMAGE) continue;
                if (clip.startTime >= to || clip.startTime + clip.duration <= fromSeconds) continue;
                int[] size = decodeSize(clip);
                String path = clip.getCutoutAwarePath(project);
                String key = imageKey(path, size);
                if (!images.containsKey(key)) startImageDecode(path, size, key);
            }
        }
    }

    // ── animated images (GIF / APNG / animated WebP) ────────────────────────
    private static final class AnimEntry {
        final Future<AnimatedImage> future;
        AnimatedImage image;
        OpenGLTimelineExporter.Layer layer;
        int lastIndex = -1;
        boolean failed;
        AnimEntry(Future<AnimatedImage> f) { this.future = f; }
    }
    private final Map<String, AnimEntry> animations = new LinkedHashMap<>(8, 0.75f, true);
    private final Map<String, Boolean> animatedPaths = new java.util.HashMap<>();
    private static final int MAX_ANIMATIONS = 6;

    private boolean isAnimatedPath(String path) {
        return animatedPaths.computeIfAbsent(path, AnimatedImage::isAnimated);
    }

    /**
     * Draws an animated image clip at its current frame (looping), or returns null when the animation isn't decoded yet so the
     * caller can show the still image meanwhile.
     */
    private Boolean drawAnimated(Clip clip, OpenGLEdit.DrawCommand cmd, String path, int[] size, double outputTimeSeconds) {
        String key = path + "|" + size[0] + "x" + size[1];
        AnimEntry entry = animations.get(key);
        if (entry == null) {
            final int w = size[0], h = size[1];
            entry = new AnimEntry(imageLoader.submit(() -> AnimatedImage.load(ffmpegPath, path, w, h)));
            animations.put(key, entry);
            while (animations.size() > MAX_ANIMATIONS) {
                Iterator<Map.Entry<String, AnimEntry>> it = animations.entrySet().iterator();
                Map.Entry<String, AnimEntry> eldest = it.next();
                if (eldest.getValue() == entry) break;
                if (eldest.getValue().layer != null) compositor.destroyLayer(eldest.getValue().layer);
                eldest.getValue().future.cancel(true);
                it.remove();
            }
        }
        if (entry.failed) return null;
        if (entry.image == null) {
            if (!entry.future.isDone()) return null;
            try {
                entry.image = entry.future.get();
                entry.layer = compositor.createLayer(entry.image.width, entry.image.height);
            } catch (ExecutionException | java.util.concurrent.CancellationException | InterruptedException e) {
                entry.failed = true;
                if (reported.add(clip)) log.accept("Could not play the animated image, showing it as a still: "
                        + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage()));
                return null;
            }
        }
        double local = outputTimeSeconds - clip.startTime;
        try { local = clip.timeMap().sourceOffset(Math.max(0, local)); } catch (RuntimeException ignored) { }
        int index = entry.image.indexAt(local);
        ByteBuffer upload = index == entry.lastIndex ? null : entry.image.frame(index);
        entry.lastIndex = index;
        compositor.draw(entry.layer, upload, cmd);
        return true;
    }

    private boolean drawImage(Clip clip, OpenGLEdit.DrawCommand cmd, double outputTimeSeconds) {
        int[] size = decodeSize(clip);
        String path = clip.getCutoutAwarePath(project);
        if (isAnimatedPath(path)) {
            Boolean animated = drawAnimated(clip, cmd, path, size, outputTimeSeconds);
            if (animated != null) return animated;
        }
        String key = imageKey(path, size);
        ImageEntry image = images.get(key);
        if (image == null) {
            Future<ByteBuffer> future = startImageDecode(path, size, key);
            // While playing, never wait for a decode: skip the clip this frame and let a later frame
            // have it. When paused or scrubbing, wait: that frame is the one being looked at.
            if (playing && !future.isDone()) return false;
            ByteBuffer pixels;
            try {
                pixels = future.get();
            } catch (ExecutionException | java.util.concurrent.CancellationException e) {
                if (reported.add(clip)) log.accept("Could not open an image for preview: "
                        + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage()));
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            decodes.remove(key);
            image = new ImageEntry(compositor.createLayer(size[0], size[1]), pixels);
            images.put(key, image);
            while (images.size() > MAX_IMAGES) {
                Iterator<Map.Entry<String, ImageEntry>> it = images.entrySet().iterator();
                Map.Entry<String, ImageEntry> eldest = it.next();
                if (eldest.getValue() == image) break;
                compositor.destroyLayer(eldest.getValue().layer);
                it.remove();
            }
        }
        ByteBuffer upload = image.pixelsUntilUploaded;
        image.pixelsUntilUploaded = null;
        compositor.draw(image.layer, upload, cmd);
        return true;
    }
}
