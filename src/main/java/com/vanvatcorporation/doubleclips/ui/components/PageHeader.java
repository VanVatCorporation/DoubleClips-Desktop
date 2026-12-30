package com.vanvatcorporation.doubleclips.ui.components;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;

/** The top of every page of the main window: its name, a line under it, and what can be done there at the right. */
public final class PageHeader extends HBox {

    private final Label line = new Label();

    public PageHeader(String title, String subtitle, Node... actions) {
        super(10);
        setAlignment(Pos.CENTER_LEFT);
        Label name = new Label(title);
        name.getStyleClass().add("page-title");
        name.setMinWidth(Region.USE_PREF_SIZE);
        line.getStyleClass().add("page-subtitle");
        setSubtitle(subtitle);
        VBox names = new VBox(3, name, line);
        names.setAlignment(Pos.CENTER_LEFT);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        getChildren().addAll(names, spacer);
        getChildren().addAll(actions);
    }

    public void setSubtitle(String text) {
        line.setText(text == null ? "" : text);
        line.setVisible(text != null);
        line.setManaged(text != null);
    }

    /** A button that is only an icon; its name shows when the mouse rests on it. */
    public static Button iconButton(Ikon icon, String name) {
        Button b = new Button();
        b.setGraphic(new FontIcon(icon));
        b.getStyleClass().addAll("app-button", "app-button-icon");
        b.setTooltip(new Tooltip(name));
        b.setAccessibleText(name);
        return b;
    }
}
