package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.AppSettings;
import javafx.animation.PauseTransition;
import javafx.beans.InvalidationListener;
import javafx.beans.WeakInvalidationListener;
import javafx.collections.ListChangeListener;
import javafx.event.EventHandler;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.stage.Window;
import javafx.util.Duration;

import java.util.function.BooleanSupplier;

/**
 * Settings > Auto-save: writes the project once nothing was done for the chosen time after an edit. A press, a drag, a scroll or a key
 * in any window of the app starts the wait over, and so does the next edit; playback doesn't (somebody who watches isn't editing).
 * UI thread only.
 */
final class AutoSaver {
    private final Runnable save;
    /** Something is under way that must not be cut in half (a held mouse button, a voiceover take): the wait starts over. */
    private final BooleanSupplier busy;
    private final PauseTransition wait = new PauseTransition();
    private final InvalidationListener settingChanged = o -> settingChanged();
    private final EventHandler<InputEvent> activity = this::onInput;
    private final ListChangeListener<Window> windows = change -> {
        while (change.next()) {
            for (Window w : change.getRemoved()) w.removeEventFilter(InputEvent.ANY, activity);
            for (Window w : change.getAddedSubList()) w.addEventFilter(InputEvent.ANY, activity);
        }
    };
    private long lastActivity = System.nanoTime();
    private boolean unsaved, closed;
    /** Counts the edits: a save that ran in the background knows whether it holds the last one. */
    private long edits;

    AutoSaver(Runnable save, BooleanSupplier busy) {
        this.save = save;
        this.busy = busy;
        wait.setOnFinished(e -> waited());
        AppSettings settings = AppSettings.getInstance();
        settings.autoSaveProperty().addListener(new WeakInvalidationListener(settingChanged));
        settings.autoSaveSecondsProperty().addListener(new WeakInvalidationListener(settingChanged));
        for (Window w : Window.getWindows()) w.addEventFilter(InputEvent.ANY, activity);
        Window.getWindows().addListener(windows);
    }

    /** The project differs from its file. */
    void edited() {
        unsaved = true;
        edits++;
        lastActivity = System.nanoTime();
        if (AppSettings.getInstance().isAutoSave() && wait.getStatus() != javafx.animation.Animation.Status.RUNNING) waitFor(idleNanos());
    }

    /** The project was written, by whoever. */
    void saved() {
        unsaved = false;
        wait.stop();
    }

    long edits() { return edits; }

    /** The project as it was after {@code edit} edits was written in the background, or couldn't be. */
    void written(long edit, boolean worked) {
        if (closed) return;
        if (worked && edit == edits) saved();
        else if (!worked && unsaved && AppSettings.getInstance().isAutoSave()) waitFor(Math.max(idleNanos(), 10_000_000_000L));   // tried again
    }

    boolean hasUnsaved() { return unsaved; }

    void close() {
        closed = true;
        wait.stop();
        Window.getWindows().removeListener(windows);
        for (Window w : Window.getWindows()) w.removeEventFilter(InputEvent.ANY, activity);
    }

    private void onInput(InputEvent event) {
        var type = event.getEventType();
        if (type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_DRAGGED || type == MouseEvent.MOUSE_RELEASED
                || type == ScrollEvent.SCROLL || type == KeyEvent.KEY_PRESSED) lastActivity = System.nanoTime();
    }

    private static long idleNanos() { return (long) (AppSettings.getInstance().getAutoSaveSeconds() * 1e9); }

    private void waitFor(long nanos) {
        wait.stop();
        wait.setDuration(Duration.millis(Math.max(1, nanos / 1e6)));
        wait.playFromStart();
    }

    /** One running wait is enough: at its end it is known how long nothing was done, and only the rest is waited for. */
    private void waited() {
        if (!unsaved || !AppSettings.getInstance().isAutoSave()) return;
        if (busy.getAsBoolean()) lastActivity = System.nanoTime();
        long left = idleNanos() - (System.nanoTime() - lastActivity);
        if (left > 1_000_000L) waitFor(left);
        else save.run();
    }

    private void settingChanged() {
        wait.stop();
        if (unsaved && AppSettings.getInstance().isAutoSave()) waitFor(idleNanos());
    }
}
