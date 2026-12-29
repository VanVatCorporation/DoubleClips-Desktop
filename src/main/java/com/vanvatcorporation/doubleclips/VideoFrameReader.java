package com.vanvatcorporation.doubleclips;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Hands over a video's frames one after the other, small and in RGB, at {@link #FPS} a second (motion tracking looks at every one).
 * They come straight out of the bundled ffmpeg's output, nothing is written to disk. The desktop side of Android's class.
 */
public final class VideoFrameReader {

    public static final int FPS = 30;
    /** Frames asked for ahead of the first one wanted, so the frame on screen at that moment is known even right after the jump. */
    private static final int LEAD = 6;

    public interface Sink {
        /** @param rgb 3 bytes a pixel, reused for the next frame. @return false to stop */
        boolean frame(int index, byte[] rgb);
    }

    private VideoFrameReader() {}

    /** @return how many frames were handed over ({@code count}, or fewer at the end of the file or after a stop) */
    public static int read(String path, int first, int count, int width, int height, Sink sink) throws IOException {
        int lead = Math.min(LEAD, first);
        // Each frame is placed on the first slot at or after its time, i.e. a slot holds the frame on screen at that moment.
        String filter = String.format(Locale.US, "setpts=PTS+0.031/TB,fps=%d:round=down:start_time=0,scale=%d:%d", FPS, width, height);
        Process process = new ProcessBuilder(FFmpegEditNative.getFfmpegPath(), "-v", "error", "-nostdin",
                "-ss", String.format(Locale.US, "%.6f", (first - lead) / (double) FPS), "-i", path, "-an", "-sn", "-vf", filter,
                "-pix_fmt", "rgb24", "-frames:v", String.valueOf(count + lead), "-f", "rawvideo", "-")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        int handed = 0;
        try (InputStream in = process.getInputStream()) {
            byte[] rgb = new byte[width * height * 3];
            for (int index = -lead; handed < count; index++) {
                if (in.readNBytes(rgb, 0, rgb.length) < rgb.length) break;
                if (index < 0) continue;
                handed++;
                if (!sink.frame(first + index, rgb)) break;
            }
        } finally {
            process.destroy();
        }
        return handed;
    }
}
