package com.vanvatcorporation.doubleclips.vcs;

import com.vanvatcorporation.doubleclips.MediaLinks;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.mcp.McpEditor;
import com.vanvatcorporation.doubleclips.mcp.McpRegistry;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.text.DateFormat;
import java.util.*;

/**
 * Versions: the project's history (saved versions, who made them, what each changed), branches, restoring, and the remote copy in
 * Van Vat Drive (push / pull, with what differs, like a code host shows it). The Drive is plain storage; every decision is made here.
 * Anything that goes over the network runs off the UI thread.
 */
public final class VersionsWindow {
    private final McpEditor editor;
    private final Vcs vcs;
    final Stage stage = new Stage();
    private final ListView<Commit> list = new ListView<>();
    private final VBox details = new VBox(8);
    private final ComboBox<String> branchBox = new ComboBox<>();
    private final Label remoteLabel = new Label();
    private final Label busy = new Label();
    private final Button push = new Button(I18n.t("Upload"));
    private final Button pull = new Button(I18n.t("Download"));
    private boolean updatingBranches;
    /** Where the remote copy lives instead of the Drive (a folder, in tests); null = the signed-in user's Drive. */
    private final RemoteStorage storage;

    public static void show(Window owner, McpEditor editor) { new VersionsWindow(owner, editor, null).stage.show(); }

    VersionsWindow(Window owner, McpEditor editor, RemoteStorage storage) {
        this.editor = editor;
        this.storage = storage;
        this.vcs = new Vcs(new File(editor.mcpProjectPath()));
        vcs.ensureInit(editor.mcpTimeline(), editor.mcpVideoSettings(), VcsAuthor.current());

        stage.setTitle(I18n.t("Versions") + " - " + editor.mcpProjectTitle());
        if (owner != null) { stage.initOwner(owner); stage.initModality(Modality.NONE); }

        Button save = new Button(I18n.t("Save version"));
        save.getStyleClass().add("accent");
        save.setOnAction(e -> saveVersion());
        branchBox.setOnAction(e -> { if (!updatingBranches && branchBox.getValue() != null) switchBranch(branchBox.getValue()); });
        Button newBranch = new Button(I18n.t("New branch"));
        newBranch.setOnAction(e -> newBranch());
        Button merge = new Button(I18n.t("Merge into this branch"));
        merge.setOnAction(e -> mergeBranch());
        push.setOnAction(e -> doPush());
        pull.setOnAction(e -> doPull());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox top = new HBox(8, save, new Label(I18n.t("Branch")), branchBox, newBranch, merge, spacer, pull, push);
        top.setAlignment(Pos.CENTER_LEFT);

        remoteLabel.getStyleClass().add("text-muted");
        busy.getStyleClass().add("text-muted");
        HBox status = new HBox(12, remoteLabel, busy);

        list.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(Commit c, boolean empty) {
                super.updateItem(c, empty);
                if (empty || c == null) { setText(null); setGraphic(null); return; }
                Label msg = new Label(c.message.isEmpty() ? I18n.t("(no message)") : c.message);
                msg.setStyle("-fx-font-weight: bold;");
                Label who = new Label(c.who() + "  \u00B7  " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(c.timeMs)));
                who.getStyleClass().add("text-muted");
                who.setStyle("-fx-font-size: 11px;");
                setGraphic(new VBox(1, msg, who));
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((o, a, c) -> showDetails(c));
        list.setPrefWidth(300);

        ScrollPane scroll = new ScrollPane(details);
        scroll.setFitToWidth(true);
        details.setPadding(new Insets(12));
        SplitPane split = new SplitPane(list, scroll);
        split.setDividerPositions(0.4);
        VBox.setVgrow(split, Priority.ALWAYS);

        VBox root = new VBox(10, top, status, split);
        root.setPadding(new Insets(14));
        stage.setScene(new Scene(root, 960, 620));
        if (owner != null && owner.getScene() != null) stage.getScene().getStylesheets().addAll(owner.getScene().getStylesheets());
        reload();
        refreshRemoteStatus(false);
    }

    // ---- local ---------------------------------------------------------------------------------------

    private void reload() {
        updatingBranches = true;
        branchBox.setItems(FXCollections.observableArrayList(vcs.branches()));
        branchBox.setValue(vcs.currentBranch());
        updatingBranches = false;
        List<Commit> log = vcs.log(vcs.currentBranch(), 300);
        list.setItems(FXCollections.observableArrayList(log));
        if (!log.isEmpty()) list.getSelectionModel().select(0);
        if (log.isEmpty()) showDetails(null);
    }

    private void showDetails(Commit c) {
        details.getChildren().clear();
        if (c == null) { details.getChildren().add(new Label(I18n.t("No versions yet."))); return; }
        Label title = new Label(c.message.isEmpty() ? I18n.t("(no message)") : c.message);
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        title.setWrapText(true);
        Label who = new Label(c.who() + "  \u00B7  " + c.shortId());
        who.getStyleClass().add("text-muted");
        Button restore = new Button(I18n.t("Restore this version"));
        restore.setOnAction(e -> restoreVersion(c));
        details.getChildren().addAll(title, who, restore, new Separator());
        List<Diff.Change> changes = vcs.changesOf(c);
        if (changes.isEmpty()) details.getChildren().add(muted(I18n.t("No changes against the version before.")));
        for (Diff.Change ch : changes) {
            Label l = new Label(ch.describe());
            l.setWrapText(true);
            details.getChildren().add(l);
        }
    }

    private void saveVersion() {
        TextInputDialog d = new TextInputDialog();
        d.initOwner(stage);
        d.setTitle(I18n.t("Save version"));
        d.setHeaderText(I18n.t("Describe what this version is (optional)"));
        d.showAndWait().ifPresent(msg -> {
            Commit c = vcs.commit(editor.mcpTimeline(), editor.mcpVideoSettings(), msg.trim(), VcsAuthor.current(), null);
            if (c == null) info(I18n.t("Nothing has changed since the last version."));
            reload();
            refreshRemoteStatus(false);
        });
    }

    private void restoreVersion(Commit c) {
        if (!confirm(I18n.t("Restore this version?"), I18n.t("The project goes back to how it was then. Nothing is lost: today's state is kept as a version first."))) return;
        vcs.autoSnapshot(editor.mcpTimeline(), editor.mcpVideoSettings(), "Before restoring " + c.shortId(), VcsAuthor.current());
        vcs.restore(c.id, editor.mcpTimeline(), editor.mcpVideoSettings(), VcsAuthor.current());
        applied();
    }

    private void switchBranch(String name) {
        if (name.equals(vcs.currentBranch())) return;
        vcs.switchTo(name, editor.mcpTimeline(), editor.mcpVideoSettings(), VcsAuthor.current());
        applied();
    }

    private void newBranch() {
        TextInputDialog d = new TextInputDialog();
        d.initOwner(stage);
        d.setTitle(I18n.t("New branch"));
        d.setHeaderText(I18n.t("Name of the new branch (a place to try something without touching the main version)"));
        d.showAndWait().ifPresent(name -> {
            String n = name.trim();
            if (n.isEmpty()) return;
            try {
                vcs.autoSnapshot(editor.mcpTimeline(), editor.mcpVideoSettings(), "Before branching", VcsAuthor.current());
                vcs.createBranch(n, true);
                reload();
            } catch (RuntimeException ex) { error(ex.getMessage()); }
        });
    }

    private void mergeBranch() {
        List<String> others = new ArrayList<>(vcs.branches());
        others.remove(vcs.currentBranch());
        for (String r : vcs.store().remoteBranches()) if (!r.equals(vcs.currentBranch())) others.add("origin/" + r);
        if (others.isEmpty()) { info(I18n.t("There is no other branch to merge.")); return; }
        ChoiceDialog<String> d = new ChoiceDialog<>(others.get(0), others);
        d.initOwner(stage);
        d.setTitle(I18n.t("Merge"));
        d.setHeaderText(I18n.t("Bring which branch into \"%s\"?").replace("%s", vcs.currentBranch()));
        d.showAndWait().ifPresent(other -> {
            try {
                Vcs.MergeOutcome r = vcs.merge(other, editor.mcpTimeline(), editor.mcpVideoSettings(), VcsAuthor.current());
                applied();
                reportMerge(r);
            } catch (RuntimeException ex) { error(ex.getMessage()); }
        });
    }

    private void reportMerge(Vcs.MergeOutcome r) {
        if (r == null || (r.commit == null && !r.fastForward)) { info(I18n.t("Already up to date.")); return; }
        if (r.conflicts.isEmpty()) { info(r.fastForward ? I18n.t("Brought up to date.") : I18n.t("Merged.")); return; }
        StringBuilder b = new StringBuilder(I18n.t("Merged. These were changed on both sides; your version was kept:")).append("\n");
        for (Merge.Conflict c : r.conflicts) b.append("\n- ").append(c.describe());
        info(b.toString());
    }

    /** After the timeline was replaced from a version: redraw the editor, save and drop the undo history (it no longer matches). */
    private void applied() {
        editor.mcpHistory().clear();
        editor.mcpRefresh();
        reload();
        refreshRemoteStatus(false);
    }

    // ---- remote --------------------------------------------------------------------------------------

    private VcsRemote remote() {
        return new VcsRemote(vcs, storage != null ? storage : new DriveRemote(DoubleClipsDrive.openEditz, editor.mcpProjectTitle()));
    }

    /** The media the project uses, by the name the project gives it, to the file on this computer (only the ones that exist). */
    private Map<String, File> mediaFiles() {
        Map<String, File> out = new LinkedHashMap<>();
        for (Track t : editor.mcpTimeline().tracks) for (Clip c : t.clips) {
            if (c.type != ClipType.VIDEO && c.type != ClipType.AUDIO && c.type != ClipType.IMAGE) continue;
            String name = c.getClipName();
            if (name == null || out.containsKey(name)) continue;
            File f = MediaLinks.resolveFile(editor.mcpProjectPath(), name);
            if (f != null && f.isFile()) out.put(name, f);
        }
        return out;
    }

    /** Where media this computer lacks would be written: the project's own Clips folder, under the same name. */
    private Map<String, File> mediaTargets() {
        Map<String, File> out = new LinkedHashMap<>();
        for (Track t : editor.mcpTimeline().tracks) for (Clip c : t.clips) {
            if (c.type != ClipType.VIDEO && c.type != ClipType.AUDIO && c.type != ClipType.IMAGE) continue;
            String name = c.getClipName();
            if (name == null || out.containsKey(name)) continue;
            File f = MediaLinks.resolveFile(editor.mcpProjectPath(), name);
            File target = insideClips(name);
            if (target != null && (f == null || !f.exists())) out.put(name, target);
        }
        return out;
    }

    /** The file {@code name} (a path inside Clips) stands for, or null when it would land outside Clips (a name from the remote is not trusted). */
    private File insideClips(String name) {
        java.nio.file.Path clips = new File(editor.mcpProjectPath(), "Clips").toPath().toAbsolutePath().normalize();
        try {
            java.nio.file.Path p = clips.resolve(name).normalize();
            return p.startsWith(clips) && !p.equals(clips) ? p.toFile() : null;
        } catch (java.nio.file.InvalidPathException e) { return null; }
    }

    private boolean signedIn() {
        if (storage != null || DoubleClipsDrive.hasSession()) return true;
        info(I18n.t("Sign in to your account first (the account button, top right)."));
        return false;
    }

    private void refreshRemoteStatus(boolean network) {
        if (!network) {
            VcsRemote.Status s = new VcsRemote(vcs, null).localStatus(editor.mcpTimeline(), editor.mcpVideoSettings());
            remoteLabel.setText(s.remoteHasData ? statusText(s) : I18n.t("Not uploaded yet. Upload keeps a copy of the history in your Van Vat Drive (OpenEditz / Remote)."));
            return;
        }
        if (!signedIn()) return;
        VcsRemote r = remote();
        work(I18n.t("Checking..."), () -> r.fetch(null, null, this::say), (VcsRemote.Status s) -> {
            r.compareWorking(s, editor.mcpTimeline(), editor.mcpVideoSettings());
            remoteLabel.setText(statusText(s));
            showRemoteDiff(s);
        });
    }

    private void showRemoteDiff(VcsRemote.Status s) {
        if (s.workingChanges.isEmpty()) return;
        details.getChildren().add(new Separator());
        Label h = new Label(I18n.t("Different from the remote copy:"));
        h.setStyle("-fx-font-weight: bold;");
        details.getChildren().add(h);
        for (Diff.Change ch : s.workingChanges) details.getChildren().add(new Label(ch.describe()));
    }

    private static String statusText(VcsRemote.Status s) {
        return I18n.t("Remote") + ": " + s.summary();
    }

    private void doPush() {
        if (!signedIn()) return;
        Commit auto = vcs.autoSnapshot(editor.mcpTimeline(), editor.mcpVideoSettings(), "Saved before upload", VcsAuthor.current());
        if (auto != null) reload();
        Map<String, File> media = mediaFiles();
        long total = media.values().stream().mapToLong(File::length).sum();
        if (total > 200L * 1024 * 1024 && !confirm(I18n.t("Upload media too?"),
                I18n.t("This project's media is %s MB. It counts against your Drive's daily upload limit.").replace("%s", String.valueOf(total / 1024 / 1024)))) {
            media = new LinkedHashMap<>();
        }
        Map<String, File> finalMedia = media;
        VcsRemote r = remote();
        work(I18n.t("Uploading..."), () -> r.push(finalMedia, this::say), (VcsRemote.PushResult pr) -> {
            info(pr.nothingToDo ? I18n.t("Nothing new to upload.") : I18n.t("Uploaded.") + " " + pr.commitsUploaded + " " + I18n.t("version(s)") + ", " + pr.mediaUploaded + " " + I18n.t("media file(s)") + ".");
            refreshRemoteStatus(false);
        });
    }

    private void doPull() {
        if (!signedIn()) return;
        VcsRemote r = remote();
        // 1: fetch off the UI thread. 2: merge into the live timeline ON it. 3: media off it, now that the new clips are known.
        work(I18n.t("Downloading..."), () -> r.fetch(null, null, this::say), (VcsRemote.Status s) -> {
            if (!McpRegistry.all().contains(editor)) return;   // the project was closed meanwhile; what was fetched is kept for next time
            Vcs.MergeOutcome merged = r.applyFetched(editor.mcpTimeline(), editor.mcpVideoSettings(), VcsAuthor.current());
            if (merged != null) applied(); else refreshRemoteStatus(false);
            Map<String, File> targets = mediaTargets();
            if (targets.isEmpty()) { reportMerge(merged); return; }
            work(I18n.t("Downloading..."), () -> r.downloadMissingMedia(targets, this::say), (Integer files) -> {
                if (files > 0 && McpRegistry.all().contains(editor)) editor.mcpRefresh();   // clips that were missing their file can show it now
                reportMerge(merged);
                if (files > 0) info(files + " " + I18n.t("media file(s) downloaded."));
            });
        });
    }

    // ---- plumbing ------------------------------------------------------------------------------------

    private interface Job<T> { T run() throws Exception; }

    /**
     * Runs {@code job} off the UI thread, then {@code done} on it. A job must never touch the live timeline (the editor keeps working on it
     * meanwhile): read what it needs before, and change the project in {@code done}.
     */
    private <T> void work(String text, Job<T> job, java.util.function.Consumer<T> done) {
        setBusy(true, text);
        Thread t = new Thread(() -> {
            try {
                T result = job.run();
                Platform.runLater(() -> {
                    setBusy(false, "");
                    try { done.accept(result); } catch (RuntimeException ex) { error(friendly(ex)); }
                });
            } catch (VcsRemote.RemoteAheadException ex) {
                Platform.runLater(() -> { setBusy(false, ""); error(ex.getMessage()); refreshRemoteStatus(true); });
            } catch (Exception ex) {
                Platform.runLater(() -> { setBusy(false, ""); error(friendly(ex)); });
            }
        }, "versions-remote");
        t.setDaemon(true);
        t.start();
    }

    private static String friendly(Exception ex) {
        String m = ex.getMessage();
        return m == null || m.isEmpty() ? ex.getClass().getSimpleName() : m;
    }

    private void setBusy(boolean on, String text) {
        push.setDisable(on);
        pull.setDisable(on);
        busy.setText(on ? text : "");
    }

    private void say(String text) { Platform.runLater(() -> busy.setText(text)); }

    private static Label muted(String text) { Label l = new Label(text); l.getStyleClass().add("text-muted"); l.setWrapText(true); return l; }

    private void info(String text) { Alert a = new Alert(Alert.AlertType.INFORMATION, text); a.initOwner(stage); a.setHeaderText(null); a.showAndWait(); }
    private void error(String text) { Alert a = new Alert(Alert.AlertType.ERROR, text); a.initOwner(stage); a.setHeaderText(null); a.showAndWait(); }
    private boolean confirm(String header, String text) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
        a.initOwner(stage);
        a.setHeaderText(header);
        return a.showAndWait().filter(b -> b == ButtonType.OK).isPresent();
    }
}
