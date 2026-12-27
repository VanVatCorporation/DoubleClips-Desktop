package com.vanvatcorporation.doubleclips.mcp;

import com.vanvatcorporation.doubleclips.EditStyle;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** The editing styles an AI learned: read and change one, share it as a file, take one from someone else. */
final class McpStylesBlock extends VBox {

    private final EditStyle.Library library = EditStyle.Library.shared();
    private final VBox list = new VBox(8);
    private final Runnable changed = () -> Platform.runLater(this::rebuild);

    McpStylesBlock() {
        super(10);
        Label heading = new Label(I18n.t("Styles AI learned"));
        heading.setStyle("-fx-font-size: 13px; -fx-font-weight: bold;");
        Button add = new Button(I18n.t("Import a style..."));
        add.setMinWidth(Region.USE_PREF_SIZE);
        add.setOnAction(e -> importStyle());
        getChildren().addAll(heading,
                McpSettingsGroup.muted(I18n.t("Open a project and ask your AI app to learn from it. The style it writes down can be used in every project: ask the AI to edit with it.")),
                list, add,
                McpSettingsGroup.muted(I18n.t("An AI app follows a style's guide, so only import styles from people you trust.")));
        sceneProperty().addListener((o, was, now) -> {
            library.removeListener(changed);
            if (now != null) { library.onChange(changed); rebuild(); }
        });
        rebuild();
    }

    private void rebuild() {
        list.getChildren().clear();
        List<EditStyle> styles = library.list();
        if (styles.isEmpty()) list.getChildren().add(McpSettingsGroup.muted(I18n.t("None yet.")));
        for (EditStyle s : styles) {
            Label name = new Label(s.name);
            name.setStyle("-fx-font-weight: bold;");
            int clips = s.clips().size();
            Label what = McpSettingsGroup.muted(clips == 0 ? I18n.t("Guide only") : I18n.t("Guide and the edit") + " \u00B7 " + clips + " " + I18n.t(clips == 1 ? "clip" : "clips"));
            VBox text = new VBox(1, name, what);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            Button open = McpSettingsGroup.iconButton(MaterialDesignP.PENCIL_OUTLINE, I18n.t("Read or change"));
            open.setOnAction(e -> edit(s));
            Button share = McpSettingsGroup.iconButton(MaterialDesignE.EXPORT_VARIANT, I18n.t("Save as a file to share"));
            share.setOnAction(e -> export(s));
            Button delete = McpSettingsGroup.iconButton(MaterialDesignD.DELETE_OUTLINE, I18n.t("Delete"));
            delete.setOnAction(e -> delete(s));
            HBox row = new HBox(6, text, open, share, delete);
            row.setAlignment(Pos.CENTER_LEFT);
            list.getChildren().add(row);
        }
    }

    private void edit(EditStyle s) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle(I18n.t("Editing style"));
        dialog.setResizable(true);
        TextField name = new TextField(s.name);
        TextArea guide = new TextArea(s.guide());
        guide.setWrapText(true);
        guide.setPrefSize(620, 420);
        VBox.setVgrow(guide, Priority.ALWAYS);
        VBox content = new VBox(6, McpSettingsGroup.muted(I18n.t("Name")), name, McpSettingsGroup.muted(I18n.t("Guide for the AI")), guide);
        content.setPadding(new javafx.geometry.Insets(16));
        dialog.getDialogPane().setContent(content);
        ButtonType save = new ButtonType(I18n.t("Save"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);
        dialog.getDialogPane().lookupButton(save).addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            try {
                library.replace(s, s.with(name.getText(), guide.getText()));
            } catch (EditStyle.StyleException x) {
                e.consume();                        // the dialog stays, with what was typed
                error(x.getMessage());
            }
        });
        dialog.show();
    }

    private void export(EditStyle s) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Save as a file to share"));
        chooser.setInitialFileName(EditStyle.Library.fileName(s.name));
        File to = chooser.showSaveDialog(getScene().getWindow());
        if (to == null) return;
        try {
            Files.write(to.toPath(), s.text().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            error(I18n.t("The style could not be saved."));
        }
    }

    private void importStyle() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Import a style..."));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("Editing style"), "*.json"));
        File from = chooser.showOpenDialog(getScene().getWindow());
        if (from == null) return;
        try {
            library.add(EditStyle.Library.read(from));
        } catch (EditStyle.StyleException e) {
            error(e.getMessage());
        }
    }

    private void delete(EditStyle s) {
        Alert ask = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("It can't be brought back. Projects made with it stay as they are."), ButtonType.OK, ButtonType.CANCEL);
        ask.initOwner(getScene().getWindow());
        ask.setHeaderText(I18n.t("Delete this style?") + "\n" + s.name);
        ask.showAndWait().ifPresent(b -> { if (b == ButtonType.OK) library.delete(s); });
    }

    private void error(String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, I18n.t(message));
        alert.initOwner(getScene().getWindow());
        alert.setHeaderText(null);
        alert.show();
    }
}
