package com.vanvatcorporation.doubleclips.ui;

import com.sun.glass.ui.Application;
import com.sun.glass.ui.Menu;
import com.sun.glass.ui.MenuItem;
import com.sun.glass.events.KeyEvent;
import com.vanvatcorporation.doubleclips.i18n.I18n;

import java.lang.reflect.Field;
import java.util.List;

/**
 * macOS: the app's own menu, the bold one left of File. JavaFX makes it with Hide / Quit "com.vanvatcorporation....DoubleClipsDesktop"
 * and has no public way to change it, so this goes through its window toolkit: the app's real name, About, and Settings with Command-comma.
 * It lives in a class of its own, touched on macOS only. A JavaFX that changed inside leaves the plain menu ({@link #install} is false).
 */
final class MacAppMenu {
    private static MenuItem about, settings;

    private MacAppMenu() { }

    /** Puts the items in (the first time) and gives every title the current language. On the FX thread, after the first menu bar is up. */
    static boolean install(Runnable onAbout, Runnable onSettings) {
        try {
            Application app = Application.GetApplication();
            Field field = app.getClass().getDeclaredField("appleMenu");
            field.setAccessible(true);
            Menu menu = (Menu) field.get(app);
            if (menu == null) return false;
            if (about == null) {
                List<Object> own = menu.getItems();     // Hide, Hide Others, Show All, separator (null), Quit
                if (own.size() != 5 || !(own.get(0) instanceof MenuItem) || !(own.get(4) instanceof MenuItem)) return false;
                MenuItem newAbout = app.createMenuItem("", callback(onAbout));
                MenuItem newSettings = app.createMenuItem("", callback(onSettings), KeyEvent.VK_COMMA, KeyEvent.MODIFIER_COMMAND);
                List<Object> hideAndQuit = new java.util.ArrayList<>(own);
                while (!menu.getItems().isEmpty()) menu.remove(menu.getItems().size() - 1);   // a separator can only be added at the end
                for (MenuItem item : new MenuItem[]{newAbout, MenuItem.Separator, newSettings, MenuItem.Separator}) menu.add(item);
                for (Object item : hideAndQuit) menu.add((MenuItem) item);
                about = newAbout;
                settings = newSettings;
            }
            about.setTitle(I18n.f("About %s", AppMenus.APP_NAME));
            settings.setTitle(I18n.t("Settings..."));
            List<Object> items = menu.getItems();
            title(items.get(4), I18n.f("Hide %s", AppMenus.APP_NAME));
            title(items.get(5), I18n.t("Hide others"));
            title(items.get(6), I18n.t("Show all"));
            title(items.get(8), I18n.f("Quit %s", AppMenus.APP_NAME));
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.err.println("[Menu] The macOS app menu stays as it is: " + e);
            return about != null;
        }
    }

    private static void title(Object item, String text) {
        if (item instanceof MenuItem) ((MenuItem) item).setTitle(text);
    }

    private static MenuItem.Callback callback(Runnable action) {
        return new MenuItem.Callback() {
            @Override public void action() { action.run(); }
            @Override public void validate() { }
        };
    }
}
