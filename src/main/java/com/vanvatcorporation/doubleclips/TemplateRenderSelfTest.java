package com.vanvatcorporation.doubleclips;

import com.sun.net.httpserver.HttpServer;
import com.vanvatcorporation.doubleclips.data.TemplateData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.EasingType;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Checks for "Use template" through OpenGL, no JavaFX / ffmpeg / network of the app needed:
 * {@code java com.vanvatcorporation.doubleclips.TemplateRenderSelfTest} (exit code 1 when a check fails).
 * Covers TemplateRetarget and FrameFill (the frame stays, the picture is cut; trims, speed), TemplateResources (names, cache, download) and the
 * TemplateRenderer.prepare core (with a fake probe and fetcher).
 */
public class TemplateRenderSelfTest {
    private static int failures = 0;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : "  " + detail));
        if (!ok) failures++;
    }

    private static boolean near(double a, double b, double eps) { return Math.abs(a - b) <= eps; }

    private static Clip clip(String name, float start, float dur, ClipType type, boolean locked, int w, int h) {
        Clip c = new Clip(name, start, dur, 0, type, false, 0, 0);
        c.isLockedForTemplate = locked;
        c.width = w;
        c.height = h;
        return c;
    }

    private static Track track(int index, Clip... clips) {
        Track t = new Track();
        t.timelineIndex = index;
        for (Clip c : clips) t.clips.add(c);
        return t;
    }

    private static VideoProperties look(float posX, float posY, float rotDeg, float sx, float sy, float pvx, float pvy) {
        VideoProperties p = new VideoProperties();
        p.valuePosX = posX; p.valuePosY = posY; p.valueRot = rotDeg;
        p.valueScaleX = sx; p.valueScaleY = sy; p.valuePivotX = pvx; p.valuePivotY = pvy;
        return p;
    }

    private static void set(Object target, String field, Object value) throws Exception {
        java.lang.reflect.Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static TemplateData template(String id, long timestamp, String contentLink, String... extra) throws Exception {
        TemplateData t = new TemplateData();
        set(t, "templateId", id);
        set(t, "templateTimestamp", timestamp);
        set(t, "templateContentLink", contentLink);
        set(t, "templateTitle", "My template");
        set(t, "additionalResourceName", extra);
        return t;
    }

    public static void main(String[] args) throws Exception {
        retargetChecks();
        trimChecks();
        resourceChecks();
        prepareChecks();
        shortFixChecks();
        clipSettingChecks();
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ======================================================================================== retarget

    private static void retargetChecks() {
        // ---- the frame stays, the picture is cut to it
        Clip a = clip("a.mp4", 0, 4, ClipType.VIDEO, false, 1080, 1920);
        a.videoProperties = look(100, -50, 0, 1, 1, 0, 0);
        a.keyframes.keyframes.add(new Keyframe(0f, look(50, 20, 0, 1, 1, 0.5f, 0.5f), EasingType.LINEAR));
        TemplateRetarget.retarget(a, 1920, 1080, false);
        check("frame: the template's size, place and keyframes stay", a.width == 1080 && a.height == 1920 && a.videoProperties.valuePosX == 100
                && a.videoProperties.valuePosY == -50 && a.keyframes.keyframes.get(0).value.valuePosX == 50, a.width + "x" + a.height);
        float[] w = CropBox.of(FrameFill.pictureAspect(a), 1, FrameFill.of(a), 1, 1, 0, 0, 0).window();
        check("frame: a landscape picture in a portrait frame is cut left and right, in the middle",
                near(1 / w[0], (1920.0 / 1080) / (1080.0 / 1920), 1e-4) && w[3] == 1f && w[4] == 0f && w[5] == 0f, java.util.Arrays.toString(w));
        w = CropBox.of(FrameFill.pictureAspect(a), 1, FrameFill.of(a), 2, 1, 0, 1, -1).window();
        check("frame: the clip's own zoom and pan work on top and stop at the picture's edges",
                near(0.5 + w[4] + 0.5 * w[0], 1, 1e-5) && near(0.5 + w[5] - 0.5 * w[3], 0, 1e-5) && near(w[3], 0.5, 1e-6), java.util.Arrays.toString(w));
        Clip copy = new Clip(a);
        check("frame: a copy (split, duplicate) keeps the cut", copy.mediaWidth == 1920 && copy.mediaHeight == 1080, "");
        ProjectLibrary.repoint(a, "new.png", new ProjectLibrary.Probe(ProjectLibrary.Kind.IMAGE, 0, 500, 700, false));
        check("frame: a later replacement is cut to it too", a.width == 1080 && a.height == 1920 && a.mediaWidth == 500 && a.mediaHeight == 700, a.width + "x" + a.height);

        Clip same = clip("s.mp4", 0, 4, ClipType.VIDEO, false, 1920, 1080);
        TemplateRetarget.retarget(same, 3840, 2160, false);
        w = FrameFill.of(same);
        check("same aspect ratio: nothing is cut", same.width == 1920 && w[0] == 1f && w[1] == 1f, java.util.Arrays.toString(w));

        // ---- stretch-to-fit and unknown sizes
        Clip st = clip("st.mp4", 0, 4, ClipType.VIDEO, false, 1080, 1920);
        TemplateRetarget.retarget(st, 1920, 1080, true);
        check("stretch-to-fit: the size changes, nothing is cut", st.width == 1920 && st.height == 1080 && st.mediaWidth == 0, "");
        Clip unk = clip("u.mp4", 0, 4, ClipType.VIDEO, false, 640, 360);
        TemplateRetarget.retarget(unk, 0, 0, false);
        check("media of unknown size: nothing changes", unk.width == 640 && unk.height == 360 && unk.mediaWidth == 0, "");
        Clip noBox = clip("n.mp4", 0, 4, ClipType.VIDEO, false, 0, 0);
        TemplateRetarget.retarget(noBox, 1280, 720, false);
        check("a template clip without a stored size takes the media's", noBox.width == 1280 && noBox.height == 720 && noBox.mediaWidth == 0, "");

        // ---- the box itself: identity, and a 90 degree turn about the pivot
        double[] q = TemplateRetarget.quad(100, 50, look(10, 20, 0, 1, 1, 0, 0));
        check("box: with no scale / rotation the corners are the unscaled rectangle at PosX, PosY",
                near(q[0], 10, 1e-9) && near(q[1], 20, 1e-9) && near(q[2], 110, 1e-9) && near(q[5], 70, 1e-9), java.util.Arrays.toString(q));
        double[] r = TemplateRetarget.quad(100, 100, look(0, 0, 90, 1, 1, 0.5f, 0.5f));
        check("box: 90 degrees about the middle maps TL to TR", near(r[0], 100, 1e-6) && near(r[1], 0, 1e-6), java.util.Arrays.toString(r));
        Clip text = clip("t", 0, 1, ClipType.TEXT, false, 10, 10);
        check("box: only video / image clips have one", TemplateRetarget.quad(text, new VideoProperties(), 1920, 1080, false) == null, "");
    }

    // ======================================================================================== trims

    private static Clip slotClip(ClipType type, float dur) {
        return clip("old.mp4", 0, dur, type, false, 1920, 1080);
    }

    private static void trimChecks() {
        Clip c = slotClip(ClipType.VIDEO, 4);
        TemplateRetarget.fitVideo(c, 10, true, 4, 0, 0);
        check("video longer than the slot: capped at the slot, the rest trimmed off the end",
                near(c.duration, 4, 1e-4) && c.startClipTrim == 0 && near(c.endClipTrim, 6, 1e-4) && c.originalDuration == 10, c.duration + " end " + c.endClipTrim);
        check("video with sound: volume 1", c.isClipHasAudio && c.videoProperties.valueVolume == 1f, "");

        c = slotClip(ClipType.VIDEO, 4);
        TemplateRetarget.fitVideo(c, 10, false, 4, 3, 0);
        check("start trim kept, then capped at the slot", near(c.duration, 4, 1e-4) && c.startClipTrim == 3 && near(c.endClipTrim, 3, 1e-4), c.duration + " " + c.startClipTrim + " " + c.endClipTrim);
        check("video without sound: muted", !c.isClipHasAudio && c.videoProperties.valueVolume == 0f, "");

        c = slotClip(ClipType.VIDEO, 4);
        TemplateRetarget.fitVideo(c, 10, true, 4, 2, 5);
        check("both trims chosen (3 s wanted): plays 3 s", near(c.duration, 3, 1e-4) && c.startClipTrim == 2 && near(c.endClipTrim, 5, 1e-4), c.duration + " " + c.endClipTrim);

        c = slotClip(ClipType.VIDEO, 4);
        TemplateRetarget.fitVideo(c, 2, true, 4, 0, 0);
        check("video shorter than the slot simply ends early", near(c.duration, 2, 1e-4) && c.endClipTrim == 0, String.valueOf(c.duration));

        c = slotClip(ClipType.VIDEO, 4);
        TemplateRetarget.fitVideo(c, 10, true, 4, 99, 0);
        check("a start trim past the end is pulled back so something plays", c.startClipTrim <= 9.95f + 1e-4 && c.duration >= TemplateRetarget.MIN_LENGTH - 1e-6, c.startClipTrim + " " + c.duration);

        c = slotClip(ClipType.VIDEO, 4);
        c.videoProperties.valueSpeed = 2f;
        TemplateRetarget.fitVideo(c, 10, true, 4, 0, 0);
        check("speed 2: a 4 s slot holds 8 s of the source", near(c.duration, 4, 1e-3) && near(c.endClipTrim, 2, 0.02), c.duration + " end " + c.endClipTrim);

        c = slotClip(ClipType.VIDEO, 4);
        c.videoProperties.valueSpeed = 2f;
        TemplateRetarget.fitVideo(c, 3, true, 4, 0, 0);
        check("speed 2, a 3 s video: plays 1.5 s", near(c.duration, 1.5, 1e-3) && c.endClipTrim == 0, String.valueOf(c.duration));

        c = slotClip(ClipType.IMAGE, 2.5f);
        TemplateRetarget.fitImage(c, 2.5);
        check("a still lasts the slot, no sound, no trims",
                c.duration == 2.5f && c.originalDuration == 2.5f && c.startClipTrim == 0 && c.endClipTrim == 0 && !c.isClipHasAudio && c.videoProperties.valueVolume == 0f, "");
    }

    // ======================================================================================== resources

    private static void resourceChecks() throws Exception {
        TemplateData t = template("tpl-1", 111L, "http://x/", "a.png", "sub/b.mp3", " ../c.ttf", "..", "", "a.png");
        Clip lockedVideo = clip("lock.mp4", 0, 5, ClipType.VIDEO, true, 100, 100);
        Clip audio = clip("song.mp3", 0, 5, ClipType.AUDIO, false, 0, 0);
        Clip yours = clip("mine.mp4", 0, 5, ClipType.VIDEO, false, 100, 100);
        Clip text = clip("t", 0, 5, ClipType.TEXT, false, 0, 0);
        text.textStyle = new com.vanvatcorporation.doubleclips.data.editing.TextStyleData();
        text.textStyle.fontFile = "Fonts/Pacifico.ttf";
        Timeline tl = new Timeline();
        tl.tracks.add(track(0, lockedVideo, yours));
        tl.tracks.add(track(1, audio, text));
        List<String> names = TemplateResources.neededNames(t, tl);
        check("resources: extras first, then locked / audio / font names; sanitised, no repeats, the replaceable clip left out",
                names.equals(Arrays.asList("a.png", "b.mp3", "c.ttf", "lock.mp4", "song.mp3", "Pacifico.ttf")), names.toString());
        check("resources: fonts go to Fonts/, the rest to Clips/", TemplateResources.isFont("X.OTF") && !TemplateResources.isFont("a.png") && !TemplateResources.isFont("ttf"), "");
        check("resources: cache folder per template + timestamp, safe name",
                TemplateResources.cacheFolder(new File("/c"), template("a/b c", 5L, "")).getName().equals("a_b_c-5"), TemplateResources.cacheFolder(new File("/c"), template("a/b c", 5L, "")).getName());
        check("resources: names are encoded as one path segment", TemplateResources.encode("my file (1).png").equals("my%20file%20%281%29.png"), TemplateResources.encode("my file (1).png"));

        // ---- download against a real local server
        AtomicInteger hits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/content/", ex -> {
            hits.incrementAndGet();
            String p = ex.getRequestURI().getPath();
            byte[] body = p.endsWith("a.png") ? "PNGDATA".getBytes() : p.endsWith("f.ttf") ? "FONTDATA".getBytes() : null;
            if (body == null) { ex.sendResponseHeaders(404, -1); ex.close(); return; }
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/content/";
            File root = Files.createTempDirectory("res").toFile();
            File cache = new File(root, "cache"), clips = new File(root, "Clips"), fonts = new File(root, "Fonts");
            clips.mkdirs(); fonts.mkdirs();
            TemplateData td = template("tpl-9", 1L, base);
            List<String> log = new ArrayList<>();
            TemplateResources.fetch(Arrays.asList("a.png", "f.ttf"), td, cache, clips, fonts, log::add);
            check("download: files land in Clips/ and Fonts/ with their content",
                    new String(Files.readAllBytes(new File(clips, "a.png").toPath())).equals("PNGDATA")
                            && new String(Files.readAllBytes(new File(fonts, "f.ttf").toPath())).equals("FONTDATA"), "");
            check("download: progress is logged", log.size() == 2 && log.get(0).startsWith("Downloading a.png (1/2)"), log.toString());
            int firstHits = hits.get();
            new File(clips, "a.png").delete();
            TemplateResources.fetch(Arrays.asList("a.png", "f.ttf"), td, cache, clips, fonts, s -> { });
            check("download: the second time comes from the cache (no request) and is copied again", hits.get() == firstHits && new File(clips, "a.png").isFile(), "hits " + hits.get());
            TemplateResources.fetch(Arrays.asList("a.png"), template("tpl-9", 2L, base), cache, clips, fonts, s -> { });
            check("download: a newer template version is fetched again", hits.get() == firstHits + 1, "hits " + hits.get());
            try {
                TemplateResources.fetch(Arrays.asList("a.png", "missing.bin", "gone.bin"), td, cache, clips, fonts, s -> { });
                check("download: a missing file fails", false, "");
            } catch (TemplateRenderer.RenderError e) {
                check("download: every failure is named together, with its status",
                        e.getMessage().equals("The template's files couldn't be downloaded: missing.bin (404), gone.bin (404)"), e.getMessage());
            }
            check("download: no half-written file is left in the cache", new File(cache, "tpl-9-1").list((d, n) -> n.endsWith(".part")).length == 0, "");
            try {
                TemplateResources.fetch(Arrays.asList("a.png"), template("tpl-x", 1L, ""), cache, clips, fonts, s -> { });
                check("download: no content link fails", false, "");
            } catch (TemplateRenderer.RenderError e) {
                check("download: no content link = the file is reported as not downloadable", e.getMessage().contains("a.png"), e.getMessage());
            }
        } finally {
            server.stop(0);
        }
    }

    // ======================================================================================== prepare

    private static String[] workFolders(File root) {
        String[] n = root.list((d, name) -> name.startsWith(TemplateRenderer.WORK_FOLDER_PREFIX));
        return n == null ? new String[0] : n;
    }

    private static TemplateTimelineInfo sampleInfo() {
        Clip slot1 = clip("a.mp4", 0, 4, ClipType.VIDEO, false, 1080, 1920);
        Clip slot2 = clip("p.png", 4, 2, ClipType.IMAGE, false, 500, 500);
        Clip locked = clip("lock.png", 0, 6, ClipType.IMAGE, true, 100, 100);
        Clip audio = clip("song.mp3", 0, 6, ClipType.AUDIO, false, 0, 0);
        Timeline tl = new Timeline();
        tl.tracks.add(track(0, slot1, locked));
        tl.tracks.add(track(1, slot2));
        tl.tracks.add(track(2, audio));
        return TemplateTimelineInfo.make(tl);
    }

    private static TemplateRenderer.Probe fakeProbe() {
        return f -> f.getName().endsWith(".mp4") ? new TemplateRenderer.MediaFacts(1920, 1080, 10, true) : new TemplateRenderer.MediaFacts(800, 800, 0, false);
    }

    /** A video of 1.5 s in a 4 s slot, once per way of filling the rest. */
    private static void shortFixChecks() throws Exception {
        File root = Files.createTempDirectory("work").toFile();
        File in = Files.createTempDirectory("in").toFile();
        File userVideo = new File(in, "short.mp4"); Files.write(userVideo.toPath(), new byte[]{1, 2, 3});
        File userPhoto = new File(in, "me.png"); Files.write(userPhoto.toPath(), new byte[]{4, 5});
        VideoSettings settings = new VideoSettings(1080, 1920, 30, 18, Integer.MAX_VALUE, "medium", "zerolatency");
        TemplateRenderer.ResourceFetcher fetcher = (names, clips, fonts, l) -> { };
        TemplateRenderer.FrameGrabber saved = TemplateRenderer.frameGrabber;
        TemplateRenderer.frameGrabber = (video, seconds, out) -> {
            try { Files.write(out.toPath(), new byte[]{9}); return true; } catch (IOException e) { return false; }
        };
        try {
            for (TemplateUseModel.ShortFix fix : TemplateUseModel.ShortFix.values()) {
                TemplateTimelineInfo info = sampleInfo();
                List<TemplateRenderer.SlotPick> picks = Arrays.asList(
                        new TemplateRenderer.SlotPick(userVideo.getPath(), true, 0, 1.5, fix),
                        new TemplateRenderer.SlotPick(userPhoto.getPath(), false, 0, 0));
                TemplateRenderer.Prepared p = TemplateRenderer.prepare(info, template("t1", 1L, ""), picks, settings, fetcher, fakeProbe(), root, s -> { });
                Track track = p.timeline.tracks.get(0);
                if (fix == TemplateUseModel.ShortFix.STRETCH) {
                    Clip c = info.slots.get(0).clip;
                    check("short/stretch: the clip lasts the whole slot, slowed down", near(c.duration, 4, 1e-3) && near(c.videoProperties.valueSpeed, 0.375, 1e-3), c.duration + " @" + c.videoProperties.valueSpeed);
                } else if (fix == TemplateUseModel.ShortFix.LOOP) {
                    List<Clip> videos = new ArrayList<>();
                    for (Clip c : track.clips) if (c.type == ClipType.VIDEO) videos.add(c);
                    check("short/loop: three pieces 1.5 + 1.5 + 1.0 s one after the other",
                            videos.size() == 3 && near(videos.get(1).startTime, 1.5, 1e-3) && near(videos.get(2).startTime, 3.0, 1e-3)
                                    && near(videos.get(2).duration, 1.0, 1e-3), videos.size() + " pieces");
                } else {
                    Clip hold = null;
                    for (Clip c : track.clips) if (c.getClipName().startsWith("template-freeze-")) hold = c;
                    check("short/freeze: a still of the last picture follows for the missing 2.5 s",
                            hold != null && hold.type == ClipType.IMAGE && near(hold.startTime, 1.5, 1e-3) && near(hold.duration, 2.5, 1e-3)
                                    && new File(p.directory, "Clips/" + hold.getClipName()).isFile(), hold == null ? "none" : hold.getClipName());
                }
                TemplateRenderer.cleanup(p.directory);
            }
            // a video that is long enough is left alone whatever the answer
            TemplateTimelineInfo info = sampleInfo();
            TemplateRenderer.Prepared p = TemplateRenderer.prepare(info, template("t1", 1L, ""), Arrays.asList(
                    new TemplateRenderer.SlotPick(userVideo.getPath(), true, 0, 0, TemplateUseModel.ShortFix.LOOP),
                    new TemplateRenderer.SlotPick(userPhoto.getPath(), false, 0, 0)), settings, fetcher, fakeProbe(), root, s -> { });
            check("short: a long enough video gets no extra pieces", p.timeline.tracks.get(0).clips.size() == 2, String.valueOf(p.timeline.tracks.get(0).clips.size()));
            TemplateRenderer.cleanup(p.directory);
        } finally {
            TemplateRenderer.frameGrabber = saved;
        }
    }

    /** The clip's own settings on a video too short for its slot: played backwards, moving, with a speed curve, muted by the maker. */
    private static void clipSettingChecks() throws Exception {
        File root = Files.createTempDirectory("work").toFile();
        File in = Files.createTempDirectory("in").toFile();
        File userVideo = new File(in, "short.mp4"); Files.write(userVideo.toPath(), new byte[]{1, 2, 3});
        File userPhoto = new File(in, "me.png"); Files.write(userPhoto.toPath(), new byte[]{4, 5});
        VideoSettings settings = new VideoSettings(1080, 1920, 30, 18, Integer.MAX_VALUE, "medium", "zerolatency");
        TemplateRenderer.FrameGrabber saved = TemplateRenderer.frameGrabber;
        double[] grabbed = {-1};
        TemplateRenderer.frameGrabber = (video, seconds, out) -> {
            grabbed[0] = seconds;
            try { Files.write(out.toPath(), new byte[]{9}); return true; } catch (IOException e) { return false; }
        };
        try {
            for (TemplateUseModel.ShortFix fix : TemplateUseModel.ShortFix.values()) {
                TemplateTimelineInfo info = sampleInfo();
                Clip c = info.slots.get(0).clip;
                c.isReverse = true;
                c.reversedCopy = "a.mp4.reversed.mp4";
                c.isClipHasAudio = true;
                c.videoProperties.valueVolume = 0f;
                c.inAnimation = new com.vanvatcorporation.doubleclips.data.editing.AnimationClip("fade", 0.5f);
                c.outAnimation = new com.vanvatcorporation.doubleclips.data.editing.AnimationClip("fade", 0.5f);
                // moves 0 -> 400 over the slot's 4 s; for STRETCH the speed is a curve as well
                com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType x = com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType.PosX;
                com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType speed = com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType.Speed;
                boolean curve = fix == TemplateUseModel.ShortFix.STRETCH;
                for (int i = 0; i < 2; i++) {
                    com.vanvatcorporation.doubleclips.data.editing.VideoProperties v = new com.vanvatcorporation.doubleclips.data.editing.VideoProperties(c.videoProperties);
                    v.setValue(i * 400f, x);
                    v.setValue(1f + i, speed);
                    com.vanvatcorporation.doubleclips.data.editing.Keyframe k = new com.vanvatcorporation.doubleclips.data.editing.Keyframe(
                            i * 4f, v, com.vanvatcorporation.doubleclips.data.editing.EasingType.LINEAR);
                    k.channels = new ArrayList<>(curve ? Arrays.asList(x.channelName(), speed.channelName()) : Arrays.asList(x.channelName()));
                    c.keyframes.keyframes.add(k);
                }
                TemplateRenderer.Prepared p = TemplateRenderer.prepare(info, template("t1", 1L, ""), Arrays.asList(
                        new TemplateRenderer.SlotPick(userVideo.getPath(), true, 2, 3.5, fix),
                        new TemplateRenderer.SlotPick(userPhoto.getPath(), false, 0, 0)), settings, (n, cl, f, l) -> { }, fakeProbe(), root, s -> { });
                List<Clip> pieces = new ArrayList<>();
                for (Clip q : p.timeline.tracks.get(0).clips) if (q.getClipName().startsWith("template-")) pieces.add(q);
                Clip end = pieces.get(pieces.size() - 1);
                check("settings/" + fix + ": reverse stays on, the maker's reversed file is forgotten, muted stays muted",
                        c.isReverse && c.reversedCopy == null && c.isClipHasAudio && c.videoProperties.valueVolume == 0f, "");
                check("settings/" + fix + ": the pieces fill the slot", near(end.startTime + end.duration, 4, 2e-2), String.valueOf(end.startTime + end.duration));
                boolean moves = true;
                String path = "";
                for (Clip q : pieces) for (float t = 0.05f; t < q.duration; t += 0.2f) {
                    float at = q.startTime + t, got = q.keyframes.resolve(q, at).getValue(x);
                    path += Math.round(got) + " ";
                    if (Math.abs(got - at * 100) > 3) moves = false;
                }
                check("settings/" + fix + ": the movement goes on across the pieces", moves, path);
                check("settings/" + fix + ": in animation at the start only, out animation at the end only", c.inAnimation.type.equals("fade") && end.outAnimation.type.equals("fade")
                        && (end == c || c.outAnimation.type.equals("none") && end.inAnimation.type.equals("none")), "");
                if (fix == TemplateUseModel.ShortFix.LOOP) {
                    check("settings/LOOP: the last, shorter copy of a reversed clip starts at the same footage as the others",
                            near(end.endClipTrim, c.endClipTrim, 1e-3) && near(end.startClipTrim, 2.5, 1e-2), end.startClipTrim + " .. " + end.endClipTrim);
                } else if (fix == TemplateUseModel.ShortFix.FREEZE) {
                    check("settings/FREEZE: a reversed clip holds the start of its footage, as a plain picture", near(grabbed[0], 2, 1e-3) && !end.isReverse, String.valueOf(grabbed[0]));
                } else {
                    check("settings/STRETCH: a speed curve keeps its shape (twice as fast at the end) and plays exactly the footage",
                            near(c.timeMap().sourceOffset(4), 1.5, 2e-2) && near(c.keyframes.resolve(c, 4).getValue(speed) / c.keyframes.resolve(c, 0).getValue(speed), 2, 1e-2),
                            c.timeMap().sourceOffset(4) + " of the footage");
                }
                TemplateRenderer.cleanup(p.directory);
            }
        } finally {
            TemplateRenderer.frameGrabber = saved;
        }
    }

    private static void prepareChecks() throws Exception {
        File root = Files.createTempDirectory("work").toFile();
        File in = Files.createTempDirectory("in").toFile();
        File userVideo = new File(in, "holiday.MP4"); Files.write(userVideo.toPath(), new byte[]{1, 2, 3});
        File userPhoto = new File(in, "me.png"); Files.write(userPhoto.toPath(), new byte[]{4, 5});
        VideoSettings settings = new VideoSettings(1080, 1920, 30, 18, Integer.MAX_VALUE, "medium", "zerolatency");
        List<String> fetched = new ArrayList<>();
        List<String> log = new ArrayList<>();
        TemplateRenderer.ResourceFetcher fetcher = (names, clips, fonts, l) -> {
            fetched.addAll(names);
            check("prepare: the fetcher gets the working folder's Clips/ and Fonts/", clips.getName().equals("Clips") && fonts.getName().equals("Fonts") && clips.isDirectory() && fonts.isDirectory(), "");
        };
        TemplateTimelineInfo info = sampleInfo();
        TemplateRenderer.Prepared p = TemplateRenderer.prepare(info, template("t1", 1L, "http://x/"), Arrays.asList(
                new TemplateRenderer.SlotPick(userVideo.getPath(), true, 0, 0),
                new TemplateRenderer.SlotPick(userPhoto.getPath(), false, 0, 0)), settings, fetcher, fakeProbe(), root, log::add);

        check("prepare: the resources asked for are the locked clip and the audio", fetched.equals(Arrays.asList("lock.png", "song.mp3")), fetched.toString());
        check("prepare: the working folder is under the given root and named with the prefix", p.directory.getParentFile().equals(root) && p.directory.getName().startsWith(TemplateRenderer.WORK_FOLDER_PREFIX), p.directory.getName());
        check("prepare: the user's files are copied in as template-slot-N.ext (extension lower-cased)",
                new File(p.directory, "Clips/template-slot-1.mp4").isFile() && new File(p.directory, "Clips/template-slot-2.png").isFile(), "");
        Clip c1 = info.slots.get(0).clip, c2 = info.slots.get(1).clip;
        check("prepare: slot 1 is now the video: name, type, the template's frame, length",
                c1.getClipName().equals("template-slot-1.mp4") && c1.type == ClipType.VIDEO && c1.mediaWidth == 1920 && c1.mediaHeight == 1080
                        && near(c1.duration, 4, 1e-4) && c1.originalDuration == 10 && c1.videoProperties.valueVolume == 1f, c1.getClipName() + " " + c1.width + "x" + c1.height + " " + c1.duration);
        check("prepare: slot 2 is the photo, lasting its slot", c2.getClipName().equals("template-slot-2.png") && c2.type == ClipType.IMAGE
                && c2.width == 500 && c2.height == 500 && c2.duration == 2f, c2.width + "x" + c2.height + " " + c2.duration);
        check("prepare: the timeline's duration is recomputed", near(p.timeline.duration, 6, 1e-4), String.valueOf(p.timeline.duration));
        check("prepare: the project record points at the folder, titled like the template", p.project.getProjectPath().equals(p.directory.getPath()) && p.project.getProjectTitle().equals("My template"), p.project.getProjectTitle());
        check("prepare: it logs each placed clip", log.stream().anyMatch(s -> s.startsWith("Clip 1 placed: video, 4.0s of 4.0s")) && log.stream().anyMatch(s -> s.startsWith("Clip 2 placed: image")), log.toString());

        // ---- cleanup only touches its own folders
        File other = new File(root, "keep-me"); other.mkdirs();
        TemplateRenderer.cleanup(other);
        check("cleanup: a folder that is not a render folder is left alone", other.isDirectory(), "");
        TemplateRenderer.cleanup(p.directory);
        check("cleanup: a render folder is removed with everything in it", !p.directory.exists(), "");

        // ---- errors leave nothing behind
        try {
            TemplateRenderer.prepare(sampleInfo(), template("t1", 1L, ""), Arrays.asList(new TemplateRenderer.SlotPick(userVideo.getPath(), true, 0, 0)), settings, fetcher, fakeProbe(), root, log::add);
            check("prepare: wrong number of picks is refused", false, "");
        } catch (TemplateRenderer.RenderError e) {
            check("prepare: wrong number of picks -> 'The template changed', no folder made", e.getMessage().startsWith("The template changed: it now has 2 replaceable clips, not 1.") && workFolders(root).length == 0, e.getMessage());
        }
        try {
            TemplateRenderer.prepare(sampleInfo(), template("t1", 1L, ""), Arrays.asList(
                    new TemplateRenderer.SlotPick(userVideo.getPath(), true, 0, 0),
                    new TemplateRenderer.SlotPick(new File(in, "gone.png").getPath(), false, 0, 0)), settings, fetcher, fakeProbe(), root, log::add);
            check("prepare: an empty slot is refused", false, "");
        } catch (TemplateRenderer.RenderError e) {
            check("prepare: a missing file -> 'Clip 2 is empty.' and the folder is removed", e.getMessage().equals("Clip 2 is empty.") && workFolders(root).length == 0, e.getMessage());
        }
        try {
            TemplateRenderer.prepare(sampleInfo(), template("t1", 1L, ""), Arrays.asList(
                    new TemplateRenderer.SlotPick(userVideo.getPath(), true, 0, 0),
                    new TemplateRenderer.SlotPick(userPhoto.getPath(), false, 0, 0)), settings,
                    (names, clips, fonts, l) -> { throw new TemplateRenderer.RenderError("The template's files couldn't be downloaded: lock.png (404)"); },
                    fakeProbe(), root, log::add);
            check("prepare: a download failure is passed on", false, "");
        } catch (TemplateRenderer.RenderError e) {
            check("prepare: a download failure is passed on and the folder is removed", e.getMessage().contains("lock.png (404)") && workFolders(root).length == 0, e.getMessage());
        }
        try {
            TemplateRenderer.prepare(TemplateTimelineInfo.legacy(0, 0, 0), template("t1", 1L, ""), new ArrayList<>(), settings, fetcher, fakeProbe(), root, log::add);
            check("prepare: no timeline is refused", false, "");
        } catch (TemplateRenderer.RenderError e) {
            check("prepare: a template without a timeline is refused", e.getMessage().equals("This template has no timeline."), e.getMessage());
        } catch (RuntimeException e) {
            check("prepare: a template without a timeline is refused", false, e.toString());
        }
    }
}
