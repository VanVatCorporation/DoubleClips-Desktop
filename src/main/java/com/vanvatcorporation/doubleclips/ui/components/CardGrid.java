package com.vanvatcorporation.doubleclips.ui.components;

import javafx.collections.ListChangeListener;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Cards in as many equal columns as fit, always filling the width (a FlowPane leaves a gap at the right). New cards rise in one after
 * another; cards that change places, because the list was sorted or filtered or a column was added, slide there.
 */
public class CardGrid extends Pane {

    private static final String PLACE = "card-grid-place";
    /** Later cards of a page come in together: a long page must not trickle in. */
    private static final int STAGGERED = 12;

    private record Place(int index, int columns, double x, double y) { }

    private final double minCard;
    private final double gap;

    public CardGrid(double minCard, double gap) {
        this.minCard = minCard;
        this.gap = gap;
        // a card that left and comes back (a search was cleared) is new again
        getChildren().addListener((ListChangeListener<Node>) c -> {
            Set<Node> here = Collections.newSetFromMap(new IdentityHashMap<>());
            here.addAll(getChildren());
            while (c.next()) for (Node gone : c.getRemoved()) if (!here.contains(gone)) { gone.getProperties().remove(PLACE); Motion.settle(gone); }
        });
    }

    /** {@code fresh} is the same card drawn again: it stands where the old one stood instead of coming in. */
    public static void takePlace(Node old, Node fresh) {
        Object place = old.getProperties().get(PLACE);
        if (place != null) fresh.getProperties().put(PLACE, place);
    }

    /** Grey cards while the first page is on its way. */
    public void showPlaceholders(int count, double pictureHeight) {
        if (hasPlaceholders()) return;
        getChildren().clear();
        for (int i = 0; i < count; i++) {
            StackPane picture = block("skeleton-picture", pictureHeight, Double.MAX_VALUE);
            VBox card = new VBox(10, picture, block("skeleton-line", 13, 150), block("skeleton-line", 11, 90));
            card.getStyleClass().addAll("home-card", "skeleton-card");
            card.setMouseTransparent(true);
            Motion.pulse(picture);
            getChildren().add(card);
        }
    }

    public boolean hasPlaceholders() {
        return !getChildren().isEmpty() && getChildren().get(0).getStyleClass().contains("skeleton-card");
    }

    public void removePlaceholders() { if (hasPlaceholders()) getChildren().clear(); }

    private static StackPane block(String style, double height, double maxWidth) {
        StackPane b = new StackPane();
        b.getStyleClass().add(style);
        b.setMinHeight(height);
        b.setPrefHeight(height);
        b.setMaxWidth(maxWidth);
        return b;
    }

    // ---- layout

    @Override public Orientation getContentBias() { return Orientation.HORIZONTAL; }

    private double inner(double width) { return Math.max(1, width - snappedLeftInset() - snappedRightInset()); }

    private int columns(double inner) { return Math.max(1, (int) ((inner + gap) / (minCard + gap))); }

    private double cardWidth(double inner, int columns) { return Math.max(1, Math.floor((inner - gap * (columns - 1)) / columns)); }

    @Override protected double computeMinWidth(double height) { return snappedLeftInset() + minCard + snappedRightInset(); }

    @Override protected double computePrefWidth(double height) { return snappedLeftInset() + 3 * minCard + 2 * gap + snappedRightInset(); }

    @Override protected double computeMinHeight(double width) { return computePrefHeight(width); }

    @Override protected double computePrefHeight(double width) {
        double inner = inner(width < 0 ? prefWidth(-1) : width);
        int columns = columns(inner);
        double card = cardWidth(inner, columns), total = 0;
        List<Node> cards = getManagedChildren();
        for (int i = 0; i < cards.size(); i += columns) total += rowHeight(cards, i, columns, card) + (i > 0 ? gap : 0);
        return snappedTopInset() + total + snappedBottomInset();
    }

    private static double rowHeight(List<Node> cards, int from, int columns, double card) {
        double h = 0;
        for (int i = from; i < Math.min(cards.size(), from + columns); i++) h = Math.max(h, Math.ceil(cards.get(i).prefHeight(card)));
        return h;
    }

    @Override protected void layoutChildren() {
        double inner = inner(getWidth());
        int columns = columns(inner), fresh = 0;
        double card = cardWidth(inner, columns), y = snappedTopInset();
        List<Node> cards = getManagedChildren();
        for (int row = 0; row < cards.size(); row += columns) {
            double height = rowHeight(cards, row, columns, card);
            for (int i = row; i < Math.min(cards.size(), row + columns); i++) {
                Node node = cards.get(i);
                double x = snappedLeftInset() + (i - row) * (card + gap);
                Place was = (Place) node.getProperties().put(PLACE, new Place(i, columns, x, y));
                node.resizeRelocate(x, y, card, height);
                if (was == null) {
                    Motion.enter(node, 14, Duration.millis(28 * Math.min(fresh++, STAGGERED)));
                } else if (was.index != i || was.columns != columns) {
                    Motion.slideFrom(node, was.x + node.getTranslateX() - x, was.y + node.getTranslateY() - y);
                }
            }
            y += height + gap;
        }
    }
}
