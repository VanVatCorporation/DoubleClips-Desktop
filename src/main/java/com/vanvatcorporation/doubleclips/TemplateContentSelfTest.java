package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.TemplateData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.TextStyleData;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The texts and sounds of a template ({@link TemplateContentClips}): {@code java com.vanvatcorporation.doubleclips.TemplateContentSelfTest}. */
public class TemplateContentSelfTest {
    private static int failures = 0;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : "  " + detail));
        if (!ok) failures++;
    }

    private static Clip sound(String name, float start, float duration, float trim, float length) {
        Clip c = new Clip(name, start, duration, 1, ClipType.AUDIO, true, 0, 0);
        c.originalDuration = length;
        c.startClipTrim = trim;
        c.endClipTrim = Math.max(0, length - trim - (float) c.timeMap().sourceOffset(duration));
        return c;
    }

    private static Clip text(String words, float start) {
        Clip c = new Clip("Text", start, 2, 2, ClipType.TEXT, false, 0, 0);
        c.textContent = words;
        c.textStyle = new TextStyleData();
        c.textStyle.colorHex = "#FFCC00";
        return c;
    }

    /** A video slot, one song cut in two (10..14 and 20..25), a locked effect sound, an open and a locked text. */
    private static Timeline timeline() {
        Timeline t = new Timeline();
        for (int i = 0; i < 4; i++) { Track k = new Track(); k.timelineIndex = i; t.tracks.add(k); }
        Clip video = new Clip("v.mp4", 0, 9, 0, ClipType.VIDEO, false, 1080, 1920);
        t.tracks.get(0).clips.add(video);
        Clip a = sound("song.mp3", 0, 4, 10, 60), b = sound("song.mp3", 4, 5, 20, 60), fx = sound("fx.mp3", 1, 1, 0, 1);
        b.audioFadeOut = 1f;
        fx.isLockedForTemplate = true;
        t.tracks.get(1).clips.add(a);
        t.tracks.get(1).clips.add(b);
        t.tracks.get(3).clips.add(fx);
        Clip open = text("Hello", 0), locked = text("Brand", 3);
        open.allowTemplateStyle = true;
        locked.isLockedForTemplate = true;
        t.tracks.get(2).clips.add(open);
        t.tracks.get(2).clips.add(locked);
        return t;
    }

    private static String spans(Track track) {
        StringBuilder b = new StringBuilder();
        for (Clip c : track.clips) b.append(String.format(Locale.ROOT, "%s@%.2f+%.2f[%.2f] ", c.getClipName(), c.startTime, c.duration, c.startClipTrim));
        return b.toString().trim();
    }

    private static void apply(Timeline t, TemplateContent content, String file) {
        List<String> files = new ArrayList<>();
        files.add(file);
        TemplateContentClips.apply(t, content, files, 30);
    }

    public static void main(String[] args) throws Exception {
        Timeline t = timeline();
        TemplateContent c = TemplateContentClips.read(t);
        check("read: unlocked text and sound only, one song is one sound", c.texts.size() == 1 && c.sounds.size() == 1 && c.sounds.get(0).needed() == 15, c.toString());
        String before = spans(t.tracks.get(1));
        apply(t, c, null);
        check("nothing changed: nothing moves", spans(t.tracks.get(1)).equals(before) && t.tracks.get(2).clips.get(0).textContent.equals("Hello"), spans(t.tracks.get(1)));

        c.sounds.get(0).replace("/x/new.mp3", "new.mp3", 100);
        c.sounds.get(0).setWindow(30, 100);
        apply(t, c, "template-sound-1.mp3");
        check("a longer song: both pieces play their own place in it", spans(t.tracks.get(1)).equals("template-sound-1.mp3@0.00+4.00[30.00] template-sound-1.mp3@4.00+5.00[40.00]"), spans(t.tracks.get(1)));

        t = timeline();
        c = TemplateContentClips.read(t);
        c.sounds.get(0).replace("/x/new.mp3", "new.mp3", 3);
        c.sounds.get(0).fix = TemplateContent.SoundFix.LOOP;
        apply(t, c, "n.mp3");
        List<Clip> on = t.tracks.get(1).clips;
        check("a short song, repeated", spans(t.tracks.get(1)).equals("n.mp3@0.00+3.00[0.00] n.mp3@3.00+1.00[0.00] n.mp3@4.00+2.00[1.00] n.mp3@6.00+3.00[0.00]"), spans(t.tracks.get(1)));
        check("the fade-out goes with the end", on.get(2).audioFadeOut == 0 && on.get(3).audioFadeOut == 1, "");
        check("the locked sound is untouched", spans(t.tracks.get(3)).equals("fx.mp3@1.00+1.00[0.00]"), spans(t.tracks.get(3)));

        t = timeline();
        c = TemplateContentClips.read(t);
        c.sounds.get(0).replace("/x/new.mp3", "new.mp3", 3);
        c.sounds.get(0).fix = TemplateContent.SoundFix.SILENCE;
        apply(t, c, "n.mp3");
        check("a short song, then silence", spans(t.tracks.get(1)).equals("n.mp3@0.00+3.00[0.00]"), spans(t.tracks.get(1)));

        t = timeline();                                             // twice as fast: 4 s of timeline play 8 s of the song
        t.tracks.get(1).clips.remove(1);
        Clip fast = t.tracks.get(1).clips.get(0);
        fast.videoProperties.valueSpeed = 2;
        c = TemplateContentClips.read(t);
        c.sounds.get(0).replace("/x/new.mp3", "new.mp3", 6);
        c.sounds.get(0).fix = TemplateContent.SoundFix.LOOP;
        apply(t, c, "n.mp3");
        check("speed: the loop is counted in the song's seconds", spans(t.tracks.get(1)).equals("n.mp3@0.00+3.00[0.00] n.mp3@3.00+1.00[0.00]"), spans(t.tracks.get(1)));

        t = timeline();                                             // backwards: the song's end is heard first
        t.tracks.get(1).clips.remove(1);
        t.tracks.get(1).clips.get(0).isReverse = true;
        c = TemplateContentClips.read(t);
        c.sounds.get(0).replace("/x/new.mp3", "new.mp3", 3);
        c.sounds.get(0).fix = TemplateContent.SoundFix.LOOP;
        apply(t, c, "n.mp3");
        check("reversed: the pieces run backwards", spans(t.tracks.get(1)).equals("n.mp3@0.00+1.00[0.00] n.mp3@1.00+3.00[0.00]"), spans(t.tracks.get(1)));

        t = timeline();
        c = TemplateContentClips.read(t);
        TemplateContent.Text words = c.texts.get(0);
        words.text = "Xin chào";
        words.color = "#FF0000";
        words.fontChanged = true;
        words.font = "Georgia";
        apply(t, c, null);
        Clip changed = t.tracks.get(2).clips.get(0);
        check("text: words, colour and font", changed.textContent.equals("Xin chào") && changed.textStyle.colorHex.equals("#FF0000")
                && changed.textStyle.fontName.equals("Georgia") && changed.textStyle.colorArgb == 0xFFFF0000, "");
        check("text: the locked one stays", t.tracks.get(2).clips.get(1).textContent.equals("Brand"), "");
        t = timeline();
        c = TemplateContentClips.read(t);
        c.texts.get(0).text = " ";
        apply(t, c, null);
        check("text: left empty, it is gone", t.tracks.get(2).clips.size() == 1, "");

        // the renderer: the replacement is copied in, the template's song isn't asked for any more, the locked sound is
        File root = Files.createTempDirectory("content-test").toFile(), mine = new File(root, "mine.mp3"), video = new File(root, "v.mp4");
        Files.write(mine.toPath(), new byte[]{1, 2, 3});
        Files.write(video.toPath(), new byte[]{1});
        TemplateTimelineInfo info = TemplateTimelineInfo.make(timeline());
        c = TemplateContentClips.read(timeline());
        c.sounds.get(0).replace(mine.getPath(), "mine.mp3", 100);
        List<String> asked = new ArrayList<>();
        List<TemplateRenderer.SlotPick> picks = new ArrayList<>();
        picks.add(new TemplateRenderer.SlotPick(video.getPath(), true, 0, 9));
        TemplateRenderer.Prepared p = TemplateRenderer.prepare(info, new TemplateData(), picks, c, new VideoSettings(1080, 1920, 30, 18, 100, "medium", "zerolatency"),
                (names, clips, fonts, log) -> asked.addAll(names), f -> new TemplateRenderer.MediaFacts(1920, 1080, 30, true), root, s -> { });
        check("renderer: only the locked sound is downloaded", asked.toString().equals("[fx.mp3]"), asked.toString());
        check("renderer: the person's sound is in Clips/", new File(p.directory, "Clips/template-sound-1.mp3").length() == 3, "");
        TemplateRenderer.cleanup(p.directory);
        TemplateContent other = new TemplateContent();
        boolean refused = false;
        try { TemplateRenderer.prepare(TemplateTimelineInfo.make(timeline()), new TemplateData(), picks, other, new VideoSettings(1080, 1920, 30, 18, 100, "medium", "zerolatency"), (n, a, b, l) -> { }, f -> null, root, s -> { }); }
        catch (TemplateRenderer.RenderError e) { refused = true; }
        check("renderer: a template that changed in between is refused", refused, "");

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
