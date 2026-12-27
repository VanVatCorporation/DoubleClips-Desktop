package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

import java.util.HashSet;
import java.util.Set;

/**
 * A group of the Properties tab: a title that opens and closes it, with the group's own buttons (keyframe all, reset all) at its end.
 * Only "Basic" starts open. What the user opened stays open for every clip until the app closes (the panel is rebuilt all the time).
 */
final class CollapsibleSection extends VBox {

    private static final Set<String> OPEN = new HashSet<>(Set.of("Basic"));

    /** Where the group's rows go. */
    final VBox body = new VBox(10);
    private final HBox header;
    private final FontIcon arrow = new FontIcon();

    /** {@code key}: the English title, also what the open state is remembered by. */
    CollapsibleSection(String key, Node... tools) {
        super(4);
        Label title = new Label(I18n.t(key));
        title.getStyleClass().add("inspector-section-title");
        Region line = new Region();
        line.setPrefHeight(1);
        line.setMaxHeight(1);
        line.getStyleClass().add("inspector-section-line");
        HBox.setHgrow(line, Priority.ALWAYS);
        arrow.setIconSize(14);
        HBox handle = new HBox(6, arrow, title, line);
        handle.setAlignment(Pos.CENTER_LEFT);
        handle.setPadding(new Insets(6, 0, 6, 0));
        handle.setStyle("-fx-cursor: hand;");
        handle.setPickOnBounds(true);
        HBox.setHgrow(handle, Priority.ALWAYS);
        handle.setOnMouseClicked(e -> {
            if (!OPEN.remove(key)) OPEN.add(key);
            show(OPEN.contains(key));
        });
        header = new HBox(8, handle);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(4, 0, 0, 0));
        header.getChildren().addAll(tools);
        getChildren().add(header);
        show(OPEN.contains(key));
    }

    private void show(boolean open) {
        arrow.setIconCode(open ? MaterialDesignC.CHEVRON_DOWN : MaterialDesignC.CHEVRON_RIGHT);
        // A closed group is not in the window at all: styling rows nobody sees was most of the time the panel took to appear.
        if (!open) getChildren().remove(body);
        else if (!getChildren().contains(body)) getChildren().add(body);
    }

    /** The small round arrow that puts a value, or a whole group, back to its default. */
    static Button resetButton(boolean group, Runnable action) {
        FontIcon icon = new FontIcon(MaterialDesignR.RESTORE);
        icon.setIconSize(14);
        Button b = new Button();
        b.setGraphic(icon);
        b.getStyleClass().addAll("tool-button", "reset-button");
        b.setPadding(new Insets(4));
        b.setMinWidth(Region.USE_PREF_SIZE);
        b.setTooltip(new Tooltip(I18n.t(group ? "Reset everything in this section" : "Reset to default")));
        b.setOnAction(e -> action.run());
        return b;
    }
}
