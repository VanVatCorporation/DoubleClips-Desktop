package com.vanvatcorporation.doubleclips.ui.renderer;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.MotionTrackApply;
import com.vanvatcorporation.doubleclips.Perspective;
import com.vanvatcorporation.doubleclips.constants.Constants;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.EasingType;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.ui.GizmoMode;

import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.scene.Cursor;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ZoomEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * On-canvas editing for the preview (the desktop counterpart of iOS PreviewInteractionLayer):
 * <ul>
 *   <li>press on a clip selects it; dragging inside the selected clip moves it (Shift locks an axis)</li>
 *   <li>the four corner handles scale it uniformly, keeping the opposite corner where it is</li>
 *   <li>the round handle above the top edge rotates it around its visual centre, snapping to 90 degrees</li>
 *   <li>a trackpad pinch scales it about its centre</li>
 *   <li>in the panel's Perspective mode the corner and edge handles pull the picture into a perspective instead</li>
 *   <li>the cross is the pivot; dragging it leaves the picture where it is</li>
 * </ul>
 * Every gesture is ONE undo step. While a gesture is in flight the real clip is left alone and the
 * in-progress values are streamed to the preview worker ({@link TimelineRenderer#showLiveProperties}),
 * which is what keeps dragging live without re-sending the timeline. If the clip has keyframes the
 * gesture edits the keyframe at the playhead, inserting one first (from the current interpolated look)
 * when there is none - otherwise interpolation would overwrite the change.
 * <p>
 * The overlay lives OUTSIDE the scaled render pane so handles keep a constant on-screen size and
 * aren't clipped to the canvas; canvas pixels are converted with the pane's own scene transform.
 */
public final class PreviewGizmo {

    /** What the editor has to provide; EditorWindow implements it. */
    public interface Host {
        Timeline timeline();
        float currentTime();
        boolean isPlaying();
        /** The clip the properties panel edits, or null. */
        Clip primarySelectedClip();
        /** Select exactly this clip (updates the timeline and the properties panel). */
        void selectClip(Clip clip);
        /** Runs redo now and records one undo step. */
        void commit(String name, Runnable redo, Runnable undo);
        /** A clip's data changed outside a gesture (commit, undo, redo, cancel): refresh timeline knots, save, redraw. */
        void clipChanged(Clip clip);
        /** The project's Fonts folder (imported fonts), so a text clip's box is measured with the font the preview draws. */
        String fontsDirectory();
        /**
         * A clip that follows an object (motion tracking) was moved by (dx, dy) canvas pixels and scaled: moves its whole track with it.
         * The clip is as it was before the gesture. False = it follows nothing, nothing was done.
         */
        default boolean moveTracked(Clip clip, double dx, double dy, double scaleX, double scaleY) { return false; }
        /** Which clip mask the canvas is editing (set by the Mask panel); while one is, {@link MaskGizmo} owns the canvas. */
        com.vanvatcorporation.doubleclips.ui.MaskEditState maskEdit();
    }

    private static final double HANDLE_RADIUS = 5.5;
    private static final double HANDLE_HIT = 10;
    private static final double ROTATE_OFFSET = 30;
    private static final float MIN_SCALE_FACTOR = 0.02f;
    /** Edge handles only appear when the edge is at least this long on screen (they'd sit on the corners otherwise). */
    private static final double EDGE_MIN_SCREEN_LENGTH = 40;
    private static final double EDGE_HIT = 9;
    private static final double PIVOT_HIT = 14;
    /** Snapping pulls within this many SCREEN pixels, so it feels the same at any preview zoom. */
    private static final double SNAP_SCREEN_PX = 7;

    // Handle ids: 0-3 are the corners (TL, TR, BR, BL), 4-7 the edge midpoints (top, right, bottom, left).
    private static final int H_TOP = 4, H_RIGHT = 5, H_BOTTOM = 6, H_LEFT = 7;
    private static final int HANDLE_ROTATE = 100, HANDLE_PIVOT = 101;
    private static final Color BOX_COLOR = Color.WHITE, PERSPECTIVE_COLOR = Color.web("#ffb340");

    private enum Mode { NONE, MOVE, SCALE, ROTATE, CORNERS, PIVOT }

    private final Host host;
    private final TimelineRenderer renderer;
    private final Pane renderPane;
    private final VideoSettings settings;
    // The overlay only draws and takes input over the canvas; it must never ask for room. A plain Pane sizes itself
    // to its children, and handles dragged far outside the picture used to make the whole preview (and so the side
    // panels) change size.
    private final Pane overlay = new Pane() {
        @Override protected double computePrefWidth(double height) { return 0; }
        @Override protected double computePrefHeight(double width) { return 0; }
        @Override protected double computeMinWidth(double height) { return 0; }
        @Override protected double computeMinHeight(double width) { return 0; }
    };

    private final Polygon outline = new Polygon();
    /** The boxes of followed objects (motion tracking) whose clip asks for it, also while playing. */
    private final javafx.scene.shape.Path trackers = new javafx.scene.shape.Path();
    private final Circle[] corners = new Circle[4];
    private final Rectangle[] edges = new Rectangle[4];
    private final Line guideV = new Line();
    private final Line guideH = new Line();
    private final Circle rotateHandle = new Circle(HANDLE_RADIUS + 1);
    private final Line rotateStem = new Line();
    private final Label info = new Label();
    /** The pivot: a ring with a cross. */
    private final javafx.scene.shape.Path pivotMark = new javafx.scene.shape.Path();
    private final Circle pivotRing = new Circle(8, Color.web("#00000059"));
    /** Shape + handles of the clip mask being edited (see MaskEditState); replaces the clip's own box while it is up. */
    private final MaskGizmo maskGizmo;

    // ── gesture state ────────────────────────────────────────────────────
    private Mode mode = Mode.NONE;
    private Clip target;
    private VideoProperties basis;           // the values the gesture started from (static or keyframe)
    private VideoProperties live;            // the values currently shown
    private int keyIndex = -1;               // keyframe being edited, or -1
    private boolean keyframeInserted = false;
    private KeyframesSnapshot before;                 // everything the gesture can touch, as it was at press
    private Point2D pressCanvas;
    private int draggedHandle = -1;
    private double[] startQuad;
    private double startAngle;
    private double[] startCenter;
    private boolean pinching;
    private boolean changed;
    // Snapping: the lines a gesture can snap to (canvas edges/centre + other visible clips), fixed at press,
    // and the guide currently being shown (NaN = none).
    private final List<Double> snapXs = new ArrayList<>();
    private final List<Double> snapYs = new ArrayList<>();
    private double guideX = Double.NaN, guideY = Double.NaN;

    public PreviewGizmo(Host host, TimelineRenderer renderer, VideoSettings settings) {
        this.host = host;
        this.renderer = renderer;
        this.renderPane = renderer.getRenderPane();
        this.settings = settings;

        overlay.setPickOnBounds(true);
        overlay.setStyle("-fx-background-color: transparent;");

        outline.setFill(Color.TRANSPARENT);
        outline.setStroke(Color.WHITE);
        outline.setStrokeWidth(1.5);
        outline.getStrokeDashArray().setAll(6.0, 4.0);
        outline.setMouseTransparent(true);

        for (int i = 0; i < 4; i++) {
            Circle c = new Circle(HANDLE_RADIUS, Color.WHITE);
            c.setStroke(Color.web("#00000066"));
            c.setMouseTransparent(true);
            corners[i] = c;
        }
        for (int i = 0; i < 4; i++) {
            Rectangle r = new Rectangle(14, 6);
            r.setArcWidth(6);
            r.setArcHeight(6);
            r.setFill(Color.WHITE);
            r.setStroke(Color.web("#00000066"));
            r.setMouseTransparent(true);
            edges[i] = r;
        }
        for (Line g : new Line[]{guideV, guideH}) {
            g.setStroke(Color.web("#ff3d9a"));
            g.setStrokeWidth(1);
            g.setMouseTransparent(true);
            g.setVisible(false);
        }
        rotateHandle.setFill(Color.WHITE);
        rotateHandle.setStroke(Color.web("#00000066"));
        rotateHandle.setMouseTransparent(true);
        rotateStem.setStroke(Color.WHITE);
        rotateStem.setStrokeWidth(1.2);
        rotateStem.setStrokeLineCap(StrokeLineCap.ROUND);
        rotateStem.setMouseTransparent(true);

        info.setStyle("-fx-background-color: #000000a0; -fx-text-fill: white; -fx-padding: 4 8; "
                + "-fx-background-radius: 6; -fx-font-family: monospace; -fx-font-size: 11px; -fx-text-alignment: center;");
        info.setMouseTransparent(true);

        trackers.setFill(null);
        trackers.setStroke(Color.web("#ffcc00"));
        trackers.setStrokeWidth(2);
        trackers.setMouseTransparent(true);
        trackers.setManaged(false);
        overlay.getChildren().addAll(trackers, guideV, guideH, outline, rotateStem, rotateHandle);
        overlay.getChildren().addAll(edges);
        overlay.getChildren().addAll(corners);
        pivotRing.setStroke(PERSPECTIVE_COLOR);
        pivotRing.setStrokeWidth(2);
        pivotMark.setStroke(PERSPECTIVE_COLOR);
        pivotMark.setStrokeWidth(2);
        for (javafx.scene.shape.Shape s : new javafx.scene.shape.Shape[]{pivotRing, pivotMark}) {
            s.setMouseTransparent(true);
            overlay.getChildren().add(s);
        }
        GizmoMode.setOnChange(this::refresh);
        overlay.getChildren().add(info);
        setShapesVisible(false);
        maskGizmo = new MaskGizmo(overlay, host, renderer, settings,
                c -> flatQuad(c, resolve(c, host.currentTime())),   // a mask works in the clip's own box
                this::toOverlay, this::canvasPoint, this::screenScale);

        overlay.addEventHandler(MouseEvent.MOUSE_PRESSED, this::onPressed);
        overlay.addEventHandler(MouseEvent.MOUSE_DRAGGED, this::onDragged);
        overlay.addEventHandler(MouseEvent.MOUSE_RELEASED, this::onReleased);
        overlay.addEventHandler(MouseEvent.MOUSE_MOVED, this::onMoved);
        overlay.addEventHandler(ZoomEvent.ZOOM_STARTED, this::onZoomStarted);
        overlay.addEventHandler(ZoomEvent.ZOOM, this::onZoom);
        overlay.addEventHandler(ZoomEvent.ZOOM_FINISHED, e -> {
            if (pinching) {
                pinching = false;
                finishGesture();
            }
        });
        overlay.setFocusTraversable(true);
        overlay.addEventHandler(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE && (mode != Mode.NONE || maskGizmo.gestureActive())) {
                pinching = false;
                cancel();
                e.consume();
            }
        });
    }

    public Pane getNode() {
        return overlay;
    }

    // ── drawing ──────────────────────────────────────────────────────────

    /** Redraws the box for the selected clip at the playhead. Cheap; call whenever time, selection or layout changes. */
    public void refresh() {
        refreshTrackers();
        refreshBox();
    }

    private void refreshTrackers() {
        MotionTrackApply.Stage stage = new MotionTrackApply.Stage(settings.videoWidth, settings.videoHeight, settings.isStretchToFull(), settings.frameRate);
        List<javafx.scene.shape.PathElement> lines = new ArrayList<>();
        for (double[] q : MotionTrackApply.shownBoxes(host.timeline(), host.currentTime(), stage)) {
            for (int i = 0; i < 4; i++) {
                Point2D o = toOverlay(q[i * 2], q[i * 2 + 1]);
                lines.add(i == 0 ? new javafx.scene.shape.MoveTo(o.getX(), o.getY()) : new javafx.scene.shape.LineTo(o.getX(), o.getY()));
            }
            lines.add(new javafx.scene.shape.ClosePath());
        }
        if (!lines.isEmpty() || !trackers.getElements().isEmpty()) trackers.getElements().setAll(lines);
    }

    private void refreshBox() {
        Clip clip = mode != Mode.NONE ? target : host.primarySelectedClip();
        if (clip == null || !isVisual(clip) || !isActive(clip, host.currentTime())) {
            setShapesVisible(false);
            maskGizmo.hide();
            return;
        }
        // A mask is being edited: its shape and handles take the canvas instead of the clip's own box.
        if (mode == Mode.NONE && maskGizmo.editing(clip)) {
            setShapesVisible(false);
            maskGizmo.refresh(clip);
            return;
        }
        maskGizmo.hide();
        VideoProperties p = (mode != Mode.NONE && live != null) ? live : resolve(clip, host.currentTime());
        double[] quad = quadFor(clip, p);
        if (quad == null) {
            setShapesVisible(false);
            return;
        }

        double[] s = new double[8];
        for (int i = 0; i < 4; i++) {
            Point2D o = toOverlay(quad[i * 2], quad[i * 2 + 1]);
            s[i * 2] = o.getX();
            s[i * 2 + 1] = o.getY();
        }
        outline.getPoints().setAll(s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7]);

        GizmoMode kind = GizmoMode.of(clip);
        boolean bending = kind == GizmoMode.PERSPECTIVE;
        Color color = bending ? PERSPECTIVE_COLOR : BOX_COLOR;
        outline.setStroke(color);
        for (Circle c : corners) c.setFill(color);
        for (Rectangle r : edges) r.setFill(color);
        boolean transformable = (clip.type != ClipType.TEXT || gpuText(clip)); // legacy text is move-only
        for (int i = 0; i < 4; i++) {
            corners[i].setCenterX(s[i * 2]);
            corners[i].setCenterY(s[i * 2 + 1]);
            corners[i].setVisible(transformable);
        }
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            double ex = s[j * 2] - s[i * 2], ey = s[j * 2 + 1] - s[i * 2 + 1];
            boolean show = transformable && Math.hypot(ex, ey) >= EDGE_MIN_SCREEN_LENGTH;
            edges[i].setVisible(show);
            if (show) {
                double mx = (s[i * 2] + s[j * 2]) / 2, my = (s[i * 2 + 1] + s[j * 2 + 1]) / 2;
                edges[i].setX(mx - edges[i].getWidth() / 2);
                edges[i].setY(my - edges[i].getHeight() / 2);
                edges[i].setRotate(Math.toDegrees(Math.atan2(ey, ex))); // the pill lies along its edge
            }
        }
        if (transformable) {
            double[] h = rotateHandleScreen(s);
            double mx = (s[0] + s[2]) / 2, my = (s[1] + s[3]) / 2;
            rotateStem.setStartX(mx);
            rotateStem.setStartY(my);
            rotateStem.setEndX(h[0]);
            rotateStem.setEndY(h[1]);
            rotateHandle.setCenterX(h[0]);
            rotateHandle.setCenterY(h[1]);
        }
        rotateStem.setVisible(transformable && !bending);
        rotateHandle.setVisible(transformable && !bending);
        outline.setVisible(true);
        showPivot(transformable ? pivotOnScreen(clip, p) : null);

        refreshGuides();

        if (mode != Mode.NONE && live != null) {
            if (mode == Mode.PIVOT) {
                info.setText(I18n.f("Pivot X: %.2f | Pivot Y: %.2f", live.valuePivotX, live.valuePivotY));
            } else if (mode == Mode.CORNERS) {
                int corner = draggedHandle < 4 ? draggedHandle : draggedHandle - H_TOP;
                float[] c = live.perspective();
                info.setText(I18n.f("Perspective X: %.2f | Y: %.2f", c[corner * 2], c[corner * 2 + 1]));
            } else info.setText(I18n.f("Pos X: %.0f | Pos Y: %.0f%nScale X: %.2f | Scale Y: %.2f | Rot: %.1f",
                    live.valuePosX, live.valuePosY, live.valueScaleX, live.valueScaleY, live.valueRot));
            info.applyCss();
            info.autosize();
            info.setLayoutX(Math.max(8, overlay.getWidth() / 2 - info.prefWidth(-1) / 2));
            info.setLayoutY(Math.max(8, overlay.getHeight() - info.prefHeight(-1) - 12));
            info.setVisible(true);
        } else {
            info.setVisible(false);
        }
    }

    private Point2D pivotOnScreen(Clip clip, VideoProperties p) {
        double[] q = flatQuad(clip, p);
        if (q == null) return null;
        double x = p.valuePivotX, y = p.valuePivotY;
        return toOverlay(q[0] + x * (q[2] - q[0]) + y * (q[6] - q[0]), q[1] + x * (q[3] - q[1]) + y * (q[7] - q[1]));
    }

    private void showPivot(Point2D at) {
        pivotRing.setVisible(at != null);
        pivotMark.setVisible(at != null);
        if (at == null) return;
        pivotRing.setCenterX(at.getX());
        pivotRing.setCenterY(at.getY());
        pivotMark.getElements().setAll(
                new javafx.scene.shape.MoveTo(at.getX() - 13, at.getY()), new javafx.scene.shape.LineTo(at.getX() + 13, at.getY()),
                new javafx.scene.shape.MoveTo(at.getX(), at.getY() - 13), new javafx.scene.shape.LineTo(at.getX(), at.getY() + 13));
    }

    private void setShapesVisible(boolean v) {
        if (!v) showPivot(null);
        outline.setVisible(v);
        rotateStem.setVisible(v);
        rotateHandle.setVisible(v);
        for (Circle c : corners) c.setVisible(v);
        for (Rectangle r : edges) r.setVisible(v);
        guideV.setVisible(false);
        guideH.setVisible(false);
        info.setVisible(false);
    }

    /** Snap guides: a line across the whole canvas through the coordinate the gesture is snapped to. */
    private void refreshGuides() {
        boolean showX = mode != Mode.NONE && !Double.isNaN(guideX);
        boolean showY = mode != Mode.NONE && !Double.isNaN(guideY);
        if (showX) {
            Point2D a = toOverlay(guideX, 0), b = toOverlay(guideX, settings.videoHeight);
            guideV.setStartX(a.getX());
            guideV.setStartY(a.getY());
            guideV.setEndX(b.getX());
            guideV.setEndY(b.getY());
        }
        if (showY) {
            Point2D a = toOverlay(0, guideY), b = toOverlay(settings.videoWidth, guideY);
            guideH.setStartX(a.getX());
            guideH.setStartY(a.getY());
            guideH.setEndX(b.getX());
            guideH.setEndY(b.getY());
        }
        guideV.setVisible(showX);
        guideH.setVisible(showY);
    }

    /** The rotate handle sits ROTATE_OFFSET px beyond the middle of the top edge, away from the clip's centre. */
    private double[] rotateHandleScreen(double[] s) {
        double mx = (s[0] + s[2]) / 2, my = (s[1] + s[3]) / 2;
        double cx = (s[0] + s[4]) / 2, cy = (s[1] + s[5]) / 2;
        double dx = mx - cx, dy = my - cy;
        double len = Math.hypot(dx, dy);
        if (len < 1e-3) return new double[]{mx, my - ROTATE_OFFSET};
        return new double[]{mx + dx / len * ROTATE_OFFSET, my + dy / len * ROTATE_OFFSET};
    }

    // ── mouse ────────────────────────────────────────────────────────────

    private void onMoved(MouseEvent e) {
        if (mode != Mode.NONE || host.isPlaying()) return;
        Clip sel = host.primarySelectedClip();
        if (sel != null && isVisual(sel) && isActive(sel, host.currentTime()) && maskGizmo.editing(sel)) {
            Cursor c = maskGizmo.cursorAt(sel, e);
            if (c != Cursor.DEFAULT) { overlay.setCursor(c); return; }
        } else if (sel != null && isVisual(sel) && isActive(sel, host.currentTime())) {
            int handle = handleAt(sel, e.getX(), e.getY());
            if (handle == HANDLE_ROTATE || handle == HANDLE_PIVOT) {
                overlay.setCursor(Cursor.HAND);
                return;
            }
            if (handle >= 0) {
                overlay.setCursor(GizmoMode.of(sel) == GizmoMode.PERSPECTIVE ? Cursor.CROSSHAIR : cursorForHandle(sel, handle));
                return;
            }
        }
        List<Clip> hits = hitsAt(canvasPoint(e));
        overlay.setCursor(hits.isEmpty() ? Cursor.DEFAULT : Cursor.MOVE);
    }

    private void onPressed(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY || host.isPlaying() || mode != Mode.NONE) return;
        float time = host.currentTime();
        Point2D canvasPoint = canvasPoint(e);

        Clip sel = host.primarySelectedClip();
        // Mask editing: a press on the mask's handles or inside the clip belongs to the mask.
        if (sel != null && isVisual(sel) && isActive(sel, time) && maskGizmo.editing(sel) && maskGizmo.onPressed(sel, e)) {
            overlay.requestFocus();
            e.consume();
            return;
        }
        Mode startMode = Mode.NONE;
        int handleHit = -1;
        Clip chosen = null;

        if (sel != null && isVisual(sel) && isActive(sel, time) && (sel.type != ClipType.TEXT || gpuText(sel))
                && !maskGizmo.editing(sel)) {
            int handle = handleAt(sel, e.getX(), e.getY());
            if (handle == HANDLE_ROTATE) {
                startMode = Mode.ROTATE;
                chosen = sel;
            } else if (handle == HANDLE_PIVOT) {
                startMode = Mode.PIVOT;
                chosen = sel;
            } else if (handle >= 0) {
                startMode = GizmoMode.of(sel) == GizmoMode.PERSPECTIVE ? Mode.CORNERS : Mode.SCALE;
                handleHit = handle;
                chosen = sel;
            }
        }
        if (chosen == null) {
            List<Clip> hits = hitsAt(canvasPoint);
            if (hits.isEmpty()) return;
            // Dragging inside the selected clip never grabs one stacked above it.
            chosen = (sel != null && hits.contains(sel)) ? sel : hits.get(0);
            startMode = Mode.MOVE;
            if (chosen != sel) host.selectClip(chosen);
        }

        overlay.requestFocus();
        beginGesture(chosen, startMode, canvasPoint, handleHit);
        e.consume();
    }

    private void onDragged(MouseEvent e) {
        if (maskGizmo.gestureActive()) {
            maskGizmo.onDragged(e);
            e.consume();
            return;
        }
        if (mode == Mode.NONE || pinching) return;
        Point2D p = canvasPoint(e);
        switch (mode) {
            case MOVE: {
                double dx = p.getX() - pressCanvas.getX();
                double dy = p.getY() - pressCanvas.getY();
                boolean lockedX = false, lockedY = false;
                if (e.isShiftDown()) {
                    if (Math.abs(dx) >= Math.abs(dy)) { dy = 0; lockedY = true; } else { dx = 0; lockedX = true; }
                }
                VideoProperties v = new VideoProperties(basis);
                v.valuePosX = basis.valuePosX + (float) dx;
                v.valuePosY = basis.valuePosY + (float) dy;
                clearGuides();
                if (snapEnabled(e)) snapMove(v, !lockedX, !lockedY);
                show(v);
                break;
            }
            case SCALE:
                clearGuides();
                scaleTo(p, e.isAltDown(), snapEnabled(e));
                break;
            case ROTATE:
                rotateTo(p);
                break;
            case CORNERS:
                clearGuides();
                pullCorners(p, snapEnabled(e));
                break;
            case PIVOT:
                movePivot(p, snapEnabled(e));
                break;
            default:
                break;
        }
        e.consume();
    }

    private void onReleased(MouseEvent e) {
        if (maskGizmo.gestureActive()) {
            maskGizmo.onReleased();
            e.consume();
            return;
        }
        if (mode == Mode.NONE) return;
        finishGesture();
        e.consume();
    }

    // ── trackpad pinch ───────────────────────────────────────────────────

    private void onZoomStarted(ZoomEvent e) {
        if (host.isPlaying() || mode != Mode.NONE) return;
        Clip sel = host.primarySelectedClip();
        if (sel == null || (sel.type == ClipType.TEXT && !gpuText(sel)) || !isVisual(sel) || !isActive(sel, host.currentTime())) return;
        beginGesture(sel, Mode.SCALE, new Point2D(0, 0), -1);
        pinching = true;
        e.consume();
    }

    private void onZoom(ZoomEvent e) {
        if (!pinching || mode != Mode.SCALE) return;
        double f = Math.max(MIN_SCALE_FACTOR, e.getTotalZoomFactor());
        scaleAboutCenter((float) f);
        e.consume();
    }

    // ── gesture lifecycle ────────────────────────────────────────────────

    private void beginGesture(Clip clip, Mode startMode, Point2D canvasPoint, int handle) {
        this.target = clip;
        this.mode = startMode;
        this.pressCanvas = canvasPoint;
        this.draggedHandle = handle;
        clearGuides();
        collectSnapLines(clip);
        this.changed = false;
        this.keyframeInserted = false;
        this.before = KeyframesSnapshot.of(clip);

        float time = host.currentTime();
        VideoProperties resolved = resolve(clip, time);
        // The gesture starts from the clip's full look at the playhead. Transform properties that are animated
        // are edited in a keyframe of their own at the playhead (found here, or inserted on the first real
        // change); the others are plain values.
        basis = new VideoProperties(resolved);
        keyIndex = -1;
        if (hasAnimatedTransform(clip)) {
            Keyframe at = clip.keyframes.getKeyframeAtTime(clip, time);
            if (at != null && holdsAnimatedTransform(clip, at)) keyIndex = clip.keyframes.keyframes.indexOf(at);
        }
        live = new VideoProperties(basis);

        startQuad = quadFor(clip, resolved);
        if (startQuad != null) {
            startCenter = new double[]{(startQuad[0] + startQuad[4]) / 2, (startQuad[1] + startQuad[5]) / 2};
            startAngle = Math.atan2(pressCanvas.getY() - startCenter[1], pressCanvas.getX() - startCenter[0]);
        }
    }

    /** Pushes in-progress values to the preview; the first real change also inserts the keyframe if one is needed. */
    private void show(VideoProperties v) {
        if (target == null) return;
        if (!changed && sameTransform(v, basis)) {
            live = v;
            refresh();
            return;
        }
        if (!changed) {
            changed = true;
            if (keyIndex < 0 && hasAnimatedTransform(target)) insertKeyframe();
        }
        live = v;
        renderer.showLiveProperties(target, v, keyIndex, host.currentTime());
        refresh();
    }

    /** The properties a gesture moves, scales or rotates; each is animated on its own. */
    private static final ValueType[] TRANSFORM = {
            ValueType.PosX, ValueType.PosY, ValueType.Rot, ValueType.ScaleX, ValueType.ScaleY, ValueType.PivotX, ValueType.PivotY,
            ValueType.PerspX0, ValueType.PerspY0, ValueType.PerspX1, ValueType.PerspY1, ValueType.PerspX2, ValueType.PerspY2, ValueType.PerspX3, ValueType.PerspY3
    };

    private static boolean hasAnimatedTransform(Clip clip) {
        for (ValueType t : TRANSFORM) if (clip.keyframes.isAnimated(t)) return true;
        return false;
    }

    /** Does the keyframe hold every transform property that is animated (so the gesture can edit it alone)? */
    private static boolean holdsAnimatedTransform(Clip clip, Keyframe k) {
        for (ValueType t : TRANSFORM) if (clip.keyframes.isAnimated(t) && !k.holds(t)) return false;
        return true;
    }

    /**
     * Keys the animated transform properties at the playhead from the gesture's starting look (gesture-owned;
     * undo removes it): the keyframe already there takes over the ones it lacks, otherwise a new one is added.
     */
    private void insertKeyframe() {
        Clip clip = target;
        float time = host.currentTime();
        for (ValueType t : TRANSFORM) {
            if (clip.keyframes.isAnimated(t)) clip.keyframes.setKey(clip, time, t, basis.getValue(t), settings.frameRate);
        }
        keyIndex = clip.keyframes.keyframes.indexOf(clip.keyframes.getKeyframeAtTime(clip, time));
        keyframeInserted = true;
        // The worker has to see the new keyframe before any live patch addresses it by index.
        renderer.syncWorker(time);
        host.clipChanged(clip);
    }

    private void finishGesture() {
        if (mode == Mode.NONE || target == null) {
            mode = Mode.NONE;
            return;
        }
        Clip clip = target;
        KeyframesSnapshot start = before;
        VideoProperties finalValues = live, from = basis;
        boolean wasChanged = changed, pivot = mode == Mode.PIVOT;
        int finalKey = keyIndex;
        mode = Mode.NONE;
        target = null;
        live = null;
        draggedHandle = -1;
        clearGuides();

        if (!wasChanged || finalValues == null) {
            refresh();
            return;
        }

        // Make the clip hold the final values, then capture them as the "after" state.
        if (pivot) writePivot(clip, from, finalValues, host.currentTime());
        else TimelineRenderer.writeProperties(clip, finalValues, finalKey);
        KeyframesSnapshot moved = KeyframesSnapshot.of(clip);
        start.restore(clip);                       // commit() runs redo, which puts "end" back
        if (!pivot && finalValues.valueRot == from.valueRot && java.util.Arrays.equals(finalValues.perspective(), from.perspective()) && host.moveTracked(clip, finalValues.valuePosX - from.valuePosX, finalValues.valuePosY - from.valuePosY,
                from.valueScaleX == 0f ? 1 : finalValues.valueScaleX / from.valueScaleX, from.valueScaleY == 0f ? 1 : finalValues.valueScaleY / from.valueScaleY)) {
            moved = KeyframesSnapshot.of(clip);
            start.restore(clip);
        }
        final KeyframesSnapshot end = moved;
        host.commit((pivot ? "Pivot: " : "Move/Transform: ") + clip.getClipName(), () -> {
            end.restore(clip);
            host.clipChanged(clip);
        }, () -> {
            start.restore(clip);
            host.clipChanged(clip);
        });
        refresh();
    }

    /** Escape: drop the gesture and put everything back. */
    public void cancel() {
        if (maskGizmo.gestureActive()) {
            maskGizmo.cancel();
            return;
        }
        if (mode == Mode.NONE || target == null) return;
        Clip clip = target;
        KeyframesSnapshot start = before;
        mode = Mode.NONE;
        target = null;
        live = null;
        clearGuides();
        start.restore(clip);
        host.clipChanged(clip);
        refresh();
    }

    // ── transform maths ──────────────────────────────────────────────────

    /**
     * Scale from a handle. A corner scales both axes uniformly; an edge handle stretches just that edge's
     * axis (in the clip's own rotated frame). The opposite handle stays where it is - or, with Alt held,
     * the clip's centre does.
     */
    private void scaleTo(Point2D p, boolean fromCenter, boolean snapping) {
        if (startQuad == null || draggedHandle < 0) return;
        double[] grabbed = handlePoint(startQuad, draggedHandle);
        double[] anchor = fromCenter ? startCenter : handlePoint(startQuad, oppositeHandle(draggedHandle));
        double vx = grabbed[0] - anchor[0], vy = grabbed[1] - anchor[1];
        double len2 = vx * vx + vy * vy;
        if (len2 < 1e-3) return;
        // How far along anchor -> grabbed handle the pointer is: 1 = unchanged, 2 = twice as big.
        double f = ((p.getX() - anchor[0]) * vx + (p.getY() - anchor[1]) * vy) / len2;
        f = Math.max(MIN_SCALE_FACTOR, f);
        if (snapping) f = Math.max(MIN_SCALE_FACTOR, snapAlong(anchor[0], anchor[1], vx, vy, f));

        VideoProperties v = new VideoProperties(basis);
        if (draggedHandle < 4) {
            v.valueScaleX = basis.valueScaleX * (float) f;
            v.valueScaleY = basis.valueScaleY * (float) f;
        } else if (draggedHandle == H_TOP || draggedHandle == H_BOTTOM) {
            v.valueScaleY = basis.valueScaleY * (float) f;
        } else {
            v.valueScaleX = basis.valueScaleX * (float) f;
        }
        anchorPoint(v, fromCenter ? -1 : oppositeHandle(draggedHandle), anchor[0], anchor[1]);
        show(v);
    }

    /** Perspective: the grabbed corner (or both corners of the grabbed edge) follows the pointer, as far as the picture can still be drawn. */
    private void pullCorners(Point2D p, boolean snapping) {
        double[] flat = flatQuad(target, basis);
        if (startQuad == null || flat == null || draggedHandle < 0) return;
        double dx = p.getX() - pressCanvas.getX(), dy = p.getY() - pressCanvas.getY();
        int first = draggedHandle < 4 ? draggedHandle : draggedHandle - H_TOP, second = draggedHandle < 4 ? first : (first + 1) % 4;
        if (snapping && first == second) {
            double threshold = SNAP_SCREEN_PX / screenScale(), x = startQuad[first * 2] + dx, y = startQuad[first * 2 + 1] + dy;
            double lineX = nearest(snapXs, x), lineY = nearest(snapYs, y);
            if (Math.abs(lineX - x) <= threshold) { dx += lineX - x; guideX = lineX; }
            if (Math.abs(lineY - y) <= threshold) { dy += lineY - y; guideY = lineY; }
        }
        double[] step = Perspective.boxStep(flat, dx, dy);
        if (step == null) return;
        float[] c = basis.perspective();
        for (int i : first == second ? new int[]{first} : new int[]{first, second}) {
            c[i * 2] += (float) step[0];
            c[i * 2 + 1] += (float) step[1];
        }
        if (!Perspective.drawable(c)) { clearGuides(); return; }
        VideoProperties v = new VideoProperties(basis);
        v.setPerspective(c);
        show(v);
    }

    private static double nearest(List<Double> lines, double at) {
        double best = Double.MAX_VALUE;
        for (double line : lines) if (Math.abs(line - at) < Math.abs(best - at)) best = line;
        return best;
    }

    /** The pivot follows the pointer inside the box; the position changes with it so that the picture stays where it is. */
    private void movePivot(Point2D p, boolean snapping) {
        double[] flat = flatQuad(target, basis);
        double[] step = flat == null ? null : Perspective.boxStep(flat, p.getX() - pressCanvas.getX(), p.getY() - pressCanvas.getY());
        if (step == null) return;
        VideoProperties v = new VideoProperties(basis);
        double w = Math.hypot(flat[2] - flat[0], flat[3] - flat[1]) * screenScale(), h = Math.hypot(flat[6] - flat[0], flat[7] - flat[1]) * screenScale();
        v.valuePivotX = pivotAt(basis.valuePivotX + step[0], snapping ? SNAP_SCREEN_PX / Math.max(1, w) : 0);
        v.valuePivotY = pivotAt(basis.valuePivotY + step[1], snapping ? SNAP_SCREEN_PX / Math.max(1, h) : 0);
        double[] moved = flatQuad(target, v);
        v.valuePosX += (float) (flat[0] - moved[0]);
        v.valuePosY += (float) (flat[1] - moved[1]);
        live = v;               // the picture doesn't change, so there is nothing to send to the renderer
        changed = v.valuePivotX != basis.valuePivotX || v.valuePivotY != basis.valuePivotY;
        refresh();
    }

    private static float pivotAt(double at, double snap) {
        for (double stop : new double[]{0, 0.5, 1}) if (Math.abs(at - stop) <= snap) return (float) stop;
        return (float) Math.max(0, Math.min(1, at));
    }

    /** The new pivot, and the position that goes with it: for the whole clip (every position keyframe moves along), or as a keyframe where the pivot is animated. */
    private void writePivot(Clip clip, VideoProperties from, VideoProperties to, float time) {
        float dx = to.valuePosX - from.valuePosX, dy = to.valuePosY - from.valuePosY;
        boolean keyed = clip.keyframes.isAnimated(ValueType.PivotX) || clip.keyframes.isAnimated(ValueType.PivotY);
        if (keyed) {
            for (ValueType t : new ValueType[]{ValueType.PivotX, ValueType.PivotY, ValueType.PosX, ValueType.PosY}) {
                if (clip.keyframes.isAnimated(t)) clip.keyframes.setKey(clip, time, t, to.getValue(t), settings.frameRate);
                else clip.videoProperties.setValue(clip.videoProperties.getValue(t) + to.getValue(t) - from.getValue(t), t);
            }
            return;
        }
        clip.videoProperties.valuePivotX = to.valuePivotX;
        clip.videoProperties.valuePivotY = to.valuePivotY;
        clip.videoProperties.valuePosX += dx;
        clip.videoProperties.valuePosY += dy;
        for (Keyframe k : clip.keyframes.keyframes) {
            if (k.value == null) continue;
            k.value.valuePivotX = to.valuePivotX;
            k.value.valuePivotY = to.valuePivotY;
            k.value.valuePosX += dx;
            k.value.valuePosY += dy;
        }
    }

    /** Pinch: uniform scale that keeps the clip's centre where it is. */
    private void scaleAboutCenter(float factor) {
        if (startQuad == null) return;
        VideoProperties v = new VideoProperties(basis);
        v.valueScaleX = basis.valueScaleX * factor;
        v.valueScaleY = basis.valueScaleY * factor;
        double[] q = quadFor(target, v);
        if (q == null) return;
        double cx = (q[0] + q[4]) / 2, cy = (q[1] + q[5]) / 2;
        v.valuePosX += (float) (startCenter[0] - cx);
        v.valuePosY += (float) (startCenter[1] - cy);
        show(v);
    }

    /** Shifts PosX/PosY so that {@code handle} of the new quad (-1 = its centre) lands on (ax, ay). */
    private void anchorPoint(VideoProperties v, int handle, double ax, double ay) {
        double[] q = quadFor(target, v);
        if (q == null) return;
        double[] pt = handle < 0 ? centerOf(q) : handlePoint(q, handle);
        v.valuePosX += (float) (ax - pt[0]);
        v.valuePosY += (float) (ay - pt[1]);
    }

    /** Rotation about the clip's visual centre (the pivot is left alone), with 90-degree snapping. */
    private void rotateTo(Point2D p) {
        if (startQuad == null) return;
        double angle = Math.atan2(p.getY() - startCenter[1], p.getX() - startCenter[0]);
        double deltaDeg = Math.toDegrees(angle - startAngle);

        float rot = basis.valueRot + (float) deltaDeg;
        rot = ((rot + 360f) % 720f + 720f) % 720f - 360f;     // Android's [-360, 360) wrap
        float snap = Constants.CANVAS_ROTATE_SNAP_DEGREE;
        float nearest = Math.round(rot / snap) * snap;
        if (Math.abs(rot - nearest) <= Constants.CANVAS_ROTATE_SNAP_THRESHOLD_DEGREE) rot = nearest;

        VideoProperties v = new VideoProperties(basis);
        v.valueRot = rot;
        double[] q = quadFor(target, v);
        if (q != null) {
            double cx = (q[0] + q[4]) / 2, cy = (q[1] + q[5]) / 2;
            v.valuePosX += (float) (startCenter[0] - cx);
            v.valuePosY += (float) (startCenter[1] - cy);
        }
        show(v);
    }

    private static boolean sameTransform(VideoProperties a, VideoProperties b) {
        return a.valuePosX == b.valuePosX && a.valuePosY == b.valuePosY && a.valueRot == b.valueRot
                && a.valueScaleX == b.valueScaleX && a.valueScaleY == b.valueScaleY
                && java.util.Arrays.equals(a.perspective(), b.perspective());
    }

    // ── geometry (same maths as OpenGLEdit.buildClipMvp / iOS ClipGeometry) ─

    /** A TEXT clip the preview worker draws (so its box can be computed and it can be scaled and rotated). */
    private boolean gpuText(Clip c) {
        return c.type == ClipType.TEXT && renderer.isGpuPreviewActive();
    }

    private static boolean isVisual(Clip c) {
        return c.type == ClipType.VIDEO || c.type == ClipType.IMAGE || c.type == ClipType.TEXT;
    }

    private static boolean isActive(Clip c, float t) {
        return t >= c.startTime && t < c.startTime + c.duration;
    }

    /**
     * The clip's full look at {@code t}: keyframe-interpolated when it has keyframes, static otherwise.
     * Every property is resolved (not just the transform) because a keyframe inserted by a gesture is
     * copied from this, and must not reset opacity, colour and the rest to their static values.
     */
    private static VideoProperties resolve(Clip clip, float t) {
        return clip.keyframes != null ? clip.keyframes.resolve(clip, t) : new VideoProperties(clip.videoProperties);
    }

    /** Canvas-pixel corners TL, TR, BR, BL as x0,y0,x1,y1,..., or null when the clip has no box. */
    private double[] quadFor(Clip clip, VideoProperties p) {
        return Perspective.bend(flatQuad(clip, p), p.perspective());
    }

    /** The same without the clip's perspective: its box. */
    private double[] flatQuad(Clip clip, VideoProperties p) {
        double baseW, baseH, posX = p.valuePosX, posY = p.valuePosY;
        if (clip.type == ClipType.TEXT) {
            if (gpuText(clip)) {
                // Same box the preview worker draws (TextLayoutEngine), centred on the canvas, then offset by
                // PosX/PosY - exactly OpenGLEdit.buildClipMvp's text rule.
                float[] box = com.vanvatcorporation.doubleclips.TextLayoutEngine.measure(
                        com.vanvatcorporation.doubleclips.TextStyle.of(clip, settings.videoWidth, host.fontsDirectory()));
                baseW = box[0];
                baseH = box[1];
                posX += (settings.videoWidth - baseW) / 2.0;
                posY += (settings.videoHeight - baseH) / 2.0;
            } else {
                // Legacy preview: only JavaFX knows how big the label is; its own bounds already include its transform.
                Bounds b = renderer.getClipViewBounds(clip);
                if (b == null || b.getWidth() <= 0) return null;
                return new double[]{b.getMinX(), b.getMinY(), b.getMaxX(), b.getMinY(),
                        b.getMaxX(), b.getMaxY(), b.getMinX(), b.getMaxY()};
            }
        } else {
            baseW = settings.isStretchToFull() ? settings.videoWidth : (clip.width > 0 ? clip.width : settings.videoWidth);
            baseH = settings.isStretchToFull() ? settings.videoHeight : (clip.height > 0 ? clip.height : settings.videoHeight);
        }
        double scaledW = baseW * p.valueScaleX;
        double scaledH = baseH * p.valueScaleY;
        double px = p.valuePivotX, py = p.valuePivotY;
        double pivotX = posX + px * baseW;
        double pivotY = posY + py * baseH;
        double theta = Math.toRadians(p.valueRot);
        double c = Math.cos(theta), s = Math.sin(theta);
        double[] out = new double[8];
        double[][] uv = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        for (int i = 0; i < 4; i++) {
            double x = (uv[i][0] - px) * scaledW;
            double y = (uv[i][1] - py) * scaledH;
            out[i * 2] = pivotX + x * c - y * s;
            out[i * 2 + 1] = pivotY + x * s + y * c;
        }
        return out;
    }

    /** Convex-quad hit test (works for mirrored and negative scales too). */
    private static boolean contains(Point2D p, double[] q) {
        double area = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            area += q[i * 2] * q[j * 2 + 1] - q[j * 2] * q[i * 2 + 1];
        }
        if (Math.abs(area) < 1) return false; // collapsed (scale 0)
        int sign = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            double cross = (q[j * 2] - q[i * 2]) * (p.getY() - q[i * 2 + 1]) - (q[j * 2 + 1] - q[i * 2 + 1]) * (p.getX() - q[i * 2]);
            int s = cross > 0 ? 1 : (cross < 0 ? -1 : 0);
            if (s == 0) continue;
            if (sign == 0) sign = s; else if (sign != s) return false;
        }
        return true;
    }

    /** Visual clips under a canvas point, topmost first (later tracks are drawn over earlier ones). */
    private List<Clip> hitsAt(Point2D canvasPoint) {
        List<Clip> hits = new ArrayList<>();
        Timeline tl = host.timeline();
        float t = host.currentTime();
        if (tl == null) return hits;
        for (int ti = tl.tracks.size() - 1; ti >= 0; ti--) {
            Track track = tl.tracks.get(ti);
            if (track == null) continue;
            for (int ci = track.clips.size() - 1; ci >= 0; ci--) {
                Clip clip = track.clips.get(ci);
                if (clip == null || !isVisual(clip) || !isActive(clip, t)) continue;
                double[] q = quadFor(clip, resolve(clip, t));
                if (q != null && contains(canvasPoint, q)) hits.add(clip);
            }
        }
        return hits;
    }

    /**
     * True when a press takes the pivot and not the box or a handle near it: it wins wherever it is nearer than the nearest handle, with less
     * room in a small box so that the box can still be moved. Right on top of a handle, its middle is the pivot's and the ring around it
     * the handle's. The same rule as on the phones (GizmoMath.takesPivot).
     */
    static boolean takesPivot(double[] s, double x, double y, double pivotX, double pivotY, double handleDistance, double full) {
        double reach = full, toHandle = Double.MAX_VALUE;
        for (int h = 0; h < 8; h++) {
            double[] at = handlePoint(s, h);
            toHandle = Math.min(toHandle, Math.hypot(at[0] - pivotX, at[1] - pivotY));
            if (h < 4) reach = Math.min(reach, Math.hypot(s[(h + 1) % 4 * 2] - s[h * 2], s[(h + 1) % 4 * 2 + 1] - s[h * 2 + 1]) * 0.25);
        }
        double distance = Math.hypot(x - pivotX, y - pivotY);
        if (distance > reach) return false;
        return toHandle < reach / 2 ? distance <= reach * 0.6 : distance <= handleDistance;
    }

    /** Which handle of {@code clip} is under an overlay point: 0-3 a corner, 4-7 an edge, HANDLE_ROTATE, HANDLE_PIVOT, or -1. */
    private int handleAt(Clip clip, double ox, double oy) {
        double[] quad = quadFor(clip, resolve(clip, host.currentTime()));
        if (quad == null) return -1;
        double[] s = new double[8];
        for (int i = 0; i < 4; i++) {
            Point2D o = toOverlay(quad[i * 2], quad[i * 2 + 1]);
            s[i * 2] = o.getX();
            s[i * 2 + 1] = o.getY();
        }
        GizmoMode kind = GizmoMode.of(clip);
        Point2D pivot = pivotOnScreen(clip, resolve(clip, host.currentTime()));
        double[] h = rotateHandleScreen(s);
        if (pivot != null) {
            double nearest = kind == GizmoMode.BOX ? Math.hypot(ox - h[0], oy - h[1]) : Double.MAX_VALUE;
            for (int i = 0; i < 8; i++) {
                double[] at = handlePoint(s, i);
                nearest = Math.min(nearest, Math.hypot(ox - at[0], oy - at[1]));
            }
            if (takesPivot(s, ox, oy, pivot.getX(), pivot.getY(), nearest, PIVOT_HIT)) return HANDLE_PIVOT;
        }
        if (kind == GizmoMode.BOX && Math.hypot(ox - h[0], oy - h[1]) <= HANDLE_HIT) return HANDLE_ROTATE;
        for (int i = 0; i < 4; i++) {
            if (Math.hypot(ox - s[i * 2], oy - s[i * 2 + 1]) <= HANDLE_HIT) return i;
        }
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            if (Math.hypot(s[j * 2] - s[i * 2], s[j * 2 + 1] - s[i * 2 + 1]) < EDGE_MIN_SCREEN_LENGTH) continue;
            double mx = (s[i * 2] + s[j * 2]) / 2, my = (s[i * 2 + 1] + s[j * 2 + 1]) / 2;
            if (Math.hypot(ox - mx, oy - my) <= EDGE_HIT) return H_TOP + i;
        }
        return -1;
    }

    // ── handles ──────────────────────────────────────────────────────────

    /** Canvas position of handle {@code h} (corner 0-3, edge midpoint 4-7) on a quad. */
    private static double[] handlePoint(double[] q, int h) {
        if (h < 4) return new double[]{q[h * 2], q[h * 2 + 1]};
        int a = h - H_TOP, b = (a + 1) % 4; // edge a runs from corner a to corner a+1
        return new double[]{(q[a * 2] + q[b * 2]) / 2, (q[a * 2 + 1] + q[b * 2 + 1]) / 2};
    }

    private static int oppositeHandle(int h) {
        return h < 4 ? (h + 2) % 4 : H_TOP + ((h - H_TOP + 2) % 4);
    }

    private static double[] centerOf(double[] q) {
        return new double[]{(q[0] + q[4]) / 2, (q[1] + q[5]) / 2};
    }

    /** A resize cursor along the direction from the clip's centre to the handle (works for rotated clips too). */
    private Cursor cursorForHandle(Clip clip, int handle) {
        double[] q = quadFor(clip, resolve(clip, host.currentTime()));
        if (q == null) return Cursor.CROSSHAIR;
        double[] c = centerOf(q), h = handlePoint(q, handle);
        double deg = Math.toDegrees(Math.atan2(h[1] - c[1], h[0] - c[0]));
        double a = ((deg % 180) + 180) % 180;
        if (a < 22.5 || a >= 157.5) return Cursor.E_RESIZE;
        if (a < 67.5) return Cursor.SE_RESIZE;
        if (a < 112.5) return Cursor.S_RESIZE;
        return Cursor.SW_RESIZE;
    }

    // ── snapping ─────────────────────────────────────────────────────────

    /** Snapping is on unless Ctrl or Cmd is held. */
    /** The "Snap to guides" setting (Project settings panel), with Ctrl / Cmd held to skip snapping for one drag. */
    private static boolean snapEnabled(MouseEvent e) {
        return com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().isSnapToGuides()
                && !(e.isControlDown() || e.isMetaDown());
    }

    private void clearGuides() {
        guideX = Double.NaN;
        guideY = Double.NaN;
    }

    /** On-screen pixels per canvas pixel (the preview is scaled to fit its pane). */
    private double screenScale() {
        Point2D a = toOverlay(0, 0), b = toOverlay(1, 0);
        double d = Math.hypot(b.getX() - a.getX(), b.getY() - a.getY());
        return d > 1e-6 ? d : 1;
    }

    /** The lines a gesture can snap to: the canvas edges and centre, plus every other visible clip's edges and centre. */
    private void collectSnapLines(Clip exclude) {
        snapXs.clear();
        snapYs.clear();
        snapXs.add(0.0);
        snapXs.add(settings.videoWidth / 2.0);
        snapXs.add((double) settings.videoWidth);
        snapYs.add(0.0);
        snapYs.add(settings.videoHeight / 2.0);
        snapYs.add((double) settings.videoHeight);

        Timeline tl = host.timeline();
        float t = host.currentTime();
        if (tl == null) return;
        for (Track track : tl.tracks) {
            if (track == null) continue;
            for (Clip clip : track.clips) {
                if (clip == null || clip == exclude || !isVisual(clip) || !isActive(clip, t)) continue;
                double[] q = quadFor(clip, resolve(clip, t));
                if (q == null) continue;
                double minX = Math.min(Math.min(q[0], q[2]), Math.min(q[4], q[6]));
                double maxX = Math.max(Math.max(q[0], q[2]), Math.max(q[4], q[6]));
                double minY = Math.min(Math.min(q[1], q[3]), Math.min(q[5], q[7]));
                double maxY = Math.max(Math.max(q[1], q[3]), Math.max(q[5], q[7]));
                snapXs.add(minX);
                snapXs.add((minX + maxX) / 2);
                snapXs.add(maxX);
                snapYs.add(minY);
                snapYs.add((minY + maxY) / 2);
                snapYs.add(maxY);
            }
        }
    }

    /**
     * Moving: nudges PosX/PosY so the clip's left/centre/right (and top/centre/bottom) land on a snap line
     * when within a few screen pixels. An axis locked by Shift is left alone.
     */
    private void snapMove(VideoProperties v, boolean allowX, boolean allowY) {
        double[] q = quadFor(target, v);
        if (target.type == ClipType.TEXT && !gpuText(target) && startQuad != null) {
            // Legacy preview only: a text clip's box is the label's own bounds, which lag the live values
            // by a frame, so use the start box shifted by how far the position has moved.
            double dx = v.valuePosX - basis.valuePosX, dy = v.valuePosY - basis.valuePosY;
            q = new double[8];
            for (int i = 0; i < 4; i++) {
                q[i * 2] = startQuad[i * 2] + dx;
                q[i * 2 + 1] = startQuad[i * 2 + 1] + dy;
            }
        }
        if (q == null) return;
        double threshold = SNAP_SCREEN_PX / screenScale();

        double minX = Math.min(Math.min(q[0], q[2]), Math.min(q[4], q[6]));
        double maxX = Math.max(Math.max(q[0], q[2]), Math.max(q[4], q[6]));
        double minY = Math.min(Math.min(q[1], q[3]), Math.min(q[5], q[7]));
        double maxY = Math.max(Math.max(q[1], q[3]), Math.max(q[5], q[7]));
        double[] movingX = {minX, (minX + maxX) / 2, maxX};
        double[] movingY = {minY, (minY + maxY) / 2, maxY};

        double bestX = threshold + 1, shiftX = 0, lineX = Double.NaN;
        double bestY = threshold + 1, shiftY = 0, lineY = Double.NaN;
        if (allowX) {
            for (double m : movingX) for (double line : snapXs) {
                double d = line - m;
                if (Math.abs(d) < bestX) { bestX = Math.abs(d); shiftX = d; lineX = line; }
            }
        }
        if (allowY) {
            for (double m : movingY) for (double line : snapYs) {
                double d = line - m;
                if (Math.abs(d) < bestY) { bestY = Math.abs(d); shiftY = d; lineY = line; }
            }
        }
        if (bestX <= threshold) {
            v.valuePosX += (float) shiftX;
            guideX = lineX;
        }
        if (bestY <= threshold) {
            v.valuePosY += (float) shiftY;
            guideY = lineY;
        }
    }

    /**
     * Scaling: the grabbed handle moves along anchor + f * (vx, vy). Returns the f (near {@code f}) that puts
     * it exactly on a snap line, if one is within a few screen pixels, and shows that guide.
     */
    private double snapAlong(double ox, double oy, double vx, double vy, double f) {
        double threshold = SNAP_SCREEN_PX / screenScale();
        double best = Double.MAX_VALUE, snapped = f, lineX = Double.NaN, lineY = Double.NaN;
        if (Math.abs(vx) > 1e-6) {
            for (double line : snapXs) {
                double fl = (line - ox) / vx;
                double dist = Math.abs(fl - f) * Math.abs(vx);   // how far the handle is from the line, in canvas px
                if (fl > MIN_SCALE_FACTOR && dist < best && dist <= threshold) {
                    best = dist; snapped = fl; lineX = line; lineY = Double.NaN;
                }
            }
        }
        if (Math.abs(vy) > 1e-6) {
            for (double line : snapYs) {
                double fl = (line - oy) / vy;
                double dist = Math.abs(fl - f) * Math.abs(vy);
                if (fl > MIN_SCALE_FACTOR && dist < best && dist <= threshold) {
                    best = dist; snapped = fl; lineY = line; lineX = Double.NaN;
                }
            }
        }
        guideX = lineX;
        guideY = lineY;
        return snapped;
    }

    // ── coordinate conversion ────────────────────────────────────────────

    private Point2D canvasPoint(MouseEvent e) {
        return renderPane.sceneToLocal(e.getSceneX(), e.getSceneY());
    }

    private Point2D toOverlay(double canvasX, double canvasY) {
        return overlay.sceneToLocal(renderPane.localToScene(canvasX, canvasY));
    }
}
