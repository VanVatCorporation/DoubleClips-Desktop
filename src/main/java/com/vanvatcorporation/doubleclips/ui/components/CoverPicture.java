package com.vanvatcorporation.doubleclips.ui.components;

import javafx.geometry.Orientation;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;

/**
 * A card's picture in a rounded box as wide as the card. The picture fills the box; with {@link #setWhole} it shows whole, over a
 * soft, enlarged copy of itself. Things put on top (a badge, a button) are ordinary children.
 */
public class CoverPicture extends StackPane {

    /** Height for a width of 1. */
    private final double ratio;
    private final ImageView front = new ImageView(), behind = new ImageView();
    private boolean whole;

    public CoverPicture(double ratio, double corner, Node placeholder) {
        this.ratio = ratio;
        getStyleClass().add("card-picture");
        Rectangle round = new Rectangle();
        round.setArcWidth(corner * 2);
        round.setArcHeight(corner * 2);
        round.widthProperty().bind(widthProperty());
        round.heightProperty().bind(heightProperty());
        setClip(round);
        setMinWidth(0);
        front.setManaged(false);
        behind.setManaged(false);
        behind.setOpacity(0.55);
        behind.setSmooth(true);
        if (placeholder != null) getChildren().add(placeholder);
        getChildren().addAll(behind, front);
        front.setVisible(false);
        behind.setVisible(false);
    }

    /** The whole picture, over a tiny copy of it stretched until it is a blur. */
    public CoverPicture setWhole(Image tiny) {
        whole = true;
        behind.setImage(tiny);
        whenReady(tiny, () -> { behind.setVisible(true); requestLayout(); });
        return this;
    }

    public CoverPicture setPicture(Image image) {
        front.setImage(image);
        whenReady(image, () -> {
            front.setVisible(true);
            requestLayout();
            Motion.fadeIn(front);
        });
        return this;
    }

    private static void whenReady(Image image, Runnable show) {
        if (image == null || image.isError()) return;
        if (image.getProgress() >= 1) { if (image.getWidth() > 0) show.run(); return; }
        image.progressProperty().addListener((o, was, now) -> { if (now.doubleValue() >= 1 && !image.isError() && image.getWidth() > 0) show.run(); });
    }

    @Override public Orientation getContentBias() { return Orientation.HORIZONTAL; }
    @Override protected double computePrefHeight(double width) { return Math.round((width < 0 ? 240 : width) * ratio); }
    @Override protected double computeMinHeight(double width) { return computePrefHeight(width); }
    @Override protected double computeMaxHeight(double width) { return computePrefHeight(width); }

    @Override protected void layoutChildren() {
        super.layoutChildren();
        double w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        cover(behind, w, h);
        Image image = front.getImage();
        if (!whole || image == null || image.getWidth() <= 0) { cover(front, w, h); return; }
        double scale = Math.min(w / image.getWidth(), h / image.getHeight());
        double fw = image.getWidth() * scale, fh = image.getHeight() * scale;
        front.setViewport(null);
        front.setFitWidth(fw);
        front.setFitHeight(fh);
        front.relocate((w - fw) / 2, (h - fh) / 2);
    }

    /** The middle of the picture, as much of it as has the shape of the box. */
    private static void cover(ImageView view, double w, double h) {
        Image image = view.getImage();
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) return;
        double iw = image.getWidth(), ih = image.getHeight(), box = w / h;
        double vw = iw / ih > box ? ih * box : iw, vh = iw / ih > box ? ih : iw / box;
        view.setViewport(new Rectangle2D((iw - vw) / 2, (ih - vh) / 2, vw, vh));
        view.setFitWidth(w);
        view.setFitHeight(h);
        view.relocate(0, 0);
    }
}
