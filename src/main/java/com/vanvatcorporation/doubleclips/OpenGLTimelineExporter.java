package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.AnimationClip;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The per-frame export loop, with no OpenGL and no LWJGL in it. Desktop
 * counterpart of Android's OpenGLEditNative.exportTimeline(), and written to
 * follow its rules one for one:
 * <ul>
 *   <li>each output frame asks {@link OpenGLEdit} what to draw (transform, opacity,
 *       colour grading, in/out-animation warp and blur, source time), then draws
 *       those layers in track order - a plain clip straight onto the canvas, a clip
 *       with an animation blur via two blur passes, and a transition by rendering
 *       both sides into their own full-canvas layers and blending those;</li>
 *   <li>a clip's decoder is opened lazily on its first active frame and released
 *       as soon as the clip is no longer active;</li>
 *   <li>a clip that can't be opened, or never yields a frame, is reported ONCE and
 *       skipped (not once per frame);</li>
 *   <li>VIDEO and IMAGE clips are rendered; reversed clips decode from the
 *       pre-reversed intermediate supplied in {@code reversedClipPaths}.</li>
 * </ul>
 * The GPU work is behind {@link Compositor}. {@link OpenGLExportWorker} supplies the
 * real LWJGL one; a plain-Java compositor can drive this same loop on a machine
 * with no GPU, which is how the timing / seeking / speed / reverse / image logic is
 * tested.
 */
public final class OpenGLTimelineExporter {

    private OpenGLTimelineExporter() {}

    /** A GPU texture owned by the compositor; opaque to the loop. */
    public interface Layer {}

    /** The GPU half. All methods are called from the single render thread. */
    public interface Compositor {
        /** Allocates a texture for a clip of this size. */
        Layer createLayer(int width, int height);

        void destroyLayer(Layer layer);

        /** Clears the canvas to opaque black and sets blending up, once per output frame. */
        void beginFrame();

        /** The whole main canvas in one colour (a clip's background fill). */
        default void fill(float[] rgb) { }

        /**
         * Draws one clip. {@code newPixels} is non-null only when the layer's
         * contents changed since it was last drawn (top row first, RGBA,
         * width*height*4 bytes); otherwise the layer already holds the right frame.
         */
        void draw(Layer layer, ByteBuffer newPixels, OpenGLEdit.DrawCommand command);

        /** Can {@link #drawInterpolated} make pictures between two frames on this GPU (optical flow)? */
        default boolean supportsOpticalFlow() {
            return false;
        }

        /**
         * Draws a clip whose picture is {@code alpha} (0 ... 1) of the way from frame {@code prev} to frame {@code next}, made by
         * optical flow. {@code pairId} identifies the two frames: the same id means the same pair, so the compositor uploads
         * them once however many pictures are made between them. Both buffers are width*height*4 RGBA (top row first), valid
         * for this call only. Without optical flow it just draws {@code next}.
         */
        default void drawInterpolated(Layer layer, long pairId, ByteBuffer prev, ByteBuffer next, double alpha,
                                      OpenGLEdit.DrawCommand command) {
            draw(layer, next, command);
        }

        /**
         * Draws a clip's frame {@code next} smeared along the motion since the frame {@code prev} before it (motion blur, for a
         * clip without optical flow; one with optical flow gets it inside {@link #drawInterpolated}). {@code pairId} and the
         * buffers are as there. Without motion blur support it just draws {@code next}.
         */
        default void drawMotionBlurred(Layer layer, long pairId, ByteBuffer prev, ByteBuffer next, OpenGLEdit.DrawCommand command) {
            draw(layer, next, command);
        }

        /**
         * Redirects {@link #draw} into scratch canvas {@code slot} (0 or 1), cleared to
         * transparent. Each scratch canvas is the size of the output canvas. Used for
         * the two sides of a transition and for the clip a blur is applied to.
         */
        void beginOffscreen(int slot);

        /**
         * Puts the premultiplied picture in scratch canvas {@code sourceSlot} onto the main canvas with a blend mode
         * (ClipBlendMode id, not 0) against what the main canvas holds, using scratch canvas {@code backdropSlot} for a
         * copy of it (so it must differ from {@code sourceSlot}).
         */
        void blendOntoMain(int sourceSlot, int backdropSlot, int mode);

        /** {@link #blurOntoMain}'s two passes, but the result is left in scratch canvas {@code destSlot} (premultiplied) instead of the main canvas. */
        void blurToSlot(int sourceSlot, int tempSlot, int destSlot, float sigmaPixels);

        /** {@link #blendTransition}, but the result is left in scratch canvas {@code destSlot} (premultiplied) instead of the main canvas. */
        void blendTransitionToSlot(int slotA, int slotB, float progress, String style, int destSlot);

        /**
         * A data-driven mask / crop transition ({@link OpenGLEdit.MaskSpec}, animations/transitions/*.json): scratch canvases
         * {@code slotA} and {@code slotB} are blended through the mask shape onto the main canvas (B shows where the mask is
         * white, A where it is black; a crop draws ONE picture through the shape on black).
         */
        void blendMask(int slotA, int slotB, OpenGLEdit.MaskSpec mask);

        /** {@link #blendMask}, but the result is left in scratch canvas {@code destSlot} (premultiplied) instead of the main canvas. */
        void blendMaskToSlot(int slotA, int slotB, OpenGLEdit.MaskSpec mask, int destSlot);

        /**
         * Filters everything drawn onto the main canvas so far through the effect {@code fx} (an {@link EffectStyle}'s JSON at one
         * moment: its channels as a whole-picture look, then its filter ops in order, blended by the strength when the style
         * mixes), in place: an adjustment layer. An effect that can't run on this machine leaves the canvas as it is.
         */
        void applyEffect(OpenGLEdit.EffectCommand fx);

        /**
         * The same effect on ONE clip's transparent layer (premultiplied) in scratch canvas {@code slot}, in place: only that
         * clip is filtered (and never painted outside its own outline). Used for the two sides of a transition that have an
         * effect of their own.
         */
        void applyEffectToSlot(int slot, OpenGLEdit.EffectCommand fx);

        /**
         * Starts a clip that has an effect of its own: from here until {@link #endClipGroup}, every draw (and blur / streak /
         * transition result) that goes to "the main canvas" goes into a cleared, transparent layer instead.
         */
        void beginClipGroup();

        /**
         * Ends the group: filters the layer with {@code fx} (null = nothing) and puts it onto the main canvas, with the
         * clip's blend mode against what is there when {@code backdrop} says something is ({@code blendMode} 0 = normal).
         */
        void endClipGroup(OpenGLEdit.EffectCommand fx, float time, int blendMode, boolean backdrop);

        /** Redirects {@link #draw} back onto the main canvas. */
        void endOffscreen();

        /**
         * Blends scratch canvases {@code slotA} (outgoing) and {@code slotB} (incoming)
         * onto the main canvas. {@code style} is one of
         * {@link OpenGLEdit#SUPPORTED_TRANSITION_STYLES}; progress runs 0..1.
         * Leaves drawing pointed at the main canvas.
         */
        void blendTransition(int slotA, int slotB, float progress, String style);

        /**
         * Gaussian-blurs scratch canvas {@code sourceSlot} (sigma in output pixels) and
         * composites the result onto the main canvas, using {@code tempSlot} for the
         * horizontal pass. Leaves drawing pointed at the main canvas.
         */
        void blurOntoMain(int sourceSlot, int tempSlot, float sigmaPixels);

        /**
         * The "streak" look of one clip that was drawn alone into scratch canvas {@code sourceSlot}: edge fill,
         * edge slide, squeeze and motion blur, in that order (see {@link OpenGLEdit.PostFx}), measured from the clip's
         * own box on the canvas. The result goes to scratch {@code destSlot}, or onto the main canvas (blended like
         * any clip) when {@code destSlot} is -1. {@code destSlot} must differ from {@code sourceSlot}. Leaves drawing
         * pointed at the main canvas.
         */
        void streak(int sourceSlot, int destSlot, OpenGLEdit.PostFx fx);

        /** Reads the finished canvas back: RGBA, rows BOTTOM-first (glReadPixels order). */
        void readFrame(ByteBuffer out);

        /** Reading the canvas back as yuv420p, converted on the GPU and read asynchronously; null when this compositor can't. */
        default YuvReadback yuvReadback() {
            return yuvReadback(false);
        }

        /** The same, as NV12 when {@code nv12} (Y then Cb Cr interleaved: what the hardware encoders take). */
        default YuvReadback yuvReadback(boolean nv12) {
            return null;
        }

        /** Drawing the canvas straight into encoder buffers (zero copy); null when this compositor can't. */
        default SurfaceTarget surfaceTarget() {
            return null;
        }
    }

    /**
     * Frames the GPU may still be drawing into encoder buffers while the loop starts the next one (zero copy). More than one
     * keeps the GPU busy while the CPU waits on the oldest fence; LibavVideoEncoder's surface slots must be larger than this
     * plus the frames queued at the encoder.
     */
    private static final int ZERO_COPY_FRAMES_IN_FLIGHT = 2;

    /** A canvas above this (8K) isn't read back just to be looked at. */
    private static final long MAX_SHOWN_PIXELS = 7680L * 4320L;

    /** The canvas converted to NV12 and written into an encoder buffer on the GPU, see GlYuv.SurfaceWriter. */
    public interface SurfaceTarget {
        /** Starts writing the finished canvas into {@code surface} (LibavVideoEncoder.Surface.target); returns a fence for {@link #await}. */
        long render(long surface);

        /** Waits until the GPU has finished the frame of {@code fence} (then the encoder may read it). */
        void await(long fence);
    }

    /**
     * The finished canvas as yuv420p (BT.709 limited range, top row first), ready for the encoder as it is. Two frames can be in
     * flight: {@link #submit} after drawing a frame, {@link #collect} to take the OLDEST one out.
     */
    public interface YuvReadback {
        int frameBytes();

        int pending();

        void submit();

        void collect(ByteBuffer out);
    }

    private static void writeEncoded(OpenGLFrameIO.VideoEncoder encoder, ByteBuffer frame, int frameIndex) throws IOException {
        try {
            encoder.writeFrame(frame, frame.capacity());
        } catch (IOException e) {
            // The pipe closing means the encoder died; its own stderr says why.
            String detail = encoder.errorTail();
            throw new IOException("Encoder stopped accepting frames at frame " + frameIndex
                    + (detail.isEmpty() ? "" : ":\n" + detail), e);
        }
    }

    /** Draws one clip's DrawCommand into whatever the compositor is pointed at; true if something was drawn. */
    public interface ClipDrawer {
        boolean draw(OpenGLEdit.DrawCommand command, float outputTimeSeconds);
    }

    /**
     * Composites one output frame: clears the canvas, then draws every FrameLayer in EXACT order.
     * Shared by the export and the live preview worker, so both use the same layering, transition
     * and blur rules and can't drift apart. {@code blurScale} converts the blur sigma, which
     * OpenGLEdit computes in full-canvas pixels, to the target's pixels (1 for export; preview
     * renders into a smaller target than the project canvas).
     */
    public static void drawFrameLayers(Compositor compositor, List<OpenGLEdit.FrameLayer> layers,
                                       float outputTimeSeconds, float blurScale, ClipDrawer drawer) {
        compositor.beginFrame();
        // Whether anything has been drawn yet: a clip with nothing below it is drawn normally whatever its blend mode
        // (blending with the empty black canvas would only turn Multiply / Overlay clips black; same rule as iOS).
        boolean backdrop = false;
        // A clip with an effect of its own is drawn into a layer of its own; inside it a clip's blend mode waits for the end.
        boolean inGroup = false;
        boolean backdropBeforeGroup = false;
        OpenGLEdit.EffectCommand groupFx = null;
        int groupBlend = 0;

        // Draw in EXACT layer order: it is the track stacking order, and plain,
        // blurred and transitioning layers must interleave correctly rather than
        // be grouped into separate passes (see OpenGLEdit.computeFrameForTimestamp).
        for (OpenGLEdit.FrameLayer layer : layers) {
            if (layer.fill != null) {
                compositor.fill(layer.fill);
                backdrop = true;
                continue;
            }
            if (layer.beginClipEffect != null) {
                compositor.beginClipGroup();
                inGroup = true;
                backdropBeforeGroup = backdrop;
                groupFx = layer.beginClipEffect;
                groupBlend = layer.groupBlendMode;
                backdrop = false; // inside, nothing is "below" the clip: the layer starts empty
                continue;
            }
            if (layer.endClipEffect) {
                if (inGroup) {
                    compositor.endClipGroup(groupFx, outputTimeSeconds, groupBlend, backdropBeforeGroup);
                    backdrop = true;
                    inGroup = false;
                    groupFx = null;
                }
                continue;
            }
            if (layer.simpleDraw != null) {
                OpenGLEdit.DrawCommand cmd = layer.simpleDraw;
                boolean streak = cmd.post != null;
                int blendMode = inGroup ? 0 : cmd.blendMode;
                if (blendMode != 0 && backdrop) {
                    // Blended: the finished clip (streak look and blur included) is built in a scratch canvas, then mixed
                    // with the main canvas by the mode. Slots: 0 = the clip, 1 = streak result, 2 = blur result.
                    compositor.beginOffscreen(0);
                    boolean drew = drawer.draw(cmd, outputTimeSeconds);
                    compositor.endOffscreen();
                    if (drew) {
                        int slot = 0;
                        if (streak) { compositor.streak(0, 1, cmd.post); slot = 1; }
                        if (cmd.blurSigmaPixels > 0f) {
                            int temp = slot == 0 ? 1 : 0;
                            compositor.blurToSlot(slot, temp, 2, cmd.blurSigmaPixels * blurScale);
                            slot = 2;
                        }
                        compositor.blendOntoMain(slot, slot == 0 ? 1 : 0, blendMode);
                    }
                    continue;
                }
                if (streak || cmd.blurSigmaPixels > 0f) {
                    // The clip goes into a scratch canvas first. Its streak look (edge fill / slide /
                    // squeeze / motion blur) then runs on that canvas; in-animation blur, if any, comes
                    // last (blurred horizontally then vertically, the vertical pass composites straight
                    // onto the main canvas). Same order as iOS's streakStack.
                    compositor.beginOffscreen(0);
                    boolean drew = drawer.draw(cmd, outputTimeSeconds);
                    compositor.endOffscreen();
                    backdrop |= drew;
                    if (drew) {
                        if (!streak) {
                            compositor.blurOntoMain(0, 1, cmd.blurSigmaPixels * blurScale);
                        } else if (cmd.blurSigmaPixels > 0f) {
                            compositor.streak(0, 1, cmd.post);
                            compositor.blurOntoMain(1, 0, cmd.blurSigmaPixels * blurScale);
                        } else {
                            compositor.streak(0, -1, cmd.post);
                        }
                    }
                } else {
                    backdrop |= drawer.draw(cmd, outputTimeSeconds);
                }
                continue;
            }
            if (layer.effect != null) {
                compositor.applyEffect(layer.effect);
                continue;
            }
            // Transition: each side is rendered to its own full-canvas transparent
            // layer, then those two layers - NOT the raw clip textures - are blended.
            // That is what makes it match FFmpeg's xfade. A side that fails to open
            // is simply left transparent (reported once by the drawer).
            OpenGLEdit.TransitionCommand transition = layer.transition;
            compositor.beginOffscreen(0);
            drawer.draw(transition.clipACommand, outputTimeSeconds);
            if (transition.clipAEffect != null) {
                compositor.applyEffectToSlot(0, transition.clipAEffect); // the outgoing clip's own effect filters its side only
            }
            compositor.beginOffscreen(1);
            drawer.draw(transition.clipBCommand, outputTimeSeconds);
            if (transition.clipBEffect != null) {
                compositor.applyEffectToSlot(1, transition.clipBEffect);
            }
            compositor.endOffscreen();
            int mode = transition.blendMode();
            if (mode != 0 && backdrop) {
                if (transition.mask != null) compositor.blendMaskToSlot(0, 1, transition.mask, 2);
                else compositor.blendTransitionToSlot(0, 1, transition.progress, transition.style, 2);
                compositor.blendOntoMain(2, 0, mode);
            } else if (transition.mask != null) {
                compositor.blendMask(0, 1, transition.mask);
            } else {
                compositor.blendTransition(0, 1, transition.progress, transition.style);
            }
            backdrop = true;
        }
    }

    public interface Listener {
        void onLog(String message);

        /** frameIndex counts from 0; totalFrames is the whole export. */
        void onProgress(int frameIndex, int totalFrames);

        /** Asked once per frame: should the finished canvas be handed to {@link #onFrame}? */
        default boolean wantsFrame() { return false; }

        /** The canvas as it goes to the encoder: RGBA, bottom row first, only valid during this call. */
        default void onFrame(ByteBuffer rgba, int width, int height) {}
    }

    /** True when the export should stop at the next frame boundary. */
    public interface CancelSignal {
        boolean isCancelled();

        CancelSignal NEVER = () -> false;

        static CancelSignal fileExists(Path flagFile) {
            return () -> Files.exists(flagFile);
        }
    }

    private static final class VideoLayer {
        final OpenGLFrameIO.ClipFrameSource source;
        final Layer layer;
        boolean uploadedOnce = false;
        /**
         * Seconds added to the clip's source time before it is handed to the decoder: 0 for a normal file and for a per-export reversed
         * intermediate (which starts at the clip's own trim), the copy's start offset for a project's cached whole-file reversed copy
         * (see {@link ReverseMap#copyTime}).
         */
        double timeOffset = 0.0;

        VideoLayer(OpenGLFrameIO.ClipFrameSource source, Layer layer) {
            this.source = source;
            this.layer = layer;
        }
    }

    private static final class ImageLayer {
        final Layer layer;
        ByteBuffer pixelsUntilUploaded;

        ImageLayer(Layer layer, ByteBuffer pixels) {
            this.layer = layer;
            this.pixelsUntilUploaded = pixels;
        }
    }

    /**
     * Renders the whole timeline into {@code outputPath} (video only).
     *
     * @param reversedClipPaths clip -> pre-reversed intermediate to decode instead of
     *                          the clip's own file. Identity-keyed (Clip has no equals).
     *                          Never null; pass an empty map if there are none.
     * @return true if every frame was written, false if it stopped early because of
     *         {@code cancel}. Real failures throw.
     */
    public static boolean export(Timeline timeline, OpenGLEdit edit, ProjectData projectData,
                                 Compositor compositor, int width, int height, int frameRate,
                                 boolean stretchToFull, Map<Clip, String> reversedClipPaths,
                                 String ffmpegPath, String encoderArgs, String outputPath,
                                 CancelSignal cancel, Listener listener) throws IOException, InterruptedException {
        float timelineDuration = timeline != null ? timeline.duration : 0f;
        int totalFrames = (int) Math.max(1, Math.ceil(timelineDuration * frameRate - 1e-6));
        log(listener, "Compositing " + totalFrames + " frames");

        Map<Clip, VideoLayer> videoLayers = new IdentityHashMap<>();
        Map<Clip, ImageLayer> imageLayers = new IdentityHashMap<>();
        Set<Clip> reported = Collections.newSetFromMap(new IdentityHashMap<>());
        ClipRenderer renderer = new ClipRenderer(compositor, projectData, ffmpegPath, frameRate, width,
                reversedClipPaths, videoLayers, imageLayers, reported, listener);

        prepareClipAnimations(timeline, listener);

        // Where the canvas goes, best first (each falls back to the next):
        //  1. read back as NV12 on the GPU into the in-process hardware encoder (no ffmpeg process, no pipe);
        //  2. read back as yuv420p (or RGBA) into an ffmpeg process through a pipe (software encoders: libx264).
        // macOS and Windows (NVENC, see WinVideo), on by default (DOUBLECLIPS_ZEROCOPY_ENCODE=0 turns it off): drawn straight into VideoToolbox buffers the encoder
        // takes as they are, like the mobile apps. It used to be opt-in because it stalled now and then: every frame re-pointed the
        // same two GL textures at the next IOSurface while the GPU was still drawing into the previous one. GlYuv.SurfaceWriter
        // now keeps one set of textures per surface of the encoder's pool and binds each surface once.
        YuvReadback yuv = null;
        SurfaceTarget target = null;
        LibavVideoEncoder inProcess = null;
        if (GpuFrames.available() && !"0".equals(System.getenv("DOUBLECLIPS_ZEROCOPY_ENCODE"))) {
            inProcess = LibavVideoEncoder.open(outputPath, width, height, frameRate, encoderArgs, true);
            if (inProcess != null) {
                target = compositor.surfaceTarget();
                boolean usable = target != null;
                if (usable) {
                    try {
                        // The pool's buffers must be surfaces the GPU can draw into: draw one frame into the first (the same
                        // check every frame will pass through), so a driver that refuses shows up here and the export falls back.
                        LibavVideoEncoder.Surface trial = inProcess.nextSurface();
                        try {
                            target.await(target.render(trial.target));
                        } finally {
                            inProcess.discard(trial);
                        }
                    } catch (IOException | RuntimeException e) {
                        log(listener, "Zero-copy encoding unavailable: " + e.getMessage());
                        usable = false;
                    }
                }
                if (!usable) {
                    inProcess.abort();
                    inProcess = null;
                    target = null;
                }
            }
        }
        if (inProcess == null) {
            YuvReadback nv12 = compositor.yuvReadback(true);
            if (nv12 != null) {
                inProcess = LibavVideoEncoder.open(outputPath, width, height, frameRate, encoderArgs, false);
                if (inProcess != null) yuv = nv12;
            }
        }
        if (inProcess == null) yuv = compositor.yuvReadback(false);
        OpenGLFrameIO.VideoSink encoder = inProcess != null ? inProcess
                : new OpenGLFrameIO.VideoEncoder(ffmpegPath, width, height, frameRate, encoderArgs, outputPath, yuv != null);
        // Frames go to the encoder on a thread of its own (startAsync): the loop draws the next frame meanwhile.
        encoder.startAsync(yuv != null ? yuv.frameBytes() : width * height * 4, 3);
        log(listener, target != null ? "Canvas drawn straight into the encoder's buffers (zero copy)"
                : yuv != null ? "Canvas read back as YUV on the GPU" + (inProcess != null ? " (NV12, in-process encoder)" : "")
                : "Canvas read back as RGBA");
        java.util.ArrayDeque<Object[]> inFlight = new java.util.ArrayDeque<>();   // zero copy: {surface, fence} the GPU is still drawing
        int written = 0;
        // Where the time goes (logged every few seconds): waiting for decoded frames, drawing, waiting for the GPU readback,
        // writing to the encoder (a slow encoder shows up here, the pipe blocks when it is behind).
        long tFrame = 0, tDraw = 0, tRead = 0, tWrite = 0, reportAt = System.nanoTime() + 5_000_000_000L;
        long waitBase = LibavFrameSource.WAIT_NANOS.get();
        long openBase = OpenGLFrameIO.ClipFrameSource.OPEN_NANOS.get();
        int reportFrames = 0;

        ByteBuffer shown = null;        // the frame the export window shows
        int frameIndex = 0;
        int lookFrame = 0;
        java.util.ArrayDeque<List<OpenGLEdit.FrameLayer>> ahead = new java.util.ArrayDeque<>();
        boolean completed = false;
        try {
            for (; frameIndex < totalFrames; frameIndex++) {
                if (cancel.isCancelled()) {
                    log(listener, "Export cancelled");
                    break;
                }

                long t0 = System.nanoTime();
                float outputTimeSeconds = (float) (frameIndex / (double) frameRate);
                // The frames up to a second ahead are worked out now (once: the current frame's comes from the same queue), so a
                // video clip that is about to start is opened in the background and has its first frames decoded when it does.
                int lead = Math.max(1, frameRate);
                for (; lookFrame < totalFrames && lookFrame <= frameIndex + lead; lookFrame++) {
                    List<OpenGLEdit.FrameLayer> future = edit.computeFrameForTimestamp(
                            timeline, (float) (lookFrame / (double) frameRate), width, height, stretchToFull);
                    ahead.add(future);
                    renderer.preOpen(future);
                }
                List<OpenGLEdit.FrameLayer> layers = ahead.poll();
                if (layers == null) layers = edit.computeFrameForTimestamp(timeline, outputTimeSeconds, width, height, stretchToFull);

                // Release layers whose clip is no longer active. Clips don't recur
                // within a track, so once inactive they are done for good. Both sides
                // of a transition count as active.
                Set<Clip> stillActive = Collections.newSetFromMap(new IdentityHashMap<>());
                for (OpenGLEdit.FrameLayer layer : layers) {
                    if (layer.simpleDraw != null) {
                        stillActive.add(layer.simpleDraw.clip);
                    } else if (layer.transition != null) {
                        stillActive.add(layer.transition.clipACommand.clip);
                        stillActive.add(layer.transition.clipBCommand.clip);
                    }
                }
                releaseInactive(videoLayers, stillActive, compositor);
                releaseInactiveImages(imageLayers, stillActive, compositor);
                renderer.releaseInactiveUnits(stillActive);

                drawFrameLayers(compositor, layers, outputTimeSeconds, 1f, renderer::render);
                if (listener != null && (long) width * height <= MAX_SHOWN_PIXELS && listener.wantsFrame()) {
                    if (shown == null) shown = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
                    compositor.readFrame(shown);
                    shown.rewind();
                    listener.onFrame(shown, width, height);
                }
                long t1 = System.nanoTime();
                long readNanos = 0, encoderWaitNanos = 0;

                if (target != null) {
                    long a = System.nanoTime();
                    LibavVideoEncoder.Surface surface = inProcess.nextSurface();   // waits only when the encoder is behind
                    long b = System.nanoTime();
                    inFlight.add(new Object[]{surface, target.render(surface.target)});
                    encoderWaitNanos = b - a;
                    if (inFlight.size() > ZERO_COPY_FRAMES_IN_FLIGHT) {
                        Object[] oldest = inFlight.poll();
                        long c = System.nanoTime();
                        target.await((Long) oldest[1]);                         // waits only when the GPU is behind
                        readNanos = System.nanoTime() - c;
                        inProcess.submitSurface((LibavVideoEncoder.Surface) oldest[0]);
                        written++;
                    }
                } else if (yuv != null) {
                    yuv.submit();
                    if (yuv.pending() > 1) {
                        long a = System.nanoTime();
                        ByteBuffer frame = encoder.acquire();       // waits only when the encoder is behind
                        long b = System.nanoTime();
                        yuv.collect(frame);                         // waits only when the GPU is behind
                        encoderWaitNanos = b - a;
                        readNanos = System.nanoTime() - b;
                        encoder.submit(frame);
                        written++;
                    }
                } else {
                    long a = System.nanoTime();
                    ByteBuffer frame = encoder.acquire();
                    long b = System.nanoTime();
                    compositor.readFrame(frame);
                    encoderWaitNanos = b - a;
                    readNanos = System.nanoTime() - b;
                    encoder.submit(frame);
                    written++;
                }
                long t3 = System.nanoTime();
                long t2 = t1 + readNanos;
                tDraw += t1 - t0;
                tRead += readNanos;
                tWrite += encoderWaitNanos;
                tFrame += t3 - t0;
                reportFrames++;
                if (t3 >= reportAt && reportFrames > 0) {
                    long wait = LibavFrameSource.WAIT_NANOS.get() - waitBase;
                    long open = OpenGLFrameIO.ClipFrameSource.OPEN_NANOS.get() - openBase;
                    double ms = 1e6 * reportFrames;
                    log(listener, String.format(Locale.US,
                            "timing per frame: %.2f ms total (%.0f fps) = opening clips %.2f + decode wait %.2f + draw %.2f + GPU readback %.2f + waiting for the encoder %.2f; %s",
                            tFrame / ms, 1e9 * reportFrames / tFrame, open / ms, wait / ms, (tDraw - wait - open) / ms, tRead / ms, tWrite / ms,
                            GpuProfile.window()));
                    tFrame = tDraw = tRead = tWrite = 0;
                    reportFrames = 0;
                    waitBase = LibavFrameSource.WAIT_NANOS.get();
                    openBase = OpenGLFrameIO.ClipFrameSource.OPEN_NANOS.get();
                    reportAt = t3 + 5_000_000_000L;
                }

                if (listener != null) {
                    if (frameIndex % 5 == 0) listener.onProgress(frameIndex, totalFrames);
                    if (frameIndex % 30 == 0 && frameIndex > 0) {
                        log(listener, String.format(Locale.US, "frame %d/%d (t=%.2fs)", frameIndex, totalFrames, outputTimeSeconds));
                    }
                }
            }
            // The frames still on their way back from the GPU.
            while (target != null && !inFlight.isEmpty()) {
                Object[] oldest = inFlight.poll();
                target.await((Long) oldest[1]);
                inProcess.submitSurface((LibavVideoEncoder.Surface) oldest[0]);
                written++;
            }
            while (yuv != null && yuv.pending() > 0) {
                ByteBuffer frame = encoder.acquire();
                yuv.collect(frame);
                encoder.submit(frame);
                written++;
            }
            completed = frameIndex >= totalFrames;
            if (listener != null) listener.onProgress(frameIndex, totalFrames);
            log(listener, "Timeline export " + (completed ? "finished" : "stopped") + ", " + frameIndex + " frames -> " + outputPath);
        } catch (IOException | RuntimeException e) {
            for (Object[] item; (item = inFlight.poll()) != null; ) {
                target.await((Long) item[1]);
                inProcess.discard((LibavVideoEncoder.Surface) item[0]);
            }
            encoder.abort();
            throw e;
        } finally {
            for (VideoLayer v : videoLayers.values()) {
                v.source.close();
                compositor.destroyLayer(v.layer);
            }
            for (ImageLayer i : imageLayers.values()) compositor.destroyLayer(i.layer);
            renderer.releaseAllUnits();
            renderer.closePreOpened();
        }

        if (completed) {
            encoder.finish(); // throws with ffmpeg's own error text if the file wasn't written properly
        } else {
            encoder.abort();
        }
        return completed;
    }

    /**
     * Opens (if needed), advances (video only) and draws one clip's DrawCommand into
     * whatever the compositor is currently pointed at - the main canvas for a plain
     * draw, a scratch canvas for one side of a transition or a blur. The same rules as
     * Android's OpenGLEditNative.renderDrawCommand: a clip that can't be opened, or never
     * yields a frame, is reported once and skipped.
     */
    private static final class ClipRenderer {
        private final Compositor compositor;
        private final ProjectData projectData;
        private final String ffmpegPath;
        private final int frameRate;
        private final int canvasWidth;
        private final Map<Clip, String> reversedClipPaths;
        private final Map<Clip, VideoLayer> videoLayers;
        private final Map<Clip, ImageLayer> imageLayers;
        /** The style key each text clip was last drawn with (a text formula makes it change). */
        private final Map<Clip, String> textKeys = new IdentityHashMap<>();
        private final Set<Clip> reported;
        private final Listener listener;
        /** Animated text: one texture per unit of each text clip, kept while the clip is on screen. */
        private final Map<Clip, Map<String, ImageLayer>> unitLayers = new IdentityHashMap<>();

        /** Frees the unit textures of clips that are no longer active (they never come back). */
        void releaseInactiveUnits(Set<Clip> stillActive) {
            Iterator<Map.Entry<Clip, Map<String, ImageLayer>>> it = unitLayers.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Clip, Map<String, ImageLayer>> entry = it.next();
                if (stillActive.contains(entry.getKey())) continue;
                for (ImageLayer l : entry.getValue().values()) compositor.destroyLayer(l.layer);
                it.remove();
            }
        }

        void releaseAllUnits() {
            for (Map<String, ImageLayer> m : unitLayers.values()) for (ImageLayer l : m.values()) compositor.destroyLayer(l.layer);
            unitLayers.clear();
        }

        // ---- opening video clips before they start ------------------------------------------------------

        /** A clip opened in the background: its source (decoding ahead already) and the time offset it was opened with. */
        private static final class Opened {
            final OpenGLFrameIO.ClipFrameSource source;
            final double timeOffset;

            Opened(OpenGLFrameIO.ClipFrameSource source, double timeOffset) {
                this.source = source;
                this.timeOffset = timeOffset;
            }
        }

        private final Map<Clip, java.util.concurrent.Future<Opened>> preOpened = new IdentityHashMap<>();
        private final Set<Clip> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private java.util.concurrent.ExecutorService openPool;

        /**
         * Looks at a frame that is coming: a video clip seen there for the first time is opened now, on a background thread, with
         * EXACTLY what render() would open it with at that frame (its first frame: frames are looked at in order), and starts
         * decoding. render() then takes it instead of opening the file itself; if anything went wrong it opens it as before.
         */
        void preOpen(List<OpenGLEdit.FrameLayer> layers) {
            for (OpenGLEdit.FrameLayer layer : layers) {
                if (layer.simpleDraw != null) plan(layer.simpleDraw);
                else if (layer.transition != null) {
                    plan(layer.transition.clipACommand);
                    plan(layer.transition.clipBCommand);
                }
            }
            if ("0".equals(System.getenv("DOUBLECLIPS_PREOPEN"))) return;
            for (OpenGLEdit.FrameLayer layer : layers) {
                if (layer.simpleDraw != null) preOpen(layer.simpleDraw);
                else if (layer.transition != null) {
                    preOpen(layer.transition.clipACommand);
                    preOpen(layer.transition.clipBCommand);
                }
            }
        }

        /** The source times of a clip's coming frames; its decoder is told them, so it decodes those and skips the rest. */
        private final class Plan {
            private final List<Double> waiting = new java.util.ArrayList<>();
            private OpenGLFrameIO.ClipFrameSource source;
            private double offset;

            synchronized void add(double localTime) {
                if (source == null) waiting.add(localTime);
                else tell(localTime);
            }

            /** The clip was opened (on whatever thread); must come before its first frame is decoded. */
            synchronized void attach(OpenGLFrameIO.ClipFrameSource opened, double timeOffset) {
                source = opened;
                offset = timeOffset;
                source.usePlan(frameRate);
                for (double t : waiting) tell(t);
                waiting.clear();
            }

            private void tell(double localTime) {
                source.planTime(decodeTime(source, localTime + offset));
            }
        }

        private final Map<Clip, Plan> plans = new IdentityHashMap<>();      // GL thread only

        private void plan(OpenGLEdit.DrawCommand cmd) {
            if (cmd.clip.type == ClipType.VIDEO) plans.computeIfAbsent(cmd.clip, c -> new Plan()).add(cmd.localSourceTimeSeconds);
        }

        /** What a decoder that {@code keepsPrevious} is asked for: optical flow reads the frame AFTER the one the time falls in. */
        private static double decodeTime(OpenGLFrameIO.ClipFrameSource source, double localTime) {
            double t = Math.max(0.0, localTime);
            return source.readsAhead() ? t + 1.0 / source.getSourceFps() : t;
        }

        private void preOpen(OpenGLEdit.DrawCommand cmd) {
            Clip clip = cmd.clip;
            if (clip.type != ClipType.VIDEO || !seen.add(clip) || videoLayers.containsKey(clip)) return;
            // Decided here, on the GL thread (it may set optical flow up).
            boolean keepPrevious = (clip.hasOpticalFlow() || clip.hasMotionBlur()) && compositor.supportsOpticalFlow();
            float localTime = cmd.localSourceTimeSeconds;
            final Plan plan = plans.get(clip);
            if (openPool == null) {
                openPool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                    Thread t = new Thread(r, "clip-pre-open");
                    t.setDaemon(true);
                    return t;
                });
            }
            preOpened.put(clip, openPool.submit(() -> {
                String override = reversedClipPaths.get(clip);
                String path = override != null ? override : sourcePathFor(clip, projectData);
                double timeOffset = 0.0;
                if (override != null && ReverseMap.isCacheName(new File(override).getName())) {
                    double copyLength = ReverseCopies.videoLength(ffmpegPath, override);
                    if (copyLength > 0) timeOffset = ReverseMap.copyTime(copyLength, clip.originalDuration, clip.endClipTrim, 0.0);
                }
                String mask = override != null ? null : clip.getCutoutMaskPath(projectData);
                int[] size = FrameFill.decodeSize(clip);
                OpenGLFrameIO.ClipFrameSource source = new OpenGLFrameIO.ClipFrameSource(
                        ffmpegPath, path, mask, size[0], size[1], Math.max(0.0, localTime + timeOffset), frameRate, false, false);
                if (keepPrevious) source.keepPrevious();
                source.setReadsAhead(keepPrevious && clip.hasOpticalFlow());
                if (plan != null) plan.attach(source, timeOffset);
                source.prime();
                return new Opened(source, timeOffset);
            }));
        }

        /** The clip opened in the background, or null (none, or it failed: then render() opens it itself). */
        private Opened takePreOpened(Clip clip) {
            java.util.concurrent.Future<Opened> future = preOpened.remove(clip);
            if (future == null) return null;
            long start = System.nanoTime();
            try {
                return future.get();
            } catch (java.util.concurrent.ExecutionException e) {
                return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } finally {
                OpenGLFrameIO.ClipFrameSource.OPEN_NANOS.addAndGet(System.nanoTime() - start);
            }
        }

        /** The end of the export: whatever was opened ahead and never used is closed. */
        void closePreOpened() {
            if (openPool != null) openPool.shutdown();
            for (java.util.concurrent.Future<Opened> future : preOpened.values()) {
                try {
                    Opened o = future.get(10, java.util.concurrent.TimeUnit.SECONDS);
                    if (o != null) o.source.close();
                } catch (Exception ignored) {
                    // never opened, or still stuck opening: nothing to close here
                }
            }
            preOpened.clear();
        }

        ClipRenderer(Compositor compositor, ProjectData projectData, String ffmpegPath, int frameRate, int canvasWidth,
                     Map<Clip, String> reversedClipPaths, Map<Clip, VideoLayer> videoLayers,
                     Map<Clip, ImageLayer> imageLayers, Set<Clip> reported, Listener listener) {
            this.compositor = compositor;
            this.projectData = projectData;
            this.ffmpegPath = ffmpegPath;
            this.frameRate = frameRate;
            this.canvasWidth = canvasWidth;
            this.reversedClipPaths = reversedClipPaths;
            this.videoLayers = videoLayers;
            this.imageLayers = imageLayers;
            this.reported = reported;
            this.listener = listener;
        }

        private static final class AnimatedState {
            AnimatedImage image;
            Layer layer;
            int lastIndex = -1;
        }
        private final Map<Clip, AnimatedState> animatedLayers = new java.util.IdentityHashMap<>();
        private final java.util.Set<Clip> notAnimated = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        /** The decoded animation of an image clip, or null when the file is a plain still (or can't be decoded as an animation). */
        private AnimatedState animatedFor(Clip clip) {
            if (notAnimated.contains(clip)) return null;
            AnimatedState state = animatedLayers.get(clip);
            if (state != null) return state;
            String path = clip.getCutoutAwarePath(projectData);
            if (!AnimatedImage.isAnimated(path)) { notAnimated.add(clip); return null; }
            try {
                int[] size = FrameFill.decodeSize(clip);
                AnimatedImage image = AnimatedImage.load(ffmpegPath, path, size[0], size[1]);
                state = new AnimatedState();
                state.image = image;
                state.layer = compositor.createLayer(image.width, image.height);
                animatedLayers.put(clip, state);
                return state;
            } catch (IOException | RuntimeException e) {
                notAnimated.add(clip);
                log(listener, "Could not play an animated image, using its first frame: " + e.getMessage());
                return null;
            }
        }

        private com.vanvatcorporation.doubleclips.scene3d.Scene3dSource scenes;
        private final Map<Clip, Layer> sceneLayers = new java.util.IdentityHashMap<>();
        private ByteBuffer scenePixels;

        /** Returns true if something was actually drawn. */
        boolean render(OpenGLEdit.DrawCommand cmd, float outputTimeSeconds) {
            Clip clip = cmd.clip;

            if (clip.type == ClipType.IMAGE) {
                // An animated image (GIF / APNG / animated WebP) plays by time, looping; the still path below is the fallback.
                AnimatedState animated = animatedFor(clip);
                if (animated != null && animated.image != null) {
                    double local = outputTimeSeconds - clip.startTime;
                    try { local = clip.timeMap().sourceOffset(Math.max(0, local)); } catch (RuntimeException ignored) { }
                    int index = animated.image.indexAt(local);
                    ByteBuffer upload = index == animated.lastIndex ? null : animated.image.frame(index);
                    animated.lastIndex = index;
                    compositor.draw(animated.layer, upload, cmd);
                    return true;
                }
                ImageLayer image = imageLayers.get(clip);
                if (image == null) {
                    try {
                        String path = clip.getCutoutAwarePath(projectData);
                        int[] size = FrameFill.decodeSize(clip);
                        ByteBuffer pixels = OpenGLFrameIO.decodeImageRgba(ffmpegPath, path, size[0], size[1]);
                        image = new ImageLayer(compositor.createLayer(size[0], size[1]), pixels);
                        imageLayers.put(clip, image);
                    } catch (IOException | RuntimeException e) {
                        if (reported.add(clip)) {
                            log(listener, "Could not open an image clip, it will be missing from this export: " + e.getMessage());
                        }
                        return false;
                    }
                }
                ByteBuffer upload = image.pixelsUntilUploaded;
                image.pixelsUntilUploaded = null;
                compositor.draw(image.layer, upload, cmd);
                return true;
            }

            if (clip.type == ClipType.TEXT && cmd.textUnitMode != null && cmd.textUnitIndex >= 0) {
                // One unit of an animated text (see OpenGLEdit.buildTextUnitCommands), rasterised once per unit.
                Map<String, ImageLayer> perUnit = unitLayers.computeIfAbsent(clip, c -> new HashMap<>());
                String unitKey = cmd.textUnitMode + cmd.textUnitIndex; // a clip's In, Out and Loop may split its text differently
                ImageLayer unit = perUnit.get(unitKey);
                if (unit == null) {
                    try {
                        TextLayoutEngine.Bitmap bitmap = TextLayoutEngine.renderUnit(
                                TextStyle.of(clip, canvasWidth, TextStyle.fontsDirOf(projectData)), cmd.textUnitMode, cmd.textUnitIndex, 1f);
                        unit = new ImageLayer(compositor.createLayer(bitmap.width, bitmap.height), bitmap.rgba);
                        perUnit.put(unitKey, unit);
                    } catch (RuntimeException e) {
                        if (reported.add(clip)) {
                            log(listener, "Could not draw an animated text clip, it will be missing from this export: " + e);
                        }
                        return false;
                    }
                }
                ByteBuffer upload = unit.pixelsUntilUploaded;
                unit.pixelsUntilUploaded = null;
                compositor.draw(unit.layer, upload, cmd);
                return true;
            }

            if (clip.type == ClipType.TEXT) {
                // Rasterised once at full canvas resolution (the text doesn't change during an export).
                ImageLayer text = imageLayers.get(clip);
                // A text formula (Advanced editing) changes the text from frame to frame: draw it again when it changed.
                TextStyle shownStyle = TextStyle.of(clip, canvasWidth, TextStyle.fontsDirOf(projectData), outputTimeSeconds);
                if (text != null && clip.formulas != null && !shownStyle.key().equals(textKeys.get(clip))) {
                    compositor.destroyLayer(text.layer);
                    imageLayers.remove(clip);
                    text = null;
                }
                if (text == null) {
                    try {
                        TextLayoutEngine.Bitmap bitmap = TextLayoutEngine.render(shownStyle, 1f);
                        textKeys.put(clip, shownStyle.key());
                        text = new ImageLayer(compositor.createLayer(bitmap.width, bitmap.height), bitmap.rgba);
                        imageLayers.put(clip, text);
                    } catch (RuntimeException e) {
                        if (reported.add(clip)) {
                            log(listener, "Could not draw a text clip, it will be missing from this export: " + e);
                        }
                        return false;
                    }
                }
                ByteBuffer upload = text.pixelsUntilUploaded;
                text.pixelsUntilUploaded = null;
                compositor.draw(text.layer, upload, cmd);
                return true;
            }

            if (clip.type == ClipType.SCENE_3D) {
                if (scenes == null) scenes = com.vanvatcorporation.doubleclips.scene3d.Scenes.source(projectData.getProjectPath(), m -> log(listener, m));
                int w = Math.max(2, clip.width), h = Math.max(2, clip.height);
                Layer layer = sceneLayers.get(clip);
                boolean fresh = layer == null;
                if (fresh) sceneLayers.put(clip, layer = compositor.createLayer(w, h));
                if (fresh || !scenes.still(scenes.scene(clip.sceneConfig))) {
                    byte[] rgba = scenes.render(clip.sceneConfig, cmd.localSourceTimeSeconds, w, h);
                    if (scenePixels == null || scenePixels.capacity() < rgba.length) scenePixels = ByteBuffer.allocateDirect(rgba.length);
                    scenePixels.clear();
                    scenePixels.put(rgba).flip();
                    compositor.draw(layer, scenePixels, cmd);
                } else compositor.draw(layer, null, cmd);
                return true;
            }

            if (clip.type != ClipType.VIDEO) return false; // see OpenGLEdit.getUnsupportedFeatures()

            VideoLayer video = videoLayers.get(clip);
            if (video == null) {
                Opened opened = takePreOpened(clip);
                if (opened != null) {
                    try {
                        video = new VideoLayer(opened.source, compositor.createLayer(opened.source.getWidth(), opened.source.getHeight()));
                        video.timeOffset = opened.timeOffset;
                        videoLayers.put(clip, video);
                    } catch (RuntimeException e) {
                        opened.source.close();
                        video = null;
                    }
                }
            }
            if (video == null) {
                String override = reversedClipPaths.get(clip);
                String path = override != null ? override : sourcePathFor(clip, projectData);
                double timeOffset = 0.0;
                if (override != null && ReverseMap.isCacheName(new File(override).getName())) {
                    double copyLength = ReverseCopies.videoLength(ffmpegPath, override);
                    if (copyLength > 0) timeOffset = ReverseMap.copyTime(copyLength, clip.originalDuration, clip.endClipTrim, 0.0);
                }
                try {
                    // Remove Background: the mask video is joined to the picture while decoding (not for a reversed copy)
                    String mask = override != null ? null : clip.getCutoutMaskPath(projectData);
                    int[] size = FrameFill.decodeSize(clip);
                    OpenGLFrameIO.ClipFrameSource source = new OpenGLFrameIO.ClipFrameSource(
                            ffmpegPath, path, mask, size[0], size[1], Math.max(0.0, cmd.localSourceTimeSeconds + timeOffset), frameRate, false, false);
                    if ((clip.hasOpticalFlow() || clip.hasMotionBlur()) && compositor.supportsOpticalFlow()) {
                        source.keepPrevious(); // optical flow draws between this frame and the one before, motion blur smears along the motion since it
                    }
                    source.setReadsAhead(clip.hasOpticalFlow() && source.hasKeptPrevious());
                    Plan plan = plans.get(clip);
                    if (plan != null) plan.attach(source, timeOffset);
                    video = new VideoLayer(source, compositor.createLayer(source.getWidth(), source.getHeight()));
                    video.timeOffset = timeOffset;
                    videoLayers.put(clip, video);
                } catch (IOException | RuntimeException e) {
                    if (reported.add(clip)) {
                        log(listener, "Could not open a clip, it will be missing from this export: " + e.getMessage());
                    }
                    return false;
                }
            }

            // Optical flow: the picture between two frames, so the decode is kept one frame ahead of the time (the frame after
            // the one the time falls in) and the frame before it is kept too.
            final boolean flow = clip.hasOpticalFlow() && video.source.hasKeptPrevious() && compositor.supportsOpticalFlow();
            final double sourceFps = video.source.getSourceFps();
            final double localTime = Math.max(0.0, cmd.localSourceTimeSeconds + video.timeOffset);
            if (!video.source.advanceToTime(decodeTime(video.source, localTime))) {
                // Only when the decoder never produced a single frame. Once per clip.
                if (reported.add(clip)) {
                    String detail = video.source.errorTail();
                    log(listener, "A clip produced no frames (from output t=" + outputTimeSeconds + "s)"
                            + (detail.isEmpty() ? "" : ": " + detail));
                }
                return false;
            }

            if (flow) {
                double position = OpticalFlowMath.framePosition(localTime, sourceFps);
                long first = (long) Math.floor(position);
                long index = video.source.currentFrameIndex();
                // No frame after the last one: at the very end of the file the last frame is held (the plain path below).
                if (video.source.hasPrevious() && index == first + 1) {
                    compositor.drawInterpolated(video.layer, index, video.source.previousFrame(), video.source.frame(),
                            position - first, cmd);
                    video.uploadedOnce = false; // the layer holds a made picture, not a decoded frame
                    return true;
                }
            }

            // Motion blur without optical flow: the frame smeared along the motion since the frame before it (the first frame of a
            // clip has none, so it stays sharp).
            if (!flow && cmd.motionBlurOn && video.source.hasKeptPrevious() && video.source.hasPrevious()
                    && compositor.supportsOpticalFlow()) {
                compositor.drawMotionBlurred(video.layer, video.source.currentFrameIndex(), video.source.previousFrame(),
                        video.source.frame(), cmd);
                video.uploadedOnce = false;
                return true;
            }

            ByteBuffer upload = (video.source.frameChanged() || !video.uploadedOnce) ? video.source.frame() : null;
            video.uploadedOnce = true;
            compositor.draw(video.layer, upload, cmd);
            return true;
        }
    }

    /**
     * Loads the bundled clip animations (idempotent) and warns once per unusable animation
     * this timeline uses: an id that isn't installed, or one of the wrong direction (an "out"
     * animation in the in slot or the reverse). Such a clip exports WITHOUT that animation
     * (see OpenGLEdit.animationFor) - this makes that visible instead of silent.
     */
    private static void prepareClipAnimations(Timeline timeline, Listener listener) {
        for (String problem : ClipAnimationAssets.loadAll()) {
            log(listener, "Animation file problem - " + problem);
        }
        if (timeline == null || timeline.tracks == null) return;
        Set<String> warned = new HashSet<>();
        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;
            for (Clip clip : track.clips) {
                if (clip == null) continue;
                warnIfUnusable(clip.inAnimation, ClipAnimation.Direction.IN, warned, listener);
                warnIfUnusable(clip.outAnimation, ClipAnimation.Direction.OUT, warned, listener);
                for (AnimationClip text : new AnimationClip[]{clip.textInAnimation, clip.textOutAnimation, clip.textLoopAnimation}) {
                    if (text == null || text.type == null || SharedPackage.textAnimation(text.type) != null || !warned.add("text:" + text.type)) continue;
                    log(listener, "Text animation '" + text.type + "' is not installed - clips using it export without it");
                }
            }
        }
    }

    private static void warnIfUnusable(AnimationClip slot, ClipAnimation.Direction wanted,
                                       Set<String> warned, Listener listener) {
        if (slot == null || slot.type == null || slot.type.isEmpty() || "none".equals(slot.type)) return;
        if (!warned.add(wanted.json + ":" + slot.type)) return;
        ClipAnimation def = ClipAnimationLoader.get(slot.type);
        if (def == null) {
            log(listener, wanted.json + "-animation '" + slot.type + "' is not installed - clips using it export without it");
        } else if (def.getDirection() != wanted) {
            log(listener, "Animation '" + slot.type + "' is an " + def.getDirection().json
                    + " animation - it can't be used as an " + wanted.json + "-animation");
        }
    }

    /** Cut-out (background removed) clips decode from their cut-out file, matching FFmpegEdit. */
    static String sourcePathFor(Clip clip, ProjectData projectData) {
        return clip.getCutoutAwarePath(projectData);
    }

    private static void releaseInactive(Map<Clip, VideoLayer> layers, Set<Clip> stillActive, Compositor compositor) {
        Iterator<Map.Entry<Clip, VideoLayer>> it = layers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Clip, VideoLayer> entry = it.next();
            if (!stillActive.contains(entry.getKey())) {
                entry.getValue().source.close();
                compositor.destroyLayer(entry.getValue().layer);
                it.remove();
            }
        }
    }

    private static void releaseInactiveImages(Map<Clip, ImageLayer> layers, Set<Clip> stillActive, Compositor compositor) {
        Iterator<Map.Entry<Clip, ImageLayer>> it = layers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Clip, ImageLayer> entry = it.next();
            if (!stillActive.contains(entry.getKey())) {
                compositor.destroyLayer(entry.getValue().layer);
                it.remove();
            }
        }
    }

    private static void log(Listener listener, String message) {
        if (listener != null) listener.onLog(message);
    }
}
