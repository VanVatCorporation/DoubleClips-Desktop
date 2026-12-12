package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ScriptAsset;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.util.Map;

/**
 * Every apply of a script from Assets goes through this: a CAUTION and a CRITICAL warning, the formulas it will set, and an Apply button
 * that stays disabled while a countdown (10, 9, 8...) runs. Applying never happens without it (Advanced editing, experimental).
 */
public final class ScriptApplyDialog {
    private ScriptApplyDialog() {}

    public static final int COUNTDOWN_SECONDS = 10;

    /** Shows the dialog and blocks until it is closed. True only when the user pressed Apply after the countdown. */
    public static boolean confirm(Window owner, ScriptAsset script, String clipName) {
        final boolean[] ok = {false};
        Stage stage = new Stage();
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) stage.initOwner(owner);
        stage.setTitle(I18n.t("Apply script"));

        Label title = new Label(I18n.f("Apply “%1$s” to “%2$s”?", script.name, clipName));
        title.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
        title.setWrapText(true);

        VBox caution = box("#FFB300", I18n.t("CAUTION"),
                I18n.t("A script replaces the values of the properties it lists with formulas. Those properties will follow the formulas instead of what you set by hand. You can undo it (Ctrl/Cmd+Z) or clear the formulas later."));
        VBox critical = box("#E53935", I18n.t("CRITICAL WARNING"),
                I18n.t("This script was written by someone else. Only apply scripts you trust. Scripts are experimental: a script can make a project look wrong or break it. It cannot read your files or use the network, but it can change how the clip looks. Back up your project first."));

        VBox list = new VBox(4);
        for (Map.Entry<String, String> e : script.formulas.entrySet()) {
            Label l = new Label(e.getKey() + "  =  " + e.getValue());
            l.setStyle("-fx-font-family: monospace; -fx-font-size: 12px;");
            l.setWrapText(true);
            list.getChildren().add(l);
        }
        ScrollPane scroll = new ScrollPane(list);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(120);
        Label listTitle = new Label(I18n.t("It will set:"));
        listTitle.setStyle("-fx-font-weight: bold;");

        Button apply = new Button();
        apply.setDisable(true);
        apply.setDefaultButton(false);
        Button cancel = new Button(I18n.t("Cancel"));
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> stage.close());
        apply.setOnAction(e -> { ok[0] = true; stage.close(); });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(8, spacer, cancel, apply);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        final int[] left = {COUNTDOWN_SECONDS};
        apply.setText(I18n.t("Apply") + " (" + left[0] + ")");
        Timeline countdown = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            left[0]--;
            if (left[0] <= 0) { apply.setText(I18n.t("Apply")); apply.setDisable(false); }
            else apply.setText(I18n.t("Apply") + " (" + left[0] + ")");
        }));
        countdown.setCycleCount(COUNTDOWN_SECONDS);
        stage.setOnHidden(e -> countdown.stop());

        VBox root = new VBox(12, title, caution, critical, listTitle, scroll, buttons);
        root.setPadding(new Insets(18));
        stage.setScene(new Scene(root, 520, 520));
        // the countdown starts when the dialog is on screen
        stage.setOnShown(e -> countdown.play());
        stage.showAndWait();
        return ok[0];
    }

    private static VBox box(String color, String head, String body) {
        Label h = new Label(head);
        h.setStyle("-fx-font-weight: bold; -fx-text-fill: " + color + ";");
        Label b = new Label(body);
        b.setWrapText(true);
        VBox v = new VBox(4, h, b);
        v.setPadding(new Insets(10));
        v.setStyle("-fx-border-color: " + color + "; -fx-border-width: 0 0 0 4; -fx-background-color: rgba(128,128,128,0.12);");
        return v;
    }
}
