package com.vanvatcorporation.doubleclips.data.editing;

import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.UnknownKeysHolder;

import com.google.gson.annotations.Expose;
import java.io.Serializable;

public class VideoProperties implements Serializable, UnknownKeysHolder {
    /** Keys of this object's JSON that no field maps to (another platform's), kept across a save. See {@link UnknownKeysHolder}. */
    private transient JsonObject unknownKeys;
    @Override public JsonObject getUnknownKeys() { return unknownKeys; }
    @Override public void setUnknownKeys(JsonObject keys) { unknownKeys = keys; }

    @Expose public float valuePosX;
    @Expose public float valuePosY;
    @Expose public float valueRot;
    @Expose public float valueScaleX;
    @Expose public float valueScaleY;
    @Expose public float valueOpacity;
    @Expose public float valueSpeed;
    @Expose public float valueHue;
    @Expose public float valueSaturation;
    @Expose public float valueBrightness;
    @Expose public float valueTemperature;
    // Synced from Android's VideoProperties. valueVolume is the clip's plain volume, the same field iOS and Android use
    // (see VolumeCurve); the two pivot fields are used by OpenGLEdit/FFmpegEdit.
    /** Normalized pivot X within the clip [0.0 = left ... 1.0 = right]. PosX/PosY is the canvas
     *  position of the clip's UNSCALED top-left; scale and rotation happen around this pivot.
     *  Default 0.5 (the centre); Gson leaves it at the constructor default for older project JSON. */
    @Expose public float valuePivotX;
    @Expose public float valuePivotY;
    @Expose public float valueVolume;
    /** Internal crop of THIS clip's picture (not the media file): the content is magnified by cropZoom (>= 1, 1 = whole picture)
     *  inside the clip's own frame, and cropPanX/Y (-1..1) slides the visible window over it (0 = centred, +1 = right / bottom edge).
     *  The clip's box on the canvas does not change. Keyframed only by name. */
    @Expose public float valueCropZoom = 1f;
    /** The crop box's shape and turn: its height is cropZoom x cropRatio times smaller than the picture (1 = the frame's own shape, else it is
     *  shown undistorted inside the frame), cropRot degrees clockwise. See {@link com.vanvatcorporation.doubleclips.CropBox}. */
    @Expose public float valueCropRatio = 1f;
    @Expose public float valueCropRot = 0f;
    @Expose public float valueCropPanX = 0f;
    @Expose public float valueCropPanY = 0f;
    /** Perspective: how far the corners 0 TL, 1 TR, 2 BR, 3 BL are pulled, as fractions of the clip's box (see Perspective). Keyframed like the crop. */
    @Expose public float valuePerspX0 = 0f;
    @Expose public float valuePerspY0 = 0f;
    @Expose public float valuePerspX1 = 0f;
    @Expose public float valuePerspY1 = 0f;
    @Expose public float valuePerspX2 = 0f;
    @Expose public float valuePerspY2 = 0f;
    @Expose public float valuePerspX3 = 0f;
    @Expose public float valuePerspY3 = 0f;
    /** Mirror of THIS clip's picture (left/right, top/bottom); not keyframed. */
    @Expose public boolean flipH = false, flipV = false;
    /**
     * The strength of the clip's effect (an effect clip's, or a clip's own {@link Clip#clipEffect}), only ever ANIMATED: the
     * static strength is the effect's {@code params["intensity"]}, so this is never read for a clip without a "strength"
     * keyframe. iOS's and Android's valueStrength: same key, default 1.
     */
    @Expose public float valueStrength = 1;
    /** The motion blur's Blur / Blend sliders (see {@link ClipMotionBlur}), plain or keyframed like every property: 0 ... 100. */
    @Expose public float valueMotionBlur = ClipMotionBlur.DEFAULT_BLUR;
    @Expose public float valueMotionBlend = ClipMotionBlur.DEFAULT_BLEND;
    /**
     * The clip's audio effects (see {@link AudioFx}), plain or keyframed like every property: gain in dB, pan -1 (left) ... 1 (right),
     * the left / right channel volume (1 = as is) and the pitch in semitones. Only a keyframe that names one of these channels holds it.
     */
    @Expose public float valueAudioGain = 0f;
    @Expose public float valueAudioPan = 0f;
    @Expose public float valueAudioLeft = 1f;
    @Expose public float valueAudioRight = 1f;
    @Expose public float valueAudioPitch = 0f;
    /** Strength of the clip's In / Out animation, only ever ANIMATED (the static one is AnimationClip.strength). Default 1. */
    @Expose public float valueAnimInStrength = 1f;
    @Expose public float valueAnimOutStrength = 1f;
    /**
     * What the chroma-key sliders (see {@link ChromaKey}) were in a keyframe, per key per slider (ValueType.chromaIndex()).
     * Only keyframes ever carry them: the plain values live in the ChromaKey itself, so this stays null (and out of the
     * file) for a clip's own properties and for any keyframe that doesn't key a slider.
     */
    @Expose public float[] valueChroma;

    public VideoProperties() {
        this.valuePosX = 0;
        this.valuePosY = 0;
        this.valueRot = 0;
        this.valueScaleX = 1;
        this.valueScaleY = 1;
        this.valueOpacity = 1;
        this.valueSpeed = 1;
        this.valueHue = 0;
        this.valueSaturation = 1;
        this.valueBrightness = 0;
        this.valueTemperature = 6500;
        this.valuePivotX = 0.5f;
        this.valuePivotY = 0.5f;
        this.valueVolume = 1;
        this.valueStrength = 1;
        this.valueMotionBlur = ClipMotionBlur.DEFAULT_BLUR;
        this.valueMotionBlend = ClipMotionBlur.DEFAULT_BLEND;
        this.valueAudioGain = 0;
        this.valueAudioPan = 0;
        this.valueAudioLeft = 1;
        this.valueAudioRight = 1;
        this.valueAudioPitch = 0;
        this.valueAnimInStrength = 1;
        this.valueAnimOutStrength = 1;
    }

    /** The clip's perspective: x and y of the corners TL, TR, BR, BL, how far each is pulled, as fractions of the box (see Perspective). */
    public float[] perspective() {
        return new float[]{valuePerspX0, valuePerspY0, valuePerspX1, valuePerspY1, valuePerspX2, valuePerspY2, valuePerspX3, valuePerspY3};
    }

    public void setPerspective(float[] c) {
        valuePerspX0 = c == null ? 0f : c[0];
        valuePerspY0 = c == null ? 0f : c[1];
        valuePerspX1 = c == null ? 0f : c[2];
        valuePerspY1 = c == null ? 0f : c[3];
        valuePerspX2 = c == null ? 0f : c[4];
        valuePerspY2 = c == null ? 0f : c[5];
        valuePerspX3 = c == null ? 0f : c[6];
        valuePerspY3 = c == null ? 0f : c[7];
    }

    public boolean hasCrop() { return valueCropZoom > 1.0001f || valueCropRatio != 1f || valueCropRot != 0f; }

    public VideoProperties(VideoProperties other) {
        copyUnknownKeysFrom(other);
        this.valuePosX = other.valuePosX;
        this.valuePosY = other.valuePosY;
        this.valueRot = other.valueRot;
        this.valueScaleX = other.valueScaleX;
        this.valueScaleY = other.valueScaleY;
        this.valueOpacity = other.valueOpacity;
        this.valueSpeed = other.valueSpeed;
        this.valueHue = other.valueHue;
        this.valueSaturation = other.valueSaturation;
        this.valueBrightness = other.valueBrightness;
        this.valueTemperature = other.valueTemperature;
        this.valuePivotX = other.valuePivotX;
        this.valuePivotY = other.valuePivotY;
        this.valueVolume = other.valueVolume;
        this.valueCropZoom = other.valueCropZoom;
        this.valueCropRatio = other.valueCropRatio;
        this.valueCropRot = other.valueCropRot;
        this.valueCropPanX = other.valueCropPanX;
        this.valueCropPanY = other.valueCropPanY;
        setPerspective(other.perspective());
        this.flipH = other.flipH;
        this.flipV = other.flipV;
        this.valueStrength = other.valueStrength;
        this.valueMotionBlur = other.valueMotionBlur;
        this.valueMotionBlend = other.valueMotionBlend;
        this.valueAudioGain = other.valueAudioGain;
        this.valueAudioPan = other.valueAudioPan;
        this.valueAudioLeft = other.valueAudioLeft;
        this.valueAudioRight = other.valueAudioRight;
        this.valueAudioPitch = other.valueAudioPitch;
        this.valueAnimInStrength = other.valueAnimInStrength;
        this.valueAnimOutStrength = other.valueAnimOutStrength;
        this.valueChroma = other.valueChroma == null ? null : other.valueChroma.clone();
    }

    public float getValue(ValueType valueType) {
        switch (valueType) {
            case PosX: return valuePosX;
            case PosY: return valuePosY;
            case Rot: return valueRot;
            case RotInRadians: return (float) Math.toRadians(valueRot);
            case ScaleX: return valueScaleX;
            case ScaleY: return valueScaleY;
            case PivotX: return valuePivotX;
            case PivotY: return valuePivotY;
            case Volume: return valueVolume;
            case Opacity: return valueOpacity;
            case Speed: return valueSpeed;
            case Hue: return valueHue;
            case Saturation: return valueSaturation;
            case Brightness: return valueBrightness;
            case Temperature: return valueTemperature;
            case Strength: return valueStrength;
            case MotionBlur: return valueMotionBlur;
            case MotionBlend: return valueMotionBlend;
            case AudioGain: return valueAudioGain;
            case AudioPan: return valueAudioPan;
            case AudioLeft: return valueAudioLeft;
            case AudioRight: return valueAudioRight;
            case AudioPitch: return valueAudioPitch;
            case AnimInStrength: return valueAnimInStrength;
            case CropZoom: return valueCropZoom;
            case CropRatio: return valueCropRatio;
            case CropRot: return valueCropRot;
            case CropPanX: return valueCropPanX;
            case CropPanY: return valueCropPanY;
            case PerspX0: return valuePerspX0;
            case PerspY0: return valuePerspY0;
            case PerspX1: return valuePerspX1;
            case PerspY1: return valuePerspY1;
            case PerspX2: return valuePerspX2;
            case PerspY2: return valuePerspY2;
            case PerspX3: return valuePerspX3;
            case PerspY3: return valuePerspY3;
            case AnimOutStrength: return valueAnimOutStrength;
            default:
                if (valueType.isChroma()) return valueChroma == null ? 0f : valueChroma[valueType.chromaIndex()];
                return 1;
        }
    }

    public void setValue(float v, ValueType valueType) {
        switch (valueType) {
            case PosX: valuePosX = v; break;
            case PosY: valuePosY = v; break;
            case Rot: valueRot = v; break;
            case ScaleX: valueScaleX = v; break;
            case ScaleY: valueScaleY = v; break;
            case PivotX: valuePivotX = v; break;
            case PivotY: valuePivotY = v; break;
            case Volume: valueVolume = v; break;
            case Opacity: valueOpacity = v; break;
            case Speed: valueSpeed = v; break;
            case Hue: valueHue = v; break;
            case Saturation: valueSaturation = v; break;
            case Brightness: valueBrightness = v; break;
            case Temperature: valueTemperature = v; break;
            case Strength: valueStrength = v; break;
            case MotionBlur: valueMotionBlur = v; break;
            case MotionBlend: valueMotionBlend = v; break;
            case AudioGain: valueAudioGain = v; break;
            case AudioPan: valueAudioPan = v; break;
            case AudioLeft: valueAudioLeft = v; break;
            case AudioRight: valueAudioRight = v; break;
            case AudioPitch: valueAudioPitch = v; break;
            case AnimInStrength: valueAnimInStrength = v; break;
            case CropZoom: valueCropZoom = v; break;
            case CropRatio: valueCropRatio = v; break;
            case CropRot: valueCropRot = v; break;
            case CropPanX: valueCropPanX = v; break;
            case CropPanY: valueCropPanY = v; break;
            case PerspX0: valuePerspX0 = v; break;
            case PerspY0: valuePerspY0 = v; break;
            case PerspX1: valuePerspX1 = v; break;
            case PerspY1: valuePerspY1 = v; break;
            case PerspX2: valuePerspX2 = v; break;
            case PerspY2: valuePerspY2 = v; break;
            case PerspX3: valuePerspX3 = v; break;
            case PerspY3: valuePerspY3 = v; break;
            case AnimOutStrength: valueAnimOutStrength = v; break;
            default:
                if (valueType.isChroma()) {
                    if (valueChroma == null) {
                        if (v == 0f) break; // nothing to keep: stay null
                        valueChroma = new float[ChromaKey.MAX_KEYS * ChromaKey.PARAM_COUNT];
                    }
                    valueChroma[valueType.chromaIndex()] = v;
                }
                break;
        }
    }

    public enum ValueType {
        PosX, PosY, Rot, RotInRadians, ScaleX, ScaleY, PivotX, PivotY, Opacity, Speed, Volume, Hue, Saturation, Brightness, Temperature, Strength,
        // The motion blur sliders: before the chroma constants, which have to stay the LAST ones.
        MotionBlur, MotionBlend,
        // The audio effects (AudioFx): before the chroma constants too.
        AudioGain, AudioPan, AudioLeft, AudioRight, AudioPitch,
        AnimInStrength, AnimOutStrength, CropZoom, CropRatio, CropRot, CropPanX, CropPanY,
        PerspX0, PerspY0, PerspX1, PerspY1, PerspX2, PerspY2, PerspX3, PerspY3,
        // The chroma-key sliders, one per key per slider (a clip carries up to ChromaKey.MAX_KEYS keys): they are the LAST
        // constants, in this order, which isChroma() / chromaIndex() rely on. Raising MAX_KEYS needs a group more here.
        ChromaIntensity0, ChromaShadow0, ChromaFeather0, ChromaCleanUp0,
        ChromaIntensity1, ChromaShadow1, ChromaFeather1, ChromaCleanUp1,
        ChromaIntensity2, ChromaShadow2, ChromaFeather2, ChromaCleanUp2,
        ChromaIntensity3, ChromaShadow3, ChromaFeather3, ChromaCleanUp3,
        ChromaIntensity4, ChromaShadow4, ChromaFeather4, ChromaCleanUp4,
        ChromaIntensity5, ChromaShadow5, ChromaFeather5, ChromaCleanUp5;

        static {
            // Fails at once, not as a keyframe that silently can't be made, when MAX_KEYS and the constants above disagree.
            if (values().length - ChromaIntensity0.ordinal() != ChromaKey.MAX_KEYS * ChromaKey.PARAM_COUNT) {
                throw new IllegalStateException("ValueType has " + (values().length - ChromaIntensity0.ordinal())
                        + " chroma constants but ChromaKey.MAX_KEYS * PARAM_COUNT is " + ChromaKey.MAX_KEYS * ChromaKey.PARAM_COUNT);
            }
        }

        /** One of the chroma-key sliders. */
        public boolean isChroma() { return ordinal() >= ChromaIntensity0.ordinal(); }
        /** 0 ... MAX_KEYS * PARAM_COUNT - 1: the slot in {@link VideoProperties#valueChroma}. */
        public int chromaIndex() { return ordinal() - ChromaIntensity0.ordinal(); }
        /** Which key of the clip's list (0-based) this chroma slider belongs to. */
        public int chromaKey() { return chromaIndex() / ChromaKey.PARAM_COUNT; }
        /** Which slider: ChromaKey.INTENSITY ... CLEAN_UP. */
        public int chromaParam() { return chromaIndex() % ChromaKey.PARAM_COUNT; }

        /** The channel of slider {@code param} (ChromaKey.INTENSITY ...) of key number {@code key} (0 ... MAX_KEYS - 1). */
        public static ValueType chroma(int key, int param) {
            if (key < 0 || key >= ChromaKey.MAX_KEYS || param < 0 || param >= ChromaKey.PARAM_COUNT) {
                throw new IndexOutOfBoundsException("chroma key " + key + ", slider " + param);
            }
            return values()[ChromaIntensity0.ordinal() + key * ChromaKey.PARAM_COUNT + param];
        }

        /** The perspective corners: x, y of TL, TR, BR, BL. */
        public static final java.util.List<ValueType> PERSPECTIVE = java.util.Collections.unmodifiableList(java.util.Arrays.asList(
                PerspX0, PerspY0, PerspX1, PerspY1, PerspX2, PerspY2, PerspX3, PerspY3));

        /** The properties a keyframe can hold one by one, in the order of {@link KeyframeChannels#ALL}
         *  (RotInRadians is only Rot expressed in radians, so it is not a property of its own). */
        public static final ValueType[] CHANNELS = channels();

        private static ValueType[] channels() {
            java.util.List<ValueType> list = new java.util.ArrayList<>(java.util.Arrays.asList(
                    PosX, PosY, Rot, ScaleX, ScaleY, PivotX, PivotY, Opacity, Speed, Volume, Hue, Saturation, Brightness, Temperature, Strength, MotionBlur, MotionBlend,
                    AudioGain, AudioPan, AudioLeft, AudioRight, AudioPitch, AnimInStrength, AnimOutStrength, CropZoom, CropRatio, CropRot, CropPanX, CropPanY));
            list.addAll(PERSPECTIVE);
            for (ValueType t : values()) if (t.isChroma()) list.add(t);
            return list.toArray(new ValueType[0]);
        }

        /** The name this property goes by in a keyframe's {@code channels} list - iOS's raw value ("posX", "scaleY"...). */
        public String channelName() {
            switch (this) {
                case PosX: return "posX";
                case PosY: return "posY";
                case Rot:
                case RotInRadians: return "rot";
                case ScaleX: return "scaleX";
                case ScaleY: return "scaleY";
                case PivotX: return "pivotX";
                case PivotY: return "pivotY";
                case Opacity: return "opacity";
                case Speed: return "speed";
                case Volume: return "volume";
                case Hue: return "hue";
                case Saturation: return "saturation";
                case Brightness: return "brightness";
                case Temperature: return "temperature";
                case Strength: return "strength";
                case MotionBlur: return "motionBlur";
                case MotionBlend: return "motionBlend";
                case AudioGain: return "audioGain";
                case AudioPan: return "audioPan";
                case AudioLeft: return "audioLeft";
                case AudioRight: return "audioRight";
                case AudioPitch: return "audioPitch";
                case AnimInStrength: return "animInStrength";
                case AnimOutStrength: return "animOutStrength";
                case CropZoom: return "cropZoom";
                case CropRatio: return "cropRatio";
                case CropRot: return "cropRot";
                case CropPanX: return "cropPanX";
                case CropPanY: return "cropPanY";
                case PerspX0: return "perspX0";
                case PerspY0: return "perspY0";
                case PerspX1: return "perspX1";
                case PerspY1: return "perspY1";
                case PerspX2: return "perspX2";
                case PerspY2: return "perspY2";
                case PerspX3: return "perspX3";
                case PerspY3: return "perspY3";
                default:
                    if (isChroma()) {
                        String[] params = {"Intensity", "Shadow", "Feather", "CleanUp"};
                        return KeyframeChannels.CHROMA_PREFIX + params[chromaParam()] + chromaKey();
                    }
                    return name();
            }
        }

        /** The property for a channel name, or null for a name this build doesn't know (e.g. an iOS-only one). */
        public static ValueType fromChannelName(String channel) {
            for (ValueType t : CHANNELS) if (t.channelName().equals(channel)) return t;
            return null;
        }

        /** Short label for lists ("Pos X", "Scale Y"...). */
        public String channelLabel() {
            switch (this) {
                case PosX: return "Pos X";
                case PosY: return "Pos Y";
                case Rot:
                case RotInRadians: return "Rotation";
                case ScaleX: return "Scale X";
                case ScaleY: return "Scale Y";
                case PivotX: return "Pivot X";
                case PivotY: return "Pivot Y";
                case MotionBlur: return "Motion blur";
                case MotionBlend: return "Motion blend";
                case AudioGain: return "Audio gain";
                case AudioPan: return "Audio pan";
                case AudioLeft: return "Audio left volume";
                case AudioRight: return "Audio right volume";
                case AudioPitch: return "Audio pitch";
                case AnimInStrength: return "In animation strength";
                case AnimOutStrength: return "Out animation strength";
                case CropZoom: return "Crop zoom";
                case CropRatio: return "Crop shape";
                case CropRot: return "Crop rotation";
                case CropPanX: return "Crop pan X";
                case CropPanY: return "Crop pan Y";
                case PerspX0: return "Perspective top left X";
                case PerspY0: return "Perspective top left Y";
                case PerspX1: return "Perspective top right X";
                case PerspY1: return "Perspective top right Y";
                case PerspX2: return "Perspective bottom right X";
                case PerspY2: return "Perspective bottom right Y";
                case PerspX3: return "Perspective bottom left X";
                case PerspY3: return "Perspective bottom left Y";
                default:
                    if (isChroma()) {
                        String[] params = {"intensity", "shadow", "feather edge", "clean up edge"};
                        return "Chroma " + (chromaKey() + 1) + " " + params[chromaParam()];
                    }
                    return name();
            }
        }
    }
}
