package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.AudioDenoise;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VoiceCleanup;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Step one of the native audio export: decodes each audible clip's SOURCE file once to a full-quality 16-bit stereo WAV
 * (the preview's mono 22 kHz copies are too thin for an export) so {@code AudioEngine.renderMix} can mix them in Java.
 * FFmpeg is only used here as a plain decoder (one file in, one WAV out, no filter graph, no mixing); the noise reduction
 * stays an {@code afftdn} stage of that single-file decode. A clip with a ready voice-clean-up copy reads that copy.
 */
public final class ExportAudioSources {

    private ExportAudioSources() {}

    /** Result: the WAV each audible clip reads (identity-keyed) and the temp files to delete afterwards. */
    public static final class Result {
        public final Map<Clip, String> paths = Collections.synchronizedMap(new IdentityHashMap<>());
        public final List<File> temp = new ArrayList<>();
    }

    /** Is this clip part of the export's sound? Same rule the preview mixer and the old FFmpeg graph used. */
    public static boolean audible(Clip clip, Track track) {
        if (clip == null || (track != null && track.muted)) return false;
        if (clip.type == ClipType.AUDIO) return true;
        return clip.type == ClipType.VIDEO && clip.isClipHasAudio() && !clip.isMute();
    }

    public static Result prepare(Timeline timeline, ProjectData project, BooleanSupplier cancelled, Consumer<String> log)
            throws IOException, InterruptedException {
        Result result = new Result();
        if (timeline == null || timeline.tracks == null) return result;
        final String ffmpeg = FFmpegEditNative.getFfmpegPath();
        Map<String, String> byKey = new HashMap<>();
        // How far into each file any clip plays: a short clip from a long recording doesn't need the rest of it decoded.
        Map<String, Double> end = new HashMap<>();
        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;
            for (Clip clip : track.clips) {
                if (audible(clip, track)) end.merge(clip.getAbsolutePath(project) + "|" + AudioDenoise.ffmpegStage(clip), usedUntil(clip), Math::max);
            }
        }
        int n = 0;
        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;
            for (Clip clip : track.clips) {
                if (!audible(clip, track)) continue;
                if (cancelled != null && cancelled.getAsBoolean()) return result;
                if (VoiceCleanup.active(clip) && VoiceCleanup.readyCopy(clip, project) == null && log != null) log.accept("Audio: cleaning the voice in " + clip.getClipName());
                String cleaned = VoiceCleanup.exportPath(clip, project);   // made now when the background hasn't got to it yet
                if (cleaned != null) { result.paths.put(clip, cleaned); continue; }
                String source = clip.getAbsolutePath(project);
                if (source == null || !new File(source).isFile()) {
                    if (log != null) log.accept("Audio: source missing, clip is silent: " + clip.getClipName());
                    continue;
                }
                String denoise = AudioDenoise.ffmpegStage(clip);          // "" or "afftdn=...,"
                String key = source + "|" + denoise;
                Double until = end.get(key);
                String done = byKey.get(key);
                if (done == null) {
                    File out = File.createTempFile("export_audio_" + (n++) + "_", ".wav", new File(project.getProjectPath()));
                    List<String> cmd = new ArrayList<>(List.of(ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-nostdin",
                            "-i", source, "-vn", "-map", "0:a:0?"));
                    if (!denoise.isEmpty()) {
                        cmd.add("-af");
                        cmd.add(denoise.endsWith(",") ? denoise.substring(0, denoise.length() - 1) : denoise);
                    }
                    if (until != null && until < 1e9) cmd.addAll(List.of("-t", String.format(Locale.US, "%.3f", until)));
                    cmd.addAll(List.of("-ac", "2", "-ar", String.valueOf(com.vanvatcorporation.doubleclips.ui.renderer.AudioEngine.MIX_RATE),
                            "-c:a", "pcm_s16le", out.getPath()));
                    if (log != null) log.accept("Audio: decoding " + clip.getClipName());
                    Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                    StringBuilder text = new StringBuilder();
                    Thread drain = new Thread(() -> {
                        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                            String line;
                            while ((line = r.readLine()) != null) synchronized (text) { if (text.length() < 2000) text.append(line).append('\n'); }
                        } catch (IOException ignored) { }
                    });
                    drain.setDaemon(true);
                    drain.start();
                    while (!p.waitFor(200, TimeUnit.MILLISECONDS)) {
                        if (cancelled != null && cancelled.getAsBoolean()) { p.destroyForcibly(); out.delete(); return result; }
                    }
                    drain.join(1000);
                    result.temp.add(out);
                    if (p.exitValue() != 0 || out.length() <= 44) {
                        // A file without an audio stream (a silent video) is not an error: it is just silent.
                        if (log != null) synchronized (text) { log.accept("Audio: no usable sound in " + clip.getClipName() + (text.length() > 0 ? " (" + text.toString().trim() + ")" : "")); }
                        continue;
                    }
                    done = out.getPath();
                    byKey.put(key, done);
                }
                result.paths.put(clip, done);
            }
        }
        return result;
    }

    /** The last second of its source a clip plays, with a little to spare. */
    private static double usedUntil(Clip clip) {
        double by = clip.startClipTrim + clip.timeMap().sourceOffset(clip.duration);
        if (clip.originalDuration > 0) by = Math.max(by, clip.originalDuration - clip.endClipTrim);
        return by + 2.0;
    }

    /** {@link #prepare} on a thread of its own, so the sound is decoded while the video renders. */
    public static java.util.concurrent.Future<Result> prepareAsync(Timeline timeline, ProjectData project, BooleanSupplier cancelled,
                                                                  Consumer<String> log) {
        java.util.concurrent.FutureTask<Result> task =
                new java.util.concurrent.FutureTask<>(() -> prepare(timeline, project, cancelled, log));
        Thread t = new Thread(task, "export-audio-decode");
        t.setDaemon(true);
        t.start();
        return task;
    }

    public static void cleanup(Result r) {
        if (r == null) return;
        for (File f : r.temp) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }
}
