package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.SpeedCurve;
import com.vanvatcorporation.doubleclips.SpeedCurveKeys;
import com.vanvatcorporation.doubleclips.VelocityEffect;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.animation.AnimationTimer;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;

import java.util.Locale;

/**
 * The "Speed" tab of a video or audio clip (CapCut's Speed > Curve): the presets, the curve itself with points to drag and,
 * for video, the velocity effects that come and go with the curve. The curve is the clip's Speed keyframes (see
 * {@link SpeedCurve}); every change is one undo step.
 */
final class SpeedSection {

    private static final Color ACCENT = Color.web("#8b5cf6"), LINE = Color.web("#8b5cf6"), GRID = Color.gray(0.5, 0.35), DARK = Color.web("#17171c");

    private final PropertyContext context;
    private final ClipPeers peers, videos;
    /** The point picked in the graph, kept while the panel is rebuilt after a change. */
    private int picked = -1;
    private Clip pickedIn;

    SpeedSection(PropertyContext context) {
        this.context = context;
        this.peers = new ClipPeers(context, SpeedSection::supports);
        this.videos = new ClipPeers(context, c -> supports(c) && c.type == ClipType.VIDEO);
    }

    private static String presetOf(Clip clip) {
        SpeedCurve c = SpeedCurveKeys.read(clip);
        return c == null ? "none" : c.presetId();
    }

    static boolean supports(Clip clip) { return (clip.type == ClipType.VIDEO || clip.type == ClipType.AUDIO) && clip.originalDuration > 0; }

    VBox build(Clip clip) {
        if (pickedIn != clip) { pickedIn = clip; picked = -1; }
        VBox box = new VBox(14);
        box.getChildren().add(presets(clip));
        SpeedCurve curve = SpeedCurveKeys.read(clip);
        if (curve != null) box.getChildren().add(new Graph(clip, curve));
        if (curve != null && peers.of(clip).size() > 1) {
            Label all = new Label(I18n.t("This is the curve of one of the clips. Changing it gives every selected clip the same curve."));
            all.setWrapText(true);
            all.getStyleClass().add("text-muted");
            all.setStyle("-fx-font-size: 11px;");
            box.getChildren().add(all);
        }
        Clip video = null;
        for (Clip c : peers.of(clip)) if (video == null && c.type == ClipType.VIDEO) video = c;
        if (video != null) {
            box.getChildren().addAll(new Separator(), velocity(video));
        }
        return box;
    }

    // ---- presets ---------------------------------------------------------------------------------

    private Node presets(Clip clip) {
        String active = peers.text(clip, SpeedSection::presetOf);
        TilePane tiles = tiles();
        tiles.getChildren().add(tile(I18n.t("None"), curvePicture(null), "none".equals(active), () -> {
            picked = -1;
            peers.each(clip, c -> { if (SpeedCurveKeys.read(c) != null) commitOne(c, "Remove Speed Curve", null); });
        }));
        for (String id : SpeedCurve.presetIds()) {
            tiles.getChildren().add(tile(I18n.t(SpeedCurve.title(id)), curvePicture(SpeedCurve.preset(id)), id.equals(active), () -> {
                picked = -1;
                if (!"custom".equals(id) || peers.of(clip).size() > 1 || SpeedCurveKeys.read(clip) == null) commit(clip, "Speed Curve " + SpeedCurve.title(id), SpeedCurve.preset(id));
            }));
        }
        return tiles;
    }

    static TilePane tiles() {
        TilePane t = new TilePane(4, 6);
        t.setPrefColumns(3);
        t.setTileAlignment(Pos.TOP_CENTER);
        return t;
    }

    static VBox tile(String title, Node picture, boolean on, Runnable click) {
        Label l = new Label(title);
        l.setStyle("-fx-font-size: 11px;");
        VBox v = new VBox(4, picture, l);
        v.setAlignment(Pos.CENTER);
        v.setStyle("-fx-padding: 3; -fx-cursor: hand; -fx-background-radius: 8; -fx-border-radius: 8; -fx-border-width: 2; -fx-border-color: "
                + (on ? "#8b5cf6" : "transparent") + ";");
        v.setAccessibleText(title);
        v.setOnMouseClicked(e -> click.run());
        return v;
    }

    private static Canvas curvePicture(SpeedCurve curve) {
        Canvas c = new Canvas(76, 46);
        GraphicsContext g = c.getGraphicsContext2D();
        g.setFill(DARK);
        g.fillRoundRect(0, 0, 76, 46, 10, 10);
        g.setStroke(curve == null ? Color.gray(0.6) : LINE);
        g.setLineWidth(2);
        if (curve == null) {
            g.strokeOval(28, 13, 20, 20);
            g.strokeLine(31, 30, 45, 16);
            return c;
        }
        float[] line = curve.line(12);
        g.beginPath();
        for (int i = 0; i < line.length; i += 2) {
            double x = 8 + line[i] * 60, y = 40 - line[i + 1] * 34;
            if (i == 0) g.moveTo(x, y); else g.lineTo(x, y);
        }
        g.stroke();
        return c;
    }

    // ---- the curve -------------------------------------------------------------------------------

    private final class Graph extends VBox {
        private static final double H = 170, PAD = 10;
        private final Clip clip;
        private final SpeedCurve curve;
        private final double footage;
        private final Canvas canvas = new Canvas(240, H);
        private final Label duration = new Label(), value = new Label();
        private final Button remove = small(I18n.t("Delete point"));
        private int dragging = -1;
        private boolean moved;

        Graph(Clip clip, SpeedCurve curve) {
            super(8);
            this.clip = clip;
            this.curve = curve;
            this.footage = SpeedCurveKeys.footage(clip);
            if (picked >= curve.count()) picked = -1;
            Region holder = new Region() {
                { getChildren().add(canvas); setMinWidth(0); setPrefHeight(H); setMinHeight(H); }
                @Override protected void layoutChildren() { canvas.setWidth(getWidth()); draw(); }
            };
            duration.setStyle("-fx-font-size: 11px;");
            value.setStyle("-fx-font-size: 11px;");
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            Button add = small(I18n.t("Add point"));
            Button reset = small(I18n.t("Reset"));
            getChildren().addAll(new HBox(8, duration, gap, value), holder, new HBox(8, add, remove, reset));
            add.setOnAction(e -> addAt((float) curve.footageAt(shown() - clip.startTime, footage)));
            remove.setOnAction(e -> removePicked());
            reset.setOnAction(e -> {
                // a flat line at 1x to start over from
                picked = -1;
                commit(clip, "Reset Speed Curve", SpeedCurve.preset("custom"));
            });
            canvas.setOnMousePressed(e -> {
                canvas.requestFocus();
                dragging = hit(e.getX(), e.getY());
                picked = dragging;
                moved = false;
                if (e.getClickCount() == 2) {
                    if (dragging >= 0) removePicked(); else addAt((float) toX(e.getX()));
                    dragging = -1;
                }
                draw();
            });
            canvas.setOnMouseDragged(e -> {
                if (dragging < 0) return;
                moved = true;
                float speed = SpeedCurve.fromGraph((float) ((H - PAD - e.getY()) / (H - 2 * PAD)));
                if (Math.abs(SpeedCurve.toGraph(speed) - 0.5f) < 0.02f) speed = 1f;   // easy to hit 1x
                curve.move(dragging, (float) toX(e.getX()), speed);
                draw();
            });
            canvas.setOnMouseReleased(e -> {
                boolean change = moved && dragging >= 0;
                dragging = -1;
                moved = false;
                if (change) commit(clip, "Edit Speed Curve", curve.copy());
            });
            canvas.setFocusTraversable(true);
            canvas.setOnKeyPressed(e -> {
                if (e.getCode() == javafx.scene.input.KeyCode.DELETE || e.getCode() == javafx.scene.input.KeyCode.BACK_SPACE) { removePicked(); e.consume(); }
            });
            context.addPropertyUpdater(this::draw);
            draw();
        }

        private void addAt(float x) {
            int at = curve.add(x);
            if (at < 0) return;
            picked = at;
            commit(clip, "Add Speed Point", curve.copy());
        }

        private void removePicked() {
            if (!curve.remove(picked)) return;
            picked = -1;
            commit(clip, "Delete Speed Point", curve.copy());
        }

        private double w() { return Math.max(1, canvas.getWidth() - 2 * PAD); }
        private double px(double x) { return PAD + x * w(); }
        private double py(double h) { return H - PAD - h * (H - 2 * PAD); }
        private double toX(double p) { return Math.max(0, Math.min(1, (p - PAD) / w())); }

        private int hit(double mx, double my) {
            int best = -1;
            double near = 14;
            for (int i = 0; i < curve.count(); i++) {
                double d = Math.hypot(px(curve.x(i)) - mx, py(SpeedCurve.toGraph(curve.y(i))) - my);
                if (d < near) { near = d; best = i; }
            }
            return best;
        }

        private void draw() {
            GraphicsContext g = canvas.getGraphicsContext2D();
            double W = canvas.getWidth();
            g.setFill(DARK);
            g.fillRoundRect(0, 0, W, H, 12, 12);
            g.setLineWidth(1);
            g.setFont(javafx.scene.text.Font.font(9));
            for (float s : new float[]{0.1f, 1f, 10f}) {
                double y = py(SpeedCurve.toGraph(s));
                g.setStroke(GRID);
                if (s == 1f) g.setLineDashes(4, 4); else g.setLineDashes();
                g.strokeLine(PAD, y, W - PAD, y);
                g.setFill(Color.gray(0.7));
                g.fillText((s < 1 ? "0.1" : String.valueOf((int) s)) + "x", PAD + 2, s == 10f ? y + 10 : y - 3);
            }
            g.setLineDashes();
            double local = shown() - clip.startTime;
            if (local >= 0 && local <= clip.duration && dragging < 0) {
                g.setStroke(Color.WHITE);
                double x = px(curve.footageAt(local, footage));
                g.strokeLine(x, 4, x, H - 4);
            }
            g.setStroke(LINE);
            g.setLineWidth(2);
            float[] line = curve.line(24);
            g.beginPath();
            for (int i = 0; i < line.length; i += 2) {
                if (i == 0) g.moveTo(px(line[i]), py(line[i + 1])); else g.lineTo(px(line[i]), py(line[i + 1]));
            }
            g.stroke();
            for (int i = 0; i < curve.count(); i++) {
                double x = px(curve.x(i)), y = py(SpeedCurve.toGraph(curve.y(i))), r = i == picked ? 7 : 5;
                g.setFill(i == picked ? ACCENT : Color.WHITE);
                g.fillOval(x - r, y - r, 2 * r, 2 * r);
                g.setStroke(i == picked ? Color.WHITE : LINE);
                g.strokeOval(x - r, y - r, 2 * r, 2 * r);
            }
            duration.setText(String.format(Locale.US, I18n.t("Duration %.1fs → %.1fs"), footage, curve.playedSeconds(footage)));
            value.setText(picked >= 0 && picked < curve.count() ? I18n.f("%.1fx", curve.y(picked)) : "");
            remove.setDisable(picked <= 0 || picked >= curve.count() - 1);
        }
    }

    private float shown() { return context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime(); }

    private static Button small(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("tool-button");
        b.setStyle("-fx-font-size: 11px;");
        return b;
    }

    private void commit(Clip clip, String name, SpeedCurve curve) { peers.each(clip, c -> commitOne(c, name, curve)); }

    private void commitOne(Clip clip, String name, SpeedCurve curve) {
        KeyframesSnapshot before = KeyframesSnapshot.of(clip);
        float oldDuration = clip.duration;
        int fps = context.getVideoSettings().frameRate;
        SpeedCurve mine = curve == null ? null : curve.copy();
        context.executePropertyChange(name, () -> {
            SpeedCurveKeys.write(clip, mine, fps);
            changed();
        }, () -> {
            before.restore(clip);
            clip.duration = oldDuration;
            changed();
        });
    }

    private void changed() {
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPaneSoon();
    }

    // ---- velocity effects ------------------------------------------------------------------------

    private Node velocity(Clip clip) {
        Label title = new Label(I18n.t("Velocity effects"));
        title.setStyle("-fx-font-size: 13px; -fx-font-weight: bold;");
        String active = videos.text(clip, c -> VelocityEffect.known(c.velocityEffect) ? c.velocityEffect : "none");
        TilePane tiles = tiles();
        tiles.getChildren().add(tile(I18n.t("None"), curvePicture(null), "none".equals(active), () -> videos.each(clip, c -> setVelocity(c, null))));
        for (String id : VelocityEffect.IDS) {
            tiles.getChildren().add(tile(I18n.t(VelocityEffect.title(id)), new Sample(id), id.equals(active), () -> videos.each(clip, c -> setVelocity(c, id))));
        }
        VBox box = new VBox(10, title, tiles);
        if (clip.timeMap().isIdentity()) {
            Label note = new Label(I18n.t("They follow the speed curve: pick a curve first to see them."));
            note.setWrapText(true);
            note.getStyleClass().add("text-muted");
            note.setStyle("-fx-font-size: 11px;");
            box.getChildren().add(note);
        }
        return box;
    }

    private void setVelocity(Clip clip, String id) {
        String before = clip.velocityEffect;
        if (java.util.Objects.equals(before, id)) return;
        context.executePropertyChange("Velocity Effect " + VelocityEffect.title(id), () -> {
            clip.velocityEffect = id;
            changed();
        }, () -> {
            clip.velocityEffect = before;
            changed();
        });
    }

    /** A little landscape that plays the look over a speed ramp, always or while the mouse is on it (AppSettings.isPickerAutoplay); still, it shows the look at its strongest. */
    private static final class Sample extends Canvas {
        private final String id;
        private long from, shown;
        private final AnimationTimer timer = new AnimationTimer() {
            @Override public void handle(long now) {
                if (from == 0) from = now;
                if (now - shown < 45_000_000L) return;     // about 20 pictures a second
                shown = now;
                show((now - from) / 1e9 % 1.6);
            }
        };

        Sample(String id) {
            super(76, 46);
            this.id = id;
            show(0.62);
            setClip(new javafx.scene.shape.Rectangle(76, 46));
            setOnMouseEntered(e -> { from = 0; timer.start(); });
            boolean autoplay = com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().isPickerAutoplay();
            setOnMouseExited(e -> { if (!autoplay) { timer.stop(); show(0.62); } });
            sceneProperty().addListener((o, was, now) -> {
                if (now == null) timer.stop();
                else if (autoplay) timer.start();
            });
        }

        /** 1x, up to 5x around 0.8 s, and back. */
        private static double ramp(double t) { double d = (t - 0.8) / 0.28; return 1 + 4 * Math.exp(-d * d); }

        private void show(double t) {
            com.vanvatcorporation.doubleclips.ClipAnimationFrame f = VelocityEffect.frame(id, Sample::ramp, t);
            GraphicsContext g = getGraphicsContext2D();
            g.save();
            g.beginPath();
            g.rect(0, 0, 76, 46);
            g.clip();
            javafx.scene.effect.ColorAdjust look = new javafx.scene.effect.ColorAdjust(clip(f.hueDegrees() / 180), clip(f.saturation() - 1),
                    clip((f.exposure() - 1) * 0.6), clip(f.contrast() - 1));
            double blur = f.blurWidthFraction() * 160 + f.motionBlurWidthFraction() * 60 + f.get(com.vanvatcorporation.doubleclips.ClipAnimation.Channel.ZOOM_BLUR) * 12;
            if (blur > 0.3) look.setInput(new javafx.scene.effect.GaussianBlur(blur));
            double k = f.get(com.vanvatcorporation.doubleclips.ClipAnimation.Channel.PAN_SCALE);
            double dx = f.get(com.vanvatcorporation.doubleclips.ClipAnimation.Channel.PAN_X) * 76, dy = f.get(com.vanvatcorporation.doubleclips.ClipAnimation.Channel.PAN_Y) * 46;
            g.translate(38 + dx, 23 + dy);
            g.scale(k, k);
            g.translate(-38, -23);
            g.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE, new Stop(0, Color.web("#3b82f6")), new Stop(0.62, Color.web("#fdba74")), new Stop(0.63, Color.web("#166534")), new Stop(1, Color.web("#052e16"))));
            g.fillRect(-10, -10, 96, 66);
            g.setFill(Color.web("#fef08a"));
            g.fillOval(48, 9, 13, 13);
            g.setFill(Color.web("#7f1d1d"));
            g.fillRect(16, 20, 12, 16);
            g.setFill(Color.web("#f87171"));
            g.fillPolygon(new double[]{13, 22, 31}, new double[]{21, 12, 21}, 3);
            g.restore();
            setEffect(look);   // on the node: a canvas effect needs a surface the renderer may not have yet
            if (f.whiteMix() > 0.01) {
                g.setFill(Color.gray(1, Math.min(1, f.whiteMix())));
                g.fillRect(0, 0, 76, 46);
            }
        }

        private static double clip(double v) { return Math.max(-1, Math.min(1, v)); }
    }
}
