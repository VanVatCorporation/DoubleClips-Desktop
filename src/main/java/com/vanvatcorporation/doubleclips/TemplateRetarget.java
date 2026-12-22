package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;

/**
 * Putting the user's media into a template clip (iOS: TemplateRenderer.retarget and the trim rules). Pure maths on
 * {@link Clip}: no files, no UI.
 * <ul>
 *   <li>{@link #retarget}: the template clip's frame stays as it is and the new media is cut to fill it, centred, so a tall
 *       photo in a wide quarter of the canvas stays in its quarter.</li>
 *   <li>{@link #fitVideo} / {@link #fitImage}: which part of the media plays, capped at the slot's length.</li>
 * </ul>
 */
public final class TemplateRetarget {
    private TemplateRetarget() {}

    // ---- the box ------------------------------------------------------------------------------------------

    /**
     * The corners TL, TR, BR, BL of a clip's box in canvas pixels (y down) as x0,y0,x1,y1,..., for the box size
     * {@code baseW x baseH} and the look {@code p}. The same maths as OpenGLEdit.buildClipMvp (and the preview gizmo,
     * and iOS ClipGeometry): PosX / PosY is the UNSCALED, unrotated top-left corner; scale and rotation turn around
     * the pivot, which is a 0..1 point of the box.
     */
    static double[] quad(double baseW, double baseH, VideoProperties p) {
        double scaledW = baseW * p.valueScaleX;
        double scaledH = baseH * p.valueScaleY;
        double px = p.valuePivotX, py = p.valuePivotY;
        double pivotX = p.valuePosX + px * baseW;
        double pivotY = p.valuePosY + py * baseH;
        double theta = Math.toRadians(p.valueRot);   // OpenGLEdit reads RotInRadians = toRadians(valueRot)
        double c = Math.cos(theta), s = Math.sin(theta);
        double[][] uv = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        double[] out = new double[8];
        for (int i = 0; i < 4; i++) {
            double x = (uv[i][0] - px) * scaledW;
            double y = (uv[i][1] - py) * scaledH;
            out[i * 2] = pivotX + x * c - y * s;
            out[i * 2 + 1] = pivotY + x * s + y * c;
        }
        return out;
    }

    /** The box of a video / image clip with the look {@code p}; null for any other clip type. */
    public static double[] quad(Clip clip, VideoProperties p, int canvasW, int canvasH, boolean stretchToFull) {
        if (clip.type != ClipType.VIDEO && clip.type != ClipType.IMAGE) return null;
        // Stretch-to-fit draws every clip across the canvas; a clip without a stored size uses the canvas too.
        double baseW = stretchToFull ? canvasW : (clip.width > 0 ? clip.width : canvasW);
        double baseH = stretchToFull ? canvasH : (clip.height > 0 ? clip.height : canvasH);
        return quad(baseW, baseH, p);
    }

    /** The middle of the box: the midpoint of the TL and BR corners. */
    static double[] centre(double[] q) {
        return new double[]{(q[0] + q[4]) / 2.0, (q[1] + q[5]) / 2.0};
    }

    // ---- retarget -----------------------------------------------------------------------------------------

    /**
     * Puts media of this size in the clip's frame. The frame, and with it the place, the keyframes, the masks and the animations,
     * stays exactly the template's; the picture is cut to fill it, centred ({@link FrameFill}). Nothing happens for a media of
     * unknown size. With stretch-to-fit (or a frame of unknown size) the clip simply takes the media's size.
     */
    public static void retarget(Clip clip, int mediaW, int mediaH, boolean stretchToFull) {
        if (mediaW <= 0 || mediaH <= 0) return;
        boolean framed = !stretchToFull && clip.width > 0 && clip.height > 0;
        if (!framed) {
            clip.width = mediaW;
            clip.height = mediaH;
        }
        clip.mediaWidth = framed ? mediaW : 0;
        clip.mediaHeight = framed ? mediaH : 0;
    }

    // ---- what plays ---------------------------------------------------------------------------------------

    /** The shortest a clip may be (seconds). */
    public static final float MIN_LENGTH = 0.05f;

    /**
     * A video in a slot. {@code slotDuration} is the slot's TIMELINE length; {@code startTrim} / {@code endTrim} are the
     * user's choice in SOURCE seconds (endTrim <= startTrim = "to the end"). The clip keeps its own speed: at 2x a 4 s slot
     * holds 8 s of the source, so the source part is cut to what fits. A video shorter than the slot simply ends early
     * (nothing after it moves). Set {@code clip.type} first: the length follows the speed only for video.
     */
    public static void fitVideo(Clip clip, double mediaDuration, boolean hasAudio, double slotDuration, double startTrim, double endTrim) {
        final float total = (float) Math.max(MIN_LENGTH, mediaDuration);
        final float start = Math.min(Math.max(0f, (float) startTrim), Math.max(0f, total - MIN_LENGTH));
        final float available = total - start;
        final float wanted = endTrim > startTrim ? (float) (endTrim - startTrim) : available;
        float span = Math.max(MIN_LENGTH, Math.min(wanted, available));

        clip.originalDuration = total;
        clip.startClipTrim = start;
        clip.endClipTrim = Math.max(0f, total - start - span);

        // The timeline length of that part at the clip's speed. Too long for the slot: keep only the source the slot holds.
        final float slot = (float) slotDuration;
        if (clip.fittedDuration() > slot) {
            double source = clip.timeMap().sourceOffset(slot);
            span = (float) Math.max(MIN_LENGTH, Math.min(span, source));
            clip.endClipTrim = Math.max(0f, total - start - span);
        }
        clip.setDuration(Math.max(MIN_LENGTH, Math.min(clip.fittedDuration(), slot)));
        clip.isClipHasAudio = hasAudio;
        clip.videoProperties.valueVolume = hasAudio ? 1f : 0f;
    }

    /** A still lasts the slot's whole length, and has no sound. */
    public static void fitImage(Clip clip, double slotDuration) {
        final float slot = (float) slotDuration;
        clip.originalDuration = slot;
        clip.startClipTrim = 0f;
        clip.endClipTrim = 0f;
        clip.setDuration(slot);
        clip.isClipHasAudio = false;
        clip.videoProperties.valueVolume = 0f;
    }
}
