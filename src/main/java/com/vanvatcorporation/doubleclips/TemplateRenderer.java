package com.vanvatcorporation.doubleclips;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.data.TemplateData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.data.storage.StorageHelper;
import com.vanvatcorporation.doubleclips.helper.MediaHelper;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * "Use template" through OpenGL (iOS: TemplateRenderer): the template's timeline with the user's media dropped into its
 * replaceable clips, built in a temporary project folder and handed to the normal export window (same engine as the editor).
 * <ol>
 *   <li>A FRESH copy of the template's timeline (each parse makes new clip objects: this one gets edited).</li>
 *   <li>The template's resources (locked media, audio, fonts) from its content link, cached per template + timestamp, copied
 *       into the folder's Clips/ and Fonts/ ({@link TemplateResources}).</li>
 *   <li>Slot i gets the i-th pick ({@link TemplateRetarget}): the clip keeps everything about it, its frame too; the new media
 *       is cut to fill that frame; a video keeps the trim the user chose, capped at the slot's length; a still lasts the slot.</li>
 *   <li>The export settings (which start as the template's own canvas) are saved as the folder's project.settings.</li>
 * </ol>
 * Blocking: call it off the FX thread. The working folder is deleted with {@link #cleanup}.
 */
public final class TemplateRenderer {
    private TemplateRenderer() {}

    public static final String WORK_FOLDER_PREFIX = "TemplateRender-";
    public static final String FONTS_DIRECTORY = "Fonts";
    private static final String RESOURCE_CACHE_FOLDER = "TemplateResources";

    /** Something that stops the render, in words for the user. */
    public static final class RenderError extends Exception {
        public RenderError(String message) { super(message); }
    }

    /** What the user picked for one slot. {@code endTrim <= startTrim} means "to the end of the video". Trims are source seconds. */
    public static final class SlotPick {
        public final String path;
        public final boolean isVideo;
        public final double startTrim, endTrim;
        /** What to do when the video is shorter than the template's clip (null = the clip just ends early). */
        public final TemplateUseModel.ShortFix shortFix;
        public SlotPick(String path, boolean isVideo, double startTrim, double endTrim) {
            this(path, isVideo, startTrim, endTrim, null);
        }
        public SlotPick(String path, boolean isVideo, double startTrim, double endTrim, TemplateUseModel.ShortFix shortFix) {
            this.path = path; this.isVideo = isVideo; this.startTrim = startTrim; this.endTrim = endTrim; this.shortFix = shortFix;
        }
    }

    /** What is known about a media file. A size of 0 = unknown. */
    public static final class MediaFacts {
        public final int width, height;
        public final double duration;
        public final boolean hasAudio;
        public MediaFacts(int width, int height, double duration, boolean hasAudio) {
            this.width = width; this.height = height; this.duration = duration; this.hasAudio = hasAudio;
        }
    }

    /** Reads a media file's size, length and sound (ffmpeg in the app, a fake in tests). */
    public interface Probe { MediaFacts probe(File file); }

    /** Puts the named resources into the working folder's Clips/ and Fonts/ (the download in the app, a fake in tests). */
    public interface ResourceFetcher {
        void fetch(List<String> names, File clipsDir, File fontsDir, Consumer<String> log) throws RenderError;
    }

    /** A template ready to export. */
    public static final class Prepared {
        public final ProjectData project;
        public final Timeline timeline;
        public final File directory;
        /** Files of the sounds the person changed: their loudness is measured again. */
        final java.util.Set<String> changedSounds;
        Prepared(ProjectData project, Timeline timeline, File directory, java.util.Set<String> changedSounds) {
            this.changedSounds = changedSounds;
            this.project = project; this.timeline = timeline; this.directory = directory;
        }
    }

    // ---- the app's entry ----------------------------------------------------------------------------------

    /**
     * @param picks    one per replaceable clip, in slot order
     * @param settings the export settings the screen chose (their canvas is what the media is fitted to)
     */
    public static Prepared prepare(TemplateData template, List<SlotPick> picks, TemplateContent content, VideoSettings settings,
                                   Consumer<String> log) throws RenderError {
        return prepareIn(new File(System.getProperty("java.io.tmpdir")), template, picks, content, settings, log);
    }

    /**
     * "Edit": the same preparation, but the result is a real project in the projects folder (named after the template), saved
     * with its timeline and settings, ready to open in the editor. The caller must NOT {@link #cleanup} it.
     */
    public static Prepared prepareAsProject(TemplateData template, List<SlotPick> picks, TemplateContent content, VideoSettings settings,
                                            Consumer<String> log) throws RenderError {
        File projects = com.vanvatcorporation.doubleclips.constants.Constants.getProjectsDirectory();
        Prepared prepared = prepareIn(projects, template, picks, content, settings, log);
        try {
            String title = prepared.project.getProjectTitle();
            String safe = title == null ? "" : title.replaceAll("[\\\\/:*?\"<>|]", " ").trim();
            if (safe.isEmpty()) safe = "Template";
            File target = new File(projects, safe);
            for (int n = 1; target.exists(); n++) target = new File(projects, safe + " (" + n + ")");
            if (!prepared.directory.renameTo(target)) throw new RenderError(I18n.t("The project folder couldn't be created."));
            prepared.project.setProjectPath(target.getAbsolutePath());
            prepared.project.setProjectTitle(target.getName());
            new File(target, com.vanvatcorporation.doubleclips.constants.Constants.DEFAULT_CLIP_TEMP_DIRECTORY).mkdirs();
            new File(target, "Clips/Temp/frames").mkdirs();
            new File(target, com.vanvatcorporation.doubleclips.constants.Constants.DEFAULT_PREVIEW_CLIP_DIRECTORY).mkdirs();
            MediaLinks.initNewProject(target.getAbsolutePath(),
                    com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().isImportCopiesMedia());   // later imports follow the app setting
            ProjectRepository.getInstance().saveVideoSettings(prepared.project, settings);
            ProjectRepository.getInstance().saveTimeline(prepared.project, prepared.timeline, settings);
            ProjectRepository.getInstance().refreshProjects();
            log.accept("Project \"" + target.getName() + "\" created.");
            return new Prepared(prepared.project, prepared.timeline, target, prepared.changedSounds);
        } catch (RenderError e) {
            cleanup(prepared.directory);
            throw e;
        } catch (RuntimeException e) {
            cleanup(prepared.directory);
            throw new RenderError(I18n.f("The project couldn't be created: %s", e.getMessage()));
        }
    }

    private static Prepared prepareIn(File workRoot, TemplateData template, List<SlotPick> picks, TemplateContent content, VideoSettings settings,
                                      Consumer<String> log) throws RenderError {
        log.accept("Loading the template's timeline\u2026");
        TemplateTimelineInfo info;
        try {
            info = TemplateTimelineLoader.load(template);   // a fresh parse every time
        } catch (IOException e) {
            throw new RenderError(I18n.f("The template's timeline couldn't be loaded: %s", e.getMessage()));
        }

        final File cacheRoot = new File(StorageHelper.getCacheDirectory(), RESOURCE_CACHE_FOLDER);
        Prepared prepared = prepare(info, template, picks, content, settings,
                (names, clips, fonts, l) -> TemplateResources.fetch(names, template, cacheRoot, clips, fonts, l),
                file -> {
                    MediaHelper.MediaInfo m = MediaHelper.probeMediaInfo(file.getPath());
                    return new MediaFacts(m.width, m.height, m.duration, m.hasAudio);
                },
                workRoot, log);

        try {
            ProjectRepository.getInstance().saveVideoSettings(prepared.project, settings);
        } catch (RuntimeException e) {
            cleanup(prepared.directory);
            throw new RenderError(I18n.f("The render settings couldn't be saved: %s", e.getMessage()));
        }
        processMedia(prepared, log);
        log.accept("Ready to render.");
        return prepared;
    }

    // ---- the core (no network, no ffmpeg, no UI: testable) -------------------------------------------------

    static Prepared prepare(TemplateTimelineInfo info, TemplateData template, List<SlotPick> picks, VideoSettings settings,
                            ResourceFetcher fetcher, Probe probe, File workRoot, Consumer<String> log) throws RenderError {
        return prepare(info, template, picks, null, settings, fetcher, probe, workRoot, log);
    }

    /** @param content the person's texts and sounds; null = all as the template has them */
    static Prepared prepare(TemplateTimelineInfo info, TemplateData template, List<SlotPick> picks, TemplateContent content, VideoSettings settings,
                            ResourceFetcher fetcher, Probe probe, File workRoot, Consumer<String> log) throws RenderError {
        if (info == null || info.timeline == null) throw new RenderError(I18n.t("This template has no timeline."));
        if (info.slots.size() != picks.size()) {
            throw new RenderError(I18n.f("The template changed: it now has %s replaceable clips, not %s. Reopen it.", info.slots.size(), picks.size()));
        }
        if (content == null) content = TemplateContentClips.read(info.timeline);
        else if (!TemplateContentClips.matches(info.timeline, content)) throw new RenderError(I18n.t("The template changed: its texts or sounds are different now. Reopen it."));

        File directory = new File(workRoot, WORK_FOLDER_PREFIX + UUID.randomUUID());
        File clipsDir = new File(directory, "Clips");
        File fontsDir = new File(directory, FONTS_DIRECTORY);
        if (!clipsDir.mkdirs() || !fontsDir.mkdirs()) {
            throw new RenderError(I18n.t("The working folder can't be created."));
        }

        try {
            Timeline timeline = info.timeline;

            // 2. resources
            List<String> needed = TemplateResources.neededNames(template, timeline);
            needed.removeAll(TemplateContentClips.replacedFiles(timeline, content));   // a sound the person replaced isn't downloaded
            fetcher.fetch(needed, clipsDir, fontsDir, log);

            // the person's words and sounds
            List<String> soundFiles = new java.util.ArrayList<>();
            for (TemplateContent.Sound sound : content.sounds) {
                String name = null;
                if (sound.isReplaced()) {
                    String ext = extensionOf(new File(sound.path).getName());
                    name = "template-sound-" + sound.number + "." + (ext.isEmpty() ? "m4a" : ext);
                    try {
                        linkOrCopy(new File(sound.path), new File(clipsDir, name));
                    } catch (IOException e) {
                        throw new RenderError(I18n.f("Sound %s couldn't be copied: %s", sound.number, e.getMessage()));
                    }
                }
                soundFiles.add(name);
            }
            java.util.Set<String> measure = TemplateContentClips.apply(timeline, content, soundFiles, settings.getFrameRate());

            // 3. the user's media into the replaceable clips
            java.util.Map<String, File> placed = new java.util.HashMap<>();
            java.util.Map<String, MediaFacts> facts = new java.util.HashMap<>();
            for (int i = 0; i < info.slots.size(); i++) {
                TemplateTimelineInfo.Slot slot = info.slots.get(i);
                SlotPick pick = picks.get(i);
                File source = pick == null || pick.path == null ? null : new File(pick.path);
                if (source == null || !source.isFile()) throw new RenderError(I18n.f("Clip %s is empty.", i + 1));

                // Clips of a group point at ONE file: it is put in the folder once and probed once.
                String key = canonicalKey(source);
                File destination = placed.get(key);
                MediaFacts media = facts.get(key);
                if (destination == null) {
                    String ext = extensionOf(source.getName());
                    if (ext.isEmpty()) ext = pick.isVideo ? "mov" : "png";
                    destination = new File(clipsDir, "template-slot-" + (i + 1) + "." + ext);
                    try {
                        linkOrCopy(source, destination);
                    } catch (IOException e) {
                        throw new RenderError(I18n.f("Clip %s couldn't be copied: %s", i + 1, e.getMessage()));
                    }
                    media = probe.probe(destination);
                    if (media.width <= 0 || media.height <= 0) {
                        log.accept("Clip " + (i + 1) + ": its size couldn't be read, the template's box is kept.");
                    }
                    placed.put(key, destination);
                    facts.put(key, media);
                }
                String name = destination.getName();
                Clip clip = slot.clip;
                // How loud the maker left this clip (muted under the music, for one); a slot that held a silent file has no say.
                float volume = clip.type == ClipType.VIDEO && clip.isClipHasAudio ? clip.videoProperties.valueVolume : 1f;
                clip.reversedCopy = null;                                       // these belong to the maker's file
                if (com.vanvatcorporation.doubleclips.helper.BackgroundCutout.isManual(clip)) {
                    clip.removeBackgroundStrokes = null;
                    clip.removeBackground = false;
                }
                clip.setType(pick.isVideo ? ClipType.VIDEO : ClipType.IMAGE);
                clip.setClipName(name);
                TemplateRetarget.retarget(clip, media.width, media.height, settings.isStretchToFull());

                if (pick.isVideo) {
                    TemplateRetarget.fitVideo(clip, media.duration, media.hasAudio, slot.duration, pick.startTrim, pick.endTrim);
                    if (media.hasAudio) clip.videoProperties.valueVolume = volume;
                    if (pick.shortFix != null && clip.duration < slot.duration - 0.05) {
                        applyShortFix(timeline, clip, pick.shortFix, slot.duration, destination, clipsDir, i + 1, settings.getFrameRate(), log);
                    }
                } else {
                    TemplateRetarget.fitImage(clip, slot.duration);
                }
                log.accept(String.format(Locale.ROOT, "Clip %d placed: %s, %.1fs of %.1fs", i + 1,
                        pick.isVideo ? "video" : "image", clip.duration, slot.duration));
            }

            timeline.recalculateDuration();
            String title = template.getTemplateTitle() == null || template.getTemplateTitle().isEmpty() ? "Template" : template.getTemplateTitle();
            ProjectData project = new ProjectData(directory.getPath(), title, System.currentTimeMillis(), 0,
                    (long) (timeline.duration * 1000));
            return new Prepared(project, timeline, directory, measure);
        } catch (RenderError | RuntimeException e) {
            deleteTree(directory);
            throw e;
        }
    }

    // ---- a video shorter than the template's clip ---------------------------------------------------------

    /** Writes the frame of {@code video} at {@code seconds} to {@code out}; true when the picture exists afterwards. */
    public interface FrameGrabber { boolean grab(File video, double seconds, File out); }

    /** Replaceable by a test: the real one asks FFmpeg. */
    static volatile FrameGrabber frameGrabber = (video, seconds, out) -> {
        com.vanvatcorporation.doubleclips.FFmpegEdit.generateThumbnail(video.getPath(), out.getPath(), (float) seconds, -1, -1);
        return out.isFile() && out.length() > 0;
    };

    /**
     * The clip is shorter than the slot: fill the rest of the slot's time the way the person chose.
     * STRETCH slows the clip down so it lasts the whole slot (not below the slowest speed the editor allows), LOOP puts copies of it
     * one after the other, FREEZE holds the last picture as a still. Whatever cannot be done leaves the clip ending early.
     */
    static void applyShortFix(Timeline timeline, Clip clip, TemplateUseModel.ShortFix fix, double slotDuration,
                              File videoFile, File clipsDir, int number, int frameRate, Consumer<String> log) {
        final float slot = (float) slotDuration;
        final float source = Math.max(0.05f, clip.originalDuration - clip.startClipTrim - clip.endClipTrim);   // source seconds the clip plays
        final float length = clip.duration;
        com.vanvatcorporation.doubleclips.data.editing.Track track = null;
        for (com.vanvatcorporation.doubleclips.data.editing.Track t : timeline.tracks) if (t.clips.contains(clip)) { track = t; break; }

        switch (fix) {
            case STRETCH: {
                // the same speed, or the same speed curve, slowed down until the footage lasts the whole slot
                final float min = (float) com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap.MIN_SPEED;
                final float factor = source / (float) Math.max(1e-3, clip.timeMap().sourceOffset(slot));
                final com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType type = com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType.Speed;
                clip.videoProperties.valueSpeed = Math.max(min, clip.videoProperties.valueSpeed * factor);
                if (clip.keyframes != null && clip.keyframes.keyframes != null) {
                    for (com.vanvatcorporation.doubleclips.data.editing.Keyframe k : clip.keyframes.keyframes) {
                        if (k.holds(type)) k.value.setValue(Math.max(min, k.value.getValue(type) * factor), type);
                    }
                }
                float speed = source / slot;
                clip.setDuration(Math.min(slot, Math.max(TemplateRetarget.MIN_LENGTH, clip.fittedDuration())));
                log.accept(String.format(Locale.ROOT, "Clip %d stretched to %.1fs (speed %.2fx).", number, clip.duration, speed));
                break;
            }
            case LOOP: {
                if (track == null || length <= 0.05f) return;
                int at = track.clips.indexOf(clip);
                float filled = length;
                int copies = 0;
                boolean speedCurve = clip.keyframes != null && clip.keyframes.isAnimated(com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType.Speed);
                Clip last = clip;
                while (filled < slot - 0.02f && copies < 200) {
                    Clip copy = new Clip(clip);
                    copy.startTime = clip.startTime + filled;
                    if (!speedCurve) continuePiece(copy, filled, frameRate);     // a speed curve plays again with each copy, and so does the rest
                    float remaining = slot - filled;
                    if (remaining < length) {
                        // the last copy plays only the first part of the source
                        double playSource = clip.timeMap().sourceOffset(remaining);
                        float span = (float) Math.max(TemplateRetarget.MIN_LENGTH, Math.min(source, playSource));
                        if (copy.playsBackwards()) copy.startClipTrim = Math.max(0f, copy.originalDuration - copy.endClipTrim - span);   // its first part is the footage's end
                        else copy.endClipTrim = Math.max(0f, copy.originalDuration - copy.startClipTrim - span);
                        copy.setDuration(Math.max(TemplateRetarget.MIN_LENGTH, Math.min(remaining, copy.fittedDuration())));
                    }
                    track.clips.add(at + 1 + copies, copy);
                    handOverEnd(last, copy);
                    last = copy;
                    filled += copy.duration;
                    copies++;
                }
                log.accept("Clip " + number + " repeated " + copies + " more time(s) to fill " + String.format(Locale.ROOT, "%.1fs.", slot));
                break;
            }
            case FREEZE: {
                if (track == null) return;
                // The last picture the clip shows: a frame before the end of what it plays (a reversed clip ends on its footage's start).
                double lastSecond = clip.playsBackwards() ? clip.startClipTrim : Math.max(0, clip.originalDuration - clip.endClipTrim - 0.05);
                File still = new File(clipsDir, "template-freeze-" + number + ".png");
                boolean ok;
                try { ok = frameGrabber.grab(videoFile, lastSecond, still); } catch (RuntimeException e) { ok = false; }
                if (!ok) { log.accept("Clip " + number + ": the last picture couldn't be read, the clip ends early."); return; }
                Clip hold = new Clip(clip);
                hold.setType(ClipType.IMAGE);
                hold.setClipName(still.getName());
                hold.startTime = clip.startTime + length;
                hold.videoProperties.valueSpeed = 1f;
                hold.isReverse = false;
                continuePiece(hold, length, frameRate);
                TemplateRetarget.fitImage(hold, slot - length);
                int at = track.clips.indexOf(clip);
                track.clips.add(at + 1, hold);
                handOverEnd(clip, hold);
                log.accept(String.format(Locale.ROOT, "Clip %d holds its last picture for %.1fs.", number, slot - length));
                break;
            }
        }
    }

    /**
     * A piece that continues a clip {@code offset} seconds after its start: the movement goes on where it is by then instead of
     * starting over, and what belongs to the clip's start (in animation, fade-in) stays with the first piece, what belongs to its
     * end (out animation, fade-out, transition) goes to the last one.
     */
    static void continuePiece(Clip piece, float offset, int frameRate) {
        piece.shiftLocalKeys(-offset, frameRate);
        com.vanvatcorporation.doubleclips.data.editing.KeyframeCut.foldStart(piece, frameRate);
        piece.inAnimation = new com.vanvatcorporation.doubleclips.data.editing.AnimationClip("none", 0.5f);
        piece.audioFadeIn = 0f;
    }

    /** {@code next} now ends what {@code before} used to end. */
    static void handOverEnd(Clip before, Clip next) {
        next.outAnimation = before.outAnimation;
        next.audioFadeOut = before.audioFadeOut;
        next.endTransition = before.endTransition;
        next.endTransitionEnabled = before.endTransitionEnabled;
        before.endTransition = null;
        before.endTransitionEnabled = false;
        before.outAnimation = new com.vanvatcorporation.doubleclips.data.editing.AnimationClip("none", 0.5f);
        before.audioFadeOut = 0f;
    }

    // ---- what only the editor made so far ------------------------------------------------------------------

    /**
     * The clip settings that need work done on the media itself, which in the editor happens when the setting is switched on: the
     * cut-outs of Remove Background (of the user's media and of the template's own), and the gain of Normalize, measured on the
     * maker's sound so far. (Reversed copies, noise reduction, voice clean-up and optical flow are made by the export.) What can't
     * be made is logged and the clip renders without it.
     */
    static void processMedia(Prepared prepared, Consumer<String> log) {
        java.util.Map<String, Float> gains = new java.util.HashMap<>();
        for (com.vanvatcorporation.doubleclips.data.editing.Track track : prepared.timeline.tracks) {
            for (Clip clip : track.clips) {
                if (clip.removeBackground && (clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE)
                        && !com.vanvatcorporation.doubleclips.helper.BackgroundCutout.exists(clip, prepared.project)) {
                    log.accept("Removing the background of " + clip.getClipName() + "\u2026");
                    final int[] shown = {0};
                    try {
                        com.vanvatcorporation.doubleclips.helper.BackgroundCutout.run(clip, prepared.project, f -> {
                            int quarter = (int) (f * 4);
                            if (quarter > shown[0] && quarter < 4) { shown[0] = quarter; log.accept(quarter * 25 + "%"); }
                        });
                    } catch (Exception e) {
                        log.accept("The background of " + clip.getClipName() + " couldn't be removed: " + e.getMessage());
                    }
                }
                boolean usersVideo = clip.type == ClipType.VIDEO && clip.isClipHasAudio && clip.getClipName().startsWith("template-slot-");
                boolean changedSound = clip.type == ClipType.AUDIO && prepared.changedSounds.contains(clip.getClipName());
                if (clip.audioNormalize && (usersVideo || changedSound)) {
                    // the pieces of a repeated clip start on the same footage: one gain for all of them
                    String key = clip.getClipName() + '|' + (clip.playsBackwards() ? "e" + clip.endClipTrim : "s" + clip.startClipTrim);
                    clip.audioNormalizeDb = gains.computeIfAbsent(key, k -> measureGainDb(clip, prepared));
                }
            }
        }
    }

    private static float measureGainDb(Clip clip, Prepared prepared) {
        File wav = new File(prepared.directory, "normalize.wav");
        double seconds = clip.timeMap().sourceOffset(clip.duration);
        try {
            Process p = new ProcessBuilder(FFmpegEditNative.getFfmpegPath(), "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                    "-ss", String.valueOf(clip.startClipTrim), "-t", String.valueOf(seconds), "-i", clip.getAbsolutePath(prepared.project),
                    "-vn", "-c:a", "pcm_s16le", wav.getPath())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            p.waitFor();
            float db = com.vanvatcorporation.doubleclips.data.editing.AudioNormalize.measureGainDb(wav, 0, seconds);
            return Float.isNaN(db) ? 0f : db;
        } catch (IOException e) {
            return 0f;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0f;
        } finally {
            wav.delete();
        }
    }

    private static String canonicalKey(File f) {
        try { return f.getCanonicalPath(); } catch (IOException e) { return f.getAbsolutePath(); }
    }

    /** A hard link when the file system allows it (instant, no extra disk), else a copy. */
    private static void linkOrCopy(File source, File destination) throws IOException {
        try {
            Files.deleteIfExists(destination.toPath());
            Files.createLink(destination.toPath(), source.toPath());
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 || dot == fileName.length() - 1 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    // ---- cleanup ------------------------------------------------------------------------------------------

    /** Deletes a working folder made by {@link #prepare}. Anything else is left alone. */
    public static void cleanup(File directory) {
        if (directory != null && directory.getName().startsWith(WORK_FOLDER_PREFIX)) deleteTree(directory);
    }

    private static void deleteTree(File dir) {
        if (dir == null || !dir.exists()) return;
        try (Stream<java.nio.file.Path> walk = Files.walk(dir.toPath())) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) { /* best effort */ }
            });
        } catch (IOException ignored) {
            /* best effort */
        }
    }
}
