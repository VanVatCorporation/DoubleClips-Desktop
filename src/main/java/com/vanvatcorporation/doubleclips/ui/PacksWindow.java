package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.AssetLibrary;
import com.vanvatcorporation.doubleclips.CollectionFolder;
import com.vanvatcorporation.doubleclips.ProjectLibrary;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.drive.AssetKind;
import com.vanvatcorporation.doubleclips.drive.AssetsClient;
import com.vanvatcorporation.doubleclips.drive.CommunityAsset;
import com.vanvatcorporation.doubleclips.drive.CommunityPack;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.drive.MyAsset;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import com.vanvatcorporation.doubleclips.ui.components.TransferProgressWindow;
import com.vanvatcorporation.doubleclips.ui.overlays.AssetCommentsWindow;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignH;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Packs: curated lists of community assets. Browse (search), Liked, Saved and Mine (with "New collection"); a row opens the pack: its assets,
 * heart / bookmark / comments, Share, Report, and "Add to project" which puts every asset into Clips/&lt;pack&gt;/&lt;asset name_author&gt;/.
 * Opened from the Packs button of the Assets browser (main window tab and editor window).
 */
public final class PacksWindow extends Stage {
    private static final int BROWSE = 0, LIKED = 1, SAVED = 2, MINE = 3;

    private final AssetTarget target;
    private final VBox list = new VBox(2);
    private final Label status = new Label();
    private final Button moreButton = new Button(I18n.t("Load more"));
    private final Button newButton = new Button(I18n.t("New collection"));
    private final TextField search = new TextField();
    private final Map<String, CommunityPack> seen = new LinkedHashMap<>();
    private int mode = BROWSE, generation;
    private String cursor;
    private boolean loading;

    /** Opens one pack's own window (a collection card in the normal asset list). */
    public static void showPack(CommunityPack card, AssetTarget target, Window owner) {
        new PackDetail(owner, card, false, target, () -> { }).show();
    }

    public static void show(AssetTarget target, Window owner) {
        PacksWindow w = new PacksWindow(target, owner);
        w.show();
    }

    private PacksWindow(AssetTarget target, Window owner) {
        this.target = target;
        if (owner != null) initOwner(owner);
        setTitle(I18n.t("Collections"));

        ToggleGroup group = new ToggleGroup();
        FlowPane chips = new FlowPane(6, 6);
        String[] names = {"Browse", "Liked", "Saved", "Mine"};
        for (int i = 0; i < names.length; i++) {
            final int which = i;
            ToggleButton b = new ToggleButton(I18n.t(names[i]));
            b.getStyleClass().add("app-button");
            b.setToggleGroup(group);
            b.setSelected(i == BROWSE);
            b.setOnAction(e -> { if (mode != which) { mode = which; start(); } });
            chips.getChildren().add(b);
        }
        group.selectedToggleProperty().addListener((o, was, now) -> { if (now == null && was != null) group.selectToggle(was); });

        search.setPromptText(I18n.t("Search collections, or paste a link"));
        search.setOnAction(e -> {
            String id = CommunityPack.idFromLink(search.getText());
            if (id == null) start(); else openLink(id);
        });
        newButton.getStyleClass().add("app-button");
        newButton.setOnAction(e -> {
            if (!DoubleClipsDrive.hasSession()) { status.setText(I18n.t("Sign in from the Profile tab to do this.")); return; }
            new PackEditor(this, null, this::start).show();
        });
        moreButton.setOnAction(e -> loadNext());
        moreButton.setVisible(false);
        moreButton.setManaged(false);

        ScrollPane scroll = new ScrollPane(new VBox(8, list, moreButton));
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        VBox root = new VBox(10, new Label(I18n.t("Collections")), chips, search, newButton, status, scroll);
        root.setPadding(new Insets(16));
        Scene scene = new Scene(root, 560, 680);
        AppUi.applyAppStyles(scene);
        setScene(scene);
        start();
    }

    /** A pasted link opens its collection instead of searching for the text. */
    private void openLink(String id) {
        status.setText(I18n.t("Loading collections…"));
        final boolean signedIn = DoubleClipsDrive.hasSession();
        Thread t = new Thread(() -> {
            try {
                CommunityPack p = DoubleClipsDrive.assets.openPack(id, signedIn);
                Platform.runLater(() -> { status.setText(""); search.clear(); new PackDetail(this, p, p.mine, target, this::start).show(); });
            } catch (IOException | RuntimeException e) {
                String message = e instanceof DriveError && ((DriveError) e).getStatus() == 404
                        ? I18n.t("This collection is private or no longer there.") : DriveError.describe(e);
                Platform.runLater(() -> status.setText(message));
            }
        }, "packs-link");
        t.setDaemon(true);
        t.start();
    }

    private void start() {
        generation++;
        seen.clear();
        list.getChildren().clear();
        cursor = null;
        loading = false;
        search.setVisible(mode == BROWSE);
        search.setManaged(mode == BROWSE);
        newButton.setVisible(mode == MINE);
        newButton.setManaged(mode == MINE);
        moreButton.setVisible(false);
        moreButton.setManaged(false);
        loadNext();
    }

    private void loadNext() {
        if (loading) return;
        if (mode != BROWSE && !DoubleClipsDrive.hasSession()) { status.setText(I18n.t("Sign in from the Profile tab to do this.")); return; }
        loading = true;
        status.setText(I18n.t("Loading collections…"));
        final int gen = generation, askedMode = mode;
        final String askedCursor = cursor, askedQuery = search.getText();
        Thread t = new Thread(() -> {
            try {
                List<CommunityPack> page;
                String next = null;
                if (askedMode == MINE) {
                    page = DoubleClipsDrive.assets.minePacks();
                } else {
                    AssetsClient.PackPage p = askedMode == LIKED ? DoubleClipsDrive.assets.heartedPacks(askedCursor)
                            : askedMode == SAVED ? DoubleClipsDrive.assets.bookmarkedPacks(askedCursor)
                            : DoubleClipsDrive.assets.packs(askedQuery, AssetsClient.SORT_NEW, askedCursor);
                    page = p.items;
                    next = p.next;
                }
                final String nextCursor = next;
                Platform.runLater(() -> {
                    if (gen != generation) return;
                    loading = false;
                    for (CommunityPack p : page) {
                        if (seen.put(p.id, p) != null) continue;
                        Node row = packRow(p);
                        row.setOnMouseClicked(e -> new PackDetail(this, p, askedMode == MINE, target, this::start).show());
                        list.getChildren().add(row);
                    }
                    cursor = nextCursor;
                    moreButton.setVisible(cursor != null);
                    moreButton.setManaged(cursor != null);
                    status.setText(seen.isEmpty() ? I18n.t("No collections here yet.") : "");
                });
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> { if (gen == generation) { loading = false; status.setText(message); } });
            }
        }, "packs-list");
        t.setDaemon(true);
        t.start();
    }

    // ---- shared pieces -----------------------------------------------------------------------------------------

    /** The picture, or a tile with {@code icon} when there is none. */
    private static Node picture(String url, double size, org.kordamp.ikonli.Ikon icon) {
        if (url == null) {
            javafx.scene.layout.StackPane tile = AppUi.tile(icon, false, false);
            tile.setStyle("-fx-min-width: " + size + "; -fx-pref-width: " + size + "; -fx-max-width: " + size
                    + "; -fx-min-height: " + size + "; -fx-pref-height: " + size + "; -fx-max-height: " + size + ";");
            return tile;
        }
        ImageView view = new ImageView();
        view.setFitWidth(size);
        view.setFitHeight(size);
        view.setPreserveRatio(true);
        view.setImage(new Image(url, size * 2, 0, true, true, true));
        return view;
    }

    private static String countText(int n) { return n == 1 ? I18n.t("1 asset") : I18n.f("%d assets", n); }

    static String visibilityName(String visibility) {
        return I18n.t(CommunityPack.PRIVATE.equals(visibility) ? "Private" : CommunityPack.UNLISTED.equals(visibility) ? "Unlisted" : "Public");
    }

    static FontIcon visibilityIcon(String visibility) {
        return new FontIcon(CommunityPack.PRIVATE.equals(visibility) ? org.kordamp.ikonli.materialdesign2.MaterialDesignL.LOCK_OUTLINE
                : CommunityPack.UNLISTED.equals(visibility) ? org.kordamp.ikonli.materialdesign2.MaterialDesignL.LINK_VARIANT
                : org.kordamp.ikonli.materialdesign2.MaterialDesignE.EARTH);
    }

    /** Who can see a collection; the choice is explained under its name. */
    static ComboBox<String> visibilityBox(String selected) {
        ComboBox<String> box = new ComboBox<>(FXCollections.observableArrayList(CommunityPack.PRIVATE, CommunityPack.UNLISTED, CommunityPack.PUBLIC));
        box.setConverter(new StringConverter<String>() {
            @Override public String toString(String v) {
                if (v == null) return "";
                return visibilityName(v) + "  ·  " + I18n.t(CommunityPack.PRIVATE.equals(v) ? "only you"
                        : CommunityPack.UNLISTED.equals(v) ? "anyone with the link" : "everyone can find it");
            }
            @Override public String fromString(String s) { return null; }
        });
        box.setValue(selected);
        box.setMaxWidth(Double.MAX_VALUE);
        return box;
    }

    static Node packRow(CommunityPack p) {
        Label title = new Label(p.title);
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        String by = p.ownerName == null || p.ownerName.isEmpty() ? "" : I18n.f("by %s", p.ownerName) + "  ·  ";
        Label meta = new Label(by + "♥ " + AssetUi.count(p.heartCount) + "  ·  " + countText(p.itemCount));
        meta.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
        VBox text = new VBox(3, title, meta);
        if (!CommunityPack.PUBLIC.equals(p.visibility)) {
            meta.setGraphic(visibilityIcon(p.visibility));
            meta.setText(visibilityName(p.visibility) + "  ·  " + meta.getText());
        }
        if ("review".equals(p.state)) text.getChildren().add(new Label(I18n.t("Hidden after reports: under review.")));
        HBox row = new HBox(12, picture(p.covers.isEmpty() ? null : p.covers.get(0), 56, org.kordamp.ikonli.materialdesign2.MaterialDesignP.PLAYLIST_PLAY), text);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(6));
        row.setStyle("-fx-cursor: hand;");
        return row;
    }

    static String cleanName(String raw, String fallback) {
        String s = raw == null ? "" : raw.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (s.startsWith(".")) s = s.substring(1);
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1);
        if (s.length() > 60) s = s.substring(0, 60).trim();
        return s.isEmpty() ? fallback : s;
    }

    // ---- one pack ----------------------------------------------------------------------------------------------

    private static final class PackDetail extends Stage {
        private final AssetTarget target;
        private boolean mine;
        private final Runnable onChanged;
        private final VBox body = new VBox(8);
        private final Label notice = new Label();
        private final Button heartButton = new Button(), bookmarkButton = new Button(), commentsButton = new Button();
        private final Button addButton = new Button(I18n.t("Add to project"));
        private CommunityPack pack;
        private boolean hearted, bookmarked, busy, loaded;
        private int heartCount, bookmarkCount;

        PackDetail(Window owner, CommunityPack card, boolean mine, AssetTarget target, Runnable onChanged) {
            this.pack = card;
            this.mine = mine;
            this.target = target;
            this.onChanged = onChanged;
            initOwner(owner);
            setTitle(card.title);
            notice.setWrapText(true);
            body.setPadding(new Insets(16));
            ScrollPane scroll = new ScrollPane(body);
            scroll.setFitToWidth(true);
            Scene scene = new Scene(scroll, 520, 660);
            AppUi.applyAppStyles(scene);
            setScene(scene);
            draw();
            final boolean signedIn = DoubleClipsDrive.hasSession();
            Thread t = new Thread(() -> {
                try {
                    CommunityPack full = DoubleClipsDrive.assets.openPack(card.id, signedIn);
                    Platform.runLater(() -> { pack = full; this.mine |= full.mine; loaded = true; draw(); loadStates(); });
                } catch (IOException | RuntimeException e) {
                    String m = DriveError.describe(e);
                    Platform.runLater(() -> showNotice(m));
                }
            }, "pack-detail");
            t.setDaemon(true);
            t.start();
        }

        private void showNotice(String text) {
            notice.setText(text == null ? "" : text);
            notice.setVisible(text != null && !text.isEmpty());
            notice.setManaged(notice.isVisible());
        }

        private void loadStates() {
            if (!DoubleClipsDrive.hasSession()) return;
            final String id = pack.id;
            Thread t = new Thread(() -> {
                try {
                    boolean[] flags = DoubleClipsDrive.assets.packStates(java.util.Collections.singletonList(id)).get(id);
                    if (flags != null) Platform.runLater(() -> { hearted = flags[0]; bookmarked = flags[1]; drawSocial(); });
                } catch (IOException | RuntimeException ignored) {
                    // the buttons simply start unlit
                }
            }, "pack-states");
            t.setDaemon(true);
            t.start();
        }

        private void draw() {
            body.getChildren().clear();
            Label title = new Label(pack.title);
            title.setWrapText(true);
            title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold;");
            String by = pack.ownerName == null || pack.ownerName.isEmpty() ? "" : I18n.f("by %s", pack.ownerName) + "  ·  ";
            Label meta = new Label(by + "↓ " + AssetUi.count(pack.downloads) + "  ·  " + countText(pack.itemCount));
            meta.setStyle("-fx-text-fill: -color-fg-muted;");
            if (!by.isEmpty()) { meta.setStyle("-fx-text-fill: -color-fg-muted; -fx-cursor: hand;"); meta.setOnMouseClicked(e -> CreatorWindow.open(pack.ownerName, this)); }
            if (mine) { meta.setGraphic(visibilityIcon(pack.visibility)); meta.setText(visibilityName(pack.visibility) + "  ·  " + meta.getText()); }
            body.getChildren().addAll(title, meta);
            if (pack.description != null && !pack.description.trim().isEmpty()) {
                Label d = new Label(pack.description);
                d.setWrapText(true);
                body.getChildren().add(d);
            }
            if (!pack.tags.isEmpty()) {
                Label t = new Label("#" + String.join("  #", pack.tags));
                t.setStyle("-fx-text-fill: -color-fg-muted;");
                body.getChildren().add(t);
            }
            heartCount = pack.heartCount;
            bookmarkCount = pack.bookmarkCount;
            for (Button b : new Button[]{heartButton, bookmarkButton, commentsButton}) b.getStyleClass().add("button-transparent");
            heartButton.setOnAction(e -> toggle(true));
            bookmarkButton.setOnAction(e -> toggle(false));
            // turned off or not: the comments that are there stay readable, the comments window takes no new ones
            commentsButton.setOnAction(e -> AssetCommentsWindow.showPack(pack.id, pack.title, pack.ownerName, this));
            drawSocial();
            // nobody else can see a private collection: nothing to like, save or discuss
            if (!CommunityPack.PRIVATE.equals(pack.visibility)) body.getChildren().add(new HBox(6, heartButton, bookmarkButton, commentsButton));

            addButton.getStyleClass().add("app-button");
            addButton.setDisable(pack.items.isEmpty() || busy);
            addButton.setOnAction(e -> addToProject());
            body.getChildren().addAll(addButton, notice);
            showNotice(null);

            HBox actions = new HBox(8);
            if (mine || pack.shareUrl != null) {
                Button share = new Button(I18n.t("Copy link"), new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignL.LINK_VARIANT));
                share.setDisable(!loaded);
                share.setOnAction(e -> share());
                actions.getChildren().add(share);
            }
            if (mine) {
                Button edit = new Button(I18n.t("Edit"));
                edit.setDisable(!loaded);       // the editor needs every asset id, or saving would drop the missing ones
                edit.setOnAction(e -> new PackEditor(this, pack, () -> { close(); if (onChanged != null) onChanged.run(); }).show());
                Button delete = new Button(I18n.t("Delete"));
                delete.setOnAction(e -> confirmDelete());
                actions.getChildren().addAll(edit, delete);
            } else {
                Button report = new Button(I18n.t("Report collection"));
                report.setOnAction(e -> report());
                actions.getChildren().add(report);
            }
            for (Node b : actions.getChildren()) b.getStyleClass().add("app-button");
            body.getChildren().add(actions);

            if (loaded && pack.items.isEmpty()) {
                body.getChildren().add(new Label(I18n.t("review".equals(pack.state) ? "Hidden after reports: under review."
                        : mine && pack.assetIds.isEmpty() ? "This collection is empty. Open an asset and choose “Save to collection”."
                        : "Nothing in this collection is shown right now.")));
            }
            for (CommunityAsset a : pack.items) {
                Label t = new Label(a.title);
                Label m = new Label(I18n.t(a.kind.singular) + (a.ownerName == null ? "" : "  ·  " + I18n.f("by %s", a.ownerName)));
                m.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
                HBox row = new HBox(10, picture(a.previewUrl, 44, AssetUi.icon(a.kind)), new VBox(2, t, m));
                row.setAlignment(Pos.CENTER_LEFT);
                row.setStyle("-fx-cursor: hand;");
                row.setOnMouseClicked(e -> AssetDetailWindow.show(a, target, this));
                body.getChildren().add(row);
            }
            if (loaded) for (String id : pack.assetIds) {      // only its owner gets the ids of assets that were taken down
                if (pack.items.stream().anyMatch(a -> a.id.equals(id))) continue;
                Label gone = new Label(I18n.t("Asset not shown right now"), new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignE.EYE_OFF_OUTLINE));
                gone.setStyle("-fx-text-fill: -color-fg-muted;");
                gone.setGraphicTextGap(24);
                gone.setPadding(new Insets(12, 14, 12, 14));
                body.getChildren().add(gone);
            }
        }

        private void drawSocial() {
            heartButton.setText(AssetUi.count(heartCount));
            FontIcon heartIcon = new FontIcon(hearted ? MaterialDesignH.HEART : MaterialDesignH.HEART_OUTLINE);
            if (hearted) heartIcon.setIconColor(javafx.scene.paint.Color.web("#ff3b30"));
            heartButton.setGraphic(heartIcon);
            bookmarkButton.setText(AssetUi.count(bookmarkCount));
            bookmarkButton.setGraphic(new FontIcon(bookmarked ? org.kordamp.ikonli.materialdesign2.MaterialDesignB.BOOKMARK
                    : org.kordamp.ikonli.materialdesign2.MaterialDesignB.BOOKMARK_OUTLINE));
            commentsButton.setText(AssetUi.count(pack.commentCount));
            commentsButton.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignC.COMMENT_OUTLINE));
        }

        private void toggle(boolean heart) {
            if (!DoubleClipsDrive.hasSession()) { showNotice(I18n.t("Sign in to heart, bookmark or see your lists of assets.")); return; }
            final boolean was = heart ? hearted : bookmarked;
            final int wasCount = heart ? heartCount : bookmarkCount;
            final boolean want = !was;
            if (heart) { hearted = want; heartCount = Math.max(0, heartCount + (want ? 1 : -1)); }
            else { bookmarked = want; bookmarkCount = Math.max(0, bookmarkCount + (want ? 1 : -1)); }
            drawSocial();
            Thread t = new Thread(() -> {
                try {
                    AssetsClient.Toggle r = heart ? DoubleClipsDrive.assets.heartPack(pack.id, want) : DoubleClipsDrive.assets.bookmarkPack(pack.id, want);
                    Platform.runLater(() -> {
                        if (heart) { hearted = r.active; heartCount = r.count; } else { bookmarked = r.active; bookmarkCount = r.count; }
                        drawSocial();
                    });
                } catch (IOException | RuntimeException e) {
                    String m = DriveError.describe(e);
                    Platform.runLater(() -> {
                        if (heart) { hearted = was; heartCount = wasCount; } else { bookmarked = was; bookmarkCount = wasCount; }
                        drawSocial();
                        showNotice(m);
                    });
                }
            }, "pack-toggle");
            t.setDaemon(true);
            t.start();
        }

        private void share() {
            if (pack.shareUrl != null) { copyLink(pack.shareUrl); return; }
            Dialog<ButtonType> d = new Dialog<>();
            d.initOwner(this);
            d.setTitle(I18n.t("Copy link"));
            d.getDialogPane().setContent(new Label(I18n.t("Only you can open this collection. Let anyone with the link open it?")));
            d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            Optional<ButtonType> answer = d.showAndWait();
            if (!answer.isPresent() || answer.get() != ButtonType.OK) return;
            Thread t = new Thread(() -> {
                try {
                    DoubleClipsDrive.assets.setPackVisibility(pack.id, CommunityPack.UNLISTED);
                    CommunityPack now = DoubleClipsDrive.assets.openPack(pack.id, true);
                    Platform.runLater(() -> {
                        pack = now;
                        draw();
                        if (now.shareUrl != null) copyLink(now.shareUrl);
                        if (onChanged != null) onChanged.run();
                    });
                } catch (IOException | RuntimeException e) {
                    String m = DriveError.describe(e);
                    Platform.runLater(() -> showNotice(m));
                }
            }, "pack-share");
            t.setDaemon(true);
            t.start();
        }

        private void copyLink(String url) {
            javafx.scene.input.ClipboardContent c = new javafx.scene.input.ClipboardContent();
            c.putString(url);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(c);
            showNotice(I18n.t("Link copied."));
        }

        private void confirmDelete() {
            Dialog<ButtonType> d = new Dialog<>();
            d.initOwner(this);
            d.setTitle(I18n.t("Delete"));
            d.getDialogPane().setContent(new Label(I18n.t("Delete this collection? Its hearts, saves and comments go with it.")));
            d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            Optional<ButtonType> answer = d.showAndWait();
            if (!answer.isPresent() || answer.get() != ButtonType.OK) return;
            Thread t = new Thread(() -> {
                try {
                    DoubleClipsDrive.assets.deletePack(pack.id);
                    Platform.runLater(() -> { close(); if (onChanged != null) onChanged.run(); });
                } catch (IOException | RuntimeException e) {
                    String m = DriveError.describe(e);
                    Platform.runLater(() -> showNotice(m));
                }
            }, "pack-delete");
            t.setDaemon(true);
            t.start();
        }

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
            if (!DoubleClipsDrive.hasSession()) { showNotice(I18n.t("Sign in from the Profile tab to do this.")); return; }
            ComboBox<String> reasons = new ComboBox<>(FXCollections.observableArrayList(AssetsClient.REPORT_REASONS));
            reasons.setConverter(new StringConverter<String>() {
                @Override public String toString(String r) { return r == null ? "" : reasonLabel(r); }
                @Override public String fromString(String s) { return null; }
            });
            reasons.getSelectionModel().selectFirst();
            TextField note = new TextField();
            note.setPromptText(I18n.t("Tell us more (optional)"));
            Dialog<ButtonType> d = new Dialog<>();
            d.initOwner(this);
            d.setTitle(I18n.t("Report collection"));
            d.getDialogPane().setContent(new VBox(10, new Label(I18n.t("What is wrong with this asset?")), reasons, note));
            d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            Optional<ButtonType> answer = d.showAndWait();
            if (!answer.isPresent() || answer.get() != ButtonType.OK) return;
            final String reason = reasons.getValue();
            final String text = note.getText();
            Thread t = new Thread(() -> {
                try {
                    DoubleClipsDrive.assets.reportPack(pack.id, reason, text);
                    Platform.runLater(() -> showNotice(I18n.t("Thank you. We will take a look.")));
                } catch (IOException | RuntimeException e) {
                    String m = DriveError.describe(e);
                    Platform.runLater(() -> showNotice(m));
                }
            }, "pack-report");
            t.setDaemon(true);
            t.start();
        }

        // ---- add to project ------------------------------------------------------------------------------

        private ProjectData pickProject() {
            List<ProjectData> projects = new ArrayList<>(ProjectRepository.getInstance().projectsProperty());
            if (projects.isEmpty()) { showNotice(I18n.t("There are no projects yet. Create one first.")); return null; }
            ComboBox<ProjectData> box = new ComboBox<>(FXCollections.observableArrayList(projects));
            box.setConverter(new StringConverter<ProjectData>() {
                @Override public String toString(ProjectData p) { return p == null ? "" : p.getProjectTitle(); }
                @Override public ProjectData fromString(String s) { return null; }
            });
            box.getSelectionModel().selectFirst();
            box.setMaxWidth(Double.MAX_VALUE);
            Dialog<ButtonType> d = new Dialog<>();
            d.initOwner(this);
            d.setTitle(I18n.t("Add to project"));
            d.getDialogPane().setContent(new VBox(10, new Label(I18n.t("Which project should get this collection?")), box));
            d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            Optional<ButtonType> answer = d.showAndWait();
            return answer.isPresent() && answer.get() == ButtonType.OK ? box.getValue() : null;
        }

        private boolean confirmUpdate() {
            ButtonType update = new ButtonType(I18n.t("Update"), javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
            ButtonType skip = new ButtonType(I18n.t("Skip"), javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
            Dialog<ButtonType> d = new Dialog<>();
            d.initOwner(this);
            d.setTitle(I18n.t("Add to project"));
            Label text = new Label(I18n.f("“%s” is already in this project. Update adds the assets that are missing; the files you have stay as they are.", pack.title));
            text.setWrapText(true);
            text.setPrefWidth(380);
            d.getDialogPane().setContent(text);
            d.getDialogPane().getButtonTypes().addAll(update, skip);
            return d.showAndWait().orElse(skip) == update;
        }

        /**
         * Downloads every asset, one after the other, into Clips/&lt;pack&gt;/&lt;asset name_author&gt;/. In a project that has the pack only
         * those that are not there yet; nothing in its folder is changed or removed.
         */
        private void addToProject() {
            if (busy) return;
            if (!DoubleClipsDrive.hasSession()) { showNotice(I18n.t("Sign in from the Profile tab to do this.")); return; }
            ProjectData project = target != null ? target.project() : pickProject();
            if (project == null) return;
            // one that is in the project already is updated or left alone, whatever the user says
            final CollectionFolder before = CollectionFolder.find(ProjectLibrary.clipsDirectory(project.getProjectPath()), pack.id);
            if (before != null && !confirmUpdate()) return;
            final List<CommunityAsset> todo = new ArrayList<>();
            for (CommunityAsset a : pack.items) if (before == null || !before.has(a.id)) todo.add(a);
            if (todo.isEmpty()) { showNotice(I18n.f("“%s” is up to date in this project.", pack.title)); return; }
            busy = true;
            addButton.setDisable(true);
            showNotice(null);
            TransferProgressWindow progress = new TransferProgressWindow(this, I18n.t("Downloading") + " - " + pack.title);
            progress.show();
            AtomicBoolean cancel = progress.cancelFlag();
            final CommunityPack p = pack;
            Thread t = new Thread(() -> {
                try {
                    CollectionFolder into = before != null ? before : CollectionFolder.create(ProjectLibrary.clipsDirectory(project.getProjectPath()),
                            AssetLibrary.beginFolder(project, cleanName(p.title, "Pack")), p.id);
                    String root = into.root;
                    int added = 0;
                    final int total = todo.size();
                    for (int i = 0; i < total; i++) {
                        if (cancel.get()) throw new CancellationException();
                        CommunityAsset a = todo.get(i);
                        progress.post(I18n.f("Downloading %s", a.title), (double) i / total);
                        String dir = into.folderFor(a.id, ProjectLibrary.safeFileName(cleanName(a.title, "Asset") + "_" + cleanName(a.ownerName, "unknown")));
                        if (a.kind == AssetKind.FOLDER) {
                            AssetsClient.FolderTree tree = DoubleClipsDrive.assets.tree(a);
                            AssetLibrary.addFolderDir(project, root, dir);
                            boolean first = true;
                            for (AssetsClient.FolderEntry e : tree.items) {
                                if (cancel.get()) throw new CancellationException();
                                if (e.isFolder) { AssetLibrary.addFolderDir(project, root, dir + "/" + e.path); continue; }
                                if (into.hasFile(dir + "/" + AssetLibrary.safePath(e.path), e.size)) continue;
                                File file = DoubleClipsDrive.assets.downloadEntry(a, e, first, null, cancel);
                                first = false;
                                AssetLibrary.addFolderFile(project, root, dir + "/" + e.path, file);
                                //noinspection ResultOfMethodCallIgnored
                                file.delete();
                                added++;
                            }
                        } else {
                            File file = DoubleClipsDrive.assets.download(a, null, cancel);
                            String name = a.fileName == null || a.fileName.trim().isEmpty() ? file.getName() : a.fileName;
                            AssetLibrary.addFolderFile(project, root, dir + "/" + cleanName(name, "file"), file);
                            //noinspection ResultOfMethodCallIgnored
                            file.delete();
                            added++;
                        }
                        into.added(a.id, dir);
                    }
                    if (before == null) try { DoubleClipsDrive.assets.packAdded(p.id); } catch (IOException | RuntimeException ignored) { /* best effort */ }
                    final int count = added;
                    final String folder = root;
                    Platform.runLater(() -> {
                        progress.close();
                        busy = false;
                        addButton.setDisable(false);
                        showNotice(I18n.f("Added %1$d files to Clips/%2$s of %3$s.", count, folder, project.getProjectTitle()));
                        if (target != null) target.onFilesAdded();
                    });
                } catch (CancellationException stopped) {
                    Platform.runLater(() -> { progress.close(); busy = false; addButton.setDisable(false); });
                } catch (AssetLibrary.InstallException e) {
                    Platform.runLater(() -> { progress.close(); busy = false; addButton.setDisable(false); showNotice(e.getMessage()); });
                } catch (IOException | RuntimeException e) {
                    String m = DriveError.describe(e);
                    Platform.runLater(() -> { progress.close(); busy = false; addButton.setDisable(false); showNotice(m); });
                }
            }, "pack-add");
            t.setDaemon(true);
            t.start();
        }
    }

    // ---- make / edit a pack -----------------------------------------------------------------------------------

    private static final class PackEditor {
        private static final int MAX_ITEMS = 30;
        private final Window owner;
        private final CommunityPack existing;
        private final Runnable onSaved;
        private final LinkedHashSet<String> chosen = new LinkedHashSet<>();
        private final Map<String, String> pool = new LinkedHashMap<>();

        PackEditor(Window owner, CommunityPack existing, Runnable onSaved) {
            this.owner = owner;
            this.existing = existing;
            this.onSaved = onSaved;
            if (existing != null) {
                chosen.addAll(existing.assetIds);
                for (CommunityAsset a : existing.items) { chosen.add(a.id); pool.put(a.id, label(a.title, a.kind, a.ownerName)); }
            }
        }

        private static String label(String title, AssetKind kind, String owner) {
            return title + "  ·  " + I18n.t(kind.singular) + (owner == null || owner.isEmpty() ? "" : "  ·  " + owner);
        }

        private static boolean fits(AssetKind k) { return CommunityPack.holds(k); }

        void show() {
            TextField name = new TextField(existing == null ? "" : existing.title);
            name.setPromptText(I18n.t("Collection name"));
            TextField tags = new TextField(existing == null ? "" : String.join(", ", existing.tags));
            tags.setPromptText(I18n.t("Tags (comma separated)"));
            TextArea description = new TextArea(existing == null || existing.description == null ? "" : existing.description);
            description.setPromptText(I18n.t("Description (optional)"));
            description.setPrefRowCount(3);
            description.setWrapText(true);
            CheckBox comments = new CheckBox(I18n.t("Let people comment on this"));
            comments.setSelected(existing == null || existing.commentsEnabled);
            ComboBox<String> visibility = visibilityBox(existing == null ? CommunityPack.PRIVATE : existing.visibility);
            Button choose = new Button();
            Runnable drawChoose = () -> choose.setText(I18n.f("Choose assets (%d)", chosen.size()));
            drawChoose.run();
            Label hint = new Label(I18n.t("Lists the assets you liked, saved or posted."));
            hint.setStyle("-fx-text-fill: -color-fg-muted;");
            Label error = new Label();
            error.setWrapText(true);
            choose.setOnAction(e -> {
                choose.setDisable(true);
                loadPool(() -> {
                    choose.setDisable(false);
                    for (String id : chosen) if (!pool.containsKey(id)) pool.put(id, I18n.t("Asset not shown right now"));
                    if (pool.isEmpty()) { error.setText(I18n.t("Like, save or post some videos, images, audio or folders first.")); return; }
                    pickAssets(owner, drawChoose);
                });
            });

            Dialog<ButtonType> dialog = new Dialog<>();
            dialog.initOwner(owner);
            dialog.setTitle(I18n.t(existing == null ? "New collection" : "Edit collection"));
            VBox form = new VBox(8, name, visibility, tags, description, comments, choose, hint, error);
            form.setPrefWidth(440);
            dialog.getDialogPane().setContent(form);
            dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            Node ok = dialog.getDialogPane().lookupButton(ButtonType.OK);
            ((Button) ok).setText(I18n.t("Save"));
            ok.addEventFilter(javafx.event.ActionEvent.ACTION, ev -> {
                // keep the dialog open while something is missing or the server refuses
                String title = name.getText().trim();
                if (title.length() < 2) { error.setText(I18n.t("Give the collection a name.")); ev.consume(); return; }
                if (chosen.size() > MAX_ITEMS) { error.setText(I18n.t("A collection holds up to 30 assets.")); ev.consume(); return; }
                ev.consume();                   // closed below, once the server has it
                final List<String> tagList = AssetsClient.splitTags(tags.getText()), ids = new ArrayList<>(chosen);
                final String text = description.getText().trim(), who = visibility.getValue();
                final boolean allow = comments.isSelected();
                ok.setDisable(true);
                error.setText("");
                Thread t = new Thread(() -> {
                    try {
                        if (existing == null) DoubleClipsDrive.assets.createPack(title, text, tagList, ids, allow, who);
                        else DoubleClipsDrive.assets.updatePack(existing.id, title, text, tagList, ids, allow, who);
                        Platform.runLater(() -> { dialog.setResult(ButtonType.OK); dialog.close(); });
                    } catch (IOException | RuntimeException ex) {
                        String m = DriveError.describe(ex);
                        Platform.runLater(() -> { error.setText(m); ok.setDisable(false); });
                    }
                }, "pack-save");
                t.setDaemon(true);
                t.start();
            });
            Optional<ButtonType> answer = dialog.showAndWait();
            if (answer.isPresent() && answer.get() == ButtonType.OK && onSaved != null) onSaved.run();
        }

        private void pickAssets(Window owner, Runnable drawChoose) {
            ListView<String> view = new ListView<>();
            List<String> ids = new ArrayList<>(pool.keySet());
            view.setItems(FXCollections.observableArrayList(ids));
            view.setCellFactory(v -> new ListCell<String>() {
                private final CheckBox box = new CheckBox();
                { box.setOnAction(e -> { String id = getItem(); if (id == null) return; if (box.isSelected()) chosen.add(id); else chosen.remove(id); }); }
                @Override protected void updateItem(String id, boolean empty) {
                    super.updateItem(id, empty);
                    if (empty || id == null) { setGraphic(null); return; }
                    box.setText(pool.get(id));
                    box.setSelected(chosen.contains(id));
                    setGraphic(box);
                }
            });
            view.setPrefSize(480, 360);
            Dialog<ButtonType> d = new Dialog<>();
            d.initOwner(owner);
            d.setTitle(I18n.t("Pick the assets for this collection"));
            d.getDialogPane().setContent(view);
            d.getDialogPane().getButtonTypes().addAll(ButtonType.OK);
            d.showAndWait();
            drawChoose.run();
        }

        /** Fills {@link #pool} with what I posted, liked and saved (a few pages each), then runs {@code done} on the FX thread. */
        private void loadPool(Runnable done) {
            Thread t = new Thread(() -> {
                Map<String, String> found = new LinkedHashMap<>();
                try {
                    try {
                        for (MyAsset m : DoubleClipsDrive.assets.mine()) {
                            if (MyAsset.STATE_PUBLIC.equals(m.state) && fits(m.kind)) found.put(m.id, label(m.title, m.kind, null));
                        }
                    } catch (IOException | RuntimeException ignored) { /* the other lists still work */ }
                    for (int list = 0; list < 2; list++) {
                        String cursor = null;
                        for (int page = 0; page < 3; page++) {
                            AssetsClient.Page p = list == 0 ? DoubleClipsDrive.assets.hearted(cursor) : DoubleClipsDrive.assets.bookmarked(cursor);
                            for (CommunityAsset a : p.items) if (fits(a.kind)) found.put(a.id, label(a.title, a.kind, a.ownerName));
                            cursor = p.next;
                            if (cursor == null) break;
                        }
                    }
                } catch (IOException | RuntimeException ignored) {
                    // what was found so far is offered
                }
                Platform.runLater(() -> { pool.putAll(found); done.run(); });
            }, "pack-pool");
            t.setDaemon(true);
            t.start();
        }
    }
}
