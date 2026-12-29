package com.vanvatcorporation.doubleclips.ui.components;

import com.vanvatcorporation.doubleclips.ui.renderer.PreviewClient;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The pictures of the transition, effect and animation pickers' tiles, made by the REAL renderer in the preview worker (see
 * TileRenderer): a tile is the style exactly as it plays in the preview and the export. Frames are made on request
 * and kept for the session, so a picker opens at once the second time.
 *
 * <p>The {@code ...Still} methods are instant and safe on the FX thread (a neutral square until the frames exist);
 * the {@code ...Loop} methods wait for the worker and belong off the FX thread (TilePreviewAnimator / TileGridDialog
 * call them there). Both return nothing for a style the renderer does not draw, or while there is no GPU worker.
 */
public final class GpuTilePreviews {

    /** Pictures are made in the tile's own size and shape, so they fill it. */
    public static final int WIDTH = TileGridDialog.TILE_WIDTH, HEIGHT = TileGridDialog.PICTURE_HEIGHT;
    /** Transition: frames from progress 0 to 1, plus a short rest on A and on B; the loop then goes on from B into A. */
    private static final int TRANSITION_RAMP = 20, TRANSITION_REST = 3;
    /** Effect: frames over its 2.4 s loop (12 per second, the tiles' clock). */
    private static final int EFFECT_FRAMES = 29, EFFECT_STILL_FRAME = 11;
    /** In / Out animation: frames per second of its loop, which lasts the animation's own default duration (what a clip gets when it is picked) and a rest. */
    public static final int ANIMATION_FPS = 20;

    private final Supplier<PreviewClient> clientSource;
    private final ConcurrentHashMap<String, Image[]> made = new ConcurrentHashMap<>();
    private volatile Image placeholder;

    public GpuTilePreviews(Supplier<PreviewClient> clientSource) {
        this.clientSource = clientSource;
    }

    // ---- effects ----------------------------------------------------------------------------------

    public Image effectStill(String style, float intensity) {
        Image[] frames = made.get(effectKey(style, intensity));
        return frames == null ? placeholder() : frames[Math.min(EFFECT_STILL_FRAME, frames.length - 1)];
    }

    /** The loop of an effect (its frames in order), or null. Blocks until the worker has made it. */
    public Image[] effectLoop(String style, float intensity) {
        return frames("effect", style, intensity, EFFECT_FRAMES, effectKey(style, intensity));
    }

    private static String effectKey(String style, float intensity) {
        return "effect|" + style + "|" + Math.round(intensity * 100f);
    }

    // ---- transitions ------------------------------------------------------------------------------

    /** Part way through the transition, or a neutral square until the frames exist. */
    public Image transitionStill(String style) {
        Image[] frames = made.get(transitionKey(style));
        if (frames == null) return placeholder();
        com.vanvatcorporation.doubleclips.TransitionStyle data = com.vanvatcorporation.doubleclips.TransitionStyleLoader.get(style);
        return frames[data == null ? frames.length / 2 : Math.round((frames.length - 1) * data.stillProgress())];
    }

    /** The loop of a transition: rest on A, A into B, rest on B, then the same transition forward again from B into A, so it never jumps or runs backwards. Null for a style the renderer does not draw. Blocks. */
    public Image[] transitionLoop(String style) {
        Image[] ramp = frames("transition", style, 1f, TRANSITION_RAMP, transitionKey(style));
        if (ramp == null) return null;
        Image[] back = frames("transition-back", style, 1f, TRANSITION_RAMP, "transition-back|" + style);
        if (back == null) return null;
        int oneWay = ramp.length + 2 * TRANSITION_REST;
        Image[] loop = new Image[oneWay * 2];
        for (int i = 0; i < oneWay; i++) {
            int at = Math.max(0, Math.min(ramp.length - 1, i - TRANSITION_REST));
            loop[i] = ramp[at];
            loop[oneWay + i] = back[at];
        }
        return loop;
    }

    private static String transitionKey(String style) {
        return "transition|" + style;
    }

    // ---- In / Out animations ----------------------------------------------------------------------

    /** Part way through the animation, or a neutral picture until the frames exist. */
    public Image animationStill(String id) {
        Image[] frames = made.get("animation|" + id);
        return frames == null ? placeholder() : frames[frames.length / 3];
    }

    /** The loop of an In / Out animation, drawn on a picture that fills the tile, or null. Blocks. */
    public Image[] animationLoop(String id) {
        if (com.vanvatcorporation.doubleclips.AnimationChoices.NONE.equals(id)) return frames("animation", id, 1f, 1, "animation|" + id);
        com.vanvatcorporation.doubleclips.ClipAnimation animation = com.vanvatcorporation.doubleclips.ClipAnimationLoader.get(id);
        if (animation == null) return null;
        float seconds = Math.max(0.1f, animation.getDefaultDuration()) + com.vanvatcorporation.doubleclips.TileRenderer.ANIMATION_REST_SECONDS;
        return frames("animation", id, 1f, Math.min(200, Math.round(seconds * ANIMATION_FPS)), "animation|" + id);
    }

    // ---- text animations --------------------------------------------------------------------------

    private static String textKey(com.vanvatcorporation.doubleclips.ClipAnimation.Direction part, String id) { return "text-" + part.json + "|" + id; }

    /** The letters part way through the In, Out or Loop of a text animation, or a neutral picture until the frames exist. */
    public Image textStill(com.vanvatcorporation.doubleclips.ClipAnimation.Direction part, String id) {
        Image[] frames = made.get(textKey(part, id));
        return frames == null ? placeholder() : frames[frames.length / 3];
    }

    /** The loop of a text animation's In, Out or Loop at {@link #ANIMATION_FPS}, or null. Blocks. */
    public Image[] textLoop(com.vanvatcorporation.doubleclips.ClipAnimation.Direction part, String id) {
        if (com.vanvatcorporation.doubleclips.AnimationChoices.NONE.equals(id)) return frames("text-" + part.json, id, 1f, 1, textKey(part, id));
        com.vanvatcorporation.doubleclips.SharedPackage.TextAnimation animation = com.vanvatcorporation.doubleclips.SharedPackage.textAnimation(id);
        if (animation == null) return null;
        float seconds = animation.defaultSeconds(part)
                + (part == com.vanvatcorporation.doubleclips.ClipAnimation.Direction.LOOP ? 0f : com.vanvatcorporation.doubleclips.TileRenderer.ANIMATION_REST_SECONDS);
        return frames("text-" + part.json, id, 1f, Math.max(2, Math.min(200, Math.round(seconds * ANIMATION_FPS))), textKey(part, id));
    }

    // ---- the worker -------------------------------------------------------------------------------

    private Image[] frames(String kind, String style, float intensity, int count, String key) {
        Image[] cached = made.get(key);
        if (cached != null) return cached;
        PreviewClient client = clientSource.get();
        if (client == null) return null;
        byte[][] raw;
        try {
            raw = client.requestTile(kind, style, intensity, WIDTH, HEIGHT, count).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
        if (raw == null) return null;
        Image[] images = new Image[raw.length];
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == null) return null;
            WritableImage image = new WritableImage(WIDTH, HEIGHT);
            image.getPixelWriter().setPixels(0, 0, WIDTH, HEIGHT, PixelFormat.getByteBgraInstance(), raw[i], 0, WIDTH * 4);
            images[i] = image;
        }
        made.put(key, images);
        return images;
    }

    private Image placeholder() {
        Image p = placeholder;
        if (p == null) {
            WritableImage image = new WritableImage(WIDTH, HEIGHT);
            int[] argb = new int[WIDTH * HEIGHT];
            java.util.Arrays.fill(argb, 0xFF2A2A2E);
            image.getPixelWriter().setPixels(0, 0, WIDTH, HEIGHT, PixelFormat.getIntArgbInstance(), argb, 0, WIDTH);
            placeholder = p = image;
        }
        return p;
    }
}
