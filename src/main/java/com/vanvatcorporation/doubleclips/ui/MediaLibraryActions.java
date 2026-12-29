package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.vanvatcorporation.doubleclips.ProjectLibrary;
import com.vanvatcorporation.doubleclips.ProjectLibrary.Item;
import com.vanvatcorporation.doubleclips.ProjectLibrary.Kind;
import com.vanvatcorporation.doubleclips.ProjectLibrary.LibraryException;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.helper.MediaHelper;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.VBox;
import javafx.scene.control.Label;
import javafx.geometry.Insets;
import javafx.stage.FileChooser;
import javafx.stage.Window;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the Media tab's buttons and right-click menu do: add a file to the timeline, rename it, replace it, delete
 * it (or all the unused ones), make a solid-colour image. The file work and the changes to the clips are in
 * {@link ProjectLibrary}; this only asks the questions and reports back, as the iOS panel does.
 * <p>
 * Rename, replace and delete change files on disk, which earlier undo steps cannot bring back, so those clear
 * the undo history.
 */
public final class MediaLibraryActions {

    /** What the editor lends to the actions. */
    public interface Host {
        Window window();

        String projectPath();

        Timeline timeline();

        float playhead();

        Track selectedTrack();

        /** Adds {@code clip} to track {@code trackIndex} (making tracks as needed) as one undoable step, selects it and moves the playhead to its end. */
        void addClip(Clip clip, int trackIndex);

        /** The timeline changed: redraw it, save the project. */
        void timelineChanged();

        /** Draw the Media tab again from the files on disk. */
        void reloadLibrary();

        void clearHistory();

        /** Builds the preview proxies for a file (replace makes the old ones stale), in the background with a progress dialog. */
        void rebuildProxies(File file, ClipType type, MediaHelper.MediaInfo info, Runnable done);

        void toast(String text);
    }

    private final Host host;

    public MediaLibraryActions(Host host) {
        this.host = host;
    }

    private void error(String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, message);
        alert.initOwner(host.window());
        alert.showAndWait();
    }

    private static ProjectLibrary.Probe toProbe(Kind kind, MediaHelper.MediaInfo info) {
        return new ProjectLibrary.Probe(kind, info.duration, info.width, info.height, info.hasAudio);
    }

    // ---- add to the timeline -------------------------------------------------------------------------

    private static boolean isFree(Track track, float start, float length) {
        for (Clip c : track.clips) {
            if (c.startTime < start + length && c.startTime + c.duration > start) return false;
        }
        return true;
    }

    /**
     * Adds the file at the playhead: on the selected track if there is one, otherwise on the first track that is
     * free there, otherwise on a new track. (Not an error when nothing is selected.)
     */
    public void addToTimeline(Item item) {
        Kind kind = item.kind;
        new Thread(() -> {
            MediaHelper.MediaInfo info = MediaHelper.probeMediaInfo(item.file.getAbsolutePath());
            Platform.runLater(() -> place(item, kind, info));
        }, "media-probe").start();
    }

    private void place(Item item, Kind kind, MediaHelper.MediaInfo info) {
        Timeline timeline = host.timeline();
        float length = Math.max(0.5f, info.duration);
        float start = Math.max(0f, host.playhead());
        int trackIndex;
        Track selected = host.selectedTrack();
        if (selected != null && timeline.tracks.contains(selected)) {
            trackIndex = timeline.tracks.indexOf(selected);
        } else {
            trackIndex = timeline.tracks.size(); // a new track unless one is free
            for (int i = 0; i < timeline.tracks.size(); i++) {
                if (isFree(timeline.tracks.get(i), start, length)) {
                    trackIndex = i;
                    break;
                }
            }
        }
        Clip clip = new Clip(item.name, start, length, trackIndex, kind.clipType(),
                info.hasAudio || kind == Kind.AUDIO, info.width, info.height);
        host.addClip(clip, trackIndex);
        host.toast(I18n.f("Added to Track %s", trackIndex + 1));
    }

    // ---- rename ------------------------------------------------------------------------------------------

    public void rename(Item item) {
        String leaf = ProjectLibrary.leafOf(item.name);
        String ext = leaf.contains(".") ? leaf.substring(leaf.lastIndexOf('.') + 1) : "";
        String stem = ext.isEmpty() ? leaf : leaf.substring(0, leaf.length() - ext.length() - 1);
        TextInputDialog ask = new TextInputDialog(stem);
        ask.initOwner(host.window());
        ask.setTitle(I18n.t("Rename"));
        ask.setHeaderText(I18n.f("Rename %s", item.name));
        ask.setContentText(I18n.t("Name:"));
        Optional<String> typed = ask.showAndWait();
        if (!typed.isPresent()) return;
        try {
            String newName = ProjectLibrary.typedMediaName(item.name, typed.get());
            if (newName.equals(item.name)) return;
            ProjectLibrary.rename(item.name, newName, host.projectPath());
            ProjectLibrary.renameInTimeline(host.timeline(), item.name, newName);
            host.clearHistory();
            host.timelineChanged();
            host.reloadLibrary();
            host.toast(I18n.f("Renamed to %s", newName));
        } catch (LibraryException e) {
            error(I18n.t(e.getMessage()));
        }
    }

    // ---- folders -----------------------------------------------------------------------------------------

    /** "New folder...": asks for a name and makes it inside {@code parent} ("" = Clips). */
    public void newFolder(String parent) {
        TextInputDialog ask = new TextInputDialog("");
        ask.initOwner(host.window());
        ask.setTitle(I18n.t("New folder"));
        ask.setHeaderText(I18n.t("New folder"));
        ask.setContentText(I18n.t("Name:"));
        Optional<String> typed = ask.showAndWait();
        if (!typed.isPresent()) return;
        try {
            ProjectLibrary.createFolder(typed.get(), parent, host.projectPath());
            host.reloadLibrary();
        } catch (LibraryException e) {
            error(e.getMessage());
        }
    }

    /** "Move to folder...": a list of every folder (and Clips itself); the clips that use the file follow it. */
    public void moveToFolder(Item item) {
        List<String> choices = new ArrayList<>();
        choices.add("");
        choices.addAll(ProjectLibrary.folders(host.projectPath()));
        javafx.scene.control.ChoiceDialog<String> ask = new javafx.scene.control.ChoiceDialog<>(ProjectLibrary.parentOf(item.name), choices);
        ask.initOwner(host.window());
        ask.setTitle(I18n.t("Move to folder"));
        ask.setHeaderText(I18n.t("Move to folder"));
        ask.setContentText(I18n.t("Folder:"));
        Optional<String> chosen = ask.showAndWait();
        if (!chosen.isPresent() || chosen.get().equals(ProjectLibrary.parentOf(item.name))) return;
        String newName = ProjectLibrary.movedName(item.name, chosen.get());
        try {
            ProjectLibrary.rename(item.name, newName, host.projectPath());
            ProjectLibrary.renameInTimeline(host.timeline(), item.name, newName);
            host.clearHistory();
            host.timelineChanged();
            host.reloadLibrary();
            host.toast(I18n.f("Moved to %s", chosen.get().isEmpty() ? "Clips" : chosen.get()));
        } catch (LibraryException e) {
            error(e.getMessage());
        }
    }

    public void deleteFolder(String folder) {
        List<Item> inside = new ArrayList<>();
        for (Item item : ProjectLibrary.scan(host.projectPath())) if (item.name.startsWith(folder + "/")) inside.add(item);
        java.util.Map<String, Integer> usage = ProjectLibrary.usage(host.timeline());
        int used = 0;
        for (Item item : inside) used += usage.getOrDefault(item.name, 0);
        String message = I18n.f(inside.size() == 1 ? "It holds %s file.%s This can't be undone." : "It holds %s files.%s This can't be undone.", inside.size(), used > 0 ? I18n.f(used == 1 ? " %s clip on the timeline use them and will be removed too." : " %s clips on the timeline use them and will be removed too.", used) : "");
        if (!confirm(I18n.f("Delete the folder %s?", ProjectLibrary.leafOf(folder)), message)) return;
        List<String> names = new ArrayList<>();
        for (Item item : inside) names.add(item.name);
        ProjectLibrary.removeClipsUsing(host.timeline(), names);
        ProjectLibrary.deleteFolder(folder, host.projectPath());
        host.clearHistory();
        host.timelineChanged();
        host.reloadLibrary();
    }

    // ---- delete ----------------------------------------------------------------------------------------------

    private boolean confirm(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.OK, ButtonType.CANCEL);
        alert.initOwner(host.window());
        alert.setTitle(title);
        alert.setHeaderText(title);
        return alert.showAndWait().filter(b -> b == ButtonType.OK).isPresent();
    }

    public void delete(Item item) {
        int used = ProjectLibrary.usage(host.timeline()).getOrDefault(item.name, 0);
        String message = ProjectLibrary.inScene(host.timeline(), item.name) ? I18n.t("A 3D scene uses it and will lose it. This can't be undone.") : used > 0
                ? I18n.f(used == 1 ? "It is used by %s clip on the timeline, which will be removed too. This can't be undone." : "It is used by %s clips on the timeline, which will be removed too. This can't be undone.", used)
                : I18n.t("This can't be undone.");
        if (!confirm(I18n.f("Delete %s?", item.name), message)) return;
        deleteFiles(Collections.singletonList(item));
    }

    public void deleteUnused(List<Item> unused) {
        if (unused.isEmpty()) {
            host.toast(I18n.t("No unused files"));
            return;
        }
        long bytes = 0;
        for (Item i : unused) bytes += i.bytes;
        if (!confirm(I18n.f(unused.size() == 1 ? "Delete %s unused file?" : "Delete %s unused files?", unused.size()),
                I18n.f("Frees %s. No clip uses them. This can't be undone.", readableSize(bytes)))) return;
        deleteFiles(unused);
    }

    private void deleteFiles(List<Item> items) {
        List<String> names = new ArrayList<>();
        for (Item i : items) names.add(i.name);
        int removedClips = ProjectLibrary.removeClipsUsing(host.timeline(), names);
        for (String name : names) ProjectLibrary.delete(name, host.projectPath());
        host.clearHistory();
        host.timelineChanged(); // also drops the removed clips from the selection
        host.reloadLibrary();
        host.toast(names.size() == 1 ? I18n.f("Deleted %s", names.get(0)) : I18n.f("Deleted %s files", names.size()));
    }

    public static String readableSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double v = bytes / 1024.0;
        String[] units = {"KB", "MB", "GB", "TB"};
        int u = 0;
        while (v >= 1024 && u < units.length - 1) {
            v /= 1024;
            u++;
        }
        return String.format(java.util.Locale.ROOT, v < 10 ? "%.1f %s" : "%.0f %s", v, units[u]);
    }

    // ---- replace ------------------------------------------------------------------------------------------------

    /** Every clip that uses the file switches to the new one, keeping its place; trims are clamped to the new length. */
    public void replace(Item old) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.f("Replace %s", old.name));
        File picked = chooser.showOpenDialog(host.window());
        if (picked == null) return;

        host.toast(I18n.t("Replacing..."));
        new Thread(() -> {
            MediaHelper.MediaInfo info = MediaHelper.probeMediaInfo(picked.getAbsolutePath());
            Platform.runLater(() -> finishReplace(old, picked, info));
        }, "media-replace-probe").start();
    }

    private void finishReplace(Item old, File picked, MediaHelper.MediaInfo info) {
        Kind newKind = Kind.ofName(picked.getName());
        if (newKind != old.kind) {
            error(I18n.f("A %s clip can only be replaced by another %s file.", I18n.t(old.kind.title).toLowerCase(java.util.Locale.ROOT), I18n.t(old.kind.title).toLowerCase(java.util.Locale.ROOT)));
            return;
        }
        String newName;
        try {
            newName = ProjectLibrary.replace(old.name, picked, host.projectPath());
        } catch (LibraryException e) {
            error(e.getMessage());
            return;
        }
        ProjectLibrary.Probe probe = toProbe(newKind, info);
        int updated = 0, shortened = 0;
        for (Track track : host.timeline().tracks) {
            for (Clip clip : track.clips) {
                if (ProjectLibrary.sceneFiles(clip).contains(old.name)) {
                    com.vanvatcorporation.doubleclips.scene3d.Scene3d scene = com.vanvatcorporation.doubleclips.scene3d.Scene3d.parse(clip.sceneConfig);
                    scene.renameFile(old.name, newName);
                    clip.sceneConfig = scene.toJson();
                    updated++;
                }
                if (ProjectLibrary.usesFile(clip, old.name)) {
                    if (ProjectLibrary.repoint(clip, newName, probe)) shortened++;
                    updated++;
                }
            }
        }
        if (!newName.equals(old.name)) ProjectLibrary.delete(old.name, host.projectPath());
        host.timeline().recalculateDuration();
        host.clearHistory();

        final int updatedClips = updated, shortenedClips = shortened;
        File replacement = new File(ProjectLibrary.clipsDirectory(host.projectPath()), newName);
        Runnable finish = () -> {
            host.timelineChanged();
            host.reloadLibrary();
            String text = updatedClips == 0 ? I18n.f("Replaced %s", old.name)
                    : I18n.f(updatedClips == 1 ? "Replaced in %s clip" : "Replaced in %s clips", updatedClips);
            if (shortenedClips > 0) text += I18n.f(" \u00B7 %s shortened to fit", shortenedClips);
            host.toast(text);
        };
        // The old proxies are stale (or gone): make new ones for the new file, then redraw.
        host.rebuildProxies(replacement, newKind.clipType(), info, finish);
    }

    // ---- outside the app: file manager, default app, path, copy -------------------------------------------------------

    /** True when the media is a pointer to a file elsewhere (the Media tab's "keep the original" import) rather than a file in Clips. */
    public boolean isPointer(Item item) {
        return com.vanvatcorporation.doubleclips.MediaLinks.of(host.projectPath()).isLink(item.name);
    }

    /** Shows the file in Explorer / Finder / the file manager. For a pointer that is the ORIGINAL file, wherever it lives. */
    public void revealInFileManager(Item item) {
        if (!item.file.exists()) { error(I18n.f("The file is missing: %s", item.file.getAbsolutePath())); return; }
        reveal(item.file);
    }

    /** Opens the project's Clips folder itself (or the folder the Media tab is showing). */
    public void openClipsFolder(String folder) {
        File dir = folder == null || folder.isEmpty() ? ProjectLibrary.clipsDirectory(host.projectPath())
                : new File(ProjectLibrary.clipsDirectory(host.projectPath()), folder);
        if (!dir.isDirectory()) dir = ProjectLibrary.clipsDirectory(host.projectPath());
        openInSystem(dir);
    }

    /** Opens the file with the computer's default app for it. */
    public void openWithDefaultApp(Item item) {
        if (!item.file.exists()) { error(I18n.f("The file is missing: %s", item.file.getAbsolutePath())); return; }
        openInSystem(item.file);
    }

    public void copyPath(Item item) {
        javafx.scene.input.ClipboardContent content = new javafx.scene.input.ClipboardContent();
        content.putString(item.file.getAbsolutePath());
        javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
        host.toast(I18n.t("Path copied"));
    }

    /** Makes a copy next to the file (for a pointer: a local copy of the original), with its own preview proxies. */
    public void duplicate(Item item) {
        final String newName;
        try {
            newName = ProjectLibrary.duplicate(item.name, item.file, host.projectPath());
        } catch (LibraryException e) {
            error(e.getMessage());
            return;
        }
        host.toast(I18n.t("Copying..."));
        final File copy = new File(ProjectLibrary.clipsDirectory(host.projectPath()), newName);
        new Thread(() -> {
            MediaHelper.MediaInfo info = MediaHelper.probeMediaInfo(copy.getAbsolutePath());
            Platform.runLater(() -> host.rebuildProxies(copy, item.kind.clipType(), info, () -> {
                host.reloadLibrary();
                host.toast(I18n.f("Copied as %s", newName));
            }));
        }, "media-duplicate-probe").start();
    }

    private static void reveal(File file) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        try {
            if (os.contains("win")) {
                new ProcessBuilder("explorer.exe", "/select,", file.getAbsolutePath()).start();
            } else if (os.contains("mac")) {
                new ProcessBuilder("open", "-R", file.getAbsolutePath()).start();
            } else {
                openInSystem(file.getParentFile());     // most Linux file managers can't select a file; open its folder
            }
        } catch (java.io.IOException e) {
            openInSystem(file.getParentFile());
        }
    }

    private static void openInSystem(File fileOrFolder) {
        new Thread(() -> {
            try {
                if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN)) {
                    java.awt.Desktop.getDesktop().open(fileOrFolder);
                    return;
                }
            } catch (Exception ignored) {
                // fall through to the command line openers
            }
            String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
            try {
                if (os.contains("win")) new ProcessBuilder("explorer.exe", fileOrFolder.getAbsolutePath()).start();
                else if (os.contains("mac")) new ProcessBuilder("open", fileOrFolder.getAbsolutePath()).start();
                else new ProcessBuilder("xdg-open", fileOrFolder.getAbsolutePath()).start();
            } catch (java.io.IOException ignored) {
                // nothing else to try
            }
        }, "open-in-system").start();
    }

    // ---- solid colour -----------------------------------------------------------------------------------------------

    public void solidColor() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(host.window());
        dialog.setTitle(I18n.t("Solid colour"));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        ColorPicker picker = new ColorPicker(javafx.scene.paint.Color.web("#2D7DFF"));
        Label hint = new Label(I18n.t("Makes a 1920x1080 image in the project. Transparency is kept."));
        hint.setWrapText(true);
        VBox box = new VBox(10, picker, hint);
        box.setPadding(new Insets(12));
        dialog.getDialogPane().setContent(box);
        if (!dialog.showAndWait().filter(b -> b == ButtonType.OK).isPresent()) return;
        javafx.scene.paint.Color c = picker.getValue();
        java.awt.Color color = new java.awt.Color((float) c.getRed(), (float) c.getGreen(), (float) c.getBlue(), (float) c.getOpacity());
        try {
            String name = ProjectLibrary.createSolidColorImage(color, host.projectPath());
            host.reloadLibrary();
            host.toast(I18n.f("Created %s", name));
        } catch (LibraryException e) {
            error(e.getMessage());
        }
    }
}
