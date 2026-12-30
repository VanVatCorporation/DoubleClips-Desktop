package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ui.components.Motion;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Bounds;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.Region;

/** The coloured block behind the picked page in the sidebar. It slides to the next one instead of jumping. */
public final class SidebarMark extends Region {

    private Timeline moving;
    private ToggleButton at;
    private final ChangeListener<Bounds> follow = (o, was, now) -> { if (moving == null) place(now); };

    public SidebarMark(ToggleGroup group) {
        getStyleClass().add("sidebar-mark");
        setManaged(false);
        setMouseTransparent(true);
        group.selectedToggleProperty().addListener((o, was, now) -> { if (now instanceof ToggleButton b) moveTo(b); });
    }

    private void moveTo(ToggleButton button) {
        if (at == button) return;
        boolean first = at == null || getHeight() <= 0;
        if (at != null) at.boundsInParentProperty().removeListener(follow);
        at = button;
        button.boundsInParentProperty().addListener(follow);
        if (moving != null) { moving.stop(); moving = null; }
        Bounds to = button.getBoundsInParent();
        double from = getLayoutY() + getTranslateY();
        place(to);
        if (first || !Motion.on()) return;
        setTranslateY(from - to.getMinY());
        moving = new Timeline(new KeyFrame(Motion.NORMAL, new KeyValue(translateYProperty(), 0, Motion.EASE_OUT)));
        moving.setOnFinished(e -> { moving = null; place(at.getBoundsInParent()); });
        moving.play();
    }

    private void place(Bounds b) {
        setTranslateY(0);
        resizeRelocate(b.getMinX(), b.getMinY(), b.getWidth(), b.getHeight());
    }
}
