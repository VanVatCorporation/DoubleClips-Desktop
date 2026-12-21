package com.vanvatcorporation.doubleclips.history;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.KeyframeCut;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.TransitionClip;
import com.vanvatcorporation.doubleclips.data.editing.Track;

public class SplitClipCommand implements Command {
    private final Timeline timeline;
    private final Clip originalClip;
    private final float splitTime;
    private final float oldDuration;
    private final float oldStartClipTrim;
    private final float oldEndClipTrim;
    private final TransitionClip oldEndTransition;
    private final boolean oldEndTransitionEnabled;
    private final float oldAudioFadeOut;
    private Clip secondPart;
    private final int frameRate;
    private final Runnable onUpdate;

    /** True when {@code time} falls strictly inside the clip, so both parts have a length. */
    public static boolean canSplit(Clip clip, float time) {
        return clip != null && time > clip.startTime && time < clip.startTime + clip.duration;
    }

    public SplitClipCommand(Timeline timeline, Clip clip, float splitTime, int frameRate, Runnable onUpdate) {
        this.timeline = timeline;
        this.originalClip = clip;
        this.splitTime = splitTime;
        this.oldDuration = clip.duration;
        this.oldStartClipTrim = clip.startClipTrim;
        this.oldEndClipTrim = clip.endClipTrim;
        this.oldEndTransition = clip.endTransition;
        this.oldEndTransitionEnabled = clip.endTransitionEnabled;
        this.oldAudioFadeOut = clip.audioFadeOut;
        this.frameRate = frameRate;
        this.onUpdate = onUpdate;
    }

    /** The right-hand part (null until the command has run). */
    public Clip getSecondPart() { return secondPart; }

    @Override
    public void execute() {
        Track track = timeline.tracks.get(originalClip.trackIndex);
        float localSplitTime = originalClip.getLocalClipTime(splitTime);

        if (secondPart == null) {
            secondPart = new Clip(originalClip);
            // Keys are in clip-local seconds: the second part starts localSplitTime later, so its keys move back by as much
            // (only once - a redo reuses this part as it is).
            secondPart.shiftLocalKeys(-localSplitTime, frameRate);
            KeyframeCut.foldStart(secondPart, frameRate);   // none is left at a negative time
        }

        // The transition at the END of the clip goes with the end: the second part keeps its own copy of it, and the first part
        // starts a fresh one at the new cut (the editor makes it when the two pieces touch). Nothing is shared between pieces.
        originalClip.endTransition = null;
        originalClip.endTransitionEnabled = false;
        // The fade-in belongs to the first part and the fade-out to the second (the cut itself stays a plain join).
        secondPart.audioFadeIn = 0f;
        originalClip.audioFadeOut = 0f;

        // Secondary part
        secondPart.startTime = splitTime;
        // The split point in SOURCE seconds: the speed (a number or a curve) decides how much source the first part uses.
        double consumed = originalClip.timeMap().sourceOffset(localSplitTime);
        boolean reversedVideo = originalClip.playsBackwards();
        if (reversedVideo) {
            // A reversed video plays its used range backwards, so the part on the LEFT of the cut is the source's LATER half:
            // it keeps the end trim and starts (in source terms) at the split point; the right part plays what is before it.
            float splitSource = (originalClip.originalDuration - oldEndClipTrim) - (float) consumed;
            secondPart.setStartClipTrim(oldStartClipTrim);
            secondPart.setEndClipTrim(originalClip.originalDuration - splitSource);

            originalClip.setStartClipTrim(splitSource);
        } else {
            float splitSource = oldStartClipTrim + (float) consumed;
            secondPart.setStartClipTrim(splitSource);
            secondPart.setEndClipTrim(oldEndClipTrim);

            // Primary part
            originalClip.setEndClipTrim(originalClip.originalDuration - splitSource);
        }

        track.addClip(secondPart);
        track.sortClips();
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public void undo() {
        Track track = timeline.tracks.get(originalClip.trackIndex);
        track.removeClip(secondPart);
        
        originalClip.startClipTrim = oldStartClipTrim;
        originalClip.endClipTrim = oldEndClipTrim;
        originalClip.duration = oldDuration;
        originalClip.endTransition = oldEndTransition;
        originalClip.endTransitionEnabled = oldEndTransitionEnabled;
        originalClip.audioFadeOut = oldAudioFadeOut;
        
        track.sortClips();
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public String getName() {
        return "Split Clip: " + originalClip.getClipName();
    }
}
