package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ExportSteps;
import javafx.animation.AnimationTimer;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;

/**
 * The picture of the export's progress card, with a border that fills clockwise from the top. Every task of the export is a piece of
 * that border in a color of its own, as long as its share of the work: what is still to come shows as the pieces that are still grey.
 */
final class ExportFrameView extends Region {

    private static final double LINE = 6, GAP = 9, RADIUS = 18;

    private final Canvas canvas = new Canvas();
    private Image image;
    private double aspect = 16 / 9.0;
    private ExportSteps steps;
    private double[] shown = new double[0];
    private boolean failed;

    private final AnimationTimer timer = new AnimationTimer() {
        @Override public void handle(long now) { draw(); }
    };

    ExportFrameView() {
        getChildren().add(canvas);
        setMinSize(120, 90);
        sceneProperty().addListener((o, was, now) -> { if (now == null) timer.stop(); else timer.start(); });
    }

    void setImage(Image image) { if (image != null && !image.isError()) this.image = image; }
    void setAspect(double aspect) { if (aspect > 0) this.aspect = aspect; }

    void start(ExportSteps steps) {
        this.steps = steps;
        shown = new double[steps.count()];
        failed = false;
    }

    /** Stopped before the end: the border stays where it is, grey. */
    void stop() { failed = true; }

    static Color color(ExportSteps.Step step) {
        return Color.web(switch (step) {
            case PREPARE -> "#5AC8FA";
            case RENDER -> "#0A84FF";
            case SMOOTH -> "#BF5AF2";
            case SOUND -> "#FF9F0A";
            case FINISH -> "#34C759";
        });
    }

    @Override protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw();
    }

    private void draw() {
        double w = canvas.getWidth(), h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        double room = LINE + GAP;
        double pw = Math.min(w - 2 * room, (h - 2 * room) * aspect), ph = pw / aspect;
        if (pw < 8 || ph < 8) return;
        double x = (w - pw) / 2, y = (h - ph) / 2;

        g.save();
        g.beginPath();
        roundRect(g, x, y, pw, ph, Math.min(RADIUS - GAP / 2, Math.min(pw, ph) / 4));
        g.clip();
        g.setFill(Color.BLACK);
        g.fillRect(x, y, pw, ph);
        if (image != null) {
            double scale = Math.min(pw / image.getWidth(), ph / image.getHeight());
            double iw = image.getWidth() * scale, ih = image.getHeight() * scale;
            g.drawImage(image, x + (pw - iw) / 2, y + (ph - ih) / 2, iw, ih);
        }
        g.restore();

        if (steps == null) return;
        double bx = x - GAP + LINE / 2, by = y - GAP + LINE / 2, bw = pw + 2 * GAP - LINE, bh = ph + 2 * GAP - LINE;
        double r = Math.min(RADIUS, Math.min(bw, bh) / 3);
        double length = 2 * (bw + bh) - 8 * r + 2 * Math.PI * r;
        double space = steps.count() > 1 ? 12 / length : 0;      // between two pieces, as a part of the whole way
        g.setLineWidth(LINE);
        g.setLineCap(StrokeLineCap.ROUND);
        double from = 0;
        for (int i = 0; i < steps.count(); i++) {
            double to = from + steps.share(i);
            double a = from + space / 2, b = Math.max(a + 0.001, to - space / 2);
            shown[i] += (steps.done(i) - shown[i]) * 0.15;
            if (Math.abs(steps.done(i) - shown[i]) < 0.002) shown[i] = steps.done(i);
            stroke(g, bx, by, bw, bh, r, length, a, b, Color.gray(0.5, 0.28));
            if (shown[i] > 0.004) stroke(g, bx, by, bw, bh, r, length, a, a + (b - a) * shown[i],
                    failed ? Color.gray(0.55) : steps.isFinished() ? color(ExportSteps.Step.FINISH) : color(steps.step(i)));
            from = to;
        }
    }

    private static void stroke(GraphicsContext g, double x, double y, double w, double h, double r, double length, double from, double to, Color color) {
        g.setStroke(color);
        g.beginPath();
        int parts = Math.max(1, (int) ((to - from) * length / 3));
        for (int i = 0; i <= parts; i++) {
            double[] p = point(x, y, w, h, r, (from + (to - from) * i / parts) * length);
            if (i == 0) g.moveTo(p[0], p[1]); else g.lineTo(p[0], p[1]);
        }
        g.stroke();
    }

    /** {@code d} pixels along the rounded border, clockwise from the middle of the top. */
    private static double[] point(double x, double y, double w, double h, double r, double d) {
        double arc = Math.PI * r / 2;
        double[] sides = {w / 2 - r, arc, h - 2 * r, arc, w - 2 * r, arc, h - 2 * r, arc, w / 2 - r};
        int i = 0;
        while (i < sides.length - 1 && d > sides[i]) d -= sides[i++];
        double t = r == 0 ? 0 : d / r;
        return switch (i) {
            case 0 -> new double[]{x + w / 2 + d, y};
            case 1 -> new double[]{x + w - r + r * Math.sin(t), y + r - r * Math.cos(t)};
            case 2 -> new double[]{x + w, y + r + d};
            case 3 -> new double[]{x + w - r + r * Math.cos(t), y + h - r + r * Math.sin(t)};
            case 4 -> new double[]{x + w - r - d, y + h};
            case 5 -> new double[]{x + r - r * Math.sin(t), y + h - r + r * Math.cos(t)};
            case 6 -> new double[]{x, y + h - r - d};
            case 7 -> new double[]{x + r - r * Math.cos(t), y + r - r * Math.sin(t)};
            default -> new double[]{x + r + d, y};
        };
    }

    private static void roundRect(GraphicsContext g, double x, double y, double w, double h, double r) {
        g.moveTo(x + r, y);
        g.arcTo(x + w, y, x + w, y + h, r);
        g.arcTo(x + w, y + h, x, y + h, r);
        g.arcTo(x, y + h, x, y, r);
        g.arcTo(x, y, x + w, y, r);
        g.closePath();
    }
}
