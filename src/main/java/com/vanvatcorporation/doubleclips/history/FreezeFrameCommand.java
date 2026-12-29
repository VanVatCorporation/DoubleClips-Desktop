package com.vanvatcorporation.doubleclips.history;

import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty;
import com.vanvatcorporation.doubleclips.data.editing.AnimationClip;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Freeze frame: the picture of the clip at the playhead is held for {@code hold} seconds, inserted at the playhead. The clip is cut
 * there (when the playhead is inside it), the hold goes between the two halves, and everything on that track from the playhead on moves
 * later by the hold (a ripple, like CapCut). The hold is a copy of the clip that plays its source at a speed so low that it stays on one
 * frame, with no sound, no animation and no keyframes, wearing the clip's look at that moment.
 */
public class FreezeFrameCommand implements Command {
    /** Source seconds per second of the hold: effectively one frame. */
    public static final float HOLD_SPEED = 0.001f;
    public static final float DEFAULT_HOLD = 3f;

    private final Timeline timeline;
    private final Clip source;
    private final float time;
    private final float hold;
    private final int frameRate;
    private final Runnable onUpdate;
    private Clip freeze;
    private SplitClipCommand split;
    private final List<Clip> moved = new ArrayList<>();

    /** Frozen: a (forward) video clip with the playhead on it, not on its very end. */
    public static boolean canFreeze(Clip clip, float time) {
        return clip != null && clip.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.VIDEO && !clip.playsBackwards()
                && time >= clip.startTime && time < clip.startTime + clip.duration;
    }

    public FreezeFrameCommand(Timeline timeline, Clip clip, float time, float hold, int frameRate, Runnable onUpdate) {
        this.timeline = timeline;
        this.source = clip;
        this.time = time;
        this.hold = hold;
        this.frameRate = frameRate;
        this.onUpdate = onUpdate;
    }

    @Override
    public void execute() {
        Track track = timeline.tracks.get(source.trackIndex);
        if (freeze == null) freeze = makeFreeze();
        boolean cut = SplitClipCommand.canSplit(source, time);
        if (cut) {
            split = new SplitClipCommand(timeline, source, time, frameRate, null);
            split.execute();
        }
        moved.clear();
        for (Clip c : track.clips) {
            if (c != freeze && c.startTime >= time - 1e-4f && c != source) {
                // the right half (it starts at the cut) and everything after it
                c.startTime += hold;
                moved.add(c);
            } else if (c == source && !cut && source.startTime >= time - 1e-4f) {
                c.startTime += hold;   // the playhead is on the clip's very start: the clip itself moves
                moved.add(c);
            }
        }
        track.addClip(freeze);
        track.sortClips();
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public void undo() {
        Track track = timeline.tracks.get(source.trackIndex);
        track.removeClip(freeze);
        for (Clip c : moved) c.startTime -= hold;
        moved.clear();
        if (split != null) split.undo();
        track.sortClips();
        if (onUpdate != null) onUpdate.run();
    }

    private Clip makeFreeze() {
        double sourceSecond = source.startClipTrim + source.timeMap().sourceOffset(source.getLocalClipTime(time));
        Clip f = new Clip(source);
        f.videoProperties = source.keyframes.resolve(source, time);   // the look at that moment, now plain values
        f.videoProperties.valueSpeed = HOLD_SPEED;
        f.videoProperties.valueVolume = 0f;
        f.keyframes = new AnimatedProperty();
        f.inAnimation = new AnimationClip("none", 0f);
        f.outAnimation = new AnimationClip("none", 0f);
        f.comboAnimation = new AnimationClip("none", 0f);
        f.endTransition = null;
        f.endTransitionEnabled = false;
        f.audioFadeIn = 0f;
        f.audioFadeOut = 0f;
        f.isMute = true;
        f.opticalFlow = null;
        f.velocityEffect = null;
        if (f.colorGrade != null) f.colorGrade = f.colorGrade.frozenAt(source.getLocalClipTime(time));
        f.motionTracking = null;
        f.groupId = null;
        f.startTime = time;
        f.duration = hold;
        f.startClipTrim = (float) sourceSecond;
        f.endClipTrim = Math.max(0f, source.originalDuration - (float) sourceSecond - hold * HOLD_SPEED);
        return f;
    }

    @Override
    public String getName() {
        return "Freeze Frame";
    }
}
