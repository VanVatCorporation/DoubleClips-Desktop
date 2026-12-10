package com.vanvatcorporation.doubleclips;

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
 *   <li>Slot i gets the i-th pick ({@link TemplateRetarget}): the clip keeps everything about it; the new media covers the old
 *       box, centred on it; a video keeps the trim the user chose, capped at the slot's length; a still lasts the slot.</li>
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
        Prepared(ProjectData project, Timeline timeline, File directory) {
            this.project = project; this.timeline = timeline; this.directory = directory;
        }
    }

    // ---- the app's entry ----------------------------------------------------------------------------------

    /**
     * @param picks    one per replaceable clip, in slot order
     * @param settings the export settings the screen chose (their canvas is what the media is fitted to)
     */
    public static Prepared prepare(TemplateData template, List<SlotPick> picks, VideoSettings settings,
                                   Consumer<String> log) throws RenderError {
        return prepareIn(new File(System.getProperty("java.io.tmpdir")), template, picks, settings, log);
    }

    /**
     * "Edit": the same preparation, but the result is a real project in the projects folder (named after the template), saved
     * with its timeline and settings, ready to open in the editor. The caller must NOT {@link #cleanup} it.
     */
    public static Prepared prepareAsProject(TemplateData template, List<SlotPick> picks, VideoSettings settings,
                                            Consumer<String> log) throws RenderError {
        File projects = com.vanvatcorporation.doubleclips.constants.Constants.getProjectsDirectory();
        Prepared prepared = prepareIn(projects, template, picks, settings, log);
        try {
            String title = prepared.project.getProjectTitle();
            String safe = title == null ? "" : title.replaceAll("[\\\\/:*?\"<>|]", " ").trim();
            if (safe.isEmpty()) safe = "Template";
            File target = new File(projects, safe);
            for (int n = 1; target.exists(); n++) target = new File(projects, safe + " (" + n + ")");
            if (!prepared.directory.renameTo(target)) throw new RenderError("The project folder couldn't be created.");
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
            return new Prepared(prepared.project, prepared.timeline, target);
        } catch (RenderError e) {
            cleanup(prepared.directory);
            throw e;
        } catch (RuntimeException e) {
            cleanup(prepared.directory);
            throw new RenderError("The project couldn't be created: " + e.getMessage());
        }
    }

    private static Prepared prepareIn(File workRoot, TemplateData template, List<SlotPick> picks, VideoSettings settings,
                                      Consumer<String> log) throws RenderError {
        log.accept("Loading the template's timeline\u2026");
        TemplateTimelineInfo info;
        try {
            info = TemplateTimelineLoader.load(template);   // a fresh parse every time
        } catch (IOException e) {
            throw new RenderError("The template's timeline couldn't be loaded: " + e.getMessage());
        }

        final File cacheRoot = new File(StorageHelper.getCacheDirectory(), RESOURCE_CACHE_FOLDER);
        Prepared prepared = prepare(info, template, picks, settings,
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
            throw new RenderError("The render settings couldn't be saved: " + e.getMessage());
        }
        log.accept("Ready to render.");
        return prepared;
    }

    // ---- the core (no network, no ffmpeg, no UI: testable) -------------------------------------------------

    static Prepared prepare(TemplateTimelineInfo info, TemplateData template, List<SlotPick> picks, VideoSettings settings,
                            ResourceFetcher fetcher, Probe probe, File workRoot, Consumer<String> log) throws RenderError {
        if (info == null || info.timeline == null) throw new RenderError("This template has no timeline.");
        if (info.slots.size() != picks.size()) {
            throw new RenderError("The template changed: it now has " + info.slots.size()
                    + " replaceable clips, not " + picks.size() + ". Reopen it.");
        }

        File directory = new File(workRoot, WORK_FOLDER_PREFIX + UUID.randomUUID());
        File clipsDir = new File(directory, "Clips");
        File fontsDir = new File(directory, FONTS_DIRECTORY);
        if (!clipsDir.mkdirs() || !fontsDir.mkdirs()) {
            throw new RenderError("The working folder can't be created.");
        }

        try {
            Timeline timeline = info.timeline;

            // 2. resources
            fetcher.fetch(TemplateResources.neededNames(template, timeline), clipsDir, fontsDir, log);

            // 3. the user's media into the replaceable clips
            final int canvasW = settings.videoWidth, canvasH = settings.videoHeight;
            java.util.Map<String, File> placed = new java.util.HashMap<>();
            java.util.Map<String, MediaFacts> facts = new java.util.HashMap<>();
            for (int i = 0; i < info.slots.size(); i++) {
                TemplateTimelineInfo.Slot slot = info.slots.get(i);
                SlotPick pick = picks.get(i);
                File source = pick == null || pick.path == null ? null : new File(pick.path);
                if (source == null || !source.isFile()) throw new RenderError("Clip " + (i + 1) + " is empty.");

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
                        throw new RenderError("Clip " + (i + 1) + " couldn't be copied: " + e.getMessage());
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
                clip.setType(pick.isVideo ? ClipType.VIDEO : ClipType.IMAGE);
                clip.setClipName(name);
                TemplateRetarget.retarget(clip, media.width, media.height, canvasW, canvasH, settings.isStretchToFull());

                if (pick.isVideo) {
                    TemplateRetarget.fitVideo(clip, media.duration, media.hasAudio, slot.duration, pick.startTrim, pick.endTrim);
                    if (pick.shortFix != null && clip.duration < slot.duration - 0.05) {
                        applyShortFix(timeline, clip, pick.shortFix, slot.duration, destination, clipsDir, i + 1, log);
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
            return new Prepared(project, timeline, directory);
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
                              File videoFile, File clipsDir, int number, Consumer<String> log) {
        final float slot = (float) slotDuration;
        final float source = Math.max(0.05f, clip.originalDuration - clip.startClipTrim - clip.endClipTrim);   // source seconds the clip plays
        final float length = clip.duration;
        com.vanvatcorporation.doubleclips.data.editing.Track track = null;
        for (com.vanvatcorporation.doubleclips.data.editing.Track t : timeline.tracks) if (t.clips.contains(clip)) { track = t; break; }

        switch (fix) {
            case STRETCH: {
                float speed = Math.max((float) com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap.MIN_SPEED, source / slot);
                clip.videoProperties.valueSpeed = speed;
                clip.setDuration(Math.min(slot, Math.max(TemplateRetarget.MIN_LENGTH, clip.fittedDuration())));
                log.accept(String.format(Locale.ROOT, "Clip %d stretched to %.1fs (speed %.2fx).", number, clip.duration, speed));
                break;
            }
            case LOOP: {
                if (track == null || length <= 0.05f) return;
                int at = track.clips.indexOf(clip);
                float filled = length;
                int copies = 0;
                while (filled < slot - 0.02f && copies < 200) {
                    Clip copy = new Clip(clip);
                    copy.startTime = clip.startTime + filled;
                    float remaining = slot - filled;
                    if (remaining < length) {
                        // the last copy plays only the first part of the source
                        double playSource = clip.timeMap().sourceOffset(remaining);
                        float span = (float) Math.max(TemplateRetarget.MIN_LENGTH, Math.min(source, playSource));
                        copy.endClipTrim = Math.max(0f, copy.originalDuration - copy.startClipTrim - span);
                        copy.setDuration(Math.max(TemplateRetarget.MIN_LENGTH, Math.min(remaining, copy.fittedDuration())));
                    }
                    track.clips.add(at + 1 + copies, copy);
                    filled += copy.duration;
                    copies++;
                }
                log.accept("Clip " + number + " repeated " + copies + " more time(s) to fill " + String.format(Locale.ROOT, "%.1fs.", slot));
                break;
            }
            case FREEZE: {
                if (track == null) return;
                // The last picture the clip shows: a frame before the end of what it plays.
                double lastSecond = Math.max(0, clip.originalDuration - clip.endClipTrim - 0.05);
                File still = new File(clipsDir, "template-freeze-" + number + ".png");
                boolean ok;
                try { ok = frameGrabber.grab(videoFile, lastSecond, still); } catch (RuntimeException e) { ok = false; }
                if (!ok) { log.accept("Clip " + number + ": the last picture couldn't be read, the clip ends early."); return; }
                Clip hold = new Clip(clip);
                hold.setType(ClipType.IMAGE);
                hold.setClipName(still.getName());
                hold.startTime = clip.startTime + length;
                hold.videoProperties.valueSpeed = 1f;
                TemplateRetarget.fitImage(hold, slot - length);
                int at = track.clips.indexOf(clip);
                track.clips.add(at + 1, hold);
                log.accept(String.format(Locale.ROOT, "Clip %d holds its last picture for %.1fs.", number, slot - length));
                break;
            }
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
