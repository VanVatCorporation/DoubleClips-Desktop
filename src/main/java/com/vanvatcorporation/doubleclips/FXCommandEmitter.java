package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.TransitionClip;
import com.vanvatcorporation.doubleclips.data.editing.EffectTemplate;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public class FXCommandEmitter {
//    public static String emit(EffectTemplate fx, int inputIndex) {
//        switch (fx.style) {
//            case "fade":
//                return "[" + (inputIndex - 1) + "][clip" + inputIndex + "]xfade=transition=fade:duration=" + fx.duration + ":offset=" + fx.offset + "[tmp" + inputIndex + "];";
//            case "glitch":
//                return "[clip" + inputIndex + "]glitch=intensity=" + fx.params.get("intensity") + "[tmp" + inputIndex + "];";
//            // Add more effects...
//        }
//        return "";
//    }

    public static String emit(Clip clip, FFmpegEdit.FfmpegFilterComplexTags.FilterComplexInfo affectedTags,
                              FFmpegEdit.FfmpegFilterComplexTags tags) {
        if(affectedTags == null) return "";
        String outputLabel = "[transition_" +
                affectedTags.tag.replace("[trans-video-", "").replace("]", "") + "]";


        EffectTemplate fx = clip.effect;

        switch (fx.style) {
            case "glitch-pulse":
                tags.storeTag(outputLabel, affectedTags.index);
                return affectedTags.tag + "tblend=all_mode=addition,framestep=2,eq=brightness=0.2" + outputLabel + ";";

            case "warp-zoom":
                tags.storeTag(outputLabel, affectedTags.index);
                return affectedTags.tag + "zoompan=z='zoom+0.001':d=" + (int)(clip.duration * 30) +
                        ":x='iw/2':y='ih/2'" + outputLabel + ";";

            case "lens-flare-surge":
                tags.storeTag(outputLabel, affectedTags.index);
                return affectedTags.tag + "curves=preset=cross_process,eq=contrast=1.5:saturation=1.2" + outputLabel + ";";

            case "spin-burst":
                tags.storeTag(outputLabel, affectedTags.index);
                return affectedTags.tag + "rotate='2*PI*t/" + clip.duration + "'" + outputLabel + ";";

            // You can keep adding more wild ones here...
        }
        return ""; // If unknown, emit nothing
    }
    /**
     * When the transition after {@code a} (into {@code b}) blends, or null when there is none to export: no style, clips that don't
     * touch, or too short to draw. FFmpegEdit lengthens the two streams by the same window.
     */
    public static TransitionTiming.Window windowBetween(Clip a, Clip b) {
        if(a == null || b == null || !a.isClipTransitionAvailable()) return null;
        if(!a.canTransition() || !b.canTransition()) return null; // sound and effect clips have no picture to blend
        if(a.endTransition.effect == null || a.endTransition.effect.style == null || a.endTransition.effect.style.equals("none")) return null;
        if(Math.abs(b.startTime - (a.startTime + a.duration)) > TransitionTiming.ADJACENT_TOLERANCE_SECONDS) return null;
        return a.endTransition.window(a.startTime, a.duration, b.duration);
    }

    public static String emitTransition(Clip clipBefore, Clip clipAfter, TransitionClip transition,
                                        FFmpegEdit.FfmpegFilterComplexTags tags) {

        Clip clipA = tags.getValidMapKey(clipBefore);
        Clip clipB = tags.getValidMapKey(clipAfter);
        if(clipA == null) return "";
        if(clipB == null) return "";
        if(transition.effect.style.equals("none")) return "";
        TransitionTiming.Window window = windowBetween(clipBefore, clipAfter);
        if(window == null) return ""; // too short to draw, or the clips don't touch: a plain cut
        // The clips stay where the timeline has them (the second one shows early and the first one late, see FFmpegEdit), so the
        // pair lasts from the start of the first to the end of the second whatever the mode is.
        Clip mergedClip = new Clip("MERGED", clipA.startTime, clipAfter.startTime + clipAfter.duration - clipA.startTime
                , clipA.trackIndex, clipA.type, clipA.isClipHasAudio() || clipB.isClipHasAudio(), clipA.width, clipA.height);

        FFmpegEdit.FfmpegFilterComplexTags.FilterComplexInfo fromTag = tags.useTag(clipA, mergedClip);
        FFmpegEdit.FfmpegFilterComplexTags.FilterComplexInfo toTag = tags.useTag(clipB, mergedClip);

        if(fromTag == null) return "";
        if(toTag == null) return "";
        if(tags == null) return "";

//        String outputLabel = "[transition_" +
//                fromTag.tag.replace("[", "").replace("]", "") + "_" +
//                toTag.tag.replace("[", "").replace("]", "") + "]";


        // Output is long
//        String outputLabel = "[transition_" +
//                fromTag.tag.replace("[transition_", "")
//                        .replace("[trans-video-", "").replace("]", "") + "_" +
//                toTag.tag.replace("[transition_", "")
//                        .replace("[trans-video-", "").replace("]", "") + "]";
        String outputLabel = "[phase" + tags.getTagCount() + "]";



        // xfade puts the first frame of its second input at the offset. That input starts where the window does (FFmpegEdit adds the
        // early part); when the window opens after the second clip has begun, what comes before the window is dropped here.
        float transitionOffset = window.start - clipA.startTime;
        float transitionDuration = window.duration();
        String toInput = toTag.tag, prepare = "";
        if(window.start - clipAfter.startTime > 0.001f)
        {
            toInput = "[late" + tags.getTagCount() + "]";
            prepare = toTag.tag + "trim=start=" + String.format(java.util.Locale.US, "%.4f", window.start - 0.0005f) + toInput + ";\n";
        }
        // Data-driven styles (TransitionStyleLoader, e.g. Glitch Blur) are OpenGL-only: xfade has no such name and would
        // make the whole export fail. FFmpeg gets a hard cut at the style's own cut point (no look on either side - these
        // styles never dissolve), with the same window; the export screen warns about it
        // (FFmpegEdit.getUnsupportedAnimationFeatures).
        TransitionStyle dataDriven = TransitionStyleLoader.get(transition.effect.style);
        // An id that xfade ALSO has (fade, wipeleft, circleopen... the bundled files re-create them for the GPU renderers)
        // keeps using xfade here: it is the real thing, and the file's layers / mask looks only exist on the OpenGL side.
        if(dataDriven != null && !FXRegistry.transitionFXMap.containsKey(FXRegistry.normalizeTransitionStyle(transition.effect.style)))
        {
            String cutExpression = "if(lt(P," + String.format(java.util.Locale.US, "%.4f", dataDriven.getCut()) + "),A,B)";
            tags.storeTag(mergedClip, outputLabel, fromTag.index);
            return prepare + fromTag.tag + toInput +
                    "xfade=transition=custom:duration=" + transitionDuration + ":offset=" +
                    transitionOffset +
                    ":expr='" + cutExpression + "'"
                    + outputLabel + ";\n";
        }
        if(transition.effect.style.contains("custom_"))
        {
            String customStyle = transition.effect.style.replace("custom_", "");
            String expression = "";
            switch (customStyle)
            {
                case "expose":
                    expression = "if(gt(Y, H*(1-P)), A, B)";
                    break;
                case "two-stage-slide":
                    expression = "if(P<0.5, B*(Y<H*(0.5+0.5*P)), B*(Y<H*(1.0))*(1-P) + A*(1-(Y<H*(1.0))*(1-P)))";
                    break;
                case "radial-shockwave":
                    expression = "B*sin(P*PI)*exp(-((X-W/2)^2+(Y-H/2)^2)/10000) + A*(1-sin(P*PI))";
                    break;
                case "massive-effect":
                    expression = "(B*(sin(P*PI)*exp(-((X-W/2)^2+(Y-H/2)^2)/5000) + cos(P*PI/2)*sin(sqrt((X-W/2)^2+(Y-H/2)^2)/50)*exp(-P*5)) + A*(1-sin(P*PI))*(1 - exp(-((X-W/2)^2+(Y-H/2)^2)/8000)) + (mod(X+Y+P*1000, 20)/20)*sin(P*PI*4)*cos(X/30)*cos(Y/30)) * (1 + 0.3*sin(P*PI*10)*cos(X/15)*cos(Y/15))";
                    break;
                case "fake-glass-shatter":
                    expression = "B*(exp(-((X-W/2)^2+(Y-H/2)^2)/(500+100*sin(P*PI*10))) * sin(P*PI)^2) + A*(1 - sin(P*PI)^2)";
                    break;

            }

            if(!expression.isEmpty())
            {
                tags.storeTag(mergedClip, outputLabel, fromTag.index);
                return prepare + fromTag.tag + toInput +
                        "xfade=transition=custom:duration=" + transitionDuration + ":offset=" +
                        transitionOffset +
                        ":expr='" + expression + "'"
                        + outputLabel + ";\n";
            }
        }
        else {
            // A style id that neither xfade nor a style file knows (a project from a build that had more styles) would
            // make FFmpeg fail on an unknown transition name: cross-fade instead.
            String xfadeName = FXRegistry.normalizeTransitionStyle(transition.effect.style);
            if(!FXRegistry.transitionFXMap.containsKey(xfadeName)) xfadeName = "fade";
            tags.storeTag(mergedClip, outputLabel, fromTag.index);
            return prepare + fromTag.tag + toInput +
                    "xfade=transition=" + xfadeName + ":duration=" + transitionDuration + ":offset=" +
                    transitionOffset
                    + outputLabel + ";\n";
        }
        return "";
    }


    public static class FXRegistry {
//      public static Map<String, String> nameMap = Map.of(
//                "fade", "Cross Fade",
//                "glitch-pulse", "Glitch Pulse",
//                "warp-zoom", "Warp Zoom",
//                "lens-flare-surge", "Lens Flare Surge",
//                "spin-burst", "Spinning Burst"
//        );

        public static Map<String, String> effectsFXMap = Collections.unmodifiableMap(new HashMap<String, String>() {{
            put("glitch-pulse", "Glitch Pulse");
            put("warp-zoom", "Warp Zoom");
            put("lens-flare-surge", "Lens Flare Surge");
            put("spin-burst", "Spinning Burst");
        }});

        public static Map<String, String> transitionFXMap = Collections.unmodifiableMap(new LinkedHashMap<String, String>() {{
            // Fixed display order (a HashMap listed these in arbitrary order). Keys are FFmpeg xfade
            // names and must not carry whitespace ("radial " / "circleopen " used to, which made xfade
            // fail). Styles the OpenGL export honours come first, then the FFmpeg-only ones.
            put("none", "None");

            put("fade", "Cross Fade");
            put("dissolve", "Dissolve");
            put("wipeleft", "Wipe Left");
            put("wiperight", "Wipe Right");
            put("slideleft", "Slide Left");
            put("slideright", "Slide Right");
            put("slideup", "Slide Up");
            put("slidedown", "Slide Down");

            put("fadeblack", "Fade Black");
            put("fadewhite", "Fade White");
            put("fadegrays", "Fade Gray");
            put("radial", "Radial");
            put("circleopen", "Circle Open");
            put("circleclose", "Circle Close");
            put("circlecrop", "Circle Crop");
            put("rectcrop", "Rect Crop");
            put("pixelize", "Pixelize");
            put("hlslice", "Horizontal Left Slice");
            put("hrslice", "Horizontal Right Slice");
            put("vuslice", "Vertical Up Slice");
            put("vdslice", "Vertical Down Slice");
            put("hblur", "Horizontal Blur");
            put("distance", "Distance");
            put("diagtl", "Diagonal Top-Left Wipe");
            put("diagbl", "Diagonal Bottom-Left Wipe");
            put("revealup", "Reveal Up");

            put("custom_expose", "Expose [Custom]");
            put("custom_two-stage-slide", "Two Stage Slide [Custom]");
            put("custom_radial-shockwave", "Radial Shockwave [Custom]");
            put("custom_massive-effect", "Massive Effect [Custom]");
            put("custom_fake-glass-shatter", "Fake Glass Shatter [Custom]");
        }});

        /** Projects saved before the key fix may hold "radial " / "circleopen "; use this when reading a style. */
        public static String normalizeTransitionStyle(String style) {
            return style == null ? "none" : style.trim();
        }


    }

}

