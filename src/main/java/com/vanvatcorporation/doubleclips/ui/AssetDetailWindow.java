package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.AssetLibrary;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.drive.AssetKind;
import com.vanvatcorporation.doubleclips.drive.AssetsClient;
import com.vanvatcorporation.doubleclips.drive.BlockedAuthors;
import com.vanvatcorporation.doubleclips.drive.CommunityAsset;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import com.vanvatcorporation.doubleclips.ui.components.TransferProgressWindow;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.media.MediaView;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignH;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One community asset (iOS: AssetDetailView): preview, details, and what to do with it.
 * <p>
 * "Get" downloads the file (sign-in needed; it counts against YOUR daily download allowance, never the poster's) and then, by kind:
 * an effect or an animation pack is installed in the app; video / image / audio / font go into the open project when this was opened
 * from the editor. From the main window's tab a font goes into a project you pick, and the other media are saved as a file (a project
 * that is not open has no preview proxies yet: the editor's own import makes them). "Save a copy..." always saves the file.
 * Report and "Hide assets from ..." are in the menu.
 */
public final class AssetDetailWindow {

    private final Stage stage = new Stage();
    private final CommunityAsset asset;
    private final AssetTarget target;

    private final Label notice = new Label();
    private final Button getButton = new Button();
    private final Button saveButton = new Button(I18n.t("Save a copy..."));
    private boolean busy;

    public static void show(CommunityAsset asset, AssetTarget target, Window owner) {
        new AssetDetailWindow(asset, target, owner).stage.show();
    }

    private AssetDetailWindow(CommunityAsset asset, AssetTarget target, Window owner) {
        this.asset = asset;
        this.target = target;

        Region previewArea = buildPreviewArea();
        Region details = buildDetails();
        Region tree = buildTree();
        stage.setOnHidden(e -> { previewGen++; disposePlayer(); });

        final String clear = "-fx-background-color: transparent; -fx-background: transparent; -fx-border-color: transparent;";
        javafx.scene.Parent sceneRoot;
        boolean folder = asset.kind.isFolder();
        if (folder) {
            // A folder: the preview on the LEFT and the details, the outline of files and the actions on the RIGHT, so a file can be
            // picked and watched side by side without scrolling up and down.
            VBox left = new VBox(previewArea);
            left.setAlignment(Pos.TOP_CENTER);
            left.setPadding(new Insets(20));
            left.setPrefWidth(PREVIEW_W + 40);
            left.setMinWidth(PREVIEW_W + 40);
            left.setMaxWidth(PREVIEW_W + 40);
            VBox right = new VBox(12, details, tree, buildActions(), notice, buildDisclaimer());
            right.setPadding(new Insets(20, 20, 20, 0));
            VBox.setVgrow(tree, Priority.ALWAYS);                   // the outline takes the height the window has
            ScrollPane rightScroll = new ScrollPane(right);
            rightScroll.setFitToWidth(true);
            rightScroll.setFitToHeight(true);
            rightScroll.setStyle(clear);
            HBox split = new HBox(left, rightScroll);
            HBox.setHgrow(rightScroll, Priority.ALWAYS);
            sceneRoot = split;
        } else {
            VBox root = new VBox(12);
            root.setPadding(new Insets(20));
            root.getChildren().addAll(previewArea, details, tree, buildActions(), notice, buildDisclaimer());
            ScrollPane scroll = new ScrollPane(root);
            scroll.setFitToWidth(true);
            scroll.setStyle(clear);
            sceneRoot = scroll;
        }

        notice.setWrapText(true);
        notice.setManaged(false);
        notice.setVisible(false);

        stage.setTitle(I18n.t(asset.kind.singular) + " - " + asset.title);
        if (owner != null) stage.initOwner(owner);
        Scene scene = folder ? new Scene(sceneRoot, 1160, 700) : new Scene(sceneRoot, PREVIEW_W + 56, 660)   /* the picture, its margins and the scroll bar */;
        AppUi.applyAppStyles(scene);
        stage.setScene(scene);
    }

    // ---- layout ------------------------------------------------------------------------------------------

    // ---- preview: play / show what is in the asset ------------------------------------------------------------

    private StackPane previewBox;
    private final HBox controlsRow = new HBox(8);
    private final Label nowPlaying = new Label();
    private javafx.scene.media.MediaPlayer player;
    private MediaView videoView;
    private List<javafx.scene.Node> coverNodes = new ArrayList<>();
    private int previewGen;
    private AtomicBoolean previewCancel = new AtomicBoolean();

    private Region buildPreviewArea() {
        Region cover = buildPreview();
        controlsRow.setAlignment(Pos.CENTER_LEFT);
        controlsRow.setManaged(false);
        controlsRow.setVisible(false);
        nowPlaying.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted;");
        nowPlaying.setManaged(false);
        nowPlaying.setVisible(false);
        VBox area = new VBox(6, cover, controlsRow, nowPlaying);
        area.setAlignment(Pos.TOP_CENTER);          // a tall (9:16) picture sits in the middle instead of against the left edge
        return area;
    }

    // The preview box takes the shape of what it shows: 16:9 stays wide, 9:16 gets tall and narrow (it used to be a fixed 500 x 280).
    private static final double PREVIEW_W = 500, PREVIEW_MAX_H = 440;
    private double coverRatio = PREVIEW_W / 280;                // until the cover picture says otherwise

    private double boxHeight(double ratio) { return Math.max(120, Math.min(PREVIEW_MAX_H, PREVIEW_W / ratio)); }
    private double boxWidth(double ratio) { return Math.min(PREVIEW_W, boxHeight(ratio) * ratio); }

    /** Resizes the preview box (and the picture / video in it) to a width : height ratio. */
    private void fitPreview(double ratio, ImageView picture, MediaView video) {
        if (!(ratio > 0) || Double.isInfinite(ratio)) return;
        double w = boxWidth(ratio), h = boxHeight(ratio);
        previewBox.setPrefSize(w, h);
        previewBox.setMinSize(w, h);
        previewBox.setMaxSize(w, h);
        if (picture != null) { picture.setFitWidth(w); picture.setFitHeight(h); }
        if (video != null) { video.setFitWidth(w); video.setFitHeight(h); }
    }

    private Button fullScreenButton(Runnable open) {
        Button b = new Button("", new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignF.FULLSCREEN));
        b.getStyleClass().add("button-transparent");
        StackPane.setAlignment(b, Pos.TOP_LEFT);
        b.setOnAction(e -> open.run());
        return b;
    }

    /** Full screen: the video (same player, so it carries on from where it is) or the picture on black; Esc or a double click leaves. */
    private void openFullScreen(javafx.scene.media.MediaPlayer mp, Image image) {
        StackPane pane = new StackPane();
        pane.setStyle("-fx-background-color: black;");
        if (mp != null) {
            MediaView v = new MediaView(mp);
            v.setPreserveRatio(true);
            v.fitWidthProperty().bind(pane.widthProperty());
            v.fitHeightProperty().bind(pane.heightProperty());
            pane.getChildren().add(v);
        } else if (image != null) {
            ImageView v = new ImageView(image);
            v.setPreserveRatio(true);
            v.setSmooth(true);
            v.fitWidthProperty().bind(pane.widthProperty());
            v.fitHeightProperty().bind(pane.heightProperty());
            pane.getChildren().add(v);
        } else return;
        Stage full = new Stage();
        full.initOwner(stage);
        pane.setOnMouseClicked(e -> {
            if (e.getClickCount() >= 2) { full.close(); return; }
            if (mp != null && e.getClickCount() == 1) {
                if (mp.getStatus() == javafx.scene.media.MediaPlayer.Status.PLAYING) mp.pause(); else mp.play();
            }
        });
        Scene scene = new Scene(pane, 960, 540, javafx.scene.paint.Color.BLACK);
        full.setScene(scene);
        full.setFullScreenExitHint(I18n.t("Press Esc or double-click to leave full screen"));
        full.setFullScreen(true);
        full.show();
    }

    /** A video or audio asset: the play button over its cover picture. */
    private void addPlayOverlay(StackPane box) {
        if (asset.kind != AssetKind.VIDEO && asset.kind != AssetKind.AUDIO) return;
        Button play = new Button("", new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignP.PLAY_CIRCLE));
        play.getStyleClass().add("button-transparent");
        ((FontIcon) play.getGraphic()).setIconSize(56);
        play.setOnAction(e -> loadAndShow(progress -> DoubleClipsDrive.assets.download(asset, progress, previewCancel), asset.kind, asset.title));
        box.getChildren().add(play);
    }

    /**
     * Downloads the file (the cache keeps it, so asking again is free) and shows it: a player with controls for video and audio, the
     * picture for an image. JavaFX can't send the login with a stream, so the file comes down first; a download counts as one.
     */
    private interface Fetch { File get(java.util.function.LongConsumer progress) throws IOException; }

    private void loadAndShow(Fetch fetch, AssetKind media, String title) {
        if (!requireSignIn()) return;
        disposePlayer();
        previewCancel.set(true);
        previewCancel = new AtomicBoolean();
        final AtomicBoolean mine = previewCancel;
        final int gen = ++previewGen;
        previewBox.getChildren().setAll(new javafx.scene.control.ProgressIndicator(), closeButton());
        Thread t = new Thread(() -> {
            try {
                File file = fetch.get(got -> { });
                Platform.runLater(() -> { if (gen == previewGen && !mine.get()) showMedia(file, media, title); });
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> { if (gen == previewGen) { restoreCover(); showNotice(message, true); } });
            }
        }, "asset-preview");
        t.setDaemon(true);
        t.start();
    }

    private Button closeButton() {
        Button close = new Button("", new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignC.CLOSE));
        close.getStyleClass().add("button-transparent");
        StackPane.setAlignment(close, Pos.TOP_RIGHT);
        close.setOnAction(e -> { previewGen++; previewCancel.set(true); disposePlayer(); restoreCover(); });
        return close;
    }

    private void restoreCover() {
        controlsRow.getChildren().clear();
        controlsRow.setManaged(false);
        controlsRow.setVisible(false);
        nowPlaying.setManaged(false);
        nowPlaying.setVisible(false);
        fitPreview(coverRatio, null, null);
        previewBox.getChildren().setAll(coverNodes);
    }

    private void disposePlayer() {
        if (player != null) {
            player.stop();
            player.dispose();
            player = null;
        }
    }

    private static String clock(double seconds) {
        int s = (int) Math.max(0, Math.round(seconds));
        return String.format("%d:%02d", s / 60, s % 60);
    }

    private void showMedia(File file, AssetKind media, String title) {
        disposePlayer();
        nowPlaying.setText(title);
        nowPlaying.setManaged(true);
        nowPlaying.setVisible(true);
        if (media == AssetKind.IMAGE) {
            Image image = new Image(file.toURI().toString(), 560, 0, true, true);
            ImageView view = new ImageView(image);
            view.setPreserveRatio(true);
            fitPreview(image.getWidth() / image.getHeight(), view, null);
            controlsRow.setManaged(false);
            controlsRow.setVisible(false);
            previewBox.getChildren().setAll(view, closeButton(), fullScreenButton(() -> openFullScreen(null, image)));
            if (image.isError()) { restoreCover(); showNotice(I18n.t("This file couldn't be played or shown here. Get it to open it."), true); }
            return;
        }
        javafx.scene.media.MediaPlayer mp;
        try {
            mp = new javafx.scene.media.MediaPlayer(new javafx.scene.media.Media(file.toURI().toString()));
        } catch (RuntimeException e) {
            restoreCover();
            showNotice(I18n.t("This file couldn't be played or shown here. Get it to open it."), true);
            return;
        }
        player = mp;
        mp.setOnError(() -> {
            if (player != mp) return;
            restoreCover();
            showNotice(I18n.t("This file couldn't be played or shown here. Get it to open it."), true);
        });
        if (media == AssetKind.AUDIO) {
            FontIcon note = new FontIcon(AssetUi.icon(AssetKind.AUDIO));
            note.setIconSize(64);
            previewBox.getChildren().setAll(note, closeButton());
        } else {
            MediaView view = new MediaView(mp);
            view.setPreserveRatio(true);
            fitPreview(coverRatio, null, view);            // the cover's shape until the video says its own (below)
            videoView = view;
            previewBox.getChildren().setAll(view, closeButton(), fullScreenButton(() -> openFullScreen(mp, null)));
        }

        Button toggle = new Button("", new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignP.PAUSE));
        toggle.getStyleClass().add("button-transparent");
        javafx.scene.control.Slider seek = new javafx.scene.control.Slider(0, 1, 0);
        HBox.setHgrow(seek, Priority.ALWAYS);
        Label time = new Label("0:00");
        time.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
        toggle.setOnAction(e -> {
            if (mp.getStatus() == javafx.scene.media.MediaPlayer.Status.PLAYING) mp.pause();
            else mp.play();
        });
        mp.statusProperty().addListener((o, was, now) -> ((FontIcon) toggle.getGraphic()).setIconCode(
                now == javafx.scene.media.MediaPlayer.Status.PLAYING
                        ? org.kordamp.ikonli.materialdesign2.MaterialDesignP.PAUSE : org.kordamp.ikonli.materialdesign2.MaterialDesignP.PLAY));
        mp.setOnReady(() -> {
            seek.setMax(Math.max(1, mp.getTotalDuration().toSeconds()));
            // the real shape of the video: a 9:16 clip must not be squeezed into a 16:9 box
            int vw = mp.getMedia().getWidth(), vh = mp.getMedia().getHeight();
            if (videoView != null && player == mp && vw > 0 && vh > 0) fitPreview((double) vw / vh, null, videoView);
        });
        mp.currentTimeProperty().addListener((o, was, now) -> {
            if (!seek.isValueChanging()) seek.setValue(now.toSeconds());
            time.setText(clock(now.toSeconds()) + " / " + clock(mp.getTotalDuration() == null ? 0 : mp.getTotalDuration().toSeconds()));
        });
        seek.valueChangingProperty().addListener((o, was, now) -> { if (!now) mp.seek(javafx.util.Duration.seconds(seek.getValue())); });
        seek.setOnMouseClicked(e -> mp.seek(javafx.util.Duration.seconds(seek.getValue())));
        mp.setOnEndOfMedia(() -> { mp.pause(); mp.seek(javafx.util.Duration.ZERO); });
        controlsRow.getChildren().setAll(toggle, seek, time);
        controlsRow.setManaged(true);
        controlsRow.setVisible(true);
        mp.play();
    }

    // ---- a folder asset's outline ------------------------------------------------------------------------------

    private Region buildTree() {
        VBox holder = new VBox();
        if (!asset.kind.isFolder()) {
            holder.setManaged(false);
            holder.setVisible(false);
            return holder;
        }
        javafx.scene.control.TreeView<AssetsClient.FolderEntry> tree = new javafx.scene.control.TreeView<>();
        tree.setPrefHeight(220);
        tree.setMinHeight(220);
        VBox.setVgrow(tree, Priority.ALWAYS);
        tree.setCellFactory(v -> new javafx.scene.control.TreeCell<AssetsClient.FolderEntry>() {
            @Override protected void updateItem(AssetsClient.FolderEntry entry, boolean empty) {
                super.updateItem(entry, empty);
                if (empty) { setText(null); setGraphic(null); return; }
                if (entry == null) {   // the root: the folder's own name
                    setText(getTreeItem().getValue() == null ? asset.title : null);
                    return;
                }
                String leaf = entry.path.substring(entry.path.lastIndexOf('/') + 1);
                AssetKind media = entry.isFolder ? null : AssetKind.detect(leaf);
                FontIcon icon = new FontIcon(entry.isFolder ? org.kordamp.ikonli.materialdesign2.MaterialDesignF.FOLDER_OUTLINE
                        : media == AssetKind.VIDEO ? org.kordamp.ikonli.materialdesign2.MaterialDesignM.MOVIE
                        : media == AssetKind.AUDIO ? org.kordamp.ikonli.materialdesign2.MaterialDesignM.MUSIC_NOTE
                        : org.kordamp.ikonli.materialdesign2.MaterialDesignI.IMAGE);
                setGraphic(icon);
                setText(leaf + (entry.isFolder ? "" : "   " + AssetUi.size(entry.size)));
            }
        });
        // a media file is previewed when it is picked
        tree.getSelectionModel().selectedItemProperty().addListener((o, was, now) -> {
            AssetsClient.FolderEntry entry = now == null ? null : now.getValue();
            if (entry == null || entry.isFolder) return;
            AssetKind media = AssetKind.detect(entry.path.substring(entry.path.lastIndexOf('/') + 1));
            if (media != AssetKind.VIDEO && media != AssetKind.AUDIO && media != AssetKind.IMAGE) return;
            loadAndShow(progress -> DoubleClipsDrive.assets.downloadEntry(asset, entry, false, progress, previewCancel), media,
                    entry.path);
        });
        Thread t = new Thread(() -> {
            try {
                AssetsClient.FolderTree loaded = DoubleClipsDrive.assets.tree(asset);
                java.util.Map<String, List<AssetsClient.FolderEntry>> byParent = new java.util.HashMap<>();
                for (AssetsClient.FolderEntry e : loaded.items) {
                    int slash = e.path.lastIndexOf('/');
                    byParent.computeIfAbsent(slash < 0 ? "" : e.path.substring(0, slash), k -> new ArrayList<>()).add(e);
                }
                javafx.scene.control.TreeItem<AssetsClient.FolderEntry> root = new javafx.scene.control.TreeItem<>(null);
                fillTree(root, "", byParent);
                root.setExpanded(true);
                Platform.runLater(() -> { tree.setRoot(root); tree.setShowRoot(false); });
            } catch (IOException | RuntimeException ignored) { /* the outline is a nicety */ }
        }, "asset-folder-tree");
        t.setDaemon(true);
        t.start();
        // open every folder / close every folder
        Button expandAll = new Button("", new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignU.UNFOLD_MORE_HORIZONTAL));
        expandAll.getStyleClass().add("button-transparent");
        expandAll.setTooltip(new javafx.scene.control.Tooltip(I18n.t("Expand all")));
        expandAll.setOnAction(e -> setExpandedBelow(tree.getRoot(), true));
        Button collapseAll = new Button("", new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignU.UNFOLD_LESS_HORIZONTAL));
        collapseAll.getStyleClass().add("button-transparent");
        collapseAll.setTooltip(new javafx.scene.control.Tooltip(I18n.t("Collapse all")));
        collapseAll.setOnAction(e -> setExpandedBelow(tree.getRoot(), false));
        HBox bar = new HBox(4, expandAll, collapseAll);
        bar.setAlignment(Pos.CENTER_RIGHT);
        holder.getChildren().addAll(bar, tree);
        return holder;
    }

    /** Opens or closes every folder under {@code parent} (the invisible root stays open so the top level shows). */
    private static void setExpandedBelow(javafx.scene.control.TreeItem<AssetsClient.FolderEntry> parent, boolean open) {
        if (parent == null) return;
        for (javafx.scene.control.TreeItem<AssetsClient.FolderEntry> child : parent.getChildren()) {
            if (!child.isLeaf()) child.setExpanded(open);
            setExpandedBelow(child, open);
        }
    }

    private static void fillTree(javafx.scene.control.TreeItem<AssetsClient.FolderEntry> parent, String folder,
                                 java.util.Map<String, List<AssetsClient.FolderEntry>> byParent) {
        List<AssetsClient.FolderEntry> list = byParent.get(folder);
        if (list == null) return;
        list.sort((a, b) -> a.isFolder != b.isFolder ? (a.isFolder ? -1 : 1)
                : a.path.substring(a.path.lastIndexOf('/') + 1).compareToIgnoreCase(b.path.substring(b.path.lastIndexOf('/') + 1)));
        for (AssetsClient.FolderEntry e : list) {
            javafx.scene.control.TreeItem<AssetsClient.FolderEntry> item = new javafx.scene.control.TreeItem<>(e);
            if (e.isFolder) {
                item.setExpanded(false);          // every folder starts closed; the two buttons above the outline open / close them all
                fillTree(item, e.path, byParent);
            }
            parent.getChildren().add(item);
        }
    }

    /** Nothing to look at (most sounds and fonts): a low strip instead of a big empty box. */
    private void noCover() {
        coverRatio = PREVIEW_W / 120;
        fitPreview(coverRatio, null, null);
    }

    private Region buildPreview() {
        StackPane box = new StackPane();
        previewBox = box;
        box.getStyleClass().add("project-thumbnail");
        box.setPrefHeight(280);
        box.setMinHeight(280);
        box.setMaxHeight(280);
        box.setMaxWidth(PREVIEW_W);
        FontIcon placeholder = new FontIcon(AssetUi.icon(asset.kind));
        placeholder.setIconSize(48);
        if (asset.kind != AssetKind.VIDEO && asset.kind != AssetKind.AUDIO) box.getChildren().add(placeholder);   // those have the play button there
        if (asset.previewUrl == null) {
            noCover();
        } else {
            Image image = new Image(asset.previewUrl, 500, 0, true, true, true);
            ImageView view = new ImageView(image);
            view.setFitWidth(500);
            view.setFitHeight(280);
            view.setPreserveRatio(true);
            view.setVisible(false);
            Runnable decide = () -> {
                boolean ready = image.getProgress() >= 1.0 && !image.isError();
                if (image.isError() && player == null) noCover();
                view.setVisible(ready);
                if (ready && image.getHeight() > 0 && player == null) {
                    coverRatio = image.getWidth() / image.getHeight();
                    fitPreview(coverRatio, view, null);          // the cover has the shape of the video: 9:16 stays 9:16
                }
            };
            image.progressProperty().addListener((o, was, now) -> decide.run());
            image.errorProperty().addListener((o, was, now) -> decide.run());
            decide.run();
            box.getChildren().add(view);
        }
        addPlayOverlay(box);
        coverNodes = new ArrayList<>(box.getChildren());
        return box;
    }

    private Region buildDetails() {
        Label title = new Label(asset.title);
        title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold;");
        title.setWrapText(true);

        Label meta = new Label(I18n.t(asset.kind.singular) + (asset.kind.isFolder() ? "" : "  \u00b7  " + AssetUi.size(asset.size))
                + "  \u00b7  \u2193 " + AssetUi.count(asset.downloads));
        if (asset.kind.isFolder()) {
            // what is inside, once the tree is known
            Thread t = new Thread(() -> {
                try {
                    com.vanvatcorporation.doubleclips.drive.AssetsClient.FolderTree tree = DoubleClipsDrive.assets.tree(asset);
                    String line = I18n.t(asset.kind.singular) + "  \u00b7  " + I18n.f(tree.fileCount == 1 ? "%d file" : "%d files", tree.fileCount)
                            + "  \u00b7  " + AssetUi.size(tree.totalSize) + "  \u00b7  \u2193 " + AssetUi.count(asset.downloads);
                    Platform.runLater(() -> meta.setText(line));
                } catch (IOException | RuntimeException ignored) { /* the summary is a nicety */ }
            }, "asset-folder-summary");
            t.setDaemon(true);
            t.start();
        }
        meta.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted;");

        VBox box = new VBox(8, title, meta);
        if (asset.ownerName != null && !asset.ownerName.isEmpty()) {
            AvatarCircle face = new AvatarCircle(14, false);
            face.setPerson(asset.ownerName);
            Label owner = new Label("@" + asset.ownerName, face);
            owner.setGraphicTextGap(8);
            owner.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-cursor: hand;");
            owner.setOnMouseClicked(e -> CreatorWindow.open(asset.ownerName, stage));
            box.getChildren().add(owner);
        }
        if (!asset.tags.isEmpty()) {
            FlowPane tags = new FlowPane(6, 6);
            for (String tag : asset.tags) {
                Label l = new Label("#" + tag);
                l.setStyle("-fx-font-size: 12px; -fx-padding: 3 10 3 10; -fx-background-color: -color-bg-subtle; -fx-background-radius: 12;");
                tags.getChildren().add(l);
            }
            box.getChildren().add(tags);
        }
        if (asset.description != null && !asset.description.trim().isEmpty()) {
            Label description = new Label(asset.description.trim());
            description.setWrapText(true);
            description.setStyle("-fx-font-size: 14px; -fx-text-fill: -color-fg-muted;");
            box.getChildren().add(description);
        }
        return box;
    }

    private Region buildActions() {
        getButton.getStyleClass().add("app-button-primary");
        getButton.setText(getLabel());
        getButton.setOnAction(e -> { if (asset.kind.isFolder()) getFolder(); else get(false); });

        saveButton.getStyleClass().add("app-button");
        if (asset.kind.isFolder()) { saveButton.setVisible(false); saveButton.setManaged(false); }
        saveButton.setOnAction(e -> get(true));

        MenuButton more = new MenuButton();
        more.setGraphic(new FontIcon(MaterialDesignD.DOTS_HORIZONTAL));
        more.getStyleClass().add("button-transparent");
        MenuItem report = new MenuItem(I18n.t("Report..."));
        report.setOnAction(e -> report());
        more.getItems().add(report);
        if (asset.ownerName != null && !asset.ownerName.isEmpty()) {
            MenuItem hide = new MenuItem(I18n.f("Hide assets from %s", asset.ownerName));
            hide.setOnAction(e -> hideOwner());
            more.getItems().add(hide);
        }

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(10, getButton, saveButton, spacer, more);
        row.setAlignment(Pos.CENTER_LEFT);
        return new VBox(10, buildSocial(), row);
    }

    // ---- heart, bookmark, comments ---------------------------------------------------------------------------

    private final Button heartButton = new Button();
    private final Button bookmarkButton = new Button();
    private final Button commentsButton = new Button();
    private final Button shareButton = new Button();
    private boolean hearted, bookmarked;
    private int heartCount, bookmarkCount, shareCount;

    private Region buildSocial() {
        heartCount = asset.heartCount;
        bookmarkCount = asset.bookmarkCount;
        shareCount = asset.shareCount;
        for (Button b : new Button[]{heartButton, bookmarkButton, commentsButton, shareButton}) b.getStyleClass().add("button-transparent");
        heartButton.setOnAction(e -> toggleSocial(true));
        bookmarkButton.setOnAction(e -> toggleSocial(false));
        commentsButton.setOnAction(e -> com.vanvatcorporation.doubleclips.ui.overlays.AssetCommentsWindow.show(asset.id, asset.title, asset.ownerName, stage));
        drawSocial();
        if (DoubleClipsDrive.hasSession()) {
            Thread t = new Thread(() -> {
                try {
                    boolean[] flags = DoubleClipsDrive.assets.states(java.util.Collections.singletonList(asset.id)).get(asset.id);
                    if (flags != null) Platform.runLater(() -> { hearted = flags[0]; bookmarked = flags[1]; drawSocial(); });
                } catch (IOException | RuntimeException ignored) { /* the buttons simply start unlit */ }
            }, "asset-states");
            t.setDaemon(true);
            t.start();
        }
        HBox row = new HBox(6, heartButton, bookmarkButton, commentsButton, shareButton);
        shareButton.setTooltip(new javafx.scene.control.Tooltip(I18n.t("Share")));
        shareButton.setAccessibleText(I18n.t("Share"));
        shareButton.setOnAction(e -> ShareMenu.show(shareButton, asset.title, ShareMenu.assetPage(asset.id),
                () -> com.vanvatcorporation.doubleclips.auth.TemplateRepository.getInstance().postAssetShare(asset.id, n -> { shareCount = n; drawSocial(); }),
                said -> showNotice(said, false)));
        if (com.vanvatcorporation.doubleclips.drive.CommunityPack.holds(asset.kind)) {
            Button collect = new Button(I18n.t("Save to collection"), new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignP.PLAYLIST_PLUS));
            collect.getStyleClass().add("button-transparent");
            collect.setOnAction(e -> { if (requireSignIn()) SaveToCollectionWindow.show(asset, stage); });
            row.getChildren().add(collect);
        }
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private void drawSocial() {
        heartButton.setText(AssetUi.count(heartCount));
        heartButton.setGraphic(new FontIcon(hearted ? MaterialDesignH.HEART : MaterialDesignH.HEART_OUTLINE));
        if (hearted) ((FontIcon) heartButton.getGraphic()).setIconColor(javafx.scene.paint.Color.web("#ff3b30"));
        bookmarkButton.setText(AssetUi.count(bookmarkCount));
        bookmarkButton.setGraphic(new FontIcon(bookmarked ? MaterialDesignB.BOOKMARK : MaterialDesignB.BOOKMARK_OUTLINE));
        commentsButton.setText(AssetUi.count(asset.commentCount));
        commentsButton.setGraphic(new FontIcon(MaterialDesignC.COMMENT_OUTLINE));
        shareButton.setText(AssetUi.count(shareCount));
        shareButton.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignS.SHARE_OUTLINE));
    }

    private void toggleSocial(boolean heart) {
        if (!DoubleClipsDrive.hasSession()) { showNotice(I18n.t("Sign in to heart, bookmark or see your lists of assets."), true); return; }
        final boolean was = heart ? hearted : bookmarked;
        final int wasCount = heart ? heartCount : bookmarkCount;
        final boolean want = !was;
        if (heart) { hearted = want; heartCount = Math.max(0, heartCount + (want ? 1 : -1)); }
        else { bookmarked = want; bookmarkCount = Math.max(0, bookmarkCount + (want ? 1 : -1)); }
        drawSocial();
        Thread t = new Thread(() -> {
            try {
                AssetsClient.Toggle r = heart ? DoubleClipsDrive.assets.heart(asset, want) : DoubleClipsDrive.assets.bookmark(asset, want);
                Platform.runLater(() -> {
                    if (heart) { hearted = r.active; heartCount = r.count; } else { bookmarked = r.active; bookmarkCount = r.count; }
                    drawSocial();
                });
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> {
                    if (heart) { hearted = was; heartCount = wasCount; } else { bookmarked = was; bookmarkCount = wasCount; }
                    drawSocial();
                    showNotice(message, true);
                });
            }
        }, "asset-social");
        t.setDaemon(true);
        t.start();
    }

    private Region buildDisclaimer() {
        Label l = new Label(I18n.t("Posted by a member of the community. Only use what you have the right to use; report anything that shouldn't be here."));
        l.setWrapText(true);
        l.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
        return l;
    }

    private String getLabel() {
        if (asset.kind.isInstalledInApp()) return I18n.t("Install");
        if (target != null) return I18n.f("Add to %s", target.projectTitle());
        return I18n.t("Get");
    }

    private void showNotice(String text, boolean error) {
        notice.setText(text);
        notice.setStyle(error ? "-fx-text-fill: #ff3b30; -fx-font-size: 13px;" : "-fx-text-fill: #34c759; -fx-font-size: 13px;");
        notice.setManaged(true);
        notice.setVisible(true);
    }

    private void setBusy(boolean b) {
        busy = b;
        getButton.setDisable(b);
        saveButton.setDisable(b);
    }

    private boolean requireSignIn() {
        if (DoubleClipsDrive.hasSession()) return true;
        showNotice(I18n.t("Sign in from the Profile tab to do this."), true);
        return false;
    }

    // ---- get ---------------------------------------------------------------------------------------------

    /** Downloads the file, then installs / adds it ({@code saveCopy} false) or saves it as a file ({@code saveCopy} true). */
    private void get(boolean saveCopy) {
        if (busy || !requireSignIn()) return;
        setBusy(true);
        notice.setManaged(false);
        notice.setVisible(false);

        TransferProgressWindow progress = new TransferProgressWindow(stage, I18n.t("Downloading") + " - " + asset.title);
        progress.show();
        AtomicBoolean cancel = progress.cancelFlag();
        final String line = I18n.f("Downloading %s", asset.title);
        Thread t = new Thread(() -> {
            try {
                File file = DoubleClipsDrive.assets.download(asset,
                        got -> progress.post(line, asset.size > 0 ? (double) got / asset.size : -1), cancel);
                Platform.runLater(() -> {
                    progress.close();
                    setBusy(false);
                    finish(file, saveCopy);
                });
            } catch (CancellationException stopped) {
                Platform.runLater(() -> {
                    progress.close();
                    setBusy(false);
                });
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> {
                    progress.close();
                    setBusy(false);
                    showNotice(message, true);
                });
            }
        }, "asset-download");
        t.setDaemon(true);
        t.start();
    }

    /** Advanced editing (experimental): a script is applied to the selected clip, never installed; the warnings come first. */
    private void applyScriptFile(File file) throws AssetLibrary.InstallException {
        if (!com.vanvatcorporation.doubleclips.Formulas.enabled) {
            throw new AssetLibrary.InstallException(I18n.t("Scripts only work while Advanced editing (Experimental) is on in Settings."));
        }
        com.vanvatcorporation.doubleclips.ScriptAsset script;
        try {
            script = com.vanvatcorporation.doubleclips.ScriptAsset.parse(new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8));
        } catch (com.vanvatcorporation.doubleclips.ScriptAsset.BadScript | IOException e) {
            throw new AssetLibrary.InstallException(I18n.t("This script can't be used") + ": " + e.getMessage());
        }
        String clipName = target == null ? null : target.scriptClipName();
        if (target == null || clipName == null) {
            throw new AssetLibrary.InstallException(I18n.t("Open the editor, select a clip, and apply the script from Assets there."));
        }
        if (!ScriptApplyDialog.confirm(stage, script, clipName)) return;
        showNotice(target.applyScript(script), false);
    }

    private void finish(File file, boolean saveCopy) {
        if (saveCopy) {
            saveAs(file);
            return;
        }
        try {
            switch (asset.kind) {
                case EFFECT:
                    showNotice(I18n.f("Effect \u201c%s\u201d installed. Find it in the Effects list.", AssetLibrary.installEffect(file)), false);
                    break;
                case PACK:
                    showNotice(I18n.f("Animation pack \u201c%s\u201d installed. Its animations are in the animation lists.", AssetLibrary.installPack(file)), false);
                    break;
                case PACKAGE:
                    showNotice(I18n.f("Package \u201c%s\u201d installed. Its animations, effects, transitions and text styles are in their lists.", AssetLibrary.installPackage(file)), false);
                    break;
                case SCRIPT:
                    applyScriptFile(file);
                    break;
                case PRESET:
                    try {
                        showNotice(I18n.f("Preset \u201c%s\u201d installed. Find it in the editor's Presets tab.", ClipPresetsPanel.install(file)), false);
                    } catch (com.vanvatcorporation.doubleclips.ClipPreset.PresetException e) {
                        showNotice(I18n.t(e.getMessage()), true);
                    }
                    break;
                case FOLDER:
                    break;   // handled by getFolder()
                default:
                    if (target != null) {
                        showNotice(target.add(file, asset.kind), false);
                    } else if (asset.kind == AssetKind.FONT) {
                        ProjectData project = pickProject();
                        if (project != null) {
                            showNotice(I18n.f("Font \u201c%1$s\u201d added to %2$s.", AssetLibrary.addFont(file, project), project.getProjectTitle()), false);
                        }
                    } else {
                        showNotice(I18n.t("To add this to a project, open the project and use Assets in the editor. Saving it as a file instead."), false);
                        saveAs(file);
                    }
                    break;
            }
        } catch (AssetLibrary.InstallException e) {
            showNotice(e.getMessage(), true);
        }
    }

    // ---- folder assets -----------------------------------------------------------------------------------

    /** Folder: into the open project, or into the project the user picks on the Assets tab. */
    private void getFolder() {
        if (busy || !requireSignIn()) return;
        ProjectData project = target != null ? target.project() : pickProject();
        if (project == null) return;
        setBusy(true);
        notice.setManaged(false);
        notice.setVisible(false);
        TransferProgressWindow progress = new TransferProgressWindow(stage, I18n.t("Downloading") + " - " + asset.title);
        progress.show();
        AtomicBoolean cancel = progress.cancelFlag();
        Thread t = new Thread(() -> {
            try {
                com.vanvatcorporation.doubleclips.drive.AssetsClient.FolderTree tree = DoubleClipsDrive.assets.tree(asset);
                List<com.vanvatcorporation.doubleclips.drive.AssetsClient.FolderEntry> files = new ArrayList<>();
                for (com.vanvatcorporation.doubleclips.drive.AssetsClient.FolderEntry e : tree.items) if (!e.isFolder) files.add(e);
                if (files.isEmpty()) throw new AssetLibrary.InstallException(I18n.t("This folder has no video, image or audio files."));
                String root = AssetLibrary.beginFolder(project, tree.root);
                for (com.vanvatcorporation.doubleclips.drive.AssetsClient.FolderEntry e : tree.items) if (e.isFolder) AssetLibrary.addFolderDir(project, root, e.path);
                for (int i = 0; i < files.size(); i++) {
                    if (cancel.get()) throw new CancellationException();
                    com.vanvatcorporation.doubleclips.drive.AssetsClient.FolderEntry entry = files.get(i);
                    final double fraction = (double) i / files.size();
                    progress.post(I18n.f("Downloading %s", entry.path), fraction);
                    File file = DoubleClipsDrive.assets.downloadEntry(asset, entry, i == 0, null, cancel);
                    AssetLibrary.addFolderFile(project, root, entry.path, file);
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();   // the project has its own copy: the cache doesn't keep a second one
                }
                String line = I18n.f("\u201c%1$s\u201d was added to the files of %2$s (%3$d files).", root, project.getProjectTitle(), files.size())
                        + (tree.truncated ? " " + I18n.t("The folder is bigger than the app takes in one go, so only the first part was added.") : "");
                Platform.runLater(() -> {
                    progress.close();
                    setBusy(false);
                    showNotice(line, false);
                    if (target != null) target.onFilesAdded();
                });
            } catch (CancellationException stopped) {
                Platform.runLater(() -> { progress.close(); setBusy(false); });
            } catch (AssetLibrary.InstallException e) {
                Platform.runLater(() -> { progress.close(); setBusy(false); showNotice(e.getMessage(), true); });
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> { progress.close(); setBusy(false); showNotice(message, true); });
            }
        }, "asset-folder-download");
        t.setDaemon(true);
        t.start();
    }

    private void saveAs(File file) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Save a copy..."));
        chooser.setInitialFileName(file.getName());
        File dest = chooser.showSaveDialog(stage);
        if (dest == null) return;
        try {
            Files.copy(file.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            showNotice(I18n.f("Saved to %s", dest.getAbsolutePath()), false);
        } catch (IOException e) {
            showNotice(I18n.f("Couldn't save the file: %s", e.getMessage()), true);
        }
    }

    /** The project a font goes into (the main window has no open project). Null = cancelled or there are none. */
    private ProjectData pickProject() {
        List<ProjectData> projects = new ArrayList<>(ProjectRepository.getInstance().projectsProperty());
        if (projects.isEmpty()) {
            showNotice(I18n.t("There are no projects yet. Create one first."), true);
            return null;
        }
        ComboBox<ProjectData> box = new ComboBox<>(FXCollections.observableArrayList(projects));
        box.setConverter(new StringConverter<ProjectData>() {
            @Override public String toString(ProjectData p) { return p == null ? "" : p.getProjectTitle(); }
            @Override public ProjectData fromString(String s) { return null; }
        });
        box.getSelectionModel().selectFirst();
        box.setMaxWidth(Double.MAX_VALUE);

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle(I18n.t("Add to project"));
        dialog.getDialogPane().setContent(new VBox(10, new Label(I18n.t(asset.kind.isFolder() ? "Which project should get this folder?" : "Which project should get this font?")), box));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        Optional<ButtonType> answer = dialog.showAndWait();
        return answer.isPresent() && answer.get() == ButtonType.OK ? box.getValue() : null;
    }

    // ---- report / hide -----------------------------------------------------------------------------------

    private static String reasonLabel(String reason) {
        switch (reason) {
            case "spam": return I18n.t("Spam");
            case "copyright": return I18n.t("Copyright");
            case "inappropriate": return I18n.t("Inappropriate");
            case "malware": return I18n.t("Malware");
            default: return I18n.t("Other");
        }
    }

    private void report() {
        if (!requireSignIn()) return;
        ComboBox<String> reasons = new ComboBox<>(FXCollections.observableArrayList(AssetsClient.REPORT_REASONS));
        reasons.setConverter(new StringConverter<String>() {
            @Override public String toString(String r) { return r == null ? "" : reasonLabel(r); }
            @Override public String fromString(String s) { return null; }
        });
        reasons.getSelectionModel().selectFirst();
        reasons.setMaxWidth(Double.MAX_VALUE);
        TextField note = new TextField();
        note.setPromptText(I18n.t("Tell us more (optional)"));

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle(I18n.t("Report"));
        dialog.getDialogPane().setContent(new VBox(10, new Label(I18n.t("What is wrong with this asset?")), reasons, note));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        Optional<ButtonType> answer = dialog.showAndWait();
        if (!answer.isPresent() || answer.get() != ButtonType.OK) return;

        final String reason = reasons.getValue();
        final String text = note.getText();
        Thread t = new Thread(() -> {
            try {
                DoubleClipsDrive.assets.report(asset, reason, text);
                Platform.runLater(() -> showNotice(I18n.t("Thank you. We will take a look."), false));
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> showNotice(message, true));
            }
        }, "asset-report");
        t.setDaemon(true);
        t.start();
    }

    private void hideOwner() {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, I18n.f("Hide every asset from %s on this computer?", asset.ownerName),
                ButtonType.OK, ButtonType.CANCEL);
        confirm.initOwner(stage);
        Optional<ButtonType> answer = confirm.showAndWait();
        if (!answer.isPresent() || answer.get() != ButtonType.OK) return;
        BlockedAuthors.block(asset.ownerName);
        stage.close();
    }
}
