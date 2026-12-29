package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipCurve;
import com.vanvatcorporation.doubleclips.data.editing.ClipCurve.Channel;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.scene.Cursor;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.Polyline;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The clip's own curves drawn on the clip (see {@link ClipCurve}): an opacity line across the picture, a volume line across the waveform.
 * They show on every clip that has something to show (a keyframed curve, or a value other than the default) and on the selected clip
 * they can be edited in place:
 * <ul>
 * <li>drag the line up or down: the whole curve (a flat one) or the stretch between the two points next to it;</li>
 * <li>double-click the line: add a point there; drag a point: move it in time and value; double-click it (or right-click): delete it;</li>
 * <li>click a point: the playhead goes there.</li>
 * </ul>
 * Every gesture is ONE undo step, committed when the mouse is released.
 */
final class ClipCurveLayer extends Pane {

    /** What the layer needs from the editor. */
    interface Host {
        float pixelsPerSecond();
        int frameRate();
        /** One finished gesture: {@code before} is the state the gesture started from, {@code after} what it made (the clip already shows it). */
        void commit(String name, ClipCurve.Snap before, ClipCurve.Snap after);
        /** Puts the playhead at this timeline time. */
        void seek(float globalTime);
    }

    private static final double HIT_WIDTH = 12;
    private static final double DEAD_ZONE = 3;       // pixels a drag must travel before it changes anything
    private static final double POINT_R = 5;
    private static final double SNAP_PX = 4;         // a point lets go of the "as recorded" level this close to it
    private static final Color LINE = Color.web("#FFFFFF");
    private static final Color HALO = Color.rgb(0, 0, 0, 0.45);

    private final Clip clip;
    private final Host host;
    private final double waveBandHeight;
    private double w, h;
    private boolean active;
    private final List<Strand> strands = new ArrayList<>();
    /** The value shown above the point / line being dragged; made the first time a drag needs it (a Label per clip is costly). */
    private Label chip;
    /** What the layer was last built from (see {@link #signature}): a rebuild that would draw the same thing is skipped. */
    private String builtFrom;
    private String builtStructure;

    /** One curve as it is drawn. */
    private final class Strand {
        final Channel ch;
        final double top, bottom;
        final Polyline halo = new Polyline(), line = new Polyline(), hit = new Polyline();
        final Line unity = new Line();
        List<Keyframe> keys = new ArrayList<>();
        final List<Circle> dots = new ArrayList<>();

        Strand(Channel ch, double top, double bottom) {
            this.ch = ch;
            this.top = top;
            this.bottom = bottom;
        }

        double y(float value) {
            double t = (ch.clamp(value) - ch.min) / (ch.max - ch.min);
            return bottom - t * (bottom - top);
        }

        float valueAtY(double y) {
            double t = (bottom - y) / Math.max(1, bottom - top);
            return ch.clamp((float) (ch.min + t * (ch.max - ch.min)));
        }
    }

    ClipCurveLayer(Clip clip, Host host, double waveBandHeight) {
        this.clip = clip;
        this.host = host;
        this.waveBandHeight = waveBandHeight;
        setPickOnBounds(false);
    }

    private Label chip() {
        if (chip == null) {
            chip = new Label();
            chip.getStyleClass().add("curve-chip");
            chip.setMouseTransparent(true);
            if (chip != null) chip.setVisible(false);
        }
        if (chip.getParent() != this) getChildren().add(chip);
        return chip;
    }

    /** Everything the drawing depends on. */
    private String signature() {
        return w + "|" + host.pixelsPerSecond() + "|" + clip.duration + "|" + structure();
    }

    /** What the nodes depend on: everything but the horizontal scale, which only moves them. */
    private String structure() {
        StringBuilder sb = new StringBuilder(64).append(h).append('|').append(active).append('|').append(w > 1)
                .append('|').append(clip.type).append(clip.isClipHasAudio);
        for (Channel ch : ClipCurve.channelsOf(clip)) {
            sb.append('|').append(ch).append(ClipCurve.plain(clip, ch));
            for (Keyframe k : ClipCurve.points(clip, ch)) {
                sb.append(';').append(System.identityHashCode(k)).append('@').append(k.getLocalTime()).append('=')
                        .append(ClipCurve.pointValue(clip, ch, k)).append(k.easing);
            }
        }
        return sb.toString();
    }

    /** Draws the curves again if anything they show changed since the last time (cheap when nothing did). */
    void refresh() {
        String now = signature();
        if (now.equals(builtFrom)) return;
        if (builtStructure != null && builtStructure.equals(structure())) {   // a zoom or a trim: the same curves, stretched
            builtFrom = now;
            for (Strand s : strands) s.unity.setEndX(w);
            refreshGeometry();
            return;
        }
        rebuild();
    }

    void setSize(double width, double height) {
        if (Math.abs(width - w) < 0.5 && Math.abs(height - h) < 0.5) return;
        w = width;
        h = height;
        refresh();
    }

    void setActive(boolean on) {
        if (on == active) return;
        active = on;
        refresh();
    }

    // ── Layout ───────────────────────────────────────────────────────────────────

    /** The band a curve lives in: the opacity line over the picture, the volume line over the audio band / the whole audio clip. */
    private double[] bandOf(Channel ch) {
        final double pad = 9;
        boolean videoWithSound = clip.type == ClipType.VIDEO && ClipCurve.channelsOf(clip).contains(Channel.VOLUME);
        if (clip.type == ClipType.AUDIO) return new double[]{12, h - 8};
        // A video with sound shares its height: the opacity line in the upper half over the picture, the volume line in the lower half
        // (taller than the thin waveform strip at the very bottom, so a drag has room to be precise).
        if (videoWithSound) {
            double mid = Math.round(h * 0.5);
            return ch == Channel.VOLUME ? new double[]{mid + 3, h - 4} : new double[]{pad, mid - 3};
        }
        return new double[]{pad, h - pad};
    }

    /** Is there anything worth drawing on a clip nobody is editing: a keyframed curve, or a level other than the default. */
    private boolean worthShowing(Channel ch) {
        return ClipCurve.animated(clip, ch) || Math.abs(ClipCurve.plain(clip, ch) - 1f) > 0.005f;
    }

    void rebuild() {
        builtFrom = signature();
        builtStructure = structure();
        if (!getChildren().isEmpty()) getChildren().clear();
        strands.clear();
        if (w <= 1 || h <= 1) return;
        float pps = host.pixelsPerSecond();
        for (Channel ch : ClipCurve.channelsOf(clip)) {
            if (!active && !worthShowing(ch)) continue;
            double[] band = bandOf(ch);
            if (band[1] - band[0] < 8) continue;
            Strand s = new Strand(ch, band[0], band[1]);
            s.keys = ClipCurve.points(clip, ch);

            s.halo.setStroke(HALO);
            s.halo.setStrokeWidth(3.2);
            s.line.setStroke(LINE);
            s.line.setStrokeWidth(1.5);
            for (Polyline p : new Polyline[]{s.halo, s.line}) {
                p.setFill(null);
                p.setStrokeLineCap(StrokeLineCap.ROUND);
                p.setStrokeLineJoin(StrokeLineJoin.ROUND);
                p.setMouseTransparent(true);
            }
            s.hit.setStroke(Color.TRANSPARENT);
            s.hit.setStrokeWidth(HIT_WIDTH);
            s.hit.setFill(null);

            if (active && ch == Channel.VOLUME) {
                s.unity.getStyleClass().add("curve-unity");
                s.unity.setStroke(Color.rgb(255, 255, 255, 0.35));
                s.unity.getStrokeDashArray().setAll(3.0, 4.0);
                s.unity.setStartX(0);
                s.unity.setEndX(w);
                s.unity.setStartY(s.y(1f));
                s.unity.setEndY(s.y(1f));
                s.unity.setMouseTransparent(true);
                getChildren().add(s.unity);
            }
            getChildren().addAll(s.halo, s.line);

            for (Keyframe k : s.keys) {
                Circle dot = new Circle(active ? POINT_R : 2.6);
                dot.setFill(active ? Color.WHITE : LINE);
                dot.setStroke(active ? Color.rgb(20, 20, 24, 0.85) : HALO);
                dot.setStrokeWidth(active ? 1.5 : 1);
                dot.getStyleClass().add("curve-point");
                dot.setMouseTransparent(!active);
                if (active) wirePoint(s, k, dot);
                s.dots.add(dot);
            }
            if (active) {
                s.hit.setCursor(Cursor.V_RESIZE);
                Tooltip.install(s.hit, new Tooltip(I18n.t(ch == Channel.VOLUME
                        ? "Drag to change the volume. Double-click to add a point."
                        : "Drag to change the opacity. Double-click to add a point.")));
                wireLine(s);
                getChildren().add(s.hit);
            }
            getChildren().addAll(s.dots);
            strands.add(s);
            refreshGeometry();
        }
    }

    /** Re-places the lines and points from the clip's data without recreating them (a drag in progress keeps its nodes). */
    private void refreshGeometry() {
        float pps = host.pixelsPerSecond();
        for (Strand s : strands) {
            List<Double> xs = sampleXs(s, pps);
            List<Double> pts = new ArrayList<>(xs.size() * 2);
            for (double x : xs) {
                pts.add(x);
                pts.add(s.y(ClipCurve.valueAt(clip, s.ch, (float) (x / pps))));
            }
            for (Polyline p : new Polyline[]{s.halo, s.line, s.hit}) p.getPoints().setAll(pts);
            for (int i = 0; i < s.dots.size() && i < s.keys.size(); i++) {
                Keyframe k = s.keys.get(i);
                s.dots.get(i).setVisible(com.vanvatcorporation.doubleclips.data.editing.KeyframeCut.inside(k, clip));   // outside the clip: not on another one
                s.dots.get(i).setCenterX(k.getLocalTime() * pps);
                s.dots.get(i).setCenterY(s.y(ClipCurve.pointValue(clip, s.ch, k)));
            }
        }
    }

    /** The x positions the line is sampled at: both ends, every point, and steps between (an eased stretch is not a straight one). */
    private List<Double> sampleXs(Strand s, float pps) {
        java.util.TreeSet<Double> set = new java.util.TreeSet<>();
        set.add(0.0);
        set.add(w);
        if (!s.keys.isEmpty()) {
            for (Keyframe k : s.keys) set.add(Math.max(0, Math.min(w, k.getLocalTime() * pps)));
            double step = Math.max(4, w / 300.0);
            for (double x = step; x < w; x += step) set.add(x);
        }
        return new ArrayList<>(set);
    }

    // ── Gestures ─────────────────────────────────────────────────────────────────

    private void showChip(Strand s, double x, double y, String text) {
        Label chip = chip();
        chip.setText(text);
        chip.setVisible(true);
        chip.applyCss();
        double cw = chip.prefWidth(-1);
        chip.setLayoutX(Math.max(0, Math.min(w - cw, x - cw / 2)));
        chip.setLayoutY(Math.max(0, Math.min(h - 18, y - 24)));
        chip.toFront();
    }

    private static String percent(float v) {
        return String.format(Locale.ROOT, "%d%%", Math.round(v * 100));
    }

    private String describe(Strand s, float value) {
        return I18n.t(s.ch.label) + " " + percent(value);
    }

    private void wireLine(Strand s) {
        final ClipCurve.Snap[] before = new ClipCurve.Snap[1];
        final double[] press = new double[2];
        final List<Keyframe> segment = new ArrayList<>();
        final List<Float> segmentStart = new ArrayList<>();
        final float[] plainStart = new float[1];
        final boolean[] moved = new boolean[1];

        s.hit.setOnMousePressed(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            before[0] = ClipCurve.Snap.of(clip);
            press[0] = e.getSceneX();
            press[1] = e.getSceneY();
            moved[0] = false;
            segment.clear();
            segmentStart.clear();
            plainStart[0] = ClipCurve.plain(clip, s.ch);
            if (!s.keys.isEmpty()) {
                float local = (float) (sceneToLocal(e.getSceneX(), e.getSceneY()).getX() / host.pixelsPerSecond());
                int right = 0;
                while (right < s.keys.size() && s.keys.get(right).getLocalTime() < local) right++;
                if (right > 0) segment.add(s.keys.get(right - 1));
                if (right < s.keys.size()) segment.add(s.keys.get(right));
                for (Keyframe k : segment) segmentStart.add(ClipCurve.pointValue(clip, s.ch, k));
            }
            e.consume();
        });
        s.hit.setOnMouseDragged(e -> {
            if (e.getButton() != MouseButton.PRIMARY || before[0] == null) return;
            double dy = e.getSceneY() - press[1];
            if (!moved[0] && Math.hypot(e.getSceneX() - press[0], dy) < DEAD_ZONE) { e.consume(); return; }
            moved[0] = true;
            float dv = (float) (-dy / Math.max(1, s.bottom - s.top) * (s.ch.max - s.ch.min));
            float shown;
            if (segment.isEmpty()) {
                shown = s.ch.clamp(plainStart[0] + dv);
                ClipCurve.setPlain(clip, s.ch, shown);
            } else {
                // Shift the stretch as a whole: stop where its highest / lowest end reaches the limit, so its shape is kept.
                float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
                for (float v : segmentStart) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
                float d = Math.max(s.ch.min - lo, Math.min(s.ch.max - hi, dv));
                for (int i = 0; i < segment.size(); i++) ClipCurve.setPointValue(clip, s.ch, segment.get(i), segmentStart.get(i) + d);
                shown = ClipCurve.valueAt(clip, s.ch, (float) (sceneToLocal(e.getSceneX(), e.getSceneY()).getX() / host.pixelsPerSecond()));
            }
            refreshGeometry();
            double lx = sceneToLocal(e.getSceneX(), e.getSceneY()).getX();
            showChip(s, lx, s.y(shown), describe(s, shown));
            e.consume();
        });
        s.hit.setOnMouseReleased(e -> {
            if (e.getButton() != MouseButton.PRIMARY || before[0] == null) return;
            if (chip != null) chip.setVisible(false);
            if (moved[0]) host.commit("Change " + s.ch.label, before[0], ClipCurve.Snap.of(clip));
            before[0] = null;
            e.consume();
        });
        s.hit.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && e.isStillSincePress()) {
                float local = (float) (sceneToLocal(e.getSceneX(), e.getSceneY()).getX() / host.pixelsPerSecond());
                ClipCurve.Snap was = ClipCurve.Snap.of(clip);
                if (ClipCurve.addPoint(clip, s.ch, local, host.frameRate()) != null) {
                    host.commit("Add " + s.ch.label + " point", was, ClipCurve.Snap.of(clip));
                }
            }
            e.consume();
        });
    }

    private void wirePoint(Strand s, Keyframe key, Circle dot) {
        final ClipCurve.Snap[] before = new ClipCurve.Snap[1];
        final double[] press = new double[2];
        final float[] startTime = new float[1];
        final float[] startValue = new float[1];
        final boolean[] moved = new boolean[1];
        dot.setCursor(Cursor.MOVE);
        dot.setOnMousePressed(e -> {
            if (e.getButton() != MouseButton.PRIMARY) { e.consume(); return; }
            before[0] = ClipCurve.Snap.of(clip);
            press[0] = e.getSceneX();
            press[1] = e.getSceneY();
            startTime[0] = key.getLocalTime();
            startValue[0] = ClipCurve.pointValue(clip, s.ch, key);
            moved[0] = false;
            e.consume();
        });
        dot.setOnMouseDragged(e -> {
            if (e.getButton() != MouseButton.PRIMARY || before[0] == null) return;
            double dx = e.getSceneX() - press[0], dy = e.getSceneY() - press[1];
            if (!moved[0] && Math.hypot(dx, dy) < DEAD_ZONE) { e.consume(); return; }
            moved[0] = true;
            float pps = host.pixelsPerSecond();
            ClipCurve.movePoint(clip, s.ch, key, startTime[0] + (float) (dx / pps), host.frameRate());
            double y = s.y(startValue[0]) + dy;
            float value = s.valueAtY(y);
            // A point lets go of the "as recorded" level (100 %) when it comes close, so it is easy to put back.
            if (Math.abs(y - s.y(1f)) < SNAP_PX) value = 1f;
            ClipCurve.setPointValue(clip, s.ch, key, value);
            refreshGeometry();
            showChip(s, key.getLocalTime() * pps, s.y(value),
                    String.format(Locale.ROOT, "%.2fs  %s", key.getLocalTime(), describe(s, value)));
            e.consume();
        });
        dot.setOnMouseReleased(e -> {
            if (e.getButton() != MouseButton.PRIMARY || before[0] == null) return;
            if (chip != null) chip.setVisible(false);
            if (moved[0]) {
                // The keys land on whole frames.
                clip.keyframes.reassignKeyframes(host.frameRate());
                host.commit("Move " + s.ch.label + " point", before[0], ClipCurve.Snap.of(clip));
            }
            before[0] = null;
            e.consume();
        });
        dot.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
                if (e.getClickCount() >= 2) deletePoint(s, key);
                else host.seek(clip.startTime + key.getLocalTime());
            }
            e.consume();
        });
        ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
        MenuItem delete = new MenuItem(I18n.t("Delete point"));
        delete.setOnAction(e -> deletePoint(s, key));
        menu.getItems().add(delete);
        dot.setOnContextMenuRequested(e -> {
            menu.show(dot, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        Tooltip.install(dot, new Tooltip(I18n.t("Drag to move. Double-click to delete.")));
    }

    private void deletePoint(Strand s, Keyframe key) {
        ClipCurve.Snap was = ClipCurve.Snap.of(clip);
        ClipCurve.removePoint(clip, s.ch, key);
        host.commit("Delete " + s.ch.label + " point", was, ClipCurve.Snap.of(clip));
    }
}
