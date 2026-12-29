package com.vanvatcorporation.doubleclips;

/**
 * Optical flow for the WHOLE exported video (the clips have their own): the finished picture gets in-between frames until it has
 * {@code fps} frames per second, and that is the frame rate of the file, whatever the project's is. The GPU engines run it as a task
 * of its own over the rendered video; the FFmpeg engine as the last filter of its command. The same file is in the Desktop and the
 * Android app. Plain Java.
 *
 * <p>Saved in the project's settings as {@code exportOpticalFlow} and {@code exportOpticalFlowFps} on every platform.
 */
public final class ExportSmoothing {
    private ExportSmoothing() {}

    public static final int DEFAULT_FPS = 60;

    /** The saved target; the usual one for a project without it. */
    public static int fps(int saved) { return saved > 0 ? saved : DEFAULT_FPS; }

    /**
     * Whether this export runs it. Not for a GIF (never above 25 fps) or sound alone, not for a template's preview, and not when the
     * project already has that frame rate (there is nothing to make).
     */
    public static boolean applies(boolean on, int savedFps, int projectFps, ExportFormat format, boolean asTemplate) {
        return on && !asTemplate && format.isVideo() && fps(savedFps) != projectFps;
    }

    /** ffmpeg: from {@code in} to {@code out} (labels with their brackets). The last picture is held first: minterpolate drops the end otherwise. */
    public static String filter(String in, String out, int savedFps) {
        return in + "tpad=stop_mode=clone:stop_duration=1,minterpolate=fps=" + fps(savedFps) + out;
    }
}
