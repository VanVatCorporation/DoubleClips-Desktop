package com.vanvatcorporation.doubleclips.history;

import com.vanvatcorporation.doubleclips.data.editing.AudioFx;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

/**
 * "Detach audio": a video clip's sound becomes a clip of its own (an audio clip of the same file, the same part, speed, volume and
 * audio effects, starting at the same time) on the first track where it fits, and the video itself is muted. One undo step.
 */
public class DetachAudioCommand implements Command {
    private final Timeline timeline;
    private final Clip video;
    private final Runnable onUpdate;
    private Clip audio;
    private int audioTrack = -1;
    private boolean addedTrack;
    private boolean wasMuted;

    public DetachAudioCommand(Timeline timeline, Clip video, Runnable onUpdate) {
        this.timeline = timeline;
        this.video = video;
        this.onUpdate = onUpdate;
    }

    /**
     * A video whose file has sound. Muted or not: detaching takes the sound out of this clip either way (the new audio clip plays;
     * the video stays muted). A reversed video gives a reversed audio clip; from then on the two are separate clips, so reversing the
     * video again doesn't touch the audio.
     */
    public static boolean canDetach(Clip clip) {
        return clip != null && clip.type == ClipType.VIDEO && clip.isClipHasAudio() && clip.duration > 0;
    }

    private static boolean fits(Track track, Clip clip) {
        for (Clip other : track.clips) {
            if (other.type != ClipType.AUDIO) return false;                 // audio sits on audio tracks
            if (clip.startTime < other.startTime + other.duration - 1e-4f && other.startTime < clip.startTime + clip.duration - 1e-4f) return false;
        }
        return true;
    }

    @Override
    public void execute() {
        if (audio == null) {
            audio = new Clip(video);
            audio.type = ClipType.AUDIO;
            audio.isClipHasAudio = true;
            audio.isMute = false;
            audio.isReverse = video.isReverse;            // the sound plays as it did inside the video
            audio.reversedCopy = null;                     // the reversed picture copy belongs to the video
            audio.groupId = null;
            // Nothing of the picture comes along.
            audio.chromaKeys = new java.util.ArrayList<>();
            audio.masks = new java.util.ArrayList<>();
            audio.clipEffect = null;
            audio.removeBackground = false;
            audio.endTransition = null;
            audio.endTransitionEnabled = false;
            audio.opticalFlow = null;
            audio.velocityEffect = null;
            audio.colorGrade = null;
            audio.motionBlur = null;
            audio.motionTracking = null;
            AudioFx.migrate(audio);
        }
        Track target = null;
        for (int i = 0; i < timeline.tracks.size(); i++) {
            Track t = timeline.tracks.get(i);
            if (i != video.trackIndex && fits(t, audio)) { target = t; audioTrack = i; break; }
        }
        addedTrack = false;
        if (target == null) {
            target = new Track();
            timeline.addTrack(target);
            audioTrack = timeline.tracks.size() - 1;
            addedTrack = true;
        }
        target.addClip(audio);
        target.sortClips();
        wasMuted = video.isMute;
        video.isMute = true;
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public void undo() {
        if (audioTrack >= 0 && audioTrack < timeline.tracks.size()) {
            Track t = timeline.tracks.get(audioTrack);
            t.removeClip(audio);
            if (addedTrack && t.clips.isEmpty() && audioTrack == timeline.tracks.size() - 1) timeline.tracks.remove(audioTrack);
        }
        video.isMute = wasMuted;
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public String getName() {
        return "Detach audio: " + video.getClipName();
    }
}
