package com.vanvatcorporation.doubleclips.data.editing;

import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.UnknownKeysHolder;

import com.google.gson.annotations.Expose;
import java.io.Serializable;

public class TransitionClip implements Serializable, UnknownKeysHolder {
    /** Keys of this object's JSON that no field maps to (another platform's), kept across a save. See {@link UnknownKeysHolder}. */
    private transient JsonObject unknownKeys;
    @Override public JsonObject getUnknownKeys() { return unknownKeys; }
    @Override public void setUnknownKeys(JsonObject keys) { unknownKeys = keys; }

    @Expose
    public int trackIndex;
    @Expose
    public float startTime;
    @Expose
    public float duration;

    @Expose
    public EffectTemplate effect;

    @Expose
    public TransitionMode mode;

    /**
     * Seconds from the cut to the middle of the blend, used when {@link #custom} is on. Null in a file made before it existed: OVERLAP
     * ran up to the cut then (see {@link #timing}). Every transition written since has a number here.
     */
    @Expose
    public Float offset;
    /** The Custom mode: {@link #offset} says where the blend sits. A separate flag, because older versions fail on a mode they don't know (they play Overlap). */
    @Expose
    public boolean custom;

    /** When the blend happens. Ask this, not {@link #mode}. */
    public com.vanvatcorporation.doubleclips.TransitionTiming.Mode timing() {
        if (custom) return com.vanvatcorporation.doubleclips.TransitionTiming.Mode.CUSTOM;
        if (mode == null) return com.vanvatcorporation.doubleclips.TransitionTiming.Mode.OVERLAP;
        if (mode == TransitionMode.OVERLAP && offset == null) return com.vanvatcorporation.doubleclips.TransitionTiming.Mode.END_FIRST;
        return com.vanvatcorporation.doubleclips.TransitionTiming.Mode.valueOf(mode.name());
    }

    /** How far the looks of its two sides go: {@code effect.params["intensity"]}, 1 = as designed. */
    public float strength() { return effect == null ? 1f : AnimStrength.clamp(effect.intensity()); }

    /** The custom offset, 0 when there is none. */
    public float offsetSeconds() { return offset == null ? 0f : offset; }

    /** Chooses the mode; {@code offsetSeconds} counts for CUSTOM only. */
    public void setTiming(com.vanvatcorporation.doubleclips.TransitionTiming.Mode chosen, float offsetSeconds) {
        custom = chosen == com.vanvatcorporation.doubleclips.TransitionTiming.Mode.CUSTOM;
        mode = custom ? TransitionMode.OVERLAP : TransitionMode.valueOf(chosen.name());
        offset = custom ? offsetSeconds : 0f;
    }

    /** The longest this transition may be between clips of these lengths. */
    public float maxDuration(float aDuration, float bDuration) {
        return com.vanvatcorporation.doubleclips.TransitionTiming.maxDuration(timing(), aDuration, bDuration, offsetSeconds());
    }

    /** Where the blend is on the timeline, or null when it is too short to draw. */
    public com.vanvatcorporation.doubleclips.TransitionTiming.Window window(float aStart, float aDuration, float bDuration) {
        return com.vanvatcorporation.doubleclips.TransitionTiming.window(timing(), aStart, aDuration, bDuration, duration, offsetSeconds());
    }

    /** Copies when the blend happens (the mode and the offset) from {@code other}. */
    public void copyTimingFrom(TransitionClip other) {
        mode = other.mode;
        offset = other.offset;
        custom = other.custom;
    }

    public TransitionClip(Clip clipA, Clip clipB, float transitionDuration) {
        trackIndex = clipA.trackIndex;
        startTime = clipB.startTime - transitionDuration / 2;
        duration = transitionDuration;
        effect = new EffectTemplate("none", transitionDuration, startTime);
        mode = TransitionMode.OVERLAP;
        offset = 0f;
    }

    /** A copy that shares nothing with {@code other}: a copied / split clip must never edit its source's transition. */
    public TransitionClip(TransitionClip other) {
        copyUnknownKeysFrom(other);
        trackIndex = other.trackIndex;
        startTime = other.startTime;
        duration = other.duration;
        effect = other.effect == null ? null : new EffectTemplate(other.effect);
        copyTimingFrom(other);
    }

    public TransitionClip(Clip clipA) {
        trackIndex = clipA.trackIndex;
        startTime = 0;
        duration = 0;
        effect = new EffectTemplate("none", 0, startTime);
        mode = TransitionMode.OVERLAP;
        offset = 0f;
    }

    public enum TransitionMode {
        END_FIRST,
        OVERLAP,
        BEGIN_SECOND
    }
}
