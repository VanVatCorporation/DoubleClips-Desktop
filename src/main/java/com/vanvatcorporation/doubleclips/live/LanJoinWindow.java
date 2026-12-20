package com.vanvatcorporation.doubleclips.live;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.mcp.McpEditor;
import com.vanvatcorporation.doubleclips.mcp.McpRegistry;
import com.vanvatcorporation.doubleclips.vcs.ProjectSync;
import com.vanvatcorporation.doubleclips.vcs.VcsAuthor;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.util.List;

/** Joining a project somebody hosts on the local network: pick it from the list or type the host's address, then type the join code. */
public final class LanJoinWindow {
    private final Stage stage = new Stage();
    private final ListView<LanDiscovery.Found> found = new ListView<>();
    private final TextField address = new TextField(), code = new TextField();
    private final Label status = new Label();
    private final VBox form;
    /** The open project to come back with, or null: then a copy is made or opened. */
    private final McpEditor editor;

    public static void show(Window owner, McpEditor editor) { new LanJoinWindow(owner, editor).stage.show(); }

    private LanJoinWindow(Window owner, McpEditor editor) {
        this.editor = editor;
        stage.setTitle(I18n.t("Join on this network"));
        if (owner != null) stage.initOwner(owner);

        Label none = new Label(I18n.t("Looking for projects on this network... If yours does not appear, type the address the host sees."));
        none.setWrapText(true);
        none.setPadding(new Insets(12));
        none.getStyleClass().add("text-muted");
        found.setPlaceholder(none);
        found.setPrefHeight(150);
        found.setCellFactory(l -> new ListCell<>() {
            @Override protected void updateItem(LanDiscovery.Found f, boolean empty) {
                super.updateItem(f, empty);
                setText(empty || f == null ? null : f.project() + "  \u00B7  " + (f.host().isEmpty() ? "" : "@" + f.host() + "  \u00B7  ") + f.address());
            }
        });
        found.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> { if (b != null) { address.setText(b.address()); code.requestFocus(); } });
        address.setPromptText("192.168.1.20:" + LanHost.DEFAULT_PORT);
        code.setPromptText(I18n.t("Join code"));
        Button join = new Button(I18n.t("Join"));
        join.getStyleClass().add("accent");
        join.disableProperty().bind(Bindings.createBooleanBinding(() -> address.getText().isBlank() || code.getText().isBlank(), address.textProperty(), code.textProperty()));
        join.setOnAction(e -> join());
        code.setOnAction(e -> join());
        status.setWrapText(true);
        status.getStyleClass().add("text-muted");

        form = new VBox(10, found, new Label(I18n.t("Address")), address, new Label(I18n.t("Join code")), code, join);
        VBox root = new VBox(12, form, status);
        root.setPadding(new Insets(18));
        root.setAlignment(Pos.TOP_LEFT);
        stage.setScene(new Scene(root, 480, 460));
        if (owner != null && owner.getScene() != null) stage.getScene().getStylesheets().addAll(owner.getScene().getStylesheets());

        LanDiscovery.Search search = LanDiscovery.search(list -> Platform.runLater(() -> showFound(list)));
        stage.setOnHidden(e -> search.close());
    }

    private void showFound(List<LanDiscovery.Found> list) {
        LanDiscovery.Found chosen = found.getSelectionModel().getSelectedItem();
        found.getItems().setAll(list);
        if (chosen != null && list.contains(chosen)) found.getSelectionModel().select(chosen);
    }

    private void join() {
        if (form.isDisabled() || address.getText().isBlank() || code.getText().isBlank()) return;
        String at = address.getText(), with = code.getText(), me = VcsAuthor.current();
        form.setDisable(true);
        status.setText(I18n.t("Connecting..."));
        Thread t = new Thread(() -> {
            try {
                LanGuest guest = LanGuest.join(at, with, me);
                if (editor != null) {
                    if (!guest.id.equals(ProjectSync.linkedLanId(new File(editor.mcpProjectPath())))) throw new IOException(I18n.t("The host has another project open. Join from the Home screen to get a copy of it."));
                    Platform.runLater(() -> { stage.close(); if (McpRegistry.all().contains(editor)) LiveSession.of(editor).join(guest); });
                    return;
                }
                ProjectData p = SharedProjectsWindow.open(guest, s -> Platform.runLater(() -> status.setText(LiveSession.step(s))));
                Platform.runLater(() -> {
                    boolean stillWanted = stage.isShowing();
                    stage.close();
                    if (stillWanted) openAndJoin(p, guest);
                });
            } catch (IOException | RuntimeException ex) {
                Platform.runLater(() -> { form.setDisable(false); status.setText(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()); });
            }
        }, "lan-join");
        t.setDaemon(true);
        t.start();
    }

    private static void openAndJoin(ProjectData p, LanGuest guest) {
        DoubleClipsDesktop.getInstance().openEditor(p);
        for (McpEditor e : McpRegistry.all()) if (new File(e.mcpProjectPath()).equals(new File(p.getProjectPath()))) { LiveSession.of(e).join(guest); return; }
    }
}
