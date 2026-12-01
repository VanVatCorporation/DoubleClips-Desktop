package com.vanvatcorporation.doubleclips.history;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;

public class TrimClipCommand implements Command {
    private final Timeline timeline;
    private final Clip clip;
    private final Runnable onUpdate;
    private final int frameRate;

    private final float oldStartTime, newStartTime;
    private final float oldDuration, newDuration;
    private final float oldStartTrim, newStartTrim;
    private final float oldEndTrim, newEndTrim;

    public TrimClipCommand(Timeline timeline, Clip clip,
                           float oldStartTime, float newStartTime,
                           float oldDuration, float newDuration,
                           float oldStartTrim, float newStartTrim,
                           float oldEndTrim, float newEndTrim,
                           int frameRate,
                           Runnable onUpdate) {
        this.timeline = timeline;
        this.clip = clip;
        this.oldStartTime = oldStartTime;
        this.newStartTime = newStartTime;
        this.oldDuration = oldDuration;
        this.newDuration = newDuration;
        this.oldStartTrim = oldStartTrim;
        this.newStartTrim = newStartTrim;
        this.oldEndTrim = oldEndTrim;
        this.newEndTrim = newEndTrim;
        this.frameRate = frameRate;
        this.onUpdate = onUpdate;
    }

    @Override
    public void execute() {
        clip.startTime = newStartTime;
        clip.duration = newDuration;
        clip.startClipTrim = newStartTrim;
        clip.endClipTrim = newEndTrim;
        // A left-edge trim moves the start; the keys (clip-local seconds) move back by as much so they stay on the same content.
        clip.shiftLocalKeys(oldStartTime - newStartTime, frameRate);
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public void undo() {
        clip.startTime = oldStartTime;
        clip.duration = oldDuration;
        clip.startClipTrim = oldStartTrim;
        clip.endClipTrim = oldEndTrim;
        clip.shiftLocalKeys(newStartTime - oldStartTime, frameRate);
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public String getName() {
        return "Trim Clip: " + clip.getClipName();
    }
}
