package com.vanvatcorporation.doubleclips;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.helper.IOHelper;
import com.vanvatcorporation.doubleclips.ui.renderer.AudioEngine;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * The audio of a part of the timeline, ready to send to speech-to-text: the SAME native mix the export makes (clip speed, volume, a
 * muted track ...), cut to the range, mono 16 kHz AAC (small to upload, and what the recogniser wants anyway).
 */
public final class CaptionAudio {
    private CaptionAudio() {}

    /** The range has nothing to hear (no audio clip in it). */
    public static final class NoAudioException extends IOException {
        public NoAudioException() { super(I18n.t("There is no audio in that part of the timeline.")); }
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
     * Mixes {@code timeline} and cuts {@code [rangeStart, rangeEnd]} out of it. Blocks until done (run off the FX thread).
     * <p>
     * The mix is the export's native one (ExportAudioSources decodes each source file once, AudioEngine.renderMix mixes them in
     * Java): no FFmpeg filter graph, so a timeline with dozens of clips no longer means dozens of ffmpeg inputs. FFmpeg only does
     * the last, plain step: cut the range out of the mix WAV and encode it to mono 16 kHz AAC.
     *
     * @return a temporary file in the project folder: the caller deletes it
     * @throws NoAudioException when the timeline (or the range) has no audio at all
     */
    public static File extract(VideoSettings settings, Timeline timeline, ProjectData project, double rangeStart, double rangeEnd,
                               Consumer<String> log, java.util.function.BooleanSupplier cancelled) throws IOException {
        final java.util.function.BooleanSupplier stop = () -> cancelled.getAsBoolean() || Thread.currentThread().isInterrupted();
        final Consumer<String> sink = log != null ? log : m -> { };
        ExportAudioSources.Result sources = null;
        File mixWav = new File(IOHelper.CombinePath(project.getProjectPath(), "captions_mix_" + System.currentTimeMillis() + ".wav"));
        File out = new File(IOHelper.CombinePath(project.getProjectPath(), "captions_audio_" + System.currentTimeMillis() + ".m4a"));
        try {
            sources = ExportAudioSources.prepare(timeline, project, stop, sink);
            if (stop.getAsBoolean()) throw new java.io.InterruptedIOException(I18n.t("Interrupted"));
            if (sources.paths.isEmpty()) throw new NoAudioException();

            // Only as far as the range reaches: the mix starts at 0 and the cut below drops what is before rangeStart.
            double mixSeconds = rangeEnd > 0 ? rangeEnd : timeline.duration;
            if (mixSeconds <= Math.max(0, rangeStart)) throw new NoAudioException();
            boolean mixed = AudioEngine.renderMix(timeline, sources.paths, mixSeconds, mixWav, null, stop, sink);
            if (!mixed) throw new java.io.InterruptedIOException(I18n.t("Interrupted"));

            double length = Math.max(0.1, rangeEnd - rangeStart);
            String cmd = String.format(Locale.US, "-y -i \"%s\" -ss %.3f -t %.3f -vn -ac 1 -ar 16000 -c:a aac -b:a 48k \"%s\"",
                    mixWav.getPath(), Math.max(0, rangeStart), length, out.getPath());

            CompletableFuture<Boolean> done = new CompletableFuture<>();
            FFmpegEdit.runAnyCommand(cmd, "Captions - audio",
                    () -> done.complete(true),
                    () -> done.complete(false),
                    sink::accept,
                    stats -> {});
            boolean ok;
            try {
                ok = done.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                out.delete();
                throw new java.io.InterruptedIOException(I18n.t("Interrupted"));
            } catch (ExecutionException e) {
                out.delete();
                throw new IOException("Could not prepare the audio.", e);
            }
            if (!ok || !out.isFile() || out.length() == 0) {
                out.delete();
                throw new IOException(I18n.t("Could not prepare the audio of the timeline."));
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.delete();
            throw new java.io.InterruptedIOException(I18n.t("Interrupted"));
        } finally {
            ExportAudioSources.cleanup(sources);
            mixWav.delete();
        }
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
