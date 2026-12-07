package com.vanvatcorporation.doubleclips.ui.renderer;

/**
 * Plays the timeline's sound at another preview speed (0.5x, 2x...) without changing its pitch, the way iOS's player does
 * ({@code audioTimePitchAlgorithm = .timeDomain}). Before, any speed other than 1x was treated as scrubbing: the preview only
 * heard 50 ms bursts, which stuttered.
 *
 * <p>WSOLA (waveform-similarity overlap-add): the mixed timeline sound is cut into 40 ms Hann-windowed grains that overlap by
 * half on the output, one output hop (20 ms) per grain; on the input the grains are {@code hop x speed} apart, so the sound
 * runs at the preview speed. Each grain is shifted by up to 10 ms to where it best continues the previous one (cross-
 * correlation), which keeps tones and voices clean instead of the "phasey" sound of plain overlap-add.
 *
 * <p>Streaming and random access: the source is read by timeline time, so a jump only needs {@link #reset}.
 * One instance per mixer thread; not thread-safe.
 */
final class PreviewTimeStretch {

    /** Reads {@code frames} frames of the timeline's mix from timeline time {@code t0} (seconds) into {@code acc}, stereo interleaved. */
    interface Source {
        void read(double t0, int frames, float[] acc);
    }

    private final int rate;
    private final int hop;      // output frames per grain step (= what next() writes)
    private final int grain;    // grain length (2 x hop)
    private final int search;   // the most a grain is shifted (frames, each way)
    private final float[] window;
    private final float[] buf;  // the input read for one grain: grain + 2 x search frames, stereo
    private final float[] out;  // overlap-add accumulator, grain frames, stereo
    private final float[] cont; // the natural continuation of the last grain (hop frames, mono): what the next one should match
    private final Source source;

    private double inPos;       // timeline seconds where the next grain nominally starts
    private boolean first = true;

    PreviewTimeStretch(Source source, int sampleRate, int hopFrames) {
        this.source = source;
        this.rate = sampleRate;
        this.hop = hopFrames;
        this.grain = hopFrames * 2;
        this.search = hopFrames / 2;
        this.window = new float[grain];
        for (int n = 0; n < grain; n++) window[n] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * n / grain)); // sums to 1 at 50 % overlap
        this.buf = new float[(grain + 2 * search) * 2];
        this.out = new float[grain * 2];
        this.cont = new float[hop];
    }

    /** Starts over at this timeline time (a seek, a restart, a speed change). */
    void reset(double timelineSeconds) {
        inPos = timelineSeconds;
        first = true;
        java.util.Arrays.fill(out, 0f);
    }

    /** The timeline time the sound written next is at. */
    double position() {
        return inPos;
    }

    /** Writes the next {@code hop} frames (stereo interleaved) into {@code dst}, advancing the timeline by {@code hop x speed}. */
    void next(double speed, float[] dst) {
        source.read(inPos - search / (double) rate, grain + 2 * search, buf);

        int best = 0;
        if (!first) {
            // The shift whose start looks most like the continuation of the previous grain (normalised cross-correlation, mono).
            double bestScore = -Double.MAX_VALUE;
            for (int d = -search; d <= search; d += 2) {
                int base = search + d;
                double dot = 0, energy = 1e-9;
                for (int n = 0; n < hop; n += 2) {
                    int i = (base + n) * 2;
                    float m = buf[i] + buf[i + 1];
                    dot += m * cont[n];
                    energy += m * m;
                }
                double score = dot / Math.sqrt(energy);
                if (score > bestScore) {
                    bestScore = score;
                    best = d;
                }
            }
        }
        first = false;
        int start = search + best;

        for (int n = 0; n < grain; n++) {
            int i = (start + n) * 2;
            float w = window[n];
            out[n * 2] += buf[i] * w;
            out[n * 2 + 1] += buf[i + 1] * w;
        }
        for (int n = 0; n < hop; n++) {
            int i = (start + hop + n) * 2;
            cont[n] = buf[i] + buf[i + 1];
        }

        System.arraycopy(out, 0, dst, 0, hop * 2);
        System.arraycopy(out, hop * 2, out, 0, (grain - hop) * 2);
        java.util.Arrays.fill(out, (grain - hop) * 2, grain * 2, 0f);
        inPos += hop * speed / rate;
    }
}
