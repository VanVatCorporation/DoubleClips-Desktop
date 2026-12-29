package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.AssetPreviewMaker;
import com.vanvatcorporation.doubleclips.ClipAnimationAssets;
import com.vanvatcorporation.doubleclips.ClipAnimationLoader;
import com.vanvatcorporation.doubleclips.CreatorProject;
import com.vanvatcorporation.doubleclips.SharedPackage;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The window of a package (creator) project. The project is the draft of a shared package ({@link CreatorProject}): a list of
 * items (animations, effects, transitions, text animations) and, for the selected one, its json to edit. The package fields
 * are at the top. Check runs the package's own validation; "Test in the editor" installs it into this app so the items show up
 * in the editor's pickers; Export writes the bundle (.zip) or the package .json; "Post as asset" opens the normal post window
 * with the package already chosen. Every change is saved to the project at once.
 */
public final class CreatorProjectWindow {

    private static final Map<String, CreatorProjectWindow> OPEN = new HashMap<>();

    private final ProjectData project;
    private final File draftFile;
    private final Stage stage = new Stage();
    private String draft;

    private final TextField nameField = new TextField();
    private final TextField idField = new TextField();
    private final TextField authorField = new TextField();
    private final TextField versionField = new TextField();
    private final TextField descriptionField = new TextField();
    private final ListView<CreatorProject.Item> list = new ListView<>();
    private final TextArea editor = new TextArea();
    private final Label itemStatus = new Label();
    private final Label status = new Label();
    private final PackagePreviewPane preview = new PackagePreviewPane();
    /** The preview follows the typing, a moment after the last key. */
    private final javafx.animation.PauseTransition previewDelay = new javafx.animation.PauseTransition(javafx.util.Duration.millis(350));
    private final Button applyItem = new Button(I18n.t("Apply"));
    private CreatorProject.Item current;
    private boolean dirty;
    private boolean loadingEditor;

    public static void show(Window owner, ProjectData project) {
        CreatorProjectWindow existing = OPEN.get(project.getProjectPath());
        if (existing != null && existing.stage.isShowing()) {
            existing.stage.toFront();
            return;
        }
        try {
            CreatorProjectWindow w = new CreatorProjectWindow(owner, project);
            OPEN.put(project.getProjectPath(), w);
            w.stage.show();
        } catch (IOException e) {
            Alert a = new Alert(Alert.AlertType.ERROR, I18n.t("Couldn't open this package project.") + "\n" + e.getMessage(), ButtonType.OK);
            a.showAndWait();
        }
    }

    private CreatorProjectWindow(Window owner, ProjectData project) throws IOException {
        this.project = project;
        this.draftFile = new File(project.getProjectPath(), CreatorProject.FILE);
        this.draft = new String(Files.readAllBytes(draftFile.toPath()), StandardCharsets.UTF_8);

        // ---- package fields
        nameField.setPromptText(I18n.t("Name"));
        idField.setPromptText(I18n.t("Id (a-z, 0-9, - and _)"));
        authorField.setPromptText(I18n.t("Author"));
        versionField.setPromptText(I18n.t("Version"));
        versionField.setPrefColumnCount(4);
        descriptionField.setPromptText(I18n.t("Description"));
        Button saveDetails = new Button(I18n.t("Save details"));
        saveDetails.getStyleClass().add("app-button");
        saveDetails.setOnAction(e -> saveDetails());
        HBox.setHgrow(nameField, Priority.ALWAYS);
        HBox.setHgrow(descriptionField, Priority.ALWAYS);
        HBox row1 = new HBox(8, nameField, idField, authorField, versionField);
        HBox row2 = new HBox(8, descriptionField, saveDetails);
        VBox details = new VBox(8, row1, row2);

        // ---- items
        list.setPrefWidth(240);
        list.setCellFactory(lv -> new ListCell<CreatorProject.Item>() {
            @Override protected void updateItem(CreatorProject.Item it, boolean empty) {
                super.updateItem(it, empty);
                setText(empty || it == null ? null : sectionLabel(it.section) + "  ·  " + (it.name.isEmpty() ? it.id : it.name));
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((o, was, now) -> {
            if (loadingEditor) return;
            if (dirty && was != null && now != was && !confirmDiscard()) {
                loadingEditor = true;
                list.getSelectionModel().select(was);
                loadingEditor = false;
                return;
            }
            showItem(now);
        });
        MenuButton add = new MenuButton(I18n.t("Add"));
        for (String section : CreatorProject.SECTIONS) {
            MenuItem mi = new MenuItem(I18n.t(singular(section)));
            mi.setOnAction(e -> addItem(section));
            add.getItems().add(mi);
        }
        Button remove = new Button(I18n.t("Remove"));
        remove.setOnAction(e -> removeSelected());
        VBox left = new VBox(8, list, new HBox(8, add, remove));
        VBox.setVgrow(list, Priority.ALWAYS);

        editor.setStyle("-fx-font-family: 'monospace'; -fx-font-size: 13px;");
        editor.setWrapText(false);
        editor.textProperty().addListener((o, was, now) -> { if (!loadingEditor) { dirty = true; applyItem.setDisable(false); previewDelay.playFromStart(); } });
        previewDelay.setOnFinished(e -> showPreview());
        applyItem.setOnAction(e -> applyEditor());
        itemStatus.setWrapText(true);
        VBox right = new VBox(8, editor, new HBox(10, applyItem, itemStatus));
        VBox.setVgrow(editor, Priority.ALWAYS);
        ((HBox) right.getChildren().get(1)).setAlignment(Pos.CENTER_LEFT);

        VBox side = new VBox(8, preview);
        HBox body = new HBox(12, left, right, side);
        HBox.setHgrow(right, Priority.ALWAYS);
        VBox.setVgrow(body, Priority.ALWAYS);

        // ---- actions
        Button check = new Button(I18n.t("Check"));
        check.setOnAction(e -> runCheck(true));
        Button test = new Button(I18n.t("Test in the editor"));
        test.setOnAction(e -> testInstall());
        Button exportBundle = new Button(I18n.t("Export bundle (.zip)…"));
        exportBundle.setOnAction(e -> exportBundle());
        Button exportJson = new Button(I18n.t("Export package (.json)…"));
        exportJson.setOnAction(e -> exportJson());
        Button post = new Button(I18n.t("Post as asset…"));
        post.getStyleClass().add("button-primary");
        post.setOnAction(e -> postAsAsset());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox actions = new HBox(8, check, test, spacer, exportBundle, exportJson, post);
        for (javafx.scene.Node n : actions.getChildren()) if (n instanceof Button b) b.setMinWidth(Region.USE_PREF_SIZE);   // never "Expor..."
        saveDetails.setMinWidth(Region.USE_PREF_SIZE);
        actions.setAlignment(Pos.CENTER_LEFT);
        status.setWrapText(true);
        status.setStyle("-fx-font-size: 13px;");

        Label hint = new Label(I18n.t("A package holds data only: curves, filters and text settings. Nothing in it can run."));
        hint.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
        hint.setWrapText(true);

        VBox root = new VBox(10, details, body, actions, status, hint);
        root.setPadding(new Insets(16));
        root.getStyleClass().add("storage-dialog");

        stage.setTitle(project.getProjectTitle());
        if (owner != null) stage.initOwner(owner);
        Scene scene = new Scene(root, 1180, 700);
        AppUi.applyAppStyles(scene);
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> {
            if (dirty && !confirmDiscard()) e.consume();
        });
        stage.setMinWidth(1000);
        stage.setMinHeight(520);
        stage.setOnHidden(e -> {
            OPEN.remove(project.getProjectPath());
            previewDelay.stop();
            preview.close();
        });

        loadDetails();
        reloadList(null);
        applyItem.setDisable(true);
    }

    // ---- showing the draft ---------------------------------------------------------------------------------

    private void loadDetails() {
        try {
            nameField.setText(CreatorProject.meta(draft, "name"));
            idField.setText(CreatorProject.meta(draft, "id"));
            authorField.setText(CreatorProject.meta(draft, "author"));
            versionField.setText(CreatorProject.meta(draft, "version"));
            descriptionField.setText(CreatorProject.meta(draft, "description"));
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
        }
    }

    /** Fills the list from the draft and selects the item with this key ("section:id"), or the first one. */
    private void reloadList(String select) {
        try {
            List<CreatorProject.Item> items = CreatorProject.items(draft);
            loadingEditor = true;
            list.getItems().setAll(items);
            loadingEditor = false;
            CreatorProject.Item pick = null;
            for (CreatorProject.Item it : items) if (select != null && (it.section + ":" + it.id).equals(select)) pick = it;
            if (pick == null && !items.isEmpty()) pick = items.get(0);
            if (pick != null) list.getSelectionModel().select(pick);
            showItem(pick);
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
        }
    }

    private void showItem(CreatorProject.Item item) {
        current = item;
        loadingEditor = true;
        try {
            editor.setText(item == null ? "" : CreatorProject.itemJson(draft, item.section, item.id));
        } catch (ClipAnimationLoader.FormatException e) {
            editor.setText("");
        }
        editor.setDisable(item == null);
        loadingEditor = false;
        dirty = false;
        applyItem.setDisable(true);
        itemStatus.setText("");
        showPreview();
    }

    /** Plays what the editor holds now, applied or not; text that can't be read keeps the last picture and says why. */
    private void showPreview() {
        previewDelay.stop();
        if (current == null) { preview.clear(); return; }
        try {
            preview.show(draft, current.section, editor.getText());
            if (dirty) itemStatus.setText("");
        } catch (ClipAnimationLoader.FormatException e) {
            itemStatus.setText(e.getMessage());
            itemStatus.setStyle("-fx-text-fill: -color-danger-fg;");
        }
    }

    // ---- editing --------------------------------------------------------------------------------------------

    private void saveDetails() {
        try {
            int version;
            try { version = Integer.parseInt(versionField.getText().trim()); }
            catch (NumberFormatException e) { { fail(I18n.t("The version is a whole number from 1.")); return; } }
            String newId = idField.getText().trim();
            commit(CreatorProject.setMeta(draft, newId.equals(CreatorProject.meta(draft, "id")) ? null : newId, nameField.getText(),
                    authorField.getText(), descriptionField.getText(), version), null);
            loadDetails();
            ok(I18n.t("Details saved."));
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
        }
    }

    private void applyEditor() {
        if (current == null) return;
        try {
            String newDraft = CreatorProject.putItem(draft, current.section, current.id, editor.getText());
            String newId = CreatorProject.idOfItem(editor.getText());
            commit(newDraft, current.section + ":" + (newId == null ? current.id : newId));
            itemStatus.setText(I18n.t("Applied."));
            itemStatus.setStyle("-fx-text-fill: -color-success-fg;");
        } catch (ClipAnimationLoader.FormatException e) {
            itemStatus.setText(e.getMessage());
            itemStatus.setStyle("-fx-text-fill: -color-danger-fg;");
        }
    }

    private void addItem(String section) {
        if (dirty && !confirmDiscard()) return;
        try {
            String newDraft = CreatorProject.addStarter(draft, section);
            List<CreatorProject.Item> before = CreatorProject.items(draft);
            List<CreatorProject.Item> after = CreatorProject.items(newDraft);
            String key = null;
            for (CreatorProject.Item it : after) {
                boolean old = false;
                for (CreatorProject.Item b : before) if (b.section.equals(it.section) && b.id.equals(it.id)) old = true;
                if (!old) key = it.section + ":" + it.id;
            }
            commit(newDraft, key);
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
        }
    }

    private void removeSelected() {
        CreatorProject.Item item = list.getSelectionModel().getSelectedItem();
        if (item == null) return;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("Remove this item from the package?"), ButtonType.OK, ButtonType.CANCEL);
        confirm.initOwner(stage);
        confirm.setHeaderText(item.name.isEmpty() ? item.id : item.name);
        if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        try {
            dirty = false;
            commit(CreatorProject.removeItem(draft, item.section, item.id), null);
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
        }
    }

    /** Keeps the new draft: written to the project (a rename, so a crash never leaves half a file), then the list and fields follow. */
    private void commit(String newDraft, String select) throws ClipAnimationLoader.FormatException {
        if (!write(newDraft)) return;
        draft = newDraft;
        project.setProjectTimestamp(System.currentTimeMillis());
        ProjectRepository.getInstance().refreshProjects();
        reloadList(select);
    }

    private boolean write(String newDraft) {
        File part = new File(draftFile.getPath() + ".part");
        try {
            Files.write(part.toPath(), newDraft.getBytes(StandardCharsets.UTF_8));
            Files.move(part.toPath(), draftFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            fail(I18n.t("Couldn't save the project: ") + e.getMessage());
            return false;
        }
    }

    private boolean confirmDiscard() {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("This item has changes that were not applied. Discard them?"), ButtonType.OK, ButtonType.CANCEL);
        a.initOwner(stage);
        boolean yes = a.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
        if (yes) dirty = false;
        return yes;
    }

    // ---- check / test / export / post ----------------------------------------------------------------------

    private boolean runCheck(boolean say) {
        try {
            SharedPackage.Info info = CreatorProject.check(draft, ClipAnimationAssets.packagesDir());
            if (say) ok(I18n.f("Valid: %d items.", info.itemCount()));
            return true;
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
            return false;
        }
    }

    private void testInstall() {
        if (!runCheck(false)) return;
        try {
            SharedPackage.Info info = ClipAnimationAssets.importPackage(draft);
            ok(I18n.f("Installed \"%s\" in this app. Its items are in the editor's pickers now. Installing again after a change updates them; removed or renamed items go at the next start.", info.name));
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
        }
    }

    private void exportBundle() {
        if (!runCheck(false)) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Export bundle"));
        chooser.setInitialFileName(safeId() + ".zip");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("OpenEditz package bundle (.zip)"), "*.zip"));
        File out = chooser.showSaveDialog(stage);
        if (out == null) return;
        try {
            CreatorProject.exportBundle(draft, AssetPreviewMaker.jpegForPackage(draft), out, ClipAnimationAssets.packagesDir());
            ok(I18n.t("Exported. Importing this file (Assets or Animation packs > Import) installs the package."));
        } catch (ClipAnimationLoader.FormatException e) {
            fail(e.getMessage());
        }
    }

    private void exportJson() {
        if (!runCheck(false)) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Export package"));
        chooser.setInitialFileName(safeId() + ".json");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("Package (.json)"), "*.json"));
        File out = chooser.showSaveDialog(stage);
        if (out == null) return;
        try {
            Files.write(out.toPath(), draft.getBytes(StandardCharsets.UTF_8));
            ok(I18n.t("Exported."));
        } catch (IOException e) {
            fail(e.getMessage());
        }
    }

    private void postAsAsset() {
        if (!runCheck(false)) return;
        try {
            File dir = Files.createTempDirectory("openeditz-post").toFile();
            File file = new File(dir, safeId() + ".json");
            Files.write(file.toPath(), draft.getBytes(StandardCharsets.UTF_8));
            file.deleteOnExit();
            dir.deleteOnExit();
            PostAssetWindow.showFile(stage, file, nameField.getText().trim(), null);
        } catch (IOException e) {
            fail(e.getMessage());
        }
    }

    private String safeId() {
        try { return CreatorProject.meta(draft, "id"); } catch (ClipAnimationLoader.FormatException e) { return "package"; }
    }

    private void ok(String message) {
        status.setStyle("-fx-text-fill: -color-success-fg; -fx-font-size: 13px;");
        status.setText(message);
    }

    private void fail(String message) {
        status.setStyle("-fx-text-fill: -color-danger-fg; -fx-font-size: 13px;");
        status.setText(message);
    }

    private static String sectionLabel(String section) { return I18n.t(singular(section)); }

    private static String singular(String section) {
        switch (section) {
            case "animations": return "Animation";
            case "effects": return "Effect";
            case "transitions": return "Transition";
            default: return "Text animation";
        }
    }
}
