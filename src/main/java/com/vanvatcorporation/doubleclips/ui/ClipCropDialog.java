package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import com.vanvatcorporation.doubleclips.helper.BackgroundCutout;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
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
 * the clip shows; drag the box to pan, drag a corner (or use the wheel) to zoom. The box keeps the clip's frame shape, so the clip's
 * frame on the canvas never changes. It is KEYFRAMABLE: the time bar under the picture has the keyframes of the crop (zoom, pan X, pan
 * Y together); once there is one, every edit at a time writes a keyframe there. Cancel puts everything back; OK is ONE undo step.
 * The media file and every other clip of the same file are untouched.
 */
public final class ClipCropDialog {
    private static final double MAX_ZOOM = 8;
    private static final ValueType[] TYPES = {ValueType.CropZoom, ValueType.CropPanX, ValueType.CropPanY};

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
    private TextField xField, yField, zoomField;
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

    /** Writes zoom / pan at the shown time: a keyframe there when the crop is keyframed, else the clip's own values. */
    private void write(double zoom, double panX, double panY) {
        float z = (float) Math.max(1, Math.min(MAX_ZOOM, zoom));
        float px = (float) Math.max(-1, Math.min(1, panX)), py = (float) Math.max(-1, Math.min(1, panY));
        if (roomX(z) <= 0) px = 0;
        if (roomY(z) <= 0) py = 0;
        if (animated()) {
            int fps = context.getVideoSettings().frameRate;
            clip.keyframes.setKey(clip, globalTime(), ValueType.CropZoom, z, fps);
            clip.keyframes.setKey(clip, globalTime(), ValueType.CropPanX, px, fps);
            clip.keyframes.setKey(clip, globalTime(), ValueType.CropPanY, py, fps);
        } else {
            clip.videoProperties.valueCropZoom = z;
            clip.videoProperties.valueCropPanX = px;
            clip.videoProperties.valueCropPanY = py;
        }
        context.syncPreview();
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
            float z = value(ValueType.CropZoom), px = value(ValueType.CropPanX), py = value(ValueType.CropPanY);
            int fps = context.getVideoSettings().frameRate;
            clip.keyframes.setKey(clip, globalTime(), ValueType.CropZoom, z, fps);
            clip.keyframes.setKey(clip, globalTime(), ValueType.CropPanX, px, fps);
            clip.keyframes.setKey(clip, globalTime(), ValueType.CropPanY, py, fps);
            context.syncPreview();
            refresh(false);
        });
        removeKey.setOnAction(e -> {
            float z = value(ValueType.CropZoom), px = value(ValueType.CropPanX), py = value(ValueType.CropPanY);
            for (ValueType t : TYPES) clip.keyframes.removeKey(clip, globalTime(), t);
            if (!animated()) {   // the last key went: the crop stays as it was there
                clip.videoProperties.valueCropZoom = z;
                clip.videoProperties.valueCropPanX = px;
                clip.videoProperties.valueCropPanY = py;
            }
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
        zoomSlider = new Slider(1, MAX_ZOOM, 1);
        zoomSlider.setPrefWidth(180);
        zoomSlider.valueProperty().addListener((o, a, b) -> {
            if (!busy) applyNumbers(b.doubleValue(), xPan(), yPan());
        });
        xField.setOnAction(e -> applyFields());
        yField.setOnAction(e -> applyFields());
        zoomField.setOnAction(e -> applyFields());
        xField.focusedProperty().addListener((o, a, b) -> { if (!b) applyFields(); });
        yField.focusedProperty().addListener((o, a, b) -> { if (!b) applyFields(); });
        zoomField.focusedProperty().addListener((o, a, b) -> { if (!b) applyFields(); });
        CheckBox keep = new CheckBox(I18n.t("Maintain aspect ratio"));
        keep.setSelected(true);
        keep.setDisable(true);
        Button reset = new Button(I18n.t("Reset"));
        reset.setOnAction(e -> { write(1, 0, 0); refresh(false); });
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
        form.add(keep, 0, 4, 2, 1);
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

    /** The picture is cut to a template's frame: it can be moved inside the frame even without a zoom. */
    private float[] fill() { return com.vanvatcorporation.doubleclips.FrameFill.of(clip); }

    private double roomX(double z) { return com.vanvatcorporation.doubleclips.FrameFill.room((float) z * fill()[0]); }

    private double roomY(double z) { return com.vanvatcorporation.doubleclips.FrameFill.room((float) z * fill()[1]); }

    private double xPan() { return value(ValueType.CropPanX); }

    private double yPan() { return value(ValueType.CropPanY); }

    private void applyNumbers(double zoom, double panX, double panY) {
        write(zoom, panX, panY);
        refresh(false);
    }

    private void applyFields() {
        if (busy) return;
        double z = parse(zoomField.getText(), value(ValueType.CropZoom));
        double px = parse(xField.getText(), xPan() * 100) / 100.0, py = parse(yField.getText(), yPan() * 100) / 100.0;
        applyNumbers(z, px, py);
    }

    private static double parse(String s, double fallback) {
        try { return Double.parseDouble(s.trim().replace(',', '.').replace("%", "").replace("x", "")); } catch (RuntimeException e) { return fallback; }
    }

    /** Re-reads everything for the shown time. {@code newFrame}: the time moved, so the picture is fetched again. */
    private void refresh(boolean newFrame) {
        busy = true;
        try {
            float z = value(ValueType.CropZoom);
            zoomSlider.setValue(Math.max(1, z));
            zoomField.setText(String.format(Locale.ROOT, "%.2f", z));
            xField.setText(String.format(Locale.ROOT, "%.0f", value(ValueType.CropPanX) * 100));
            yField.setText(String.format(Locale.ROOT, "%.0f", value(ValueType.CropPanY) * 100));
            xField.setDisable(roomX(Math.max(1, z)) <= 0);
            yField.setDisable(roomY(Math.max(1, z)) <= 0);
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

    /** The picture's rectangle inside the canvas: x, y, w, h. */
    private double[] imageRect() {
        double cw = canvas.getWidth(), ch = canvas.getHeight();
        double aspect = frame != null ? frame.getWidth() / frame.getHeight() : (cw / ch);
        double w = cw - 24, h = w / aspect;
        if (h > ch - 24) { h = ch - 24; w = h * aspect; }
        return new double[]{(cw - w) / 2, (ch - h) / 2, w, h};
    }

    /** The crop box in canvas coordinates: x, y, w, h. */
    private double[] boxRect() {
        double[] r = imageRect();
        double z = Math.max(1, value(ValueType.CropZoom));
        double w = r[2] / (z * fill()[0]), h = r[3] / (z * fill()[1]);
        double cx = r[0] + r[2] * (0.5 + value(ValueType.CropPanX) * roomX(z));
        double cy = r[1] + r[3] * (0.5 + value(ValueType.CropPanY) * roomY(z));
        return new double[]{cx - w / 2, cy - h / 2, w, h};
    }

    private void redraw() {
        if (canvas == null) return;
        double[] r = imageRect();
        picture.setFitWidth(r[2]);
        picture.setFitHeight(r[3]);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        double[] b = boxRect();
        g.setFill(Color.rgb(0, 0, 0, 0.6));
        g.fillRect(r[0], r[1], r[2], b[1] - r[1]);
        g.fillRect(r[0], b[1] + b[3], r[2], r[1] + r[3] - (b[1] + b[3]));
        g.fillRect(r[0], b[1], b[0] - r[0], b[3]);
        g.fillRect(b[0] + b[2], b[1], r[0] + r[2] - (b[0] + b[2]), b[3]);
        g.setStroke(Color.WHITE);
        g.setLineWidth(1.5);
        g.strokeRect(b[0], b[1], b[2], b[3]);
        g.setStroke(Color.rgb(255, 255, 255, 0.45));
        g.setLineWidth(1);
        g.strokeLine(b[0] + b[2] / 3, b[1], b[0] + b[2] / 3, b[1] + b[3]);
        g.strokeLine(b[0] + 2 * b[2] / 3, b[1], b[0] + 2 * b[2] / 3, b[1] + b[3]);
        g.strokeLine(b[0], b[1] + b[3] / 3, b[0] + b[2], b[1] + b[3] / 3);
        g.strokeLine(b[0], b[1] + 2 * b[3] / 3, b[0] + b[2], b[1] + 2 * b[3] / 3);
        g.setFill(Color.WHITE);
        double s = 9;
        for (double[] c : corners(b)) g.fillRect(c[0] - s / 2, c[1] - s / 2, s, s);
    }

    private static double[][] corners(double[] b) {
        return new double[][]{{b[0], b[1]}, {b[0] + b[2], b[1]}, {b[0], b[1] + b[3]}, {b[0] + b[2], b[1] + b[3]}};
    }

    private int dragMode;          // 0 none, 1 move, 2 resize
    private double grabDx, grabDy; // move: pointer offset from the box centre
    private double anchorX, anchorY; // resize: the fixed (opposite) corner
    private double sx, sy;          // resize: +1 / -1, the corner's side

    /** The pan (-1 ... 1) that puts the box's middle there. */
    private static double pan(double middle, double start, double length, double room) {
        return room <= 0 ? 0 : ((middle - start) / length - 0.5) / room;
    }

    private void installMouse() {
        canvas.setOnMousePressed(e -> {
            double[] b = boxRect();
            double[][] cs = corners(b);
            dragMode = 0;
            for (int i = 0; i < 4; i++) {
                if (Math.hypot(e.getX() - cs[i][0], e.getY() - cs[i][1]) <= 12) {
                    dragMode = 2;
                    double[] opp = cs[3 - i];
                    anchorX = opp[0];
                    anchorY = opp[1];
                    sx = i % 2 == 0 ? -1 : 1;
                    sy = i < 2 ? -1 : 1;
                    break;
                }
            }
            if (dragMode == 0 && e.getX() >= b[0] && e.getX() <= b[0] + b[2] && e.getY() >= b[1] && e.getY() <= b[1] + b[3]) {
                dragMode = 1;
                grabDx = e.getX() - (b[0] + b[2] / 2);
                grabDy = e.getY() - (b[1] + b[3] / 2);
            }
        });
        canvas.setOnMouseDragged(e -> {
            if (dragMode == 0) return;
            double[] r = imageRect();
            double z = Math.max(1, value(ValueType.CropZoom));
            if (dragMode == 1) {
                if (roomX(z) <= 0 && roomY(z) <= 0) return;
                double w = r[2] / (z * fill()[0]), h = r[3] / (z * fill()[1]);
                double cx = Math.max(r[0] + w / 2, Math.min(r[0] + r[2] - w / 2, e.getX() - grabDx));
                double cy = Math.max(r[1] + h / 2, Math.min(r[1] + r[3] - h / 2, e.getY() - grabDy));
                write(z, pan(cx, r[0], r[2], roomX(z)), pan(cy, r[1], r[3], roomY(z)));
            } else {
                double full = r[2] / fill()[0];                                  // the box's width without a zoom
                double w = Math.max(full / MAX_ZOOM, Math.min(full, Math.abs(e.getX() - anchorX)));
                double nz = Math.max(1, Math.min(MAX_ZOOM, full / w));
                double nw = full / nz, nh = r[3] / (nz * fill()[1]);
                double cx = anchorX + sx * nw / 2, cy = anchorY + sy * nh / 2;   // the box grows away from the fixed corner
                cx = Math.max(r[0] + nw / 2, Math.min(r[0] + r[2] - nw / 2, cx));
                cy = Math.max(r[1] + nh / 2, Math.min(r[1] + r[3] - nh / 2, cy));
                write(nz, pan(cx, r[0], r[2], roomX(nz)), pan(cy, r[1], r[3], roomY(nz)));
            }
            refresh(false);
        });
        canvas.setOnMouseReleased(e -> dragMode = 0);
        canvas.setOnScroll(e -> {
            double z = Math.max(1, value(ValueType.CropZoom));
            double nz = Math.max(1, Math.min(MAX_ZOOM, z * (e.getDeltaY() > 0 ? 1.08 : 1 / 1.08)));
            write(nz, xPan(), yPan());
            refresh(false);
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
