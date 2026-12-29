package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.drive.CommunityAsset;
import com.vanvatcorporation.doubleclips.drive.CommunityPack;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * "Save to collection" of one asset, like saving a video to a playlist: my collections with a tick on those that hold it. A tick is
 * saved at once. "New collection" asks for a name and who can see it, and makes it with the asset already in.
 */
public final class SaveToCollectionWindow extends Stage {
    private final CommunityAsset asset;
    private final VBox list = new VBox(4);
    private final VBox form = new VBox(8);
    private final Label status = new Label();
    private final Button newButton = new Button(I18n.t("New collection"), new FontIcon(MaterialDesignP.PLUS));

    public static void show(CommunityAsset asset, Window owner) { new SaveToCollectionWindow(asset, owner).show(); }

    private SaveToCollectionWindow(CommunityAsset asset, Window owner) {
        this.asset = asset;
        if (owner != null) initOwner(owner);
        initModality(Modality.WINDOW_MODAL);
        setTitle(I18n.t("Save to collection"));

        Label name = new Label(asset.title);
        name.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        status.setWrapText(true);
        ScrollPane scroll = new ScrollPane(list);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        buildForm();
        newButton.getStyleClass().add("app-button");
        newButton.setOnAction(e -> showForm(true));
        Button done = new Button(I18n.t("Done"));
        done.getStyleClass().add("app-button-primary");
        done.setDefaultButton(true);
        done.setOnAction(e -> close());
        done.visibleProperty().bind(form.visibleProperty().not());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bottom = new HBox(8, newButton, spacer, done);
        bottom.managedProperty().bind(bottom.visibleProperty());
        bottom.visibleProperty().bind(form.visibleProperty().not());

        VBox root = new VBox(10, name, scroll, form, status, bottom);
        root.setPadding(new Insets(16));
        Scene scene = new Scene(root, 400, 440);
        AppUi.applyAppStyles(scene);
        setScene(scene);
        load();
    }

    private void buildForm() {
        TextField title = new TextField();
        title.setPromptText(I18n.t("Collection name"));
        ComboBox<String> who = PacksWindow.visibilityBox(CommunityPack.PRIVATE);
        Button create = new Button(I18n.t("Create"));
        create.getStyleClass().add("app-button-primary");
        Button cancel = new Button(I18n.t("Cancel"));
        cancel.getStyleClass().add("app-button");
        cancel.setOnAction(e -> showForm(false));
        Runnable make = () -> {
            final String text = title.getText().trim();
            if (text.length() < 2) { status.setText(I18n.t("Give the collection a name.")); return; }
            if (create.isDisabled()) return;
            create.setDisable(true);
            status.setText("");
            final String visibility = who.getValue();
            background(() -> {
                DoubleClipsDrive.assets.createPack(text, "", Collections.emptyList(), Collections.singletonList(asset.id), true, visibility);
                return DoubleClipsDrive.assets.minePacks();
            }, packs -> {
                create.setDisable(false);
                title.clear();
                showForm(false);
                fill(packs);
                status.setText(I18n.f("Saved to “%s”.", text));
            }, () -> create.setDisable(false));
        };
        create.setOnAction(e -> make.run());
        title.setOnAction(e -> make.run());
        HBox buttons = new HBox(8, cancel, create);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        form.getChildren().addAll(title, who, buttons);
        form.managedProperty().bind(form.visibleProperty());
        form.setVisible(false);
    }

    private void showForm(boolean on) {
        form.setVisible(on);
        status.setText("");
        if (on) form.getChildren().get(0).requestFocus();
    }

    private void load() {
        status.setText(I18n.t("Loading collections…"));
        newButton.setDisable(true);
        background(() -> DoubleClipsDrive.assets.minePacks(), packs -> { newButton.setDisable(false); fill(packs); }, () -> { });
    }

    private void fill(List<CommunityPack> packs) {
        list.getChildren().clear();
        status.setText(packs.isEmpty() ? I18n.t("You have no collections yet. Make your first one.") : "");
        for (CommunityPack p : packs) {
            CheckBox tick = new CheckBox(p.title);
            tick.setSelected(p.assetIds.contains(asset.id));
            tick.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(tick, Priority.ALWAYS);
            Label count = new Label(String.valueOf(p.assetIds.size()), PacksWindow.visibilityIcon(p.visibility));
            count.setStyle("-fx-text-fill: -color-fg-muted;");
            count.setMinWidth(Region.USE_PREF_SIZE);
            count.setTooltip(new javafx.scene.control.Tooltip(PacksWindow.visibilityName(p.visibility)));
            tick.setOnAction(e -> {
                final boolean in = tick.isSelected();
                tick.setDisable(true);
                status.setText("");
                background(() -> DoubleClipsDrive.assets.setInPack(p.id, asset.id, in), now -> {
                    tick.setDisable(false);
                    count.setText(String.valueOf(now));
                    status.setText(I18n.f(in ? "Saved to “%s”." : "Removed from “%s”.", p.title));
                }, () -> { tick.setDisable(false); tick.setSelected(!in); });
            });
            HBox row = new HBox(8, tick, count);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(6, 4, 6, 4));
            list.getChildren().add(row);
        }
    }

    private interface Work<T> { T run() throws IOException; }

    /** Runs {@code work} off the FX thread; a failure is shown in the status line, then {@code failed} puts the controls back. */
    private <T> void background(Work<T> work, java.util.function.Consumer<T> ok, Runnable failed) {
        Thread t = new Thread(() -> {
            try {
                T result = work.run();
                Platform.runLater(() -> ok.accept(result));
            } catch (IOException | RuntimeException e) {
                String m = DriveError.describe(e);
                Platform.runLater(() -> { failed.run(); status.setText(m); });
            }
        }, "save-to-collection");
        t.setDaemon(true);
        t.start();
    }
}
