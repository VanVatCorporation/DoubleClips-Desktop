package com.vanvatcorporation.doubleclips.data.editing;

import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.UnknownKeysHolder;

import com.google.gson.annotations.Expose;
import java.io.Serializable;

public class VideoSettings implements Serializable, UnknownKeysHolder {
    /** Keys of this object's JSON that no field maps to (another platform's), kept across a save. See {@link UnknownKeysHolder}. */
    private transient JsonObject unknownKeys;
    @Override public JsonObject getUnknownKeys() { return unknownKeys; }
    @Override public void setUnknownKeys(JsonObject keys) { unknownKeys = keys; }

    @Expose public int videoWidth;
    @Expose public int videoHeight;
    @Expose public int frameRate;
    @Expose public int crf;
    @Expose public int bitrate;
    @Expose public int clipCap;
    @Expose public String preset;
    @Expose public String tune;
    @Expose public boolean isStretchToFull;
    @Expose public boolean useHardwareAccel;
    // "ffmpeg" or "opengl" - mirrors Android's VideoSettings.renderEngine.
    // Default ffmpeg: the OpenGL export doesn't have feature parity yet (see
    // OpenGLEdit.getUnsupportedFeatures()). Settings JSON saved before this
    // field existed will Gson-deserialize it to null; getRenderEngine() below
    // falls back to "ffmpeg" for exactly that case.
    @Expose public String renderEngine;
    // True once the user picked an engine themselves. Until then the engine is OpenGL (the default for every project, old
    // ones included: their saved "ffmpeg" was only the old default, not a choice).
    @Expose public boolean renderEngineChosen;

    /** The file an export ends in ({@link com.vanvatcorporation.doubleclips.ExportFormat}); null in older projects = MP4. The phones use the same key. */
    @Expose public String exportFormat;
    /** How big an exported GIF gets ({@link com.vanvatcorporation.doubleclips.ExportFormat.GifSize}). */
    @Expose public String exportGifSize;
    /** Optical flow for the whole exported video, up to {@link #exportOpticalFlowFps} (0 = never chosen, see ExportSmoothing). The phones use the same keys. */
    @Expose public boolean exportOpticalFlow;
    @Expose public int exportOpticalFlowFps;

    public int outputWidth;
    public int outputHeight;

    public VideoSettings(int videoWidth, int videoHeight, int frameRate, int crf, int clipCap, String preset, String tune) {
        this.videoWidth = videoWidth;
        this.videoHeight = videoHeight;
        this.frameRate = frameRate;
        this.crf = crf;
        this.bitrate = 15;
        this.clipCap = clipCap;
        this.preset = preset;
        this.tune = tune;
        this.isStretchToFull = false;
        this.useHardwareAccel = true;
        this.renderEngine = "opengl";
    }

    public static VideoSettings createDefault() {
        return new VideoSettings(1920, 1080, 30, 23, 10, "medium", "film");
    }

    public static class FfmpegPreset {
        public static final String PLACEBO = "placebo";
        public static final String VERYSLOW = "veryslow";
        public static final String SLOWER = "slower";
        public static final String SLOW = "slow";
        public static final String MEDIUM = "medium";
        public static final String FAST = "fast";
        public static final String FASTER = "faster";
        public static final String VERYFAST = "veryfast";
        public static final String SUPERFAST = "superfast";
        public static final String ULTRAFAST = "ultrafast";
    }

    public static class FfmpegTune {
        public static final String FILM = "film";
        public static final String ANIMATION = "animation";
        public static final String GRAIN = "grain";
        public static final String STILLIMAGE = "stillimage";
        public static final String FASTDECODE = "fastdecode";
        public static final String ZEROLATENCY = "zerolatency";
    }

    public int getFrameRate() { return frameRate; }
    public boolean isStretchToFull() { return isStretchToFull; }
    public boolean isUseHardwareAccel() { return useHardwareAccel; }

    public String getRenderEngine() { return renderEngineChosen && renderEngine != null ? renderEngine : "opengl"; }
    public void setRenderEngine(String renderEngine) { this.renderEngine = renderEngine; this.renderEngineChosen = true; }
    public boolean isOpenGlRenderEngine() { return "opengl".equals(getRenderEngine()); }

    /** The same picture with fewer losses, for a render that is encoded once more afterwards. */
    public VideoSettings forIntermediate() {
        VideoSettings s = new VideoSettings(videoWidth, videoHeight, frameRate, Math.max(1, crf - 8), clipCap, preset, tune);
        s.bitrate = bitrate > Integer.MAX_VALUE / 2 ? bitrate : bitrate * 2;
        s.isStretchToFull = isStretchToFull;
        s.useHardwareAccel = useHardwareAccel;
        return s;
    }

    public int getClipCap() { return clipCap; }

    public int getCRF() { return crf; }
    public int getBitrate() { return bitrate; }
    public String getPreset() { return preset; }
    public String getTune() { return tune; }

    public int getRenderVideoWidth(boolean isTemplate) {
        return videoWidth;
    }
    public int getRenderVideoHeight(boolean isTemplate) {
        return videoHeight;
    }
}
