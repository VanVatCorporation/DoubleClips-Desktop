package com.vanvatcorporation.doubleclips.live;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveClient;
import com.vanvatcorporation.doubleclips.drive.DriveNode;
import com.vanvatcorporation.doubleclips.drive.OpenEditzClient;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.vcs.DriveRemote;
import com.vanvatcorporation.doubleclips.vcs.ProjectSync;
import com.vanvatcorporation.doubleclips.vcs.Vcs;
import com.vanvatcorporation.doubleclips.vcs.VcsRemote;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Projects other people shared with me: opening one makes a copy on this computer that stays linked to their Drive folder. */
public final class SharedProjectsWindow {
    private final Stage stage = new Stage();
    private final Label status = new Label();
    private final VBox rows = new VBox(8);

    public static void show(Window owner) { new SharedProjectsWindow(owner).stage.show(); }

    private SharedProjectsWindow(Window owner) {
        stage.setTitle(I18n.t("Shared with me"));
        if (owner != null) stage.initOwner(owner);
        status.setWrapText(true);
        status.getStyleClass().add("text-muted");
        VBox root = new VBox(12, status, rows);
        root.setPadding(new Insets(18));
        ScrollPane scroll = new ScrollPane(root);
        scroll.setFitToWidth(true);
        stage.setScene(new Scene(new StackPane(scroll), 480, 380));   // the theme paints its background on the root, which a scroll pane does not show
        if (owner != null && owner.getScene() != null) stage.getScene().getStylesheets().addAll(owner.getScene().getStylesheets());
        if (!DoubleClipsDrive.hasSession()) { status.setText(I18n.t("Sign in to see the projects people shared with you.")); return; }
        status.setText(I18n.t("Loading..."));
        work(() -> DoubleClipsDrive.openEditz.sharedProjects(), this::show);
    }

    private interface Job<T> { T run() throws Exception; }

    private <T> void work(Job<T> job, Consumer<T> done) {
        Thread t = new Thread(() -> {
            try {
                T result = job.run();
                Platform.runLater(() -> done.accept(result));
            } catch (Exception ex) {
                Platform.runLater(() -> { rows.setDisable(false); status.setText(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()); });
            }
        }, "shared-projects");
        t.setDaemon(true);
        t.start();
    }

    private void show(List<DriveClient.Shared> list) {
        status.setText(list.isEmpty() ? I18n.t("Nobody has shared a project with you yet.") : "");
        for (DriveClient.Shared s : list) {
            Label name = new Label(s.node().name);
            name.setStyle("-fx-font-weight: bold;");
            Label by = new Label((s.sharedBy() == null ? "" : "@" + s.sharedBy() + "  \u00B7  ") + (ProjectSync.canEdit(s.node()) ? I18n.t("Can edit") : I18n.t("Can view")));
            by.getStyleClass().add("text-muted");
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            Button open = new Button(I18n.t("Open"));
            open.setOnAction(e -> {
                rows.setDisable(true);
                work(() -> open(DoubleClipsDrive.openEditz, s.node(), t -> Platform.runLater(() -> status.setText(t))), p -> {
                    stage.close();
                    DoubleClipsDesktop.getInstance().openEditor(p);
                });
            });
            HBox row = new HBox(10, new VBox(1, name, by), gap, open);
            row.setAlignment(Pos.CENTER_LEFT);
            rows.getChildren().add(row);
        }
    }

    /** The copy of a shared project on this computer: the one opened before, or a new one with its history and media. Blocks; not on the UI thread. */
    static ProjectData open(OpenEditzClient drive, DriveNode folder, Consumer<String> say) throws IOException {
        ProjectRepository repo = ProjectRepository.getInstance();
        for (ProjectData p : onUi(() -> new ArrayList<>(repo.projectsProperty()))) {
            if (folder.id.equals(ProjectSync.linkedId(new File(p.getProjectPath())))) return p;
        }
        ProjectData project = onUi(() -> repo.createNewProject(OpenEditzClient.safeFileName(folder.name)));
        if (project == null) throw new IOException("The project folder could not be made.");
        try {
            Vcs vcs = new Vcs(new File(project.getProjectPath()));
            ProjectSync.link(vcs.store(), folder);
            VcsRemote remote = new VcsRemote(vcs, new DriveRemote(drive, folder.name, folder.id, true));
            Timeline timeline = new Timeline();
            VideoSettings settings = VideoSettings.createDefault();
            remote.cloneInto(timeline, settings, say);   // nobody else has this timeline yet
            remote.downloadMissingMedia(ProjectSync.mediaTargets(project.getProjectPath(), timeline), say);
            onUi(() -> { repo.saveTimeline(project, timeline, settings); return null; });
            return project;
        } catch (IOException | RuntimeException e) {
            onUi(() -> { repo.deleteProject(project); return null; });   // only the empty one just made
            throw e;
        }
    }

    private static <T> T onUi(java.util.concurrent.Callable<T> work) throws IOException {
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(work);
        Platform.runLater(task);
        try { return task.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("Interrupted"); }
        catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw new IOException(e.getCause());
        }
    }
}
