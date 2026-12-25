package com.vanvatcorporation.doubleclips.data.editing;

import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.voiceover.VoiceEnhancer;
import com.vanvatcorporation.doubleclips.voiceover.WavFiles;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Voice clean-up of an audio clip, or of the sound of a video clip (the Audio tab's "Voice clean-up": Off / Echo reduction / Enhance voice), the same on
 * Desktop, Android and iOS. JSON key {@code voiceCleanup}: {@code "echo"}, {@code "enhance"}, or absent = off.
 * <p>
 * Non-destructive: the clip's own file is never touched. A cleaned copy is made once, in the background, from the clip's
 * source and played (preview AND export) while the setting is on; switching it off plays the original again. Files, next
 * to the clip's preview sound in PreviewClips ({@code <base>} = the clip's name without its extension):
 * <ul>
 *   <li>{@code <base>.vc-echo.wav} / {@code <base>.vc-enhance.wav}: the cleaned copy for each mode (mono, 48 kHz, or the
 *       take's own rate for a voiceover).</li>
 *   <li>{@code <base>.vc-src.wav}: only for a voiceover recorded with the project audible - the take with the project's
 *       sound already taken out (that needs the project's mix as it played while recording, which exists only then). A copy
 *       is always made from it when present, so the project's sound stays out whatever mode is picked later.</li>
 * </ul>
 * A copy is always made from the source, never from another copy, so changing the mode never stacks passes. Noise reduction
 * (AudioDenoise) is skipped on a clip that has a voice clean-up: the clean-up already removes the noise.
 */
public final class VoiceCleanup {
    public static final String ECHO = "echo", ENHANCE = "enhance";
    private static final int RATE = 48000;
    private static final Set<String> making = ConcurrentHashMap.newKeySet();

    private VoiceCleanup() {}

    /** An audio clip, or a video that has sound. */
    public static boolean supports(Clip clip) {
        return clip != null && (clip.type == ClipType.AUDIO || (clip.type == ClipType.VIDEO && clip.isClipHasAudio()));
    }

    /** "echo", "enhance", or null (off, or a clip without sound). */
    public static String mode(Clip clip) {
        if (!supports(clip) || clip.voiceCleanup == null) return null;
        return ECHO.equals(clip.voiceCleanup) || ENHANCE.equals(clip.voiceCleanup) ? clip.voiceCleanup : null;
    }

    public static boolean active(Clip clip) {
        return mode(clip) != null;
    }

    private static String base(Clip clip, ProjectData project) {
        String raw = clip.getAbsolutePreviewPath(project, ".wav");
        return raw.substring(0, raw.length() - 4);
    }

    /** The voiceover's take with the project's sound taken out (may not exist). */
    public static File sourceTake(Clip clip, ProjectData project) {
        return new File(base(clip, project) + ".vc-src.wav");
    }

    public static File copyFile(Clip clip, ProjectData project, String mode) {
        return new File(base(clip, project) + ".vc-" + mode + ".wav");
    }

    /** The cleaned copy the clip plays now, or null (off, or not made yet: the original plays). */
    public static File readyCopy(Clip clip, ProjectData project) {
        String m = mode(clip);
        if (m == null || project == null) return null;
        File f = copyFile(clip, project, m);
        return f.isFile() && f.length() > 44 ? f : null;
    }

    /** Makes the missing copy off the calling thread; {@code done} runs (on that thread) once it can be played. */
    public static void ensure(Clip clip, ProjectData project, Runnable done) {
        final String m = mode(clip);
        if (m == null || project == null) return;
        if (readyCopy(clip, project) != null) { if (done != null) done.run(); return; }
        final File out = copyFile(clip, project, m);
        if (!making.add(out.getPath())) return;
        final File src = sourceTake(clip, project);
        final File in = src.isFile() ? src : new File(clip.getAbsolutePath(project));
        Thread t = new Thread(() -> {
            try {
                if (make(in, out, m) && done != null) done.run();
            } finally {
                making.remove(out.getPath());
            }
        }, "voice-cleanup");
        t.setDaemon(true);
        t.start();
    }

    /**
     * The copy the export reads for the clip (made now, on the calling thread, when missing), or null: the export then
     * uses the original file.
     */
    public static String exportPath(Clip clip, ProjectData project) {
        String m = mode(clip);
        if (m == null || project == null) return null;
        File ready = readyCopy(clip, project);
        if (ready != null) return ready.getPath();
        File out = copyFile(clip, project, m);
        File src = sourceTake(clip, project);
        return make(src.isFile() ? src : new File(clip.getAbsolutePath(project)), out, m) ? out.getPath() : null;
    }

    private static boolean make(File in, File out, String mode) {
        if (!in.isFile()) return false;
        File tmp = new File(out.getPath() + ".tmp");
        try {
            float[] x = decodeMono(in, RATE);
            if (x.length == 0) return false;
            VoiceEnhancer.Options options = ENHANCE.equals(mode) ? VoiceEnhancer.Options.enhance() : VoiceEnhancer.Options.echoCleanup();
            float[] y = VoiceEnhancer.process(x, RATE, options, null);
            WavFiles.writeMono16(tmp, y, RATE);
            if (out.isFile()) out.delete();
            return tmp.renameTo(out);
        } catch (Exception e) {
            return false;
        } finally {
            if (tmp.isFile()) tmp.delete();
        }
    }

    /** Any audio file FFmpeg reads, as mono floats at {@code rate}. */
    static float[] decodeMono(File in, int rate) throws Exception {
        Process p = new ProcessBuilder(FFmpegEditNative.getFfmpegPath(), "-hide_banner", "-nostdin", "-loglevel", "error",
                "-i", in.getPath(), "-vn", "-ac", "1", "-ar", String.valueOf(rate), "-f", "f32le", "pipe:1")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream s = p.getInputStream()) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = s.read(buf)) > 0) bytes.write(buf, 0, n);
        }
        if (p.waitFor() != 0) return new float[0];
        ByteBuffer b = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        float[] out = new float[b.remaining() / 4];
        b.asFloatBuffer().get(out);
        return out;
    }
}
