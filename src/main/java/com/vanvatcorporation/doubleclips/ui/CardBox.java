package com.vanvatcorporation.doubleclips.ui;

import javafx.scene.layout.VBox;

/**
 * One of the editor's cards (left, preview, right, timeline). The soft shadow of a card is drawn as backgrounds larger than the card
 * (editor-studio.css), and JavaFX counts every background as part of a Region: the shadow took the mouse from the resize strips and
 * the grips beside the card. A card is hit inside its own box only.
 */
final class CardBox extends VBox {
    CardBox() {
        setPickOnBounds(false);     // so that contains() decides, not the bounds (they include the shadow)
    }

    @Override
    public boolean contains(double x, double y) {
        return x >= 0 && y >= 0 && x < getWidth() && y < getHeight();
    }
}
