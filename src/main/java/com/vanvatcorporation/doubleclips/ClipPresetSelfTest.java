package com.vanvatcorporation.doubleclips;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Checks of {@link ClipPreset} and {@link ClipPresetLibrary}: prints "ok" or fails. Arguments: project folders to try them on; they are
 * only read, and what a preset leaves out of their clips is listed.
 */
public final class ClipPresetSelfTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private static JsonObject o(String json) { return new JsonParser().parse(json).getAsJsonObject(); }

    private static JsonObject key(JsonObject clip, int i) {
        return clip.getAsJsonObject("keyframes").getAsJsonArray("keyframes").get(i).getAsJsonObject().getAsJsonObject("value");
    }
    private static boolean at(JsonObject value, double x, double y) {
        return value.get("valuePosX").getAsDouble() == x && value.get("valuePosY").getAsDouble() == y;
    }

    private static void refused(String text, String what) {
        try { ClipPreset.parse(text); } catch (ClipPreset.PresetException e) { return; }
        throw new AssertionError("accepted: " + what);
    }

    public static void main(String[] args) throws Exception {
        List<ClipPreset.Source> sources = Arrays.asList(
                new ClipPreset.Source(o("{type:VIDEO,uid:a,clipName:'My kid.mp4',startTime:10,duration:4,trackIndex:2,startClipTrim:7,endClipTrim:1,originalDuration:16,width:1920,height:1080,"
                        + "additionalFFmpegCommand:'-y /etc/x',reversedCopy:'r.mp4',audioNormalizeDb:3,futureKey:{a:[1,2]},keyframes:{keyframes:[{time:1.5,frame:45,easing:EASE_IN_SINE}]},"
                        + "endTransition:{startTime:14,trackIndex:2,effect:{style:fade,startTime:14}}}"), 8),
                new ClipPreset.Source(o("{type:VIDEO,uid:b,clipName:'My kid.mp4',startTime:14,duration:400,trackIndex:2,originalDuration:600}"), 400),
                new ClipPreset.Source(o("{type:TEXT,uid:c,clipName:TEXT,textContent:'Hi; \"you\" [x]',startTime:11,duration:2,trackIndex:1,textStyle:{colorHex:'#FFCC00',fontFile:'Fonts/A.ttf'},"
                        + "motionTracking:{target:'My kid.mp4',samples:[1,2]}}"), 2),
                new ClipPreset.Source(o("{type:TEXT,clipName:TEXT,textContent:b,startTime:12,duration:1,trackIndex:1,motionTracking:{target:'Other.mp4'}}"), 1));
        ClipPreset p = ClipPreset.make("  My\nlook ", sources, 1080, 1920, 30, 5);
        String text = p.text();
        check(p.name.equals("My look"), p.name);
        for (String secret : new String[] { "My kid", "Other.mp4", "/etc/x", "r.mp4", "\"uid\"" }) check(!text.contains(secret), "keeps " + secret);
        JsonObject v = p.clips().get(0).getAsJsonObject();
        check(v.get("startTime").getAsDouble() == 0 && v.get("trackIndex").getAsInt() == 1 && v.get("originalDuration").getAsDouble() == 8, "video: " + v);
        check(v.getAsJsonObject("endTransition").get("startTime").getAsDouble() == 4 && v.getAsJsonObject("endTransition").getAsJsonObject("effect").get("startTime").getAsDouble() == 4, "transition");
        check(v.has("futureKey") && v.getAsJsonObject("keyframes").getAsJsonArray("keyframes").size() == 1, "keyframes and unknown keys stay");
        JsonObject t = p.clips().get(2).getAsJsonObject();
        check(t.get("textContent").getAsString().equals("Hi; \"you\" [x]") && t.getAsJsonObject("motionTracking").get("target").getAsString().equals("media-1"), "text: " + t);
        check(!p.clips().get(3).getAsJsonObject().has("motionTracking"), "tracking of a clip that isn't in the preset");
        check(p.media().size() == 1 && p.media().get(0).fileName(p.name).equals("My look - video 1.mp4"), "one file for both clips");
        check(p.mainType().equals("TEXT") && p.wordsColor().equals("#FFCC00") && p.seconds() == 404 && p.fontFiles().contains("A.ttf"), "summary");

        Map<ClipPreset.Media, String> files = new LinkedHashMap<>();
        files.put(p.media().get(0), "New.mp4");
        List<JsonObject> placed = p.place(files);
        check(placed.get(0).get("clipName").getAsString().equals("New.mp4") && placed.get(0).get("endClipTrim").getAsDouble() == 292, "placed: " + placed.get(0));
        check(placed.get(1).get("duration").getAsDouble() == 300 && placed.get(1).get("endClipTrim").getAsDouble() == 0, "longer than the stand-in");
        check(placed.get(2).getAsJsonObject("motionTracking").get("target").getAsString().equals("New.mp4"), "tracking follows");
        check(ClipPreset.parse(text).text().equals(text), "same after reading");

        // a clip starts at 0, 0; a position that is animated keeps its movement
        ClipPreset moved = ClipPreset.make("m", Arrays.asList(new ClipPreset.Source(o("{type:TEXT,clipName:TEXT,textContent:a,startTime:0,duration:3,trackIndex:0,"
                + "videoProperties:{valuePosX:300,valuePosY:-40,valueScaleX:0.7},motionTracking:{target:'',basePosX:300,basePosY:-40},keyframes:{keyframes:["
                + "{time:2,value:{valuePosX:500,valuePosY:-40},channels:[posX]},{time:1,value:{valuePosX:350,valuePosY:-40},channels:[posX,opacity]},"
                + "{time:0,value:{valuePosX:300,valuePosY:-40,valueOpacity:0.5},channels:[opacity]}]}}"), 3),
                new ClipPreset.Source(o("{type:TEXT,clipName:TEXT,textContent:b,startTime:0,duration:3,trackIndex:1,"
                + "keyframes:{keyframes:[{time:0,value:{valuePosX:10,valuePosY:20}},{time:1,value:{valuePosX:-5,valuePosY:20}}]}}"), 3)), 1080, 1920, 30, 5);
        JsonObject m0 = moved.clips().get(0).getAsJsonObject(), place = m0.getAsJsonObject("videoProperties");
        check(at(place, 0, 0) && place.get("valueScaleX").getAsDouble() == 0.7, "still clip at 0, 0: " + place);
        check(at(key(m0, 0), 150, 0) && at(key(m0, 1), 0, 0) && at(key(m0, 2), 0, 0) && key(m0, 2).get("valueOpacity").getAsDouble() == 0.5, "moving clip: " + m0);
        JsonObject m1 = moved.clips().get(1).getAsJsonObject();
        check(at(key(m1, 0), 0, 0) && at(key(m1, 1), -15, 0), "keyframes of everything: " + m1);
        check(ClipPreset.parse(moved.text()).text().equals(moved.text()), "positions stay after reading again");

        // a file from someone else
        refused("nonsense", "nonsense");
        refused("[]", "array");
        refused("{\"format\":\"openeditz-clip-preset\",\"clips\":[]}", "empty");
        refused("{\"format\":\"openeditz-clip-preset\",\"version\":2,\"clips\":[{\"type\":\"TEXT\",\"duration\":1}]}", "newer");
        refused("{\"format\":\"openeditz-clip-preset\",\"clips\":[{\"type\":\"TEXT\",\"duration\":-1}]}", "negative length");
        refused("{\"format\":\"openeditz-clip-preset\",\"clips\":[{\"type\":\"TEXT\",\"duration\":1,\"startTime\":1e30}]}", "far away");
        StringBuilder deep = new StringBuilder("{\"format\":\"openeditz-clip-preset\",\"clips\":[{\"type\":\"TEXT\",\"duration\":1,\"x\":");
        for (int i = 0; i < 50000; i++) deep.append('[');
        refused(deep.toString(), "deep");
        ClipPreset bad = ClipPreset.parse("{\"format\":\"openeditz-clip-preset\",\"name\":\"../../x\",\"clips\":[{\"type\":\"VIDEO\",\"duration\":1,\"clipName\":\"../../secret.mp4\",\"trackIndex\":999999,"
                + "\"additionalFFmpegCommand\":\"-i /etc/passwd\",\"textStyle\":{\"fontFile\":\"../../f.ttf\",\"fontName\":\"a' ; movie=x\"},\"clipEffect\":{\"style\":\"x[0:v];\"}}]}");
        for (String s : new String[] { "secret", "passwd", "f.ttf", "movie", "[0:v]" }) check(!bad.text().contains(s), "let through " + s);
        check(bad.clips().get(0).getAsJsonObject().get("trackIndex").getAsInt() == 100, "track");
        check(!ClipPresetLibrary.fileName(bad.name).contains("/"), ClipPresetLibrary.fileName(bad.name));

        // the library
        File dir = Files.createTempDirectory("presets").toFile();
        ClipPresetLibrary lib = new ClipPresetLibrary(new File(dir, "lib"));
        check(lib.list().isEmpty(), "empty");
        ClipPresetLibrary.Entry a = lib.add(p), b = lib.add(p.renamed("MY LOOK"));
        check(b.preset.name.equals("MY LOOK (1)") && lib.list().size() == 2, "taken name: " + b.preset.name);
        a = lib.rename(a, "my LOOK");
        check(a.preset.name.equals("my LOOK") && a.file.exists() && lib.list().size() == 2, "other case");
        a = lib.rename(a, "Gold / title");
        check(lib.list().size() == 2 && a.preset.name.equals("Gold / title") && a.file.getName().equals("Gold _ title.preset.json"), a.file.getName());
        lib.delete(a);
        lib.delete(b);
        check(lib.list().isEmpty() && new File(dir, "lib").list().length == 0, "deleted");

        for (String folder : args) tryProject(new File(folder));
        System.out.println("ok");
    }

    /** Every clip of a real project, saved, read back and loaded: the same clip apart from what a preset leaves out. */
    private static void tryProject(File folder) throws Exception {
        File timeline = new File(folder, "project.timeline");
        if (!timeline.exists()) return;
        com.google.gson.Gson load = ProjectGson.forLoad(), save = ProjectGson.forSave();
        com.vanvatcorporation.doubleclips.data.editing.Timeline t = load.fromJson(new String(Files.readAllBytes(timeline.toPath()), StandardCharsets.UTF_8),
                com.vanvatcorporation.doubleclips.data.editing.Timeline.class);
        List<ClipPreset.Source> all = new ArrayList<>();
        for (Clip c : t.getAllClips()) {
            c.filterNullAfterLoad();
            if (c.duration <= 0) continue;
            double footage = c.type == ClipType.VIDEO || c.type == ClipType.AUDIO ? c.timeMapSnapshot().sourceOffset(c.duration) : c.duration;
            all.add(new ClipPreset.Source(save.toJsonTree(c).getAsJsonObject(), footage));
        }
        Map<String, Integer> lost = new TreeMap<>();
        for (int i = 0; i < all.size(); i++) {
            JsonObject before = all.get(i).clip;
            ClipPreset one = ClipPreset.make("x", all.subList(i, i + 1), 1, 1, 30, 1);
            Map<ClipPreset.Media, String> files = new LinkedHashMap<>();
            for (ClipPreset.Media m : one.media()) files.put(m, "New" + m.standIn());
            Clip back = load.fromJson(one.place(files).get(0), Clip.class);
            back.filterNullAfterLoad();
            JsonObject after = save.toJsonTree(back).getAsJsonObject();
            compare("", before, after, lost);
            if (before.has("clipName") && ClipPreset.isMedia(before)) check(!one.text().contains(before.get("clipName").getAsString()), "file name kept: " + before.get("clipName"));
        }
        System.out.println(folder.getName().length() + "-letter project, " + all.size() + " clips; differs in " + lost);
    }

    private static void compare(String at, JsonElement a, JsonElement b, Map<String, Integer> lost) {
        if (a.equals(b)) return;
        if (a.isJsonObject() && b != null && b.isJsonObject()) {
            java.util.Set<String> keys = new java.util.TreeSet<>(a.getAsJsonObject().keySet());
            keys.addAll(b.getAsJsonObject().keySet());
            for (String k : keys) {
                JsonElement x = a.getAsJsonObject().get(k), y = b.getAsJsonObject().get(k);
                compare(at + "/" + k, x == null ? com.google.gson.JsonNull.INSTANCE : x, y == null ? com.google.gson.JsonNull.INSTANCE : y, lost);
            }
        } else if (a.isJsonArray() && b != null && b.isJsonArray() && a.getAsJsonArray().size() == b.getAsJsonArray().size()) {
            JsonArray x = a.getAsJsonArray(), y = b.getAsJsonArray();
            for (int i = 0; i < x.size(); i++) compare(at + "[]", x.get(i), y.get(i), lost);
        } else lost.merge(at, 1, Integer::sum);
    }
}
