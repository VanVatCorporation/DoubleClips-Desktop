package com.vanvatcorporation.doubleclips.ui;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.auth.TemplateFeedSource;
import com.vanvatcorporation.doubleclips.auth.TemplatePager;
import com.vanvatcorporation.doubleclips.auth.TemplateRepository;
import com.vanvatcorporation.doubleclips.auth.HiddenTemplates;
import com.vanvatcorporation.doubleclips.data.TemplateData;
import com.vanvatcorporation.doubleclips.ui.components.CardGrid;
import com.vanvatcorporation.doubleclips.ui.components.CoverPicture;
import com.vanvatcorporation.doubleclips.ui.overlays.TemplatePreviewOverlay;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignH;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The grid of template cards, shared by the Templates tab and the Profile Liked / Saved lists.
 * Pages in as you scroll (and while the window is taller than what has loaded), shows the newest numbers from
 * {@link TemplateRepository} on every card, and opens a card in the preview overlay.
 */
public class TemplateGridView extends ScrollPane {

    public interface Keep {
        boolean keep(TemplateData data);
    }

    private final CardGrid grid = new CardGrid(214, 18);
    private final Label statusLabel = new Label();
    private final VBox content = new VBox();
    private final TemplatePager pager;
    private final Keep keep;
    private final String emptyText;
    private Runnable onPreviewClosed = () -> { };
    /** The creator whose page this list is on, with the pane its previews open in; null = the main window. */
    private String creator;
    private StackPane previewHost;

    private final List<TemplateData> items = new ArrayList<>();
    private final Map<String, Node> cards = new HashMap<>();
    private final Map<String, Runnable> refreshers = new HashMap<>();
    private boolean loading;
    private String errorText;

    private final Consumer<String> stateListener = id -> {
        Runnable r = refreshers.get(id.toLowerCase());
        if (r != null) r.run();
    };

    /**
     * @param keep      null = show everything; otherwise a card whose template no longer matches (unliked in the preview)
     *                  leaves the list when the preview closes
     * @param emptyText what to say when the list is empty (null = nothing)
     */
    public TemplateGridView(Keep keep, String emptyText) {
        this.keep = keep;
        this.emptyText = emptyText;

        grid.setPadding(new Insets(4, 2, 20, 2));

        statusLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 14px;");
        statusLabel.setManaged(false);
        statusLabel.setVisible(false);

        content.setSpacing(8);
        content.setPadding(new Insets(0, 0, 60, 0));
        content.getChildren().addAll(grid, statusLabel);
        content.setAlignment(Pos.TOP_CENTER);

        setContent(content);
        setFitToWidth(true);
        setStyle("-fx-background-color: transparent; -fx-background: transparent; -fx-border-color: transparent;");

        pager = new TemplatePager(new TemplatePager.Listener() {
            @Override public void onReset() {
                items.clear();
                grid.getChildren().clear();
                cards.clear();
                refreshers.clear();
                errorText = null;
                updateStatus();
            }
            @Override public void onPage(List<TemplateData> fresh, boolean hasMore) {
                grid.removePlaceholders();
                for (TemplateData d : fresh) {
                    if (isHidden(d)) continue;
                    items.add(d);
                    Node card = createCard(d);
                    cards.put(d.getTemplateId().toLowerCase(), card);
                    grid.getChildren().add(card);
                }
                updateStatus();
                Platform.runLater(TemplateGridView.this::maybeLoadMore);
                onPageLoaded.run();
            }
            @Override public void onLoading(boolean isLoading) {
                loading = isLoading;
                updateStatus();
            }
            @Override public void onError(String message) {
                errorText = I18n.f("%s - scroll or press refresh to try again", message);
                updateStatus();
            }
        });

        // Infinite scroll: near the bottom, or the window is taller than what has loaded so far.
        vvalueProperty().addListener((o, a, b) -> maybeLoadMore());
        viewportBoundsProperty().addListener((o, a, b) -> Platform.runLater(this::maybeLoadMore));
        content.heightProperty().addListener((o, a, b) -> Platform.runLater(this::maybeLoadMore));

        // Listen for number changes only while on screen.
        sceneProperty().addListener((o, was, scene) -> {
            if (scene != null) {
                TemplateRepository.getInstance().addStateListener(stateListener);
                for (Runnable r : new ArrayList<>(refreshers.values())) r.run();   // a preview may have changed things while away
            } else {
                TemplateRepository.getInstance().removeStateListener(stateListener);
            }
        });
    }

    public TemplateFeedSource getSource() { return pager.getSource(); }

    /** Starts over: a new feed session, a new search, or the Liked / Saved list. */
    public void start(TemplateFeedSource source) {
        errorText = null;
        pager.start(source);
    }

    private Runnable onPageLoaded = () -> { };

    /** Called after each page of cards was added (the search bar's ticker uses the first titles when the server has no hot searches). */
    public void setOnPageLoaded(Runnable r) { this.onPageLoaded = r == null ? () -> { } : r; }

    /** The titles of the first {@code max} templates on the list. */
    public List<String> titles(int max) {
        List<String> out = new ArrayList<>();
        for (TemplateData d : items) {
            if (out.size() >= max) break;
            String title = d.getTemplateTitle();
            if (title != null && !title.trim().isEmpty()) out.add(title.trim());
        }
        return out;
    }

    /** On a creator's page: previews open in that window, and their creator button leads back to the page. */
    public void setCreatorPage(String username, StackPane host) { creator = username; previewHost = host; }

    public void setOnPreviewClosed(Runnable r) { this.onPreviewClosed = r == null ? () -> { } : r; }

    /**
     * Templates the user hid stay out of the discovery lists (the Templates tab and the template search: {@code keep} == null).
     * The Liked / Saved lists ({@code keep} set) are the user's own picks and show them anyway.
     */
    private boolean isHidden(TemplateData d) {
        return keep == null && HiddenTemplates.contains(d.getTemplateId());
    }

    /**
     * Drops the cards that no longer belong: a template unliked in the preview leaves the Liked list, one that was just hidden
     * leaves the Templates tab.
     */
    public void prune() {
        TemplateRepository repo = TemplateRepository.getInstance();
        boolean changed = false;
        for (Iterator<TemplateData> it = items.iterator(); it.hasNext(); ) {
            TemplateData d = it.next();
            if (keep != null) repo.applyCached(d);
            if (isHidden(d) || (keep != null && !keep.keep(d))) {
                String k = d.getTemplateId().toLowerCase();
                Node card = cards.remove(k);
                if (card != null) grid.getChildren().remove(card);
                refreshers.remove(k);
                it.remove();
                changed = true;
            }
        }
        if (changed) updateStatus();
    }

    private void maybeLoadMore() {
        if (!pager.hasMore() || pager.isLoading()) return;
        double view = getViewportBounds().getHeight();
        double total = content.getHeight();
        if (view <= 0) return;                                  // not laid out yet
        if (total <= view + 1 || getVvalue() >= 0.85) pager.loadNext();
    }

    private void updateStatus() {
        if (loading && items.isEmpty() && errorText == null) grid.showPlaceholders(8, 260);
        else if (items.isEmpty()) grid.removePlaceholders();
        String text = null;
        if (errorText != null) text = errorText;
        else if (loading && items.isEmpty()) text = null;     // the grey cards say so
        else if (loading) text = I18n.t("Loading more\u2026");
        else if (items.isEmpty() && !pager.hasMore() && emptyText != null) text = emptyText;
        statusLabel.setText(text == null ? "" : text);
        statusLabel.setManaged(text != null);
        statusLabel.setVisible(text != null);
    }

    // ---- one card ---------------------------------------------------------------------------------------------------

    private Node createCard(TemplateData data) {
        VBox card = new VBox(10);
        card.getStyleClass().add("home-card");
        card.setCursor(javafx.scene.Cursor.HAND);

        CoverPicture picture = new CoverPicture(1.38, 12, new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignM.MOVIE_OPEN_OUTLINE));
        if (data.getTemplateSnapshotLink() != null) {
            // twice the card's width, for sharp screens; background loading keeps the grid responsive while a page arrives
            picture.setPicture(new Image(data.getTemplateSnapshotLink(), 480, 0, true, true, true));
        }

        Label titleLabel = new Label(data.getTemplateTitle());
        titleLabel.getStyleClass().add("card-title");
        Label authorLabel = new Label("@" + data.getTemplateAuthor());
        authorLabel.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted;");

        // views / uses / likes, live
        FontIcon heart = new FontIcon(MaterialDesignH.HEART_OUTLINE);
        Label heartCount = new Label();
        heartCount.setStyle("-fx-font-size: 12px;");
        Label stats = new Label();
        stats.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted;");
        HBox statsRow = new HBox(10, heart, heartCount, stats);
        statsRow.setAlignment(Pos.CENTER_LEFT);

        // the author leads to their page; on that page itself it is a part of the card like the rest
        AvatarCircle face = new AvatarCircle(10, false);
        face.setPerson(data.getTemplateAuthor());
        HBox authorRow = new HBox(6, face, authorLabel);
        authorRow.setAlignment(Pos.CENTER_LEFT);
        authorRow.setMaxWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        authorRow.setOnMouseClicked(e -> {
            if (creator != null) return;
            e.consume();
            CreatorWindow.open(data.getTemplateAuthor(), getScene() == null ? null : getScene().getWindow());
        });

        VBox info = new VBox(4, titleLabel, authorRow, statsRow);
        info.getStyleClass().add("card-text");
        card.getChildren().addAll(picture, info);

        Runnable refresh = () -> {
            TemplateRepository.getInstance().applyCached(data);
            heart.setIconCode(data.isLiked ? MaterialDesignH.HEART : MaterialDesignH.HEART_OUTLINE);
            if (data.isLiked) heart.setIconColor(javafx.scene.paint.Color.web("#ff3b30"));
            else heart.setIconColor(javafx.scene.paint.Color.GRAY);
            heartCount.setText(String.valueOf(data.getHeartCount()));
            stats.setText(I18n.f("%s views \u00b7 %s uses", data.getViewCount(), data.getUseCount()));
        };
        refresh.run();
        refreshers.put(data.getTemplateId().toLowerCase(), refresh);

        card.setOnMouseClicked(e -> open(data));
        return card;
    }

    private void open(TemplateData data) {
        final TemplatePreviewOverlay[] ref = new TemplatePreviewOverlay[1];
        ref[0] = new TemplatePreviewOverlay(data, v -> {
            if (previewHost != null) previewHost.getChildren().remove(ref[0]); else DoubleClipsDesktop.getInstance().hideOverlay(ref[0]);
            prune();
            onPreviewClosed.run();
        }, creator);
        if (previewHost != null) previewHost.getChildren().add(ref[0]); else DoubleClipsDesktop.getInstance().showOverlay(ref[0]);
    }
}
