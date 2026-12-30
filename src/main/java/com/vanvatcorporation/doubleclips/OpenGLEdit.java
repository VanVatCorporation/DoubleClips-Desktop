package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.AnimationClip;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipOpticalFlow;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.TransitionClip;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Desktop port of Android's OpenGLEdit, synced with the Android version that is
 * already tested end to end. Kept a 1:1 port on purpose: the only differences
 * from the Android file are the type references (EditingActivity.Timeline/
 * Track/Clip/ClipType/VideoProperties -> data.editing.*); the matrix math, the
 * pivot model, speed/reverse time mapping and keyframe sampling are identical,
 * so a project renders the same on both platforms.
 * <p>
 * Platform-agnostic half of the OpenGL export pipeline - mirrors FFmpegEdit's
 * role: walks Timeline/Track/Clip and produces platform-neutral output
 * (transform matrices + per-clip draw info) that the GL side executes
 * (Android: OpenGLEditNative; desktop: OpenGLExportWorker, a separate process).
 * No GL, no android.*, no javafx.* imports here.
 * <p>
 * SCOPE (same as Android): position / scale / rotation / pivot / opacity /
 * colour grading (hue, saturation, brightness, temperature) / speed / reverse /
 * keyframes / in- and out-animations (ClipAnimation) / transitions between
 * adjacent clips (SUPPORTED_TRANSITION_STYLES, every timing mode), for VIDEO and IMAGE
 * clips composited across tracks. Effects and 3D scenes are NOT rendered (see
 * getUnsupportedFeatures()). Text is rendered only when the platform supplies a
 * {@link TextMetrics} (desktop does: TextLayoutEngine); without one TEXT clips are skipped.
 */
public class OpenGLEdit {

    // ---- Capability flags -------------------------------------------------------
    // The single source of truth for what this renderer can't do yet. The export
    // screen asks getUnsupportedFeatures() and warns from that list, so when a
    // feature is implemented, flip its flag to true and the warning (and the
    // "use OpenGL anyway" choice) stops applying to it automatically - no UI
    // change needed. Anything unsupported is currently skipped/ignored by the
    // compositor rather than approximated.
    // Transitions supported so far - a real per-pixel crossfade/wipe/slide,
    // matching FFmpeg's xfade of the same name, via a two-pass FBO pipeline
    // (each clip rendered to its own full-canvas offscreen texture first, then
    // blended - see OpenGLEditNative.exportTimeline). Only EFFECT_TEMPLATE
    // styles in this set are honored; anything else (custom_*)
    // is flagged as unsupported by getUnsupportedFeatures below rather than
    // silently approximated or ignored. Keys must match FXCommandEmitter.FXRegistry.
    /** The filter ops of an effect's JSON ({@code "filters"}) that GlCompositor draws (one pass or a few each, see GlCompositor.runStep). */
    public static final Set<String> SUPPORTED_EFFECT_OPS = new java.util.HashSet<>(java.util.Arrays.asList(
            "blur", "colorControls", "photoEffect", "sepia", "vignette", "bloom", "pixellate", "dotScreen",
            "kaleidoscope", "twirl", "bump", "rgbShift", "tearSlices", "crossProcess", "vhs", "tile_grid"
    ));
    public static final Set<String> SUPPORTED_TRANSITION_STYLES = new java.util.HashSet<>(java.util.Arrays.asList(
            "fade", "dissolve", "wipeleft", "wiperight", "slideleft", "slideright", "slideup", "slidedown",
            "circleopen", "circleclose", "diagtl", "diagbl", "radial", "hlslice", "hrslice", "vuslice", "vdslice",
            "revealup", "fadeblack", "fadewhite", "fadegrays",
            "circlecrop", "rectcrop", "pixelize", "hblur", "distance"
    ));
    public static final boolean SUPPORTS_TRANSITIONS = true;
    public static final boolean SUPPORTS_REVERSE = true;
    public static final boolean SUPPORTS_KEYFRAMES = true;
    public static final boolean SUPPORTS_IMAGES = true;

    /**
     * Whether the platform that will RUN this renderer can draw TEXT clips (it has a text rasteriser and
     * supplies a {@link TextMetrics}). A platform flag, not a constant, because this class is shared:
     * desktop's export screen sets it before asking getUnsupportedFeatures(); Android leaves it false
     * until it has a text path of its own, and keeps warning.
     */
    public static volatile boolean textRenderingAvailable = false;

    /**
     * Measures a TEXT clip: the size {width, height} of its rendered text box in CANVAS pixels, or null if
     * there is nothing to draw. The platform's rasteriser draws a bitmap of exactly this box; this class
     * only needs the size to place it (see buildClipMvp), so it stays free of any font or graphics API.
     */
    public interface TextMetrics {
        float[] measure(Clip clip, int canvasWidth, int canvasHeight);
    }

    private TextMetrics textMetrics;

    /** One animatable piece of a text clip (a character, word or line): its rectangle inside the text box, canvas units. */
    public static final class TextUnit {
        public final float x, y, w, h;

        public TextUnit(float x, float y, float w, float h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    /** Splits a TEXT clip into units for a mode ("CHARACTER" / "WORD" / "LINE"), in reading order. Platform-supplied, like {@link TextMetrics}. */
    public interface TextUnitProvider {
        List<TextUnit> units(Clip clip, String mode, int canvasWidth, int canvasHeight);
    }

    private TextUnitProvider textUnitProvider;

    /** Needed (with TextMetrics) for per-unit text animation; without it text just animates as one block. */
    public void setTextUnitProvider(TextUnitProvider provider) {
        this.textUnitProvider = provider;
    }

    public static final String UNIT_CHARACTER = "CHARACTER", UNIT_WORD = "WORD", UNIT_LINE = "LINE";
    /** {@link DrawCommand#textUnitMode} of a text's background box, drawn on its own under the units: it stays still while they move. */
    public static final String UNIT_BOX = "BOX";
    public static final float DEFAULT_TEXT_STAGGER = 0.6f;

    /** True when this text clip animates per unit (and so must be drawn as units while an animation window is open). */
    public static boolean animatesPerUnit(Clip clip) {
        if (clip == null || clip.type != ClipType.TEXT) return false;
        com.vanvatcorporation.doubleclips.data.editing.TextStyleData style = clip.effectiveTextStyle();
        String mode = style.unitMode;
        return UNIT_CHARACTER.equals(mode) || UNIT_WORD.equals(mode) || UNIT_LINE.equals(mode);
    }

    /** Required to produce DrawCommands for TEXT clips; without it they are skipped. */
    public void setTextMetrics(TextMetrics textMetrics) {
        this.textMetrics = textMetrics;
    }

    /**
     * Human-readable list of timeline features this renderer will NOT reproduce
     * yet (empty = the OpenGL export will match the FFmpeg one for this project,
     * as far as this class covers). AUDIO clips are fine: audio is always mixed
     * by FFmpeg.
     */
    public static List<String> getUnsupportedFeatures(Timeline timeline) {
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
        if (timeline == null || timeline.tracks == null) return new ArrayList<>(found);

        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;
            for (Clip clip : track.clips) {
                if (clip == null) continue;
                switch (clip.type) {
                    case IMAGE:
                        if (!SUPPORTS_IMAGES) found.add("Image clips");
                        break;
                    case TEXT:
                        if (!textRenderingAvailable) found.add("Text clips");
                        break;
                    case EFFECT:
                        // Effects are drawn (see buildEffectCommand); only one this version doesn't know is skipped.
                        if (clip.effect != null && EffectCatalog.find(clip.effect.style) == null) found.add("Effects this version doesn't know");
                        break;
                    case TRANSITION:
                        found.add("Transition clips");
                        break;
                    case SCRIPT: // runs before the frame is built; draws nothing itself
                        break;
                    default: // VIDEO, AUDIO
                        break;
                }
                if (clip.endTransitionEnabled && clip.endTransition != null
                        && clip.endTransition.effect != null && !"none".equals(clip.endTransition.effect.style)) {
                    TransitionStyle dataStyle = TransitionStyleLoader.get(clip.endTransition.effect.style);
                    if (dataStyle != null) {
                        // A data-driven style is drawn in every timing mode (End First, Overlap, Begin Second, Custom) and in every
                        // style mode (cut, layers, mask, crop): nothing to report.
                    } else if (!SUPPORTED_TRANSITION_STYLES.contains(clip.endTransition.effect.style)) {
                        found.add("Transitions using the '" + clip.endTransition.effect.style + "' effect");
                    }
                }
                if (!SUPPORTS_REVERSE && clip.isReverse()) found.add("Reversed clips");
                if (!SUPPORTS_KEYFRAMES && clip.hasAnimatedProperties()) found.add("Keyframe animations");
            }
        }
        return new ArrayList<>(found);
    }

    /** Half a pixel at 1920 wide, as a canvas fraction: a slide or motion blur below this is ignored. */
    static final float POST_FX_EPSILON = 2.5e-4f;

    /**
     * The "streak" effects of one frame that need the finished picture as a canvas-sized layer: edge fill, edge slide,
     * squeeze and motion blur (the data-driven transition channels; same order as iOS's streakStack). Resolved once,
     * here, into canvas texture space - u to the right, v UP (the offscreen layers are rendered with the canvas top at
     * v = 1) - so the compositor only has to feed numbers to a shader. Exposure is NOT part of it: it is a colour
     * multiply, done for free in the clip's own fragment shader (see {@link DrawCommand#exposure}).
     */
    public static final class PostFx {
        /** Half-length of the motion-blur streak as (du, dv); (0,0) = none. Already includes the canvas aspect ratio. */
        public final float streakU, streakV;
        /** Streak LENGTH as a fraction of the canvas width (the compositor picks its tap count from it). */
        public final float streakLengthFraction;
        /** How far the picture slides inside its box: +u right, +v up, in canvas fractions; 0 = none. */
        public final float slideU, slideV;
        /** Horizontal squeeze (1 = none) toward the anchor (0 = left edge of the picture's box, 1 = right edge). */
        public final float squeezeX, squeezeAnchor;
        /** The picture's edge pixels cover the whole canvas. */
        public final boolean edgeFill;
        /** The picture's own bounding box on the canvas (minU, minV, maxU, maxV): what edge fill extends from. */
        public final float boxMinU, boxMinV, boxMaxU, boxMaxV;
        /** Pixelate: the square block's size in canvas u / v (0 = none); the grid starts at the picture's box corner (boxMinU, boxMinV). */
        public final float pixelU, pixelV;
        /** The shape stage's numbers ({@link ShapeFx#pack}: reveals, 3D turn, twirl, split...), or null when it has nothing to do. */
        public final float[] shape;
        /** Red cast (lifts red, cuts green / blue) and wash-out toward white, both 0 = none .. 1 = full. */
        public final float redTint, whiteMix;

        private PostFx(float streakU, float streakV, float streakLengthFraction, float slideU, float slideV,
                       float squeezeX, float squeezeAnchor, boolean edgeFill,
                       float boxMinU, float boxMinV, float boxMaxU, float boxMaxV, float pixelU, float pixelV,
                       float redTint, float whiteMix, float[] shape) {
            this.shape = shape;
            this.pixelU = pixelU;
            this.pixelV = pixelV;
            this.redTint = redTint;
            this.whiteMix = whiteMix;
            this.streakU = streakU;
            this.streakV = streakV;
            this.streakLengthFraction = streakLengthFraction;
            this.slideU = slideU;
            this.slideV = slideV;
            this.squeezeX = squeezeX;
            this.squeezeAnchor = squeezeAnchor;
            this.edgeFill = edgeFill;
            this.boxMinU = boxMinU;
            this.boxMinV = boxMinV;
            this.boxMaxU = boxMaxU;
            this.boxMaxV = boxMaxV;
        }

        /**
         * The post effects of this frame's animation values, or null when there is nothing to do (the overwhelming
         * majority of frames, which then pay nothing). Slides under half a pixel, squeezes within 0.2% of 1 and
         * streaks under half a pixel are treated as none, like iOS's streakStack.
         */
        static PostFx from(ClipAnimationFrame anim, float[] mvp, int canvasWidth, int canvasHeight) {
            float motion = anim.motionBlurWidthFraction();
            float slideU = anim.edgeSlideFraction();
            float slideV = -anim.edgeSlideYFraction(); // +Y is down on the canvas, v points up
            float squeeze = anim.squeezeX();
            boolean fill = anim.edgeFill();
            boolean hasStreak = motion > POST_FX_EPSILON;
            boolean hasSlideU = Math.abs(slideU) > POST_FX_EPSILON;
            boolean hasSlideV = Math.abs(slideV) > POST_FX_EPSILON;
            boolean hasSqueeze = Math.abs(squeeze - 1f) > 0.002f;
            // Pixelate: blocks a fraction of the canvas WIDTH wide; like iOS, anything under 1.5 px is none.
            float pixelFraction = anim.pixelateWidthFraction();
            boolean hasPixel = pixelFraction * canvasWidth > 1.5f;
            float redTint = anim.redTint(), whiteMix = anim.whiteMix();
            boolean hasTint = redTint > 0.001f || whiteMix > 0.001f;
            if (!fill && !hasStreak && !hasSlideU && !hasSlideV && !hasSqueeze && !hasPixel && !hasTint && !ShapeFx.isActive(anim)) return null;

            // The picture's bounding box: where the quad's corners land (mvp maps the unit quad to NDC; NDC +1 = canvas top = v 1).
            float minU = Float.MAX_VALUE, minV = Float.MAX_VALUE, maxU = -Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                float qx = (i & 1) == 0 ? -1f : 1f;
                float qy = (i & 2) == 0 ? -1f : 1f;
                float w = Math.max(1e-3f, mvp[3] * qx + mvp[7] * qy + mvp[15]);   // 1 without a perspective
                float nx = (mvp[0] * qx + mvp[4] * qy + mvp[12]) / w;
                float ny = (mvp[1] * qx + mvp[5] * qy + mvp[13]) / w;
                float u = (nx + 1f) * 0.5f, v = (ny + 1f) * 0.5f;
                minU = Math.min(minU, u);
                maxU = Math.max(maxU, u);
                minV = Math.min(minV, v);
                maxV = Math.max(maxV, v);
            }

            // Streak: the half-length is half of motionBlur (iOS MOTION_BLUR_RADIUS_FACTOR), as a fraction of the canvas
            // WIDTH, along blurAngle (0 = horizontal, counter-clockwise); a y step of the same pixel length is
            // aspect times bigger in v.
            double angle = Math.toRadians(anim.blurAngleDegrees());
            float half = motion * 0.5f;
            float aspect = canvasHeight > 0 ? canvasWidth / (float) canvasHeight : 1f;
            // The shape stage works in the picture's own box; with edge fill the picture IS the whole canvas.
            float[] shape = fill ? ShapeFx.pack(anim, 0f, 0f, 1f, 1f, canvasWidth, canvasHeight, false)
                    : ShapeFx.pack(anim, minU, minV, maxU, maxV, canvasWidth, canvasHeight, false);
            return new PostFx(
                    hasStreak ? (float) Math.cos(angle) * half : 0f,
                    hasStreak ? (float) Math.sin(angle) * half * aspect : 0f,
                    hasStreak ? motion : 0f,
                    hasSlideU ? slideU : 0f, hasSlideV ? slideV : 0f,
                    hasSqueeze ? squeeze : 1f, anim.squeezeAnchor(), fill,
                    minU, minV, maxU, maxV,
                    hasPixel ? pixelFraction : 0f, hasPixel ? pixelFraction * aspect : 0f, redTint, whiteMix, shape);
        }

        /** Only the shape stage, over a whole opaque frame (the second half of an effect's look); null when it has nothing to do. */
        static PostFx shapeOfFrame(ClipAnimationFrame look, int canvasWidth, int canvasHeight) {
            float[] shape = ShapeFx.pack(look, 0f, 0f, 1f, 1f, canvasWidth, canvasHeight, true);
            return shape == null ? null : new PostFx(0f, 0f, 0f, 0f, 0f, 1f, 0.5f, false, 0f, 0f, 1f, 1f, 0f, 0f, 0f, 0f, shape);
        }
    }

    /** One clip's contribution to a single output frame. */
    public static class DrawCommand {
        public final Clip clip;
        /** Where to seek/advance this clip's decoder to, in the clip's OWN source time. */
        public final float localSourceTimeSeconds;
        /** Column-major 4x4, ready for glUniformMatrix4fv(..., false, mvpMatrix, ...). */
        public final float[] mvpMatrix;
        public final float opacity;
        // Color grading, matching FFmpegEdit's hue=h=..:s=..:b=.. and
        // colortemperature=temperature=.. filters (FFmpegEdit.java:421-424).
        // Units match FFmpeg's own: hueDegrees is degrees, saturation/brightness
        // are the same multiplier/offset the hue filter takes, temperatureKelvin
        // is Kelvin (6500 = neutral/no change).
        public final float hueDegrees;
        public final float saturation;
        public final float brightness;
        public final float temperatureKelvin;
        /**
         * Gaussian blur SIGMA in output pixels for this frame, from an active
         * in-animation (see ClipAnimation / buildDrawCommand).
         * 0 means no blur — the caller should skip the extra blur passes
         * entirely rather than run a Gaussian blur shader with sigma 0.
         */
        public final float blurSigmaPixels;
        /**
         * "unfold" in-animation frame warp, relative to the clip's own box: top
         * edge width, bottom edge width, and overall height (anchored at the top
         * edge, widths about the vertical center line = top-center). All three 1 =
         * no warp (every frame outside an active unfold). Applied in the fragment shader.
         */
        public final float unfoldTopWidth;
        public final float unfoldBottomWidth;
        public final float unfoldHeight;
        /** Contrast multiplier about mid-grey from "unfold" (1 = none). Applied in the colour stage of the shader. */
        public final float contrast;
        /** TEXT only: when set, this command draws just one unit of the text (see TextUnit) instead of the whole box. */
        public final String textUnitMode;
        /** Index into the units of {@link #textUnitMode}; -1 = the whole text box. */
        public final int textUnitIndex;
        /** Brightness MULTIPLIER on the colours (the "exposure" channel), 1 = none. Applied in the colour stage of the fragment shader. */
        public final float exposure;
        /**
         * Effects that need the finished picture as a canvas-sized layer (edge fill / slide, squeeze, motion blur: the
         * data-driven transition channels), or null for the overwhelming majority of frames. The caller draws the command
         * into a scratch layer first, runs {@link Compositor#streak} over it, then (when blurSigmaPixels &gt; 0) the
         * Gaussian blur, exactly like the in-animation blur path.
         */
        public final PostFx post;
        /**
         * The clip's masks at this frame, packed for the fragment shader (clip-box pixels), or null for the
         * overwhelming majority of draws. Set by buildDrawCommand after construction; per-unit text draws and
         * effect clips never carry one.
         */
        public com.vanvatcorporation.doubleclips.data.editing.ClipMask.Packed masks;
        /**
         * The clip's chroma keys (colours made transparent), packed for the fragment shader, or null for the overwhelming
         * majority of draws. Set by buildDrawCommand; per-unit text draws and effect clips never carry one.
         */
        public com.vanvatcorporation.doubleclips.data.editing.ChromaKey.Packed chromaKeys;
        /** The clip's blend mode as the shader's id ({@link com.vanvatcorporation.doubleclips.data.editing.ClipBlendMode#glId}); 0 = normal "over". */
        public int blendMode;
        /**
         * Motion blur at this frame (see ClipMotionBlur), set by buildDrawCommand for a VIDEO clip that has it on; the sliders are
         * already read at the playhead (keyframes): {@code motionBlur} and {@code motionBlend} are 0 ... 1, {@code motionDirection}
         * is 0 both / 1 forward / 2 backward, {@code motionPasses} how many times the blur is applied.
         */
        public boolean motionBlurOn;
        /** The clip's optical flow only mixes the two frames (frame blending). */
        public boolean frameBlend;
        /** The in-between frames are a glitch morph that looks like this (ClipOpticalFlow.glitchLook); -1 = not. */
        public int glitchSearch = -1;
        public float motionBlur, motionBlend;
        public int motionDirection, motionPasses = 1;
        /** Internal crop at this frame (keyframes read): zoom >= 1, pans -1 ... 1; see GlCompositor. */
        public float cropZoom = 1f, cropRatio = 1f, cropRot, cropPanX, cropPanY;
        /** The picture is cut to the frame of a template's clip ({@link FrameFill}); 1, 1 = it has the frame's shape. */
        public float[] frameFill = {1f, 1f};
        /** What of the clip's picture shows in its frame ({@link CropBox#window()}). */
        public float[] cropWindow() {
            return CropBox.of(FrameFill.pictureAspect(clip), 1, frameFill, cropZoom, cropRatio, cropRot, cropPanX, cropPanY).window();
        }
        /** The clip's colour grading at this frame, null = none. */
        public ColorGrade.Look grade;

        public DrawCommand(Clip clip, float localSourceTimeSeconds, float[] mvpMatrix, float opacity,
                            float hueDegrees, float saturation, float brightness, float temperatureKelvin, float blurSigmaPixels,
                            float unfoldTopWidth, float unfoldBottomWidth, float unfoldHeight, float contrast) {
            this(clip, localSourceTimeSeconds, mvpMatrix, opacity, hueDegrees, saturation, brightness, temperatureKelvin,
                    blurSigmaPixels, unfoldTopWidth, unfoldBottomWidth, unfoldHeight, contrast, null, -1, 1f, null);
        }

        public DrawCommand(Clip clip, float localSourceTimeSeconds, float[] mvpMatrix, float opacity,
                            float hueDegrees, float saturation, float brightness, float temperatureKelvin, float blurSigmaPixels,
                            float unfoldTopWidth, float unfoldBottomWidth, float unfoldHeight, float contrast,
                            String textUnitMode, int textUnitIndex, float exposure, PostFx post) {
            this.exposure = exposure;
            this.post = post;
            this.textUnitMode = textUnitMode;
            this.textUnitIndex = textUnitIndex;
            this.clip = clip;
            this.localSourceTimeSeconds = localSourceTimeSeconds;
            this.mvpMatrix = mvpMatrix;
            this.opacity = opacity;
            this.hueDegrees = hueDegrees;
            this.saturation = saturation;
            this.brightness = brightness;
            this.temperatureKelvin = temperatureKelvin;
            this.blurSigmaPixels = blurSigmaPixels;
            this.unfoldTopWidth = unfoldTopWidth;
            this.unfoldBottomWidth = unfoldBottomWidth;
            this.unfoldHeight = unfoldHeight;
            this.contrast = contrast;
        }
    }

    /**
     * A transition window between two clips on the same track: clipA (ending)
     * and clipB (starting) each get their OWN complete DrawCommand — own
     * transform, own color grading, own local source time — because FFmpeg's
     * xfade blends two INDEPENDENTLY fully-rendered full-canvas layers, not two
     * raw textures at a shared position (see the Android port notes). style is
     * guaranteed to be a key in SUPPORTED_TRANSITION_STYLES (callers filter
     * unsupported ones out before this is created).
     */
    /**
     * A data-driven mask / crop transition at one moment (animations/transitions/*.json {@code "mask"}): the shape and its
     * parameters already evaluated at window progress {@code p}. Mirrors Android's OpenGLEdit.MaskSpec.
     */
    public static final class MaskSpec {
        public final String shape;
        public final float reveal, angleDegrees, softness, cx, cy, grain, count, startDegrees;
        public final boolean normalized, invert;
        /** Mode crop: one picture (A before {@link #cut}, B after) is seen through the shape on black, instead of B over A. */
        public final boolean crop;
        /** Window progress at which crop switches from A to B. */
        public final float cut;
        /** Window progress now (0..1): what {@link #cut} is compared with. */
        public final float progress;

        MaskSpec(EffectFilterOps.Filter mask, float p, boolean crop, float cut) {
            this.crop = crop;
            this.cut = cut;
            this.progress = p;
            shape = mask.getOp();
            reveal = (float) Math.min(Math.max(mask.raw("reveal", p), 0.0), 1.0);
            angleDegrees = (float) mask.raw("angle", p);
            softness = (float) mask.raw("softness", p);
            cx = (float) mask.raw("cx", p);
            cy = (float) mask.raw("cy", p);
            grain = (float) mask.raw("grain", p);
            count = (float) mask.raw("count", p);
            startDegrees = (float) mask.raw("start", p);
            normalized = mask.hasFlag("normalized");
            invert = mask.hasFlag("invert");
        }
    }

    public static class TransitionCommand {
        public final DrawCommand clipACommand;
        public final DrawCommand clipBCommand;
        /** The built-in style's key, or null for a data-driven mask / crop transition ({@link #mask}). */
        public final String style;
        /** A data-driven mask / crop transition's shape, or null for a built-in style. */
        public final MaskSpec mask;
        /** 0 at the start of the transition window, 1 at the end. */
        public final float progress;

        /**
         * The blend mode the transition's result is drawn with: that of the clip which is more on screen (the
         * outgoing one before the middle of the window, the incoming one after), as on iOS. 0 = normal.
         */
        public int blendMode() {
            return progress < 0.5f ? clipACommand.blendMode : clipBCommand.blendMode;
        }

        /** The own effect ({@link Clip#clipEffect}) of each side, applied to that side's layer before the two are blended; null = none. */
        public EffectCommand clipAEffect, clipBEffect;

        public TransitionCommand(DrawCommand clipACommand, DrawCommand clipBCommand, MaskSpec mask, float progress) {
            this(clipACommand, clipBCommand, null, mask, progress);
        }

        public TransitionCommand(DrawCommand clipACommand, DrawCommand clipBCommand, String style, float progress) {
            this(clipACommand, clipBCommand, style, null, progress);
        }

        private TransitionCommand(DrawCommand clipACommand, DrawCommand clipBCommand, String style, MaskSpec mask, float progress) {
            this.clipACommand = clipACommand;
            this.clipBCommand = clipBCommand;
            this.style = style;
            this.mask = mask;
            this.progress = progress;
        }
    }

    /** One filter op of an effect at one moment, every number already evaluated (distances are fractions of the canvas, see GlCompositor.runStep). */
    public static final class FilterStep {
        public final String op;
        /** {@code photoEffect}'s name ("noir", "chrome"...), else null. */
        public final String name;
        /** The op's {@code randomSign} flag (rgbShift). */
        public final boolean randomSign;
        /** Which 1/15 s slot of output time this is: the seed of the random patterns (see {@link #random}). */
        public final int step;
        private final java.util.Map<String, Double> values;

        FilterStep(String op, String name, boolean randomSign, int step, java.util.Map<String, Double> values) {
            this.op = op;
            this.name = name;
            this.randomSign = randomSign;
            this.step = step;
            this.values = values;
        }

        /** Deterministic pseudo-random 0..1 for this step (iOS EffectRenderer.random): the same frame always looks the same in preview, scrubbing and export. */
        public float random(double salt) { return EffectRandoms.random(step, salt); }

        /** A parameter at this moment (0 for a name the op doesn't have). */
        public float v(String param) {
            Double d = values.get(param);
            return d == null ? 0f : d.floatValue();
        }
    }

    /**
     * An effect at one moment (an effect clip's ADJUSTMENT LAYER, or a clip's own effect): the style's JSON evaluated for this
     * frame, so the compositor only has to draw. Like Android's EffectCommand it has the {@link #look} (the channels: a whole-picture
     * transform and colour, motion blur, blur) and the {@link #steps} (the filter ops, in order). An adjustment layer filters
     * everything drawn before it in the layer list, so clips on later tracks are drawn over the result untouched.
     */
    public static final class EffectCommand {
        public final Clip clip;
        /** The effect's key in {@link EffectCatalog}. */
        public final String style;
        /** The strength setting, already inside the effect's range (1 = the file's own look). */
        public final float intensity;
        /** 0..1 through the effect clip. */
        public final float progress;
        /** Seconds since the effect clip began. */
        public final float elapsed;
        /** Output time: the seed of the random patterns (they jump 15 times a second). */
        public final float time;
        /** The style's channels at this moment, already pushed by the strength, or null when it has none. */
        public final ClipAnimationFrame look;
        /** The style's filter ops at this moment, in order. */
        public final java.util.List<FilterStep> steps;
        /** How much of the filter chain's result is blended over the picture before it (1 = all of it). */
        public final float mix;
        private final boolean lookActive;

        EffectCommand(Clip clip, String style, float intensity, float progress, float elapsed, float time,
                      ClipAnimationFrame look, java.util.List<FilterStep> steps, float mix) {
            this.clip = clip;
            this.style = style;
            this.intensity = intensity;
            this.progress = progress;
            this.elapsed = elapsed;
            this.time = time;
            this.look = look;
            this.steps = steps;
            this.mix = mix;
            this.lookActive = look != null && drawsAnything(look);
        }

        /** True when some channel the look shader draws is away from neutral right now (the squeeze / warp / pixelate channels are clip-only). */
        private static boolean drawsAnything(ClipAnimationFrame f) {
            for (ClipAnimation.Channel ch : ClipAnimation.Channel.values()) {
                switch (ch) {
                    case WARP_TOP_WIDTH: case WARP_BOTTOM_WIDTH: case WARP_HEIGHT:
                    case SQUEEZE_X: case SQUEEZE_ANCHOR: case PIXELATE:
                        continue;
                    default:
                        if (ch.modifier) continue;
                        if (Math.abs(f.get(ch) - ch.neutral) > 1e-5) return true;
                }
            }
            return ShapeFx.isActive(f); // the mirrors are flags, which the loop above skips
        }

        /** Whether the look (channels) has anything to draw now. */
        public boolean lookActive() { return lookActive; }

        /** True when drawing it would change nothing (an effect whose look is neutral right now and that has no filters). */
        public boolean isNoOp() { return !lookActive && steps.isEmpty(); }

        /** The command for {@code style} {@code elapsed} seconds into an effect that lasts {@code length} seconds, at output time {@code time}. */
        static EffectCommand of(Clip clip, EffectCatalog.Style style, float intensity, float progress, float elapsed, float length, float time) {
            EffectStyle data = style.data;
            ClipAnimationFrame look = data.hasChannels() ? data.frameAt(elapsed, length, intensity) : null;
            java.util.List<FilterStep> steps = new java.util.ArrayList<>();
            int randomStep = (int) Math.floor(Math.max(time, 0f) * 15.0); // random patterns jump 15 times a second
            for (EffectFilterOps.Filter filter : data.getFilters()) {
                if (!SUPPORTED_EFFECT_OPS.contains(filter.getOp())) continue;
                java.util.Map<String, Double> values = new java.util.HashMap<>();
                for (EffectFilterOps.Param param : filter.getSpec().params) {
                    values.put(param.name, data.filterValue(filter, param.name, elapsed, length, intensity));
                }
                steps.add(new FilterStep(filter.getOp(), filter.getString("name"), filter.hasFlag("randomSign"), randomStep, values));
            }
            return new EffectCommand(clip, style.key, intensity, progress, elapsed, time, look, steps, data.filterMix(intensity));
        }
    }

    /** One track's single frame layer: exactly one of simpleDraw/transition/effect is non-null. Order in the list returned by computeFrameForTimestamp is the actual draw order. */
    public static class FrameLayer {
        public final DrawCommand simpleDraw;
        public final TransitionCommand transition;
        public final EffectCommand effect;
        /**
         * A clip's OWN effect ({@link Clip#clipEffect}), as a pair of markers around the layers that make up that clip (one
         * layer, or a text clip's units): from the begin marker until the matching {@link #endClipEffect} everything is drawn
         * into a transparent layer of its own, the effect then filters that layer alone, and the result goes onto the frame
         * (with the clip's blend mode): the layers below stay untouched. A marker layer has no simpleDraw / transition / effect.
         */
        public final EffectCommand beginClipEffect;
        public final boolean endClipEffect;
        /** On a begin marker: the blend mode of the clip, applied when the finished layer goes onto the frame (0 = normal). */
        public final int groupBlendMode;
        private FrameLayer(DrawCommand simpleDraw, TransitionCommand transition, EffectCommand effect,
                           EffectCommand beginClipEffect, boolean endClipEffect, int groupBlendMode) {
            this.simpleDraw = simpleDraw;
            this.transition = transition;
            this.effect = effect;
            this.beginClipEffect = beginClipEffect;
            this.endClipEffect = endClipEffect;
            this.groupBlendMode = groupBlendMode;
        }
        static FrameLayer of(DrawCommand d) { return new FrameLayer(d, null, null, null, false, 0); }
        static FrameLayer of(TransitionCommand t) { return new FrameLayer(null, t, null, null, false, 0); }
        static FrameLayer of(EffectCommand e) { return new FrameLayer(null, null, e, null, false, 0); }
        static FrameLayer beginClipEffect(EffectCommand e, int blendMode) { return new FrameLayer(null, null, null, e, false, blendMode); }
        /** A clip's background fill: the whole canvas in this colour (r, g, b, 0 ... 1), under the clip. Such a layer has nothing else. */
        public float[] fill;
        static FrameLayer fill(float[] rgb) {
            FrameLayer layer = new FrameLayer(null, null, null, null, false, 0);
            layer.fill = rgb;
            return layer;
        }
        static FrameLayer endClipEffect() { return new FrameLayer(null, null, null, null, true, 0); }
    }

    /** The colour of a clip's background fill ("#RRGGBB"), or null when it has none. */
    static float[] fillOf(Clip clip) {
        String hex = clip == null ? null : clip.backgroundFill;
        if (hex == null || !hex.matches("#[0-9a-fA-F]{6}")) return null;
        int rgb = Integer.parseInt(hex.substring(1), 16);
        return new float[]{(rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f};
    }

    /** The fill under a track's picture; in a transition ({@code b} not null) it goes from A's colour to B's. */
    private static void addFill(List<FrameLayer> layers, Clip a, Clip b, float progress) {
        float[] from = fillOf(a), to = fillOf(b);
        if (b == null) to = from;
        float[] rgb = progress < 0.5f ? from : to;
        if (from != null && to != null) {
            rgb = new float[3];
            for (int i = 0; i < 3; i++) rgb[i] = from[i] + (to[i] - from[i]) * Math.max(0f, Math.min(1f, progress));
        }
        if (rgb != null) layers.add(FrameLayer.fill(rgb));
    }

    /**
     * Computes what to draw for one output timestamp, one FrameLayer per track
     * that has anything active, in the EXACT order tracks were walked. This
     * matches FFmpegEdit's overlay chain (FFmpegEdit.java:107: tracks iterated
     * in list order, each overlaid on top of the accumulated base) — so the
     * caller (OpenGLEditNative) MUST draw this list front-to-back in order,
     * not group simple draws and transitions into separate batches, or track
     * stacking order breaks whenever a project mixes plain and transitioning
     * tracks.
     */
    public List<FrameLayer> computeFrameForTimestamp(Timeline timeline, float outputTimeSeconds,
                                                        int canvasWidth, int canvasHeight, boolean stretchToFull) {
        List<FrameLayer> layers = new ArrayList<>();
        if (timeline == null || timeline.tracks == null) return layers;
        // Advanced editing: render scripts (Script clips) write their values for THIS frame, which the property reads below pick up.
        ScriptFrame.begin(timeline, outputTimeSeconds);
        try {
            return computeFrameLayers(timeline, outputTimeSeconds, canvasWidth, canvasHeight, stretchToFull, layers);
        } finally {
            ScriptFrame.end();
        }
    }

    private List<FrameLayer> computeFrameLayers(Timeline timeline, float outputTimeSeconds, int canvasWidth, int canvasHeight,
                                                boolean stretchToFull, List<FrameLayer> layers) {
        float[] projection = new float[16];
        // left=0,right=W,bottom=H,top=0: deliberately flips Y so pixel-space
        // Y-down (top-left origin, matching FFmpeg's overlay=X:Y convention)
        // lands correctly in NDC — top of canvas -> NDC +1, not -1.
        orthoM(projection, 0, canvasWidth, canvasHeight, 0, -1, 1);

        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;

            // Data-driven transitions (animations/transitions/*.json) that can matter at this t: computed ONCE per track per
            // frame, and null (no allocation, no registry lookup) for the usual track that has none near the playhead.
            DataWindow[] dataWindows = dataWindows(track, outputTimeSeconds);
            DataWindow dataHit = dataWindows == null ? null : dataWindowAt(dataWindows, outputTimeSeconds);
            if (dataHit != null && (dataHit.style.isLayers() || dataHit.style.usesMask())
                    && addBothSidedTransition(layers, dataHit, outputTimeSeconds, canvasWidth, canvasHeight, stretchToFull, projection)) {
                continue;
            }
            if (dataHit != null && !(dataHit.style.isLayers() || dataHit.style.usesMask())) {
                // No blend: ONE picture at a time - A before the style's cut, B after it - drawn like any clip, with
                // that side's look (exposure, motion blur, edge fill, warp, ...) stacked on the clip's own properties
                // and its In / Out animation. A's out animation runs over the whole window, like iOS.
                float p = dataHit.window.progressAt(outputTimeSeconds);
                boolean showA = dataHit.style.showsFrom(p);
                DrawCommand styled = buildDrawCommand(showA ? dataHit.clipA : dataHit.clipB, outputTimeSeconds,
                        canvasWidth, canvasHeight, stretchToFull, projection,
                        dataHit.style.frameAt(p).scaledDeviation(dataHit.strength()), showA ? dataHit.window : null);
                if (styled != null) {
                    addFill(layers, showA ? dataHit.clipA : dataHit.clipB, null, 0f);
                    addClipLayers(layers, showA ? dataHit.clipA : dataHit.clipB, java.util.Collections.singletonList(styled), outputTimeSeconds);
                    continue;
                }
                // An unsupported clip type (e.g. 3D): fall through to normal single-clip handling below.
            }

            TransitionWindow window = findActiveTransition(track, outputTimeSeconds);
            if (window != null) {
                DrawCommand cmdA = buildDrawCommand(window.clipA, outputTimeSeconds, canvasWidth, canvasHeight, stretchToFull, projection);
                DrawCommand cmdB = buildDrawCommand(window.clipB, outputTimeSeconds, canvasWidth, canvasHeight, stretchToFull, projection);
                if (cmdA != null && cmdB != null) {
                    TransitionCommand blend = new TransitionCommand(cmdA, cmdB, window.style, window.progress);
                    blend.clipAEffect = ownEffectOf(window.clipA, outputTimeSeconds);
                    blend.clipBEffect = ownEffectOf(window.clipB, outputTimeSeconds);
                    addFill(layers, window.clipA, window.clipB, window.progress);
                    layers.add(FrameLayer.of(blend));
                    continue;
                }
                // One side has an unsupported clip type (e.g. text/3D) - fall
                // through to normal single-clip handling below rather than
                // dropping the track entirely.
            }

            int activeIndex = activeClipIndex(track, outputTimeSeconds, dataWindows);
            if (activeIndex < 0) continue;
            Clip activeClip = track.clips.get(activeIndex);
            if (activeClip.type == ClipType.EFFECT) {
                // An effect clip draws nothing itself: it filters the layers listed before it.
                EffectCommand effect = buildEffectCommand(activeClip, outputTimeSeconds);
                if (effect != null) layers.add(FrameLayer.of(effect));
                continue;
            }
            // Per-character / word / line text animation: one layer per unit, in reading order.
            List<DrawCommand> unitCommands = buildTextUnitCommands(activeClip, outputTimeSeconds, canvasWidth, canvasHeight, projection);
            if (unitCommands != null) {
                addFill(layers, activeClip, null, 0f);
                addClipLayers(layers, activeClip, unitCommands, outputTimeSeconds);
                continue;
            }
            // A clip that ends in a data-driven transition runs its out animation over the transition's window.
            DataWindow outgoing = windowOfA(dataWindows, activeIndex);
            DrawCommand cmd = buildDrawCommand(activeClip, outputTimeSeconds, canvasWidth, canvasHeight, stretchToFull, projection,
                    null, outgoing == null ? null : outgoing.window);
            if (cmd != null) {
                addFill(layers, activeClip, null, 0f);
                addClipLayers(layers, activeClip, java.util.Collections.singletonList(cmd), outputTimeSeconds);
            }
        }

        return layers;
    }

    /**
     * A data-driven layers / mask / crop transition: BOTH pictures are drawn for the whole window, each with its side's look
     * (the style's {@code from} / {@code to} channels) on top of the clip's own properties and animations.
     * <ul>
     * <li>mask / crop: the two sides become one {@link TransitionCommand} carrying the mask; the compositor blends them.
     *     A style may leave a side's look out (that clip is then drawn as it is).</li>
     * <li>layers: B over A (or A over B, {@link TransitionStyle#isFromOnTop}) as two ordinary layers; the looks (slides, cross fades) do the rest.</li>
     * </ul>
     * Returns false when neither side can be drawn (an unsupported clip type): the caller then falls through to the normal
     * single-clip handling.
     */
    private boolean addBothSidedTransition(List<FrameLayer> layers, DataWindow w, float t, int canvasWidth, int canvasHeight,
                                           boolean stretchToFull, float[] projection) {
        float p = w.window.progressAt(t);
        TransitionStyle style = w.style;
        ClipAnimationFrame fromLook = style.usesMask() && style.getFrom().channels().isEmpty() ? null : style.getFrom().evaluate(p).scaledDeviation(w.strength());
        ClipAnimationFrame toLook = style.usesMask() && style.getTo().channels().isEmpty() ? null : style.getTo().evaluate(p).scaledDeviation(w.strength());
        DrawCommand a = buildDrawCommand(w.clipA, t, canvasWidth, canvasHeight, stretchToFull, projection, fromLook, w.window);
        DrawCommand b = buildDrawCommand(w.clipB, t, canvasWidth, canvasHeight, stretchToFull, projection, toLook, null);
        if (a == null && b == null) return false;
        addFill(layers, w.clipA, w.clipB, p);
        if (style.usesMask() && a != null && b != null) {
            TransitionCommand tc = new TransitionCommand(a, b, new MaskSpec(style.getMask(), p, style.isCrop(), (float) style.getCut()), p);
            tc.clipAEffect = ownEffectOf(w.clipA, t);
            tc.clipBEffect = ownEffectOf(w.clipB, t);
            layers.add(FrameLayer.of(tc));
            return true;
        }
        // layers, or a mask / crop with one side that can't be drawn: B over A (or A over B, when the style says so)
        if (b != null && style.isFromOnTop()) addClipLayers(layers, w.clipB, java.util.Collections.singletonList(b), t);
        if (a != null) addClipLayers(layers, w.clipA, java.util.Collections.singletonList(a), t);
        if (b != null && !style.isFromOnTop()) addClipLayers(layers, w.clipB, java.util.Collections.singletonList(b), t);
        return true;
    }

    /**
     * Adds one clip's draw commands (one, or a text clip's units) as layers; when the clip has an effect of its own that shows
     * now, they sit between begin / end markers so the compositor draws them into a layer the effect then filters alone.
     */
    private void addClipLayers(List<FrameLayer> layers, Clip clip, List<DrawCommand> commands, float outputTimeSeconds) {
        EffectCommand own = ownEffectOf(clip, outputTimeSeconds);
        if (own != null && !commands.isEmpty()) {
            layers.add(FrameLayer.beginClipEffect(own, commands.get(0).blendMode));
            for (DrawCommand command : commands) layers.add(FrameLayer.of(command));
            layers.add(FrameLayer.endClipEffect());
            return;
        }
        for (DrawCommand command : commands) layers.add(FrameLayer.of(command));
    }

    /**
     * The clip's own effect ({@link Clip#clipEffect}) at {@code t}, or null when it has none, names one this version doesn't
     * know, or its window (start = offset into the clip, length = duration, 0 = until the clip's end) isn't open now.
     * In a transition the clip also shows a little before its start or after its end: an effect that starts with the clip, or
     * lasts to its end, stays on there (held at its first / last moment, as on iOS) instead of switching off halfway.
     */
    private EffectCommand ownEffectOf(Clip clip, float t) {
        if (clip == null || clip.clipEffect == null || clip.clipEffect.style == null) return null;
        if (clip.type == ClipType.AUDIO || clip.type == ClipType.EFFECT) return null;
        EffectCatalog.Style style = EffectCatalog.find(clip.clipEffect.style);
        if (style == null) return null;
        float start = clip.clipEffect.offset == null ? 0f : Math.max(0f, clip.clipEffect.offset.floatValue());
        if (start >= clip.duration) start = 0f; // it would never show: the window starts with the clip
        float room = clip.duration - start;
        float length = clip.clipEffect.duration > 0f ? Math.min(clip.clipEffect.duration, room) : room;
        float elapsed = t - clip.startTime - start;
        if (elapsed < 0f && start <= 1e-3f) elapsed = 0f;
        else if (elapsed > length && length >= room - 1e-3f) elapsed = length;
        if (elapsed < 0f || elapsed > length) return null;
        float progress = length > 1e-3f ? Math.max(0f, Math.min(1f, elapsed / length)) : 1f;
        return EffectCommand.of(clip, style, EffectCatalog.clampIntensity(style, strengthAt(clip, clip.clipEffect, t)), progress, elapsed, length, t);
    }

    /** An active built-in-style (two-sided blend) transition on a track at some t. */
    private static class TransitionWindow {
        final Clip clipA, clipB;
        final String style;
        final float progress;
        TransitionWindow(Clip clipA, Clip clipB, String style, float progress) {
            this.clipA = clipA; this.clipB = clipB; this.style = style; this.progress = progress;
        }
    }

    /**
     * The built-in-style transition whose window is open at t, in any timing mode (TransitionTiming; TransitionClip.startTime is
     * only the knot's position), or null.
     */
    private TransitionWindow findActiveTransition(Track track, float t) {
        for (int i = 0; i < track.clips.size() - 1; i++) {
            Clip clipA = track.clips.get(i);
            TransitionTiming.Window window = builtInWindow(track, i);
            if (window != null && window.contains(t)) {
                return new TransitionWindow(clipA, track.clips.get(i + 1), clipA.endTransition.effect.style, window.progressAt(t));
            }
        }
        return null;
    }

    /** The window of the built-in-style transition after track.clips[i], or null (none, a data-driven style, or clips that don't touch). */
    private static TransitionTiming.Window builtInWindow(Track track, int i) {
        if (i < 0 || i >= track.clips.size() - 1) return null;
        Clip a = track.clips.get(i), b = track.clips.get(i + 1);
        if (a == null || b == null || !a.endTransitionEnabled || a.endTransition == null) return null;
        TransitionClip transition = a.endTransition;
        if (transition.effect == null || !SUPPORTED_TRANSITION_STYLES.contains(transition.effect.style)
                || "none".equals(transition.effect.style) || TransitionStyleLoader.get(transition.effect.style) != null) return null;
        if (!isPicture(a) || !isPicture(b)) return null;
        // Only between clips that touch: a transition left on a clip whose neighbour was moved away is not drawn.
        if (Math.abs(b.startTime - (a.startTime + a.duration)) > TransitionTiming.ADJACENT_TOLERANCE_SECONDS) return null;
        return transition.window(a.startTime, a.duration, b.duration);
    }


    // ---- data-driven transitions (TransitionStyleLoader / TransitionTiming) --------------

    /** A data-driven transition between track.clips[i] (A) and track.clips[i + 1] (B), already placed on the timeline. */
    private static final class DataWindow {
        /** Position of clip A in the track's clip list (clip B is the next one). */
        final int aIndex;
        final Clip clipA, clipB;
        final TransitionStyle style;
        final TransitionTiming.Window window;
        DataWindow(int aIndex, Clip clipA, Clip clipB, TransitionStyle style, TransitionTiming.Window window) {
            this.aIndex = aIndex; this.clipA = clipA; this.clipB = clipB; this.style = style; this.window = window;
        }

        /** The transition's strength ({@link TransitionClip#strength}). */
        float strength() { return clipA.endTransition.strength(); }
    }

    private static boolean isPicture(Clip clip) {
        return clip != null && (clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE || clip.type == ClipType.SCENE_3D);
    }

    /**
     * The data-driven transitions of one track that can matter at time t (entries after the last real one are null), or
     * null when there are none - the usual case. Everything per-frame that needs a window (which picture to draw, which
     * clips are visible, the out animation's span) reads this one small array instead of rebuilding windows.
     *
     * A transition only matters near t, so every pair is first tested with plain float maths - no style lookup, no
     * allocation: whatever its mode, the window of a transition after clip A starts no earlier than A and ends no later than
     * d (plus a custom offset) after A's end, and the only other thing it changes is whether A (until the window's end) and B
     * (from the window's start) are visible, which happens inside the same span. So a pair outside
     * [A.start, A.end + d + offset] cannot affect this frame, and a project with a transition on every one of 400 clips
     * builds one or two windows per frame, not 400.
     */
    private static DataWindow[] dataWindows(Track track, float t) {
        List<Clip> clips = track.clips;
        DataWindow[] out = null;
        int count = 0;
        for (int i = 0; i < clips.size() - 1; i++) {
            Clip a = clips.get(i);
            if (a == null || !a.endTransitionEnabled || a.endTransition == null) continue;
            float d = a.endTransition.duration;
            if (t < a.startTime || t >= a.startTime + a.duration + d + Math.max(0f, a.endTransition.offsetSeconds())) continue;
            DataWindow w = dataWindowAt(i, a, clips.get(i + 1));
            if (w == null) continue;
            if (out == null) out = new DataWindow[2];
            else if (count == out.length) out = java.util.Arrays.copyOf(out, count * 2);
            out[count++] = w;
        }
        return out;
    }

    /**
     * The data-driven transition at the end of clip {@code a} (track.clips[i]), or null: there is none, its style is not
     * data-driven, one side is not a picture
     * (video / image), B does not start where A ends (within {@link TransitionTiming#ADJACENT_TOLERANCE_SECONDS}), or it is
     * too short to draw once limited to what fits.
     */
    private static DataWindow dataWindowAt(int i, Clip a, Clip b) {
        if (b == null || a.endTransition.effect == null) return null;
        TransitionClip transition = a.endTransition;
        TransitionStyle style = TransitionStyleLoader.get(transition.effect.style);
        if (style == null) return null;
        if (!isPicture(a) || !isPicture(b) || a.duration <= 0f || b.duration <= 0f) return null;
        if (Math.abs(b.startTime - (a.startTime + a.duration)) > TransitionTiming.ADJACENT_TOLERANCE_SECONDS) return null;
        TransitionTiming.Window window = transition.window(a.startTime, a.duration, b.duration);
        return window == null ? null : new DataWindow(i, a, b, style, window);
    }

    /** The window of {@code windows} that is open at t, or null. */
    private static DataWindow dataWindowAt(DataWindow[] windows, float t) {
        for (DataWindow w : windows) {
            if (w != null && w.window.contains(t)) return w;
        }
        return null;
    }

    /** The transition that ends track.clips[aIndex] (that clip is its A), or null. */
    private static DataWindow windowOfA(DataWindow[] windows, int aIndex) {
        if (windows == null) return null;
        for (DataWindow w : windows) {
            if (w != null && w.aIndex == aIndex) return w;
        }
        return null;
    }

    /**
     * The index of the clip drawn on this track at t when no transition window is open, or -1. A clip is visible from
     * its own start to its own end, EXCEPT next to a transition: the outgoing clip A is visible only until
     * the window's end (BEGIN_SECOND: it plays on past the cut) and the incoming clip B
     * from the window's start (before its own start: the pre-roll). First match in list order.
     */
    private static int activeClipIndex(Track track, float t, DataWindow[] windows) {
        List<Clip> clips = track.clips;
        for (int i = 0; i < clips.size(); i++) {
            Clip clip = clips.get(i);
            if (clip == null) continue;
            float visibleStart = clip.startTime;
            float visibleEnd = clip.startTime + clip.duration;
            if (windows != null) {
                DataWindow incoming = windowOfA(windows, i - 1);
                if (incoming != null) visibleStart = incoming.window.start;
                DataWindow outgoing = windowOfA(windows, i);
                if (outgoing != null) visibleEnd = outgoing.window.end;
            }
            TransitionTiming.Window before = builtInWindow(track, i - 1), after = builtInWindow(track, i);
            if (before != null) visibleStart = before.start;
            if (after != null) visibleEnd = after.end;
            if (t >= visibleStart && t < visibleEnd) return i;
        }
        return -1;
    }

    // ---- clip in / out animations ---------------------------------------------------
    // Animations are data, not code: clip.inAnimation / clip.outAnimation .type is an id looked
    // up in ClipAnimationLoader (bundled animations/in and animations/out, plus installed packs - see ClipAnimationAssets),
    // which gives back a ClipAnimation whose evaluate(p) returns every channel for this
    // frame. Plain Java, shared with the desktop port. This class only decides WHICH
    // progress p applies and how each channel combines with the clip's own properties
    // (see ClipAnimationFrame for the add / multiply / standalone rules).
    // The top-centre squish is applied in the fragment shader (OpenGLEditNative.UNFOLD_WARP_*)
    // as an inverse mapping with edge clamping, so the area the shrunken picture no
    // longer covers is filled with edge pixels rather than showing a gap.
    // An unknown type, or one of the wrong direction, animates nothing (the export reports
    // those up front - see OpenGLEditNative.prepareClipAnimations).

    /** The installed animation for one of a clip's two animation slots, or null (none / unknown / wrong direction). */
    private static ClipAnimation animationFor(AnimationClip slot, ClipAnimation.Direction direction) {
        if (slot == null) return null;
        ClipAnimation def = ClipAnimationLoader.get(slot.type);
        return (def != null && def.getDirection() == direction) ? def : null;
    }

    /**
     * The clip's animation channel values at this output time (NEUTRAL when none is active).
     * The in window starts at the clip's first frame, the out window ends at its last; if the two
     * don't fit in the clip together both shrink proportionally, so they never overlap and at
     * most one is active at any time. The out animation is held at its end state past the clip's
     * nominal end (the outgoing clip of a transition keeps drawing there).
     */
    private ClipAnimationFrame animationFrame(Clip clip, float outputTimeSeconds) {
        return animationFrame(clip, outputTimeSeconds, null);
    }

    /**
     * @param outWindow set while the clip is the outgoing side of a data-driven transition: its out animation then runs
     *                  over the transition's window (progress 0 at the window's start, 1 at its end) instead of over its
     *                  own last frames, like iOS. Without a transition (null) the rules above apply.
     */
    private ClipAnimationFrame animationFrame(Clip clip, float outputTimeSeconds, TransitionTiming.Window outWindow) {
        ClipAnimationFrame own = inOutFrame(clip, outputTimeSeconds, outWindow);
        if (clip.velocityEffect == null || clip.type != ClipType.VIDEO) return own;
        com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap map = clip.timeMap();
        if (map.isIdentity()) return own;
        return own.merged(VelocityEffect.frame(clip.velocityEffect, map::speedAt, Math.max(0f, Math.min(clip.duration, outputTimeSeconds - clip.startTime))));
    }

    /** The clip's In / Out animation alone. */
    private ClipAnimationFrame inOutFrame(Clip clip, float outputTimeSeconds, TransitionTiming.Window outWindow) {
        ClipAnimation inDef = animationFor(clip.inAnimation, ClipAnimation.Direction.IN);
        ClipAnimation outDef = ClipAnimation.outBeside(inDef, animationFor(clip.outAnimation, ClipAnimation.Direction.OUT));
        if (inDef == null && outDef == null) return ClipAnimationFrame.NEUTRAL;

        float inRaw = inDef != null ? ClipAnimation.inSeconds(inDef, clip.inAnimation.duration, clip.duration) : 0f;
        float outRaw = outDef != null ? clip.outAnimation.duration : 0f;
        if (inDef != null) {
            float inDur = ClipAnimation.fitDuration(inRaw, outRaw, clip.duration);
            // 0 at clip start -> 1 at animation end, -1 outside the window
            float p = ClipAnimation.progress(outputTimeSeconds - clip.startTime, inDur);
            if (inDef.spansClip() && outputTimeSeconds >= clip.startTime + clip.duration) p = 1f; // held through a transition, like an Out
            if (p >= 0f) return inDef.evaluate(p).scaledDeviation(com.vanvatcorporation.doubleclips.data.editing.AnimStrength.at(clip, true, outputTimeSeconds));
        }
        if (outDef != null) {
            float outDur, clipEnd;
            if (outWindow != null) {
                outDur = outWindow.duration();
                clipEnd = outWindow.end;
            } else {
                outDur = ClipAnimation.fitDuration(outRaw, inRaw, clip.duration);
                clipEnd = clip.startTime + clip.duration;
            }
            float p = ClipAnimation.progressOut(clipEnd, outputTimeSeconds, outDur);
            if (p >= 0f) return outDef.evaluate(p).scaledDeviation(com.vanvatcorporation.doubleclips.data.editing.AnimStrength.at(clip, false, outputTimeSeconds));
        }
        return ClipAnimationFrame.NEUTRAL;
    }

    /** The effect an EFFECT clip applies at {@code t}, or null when it has none or names one this version doesn't know. */
    private EffectCommand buildEffectCommand(Clip clip, float t) {
        if (clip.effect == null) return null;
        EffectCatalog.Style style = EffectCatalog.find(clip.effect.style);
        if (style == null) return null;
        float elapsed = Math.max(0f, t - clip.startTime);
        float progress = clip.duration > 1e-3f ? Math.max(0f, Math.min(1f, elapsed / clip.duration)) : 1f;
        return EffectCommand.of(clip, style, EffectCatalog.clampIntensity(style, strengthAt(clip, clip.effect, t)), progress, elapsed, clip.duration, t);
    }

    /**
     * The strength of an effect at {@code t}: its static {@code params["intensity"]}, or, when some keyframe holds the clip's
     * "strength" channel (an effect clip's or a clip's own effect; a clip never has both), that value read per frame like any
     * other animated property.
     */
    private static float strengthAt(Clip clip, com.vanvatcorporation.doubleclips.data.editing.EffectTemplate template, float t) {
        if (clip.keyframes != null && clip.videoProperties != null
                && clip.keyframes.isAnimated(VideoProperties.ValueType.Strength)) {
            return clip.keyframes.getValueAtTime(clip, t, VideoProperties.ValueType.Strength);
        }
        return template.intensity();
    }

    private static TextMotion.Slot textSlot(AnimationClip slot, ClipAnimation.Direction direction) {
        return slot == null ? null : TextMotion.Slot.of(slot.type, slot.duration, slot.strength, direction);
    }

    /** The text clip's own animation that plays at {@code t} (see {@link TextMotion}), or null. */
    private static TextMotion textMotionAt(Clip clip, float t) {
        if (clip.type != ClipType.TEXT
                || clip.textInAnimation == null && clip.textOutAnimation == null && clip.textLoopAnimation == null) return null;
        ClipAnimation inDef = animationFor(clip.inAnimation, ClipAnimation.Direction.IN);
        ClipAnimation outDef = ClipAnimation.outBeside(inDef, animationFor(clip.outAnimation, ClipAnimation.Direction.OUT));
        float inRaw = inDef != null && !inDef.spansClip() ? clip.inAnimation.duration : 0f, outRaw = outDef != null ? clip.outAnimation.duration : 0f;
        return TextMotion.at(t, clip.startTime, clip.duration, textSlot(clip.textInAnimation, ClipAnimation.Direction.IN),
                textSlot(clip.textOutAnimation, ClipAnimation.Direction.OUT), textSlot(clip.textLoopAnimation, ClipAnimation.Direction.LOOP),
                clip.startTime + ClipAnimation.fitDuration(inRaw, outRaw, clip.duration),
                clip.startTime + clip.duration - ClipAnimation.fitDuration(outRaw, inRaw, clip.duration));
    }

    /**
     * Per-unit text animation. When a TEXT clip animates per unit and its in or out animation window is open at t,
     * returns one command per unit: the clip's own in / out animation evaluated per unit, each starting a little
     * after the previous one (stagger), applied about the unit's own centre on top of the clip's (keyframed)
     * position, scale, rotation and pivot. Returns null when the whole-box path should be used (not a text clip,
     * no unit mode, outside the animation windows - where every unit is neutral anyway - or nothing to split).
     * The clip's own text animation (textMotionAt) comes first: split its way, while the clip's In / Out animation, if one plays too,
     * moves the whole block.
     * Same maths as buildClipMvp, so units sit exactly where the whole box would put them.
     * Per unit: delay = stagger * window * rank/(N-1), length = window * (1 - stagger).
     */
    private List<DrawCommand> buildTextUnitCommands(Clip clip, float t, int canvasWidth, int canvasHeight, float[] projection) {
        if (clip.type != ClipType.TEXT || textUnitProvider == null || textMetrics == null) return null;
        TextMotion motion = textMotionAt(clip, t);
        if (motion != null ? motion.unitMode() == null : !animatesPerUnit(clip)) return null;
        boolean hasBox = clip.effectiveTextStyle().hasBackground();
        int blend = com.vanvatcorporation.doubleclips.data.editing.ClipBlendMode.glId(clip.blendMode);
        // Units carry no masks and blend one by one: a box would lose its mask, or mix with its own letters. Such a text moves as a block.
        if (hasBox && (clip.hasMasks() || blend != 0)) return null;

        ClipAnimation inDef = animationFor(clip.inAnimation, ClipAnimation.Direction.IN);
        ClipAnimation outDef = ClipAnimation.outBeside(inDef, animationFor(clip.outAnimation, ClipAnimation.Direction.OUT));
        if (motion == null && inDef == null && outDef == null) return null;
        float inRaw = inDef != null ? ClipAnimation.inSeconds(inDef, clip.inAnimation.duration, clip.duration) : 0f;
        float outRaw = outDef != null ? clip.outAnimation.duration : 0f;
        float inDur = inDef != null ? ClipAnimation.fitDuration(inRaw, outRaw, clip.duration) : 0f;
        float outDur = outDef != null ? ClipAnimation.fitDuration(outRaw, inRaw, clip.duration) : 0f;
        float clipEnd = clip.startTime + clip.duration;
        boolean inOpen = inDef != null && inDur > 0f && t - clip.startTime >= 0f && t - clip.startTime < inDur;
        boolean outOpen = outDef != null && outDur > 0f && t >= clipEnd - outDur;
        if (motion == null && !inOpen && !outOpen) return null;

        float[] box = textMetrics.measure(clip, canvasWidth, canvasHeight);
        if (box == null || box[0] <= 0f || box[1] <= 0f) return null;
        com.vanvatcorporation.doubleclips.data.editing.TextStyleData textStyle = clip.effectiveTextStyle();
        String unitMode = motion != null ? motion.unitMode() : textStyle.unitMode;
        List<TextUnit> units = textUnitProvider.units(clip, unitMode, canvasWidth, canvasHeight);
        if (units == null || units.isEmpty()) return null;
        int n = units.size();

        // Block transform: the same quantities buildClipMvp reads, with the clip-level animation left out (it is on the units,
        // or, under a text animation, on the block).
        ClipAnimationFrame block = motion != null ? animationFrame(clip, t) : ClipAnimationFrame.NEUTRAL;
        float textW = box[0], textH = box[1];
        float scaleX = readAtTime(clip, t, VideoProperties.ValueType.ScaleX) * block.scale();
        float scaleY = readAtTime(clip, t, VideoProperties.ValueType.ScaleY) * block.scale();
        float posX = readAtTime(clip, t, VideoProperties.ValueType.PosX) + block.offsetX() * canvasWidth + (canvasWidth - textW) / 2f;
        float posY = readAtTime(clip, t, VideoProperties.ValueType.PosY) + block.offsetY() * canvasHeight + (canvasHeight - textH) / 2f;
        float pivotX = readAtTime(clip, t, VideoProperties.ValueType.PivotX);
        float pivotY = readAtTime(clip, t, VideoProperties.ValueType.PivotY);
        float blockRot = readAtTime(clip, t, VideoProperties.ValueType.RotInRadians) + (float) Math.toRadians(block.rotationDegrees());
        float cos = (float) Math.cos(blockRot), sin = (float) Math.sin(blockRot);
        float pivotCanvasX = posX + pivotX * textW;
        float pivotCanvasY = posY + pivotY * textH;

        // The perspective is the whole block's: each unit is placed as without it, then its canvas position goes through it.
        float[] unitProjection = projection, corners = perspectiveAt(clip, t);
        if (corners != null) {
            double[] flat = new double[8];
            for (int k = 0; k < 4; k++) {
                double bx = ((k == 1 || k == 2 ? 1 : 0) - pivotX) * textW * scaleX, by = ((k >= 2 ? 1 : 0) - pivotY) * textH * scaleY;
                flat[k * 2] = pivotCanvasX + bx * cos - by * sin;
                flat[k * 2 + 1] = pivotCanvasY + bx * sin + by * cos;
            }
            unitProjection = new float[16];
            multiplyMM(unitProjection, projection, Perspective.canvasMatrix(flat, corners));
        }

        float opacityBase = readAtTime(clip, t, VideoProperties.ValueType.Opacity);
        float hueBase = readAtTime(clip, t, VideoProperties.ValueType.Hue);
        float satBase = readAtTime(clip, t, VideoProperties.ValueType.Saturation);
        float brightBase = readAtTime(clip, t, VideoProperties.ValueType.Brightness);
        float tempBase = readAtTime(clip, t, VideoProperties.ValueType.Temperature);

        float stagger = textStyle.stagger > 0f ? textStyle.stagger : DEFAULT_TEXT_STAGGER;
        stagger = Math.max(0f, Math.min(0.95f, stagger));
        int[] rank = unitRanks(n, motion != null ? motion.unitOrder() : textStyle.unitOrder, clip);

        // A background box stays still while the units animate (as on the phones): it is drawn first, as one more "unit" the size
        // of the whole block with no animation, so it follows the clip's own position, scale and rotation.
        List<DrawCommand> out = new ArrayList<>(n + 1);
        for (int i = hasBox ? -1 : 0; i < n; i++) {
            boolean isBox = i < 0;
            TextUnit u = isBox ? new TextUnit(0f, 0f, textW, textH) : units.get(i);
            float frac = !isBox && n > 1 ? rank[i] / (float) (n - 1) : 0f;
            ClipAnimationFrame anim = isBox ? ClipAnimationFrame.NEUTRAL : motion != null ? motion.unit(frac) : unitAnimation(inOpen, inDef, outDef, inDur, outDur, clip.startTime, clipEnd, t, stagger, frac)
                    .scaledDeviation(com.vanvatcorporation.doubleclips.data.editing.AnimStrength.at(clip, inOpen, t));

            // Its ghosts first (the same letter, a little earlier and fainter), then the letter itself on top.
            ClipAnimationFrame own = anim;
            for (int k = !isBox && motion != null ? motion.echoes() : 0; k >= 0; k--) {
                if (k > 0) {
                    anim = motion.echo(frac, k);
                    if (anim == own || anim.isNeutral() && own.isNeutral()) continue;
                } else anim = own;
                ClipAnimationFrame look = block.merged(anim); // colours and light of both; the moves are applied apart
                float ux = u.x + u.w / 2f, uy = u.y + u.h / 2f;
                float dx = (ux - pivotX * textW) * scaleX;
                float dy = (uy - pivotY * textH) * scaleY;
                float centerX = pivotCanvasX + dx * cos - dy * sin + anim.offsetX() * canvasWidth;
                float centerY = pivotCanvasY + dx * sin + dy * cos + anim.offsetY() * canvasHeight;
                float rot = blockRot + (float) Math.toRadians(anim.rotationDegrees());
                float c = (float) Math.cos(rot), s = (float) Math.sin(rot);
                // 3D turns: a unit is too small for the shape pass, so it is narrowed the way a turning card is seen.
                float halfW = u.w * scaleX * anim.scale() * unitNarrowing(anim.get(ClipAnimation.Channel.TURN_Y), anim.get(ClipAnimation.Channel.STRETCH_X)) / 2f;
                float halfH = u.h * scaleY * anim.scale() * unitNarrowing(anim.get(ClipAnimation.Channel.TURN_X), anim.get(ClipAnimation.Channel.STRETCH_Y)) / 2f;

                float[] model = new float[16];
                model[0] = halfW * c;   model[1] = halfW * s;   model[2] = 0; model[3] = 0;
                model[4] = -halfH * s;  model[5] = halfH * c;   model[6] = 0; model[7] = 0;
                model[8] = 0;           model[9] = 0;           model[10] = 1; model[11] = 0;
                model[12] = centerX;    model[13] = centerY;    model[14] = 0; model[15] = 1;
                float[] mvp = new float[16];
                multiplyMM(mvp, unitProjection, model);

                DrawCommand unit = new DrawCommand(clip, 0f, mvp,
                        opacityBase * look.opacity() * (k > 0 ? motion.echoOpacity(k) : 1f),
                        hueBase + look.hueDegrees(),
                        satBase * look.saturation(),
                        brightBase + look.brightness(),
                        tempBase + look.temperatureKelvin(),
                        0f, // blur is not applied per unit
                        anim.warpTopWidth(), anim.warpBottomWidth(), anim.warpHeight(), look.contrast(),
                        isBox ? UNIT_BOX : unitMode, isBox ? 0 : i, look.exposure(), null); // exposure yes; the streak group is not applied per unit (as on iOS)
                unit.blendMode = blend;
                out.add(unit);
            }
        }
        return out;
    }

    /**
     * One unit's animation frame. In: a unit that has not started is held at the first frame, a finished one is
     * neutral. Out: a unit that has not started is neutral, a finished one is held at the last frame.
     * {@code frac} is the unit's rank as 0..1 (0 = first to start).
     */
    static ClipAnimationFrame unitAnimation(boolean inWindow, ClipAnimation inDef, ClipAnimation outDef,
                                            float inDur, float outDur, float clipStart, float clipEnd, float t,
                                            float stagger, float frac) {
        if (inWindow) {
            float delay = stagger * inDur * frac;
            float length = Math.max(inDur * (1f - stagger), 1e-3f);
            float e = (t - clipStart) - delay;
            if (e < 0f) return inDef.evaluate(0f);
            if (e < length) return inDef.evaluate(e / length);
            return ClipAnimationFrame.NEUTRAL;
        }
        float delay = stagger * outDur * frac;
        float length = Math.max(outDur * (1f - stagger), 1e-3f);
        float e = t - (clipEnd - outDur) - delay;
        if (e >= length) return outDef.evaluate(1f);
        if (e >= 0f) return outDef.evaluate(e / length);
        return ClipAnimationFrame.NEUTRAL;
    }

    /** Width (or height) factor of one text unit for a 3D turn about its middle and a stretch. Same on every platform. */
    static float unitNarrowing(float turnDegrees, float stretch) {
        float f = (float) Math.cos(Math.toRadians(turnDegrees)) * stretch;
        return Math.abs(f) < 0.001f ? 0.001f : f;
    }

    /** rank[i] = when unit i starts, 0 = first. Deterministic: the same clip always shuffles the same way. */
    static int[] unitRanks(int n, String order, Clip clip) {
        int[] rank = new int[n];
        String o = order == null ? "FORWARD" : order;
        if (o.equals("REVERSE")) {
            for (int i = 0; i < n; i++) rank[i] = n - 1 - i;
        } else if (o.equals("CENTER_OUT")) {
            Integer[] idx = new Integer[n];
            for (int i = 0; i < n; i++) idx[i] = i;
            final float mid = (n - 1) / 2f;
            java.util.Arrays.sort(idx, (a, b) -> {
                int byDistance = Float.compare(Math.abs(a - mid), Math.abs(b - mid));
                return byDistance != 0 ? byDistance : Integer.compare(a, b);
            });
            for (int r = 0; r < n; r++) rank[idx[r]] = r;
        } else if (o.equals("RANDOM")) {
            // iOS's shuffle, bit for bit, so a project shuffles its letters the same way on every platform: FNV-1a of the
            // text's UTF-8 bytes -> SplitMix64 -> Fisher-Yates (iOS: TextUnitRenderer.ranks). Java's Random gave another order.
            String text = clip.textContent == null ? "" : clip.textContent;
            long hash = 0xcbf29ce484222325L;
            for (byte b : text.getBytes(java.nio.charset.StandardCharsets.UTF_8)) hash = (hash ^ (b & 0xFFL)) * 0x100000001b3L;
            long[] state = {hash * 31L + n};
            int[] shuffled = new int[n];
            for (int i = 0; i < n; i++) shuffled[i] = i;
            for (int i = n - 1; i > 0; i--) {
                state[0] += 0x9E3779B97F4A7C15L;
                long z = state[0];
                z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
                z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
                z = z ^ (z >>> 31);
                int j = (int) Long.remainderUnsigned(z, i + 1);
                int t = shuffled[i]; shuffled[i] = shuffled[j]; shuffled[j] = t;
            }
            for (int r = 0; r < n; r++) rank[shuffled[r]] = r;
        } else {
            for (int i = 0; i < n; i++) rank[i] = i;
        }
        return rank;
    }

    /** Builds one clip's complete draw info at outputTimeSeconds, or null if its type isn't drawable (audio/text/effect/3D — see getUnsupportedFeatures). */
    private DrawCommand buildDrawCommand(Clip clip, float outputTimeSeconds,
                                          int canvasWidth, int canvasHeight, boolean stretchToFull, float[] projection) {
        return buildDrawCommand(clip, outputTimeSeconds, canvasWidth, canvasHeight, stretchToFull, projection, null, null);
    }

    /**
     * @param styleLook the channel values of a data-driven transition style's side (null = none), merged into the clip's
     *                  own In / Out animation frame ({@link ClipAnimationFrame#merged}) so both apply at once
     * @param outWindow the window of the data-driven transition this clip is the outgoing side of, or null (see animationFrame)
     */
    private DrawCommand buildDrawCommand(Clip clip, float outputTimeSeconds,
                                          int canvasWidth, int canvasHeight, boolean stretchToFull, float[] projection,
                                          ClipAnimationFrame styleLook, TransitionTiming.Window outWindow) {
        boolean isText = clip.type == ClipType.TEXT;
        if (clip.type != ClipType.VIDEO && clip.type != ClipType.IMAGE && clip.type != ClipType.SCENE_3D && !isText) {
            return null; // audio has no picture; effects: see getUnsupportedFeatures
        }
        // A text clip is a bitmap of its own text box, centred on the canvas (drawtext's x=(w-text_w)/2),
        // then moved by PosX/PosY. Its size comes from the platform's text measurer.
        float[] textBox = null;
        if (isText) {
            if (textMetrics == null) return null;
            textBox = textMetrics.measure(clip, canvasWidth, canvasHeight);
            if (textBox == null || textBox[0] <= 0f || textBox[1] <= 0f) return null;
        }

        // Speed: the clip plays the source at its speed, which can change over the clip (speed keyframes). The source time
        // is the INTEGRAL of the speed over the elapsed output time (Clip.timeMap, iOS's ClipTimeMap), not the speed at this
        // instant times the elapsed time: that is only right for a constant speed, and drifts for a ramp.
        float elapsedOutput = outputTimeSeconds - clip.startTime;
        // Optical flow makes its frames on a grid of its own frame rate (ffmpeg's minterpolate=fps=N does the same): the clip's time
        // is the start of the grid frame this moment falls in, and the picture for that time is drawn between two source frames.
        if (!isText && clip.type == ClipType.VIDEO && clip.hasOpticalFlow()) {
            elapsedOutput = (float) OpticalFlowMath.snapToGrid(elapsedOutput, clip.opticalFlow.effectiveFps());
        }
        // Reversed clips are decoded from a pre-rendered, already-reversed
        // intermediate that OpenGLEditNative builds for just the used trim
        // range (see the Android port notes) - that file starts at local time
        // 0 with the trim-in point, so no startClipTrim offset applies here,
        // unlike the normal (forward, original-file) case. Note: elapsedOutput
        // is intentionally allowed to be negative (clipB pre-rolling into a
        // transition, before its own nominal start) or exceed the clip's own
        // duration (clipA continuing past its nominal end, during a
        // transition) - both are correct here, matching what FFmpeg's own
        // xfade does with the same underlying clip stream.
        float sourceElapsed = isText ? 0f : (float) clip.timeMap().sourceOffset(elapsedOutput);
        float localSourceTime = isText ? 0f // text has no source stream
                : clip.isReverse()
                ? sourceElapsed
                : clip.startClipTrim + sourceElapsed;

        // Every channel is neutral outside the animation window (the shared NEUTRAL frame, no
        // allocation), so the overwhelming majority of frames pay nothing for this.
        ClipAnimationFrame anim = animationFrame(clip, outputTimeSeconds, outWindow).merged(styleLook);
        TextMotion motion = isText ? textMotionAt(clip, outputTimeSeconds) : null;
        if (motion != null) anim = anim.merged(motion.whole());

        float[] box = new float[2];
        float[] mvp = buildClipMvp(clip, outputTimeSeconds, projection, canvasWidth, canvasHeight, stretchToFull, anim, textBox, box);
        if (clip.videoProperties.flipH || clip.videoProperties.flipV) {   // mirror: negate the quad's own x / y axis (about its centre)
            if (clip.videoProperties.flipH) for (int k = 0; k < 4; k++) mvp[k] = -mvp[k];
            if (clip.videoProperties.flipV) for (int k = 4; k < 8; k++) mvp[k] = -mvp[k];
        }
        float opacity = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.Opacity)
                * anim.opacity();
        float hue = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.Hue)
                + anim.hueDegrees();
        float saturation = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.Saturation)
                * anim.saturation();
        float brightness = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.Brightness)
                + anim.brightness();
        float temperature = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.Temperature)
                + anim.temperatureKelvin();
        float blurSigmaPixels = anim.blurWidthFraction() * canvasWidth;

        DrawCommand command = new DrawCommand(clip, localSourceTime, mvp, opacity, hue, saturation, brightness, temperature, blurSigmaPixels,
                anim.warpTopWidth(), anim.warpBottomWidth(), anim.warpHeight(), anim.contrast(),
                null, -1, anim.exposure(), PostFx.from(anim, mvp, canvasWidth, canvasHeight));
        command.blendMode = com.vanvatcorporation.doubleclips.data.editing.ClipBlendMode.glId(clip.blendMode);
        if (!isText) {
            command.cropZoom = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.CropZoom);
            command.cropRatio = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.CropRatio);
            command.cropRot = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.CropRot);
            command.cropPanX = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.CropPanX);
            command.cropPanY = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.CropPanY);
            if (!stretchToFull) command.frameFill = FrameFill.of(clip);
        }
        if (clip.hasMasks()) {
            // The masks work in the clip's own scaled, still unrotated box (box = scaledW x scaledH from the MVP maths).
            command.masks = com.vanvatcorporation.doubleclips.data.editing.ClipMask.pack(
                    clip.resolvedMasks(outputTimeSeconds - clip.startTime), box[0], box[1]);
        }
        if (clip.hasChromaKeys() && (clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE)) {
            command.chromaKeys = com.vanvatcorporation.doubleclips.data.editing.ChromaKey.pack(clip, outputTimeSeconds);
        }
        if (!isText) command.grade = ColorGrade.look(clip.colorGrade, outputTimeSeconds - clip.startTime);
        if (command.grade != null && box[1] != 0) command.grade.aspect = Math.abs(box[0] / box[1]);
        command.frameBlend = clip.hasOpticalFlow() && clip.opticalFlow.blends();
        command.glitchSearch = clip.hasOpticalFlow() && clip.opticalFlow.method() == ClipOpticalFlow.Method.GLITCH
                ? clip.opticalFlow.glitchLook() : -1;
        if (clip.type == ClipType.VIDEO && clip.hasMotionBlur()) {
            float length = Math.max(0f, Math.min(1f, readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.MotionBlur) / 100f));
            command.motionBlur = length;
            command.motionBlend = Math.max(0f, Math.min(1f, readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.MotionBlend) / 100f));
            command.motionDirection = clip.motionBlur.direction().ordinal();
            command.motionPasses = clip.motionBlur.effectivePasses();
            command.motionBlurOn = length > 0f; // Blur 0: nothing to smear
        }
        return command;
    }

    /**
     * Reads a property at outputTimeSeconds (the ABSOLUTE output-timeline time -
     * AnimatedProperty.getValueAtTime subtracts clip.startTime itself). Works
     * for both keyframed and static clips: getValueAtTime already falls back to
     * clip.videoProperties.getValue(valueType) when there are no keyframes, so
     * no branching is needed here - this always matches whichever the clip has.
     */
    private float readAtTime(Clip clip, float outputTimeSeconds, VideoProperties.ValueType valueType) {
        if (clip.keyframes != null) return clip.keyframes.getValueAtTime(clip, outputTimeSeconds, valueType);
        return clip.videoProperties != null ? clip.videoProperties.getValue(valueType) : 0f;
    }

    /** The clip's perspective corners at a time (see {@link Perspective}), or null when it has none. */
    private float[] perspectiveAt(Clip clip, float outputTimeSeconds) {
        float[] c = new float[8];
        int i = 0;
        for (VideoProperties.ValueType type : VideoProperties.ValueType.PERSPECTIVE) c[i++] = readAtTime(clip, outputTimeSeconds, type);
        return Perspective.isFlat(c) ? null : c;
    }

    /**
     * Builds the MVP matrix for one clip. FFmpegEdit's scale -> rotate(auto-expand bbox)
     * -> overlay chain compensates for the pivot with the same math, so OpenGL and FFmpeg
     * output land the clip in the same place:
     *
     * - baseW/H: the clip's own size (or the canvas size when stretch-to-full);
     *   scaledW/H = baseW/H times ScaleX/ScaleY.
     * - PosX/PosY is the clip's UNSCALED, unrotated top-left corner, independent of pivot.
     * - Scale and rotation both happen around the pivot (normalized 0..1 of the clip).
     *   FFmpeg's rotate filter expands to the rotated bounding box, so FFmpegEdit overlays
     *   that box by its center: pivotPoint + R * (center - pivot), minus overlay_w/2, h/2.
     *   GL needs no expanded canvas; alpha blending handles the transparent margins.
     */
    private float[] buildClipMvp(Clip clip, float outputTimeSeconds, float[] projection,
                                  int canvasWidth, int canvasHeight, boolean stretchToFull, ClipAnimationFrame anim,
                                  float[] textBox, float[] boxOut) {
        // The in-animation's scale multiplies the clip's own (about its pivot), its offset is a
        // fraction of the canvas size added to PosX/PosY, its rotation is added to RotInRadians.
        float scaleX = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.ScaleX) * anim.scale();
        float scaleY = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.ScaleY) * anim.scale();
        float posX = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.PosX) + anim.offsetX() * canvasWidth;
        float posY = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.PosY) + anim.offsetY() * canvasHeight;
        float pivotX = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.PivotX);
        float pivotY = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.PivotY);
        float rotRadians = readAtTime(clip, outputTimeSeconds, VideoProperties.ValueType.RotInRadians)
                + (float) Math.toRadians(anim.rotationDegrees());

        // Stretch-to-fit: matches FFmpegEdit's scale=w=(stretchToFull ? renderWidth
        // : iw)*ScaleX:h=(stretchToFull ? renderHeight : ih)*ScaleY (FFmpegEdit.java,
        // scaleXStretchExpr/scaleYStretchExpr) - the OUTPUT canvas size replaces the
        // clip's own intrinsic size as the base ScaleX/ScaleY multiplies against.
        float baseW = stretchToFull ? canvasWidth : clip.width;
        float baseH = stretchToFull ? canvasHeight : clip.height;
        if (textBox != null) {
            // TEXT: the base is the text's own box (stretch-to-full never applies), and PosX/PosY are
            // relative to the box centred on the canvas, exactly like drawtext's x=(w-text_w)/2 + PosX.
            baseW = textBox[0];
            baseH = textBox[1];
            posX += (canvasWidth - baseW) / 2f;
            posY += (canvasHeight - baseH) / 2f;
        }
        float scaledW = baseW * scaleX;
        float scaledH = baseH * scaleY;
        if (boxOut != null) { boxOut[0] = Math.abs(scaledW); boxOut[1] = Math.abs(scaledH); }

        float cos = (float) Math.cos(rotRadians);
        float sin = (float) Math.sin(rotRadians);

        // Pivot is ONLY the transform origin for scale and rotation (like CSS
        // transform-origin / Android View.setPivotX). It must NOT move the clip:
        // PosX/PosY is always the canvas position of the clip's UNSCALED, unrotated
        // top-left corner, regardless of pivot. Normalized pivot: [0, 1],
        // 0 = left/top, 1 = right/bottom.
        float halfW = scaledW / 2f;
        float halfH = scaledH / 2f;

        // Pivot point in canvas pixel space. It is located on the UNSCALED clip, so it
        // stays fixed while scale and rotation are applied around it.
        float pivotCanvasX = posX + pivotX * baseW;
        float pivotCanvasY = posY + pivotY * baseH;

        // Vector from pivot to quad center after scaling about the pivot, then rotated
        // about the pivot by rotRadians to get the final center.
        float toCenterX = (0.5f - pivotX) * scaledW;
        float toCenterY = (0.5f - pivotY) * scaledH;
        float rotatedOffsetX = toCenterX * cos - toCenterY * sin;
        float rotatedOffsetY = toCenterX * sin + toCenterY * cos;
        float centerX = pivotCanvasX + rotatedOffsetX;
        float centerY = pivotCanvasY + rotatedOffsetY;

        // Model matrix for a unit quad spanning (-1,-1)..(1,1): rotate + scale
        // by the clip's own half-extents, then translate to its center.
        // Column-major (index = column*4 + row), same layout glUniformMatrix4fv expects.
        float[] model = new float[16];
        model[0] = halfW * cos;   model[1] = halfW * sin;   model[2] = 0; model[3] = 0;
        model[4] = -halfH * sin;  model[5] = halfH * cos;   model[6] = 0; model[7] = 0;
        model[8] = 0;             model[9] = 0;             model[10] = 1; model[11] = 0;
        model[12] = centerX;      model[13] = centerY;      model[14] = 0; model[15] = 1;

        float[] mvp = new float[16];
        float[] corners = perspectiveAt(clip, outputTimeSeconds);
        if (corners != null) multiplyMM(model, model, Perspective.quadMatrix(corners));
        multiplyMM(mvp, projection, model);
        return mvp;
    }


    // ---- Minimal platform-neutral 4x4 matrix math (column-major, OpenGL layout) -
    // Deliberately not android.opengl.Matrix: that class doesn't exist on desktop,
    // and this class needs to stay usable from a future desktop OpenGLEditNative.

    public static void orthoM(float[] m, float left, float right, float bottom, float top, float near, float far) {
        float rWidth = 1.0f / (right - left);
        float rHeight = 1.0f / (top - bottom);
        float rDepth = 1.0f / (far - near);
        java.util.Arrays.fill(m, 0f);
        m[0] = 2.0f * rWidth;
        m[5] = 2.0f * rHeight;
        m[10] = -2.0f * rDepth;
        m[12] = -(right + left) * rWidth;
        m[13] = -(top + bottom) * rHeight;
        m[14] = -(far + near) * rDepth;
        m[15] = 1.0f;
    }

    /** result = lhs * rhs. result must not alias lhs or rhs. */
    public static void multiplyMM(float[] result, float[] lhs, float[] rhs) {
        float[] tmp = new float[16];
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0f;
                for (int k = 0; k < 4; k++) {
                    sum += lhs[k * 4 + row] * rhs[col * 4 + k];
                }
                tmp[col * 4 + row] = sum;
            }
        }
        System.arraycopy(tmp, 0, result, 0, 16);
    }
}
