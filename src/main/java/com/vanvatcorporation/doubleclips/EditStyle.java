package com.vanvatcorporation.doubleclips;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.data.storage.StorageHelper;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An editing style learned from a project: a guide in plain words (written by the AI, the user can change it), what was counted in the
 * edit, and - when wanted - the edit itself, so it can be laid over other footage. A JSON file the user can share:
 *
 * <pre>
 * { "format": "openeditz-edit-style", "version": 1, "name": "...", "savedAt": ms, "guide": "text",
 *   "patterns": { ... }, "canvas": { "width", "height", "frameRate" },
 *   "clips": [ the clips' project JSON, in time order ], "sourceStarts": [ seconds into its file, per clip ] }
 * </pre>
 *
 * Like in a clip preset, the files are not in it: clips that played the same file share a name ("media-1"). A style from someone else is
 * cleaned the same way (see ClipPreset): no FFmpeg commands, no paths.
 */
public final class EditStyle {
    public static final String FORMAT = "openeditz-edit-style";
    public static final int VERSION = 1;
    public static final String SUFFIX = ".style.json";
    public static final int MAX_CHARS = 24 * 1024 * 1024, MAX_CLIPS = 3000, MAX_GUIDE = 60000;

    /** English, for I18n / the user. */
    public static final class StyleException extends Exception {
        private static final long serialVersionUID = 1L;
        public StyleException(String message) { super(message); }
    }

    /** A file the edit played, to be replaced by one of the new project's. */
    public static final class Slot {
        public final String id;
        public final ClipType type;
        public int clips;
        /** The most seconds of it one clip plays. */
        public double longest;
        Slot(String id, ClipType type) { this.id = id; this.type = type; }
    }

    public final String name;
    public final JsonObject json;

    private EditStyle(JsonObject json) {
        this.json = json;
        this.name = ClipPreset.str(json, "name");
    }

    public String guide() { return ClipPreset.str(json, "guide"); }
    public long savedAt() { return (long) ClipPreset.num(json, "savedAt", 0); }
    public JsonObject patterns() { return json.has("patterns") && json.get("patterns").isJsonObject() ? json.getAsJsonObject("patterns") : new JsonObject(); }
    public JsonObject canvas() { return json.has("canvas") && json.get("canvas").isJsonObject() ? json.getAsJsonObject("canvas") : new JsonObject(); }
    /** Empty for a style that is only a guide. */
    public JsonArray clips() { return json.has("clips") ? json.getAsJsonArray("clips") : new JsonArray(); }
    public String text() { return PRETTY.toJson(json); }

    /** A timeline's clips in the order they appear; clip number 1 is the first of them. */
    public static List<Clip> inOrder(Timeline timeline) {
        List<Clip> all = timeline.getAllClips();
        all.sort((a, b) -> a.startTime != b.startTime ? Float.compare(a.startTime, b.startTime) : Integer.compare(a.trackIndex, b.trackIndex));
        return all;
    }

    /** The slot of every clip that plays a file; the same file is the same slot. */
    public static Map<Clip, String> slotsOf(List<Clip> clips) {
        Map<String, String> ids = new LinkedHashMap<>();
        Map<Clip, String> out = new java.util.IdentityHashMap<>();
        for (Clip c : clips) {
            if (c.type != ClipType.VIDEO && c.type != ClipType.IMAGE && c.type != ClipType.AUDIO) continue;
            out.put(c, ids.computeIfAbsent(c.type + "|" + c.getClipName(), k -> "media-" + (ids.size() + 1)));
        }
        return out;
    }

    /** {@code timeline} null = only the guide and the patterns. */
    public static EditStyle make(String name, String guide, JsonObject patterns, Timeline timeline, VideoSettings settings, long now) throws StyleException {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("version", VERSION);
        o.addProperty("name", name);
        o.addProperty("savedAt", now);
        o.addProperty("guide", guide);
        o.add("patterns", patterns);
        JsonObject canvas = new JsonObject();
        canvas.addProperty("width", settings.videoWidth);
        canvas.addProperty("height", settings.videoHeight);
        canvas.addProperty("frameRate", settings.frameRate);
        o.add("canvas", canvas);
        if (timeline != null) {
            List<Clip> ordered = inOrder(timeline);
            Map<Clip, String> slots = slotsOf(ordered);
            Map<String, String> videos = new LinkedHashMap<>();
            for (Clip c : ordered) if (c.type == ClipType.VIDEO) videos.put(c.getClipName(), slots.get(c));
            JsonArray clips = new JsonArray(), starts = new JsonArray();
            Gson gson = ProjectGson.forSave();
            for (Clip c : ordered) {
                JsonObject j = gson.toJsonTree(c).getAsJsonObject();
                starts.add(slots.containsKey(c) ? c.startClipTrim : 0f);
                if (slots.containsKey(c)) {
                    j.addProperty("clipName", slots.get(c));
                    double footage = c.type == ClipType.IMAGE ? c.duration : c.timeMapSnapshot().sourceOffset(c.duration);
                    j.addProperty("originalDuration", Math.max(0.05, footage));
                }
                if (c.motionTracking != null) {
                    String target = videos.get(c.motionTracking.target);
                    if (target == null) j.remove("motionTracking");      // the movement itself is in the keyframes
                    else j.getAsJsonObject("motionTracking").addProperty("target", target);
                }
                clips.add(j);
            }
            if (clips.size() > MAX_CLIPS) throw new StyleException(I18n.t("This project has too many clips for a style."));
            o.add("clips", clips);
            o.add("sourceStarts", starts);
        }
        return parse(o.toString());       // the same cleaning a shared file gets
    }

    public static EditStyle parse(String text) throws StyleException {
        final String not = "This file is not an editing style.";
        if (text == null || text.length() > MAX_CHARS) throw new StyleException(I18n.t("This style file is too big."));
        try {
            JsonObject in = JsonParser.parseString(text).getAsJsonObject();
            if (!FORMAT.equals(ClipPreset.str(in, "format"))) throw new StyleException(not);
            if (ClipPreset.num(in, "version", 1) > VERSION) throw new StyleException(I18n.t("This style was made with a newer version of the app. Update the app to use it."));
            JsonObject o = new JsonObject();
            o.addProperty("format", FORMAT);
            o.addProperty("version", VERSION);
            o.addProperty("name", cleanName(ClipPreset.str(in, "name")));
            o.addProperty("savedAt", (long) ClipPreset.num(in, "savedAt", 0));
            o.addProperty("guide", cleanGuide(ClipPreset.str(in, "guide")));
            o.add("patterns", in.has("patterns") && in.get("patterns").isJsonObject() ? in.getAsJsonObject("patterns").deepCopy() : new JsonObject());
            JsonObject canvas = new JsonObject(), given = in.has("canvas") && in.get("canvas").isJsonObject() ? in.getAsJsonObject("canvas") : new JsonObject();
            canvas.addProperty("width", (int) bounded(ClipPreset.num(given, "width", 1080), 16, 16384));
            canvas.addProperty("height", (int) bounded(ClipPreset.num(given, "height", 1920), 16, 16384));
            canvas.addProperty("frameRate", (int) bounded(ClipPreset.num(given, "frameRate", 30), 1, 480));
            o.add("canvas", canvas);
            if (in.has("clips") && in.get("clips").isJsonArray() && in.getAsJsonArray("clips").size() > 0) {
                JsonArray raw = in.getAsJsonArray("clips"), clips = new JsonArray(), starts = new JsonArray();
                JsonArray from = in.has("sourceStarts") && in.get("sourceStarts").isJsonArray() ? in.getAsJsonArray("sourceStarts") : new JsonArray();
                if (raw.size() > MAX_CLIPS) throw new StyleException(I18n.t("This style file is too big."));
                for (int i = 0; i < raw.size(); i++) {
                    JsonObject c;
                    try { c = ClipPreset.cleanInPlace(raw.get(i).getAsJsonObject()); } catch (ClipPreset.PresetException e) { throw new StyleException(not); }
                    ProjectGson.forLoad().fromJson(c, Clip.class);        // a clip nobody can read must not get this far
                    clips.add(c);
                    double at = i < from.size() ? from.get(i).getAsDouble() : 0;
                    starts.add(at >= 0 && at < 1e7 ? at : 0);
                }
                o.add("clips", clips);
                o.add("sourceStarts", starts);
            }
            return new EditStyle(o);
        } catch (RuntimeException | StackOverflowError e) {
            throw new StyleException(not);
        }
    }

    private static double bounded(double v, double min, double max) { return Math.max(min, Math.min(max, v)); }

    public static String cleanName(String name) {
        String s = name == null ? "" : name.replaceAll("\\p{Cntrl}", " ").trim();
        if (s.length() > 80) s = s.substring(0, 80).trim();
        return s.isEmpty() ? "Style" : s;
    }

    private static String cleanGuide(String guide) {
        String s = guide.replace("\r\n", "\n").replaceAll("[\\p{Cntrl}&&[^\n\t]]", "");
        return s.length() > MAX_GUIDE ? s.substring(0, MAX_GUIDE) : s;
    }

    /** The same style with another name and guide. */
    public EditStyle with(String newName, String newGuide) {
        JsonObject o = json.deepCopy();
        o.addProperty("name", cleanName(newName));
        o.addProperty("guide", cleanGuide(newGuide));
        return new EditStyle(o);
    }

    public List<Slot> slots() {
        Map<String, Slot> found = new LinkedHashMap<>();
        for (JsonElement e : clips()) {
            JsonObject c = e.getAsJsonObject();
            if (!ClipPreset.isMedia(c)) continue;
            ClipType type = ClipType.valueOf(ClipPreset.str(c, "type"));
            Slot s = found.computeIfAbsent(type + "|" + ClipPreset.str(c, "clipName"), k -> new Slot(ClipPreset.str(c, "clipName"), type));
            s.clips++;
            s.longest = Math.max(s.longest, ClipPreset.num(c, "originalDuration", 0));
        }
        return new ArrayList<>(found.values());
    }

    /** The edit as a timeline of its own (new clips every time; their files are the slots' names), or an empty one. */
    public Timeline timeline() {
        Timeline t = new Timeline();
        Gson gson = ProjectGson.forLoad();
        for (JsonElement e : clips()) {
            Clip c = gson.fromJson(e.getAsJsonObject().deepCopy(), Clip.class);
            c.filterNullAfterLoad();
            c.uid = null;
            while (t.tracks.size() <= c.trackIndex) t.addTrack(new Track());
            t.tracks.get(c.trackIndex).clips.add(c);
        }
        t.recalculateDuration();
        return t;
    }

    /** Seconds into its file where clip number {@code index} (0 = the first in the file) started. */
    public double sourceStart(int index) {
        JsonArray a = json.has("sourceStarts") ? json.getAsJsonArray("sourceStarts") : new JsonArray();
        return index < a.size() ? a.get(index).getAsDouble() : 0;
    }

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    // ---- the user's styles --------------------------------------------------------------------------------

    /** The styles saved on this computer, one file each. Safe from any thread. */
    public static final class Library {
        private final File folder;
        /** Told after every change (on the thread that made it). */
        private final List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
        private static Library shared;

        public Library(File folder) { this.folder = folder; }

        public static synchronized Library shared() {
            if (shared == null) shared = new Library(new File(StorageHelper.getAppDirectory(), "edit-styles"));
            return shared;
        }

        public void onChange(Runnable listener) { listeners.add(listener); }
        public void removeListener(Runnable listener) { listeners.remove(listener); }

        /** The newest first; a file that can't be read is left out, not deleted. */
        public synchronized List<EditStyle> list() {
            List<EditStyle> out = new ArrayList<>();
            File[] files = folder.listFiles((d, n) -> n.endsWith(SUFFIX));
            if (files != null) for (File f : files) try { out.add(read(f)); } catch (StyleException damaged) { /* not shown */ }
            out.sort((a, b) -> a.savedAt() != b.savedAt() ? Long.compare(b.savedAt(), a.savedAt()) : a.name.compareToIgnoreCase(b.name));
            return out;
        }

        public static EditStyle read(File f) throws StyleException {
            try {
                if (f.length() > MAX_CHARS * 4L) throw new StyleException(I18n.t("This style file is too big."));
                return parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new StyleException(I18n.t("The file could not be read."));
            }
        }

        public synchronized EditStyle find(String name) {
            for (EditStyle s : list()) if (s.name.equalsIgnoreCase(name == null ? "" : name.trim())) return s;
            return null;
        }

        /** Adds a style; a taken name gets " (2)". */
        public EditStyle add(EditStyle style) throws StyleException {
            EditStyle stored = style;
            synchronized (this) {
                for (int i = 2; find(stored.name) != null || file(stored.name).exists(); i++) {
                    String end = " (" + i + ")", base = style.name.length() + end.length() > 80 ? style.name.substring(0, 80 - end.length()) : style.name;
                    stored = style.with(base + end, style.guide());
                }
                write(stored);
            }
            listeners.forEach(Runnable::run);
            return stored;
        }

        /** Puts {@code now} in the place of {@code old}; its name must be free. */
        public void replace(EditStyle old, EditStyle now) throws StyleException {
            synchronized (this) {
                boolean renamed = !old.name.equalsIgnoreCase(now.name);
                if (renamed && find(now.name) != null) throw new StyleException(I18n.t("There is already a style with this name."));
                File before = holding(old);
                File target = write(now);
                if (before != null && !before.getName().equalsIgnoreCase(target.getName())) before.delete();
            }
            listeners.forEach(Runnable::run);
        }

        public void delete(EditStyle style) {
            synchronized (this) {
                File f = holding(style);
                if (f != null) f.delete();
            }
            listeners.forEach(Runnable::run);
        }

        private File holding(EditStyle style) {
            File[] files = folder.listFiles((d, n) -> n.endsWith(SUFFIX));
            if (files != null) for (File f : files) try { if (read(f).name.equalsIgnoreCase(style.name)) return f; } catch (StyleException ignored) { /* another one */ }
            return null;
        }

        public static String fileName(String name) {
            String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("^[. ]+|[. ]+$", "");
            return (s.isEmpty() ? "Style" : s) + SUFFIX;
        }

        private File file(String name) { return new File(folder, fileName(name)); }

        /** Beside the target first, so a full disk never leaves half a style. */
        private File write(EditStyle style) throws StyleException {
            File target = file(style.name), part = new File(folder, target.getName() + ".part");
            try {
                Files.createDirectories(folder.toPath());
                Files.write(part.toPath(), style.text().getBytes(StandardCharsets.UTF_8));
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                return target;
            } catch (IOException e) {
                part.delete();
                throw new StyleException(I18n.t("The style could not be saved."));
            }
        }
    }
}
