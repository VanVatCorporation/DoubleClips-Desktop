package com.vanvatcorporation.doubleclips.ui.renderer;

import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * The preview's audio: ONE output line and ONE mixing thread for the whole timeline, replacing the
 * old per-clip line + thread in ClipRenderer (which could not mix two clips cleanly, drifted per
 * clip and spawned a thread burst on every scrub).
 * <p>
 * It mixes what the OpenGL export's audio graph produces: each clip's source audio, trimmed to
 * [startClipTrim, startClipTrim + duration), placed at startTime, scaled by the clip's volume (valueVolume, or its keyframes),
 * and summed (amix normalize=0). Video clips contribute only when they have audio and aren't muted;
 * audio clips always do. A reversed video clip is played backwards (its used range from the end, like the export's areverse);
 * clip speed is a varispeed of the source.
 * <p>
 * Source material is the mono 22.05 kHz preview WAVs written at import; they are resampled
 * (linear) and widened to the line's 44.1 kHz stereo here.
 * <p>
 * Sync: the editor's playhead is the clock. While playing, the engine writes ahead of it by
 * exactly what the line has buffered; if what is actually audible ever drifts more than
 * {@link #RESYNC_SECONDS} from the playhead (an underrun, a seek during playback, a stall), it
 * re-anchors at the playhead. While paused or scrubbing it plays a short burst at the new position.
 */
public final class AudioEngine {

    private static final int RATE = 44100;
    private static final int CHUNK_FRAMES = RATE / 50;   // 20 ms per write
    private static final int BURST_FRAMES = RATE / 20;   // 50 ms scrub burst
    private static final double RESYNC_SECONDS = 0.15;
    private static final int LINE_BUFFER_FRAMES = RATE / 10; // ~100 ms of latency

    private final Consumer<String> log;

    private final Object lock = new Object();
    private Thread thread;
    private boolean shutdown;
    private boolean wantPlaying;
    private boolean restart;
    private double restartTime;
    private boolean burstPending;
    private double burstTime;

    private volatile double playhead;
    /** The preview speed the sound plays at (1 = as recorded). Other speeds keep their pitch (PreviewTimeStretch). */
    private volatile double speed = 1.0;
    /** Speeds the stretcher plays; outside them the sound is only heard in scrub bursts, as before. */
    public static final double MIN_STRETCH_SPEED = 0.25, MAX_STRETCH_SPEED = 4.0;
    private volatile SourceDataLine line;
    private volatile boolean unavailable;
    private volatile List<Src> sources = Collections.emptyList();
    /** "Mute project" (voiceover recording): the mixer keeps running on the clock but every clip is silent. */
    private volatile boolean projectMuted;
    private final ConcurrentLinkedQueue<Src> retired = new ConcurrentLinkedQueue<>();

    // The level meters: the peak of each chunk written, with the line position at which its last frame is heard.
    private static final int METER_SLOTS = 64;
    private final Object meterLock = new Object();
    private final long[] meterEnd = new long[METER_SLOTS];
    private final float[] meterLeft = new float[METER_SLOTS], meterRight = new float[METER_SLOTS];
    private int meterHead, meterCount;

    // FX-thread state
    private boolean uiPlaying;
    private double lastScrubTime = Double.NaN;

    public AudioEngine(Consumer<String> log) {
        this.log = log;
    }

    // ── FX-thread API ────────────────────────────────────────────────────

    /** The timeline's structure changed: rebuild the list of audible clips (open files are kept). */
    public void setTimeline(Timeline timeline, ProjectData project) {
        Map<Clip, Src> old = new HashMap<>();
        for (Src s : sources) old.put(s.clip, s);

        List<Src> next = new ArrayList<>();
        List<Src> retiredLater = new ArrayList<>();
        if (timeline != null && timeline.tracks != null) {
            for (Track track : timeline.tracks) {
                if (track == null || track.clips == null) continue;
                for (Clip clip : track.clips) {
                    if (clip == null) continue;
                    boolean audible = clip.type == ClipType.AUDIO
                            || (clip.type == ClipType.VIDEO && clip.isClipHasAudio());
                    if (!audible) continue;
                    Src existing = old.remove(clip);
                    // The preview plays the denoised copy when the clip has noise reduction on and the copy is made.
                    // A voice clean-up plays its cleaned copy (full rate) once it is made.
                    java.io.File cleaned = com.vanvatcorporation.doubleclips.data.editing.VoiceCleanup.readyCopy(clip, project);
                    final String wanted = cleaned != null ? cleaned.getPath()
                            : com.vanvatcorporation.doubleclips.data.editing.AudioDenoise.previewPath(clip, project);
                    if (existing != null && !existing.path.equals(wanted)) { retiredLater.add(existing); existing = null; }
                    Src src = existing != null ? existing : new Src(clip, wanted);
                    src.track = track;                       // read live by the mixer: muting a track needs no rebuild
                    next.add(src);
                }
            }
        }
        retired.addAll(retiredLater);
        retired.addAll(old.values()); // the mixer thread closes them, it is the only one reading them
        sources = next;

        // The mix just changed under a running playback: re-anchor so the new clips are heard now.
        if (uiPlaying) {
            synchronized (lock) {
                restart = true;
                restartTime = playhead;
                lock.notifyAll();
            }
        }
    }

    /**
     * Called every time the preview time is set.
     *
     * @param time          the playhead
     * @param playingNormal true for forward playback (at the speed of {@link #setSpeed}, pitch kept); reverse playback,
     *                      speeds the stretcher doesn't play and paused seeks pass false and only get scrub bursts
     */
    public void update(float time, boolean playingNormal) {
        playhead = time;
        if (playingNormal) {
            lastScrubTime = Double.NaN;
            if (!uiPlaying) {
                uiPlaying = true;
                synchronized (lock) {
                    ensureThread();
                    wantPlaying = true;
                    restart = true;
                    restartTime = time;
                    lock.notifyAll();
                }
            }
            return;
        }

        if (uiPlaying) {           // playing -> paused/seeking: just stop, no blip at the pause position
            uiPlaying = false;
            stopPlaying();
            lastScrubTime = time;
            return;
        }
        if (Double.isNaN(lastScrubTime)) {
            lastScrubTime = time;  // first call: nothing moved, nothing to play
            return;
        }
        if (Math.abs(time - lastScrubTime) > 1e-4) {
            lastScrubTime = time;
            synchronized (lock) {
                ensureThread();
                burstPending = true;
                burstTime = time;
                lock.notifyAll();
            }
        }
    }

    /**
     * The preview speed. A change while playing restarts the sound at the playhead (the next update() call), at the new speed.
     * FX thread.
     */
    public void setSpeed(double newSpeed) {
        double clamped = Math.max(0.01, newSpeed);
        if (Math.abs(clamped - speed) < 1e-6) return;
        speed = clamped;
        if (uiPlaying) {
            synchronized (lock) {
                restart = true;
                restartTime = playhead;
                lock.notifyAll();
            }
        }
    }

    public double speed() {
        return speed;
    }

    /**
     * The level of what is being heard right now, for the meters: {@code lr[0]} left, {@code lr[1]} right, each the peak
     * (0 ... 1, linear) of the chunk the speakers are playing; 0 when nothing plays. Any thread.
     */
    public void levels(float[] lr) {
        lr[0] = 0f;
        lr[1] = 0f;
        SourceDataLine l = line;
        if (l == null) return;
        long pos = l.getLongFramePosition();
        synchronized (meterLock) {
            while (meterCount > 0 && meterEnd[meterHead] <= pos) {
                meterHead = (meterHead + 1) % METER_SLOTS;
                meterCount--;
            }
            if (meterCount > 0) {
                lr[0] = meterLeft[meterHead];
                lr[1] = meterRight[meterHead];
            }
        }
    }

    private void clearMeter() {
        synchronized (meterLock) {
            meterHead = 0;
            meterCount = 0;
        }
    }

    /** Remembers the peaks of the chunk just written to {@code out} (interleaved stereo, 16 bit scale). */
    private void recordMeter(float[] acc, int frames, SourceDataLine out) {
        float left = 0f, right = 0f;
        for (int i = 0; i < frames; i++) {
            float a = Math.abs(acc[2 * i]), b = Math.abs(acc[2 * i + 1]);
            if (a > left) left = a;
            if (b > right) right = b;
        }
        // heard when the line has played everything queued so far, this chunk included (a flush forgets what was queued)
        long end = out.getLongFramePosition() + Math.max(0, out.getBufferSize() - out.available()) / 4;
        synchronized (meterLock) {
            int slot = (meterHead + meterCount) % METER_SLOTS;
            if (meterCount == METER_SLOTS) {
                meterHead = (meterHead + 1) % METER_SLOTS;
                slot = (meterHead + meterCount - 1) % METER_SLOTS;
            } else {
                meterCount++;
            }
            meterEnd[slot] = end;
            meterLeft[slot] = Math.min(1f, left / 32768f);
            meterRight[slot] = Math.min(1f, right / 32768f);
        }
    }

    /** Does this preview speed play continuous sound (as opposed to scrub bursts)? */
    public static boolean playsContinuously(double previewSpeed) {
        return previewSpeed >= MIN_STRETCH_SPEED && previewSpeed <= MAX_STRETCH_SPEED;
    }

    /** The editor is closing. */
    public void shutdown() {
        synchronized (lock) {
            shutdown = true;
            wantPlaying = false;
            lock.notifyAll();
        }
        SourceDataLine l = line;
        if (l != null) l.flush();
    }

    /** Turns every clip's sound off (or back on) without stopping the preview clock. FX thread. */
    public void setProjectMuted(boolean muted) {
        projectMuted = muted;
    }

    public boolean isProjectMuted() {
        return projectMuted;
    }

    /**
     * Renders what the speakers play for [t0, t0 + seconds) as mono samples at {@code outRate}, in -1..1, ignoring
     * "mute project". Used as the echo reference of a voiceover take. Opens its own readers (the mixer thread's are not
     * thread-safe), so call it from a background thread.
     */
    public static float[] renderReference(Timeline timeline, ProjectData project, double t0, double seconds, int outRate) {
        List<Src> list = new ArrayList<>();
        if (timeline != null && timeline.tracks != null) {
            for (Track track : timeline.tracks) {
                if (track == null || track.clips == null) continue;
                if (track.muted) continue;                  // not played, so not part of what the microphone could hear
                for (Clip clip : track.clips) {
                    if (clip == null) continue;
                    boolean audible = clip.type == ClipType.AUDIO
                            || (clip.type == ClipType.VIDEO && clip.isClipHasAudio());
                    if (audible) list.add(new Src(clip, clip.getAbsolutePreviewPath(project, ".wav")));
                }
            }
        }
        int total = (int) Math.ceil(seconds * RATE);
        float[] mono = new float[total];
        AudioEngine helper = new AudioEngine(msg -> { });
        float[] acc = new float[CHUNK_FRAMES * 2];
        try {
            for (int done = 0; done < total; done += CHUNK_FRAMES) {
                int frames = Math.min(CHUNK_FRAMES, total - done);
                helper.mix(list, false, t0 + done / (double) RATE, frames, acc);
                for (int i = 0; i < frames; i++) mono[done + i] = (acc[2 * i] + acc[2 * i + 1]) * 0.5f / 32768f;
            }
        } finally {
            for (Src s : list) s.close();
        }
        return outRate == RATE ? mono : com.vanvatcorporation.doubleclips.voiceover.WavFiles.resample(mono, RATE, outRate);
    }

    /** The sample rate of {@link #renderMix}'s output (the preview's own rate, so export and preview are the same mix). */
    public static final int MIX_RATE = RATE;

    /**
     * Renders the whole timeline's sound to a 16-bit stereo {@link #MIX_RATE} WAV with the SAME mixer the preview plays through
     * (volume curves, ducking, gain / pan / L / R, fades, speed maps, pitch, reverse, muted tracks), no FFmpeg filter graph.
     * {@code paths} says which WAV each clip reads (full-rate decodes made by the export, see ExportAudioSources); clips without
     * an entry are silent. Blocks; call it off the UI thread. Returns false when {@code cancelled} stopped it (the file is removed).
     *
     * @param progress called with 0..1 after each chunk, may be null
     */
    public static boolean renderMix(Timeline timeline, Map<Clip, String> paths, double seconds, File out,
                                    java.util.function.DoubleConsumer progress, java.util.function.BooleanSupplier cancelled,
                                    Consumer<String> log) throws IOException {
        List<Src> list = new ArrayList<>();
        if (timeline != null && timeline.tracks != null) {
            for (Track track : timeline.tracks) {
                if (track == null || track.clips == null) continue;
                for (Clip clip : track.clips) {
                    if (clip == null) continue;
                    String path = paths.get(clip);
                    if (path == null) continue;
                    Src src = new Src(clip, path);
                    src.track = track;
                    list.add(src);
                }
            }
        }
        final long total = (long) Math.ceil(seconds * RATE);
        final Consumer<String> sink = log == null ? msg -> { } : log;
        AudioEngine helper = new AudioEngine(sink);
        float[] acc = new float[CHUNK_FRAMES * 2];
        byte[] bytes = new byte[CHUNK_FRAMES * 4];
        boolean finished = false;
        try (RandomAccessFile wav = new RandomAccessFile(out, "rw")) {
            wav.setLength(0);
            wav.write(new byte[44]);
            for (long done = 0; done < total; done += CHUNK_FRAMES) {
                if (cancelled != null && cancelled.getAsBoolean()) return false;
                int frames = (int) Math.min(CHUNK_FRAMES, total - done);
                helper.mix(list, false, done / (double) RATE, frames, acc);
                toBytes(acc, frames, bytes);
                wav.write(bytes, 0, frames * 4);
                if (progress != null) progress.accept(Math.min(1.0, (done + frames) / (double) Math.max(1, total)));
            }
            long dataBytes = total * 4;
            byte[] h = new byte[44];
            System.arraycopy(new byte[]{'R', 'I', 'F', 'F'}, 0, h, 0, 4);
            putLe32(h, 4, 36 + dataBytes);
            System.arraycopy(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}, 0, h, 8, 8);
            putLe32(h, 16, 16);
            h[20] = 1; h[22] = 2;                      // PCM, stereo
            putLe32(h, 24, RATE);
            putLe32(h, 28, RATE * 4L);
            h[32] = 4; h[34] = 16;                     // block align, bits
            System.arraycopy(new byte[]{'d', 'a', 't', 'a'}, 0, h, 36, 4);
            putLe32(h, 40, dataBytes);
            wav.seek(0);
            wav.write(h);
            finished = true;
        } finally {
            for (Src s : list) s.close();
            if (!finished) //noinspection ResultOfMethodCallIgnored
                out.delete();
        }
        return true;
    }

    private static void putLe32(byte[] b, int o, long v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    private void stopPlaying() {
        synchronized (lock) {
            wantPlaying = false;
        }
        clearMeter();
        SourceDataLine l = line;
        if (l != null) l.flush(); // cuts what is buffered, and releases a write that is blocked on a full buffer
    }

    private void ensureThread() { // lock held
        if (thread != null || unavailable) return;
        thread = new Thread(this::run, "PreviewAudioMixer");
        thread.setDaemon(true);
        thread.start();
    }

    // ── mixer thread ─────────────────────────────────────────────────────

    private void run() {
        SourceDataLine out;
        try {
            AudioFormat format = new AudioFormat(RATE, 16, 2, true, false);
            out = (SourceDataLine) AudioSystem.getLine(new DataLine.Info(SourceDataLine.class, format));
            out.open(format, LINE_BUFFER_FRAMES * 4);
            out.start();
        } catch (Exception | Error e) {
            unavailable = true;
            log.accept("Preview audio unavailable: " + e);
            return;
        }
        line = out;

        float[] acc = new float[CHUNK_FRAMES * 2];
        float[] burstAcc = new float[BURST_FRAMES * 2];
        byte[] bytes = new byte[CHUNK_FRAMES * 4];
        byte[] burstBytes = new byte[BURST_FRAMES * 4];

        boolean running = false;
        double written = 0, baseTime = 0;
        long basePos = 0;
        // Another preview speed: the mix is read through the stretcher, which keeps the pitch.
        PreviewTimeStretch stretch = new PreviewTimeStretch(this::mix, RATE, CHUNK_FRAMES);
        double runSpeed = 1.0;

        try {
            while (true) {
                boolean doRestart, doBurst;
                double restartAt, burstAt;
                synchronized (lock) {
                    while (!shutdown && !wantPlaying && !burstPending) lock.wait();
                    if (shutdown) break;
                    doRestart = restart;
                    restartAt = restartTime;
                    doBurst = burstPending;
                    burstAt = burstTime;
                    restart = false;
                    burstPending = false;
                }
                closeRetired();

                if (!wantPlaying) {
                    running = false;
                    if (doBurst) {
                        out.flush();
                        clearMeter();
                        mix(burstAt, BURST_FRAMES, burstAcc);
                        toBytes(burstAcc, BURST_FRAMES, burstBytes);
                        out.write(burstBytes, 0, BURST_FRAMES * 4);
                        recordMeter(burstAcc, BURST_FRAMES, out);
                    }
                    continue;
                }

                if (doRestart || !running) {
                    out.flush();
                    clearMeter();
                    written = doRestart ? restartAt : playhead;
                    baseTime = written;
                    basePos = out.getLongFramePosition();
                    running = true;
                    runSpeed = speed;
                    stretch.reset(written);
                }

                double audible = baseTime + (out.getLongFramePosition() - basePos) / (double) RATE * runSpeed;
                if (Math.abs(audible - playhead) > RESYNC_SECONDS && out.getLongFramePosition() - basePos > RATE / 4) {
                    // Drifted (underrun, stall, seek while playing): re-anchor at the playhead.
                    synchronized (lock) {
                        restart = true;
                        restartTime = playhead;
                    }
                    continue;
                }

                if (Math.abs(runSpeed - 1.0) < 1e-6) {
                    mix(written, CHUNK_FRAMES, acc);
                    written += CHUNK_FRAMES / (double) RATE;
                } else {
                    stretch.next(runSpeed, acc);
                    written = stretch.position();
                }
                toBytes(acc, CHUNK_FRAMES, bytes);
                out.write(bytes, 0, CHUNK_FRAMES * 4);
                recordMeter(acc, CHUNK_FRAMES, out);
                if (!wantPlaying) { out.flush(); clearMeter(); } // stopped while this write was in flight
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.accept("Preview audio stopped: " + e);
        } finally {
            line = null;
            try {
                out.stop();
                out.flush();
                out.close();
            } catch (RuntimeException ignored) {
            }
            for (Src s : sources) s.close();
            closeRetired();
        }
    }

    private void closeRetired() {
        Src s;
        while ((s = retired.poll()) != null) s.close();
    }

    /** Mixes [t0, t0 + frames/RATE) of the whole timeline into {@code acc} (interleaved stereo, float). */
    private void mix(double t0, int frames, float[] acc) {
        mix(sources, projectMuted, t0, frames, acc);
    }

    private void mix(List<Src> list, boolean muted, double t0, int frames, float[] acc) {
        java.util.Arrays.fill(acc, 0, frames * 2, 0f);
        if (muted) return;
        double t1 = t0 + frames / (double) RATE;

        // Ducking: the clips that duck the others (audible ones only) make the zones every other clip is lowered in.
        java.util.List<com.vanvatcorporation.doubleclips.data.editing.AudioDuck.Zone> duckZones = new java.util.ArrayList<>();
        for (Src d : list) {
            Clip dc = d.clip;
            if (!dc.audioDuck || (d.track != null && d.track.muted)) continue;
            if (dc.type == ClipType.VIDEO && (dc.isMute() || !dc.isClipHasAudio())) continue;
            duckZones.add(com.vanvatcorporation.doubleclips.data.editing.AudioDuck.zoneOf(dc));
        }

        for (Src src : list) {
            Clip clip = src.clip;
            if (src.track != null && src.track.muted) continue;             // the track's sound is off (the export skips it too)
            if (clip.type == ClipType.VIDEO && (clip.isMute() || !clip.isClipHasAudio())) continue;
            // A keyframed volume (VolumeCurve) is read at both ends of this chunk and ramped between them; else the plain one.
            boolean keyed = com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.isAnimated(clip);
            float gain = keyed ? 1f : com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.plain(clip);
            if (!keyed && gain <= 0f) continue;
            final boolean fxKeyed = com.vanvatcorporation.doubleclips.data.editing.AudioFx.channelsKeyed(clip);
            float fxL0 = com.vanvatcorporation.doubleclips.data.editing.AudioFx.left(clip, (float) t0), fxR0 = com.vanvatcorporation.doubleclips.data.editing.AudioFx.right(clip, (float) t0);
            final boolean fades = clip.audioFadeIn > 0f || clip.audioFadeOut > 0f;

            double c0 = clip.startTime, c1 = clip.startTime + clip.duration;
            if (t1 <= c0 || t0 >= c1) continue;
            int i0 = Math.max(0, (int) Math.ceil((c0 - t0) * RATE));
            int i1 = Math.min(frames, (int) Math.floor((c1 - t0) * RATE));
            if (i1 <= i0) continue;
            float g0 = gain, g1 = gain;
            if (keyed) {
                g0 = com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.gainAt(clip, (float) (t0 + i0 / (double) RATE));
                g1 = com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.gainAt(clip, (float) (t0 + i1 / (double) RATE));
                if (g0 <= 0f && g1 <= 0f) continue;                      // silent through this chunk
            }
            if (!duckZones.isEmpty() && !clip.audioDuck) {
                g0 *= com.vanvatcorporation.doubleclips.data.editing.AudioDuck.factor(duckZones, t0 + i0 / (double) RATE);
                g1 *= com.vanvatcorporation.doubleclips.data.editing.AudioDuck.factor(duckZones, t0 + i1 / (double) RATE);
            }
            final float gStep = (g1 - g0) / (i1 - i0);
            // Keyed gain / pan / left / right: read at both ends of the chunk and ramped between them, like the volume.
            float fxL1 = fxL0, fxR1 = fxR0;
            if (fxKeyed) {
                fxL0 = com.vanvatcorporation.doubleclips.data.editing.AudioFx.left(clip, (float) (t0 + i0 / (double) RATE));
                fxR0 = com.vanvatcorporation.doubleclips.data.editing.AudioFx.right(clip, (float) (t0 + i0 / (double) RATE));
                fxL1 = com.vanvatcorporation.doubleclips.data.editing.AudioFx.left(clip, (float) (t0 + i1 / (double) RATE));
                fxR1 = com.vanvatcorporation.doubleclips.data.editing.AudioFx.right(clip, (float) (t0 + i1 / (double) RATE));
            }
            final float fxL = fxL0, fxR = fxR0;
            final float fxLStep = (fxL1 - fxL0) / (i1 - i0), fxRStep = (fxR1 - fxR0) / (i1 - i0);
            final float pitchSemis = com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitchAt(clip, (float) (t0 + (i0 + i1) / 2.0 / RATE));
            if (!src.ensureOpen(log)) continue;

            // Source time follows the clip's speed (a number or a curve): varispeed, so a faster clip is higher-pitched.
            com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap speedMap = clip.timeMap();
            if (com.vanvatcorporation.doubleclips.data.editing.AudioPitch.needed(pitchSemis, clip.audioAdjustPitch, speedMap) || com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitchKeyed(clip)) {
                // A pitch shift, or a speed that keeps the pitch: the grain engine (what the export's asetrate + atempo does).
                mixPitched(src, clip, speedMap, t0, c0, i0, i1, g0, gStep, fxL, fxR, fxLStep, fxRStep, pitchSemis, fades, acc);
                continue;
            }
            double l0 = (t0 + i0 / (double) RATE) - c0, l1 = (t0 + i1 / (double) RATE) - c0;
            double s0 = speedMap.sourceOffset(l0), s1 = speedMap.sourceOffset(l1);
            // A reversed clip plays the used range of the original backwards: it starts at the range's end (the file's length minus the
            // end trim, as the export's atrim + areverse does) and the source position falls as the clip plays.
            boolean reverse = clip.playsBackwards();
            double srcSeconds = reverse ? (clip.originalDuration - clip.endClipTrim) - s0 : s0 + clip.startClipTrim;
            double step = (reverse ? -(s1 - s0) : (s1 - s0)) / (i1 - i0) * src.sampleRate; // negative when reversed
            double pos0 = srcSeconds * src.sampleRate;
            double posLast = pos0 + (i1 - i0) * step;                  // the lowest position of a reversed chunk, the highest of a forward one
            long first = (long) Math.floor(Math.min(pos0, posLast));
            int count = (int) Math.ceil(Math.abs(posLast - pos0)) + 3;
            short[] samples = src.read(first, count);
            int ch = src.channels;

            final com.vanvatcorporation.doubleclips.VoiceFilter.Chain voice = src.voice(RATE);
            if (voice != null) {
                // the voice filter comes before the volume and the effects: resample first, then filter, then mix
                final int n = i1 - i0;
                if (pitchOut.length < n * 2) pitchOut = new float[n * 2];
                for (int i = 0; i < n; i++) {
                    double p = pos0 + i * step - first;
                    int k = (int) p;
                    float f = (float) (p - k);
                    int a = k * ch, b = (k + 1) * ch;
                    pitchOut[i * 2] = samples[a] * (1f - f) + samples[b] * f;
                    pitchOut[i * 2 + 1] = ch >= 2 ? samples[a + 1] * (1f - f) + samples[b + 1] * f : pitchOut[i * 2];
                }
                voice.process(pitchOut, n, Math.round((t0 + i0 / (double) RATE - c0) * RATE), 32768f);
            }
            for (int i = i0; i < i1; i++) {
                double p = pos0 + (i - i0) * step - first;
                int k = (int) p;
                float f = (float) (p - k);
                int a = k * ch, b = (k + 1) * ch;
                float left = voice != null ? pitchOut[(i - i0) * 2] : samples[a] * (1f - f) + samples[b] * f;
                float right = voice != null ? pitchOut[(i - i0) * 2 + 1] : ch >= 2 ? samples[a + 1] * (1f - f) + samples[b + 1] * f : left;
                float g = g0 + gStep * (i - i0);
                if (fades) g *= com.vanvatcorporation.doubleclips.data.editing.AudioFx.fadeAt(clip, (t0 + i / (double) RATE) - c0);
                acc[i * 2] += left * g * (fxL + fxLStep * (i - i0));
                acc[i * 2 + 1] += right * g * (fxR + fxRStep * (i - i0));
            }
        }
    }

    /** One clip's chunk through the pitch engine (AudioPitch), mixed in with the same volume / effects as the plain path. */
    private void mixPitched(Src src, Clip clip, com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap map, double t0, double c0,
                            int i0, int i1, float g0, float gStep, float fxL, float fxR, float fxLStep, float fxRStep, float semitones, boolean fades, float[] acc) {
        final int count = i1 - i0;
        if (pitchOut.length < count * 2) pitchOut = new float[count * 2];
        final boolean reverse = clip.playsBackwards();
        final double reverseStart = reverse ? (clip.originalDuration - clip.endClipTrim) : Double.NaN;
        final long n0 = Math.round((t0 + i0 / (double) RATE - c0) * RATE);
        final int ch = src.channels;
        final int rate = src.sampleRate;
        com.vanvatcorporation.doubleclips.data.editing.AudioPitch.render(
                (frame, channel) -> src.sampleAt(frame, ch > 1 ? channel : 0), rate, RATE, map, clip.audioAdjustPitch,
                semitones, clip.startClipTrim, reverseStart, n0, count, pitchOut);
        final com.vanvatcorporation.doubleclips.VoiceFilter.Chain voice = src.voice(RATE);
        if (voice != null) voice.process(pitchOut, count, n0, 32768f);
        for (int i = i0; i < i1; i++) {
            float g = g0 + gStep * (i - i0);
            if (fades) g *= com.vanvatcorporation.doubleclips.data.editing.AudioFx.fadeAt(clip, (t0 + i / (double) RATE) - c0);
            acc[i * 2] += pitchOut[(i - i0) * 2] * g * (fxL + fxLStep * (i - i0));
            acc[i * 2 + 1] += pitchOut[(i - i0) * 2 + 1] * g * (fxR + fxRStep * (i - i0));
        }
    }

    private float[] pitchOut = new float[CHUNK_FRAMES * 2];

    private static void toBytes(float[] acc, int frames, byte[] out) {
        for (int i = 0; i < frames * 2; i++) {
            int v = Math.round(acc[i]);
            if (v > 32767) v = 32767;
            else if (v < -32768) v = -32768;
            out[i * 2] = (byte) v;
            out[i * 2 + 1] = (byte) (v >> 8);
        }
    }

    // ── one clip's WAV ───────────────────────────────────────────────────

    /** A preview WAV (16-bit PCM, mono or stereo), opened lazily and only ever touched by the mixer thread. */
    private static final class Src {
        final Clip clip;
        final String path;
        private com.vanvatcorporation.doubleclips.VoiceFilter.Chain voice;                              // the clip's voice filter while it runs (mixer thread)

        /** The clip's running voice filter, or null without one; a changed filter or strength starts a new one. */
        com.vanvatcorporation.doubleclips.VoiceFilter.Chain voice(int rate) {
            return voice = com.vanvatcorporation.doubleclips.VoiceFilter.Chain.keep(voice, clip.voiceFilter, clip.voiceFilterAmount, rate);
        }

        volatile Track track;                                // the track the clip is on (for "mute track")
        private RandomAccessFile raf;
        private boolean failed;
        private long lastRetryMillis;
        int channels;
        int sampleRate;
        private long dataStart;
        private long dataFrames;
        private byte[] raw = new byte[0];
        private short[] pcm = new short[0];
        private boolean reported;

        Src(Clip clip, String path) {
            this.clip = clip;
            this.path = path;
        }

        boolean ensureOpen(Consumer<String> log) {
            if (raf != null) return true;
            if (failed) {
                // The preview sound may have been missing and made since (the editor makes it in the background): look again, but
                // at most once a second, so a clip that never gets one costs nothing.
                long now = System.currentTimeMillis();
                if (now - lastRetryMillis < 1000) return false;
                lastRetryMillis = now;
                if (!new File(path).isFile()) return false;
                failed = false;
            }
            try {
                File f = new File(path);
                if (!f.isFile()) {
                    failed = true; // no preview audio was extracted for this clip: silent, like before
                    return false;
                }
                RandomAccessFile file = new RandomAccessFile(f, "r");
                if (!parseHeader(file)) {
                    file.close();
                    failed = true;
                    if (!reported) {
                        reported = true;
                        log.accept("Preview audio skipped (not 16-bit PCM wav): " + path);
                    }
                    return false;
                }
                raf = file;
                return true;
            } catch (IOException e) {
                failed = true;
                return false;
            }
        }

        private boolean parseHeader(RandomAccessFile f) throws IOException {
            byte[] head = new byte[12];
            f.seek(0);
            f.readFully(head);
            if (head[0] != 'R' || head[1] != 'I' || head[2] != 'F' || head[3] != 'F') return false;
            long length = f.length();
            long pos = 12;
            boolean haveFmt = false;
            while (pos + 8 <= length) {
                f.seek(pos);
                byte[] chunk = new byte[8];
                f.readFully(chunk);
                String id = new String(chunk, 0, 4, java.nio.charset.StandardCharsets.US_ASCII);
                long size = le32(chunk, 4);
                if (id.equals("fmt ")) {
                    byte[] fmt = new byte[16];
                    f.readFully(fmt);
                    int tag = le16(fmt, 0);
                    channels = le16(fmt, 2);
                    sampleRate = (int) le32(fmt, 4);
                    int bits = le16(fmt, 14);
                    if ((tag != 1 && tag != 0xFFFE) || bits != 16 || channels < 1 || channels > 2 || sampleRate <= 0) return false;
                    haveFmt = true;
                } else if (id.equals("data")) {
                    if (!haveFmt) return false;
                    dataStart = pos + 8;
                    // A streamed/unfinished file can carry 0 or 0xFFFFFFFF here: trust the real length.
                    long available = length - dataStart;
                    long declared = (size == 0 || size > available) ? available : size;
                    dataFrames = declared / (2L * channels);
                    return true;
                }
                pos += 8 + size + (size & 1);
            }
            return false;
        }

        private static final int BLOCK = 8192;
        private short[] block = new short[0];
        private long blockStart = Long.MIN_VALUE;

        /** One sample, through a small cache of the file (the pitch engine reads around a few positions); silence outside the file. */
        float sampleAt(long frame, int channel) {
            if (frame < 0 || frame >= dataFrames) return 0f;
            if (blockStart == Long.MIN_VALUE || frame < blockStart || frame >= blockStart + BLOCK) {
                blockStart = Math.max(0, frame - BLOCK / 4);
                short[] read = read(blockStart, BLOCK);
                if (block.length < BLOCK * channels) block = new short[BLOCK * channels];
                System.arraycopy(read, 0, block, 0, BLOCK * channels);
            }
            return block[(int) (frame - blockStart) * channels + Math.min(channel, channels - 1)];
        }

        /** {@code count} frames starting at source frame {@code first}; anything outside the file is silence. */
        short[] read(long first, int count) {
            int samples = count * channels;
            if (pcm.length < samples) pcm = new short[samples];
            java.util.Arrays.fill(pcm, 0, samples, (short) 0);

            long from = Math.max(0, first);
            long to = Math.min(dataFrames, first + count);
            if (to <= from) return pcm;

            int frameBytes = 2 * channels;
            int bytes = (int) ((to - from) * frameBytes);
            if (raw.length < bytes) raw = new byte[bytes];
            try {
                raf.seek(dataStart + from * frameBytes);
                raf.readFully(raw, 0, bytes);
            } catch (IOException e) {
                return pcm;
            }
            int offset = (int) (from - first) * channels;
            for (int i = 0; i < bytes / 2; i++) {
                pcm[offset + i] = (short) ((raw[i * 2] & 0xFF) | (raw[i * 2 + 1] << 8));
            }
            return pcm;
        }

        void close() {
            try {
                if (raf != null) raf.close();
            } catch (IOException ignored) {
            }
            raf = null;
        }

        private static int le16(byte[] b, int o) {
            return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
        }

        private static long le32(byte[] b, int o) {
            return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8) | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
        }
    }
}
