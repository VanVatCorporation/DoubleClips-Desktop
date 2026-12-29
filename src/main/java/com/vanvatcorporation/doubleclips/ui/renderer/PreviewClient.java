package com.vanvatcorporation.doubleclips.ui.renderer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.manager.LoggingManager;

import javafx.application.Platform;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Editor-side handle on the long-lived preview worker process (see PreviewWorker for the protocol).
 * <p>
 * Everything here except the constructor-free "request" methods is thread-safe; the request methods
 * and {@link #image()} are meant for the JavaFX thread. Frames arrive on a reader thread and are
 * handed to the FX thread newest-wins: if the UI is behind, older frames are simply dropped.
 */
public final class PreviewClient {

    private static final int MAGIC = 0x44434652; // "DCFR", must match PreviewWorker
    private static final int FRAME_BUFFERS = 3;
    private static final long READY_TIMEOUT_SECONDS = 25;
    private static final Gson GSON = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();

    public interface Listener {
        /** FX thread. The worker is up; {@link #image()} is valid from now on. */
        void onReady();

        /** FX thread. A new complete frame is in {@link #image()} (a different object each time - show it). */
        void onFrame();

        /** FX thread. The worker could not start or died; the client is dead, fall back to the old preview. */
        void onFailed(String reason);
    }

    private final Listener listener;
    private final int previewWidth, previewHeight;
    private final long frameIntervalNanos;

    private Process process;
    private BufferedWriter commands;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PreviewClient-writer");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean closing = false;
    private volatile boolean failed = false;
    private volatile boolean ready = false;

    private final AtomicInteger seq = new AtomicInteger();
    /**
     * Two images, written alternately. JavaFX renders on its own thread, and an image that is being
     * rewritten while that thread uploads it to the GPU shows rows of two different frames (torn
     * horizontal bands). Writing only the image that is NOT on screen, then swapping, avoids it.
     */
    private final WritableImage[] images = new WritableImage[2];
    private int nextImage = 1;               // FX thread: the one to write next
    private volatile WritableImage image;    // the one holding the newest complete frame
    private int imageSeq;                    // FX thread: which request that frame answers

    // FX-thread state
    private String lastTimelineJson;
    private long lastSerializeNanos = 0;
    private long lastRenderNanos = 0;
    private boolean timelineDirty = true;

    // reader thread -> FX thread, newest wins
    private final ArrayBlockingQueue<byte[]> freeBuffers = new ArrayBlockingQueue<>(FRAME_BUFFERS);
    private final Object deliverLock = new Object();
    private byte[] pendingFrame;      // guarded by deliverLock
    private int pendingSeq;           // guarded by deliverLock
    private boolean deliverScheduled; // guarded by deliverLock

    /**
     * @param canvasWidth,canvasHeight the project's output size (what the timeline's positions are in)
     * @param frameRate                the project frame rate; playback requests are throttled to it
     */
    public PreviewClient(Listener listener, int canvasWidth, int canvasHeight, int frameRate) {
        this(listener, canvasWidth, canvasHeight, frameRate, 1280);
    }

    /** @param maxEdge the longest side the picture is drawn at (the "Preview quality" setting); a smaller canvas stays its own size */
    public PreviewClient(Listener listener, int canvasWidth, int canvasHeight, int frameRate, int maxEdge) {
        this.listener = listener;
        double k = Math.min(1.0, Math.max(64, maxEdge) / (double) Math.max(1, Math.max(canvasWidth, canvasHeight)));
        this.previewWidth = Math.max(2, (int) Math.round(canvasWidth * k));
        this.previewHeight = Math.max(2, (int) Math.round(canvasHeight * k));
        this.frameIntervalNanos = (long) (1_000_000_000.0 / Math.max(1, frameRate) * 0.8);
    }

    public int getPreviewWidth() { return previewWidth; }
    public int getPreviewHeight() { return previewHeight; }

    /** The image holding the newest frame; null until {@link Listener#onReady()}. Changes on every frame. */
    public WritableImage image() { return image; }

    /** The number of the request {@link #image()} answers (FX thread); see {@link #lastRequest()}. */
    public int imageSeq() { return imageSeq; }

    /** The number of the newest frame request. Only the newest is ever rendered, so an older one may never be answered. */
    public int lastRequest() { return seq.get(); }

    public boolean isUsable() { return !failed && !closing; }

    // ── lifecycle ────────────────────────────────────────────────────────

    public void start(String projectPath, boolean stretchToFull, boolean hwaccel, boolean useProxy,
                      int canvasWidth, int canvasHeight) {
        try {
            String javaBin = System.getProperty("java.home") + File.separator + "bin" + File.separator
                    + (System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java");
            List<String> command = new ArrayList<>();
            command.add(javaBin);
            if (System.getProperty("os.name").toLowerCase().contains("mac")) {
                command.add("-XstartOnFirstThread"); // GLFW needs the process's first thread on macOS
            }
            command.add("-Djava.awt.headless=true"); // text is drawn with Java2D in the worker, never with a window
            // LWJGL and the in-process FFmpeg libraries (JavaCPP) load native code: allowed up front, so Java 24+ doesn't warn.
            command.add("--enable-native-access=ALL-UNNAMED");
            // LWJGL still reads fields through sun.misc.Unsafe, which Java 24+ warns about on every start: allowed quietly
            // (the switch exists from Java 23 on; an older java would refuse to start with it).
            if (Runtime.version().feature() >= 23) command.add("--sun-misc-unsafe-memory-access=allow");
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add("com.vanvatcorporation.doubleclips.PreviewWorker");

            process = new ProcessBuilder(command).start();
            commands = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));

            JsonObject init = new JsonObject();
            init.addProperty("cmd", "init");
            init.addProperty("project", projectPath);
            init.addProperty("ffmpeg", FFmpegEditNative.getFfmpegPath());
            init.addProperty("canvasW", canvasWidth);
            init.addProperty("canvasH", canvasHeight);
            init.addProperty("previewW", previewWidth);
            init.addProperty("previewH", previewHeight);
            init.addProperty("stretch", stretchToFull);
            init.addProperty("hwaccel", hwaccel);
            init.addProperty("proxy", useProxy);
            send(init.toString());

            startThread("PreviewClient-frames", this::readFrames);
            startThread("PreviewClient-stderr", this::drainStderr);
            startThread("PreviewClient-watchdog", () -> {
                try {
                    Thread.sleep(TimeUnit.SECONDS.toMillis(READY_TIMEOUT_SECONDS));
                } catch (InterruptedException e) {
                    return;
                }
                if (!ready) fail("the preview worker did not start within " + READY_TIMEOUT_SECONDS + " s");
            });
        } catch (IOException | RuntimeException e) {
            fail("could not launch the preview worker: " + e);
        }
    }

    public void close() {
        if (closing) return;
        closing = true;
        completeAllTiles();
        try {
            send("{\"cmd\":\"quit\"}");
        } catch (RuntimeException ignored) {
        }
        writer.shutdown();
        Process p = process;
        if (p != null) {
            // The worker also exits by itself when its stdin closes; this is the backstop.
            startThread("PreviewClient-reaper", () -> {
                try {
                    if (!p.waitFor(1, TimeUnit.SECONDS)) p.destroyForcibly();
                } catch (InterruptedException ignored) {
                    p.destroyForcibly();
                }
            });
        }
    }

    // ── requests (FX thread) ─────────────────────────────────────────────

    /** The timeline's structure changed (clips added/removed/moved): the worker's copy is stale. */
    public void markTimelineDirty() {
        timelineDirty = true;
    }

    public void setUseProxy(boolean useProxy) {
        send("{\"cmd\":\"proxy\",\"on\":" + useProxy + "}");
    }

    public void setHardwareDecode(boolean on) {
        send("{\"cmd\":\"hwaccel\",\"on\":" + on + "}");
    }

    /**
     * Asks for the frame at {@code timeSeconds}. While playing, requests are throttled to the project
     * frame rate and the timeline is only re-sent when it was marked dirty or every half second;
     * while paused every request goes through, with the timeline re-sent whenever it differs from
     * what the worker has (property edits don't rebuild the timeline, they just ask for a frame).
     */
    public void requestFrame(Timeline timeline, float timeSeconds, boolean playing) {
        if (failed || closing) return;
        long now = System.nanoTime();
        if (playing && now - lastRenderNanos < frameIntervalNanos) return;
        lastRenderNanos = now;

        boolean resend = timelineDirty || !playing || now - lastSerializeNanos > 500_000_000L;
        if (resend && timeline != null) {
            String json = "{\"cmd\":\"timeline\",\"timeline\":" + GSON.toJson(timeline) + "}";
            lastSerializeNanos = now;
            timelineDirty = false;
            if (!json.equals(lastTimelineJson)) {
                lastTimelineJson = json;
                send(json);
            }
        }
        send("{\"cmd\":\"render\",\"seq\":" + seq.incrementAndGet() + ",\"t\":" + timeSeconds
                + ",\"playing\":" + playing + "}");
    }

    /** The package editor: the draft item the stand-in clips show (see PackageDraftPreview), read by the worker before the next frame. */
    public void setPackageDraft(String draft, String section, String itemText) {
        JsonObject cmd = new JsonObject();
        cmd.addProperty("cmd", "draft");
        cmd.addProperty("package", draft);
        cmd.addProperty("section", section);
        cmd.addProperty("item", itemText);
        send(cmd.toString());
    }

    /**
     * The worker's copy of the timeline no longer matches the editor's (a gesture patched it, then
     * was cancelled or committed): the next requestFrame re-sends the whole timeline.
     */
    public void invalidateTimeline() {
        lastTimelineJson = null;
        timelineDirty = true;
    }

    /**
     * Gesture in flight: streams one clip's in-progress properties (see PreviewWorker "live") and asks
     * for a frame, without serialising the whole timeline. {@code keyIndex} >= 0 patches that
     * keyframe's value instead of the clip's static properties.
     */
    public void requestLiveFrame(int trackIndex, int clipIndex, int keyIndex,
                                 com.vanvatcorporation.doubleclips.data.editing.VideoProperties props, float timeSeconds) {
        if (failed || closing) return;
        lastTimelineJson = null; // the worker's copy is about to differ from the editor's
        send("{\"cmd\":\"live\",\"track\":" + trackIndex + ",\"clip\":" + clipIndex
                + ",\"key\":" + keyIndex + ",\"props\":" + GSON.toJson(props) + "}");
        lastRenderNanos = System.nanoTime();
        send("{\"cmd\":\"render\",\"seq\":" + seq.incrementAndGet() + ",\"t\":" + timeSeconds
                + ",\"playing\":false}");
    }

    /**
     * Mask gesture in flight: streams one clip's WHOLE mask list as the gesture would commit it (see PreviewWorker
     * "livemasks"; keyframes included, so the worker resolves them itself) and asks for a frame.
     */
    public void requestLiveMasks(int trackIndex, int clipIndex,
                                 java.util.List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> masks, float timeSeconds) {
        if (failed || closing) return;
        lastTimelineJson = null; // the worker's copy is about to differ from the editor's
        send("{\"cmd\":\"livemasks\",\"track\":" + trackIndex + ",\"clip\":" + clipIndex
                + ",\"masks\":" + GSON.toJson(masks == null ? new java.util.ArrayList<>() : masks) + "}");
        lastRenderNanos = System.nanoTime();
        send("{\"cmd\":\"render\",\"seq\":" + seq.incrementAndGet() + ",\"t\":" + timeSeconds
                + ",\"playing\":false}");
    }

    /**
     * Chroma-key slider in flight: streams one clip's WHOLE key list as the drag would commit it (see PreviewWorker
     * "livechroma") and asks for a frame.
     */
    public void requestLiveChroma(int trackIndex, int clipIndex,
                                  java.util.List<com.vanvatcorporation.doubleclips.data.editing.ChromaKey> keys, float timeSeconds) {
        if (failed || closing) return;
        lastTimelineJson = null; // the worker's copy is about to differ from the editor's
        send("{\"cmd\":\"livechroma\",\"track\":" + trackIndex + ",\"clip\":" + clipIndex
                + ",\"keys\":" + GSON.toJson(keys == null ? new java.util.ArrayList<>() : keys) + "}");
        lastRenderNanos = System.nanoTime();
        send("{\"cmd\":\"render\",\"seq\":" + seq.incrementAndGet() + ",\"t\":" + timeSeconds
                + ",\"playing\":false}");
    }

    /** The Adjust tab in flight: streams one clip's whole colour grading (null = none) and asks for a frame. */
    public void requestLiveGrade(int trackIndex, int clipIndex, com.vanvatcorporation.doubleclips.ColorGrade grade, float timeSeconds) {
        if (failed || closing) return;
        lastTimelineJson = null; // the worker's copy is about to differ from the editor's
        send("{\"cmd\":\"livegrade\",\"track\":" + trackIndex + ",\"clip\":" + clipIndex + ",\"grade\":" + GSON.toJson(grade) + "}");
        lastRenderNanos = System.nanoTime();
        send("{\"cmd\":\"render\",\"seq\":" + seq.incrementAndGet() + ",\"t\":" + timeSeconds + ",\"playing\":false}");
    }

    // ── picker tiles (made by the worker's real renderer, see TileRenderer) ──────────────────

    private static final class PendingTile {
        final java.util.concurrent.CompletableFuture<byte[][]> future = new java.util.concurrent.CompletableFuture<>();
        final byte[][] frames;
        int received;

        PendingTile(int count) {
            frames = new byte[count][];
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<Integer, PendingTile> tiles = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicInteger tileCounter = new AtomicInteger();

    /**
     * Asks the worker for {@code frames} pictures of a transition ({@code kind} "transition", progress 0 to 1) or of an
     * effect ({@code kind} "effect", spread over its loop) or of an In / Out animation ("animation"), BGRA with the top row first.
     * The future gives null when the worker cannot make it (a style the renderer does not draw, no worker, a timeout).
     * Any thread; do not block the FX thread on it.
     */
    public java.util.concurrent.CompletableFuture<byte[][]> requestTile(String kind, String style, float intensity, int width, int height, int frames) {
        if (!isUsable() || frames < 1 || frames > 200) return java.util.concurrent.CompletableFuture.completedFuture(null);
        int req = tileCounter.incrementAndGet() & 0x7FFFFF;
        PendingTile pending = new PendingTile(frames);
        tiles.put(req, pending);
        pending.future.orTimeout(30, TimeUnit.SECONDS).whenComplete((r, e) -> tiles.remove(req));
        send("{\"cmd\":\"tile\",\"req\":" + req + ",\"kind\":" + GSON.toJson(kind) + ",\"style\":" + GSON.toJson(style)
                + ",\"frames\":" + frames + ",\"w\":" + width + ",\"h\":" + height + ",\"intensity\":" + intensity + "}");
        return pending.future.handle((r, e) -> e == null ? r : null);
    }

    private void completeAllTiles() {
        for (PendingTile p : tiles.values()) p.future.complete(null);
        tiles.clear();
    }

    /** Reader thread: a tile packet (seq <= -2, see PreviewWorker.tileSeq). */
    private void readTile(DataInputStream in, int frameSeq, int w, int h) throws IOException {
        int code = -frameSeq - 2;
        int req = code >> 8, index = code & 0xFF;
        byte[] data = null;
        if (w > 0 && h > 0) {
            data = new byte[w * h * 4];
            in.readFully(data);
        }
        PendingTile pending = tiles.get(req);
        if (pending == null) return; // timed out, or not ours
        if (data == null) {
            pending.future.complete(null); // "cannot be made"
            return;
        }
        if (index < pending.frames.length) pending.frames[index] = data;
        if (++pending.received >= pending.frames.length) pending.future.complete(pending.frames);
    }

    // ── plumbing ─────────────────────────────────────────────────────────

    /** Lines go out in order on one thread, so a big timeline never blocks the FX thread on the pipe. */
    private void send(String line) {
        if (writer.isShutdown()) return;
        try {
            writer.execute(() -> {
                try {
                    commands.write(line);
                    commands.write('\n');
                    commands.flush();
                } catch (IOException | RuntimeException e) {
                    if (!closing) fail("lost the connection to the preview worker: " + e.getMessage());
                }
            });
        } catch (RuntimeException ignored) {
            // executor already shut down
        }
    }

    private void readFrames() {
        try (InputStream raw = process.getInputStream(); DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(raw, 1 << 16))) {
            while (true) {
                int magic = in.readInt();
                int frameSeq = in.readInt();
                int w = in.readInt();
                int h = in.readInt();
                if (magic != MAGIC) throw new IOException("bad packet header (is something printing to the worker's stdout?)");
                if (frameSeq == -1) {
                    onWorkerReady(w, h);
                    continue;
                }
                if (frameSeq <= -2) {
                    readTile(in, frameSeq, w, h);
                    continue;
                }
                int length = w * h * 4;
                byte[] buffer = freeBuffers.poll();
                if (buffer == null || buffer.length != length) buffer = new byte[length];
                in.readFully(buffer, 0, length);
                deliver(buffer, frameSeq, w, h);
            }
        } catch (IOException e) {
            if (!closing) {
                String exit = "";
                try {
                    if (process.waitFor(2, TimeUnit.SECONDS)) exit = " (exit code " + process.exitValue() + ")";
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                fail("the preview worker stopped" + exit + ": " + e.getMessage());
            }
        }
    }

    private void onWorkerReady(int w, int h) {
        Platform.runLater(() -> {
            if (failed || closing) return;
            images[0] = new WritableImage(w, h);
            images[1] = new WritableImage(w, h);
            image = images[0];
            nextImage = 1;
            ready = true;
            listener.onReady();
        });
    }

    private void deliver(byte[] frame, int frameSeq, int w, int h) {
        synchronized (deliverLock) {
            if (pendingFrame != null) freeBuffers.offer(pendingFrame); // the UI never got to it: drop it
            pendingFrame = frame;
            pendingSeq = frameSeq;
            if (deliverScheduled) return;
            deliverScheduled = true;
        }
        Platform.runLater(() -> {
            byte[] toShow;
            int shownSeq;
            synchronized (deliverLock) {
                toShow = pendingFrame;
                shownSeq = pendingSeq;
                pendingFrame = null;
                deliverScheduled = false;
            }
            if (toShow == null) return;
            WritableImage target = images[nextImage];
            if (target != null && !closing && (int) target.getWidth() == w && (int) target.getHeight() == h) {
                // Premultiplied: what a WritableImage stores, so the pixels are copied as they are. The worker sends every pixel
                // opaque, where premultiplied and straight BGRA are the same bytes - the straight format made JavaFX convert
                // each pixel of every frame (up to 8 MB a frame) on this thread for nothing.
                target.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getByteBgraPreInstance(), toShow, 0, w * 4);
                image = target;
                imageSeq = shownSeq;
                nextImage ^= 1;
                listener.onFrame(); // the view switches to the image that was just completed
            }
            freeBuffers.offer(toShow);
        });
    }

    private void drainStderr() {
        try (BufferedReader err = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = err.readLine()) != null) {
                LoggingManager.LogToPersistentDataPath("[preview worker] " + line);
            }
        } catch (IOException ignored) {
        }
    }

    private void fail(String reason) {
        if (failed || closing) return;
        failed = true;
        completeAllTiles();
        LoggingManager.LogToPersistentDataPath("GPU preview unavailable, using the legacy preview: " + reason);
        Process p = process;
        if (p != null) p.destroyForcibly();
        writer.shutdownNow();
        Platform.runLater(() -> listener.onFailed(reason));
    }

    private static void startThread(String name, Runnable body) {
        Thread t = new Thread(body, name);
        t.setDaemon(true);
        t.start();
    }
}
