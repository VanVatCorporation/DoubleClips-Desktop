package com.vanvatcorporation.doubleclips.ui;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.ClipPreset;
import com.vanvatcorporation.doubleclips.ClipPresetLibrary;
import com.vanvatcorporation.doubleclips.ProjectGson;
import com.vanvatcorporation.doubleclips.ProjectLibrary;
import com.vanvatcorporation.doubleclips.StyleSearch;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.data.storage.StorageHelper;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignI;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The Presets tab of the editor's left panel, and "Save as preset..." of a clip's menu. See {@link ClipPreset}. */
final class ClipPresetsPanel {

    /** What it needs from the editor. */
    interface Host {
        Window window();
        String projectPath();
        VideoSettings settings();
        /** Adds the clips like a paste (one undo step), at the playhead or where they were dropped. */
        void paste(List<Clip> clips, Drop at);
        /** Lets the tile be dragged onto the timeline, showing {@code shown} on the way; a click runs {@code onClick}. */
        void draggable(Node tile, java.util.function.Supplier<Clip> shown, Runnable onClick, java.util.function.Consumer<Drop> onDrop);
        /** New files are in the project's Clips folder. */
        void filesAdded();
        void toast(String text);
        /** The list of presets is not what it was. */
        void presetsChanged();
    }

    /** Where on the timeline a preset was dropped: the start of its first clip, and the track of its topmost one. */
    static final class Drop {
        final float time;
        final int track;
        Drop(float time, int track) { this.time = time; this.track = track; }
    }

    private static final double TILE_W = 112, THUMB_W = 102, THUMB_H = 60;

    private static ClipPresetLibrary shared;

    static synchronized ClipPresetLibrary library() {
        if (shared == null) shared = new ClipPresetLibrary(new File(StorageHelper.getAppDirectory(), "clip-presets"));
        return shared;
    }

    /** A downloaded preset (Assets): into the library. Returns its name. */
    static String install(File file) throws ClipPreset.PresetException {
        return library().add(ClipPresetLibrary.read(file)).preset.name;
    }

    private final Host host;

    ClipPresetsPanel(Host host) { this.host = host; }

    // ---- the tab -----------------------------------------------------------------------------------------

    void fill(FlowPane grid, String query) {
        List<ClipPresetLibrary.Entry> all = library().list();
        int shown = 0;
        for (ClipPresetLibrary.Entry e : all) {
            if (!StyleSearch.matches(query, e.preset.name, e.preset.words(), I18n.t(typeName(e.preset.mainType())))) continue;
            grid.getChildren().add(tile(e));
            shown++;
        }
        if (shown > 0) return;
        Label empty = new Label(I18n.t(all.isEmpty()
                ? "No presets yet.\nRight-click a clip and choose \u201cSave as preset\u201d. It keeps the clip's look, keyframes, effects and text, to use in any project."
                : "Nothing found"));
        empty.setWrapText(true);
        empty.setStyle("-fx-text-fill: -color-fg-muted; -fx-text-alignment: center;");
        empty.maxWidthProperty().bind(grid.widthProperty().subtract(24));
        grid.getChildren().add(empty);
    }

    private VBox tile(ClipPresetLibrary.Entry entry) {
        ClipPreset p = entry.preset;
        StackPane thumb = new StackPane();
        thumb.getStyleClass().add("media-tile-thumb");
        thumb.setMinSize(THUMB_W, THUMB_H);
        thumb.setPrefSize(THUMB_W, THUMB_H);
        thumb.setMaxSize(THUMB_W, THUMB_H);
        Rectangle round = new Rectangle(THUMB_W, THUMB_H);
        round.setArcWidth(18);
        round.setArcHeight(18);
        thumb.setClip(round);
        String words = p.words();
        if (!words.isEmpty()) {
            Label sample = new Label(words);
            sample.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: " + (p.wordsColor().isEmpty() ? "white" : p.wordsColor()) + ";");
            sample.setMaxWidth(THUMB_W - 12);
            if (p.hasDarkWords()) thumb.setStyle("-fx-background-color: #E9EAEF;");
            thumb.getChildren().add(sample);
        } else {
            thumb.getChildren().add(new FontIcon(icon(p.mainType())));
        }

        Label name = new Label(p.name);
        name.getStyleClass().add("media-tile-name");
        name.setMaxWidth(THUMB_W);
        name.setTextOverrun(OverrunStyle.ELLIPSIS);
        VBox.setMargin(name, new Insets(1, 2, 0, 2));
        int n = p.clips().size();
        Label meta = new Label((n == 1 ? I18n.t(typeName(p.mainType())) : I18n.f("%d clips", n)) + " \u00b7 " + String.format(java.util.Locale.ROOT, "%.1fs", p.seconds()));
        meta.getStyleClass().add("media-tile-meta");
        VBox.setMargin(meta, new Insets(-3, 2, 1, 2));

        VBox box = new VBox(thumb, name, meta);
        box.setAlignment(Pos.TOP_LEFT);
        box.setPrefWidth(TILE_W);
        box.setMaxWidth(TILE_W);
        box.getStyleClass().addAll("media-grid-item", "media-tile");
        javafx.scene.control.Tooltip.install(box, new javafx.scene.control.Tooltip(p.name + "\n" + I18n.t("Click to add it at the playhead, or drag it to the timeline")));
        host.draggable(box, () -> dragged(p), () -> add(p, null), at -> add(p, at));
        box.setOnContextMenuRequested(e -> {
            ContextMenu menu = PopupGuard.menu();
            menu.getItems().addAll(
                    item("Add at the playhead", () -> add(p, null)), new SeparatorMenuItem(),
                    item("Rename...", () -> rename(entry)),
                    item("Share as an asset...", () -> PostAssetWindow.showFile(host.window(), entry.file, p.name, null)),
                    item("Export to a file...", () -> export(entry)), new SeparatorMenuItem(),
                    item("Delete", () -> delete(entry)));
            menu.show(box, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        return box;
    }

    /** The one bar that stands for the whole preset while it is dragged. */
    private static Clip dragged(ClipPreset p) {
        ClipType type;
        try { type = ClipType.valueOf(p.mainType()); } catch (IllegalArgumentException e) { type = ClipType.EFFECT; }
        Clip bar = new Clip(p.name, 0, (float) Math.max(0.1, p.seconds()), 0, type, false, 1280, 720);
        if (type == ClipType.TEXT) bar.textContent = p.words().isEmpty() ? p.name : p.words();
        return bar;
    }

    private static MenuItem item(String text, Runnable action) {
        MenuItem m = new MenuItem(I18n.t(text));
        m.setOnAction(e -> action.run());
        return m;
    }

    static Ikon icon(String type) {
        switch (type) {
            case "VIDEO": return MaterialDesignM.MOVIE_OPEN_OUTLINE;
            case "IMAGE": return MaterialDesignI.IMAGE_OUTLINE;
            case "AUDIO": return MaterialDesignW.WAVEFORM;
            case "TEXT": return MaterialDesignF.FORMAT_TEXT;
            case "EFFECT": return MaterialDesignC.CREATION;
            default: return MaterialDesignB.BOOKMARK_OUTLINE;
        }
    }

    private static String typeName(String type) {
        switch (type) {
            case "VIDEO": return "Video";
            case "IMAGE": return "Image";
            case "AUDIO": return "Audio";
            case "TEXT": return "Text";
            case "EFFECT": return "Effect";
            default: return "Clip";
        }
    }

    // ---- actions -----------------------------------------------------------------------------------------

    /** "Save as preset...": the selected clips, under a name the user types. */
    void save(List<Clip> clips) {
        if (clips.isEmpty()) return;
        Clip first = clips.get(0);
        String suggestion = first.type == ClipType.TEXT && first.textContent != null && !first.textContent.isBlank()
                ? first.textContent.trim().split("\\R")[0] : ProjectLibrary.leafOf(String.valueOf(first.getClipName())).replaceFirst("\\.[A-Za-z0-9]{1,5}$", "");
        if (suggestion.length() > 40) suggestion = suggestion.substring(0, 40).trim();
        String name = ask("Save as preset", clips.stream().anyMatch(c -> c.type == ClipType.VIDEO || c.type == ClipType.IMAGE || c.type == ClipType.AUDIO)
                ? "The preset keeps everything about the clips except their media files." : "The preset keeps everything about the clips.", suggestion);
        if (name == null) return;
        try {
            VideoSettings s = host.settings();
            ClipPresetLibrary.Entry saved = library().add(ClipPreset.make(name, sources(clips), s.videoWidth, s.videoHeight, s.frameRate, System.currentTimeMillis()));
            host.toast(I18n.f("Saved \u201c%s\u201d to Presets", saved.preset.name));
            host.presetsChanged();
        } catch (ClipPreset.PresetException e) {
            error(e.getMessage());
        }
    }

    static List<ClipPreset.Source> sources(List<Clip> clips) {
        Gson gson = ProjectGson.forSave();
        List<ClipPreset.Source> out = new ArrayList<>();
        for (Clip c : clips) {
            double footage = c.type == ClipType.VIDEO || c.type == ClipType.AUDIO ? c.timeMapSnapshot().sourceOffset(c.duration) : c.duration;
            out.add(new ClipPreset.Source(gson.toJsonTree(c).getAsJsonObject(), footage));
        }
        return out;
    }

    void add(ClipPreset preset) { add(preset, null); }

    /** Adds the preset at the playhead (or where it was dropped); each media file it played gets a grey stand-in in the project, ready for "Replace file". */
    private void add(ClipPreset preset, Drop at) {
        try {
            Map<ClipPreset.Media, String> files = standIns(preset, host.projectPath());
            if (!files.isEmpty()) host.filesAdded();
            host.paste(clips(preset, files), at);
            int fonts = missingFonts(preset, host.projectPath());
            if (fonts > 0) host.toast(I18n.t("This preset uses a font that isn't in the project."));
            else if (!files.isEmpty()) host.toast(I18n.t("Added. Right-click the grey file in Media and choose Replace file to use your own."));
        } catch (IOException | RuntimeException e) {
            error(I18n.t("The preset could not be added.") + "\n\n" + e.getMessage());
        }
    }

    static Map<ClipPreset.Media, String> standIns(ClipPreset preset, String projectPath) throws IOException {
        Map<ClipPreset.Media, String> files = new LinkedHashMap<>();
        File clipsFolder = ProjectLibrary.clipsDirectory(projectPath);
        Files.createDirectories(clipsFolder.toPath());
        for (ClipPreset.Media m : preset.media()) {
            String name = ProjectLibrary.uniqueName(ProjectLibrary.safeFileName(m.fileName(preset.name)), clipsFolder);
            try (InputStream in = ClipPresetsPanel.class.getResourceAsStream("/placeholders/" + m.standIn())) {
                if (in == null) throw new IOException(m.standIn());
                Files.copy(in, new File(clipsFolder, name).toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            files.put(m, name);
        }
        return files;
    }

    static List<Clip> clips(ClipPreset preset, Map<ClipPreset.Media, String> files) {
        Gson gson = ProjectGson.forLoad();
        List<Clip> out = new ArrayList<>();
        for (JsonObject o : preset.place(files)) {
            Clip c = gson.fromJson(o, Clip.class);
            c.filterNullAfterLoad();
            out.add(c);
        }
        return out;
    }

    private static int missingFonts(ClipPreset preset, String projectPath) {
        int missing = 0;
        for (String f : preset.fontFiles()) if (!new File(new File(projectPath, "Fonts"), f).exists()) missing++;
        return missing;
    }

    private void rename(ClipPresetLibrary.Entry entry) {
        String name = ask("Rename", null, entry.preset.name);
        if (name == null || name.trim().equals(entry.preset.name)) return;
        try { library().rename(entry, name); } catch (ClipPreset.PresetException e) { error(e.getMessage()); }
        host.presetsChanged();
    }

    private void export(ClipPresetLibrary.Entry entry) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Export to a file..."));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        chooser.setInitialFileName(ClipPresetLibrary.fileName(entry.preset.name));
        File file = chooser.showSaveDialog(host.window());
        if (file == null) return;
        try {
            Files.write(file.toPath(), entry.preset.text().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            error(I18n.t("The preset could not be saved."));
        }
    }

    /** The tab's Import button: preset files from this computer. */
    void importFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Import presets"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        List<File> files = chooser.showOpenMultipleDialog(host.window());
        if (files == null) return;
        for (File f : files) {
            try { install(f); } catch (ClipPreset.PresetException e) { error(f.getName() + "\n\n" + I18n.t(e.getMessage())); }
        }
        host.presetsChanged();
    }

    private void delete(ClipPresetLibrary.Entry entry) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("Clips you already added from it stay in your projects."), ButtonType.CANCEL, ButtonType.OK);
        alert.setHeaderText(I18n.f("Delete the preset \u201c%s\u201d?", entry.preset.name));
        alert.setTitle(I18n.t("Delete"));
        alert.initOwner(host.window());
        ((Button) alert.getDialogPane().lookupButton(ButtonType.OK)).setText(I18n.t("Delete"));
        if (alert.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        library().delete(entry);
        host.presetsChanged();
    }

    private String ask(String title, String header, String value) {
        TextInputDialog ask = new TextInputDialog(value);
        ask.initOwner(host.window());
        ask.setTitle(I18n.t(title));
        ask.setHeaderText(I18n.t(header == null ? title : header));
        ask.setContentText(I18n.t("Name:"));
        String typed = ask.showAndWait().orElse(null);
        return typed == null || typed.trim().isEmpty() ? null : typed;
    }

    private void error(String text) {
        Alert a = new Alert(Alert.AlertType.ERROR, I18n.t(text));
        a.setHeaderText(null);
        a.initOwner(host.window());
        a.show();
    }
}
