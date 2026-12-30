package com.vanvatcorporation.doubleclips.ui.components;

import com.vanvatcorporation.doubleclips.data.AppSettings;
import javafx.animation.Animation;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.scene.Node;
import javafx.util.Duration;

/**
 * The main window's small movements: a page that comes in, cards that rise one after another, an overlay that fades. One place, so
 * they share their speed and one switch (Settings > General > Layout animations). With the switch off everything is simply there.
 * Use on the JavaFX thread.
 */
public final class Motion {
    private Motion() {}

    public static final Duration FAST = Duration.millis(140), NORMAL = Duration.millis(220);
    /** Quick at first, then settling. */
    public static final Interpolator EASE_OUT = Interpolator.SPLINE(0.16, 0.84, 0.32, 1);

    private static final String RUNNING = "motion-running";

    public static boolean on() { return AppSettings.getInstance().isLayoutAnimations(); }

    /** Fades in while moving up (or down, for a negative {@code from}) by this many pixels. */
    public static void enter(Node node, double from, Duration delay) {
        if (!on()) { settle(node); return; }
        node.setOpacity(0);
        node.setTranslateY(from);
        run(node, delay, NORMAL, new KeyValue(node.opacityProperty(), 1, EASE_OUT), new KeyValue(node.translateYProperty(), 0, EASE_OUT));
    }

    /** From where it was on screen to where it now belongs. */
    public static void slideFrom(Node node, double dx, double dy) {
        if (!on()) { settle(node); return; }
        node.setTranslateX(dx);
        node.setTranslateY(dy);
        run(node, Duration.ZERO, NORMAL, new KeyValue(node.translateXProperty(), 0, EASE_OUT), new KeyValue(node.translateYProperty(), 0, EASE_OUT),
                new KeyValue(node.opacityProperty(), 1, EASE_OUT));
    }

    public static void fadeIn(Node node) {
        if (!on()) { settle(node); return; }
        node.setOpacity(0);
        run(node, Duration.ZERO, FAST, new KeyValue(node.opacityProperty(), 1, EASE_OUT));
    }

    /** Fades out, then {@code gone}. Nothing on the node reacts to the mouse meanwhile. */
    public static void fadeOut(Node node, Runnable gone) {
        if (!on()) { gone.run(); return; }
        node.setMouseTransparent(true);
        run(node, Duration.ZERO, FAST, new KeyValue(node.opacityProperty(), 0, EASE_OUT)).setOnFinished(e -> {
            node.getProperties().remove(RUNNING);
            node.setMouseTransparent(false);
            node.setOpacity(1);
            gone.run();
        });
    }

    /** A breathing placeholder; it stops with the window it is in. */
    public static void pulse(Node node) {
        if (!on()) return;
        Timeline t = new Timeline(new KeyFrame(Duration.ZERO, new KeyValue(node.opacityProperty(), 1)),
                new KeyFrame(Duration.millis(750), new KeyValue(node.opacityProperty(), 0.45, Interpolator.EASE_BOTH)));
        t.setAutoReverse(true);
        t.setCycleCount(Animation.INDEFINITE);
        node.sceneProperty().addListener((o, was, scene) -> { if (scene == null) t.stop(); else t.play(); });
        if (node.getScene() != null) t.play();
    }

    /** Ends whatever moves the node and leaves it in its place. */
    public static void settle(Node node) {
        if (node.getProperties().remove(RUNNING) instanceof Animation a) a.stop();
        node.setOpacity(1);
        node.setTranslateX(0);
        node.setTranslateY(0);
    }

    /** One movement per node: a new one takes over from where the last one got to. */
    private static Timeline run(Node node, Duration delay, Duration length, KeyValue... to) {
        if (node.getProperties().remove(RUNNING) instanceof Animation a) a.stop();
        Timeline t = new Timeline(new KeyFrame(length, to));
        t.setDelay(delay);
        t.setOnFinished(e -> node.getProperties().remove(RUNNING));
        node.getProperties().put(RUNNING, t);
        t.play();
        return t;
    }
}
