package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.EffectTemplate;
import com.vanvatcorporation.doubleclips.data.editing.TransitionClip;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What makes a transition look the way it does (style, duration, mode and custom offset, style settings), kept apart from where it sits, so it can be
 * copied onto other transitions ("Apply to all") and put back for undo. No UI classes, so it is testable.
 */
public final class TransitionLook {
    private final boolean hadEffect;
    private final String style;
    private final float effectDuration;
    private final float duration;
    private final TransitionClip.TransitionMode mode;
    private final Float offset;
    private final boolean custom;
    private final Map<String, Object> params;

    private TransitionLook(TransitionClip tc) {
        EffectTemplate e = tc.effect;
        hadEffect = e != null;
        style = e != null ? e.style : null;
        effectDuration = e != null ? e.duration : 0f;
        params = e != null && e.params != null ? new LinkedHashMap<>(e.params) : null;
        duration = tc.duration;
        mode = tc.mode;
        offset = tc.offset;
        custom = tc.custom;
    }

    /** The look of {@code tc} right now. */
    public static TransitionLook of(TransitionClip tc) {
        return new TransitionLook(tc);
    }

    /** Gives {@code target} this look exactly (an undo puts a saved look back). Its position (start time, track) is not touched. */
    public void applyTo(TransitionClip target) {
        applyTo(target, Float.POSITIVE_INFINITY);
    }

    /**
     * Gives {@code target} this look with its duration limited to {@code maxDuration} (what fits between the target's own
     * clips, see {@link TransitionTiming#maxDuration}). Its position (start time, track) is not touched.
     */
    public void applyTo(TransitionClip target, float maxDuration) {
        float limit = maxDuration > 0f ? maxDuration : 0f;
        target.duration = Math.min(duration, limit);
        target.mode = mode;
        target.offset = offset;
        target.custom = custom;
        if (!hadEffect) {
            target.effect = null;
            return;
        }
        float effectLength = Math.min(effectDuration, limit);
        if (target.effect == null) target.effect = new EffectTemplate(style, effectLength, target.startTime);
        target.effect.style = style;
        target.effect.duration = effectLength;
        target.effect.params = params == null ? null : new LinkedHashMap<>(params);
    }
}
