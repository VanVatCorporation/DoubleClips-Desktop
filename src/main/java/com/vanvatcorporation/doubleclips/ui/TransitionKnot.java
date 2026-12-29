package com.vanvatcorporation.doubleclips.ui;

import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;

/**
 * The knot on the cut between two touching clips: a small rounded tile with two triangles that meet. Dark = a plain cut, white = the
 * cut has a transition, blue = selected. It sits in the middle of the track, on the cut; a keyframe diamond that would be under it is
 * drawn below it (ClipNode).
 */
final class TransitionKnot extends StackPane {
    static final double SIZE = 26;
    private static final double ROOM = 32, SMALLEST = 0.45;

    private final SVGPath glyph = new SVGPath();
    private double fit = 1, state = 1;

    TransitionKnot() {
        glyph.setContent("M0 0 L4.6 4 L0 8 Z M11 0 L6.4 4 L11 8 Z");
        glyph.setScaleX(1.3);
        glyph.setScaleY(1.3);
        getChildren().add(glyph);
        setMinSize(SIZE, SIZE);
        setPrefSize(SIZE, SIZE);
        setMaxSize(SIZE, SIZE);
        setManaged(false);
        resize(SIZE, SIZE);
        setCursor(javafx.scene.Cursor.HAND);
        setViewOrder(-1);                       // above every clip, whichever of them was added or brought to the front last
        getStyleClass().add("transition-knot");
    }

    /** @param room pixels of the shorter of the two clips: knots of very short clips shrink, so they don't cover each other */
    void place(double cutX, double trackTop, double trackHeight, double room) {
        setLayoutX(cutX - SIZE / 2);
        setLayoutY(trackTop + (trackHeight - SIZE) / 2);
        fit = Math.max(SMALLEST, Math.min(1, room / ROOM));
        scale();
    }

    void look(boolean hasTransition, boolean selected, boolean hover) {
        String fill = selected ? "#007AFF" : hasTransition ? "white" : hover ? "#4A4A52" : "#2C2C32";
        String border = selected ? "white" : hasTransition ? "rgba(0,0,0,0.35)" : "rgba(255,255,255,0.55)";
        setStyle("-fx-background-color: " + border + ", " + fill + "; -fx-background-insets: 0, " + (selected ? 2 : 1)
                + "; -fx-background-radius: 6, 5; -fx-effect: dropshadow(gaussian, rgba(0,0,0,0.45), 4, 0.1, 0, 1);");
        glyph.setFill(selected ? Color.WHITE : hasTransition ? Color.web("#007AFF") : Color.web("white", 0.8));
        state = selected ? 1.15 : hover ? 1.1 : 1;
        scale();
    }

    private void scale() {
        setScaleX(fit * state);
        setScaleY(fit * state);
    }
}
