// TODO: CapCut transition in the way that in a 2s transition, it take 0.6s of the end of clipA and 1.4s of the start of clipB, if the clip is cut from the end
//  in our case it's endClipTrim, then it extend to the 0.6s to match the lost clip from transition merging. If it does not have enough endClipTrim,
//  e.g. 0.3s trim only from clipA then it just freeze the frame fro another 0.3s, if it does not have any endClipTrim at all, then the entire 0.6s
//  will be the last frame of clipA, entirely
//  Audio will be merged too
//  .
//  We uses ffmpeg so it should be 1s equally for both clip. So in order to do it, we will need to get the transition duration before the FXCommandEmmiter.java.
//  which then add the "tpad=stop_mode=clone:stop_duration=n" with n is the half of transition duration to the clipA before transition. No need to set "apad=pad_dur=2"
//  for audio-filter-complex because it will not output anything once the sound run out
//  .
//  .
//  .
//  AI Link: https://copilot.microsoft.com/shares/nw39hkpxpiAxGq55Hy5xa



// TODO: Rewritten by AI:






// TODO: Implement a CapCut-style transition where, in a 2s transition, 0.6s comes from the end of clipA and
//  1.4s from the start of clipB. If the cut is at the end (endClipTrim), extend it by 0.6s to make up for
//  what’s lost during the merge. If endClipTrim is less than 0.6s (e.g., 0.3s), freeze the last frame for
//  the remaining 0.3s. If there’s no endClipTrim, use the last frame of clipA for the full 0.6s.
//  Audio should be merged as well.
//  .
//  Using ffmpeg, the transition should be 1s from each clip. To achieve this, get the transition
//  duration before FXCommandEmitter.java, then add "tpad=stop_mode=clone:stop_duration=n" to clipA
//  before the transition, where n is half the transition duration. No need to use "apad=pad_dur=2"
//  for audio-filter-complex since it won’t output anything once the sound ends.


package com.vanvatcorporation.doubleclips;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.*;
import com.vanvatcorporation.doubleclips.constants.Constants;
import com.vanvatcorporation.doubleclips.helper.IOHelper;

import java.util.*;
import java.util.function.Consumer;



public class FFmpegEdit {
    public static FfmpegRenderQueue queue = new FfmpegRenderQueue();


    public static void runAnyCommand(String cmd, String taskName) {
        runAnyCommand(cmd, taskName, "Ran command!", "Command failed: ", true);
    }

    public static void runAnyCommand(String cmd, String taskName,
                                     Runnable onSuccessRunnable, Runnable onFailRunnable,
                                     java.util.function.Consumer<String> onLogRunnable, java.util.function.Consumer<FFmpegEditNative.FfmpegStatistics> onStatisticsRunnable) {
        FFmpegEditNative.runAnyCommand(cmd, taskName, "Ran command!", "Command failed: ", true, onSuccessRunnable, onFailRunnable, onLogRunnable, onStatisticsRunnable);
    }

    public static void runAnyCommand(String cmd, String taskName, String successMessage, String failMessage, boolean includeFullReport) {
        FFmpegEditNative.runAnyCommand(cmd, taskName, successMessage, failMessage, includeFullReport, () -> {}, () -> {}, s -> {}, stats -> {});
    }




    // TODO: Sync from up here
    public static void generateSolidColorImage(String projectClipPath, String colorHex)
    {
        String emptyImagePath = IOHelper.getNextIndexPathInFolder(IOHelper.CombinePath(projectClipPath), "solid_color_", ".png", false);
        runAnyCommand(
                "-f lavfi -i color=c=#" + colorHex + ":s=100x100 -frames:v 1 \"" + emptyImagePath + "\"",
                "Solid Image Generation");
    }

    public static void generateThumbnail(String inputPath, String outputPath, float time, int width, int height) {
        String sizeParam = (width > 0 && height > 0) ? String.format(",scale=%d:%d", width, height) : "";
        runAnyCommand(
                String.format("-ss %.3f -i \"%s\" -frames:v 1 -vf \"format=yuv420p%s\" -y \"%s\"", time, inputPath, sizeParam, outputPath),
                "Thumbnail Generation"
        );
    }



    public static String generateExportCmdPartially(RenderSettings renderSettings,
                                                    int clipCount, int clipOffset) {
        Clip[] clips = new Clip[clipCount];
        int currentClipCount = 0;
        for (Track track : renderSettings.timeline.tracks) {
            if(currentClipCount >= clipCount) break;
            for (Clip clip : track.clips) {
                if(currentClipCount >= clipCount) break;

                if(clipOffset > 0) {
                    clipOffset--;
                    continue;
                }

                clips[currentClipCount] = clip;
                currentClipCount++;
            }
        }

        renderSettings.setClips(clips);

        return generateExportCmdPartially(renderSettings);
    }

    // --- Image input deduplication ---
    // When the same image file is used by multiple IMAGE clips in one ffmpeg command (e.g. a
    // strobe/flash effect that reuses one screenshot many times), we don't want to open a brand new
    // decoder ("-loop 1 -i path") for every single occurrence. Instead we open the file ONCE and use
    // ffmpeg's "split" filter to fan it out into N identical streams inside the filter_complex. This
    // does not change timing/behavior (split just duplicates already-decoded frames before each
    // branch's own trim/setpts), it just avoids N-1 redundant image decoders being held open at once.
    private static class ImageDedupGroup {
        final List<Integer> occurrenceClipIndices; // clip indices sharing this path, in ascending order
        final String splitLabelPrefix;
        float maxDuration = 0f;

        ImageDedupGroup(List<Integer> occurrenceClipIndices, String splitLabelPrefix) {
            this.occurrenceClipIndices = occurrenceClipIndices;
            this.splitLabelPrefix = splitLabelPrefix;
        }
    }

    private static class ImageDedupRef {
        final ImageDedupGroup group;
        final int occurrence; // index of this clip within group.occurrenceClipIndices

        ImageDedupRef(ImageDedupGroup group, int occurrence) {
            this.group = group;
            this.occurrence = occurrence;
        }
    }

    // Mirrors the inputPath resolution logic used when building "-i" arguments, so the dedup
    // pre-pass groups clips by the exact same path that will actually be opened.
    /** The clip's track is muted ("Mute track"): the clip's sound is left out of the export, as in the preview. */
    /** The volume stage that ducks this clip under the clips that duck the others (AudioDuck), or "" when none touches it. */
    private static String duckStage(Clip clip, RenderSettings rs) {
        if (clip.audioDuck || rs == null || rs.timeline == null || rs.timeline.tracks == null) return "";
        java.util.List<com.vanvatcorporation.doubleclips.data.editing.AudioDuck.Zone> zones = new java.util.ArrayList<>();
        for (Track track : rs.timeline.tracks) {
            if (track == null || track.muted || track.clips == null) continue;
            for (Clip c : track.clips) {
                if (c == null || !c.audioDuck) continue;
                if (c.type == ClipType.VIDEO && (c.isMute() || !c.isClipHasAudio())) continue;
                if (c.type != ClipType.VIDEO && c.type != ClipType.AUDIO) continue;
                zones.add(com.vanvatcorporation.doubleclips.data.editing.AudioDuck.zoneOf(c));
            }
        }
        return com.vanvatcorporation.doubleclips.data.editing.AudioDuck.ffmpegStage(zones, clip.startTime, clip.duration, false);   // the sound is already turned round (see areverse)
    }

    private static boolean isTrackMuted(Clip clip, RenderSettings rs) {
        if (rs == null || rs.timeline == null || rs.timeline.tracks == null) return false;
        int i = clip.trackIndex;
        return i >= 0 && i < rs.timeline.tracks.size() && rs.timeline.tracks.get(i).muted;
    }

    private static String resolveClipInputPath(Clip clip, RenderSettings templateSettings) {
        if (templateSettings.isTemplateCommand && clip.isLockedForTemplate()) {
            return null; // template placeholder marks are not real file paths; never dedup these
        } else if (templateSettings.isTemplateCommand) {
            return null;
        } else if (clip.removeBackground && clip.type == ClipType.IMAGE && IOHelper.isFileExist(clip.getCutoutPath(templateSettings.data.getProjectPath()))) {
            return clip.getCutoutPath(templateSettings.data.getProjectPath());
        } else {
            String cleaned = com.vanvatcorporation.doubleclips.data.editing.VoiceCleanup.exportPath(clip, templateSettings.data);
            return cleaned != null ? cleaned : clip.getAbsolutePath(templateSettings.data);
        }
    }

    // Builds a map of clipIndex -> ImageDedupRef for every IMAGE clip that shares its resolved file
    // path with at least one other IMAGE clip in this same command. Clips whose path is unique are
    // left out entirely (nothing to dedup, no need to pay the "split" overhead for them).
    private static Map<Integer, ImageDedupRef> buildImageDedupMap(RenderSettings templateSettings) {
        Map<Integer, ImageDedupRef> result = new HashMap<>();
        if (templateSettings.isTemplateCommand) return result;

        Map<String, List<Integer>> pathToClipIndices = new LinkedHashMap<>();
        for (int i = 0; i < templateSettings.clips.length; i++) {
            Clip clip = templateSettings.clips[i];
            if (clip.type != ClipType.IMAGE) continue;
            String path = resolveClipInputPath(clip, templateSettings);
            if (path == null) continue;
            pathToClipIndices.computeIfAbsent(path, k -> new ArrayList<>()).add(i);
        }

        int groupCounter = 0;
        for (Map.Entry<String, List<Integer>> entry : pathToClipIndices.entrySet()) {
            List<Integer> indices = entry.getValue();
            if (indices.size() < 2) continue; // only dedup actual duplicates

            ImageDedupGroup group = new ImageDedupGroup(indices, "imgdup" + (groupCounter++));
            for (int idx : indices) {
                group.maxDuration = Math.max(group.maxDuration, templateSettings.clips[idx].duration);
            }
            for (int occurrence = 0; occurrence < indices.size(); occurrence++) {
                result.put(indices.get(occurrence), new ImageDedupRef(group, occurrence));
            }
        }
        return result;
    }

    public static String generateExportCmdPartially(RenderSettings templateSettings) {

        FfmpegFilterComplexTags tags = new FfmpegFilterComplexTags();

        Map<Integer, ImageDedupRef> imageDedupMap = buildImageDedupMap(templateSettings);

        StringBuilder cmd = new StringBuilder();

        // Use the beginning as base
        if(templateSettings.renderingIndex > 0)
        {
            String previousRenderedClipPath = IOHelper.CombinePath(templateSettings.data.getProjectPath(), ((templateSettings.renderingIndex - 1) + "_") + Constants.DEFAULT_EXPORT_CLIP_FILENAME);

            cmd.append(templateSettings.settings.isUseHardwareAccel() && FFmpegEditNative.getHwAccelDecodeFlag() != null ? "-hwaccel " + FFmpegEditNative.getHwAccelDecodeFlag() + " " : "").append("-i \"").append(previousRenderedClipPath).append("\" ");

        }
        else {
            cmd.append("-f lavfi -i color=c=black:s=")
                    .append(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)).append("x").append(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand))
                    .append(":r=").append(templateSettings.settings.getFrameRate()).append(" -t ").append(templateSettings.timeline.duration).append(" ");
        }




        StringBuilder filterComplex = new StringBuilder();
        StringBuilder audioInputs = new StringBuilder();
        StringBuilder audioMaps = new StringBuilder();

        int inputLayerIndex = 0;
        int inputMediaIndex = 0;
        int audioClipCount = 0;


        int keyframeClipIndex = 0;
        final java.util.Map<Clip, String> cleanedVideoSound = new java.util.IdentityHashMap<>();   // voice clean-up of a video: its sound comes from here
        // --- Inserting file path into -i ---

        for (int i = 0; i < templateSettings.clips.length; i++) {
            Clip clip = templateSettings.clips[i];

            String inputPath;
            if (templateSettings.isTemplateCommand && clip.isLockedForTemplate()) {
                inputPath = Constants.DEFAULT_TEMPLATE_CLIP_STATIC_MARK(clip.getClipName());
            } else if (templateSettings.isTemplateCommand) {
                inputPath = Constants.DEFAULT_TEMPLATE_CLIP_MARK(i);
            } else if (clip.removeBackground && clip.type == ClipType.IMAGE && IOHelper.isFileExist(clip.getCutoutPath(templateSettings.data.getProjectPath()))) {
                inputPath = clip.getCutoutPath(templateSettings.data.getProjectPath());
            } else {
                // A voice clean-up exports its cleaned copy (made now when it is missing); same length as the original.
                // A video keeps its file for the picture and gets the cleaned sound as an input of its own, below.
                String cleaned = clip.type == ClipType.VIDEO ? null : com.vanvatcorporation.doubleclips.data.editing.VoiceCleanup.exportPath(clip, templateSettings.data);
                inputPath = cleaned != null ? cleaned : clip.getAbsolutePath(templateSettings.data);
            }

            // If this IMAGE clip is a duplicate occurrence of a file we've already opened elsewhere
            // in this command, skip opening a brand new decoder for it entirely - it will read from
            // the first occurrence's decoded stream via a "split" filter in filter_complex instead.
            ImageDedupRef dedupRefForInput = imageDedupMap.get(i);
            boolean isDedupRepeatInput = dedupRefForInput != null && dedupRefForInput.occurrence > 0;

            switch (clip.type) {
                case VIDEO:
                case IMAGE:
                    cmd.append("-f lavfi -i \"nullsrc=size=")
                            .append(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)).append("x").append(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand))
                            .append(":rate=").append(templateSettings.settings.getFrameRate()).append(",format=yuva420p\"").append(" ");

                    if (!isDedupRepeatInput) {
                        // Duplicate occurrences (occurrence > 0) use the shared group duration ("-t")
                        // so the single decoded stream has enough frames for whichever occurrence needs
                        // the most; occurrence 0 for a dedup group emits the -i here, later ones don't.
                        float loopDuration = dedupRefForInput != null ? dedupRefForInput.group.maxDuration : clip.duration;

                        String frameFilter =
                                clip.type == ClipType.IMAGE ?
                                        "-loop 1 -t " + loopDuration + " -framerate " + templateSettings.settings.getFrameRate() + " " :
                                        "";

                        // For VIDEO clips, add hwaccel if enabled; IMAGE/SCENE frames do not use MediaCodec
                        boolean addHwAccel = clip.type == ClipType.VIDEO
                                && templateSettings.settings.isUseHardwareAccel()
                                && !templateSettings.isTemplateCommand
                                && FFmpegEditNative.getHwAccelDecodeFlag() != null;
                        cmd.append(templateSettings.isTemplateCommand ? "" : frameFilter)
                                .append(addHwAccel ? "-hwaccel " + FFmpegEditNative.getHwAccelDecodeFlag() + " " : "")
                                .append(templateSettings.isTemplateCommand ? "" : keyframesOnlyOption(clip, inputPath, (int) templateSettings.settings.getFrameRate()))
                                .append("-i \"").append(inputPath).append("\" ");
                    }

                    if (clip.type == ClipType.VIDEO && clip.removeBackground) {
                        String maskPath = clip.getCutoutPath(templateSettings.data.getProjectPath()) + ".mp4";
                        if (IOHelper.isFileExist(maskPath)) {
                            cmd.append(templateSettings.settings.isUseHardwareAccel() && FFmpegEditNative.getHwAccelDecodeFlag() != null ? "-hwaccel " + FFmpegEditNative.getHwAccelDecodeFlag() + " " : "")
                                    .append("-i \"").append(maskPath).append("\" ");
                        }
                    }
                    if (clip.type == ClipType.VIDEO && !templateSettings.isTemplateCommand && clip.isClipHasAudio() && !clip.isMute() && !isTrackMuted(clip, templateSettings)) {
                        String cleanedSound = com.vanvatcorporation.doubleclips.data.editing.VoiceCleanup.exportPath(clip, templateSettings.data);
                        if (cleanedSound != null) {
                            cleanedVideoSound.put(clip, cleanedSound);
                            cmd.append("-i \"").append(cleanedSound).append("\" ");
                        }
                    }
                    break;
                case SCENE_3D:
                    cmd.append("-f lavfi -i \"nullsrc=size=")
                            .append(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)).append("x").append(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand))
                            .append(":rate=").append(templateSettings.settings.getFrameRate()).append(",format=yuva420p\"").append(" ");

                    String scenePath = IOHelper.CombinePath(templateSettings.data.getProjectPath(), "temp_scenes", clip.getClipName().replace(".", "_")) + "/frame_%05d.png";
                    cmd.append("-framerate ").append(templateSettings.settings.getFrameRate()).append(" -i \"").append(scenePath).append("\" ");
                    break;
                case AUDIO:
                    cmd.append("-i \"").append(inputPath).append("\" ");
                    break;
                case TEXT:
                    cmd.append("-f lavfi -i \"nullsrc=size=")
                            .append(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)).append("x").append(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand))
                            .append(":rate=").append(templateSettings.settings.getFrameRate()).append(",format=yuva420p\"").append(" ");
                    break;

            }
        }


        // --- Inputting clips from -i ---
        String baseTag = "[base]";
        filterComplex.append("[").append(inputLayerIndex).append(":v]trim=duration=").append(templateSettings.timeline.duration).append(",setpts=PTS-STARTPTS").append(baseTag).append(";\n");
        tags.storeTag(baseTag);
        inputLayerIndex++;
        inputMediaIndex++;

        for (int clipIndex = 0; clipIndex < templateSettings.clips.length; clipIndex++) {
            Clip clip = templateSettings.clips[clipIndex];

            String clipLabel = "[video-" + inputMediaIndex + "]";
            String transparentLabel = "[trans-" + inputMediaIndex + "]";
            String outputLabel = "[trans-video-" + inputMediaIndex + "]";


            String audioLabel = "[audio-" + inputMediaIndex + "]";


            // Transition extension: the timeline never moves, so a clip in a transition is made longer on the side of the blend.
            // The second clip shows from the window's start (preRoll, before its own start), the first one until the window's end
            // (postRoll, past its own end). See TransitionTiming for the modes.
            TransitionTiming.Window windowBefore = clipIndex > 0 ? FXCommandEmitter.windowBetween(templateSettings.clips[clipIndex - 1], clip) : null;
            TransitionTiming.Window windowAfter = clipIndex + 1 < templateSettings.clips.length ? FXCommandEmitter.windowBetween(clip, templateSettings.clips[clipIndex + 1]) : null;
            final float preRoll = windowBefore == null ? 0f : windowBefore.preRoll(clip.startTime);
            final float postRoll = windowAfter == null ? 0f : windowAfter.postRoll(clip.startTime + clip.duration);

            // A reversed clip is turned round at the very end of its chain, so until then its head is what shows last.
            final float headRoll = clip.isReverse() ? postRoll : preRoll;
            final float tailRoll = clip.isReverse() ? preRoll : postRoll;

            // Both ends are filled with the footage the trim cut off there, as far as it goes, and then with a held picture
            // (tpad). Footage before the clip is only used at normal speed: a speed curve starts at the clip's first frame.
            final float headMedia = clip.type == ClipType.VIDEO && !templateSettings.isTemplateCommand && !templateSettings.isTrimAllowed
                    && clip.timeMapSnapshot().isIdentity() ? Math.min(Math.max(clip.startClipTrim, 0f), headRoll) : 0f;
            final float headFreeze = headRoll - headMedia;
            final float tailMedia = clip.type == ClipType.VIDEO ? Math.min(Math.max(clip.endClipTrim, 0f), tailRoll) : 0f;
            final float tailFreeze = tailRoll - tailMedia;
            // Goes right after the step that puts the clip on the timeline: the footage before the clip belongs before its start.
            final String headShift = headMedia > 0f ? ",setpts=PTS-" + headMedia + "/TB" : "";


            switch (clip.type) {
                case SCENE_3D:
                case VIDEO:
                case IMAGE:

//                    String speedCmd;
//                    if(clip.hasAnimatedProperties()) {
//                        speedCmd = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.Speed);
//                    } else {
//                        speedCmd = String.valueOf(clip.videoProperties.getValue(VideoProperties.ValueType.Speed));
//                    }


                    // 🖼️ Video/Image visual logic
                    // Transition extension: the transparent layer is as long as the clip with its early and late parts
                    filterComplex.append("[").append(inputLayerIndex).append(":v]")
                            .append("trim=duration=").append(headRoll + clip.duration + tailRoll).append(",")
                            .append("setpts=PTS-STARTPTS+").append(clip.startTime - headRoll).append("/TB").append(transparentLabel).append(";\n");
                    inputLayerIndex++;

                    // --- Image dedup: route through split filter instead of a fresh input if needed ---
                    // sourceInputIndex is only meaningful (and only used below) for the VIDEO mask
                    // codepath, which never participates in image dedup since only IMAGE clips are deduped.
                    ImageDedupRef dedupRef = imageDedupMap.get(clipIndex);
                    int sourceInputIndex;
                    String imageSourceLabel;
                    if (dedupRef != null) {
                        if (dedupRef.occurrence == 0) {
                            int realInputIndex = inputLayerIndex;
                            inputLayerIndex++;

                            StringBuilder splitPads = new StringBuilder();
                            for (int k = 0; k < dedupRef.group.occurrenceClipIndices.size(); k++) {
                                splitPads.append("[").append(dedupRef.group.splitLabelPrefix).append("_").append(k).append("]");
                            }
                            filterComplex.append("[").append(realInputIndex).append(":v]split=")
                                    .append(dedupRef.group.occurrenceClipIndices.size())
                                    .append(splitPads).append(";\n");
                        }
                        // Occurrences after the first consume NO input index (no "-i" was emitted for them).
                        imageSourceLabel = "[" + dedupRef.group.splitLabelPrefix + "_" + dedupRef.occurrence + "]";
                        sourceInputIndex = -1;
                    } else {
                        sourceInputIndex = inputLayerIndex;
                        inputLayerIndex++;
                        imageSourceLabel = "[" + sourceInputIndex + ":v]";
                    }

                    boolean hasVideoMask = false;
                    int maskInputIndex = -1;
                    if (clip.type == ClipType.VIDEO && clip.removeBackground) {
                        String maskPath = clip.getCutoutPath(templateSettings.data.getProjectPath()) + ".mp4";
                        if (IOHelper.isFileExist(maskPath)) {
                            hasVideoMask = true;
                            maskInputIndex = inputLayerIndex;
                            inputLayerIndex++;
                        }
                    }

                    // Video can use start and end trim, but image cant, so we need to specify the trim for each type.
                    String trimFilter =
                            templateSettings.isTrimAllowed ?
                                    Constants.DEFAULT_TEMPLATE_TRIM_MARK(clipIndex) :
                                    clip.type == ClipType.VIDEO ?
                                            "trim=start=" + (clip.startClipTrim - headMedia) + ":end=" + videoTrimEnd(clip, tailMedia) :
                                            "trim=duration=" + clip.duration;

                    // First we declared the stream of video
                    // (imageSourceLabel is either "[N:v]" for a normal input, or "[imgdupX_k]" when this
                    // clip is reading from a shared/deduped image decoded once and split into N copies)
                    if (hasVideoMask) {
                        filterComplex.append(imageSourceLabel).append(trimFilter).append(",setpts=PTS-STARTPTS[v-raw-").append(clipIndex).append("];\n")
                                .append("[").append(maskInputIndex).append(":v]").append(trimFilter).append(",setpts=PTS-STARTPTS[v-mask-").append(clipIndex).append("];\n")
                                .append("[v-raw-").append(clipIndex).append("][v-mask-").append(clipIndex).append("]alphamerge,");
                    } else {
                        filterComplex.append(imageSourceLabel).append(trimFilter).append(",");
                        if (!templateSettings.isTemplateCommand && !templateSettings.isTrimAllowed)
                            filterComplex.append(fastClipSelect(clip, (int) templateSettings.settings.getFrameRate()));
                    }


                    if (!templateSettings.isTemplateCommand) filterComplex.append(gradeFilters(clip));

                    // Let simulating 4 keyframe type in opacity for example:
                    // K #1: 1 at 1s
                    // K #2: 0 at 2s
                    // K #3: 0 at 3s
                    // K #4: 1 at 4s
                    // Kinda like --\_/--   (\ and _ and / are actually 3 lines created from 4 points)

                    // gte(t,5)*lte(t,10)
                    //colorchannelmixer=aa='if(gte(t,1)*lte(t,2), exp(-0.5*(t-3)), if(gte(t,2)*lte(t,3), 0, if(gte(t,3)*lte(t,4)), 1-exp(-1*t), 1))'


                    // Detect keyframe after which we write our expr compilation
                    // In this first if expr: We process scaleX, scaleY, rot, opacity, speed
                    if (clip.hasAnimatedProperties()) {


                        String scaleXExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.ScaleX);
                        String scaleYExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.ScaleY);


                        String opacityExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.Opacity);
                        String speedExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.Speed);

                        String rotationExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.RotInRadians);

                        String hueExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.Hue);
                        String saturationExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.Saturation);
                        String brightnessExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.Brightness);
                        String temperatureExpr = getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.Temperature);

//                        String scaleXCmd = templateSettings.settings.isStretchToFull() ?
//                                String.valueOf(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)) :
//                                "iw*" + clip.videoProperties.getValue(VideoProperties.ValueType.ScaleX);
//                        String scaleYCmd = templateSettings.settings.isStretchToFull() ?
//                                String.valueOf(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand)) :
//                                "ih*" + clip.videoProperties.getValue(VideoProperties.ValueType.ScaleY);

                        // Perspective: on the clip's own picture, before it is scaled and turned. Its frame then already has the clip's size.
                        final String perspective = perspectiveStage(clip, templateSettings.settings, headMedia, tailMedia, true);
                        String scaleXStretchExpr = (templateSettings.settings.isStretchToFull() && perspective.isEmpty() ?
                                String.valueOf(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)) :
                                "iw") + "*" + scaleXExpr;
                        String scaleYStretchExpr = (templateSettings.settings.isStretchToFull() && perspective.isEmpty() ?
                                String.valueOf(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand)) :
                                "ih") + "*" + scaleYExpr;
//
//                        String scaleZoompan = templateSettings.settings.isStretchToFull() ? ":s=" + scaleXCmd + "x" + scaleYCmd : "";

                        filterComplex
                                .append(speedAndShift(clip, speedExpr, (int) templateSettings.settings.getFrameRate())).append(headShift).append(",")
                                .append(frameCut(clip, templateSettings.settings.isStretchToFull())).append(perspective).append("scale=w='").append(scaleXStretchExpr).append("':h='").append(scaleYStretchExpr).append("':eval=")
                                .append((scaleXStretchExpr.contains("t") || scaleYStretchExpr.contains("t")) ? "frame" : "init").append(",")
//                                .append("pad=width=").append("'iw'").append(":height=").append("'ih'").append(":x=-1:y=-1:color=black:eval=frame,")
//                                .append("pad=width=max(iw\\,ih*(16/9)):height=ow/(16/9):x=(ow-iw)/2:y=(oh-ih)/2:eval=frame,")
                                //.append("crop=iw:ih:(iw-ow)/2:(ih-oh)/2,")
                                //.append("scale=").append(clip.width).append(":").append(clip.height).append(",")
                                .append("rotate='").append(rotationExpr).append("':ow=rotw('").append(rotationExpr).append("'):oh=roth('").append(rotationExpr).append("')")
                                // TODO: FillColor is not applied yet. Add FillColor to each clip as "Background Fill Color".
                                .append(":fillcolor=0x00000000").append(",")
                                .append("hue=h='").append(hueExpr)
                                .append("':s='").append(saturationExpr)
                                .append("':b='").append(brightnessExpr).append("',")
                                .append("colortemperature=temperature='").append(clip.videoProperties.getValue(VideoProperties.ValueType.Temperature)).append("',")
                                // .append("zoompan=z=zoom*'").append(scaleXExpr).append("':d=1:x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)'").append(scaleZoompan).append(",")
                                // TODO: Use geq is super slow. Research a better way, like only render affected frame.
                                .append("format=yuva420p,geq=r='r(X,Y)':a='alpha(X,Y)*").append(opacityExpr).append("',");
                    } else {
                        // If possible then merge the keyframe to clip
                        clip.mergingVideoPropertiesFromSingleKeyframe();

                        // FFmpeg uses radians rotation, so...
                        double radiansRotation = clip.videoProperties.getValue(VideoProperties.ValueType.RotInRadians);
                        // And then add to filterComplex no matter
                        // the clip has merge or there are no keyframe to combine

                        // Scale applies in stretch-to-full mode too (as in the keyframed branch above): the base size is
                        // the canvas instead of the clip, ScaleX/ScaleY multiplies it either way.
                        final String perspective = perspectiveStage(clip, templateSettings.settings, headMedia, tailMedia, false);
                        String scaleXCmd = (templateSettings.settings.isStretchToFull() && perspective.isEmpty() ?
                                String.valueOf(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)) :
                                "iw") + "*" + clip.videoProperties.getValue(VideoProperties.ValueType.ScaleX);
                        String scaleYCmd = (templateSettings.settings.isStretchToFull() && perspective.isEmpty() ?
                                String.valueOf(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand)) :
                                "ih") + "*" + clip.videoProperties.getValue(VideoProperties.ValueType.ScaleY);
                        filterComplex.append(frameCut(clip, templateSettings.settings.isStretchToFull())).append(perspective).append("scale=").append(scaleXCmd).append(":").append(scaleYCmd).append(",")                                //.append("scale=").append(clip.width).append(":").append(clip.height).append(",")
                                .append("rotate=").append(radiansRotation).append(":ow=rotw(").append(radiansRotation).append("):oh=roth(").append(radiansRotation).append(")")
                                .append(":fillcolor=0x00000000").append(",")
                                .append("hue=h=").append(clip.videoProperties.getValue(VideoProperties.ValueType.Hue))
                                .append(":s=").append(clip.videoProperties.getValue(VideoProperties.ValueType.Saturation))
                                .append(":b=").append(clip.videoProperties.getValue(VideoProperties.ValueType.Brightness)).append(",")
                                .append("colortemperature=temperature=").append(clip.videoProperties.getValue(VideoProperties.ValueType.Temperature)).append(",")
                                .append("format=yuva420p,colorchannelmixer=aa=").append(clip.videoProperties.getValue(VideoProperties.ValueType.Opacity)).append(",")
                                .append(speedAndShift(clip, String.valueOf(clip.videoProperties.getValue(VideoProperties.ValueType.Speed)),
                                        (int) templateSettings.settings.getFrameRate())).append(headShift).append(",");
                    }


                    filterComplex
                            // Transition extension: If there has freeze frames, then this line will handle it.
                            .append(headFreeze > 0f ? "fps=" + templateSettings.settings.getFrameRate() + ",tpad=start_mode=clone:start_duration=" + headFreeze
                                    + ",setpts=PTS-" + headFreeze + "/TB," : "")
                            .append("tpad=stop_mode=clone:stop_duration=").append(tailFreeze);

                    // TODO: Dynamic Ffmpeg command for transition, with custom resource.
                    //  Deliver with .zip pack, upload transition API, contains .gif for display.
                    //  which FFmpeg does support.
                    //  For now it's hardcoded.
                    // 🎬 In / Out animations. Data-driven: the ids in clip.inAnimation / clip.outAnimation are
                    // looked up in ClipAnimationLoader and ClipAnimationFFmpeg turns them into filters (eq / hue /
                    // opacity + blur slices / perspective) plus overlay offset terms. Channels FFmpeg can't do
                    // (scale, rotation, temperature) are left out - see getUnsupportedAnimationFeatures.
                    ClipAnimationAssets.loadAll(); // no-op after the first call
                    ClipAnimation inAnim = ClipAnimationLoader.get(clip.inAnimation == null ? null : clip.inAnimation.type, ClipAnimation.Direction.IN);
                    ClipAnimation outAnim = ClipAnimation.outBeside(inAnim, ClipAnimationLoader.get(clip.outAnimation == null ? null : clip.outAnimation.type, ClipAnimation.Direction.OUT));
                    // Blur sigma is a fraction of the width of the picture being blurred (same as the OpenGL
                    // path, which blurs a canvas-sized layer): the clip's own width here.
                    int animBlurWidth = templateSettings.settings.isStretchToFull()
                            ? templateSettings.settings.videoWidth
                            : Math.max(1, Math.round(clip.width
                            * clip.videoProperties.getValue(VideoProperties.ValueType.ScaleX)));
                    ClipAnimationFFmpeg.Plan animPlan = ClipAnimationFFmpeg.plan(
                            inAnim, clip.inAnimation == null ? 0f : ClipAnimation.inSeconds(inAnim, clip.inAnimation.duration, clip.duration),
                            outAnim, clip.outAnimation == null ? 0f : clip.outAnimation.duration,
                            clip.startTime, clip.duration, templateSettings.settings.getFrameRate(), animBlurWidth,
                            templateSettings.settings.videoWidth, templateSettings.settings.videoHeight, headRoll);
                    filterComplex.append(animPlan.filters);

                    filterComplex.append(clipLabel).append(";\n");
                    // TODO: For robust speed control
                    //'
                    //    if(between(T,0,1.5),
                    //       (PTS-STARTPTS)/(1+exp(-k*(T-0.75))),
                    //       if(between(T,1.5,3.5),
                    //          (PTS-STARTPTS)/2,
                    //          (PTS-STARTPTS)/(1+exp(-k*(5-T))))
                    //    ) + 3/TB
                    //'


                    // Transition extension: shown for the early and late parts as well
                    filterComplex.append(transparentLabel).append(clipLabel);

                    // In this second if expr: We process posX, posY (+ pivot compensation)
                    // PosX/PosY is the clip's UNSCALED, unrotated top-left corner. Scale and rotation
                    // happen around the pivot (same math as OpenGLEdit.buildClipMvp), so we place the
                    // rotated bounding box by its center: center - overlay_w/2, center - overlay_h/2.
                    boolean animated = clip.hasAnimatedProperties();
                    VideoProperties.ValueType[] pivotTypes = {
                            VideoProperties.ValueType.PosX,
                            VideoProperties.ValueType.PosY,
                            VideoProperties.ValueType.PivotX,
                            VideoProperties.ValueType.PivotY,
                            VideoProperties.ValueType.ScaleX,
                            VideoProperties.ValueType.ScaleY,
                            VideoProperties.ValueType.RotInRadians
                    };
                    String[] v = new String[pivotTypes.length];
                    for (int i = 0; i < pivotTypes.length; i++) {
                        // Wrapped in parentheses: keyframe exprs are sums/ifs, not atoms.
                        v[i] = "(" + (animated ?
                                getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, pivotTypes[i]) :
                                String.valueOf(clip.videoProperties.getValue(pivotTypes[i]))) + ")";
                    }
                    String posXExpr = v[0], posYExpr = v[1], pivotXExpr = v[2], pivotYExpr = v[3];
                    String scaleXOverlayExpr = v[4], scaleYOverlayExpr = v[5], rotOverlayExpr = v[6];

                    // Base size that ScaleX/ScaleY multiplies against (same as the scale filter above).
                    String baseWExpr = templateSettings.settings.isStretchToFull() ?
                            String.valueOf(templateSettings.settings.getRenderVideoWidth(templateSettings.isTemplateCommand)) :
                            String.valueOf(clip.width);
                    String baseHExpr = templateSettings.settings.isStretchToFull() ?
                            String.valueOf(templateSettings.settings.getRenderVideoHeight(templateSettings.isTemplateCommand)) :
                            String.valueOf(clip.height);

                    // Vector from the pivot to the center of the scaled clip, rotated about the pivot.
                    String toCenterX = "((0.5-" + pivotXExpr + ")*" + baseWExpr + "*" + scaleXOverlayExpr + ")";
                    String toCenterY = "((0.5-" + pivotYExpr + ")*" + baseHExpr + "*" + scaleYOverlayExpr + ")";
                    String centerXExpr = "(" + posXExpr + "+" + pivotXExpr + "*" + baseWExpr
                            + "+" + toCenterX + "*cos" + rotOverlayExpr + "-" + toCenterY + "*sin" + rotOverlayExpr + ")";
                    String centerYExpr = "(" + posYExpr + "+" + pivotYExpr + "*" + baseHExpr
                            + "+" + toCenterX + "*sin" + rotOverlayExpr + "+" + toCenterY + "*cos" + rotOverlayExpr + ")";

                    // animPlan.offset*Pixels are "" or "+<expr of t>": the in/out animations' offsetX / offsetY.
                    filterComplex.append("overlay='").append(centerXExpr).append(animPlan.offsetXPixels).append("-overlay_w/2'")
                            .append(":'").append(centerYExpr).append(animPlan.offsetYPixels).append("-overlay_h/2'");



                    StringBuilder additionCmd = new StringBuilder();
                    if(clip.additionalFFmpegCommand != null) {
                        if(!clip.additionalFFmpegCommand.isEmpty()) {
                            additionCmd.append("[").append(inputMediaIndex).append("-add];")
                                    .append("[").append(inputMediaIndex).append("-add]")
                                    .append(clip.additionalFFmpegCommand);
                        }
                    }


                    filterComplex.append(":enable='").append(
                                    getConditionThree(
                                            "t",
                                            String.valueOf(clip.startTime - headRoll),
                                            String.valueOf(clip.startTime + clip.duration + tailRoll),
                                            "~")
                            ).append("'").append(",")
                            .append("fps=").append(templateSettings.settings.getFrameRate())
                            // fps repeats the last picture up to where the source ended; cut that off, or the reversed clip would open with it.
                            .append(clip.isReverse() ? ",trim=end=" + String.format(java.util.Locale.US, "%.5f",
                                    clip.startTime + clip.duration + tailRoll - 0.25f / templateSettings.settings.getFrameRate()) + ",reverse" : "")
                            .append(clip.isReverse() && (headRoll > 0f || tailRoll > 0f) ? ",setpts=PTS-STARTPTS+" + (clip.startTime - preRoll) + "/TB" : "")
                            .append(additionCmd)
                            .append(outputLabel).append(";\n");


                    // TODO: In the future, before store the tag here, user can import preset (keyframes pack)
                    //  and apply to the clip, keyframe pack will contains almost all the keyframe that we can
                    //  modify in the app. The keyframe that user edit will render first, then the preset.
                    //  so next time when I have time, and if user is apply a preset to a clip
                    //  (for that we can check if the clip has Preset available. Preset is a class that contains
                    //  custom keyframe for import/export) then it will appent to the render system like this
                    //  [preset]scale...[outputLabel]
                    //  the above outputLabel is set to the preset first, then the preset apply the keyframe edit
                    //  just like how we apply the normal keyframe, after that we can output the outputLabel as normal
                    //  .
                    //  And as a side quest, make a Preset Menu that load from network and sort with 3 state in the dropdown
                    //  Most Favorite, Newest, Most Used

                    tags.storeTag(clip, outputLabel);
                    break;
                case TEXT:
                    filterComplex.append("[").append(inputLayerIndex).append(":v]")
                            .append("trim=duration=").append(preRoll + clip.duration + postRoll).append(",")
                            .append("setpts=PTS-STARTPTS+").append(clip.startTime - preRoll).append("/TB").append(transparentLabel).append(";\n");

                    // A property held by a single keyframe is just that value; fold it in before the static fallback below.
                    clip.mergingVideoPropertiesFromSingleKeyframe();
                    String textXExpr = clip.hasAnimatedProperties() ?
                            getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.PosX) :
                            String.valueOf(clip.videoProperties.getValue(VideoProperties.ValueType.PosX));
                    String textYExpr = clip.hasAnimatedProperties() ?
                            getKeyframeFFmpegExpr(clip.keyframes.keyframes, clip, 0, VideoProperties.ValueType.PosY) :
                            String.valueOf(clip.videoProperties.getValue(VideoProperties.ValueType.PosY));

                    filterComplex.append(transparentLabel)
                            .append("drawtext=").append("fontfile='/system/fonts/DroidSans.ttf'")
                            .append(":fontsize=").append(clip.fontSize)
                            .append(":text='").append(clip.textContent.replace(":", "\\:").replace("'", "\\'"))
                            .append("':x=").append("(w-text_w)/2 + ").append(textXExpr)
                            .append(":y=").append("(h-text_h)/2 + ").append(textYExpr)
                            .append(":enable='").append(getConditionThree("t", String.valueOf(clip.startTime), String.valueOf(clip.startTime + clip.duration), "~")).append("'").append(",")
                            .append("fps=").append(templateSettings.settings.getFrameRate())
                            .append(outputLabel).append(";\n");

                    tags.storeTag(clip, outputLabel);
                    break;

//                case EFFECT:
//                    filterComplex.append("<Effect here - ").append("startTime: ").append(clip.startTime).append(" duration: ").append(clip.duration);

                case AUDIO:
                    if (isTrackMuted(clip, templateSettings)) break;     // its track is muted: nothing of it in the export
                    // 🎵 Pure audio clip logic
                    int delayMs = (int) (clip.startTime * 1000);
                    // A keyframed volume is one volume filter of the clip's own time, right after the trim (before the delay).
                    final String keyedVolume = com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.ffmpegStage(clip);
                    final String duckStage = duckStage(clip, templateSettings);
                    // At a speed other than 1 the source the clip consumes is cut and played at that speed first (as the preview does).
                    // at speed 1 it is the plain atrim, exactly as before.
                    final String speedLabel = "[asp" + audioClipCount + "]";
                    final String speedStatements = com.vanvatcorporation.doubleclips.data.editing.AudioSpeedGraph.statements(
                            "[" + inputLayerIndex + ":a]", speedLabel, "asp" + audioClipCount, clip.startClipTrim,
                            clip.timeMapSnapshot(), clip.duration, com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitch(clip), clip.audioAdjustPitch,
                            com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitchKeyed(clip) ? (t -> com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitchAt(clip, (float) (clip.startTime + t))) : null);
                    if (speedStatements != null) filterComplex.append(speedStatements).append(speedLabel);
                    else filterComplex.append("[").append(inputLayerIndex).append(":a]")
                            .append("atrim=start=").append(clip.startClipTrim).append(":end=").append(clip.startClipTrim + clip.duration).append(",");
                    // A reversed clip turns its used range round FIRST: everything after (volume curve, ducking, effects, fades, the
                    // delay to its start time) then works in the clip's own time, as the preview does. Reversing at the end put the
                    // sound at the start of the video and mirrored the fades.
                    if (clip.isReverse()) filterComplex.append("areverse,");
                    filterComplex.append(com.vanvatcorporation.doubleclips.data.editing.AudioFx.voiceStage(clip)).append(keyedVolume)
                            .append(duckStage)
                            .append(com.vanvatcorporation.doubleclips.data.editing.AudioFx.ffmpegStage(clip))
                            .append("adelay=").append(delayMs).append("|").append(delayMs).append(",")
                            .append(keyedVolume.isEmpty() ? "volume=" + com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.plain(clip) + "," : "")
                            .append("aformat=sample_fmts=s16").append(",")
                            .append("asetpts=N/SR/TB")   /* not PTS-STARTPTS: adelay's first block has no timestamp (FFmpeg 8), which lost the sound */
                            .append(audioLabel).append(";\n");

                    audioInputs.append(audioLabel);
                    audioClipCount++;
                    break;
            }

            // 🔊 Handle embedded audio in VIDEO
            if (clip.type == ClipType.VIDEO && clip.isClipHasAudio() && !clip.isMute() && !isTrackMuted(clip, templateSettings)) {

                // The sound keeps to the clip's own range, as in the preview: only the picture shows early or late in a transition.
                int delayMs = (int) (clip.startTime * 1000);
                // Note: and the video input index might have shifted if there was a mask,
                // but audio is always in the original video input (sourceInputIndex).
                // Wait, I need to check if sourceInputIndex is available here.
                // It was defined inside the switch block. I should move it out or use the logic.

                int effectiveSourceInputIndex = cleanedVideoSound.containsKey(clip) ? inputLayerIndex++ : (clip.type == ClipType.VIDEO && clip.removeBackground) ?
                        (inputLayerIndex - (IOHelper.isFileExist(clip.getCutoutPath(templateSettings.data.getProjectPath()) + ".mp4") ? 2 : 1)) :
                        (inputLayerIndex - 1);

                // A keyframed volume is one volume filter of the clip's own time, right after the trim (before the delay).
                final String keyedVideoVolume = com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.ffmpegStage(clip);
                final String videoDuckStage = duckStage(clip, templateSettings);
                // At a speed other than 1 the source the clip consumes is cut and played at that speed first (as the preview does).
                // At speed 1: the plain atrim, exactly as before.
                final String videoSpeedLabel = "[asp" + audioClipCount + "]";
                final String videoSpeedStatements = com.vanvatcorporation.doubleclips.data.editing.AudioSpeedGraph.statements(
                        "[" + effectiveSourceInputIndex + ":a]", videoSpeedLabel, "asp" + audioClipCount, clip.startClipTrim,
                        clip.timeMapSnapshot(), clip.duration, com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitch(clip), clip.audioAdjustPitch,
                            com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitchKeyed(clip) ? (t -> com.vanvatcorporation.doubleclips.data.editing.AudioFx.pitchAt(clip, (float) (clip.startTime + t))) : null);
                if (videoSpeedStatements != null) filterComplex.append(videoSpeedStatements).append(videoSpeedLabel);
                else filterComplex.append("[").append(effectiveSourceInputIndex).append(":a]")
                        .append("atrim=start=").append(clip.startClipTrim).append(":end=").append(clip.startClipTrim + clip.duration).append(",");
                if (clip.isReverse()) filterComplex.append("areverse,");   // first, as for audio clips above
                filterComplex.append(com.vanvatcorporation.doubleclips.data.editing.AudioFx.voiceStage(clip)).append(keyedVideoVolume)
                        .append(videoDuckStage)
                        .append(com.vanvatcorporation.doubleclips.data.editing.AudioFx.ffmpegStage(clip))
                        .append("adelay=").append(delayMs).append("|").append(delayMs).append(",")
                        .append(keyedVideoVolume.isEmpty() ? "volume=" + com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.plain(clip) + "," : "")
                        .append("aformat=sample_fmts=s16").append(",")
                        .append("asetpts=N/SR/TB")   /* not PTS-STARTPTS: adelay's first block has no timestamp (FFmpeg 8), which lost the sound */
                        .append(audioLabel).append(";\n");

                audioInputs.append(audioLabel);
                audioClipCount++;
            }

            switch (clip.type) {
                case VIDEO:
                case IMAGE:
                    // inputLayerIndex is already incremented accordingly inside the case
                    inputMediaIndex++;
                    break;
                case AUDIO:
                case TEXT:
                    inputLayerIndex++;
                    inputMediaIndex++;
                    break;
            }
        }

        // Use for previous full render
//        for (Track track : templateSettings.timeline.tracks) {
//            List<Clip> clipList = track.clips;
//            for (int i = 0; i < clipList.size() - 1; i++) {
//                Clip clipA = clipList.get(i);
//                Clip clipB = clipList.get(i + 1);
//
//                if (clipA.isClipTransitionAvailable())
//                    filterComplex.append(FXCommandEmitter.emitTransition(clipA, clipB, clipA.endTransition, tags));
//            }
//        }

        for (int i = 0; i < templateSettings.clips.length - 1; i++) {
            Clip clipA = templateSettings.clips[i];
            Clip clipB = templateSettings.clips[i + 1];

            if (clipA.isClipTransitionAvailable())
                filterComplex.append(FXCommandEmitter.emitTransition(clipA, clipB, clipA.endTransition, tags));

        }




        int layer = 0;
        FfmpegFilterComplexTags.FilterComplexInfo baseInfo = tags.useTag(baseTag);
        while(tags.tagsMapToUsableTagIndex.size() > 0)
        {
            Clip clip = tags.tagsMapToUsableTagIndex.get(0).getKey();

            String prevOutputLabel = "[layer-" + (layer - 1 ) + "]";
            String outputLabel = "[layer-" + layer + "]";

            switch (clip.type) {
                case VIDEO:
                case IMAGE:
                case TEXT:
                    filterComplex.append((layer == 0 ? baseInfo.tag : (tags.useTag(prevOutputLabel).tag))).append(tags.useTag(clip).tag)
                            .append("overlay=")
                            .append("enable='").append(
                                    getConditionThree("t",
                                            String.valueOf(clip.startTime),
                                            String.valueOf(clip.startTime + clip.duration),
                                            "~")
                            ).append("'").append(outputLabel).append(";\n");

                    tags.storeTag(outputLabel);

                    layer++;
                    break;
            }
        }

        String finalTag = "";
        layer = 0;

        while(tags.usableTag.size() > 1)
        {
            String outputLabel = "[leftover-layer-" + layer + "]";
            finalTag = tags.usableTag.get(0);
            if(tags.usableTag.size() > 2)
            {
                String upperTag = tags.usableTag.get(1);
                tags.useTag(finalTag);
                tags.useTag(upperTag);
                filterComplex.append(finalTag).append(upperTag)
                        .append("overlay").append(outputLabel).append(";\n");
                tags.storeTag(outputLabel);
            }
            else break;
        }


        // 🔁 Mix audio if present
        if (audioClipCount > 0) {
            filterComplex.append(audioInputs)
                    .append("amix=inputs=").append(audioClipCount).append(":dropout_transition=0:normalize=0").append("[aout];\n");
            audioMaps.append("-map \"[aout]\" ");
        } else {
            audioMaps.append("-an "); // 🧘 No audio at all
        }

        // Available when the track has at least 1 video
        // Null when there are no video in the track
        FfmpegFilterComplexTags.FilterComplexInfo mapTag = tags.useTag(0);

        // TODO: Sync all up to here
        // If it was template then insert the mark.
        String outputStr =
                templateSettings.isTemplateCommand ? Constants.DEFAULT_TEMPLATE_CLIP_EXPORT_MARK :
                        IOHelper.CombinePath(templateSettings.data.getProjectPath(),
                                templateSettings.audioOnly ? "opengl_audio_only_tmp.m4a" :
                                        (templateSettings.isFinal ? "" : (templateSettings.renderingIndex + "_")) + Constants.DEFAULT_EXPORT_CLIP_FILENAME);

        // audioOnly: keep ONLY what the final [aout] depends on (AudioGraphSlicer walks back from it), so the video statements are
        // dropped - no dangling video outputs and no video decoding at all - while a clip's intermediate audio steps stay (a clip at
        // another speed is "[N:a]...[asp0];" then "[asp0]...[audio-X];"; keeping only statements that start with [N:a] lost the
        // second one). The caller must not request audioOnly for a timeline with no audio clips - the graph would be empty.
        String graphText = filterComplex.toString();
        if (templateSettings.audioOnly) {
            graphText = AudioGraphSlicer.slice(graphText, "[aout]");
        }
        cmd.append("-filter_complex \"").append(graphText).append("\" ");

        if (templateSettings.audioOnly) {
            // No video map at all - video filter nodes still exist in the
            // graph text above but are never referenced by an output, so
            // FFmpeg's filtergraph optimizer skips running them.
            cmd.append(audioMaps).append("-vn ");
        } else {
            cmd.append("-map \"").append( (mapTag != null ? mapTag.tag : "[base]") ).append("\" ")
                    .append(audioMaps);
            // A sped up clip's stream still "ends" at its source's time, and the fps filter repeats the last picture up to there
            // (a 480x clip of 9.5 s went on for 4560 s), so the length is said here; -shortest alone only stops it with the sound.
            if (!templateSettings.isTemplateCommand) {
                cmd.append(" -t ").append(String.format(java.util.Locale.US, "%.6f", templateSettings.timeline.duration));
            }
            cmd.append(" -shortest");
        }
        cmd.append(" -threads 0");

        if (templateSettings.audioOnly) {
            cmd.append(" -c:a aac");
        } else if (templateSettings.settings.isUseHardwareAccel() && FFmpegEditNative.getHardwareAcceleratedName() != null) {
            cmd.append(" -c:v h264_" + FFmpegEditNative.getHardwareAcceleratedName())
                    .append(" -b:v ").append(templateSettings.settings.getBitrate()).append("M");
        } else {
            cmd.append(" -c:v libx264 -preset ").append(templateSettings.settings.getPreset())
                    .append(" -tune ").append(templateSettings.settings.getTune())
                    .append(" -crf ").append(templateSettings.settings.getCRF());
        }
        cmd.append(" -y ").append("\"")
                .append(outputStr)
                .append("\"");

        return cmd.toString();
    }

    private static String curvedSetptsBody(Clip clip, double shiftSeconds) {
        if (clip.type != ClipType.VIDEO) return null;
        return VideoSpeedGraph.setptsBody(clip.timeMapSnapshot(), clip.duration, shiftSeconds); // null for a constant speed
    }

    /**
     * Where a video clip's {@code trim} ends, in SOURCE seconds. A clip's duration is its length on the TIMELINE (it follows the
     * speed), so the source it consumes is read through the speed map, plus a transition's extension. At speed 1 it is the
     * plain {@code start + duration + extension}, exactly as before.
     */
    private static String videoTrimEnd(Clip clip, double extendMediaDuration) {
        ClipTimeMap map = clip.timeMapSnapshot();
        if (map.isIdentity()) return String.valueOf(clip.startClipTrim + clip.duration + extendMediaDuration);
        return String.format(java.util.Locale.US, "%.6f", clip.startClipTrim + map.sourceOffset(clip.duration + extendMediaDuration));
    }

    /** From this speed on the frames no output frame shows are dropped before the filters ({@link #fastClipSelect}). */
    private static final double FAST_CLIP_SPEED = 4.0;

    /**
     * How many source seconds one output frame moves on in a fast clip (the slowest part of a speed curve counts), or 0 when the
     * clip needs all of its frames: it isn't fast, or its in-between frames are used (optical flow, motion blur, a background mask).
     */
    private static double fastClipStep(Clip clip, int projectFps) {
        if (clip.type != ClipType.VIDEO || projectFps <= 0 || clip.removeBackground || clip.hasOpticalFlow()
                || !motionBlurFilters(clip, projectFps).isEmpty()) return 0;
        com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap map = clip.timeMap();
        double slowest = map.speedAt(0);
        if (!map.isConstant()) for (int i = 1; i <= 200; i++) slowest = Math.min(slowest, map.speedAt(clip.duration * i / 200.0));
        return slowest < FAST_CLIP_SPEED ? 0 : slowest / projectFps;
    }

    /**
     * {@code select=...,} for a fast clip, else "". At 480x one source frame in 480 is shown; without this every one of them went
     * through the scale, rotate and color filters first. Constant speed: the first frame of each step stays and is stamped with the
     * step's own time, because the overlay shows the last frame stamped at or before the output frame's time (a keyframe a little
     * after it would come one output frame late). A speed curve keeps four frames per step of its slowest part, as they are.
     */
    private static String fastClipSelect(Clip clip, int projectFps) {
        double step = fastClipStep(clip, projectFps);
        if (step <= 0) return "";
        boolean constant = clip.timeMap().isConstant();
        if (!constant) step /= 4;
        String length = String.format(java.util.Locale.US, "%.9f", step);
        // 2 ms of slack: an mkv's times are rounded to milliseconds
        String at = "floor((%s-" + clip.startClipTrim + "+0.002)/" + length + ")";
        String select = "select='isnan(prev_selected_t)+gt(" + at.replace("%s", "t") + "," + at.replace("%s", "prev_selected_t") + ")',";
        return constant ? select + "setpts='(" + clip.startClipTrim + "+" + at.replace("%s", "T") + "*" + length + ")/TB'," : select;
    }

    /**
     * The input option that decodes keyframes only, for a clip so fast that they are dense enough: it is at the "Fast speedup"
     * setting or above ({@link FastSpeedup}) and a keyframe comes at least four times as often, so it is a quarter of an output frame off at most (the
     * OpenGL engine's rule too, see LibavFrameSource). "" when the clip needs the frames in between.
     */
    private static String keyframesOnlyOption(Clip clip, String path, int projectFps) {
        double step = fastClipStep(clip, projectFps);
        if (step <= 0 || step < FastSpeedup.minStep(projectFps) - 1e-6) return "";
        double from = clip.startClipTrim, to = from + clip.timeMap().sourceOffset(clip.duration);
        return LibavFrameSource.longestKeyframeGap(path, from, to) <= step / 4 ? "-skip_frame:v nokey " : "";
    }

    /**
     * The clip's perspective ({@link Perspective#ffmpegStage}). A keyframed one is worked out frame by frame, so the stream is brought to the
     * project's frame rate first; its first frame then shows {@code headMedia} seconds before the clip starts.
     */
    private static String perspectiveStage(Clip clip, VideoSettings settings, float headMedia, float tailMedia, boolean keyed) {
        int w = settings.isStretchToFull() || clip.width <= 0 ? settings.videoWidth : clip.width;
        int h = settings.isStretchToFull() || clip.height <= 0 ? settings.videoHeight : clip.height;
        List<float[]> frames = new ArrayList<>();
        boolean moves = false;
        if (keyed) for (VideoProperties.ValueType type : VideoProperties.ValueType.PERSPECTIVE) moves |= clip.keyframes.isAnimated(type);
        if (!moves) {
            frames.add(clip.videoProperties.perspective());
            return Perspective.ffmpegStage(frames, w, h);
        }
        float rate = settings.getFrameRate();
        int count = Math.max(2, (int) Math.ceil((headMedia + clip.duration + tailMedia) * rate) + 1);
        for (int n = 0; n < count; n++) {
            float t = Math.max(clip.startTime, Math.min(clip.startTime + clip.duration, clip.startTime - headMedia + n / rate));
            float[] c = new float[8];
            int i = 0;
            for (VideoProperties.ValueType type : VideoProperties.ValueType.PERSPECTIVE) c[i++] = clip.keyframes.getValueAtTime(clip, t, type);
            frames.add(c);
        }
        String stage = Perspective.ffmpegStage(frames, w, h);
        return stage.isEmpty() ? "" : "fps=" + settings.getFrameRate() + "," + stage;
    }

    /**
     * The clip's crop, and the cut to its frame when a template gave it one of another shape ({@link CropBox}, {@link FrameFill}); "" when
     * there is nothing to cut. Keyframes of the crop are not followed here: the clip's own numbers are used for its whole length.
     */
    private static String frameCut(Clip clip, boolean stretchToFull) {
        VideoProperties p = clip.videoProperties;
        boolean cut = clip.mediaWidth > 0 && clip.mediaHeight > 0;
        if (stretchToFull || clip.width <= 0 || clip.height <= 0 || (!cut && !p.hasCrop())) return "";
        CropBox b = CropBox.of(FrameFill.pictureAspect(clip), 1, FrameFill.of(clip), p.valueCropZoom, p.valueCropRatio, p.valueCropRot, p.valueCropPanX, p.valueCropPanY);
        float[] w = b.window();
        int boxW = w[6] >= 1f ? clip.width : Math.max(2, Math.round(clip.width * w[6] / 2f) * 2), boxH = w[7] >= 1f ? clip.height : Math.max(2, Math.round(clip.height * w[7] / 2f) * 2);
        StringBuilder out = new StringBuilder();
        if (b.rot == 0) {
            out.append(String.format(java.util.Locale.ROOT, "crop=w=iw*%.5f:h=ih*%.5f:x=iw*%.5f:y=ih*%.5f,",
                    b.w / b.pw, b.h / b.ph, (b.cx - b.w / 2) / b.pw, (b.cy - b.h / 2) / b.ph));
        } else {
            double[] tl = b.point(-1, -1), tr = b.point(1, -1), bl = b.point(-1, 1), br = b.point(1, 1);
            out.append(String.format(java.util.Locale.ROOT, "perspective=x0=W*%.5f:y0=H*%.5f:x1=W*%.5f:y1=H*%.5f:x2=W*%.5f:y2=H*%.5f:x3=W*%.5f:y3=H*%.5f:sense=source,",
                    tl[0] / b.pw, tl[1] / b.ph, tr[0] / b.pw, tr[1] / b.ph, bl[0] / b.pw, bl[1] / b.ph, br[0] / b.pw, br[1] / b.ph));
        }
        out.append("scale=").append(boxW).append(":").append(boxH).append(",");
        if (boxW < clip.width || boxH < clip.height) {   // a box of another shape: nothing beside it
            out.append("format=yuva420p,pad=").append(Math.max(boxW, clip.width)).append(":").append(Math.max(boxH, clip.height)).append(":(ow-iw)/2:(oh-ih)/2:color=black@0,");
        }
        return out.append("setsar=1,").toString();
    }

    /**
     * The speed + "start on the timeline" step of a video clip's filter chain. Normally one setpts; with the clip's optical flow
     * on, the in-between frames are made at the clip's speed and between the two steps ({@code minterpolate=fps=N}, ffmpeg's
     * default motion-compensated interpolation), so the new frames land on the stretched clip and the shift to its timeline
     * position keeps working on the result. Motion blur ({@link #motionBlurFilters}) goes between the same two steps.
     */
    private static String speedAndShift(Clip clip, String speedExpr, int projectFps) {
        String shift = clip.startTime + "/TB";
        boolean flow = clip.type == ClipType.VIDEO && clip.hasOpticalFlow();
        String blur = clip.type == ClipType.VIDEO ? motionBlurFilters(clip, projectFps) : "";
        // A speed CURVE is placed through its integral (VideoSpeedGraph, the same map the OpenGL export and the audio use);
        // a constant speed keeps the plain (PTS-STARTPTS)/speed.
        final String curved = curvedSetptsBody(clip, 0);
        if (!flow && blur.isEmpty()) {
            final String curvedShifted = curvedSetptsBody(clip, clip.startTime);
            if (curvedShifted != null) return "setpts='" + curvedShifted + "'";
            return "setpts='(PTS-STARTPTS)/" + speedExpr + "+" + shift + "'";
        }
        StringBuilder sb = new StringBuilder(curved != null ? "setpts='" + curved + "'" : "setpts='(PTS-STARTPTS)/" + speedExpr + "'");
        if (flow) {
            // minterpolate looks two frames ahead and drops what it holds at the end: without the repeats the clip would stand still
            // for its last two source frames, which is long in slow motion.
            sb.append(",tpad=stop_mode=clone:stop=2,minterpolate=fps=")
                    .append(com.vanvatcorporation.doubleclips.data.editing.ClipOpticalFlow.format(clip.opticalFlow.effectiveFps()))
                    .append(clip.opticalFlow.ffmpegOptions());
        }
        sb.append(blur).append(",setpts='PTS+").append(shift).append("'");
        return sb.toString();
    }

    /** How many sub-frames per project frame the FFmpeg motion blur works with (more = smoother streaks, much slower). */
    private static final int BLUR_SUBFRAMES = 4;
    /** FFmpeg repeats the blend at most this many times for the clip's Speed setting. */
    private static final int BLUR_MAX_REPEATS = 4;

    /**
     * An APPROXIMATION of the clip's motion blur for the FFmpeg engine, which has no counterpart of the OpenGL engine's
     * flow-guided streak: the clip is interpolated to {@value #BLUR_SUBFRAMES} times the project frame rate
     * ({@code minterpolate}, motion compensated), the sub-frames inside the exposure are averaged ({@code tmix}) and the result
     * goes back to the project rate. Returns "" (nothing) or a string that starts with a comma.
     *
     * <p>What carries over: Blur (how many of the sub-frames are averaged, read ONCE at the clip's start: no keyframes), Blend
     * (how much weight the newest sub-frame keeps, so the picture stays sharper) and Speed (the blend repeated, up to
     * {@value #BLUR_MAX_REPEATS} times). The streak always trails behind the motion: the Direction setting is not used.
     */
    private static String motionBlurFilters(Clip clip, int projectFps) {
        if (!clip.hasMotionBlur() || projectFps < 1) return "";
        float blur = clip.keyframes != null
                ? clip.keyframes.getValueAtTime(clip, clip.startTime, VideoProperties.ValueType.MotionBlur)
                : clip.videoProperties.getValue(VideoProperties.ValueType.MotionBlur);
        float blend = clip.keyframes != null
                ? clip.keyframes.getValueAtTime(clip, clip.startTime, VideoProperties.ValueType.MotionBlend)
                : clip.videoProperties.getValue(VideoProperties.ValueType.MotionBlend);
        float length = Math.max(0f, Math.min(1f, blur / 100f));
        float keep = Math.max(0f, Math.min(1f, blend / 100f));
        int frames = Math.round(length * BLUR_SUBFRAMES);
        if (length <= 0f || frames < 2) return ""; // Blur 0, or so little of the frame that there is nothing to average
        StringBuilder weights = new StringBuilder();
        for (int i = 0; i < frames; i++) {
            double w = (1.0 - keep) / frames + (i == frames - 1 ? keep : 0.0); // the newest sub-frame keeps the Blend
            if (i > 0) weights.append(' ');
            weights.append(String.format(java.util.Locale.ROOT, "%.4f", w));
        }
        int repeats = Math.min(BLUR_MAX_REPEATS, clip.motionBlur.effectivePasses());
        StringBuilder sb = new StringBuilder();
        sb.append(",minterpolate=fps=").append(projectFps * BLUR_SUBFRAMES).append(":mi_mode=mci");
        for (int r = 0; r < repeats; r++) {
            sb.append(",tmix=frames=").append(frames).append(":weights='").append(weights).append("'");
        }
        sb.append(",fps=").append(projectFps);
        return sb.toString();
    }

    /**
     * The clip's colour grading as filters, each followed by a comma ("" = none): the colours as a .cube table, the rest with ffmpeg's
     * nearest filters. A picture gets the colours only, because those other filters would lose its transparent parts.
     */
    private static String gradeFilters(Clip clip) {
        if (clip.type != ClipType.VIDEO && clip.type != ClipType.IMAGE) return "";
        ColorGrade.Look look = ColorGrade.look(clip.colorGrade, 0);
        if (look == null) return "";
        StringBuilder out = new StringBuilder();
        boolean video = clip.type == ClipType.VIDEO;
        if (video && look.fx[0] > 0) out.append(String.format(java.util.Locale.US, "unsharp=5:5:%.3f,", look.fx[0] * 1.5f));
        if (video && look.fx[1] > 0) out.append(String.format(java.util.Locale.US, "unsharp=23:23:%.3f,", look.fx[1] * 0.7f));
        if (look.table != null) {
            try {
                java.io.File dir = new java.io.File(System.getProperty("java.io.tmpdir"), "doubleclips-colour");
                dir.mkdirs();
                java.io.File file = new java.io.File(dir, Integer.toHexString(java.util.Arrays.hashCode(look.table)) + ".cube");
                if (!file.isFile()) {
                    java.io.File part = java.io.File.createTempFile("table", ".part", dir);
                    java.nio.file.Files.write(part.toPath(), ColorGrade.cube(look.table).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    if (!part.renameTo(file)) part.delete();
                }
                // inside a filter graph a Windows drive's colon needs escaping, and \ reads as an escape
                out.append("lut3d=file='").append(file.getAbsolutePath().replace('\\', '/').replace(":", "\\:")).append("':interp=trilinear,");
            } catch (java.io.IOException e) {
                e.printStackTrace();   // the clip then keeps its own colours
            }
        }
        if (video && look.fx[3] > 0) out.append(String.format(java.util.Locale.US, "vignette=angle=%.3f,", look.fx[3] * 0.9f));
        if (video && look.fx[2] > 0) out.append("noise=alls=").append(Math.round(look.fx[2] * 35)).append(":allf=t,");
        return out.toString();
    }

    /**
     * Human-readable list of clip animations (or parts of them) the FFmpeg export will NOT reproduce:
     * an animation id that isn't installed, or channels FFmpeg can't express (see
     * ClipAnimationFFmpeg.SUPPORTED), plus clip masks (OpenGL only). Empty = the FFmpeg export plays every animation in full.
     * The OpenGL export supports every channel (see OpenGLEdit.animationFrame).
     */
    public static List<String> getUnsupportedAnimationFeatures(Timeline timeline) {
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
        if (timeline == null || timeline.tracks == null) return new ArrayList<>(found);
        ClipAnimationAssets.loadAll();
        for (Track track : timeline.tracks) {
            if (track == null || track.clips == null) continue;
            for (Clip clip : track.clips) {
                if (clip == null) continue;
                collectUnsupportedAnimation(clip.inAnimation, ClipAnimation.Direction.IN, found);
                collectUnsupportedAnimation(clip.outAnimation, ClipAnimation.Direction.OUT, found);
                if (clip.endTransitionEnabled && clip.endTransition != null && clip.endTransition.effect != null) {
                    TransitionStyle dataDriven = TransitionStyleLoader.get(clip.endTransition.effect.style);
                    // (An id xfade also has keeps using xfade, see FXCommandEmitter: nothing to warn about.)
                    if (dataDriven != null && !FXCommandEmitter.FXRegistry.transitionFXMap.containsKey(
                            FXCommandEmitter.FXRegistry.normalizeTransitionStyle(clip.endTransition.effect.style))) {
                        found.add(I18n.f("The '%s' transition style (OpenGL only: FFmpeg just cuts from one clip to the next)", dataDriven.getName()));
                    }
                }
                if (clip.type == ClipType.EFFECT && clip.effect != null && EffectCatalog.find(clip.effect.style) != null) {
                    // The FFmpeg filter graph never draws effect clips; only the OpenGL export does (as an adjustment layer).
                    found.add(I18n.f("The effect \"%s\" is skipped (only the OpenGL export draws effect clips)", EffectCatalog.find(clip.effect.style).title));
                }
                if (clip.hasChromaKeys() && (clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE)) {
                    // The keying (shadow, feather and clean up edge included) is drawn by the OpenGL shader only.
                    found.add(I18n.t(clip.chromaKeys.size() > 1 ? "The chroma keys are skipped (only the OpenGL export removes the background colour)" : "The chroma key is skipped (only the OpenGL export removes the background colour)"));
                }
                if (clip.clipEffect != null && clip.type != ClipType.AUDIO && clip.type != ClipType.EFFECT
                        && EffectCatalog.find(clip.clipEffect.style) != null) {
                    // A clip's own effect needs the clip on a layer of its own, which the FFmpeg filter graph doesn't do.
                    found.add(I18n.f("The clip effect \"%s\" is skipped (only the OpenGL export draws a clip's own effect)", EffectCatalog.find(clip.clipEffect.style).title));
                }
                if (clip.blendMode != null && clip.blendMode != com.vanvatcorporation.doubleclips.data.editing.ClipBlendMode.NORMAL) {
                    found.add(I18n.t("Clip blend modes are skipped (only the OpenGL export draws them; FFmpeg draws those clips normally)"));
                }
                if (clip.colorGrade != null && clip.colorGrade.enabled && clip.type != ClipType.AUDIO) {
                    if (clip.colorGrade.mask != null) found.add(I18n.t("Color grading masks are skipped (only the OpenGL export draws them; FFmpeg grades the whole picture)"));
                    if (clip.colorGrade.isKeyed()) found.add(I18n.t("Color grading keyframes are skipped (only the OpenGL export plays them; FFmpeg uses the clip's first values)"));
                }
                if (VelocityEffect.known(clip.velocityEffect) && clip.type == ClipType.VIDEO) {
                    found.add(I18n.t("Velocity effects are skipped (only the OpenGL export draws them)"));
                }
                if (clip.hasMotionBlur() && clip.type == ClipType.VIDEO) {
                    // The OpenGL engine streaks along the optical flow; FFmpeg can only blend interpolated sub-frames.
                    found.add(I18n.f("Motion blur is approximated (minterpolate + frame blending, trailing only, Blur/Blend read at the clip's start, up to %s repeats; the OpenGL engine draws the real one, and this is slow)", BLUR_MAX_REPEATS));
                }
                if (clip.hasMasks()) {
                    // Masks are drawn by the OpenGL shader (GlCompositor); the FFmpeg filter graph has no counterpart yet.
                    found.add(I18n.t("Clip masks are skipped (only the OpenGL export draws them; FFmpeg shows those clips unmasked)"));
                }
                if (clip.type == ClipType.TEXT) collectTextAnimations(clip, found);
                if (clip.type == ClipType.TEXT) {
                    boolean bent = !Perspective.isFlat(clip.videoProperties.perspective());
                    for (VideoProperties.ValueType type : VideoProperties.ValueType.PERSPECTIVE) bent |= clip.keyframes.isAnimated(type);
                    if (bent) found.add(I18n.t("The perspective of texts is skipped (only the OpenGL export draws it)"));
                }
                if (OpenGLEdit.animatesPerUnit(clip) && (isRealAnimation(clip.inAnimation) || isRealAnimation(clip.outAnimation))) {
                    found.add(I18n.t("Text animated per " + clip.effectiveTextStyle().unitMode.toLowerCase(java.util.Locale.ROOT) + " animates as one block (FFmpeg can't animate parts of a text)"));
                }
            }
        }
        return new ArrayList<>(found);
    }

    /** A text clip's own In / Out / Loop animations: drawtext can't play any of them. */
    private static void collectTextAnimations(Clip clip, java.util.Set<String> found) {
        for (AnimationClip slot : new AnimationClip[]{clip.textInAnimation, clip.textOutAnimation, clip.textLoopAnimation}) {
            if (slot == null || SharedPackage.textAnimation(slot.type) == null) continue;
            found.add(I18n.t("Text animations are skipped (only the OpenGL export draws them)"));
        }
    }

    private static boolean isRealAnimation(AnimationClip slot) {
        return slot != null && slot.type != null && !slot.type.isEmpty() && !"none".equals(slot.type);
    }

    private static void collectUnsupportedAnimation(AnimationClip slot, ClipAnimation.Direction wanted,
                                                    java.util.Set<String> found) {
        if (slot == null || slot.type == null || slot.type.isEmpty() || "none".equals(slot.type)) return;
        ClipAnimation def = ClipAnimationLoader.get(slot.type);
        if (def == null) {
            found.add(I18n.f("The %s animation '%s' is not installed", wanted.json, slot.type));
        } else if (def.getDirection() != wanted) {
            found.add(I18n.f("'%s' is an %s animation and can't be used as an %s animation", slot.type, def.getDirection().json, wanted.json));
        } else {
            for (ClipAnimation.Channel ch : ClipAnimationFFmpeg.unsupportedChannels(def)) {
                found.add(I18n.f("'%s' animates %s, which FFmpeg can't do", def.getName(), ch.json));
            }
        }
    }

    public static String generateCmdFull(VideoSettings settings, Timeline timeline, ProjectData data, boolean isTemplateCommand, boolean isTrimAllowed) {

        RenderSettings renderSettings = new RenderSettings(settings, timeline, new Clip[0], data, 0, false, isTemplateCommand, isTrimAllowed);
        return generateCmdFull(renderSettings);
    }
    public static String generateCmdFull(RenderSettings renderSettings) {
        int clipCount = renderSettings.timeline.getAllClipCount();

        StringBuilder cmd = new StringBuilder();
        int renderingIndex = 0;
        if(renderSettings.settings.getClipCap() <= 0) return "Invalid argument: Clip Cap should be greater than 0";
        while (clipCount > 0)
        {
            if(clipCount > renderSettings.settings.getClipCap())
            {
                renderSettings.renderingIndex = renderingIndex;
                renderSettings.isFinal = false;
                cmd.append(generateExportCmdPartially(renderSettings, renderSettings.settings.getClipCap(), renderingIndex * renderSettings.settings.getClipCap()))
                        .append(Constants.DEFAULT_MULTI_FFMPEG_COMMAND_REGEX);

                clipCount -= renderSettings.settings.getClipCap();
            }
            else {
                renderSettings.renderingIndex = renderingIndex;
                renderSettings.isFinal = true;
                cmd.append(generateExportCmdPartially(renderSettings, clipCount, renderingIndex * renderSettings.settings.getClipCap()));
                break;
            }
            renderingIndex++;
        }
        return cmd.toString();
    }


    /**
     *
     * Get the Expr for keyframe rendering.
     * @param keyframes Total keyframe of the Clip
     * @param startIndex Index for prevKeyframe. Put 0 for start.
     * @param valueType (scaleX, scaleY, posX, posY, Rot)
     * @return Expression for FFmpeg in String format.
     *
     */
    public static String getKeyframeFFmpegExpr(List<Keyframe> keyframes, Clip clip, int startIndex, VideoProperties.ValueType valueType)
    {
        // Per-property keyframes: this property only follows the keyframes that hold it.
        List<Keyframe> holders = new ArrayList<>();
        for (Keyframe k : keyframes) if (k.holds(valueType)) holders.add(k);
        // No keyframe holds it: it is just the clip's static value.
        if (holders.isEmpty()) return String.valueOf(clip.videoProperties.getValue(valueType));

        String expr = startIndex == 0 && holders.size() > MAX_CHAINED_KEYS
                ? searchedKeyframeExpr(holders, clip, valueType, 0, holders.size() - 1)
                : keyframeExprFrom(holders, clip, startIndex, valueType);

        // The segments below only cover first..last keyframe; before the first one the property holds
        // that keyframe's value (the preview does the same). Keyframes at 0 need no extra branch.
        Keyframe first = holders.get(0);
        if (startIndex == 0 && holders.size() > 1 && first.getLocalTime() > 0.0005f) {
            String unit = keyframeTimeUnit(valueType);
            expr = "if(lt(" + unit + "," + getTimeInTimebase(unit, valueType, first, clip) + "),"
                    + first.value.getValue(valueType) + "," + expr + ")";
        }
        return expr;
    }

    /** FFmpeg refuses an expression nested about 100 deep, and one if() per keyframe inside the last nests that deep (motion tracking). */
    private static final int MAX_CHAINED_KEYS = 40;

    /** Many keyframes: the segment is searched by halves, so the nesting only grows with the logarithm of their number. */
    private static String searchedKeyframeExpr(List<Keyframe> keys, Clip clip, VideoProperties.ValueType valueType, int lo, int hi)
    {
        String timeUnit = keyframeTimeUnit(valueType), evalUnit = timeUnit.equals("n") ? "t" : timeUnit;
        Keyframe prev = keys.get(lo), next = keys.get(hi);
        if (hi - lo == 1) {
            String segment = prev.value.getValue(valueType) == next.value.getValue(valueType) ? String.valueOf(prev.value.getValue(valueType))
                    : generateEasing(prev, next, clip, valueType, evalUnit);
            if (prev.easing != EasingType.NONE || hi != keys.size() - 1) return segment;
            // "hold" never reaches the next value by itself: from the last keyframe on it is that one's
            return getIfExpr(getConditionTwo(timeUnit, "<", String.valueOf(getTimeInTimebase(timeUnit, valueType, next, clip))), segment, String.valueOf(next.value.getValue(valueType)));
        }
        int mid = (lo + hi) >>> 1;
        return getIfExpr(getConditionTwo(timeUnit, "<", String.valueOf(getTimeInTimebase(timeUnit, valueType, keys.get(mid), clip))),
                searchedKeyframeExpr(keys, clip, valueType, lo, mid), searchedKeyframeExpr(keys, clip, valueType, mid, hi));
    }

    /** The time variable a property's expression is written in (see {@link #keyframeExprFrom}). */
    private static String keyframeTimeUnit(VideoProperties.ValueType valueType) {
        if (valueType == VideoProperties.ValueType.Speed || valueType == VideoProperties.ValueType.Opacity) return "T";
        if (valueType == VideoProperties.ValueType.Brightness) return "n";
        return "t";
    }

    /** The recursive part of {@link #getKeyframeFFmpegExpr}: {@code keyframes} are already only the ones holding the property. */
    private static String keyframeExprFrom(List<Keyframe> keyframes, Clip clip, int startIndex, VideoProperties.ValueType valueType)
    {
        StringBuilder keyframeExprString = new StringBuilder();

        // TODO: Add a 1.0 or fallback clip.videoProperties (reset properties) keyframe right after the clip duration, as it will filter out the keyframe 'else' ffmpeg.
        if(startIndex + 1 >= keyframes.size()) return String.valueOf(keyframes.get(startIndex).value.getValue(valueType)); // Default value (prevKeyframe)
//        if(startIndex + 1 >= keyframes.size()) return String.valueOf(clip.videoProperties.getValue(valueType)); // Default value

        Keyframe prevKeyframe = keyframes.get(startIndex);

        // Find the furthest keyframe with the same value to optimize the expression by merging segments
        int nextIndex = startIndex + 1;
        while (nextIndex + 1 < keyframes.size() &&
                keyframes.get(nextIndex).value.getValue(valueType) == prevKeyframe.value.getValue(valueType)) {
            nextIndex++;
        }
        Keyframe nextKeyframe = keyframes.get(nextIndex);

        // Input time for zoompan expression, time for other.
//        String timeUnit =
//                (valueType == VideoProperties.ValueType.ScaleX || valueType == VideoProperties.ValueType.ScaleY) ?
//                        "it" :
//                        valueType == VideoProperties.ValueType.Speed || valueType == VideoProperties.ValueType.Opacity ?
//                                "T" : "t";
        // TODO: If zooming feature is up, then use "it" for it. Scale isn't it based.
        String timeUnit = "t"; // default
        String evalTimeUnit = "t"; // default
        if (valueType == VideoProperties.ValueType.Speed || valueType == VideoProperties.ValueType.Opacity) {
            timeUnit = "T";
            evalTimeUnit = "T";
        } else if (valueType == VideoProperties.ValueType.ScaleX || valueType == VideoProperties.ValueType.ScaleY) {
            // For now scale is handled by 'scale' filter which uses 't',
            // but we might want 'it' if zoompan is enabled.
            // For now, let's stick to 't' for the scale filter.
            timeUnit = "t";
            evalTimeUnit = "t";
        }
        // TODO: Brightness. Test purpose only.
        else if (valueType == VideoProperties.ValueType.Brightness) {
            timeUnit = "n";
            evalTimeUnit = "t";
        }

        // Skipping matching value element
        // Only return a constant value if we've reached the end of the keyframes with this value.
        // If there are more keyframes with different values, we must continue the recursion.
        if(prevKeyframe.value.getValue(valueType) == nextKeyframe.value.getValue(valueType) && nextIndex + 1 >= keyframes.size())
            return String.valueOf(prevKeyframe.value.getValue(valueType));

        keyframeExprString
                .append("if(")
//                .append("gte(").append(timeUnit).append(",").append(prevKeyframe.getLocalTime()).append(")")
//                .append("*")
//                .append("lte(").append(timeUnit).append(",").append(nextKeyframe.getLocalTime()).append(")").append(",")

                .append(getConditionThree(
                        timeUnit,
                        String.valueOf(getTimeInTimebase(timeUnit, valueType, prevKeyframe, clip)),
                        String.valueOf(getTimeInTimebase(timeUnit, valueType, nextKeyframe, clip)), "[~)")
                ).append(",")
                // insert the expr here
                // previous: nextKeyframe.value.getValue(valueType)
                .append(generateEasing(prevKeyframe, nextKeyframe, clip, valueType, evalTimeUnit)).append(",")
                .append(keyframeExprFrom(keyframes, clip, nextIndex, valueType))
                .append(")");


        return keyframeExprString.toString();
    }

    public static String generateEasing(Keyframe prevKey, Keyframe nextKey, Clip clip, VideoProperties.ValueType type, String timeUnit)
    {
        // Get global time for Speed as it use T as Timebase, global Time.
        return generateEasing(prevKey.value.getValue(type),
                nextKey.value.getValue(type),
                getTimeInTimebase(timeUnit, type, prevKey, clip),
                (nextKey.getLocalTime() - prevKey.getLocalTime()),
                prevKey.easing,
                timeUnit);
    }

    public static String generateEasing(float prevValue, float nextValue, float offset, float duration, EasingType type, String timeUnit) {
        StringBuilder expr = new StringBuilder();
        String r = getClipRatio(offset, duration, timeUnit); // clip((t-offset)/duration,0,1)

        String start = Float.toString(prevValue);
        String end = Float.toString(nextValue);
        String delta = "(" + end + "-" + start + ")";

        switch (type) {
            // TODO: Add visualizer for these type like CapCut

            // None
            case NONE:
                return expr.append(start).toString();

            // Linear
            case LINEAR:
                return expr.append(start).append("+").append(delta).append("*").append(r).toString();

            // Sine
            case EASE_IN_SINE:
                return expr.append(start).append("+").append(delta).append("*").append("(1-cos(").append(r).append("*PI/2))").toString();
            case EASE_OUT_SINE:
                return expr.append(start).append("+").append(delta).append("*").append("sin(").append(r).append("*PI/2)").toString();
            case EASE_IN_OUT_SINE:
                return expr.append(start).append("+").append(delta).append("*").append("((1-cos(PI*").append(r).append("))/2)").toString();

            // Quadratic
            case EASE_IN_QUAD:
                return expr.append(start).append("+").append(delta).append("*").append("pow(").append(r).append(",2)").toString();
            case EASE_OUT_QUAD:
                return expr.append(start).append("+").append(delta).append("*").append("(1-pow(1-").append(r).append(",2))").toString();
            case EASE_IN_OUT_QUAD:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
                        //.append(r).append("<0.5? 2*pow(").append(r).append(",2) :1-pow(-2*").append(r).append("+2,2)/2")
                        .append(getIfExpr(getConditionTwo(r, "<", "0.5"),"2*pow(" + r + ",2)","1-pow(-2*" + r + "+2,2)/2"))
                        .append(")")
                        .toString();

            // Cubic
            case EASE_IN_CUBIC:
                return expr.append(start).append("+").append(delta).append("*").append("pow(").append(r).append(",3)").toString();
            case EASE_OUT_CUBIC:
                return expr.append(start).append("+").append(delta).append("*").append("(1-pow(1-").append(r).append(",3))").toString();
            case EASE_IN_OUT_CUBIC:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
                        //.append(r).append("<0.5?4*pow(").append(r).append(",3):1-pow(-2*").append(r).append("+2,3)/2")
                        .append(getIfExpr(getConditionTwo(r, "<", "0.5"),"4*pow(" + r + ",3)","1-pow(-2*" + r + "+2,3)/2"))
                        .append(")")
                        .toString();

            // Quartic
            case EASE_IN_QUART:
                return expr.append(start).append("+").append(delta).append("*").append("pow(").append(r).append(",4)").toString();
            case EASE_OUT_QUART:
                return expr.append(start).append("+").append(delta).append("*").append("(1-pow(1-").append(r).append(",4))").toString();
            case EASE_IN_OUT_QUART:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
                        //.append(r).append("<0.5?8*pow(").append(r).append(",4):1-pow(-2*").append(r).append("+2,4)/2")
                        .append(getIfExpr(getConditionTwo(r, "<", "0.5"),"8*pow(" + r + ",4)","1-pow(-2*" + r + "+2,4)/2"))
                        .append(")")
                        .toString();

            // Quintic
            case EASE_IN_QUINT:
                return expr.append(start).append("+").append(delta).append("*").append("pow(").append(r).append(",5)").toString();
            case EASE_OUT_QUINT:
                return expr.append(start).append("+").append(delta).append("*").append("(1-pow(1-").append(r).append(",5))").toString();
            case EASE_IN_OUT_QUINT:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
                        //.append(r).append("<0.5?16*pow(").append(r).append(",5):1-pow(-2*").append(r).append("+2,5)/2")
                        .append(getIfExpr(getConditionTwo(r, "<", "0.5"),"16*pow(" + r + ",5)","1-pow(-2*" + r + "+2,5)/2"))
                        .append(")")
                        .toString();

            // Exponential
            case EASE_IN_EXPO:
                // normalized so r=0 -> 0, r=1 -> 1
                return expr.append(start).append("+").append(delta).append("*")
                        .append("((pow(2,10*").append(r).append(")-1)/1023)").toString();
            case EASE_OUT_EXPO:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(1-pow(2,-10*").append(r).append("))").toString();
            case EASE_IN_OUT_EXPO:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
//                        .append(r).append("==0?0:").append(r).append("==1?1:")
//                        .append("(").append(r).append("<0.5?pow(2,20*").append(r).append("-10)/2:(2-pow(2,-20*").append(r).append("+10))/2").append(")")
                        .append(
                                getIfExpr(
                                        getConditionTwo(r, "==", "0"),
                                        "0",
                                        getIfExpr(
                                                getConditionTwo(r, "==", "1"),
                                                "1",
                                                getIfExpr(
                                                        getConditionTwo(r, "<", "0.5"),
                                                        "pow(2,20*" + r + "-10)/2",
                                                        "(2-pow(2,-20*" + r + "+10))/2"
                                                )
                                        )
                                )
                        )
                        .append(")")
                        .toString();

            // Circular
            case EASE_IN_CIRC:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(1-sqrt(1-").append(r).append("*").append(r).append("))").toString();
            case EASE_OUT_CIRC:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("sqrt(1-pow(").append(r).append("-1,2))").toString();
            case EASE_IN_OUT_CIRC:
                return expr.append(start).append("+").append(delta).append("*")
                        //.append("(").append(r).append("<0.5?(1-sqrt(1-pow(2*").append(r).append(",2)))/2:(sqrt(1-pow(-2*").append(r).append("+2,2))+1)/2").append(")")
                        .append(getIfExpr(getConditionTwo(r, "<", "0.5"),"(1-sqrt(1-pow(2*" + r + ",2)))/2","(sqrt(1-pow(-2*" + r + "+2,2))+1)/2"))
                        .toString();

            // Back
            case EASE_IN_BACK:
                // c1 = 1.70158, c3 = c1 + 1 = 2.70158
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(2.70158*pow(").append(r).append(",3)-1.70158*pow(").append(r).append(",2))")
                        .toString();
            case EASE_OUT_BACK:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(1+2.70158*pow(").append(r).append("-1,3)+1.70158*pow(").append(r).append("-1,2))")
                        .toString();
            case EASE_IN_OUT_BACK:
                // c1=1.70158, c2=c1*1.525=2.5949099999999997
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
//                        .append(r).append("<0.5? (pow(2*").append(r).append(",2)*(((2.5949099999999997)+1)*2*").append(r).append("-2.5949099999999997))/2")
//                        .append(": (pow(2*").append(r).append("-2,2)*(((2.5949099999999997)+1)*(2*").append(r).append("-2)+2.5949099999999997)+2)/2")
                        .append(getIfExpr(getConditionTwo(r, "<", "0.5"),
                                "(pow(2*" + r + ",2)*(((2.5949099999999997)+1)*2*" + r + "-2.5949099999999997))/2",
                                "(pow(2*" + r + "-2,2)*(((2.5949099999999997)+1)*(2*" + r + "-2)+2.5949099999999997)+2)/2"))
                        .append(")")
                        .toString();

            // Elastic
            case EASE_IN_ELASTIC:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
//                        .append(r).append("==0?0:").append(r).append("==1?1:-pow(2,10*").append(r).append("-10)*sin((").append(r).append("*10-10.75)*(2*PI/3))")
                        .append(getIfExpr(getConditionTwo(r, "==", "0"),"0",
                                getIfExpr(getConditionTwo(r, "==", "1"),"1",
                                        "-pow(2,10*" + r + "-10)*sin((" + r + "*10-10.75)*(2*PI/3))"
                                )))
                        .append(")")
                        .toString();
            case EASE_OUT_ELASTIC:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
//                        .append(r).append("==0?0:").append(r).append("==1?1:pow(2,-10*").append(r).append(")*sin((").append(r).append("*10-0.75)*(2*PI/3))+1")
                        .append(getIfExpr(getConditionTwo(r, "==", "0"),"0",
                                getIfExpr(getConditionTwo(r, "==", "1"),"1",
                                        "pow(2,-10*" + r + ")*sin((" + r + "*10-0.75)*(2*PI/3))+1"
                                )))
                        .append(")")
                        .toString();
            case EASE_IN_OUT_ELASTIC:
                return expr.append(start).append("+").append(delta).append("*")
                        .append("(")
//                        .append(r).append("==0?0:").append(r).append("==1?1:")
//                        .append("(").append(r).append("<0.5?-(pow(2,20*").append(r).append("-10)*sin((20*").append(r).append("-11.125)*(2*PI/4.5)))/2:(pow(2,-20*").append(r).append("+10)*sin((20*").append(r).append("-11.125)*(2*PI/4.5)))/2+1").append(")")
                        .append(getIfExpr(getConditionTwo(r, "==", "0"),"0",
                                getIfExpr(getConditionTwo(r, "==", "1"),"1",
                                        getIfExpr(getConditionTwo(r, "<", "0.5"),"-(pow(2,20*" + r + "-10)*sin((20*" + r + "-11.125)*(2*PI/4.5)))/2", "(pow(2,-20*" + r + "+10)*sin((20*" + r + "-11.125)*(2*PI/4.5)))/2+1"
                                        ))))
                        .append(")")
                        .toString();


            // TODO: Bounce easing error. Code too long to fix.
            // Bounce (using piecewise bounceOut)
            case EASE_OUT_BOUNCE: {
                // bounceOut piecewise
//                String bo =
//                        "(" + r + "<" + (1f/2.75f) + "?" +
//                                (7.5625f) + "*" + r + "*" + r +
//                                ":" + r + "<" + (2f/2.75f) + "?" +
//                                (7.5625f) + "*pow(" + r + "-" + (1.5f/2.75f) + ",2)+" + 0.75f +
//                                ":" + r + "<" + (2.5f/2.75f) + "?" +
//                                (7.5625f) + "*pow(" + r + "-" + (2.25f/2.75f) + ",2)+" + 0.9375f +
//                                ":" +
//                                (7.5625f) + "*pow(" + r + "-" + (2.625f/2.75f) + ",2)+" + 0.984375f +
//                                ")";
                String bo = getIfExpr(getConditionTwo(r, "<", Float.toString(1f/2.75f)),
                        (7.5625f) + "*" + r + "*" + r,
                        getIfExpr(getConditionTwo(r, "<", Float.toString(2f/2.75f)),
                                (7.5625f) + "*pow(" + r + "-" + (1.5f/2.75f) + ",2)+" + 0.75f,
                                getIfExpr(getConditionTwo(r, "<", Float.toString(2.5f/2.75f)),
                                        (7.5625f) + "*pow(" + r + "-" + (2.25f/2.75f) + ",2)+" + 0.9375f,
                                        (7.5625f) + "*pow(" + r + "-" + (2.625f/2.75f) + ",2)+" + 0.984375f
                                )));
                return expr.append(start).append("+").append(delta).append("*").append(bo).toString();
            }
            case EASE_IN_BOUNCE:
                // 1 - bounceOut(1 - r)
                return expr.append(start).append("+").append(delta).append("*")
//                        .append("(1-(")
//                        .append("(").append("(").append("1-").append(r).append(")<").append(1f/2.75f).append("?")
//                        .append(7.5625f).append("*pow(1-").append(r).append(",2):")
//                        .append("(").append("1-").append(r).append(")<").append(2f/2.75f).append("?")
//                        .append(7.5625f).append("*pow(1-").append(r).append("-").append(1.5f/2.75f).append(",2)+0.75:")
//                        .append("(").append("1-").append(r).append(")<").append(2.5f/2.75f).append("?")
//                        .append(7.5625f).append("*pow(1-").append(r).append("-").append(2.25f/2.75f).append(",2)+0.9375:").
//                        .append(7.5625f).append("*pow(1-").append(r).append("-").append(2.625f/2.75f).append(",2)+0.984375")
//                        .append(")")
//                        .append("))")

                        .append(getIfExpr(getConditionTwo("(1-(((1-" + r + ")", "<", Float.toString(1f/2.75f)),
                                7.5625f + "*pow(1-" + r + ",2)",
                                getIfExpr(getConditionTwo("(1-" + r + ")", "<", Float.toString(2f/2.75f)),
                                        7.5625f + "*pow(1-" + r + "-" + (1.5f/2.75f) + ",2)+0.75",
                                        getIfExpr(getConditionTwo("(1-" + r + ")", "<", Float.toString(2.5f/2.75f)),
                                                7.5625f + "*pow(1-" + r + "-" + (2.25f/2.75f) + ",2)+0.9375",
                                                7.5625f + "*pow(1-" + r + "-" + (2.625f/2.75f) + ",2)+0.984375"
                                        )
                                )
                        ))
                        .toString();
            case EASE_IN_OUT_BOUNCE:
                String bo = getIfExpr(getConditionTwo(r, "<", Float.toString(1f/2.75f)),
                        (7.5625f) + "*" + r + "*" + r,
                        getIfExpr(getConditionTwo(r, "<", Float.toString(2f/2.75f)),
                                (7.5625f) + "*pow(" + r + "-" + (1.5f/2.75f) + ",2)+" + 0.75f,
                                getIfExpr(getConditionTwo(r, "<", Float.toString(2.5f/2.75f)),
                                        (7.5625f) + "*pow(" + r + "-" + (2.25f/2.75f) + ",2)+" + 0.9375f,
                                        (7.5625f) + "*pow(" + r + "-" + (2.625f/2.75f) + ",2)+" + 0.984375f
                                )));
                String bi = getIfExpr(getConditionTwo("(1-(((1-" + r + ")", "<", Float.toString(1f/2.75f)),
                        7.5625f + "*pow(1-" + r + ",2)",
                        getIfExpr(getConditionTwo("(1-" + r + ")", "<", Float.toString(2f/2.75f)),
                                7.5625f + "*pow(1-" + r + "-" + (1.5f/2.75f) + ",2)+0.75",
                                getIfExpr(getConditionTwo("(1-" + r + ")", "<", Float.toString(2.5f/2.75f)),
                                        7.5625f + "*pow(1-" + r + "-" + (2.25f/2.75f) + ",2)+0.9375",
                                        7.5625f + "*pow(1-" + r + "-" + (2.625f/2.75f) + ",2)+0.984375"
                                )
                        )
                );


                return expr.append(start).append("+").append(delta).append("*")
                        .append("(").append(r).append("<0.5?(1-(")
                        .append("(").append("1-2*").append(r).append(")<").append(1f/2.75f).append("?")
                        .append(7.5625f).append("*pow(1-2*").append(r).append(",2):")
                        .append("(").append("1-2*").append(r).append(")<").append(2f/2.75f).append("?")
                        .append(7.5625f).append("*pow(1-2*").append(r).append("-").append(1.5f/2.75f).append(",2)+0.75:")
                        .append("(").append("1-2*").append(r).append(")<").append(2.5f/2.75f).append("?")
                        .append(7.5625f).append("*pow(1-2*").append(r).append("-").append(2.25f/2.75f).append(",2)+0.9375:")
                        .append(7.5625f).append("*pow(1-2*").append(r).append("-").append(2.625f/2.75f).append(",2)+0.984375")
                        .append(")")
                        .append("))/2:(1+(")
                        .append("(").append("2*").append(r).append("-1)<").append(1f/2.75f).append("?")
                        .append(7.5625f).append("*pow(2*").append(r).append("-1,2):")
                        .append("(").append("2*").append(r).append("-1)<").append(2f/2.75f).append("?")
                        .append(7.5625f).append("*pow(2*").append(r).append("-1-").append(1.5f/2.75f).append(",2)+0.75:")
                        .append("(").append("2*").append(r).append("-1)<").append(2.5f/2.75f).append("?")
                        .append(7.5625f).append("*pow(2*").append(r).append("-1-").append(2.25f/2.75f).append(",2)+0.9375:")
                        .append(7.5625f).append("*pow(2*").append(r).append("-1-").append(2.625f/2.75f).append(",2)+0.984375")
                        .append(")")
                        .append("))/2)")

                        .append(getIfExpr(getConditionTwo(r, "<", "0.5"), bi, bo))
                        .toString();

            default:
                return expr.append(start).append("+").append(delta).append("*").append(r).toString();
        }
    }

    public static String getClipRatio(float offset, float duration, String timeUnit)
    {
        return "clip((" + timeUnit + "-" + offset + ")/" + duration + ",0,1)";
    }
    public static String getIfExpr(String condition, String thenExpr, String elseExpr)
    {
        return "if(" + condition + "," + thenExpr + "," + elseExpr +")";
    }
    public static String getConditionTwo(String a, String operator, String b)
    {
        switch (operator) {
            case "<":
                return "lt(" + a + "," + b + ")";
            case "<=":
                return "lte(" + a + "," + b + ")";
            case ">":
                return "gt(" + a + "," + b + ")";
            case ">=":
                return "gte(" + a + "," + b + ")";
            case "==":
                return "eq(" + a + "," + b + ")";
            case "!=":
                return "neq(" + a + "," + b + ")";
            case "&&":
                return "and(" + a + "," + b + ")";
            case "||":
                return "or(" + a + "," + b + ")";
            default:
                return "";
        }
    }
    public static String getConditionThree(String a, String b, String c, String operator)
    {
        switch (operator)
        {
            case "~":
                return "between(" + a + "," + b + "," + c +")";
            case "[~)":
                return "(gte(" + a + ", " + b + ") * lt(" + a + ", " + c + "))";
            case "---":
                return "---";
            default:
                return "";
        }
    }


    public static float getTimeInTimebase(String timebase, VideoProperties.ValueType type, Keyframe keyframe, Clip clip)
    {
        if (Objects.equals(timebase, "T")) {
            if (type == VideoProperties.ValueType.Speed) {
                // Speed is used in setpts (before project startTime shift).
                // Input T starts at clip.startClipTrim.
                return keyframe.getLocalTime() + clip.startClipTrim;
            }
            // Opacity is used in geq (after project startTime shift).
            // T reflects the global timestamp.
            return keyframe.getGlobalTime(clip);
        }

        if (Objects.equals(timebase, "t")) {
            // scale, rotate, hue etc. are applied after setpts shift.
            // t reflects the global timestamp.
            return keyframe.getGlobalTime(clip);
        }

        if (Objects.equals(timebase, "n")) {
            // scale, rotate, hue etc. are applied at the start of the first frame.
            // n reflects the local frame count.
            return keyframe.getLocalFrame();
        }

        if (Objects.equals(timebase, "it")) {
            // it is input time (usually for zoompan), starts at 0 for the filter input.
            return keyframe.getLocalTime();
        }

        return keyframe.getLocalTime();
    }









    public static class FfmpegFilterComplexTags {
        public static class MapUsableTag implements BaseMapTag<Clip, String> {
            public Clip key;
            public String value;

            public MapUsableTag(Clip key, String value) {
                this.key = key;
                this.value = value;
            }

            @Override
            public Clip getKey() {
                return key;
            }

            @Override
            public String getValue() {
                return value;
            }
        }

        public static class MapMergedClip implements BaseMapTag<Clip, Clip> {
            public Clip key;
            public Clip value;

            public MapMergedClip(Clip key, Clip value) {
                this.key = key;
                this.value = value;
            }

            @Override
            public Clip getKey() {
                return key;
            }

            @Override
            public Clip getValue() {
                return value;
            }
        }


        public interface BaseMapTag<K, V> {
            K getKey();

            V getValue();
        }

        public static class MapTag<K, V, T extends BaseMapTag<K, V>> extends ArrayList<T> {

            // Key-based lookup (mimics Map.get)
            public V getValueByKey(K key) {
                for (T item : this) {
                    if (Objects.equals(item.getKey(), key)) {
                        return item.getValue();
                    }
                }
                return null;
            }

            // Check if key exists
            public boolean containsKey(K key) {
                for (T item : this) {
                    if (Objects.equals(item.getKey(), key)) return true;
                }
                return false;
            }

            // Remove by key
            public void removeByKey(K key) {
                removeIf(item -> Objects.equals(item.getKey(), key));
            }

            // Since it extends ArrayList, you already have:
            // add(T element) -> adds to end
            // add(int index, T element) -> inserts at position
        }


        private final ArrayList<String> usableTag = new ArrayList<>();
        private final MapTag<Clip, String, MapUsableTag> tagsMapToUsableTagIndex = new MapTag<>();
        private final MapTag<Clip, Clip, MapMergedClip> tagsMergedClipMap = new MapTag<>();

        public int getTagCount()
        {
            return usableTag.size();
        }

        public FilterComplexInfo useTag(int index) {
            if(index < 0 || index >= usableTag.size()) return null;

            String retrieveTag = usableTag.get(index);
            FilterComplexInfo info = new FilterComplexInfo(index, retrieveTag);

            usableTag.remove(index);
            return info;
        }
        public FilterComplexInfo useTag(String tag) {
            if(usableTag.contains(tag))
            {
                int indexTag = usableTag.indexOf(tag);
                FilterComplexInfo info = new FilterComplexInfo(indexTag, tag);
                usableTag.remove(indexTag);
                return info;
            }
            return null;
        }
        public void storeTag(String tag) {
            usableTag.add(tag);
        }
        public void storeTag(String tag, int index) {
            usableTag.add(index, tag);
        }


        public FilterComplexInfo useTag(Clip key) {

            if(usableTag.contains(tagsMapToUsableTagIndex.getValueByKey(key)))
            {
                String retrieveTag = tagsMapToUsableTagIndex.getValueByKey(key);
                int indexTag = usableTag.indexOf(retrieveTag);
                FilterComplexInfo info = new FilterComplexInfo(indexTag, retrieveTag);

                usableTag.remove(indexTag);
                tagsMapToUsableTagIndex.removeByKey(key);
                return info;
            }
//            else if(tagsMergedClipMap.containsKey(key) && usableTag.contains(tagsMapToUsableTagIndex.get(tagsMergedClipMap.get(key))))
//            {
//                useTag(tagsMergedClipMap.get(key));
//                tagsMergedClipMap.remove(key);
//            }
            return null;
        }
        public FilterComplexInfo useTag(Clip key, Clip mergingKey) {
            if(usableTag.contains(tagsMapToUsableTagIndex.getValueByKey(key)))
            {
                String retrieveTag = tagsMapToUsableTagIndex.getValueByKey(key);
                int indexTag = usableTag.indexOf(retrieveTag);
                FilterComplexInfo info = new FilterComplexInfo(indexTag, retrieveTag);

                usableTag.remove(indexTag);
                tagsMapToUsableTagIndex.removeByKey(key);

                tagsMergedClipMap.add(new MapMergedClip(key, mergingKey));
                return info;
            }
            return null;
        }
        public void storeTag(Clip key, String tag) {
            usableTag.add(tag);

            tagsMapToUsableTagIndex.add(new MapUsableTag(key, tag));
        }
        public void storeTag(Clip key, String tag, int index) {
            if(index < 0) index = 0;
            if(index >= usableTag.size()) index = usableTag.size() - 1;
            usableTag.add(index, tag);

            tagsMapToUsableTagIndex.add(index, new MapUsableTag(key, tag));
        }


//        public Clip getKeyFromTag(String tag)
//        {
//            for (Map.Entry<Clip, String> entry : tagsMapToUsableTagIndex.entrySet()) {
//                if (entry.getValue().equals(tag)) {
//                    return entry.getKey();
//                }
//            }
//            return null;
//        }

        public Clip getKeyFromTag(String tag) {
            // tagsMapToUsableTagIndex is an ArrayList of MapUsableTag
            for (MapUsableTag entry : tagsMapToUsableTagIndex) {
                // Use the getter from the BaseMapTag interface
                if (Objects.equals(entry.getValue(), tag)) {
                    return entry.getKey();
                }
            }
            return null;
        }


        public Clip getValidMapKey(Clip clipKey)
        {
            if(tagsMapToUsableTagIndex.containsKey(clipKey))
                return clipKey;
            if(tagsMergedClipMap.containsKey(clipKey))
                return tagsMergedClipMap.getValueByKey(clipKey);
            return null;
        }




        public static class FilterComplexInfo {
            public int index;
            public String tag;
            public FilterComplexInfo(int index, String tag)
            {
                this.index = index;
                this.tag = tag;
            }
        }
    }

    public static class FfmpegRenderQueue {
        public FfmpegRenderQueueInfo currentRenderQueue;
        private final Queue<FfmpegRenderQueueInfo> taskQueue = new LinkedList<>();
        public boolean isRunning = false;

        public int totalQueue = 0, queueDone = 0;

        public void enqueue(FfmpegRenderQueueInfo task) {
            taskQueue.add(task);
            totalQueue++;
            if (!isRunning) {
                runNext();
            }
        }

        private void runNext() {
            FfmpegRenderQueueInfo task = taskQueue.poll();
            if (task == null) {
                isRunning = false;
                totalQueue = 0;
                queueDone = 0;
                return;
            }
            currentRenderQueue = task;

            isRunning = true;
            queueDone++;
            task.task.run(); // Each task must call runNext() when done
        }

        public void taskCompleted() {
            runNext();
        }
        public void cancelAllTask()
        {
            isRunning = false;
            taskQueue.clear();
            totalQueue = 0;
            queueDone = 0;
            // TODO: Android equivalent is FFmpegKit.cancel();
            //  find a way to do the same with desktop version.
            // No direct way to cancel native process without keeping track of them.
            // For now, clear the queue. Future: Add process tracking.
        }


        public static class FfmpegRenderQueueInfo {
            Runnable task;
            public String taskName;

            Consumer<String> onLog = s -> {};
            Consumer<FFmpegEditNative.FfmpegStatistics> onStatistics = stats -> {};

            public FfmpegRenderQueueInfo(String taskName, Runnable task)
            {
                this.task = task;
                this.taskName = taskName;
            }
        }
    }

    public static class RenderSettings {
        public VideoSettings settings;
        public Timeline timeline;
        public ProjectData data;
        public Clip[] clips;
        public int renderingIndex;
        public boolean isFinal;
        public boolean isTemplateCommand;
        public boolean isTrimAllowed;
        // Mirrors Android's RenderSettings.audioOnly - NOT part of the general
        // Android/desktop sync work (deliberately left out of that), added
        // narrowly because the OpenGL export path has no other way to get
        // audio: OpenGLExportWorker renders video only (same as Android's own
        // OpenGLEditNative - GL compositing doesn't touch audio on either
        // platform), so ExportWindow.exportClipViaOpenGl needs an audio-only
        // command to mix separately and mux onto the GL output afterward. See
        // the audioOnly slicing below and OpenGLEditNative.buildAudioOnlyCommand().
        public boolean audioOnly;

        public RenderSettings(VideoSettings settings, Timeline timeline, Clip[] clips, ProjectData data, int renderingIndex, boolean isFinal, boolean isTemplateCommand, boolean isTrimAllowed) {
            this.settings = settings;
            this.timeline = timeline;
            this.clips = clips;
            this.data = data;
            this.renderingIndex = renderingIndex;
            this.isFinal = isFinal;
            this.isTemplateCommand = isTemplateCommand;
            this.isTrimAllowed = isTrimAllowed;
        }

        public RenderSettings() {}

        public void setClips(Clip[] clips) {
            this.clips = clips;
        }

        public void setAudioOnly(boolean audioOnly) {
            this.audioOnly = audioOnly;
        }
    }

    public static class FFmpegUtilities {
        public static final String[] presetStringList = new String[]{
                VideoSettings.FfmpegPreset.PLACEBO,
                VideoSettings.FfmpegPreset.VERYSLOW,
                VideoSettings.FfmpegPreset.SLOWER,
                VideoSettings.FfmpegPreset.SLOW,
                VideoSettings.FfmpegPreset.MEDIUM,
                VideoSettings.FfmpegPreset.FAST,
                VideoSettings.FfmpegPreset.FASTER,
                VideoSettings.FfmpegPreset.VERYFAST,
                VideoSettings.FfmpegPreset.SUPERFAST,
                VideoSettings.FfmpegPreset.ULTRAFAST
        };
        public static final String[] tuneStringList = new String[]{
                VideoSettings.FfmpegTune.FILM,
                VideoSettings.FfmpegTune.ANIMATION,
                VideoSettings.FfmpegTune.GRAIN,
                VideoSettings.FfmpegTune.STILLIMAGE,
                VideoSettings.FfmpegTune.FASTDECODE,
                VideoSettings.FfmpegTune.ZEROLATENCY
        };
    }
}


/**
 * Below are old code that don't have much easing type


 public static String generateEasing(float prevValue, float nextValue, float offset, float duration, com.vanvatcorporation.doubleclips.data.editing.EasingType type, String timeUnit)
 {
 StringBuilder expr = new StringBuilder();
 switch (type)
 {
 case LINEAR:
 return expr.append(prevValue).append("+(").append(nextValue).append("-").append(prevValue)
 .append(")*").append(getClipRatio(offset, duration, timeUnit)).toString();
 case EASE_IN:
 return expr.append(prevValue).append("+(").append(nextValue).append("-").append(prevValue)
 .append(")*pow(").append(getClipRatio(offset, duration, timeUnit)).append(",2)").toString();
 case EASE_OUT:
 return expr.append(prevValue).append("+(").append(nextValue).append("-").append(prevValue)
 .append(")*(1-pow(1-").append(getClipRatio(offset, duration, timeUnit)).append(",2))").toString();
 case EASE_IN_OUT:
 break;
 case EXPONENTIAL:
 break;
 case QUADRATIC:
 break;
 case SPRING:
 break;

 }
 /**
 * Linear
 * expr='start + (end-start) * clip((t-offset)/duration,0,1)'
 *
 * Quadratic (Ease in)
 * expr='start + (end-start) * pow(clip((t-offset)/duration,0,1),2)'
 *
 * Quadratic (Ease out)
 * expr='start + (end-start) * (1 - pow(1-clip((t-offset)/duration,0,1),2))'
 *
 * Quadratic (Ease in out)
 * expr='start + (end-start) * (clip((t-offset)/duration,0,1)<0.5 ?
 *     2*pow(clip((t-offset)/duration,0,1),2) :
 *     1 - pow(-2*clip((t-offset)/duration,0,1)+2,2)/2)'
 *
 * Exponential (Ease in)
 * expr='start + (end-start) * (pow(2,10*clip((t-offset)/duration,0,1))-1)/1023'
 *
 * Exponential (Ease out)
 * expr='start + (end-start) * (1 - pow(2,-10*clip((t-offset)/duration,0,1)))'
 *
 * Spring
 * expr='start + (end-start) * (sin(clip((t-offset)/duration)*PI*(0.2+2.5*pow(clip((t-offset)/duration),3)))
 *     * pow(1-clip((t-offset)/duration),2) + clip((t-offset)/duration))'
 *\/

        return "";
                }


 * /




/**
 * Below are the failed prompt that looks good enough
 *
 *
 *
 * public static String generateEasing(float prevValue, float nextValue, float offset, float duration,
 *                                     EasingType type, String timeUnit) {
 *     String r = "clip((t-" + offset + ")/" + duration + ",0,1)";
 *     StringBuilder expr = new StringBuilder();
 *
 *     switch (type) {
 *         // Linear
 *         case LINEAR:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*" + r;
 *
 *         // Sine
 *         case EASE_IN_SINE:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1-cos(" + r + "*PI/2))";
 *         case EASE_OUT_SINE:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*sin(" + r + "*PI/2)";
 *         case EASE_IN_OUT_SINE:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(-(cos(PI*" + r + ")-1)/2)";
 *
 *         // Quadratic
 *         case EASE_IN_QUAD:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*pow(" + r + ",2)";
 *         case EASE_OUT_QUAD:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1-pow(1-" + r + ",2))";
 *         case EASE_IN_OUT_QUAD:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "<0.5 ? 2*pow(" + r + ",2) : 1-pow(-2*" + r + "+2,2)/2)";
 *
 *         // Cubic
 *         case EASE_IN_CUBIC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*pow(" + r + ",3)";
 *         case EASE_OUT_CUBIC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1-pow(1-" + r + ",3))";
 *         case EASE_IN_OUT_CUBIC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "<0.5 ? 4*pow(" + r + ",3) : 1-pow(-2*" + r + "+2,3)/2)";
 *
 *         // Quartic
 *         case EASE_IN_QUART:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*pow(" + r + ",4)";
 *         case EASE_OUT_QUART:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1-pow(1-" + r + ",4))";
 *         case EASE_IN_OUT_QUART:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "<0.5 ? 8*pow(" + r + ",4) : 1-pow(-2*" + r + "+2,4)/2)";
 *
 *         // Quintic
 *         case EASE_IN_QUINT:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*pow(" + r + ",5)";
 *         case EASE_OUT_QUINT:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1-pow(1-" + r + ",5))";
 *         case EASE_IN_OUT_QUINT:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "<0.5 ? 16*pow(" + r + ",5) : 1-pow(-2*" + r + "+2,5)/2)";
 *
 *         // Exponential
 *         case EASE_IN_EXPO:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "==0?0:pow(2,10*" + r + "-10))";
 *         case EASE_OUT_EXPO:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "==1?1:1-pow(2,-10*" + r + "))";
 *         case EASE_IN_OUT_EXPO:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "==0?0:" + r + "==1?1:" + r + "<0.5?pow(2,20*" + r + "-10)/2:(2-pow(2,-20*" + r + "+10))/2)";
 *
 *         // Circular
 *         case EASE_IN_CIRC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1-sqrt(1-pow(" + r + ",2)))";
 *         case EASE_OUT_CIRC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*sqrt(1-pow(" + r + "-1,2))";
 *         case EASE_IN_OUT_CIRC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "<0.5?(1-sqrt(1-pow(2*" + r + ",2)))/2:(sqrt(1-pow(-2*" + r + "+2,2))+1)/2)";
 *
 *         // Back
 *         case EASE_IN_BACK:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*((2.70158*" + r + "*"+ r + "*"+ r + ")-(1.70158*" + r + "*"+ r + "))";
 *         case EASE_OUT_BACK:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1+2.70158*pow(" + r + "-1,3)+1.70158*pow(" + r + "-1,2))";
 *         case EASE_IN_OUT_BACK:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "<0.5?pow(2*" + r + ",2)*((1.525*2*" + r + ")+1.525)/2:(pow(2*" + r + "-2,2)*((1.525*(2*" + r + "-2))+1.525)+2)/2)";
 *
 *         // Elastic
 *         case EASE_IN_ELASTIC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "==0?0:" + r + "==1?1:-pow(2,10*" + r + "-10)*sin((" + r + "*10-10.75)*(2*PI/3)))";
 *         case EASE_OUT_ELASTIC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "==0?0:" + r + "==1?1:pow(2,-10*" + r + ")*sin((" + r + "*10-0.75)*(2*PI/3))+1)";
 *         case EASE_IN_OUT_ELASTIC:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "==0?0:" + r + "==1?1:" + r + "<0.5?-pow(2,20*" + r + "-10)*sin((20*" + r + "-11.125)*(2*PI/4.5))/2:(pow(2,-20*" + r + "+10)*sin((20*" + r + "-11.125)*(2*PI/4.5))/2+1))";
 *
 *         // Bounce
 *         case EASE_IN_BOUNCE:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(1-((" + generateBounce(r) + ")))";
 *         case EASE_OUT_BOUNCE:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + generateBounce(r) + ")";
 *         case EASE_IN_OUT_BOUNCE:
 *             return prevValue + "+(" + (nextValue - prevValue) + ")*(" + r + "<0.5?(1-" + generateBounce("1-2*" + r) + ")/2:(1+" + generateBounce("2*" + r + "-1") + ")/2)";
 *
 *         default:
 *             return prevValue + "";
 *     }
 * }
 *
 * // Helper for Bounce piecewise
 * private static String generateBounce(String r) {
 *     return "(" + r + "<1/2.75?7.5625*"+r+"*"+r+":" +
 *            r + "<2/2.75?7.5625*("+r+"-1.5/2.75)*("+r+"-1.5/2.75)+0.75:" +
 *            r + "<2.5/2.75?7.5625*("+r+"-2.25/2.75)*("+r+"-2.25/2.75)+0.9375:" +
 *            "7.5625*("+r+"-2.625/2.75)*("+r+"-2.625/2.75)+0
 * /*/
