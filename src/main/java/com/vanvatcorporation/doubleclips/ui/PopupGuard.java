package com.vanvatcorporation.doubleclips.ui;

import javafx.scene.control.ContextMenu;

/**
 * One context menu at a time. JavaFX does not always auto-hide a ContextMenu when another is opened by a right-click (a trackpad
 * Ctrl+click on macOS never reaches the auto-hide filter), so menus piled up. Every menu made through {@link #menu()} hides the
 * previous one the moment it shows, and {@link #hideCurrent()} closes whatever is open (call it on any press that is not on a menu).
 */
public final class PopupGuard {
    private static ContextMenu current;

    private PopupGuard() { }

    /** A new ContextMenu that closes the one open before it. */
    public static ContextMenu menu() {
        ContextMenu menu = new ContextMenu();
        menu.showingProperty().addListener((o, was, now) -> {
            if (now) {
                if (current != null && current != menu && current.isShowing()) current.hide();
                current = menu;
            } else if (current == menu) {
                current = null;
            }
        });
        return menu;
    }

    public static void hideCurrent() {
        if (current != null && current.isShowing()) current.hide();
        current = null;
    }
}
