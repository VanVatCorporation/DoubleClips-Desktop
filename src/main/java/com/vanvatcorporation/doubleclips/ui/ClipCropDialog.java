package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.CropBox;
import com.vanvatcorporation.doubleclips.FrameFill;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import com.vanvatcorporation.doubleclips.helper.BackgroundCutout;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.TreeSet;

/**
 * Crop / Zoom / Pan of ONE clip, in a window of its own (CyberLink PowerDirector style): the clip's picture with a box that is the part
 * the clip shows; drag the box to pan, a corner or a side to resize it, the round knob above it to turn it (the wheel zooms). It snaps
 * like the preview's handles. With "Maintain aspect ratio" the box keeps its shape; without it any shape can be cut out, and the clip
 * shows that part undistorted inside its frame on the canvas, which never changes. It is KEYFRAMABLE: the time bar under the picture has
 * the keyframes of the crop (all its numbers together); once there is one, every edit at a time writes a keyframe there. Cancel puts everything back; OK is ONE undo step.
 * The media file and every other clip of the same file are untouched.
 */
public final class ClipCropDialog {
    private static final ValueType[] TYPES = {ValueType.CropZoom, ValueType.CropRatio, ValueType.CropRot, ValueType.CropPanX, ValueType.CropPanY};

    private final PropertyContext context;
    private final Clip clip;

    // state
    private float localTime;            // seconds into the clip
    private Image frame;                // the picture at localTime (null while loading)
    private boolean busy;               // refresh() is writing the controls
    private int grabToken;

    // controls
    private Canvas canvas;
    private ImageView picture;
    private Slider timeSlider, zoomSlider;
    private Canvas keyBar;
    private TextField xField, yField, zoomField, rotField;
    private CheckBox keep;
    private Label timeLabel;
    private Button addKey, removeKey;

    public ClipCropDialog(PropertyContext context, Clip clip) {
        this.context = context;
        this.clip = clip;
    }

    // ---- values -------------------------------------------------------------------------------------------------------

    private float globalTime() { return clip.startTime + localTime; }

    private float value(ValueType t) { return clip.keyframes.getValueAtTime(clip, globalTime(), t); }

    private boolean animated() {
        for (ValueType t : TYPES) if (clip.keyframes.isAnimated(t)) return true;
        return false;
    }

    private boolean keyHere() {
        for (ValueType t : TYPES) if (clip.keyframes.getKeyframeAtTime(clip, globalTime(), t) != null) return true;
        return false;
    }

    private TreeSet<Float> keyTimes() {
        TreeSet<Float> times = new TreeSet<>();
        for (ValueType t : TYPES) for (Keyframe k : clip.keyframes.keyframesHolding(t)) times.add(k.getLocalTime());
        return times;
    }

    /** The crop at the shown time, on a picture drawn {@code w} x {@code h}. */
    private CropBox box(double w, double h) {
        return CropBox.of(w, h, FrameFill.of(clip), value(ValueType.CropZoom), value(ValueType.CropRatio), value(ValueType.CropRot),
                value(ValueType.CropPanX), value(ValueType.CropPanY));
    }

    private CropBox box() { return box(FrameFill.pictureAspect(clip), 1); }

    private static float[] numbers(CropBox b) {
        return new float[]{(float) b.zoom(), (float) b.ratio(), (float) b.rot, (float) b.panX(), (float) b.panY()};
    }

    /** Writes the box at the shown time: a keyframe there when the crop is keyframed, else the clip's own values. */
    private void write(CropBox b) {
        float[] v = numbers(b);
        if (animated()) setKeys(v); else setStatic(v);
        context.syncPreview();
    }

    /** {@code v}: one number for each of {@link #TYPES}. */
    private void setKeys(float[] v) {
        for (int i = 0; i < TYPES.length; i++) clip.keyframes.setKey(clip, globalTime(), TYPES[i], v[i], context.getVideoSettings().frameRate);
    }

    private void setStatic(float[] v) {
        for (int i = 0; i < TYPES.length; i++) clip.videoProperties.setValue(v[i], TYPES[i]);
    }

    private float[] shownNumbers() {
        float[] v = new float[TYPES.length];
        for (int i = 0; i < v.length; i++) v[i] = value(TYPES[i]);
        return v;
    }

    // ---- window -------------------------------------------------------------------------------------------------------

    public void show() {
        final KeyframesSnapshot before = KeyframesSnapshot.of(clip);
        float now = context.getCurrentTime() - clip.startTime;
        localTime = now >= 0 && now <= clip.duration ? now : 0f;

        canvas = new Canvas(640, 400);
        picture = new ImageView();
        picture.setPreserveRatio(true);
        picture.setMouseTransparent(true);
        StackPane view = new StackPane(picture, canvas);
        view.setStyle("-fx-background-color: #0b0b0b;");
        view.setMinSize(320, 200);
        canvas.widthProperty().bind(view.widthProperty());
        canvas.heightProperty().bind(view.heightProperty());
        canvas.widthProperty().addListener(o -> redraw());
        canvas.heightProperty().addListener(o -> redraw());
        installMouse();

        // time bar + keyframe buttons
        timeSlider = new Slider(0, Math.max(0.01, clip.duration), localTime);
        timeSlider.setMaxWidth(Double.MAX_VALUE);
        timeSlider.valueProperty().addListener((o, a, b) -> {
            if (busy) return;
            localTime = b.floatValue();
            refresh(true);
        });
        keyBar = new Canvas(10, 16);
        keyBar.setOnMouseClicked(e -> {
            Float hit = keyNear(e.getX());
            if (hit != null) timeSlider.setValue(hit);
        });
        StackPane keyHolder = new StackPane(keyBar);
        keyHolder.setPrefHeight(16);
        keyBar.widthProperty().bind(keyHolder.widthProperty());
        keyBar.widthProperty().addListener(o -> drawKeys());
        timeLabel = new Label();
        timeLabel.setStyle("-fx-font-family: monospace;");

        Button prev = barButton("\u25C0\u25C7", "Previous keyframe");
        Button next = barButton("\u25C7\u25B6", "Next keyframe");
        addKey = barButton("\u25C7+", "Add keyframe");
        removeKey = barButton("\u25C7\u2212", "Remove keyframe");
        prev.setOnAction(e -> {
            Float k = keyTimes().lower(localTime - 0.0005f);
            if (k != null) timeSlider.setValue(k);
        });
        next.setOnAction(e -> {
            Float k = keyTimes().higher(localTime + 0.0005f);
            if (k != null) timeSlider.setValue(k);
        });
        addKey.setOnAction(e -> {
            setKeys(shownNumbers());
            context.syncPreview();
            refresh(false);
        });
        removeKey.setOnAction(e -> {
            float[] shown = shownNumbers();
            for (ValueType t : TYPES) clip.keyframes.removeKey(clip, globalTime(), t);
            if (!animated()) setStatic(shown);   // the last key went: the crop stays as it was there
            context.syncPreview();
            refresh(false);
        });
        HBox buttons = new HBox(6, prev, next, addKey, removeKey, new Region(), timeLabel);
        HBox.setHgrow(buttons.getChildren().get(4), Priority.ALWAYS);
        buttons.setAlignment(Pos.CENTER_LEFT);
        VBox bottom = new VBox(4, timeSlider, keyHolder, buttons);
        bottom.setPadding(new Insets(8, 12, 8, 12));

        // numbers
        xField = numberField();
        yField = numberField();
        zoomField = numberField();
        rotField = numberField();
        zoomSlider = new Slider(1, CropBox.MAX_ZOOM, 1);
        zoomSlider.setPrefWidth(180);
        zoomSlider.valueProperty().addListener((o, a, b) -> {
            if (!busy) zoomTo(b.doubleValue());
        });
        xField.setOnAction(e -> applyFields());
        yField.setOnAction(e -> applyFields());
        zoomField.setOnAction(e -> applyFields());
        rotField.setOnAction(e -> applyFields());
        rotField.focusedProperty().addListener((o, a, b) -> { if (!b) applyFields(); });
        xField.focusedProperty().addListener((o, a, b) -> { if (!b) applyFields(); });
        yField.focusedProperty().addListener((o, a, b) -> { if (!b) applyFields(); });
        zoomField.focusedProperty().addListener((o, a, b) -> { if (!b) applyFields(); });
        keep = new CheckBox(I18n.t("Maintain aspect ratio"));
        keep.setSelected(value(ValueType.CropRatio) == 1f);   // a crop that already has a shape of its own opens free
        Button reset = new Button(I18n.t("Reset"));
        reset.setOnAction(e -> {
            keep.setSelected(true);
            write(CropBox.of(FrameFill.pictureAspect(clip), 1, FrameFill.of(clip), 1, 1, 0, 0, 0));
            refresh(false);
        });
        Label hint = new Label(I18n.t("Crops this clip only, not the media file. The clip's frame on the canvas stays the same."));
        hint.setWrapText(true);
        hint.setMaxWidth(220);
        hint.getStyleClass().add("text-muted");
        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(10);
        form.addRow(0, new Label(I18n.t("Position X")), xField);
        form.addRow(1, new Label(I18n.t("Position Y")), yField);
        form.addRow(2, new Label(I18n.t("Zoom")), zoomField);
        form.add(zoomSlider, 0, 3, 2, 1);
        form.addRow(4, new Label(I18n.t("Rotation")), rotField);
        form.add(keep, 0, 5, 2, 1);
        VBox side = new VBox(14, form, reset, hint);
        side.setPadding(new Insets(14));
        side.setPrefWidth(250);

        Button ok = new Button(I18n.t("OK"));
        ok.setDefaultButton(true);
        Button cancel = new Button(I18n.t("Cancel"));
        cancel.setCancelButton(true);
        HBox footer = new HBox(8, new Region(), cancel, ok);
        HBox.setHgrow(footer.getChildren().get(0), Priority.ALWAYS);
        footer.setPadding(new Insets(8, 12, 12, 12));

        BorderPane root = new BorderPane();
        root.setCenter(view);
        root.setRight(side);
        root.setBottom(new VBox(bottom, footer));

        Stage stage = new Stage();
        stage.setTitle(I18n.t("Crop / Zoom / Pan"));
        stage.initModality(Modality.APPLICATION_MODAL);
        javafx.scene.Scene scene = new javafx.scene.Scene(root, 980, 640);
        scene.getStylesheets().add(com.vanvatcorporation.doubleclips.DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());
        scene.getStylesheets().add(com.vanvatcorporation.doubleclips.DoubleClipsDesktop.class.getResource("/editor-studio.css").toExternalForm());
        stage.setScene(scene);

        final boolean[] committed = {false};
        ok.setOnAction(e -> { committed[0] = true; stage.close(); });
        cancel.setOnAction(e -> stage.close());
        stage.setOnHidden(e -> {
            if (committed[0]) {
                final KeyframesSnapshot after = KeyframesSnapshot.of(clip);
                before.restore(clip);   // so the command's redo is the one that applies the edit
                context.executePropertyChange("Crop / Zoom / Pan", () -> { after.restore(clip); changed(); }, () -> { before.restore(clip); changed(); });
            } else {
                before.restore(clip);
                changed();
            }
        });

        refresh(true);
        stage.showAndWait();
    }

    private void changed() {
        context.syncPreview();
        context.refreshTimelineUI();
        context.saveProject();
        javafx.application.Platform.runLater(context::updatePropertiesPane);
    }

    // ---- reading / writing the controls ---------------------------------------------------------------------------------

    /** The box at another zoom, with its shape, turn and pan. */
    private void zoomTo(double zoom) {
        CropBox b = box();
        write(zoomed(b, zoom).panned(value(ValueType.CropPanX), value(ValueType.CropPanY)));
        refresh(false);
    }

    private static CropBox zoomed(CropBox b, double zoom) { return b.scaled(b.zoom() / Math.max(0.05, Math.min(CropBox.MAX_ZOOM, zoom))); }

    private String[] shownFields() {
        return new String[]{String.format(Locale.ROOT, "%.0f", value(ValueType.CropPanX) * 100), String.format(Locale.ROOT, "%.0f", value(ValueType.CropPanY) * 100),
                String.format(Locale.ROOT, "%.2f", box().zoom()), String.format(Locale.ROOT, "%.1f", value(ValueType.CropRot))};
    }

    /** Takes over the numbers that were typed: one that still reads as it was shown is left alone (it was rounded for showing). */
    private void applyFields() {
        if (busy) return;
        String[] shown = shownFields();
        boolean x = !xField.getText().equals(shown[0]), y = !yField.getText().equals(shown[1]), z = !zoomField.getText().equals(shown[2]), t = !rotField.getText().equals(shown[3]);
        if (!x && !y && !z && !t) return;
        CropBox b = box();
        if (t) b = b.turned(parse(rotField.getText(), b.rot), false);
        if (z) b = zoomed(b, parse(zoomField.getText(), b.zoom()));
        double px = value(ValueType.CropPanX), py = value(ValueType.CropPanY);
        write(b.panned(x ? parse(xField.getText(), px * 100) / 100 : px, y ? parse(yField.getText(), py * 100) / 100 : py));
        refresh(false);
    }

    private static double parse(String s, double fallback) {
        try { return Double.parseDouble(s.trim().replace(',', '.').replace("%", "").replace("x", "").replace("\u00B0", "")); } catch (RuntimeException e) { return fallback; }
    }

    /** Re-reads everything for the shown time. {@code newFrame}: the time moved, so the picture is fetched again. */
    private void refresh(boolean newFrame) {
        busy = true;
        try {
            CropBox b = box();
            String[] shown = shownFields();
            zoomSlider.setValue(b.zoom());
            xField.setText(shown[0]);
            yField.setText(shown[1]);
            zoomField.setText(shown[2]);
            rotField.setText(shown[3]);
            xField.setDisable(b.roomX() < 1e-5);
            yField.setDisable(b.roomY() < 1e-5);
            if (Math.abs(timeSlider.getValue() - localTime) > 1e-4) timeSlider.setValue(localTime);
            timeLabel.setText(String.format(Locale.ROOT, "%.2fs / %.2fs", localTime, clip.duration));
            removeKey.setDisable(!keyHere());
            addKey.setDisable(keyHere());
        } finally {
            busy = false;
        }
        drawKeys();
        redraw();
        context.syncPreview();
        if (newFrame) grabFrame();
    }

    // ---- picture ----------------------------------------------------------------------------------------------------------

    private void grabFrame() {
        final int token = ++grabToken;
        final double seconds = frameSeconds();
        final String path = clip.getAbsolutePath(context.getProject());
        Thread t = new Thread(() -> {
            try {
                BufferedImage image = BackgroundCutout.frameAt(path, seconds);
                if (image == null) return;
                WritableImage fx = javafx.embed.swing.SwingFXUtils.toFXImage(image, null);
                javafx.application.Platform.runLater(() -> {
                    if (token != grabToken) return;
                    frame = fx;
                    picture.setImage(fx);
                    redraw();
                });
            } catch (Exception ignored) {
                // no picture: the box is drawn on a plain background
            }
        }, "crop-frame");
        t.setDaemon(true);
        t.start();
    }

    private double frameSeconds() {
        if (clip.type != com.vanvatcorporation.doubleclips.data.editing.ClipType.VIDEO) return 0;
        return clip.startClipTrim + clip.timeMap().sourceOffset(localTime);
    }

    // ---- the canvas: picture rectangle, the crop box, the mouse ---------------------------------------------------------------

    // the preview's handles (PreviewGizmo): same sizes, same reach
    private static final double HANDLE = 5.5, HIT = 10, EDGE_HIT = 9, KNOB_OFFSET = 30, SNAP = 7, SIDE_MIN = 40;
    /** Room around the picture for the knob. */
    private static final double MARGIN = KNOB_OFFSET + 14;
    private static final int[][] CORNERS = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}}, SIDES = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

    /** The picture's rectangle inside the canvas: x, y, w, h. */
    private double[] imageRect() {
        double cw = canvas.getWidth(), ch = canvas.getHeight();
        double aspect = frame != null ? frame.getWidth() / frame.getHeight() : (cw / ch);
        double w = Math.max(20, cw - 2 * MARGIN), h = w / aspect;
        if (h > ch - 2 * MARGIN) { h = Math.max(20, ch - 2 * MARGIN); w = h * aspect; }
        return new double[]{(cw - w) / 2, (ch - h) / 2, w, h};
    }

    /** The crop box in the picture's pixels on the canvas: add the corner of {@link #imageRect}. */
    private CropBox shownBox() {
        double[] r = imageRect();
        return box(r[2], r[3]);
    }

    private static double[] knob(CropBox b) {
        double[] top = b.point(0, -1);
        double a = Math.toRadians(b.rot);
        return new double[]{top[0] + Math.sin(a) * KNOB_OFFSET, top[1] - Math.cos(a) * KNOB_OFFSET};
    }

    private void redraw() {
        if (canvas == null) return;
        double[] r = imageRect();
        picture.setFitWidth(r[2]);
        picture.setFitHeight(r[3]);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        CropBox b = shownBox();
        g.save();
        g.translate(r[0], r[1]);
        g.beginPath();
        g.rect(0, 0, r[2], r[3]);
        for (int i = 0; i < 4; i++) {
            double[] c = b.point(CORNERS[i][0], CORNERS[i][1]);
            if (i == 0) g.moveTo(c[0], c[1]); else g.lineTo(c[0], c[1]);
        }
        g.closePath();
        g.setFillRule(javafx.scene.shape.FillRule.EVEN_ODD);
        g.setFill(Color.rgb(0, 0, 0, 0.6));
        g.fill();

        g.save();                                                   // in the box's own axes: its middle is 0, 0
        g.translate(b.cx, b.cy);
        g.rotate(b.rot);
        double w = b.w, h = b.h;
        g.setStroke(Color.rgb(255, 255, 255, 0.45));
        g.setLineWidth(1);
        for (int i = -1; i <= 1; i += 2) {
            g.strokeLine(i * w / 6, -h / 2, i * w / 6, h / 2);
            g.strokeLine(-w / 2, i * h / 6, w / 2, i * h / 6);
        }
        g.setStroke(Color.WHITE);
        g.setLineWidth(1.5);
        g.setLineDashes(6, 4);
        g.strokeRect(-w / 2, -h / 2, w, h);
        g.setLineDashes((double[]) null);
        g.setLineWidth(1.2);
        g.strokeLine(0, -h / 2, 0, -h / 2 - KNOB_OFFSET);
        g.restore();

        if (!Double.isNaN(guideX)) guide(g, guideX, 0, guideX, r[3]);
        if (!Double.isNaN(guideY)) guide(g, 0, guideY, r[2], guideY);

        g.setFill(Color.WHITE);
        g.setStroke(Color.web("#00000066"));
        g.setLineWidth(1);
        for (int[] c : CORNERS) dot(g, b.point(c[0], c[1]), HANDLE);
        dot(g, knob(b), HANDLE + 1);
        for (int[] c : SIDES) {
            if ((c[0] == 0 ? w : h) < SIDE_MIN) continue;
            double[] p = b.point(c[0], c[1]);
            g.save();
            g.translate(p[0], p[1]);
            g.rotate(b.rot + (c[0] == 0 ? 0 : 90));
            g.fillRoundRect(-7, -3, 14, 6, 6, 6);
            g.strokeRoundRect(-7, -3, 14, 6, 6, 6);
            g.restore();
        }
        g.restore();
    }

    private static void guide(GraphicsContext g, double x1, double y1, double x2, double y2) {
        g.setStroke(Color.web("#ff3d9a"));
        g.setLineWidth(1);
        g.strokeLine(x1, y1, x2, y2);
    }

    private static void dot(GraphicsContext g, double[] at, double radius) {
        g.fillOval(at[0] - radius, at[1] - radius, 2 * radius, 2 * radius);
        g.strokeOval(at[0] - radius, at[1] - radius, 2 * radius, 2 * radius);
    }

    private enum Drag { NONE, MOVE, RESIZE, TURN }

    private Drag drag = Drag.NONE;
    private CropBox pressed;                 // the box when the drag began: every move starts from it again
    private double pressX, pressY;           // where, on the picture
    private double grabX, grabY;             // from the pointer to the middle of the grabbed handle
    private int[] handle;                    // RESIZE: which corner or side
    private double guideX = Double.NaN, guideY = Double.NaN;

    /** What the pointer is on, set in {@link #handle} for a corner or side. */
    private Drag hit(CropBox b, double x, double y) {
        double[] k = knob(b);
        if (Math.hypot(x - k[0], y - k[1]) <= HIT + 1) return Drag.TURN;
        for (int[] c : CORNERS) if (near(b, c, x, y, HIT)) return Drag.RESIZE;
        for (int[] c : SIDES) if ((c[0] == 0 ? b.w : b.h) >= SIDE_MIN && near(b, c, x, y, EDGE_HIT)) return Drag.RESIZE;
        return b.contains(x, y) ? Drag.MOVE : Drag.NONE;
    }

    private boolean near(CropBox b, int[] c, double x, double y, double reach) {
        double[] p = b.point(c[0], c[1]);
        if (Math.hypot(x - p[0], y - p[1]) > reach) return false;
        handle = c;
        return true;
    }

    /** The setting "Snap to guides", off while Ctrl or Cmd is held: as in the preview. */
    private static boolean snaps(javafx.scene.input.MouseEvent e) {
        return AppSettings.getInstance().isSnapToGuides() && !e.isControlDown() && !e.isMetaDown();
    }

    private void installMouse() {
        canvas.setOnMouseMoved(e -> {
            double[] r = imageRect();
            Drag d = hit(shownBox(), e.getX() - r[0], e.getY() - r[1]);
            canvas.setCursor(d == Drag.TURN ? Cursor.HAND : d == Drag.RESIZE ? Cursor.CROSSHAIR : d == Drag.MOVE ? Cursor.MOVE : Cursor.DEFAULT);
        });
        canvas.setOnMousePressed(e -> {
            double[] r = imageRect();
            pressed = shownBox();
            pressX = e.getX() - r[0];
            pressY = e.getY() - r[1];
            drag = hit(pressed, pressX, pressY);
            if (drag == Drag.RESIZE) {
                double[] p = pressed.point(handle[0], handle[1]);
                grabX = p[0] - pressX;
                grabY = p[1] - pressY;
            }
        });
        canvas.setOnMouseDragged(e -> {
            if (drag == Drag.NONE) return;
            double[] r = imageRect();
            double x = e.getX() - r[0], y = e.getY() - r[1], snap = snaps(e) ? SNAP : 0;
            CropBox b;
            if (drag == Drag.MOVE) b = pressed.moved(x - pressX, y - pressY, snap);
            else if (drag == Drag.RESIZE) b = pressed.resized(handle[0], handle[1], x + grabX, y + grabY, keep.isSelected(), snap);
            else b = pressed.turned(pressed.rot + Math.toDegrees(Math.atan2(y - pressed.cy, x - pressed.cx) - Math.atan2(pressY - pressed.cy, pressX - pressed.cx)), snap > 0);
            guideX = b.guideX;
            guideY = b.guideY;
            write(b);
            refresh(false);
        });
        canvas.setOnMouseReleased(e -> {
            drag = Drag.NONE;
            guideX = guideY = Double.NaN;
            redraw();
        });
        canvas.setOnScroll(e -> {
            if (e.getDeltaY() != 0 && drag == Drag.NONE) zoomTo(box().zoom() * (e.getDeltaY() > 0 ? 1.08 : 1 / 1.08));
        });
    }

    // ---- the key bar -----------------------------------------------------------------------------------------------------------

    private double keyX(float t) {
        double w = keyBar.getWidth() - 20;
        return 10 + (clip.duration <= 0 ? 0 : t / clip.duration * w);
    }

    private Float keyNear(double x) {
        for (Float k : keyTimes()) if (Math.abs(keyX(k) - x) <= 7) return k;
        return null;
    }

    private void drawKeys() {
        if (keyBar == null) return;
        GraphicsContext g = keyBar.getGraphicsContext2D();
        g.clearRect(0, 0, keyBar.getWidth(), keyBar.getHeight());
        for (float k : keyTimes()) {
            double x = keyX(k), y = 8, h = 6;
            boolean here = Math.abs(k - localTime) < 0.0006f;
            g.setFill(here ? Color.web("#2f9bff") : Color.web("#e0b43c"));
            g.fillPolygon(new double[]{x, x + h, x, x - h}, new double[]{y - h, y, y + h, y}, 4);
        }
    }

    // ---- small helpers ------------------------------------------------------------------------------------------------------------

    private static Button barButton(String text, String tip) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(I18n.t(tip)));
        return b;
    }

    private static TextField numberField() {
        TextField f = new TextField();
        f.setPrefColumnCount(6);
        return f;
    }
}
