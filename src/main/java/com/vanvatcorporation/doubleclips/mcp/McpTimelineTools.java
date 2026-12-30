package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.ClipGrouping;
import com.vanvatcorporation.doubleclips.EffectCatalog;
import com.vanvatcorporation.doubleclips.ProjectLibrary;
import com.vanvatcorporation.doubleclips.TransitionStyle;
import com.vanvatcorporation.doubleclips.TransitionStyleCatalog;
import com.vanvatcorporation.doubleclips.TransitionStyleLoader;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipCombiner;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.EffectTemplate;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.helper.MediaHelper;
import com.vanvatcorporation.doubleclips.history.*;
import com.vanvatcorporation.doubleclips.ui.components.TransitionTiles;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.vanvatcorporation.doubleclips.mcp.McpArgs.*;
import static com.vanvatcorporation.doubleclips.mcp.McpWriteTools.obj;
import static com.vanvatcorporation.doubleclips.mcp.McpWriteTools.p;

/** The tools for every setting of a clip ({@link McpSections}) and for what the timeline's menus do: group, join, duplicate, freeze, tracks, canvas. */
final class McpTimelineTools {
    private McpTimelineTools() {}

    /** A tool that sets one section, and the argument that holds a section that is not an object. */
    private static final Map<String, String[]> LOOK = new LinkedHashMap<>();
    static {
        LOOK.put("set_keyframes", new String[]{"keyframes", null});
        LOOK.put("set_speed", new String[]{"speed", null});
        LOOK.put("set_transition", new String[]{"transition", null});
        LOOK.put("set_masks", new String[]{"masks", "masks"});
        LOOK.put("set_blend_mode", new String[]{"blend", "mode"});
        LOOK.put("set_color_grade", new String[]{"color", null});
        LOOK.put("set_chroma_keys", new String[]{"chroma", "keys"});
        LOOK.put("set_text_style", new String[]{"text", null});
        LOOK.put("set_audio", new String[]{"audio", null});
        LOOK.put("set_motion", new String[]{"motion", null});
        LOOK.put("set_background", new String[]{"background", null});
    }

    static final List<String> WRITE = new ArrayList<>(LOOK.keySet());
    static {
        Collections.addAll(WRITE, "set_clip_settings", "copy_look", "add_effect_clip", "duplicate_clips", "move_clips", "group_clips", "ungroup_clips", "join_clips",
                "detach_audio", "freeze_frame", "replace_clip_media", "add_track", "delete_track", "move_track", "duplicate_track", "close_track_gaps", "set_canvas");
    }
    static final List<String> READ = Arrays.asList("list_transitions", "list_options");
    /** Which point posX and posY mean: it differs between text and pictures. */
    static final String POSITIONS = "posX and posY are canvas pixels, y down. Text: how far its middle is from the middle of the canvas (0, 0 = centered). "
            + "Video and images: where the top left corner is before scaling, from the top left of the canvas; to center one, posX = (canvasWidth - width) / 2 and posY = (canvasHeight - height) / 2, "
            + "with width and height from get_clip. Scaling and rotation happen around the pivot (the clip's middle unless changed), so they keep a centered clip centered.";
    /** They change what the user looks at, not the project: no undo step. */
    static final List<String> VIEW = Arrays.asList("set_playhead", "select_clips");

    // ── what tools/list shows ─────────────────────────────────────────────────────────────────────────

    static void readDefinitions(JsonArray list) {
        list.add(McpWriteTools.read("list_transitions", "Transitions you can apply", "The transition styles for set_transition: id, title, the seconds it takes by default and the export engine it needs.", obj()));
        list.add(McpWriteTools.read("list_options", "Names of every option", "The names the setting tools take: properties, easings, blend modes, mask shapes, colour sliders, speed curves, velocity effects, voice filters and the project's font files.",
                obj(p("fonts", "boolean", "Also list the font families of this computer (long)."))));
    }

    private static JsonObject ids() { return p("ids", "array", "The clip ids; all of them get the same change."); }

    static void writeDefinitions(JsonArray list) {
        String remove = "True takes it off.";
        JsonObject off = p("remove", "boolean", remove);
        add(list, "set_keyframes", "Set keyframes", "Gives properties exactly these keyframes (what they had is replaced; an empty list stops animating). One argument per property, named as in list_options, e.g. \"scaleX\": [{\"at\":0,\"value\":1},{\"at\":0.4,\"value\":1.2,\"easing\":\"EASE_OUT_CUBIC\"}]. \"at\" is seconds from the clip's start; an easing shapes the way from its keyframe to the next, and is shared by all properties with a keyframe at that moment. " + POSITIONS,
                open(obj(ids(), "ids")));
        add(list, "set_speed", "Set speed or a speed curve", "A steady speed, a ready-made curve or your own. The clip's length follows its speed: move the clips after it if needed.",
                obj(ids(), p("speed", "number", "Steady speed, 0.1 to 10."), p("preset", "string", "A speed curve from list_options."), p("curve", "array", "Your own: [[position in the footage 0 to 1, speed], ...], first position 0, last 1."),
                        p("velocityEffect", "string", "The look that comes with the curve, or \"none\"."), "ids"));
        add(list, "set_transition", "Set a transition", "The transition from a clip into the clip right after it on the same track (they must touch).",
                obj(ids(), p("style", "string", "Id from list_transitions."), p("duration", "number", "Seconds."), p("mode", "string", "overlap (over the cut, the default), end_first (before it), begin_second (after it) or custom."),
                        p("offset", "number", "With custom: seconds from the cut to the middle of the blend."), p("strength", "number", "How far the pictures move or change, 1 = as designed, up to 2 is usual, higher goes further. Nothing to scale in plain wipes."), off, "ids"));
        add(list, "set_masks", "Set masks", "Replaces a clip's masks. Each: {shape, mode add/subtract/intersect, x, y (percent of the clip's box, 50 = middle), width, height (percent of its shorter side), rotation, feather 0-100, roundness 0-100, invert, keyframes: {x: [{at, value, easing}], ...}}.",
                obj(ids(), p("masks", "array", "The masks, in order; an empty list removes them."), off, "ids"));
        add(list, "set_blend_mode", "Set the blend mode", "How a clip mixes with what is below it.", obj(ids(), p("mode", "string", "normal, multiply, screen, overlay ... (list_options)."), "ids", "mode"));
        add(list, "set_color_grade", "Grade the colours", "The Adjust tab of video and image clips. Only what you give changes.",
                obj(ids(), p("sliders", "object", "{exposure: 12, contrast: 20, ...}: -100 to 100 (sharpen, clarity, particles, fade: 0 to 100)."),
                        p("keyframes", "object", "Animated sliders: {exposure: [{at, value}, ...]}."), p("hsl", "object", "{red: [hue, saturation, brightness], ...}, each -100 to 100; red, orange, yellow, green, cyan, blue, purple, magenta."),
                        p("curves", "object", "{luma: [[x, y], ...], red, green, blue}, 0 to 1."), p("wheels", "object", "{shadows: [r, g, b, brightness], midtones, highlights, offset}, each -1 to 1."),
                        p("logWheels", "object", "The same for the Log wheels."), p("wheelStrength", "number", "0 to 100."), p("lut", "object", "{amount, protectSkin} of the LUT the clip has."),
                        p("hdr", "object", "{from: hlg or pq, opacity, nits}."), p("mask", "object", "Where it shows: {type: linear, mirror, circle, rect; x, y, width, height 0 to 1; rotation; feather; invert}."),
                        p("auto", "array", "As read from another clip."), p("balance", "array", "As read from another clip."), p("match", "array", "As read from another clip."),
                        p("enabled", "boolean", "False keeps the grade but switches it off."), off, "ids"));
        add(list, "set_chroma_keys", "Set chroma keys", "Makes colours of the picture see-through (green screen).",
                obj(ids(), p("keys", "array", "Up to 6 of {color: \"#00FF00\", intensity, shadow, feather, cleanUp: 0 to 100}; an empty list removes them."), off, "ids"));
        add(list, "set_text_style", "Style a text", "Words and look of text clips. Colours are #RRGGBB or #RRGGBBAA.",
                obj(ids(), p("content", "string", "The words."), p("fontSize", "number", "Size."), p("font", "string", "Font family."), p("fontFile", "string", "A font file of the project (list_options)."),
                        p("bold", "boolean", "Bold."), p("italic", "boolean", "Italic."), p("color", "string", "Colour."), p("align", "string", "left, center or right."),
                        p("letterSpacing", "number", "Extra space between letters."), p("lineSpacing", "number", "Extra space between lines."), p("outlineWidth", "number", "0 = none."), p("outlineColor", "string", "Colour."),
                        p("shadowBlur", "number", "Blur."), p("shadowX", "number", "Shift right."), p("shadowY", "number", "Shift down."), p("shadowColor", "string", "Colour."),
                        p("backgroundColor", "string", "Colour behind the text; #00000000 = none."), p("backgroundPadding", "number", "Padding."), p("backgroundRadius", "number", "Round corners."),
                        p("wrapWidth", "number", "Width the lines wrap at; 0 = no wrapping."), p("animateBy", "string", "none, character, word or line: what the In / Out animation moves one by one."),
                        p("stagger", "number", "0 to 0.95: how much the units follow each other."), p("order", "string", "forward, reverse, center_out or random."), "ids"));
        add(list, "set_audio", "Set the sound", "Sound of audio clips and videos with sound. Volume, gain, pan and pitch are properties (set_property).",
                obj(ids(), p("fadeIn", "number", "Seconds."), p("fadeOut", "number", "Seconds."), p("normalize", "boolean", "Brings the loudest moment to -2 dB."), p("duckOthersDb", "number", "Lowers all other sound while this plays, -30 to 0; null = off."),
                        p("noiseReductionDb", "number", "6 to 30; null = off."), p("voiceCleanup", "string", "none, echo or enhance."), p("voiceFilter", "string", "Id from list_options or \"none\"."), p("voiceFilterStrength", "number", "0 to 1."),
                        p("pitchFollowsSpeed", "boolean", "Faster sounds higher."), "ids"));
        add(list, "set_motion", "Smooth slow motion and motion blur", "Makes in-between frames for slow motion, or streaks along the movement. How strong the blur is: properties motionBlur and motionBlend.",
                obj(ids(), p("smoothSlowMo", "object", "{method: blend, flow or glitch; fps; for glitch: search, staysInPlace, adaptsEdges}; null = off."), p("motionBlur", "object", "{direction: both, forward or backward; passes}; null = off."), "ids"));
        add(list, "set_background", "Remove the background", "Cuts the subject of a video or image out. It is worked out on this computer in the background, which can take minutes for a video.",
                obj(ids(), p("remove", "boolean", "True cuts it out, false shows the whole picture again."), p("feather", "number", "0 to 100."), p("edge", "number", "-100 (shrink) to 100 (grow)."), p("sharpness", "number", "0 to 100."),
                        p("wholeFile", "boolean", "Work out the whole file, not only the part the clip shows."), "ids", "remove"));
        add(list, "set_clip_settings", "Set many things at once", "Everything get_clip shows under \"settings\", in the same form: {properties, keyframes, speed, animations, transition, effect, masks, blend, color, chroma, text, audio, motion, background, flags}. Only what you give changes; null takes a feature off. flags: muted, reversed, lockedForTemplate, templateMayChangeStyle. " + POSITIONS,
                obj(ids(), p("settings", "object", "The sections to change."), "ids", "settings"));
        add(list, "copy_look", "Copy settings from a clip", "Gives clips the same settings as another clip, exactly (also a LUT, which cannot be written).",
                obj(p("from", "string", "The clip to copy from."), ids(), p("sections", "array", "Which: " + String.join(", ", McpSections.ALL) + " (not transition)."), "from", "ids", "sections"));

        add(list, "add_effect_clip", "Add an effect clip", "An effect over everything below it. By default it goes on a new track on top.",
                obj(p("effect", "string", "Id from list_effects."), p("start", "number", "Seconds."), p("duration", "number", "Seconds."), p("strength", "number", "Within the effect's range."), p("track", "integer", "Track index."), "effect", "start", "duration"));
        add(list, "duplicate_clips", "Duplicate clips", "Copies clips with all their settings. By default right after the originals, on new tracks when there is no room.",
                obj(ids(), p("start", "number", "Where the first copy starts."), p("track", "integer", "Track of the lowest copy."), "ids"));
        add(list, "move_clips", "Move clips together", "Shifts several clips by the same time and number of tracks.",
                obj(ids(), p("by", "number", "Seconds, negative = earlier."), p("tracksUp", "integer", "Tracks, negative = down."), "ids"));
        add(list, "group_clips", "Group clips", "Grouped clips are selected, moved and deleted together.", obj(ids(), "ids"));
        add(list, "ungroup_clips", "Ungroup clips", "Takes clips out of their group.", obj(ids(), "ids"));
        add(list, "join_clips", "Join two clips", "Makes one clip of two neighbours that come from the same file (the opposite of split_clip).",
                obj(p("first", "string", "Clip id."), p("second", "string", "Clip id."), p("look", "string", "When they look different: first, second or hold (keyframes at the cut)."), "first", "second"));
        add(list, "detach_audio", "Detach the sound", "Puts a video's sound on an audio clip of its own and mutes the video.", obj(p("id", "string", "The video clip."), "id"));
        add(list, "freeze_frame", "Freeze a frame", "Holds the picture at a time; what comes later on the track moves back.",
                obj(p("id", "string", "The video clip."), p("at", "number", "Seconds on the timeline."), p("hold", "number", "Seconds (default 3)."), "id", "at"));
        add(list, "replace_clip_media", "Use another file", "Puts another file of the project into a clip and keeps its settings and place. Needs the media access setting.",
                obj(p("id", "string", "The clip id."), p("media", "string", "A file of the same kind from list_media."), p("from", "number", "Seconds into the file where it starts."), "id", "media"));
        add(list, "add_track", "Add a track", "An empty track on top of the others.", obj());
        add(list, "delete_track", "Delete a track", "Removes a track with its clips.", obj(p("track", "string", "Track id."), "track"));
        add(list, "move_track", "Move a track", "Changes which track covers which: a higher index is drawn over a lower one.", obj(p("track", "string", "Track id."), p("to", "integer", "New index."), "track", "to"));
        add(list, "duplicate_track", "Duplicate a track", "Copies a track with its clips.", obj(p("track", "string", "Track id."), "track"));
        add(list, "close_track_gaps", "Close the gaps", "Moves the clips of a track together.", obj(p("track", "string", "Track id."), "track"));
        add(list, "set_canvas", "Set the canvas", "Size and frame rate of the video.",
                obj(p("width", "integer", "Pixels."), p("height", "integer", "Pixels."), p("frameRate", "integer", "Frames per second."), p("stretchToFill", "boolean", "Stretch pictures to the canvas.")));
        add(list, "set_playhead", "Move the playhead", "Shows the user a moment of the video.", obj(p("at", "number", "Seconds."), "at"));
        add(list, "select_clips", "Select clips", "Selects clips in the editor, to show the user what you mean.", obj(ids(), "ids"));
    }

    private static void add(JsonArray list, String name, String title, String description, JsonObject schema) {
        list.add(McpWriteTools.write(name, title, description, schema));
    }

    /** Arguments beyond the listed ones are fine (one per property). */
    private static JsonObject open(JsonObject schema) {
        schema.addProperty("additionalProperties", true);
        return schema;
    }

    // ── running ───────────────────────────────────────────────────────────────────────────────────────

    static JsonObject read(String name, JsonObject args, McpEditor e) {
        JsonObject o = new JsonObject();
        if (name.equals("list_transitions")) {
            JsonArray all = new JsonArray();
            for (TransitionStyleCatalog.Entry t : TransitionTiles.entries(null)) {
                JsonObject one = new JsonObject();
                one.addProperty("id", t.id);
                one.addProperty("title", TransitionTiles.plainTitle(t));
                one.addProperty("engine", t.engine.name().toLowerCase(Locale.ROOT));
                TransitionStyle style = t.dataDriven ? TransitionStyleLoader.get(t.id) : null;
                if (style != null) one.addProperty("defaultSeconds", r(style.getDefaultDuration()));
                all.add(one);
            }
            o.add("transitions", all);
            o.addProperty("exportEngine", e.mcpVideoSettings().getRenderEngine());
            return o;
        }
        McpSections.choices().forEach((k, v) -> o.add(k, strings(v)));
        o.add("fontFiles", strings(fonts(e)));
        if (bool(args, "fonts", false)) o.add("fontFamilies", strings(javafx.scene.text.Font.getFamilies()));
        o.addProperty("defaults", "get_clip leaves out what is at its default: positions, rotations, colours and fades 0; scales, opacity, speed, volume, cropZoom and cropRatio 1.");
        o.addProperty("positions", POSITIONS);
        return o;
    }

    static JsonArray strings(Collection<String> list) {
        JsonArray a = new JsonArray();
        for (String s : list) a.add(s);
        return a;
    }

    static List<String> fonts(McpEditor e) {
        String[] files = new File(e.mcpProjectPath(), "Fonts").list((d, n) -> n.toLowerCase(Locale.ROOT).matches(".*\\.(ttf|otf|ttc)"));
        return files == null ? new ArrayList<>() : Arrays.asList(files);
    }

    static JsonObject view(String name, JsonObject args, McpEditor e, McpCtx ctx) {
        JsonObject o = new JsonObject();
        if (name.equals("set_playhead")) {
            float at = num(args, "at", 0, 0, Math.max(0, e.mcpTimeline().duration));
            e.mcpShow(at);
            o.addProperty("playheadSeconds", r(at));
        } else {
            List<Clip> clips = clips(args, e, ctx);
            e.mcpSelect(clips);
            o.addProperty("selected", clips.size());
        }
        return o;
    }

    static JsonObject run(String name, JsonObject args, McpEditor e, McpCtx ctx, McpOps.Recorder rec) {
        Timeline tl = e.mcpTimeline();
        McpSections.Place at = new McpSections.Place(e);
        if (LOOK.containsKey(name)) {
            String section = LOOK.get(name)[0], holder = LOOK.get(name)[1];
            JsonElement value;
            if (bool(args, "remove", false) && !section.equals("background")) value = JsonNull.INSTANCE;
            else if (holder != null) {
                if (!args.has(holder)) throw bad("\"" + holder + "\" is required.");
                value = args.get(holder);
            } else {
                JsonObject o = args.deepCopy();
                for (String k : new String[]{"ids", "id", "expectedRevision"}) o.remove(k);
                if (!section.equals("background")) o.remove("remove");
                if (o.size() == 0) throw bad("Nothing to set: give at least one setting.");
                value = o;
            }
            JsonObject settings = new JsonObject();
            settings.add(section, value);
            return set(clips(args, e, ctx), settings, at, rec);
        }
        switch (name) {
            case "set_clip_settings": return set(clips(args, e, ctx), object(args.get("settings"), "settings"), at, rec);
            case "copy_look": {
                Clip from = clip(args, "from", e, ctx);
                List<Clip> to = clips(args, e, ctx);
                List<String> sections = sections(args);
                for (Clip c : to) if (c != from) copy(from, c, sections, at, rec);
                return clipsResult(to);
            }
            case "add_effect_clip": {
                EffectCatalog.Style style = EffectCatalog.find(str(args, "effect", ""));
                if (style == null) throw bad("Unknown effect \"" + str(args, "effect", "") + "\". Call list_effects.");
                float start = num(args, "start", e.mcpPlayhead(), 0, 360000), length = num(args, "duration", AppSettings.getInstance().getDefaultClipDuration(), 0.03f, 36000);
                int track = has(args, "track") ? newTrack(args, "track", tl) : tl.tracks.size();
                Clip c = new Clip(style.title, start, length, track, ClipType.EFFECT, false, 1280, 720);
                c.effect = new EffectTemplate(style.key, length, 0);
                if (has(args, "strength")) {
                    if (!style.hasIntensity()) throw bad("\"" + style.title + "\" has no strength.");
                    c.effect.setIntensity(num(args, "strength", 1, style.intensityMin, EffectCatalog.STRENGTH_MAX));
                }
                c.uid = Timeline.newId();
                rec.run(new AddClipCommand(tl, c, track, null));
                return clipsResult(Collections.singletonList(c));
            }
            case "duplicate_clips": return duplicate(args, clips(args, e, ctx), tl, rec);
            case "move_clips": {
                List<Clip> clips = clips(args, e, ctx);
                float by = num(args, "by", 0, -360000, 360000);
                int up = Math.round(num(args, "tracksUp", 0, -1000, 1000));
                List<MoveClipsCommand.Entry> entries = new ArrayList<>();
                for (Clip c : clips) {
                    if (c.startTime + by < -0.0005f) throw bad("A clip would start before 0: it can move " + r(c.startTime) + " seconds earlier at most.");
                    if (c.trackIndex + up < 0) throw bad("There is no track below the lowest one.");
                    if (c.trackIndex + up > tl.tracks.size() + 50) throw bad("\"tracksUp\" is too much.");
                    entries.add(new MoveClipsCommand.Entry(c, c.startTime, Math.max(0, c.startTime + by), c.trackIndex, c.trackIndex + up));
                }
                rec.run(new MoveClipsCommand(tl, entries, null));
                return clipsResult(clips);
            }
            case "group_clips": case "ungroup_clips": {
                List<Clip> clips = clips(args, e, ctx);
                boolean group = name.equals("group_clips");
                if (group && clips.size() < 2) throw bad("A group needs at least 2 clips.");
                Map<Clip, String> plan = group ? ClipGrouping.planGroup(clips) : ClipGrouping.planUngroup(clips, tl.getAllClips(), c -> c.groupId);
                plan.forEach((c, id) -> rec.edit("AI: group", c, () -> c.groupId = id));
                return clipsResult(clips);
            }
            case "join_clips": return join(args, e, ctx, rec);
            case "detach_audio": {
                Clip c = clip(args, "id", e, ctx);
                if (!DetachAudioCommand.canDetach(c)) throw bad("Only a video clip with sound can have it detached.");
                List<Clip> before = tl.getAllClips();
                rec.run(new DetachAudioCommand(tl, c, null));
                tl.ensureIds();
                List<Clip> made = tl.getAllClips();
                made.removeAll(before);
                return clipsResult(made);
            }
            case "freeze_frame": {
                Clip c = clip(args, "id", e, ctx);
                float time = num(args, "at", c.startTime, 0, 360000);
                if (!FreezeFrameCommand.canFreeze(c, time)) throw bad("\"at\" must be inside a video clip that plays forwards (" + r(c.startTime) + " to " + r(c.startTime + c.duration) + ").");
                List<Clip> before = tl.getAllClips();
                rec.run(new FreezeFrameCommand(tl, c, time, num(args, "hold", FreezeFrameCommand.DEFAULT_HOLD, 0.05f, 3600), at.fps(), null));
                tl.ensureIds();
                List<Clip> made = tl.getAllClips();
                made.removeAll(before);
                return clipsResult(made);
            }
            case "replace_clip_media": {
                Clip c = clip(args, "id", e, ctx);
                if (!c.isMedia()) throw bad("Only video, image and audio clips play a file.");
                ProjectLibrary.Item file = media(str(args, "media", null), e);
                if (file.kind.clipType() != c.type) throw bad("\"" + file.name + "\" is not " + (c.type == ClipType.VIDEO ? "a video" : c.type == ClipType.IMAGE ? "an image" : "a sound") + ".");
                ProjectLibrary.Probe probe = probe(file);
                float from = num(args, "from", c.startClipTrim, 0, 360000);
                boolean[] shortened = {false};
                rec.edit("AI: replace media", c, () -> {
                    c.startClipTrim = from;
                    shortened[0] = ProjectLibrary.repoint(c, file.name, probe);
                    c.reversedCopy = null;
                    c.removeBackgroundStrokes = null;
                    if (c.audioNormalize && !McpSections.normalize(c, e)) { c.audioNormalize = false; c.audioNormalizeDb = 0; }
                });
                mediaWork(c, e, rec);
                JsonObject o = clipsResult(Collections.singletonList(c));
                if (shortened[0]) o.addProperty("note", "The file is shorter than the clip was, so the clip got shorter.");
                return o;
            }
            case "add_track": {
                Track t = new Track();
                t.uid = Timeline.newId();
                rec.run(new PropertyChangeCommand("AI: add track", () -> tl.addTrack(t), () -> tl.removeTrack(t)));
                return trackResult(t);
            }
            case "delete_track": {
                Track t = track(args, e, ctx);
                rec.run(new DeleteTrackCommand(tl, t, null));
                JsonObject o = new JsonObject();
                o.addProperty("deletedClips", t.clips.size());
                return o;
            }
            case "move_track": {
                Track t = track(args, e, ctx);
                int to = Math.round(num(args, "to", 0, 0, tl.tracks.size() - 1)), from = tl.tracks.indexOf(t);
                if (to != from) rec.run(new MoveTrackCommand(tl, from, to, null));
                return trackResult(t);
            }
            case "duplicate_track": {
                DuplicateTrackCommand d = new DuplicateTrackCommand(tl, track(args, e, ctx), null);
                rec.run(d);
                tl.ensureIds();
                return trackResult(d.getCopy());
            }
            case "close_track_gaps": {
                Track t = track(args, e, ctx);
                CloseTrackGapsCommand g = new CloseTrackGapsCommand(tl, t, null);
                if (g.hasChanges()) rec.run(g);
                return trackResult(t);
            }
            case "set_canvas": return canvas(args, e, rec);
            default: return null;
        }
    }

    // ── settings ──────────────────────────────────────────────────────────────────────────────────────

    static JsonObject set(List<Clip> clips, JsonObject settings, McpSections.Place at, McpOps.Recorder rec) {
        if (settings.size() == 0) throw bad("\"settings\" is empty. Sections: " + String.join(", ", McpSections.ALL) + ".");
        for (Clip c : clips) {
            boolean media = false;
            // in the order of the list: the speed settles a clip's length before anything is placed in it
            List<String> names = new ArrayList<>(settings.keySet());
            for (String s : names) if (!McpSections.ALL.contains(s)) throw bad("Unknown section \"" + s + "\". Sections: " + String.join(", ", McpSections.ALL) + ".");
            names.sort((a, b) -> Integer.compare(order(a), order(b)));
            for (String s : names) {
                boolean changed = rec.edit("AI: " + s, c, () -> McpSections.write(c, s, settings.get(s), at));
                media |= changed && McpSections.needsMediaWork(s);
            }
            if (media) mediaWork(c, at.editor, rec);
        }
        return clipsResult(clips);
    }

    private static int order(String section) { return section.equals("speed") ? -1 : McpSections.ALL.indexOf(section); }

    static void copy(Clip from, Clip to, List<String> sections, McpSections.Place at, McpOps.Recorder rec) {
        boolean media = false;
        List<String> names = new ArrayList<>(sections);
        names.sort((a, b) -> Integer.compare(order(a), order(b)));
        for (String s : names) {
            if (!McpSections.fits(to, s)) throw bad("A " + String.valueOf(to.type).toLowerCase(Locale.ROOT) + " clip has no \"" + s + "\".");
            if (!McpSections.fits(from, s)) throw bad("The clip to copy from has no \"" + s + "\".");
            boolean changed = rec.edit("AI: copy " + s, to, () -> McpSections.copy(from, to, s, at));
            media |= changed && McpSections.needsMediaWork(s);
        }
        if (media) mediaWork(to, at.editor, rec);
    }

    static List<String> sections(JsonObject args) {
        List<String> out = new ArrayList<>();
        for (JsonElement x : array(args.get("sections"), "sections", 30)) {
            String s = x.isJsonPrimitive() ? x.getAsString() : "";
            if (!McpSections.ALL.contains(s) || s.equals("transition")) throw bad("\"sections\" can be: " + String.join(", ", McpSections.ALL).replace("transition, ", "") + ".");
            if (!out.contains(s)) out.add(s);
        }
        if (out.isEmpty()) throw bad("\"sections\" is empty.");
        return out;
    }

    /** The editor makes what the clip needs now (a reversed or cleaned copy, a cut-out), also after an undo. */
    static void mediaWork(Clip c, McpEditor e, McpOps.Recorder rec) {
        Runnable look = () -> e.mcpMediaChanged(c);
        rec.run(new PropertyChangeCommand("AI: media", look, look));
    }

    // ── timeline ──────────────────────────────────────────────────────────────────────────────────────

    static boolean free(Timeline tl, int track, float start, float end, Collection<Clip> but) {
        if (track >= tl.tracks.size()) return true;
        for (Clip o : tl.tracks.get(track).clips) if (!but.contains(o) && start < o.startTime + o.duration - 0.001f && end > o.startTime + 0.001f) return false;
        return true;
    }

    private static JsonObject duplicate(JsonObject args, List<Clip> clips, Timeline tl, McpOps.Recorder rec) {
        float first = Float.MAX_VALUE, last = 0;
        int lowest = Integer.MAX_VALUE;
        for (Clip c : clips) {
            first = Math.min(first, c.startTime);
            last = Math.max(last, c.startTime + c.duration);
            lowest = Math.min(lowest, c.trackIndex);
        }
        float shift = num(args, "start", last, 0, 360000) - first;
        int up = has(args, "track") ? newTrack(args, "track", tl) - lowest : 0;
        boolean room = true;
        for (Clip c : clips) room &= free(tl, c.trackIndex + up, c.startTime + shift, c.startTime + c.duration + shift, Collections.emptyList());
        if (!room) {
            if (has(args, "track")) throw bad("There is no room on that track at that time.");
            up = tl.tracks.size() - lowest;
        }
        List<AddClipsCommand.Entry> entries = new ArrayList<>();
        List<Clip> copies = new ArrayList<>();
        for (Clip c : clips) {
            Clip n = new Clip(c);
            n.viewRef = null;
            n.uid = Timeline.newId();
            n.startTime = c.startTime + shift;
            n.trackIndex = c.trackIndex + up;
            copies.add(n);
            entries.add(new AddClipsCommand.Entry(n, n.trackIndex));
        }
        ClipGrouping.remapForCopy(copies, c -> c.groupId, (c, id) -> c.groupId = id);
        rec.run(new AddClipsCommand(tl, entries, null));
        return clipsResult(copies);
    }

    private static JsonObject join(JsonObject args, McpEditor e, McpCtx ctx, McpOps.Recorder rec) {
        Clip[] two = ClipCombiner.inTimelineOrder(clip(args, "first", e, ctx), clip(args, "second", e, ctx));
        if (two[0] == two[1]) throw bad("Give two different clips.");
        int fps = e.mcpVideoSettings().frameRate;
        ClipCombiner.Plan plan = ClipCombiner.plan(two[0], two[1], fps);
        if (!plan.ok()) throw bad("These clips can't be joined (" + plan.refusal.name().toLowerCase(Locale.ROOT).replace('_', ' ') + ").");
        ClipCombiner.Policy policy = ClipCombiner.Policy.SAME;
        if (!plan.differences.isEmpty()) {
            List<String> labels = new ArrayList<>();
            for (ClipCombiner.Difference d : plan.differences) labels.add(d.label);
            String look = choice(args, "look", null, Arrays.asList("first", "second", "hold"));
            if (look == null) throw bad("The clips differ in: " + String.join(", ", labels) + ". Say with \"look\" which one the joined clip gets: first, second" + (plan.canHold ? " or hold" : "") + ".");
            if (look.equals("hold") && !plan.canHold) throw bad("\"hold\" only works for what can have keyframes. They differ in: " + String.join(", ", labels) + ".");
            policy = ClipCombiner.Policy.valueOf(look.toUpperCase(Locale.ROOT));
        }
        Clip merged = ClipCombiner.combine(two[0], two[1], policy, fps);
        if (!ClipCombiner.fits(e.mcpTimeline(), two[0], two[1], merged, fps)) throw bad("The joined clip would run into the next clip.");
        if (merged.uid == null) merged.uid = Timeline.newId();
        rec.run(new CombineClipsCommand(e.mcpTimeline(), two[0], two[1], merged, null));
        return clipsResult(Collections.singletonList(merged));
    }

    private static JsonObject canvas(JsonObject args, McpEditor e, McpOps.Recorder rec) {
        VideoSettings v = e.mcpVideoSettings();
        int w = Math.round(num(args, "width", v.videoWidth, 16, 8192)) / 2 * 2, h = Math.round(num(args, "height", v.videoHeight, 16, 8192)) / 2 * 2;
        int fps = Math.round(num(args, "frameRate", v.frameRate, 1, 240));
        boolean fill = bool(args, "stretchToFill", v.isStretchToFull);
        int[] old = {v.videoWidth, v.videoHeight, v.frameRate};
        boolean oldFill = v.isStretchToFull;
        if (w != old[0] || h != old[1] || fps != old[2] || fill != oldFill) {
            rec.run(new PropertyChangeCommand("AI: canvas", () -> { v.videoWidth = w; v.videoHeight = h; v.frameRate = fps; v.isStretchToFull = fill; e.mcpSettingsChanged(); },
                    () -> { v.videoWidth = old[0]; v.videoHeight = old[1]; v.frameRate = old[2]; v.isStretchToFull = oldFill; e.mcpSettingsChanged(); }));
        }
        JsonObject o = new JsonObject();
        o.addProperty("width", w);
        o.addProperty("height", h);
        o.addProperty("frameRate", fps);
        return o;
    }

    // ── what the arguments name ───────────────────────────────────────────────────────────────────────

    static Clip clip(JsonObject args, String key, McpEditor e, McpCtx ctx) {
        String id = str(args, key, null);
        Clip c = ctx.ids.find(id, e.mcpTimeline().getAllClips());
        if (c == null) throw bad("No clip with id \"" + id + "\" (\"" + key + "\"). Call get_timeline for the current ids.");
        return c;
    }

    /** "ids", or a single "id". */
    static List<Clip> clips(JsonObject args, McpEditor e, McpCtx ctx) {
        if (!has(args, "ids")) return new ArrayList<>(Collections.singletonList(clip(args, "id", e, ctx)));
        List<Clip> all = e.mcpTimeline().getAllClips(), out = new ArrayList<>();
        for (JsonElement x : array(args.get("ids"), "ids", 2000)) {
            String id = x.isJsonPrimitive() ? x.getAsString() : null;
            Clip c = ctx.ids.find(id, all);
            if (c == null) throw bad("No clip with id \"" + id + "\". Call get_timeline for the current ids.");
            if (!out.contains(c)) out.add(c);
        }
        if (out.isEmpty()) throw bad("\"ids\" is empty.");
        return out;
    }

    private static Track track(JsonObject args, McpEditor e, McpCtx ctx) {
        String id = str(args, "track", null);
        Track t = ctx.ids.find(id, e.mcpTimeline().tracks);
        if (t == null) throw bad("No track with id \"" + id + "\". get_timeline shows the track ids.");
        return t;
    }

    private static int newTrack(JsonObject args, String key, Timeline tl) { return Math.round(num(args, key, 0, 0, tl.tracks.size())); }

    static ProjectLibrary.Item media(String name, McpEditor e) {
        if (!McpSettings.get().mayUse(e.mcpProjectPath(), name)) throw bad("The user has not allowed AI apps to use the project's media (Settings > AI (MCP) > Media). You can ask them for files with import_media.");
        for (ProjectLibrary.Item it : ProjectLibrary.scan(e.mcpProjectPath())) if (it.name.equals(name)) return it;
        throw bad("No media named \"" + name + "\" in the project. Call list_media.");
    }

    static ProjectLibrary.Probe probe(ProjectLibrary.Item file) {
        MediaHelper.MediaInfo i = MediaHelper.probeMediaInfo(file.file.getAbsolutePath());
        return new ProjectLibrary.Probe(file.kind, i.duration, i.width, i.height, i.hasAudio);
    }

    static JsonObject clipsResult(List<Clip> clips) {
        JsonArray all = new JsonArray();
        for (Clip c : clips) {
            JsonObject o = new JsonObject();
            o.addProperty("clipId", c.uid);
            o.addProperty("trackIndex", c.trackIndex);
            o.addProperty("startSeconds", r(c.startTime));
            o.addProperty("durationSeconds", r(c.duration));
            all.add(o);
        }
        JsonObject out = new JsonObject();
        out.add("clips", all);
        return out;
    }

    private static JsonObject trackResult(Track t) {
        JsonObject o = new JsonObject();
        o.addProperty("trackId", t.uid);
        o.addProperty("index", t.timelineIndex);
        o.addProperty("clips", t.clips.size());
        return o;
    }

    /** Clips that lie over each other on one track, which the editor draws wrongly: the AI is told right away. */
    static JsonArray overlaps(Timeline tl) {
        JsonArray out = new JsonArray();
        for (Track t : tl.tracks) {
            List<Clip> sorted = new ArrayList<>(t.clips);
            sorted.sort((a, b) -> Float.compare(a.startTime, b.startTime));
            for (int i = 1; i < sorted.size(); i++) {
                Clip a = sorted.get(i - 1), b = sorted.get(i);
                float over = a.startTime + a.duration - b.startTime;
                if (over <= 0.02f) continue;
                out.add("Clips " + a.uid + " and " + b.uid + " overlap by " + r(over) + " s on track " + t.timelineIndex + ": move or trim one of them.");
                if (out.size() >= 5) return out;
            }
        }
        return out;
    }
}
