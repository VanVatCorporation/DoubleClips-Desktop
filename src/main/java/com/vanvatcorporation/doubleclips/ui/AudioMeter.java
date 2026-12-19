package com.vanvatcorporation.doubleclips.ui;

import javafx.animation.AnimationTimer;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;

import java.util.function.Consumer;

/**
 * The two level bars (left / right) at the preview's controls: they follow what is being heard, rise at once with a loud sound and
 * fall back smoothly, and each bar goes from green through yellow to red the louder it gets (a bar is a window onto one fixed
 * gradient, so the colour at its top says how loud it is). Redraws only while the meter is on screen.
 */
public final class AudioMeter extends Region {

    /** The quietest level shown (dB): below this the bar is empty. */
    private static final double FLOOR_DB = -48.0;
    /** How fast a bar falls (its full height per second). */
    private static final double FALL_PER_SECOND = 1.4;

    private final Canvas canvas = new Canvas();
    private final Consumer<float[]> source;
    private final float[] raw = new float[2];
    private double left, right;
    private long lastNanos;
    private final AnimationTimer timer = new AnimationTimer() {
        @Override
        public void handle(long now) {
            double dt = lastNanos == 0 ? 0.016 : Math.min(0.1, (now - lastNanos) / 1e9);
            lastNanos = now;
            AudioMeter.this.step(dt);
        }
    };

    /** @param source fills {linear left peak, linear right peak} (0 ... 1) with what is heard now */
    public AudioMeter(Consumer<float[]> source) {
        this.source = source;
        getChildren().add(canvas);
        setMinSize(USE_PREF_SIZE, USE_PREF_SIZE);
        setPrefSize(18, 26);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        sceneProperty().addListener((o, was, now) -> {
            if (now == null) {
                timer.stop();
                lastNanos = 0;
            } else {
                timer.start();
            }
        });
        setOnMouseClicked(e -> { left = 0; right = 0; draw(); });   // nothing to configure: a click just clears the bars
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw();
    }

    /** 0 ... 1 for a linear level: -48 dB and below is 0, 0 dB is 1. */
    static double toFraction(double linear) {
        if (linear <= 0) return 0;
        double db = 20.0 * Math.log10(linear);
        return Math.max(0, Math.min(1, (db - FLOOR_DB) / -FLOOR_DB));
    }

    private void step(double dt) {
        raw[0] = 0f;
        raw[1] = 0f;
        source.accept(raw);
        double l = toFraction(raw[0]), r = toFraction(raw[1]);
        double newLeft = Math.max(l, left - FALL_PER_SECOND * dt), newRight = Math.max(r, right - FALL_PER_SECOND * dt);
        if (newLeft < 0.001) newLeft = 0;
        if (newRight < 0.001) newRight = 0;
        if (newLeft == left && newRight == right) return;   // silence: nothing to redraw (it repainted the window at every screen refresh)
        left = newLeft;
        right = newRight;
        draw();
    }

    private void draw() {
        double w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        double gap = 3, barW = Math.max(2, (w - gap) / 2);
        double x0 = (w - (2 * barW + gap)) / 2;
        LinearGradient gradient = new LinearGradient(0, h, 0, 0, false, CycleMethod.NO_CYCLE,
                new Stop(0.00, Color.web("#27c93f")), new Stop(0.60, Color.web("#7fd62a")),
                new Stop(0.80, Color.web("#f5c518")), new Stop(1.00, Color.web("#ff3b30")));
        double[] levels = {left, right};
        for (int i = 0; i < 2; i++) {
            double x = x0 + i * (barW + gap);
            g.setFill(Color.rgb(255, 255, 255, 0.10));
            g.fillRoundRect(x, 0, barW, h, barW, barW);
            double fill = h * levels[i];
            if (fill > 0.5) {
                g.save();
                g.beginPath();
                g.rect(x, h - fill, barW, fill);
                g.clip();
                g.setFill(gradient);
                g.fillRoundRect(x, 0, barW, h, barW, barW);
                g.restore();
            }
        }
    }
}
