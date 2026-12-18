package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.JsonObject;
import com.google.gson.annotations.Expose;
import com.vanvatcorporation.doubleclips.ProjectGson;
import com.vanvatcorporation.doubleclips.data.editing.Clip;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * A clip as stored: its @Expose fields (the same ones the project file holds), and the way back in. One generic command can
 * undo any change to a clip with it, and a version restores a clip with it. The Clip object stays the same (the timeline and its
 * views hold it): only its fields are written back.
 */
public final class ClipSnapshot {
    private ClipSnapshot() {}

    /** The clip as JSON, including its id and position-independent fields (trackIndex is where it sits, not what it is). */
    public static JsonObject capture(Clip clip) {
        JsonObject o = ProjectGson.forSave().toJsonTree(clip).getAsJsonObject();
        o.remove("trackIndex");
        return o;
    }

    /** A new clip from a snapshot. */
    public static Clip create(JsonObject snapshot) {
        Clip c = ProjectGson.forLoad().fromJson(snapshot, Clip.class);
        c.filterNullAfterLoad();
        return c;
    }

    /** Writes every stored field of the snapshot back into {@code clip}; its id and its track stay. */
    public static void apply(Clip clip, JsonObject snapshot) {
        Clip copy = create(snapshot);
        for (Field f : Clip.class.getDeclaredFields()) {
            int m = f.getModifiers();
            if (Modifier.isStatic(m) || Modifier.isTransient(m) || f.isSynthetic()) continue;
            if (f.getAnnotation(Expose.class) == null) continue;
            if (f.getName().equals("uid") || f.getName().equals("trackIndex")) continue;
            try {
                f.setAccessible(true);
                f.set(clip, f.get(copy));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot restore " + f.getName(), e);
            }
        }
        clip.setUnknownKeys(copy.getUnknownKeys());   // another platform's fields come along
    }
}
