package com.vanvatcorporation.doubleclips.data.editing;

import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.data.ProjectData;

import java.io.File;
import java.util.Locale;

/**
 * Noise reduction: a clip with {@code audioDenoise} on has its sound passed through FFmpeg's {@code afftdn} (an FFT denoiser that
 * follows the noise by itself) by {@code audioDenoiseDb} dB. The export puts the filter in the clip's audio graph; the preview plays a
 * copy of the clip's preview WAV made with the SAME filter, so what you hear is what you export. The copy is named after the strength,
 * so moving the slider makes a new one and the old ones are left alone.
 */
public final class AudioDenoise {
    public static final float MIN_DB = 6f, MAX_DB = 30f, DEFAULT_DB = 12f;
    private static final String NOISE_FLOOR = "-35";

    private static final java.util.Set<String> making = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private AudioDenoise() {}

    public static boolean active(Clip clip) {
        // a voice clean-up already takes the noise out (and the clip plays its cleaned copy): no second pass
        return clip != null && clip.audioDenoise && clip.audioDenoiseDb > 0f && !VoiceCleanup.active(clip);
    }

    public static float strength(Clip clip) {
        float v = clip.audioDenoiseDb;
        return Math.max(MIN_DB, Math.min(MAX_DB, v <= 0f ? DEFAULT_DB : v));
    }

    /** The filter, ending with a comma, or "" when off. It goes first in the clip's chain (right after the trim / speed). */
    public static String ffmpegStage(Clip clip) {
        if (!active(clip)) return "";
        return String.format(Locale.US, "afftdn=nr=%.1f:nf=%s:tn=1,", strength(clip), NOISE_FLOOR);
    }

    /** The preview WAV of the clip with the noise taken out (it may not exist yet: see {@link #ensure}). */
    public static File copyFile(Clip clip, ProjectData project) {
        String raw = clip.getAbsolutePreviewPath(project, ".wav");
        String base = raw.substring(0, raw.length() - 4);
        return new File(base + String.format(Locale.US, ".dn%d.wav", Math.round(strength(clip))));
    }

    /** What the preview plays for the clip: the denoised copy when it is on and made, else the plain preview WAV. */
    public static String previewPath(Clip clip, ProjectData project) {
        String raw = clip.getAbsolutePreviewPath(project, ".wav");
        if (!active(clip)) return raw;
        File f = copyFile(clip, project);
        return f.isFile() && f.length() > 44 ? f.getPath() : raw;
    }

    /** Makes the denoised copy off the calling thread when it is missing; {@code done} runs (on that thread) when it can be played. */
    public static void ensure(Clip clip, ProjectData project, Runnable done) {
        if (!active(clip)) { if (done != null) done.run(); return; }
        final File out = copyFile(clip, project);
        if (out.isFile() && out.length() > 44) { if (done != null) done.run(); return; }
        final File in = new File(clip.getAbsolutePreviewPath(project, ".wav"));
        if (!in.isFile()) return;
        final float nr = strength(clip);
        if (!making.add(out.getPath())) return;                       // already being made
        Thread t = new Thread(() -> {
            File tmp = new File(out.getPath() + ".tmp.wav");
            try {
                Process p = new ProcessBuilder(FFmpegEditNative.getFfmpegPath(), "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                        "-i", in.getPath(), "-af", String.format(Locale.US, "afftdn=nr=%.1f:nf=%s:tn=1", nr, NOISE_FLOOR),
                        "-c:a", "pcm_s16le", tmp.getPath())
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (p.waitFor() == 0 && tmp.isFile() && tmp.renameTo(out) && done != null) done.run();
            } catch (Exception ignored) {
            } finally {
                if (tmp.isFile()) tmp.delete();
                making.remove(out.getPath());
            }
        }, "denoise-copy");
        t.setDaemon(true);
        t.start();
    }
}
