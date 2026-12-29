package com.vanvatcorporation.doubleclips.mcp;

import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Circle;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "@claude is editing" - the mark that says an AI client is working on the project, like the collaborator avatars in Google Docs.
 * A client shows while one of its calls is running and for a few seconds after. Several clients read "@a, @b and 2 others".
 */
public final class McpActivity {
    private McpActivity() {}

    private static final long LINGER_MILLIS = 4000;

    private static final class State { int running; boolean editing; long lastMillis; }

    /** FX thread only. */
    private static final Map<String, State> CLIENTS = new LinkedHashMap<>();
    private static final SimpleBooleanProperty SHOWING = new SimpleBooleanProperty(false);
    private static final SimpleStringProperty TEXT = new SimpleStringProperty("");
    private static final PauseTransition FADE = new PauseTransition(Duration.millis(LINGER_MILLIS));

    static { FADE.setOnFinished(e -> refresh()); }

    /** "Claude Desktop" -> "@claude-desktop". */
    public static String handle(String client) {
        String h = client == null ? "" : client.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return "@" + (h.isEmpty() ? "ai" : h);
    }

    /** A call from {@code client} starts (any thread). */
    static void begin(String client, boolean editing) {
        Platform.runLater(() -> {
            State s = CLIENTS.computeIfAbsent(client, k -> new State());
            s.running++;
            s.editing |= editing;
            s.lastMillis = System.currentTimeMillis();
            refresh();
        });
    }

    /** The call ends (any thread). */
    static void end(String client) {
        Platform.runLater(() -> {
            State s = CLIENTS.get(client);
            if (s != null) { s.running = Math.max(0, s.running - 1); s.lastMillis = System.currentTimeMillis(); }
            refresh();
            FADE.playFromStart();
        });
    }

    private static void refresh() {
        long now = System.currentTimeMillis();
        CLIENTS.entrySet().removeIf(e -> e.getValue().running == 0 && now - e.getValue().lastMillis > LINGER_MILLIS);
        if (CLIENTS.isEmpty()) { SHOWING.set(false); TEXT.set(""); return; }
        List<String> names = new java.util.ArrayList<>(CLIENTS.keySet());
        boolean editing = CLIENTS.values().stream().anyMatch(s -> s.editing);
        String who = names.size() == 1 ? handle(names.get(0))
                : names.size() == 2 ? handle(names.get(0)) + ", " + handle(names.get(1))
                : handle(names.get(0)) + ", " + handle(names.get(1)) + " " + I18n.t("and") + " " + (names.size() - 2) + " " + I18n.t("others");
        String verb = names.size() == 1 ? (editing ? I18n.t("is editing") : I18n.t("is viewing"))
                : (editing ? I18n.t("are editing") : I18n.t("are viewing"));
        TEXT.set(who + " " + verb);
        SHOWING.set(true);
    }

    /** The mark for the editor's top bar: hidden until an AI client is at work. */
    public static HBox createChip() {
        Circle dot = new Circle(11);
        dot.getStyleClass().add("mcp-activity-dot");
        FontIcon icon = new FontIcon(MaterialDesignR.ROBOT_OUTLINE);
        icon.getStyleClass().add("mcp-activity-icon");
        StackPane avatar = new StackPane(dot, icon);
        Label label = new Label();
        label.getStyleClass().add("mcp-activity-text");
        label.textProperty().bind(TEXT);
        HBox chip = new HBox(8, avatar, label);
        chip.setAlignment(Pos.CENTER_LEFT);
        chip.getStyleClass().add("mcp-activity-chip");
        chip.visibleProperty().bind(SHOWING);
        chip.managedProperty().bind(SHOWING);
        return chip;
    }
}
