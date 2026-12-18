package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.ProjectGson;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One whole version of the timeline, taken apart into what a version control needs: the tracks in order (by id), the clips of each
 * track in order (by id), every clip as canonical JSON with its hash, and the canvas settings.
 *
 * <p>Stored form (see {@link VcsStore}): a "tree" object {@code {v, settings, tracks:[{uid, muted, clips:[hash...]}]}}, a blob per
 * clip and one for the settings. A clip that did not change keeps its hash, so a new version only writes what changed.
 */
public final class Snap {
    public static final int FORMAT = 1;

    public static final class TrackSnap {
        public String uid;
        public boolean muted;
        public final List<ClipSnap> clips = new ArrayList<>();
    }

    public static final class ClipSnap {
        public final String uid;
        public final JsonObject json;
        public final String hash;
        public ClipSnap(JsonObject json) {
            this.json = json;
            this.uid = Canon.str(json, "uid");
            this.hash = Canon.hash(json);
        }
        public String name() {
            String n = Canon.str(json, "clipName");
            if (n != null) return n;
            String text = Canon.str(json, "textContent");
            return text != null ? text : "clip";
        }
    }

    public JsonObject settings = new JsonObject();
    public final List<TrackSnap> tracks = new ArrayList<>();

    // ---- from / to the live project ------------------------------------------------------------------

    public static Snap of(Timeline timeline, VideoSettings settings) {
        timeline.ensureIds();
        Snap s = new Snap();
        if (settings != null) s.settings = ProjectGson.forSave().toJsonTree(settings).getAsJsonObject();
        for (Track t : timeline.tracks) {
            TrackSnap ts = new TrackSnap();
            ts.uid = t.uid;
            ts.muted = t.muted;
            if (t.clips != null) for (Clip c : t.clips) ts.clips.add(new ClipSnap(ClipSnapshot.capture(c)));
            s.tracks.add(ts);
        }
        return s;
    }

    /** A clip entry from its JSON. */
    public static ClipSnap ofJson(JsonObject json) { return new ClipSnap(json); }

    /** The clips by id, in timeline order. */
    public Map<String, ClipSnap> clipsById() {
        Map<String, ClipSnap> m = new LinkedHashMap<>();
        for (TrackSnap t : tracks) for (ClipSnap c : t.clips) m.put(c.uid, c);
        return m;
    }

    /** The id of the track that holds a clip, by clip id. */
    public Map<String, String> trackOfClip() {
        Map<String, String> m = new LinkedHashMap<>();
        for (TrackSnap t : tracks) for (ClipSnap c : t.clips) m.put(c.uid, t.uid);
        return m;
    }

    /**
     * Puts this version into the live timeline, in place: a clip that is already there and unchanged is left alone (its views stay),
     * a changed one gets its fields written back, a missing one is made, one that is no longer there is dropped. Tracks match by id.
     * The canvas settings are not touched (changing the canvas under an open editor is the user's choice, not a version switch).
     */
    public void applyTo(Timeline timeline) {
        Map<String, Clip> liveClips = new LinkedHashMap<>();
        Map<String, Track> liveTracks = new LinkedHashMap<>();
        timeline.ensureIds();
        for (Track t : timeline.tracks) {
            liveTracks.put(t.uid, t);
            if (t.clips != null) for (Clip c : t.clips) liveClips.put(c.uid, c);
        }
        List<Track> result = new ArrayList<>();
        for (TrackSnap ts : tracks) {
            Track t = liveTracks.get(ts.uid);
            if (t == null) { t = new Track(); t.uid = ts.uid; }
            t.muted = ts.muted;
            List<Clip> clips = new ArrayList<>();
            for (ClipSnap cs : ts.clips) {
                Clip c = liveClips.get(cs.uid);
                if (c == null) c = ClipSnapshot.create(cs.json);
                else if (!Canon.hash(ClipSnapshot.capture(c)).equals(cs.hash)) ClipSnapshot.apply(c, cs.json);
                clips.add(c);
            }
            t.clips = clips;
            result.add(t);
        }
        timeline.tracks.clear();
        timeline.tracks.addAll(result);
        timeline.reloadTrackIndex();
        for (Track t : timeline.tracks) for (Clip c : t.clips) c.trackIndex = t.timelineIndex;
        timeline.recalculateDuration();
    }

    // ---- stored form ---------------------------------------------------------------------------------

    /** The tree object (what a commit points at); the blobs go through {@code sink}. */
    public JsonObject store(java.util.function.Function<JsonElement, String> sink) {
        JsonObject tree = new JsonObject();
        tree.addProperty("v", FORMAT);
        tree.addProperty("settings", sink.apply(settings));
        JsonArray ta = new JsonArray();
        for (TrackSnap t : tracks) {
            JsonObject to = new JsonObject();
            to.addProperty("uid", t.uid);
            to.addProperty("muted", t.muted);
            JsonArray ca = new JsonArray();
            for (ClipSnap c : t.clips) ca.add(sink.apply(c.json));
            to.add("clips", ca);
            ta.add(to);
        }
        tree.add("tracks", ta);
        return tree;
    }

    /** Reads a tree object back; blobs come from {@code source} (hash to JSON). */
    public static Snap load(JsonObject tree, java.util.function.Function<String, JsonObject> source) {
        Snap s = new Snap();
        String sh = Canon.str(tree, "settings");
        if (sh != null) s.settings = source.apply(sh);
        for (JsonElement te : tree.getAsJsonArray("tracks")) {
            JsonObject to = te.getAsJsonObject();
            TrackSnap ts = new TrackSnap();
            ts.uid = Canon.str(to, "uid");
            ts.muted = to.has("muted") && to.get("muted").getAsBoolean();
            for (JsonElement ce : to.getAsJsonArray("clips")) ts.clips.add(new ClipSnap(source.apply(ce.getAsString())));
            s.tracks.add(ts);
        }
        return s;
    }

    /** A hash of the whole version: two timelines with the same hash are the same. */
    public String treeHash() {
        return Canon.hash(store(Canon::hash));
    }

}
