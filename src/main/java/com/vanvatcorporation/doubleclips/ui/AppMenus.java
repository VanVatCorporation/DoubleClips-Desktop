package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms;
import com.vanvatcorporation.doubleclips.ui.components.QuotaUi;
import com.vanvatcorporation.doubleclips.ui.overlays.LicensesOverlay;
import com.vanvatcorporation.doubleclips.ui.overlays.SettingsOverlay;

import javafx.collections.ListChangeListener;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The menu bar of a window (File, Edit, ... Help): in the window on Windows and Linux, at the top of the screen on macOS. The windows
 * give the actions; this gives what every menu needs:
 * <ul>
 *   <li>on macOS the menus stay up while another window of the app is in front, so an item only acts when a window it is for has the
 *       focus (never behind a dialog);</li>
 *   <li>Undo, Cut, Copy, Paste ... belong to the text being typed when there is one ({@link #editItem});</li>
 *   <li>on macOS one key press can reach the window AND the menu: what the window has used, the menu leaves alone;</li>
 *   <li>items that can't be used are greyed out when their menu opens, and only then: a greyed out item would swallow its shortcut.</li>
 * </ul>
 */
public final class AppMenus {
    public static final String APP_NAME = "DoubleClips";
    public static final boolean MAC = System.getProperty("os.name", "").toLowerCase().contains("mac");
    private static final String WHEN = "doubleclips.when";

    private final Stage stage;
    private final Predicate<Window> mine;
    private final Pane overlays;
    /** The app menu (macOS) belongs to whichever window is in front. */
    private static AppMenus front;

    /**
     * @param mine     other windows this menu bar works for (the editor's floating panels)
     * @param overlays where the settings card is shown
     */
    public AppMenus(Stage stage, Predicate<Window> mine, Pane overlays) {
        this.stage = stage;
        this.mine = mine;
        this.overlays = overlays;
    }

    // ---- building ---------------------------------------------------------------------------------

    /** The bar with {@code menus} plus Window and Help. */
    public MenuBar bar(Menu... menus) {
        MenuBar bar = new MenuBar();
        bar.setUseSystemMenuBar(true);
        bar.getMenus().addAll(menus);
        bar.getMenus().addAll(windowMenu(), helpMenu());
        front = this;
        stage.focusedProperty().addListener((o, was, focused) -> { if (focused) front = this; });
        if (MAC) {
            watchKeys();
            javafx.application.Platform.runLater(AppMenus::installAppMenu);
        }
        return bar;
    }

    private static void installAppMenu() {
        MacAppMenu.install(() -> { if (front != null) front.showAbout(); }, () -> { if (front != null) front.act(front::showSettings); });
    }

    public static Menu menu(String title, MenuItem... items) {
        Menu menu = new Menu(I18n.t(title));
        menu.getItems().addAll(items);
        menu.setOnShowing(e -> {
            for (MenuItem item : menu.getItems()) {
                if (item.getProperties().get(WHEN) instanceof BooleanSupplier) item.setDisable(!((BooleanSupplier) item.getProperties().get(WHEN)).getAsBoolean());
            }
        });
        menu.setOnHidden(e -> {
            for (MenuItem item : menu.getItems()) if (item.getProperties().get(WHEN) != null) item.setDisable(false);
        });
        return menu;
    }

    public static MenuItem line() { return new SeparatorMenuItem(); }

    /** @param keys the shortcut ("Shortcut+E"; Shortcut = Command on macOS, Ctrl elsewhere), or null */
    public MenuItem item(String title, String keys, BooleanSupplier when, Runnable action) {
        MenuItem item = new MenuItem(I18n.t(title));
        if (keys != null) item.setAccelerator(KeyCombination.valueOf(keys));
        if (when != null) item.getProperties().put(WHEN, when);
        item.setOnAction(e -> { if (!usedByWindow(item)) act(action); });
        return item;
    }

    public MenuItem item(String title, String keys, Runnable action) { return item(title, keys, null, action); }

    /** An item of Edit: {@code onText} when text is being typed, else {@code action} (null = nothing). */
    public MenuItem editItem(String title, String keys, BooleanSupplier when, Consumer<TextInputControl> onText, Runnable action) {
        MenuItem item = new MenuItem(I18n.t(title));
        accelerator(item, keys);
        item.getProperties().put(WHEN, (BooleanSupplier) () -> focusedText() != null || action != null && (when == null || when.getAsBoolean()));
        item.setOnAction(e -> {
            if (AppSettings.getInstance().isRecordingKeybind() || usedByWindow(item)) return;
            TextInputControl text = focusedText();
            if (text != null) onText.accept(text);
            else if (action != null) act(action);
        });
        return item;
    }

    /**
     * The shortcut the user picked in Settings. Only one with Ctrl / Command / Alt is put on the menu: a plain key (Delete, Space, an
     * arrow) would be taken from whatever has the focus.
     */
    public static void accelerator(MenuItem item, String keybind) {
        KeyCombination keys = null;
        String text = keybind == null ? "" : keybind.replace("Cmd+", "Meta+").replace("Control+", "Ctrl+");
        if (text.contains("Shortcut+") || text.contains("Meta+") || text.contains("Ctrl+") || text.contains("Alt+")) {
            try { keys = KeyCombination.valueOf(text); } catch (RuntimeException ignored) { }
        }
        item.setAccelerator(keys);
    }

    /** Edit for a window that only has text to edit. */
    public Menu textEditMenu() {
        AppSettings s = AppSettings.getInstance();
        return menu("Edit",
                editItem("Undo", s.getUndoKeybind(), null, TextInputControl::undo, null),
                editItem("Redo", s.getRedoKeybind(), null, TextInputControl::redo, null),
                line(),
                editItem("Cut", s.getCutKeybind(), null, TextInputControl::cut, null),
                editItem("Copy", s.getCopyKeybind(), null, TextInputControl::copy, null),
                editItem("Paste", s.getPasteKeybind(), null, TextInputControl::paste, null),
                editItem("Delete", null, null, AppMenus::deleteText, null),
                line(),
                editItem("Select all", s.getSelectAllKeybind(), null, TextInputControl::selectAll, null));
    }

    public static void deleteText(TextInputControl text) {
        if (text.isEditable() && text.getSelection().getLength() > 0) text.replaceSelection("");
    }

    /** Settings at the end of File; nothing on macOS, where it is in the app's own menu. */
    public MenuItem[] settingsItems() {
        return MAC ? new MenuItem[0] : new MenuItem[]{line(), item("Settings...", "Shortcut+COMMA", this::showSettings)};
    }

    private Menu windowMenu() {
        return menu("Window",
                item("Minimize", "Shortcut+M", () -> stage.setIconified(true)),
                item(MAC ? "Zoom" : "Maximize", null, () -> stage.setMaximized(!stage.isMaximized())),
                item("Enter or leave full screen", MAC ? "Ctrl+Meta+F" : "F11", () -> stage.setFullScreen(!stage.isFullScreen())));
    }

    private Menu helpMenu() {
        Menu help = menu("Help",
                item("Report a problem...", null, () -> QuotaUi.openUrl(FeedbackLinks.ISSUES_URL)),
                line(),
                item("OpenEditz Terms of Service", null, () -> QuotaUi.openUrl(OpenEditzTerms.pageUrl("terms"))),
                item("Open-source licences", null, () -> showOverlay(LicensesOverlay.class, close -> new LicensesOverlay(v -> close.run()))));
        if (!MAC) {
            MenuItem about = item("About", null, this::showAbout);
            help.getItems().addAll(line(), about);
        }
        return help;
    }

    // ---- one key press, one action (macOS) -----------------------------------------------------------

    private static boolean watching;
    private static KeyEvent lastPress;
    private static long lastPressAt;
    private static boolean lastPressUsed;

    /** Notes for every window what became of the last key press: used (consumed) by something in it, or not. */
    private static void watchKeys() {
        if (watching) return;
        watching = true;
        EventHandler<KeyEvent> first = e -> { lastPress = e; lastPressAt = System.nanoTime(); lastPressUsed = true; };
        EventHandler<KeyEvent> last = e -> lastPressUsed = false;        // it came through everything in the window
        Consumer<Window> watch = w -> {
            if (!(w instanceof Stage)) return;
            w.addEventFilter(KeyEvent.KEY_PRESSED, first);
            w.addEventHandler(KeyEvent.KEY_PRESSED, last);
        };
        Window.getWindows().forEach(watch);
        Window.getWindows().addListener((ListChangeListener<Window>) c -> {
            while (c.next()) {
                for (Window w : c.getAddedSubList()) {
                    if (!Boolean.TRUE.equals(w.getProperties().put("doubleclips.keys", true))) watch.accept(w);
                }
            }
        });
        Window.getWindows().forEach(w -> w.getProperties().put("doubleclips.keys", true));
    }

    private static boolean usedByWindow(MenuItem item) {
        return MAC && lastPressUsed && lastPress != null && System.nanoTime() - lastPressAt < 150_000_000L
                && item.getAccelerator() != null && item.getAccelerator().match(lastPress);
    }

    /**
     * For the keys JavaFX does not hand on to the macOS menu (Command with minus and equals): the window acts on them itself. Elsewhere the
     * menu bar's own shortcut does it.
     */
    public void alsoInWindow(javafx.scene.Scene scene, MenuItem item, Runnable action) {
        if (!MAC) return;
        scene.getAccelerators().put(item.getAccelerator(), () -> {
            lastPressUsed = true;       // should the menu get it after all
            act(action);
        });
    }

    // ---- acting -----------------------------------------------------------------------------------

    /** Runs {@code action} unless another window (a dialog, the full screen preview) is in front, or Settings is recording a shortcut. */
    private void act(Runnable action) {
        if (AppSettings.getInstance().isRecordingKeybind()) return;
        Stage focused = focusedStage();
        if (focused != null && focused != stage && !mine.test(focused)) return;
        action.run();
    }

    private static Stage focusedStage() {
        for (Window w : Window.getWindows()) if (w instanceof Stage && w.isFocused()) return (Stage) w;
        return null;
    }

    /** The text control being typed in, in whichever window is in front; null = none. */
    private static TextInputControl focusedText() {
        Stage focused = focusedStage();
        Node n = focused == null || focused.getScene() == null ? null : focused.getScene().getFocusOwner();
        for (; n != null; n = n.getParent()) {
            if (n instanceof TextInputControl) return (TextInputControl) n;
            if (n instanceof Spinner && ((Spinner<?>) n).isEditable()) return ((Spinner<?>) n).getEditor();
            if (n instanceof ComboBox && ((ComboBox<?>) n).isEditable()) return ((ComboBox<?>) n).getEditor();
        }
        return null;
    }

    public void showSettings() {
        showOverlay(SettingsOverlay.class, close -> new SettingsOverlay(v -> close.run()));
    }

    /** One card over the window, unless it is open already. */
    private <T extends Node> void showOverlay(Class<T> type, java.util.function.Function<Runnable, T> make) {
        if (overlays.getChildren().stream().anyMatch(type::isInstance)) return;
        Node[] card = new Node[1];
        card[0] = make.apply(() -> com.vanvatcorporation.doubleclips.ui.components.Motion.fadeOut(card[0], () -> overlays.getChildren().remove(card[0])));
        overlays.getChildren().add(card[0]);
        com.vanvatcorporation.doubleclips.ui.components.Motion.fadeIn(card[0]);
    }

    private void showAbout() {
        Alert alert = new Alert(Alert.AlertType.INFORMATION, "VanVat Corporation");
        if (stage.isShowing()) alert.initOwner(stage);
        alert.setTitle(I18n.f("About %s", APP_NAME));
        alert.setHeaderText(APP_NAME + "\n" + I18n.f("Version %s", version()));
        alert.show();
    }

    private static String version() {
        String v = System.getProperty("jpackage.app-version");      // set by the installed app's launcher
        if (v == null && AppMenus.class.getPackage() != null) v = AppMenus.class.getPackage().getImplementationVersion();
        return v == null ? I18n.t("development build") : v;
    }
}
