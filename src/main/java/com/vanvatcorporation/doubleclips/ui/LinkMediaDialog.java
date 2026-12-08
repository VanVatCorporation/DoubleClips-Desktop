package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.MediaLinks;
import com.vanvatcorporation.doubleclips.helper.MediaHelper;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * "Link media": shown when a project is opened and some of the media it only POINTS at (see {@link MediaLinks}) is gone or has changed.
 * Each row is one such pointer (name, where the file last was, its length); the user points it at the file's new place, one file at a
 * time or - with "Link media when selecting a folder" - by choosing a folder in which every row's file is looked for by its name.
 * Cancel closes it; whatever is still unlinked brings it up again the next time the project is opened, and its clips say "Media lost".
 */
final class LinkMediaDialog {

    private LinkMediaDialog() {}

    private static final class Row {
        final MediaLinks.Link link;
        final String lastPath;
        final SimpleBooleanProperty linked = new SimpleBooleanProperty(false);
        final SimpleStringProperty path = new SimpleStringProperty();

        Row(MediaLinks.Link link) {
            this.link = link;
            this.lastPath = link.path;
            this.path.set(link.path);
        }

        String fileName() {
            return new File(lastPath).getName();
        }
    }

    /**
     * Brings the dialog up when the project has lost media; returns at once when it has none. {@code onChanged} runs when the dialog is
     * closed after at least one pointer was linked (the editor redraws its clips and previews).
     */
    static void showIfNeeded(Window owner, String projectPath, Runnable onChanged) {
        MediaLinks links = MediaLinks.of(projectPath);
        List<MediaLinks.Link> lost = links.lostLinks();
        if (lost.isEmpty()) return;
        show(owner, links, lost, onChanged);
    }

    private static void show(Window owner, MediaLinks links, List<MediaLinks.Link> lost, Runnable onChanged) {
        ObservableList<Row> rows = FXCollections.observableArrayList();
        for (MediaLinks.Link l : lost) rows.add(new Row(l));

        Stage stage = new Stage();
        stage.setTitle(I18n.t("Link media"));
        if (owner != null) stage.initOwner(owner);
        stage.initModality(Modality.WINDOW_MODAL);

        Label intro = new Label(I18n.t("Some media can't be found: it was moved, renamed or changed. Link each one to its file again."));
        intro.setWrapText(true);

        TableView<Row> table = new TableView<>(rows);
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setPlaceholder(new Label(""));

        TableColumn<Row, Row> nameCol = new TableColumn<>(I18n.t("Name"));
        nameCol.setCellValueFactory(c -> new javafx.beans.property.SimpleObjectProperty<>(c.getValue()));
        nameCol.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Row row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null) { setText(null); setStyle(""); return; }
                setText((row.linked.get() ? "✓  " : "⚠  ") + row.fileName());
                setStyle(row.linked.get() ? "-fx-text-fill: #35c26b;" : "-fx-text-fill: #ff6b60;");
            }
        });
        nameCol.setPrefWidth(230);
        TableColumn<Row, String> pathCol = new TableColumn<>(I18n.t("Last path"));
        pathCol.setCellValueFactory(c -> c.getValue().path);
        pathCol.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(String text, boolean empty) {
                super.updateItem(text, empty);
                setText(empty ? null : text);
                setTextOverrun(javafx.scene.control.OverrunStyle.LEADING_ELLIPSIS);
            }
        });
        pathCol.setPrefWidth(380);
        TableColumn<Row, String> durCol = new TableColumn<>(I18n.t("Duration"));
        durCol.setCellValueFactory(c -> new SimpleStringProperty(duration(c.getValue().link.duration)));
        durCol.setPrefWidth(90);
        table.getColumns().add(nameCol);
        table.getColumns().add(pathCol);
        table.getColumns().add(durCol);
        VBox.setVgrow(table, Priority.ALWAYS);
        table.setPrefHeight(260);

        Label count = new Label();
        Runnable refresh = () -> {
            long done = rows.stream().filter(r -> r.linked.get()).count();
            count.setText(done + "/" + rows.size() + " " + I18n.t("media linked"));
            table.refresh();
        };
        refresh.run();

        CheckBox folderCheck = new CheckBox(I18n.t("Link media when selecting a folder"));
        folderCheck.setTooltip(new javafx.scene.control.Tooltip(I18n.t("Pick a folder: every missing file is looked for in it (and its sub-folders) by name")));

        Button cancel = new Button(I18n.t("Cancel"));
        Button link = new Button(I18n.t("Link media"));
        link.setDefaultButton(true);
        cancel.setOnAction(e -> stage.close());
        final boolean[] changed = {false};

        link.setOnAction(e -> {
            int linkedNow = 0;
            if (folderCheck.isSelected()) {
                DirectoryChooser chooser = new DirectoryChooser();
                chooser.setTitle(I18n.t("Select the folder that holds the media"));
                File dir = chooser.showDialog(stage);
                if (dir == null) return;
                linkedNow = linkFromFolder(links, rows, dir);
            } else {
                Row target = table.getSelectionModel().getSelectedItem();
                if (target == null || target.linked.get()) {
                    target = null;
                    for (Row r : rows) if (!r.linked.get()) { target = r; break; }
                }
                if (target == null) return;
                FileChooser chooser = new FileChooser();
                chooser.setTitle(I18n.t("Select the file for") + " " + target.fileName());
                File parent = new File(target.lastPath).getParentFile();
                if (parent != null && parent.isDirectory()) chooser.setInitialDirectory(parent);
                File picked = chooser.showOpenDialog(stage);
                if (picked == null) return;
                linkOne(links, target, picked);
                linkedNow = 1;
            }
            if (linkedNow > 0) changed[0] = true;
            refresh.run();
            if (rows.stream().allMatch(r -> r.linked.get())) stage.close();
        });

        stage.setOnHidden(e -> {
            if (changed[0] && onChanged != null) onChanged.run();
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bottom = new HBox(10, count, spacer, folderCheck, cancel, link);
        bottom.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(10, intro, table, bottom);
        root.setPadding(new Insets(16));
        root.setPrefWidth(760);
        stage.setScene(new javafx.scene.Scene(root));
        if (owner != null && owner.getScene() != null) stage.getScene().getStylesheets().addAll(owner.getScene().getStylesheets());
        stage.showAndWait();
    }

    private static void linkOne(MediaLinks links, Row row, File file) {
        double duration = MediaHelper.probeMediaInfo(file.getAbsolutePath()).duration;
        links.relink(row.link.name, file, duration);
        row.path.set(file.getAbsolutePath());
        row.linked.set(true);
    }

    /** Looks for every unlinked row's file by name under {@code dir}; returns how many were found. */
    private static int linkFromFolder(MediaLinks links, ObservableList<Row> rows, File dir) {
        Map<String, File> found = new HashMap<>();
        try {
            Files.walkFileTree(dir.toPath(), new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    found.putIfAbsent(file.getFileName().toString().toLowerCase(Locale.ROOT), file.toFile());
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;      // an unreadable sub-folder is skipped
                }
            });
        } catch (IOException ignored) {
            // what was found so far is used
        }
        int count = 0;
        for (Row row : rows) {
            if (row.linked.get()) continue;
            File match = found.get(row.fileName().toLowerCase(Locale.ROOT));
            if (match == null) continue;
            linkOne(links, row, match);
            count++;
        }
        return count;
    }

    private static String duration(double seconds) {
        if (seconds <= 0) return "";
        long total = Math.round(seconds);
        long h = total / 3600, m = (total % 3600) / 60, s = total % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) : String.format(Locale.ROOT, "%02d:%02d", m, s);
    }
}
