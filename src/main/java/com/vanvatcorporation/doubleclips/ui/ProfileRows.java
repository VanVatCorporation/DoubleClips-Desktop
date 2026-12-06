package com.vanvatcorporation.doubleclips.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;

/**
 * The iOS-style settings rows (coloured icon tile, title, short line, chevron, rounded card with thin dividers) shared by the
 * Profile tab and the editor's account popover.
 */
public final class ProfileRows {

    private ProfileRows() {}

    /** Rows in one rounded card with thin dividers between them. */
    public static VBox group(double maxWidth, Node... rows) {
        VBox g = new VBox();
        g.getStyleClass().add("profile-group");
        g.setMaxWidth(maxWidth);
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) {
                Region divider = new Region();
                divider.getStyleClass().add("profile-divider");
                divider.setMinHeight(1);
                divider.setPrefHeight(1);
                divider.setMaxHeight(1);
                VBox.setMargin(divider, new Insets(0, 0, 0, 66));   // starts under the text, not under the icon
                g.getChildren().add(divider);
            }
            g.getChildren().add(rows[i]);
        }
        // the first / last row's hover colour must follow the card's rounded corners
        Rectangle clip = new Rectangle();
        clip.setArcWidth(28);
        clip.setArcHeight(28);
        clip.widthProperty().bind(g.widthProperty());
        clip.heightProperty().bind(g.heightProperty());
        g.setClip(clip);
        return g;
    }

    public static Button row(String title, String subtitle, FontIcon icon, String tileClass, boolean danger) {
        icon.getStyleClass().add("profile-tile-icon");
        StackPane tile = new StackPane(icon);
        tile.getStyleClass().addAll("profile-tile", tileClass);
        tile.setMinSize(36, 36);
        tile.setPrefSize(36, 36);
        tile.setMaxSize(36, 36);

        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add(danger ? "profile-row-danger" : "profile-row-title");
        VBox text = new VBox(2, titleLabel);
        text.setAlignment(Pos.CENTER_LEFT);
        if (subtitle != null && !subtitle.isEmpty()) {
            Label sub = new Label(subtitle);
            sub.getStyleClass().add("profile-row-sub");
            text.getChildren().add(sub);
        }

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox content = new HBox(14, tile, text, spacer);
        content.setAlignment(Pos.CENTER_LEFT);
        if (!danger) {
            FontIcon chevron = new FontIcon(MaterialDesignC.CHEVRON_RIGHT);
            chevron.getStyleClass().add("profile-chevron");
            content.getChildren().add(chevron);
        }

        Button btn = new Button();
        btn.setGraphic(content);
        btn.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        btn.getStyleClass().add("profile-row");
        btn.setMaxWidth(Double.MAX_VALUE);
        btn.setAlignment(Pos.CENTER_LEFT);
        content.prefWidthProperty().bind(btn.widthProperty().subtract(32));   // the button's padding is 16 + 16 (style.css)
        return btn;
    }
}
