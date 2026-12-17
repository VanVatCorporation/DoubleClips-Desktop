package com.vanvatcorporation.doubleclips.mcp;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Handles for clips and tracks, so an AI can name what it saw earlier ("c12"). They hold while the project is open; projects don't
 * store ids yet (a persisted id comes with the version-control format), so they are made on first sight. JavaFX thread only.
 */
final class McpIds {
    private final Map<Object, String> ids = new IdentityHashMap<>();
    private int next = 1;

    String of(Object item, String prefix) {
        return ids.computeIfAbsent(item, k -> prefix + (next++));
    }

    /** The item that has this id among {@code candidates}, or null. */
    <T> T find(String id, Iterable<T> candidates) {
        if (id == null) return null;
        for (T item : candidates) if (id.equals(ids.get(item))) return item;
        return null;
    }
}
