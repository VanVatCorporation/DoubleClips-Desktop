package com.vanvatcorporation.doubleclips.ui.panes;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.FFmpegEdit;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.helper.CompressionHelper;
import com.vanvatcorporation.doubleclips.helper.DateHelper;
import com.vanvatcorporation.doubleclips.helper.FileHelper;
import com.vanvatcorporation.doubleclips.helper.ProjectShare;
import com.vanvatcorporation.doubleclips.helper.TaskbarHelper;
import com.vanvatcorporation.doubleclips.StyleSearch;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.ui.BackupProjectWindow;
import com.vanvatcorporation.doubleclips.ui.components.CardGrid;
import com.vanvatcorporation.doubleclips.ui.components.CoverPicture;
import com.vanvatcorporation.doubleclips.ui.components.PageHeader;
import com.vanvatcorporation.doubleclips.ui.overlays.CreateProjectOverlay;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import java.io.File;
import javafx.scene.layout.*;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignU;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class HomePane extends VBox {

    private final CardGrid projectGrid = new CardGrid(236, 18);
    private final PageHeader header;
    private final TextField search = new TextField();
    private final Label nothing = new Label();
    private final VBox welcomePane;
    private final ScrollPane scrollPane;
    /** The cards by project folder, with what they show: a card is only built again when that changed. */
    private final Map<String, Card> cards = new HashMap<>();

    private record Card(String shows, Node node) { }

    public HomePane() {
        setSpacing(18);
        setPadding(new Insets(28, 32, 0, 32));
        getStyleClass().add("content-pane");

        search.setPromptText(I18n.t("Search projects"));
        search.getStyleClass().add("page-search");
        search.setPrefWidth(220);
        search.textProperty().addListener((o, was, now) -> renderProjects());
        header = new PageHeader(I18n.t("Projects"), "", search, sortButton());

        FlowPane actions = new FlowPane(12, 12,
                action(I18n.t("New Project"), MaterialDesignP.PLUS, "tile-blue", () -> create(CreateProjectOverlay.Start.NEW)),
                action(I18n.t("Import Project"), MaterialDesignF.FOLDER_UPLOAD, "tile-orange", () -> create(CreateProjectOverlay.Start.IMPORT)),
                action(I18n.t("New Package"), MaterialDesignP.PACKAGE_VARIANT, "tile-purple", () -> create(CreateProjectOverlay.Start.PACKAGE)),
                action(I18n.t("Join on this network"), MaterialDesignL.LAN_CONNECT, "tile-green", () -> com.vanvatcorporation.doubleclips.live.LanJoinWindow.show(window(), null)),
                action(I18n.t("Shared with me"), MaterialDesignA.ACCOUNT_MULTIPLE_OUTLINE, "tile-pink", () -> com.vanvatcorporation.doubleclips.live.SharedProjectsWindow.show(window())));

        projectGrid.setPadding(new Insets(4, 2, 40, 2));
        nothing.getStyleClass().add("page-subtitle");
        nothing.setPadding(new Insets(30, 0, 0, 0));
        VBox list = new VBox(projectGrid, nothing);
        list.setAlignment(Pos.TOP_CENTER);
        scrollPane = new ScrollPane(list);
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.getStyleClass().add("page-scroll");

        welcomePane = createWelcomePane();
        StackPane contentStack = new StackPane(scrollPane, welcomePane);
        VBox.setVgrow(contentStack, Priority.ALWAYS);
        getChildren().addAll(header, actions, contentStack);

        ProjectRepository.getInstance().projectsProperty().addListener((ListChangeListener<ProjectData>) c -> renderProjects());
        renderProjects();
    }

    private Window window() { return getScene() == null ? null : getScene().getWindow(); }

    private static void create(CreateProjectOverlay.Start start) { DoubleClipsDesktop.getInstance().showCreateProject(start); }

    private static Button action(String text, Ikon icon, String colour, Runnable run) {
        FontIcon sign = new FontIcon(icon);
        sign.getStyleClass().add("profile-tile-icon");
        StackPane tile = new StackPane(sign);
        tile.getStyleClass().addAll("profile-tile", colour);
        tile.setMinSize(32, 32);
        tile.setMaxSize(32, 32);
        Button b = new Button(text, tile);
        b.setGraphicTextGap(10);
        b.getStyleClass().addAll("app-button", "home-action");
        b.setOnAction(e -> run.run());
        return b;
    }

    // ---- sorting

    private static final String[][] SORTS = {{"new", "Newest"}, {"old", "Oldest"}, {"name", "Name"}, {"duration", "Longest"}, {"size", "Largest"}};

    private Button sortButton() {
        Button b = PageHeader.iconButton(MaterialDesignS.SORT_VARIANT, I18n.t("Sort by"));
        ContextMenu menu = new ContextMenu();
        ToggleGroup group = new ToggleGroup();
        for (String[] sort : SORTS) {
            RadioMenuItem item = new RadioMenuItem(I18n.t(sort[1]));
            item.setToggleGroup(group);
            item.setSelected(sort[0].equals(AppSettings.getInstance().getProjectSort()));
            item.setOnAction(e -> { AppSettings.getInstance().setProjectSort(sort[0]); renderProjects(); });
            menu.getItems().add(item);
        }
        b.setOnAction(e -> menu.show(b, javafx.geometry.Side.BOTTOM, 0, 4));
        return b;
    }

    /** The projects whose title has the words, in the picked order. */
    static List<ProjectData> arrange(List<ProjectData> all, String words, String sort) {
        List<ProjectData> out = new ArrayList<>();
        for (ProjectData p : all) if (StyleSearch.matches(words, p.getProjectTitle())) out.add(p);
        Comparator<ProjectData> newest = Comparator.comparingLong(ProjectData::getProjectTimestamp).reversed();
        out.sort(switch (sort) {
            case "old" -> newest.reversed();
            case "name" -> Comparator.comparing((ProjectData p) -> String.valueOf(p.getProjectTitle()), java.text.Collator.getInstance()::compare).thenComparing(newest);
            case "duration" -> Comparator.comparingLong(ProjectData::getProjectDuration).reversed().thenComparing(newest);
            case "size" -> Comparator.comparingLong(ProjectData::getProjectSize).reversed().thenComparing(newest);
            default -> newest;
        });
        return out;
    }

    private void renderProjects() {
        List<ProjectData> all = ProjectRepository.getInstance().projectsProperty().get();
        header.setSubtitle(all.isEmpty() ? null : all.size() == 1 ? I18n.t("1 project") : I18n.f("%d projects", all.size()));
        scrollPane.setVisible(!all.isEmpty());
        welcomePane.setVisible(all.isEmpty());

        List<ProjectData> shown = arrange(all, search.getText(), AppSettings.getInstance().getProjectSort());
        List<Node> nodes = new ArrayList<>();
        for (ProjectData project : shown) {
            String shows = project.getProjectTitle() + "|" + project.getProjectTimestamp() + "|" + project.getProjectDuration() + "|" + project.getProjectSize()
                    + "|" + new File(project.getProjectPath(), "preview.png").lastModified();
            Card card = cards.get(project.getProjectPath());
            if (card == null || !card.shows.equals(shows)) {
                Node node = createProjectCard(project);
                if (card != null) CardGrid.takePlace(card.node, node);
                cards.put(project.getProjectPath(), card = new Card(shows, node));
            }
            nodes.add(card.node);
        }
        cards.keySet().retainAll(all.stream().map(ProjectData::getProjectPath).toList());
        projectGrid.getChildren().setAll(nodes);
        boolean none = nodes.isEmpty() && !all.isEmpty();
        nothing.setText(none ? I18n.t("Nothing found") : "");
        nothing.setVisible(none);
        nothing.setManaged(none);
    }

    private VBox createWelcomePane() {
        VBox pane = new VBox();
        pane.getStyleClass().add("welcome-pane");
        
        Label welcomeLabel = new Label(I18n.t("Welcome!"));
        welcomeLabel.getStyleClass().add("welcome-title");
        
        Label subtitleLabel = new Label(I18n.t("Let's create something truly awesome."));
        subtitleLabel.getStyleClass().add("welcome-subtitle");
        
        Button startButton = new Button(I18n.t("Create Your First Project"));
        startButton.getStyleClass().addAll("app-button-primary", "app-button-large");
        startButton.setOnAction(e -> create(CreateProjectOverlay.Start.NEW));
        
        pane.getChildren().addAll(welcomeLabel, subtitleLabel, startButton);
        return pane;
    }

    private Node createProjectCard(ProjectData project) {
        File previewFile = new File(project.getProjectPath(), "preview.png");
        if (!previewFile.exists()) FileHelper.saveResourceToFile("/icons/app.png", previewFile);
        String picture = previewFile.toURI().toString();

        CoverPicture cover = new CoverPicture(9 / 16.0, 12, null)
                .setWhole(new Image(picture, 24, 24, true, true, true))
                .setPicture(new Image(picture, 560, 560, true, true, true));
        Label badge = new Label(project.isCreator() ? I18n.t("Package") : DateHelper.convertTimestampToHHMMSSFormat(project.getProjectDuration()));
        badge.getStyleClass().add("card-badge");
        StackPane.setAlignment(badge, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(badge, new Insets(8));
        cover.getChildren().add(badge);

        Label title = new Label(project.getProjectTitle());
        title.getStyleClass().add("card-title");
        Label line = new Label(DateHelper.convertTimestampToDateTimeStringFormat(project.getProjectTimestamp()) + " \u00b7 "
                + (project.isCreator() ? creatorStats(project) : com.vanvatcorporation.doubleclips.helper.ProjectBackup.formatBytes(project.getProjectSize())));
        line.getStyleClass().add("card-line");
        VBox texts = new VBox(3, title, line);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);

        Button more = PageHeader.iconButton(MaterialDesignD.DOTS_HORIZONTAL, I18n.t("More"));
        more.getStyleClass().add("card-more");
        ContextMenu menu = createContextMenu(project);
        more.setOnAction(e -> menu.show(more, javafx.geometry.Side.BOTTOM, 0, 0));

        HBox foot = new HBox(6, texts, more);
        foot.setAlignment(Pos.CENTER_LEFT);
        foot.getStyleClass().add("card-text");

        VBox card = new VBox(10, cover, foot);
        card.getStyleClass().add("home-card");
        card.setOnMouseClicked(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            menu.hide();
            DoubleClipsDesktop.getInstance().openEditor(project);
        });
        more.setOnMouseClicked(javafx.event.Event::consume);
        card.setOnContextMenuRequested(e -> menu.show(card, e.getScreenX(), e.getScreenY()));
        return card;
    }

    /** "Package project • 4 items" for a creator project (reads the draft; a damaged one just says so). */
    private static String creatorStats(ProjectData project) {
        String label = I18n.t("Package project");
        try {
            String draft = new String(java.nio.file.Files.readAllBytes(new File(project.getProjectPath(),
                    com.vanvatcorporation.doubleclips.CreatorProject.FILE).toPath()), java.nio.charset.StandardCharsets.UTF_8);
            return label + " • " + I18n.f("%d items", com.vanvatcorporation.doubleclips.CreatorProject.items(draft).size());
        } catch (Exception e) {
            return label;
        }
    }

    private ContextMenu createContextMenu(ProjectData project) {
        ContextMenu menu = new ContextMenu();
        
        MenuItem editItem = new MenuItem(I18n.t("Edit Title"), new FontIcon(MaterialDesignP.PENCIL_OUTLINE));
        editItem.setOnAction(e -> showRenameDialog(project));
        
        MenuItem shareItem = new MenuItem(I18n.t("Share"), new FontIcon(MaterialDesignS.SHARE_VARIANT));
        shareItem.setOnAction(e -> handleShare(project));
        
        // Back up to OpenEditz in Van Vat Drive (same as Storage > Back up a project, for this one project).
        MenuItem uploadItem = new MenuItem(I18n.t("Back up to Drive"), new FontIcon(MaterialDesignU.UPLOAD_OUTLINE));
        uploadItem.setOnAction(e -> BackupProjectWindow.backup(getScene() != null ? getScene().getWindow() : null, project, null));

        MenuItem revealItem = new MenuItem(getRevealLabel(), new FontIcon(MaterialDesignF.FOLDER_OUTLINE));
        revealItem.setOnAction(e -> FileHelper.revealInFileBrowser(java.nio.file.Paths.get(project.getProjectPath())));
        
        MenuItem cloneItem = new MenuItem(I18n.t("Clone"), new FontIcon(MaterialDesignC.CONTENT_COPY));
        cloneItem.setOnAction(e -> ProjectRepository.getInstance().cloneProject(project));
        
        MenuItem deleteItem = new MenuItem(I18n.t("Delete"), new FontIcon(MaterialDesignD.DELETE_OUTLINE));
        deleteItem.getStyleClass().add("danger"); // Assumes some CSS support or just visual distinction
        deleteItem.setOnAction(e -> showDeleteConfirmation(project));
        
        if (project.isCreator()) {
            // sharing / backing up a package project is done from its own window (export, post as an asset)
            menu.getItems().addAll(editItem, new SeparatorMenuItem(), revealItem, new SeparatorMenuItem(), cloneItem, deleteItem);
            return menu;
        }
        menu.getItems().addAll(editItem, shareItem, uploadItem, new SeparatorMenuItem(), revealItem, new SeparatorMenuItem(), cloneItem, deleteItem);
        return menu;
    }

    /**
     * Share = zip the project to a place the user picks (Android's share action). Next to the project's
     * files the zip also carries ffmpegCmd.txt, a ready-to-run FFmpeg render command for rendering
     * elsewhere. The zip is exactly what "Import Project" accepts. The work is in ProjectShare; this is
     * the file picker, the progress window and the result message.
     */
    private void handleShare(ProjectData project) {
        File projectDir = new File(project.getProjectPath());

        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Share Project"));
        chooser.setInitialFileName(ProjectShare.suggestedFileName(project.getProjectTitle()));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("Project ZIP"), "*.zip"));
        Window owner = getScene() != null ? getScene().getWindow() : null;
        File dest = chooser.showSaveDialog(owner);
        if (dest == null) return;
        if (!dest.getName().toLowerCase().endsWith(".zip")) dest = new File(dest.getParentFile(), dest.getName() + ".zip");
        final File destZip = dest;

        String problem = ProjectShare.checkDestination(projectDir, destZip);
        if (problem != null) {
            Alert alert = new Alert(Alert.AlertType.ERROR, problem, ButtonType.OK);
            alert.setTitle(I18n.t("Share Project"));
            alert.setHeaderText(I18n.t("Can't share here"));
            if (owner != null) alert.initOwner(owner);
            alert.show();
            return;
        }

        // A small progress window that the user can't dismiss mid-zip; it is closed from code when the work is
        // done. (Deliberately a plain Stage: a JavaFX Dialog with no buttons refuses close(), so it can never be dismissed.)
        ProgressBar bar = new ProgressBar(0);
        bar.setPrefWidth(360);
        Label status = new Label(I18n.t("Preparing..."));
        VBox box = new VBox(10, status, bar);
        box.setPadding(new Insets(16));
        Stage progress = new Stage();
        progress.setTitle(I18n.t("Compressing project"));
        if (owner != null) {
            progress.initOwner(owner);
            progress.initModality(Modality.WINDOW_MODAL);
        }
        progress.setResizable(false);
        progress.setOnCloseRequest(ev -> ev.consume()); // only the user's close attempts; progress.close() below is unaffected
        progress.setScene(new Scene(box));
        progress.show();

        Task<String> task = new Task<>() {
            @Override
            protected String call() {
                return ProjectShare.share(projectDir, destZip, () -> {
                    // Same fixed profile as Android: 1080p30, CRF 18. Software encoder on purpose - this command is meant to
                    // be run on some other machine, so it must not name this machine's hardware encoder.
                    VideoSettings settings = new VideoSettings(1920, 1080, 30, 18, Integer.MAX_VALUE,
                            VideoSettings.FfmpegPreset.MEDIUM, VideoSettings.FfmpegTune.ZEROLATENCY);
                    settings.useHardwareAccel = false;
                    Timeline timeline = ProjectRepository.getInstance().loadTimeline(project);
                    return FFmpegEdit.generateCmdFull(settings, timeline, project, false, false);
                }, new CompressionHelper.ZipProgressListener() {
                    @Override
                    public void onProgress(long bytesWritten, long totalBytes, String name) {
                        double fraction = (double) bytesWritten / Math.max(1L, totalBytes);
                        Platform.runLater(() -> {
                            bar.setProgress(fraction);
                            status.setText(I18n.f("Compressing: %s (%.0f%%)", name, fraction * 100));
                        });
                        TaskbarHelper.updateProgress(fraction);
                    }

                    @Override public void onCompleted() {}
                    @Override public void onError(Exception e) {}
                });
            }
        };

        task.setOnSucceeded(ev -> {
            progress.close();
            TaskbarHelper.stopProgress();
            String error = task.getValue();
            if (error != null) {
                Alert alert = new Alert(Alert.AlertType.ERROR, error, ButtonType.OK);
                alert.setTitle(I18n.t("Share Project"));
                alert.setHeaderText(I18n.t("Couldn't share the project"));
                if (owner != null) alert.initOwner(owner);
                alert.show();
                return;
            }
            ButtonType reveal = new ButtonType(getRevealLabel(), ButtonBar.ButtonData.LEFT);
            Alert done = new Alert(Alert.AlertType.INFORMATION, I18n.f("Saved to:\n%s", destZip.getAbsolutePath()), ButtonType.OK, reveal);
            done.setTitle(I18n.t("Share Project"));
            done.setHeaderText(I18n.t("Project shared"));
            if (owner != null) done.initOwner(owner);
            done.showAndWait().filter(b -> b == reveal)
                    .ifPresent(b -> FileHelper.revealInFileBrowser(destZip.toPath()));
        });
        task.setOnFailed(ev -> {
            progress.close();
            TaskbarHelper.stopProgress();
            Throwable t = task.getException();
            Alert alert = new Alert(Alert.AlertType.ERROR, t == null ? I18n.t("Unknown error.") : String.valueOf(t.getMessage()), ButtonType.OK);
            alert.setTitle(I18n.t("Share Project"));
            alert.setHeaderText(I18n.t("Couldn't share the project"));
            if (owner != null) alert.initOwner(owner);
            alert.show();
        });

        Thread worker = new Thread(task, "share-project");
        worker.setDaemon(true);
        worker.start();
    }

    private void showRenameDialog(ProjectData project) {
        TextInputDialog dialog = new TextInputDialog(project.getProjectTitle());
        dialog.setTitle(I18n.t("Rename Project"));
        dialog.setHeaderText(I18n.f("Change title for %s", project.getProjectTitle()));
        dialog.setContentText(I18n.t("New Title:"));
        
        dialog.showAndWait().ifPresent(newName -> {
            if (!newName.trim().isEmpty()) {
                ProjectRepository.getInstance().renameProject(project, newName.trim());
            }
        });
    }

    private void showDeleteConfirmation(ProjectData project) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(I18n.t("Delete Project"));
        alert.setHeaderText(I18n.f("Delete '%s'?", project.getProjectTitle()));
        alert.setContentText(I18n.t("This will permanently remove the project folder and all its contents."));
        
        alert.showAndWait().ifPresent(response -> {
            if (response == ButtonType.OK) {
                ProjectRepository.getInstance().deleteProject(project);
            }
        });
    }

    private String getRevealLabel() {
        String os = System.getProperty("os.name").toLowerCase();
        if (os.contains("win")) return I18n.t("Show in Explorer");
        if (os.contains("mac")) return I18n.t("Reveal in Finder");
        return I18n.t("Open in File Manager");
    }
}
