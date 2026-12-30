package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.Triggers;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;

import java.util.List;
import java.util.function.Consumer;

/**
 * The strip above the timeline ruler with the trigger markers (Advanced editing, see {@link Triggers}): a triangle where a clip starts,
 * a diamond on a cut with a transition, a flag where the user put a marker. A click moves the playhead there.
 */
final class TriggerStrip extends Pane {
    static final double HEIGHT = 18;
    private static final double REACH = 8;      // how far from a marker a click still counts

    private final Canvas canvas = new Canvas();
    private final Tooltip tip = new Tooltip();
    private List<Triggers.Trigger> triggers = List.of();
    private double scrollX, pixelsPerSecond = 1;

    TriggerStrip(Consumer<Float> onSeek) {
        setMinHeight(HEIGHT);
        setPrefHeight(HEIGHT);
        setMaxHeight(HEIGHT);
        setMinWidth(0);
        getStyleClass().add("trigger-strip");
        getChildren().add(canvas);
        canvas.setManaged(false);
        canvas.setHeight(HEIGHT);
        widthProperty().addListener((o, a, b) -> { canvas.setWidth(Math.min(8000, b.doubleValue())); draw(); });
        setOnMouseMoved(e -> {
            Triggers.Trigger at = at(e.getX());
            setCursor(at == null ? Cursor.DEFAULT : Cursor.HAND);
            if (at == null) Tooltip.uninstall(this, tip);
            else {
                tip.setText(I18n.t(at.type.equals(Triggers.CLIP) ? "Clip change" : at.type.equals(Triggers.TRANSITION) ? "Transition" : "Marker") + ": " + at.name);
                Tooltip.install(this, tip);
            }
        });
        setOnMouseClicked(e -> { Triggers.Trigger at = at(e.getX()); if (at != null) onSeek.accept(at.time); });
    }

    void show(List<Triggers.Trigger> triggers) { this.triggers = triggers; draw(); }

    void place(double scrollX, double pixelsPerSecond) {
        if (scrollX == this.scrollX && pixelsPerSecond == this.pixelsPerSecond) return;
        this.scrollX = scrollX;
        this.pixelsPerSecond = pixelsPerSecond;
        draw();
    }

    private double x(Triggers.Trigger t) { return t.time * pixelsPerSecond - scrollX; }

    private Triggers.Trigger at(double x) {
        Triggers.Trigger best = null;
        for (Triggers.Trigger t : triggers) {
            double d = Math.abs(x(t) - x);
            if (d <= REACH && (best == null || d <= Math.abs(x(best) - x))) best = t;
        }
        return best;
    }

    private void draw() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = canvas.getWidth(), b = HEIGHT - 3;
        g.clearRect(0, 0, w, HEIGHT);
        for (Triggers.Trigger t : triggers) {
            double x = x(t);
            if (x < -10 || x > w + 10) continue;
            switch (t.type) {
                case Triggers.TRANSITION:
                    g.setFill(Color.web("#BF5AF2"));
                    g.fillPolygon(new double[] {x - 5, x, x + 5, x}, new double[] {b - 5, b - 10, b - 5, b}, 4);
                    break;
                case Triggers.PLAYHEAD:
                    g.setFill(Color.web("#FFD60A"));
                    g.fillRect(x - 0.75, 2, 1.5, HEIGHT - 2);
                    g.fillPolygon(new double[] {x, x + 9, x}, new double[] {2, 6, 10}, 3);
                    break;
                default:
                    g.setFill(Color.web("#64D2FF"));
                    g.fillPolygon(new double[] {x - 4, x + 4, x}, new double[] {b - 7, b - 7, b}, 3);
            }
        }
    }
}
