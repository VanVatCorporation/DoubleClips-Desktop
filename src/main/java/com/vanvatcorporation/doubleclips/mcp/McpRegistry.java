package com.vanvatcorporation.doubleclips.mcp;

import java.util.ArrayList;
import java.util.List;

/** The editor windows that are open; the most recently focused one is the project the AI works on. JavaFX thread only. */
public final class McpRegistry {
    private McpRegistry() {}

    private static final List<McpEditor> EDITORS = new ArrayList<>();

    public static void register(McpEditor editor) {
        EDITORS.remove(editor);
        EDITORS.add(editor);
    }

    public static void unregister(McpEditor editor) { EDITORS.remove(editor); }

    /** The editor the user touched last, or null when no project is open. */
    public static McpEditor active() { return EDITORS.isEmpty() ? null : EDITORS.get(EDITORS.size() - 1); }

    public static List<McpEditor> all() { return new ArrayList<>(EDITORS); }
}
