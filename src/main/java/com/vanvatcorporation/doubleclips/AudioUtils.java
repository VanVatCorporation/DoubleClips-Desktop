package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;

public class AudioUtils {

    /**
     * The waveform of an AUDIO clip for ONE STRETCH of it, {@code fromSeconds}..{@code toSeconds} of its own timeline (0 = the clip's
     * start), one bar per pixel column: the caller asks for the stretch around the viewport and places the image there. Null when the
     * preview WAV is missing or not 16-bit PCM.
     *
     * Visual style: dark navy background, teal/blue symmetric bars centred on midline.
     */
    public static Image generateAudioWaveformImage(String wavPath, Clip clip, float pixelsPerSecond, int trackHeight,
                                                   double fromSeconds, double toSeconds) {
        final float[] amps = levels(wavPath, clip, pixelsPerSecond, fromSeconds, toSeconds);
        if (amps == null) return null;
        final int barCount = amps.length, bmpW = barCount;
        final int bmpH = Math.max(1, trackHeight - 4);

        // Draw waveform using AWT
        BufferedImage bmp = new BufferedImage(bmpW, bmpH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = bmp.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        // Background: dark navy
        g.setColor(new Color(0x0D, 0x1B, 0x2A));
        g.fillRect(0, 0, bmpW, bmpH);

        // Baseline
        g.setColor(new Color(0x1E, 0x90, 0xFF, 60)); // 60 alpha out of 255
        g.setStroke(new BasicStroke(1f));
        float midY = bmpH / 2f;
        g.drawLine(0, (int) midY, bmpW, (int) midY);

        // Bars
        final float MAX_HALF = midY - 2f;
        for (int b = 0; b < barCount; b++) {
            // Boost the amplitude for better visibility (common in editors)
            float amp = Float.isNaN(amps[b]) ? 0f : Math.min(1f, amps[b]);
            float boostedAmp = Math.min(1.0f, amp * 1.125f); // Hardcoded 1.125f boosted, should be in settings
            float halfBar = Math.max(2f, boostedAmp * MAX_HALF);
            int top = (int) (midY - halfBar);
            int height = (int) (halfBar * 2);

            int alpha = (int) (10 + 245 * amp);
            alpha = Math.max(0, Math.min(255, alpha));
            g.setColor(new Color(0x1E, 0x90, 0xFF, alpha));
            g.fillRoundRect(b, top, 1, height, 3, 3);
        }
        g.dispose();

        // Convert to JavaFX Image
        WritableImage fxImage = new WritableImage(bmpW, bmpH);
        int[] argb = new int[bmpW * bmpH];
        bmp.getRGB(0, 0, bmpW, bmpH, argb, 0, bmpW);
        fxImage.getPixelWriter().setPixels(0, 0, bmpW, bmpH, PixelFormat.getIntArgbInstance(), argb, 0, bmpW);
        return fxImage;
    }

    /**
     * The audio of a VIDEO clip as a thin band for the bottom of its tiles (the iOS app shows the same). A
     * translucent dark strip with white mirrored bars, drawn for the part of the source the clip shows (trim, speed
     * and speed curves included), scaled by the clip's volume. Returns null when the preview WAV is missing or not 16-bit PCM.
     */
    public static Image generateVideoWaveformBand(String wavPath, Clip clip, float pixelsPerSecond, int bandHeight) {
        return generateVideoWaveformBand(wavPath, clip, pixelsPerSecond, bandHeight, 0.0, clip.duration);
    }

    /**
     * The band for ONE STRETCH of the clip, {@code fromSeconds}..{@code toSeconds} of its own timeline (0 = the clip's start), one
     * bar per pixel column. A long clip at a high zoom is far wider than any bitmap can be: drawing the whole clip into a capped
     * bitmap and stretching it over the clip's width smeared every bar over dozens of pixels, so the caller asks only for the
     * stretch around the viewport and places the image there. At most 4096 columns.
     */
    public static Image generateVideoWaveformBand(String wavPath, Clip clip, float pixelsPerSecond, int bandHeight,
                                                  double fromSeconds, double toSeconds) {
        final float[] levels = levels(wavPath, clip, pixelsPerSecond, fromSeconds, toSeconds);
        if (levels == null) return null;
        final int bars = levels.length, bmpW = bars;
        BufferedImage bmp = new BufferedImage(bmpW, bandHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = bmp.createGraphics();
        g.setColor(new Color(0, 0, 0, 115));                      // a scrim, so the bars read over any picture
        g.fillRect(0, 0, bmpW, bandHeight);
        float mid = bandHeight / 2f;
        g.setColor(new Color(255, 255, 255, 215));
        for (int b = 0; b < bars; b++) {
            if (Float.isNaN(levels[b])) continue;
            double rms = levels[b];
            double h = Math.min(1.0, Math.pow(rms * 2.0, 0.7));    // lifted so quiet speech still shows
            int half = (int) Math.max(1, h * (mid - 1));
            g.fillRect(b, (int) (mid - half), 1, half * 2);
        }
        g.dispose();

        WritableImage fx = new WritableImage(bmpW, bandHeight);
        int[] argb = new int[bmpW * bandHeight];
        bmp.getRGB(0, 0, bmpW, bandHeight, argb, 0, bmpW);
        fx.getPixelWriter().setPixels(0, 0, bmpW, bandHeight, PixelFormat.getIntArgbInstance(), argb, 0, bmpW);
        return fx;
    }

    /**
     * How loud each bar (one per pixel column, at most 4096) of a stretch of the clip is, 0..1, with its volume; NaN where there is no
     * sound. The samples are never collected: the file is streamed once into per-bar sums, so a long file costs a few milliseconds and
     * no memory. Null when the preview WAV is missing or not 16-bit PCM.
     */
    static float[] levels(String wavPath, Clip clip, float pixelsPerSecond, double fromSeconds, double toSeconds) {
        final double from = Math.max(0.0, fromSeconds);
        final double span = Math.max(1e-3, Math.min(clip.duration, toSeconds) - from);
        final int bmpW = (int) Math.max(8, Math.min(4096, Math.round(span * pixelsPerSecond)));
        final int bars = bmpW;                                    // one bar per pixel column
        final double[] sumSq = new double[bars];
        final int[] count = new int[bars];
        try {
            File f = new File(wavPath);
            if (!f.exists()) return null;
            final com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap speedMap = clip.timeMapSnapshot();
            try (AudioInputStream ais = AudioSystem.getAudioInputStream(f)) {
                javax.sound.sampled.AudioFormat fmt = ais.getFormat();
                if (fmt.getSampleSizeInBits() != 16 || fmt.isBigEndian()) return null;
                int frameSize = fmt.getFrameSize();
                double rate = fmt.getSampleRate();
                final double windowSource = speedMap.sourceOffset(from);          // source seconds, from the trim, where the stretch begins
                // A reversed video plays its used range backwards from its end: timeline time t is at source position
                // (originalDuration - endClipTrim) - offset(t). The file is read forward, so the stretch is read from its
                // LOWEST source position and the bars are filled from the right (mirrored) to match the timeline.
                final boolean reversed = clip.playsBackwards();
                final double usedEnd = clip.originalDuration - clip.endClipTrim;
                final double lowSource = reversed
                        ? Math.max(0.0, usedEnd - speedMap.sourceOffset(from + span))
                        : clip.startClipTrim + windowSource;
                long startFrame = (long) (lowSource * rate);
                long toSkip = startFrame * frameSize, skipped = 0;
                while (skipped < toSkip) {
                    long r = ais.skip(toSkip - skipped);
                    if (r <= 0) break;
                    skipped += r;
                }
                // Source frame (relative to the trim) at which each bar ends.
                double[] edge = new double[bars];
                for (int b = 0; b < bars; b++) {
                    if (!reversed) {
                        edge[b] = (speedMap.sourceOffset(from + span * (b + 1) / (double) bars) - windowSource) * rate;
                    } else {
                        // forward bar j is timeline bar (bars-1-j); it ends at the source position of that bar's START time
                        double tStart = from + span * (bars - 1 - b) / (double) bars;
                        edge[b] = (usedEnd - speedMap.sourceOffset(tStart) - lowSource) * rate;
                    }
                }
                float volume = com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.plain(clip);
                // A keyframed volume: each bar is as loud as the volume at its own moment.
                final boolean keyedVolume = com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.isAnimated(clip);
                final float[] barVolume = new float[bars];
                for (int b = 0; b < bars; b++) {
                    barVolume[b] = keyedVolume
                            ? com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.gainAt(clip, (float) (clip.startTime + from + span * (b + 0.5) / bars))
                            : volume;
                }
                byte[] buf = new byte[frameSize * 2048];
                long frame = 0;
                int bar = 0;
                int read;
                while (bar < bars && (read = ais.read(buf)) > 0) {
                    int frames = read / frameSize;
                    for (int i = 0; i < frames && bar < bars; i++, frame++) {
                        while (bar < bars - 1 && frame >= edge[bar]) bar++;
                        int o = i * frameSize;
                        int slot = reversed ? bars - 1 - bar : bar;                 // where this bar sits on the timeline
                        for (int c = o; c + 1 < o + frameSize; c += 2) {            // every channel: a sound can be on one side only
                            double v = (short) ((buf[c] & 0xFF) | (buf[c + 1] << 8)) / 32768.0 * barVolume[slot];
                            sumSq[slot] += v * v;
                            count[slot]++;
                        }
                        if (frame >= edge[bars - 1]) { bar = bars; break; }
                    }
                }
            }
        } catch (Exception e) {
            return null;
        }

        float[] levels = new float[bars];
        for (int b = 0; b < bars; b++) levels[b] = count[b] == 0 ? Float.NaN : (float) Math.sqrt(sumSq[b] / count[b]);
        return levels;
    }
}
