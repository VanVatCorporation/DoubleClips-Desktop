package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.EditStyle;
import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.ProjectGson;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.history.HistoryManager;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Checks of the MCP tools without a window: every setting is written, read back the same and undone; wrong values change nothing; an
 * edit is learned, saved as a style and rebuilt 1:1 in another project. Run it with a user.home of its own (styles are saved there).
 */
public final class McpToolsSelfTest {
    private static int checks;
    private static void check(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }
    private static JsonObject o(String json) { return JsonParser.parseString(json).getAsJsonObject(); }

    private static final class Fake implements McpEditor {
        final Path folder;
        final Timeline timeline = new Timeline();
        final VideoSettings settings = new VideoSettings(1080, 1920, 30, 23, 30, "medium", "film");
        final HistoryManager history = new HistoryManager();
        final McpCtx ctx = new McpCtx("self test");
        final List<Clip> media = new ArrayList<>();
        float playhead;
        List<Clip> selected = Collections.emptyList();

        Fake(Path folder) throws Exception { this.folder = folder; Files.createDirectories(folder.resolve("Clips")); }
        @Override public String mcpProjectTitle() { return "Test"; }
        @Override public String mcpProjectPath() { return folder.toString(); }
        @Override public Timeline mcpTimeline() { return timeline; }
        @Override public VideoSettings mcpVideoSettings() { return settings; }
        @Override public float mcpPlayhead() { return playhead; }
        @Override public List<Clip> mcpSelectedClips() { return selected; }
        @Override public HistoryManager mcpHistory() { return history; }
        @Override public void mcpRefresh() { timeline.recalculateDuration(); }
        @Override public ProjectData mcpProject() { return new ProjectData(folder.toString(), "Test", 0, 0, 0); }
        @Override public boolean mcpCaptureFrame(float s, Consumer<javafx.scene.image.Image> out) { return false; }
        @Override public void mcpMediaChanged(Clip c) { media.add(c); }
        @Override public void mcpShow(float s) { playhead = s; }
        @Override public void mcpSelect(List<Clip> c) { selected = c; }

        JsonObject call(String tool, String args) {
            try { return McpTools.call(tool, o(args), this, ctx); }
            catch (McpTools.ToolError e) { throw new AssertionError(tool + " " + args + ": " + e.getMessage()); }
        }

        /** The clip a call made or changed. */
        String clip(String tool, String args) {
            JsonObject r = call(tool, args);
            return r.has("clipId") ? r.get("clipId").getAsString() : r.getAsJsonArray("clips").get(0).getAsJsonObject().get("clipId").getAsString();
        }

        void refused(String tool, String args, String part) {
            String before = json(false);
            try { McpTools.call(tool, o(args), this, ctx); }
            catch (McpTools.ToolError e) {
                check(e.getMessage().contains(part), tool + " " + args + " says: " + e.getMessage());
                check(before.equals(json(false)), tool + " " + args + " was refused, but changed something");
                return;
            }
            throw new AssertionError("accepted: " + tool + " " + args);
        }

        String json(boolean comparable) {
            Gson gson = ProjectGson.forSave();
            JsonArray all = new JsonArray();
            for (Clip c : EditStyle.inOrder(timeline)) {
                JsonObject j = gson.toJsonTree(c).getAsJsonObject();
                if (comparable) { j.remove("uid"); if (j.has("groupId")) j.addProperty("groupId", "g"); }
                all.add(j);
            }
            return all + " " + settings.videoWidth + "x" + settings.videoHeight + "@" + settings.frameRate;
        }

        JsonObject settings(String id) { return call("get_clip", "{id:'" + id + "'}").getAsJsonObject("settings"); }
        void undo() { history.undo(); timeline.recalculateDuration(); }
        void redo() { history.redo(); timeline.recalculateDuration(); }
    }

    private static void ffmpeg(String... args) throws Exception {
        List<String> all = new ArrayList<>(List.of(FFmpegEditNative.getFfmpegPath(), "-v", "error", "-y"));
        Collections.addAll(all, args);
        check(new ProcessBuilder(all).inheritIO().start().waitFor() == 0, "ffmpeg could not make the test files");
    }

    private static void media(Path project) throws Exception {
        String clips = project.resolve("Clips") + File.separator;
        ffmpeg("-f", "lavfi", "-i", "testsrc=s=320x240:r=30:d=8", "-f", "lavfi", "-i", "sine=d=8", "-pix_fmt", "yuv420p", "-shortest", clips + "v.mp4");
        ffmpeg("-f", "lavfi", "-i", "color=red:s=200x100", "-frames:v", "1", clips + "p.png");
        ffmpeg("-f", "lavfi", "-i", "sine=d=12", clips + "s.wav");
    }

    /** What is read must be what was written, numbers compared as numbers (the points of a speed curve lie on whole frames). */
    private static void same(JsonElement want, JsonElement got, String where) {
        check(got != null, where + " is missing");
        if (want.isJsonObject()) {
            for (String k : want.getAsJsonObject().keySet()) same(want.getAsJsonObject().get(k), got.getAsJsonObject().get(k), where + "." + k);
        } else if (want.isJsonArray()) {
            check(want.getAsJsonArray().size() == got.getAsJsonArray().size(), where + ": " + got);
            for (int i = 0; i < want.getAsJsonArray().size(); i++) same(want.getAsJsonArray().get(i), got.getAsJsonArray().get(i), where + "[" + i + "]");
        } else if (want.getAsJsonPrimitive().isNumber()) check(Math.abs(want.getAsDouble() - got.getAsDouble()) < (where.startsWith("speed") ? 0.03 : 0.002), where + ": " + got + " instead of " + want);
        else check(want.getAsString().equalsIgnoreCase(got.getAsString()), where + ": " + got + " instead of " + want);
    }

    /** Sets a section, reads it back, and takes it back and forth with undo and redo. */
    private static void roundTrip(Fake f, String id, String section, String value) {
        String before = f.json(false);
        f.call("set_clip_settings", "{ids:['" + id + "'],settings:{" + section + ":" + value + "}}");
        String after = f.json(false);
        check(!before.equals(after), section + " changed nothing");
        same(o("{v:" + value + "}").get("v"), f.settings(id).get(section), section);
        f.undo();
        check(before.equals(f.json(false)), section + ": undo\n" + before + "\n" + f.json(false));
        f.redo();
        check(after.equals(f.json(false)), section + ": redo");
        // what was read can be written as it is, and changes nothing
        JsonObject again = new JsonObject(), args = new JsonObject();
        JsonArray ids = new JsonArray();
        ids.add(id);
        again.add(section, f.settings(id).get(section));
        args.add("ids", ids);
        args.add("settings", again);
        f.call("set_clip_settings", args.toString());
        same(o("{v:" + value + "}").get("v"), f.settings(id).get(section), section + " (again)");
    }

    public static void main(String[] a) throws Exception {
        Path root = Files.createTempDirectory("mcp-self-test");
        McpSettings.get().mediaAccessProperty().set(true);
        try { run(root); }
        finally {
            try (java.util.stream.Stream<Path> all = Files.walk(root)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        }
        System.out.println("ok, " + checks + " checks");
        System.exit(0);
    }

    private static void run(Path root) throws Exception {
        Fake f = new Fake(root.resolve("one"));
        media(f.folder);

        // the bundled text animations are known without listing them first (must stay first: other calls load them too)
        Fake early = new Fake(root.resolve("early"));
        String title = early.clip("add_text", "{text:'Hi',start:0,duration:2}");
        early.call("set_animation", "{id:'" + title + "',slot:'text_in',type:'text-type'}");
        check(early.settings(title).getAsJsonObject("animations").has("text_in"), "a text animation right after the start");
        early.refused("set_animation", "{id:'" + title + "',slot:'text_in',type:'no-such'}", "Unknown animation");
        early.refused("set_clip_settings", "{ids:['" + title + "'],settings:{animations:{text_out:{type:'no-such'}}}}", "Unknown animation");

        // every tool that is listed can be run, and is counted right as reading or writing
        JsonArray defs = McpWriteTools.definitions(true);
        java.util.Set<String> names = new java.util.HashSet<>();
        for (JsonElement d : defs) check(names.add(d.getAsJsonObject().get("name").getAsString()), "listed twice: " + d);
        for (String n : names) check(McpWriteTools.handles(n) || McpTasks.handles(n), n + " is listed but not handled");
        for (JsonElement d : McpWriteTools.definitions(false)) check(!McpWriteTools.isWrite(d.getAsJsonObject().get("name").getAsString()), "a changing tool is listed while changes are off: " + d);
        for (String n : McpTimelineTools.WRITE) check(names.contains(n), n + " is not listed");

        String v = f.clip("add_media_clip", "{media:'v.mp4',start:0}");
        String p = f.clip("add_media_clip", "{media:'p.png',start:8,track:0}");
        String s = f.clip("add_media_clip", "{media:'s.wav',start:0,track:1}");
        String t = f.clip("add_text", "{text:'Hello',start:1,duration:3,track:2}");
        String fx = f.clip("add_effect_clip", "{effect:'" + firstEffect(f, false) + "',start:2,duration:1}");
        check(f.timeline.tracks.size() == 4, "the effect goes on a new track on top");

        // what an AI needs to place a picture: its size, and which point a position means
        JsonObject picture = f.call("get_clip", "{id:'" + p + "'}");
        check(picture.get("width").getAsInt() == 200 && picture.get("height").getAsInt() == 100, "the size of a picture");
        check(!f.call("get_clip", "{id:'" + t + "'}").has("width") && !f.call("get_clip", "{id:'" + s + "'}").has("width"), "no size for text and sound");
        f.settings.isStretchToFull = true;
        check(f.call("get_clip", "{id:'" + p + "'}").get("width").getAsInt() == 1080, "stretched to the canvas");
        f.settings.isStretchToFull = false;
        check(f.call("list_options", "{}").get("positions").getAsString().contains("top left"), "list_options says how positions work");

        roundTrip(f, v, "properties", "{posX:120.5,rot:12,scaleX:1.4,opacity:0.8,audioGain:-3,mirrorHorizontal:true}");
        roundTrip(f, v, "keyframes", "{scaleY:[{at:0,value:1},{at:0.5,value:1.3,easing:'EASE_IN_SINE'},{at:2,value:1}],posY:[{at:1,value:40},{at:1.5,value:-40}]}");
        roundTrip(f, v, "speed", "{speed:2}");
        check(Math.abs(f.timeline.tracks.get(0).clips.get(0).duration - 4) < 0.05, "double speed halves the length");
        roundTrip(f, v, "speed", "{curve:[[0,1],[0.5,3],[1,0.5]],velocityEffect:'flash'}");
        f.call("set_speed", "{ids:['" + v + "'],speed:1}");
        check(!f.settings(v).getAsJsonObject("speed").has("curve") && Math.abs(f.timeline.tracks.get(0).clips.get(0).duration - 8) < 0.05, "back to 1x");
        roundTrip(f, v, "animations", "{in:{type:'" + firstAnimation(f, "in") + "',duration:0.6},out:{type:'" + firstAnimation(f, "out") + "',duration:0.4,strength:0.5}}");
        roundTrip(f, v, "effect", "{id:'" + firstEffect(f, true) + "',strength:" + strength(f) + ",from:1,length:2}");
        roundTrip(f, v, "masks", "[{shape:'heart',x:40,y:60,width:50,height:50,rotation:10,feather:20,invert:true},{shape:'circle',mode:'subtract',x:50,y:50,width:20,height:20,keyframes:{x:[{at:0,value:10},{at:1,value:90,easing:'EASE_OUT_SINE'}]}}]");
        roundTrip(f, v, "blend", "'screen'");
        roundTrip(f, v, "color", "{sliders:{temp:20,contrast:-15,sharpen:30},keyframes:{exposure:[{at:0,value:0},{at:1,value:50}]},hsl:{red:[10,20,30],blue:[-5,0,5]},curves:{luma:[[0,0],[0.5,0.6],[1,1]]},"
                + "wheels:{shadows:[0.1,0,-0.1,0.05]},logWheels:{offset:[0,0.2,0,0]},wheelStrength:80,hdr:{from:'pq',opacity:90,nits:1000},mask:{type:'circle',x:0.4,y:0.5,width:0.3,height:0.3,rotation:5,feather:20,invert:true}}");
        roundTrip(f, v, "chroma", "[{color:'#00FF00',intensity:40,shadow:10,feather:5,cleanUp:3},{color:'#0000FF',intensity:20}]");
        roundTrip(f, v, "motion", "{smoothSlowMo:{method:'glitch',fps:60,staysInPlace:true},motionBlur:{direction:'forward',passes:8}}");
        roundTrip(f, v, "background", "{remove:true,feather:10,edge:-20,sharpness:30}");
        check(!f.media.isEmpty(), "the editor is told to make the cut-out");
        roundTrip(f, s, "audio", "{fadeIn:1,fadeOut:2,duckOthersDb:-12,noiseReductionDb:15,voiceCleanup:'enhance',voiceFilter:'" + McpSections.choices().get("voiceFilters").get(0) + "',voiceFilterStrength:0.5,pitchFollowsSpeed:true}");
        roundTrip(f, s, "flags", "{muted:true,reversed:true}");
        roundTrip(f, t, "text", "{content:'Xin ch\\u00e0o; \"b\\u1ea1n\"',fontSize:90,font:'Arial',bold:true,color:'#FFCC00',align:'left',letterSpacing:4,outlineWidth:3,outlineColor:'#112233',shadowBlur:6,shadowX:2,shadowY:3,shadowColor:'#00000080',"
                + "backgroundColor:'#22222288',backgroundPadding:12,backgroundRadius:8,wrapWidth:600,animateBy:'word',stagger:0.4,order:'center_out'}");
        roundTrip(f, t, "animations", "{text_in:{type:'" + firstAnimation(f, "text_in") + "',duration:0.5}}");
        roundTrip(f, v, "transition", "{style:'" + firstTransition(f) + "',duration:0.7,mode:'overlap'}");
        roundTrip(f, v, "transition", "{style:'" + firstTransition(f) + "',duration:0.5,mode:'custom',offset:0.1}");
        roundTrip(f, fx, "effect", "{id:'" + firstEffect(f, true) + "',strength:" + strength(f) + "}");

        // every section can be taken off again
        String full = f.json(false);
        f.call("set_clip_settings", "{ids:['" + v + "'],settings:{masks:null,color:null,chroma:null,blend:null,effect:null,transition:null,background:null,keyframes:{scaleY:[],posY:[]},animations:{in:null,out:null},speed:{velocityEffect:'none'},motion:{smoothSlowMo:null,motionBlur:null}}}");
        JsonObject left = f.settings(v);
        check(left.keySet().equals(java.util.Set.of("properties")), "left after taking all off: " + left);
        f.undo();
        check(full.equals(f.json(false)), "one undo brings all of it back");

        // wrong values: a clear answer, and nothing is changed (not even the good half of the request)
        f.refused("set_color_grade", "{ids:['" + v + "'],sliders:{exposure:20,contrast:500}}", "-100 to 100");
        f.refused("set_color_grade", "{ids:['" + v + "'],sliders:{glow:5}}", "no setting");
        f.refused("set_masks", "{ids:['" + v + "'],masks:[{shape:'cloud'}]}", "Allowed");
        f.refused("set_transition", "{ids:['" + p + "'],style:'" + firstTransition(f) + "'}", "nothing to blend into");
        f.refused("set_transition", "{ids:['" + v + "'],style:'nope'}", "list_transitions");
        f.refused("set_blend_mode", "{ids:['" + s + "'],mode:'screen'}", "only for");
        f.refused("set_speed", "{ids:['" + p + "'],speed:2}", "only for");
        f.refused("set_speed", "{ids:['" + v + "'],curve:[[0.2,1],[1,2]]}", "start at position 0");
        f.refused("set_text_style", "{ids:['" + t + "'],color:'red'}", "#FF8800");
        f.refused("set_text_style", "{ids:['" + t + "'],fontFile:'../../secret.ttf'}", "no font file");
        f.refused("set_text_style", "{ids:['" + t + "'],font:'/etc/passwd'}", "font family");
        f.refused("set_keyframes", "{ids:['" + v + "'],opacity:[{at:1,value:7}]}", "0 to 1");
        f.refused("set_keyframes", "{ids:['" + v + "'],posX:[{at:500,value:7}]}", "\"at\"");
        f.refused("set_property", "{id:'" + v + "',property:'opacity',value:9}", "0 to 1");
        f.refused("set_canvas", "{width:4}", "16");
        f.refused("set_clip_settings", "{ids:['" + v + "','zzz'],settings:{blend:'screen'}}", "zzz");
        f.refused("set_clip_settings", "{ids:['" + v + "','" + s + "'],settings:{blend:'multiply'}}", "only for");
        f.refused("batch", "{operations:[{tool:'set_blend_mode',args:{ids:['" + v + "'],mode:'multiply'}},{tool:'add_effect_clip',args:{effect:'nope',start:0,duration:1}}]}", "nope");
        f.refused("batch", "{operations:[{tool:'export_video',args:{}}]}", "cannot be used in a batch");
        for (String x : new String[]{"../out", "a/../../b", ".hidden"}) {
            try { McpTasks.folder(x); } catch (McpTools.ToolError e) { checks++; continue; }
            throw new AssertionError("a folder outside the project: " + x);
        }
        check(McpTasks.folder(" Trip // Day 1/ ").equals("Trip/Day 1"), "folder " + McpTasks.folder(" Trip // Day 1/ "));
        f.refused("batch", "{operations:[{tool:'save_style',args:{name:'x',guide:'y'}}]}", "");

        // the timeline
        String before = f.json(false);
        JsonObject copies = f.call("duplicate_clips", "{ids:['" + v + "','" + t + "']}");
        check(copies.getAsJsonArray("clips").size() == 2 && !copies.has("warnings"), "duplicates find room: " + copies);
        f.undo();
        check(before.equals(f.json(false)), "undo duplicate");
        f.call("group_clips", "{ids:['" + v + "','" + t + "']}");
        check(f.json(false).contains("groupId"), "grouped");
        f.call("move_clips", "{ids:['" + t + "','" + fx + "'],by:0.5}");
        f.refused("move_clips", "{ids:['" + t + "'],by:-50}", "before 0");
        f.call("set_canvas", "{width:1920,height:1081,frameRate:60}");
        check(f.settings.videoWidth == 1920 && f.settings.videoHeight == 1080 && f.settings.frameRate == 60, "canvas, even sides");
        f.undo();
        check(f.settings.videoWidth == 1080 && f.settings.frameRate == 30, "undo canvas");
        String half = f.json(false);
        JsonObject split = f.call("split_clip", "{id:'" + s + "',at:5}");
        String second = null;
        for (Clip c : f.timeline.tracks.get(1).clips) if (c.startTime > 4) second = c.uid;
        check(second != null, "split: " + split);
        f.call("join_clips", "{first:'" + s + "',second:'" + second + "',look:'first'}");
        check(f.timeline.tracks.get(1).clips.size() == 1, "joined");
        f.undo(); f.undo();
        check(half.equals(f.json(false)), "undo split and join");
        int tracks = f.timeline.tracks.size();
        String track = f.call("add_track", "{}").get("trackId").getAsString();
        f.call("move_track", "{track:'" + track + "',to:0}");
        check(f.timeline.tracks.get(0).uid.equals(track), "track moved to the bottom");
        f.call("delete_track", "{track:'" + track + "'}");
        check(f.timeline.tracks.size() == tracks && half.equals(f.json(false)), "track deleted");
        f.call("copy_look", "{from:'" + v + "',ids:['" + p + "'],sections:['color','masks','blend','animations','properties','keyframes','effect']}");
        for (String k : new String[]{"color", "masks", "blend", "animations", "effect"}) check(f.settings(v).get(k).equals(f.settings(p).get(k)), "copied " + k);
        // a clip made in a batch can be used by the steps after it
        f.call("batch", "{operations:[{tool:'add_text',args:{text:'New',start:5,duration:1,track:2}},{tool:'set_text_style',args:{ids:['$1'],color:'#00FF00'}},{tool:'set_animation',args:{id:'$1',slot:'in',type:'" + firstAnimation(f, "in") + "'}}]}");
        Clip made = f.timeline.tracks.get(2).clips.get(f.timeline.tracks.get(2).clips.size() - 1);
        check(made.textContent.equals("New") && f.settings(made.uid).getAsJsonObject("text").get("color").getAsString().equals("#00FF00") && f.settings(made.uid).has("animations"), "a batch uses its own clip");
        f.call("set_playhead", "{at:2}");
        f.call("select_clips", "{ids:['" + t + "']}");
        check(f.playhead == 2 && f.selected.size() == 1, "playhead and selection");

        // learn, save, rebuild
        JsonObject learned = f.call("learn_project", "{}");
        check(learned.getAsJsonArray("clips").size() == f.timeline.getAllClipCount() && learned.getAsJsonObject("patterns").has("transitions"), "learned: " + learned);
        f.refused("save_style", "{name:'Mine',guide:'short'}", "too short");
        String guide = "Cut on the beat, shake on every cut, end with a big yellow word.";
        f.call("save_style", "{name:'Mine',guide:'" + guide + "'}");
        f.refused("save_style", "{name:'mine',guide:'" + guide + "'}", "already");
        String file = Files.readString(new File(new File(com.vanvatcorporation.doubleclips.data.storage.StorageHelper.getAppDirectory(), "edit-styles"), "Mine.style.json").toPath());
        for (String secret : new String[]{"v.mp4", "p.png", "s.wav", f.folder.toString()}) check(!file.contains(secret), "the style holds " + secret);

        Fake g = new Fake(root.resolve("two"));
        media(g.folder);
        g.refused("apply_style", "{name:'Mine'}", "media-1");
        g.refused("apply_style", "{name:'Mine',media:{'media-1':'p.png','media-2':'s.wav','media-3':'v.mp4'}}", "needs");
        JsonObject style = g.call("get_style", "{name:'mine',clips:true}");
        check(style.get("guide").getAsString().equals(guide) && style.getAsJsonArray("clips").size() == f.timeline.getAllClipCount(), "style read");
        JsonObject map = new JsonObject();
        for (JsonElement m : style.getAsJsonArray("media")) {
            String type = m.getAsJsonObject().get("type").getAsString();
            map.addProperty(m.getAsJsonObject().get("place").getAsString(), type.equals("video") ? "v.mp4" : type.equals("image") ? "p.png" : "s.wav");
        }
        JsonObject applied = g.call("apply_style", "{name:'Mine',media:" + map + "}");
        check(!applied.has("notes"), "applied: " + applied);
        String want = f.json(true), got = g.json(true);
        if (!want.equals(got)) {
            JsonArray w = JsonParser.parseString(want.substring(0, want.lastIndexOf(' '))).getAsJsonArray(), h = JsonParser.parseString(got.substring(0, got.lastIndexOf(' '))).getAsJsonArray();
            for (int i = 0; i < w.size(); i++) for (String k : w.get(i).getAsJsonObject().keySet()) {
                JsonElement x = w.get(i).getAsJsonObject().get(k), y = h.get(i).getAsJsonObject().get(k);
                if (!x.equals(y)) System.out.println("clip " + (i + 1) + " " + k + ": " + x + "\n   -> " + y);
            }
        }
        check(want.equals(got), "the copy is 1:1");
        g.undo();
        check(g.timeline.getAllClipCount() == 0, "one undo takes the whole copy back");
        g.redo();
        check(got.equals(g.json(true)), "redo");
        // the look of one of its clips, and a style someone else tampered with
        String own = g.clip("add_text", "{text:'Mine',start:0,duration:2,track:" + g.timeline.tracks.size() + "}");
        int n = 1;
        for (Clip c : EditStyle.inOrder(f.timeline)) { if (c.uid.equals(t)) break; n++; }
        g.call("copy_style_look", "{name:'Mine',clip:" + n + ",ids:['" + own + "'],sections:['text','animations']}");
        JsonObject look = g.settings(own).getAsJsonObject("text");
        check(look.get("content").getAsString().equals("Mine") && look.get("color").getAsString().equals("#FFCC00") && look.get("fontSize").getAsFloat() == 90, "its look, my words: " + look);

        JsonObject bad = o(file);
        JsonObject first = bad.getAsJsonArray("clips").get(0).getAsJsonObject();
        first.addProperty("additionalFFmpegCommand", "-y /etc/x");
        first.addProperty("clipName", "../../../secret.mp4");
        try {
            String cleaned = EditStyle.parse(bad.toString()).text();
            check(!cleaned.contains("/etc/x") && !cleaned.contains("secret"), "a shared style is cleaned");
        } catch (EditStyle.StyleException refused) { checks++; }
        for (String x : new String[]{"", "[]", "{}", "{format:'openeditz-edit-style',version:99}", "{format:'openeditz-edit-style',version:1,clips:[{type:'VIDEO'}]}"}) {
            try { EditStyle.parse(x); } catch (EditStyle.StyleException e) { checks++; continue; }
            throw new AssertionError("accepted as a style: " + x);
        }
        // renaming, and a taken name
        EditStyle.Library library = EditStyle.Library.shared();
        EditStyle mine = library.find("Mine");
        check(library.add(mine).name.equals("Mine (2)"), "a taken name gets a number");
        library.replace(mine, mine.with("Other", guide));
        check(library.find("Mine") == null && library.find("Other") != null && library.list().size() == 2, "renamed");
        try { library.replace(library.find("Other"), mine.with("Mine (2)", guide)); throw new AssertionError("took a taken name"); } catch (EditStyle.StyleException e) { checks++; }

        List<Double> lengths = new ArrayList<>();
        for (double d : new double[]{0.5, 1, 0.5, 0.51, 1.5, 1, 0.5}) lengths.add(d);
        check(Math.abs(McpLearn.beat(lengths) - 0.5) < 0.01, "beat " + McpLearn.beat(lengths));
        check(McpLearn.beat(List.of(0.71, 1.13, 0.4, 2.77, 1.9, 0.33)) == 0, "no beat");
    }

    private static String firstEffect(Fake f, boolean strong) {
        for (com.vanvatcorporation.doubleclips.EffectCatalog.Style s : com.vanvatcorporation.doubleclips.EffectCatalog.styles()) if (!strong || s.hasIntensity()) return s.key;
        throw new AssertionError("no effects");
    }
    private static float strength(Fake f) {
        com.vanvatcorporation.doubleclips.EffectCatalog.Style s = com.vanvatcorporation.doubleclips.EffectCatalog.find(firstEffect(f, true));
        return Math.round((s.intensityMin + (s.intensityMax - s.intensityMin) * 0.3f) * 100) / 100f;
    }
    private static String firstTransition(Fake f) {
        for (JsonElement e : f.call("list_transitions", "{}").getAsJsonArray("transitions")) if (!e.getAsJsonObject().get("id").getAsString().equals("none")) return e.getAsJsonObject().get("id").getAsString();
        throw new AssertionError("no transitions");
    }
    private static String firstAnimation(Fake f, String slot) {
        if (slot.startsWith("text_")) {
            for (com.vanvatcorporation.doubleclips.SharedPackage.TextAnimation x : com.vanvatcorporation.doubleclips.SharedPackage.textAnimations()) if (x.part(McpSections.direction(slot.substring(5))) != null) return x.id;
        } else for (com.vanvatcorporation.doubleclips.AnimationChoices.Choice x : com.vanvatcorporation.doubleclips.AnimationChoices.choices(McpSections.direction(slot), null)) if (!x.id.equalsIgnoreCase("none")) return x.id;
        throw new AssertionError("no animations for " + slot);
    }
}
