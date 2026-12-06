package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.helper.IOHelper;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * The audio of a part of the timeline, ready to send to speech-to-text: the SAME mix the export makes (clip speed, volume, a muted
 * track ...), cut to the range, mono 16 kHz AAC (small to upload, and what the recogniser wants anyway).
 */
public final class CaptionAudio {
    private CaptionAudio() {}

    /** The range has nothing to hear (no audio clip in it). */
    public static final class NoAudioException extends IOException {
        public NoAudioException() { super("There is no audio in that part of the timeline."); }
    }

    /** A copy of the timeline's track layout holding only {@code keep}, so the export's mix of it hears only those clips. */
    public static Timeline onlyClips(Timeline source, Set<Clip> keep) {
        Timeline sub = new Timeline();
        for (Track original : source.tracks) {
            Track t = new Track();
            t.timelineIndex = original.timelineIndex;
            t.muted = original.muted;
            for (Clip c : original.clips) if (keep.contains(c)) t.clips.add(c);
            sub.tracks.add(t);
        }
        sub.recalculateDuration();
        return sub;
    }

    /**
     * Mixes {@code timeline} and cuts {@code [rangeStart, rangeEnd]} out of it. Blocks until ffmpeg is done (run off the FX thread).
     *
     * @return a temporary file in the project folder: the caller deletes it
     * @throws NoAudioException when the timeline has no audio at all
     */
    public static File extract(VideoSettings settings, Timeline timeline, ProjectData project, double rangeStart, double rangeEnd,
                               Consumer<String> log) throws IOException {
        String cmd = OpenGLEditNative.buildAudioOnlyCommand(settings, timeline, project);
        if (cmd == null || !cmd.contains("[aout]")) throw new NoAudioException();

        File out = new File(IOHelper.CombinePath(project.getProjectPath(), "captions_audio_" + System.currentTimeMillis() + ".m4a"));
        // The command ends with " -y <output>": keep everything before it, add the cut and the format, give it our own output.
        int y = cmd.lastIndexOf(" -y ");
        if (y < 0) throw new IOException("The audio command has an unexpected shape.");
        double length = Math.max(0.1, rangeEnd - rangeStart);
        cmd = cmd.substring(0, y)
                + String.format(Locale.US, " -ss %.3f -t %.3f -ac 1 -ar 16000 -b:a 48k", Math.max(0, rangeStart), length)
                + " -y \"" + out.getPath() + "\"";

        CompletableFuture<Boolean> done = new CompletableFuture<>();
        FFmpegEdit.runAnyCommand(cmd, "Captions - audio",
                () -> done.complete(true),
                () -> done.complete(false),
                line -> { if (log != null) log.accept(line); },
                stats -> {});
        boolean ok;
        try {
            ok = done.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.delete();
            throw new java.io.InterruptedIOException("Interrupted");
        } catch (ExecutionException e) {
            out.delete();
            throw new IOException("Could not prepare the audio.", e);
        }
        if (!ok || !out.isFile() || out.length() == 0) {
            out.delete();
            throw new IOException("Could not prepare the audio of the timeline.");
        }
        return out;
    }

    /** The first and last second of the clips: the range a "selected clips" transcription covers. {-1,-1} for none. */
    public static double[] rangeOf(Collection<Clip> clips) {
        double start = Double.MAX_VALUE, end = -1;
        for (Clip c : clips) {
            start = Math.min(start, c.startTime);
            end = Math.max(end, c.startTime + c.duration);
        }
        return end < 0 ? new double[]{-1, -1} : new double[]{start, end};
    }
}
