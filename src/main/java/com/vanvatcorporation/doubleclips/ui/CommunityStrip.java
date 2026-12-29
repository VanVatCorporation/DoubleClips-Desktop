package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.drive.AssetKind;
import com.vanvatcorporation.doubleclips.drive.AssetsClient;
import com.vanvatcorporation.doubleclips.drive.BlockedAuthors;
import com.vanvatcorporation.doubleclips.drive.CommunityAsset;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * One kind of community asset inside a tab of the editor's library (Audio: a list, Stickers: a grid of pictures). It loads a page at a
 * time with a "Load more" button, since the tab around it already scrolls. A click opens the asset's window, which plays it and adds it
 * to the project. Kept while the editor is open: another tab and back asks the server for nothing.
 */
final class CommunityStrip extends VBox {
    private final AssetKind kind;
    /** Words every search has ("sticker"), or "". */
    private final String always;
    private final boolean pictures;
    private final String emptyText;
    private final Supplier<AssetTarget> target;

    private final FlowPane grid = new FlowPane(6, 6);
    private final VBox list = new VBox(4);
    private final Label status = new Label();
    private final Button more = new Button();
    private final PauseTransition typing = new PauseTransition(Duration.millis(350));

    private final Map<String, CommunityAsset> items = new LinkedHashMap<>();
    private String query;           // null = nothing asked yet
    private String cursor;
    private int generation;

    CommunityStrip(AssetKind kind, String always, boolean pictures, String emptyText, Supplier<AssetTarget> target) {
        super(6);
        this.kind = kind;
        this.always = always;
        this.pictures = pictures;
        this.emptyText = emptyText;
        this.target = target;
        grid.prefWrapLengthProperty().bind(widthProperty());
        status.getStyleClass().add("library-hint");
        status.setWrapText(true);
        more.getStyleClass().add("studio-soft-button");
        more.setOnAction(e -> load());
        getChildren().addAll(pictures ? grid : list, status, more);
        show(null, false);
    }

    /** What the tab's search field says; the server is asked once typing pauses. */
    void setQuery(String text) {
        String wanted = text == null ? "" : text.trim();
        if (wanted.equals(query)) return;
        boolean first = query == null;
        query = wanted;
        generation++;               // an answer to the old words is dropped
        items.clear();
        cursor = null;
        redraw();
        show(I18n.t("Loading\u2026"), false);
        typing.stop();
        typing.setOnFinished(e -> load());
        if (first) load(); else typing.playFromStart();
    }

    private void load() {
        final int asked = generation;
        final String words = (always + " " + query).trim(), from = cursor;
        show(I18n.t("Loading\u2026"), false);
        Thread t = new Thread(() -> {
            try {
                AssetsClient.Page page = DoubleClipsDrive.assets.list(kind, words, AssetsClient.SORT_POPULAR, from);
                Platform.runLater(() -> {
                    if (asked != generation) return;
                    for (CommunityAsset a : page.items) if (!BlockedAuthors.contains(a.ownerName)) items.putIfAbsent(a.id, a);
                    cursor = page.next;
                    boolean hasMore = page.next != null && !page.items.isEmpty();
                    redraw();
                    more.setText(I18n.t("Load more"));
                    show(!items.isEmpty() || hasMore ? null : query.isEmpty() ? emptyText : I18n.t("Nothing found"), hasMore);
                });
            } catch (IOException | RuntimeException e) {
                String message = DriveError.describe(e);
                Platform.runLater(() -> {
                    if (asked != generation) return;
                    more.setText(I18n.t("Try again"));
                    show(message, true);
                });
            }
        }, "library-community");
        t.setDaemon(true);
        t.start();
    }

    private void show(String text, boolean button) {
        status.setText(text == null ? "" : text);
        status.setVisible(text != null);
        status.setManaged(text != null);
        more.setVisible(button);
        more.setManaged(button);
    }

    private void redraw() {
        var shown = pictures ? grid.getChildren() : list.getChildren();
        shown.clear();
        for (CommunityAsset a : items.values()) {
            Node node = pictures ? picture(a) : row(a);
            node.setOnMouseClicked(e -> AssetDetailWindow.show(a, target.get(), getScene() == null ? null : getScene().getWindow()));
            shown.add(node);
        }
    }

    private Node row(CommunityAsset a) {
        StackPane cover = new StackPane(new FontIcon(AssetUi.icon(a.kind)));
        cover.getStyleClass().add("library-row-cover");
        addPreview(cover, a, 36, 36);
        Label title = new Label(a.title);
        title.getStyleClass().add("media-tile-name");
        Label meta = new Label((a.ownerName == null ? "" : "@" + a.ownerName + " \u00b7 ") + AssetUi.size(a.size));
        meta.getStyleClass().add("media-tile-meta");
        VBox texts = new VBox(1, title, meta);
        texts.setAlignment(Pos.CENTER_LEFT);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);
        HBox row = new HBox(8, cover, texts, new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignD.DOWNLOAD_OUTLINE));
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("library-row");
        return row;
    }

    private Node picture(CommunityAsset a) {
        StackPane tile = new StackPane(new FontIcon(AssetUi.icon(a.kind)));
        tile.getStyleClass().add("sticker-tile");
        addPreview(tile, a, 60, 60);
        javafx.scene.control.Tooltip.install(tile, new javafx.scene.control.Tooltip(a.title + (a.ownerName == null ? "" : "  @" + a.ownerName)));
        return tile;
    }

    private static void addPreview(StackPane box, CommunityAsset a, double w, double h) {
        if (a.previewUrl == null) return;
        Image image = new Image(a.previewUrl, w * 2, h * 2, true, true, true);
        ImageView view = new ImageView(image);
        view.setFitWidth(w);
        view.setFitHeight(h);
        view.setPreserveRatio(true);
        // the icon stays until there is a picture
        image.progressProperty().addListener((o, was, now) -> {
            if (now.doubleValue() >= 1 && !image.isError()) box.getChildren().setAll(view);
        });
    }
}
