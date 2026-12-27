package com.vanvatcorporation.doubleclips;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Reads the editor's code from the jars while the main window is up: the first project of a run took a second longer to open than the next
 * ones, a third of it for this. The classes are only LOADED, never initialized: no code of theirs runs here, so nothing can wait for the
 * UI thread. /editor-classes.txt names them (a name that is gone does no harm).
 */
final class EditorPreload {
    private EditorPreload() { }

    static void start() {
        Thread t = new Thread(() -> {
            try (var in = EditorPreload.class.getResourceAsStream("/editor-classes.txt")) {
                if (in == null) return;
                BufferedReader names = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String name; (name = names.readLine()) != null; ) {
                    try { Class.forName(name, false, EditorPreload.class.getClassLoader()); }
                    catch (ClassNotFoundException | LinkageError ignored) { }      // another platform's or version's
                }
            } catch (java.io.IOException ignored) { }
        }, "editor-preload");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }
}
