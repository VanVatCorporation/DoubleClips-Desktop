package com.vanvatcorporation.doubleclips.ui;

import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.stage.Window;
import org.lwjgl.system.JNI;
import org.lwjgl.system.macosx.ObjCRuntime;

/**
 * macOS: Control-Command-Space in any text field opens the system's "Emoji &amp; Symbols". A native app gets that from its Edit menu;
 * JavaFX has no such item, so the key does nothing. What is picked arrives like typed text. Windows needs nothing: its own
 * Windows-key panel works in every app.
 */
public final class EmojiPicker {
    private static final KeyCombination KEYS = KeyCombination.valueOf("Ctrl+Meta+SPACE");
    private static boolean installed;

    private EmojiPicker() { }

    /** For every window there is and will be, dialogs too. On the FX thread. */
    public static void install() {
        if (installed || !System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac")) return;
        installed = true;
        Window.getWindows().forEach(EmojiPicker::watch);
        Window.getWindows().addListener((ListChangeListener<Window>) c -> {
            while (c.next()) c.getAddedSubList().forEach(EmojiPicker::watch);
        });
    }

    private static void watch(Window w) {
        if (w.getProperties().put("doubleclips.emoji", true) != null) return;       // shown again after being hidden
        w.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (!KEYS.match(e) || !typing(w.getScene())) return;
            e.consume();
            show();
        });
    }

    private static boolean typing(Scene scene) {
        for (Node n = scene == null ? null : scene.getFocusOwner(); n != null; n = n.getParent()) {
            if (n instanceof TextInputControl) return ((TextInputControl) n).isEditable();
            if (n instanceof Spinner) return ((Spinner<?>) n).isEditable();
            if (n instanceof ComboBox) return ((ComboBox<?>) n).isEditable();
        }
        return false;
    }

    /** {@code [NSApp orderFrontCharacterPalette:nil]}. The FX thread is the app's main thread on macOS. */
    static void show() {
        try {
            long send = ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend");
            long app = JNI.invokePPP(ObjCRuntime.objc_getClass("NSApplication"), ObjCRuntime.sel_getUid("sharedApplication"), send);
            JNI.invokePPPV(app, ObjCRuntime.sel_getUid("orderFrontCharacterPalette:"), 0L, send);
        } catch (RuntimeException | LinkageError e) {
            System.err.println("[Emoji] The picker could not be opened: " + e);
        }
    }
}
