package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Like the "choose file" field of a web page, for clips: a button that takes what is selected on the timeline, and what was taken, each
 * with an x. The choice stays when the selection changes. A chosen clip that is deleted is left out until an undo brings it back.
 */
final class ClipPickRow extends VBox {
    private static final int SHOWN = 6;

    private final Supplier<Timeline> timeline;
    private final Supplier<List<Clip>> candidates;
    private final Function<Clip, String> title;
    private final String buttonText, emptyText;
    private final Runnable onChange;
    private final List<Clip> picks = new ArrayList<>();

    private final Button take = new Button();
    private final Label empty = new Label();
    private final FlowPane chips = new FlowPane(6, 6);
    private List<String> shown;

    /** @param candidates what the button would take right now: the selected clips that make sense here */
    ClipPickRow(String buttonText, String emptyText, Supplier<Timeline> timeline, Supplier<List<Clip>> candidates,
                Function<Clip, String> title, Runnable onChange) {
        super(6);
        this.buttonText = buttonText;
        this.emptyText = emptyText;
        this.timeline = timeline;
        this.candidates = candidates;
        this.title = title;
        this.onChange = onChange;
        take.getStyleClass().add("tool-button");
        take.setMinWidth(USE_PREF_SIZE);
        take.setOnAction(e -> {
            List<Clip> now = candidates.get();
            if (now.isEmpty()) return;
            picks.clear();
            picks.addAll(now);
            changed();
        });
        empty.setWrapText(true);
        empty.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");
        getChildren().addAll(take, empty, chips);
        refresh();
    }

    /** The chosen clips that are still on the timeline. */
    List<Clip> picks() {
        List<Clip> alive = new ArrayList<>();
        if (picks.isEmpty()) return alive;
        java.util.Set<Clip> all = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        all.addAll(timeline.get().getAllClips());
        for (Clip c : picks) if (all.contains(c)) alive.add(c);
        return alive;
    }

    private void changed() {
        refresh();
        onChange.run();
    }

    /** Called often (the panel polls the selection): the chips are only remade when they change, so a click on an x is never lost. */
    void refresh() {
        int n = candidates.get().size();
        take.setText(n == 0 ? I18n.t(buttonText) : I18n.t(buttonText) + " (" + n + ")");
        take.setDisable(n == 0);

        List<Clip> alive = picks();
        List<String> names = new ArrayList<>();
        for (Clip c : alive) names.add(title.apply(c));
        if (names.equals(shown)) return;
        shown = names;
        empty.setText(I18n.t(emptyText));
        toggle(empty, alive.isEmpty());
        toggle(chips, !alive.isEmpty());
        chips.getChildren().clear();
        for (int i = 0; i < Math.min(SHOWN, alive.size()); i++) {
            Clip clip = alive.get(i);
            chips.getChildren().add(chip(names.get(i), () -> picks.removeIf(p -> p == clip)));
        }
        if (alive.size() > SHOWN) {
            List<Clip> rest = alive.subList(SHOWN, alive.size());
            chips.getChildren().add(chip(I18n.f("+%d more", rest.size()), () -> picks.removeIf(p -> rest.stream().anyMatch(r -> r == p))));
        }
        if (alive.size() > 1) {
            Button clear = new Button(I18n.t("Clear all"));
            clear.getStyleClass().add("flat");
            clear.setStyle("-fx-font-size: 11px; -fx-padding: 3 6 3 6;");
            clear.setOnAction(e -> { picks.clear(); changed(); });
            chips.getChildren().add(clear);
        }
    }

    private HBox chip(String text, Runnable remove) {
        Label name = new Label(text);
        name.setMaxWidth(190);
        name.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        name.setTooltip(new Tooltip(text));
        Button x = new Button("\u00D7");
        x.getStyleClass().add("flat");
        x.setStyle("-fx-padding: 0 5 0 5; -fx-font-size: 14px;");
        x.setTooltip(new Tooltip(I18n.t("Remove")));
        x.setAccessibleText(I18n.t("Remove"));
        x.setOnAction(e -> { remove.run(); changed(); });
        HBox chip = new HBox(2, name, x);
        chip.setAlignment(Pos.CENTER_LEFT);
        chip.setPadding(new Insets(3, 2, 3, 9));
        chip.getStyleClass().add("clip-pick");
        chip.setStyle("-fx-background-color: -color-bg-subtle; -fx-border-color: -color-border-default; -fx-background-radius: 7; -fx-border-radius: 7; -fx-font-size: 12px;");
        return chip;
    }

    private static void toggle(javafx.scene.Node n, boolean on) { n.setVisible(on); n.setManaged(on); }
}
