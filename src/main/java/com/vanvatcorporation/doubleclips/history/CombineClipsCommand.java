package com.vanvatcorporation.doubleclips.history;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

/**
 * Joins two clips (see {@link com.vanvatcorporation.doubleclips.data.editing.ClipCombiner}) as one undo step. The joined clip is a new
 * object; the two clips it replaces are never edited, so Undo puts back exactly what was there, and Redo puts back the SAME joined
 * clip (anything recorded after it keeps pointing at a clip that exists).
 */
public class CombineClipsCommand implements Command {
    private final Timeline timeline;
    private final Clip left, right, merged;
    private final Runnable onUpdate;

    public CombineClipsCommand(Timeline timeline, Clip left, Clip right, Clip merged, Runnable onUpdate) {
        this.timeline = timeline;
        this.left = left;
        this.right = right;
        this.merged = merged;
        this.onUpdate = onUpdate;
    }

    public Clip merged() { return merged; }

    private Track track() { return timeline.tracks.get(left.trackIndex); }

    @Override
    public void execute() {
        Track track = track();
        track.removeClip(left);
        track.removeClip(right);
        track.addClip(merged);
        track.sortClips();
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public void undo() {
        Track track = track();
        track.removeClip(merged);
        track.addClip(left);
        track.addClip(right);
        track.sortClips();
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public String getName() {
        return "Join Clips: " + left.getClipName();
    }
}
