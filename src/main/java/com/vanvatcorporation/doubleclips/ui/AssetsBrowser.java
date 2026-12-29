package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.drive.AssetKind;
import com.vanvatcorporation.doubleclips.drive.AssetsClient;
import com.vanvatcorporation.doubleclips.drive.BlockedAuthors;
import com.vanvatcorporation.doubleclips.drive.CommunityAsset;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The community assets, live from the server (iOS: AssetsView): kind chips, Newest / Most downloaded, a grid that pages in as
 * you scroll. Used by the main window's Assets tab and by the editor's Assets window (which passes a {@link AssetTarget}).
 * Browsing needs no sign-in. Assets of people the user hid are left out. A card opens {@link AssetDetailWindow}.
 */
public final class AssetsBrowser extends VBox {

    private final AssetTarget target;
    private final double cardWidth;
    /** Only this person's assets, or null for everyone's. */
    private final String owner;

    private final FlowPane grid = new FlowPane();
    private final Label statusLabel = new Label();
    private final VBox content = new VBox();
    private final ScrollPane scroll = new ScrollPane();

    private final List<CommunityAsset> items = new ArrayList<>();
    private final Map<String, Node> cards = new HashMap<>();

    /** What the grid lists: the whole catalog, or just what I hearted / bookmarked (needs an account). */
    public static final int MODE_ALL = 0, MODE_HEARTED = 1, MODE_BOOKMARKED = 2;
    private int mode = MODE_ALL;
    private final Map<Integer, ToggleButton> modeChips = new HashMap<>();
    private final Map<AssetKind, ToggleButton> kindChips = new HashMap<>();   // null = "All"
    private ComboBox<String> sortBoxRef;

    private AssetKind kind;                       // null = every kind
    private String sort = AssetsClient.SORT_NEW;
    private String query;
    private String cursor;
    private boolean hasMore = true, loading, failed;
    private String errorText;
    /** Bumped at every restart: the answer of an older request is dropped. */
    private int generation;

    private final Runnable blockedListener = () -> Platform.runLater(this::redraw);
    private Runnable onPageLoaded;

    /**
     * @param target    where media and fonts go (the editor's project), or null in the main window
     * @param cardWidth 220 for the tab, about 150 for the editor's narrower window
     */
    public AssetsBrowser(AssetTarget target, double cardWidth) {
        this(target, cardWidth, "");
    }

    /** One person's assets (their page): no chips, no sorting, newest first. */
    public static AssetsBrowser of(String owner, double cardWidth) { return new AssetsBrowser(null, cardWidth, "", owner); }

    /** @param initialQuery the search words the first page is for (the search window's results), "" = everything */
    public AssetsBrowser(AssetTarget target, double cardWidth, String initialQuery) { this(target, cardWidth, initialQuery, null); }

    private AssetsBrowser(AssetTarget target, double cardWidth, String initialQuery, String owner) {
        this.owner = owner;
        this.target = target;
        this.cardWidth = cardWidth;
        this.query = initialQuery == null ? "" : initialQuery.trim();
        setSpacing(12);

        if (owner == null) getChildren().add(buildToolbar());
        getChildren().add(buildGrid());
        VBox.setVgrow(scroll, Priority.ALWAYS);

        // People hidden in a detail window leave the list; listened to only while on screen.
        sceneProperty().addListener((o, was, scene) -> {
            if (scene != null) {
                BlockedAuthors.addListener(blockedListener);
                redraw();
            } else {
                BlockedAuthors.removeListener(blockedListener);
            }
        });

        start();
    }

    // ---- the controls ------------------------------------------------------------------------------------

    private Node buildToolbar() {
        FlowPane chips = new FlowPane(6, 6);
        ToggleGroup group = new ToggleGroup();
        ToggleButton all = chip(I18n.t("All"), null, MODE_ALL, group, true);
        kindChips.put(null, all);
        chips.getChildren().add(all);
        // My lists sit next to the kinds, so they are one click away in the editor's window too
        ToggleButton liked = chip(I18n.t("Liked"), null, MODE_HEARTED, group, false);
        ToggleButton saved = chip(I18n.t("Saved"), null, MODE_BOOKMARKED, group, false);
        modeChips.put(MODE_HEARTED, liked);
        modeChips.put(MODE_BOOKMARKED, saved);
        chips.getChildren().addAll(liked, saved);
        for (AssetKind k : AssetKind.values()) {
            if (k == AssetKind.SCRIPT && !com.vanvatcorporation.doubleclips.Formulas.enabled) continue;   // scripts are hidden while Advanced editing is off
            ToggleButton one = chip(I18n.t(k.chipTitle), k, MODE_ALL, group, false);
            kindChips.put(k, one);
            chips.getChildren().add(one);
        }
        // Collections are ordinary assets (their own kind chip, and mixed into All). This button only manages MY collections: make, edit, liked, saved.
        Button packs = new Button(I18n.t("My collections"));
        packs.getStyleClass().add("app-button");
        packs.setOnAction(e -> PacksWindow.show(target, packs.getScene() == null ? null : packs.getScene().getWindow()));
        chips.getChildren().add(packs);
        // one chip is always on: pressing the selected one again keeps it
        group.selectedToggleProperty().addListener((o, was, now) -> { if (now == null && was != null) group.selectToggle(was); });
        HBox.setHgrow(chips, Priority.ALWAYS);

        ComboBox<String> sortBox = new ComboBox<>();
        sortBoxRef = sortBox;
        sortBox.getItems().addAll(I18n.t("Newest"), I18n.t("Most downloaded"));
        sortBox.getSelectionModel().select(0);
        sortBox.setOnAction(e -> {
            sort = sortBox.getSelectionModel().getSelectedIndex() == 1 ? AssetsClient.SORT_POPULAR : AssetsClient.SORT_NEW;
            start();
        });

        Button refresh = new Button(I18n.t("Refresh"), new FontIcon(MaterialDesignR.REFRESH));
        refresh.getStyleClass().add("button-transparent");
        refresh.setOnAction(e -> start());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox controls = new HBox(8, sortBox, spacer, refresh);
        controls.setAlignment(Pos.CENTER_LEFT);

        return new VBox(8, chips, controls);
    }

    private ToggleButton chip(String text, AssetKind chipKind, int chipMode, ToggleGroup group, boolean selected) {
        ToggleButton b = new ToggleButton(text);
        b.setToggleGroup(group);
        b.setSelected(selected);
        b.setOnAction(e -> pick(chipKind, chipMode));
        return b;
    }

    private void pick(AssetKind chipKind, int chipMode) {
        if (kind == chipKind && mode == chipMode) return;
        kind = chipKind;
        mode = chipMode;
        if (sortBoxRef != null) { sortBoxRef.setVisible(mode == MODE_ALL); sortBoxRef.setManaged(mode == MODE_ALL); }
        start();
    }

    /** Opens on one kind, null = all of them (the editor's tabs each open their own). */
    public void showKind(AssetKind wanted) {
        ToggleButton chip = kindChips.get(wanted);
        if (chip == null) return;
        chip.setSelected(true);
        pick(wanted, MODE_ALL);
    }

    /** Opens on my hearted / bookmarked assets (the Profile rows). */
    public void showMode(int wanted) {
        ToggleButton chip = modeChips.get(wanted);
        if (chip == null) return;
        chip.setSelected(true);
        pick(null, wanted);
    }

    private Node buildGrid() {
        grid.setHgap(16);
        grid.setVgap(16);
        grid.setPadding(new Insets(6, 0, 16, 0));

        statusLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 14px;");
        statusLabel.setWrapText(true);
        statusLabel.setManaged(false);
        statusLabel.setVisible(false);

        content.setSpacing(8);
        content.setPadding(new Insets(0, 0, 40, 0));
        content.setAlignment(Pos.TOP_CENTER);
        content.getChildren().addAll(grid, statusLabel);

        scroll.setContent(content);
        scroll.setFitToWidth(true);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent; -fx-border-color: transparent;");

        // Infinite scroll: near the bottom, or the window is taller than what has loaded so far.
        scroll.vvalueProperty().addListener((o, a, b) -> { failed = false; maybeLoadMore(); });
        scroll.viewportBoundsProperty().addListener((o, a, b) -> Platform.runLater(this::maybeLoadMore));
        content.heightProperty().addListener((o, a, b) -> Platform.runLater(this::maybeLoadMore));
        return scroll;
    }

    // ---- loading -----------------------------------------------------------------------------------------

    /** Search words (matched on title, tags and description); "" = everything. The same words again reload the list. */
    public void setQuery(String text) {
        query = text == null ? "" : text.trim();
        start();
    }

    /** Runs (on the FX thread) after each page arrives: the tab's search bar takes its fallback hot terms from the first titles. */
    public void setOnPageLoaded(Runnable r) { onPageLoaded = r; }

    /** The titles of the first {@code max} assets shown (hidden people left out). */
    public List<String> titles(int max) {
        List<String> out = new ArrayList<>();
        for (CommunityAsset a : items) {
            if (out.size() >= max) break;
            if (!BlockedAuthors.contains(a.ownerName)) out.add(a.title);
        }
        return out;
    }

    /** Starts over from the first page (a new filter, sort or search, or the Refresh button). */
    public void start() {
        generation++;
        items.clear();
        cards.clear();
        grid.getChildren().clear();
        cursor = null;
        hasMore = true;
        loading = false;
        failed = false;
        errorText = null;
        updateStatus();
        loadNext();
    }

    private void loadNext() {
        if (loading || !hasMore) return;
        loading = true;
        failed = false;
        updateStatus();
        final int gen = generation;
        final AssetKind askedKind = kind;
        final int askedMode = mode;
        final String askedQuery = query, askedSort = sort, askedCursor = cursor;
        if (askedMode != MODE_ALL && !DoubleClipsDrive.hasSession()) {
            // my lists need an account
            loading = false;
            hasMore = false;
            errorText = I18n.t("Sign in to see your liked and saved assets.");
            updateStatus();
            return;
        }
        Thread t = new Thread(() -> {
            try {
                AssetsClient.Page page = owner != null ? ownersPage(askedCursor) : askedMode == MODE_HEARTED ? DoubleClipsDrive.assets.hearted(askedCursor)
                        : askedMode == MODE_BOOKMARKED ? DoubleClipsDrive.assets.bookmarked(askedCursor)
                        : DoubleClipsDrive.assets.list(askedKind, askedQuery, askedSort, askedCursor);
                Platform.runLater(() -> onPage(gen, page));
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> onError(gen, message));
            }
        }, "assets-list");
        t.setDaemon(true);
        t.start();
    }

    /** An older server ignores the owner filter: look through a few of its pages for this person's assets, then stop. */
    private AssetsClient.Page ownersPage(String from) throws IOException {
        for (int i = 0; i < 5; i++) {
            AssetsClient.Page page = DoubleClipsDrive.assets.listBy(owner, from);
            List<CommunityAsset> theirs = new ArrayList<>();
            for (CommunityAsset a : page.items) if (owner.equalsIgnoreCase(a.ownerName)) theirs.add(a);
            if (!theirs.isEmpty() || page.next == null) return new AssetsClient.Page(theirs, page.next);
            from = page.next;
        }
        return new AssetsClient.Page(new ArrayList<>(), null);
    }

    private void onPage(int gen, AssetsClient.Page page) {
        if (gen != generation) return;           // a newer list was started meanwhile
        loading = false;
        for (CommunityAsset a : page.items) {
            if (!cards.containsKey(a.id)) items.add(a);
            cards.putIfAbsent(a.id, null);        // placeholder: the card is built when first shown
        }
        cursor = page.next;
        hasMore = page.next != null && !page.items.isEmpty();   // an empty page never asks for another
        redraw();
        if (onPageLoaded != null) onPageLoaded.run();
        Platform.runLater(this::maybeLoadMore);
    }

    private void onError(int gen, String message) {
        if (gen != generation) return;
        loading = false;
        failed = true;
        errorText = I18n.f("%s - scroll or press refresh to try again", message);
        updateStatus();
    }

    private void maybeLoadMore() {
        if (!hasMore || loading || failed) return;
        double view = scroll.getViewportBounds().getHeight();
        double total = content.getHeight();
        if (view <= 0) return;                    // not laid out yet
        if (total <= view + 1 || scroll.getVvalue() >= 0.85) loadNext();
    }

    // ---- drawing -----------------------------------------------------------------------------------------

    /** The grid from the loaded items, minus those of hidden people. Cards are built once and reused. */
    private void redraw() {
        List<Node> shown = new ArrayList<>();
        for (CommunityAsset a : items) {
            if (BlockedAuthors.contains(a.ownerName)) continue;
            Node card = cards.get(a.id);
            if (card == null) {
                card = createCard(a);
                cards.put(a.id, card);
            }
            shown.add(card);
        }
        grid.getChildren().setAll(shown);
        updateStatus();
    }

    private void updateStatus() {
        String text = null;
        if (errorText != null) text = errorText;
        else if (owner != null && BlockedAuthors.contains(owner)) text = I18n.t("You hid this person's assets. Settings > Hidden content shows them again.");
        else if (loading && grid.getChildren().isEmpty()) text = I18n.t("Loading\u2026");
        else if (loading) text = I18n.t("Loading more\u2026");
        else if (grid.getChildren().isEmpty() && !hasMore) {
            text = mode == MODE_HEARTED ? I18n.t("You have not liked any asset yet.") : mode == MODE_BOOKMARKED ? I18n.t("You have not saved any asset yet.")
                    : query.isEmpty() ? I18n.t("No assets yet") : I18n.t("No assets found");
        }
        statusLabel.setText(text == null ? "" : text);
        statusLabel.setManaged(text != null);
        statusLabel.setVisible(text != null);
    }

    /** The "project-card" style pads 16 px and draws a 1 px border on each side: the content inside is this much narrower than the card. */
    private static final double CARD_CHROME = 34;

    /** The part of a w x h picture that fills a box of this width / height ratio, centred. */
    static Rectangle2D coverViewport(double w, double h, double boxRatio) {
        if (w / h > boxRatio) {
            double vw = h * boxRatio;
            return new Rectangle2D((w - vw) / 2, 0, vw, h);
        }
        double vh = w / boxRatio;
        return new Rectangle2D(0, (h - vh) / 2, w, vh);
    }

    private Node createCard(CommunityAsset a) {
        // cardWidth is the width of the CONTENT (picture and texts); the card around it is wider by the style's padding and border,
        // so the picture fills the card exactly instead of sticking out of it.
        final double inner = cardWidth;
        final double outer = cardWidth + CARD_CHROME;
        VBox card = new VBox(8);
        card.getStyleClass().add("project-card");
        card.setPrefWidth(outer);
        card.setMinWidth(outer);
        card.setMaxWidth(outer);
        card.setCursor(Cursor.HAND);

        final double thumbHeight = Math.round(inner * 0.62);
        StackPane thumb = new StackPane();
        thumb.getStyleClass().add("project-thumbnail");
        thumb.setPrefSize(inner, thumbHeight);
        thumb.setMinSize(inner, thumbHeight);
        thumb.setMaxSize(inner, thumbHeight);
        Rectangle round = new Rectangle(inner, thumbHeight);      // nothing drawn inside leaves the rounded box
        round.setArcWidth(20);
        round.setArcHeight(20);
        thumb.setClip(round);
        FontIcon placeholder = new FontIcon(AssetUi.icon(a.kind));
        placeholder.setIconSize(30);
        thumb.getChildren().add(placeholder);
        if (a.previewUrl != null) {
            // The poster's small JPEG: browsing never touches the poster's file or allowance. Background loading keeps the grid responsive.
            Image image = new Image(a.previewUrl, inner, 0, true, true, true);
            ImageView view = new ImageView(image);
            view.setPreserveRatio(false);
            view.setFitWidth(inner);
            view.setFitHeight(thumbHeight);
            view.setVisible(false);
            // filled and cropped to the box (a tall phone video no longer sits in the middle of dark bars), like the iOS card
            Runnable decide = () -> {
                boolean ready = image.getProgress() >= 1.0 && !image.isError() && image.getWidth() > 0 && image.getHeight() > 0;
                if (ready) view.setViewport(coverViewport(image.getWidth(), image.getHeight(), inner / thumbHeight));
                view.setVisible(ready);
            };
            image.progressProperty().addListener((o, was, now) -> decide.run());
            image.errorProperty().addListener((o, was, now) -> decide.run());
            decide.run();
            thumb.getChildren().add(view);
        }

        Label title = new Label(a.title);
        title.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");
        title.setWrapText(true);
        title.setMaxWidth(inner);
        title.setMaxHeight(40);
        Label owner = new Label(a.ownerName == null ? "" : "@" + a.ownerName);
        owner.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted;");
        FontIcon kindIcon = new FontIcon(AssetUi.icon(a.kind));
        String middle = a.kind == AssetKind.COLLECTION ? " \u00b7 " + I18n.f("%d assets", a.itemCount)
                : (a.kind.isFolder() ? "" : " \u00b7 " + AssetUi.size(a.size));
        Label meta = new Label(I18n.t(a.kind.singular) + middle + " \u00b7 \u2193 " + AssetUi.count(a.downloads));
        meta.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted;");
        HBox metaRow = new HBox(6, kindIcon, meta);
        metaRow.setAlignment(Pos.CENTER_LEFT);

        card.getChildren().addAll(thumb, new VBox(3, title, owner, metaRow));
        card.setOnMouseClicked(e -> {
            Window owningWindow = getScene() == null ? null : getScene().getWindow();
            if (a.kind == AssetKind.COLLECTION) { openCollection(a, owningWindow); return; }
            AssetDetailWindow.show(a, target, owningWindow);
        });
        return card;
    }

    /** A collection card opens the pack window; the full card (items) comes from the server first. */
    private void openCollection(CommunityAsset a, Window owner) {
        Thread t = new Thread(() -> {
            try {
                com.vanvatcorporation.doubleclips.drive.CommunityPack pack = DoubleClipsDrive.assets.pack(a.id);
                Platform.runLater(() -> PacksWindow.showPack(pack, target, owner));
            } catch (Exception e) {
                Platform.runLater(() -> new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR, String.valueOf(e.getMessage())).show());
            }
        }, "open-collection");
        t.setDaemon(true);
        t.start();
    }
}
