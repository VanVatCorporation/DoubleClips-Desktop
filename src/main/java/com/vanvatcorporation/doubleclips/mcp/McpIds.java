package com.vanvatcorporation.doubleclips.mcp;

/**
 * The ids an AI names clips and tracks by: the stable ids the project file stores, so they survive closing the project, other
 * devices and version restores. JavaFX thread only.
 */
final class McpIds {
    /** The id of a clip or a track: the stable one the project stores (see Timeline.ensureIds). */
    String of(Object item, String prefix) {
        if (item instanceof com.vanvatcorporation.doubleclips.data.editing.Clip) {
            com.vanvatcorporation.doubleclips.data.editing.Clip c = (com.vanvatcorporation.doubleclips.data.editing.Clip) item;
            if (c.uid == null) c.uid = com.vanvatcorporation.doubleclips.data.editing.Timeline.newId();
            return c.uid;
        }
        if (item instanceof com.vanvatcorporation.doubleclips.data.editing.Track) {
            com.vanvatcorporation.doubleclips.data.editing.Track t = (com.vanvatcorporation.doubleclips.data.editing.Track) item;
            if (t.uid == null) t.uid = com.vanvatcorporation.doubleclips.data.editing.Timeline.newId();
            return t.uid;
        }
        throw new IllegalArgumentException("No id for " + item);
    }

    /** The item that has this id among {@code candidates}, or null. */
    <T> T find(String id, Iterable<T> candidates) {
        if (id == null) return null;
        for (T item : candidates) {
            String own = item instanceof com.vanvatcorporation.doubleclips.data.editing.Clip ? ((com.vanvatcorporation.doubleclips.data.editing.Clip) item).uid
                    : item instanceof com.vanvatcorporation.doubleclips.data.editing.Track ? ((com.vanvatcorporation.doubleclips.data.editing.Track) item).uid : null;
            if (id.equals(own)) return item;
        }
        return null;
    }
}
