package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.MotionTrackApply;
import com.vanvatcorporation.doubleclips.MotionTracker;
import com.vanvatcorporation.doubleclips.MotionTracking;
import com.vanvatcorporation.doubleclips.TextLayoutEngine;
import com.vanvatcorporation.doubleclips.TextStyle;
import com.vanvatcorporation.doubleclips.VideoFrameReader;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.helper.BackgroundCutout;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Motion tracking, in a window of its own like {@link ClipCropDialog}: box an object in a video clip, track it, and the clip this was
 * opened for (text, picture or video) follows it. The following is ordinary position / scale keyframes ({@link MotionTrackApply}).
 * Cancel puts everything back; OK is ONE undo step. The desktop side of Android's MotionTrackWindow.
 */
public final class MotionTrackWindow {

    /** Longest side of the frames the tracker looks at. */
    private static final int TRACK_SIZE = 640;
    /** Frames in a row without the object after which tracking stops. */
    private static final int GIVE_UP_FRAMES = 20;
    private static final Color YELLOW = Color.web("#ffd60a");
    private static final String STEP_BOX = "Drag the yellow box around the object you want to follow, then click Track.";

    private final PropertyContext context;
    private final Clip clip;
    private final List<Clip> targets;
    private final MotionTrackApply.Stage stage;
    private final int[] textSize;

    private Clip target;
    /** The part of the timeline both clips are on. */
    private float from, to;
    private float time;   // timeline seconds
    /** The box shown: centre and size in fractions of the picture. */
    private final double[] box = {0.5, 0.5, 0.25, 0.25};
    /** The box was put there by hand and is not (yet) part of the track. */
    private boolean boxMoved;
    private MotionTracking.Smooth track;

    private volatile boolean stopTracking;
    private boolean tracking, closed, busy;
    private volatile int token;

    private Image picture;
    private Canvas canvas, rangeBar;
    private Slider timeSlider;
    private Label timeLabel, hint;
    private ComboBox<Clip> targetBox;
    private Button trackButton, onObject, clear;
    private CheckBox enabled, distance, size, showBox;

    private MotionTrackWindow(PropertyContext context, Clip clip, List<Clip> targets) {
        this.context = context;
        this.clip = clip;
        this.targets = targets;
        VideoSettings s = context.getVideoSettings();
        this.stage = new MotionTrackApply.Stage(s.videoWidth, s.videoHeight, s.isStretchToFull(), s.frameRate);
        this.textSize = textSize(context, clip);
        this.time = context.getCurrentTime();
        Clip before = MotionTrackApply.trackedTarget(context.getTimeline(), clip);
        takeTarget(before != null ? before : targets.get(0));
    }

    /** The size of a text clip's block as it is drawn; null for any other clip. */
    static int[] textSize(PropertyContext context, Clip clip) {
        if (clip.type != ClipType.TEXT) return null;
        float[] b = TextLayoutEngine.measure(TextStyle.of(clip, context.getVideoSettings().videoWidth, TextStyle.fontsDirOf(context.getProject())));
        return new int[]{Math.round(b[0]), Math.round(b[1])};
    }

    /** Opens the window, or says what is missing. */
    public static void open(PropertyContext context, Clip clip) {
        String missing = null;
        List<Clip> targets = null;
        if (!MotionTrackApply.canFollow(clip)) missing = "Pick a text, picture or video clip first. It will follow an object in a video clip.";
        else {
            targets = MotionTrackApply.targets(context.getTimeline(), clip);
            if (targets.isEmpty()) missing = "Put this clip over a video clip on another track first, then it can follow an object in that video.";
        }
        if (missing != null) {
            javafx.scene.control.Alert a = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION, I18n.t(missing));
            a.setTitle(I18n.t("Motion tracking"));
            a.setHeaderText(null);
            a.showAndWait();
            return;
        }
        new MotionTrackWindow(context, clip, targets).show();
    }

    /**
     * The clip was moved / resized in the preview: when it follows an object that is its new place relative to it for the whole track,
     * not one odd keyframe. The clip is as it was before the gesture. False = it follows nothing here, nothing was done.
     */
    static boolean moveTracked(PropertyContext context, Clip clip, double dx, double dy, double scaleX, double scaleY) {
        if (clip.motionTracking == null || !clip.motionTracking.isApplied()) return false;
        Clip target = MotionTrackApply.trackedTarget(context.getTimeline(), clip);
        if (target == null) return false;
        VideoSettings s = context.getVideoSettings();
        MotionTrackApply.adjust(clip, target, new MotionTrackApply.Stage(s.videoWidth, s.videoHeight, s.isStretchToFull(), s.frameRate),
                textSize(context, clip), context.getCurrentTime(), dx, dy, scaleX, scaleY);
        return true;
    }

    private void takeTarget(Clip t) {
        target = t;
        float[] meet = MotionTrackApply.overlap(clip, t);
        from = meet == null ? clip.startTime : meet[0];
        to = meet == null ? clip.startTime + clip.duration : meet[1];
        if (time < from || time >= to) time = from;
    }

    private MotionTracking data() { return clip.motionTracking; }

    /** The track, when it was made in the clip shown. */
    private boolean tracked() { return data() != null && data().hasTrack() && target.getClipName().equals(data().target); }

    private void apply() {
        MotionTrackApply.apply(clip, target, stage, textSize);
        context.syncPreview();
    }

    // ---- window ----------------------------------------------------------------------------------------------------------------

    private void show() {
        final KeyframesSnapshot before = KeyframesSnapshot.of(clip);
        canvas = new Canvas(640, 400);
        StackPane view = new StackPane(canvas);
        view.setStyle("-fx-background-color: #0b0b0b;");
        view.setMinSize(320, 200);
        canvas.setManaged(false);
        canvas.widthProperty().bind(view.widthProperty());
        canvas.heightProperty().bind(view.heightProperty());
        canvas.widthProperty().addListener(o -> redraw());
        canvas.heightProperty().addListener(o -> redraw());
        installMouse();

        timeSlider = new Slider(from, Math.max(from + 0.01, to), time);
        timeSlider.setMaxWidth(Double.MAX_VALUE);
        timeSlider.valueProperty().addListener((o, a, b) -> {
            if (busy || tracking) return;
            time = Math.min(b.floatValue(), lastMoment());
            boxMoved = false;
            refresh(true);
        });
        rangeBar = new Canvas(10, 8);
        StackPane rangeHolder = new StackPane(rangeBar);
        rangeHolder.setMinWidth(0);
        rangeHolder.setPrefHeight(10);
        rangeBar.setManaged(false);
        rangeBar.widthProperty().bind(rangeHolder.widthProperty());
        rangeBar.widthProperty().addListener(o -> drawRange());
        timeLabel = new Label();
        timeLabel.setStyle("-fx-font-family: monospace;");
        trackButton = new Button();
        trackButton.setOnAction(e -> { if (tracking) stopTracking = true; else startTracking(); });
        onObject = new Button(I18n.t("Place on object"));
        onObject.setOnAction(e -> placeOnObject());
        clear = new Button(I18n.t("Clear"));
        clear.setOnAction(e -> clearTrack());
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox buttons = new HBox(8, trackButton, onObject, clear, gap, timeLabel);
        buttons.setAlignment(Pos.CENTER_LEFT);
        VBox bottom = new VBox(6, timeSlider, rangeHolder, buttons);
        bottom.setPadding(new Insets(8, 12, 8, 12));

        targetBox = new ComboBox<>();
        targetBox.getItems().setAll(targets);
        targetBox.setValue(target);
        targetBox.setMaxWidth(Double.MAX_VALUE);
        targetBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(Clip c) { return c == null ? "" : String.format(Locale.US, "%s  (%.1fs)", c.getClipName(), c.startTime); }
            @Override public Clip fromString(String s) { return null; }
        });
        targetBox.setOnAction(e -> {
            if (busy || targetBox.getValue() == null || targetBox.getValue() == target) return;
            takeTarget(targetBox.getValue());
            busy = true;
            timeSlider.setMax(Math.max(from + 0.01, to));
            timeSlider.setMin(from);
            busy = false;
            boxMoved = false;
            picture = null;
            hint.setText(I18n.t(STEP_BOX));
            refresh(true);
        });
        hint = new Label(I18n.t(STEP_BOX));
        hint.setWrapText(true);
        hint.setMinHeight(90);
        hint.setAlignment(Pos.TOP_LEFT);
        enabled = option("Apply motion tracking");
        distance = option("Adjust distance with tracked object");
        size = option("Adjust size with tracked object");
        showBox = option("Show the tracker box during preview");
        showBox.setOnAction(e -> { data().showBox = showBox.isSelected(); refresh(false); });
        enabled.setOnAction(e -> { data().enabled = enabled.isSelected(); apply(); refresh(false); });
        distance.setOnAction(e -> { data().followDistance = distance.isSelected(); apply(); refresh(false); });
        size.setOnAction(e -> { data().followSize = size.isSelected(); apply(); refresh(false); });
        VBox side = new VBox(14, new Label(I18n.t("Follow an object in")), targetBox, hint, enabled, distance, size, showBox);
        side.setPadding(new Insets(14));
        side.setPrefWidth(290);

        Button ok = new Button(I18n.t("OK"));
        ok.setDefaultButton(true);
        Button cancel = new Button(I18n.t("Cancel"));
        cancel.setCancelButton(true);
        Region push = new Region();
        HBox.setHgrow(push, Priority.ALWAYS);
        HBox footer = new HBox(8, push, cancel, ok);
        footer.setPadding(new Insets(8, 12, 12, 12));

        BorderPane root = new BorderPane();
        root.setCenter(view);
        root.setRight(side);
        root.setBottom(new VBox(bottom, footer));
        Stage window = new Stage();
        window.setTitle(I18n.t("Motion tracking"));
        window.initModality(Modality.APPLICATION_MODAL);
        Scene scene = new Scene(root, 1020, 660);
        scene.getStylesheets().add(DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());
        scene.getStylesheets().add(DoubleClipsDesktop.class.getResource("/editor-studio.css").toExternalForm());
        window.setScene(scene);

        final boolean[] committed = {false};
        ok.setOnAction(e -> { committed[0] = true; window.close(); });
        cancel.setOnAction(e -> window.close());
        window.setOnHidden(e -> {
            closed = true;
            stopTracking = true;
            token++;
            if (committed[0]) {
                if (data() != null && !data().hasTrack()) clip.motionTracking = null;   // nothing was tracked
                final KeyframesSnapshot after = KeyframesSnapshot.of(clip);
                before.restore(clip);
                context.executePropertyChange("Motion tracking", () -> { after.restore(clip); changed(); }, () -> { before.restore(clip); changed(); });
            } else {
                before.restore(clip);
                changed();
            }
        });
        refresh(true);
        window.showAndWait();
    }

    private void changed() {
        context.syncPreview();
        context.refreshTimelineUI();
        context.saveProject();
        Platform.runLater(context::updatePropertiesPane);
    }

    private static CheckBox option(String text) {
        CheckBox c = new CheckBox(I18n.t(text));
        c.setWrapText(true);
        return c;
    }

    /** The clips' end is not on them any more: stay a hair before it. */
    private float lastMoment() { return Math.max(from, to - 1f / stage.frameRate); }

    /** Re-reads everything for the shown time; {@code newFrame}: the time moved, so the picture is fetched again. */
    private void refresh(boolean newFrame) {
        boolean has = tracked();
        track = has ? new MotionTracking.Smooth(data()) : null;
        if (has && !boxMoved && !tracking) System.arraycopy(track.at(MotionTrackApply.sourceTime(target, time)), 0, box, 0, 4);
        busy = true;
        try {
            timeSlider.setValue(time);
            timeLabel.setText(String.format(Locale.ROOT, "%.2fs / %.2fs", time - from, to - from));
            trackButton.setText(I18n.t(tracking ? "Stop" : has ? "Track again" : "Track"));
            timeSlider.setDisable(tracking);
            targetBox.setDisable(tracking || targets.size() < 2);
            clear.setDisable(!has || tracking);
            onObject.setDisable(!has || tracking || !data().enabled);
            enabled.setDisable(!has || tracking);
            distance.setDisable(!has || tracking || !data().enabled);
            size.setDisable(!has || tracking || !data().enabled);
            showBox.setDisable(!has || tracking || !data().enabled);
            enabled.setSelected(!has || data().enabled);
            distance.setSelected(data() == null || data().followDistance);
            size.setSelected(data() != null && data().followSize);
            showBox.setSelected(data() != null && data().showBox);
        } finally {
            busy = false;
        }
        drawRange();
        redraw();
        if (newFrame) grabFrame();
    }

    private void clearTrack() {
        MotionTracking m = data();
        if (m == null) return;
        MotionTrackApply.restoreBase(clip, m, stage.frameRate);
        clip.motionTracking = null;
        boxMoved = true;   // the box stays where it is shown
        context.syncPreview();
        hint.setText(I18n.t(STEP_BOX));
        refresh(false);
    }

    /** Puts the middle of the following clip on the middle of the box. */
    private void placeOnObject() {
        if (!tracked()) return;
        double[] m = MotionTrackApply.pictureToCanvas(target, time, stage), q = MotionTrackApply.quad(clip, time, stage, textSize);
        double[] at = track.at(MotionTrackApply.sourceTime(target, time));
        adjust(m[0] * at[0] + m[1] * at[1] + m[2] - (q[0] + q[4]) / 2, m[3] * at[0] + m[4] * at[1] + m[5] - (q[1] + q[5]) / 2);
    }

    private void adjust(double dx, double dy) {
        MotionTrackApply.adjust(clip, target, stage, textSize, time, dx, dy, 1, 1);
        context.syncPreview();
        refresh(false);
    }

    // ---- tracking ----------------------------------------------------------------------------------------------------------------

    private void startTracking() {
        if (picture == null) { hint.setText(I18n.t("This video's picture could not be read.")); return; }
        double k = Math.min(1, TRACK_SIZE / Math.max(picture.getWidth(), picture.getHeight()));
        final int w = Math.max(16, (int) Math.round(picture.getWidth() * k / 2) * 2), h = Math.max(16, (int) Math.round(picture.getHeight() * k / 2) * 2);
        final double[] start = box.clone();
        final boolean backwards = target.playsBackwards();
        final int fps = VideoFrameReader.FPS;
        final float startSource = MotionTrackApply.sourceTime(target, time), endSource = MotionTrackApply.sourceTime(target, to);
        final int first = Math.max(0, Math.round(startSource * fps));
        final int last = backwards ? Math.max(0, (int) Math.floor(endSource * fps)) : (int) Math.ceil(endSource * fps);
        final String path = target.getAbsolutePath(context.getProject());
        final int mine = ++token;
        final float startTime = time;
        stopTracking = false;
        tracking = true;
        boxMoved = false;
        hint.setText(I18n.t("Tracking..."));
        refresh(false);

        Thread worker = new Thread(() -> {
            final List<float[]> found = new ArrayList<>();
            final MotionTracker tracker = new MotionTracker(w, h);
            final int[] missing = {0};
            final long[] drawn = {0};
            final boolean[] lost = {false};
            final VideoFrameReader.Sink sink = (index, rgb) -> {
                if (stopTracking) return false;
                float seconds = index / (float) fps;
                float[] sample;
                if (found.isEmpty()) {
                    tracker.start(rgb, start[0] * w, start[1] * h, start[2] * w, start[3] * h);
                    sample = new float[]{seconds, (float) start[0], (float) start[1], (float) start[2], (float) start[3], 1f};
                } else {
                    MotionTracker.Result r = tracker.next(rgb);
                    if (!r.found()) {
                        if (++missing[0] < GIVE_UP_FRAMES) return true;   // hidden for a moment: bridged when it is back
                        lost[0] = true;
                        return false;
                    }
                    missing[0] = 0;
                    sample = new float[]{seconds, (float) (r.cx / w), (float) (r.cy / h), (float) (r.w / w), (float) (r.h / h), r.confidence};
                }
                found.add(sample);
                long now = System.currentTimeMillis();
                if (now - drawn[0] > 60) {
                    drawn[0] = now;
                    WritableImage frame = new WritableImage(w, h);
                    frame.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getByteRgbInstance(), rgb, 0, w * 3);
                    Platform.runLater(() -> showProgress(mine, frame, sample));
                }
                return true;
            };
            boolean failed = false;
            try {
                if (!backwards) {
                    VideoFrameReader.read(path, first, last - first + 1, w, h, sink);
                } else {   // a reversed clip shows the file from its end: short runs, each gone through from its last frame
                    final int run = 45;
                    for (int end = first; end >= last && !stopTracking && !lost[0]; end -= run) {
                        final int begin = Math.max(last, end - run + 1);
                        final List<byte[]> frames = new ArrayList<>();
                        VideoFrameReader.read(path, begin, end - begin + 1, w, h, (index, rgb) -> { frames.add(rgb.clone()); return !stopTracking; });
                        for (int i = frames.size() - 1; i >= 0; i--) if (!sink.frame(begin + i, frames.get(i))) break;
                    }
                }
            } catch (Exception | OutOfMemoryError e) {
                System.err.println("Motion tracking failed: " + e);
                failed = true;
            }
            final boolean bad = failed || found.size() < 2;
            Platform.runLater(() -> {
                if (closed || mine != token) return;
                finishTracking(found, bad, lost[0], startSource, endSource, startTime);
            });
        }, "motion-track");
        worker.setDaemon(true);
        worker.start();
    }

    private void showProgress(int mine, Image frame, float[] sample) {
        if (closed || mine != token || !tracking) return;
        time = Math.max(from, Math.min(lastMoment(), MotionTrackApply.timelineTime(target, sample[0])));
        for (int i = 0; i < 4; i++) box[i] = sample[i + 1];
        picture = frame;
        busy = true;
        timeSlider.setValue(time);
        busy = false;
        timeLabel.setText(String.format(Locale.ROOT, "%.2fs / %.2fs", time - from, to - from));
        redraw();
    }

    private void finishTracking(List<float[]> found, boolean failed, boolean lost, float startSource, float endSource, float startTime) {
        tracking = false;
        if (failed) {
            time = startTime;
            boxMoved = !tracked();
            hint.setText(I18n.t(stopTracking ? STEP_BOX : "Could not track here. Try a smaller box on a part with a clear colour."));
            refresh(true);
            return;
        }
        MotionTracking m = data();
        if (m == null || !target.getClipName().equals(m.target)) {
            MotionTracking fresh = new MotionTracking();
            if (m != null) {   // it followed something in another clip
                MotionTrackApply.restoreBase(clip, m, stage.frameRate);
                fresh.followDistance = m.followDistance;
                fresh.followSize = m.followSize;
                fresh.showBox = m.showBox;
            }
            MotionTrackApply.rememberBase(clip, fresh);
            fresh.target = target.getClipName();
            fresh.anchorTime = found.get(0)[0];
            clip.motionTracking = m = fresh;
        }
        m.enabled = true;
        // What was tracked from here on before is replaced, also past where this run ended.
        m.replace(Math.min(startSource, endSource) - 0.5f / VideoFrameReader.FPS, Math.max(startSource, endSource) + 1f / VideoFrameReader.FPS, found);
        time = Math.max(from, Math.min(lastMoment(), MotionTrackApply.timelineTime(target, found.get(found.size() - 1)[0])));
        if (lost) hint.setText(I18n.f("Lost the object at %s s. Move the box onto it and click Track again, or box a smaller part with a clear colour.",
                String.format(Locale.ROOT, "%.2f", time - from)));
        else hint.setText(I18n.t("Done. Drag the dashed frame to place your clip. If the box slips off the object somewhere, fix it there and track again."));
        apply();
        refresh(true);
    }

    private void grabFrame() {
        final int mine = ++token;
        final float seconds = MotionTrackApply.sourceTime(target, time);
        final String path = target.getAbsolutePath(context.getProject());
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(40);
                if (mine != token) return;   // the bar was dragged on meanwhile
                BufferedImage image = BackgroundCutout.frameAt(path, seconds);
                Image fx = javafx.embed.swing.SwingFXUtils.toFXImage(image, null);
                Platform.runLater(() -> { if (mine == token && !closed) { picture = fx; redraw(); } });
            } catch (Exception ignored) {
                // no picture: the box is drawn on a plain background
            }
        }, "track-frame");
        t.setDaemon(true);
        t.start();
    }

    // ---- the picture: the box on it and the following clip's frame -------------------------------------------------------------------

    /** The picture's rectangle inside the canvas: x, y, w, h. */
    private double[] imageRect() {
        double cw = canvas.getWidth(), ch = canvas.getHeight();
        double aspect = picture != null ? picture.getWidth() / picture.getHeight()
                : target.width > 0 && target.height > 0 ? target.width / (double) target.height : cw / Math.max(1, ch);
        double w = cw - 24, h = w / aspect;
        if (h > ch - 24) { h = ch - 24; w = h * aspect; }
        return new double[]{(cw - w) / 2, (ch - h) / 2, w, h};
    }

    /** The box in canvas coordinates: centre x, centre y, w, h. */
    private double[] boxRect(double[] r) {
        return new double[]{r[0] + box[0] * r[2], r[1] + box[1] * r[3], box[2] * r[2], box[3] * r[3]};
    }

    /** The following clip's corners on this canvas, or null when the target can't be seen through (scale 0). */
    private double[] clipQuad(double[] r) {
        double[] m = MotionTrackApply.pictureToCanvas(target, time, stage), q = MotionTrackApply.quad(clip, time, stage, textSize);
        double det = m[0] * m[4] - m[1] * m[3];
        if (Math.abs(det) < 1e-6) return null;
        double[] out = new double[8];
        for (int i = 0; i < 4; i++) {
            double x = q[i * 2] - m[2], y = q[i * 2 + 1] - m[5];
            out[i * 2] = r[0] + (x * m[4] - y * m[1]) / det * r[2];
            out[i * 2 + 1] = r[1] + (y * m[0] - x * m[3]) / det * r[3];
        }
        return out;
    }

    private void redraw() {
        if (canvas == null || timeLabel == null) return;
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        double[] r = imageRect();
        if (picture != null) g.drawImage(picture, r[0], r[1], r[2], r[3]);
        double[] b = boxRect(r);
        if (!tracking) {
            double[] q = clipQuad(r);
            if (q != null) {
                g.setStroke(Color.WHITE);
                g.setLineWidth(1.5);
                g.setLineDashes(6, 4);
                g.strokePolygon(new double[]{q[0], q[2], q[4], q[6]}, new double[]{q[1], q[3], q[5], q[7]}, 4);
                g.setLineWidth(1);
                g.strokeLine(b[0], b[1], (q[0] + q[4]) / 2, (q[1] + q[5]) / 2);
                g.setLineDashes();
            }
        }
        g.setStroke(YELLOW);
        g.setLineWidth(2);
        g.strokeRect(b[0] - b[2] / 2, b[1] - b[3] / 2, b[2], b[3]);
        g.strokeLine(b[0] - 9, b[1], b[0] + 9, b[1]);
        g.strokeLine(b[0], b[1] - 9, b[0], b[1] + 9);
        if (tracking) return;
        g.setFill(YELLOW);
        for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
            if (x != 0 || y != 0) g.fillOval(b[0] + x * b[2] / 2 - 4.5, b[1] + y * b[3] / 2 - 4.5, 9, 9);
        }
    }

    /** 0 nothing, 1 the box, 2 one of its handles, 3 the following clip. */
    private int mode;
    private int edgeX, edgeY;   // which side the handle moves: -1, 0, 1
    private double lastX, lastY;

    private void installMouse() {
        canvas.setOnMousePressed(e -> {
            mode = 0;
            if (tracking) return;
            double x = e.getX(), y = e.getY();
            double[] r = imageRect(), b = boxRect(r);
            boolean onBox = Math.abs(x - b[0]) <= b[2] / 2 && Math.abs(y - b[1]) <= b[3] / 2;
            double nearest = 11;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                if (i == 0 && j == 0) continue;
                double d = Math.hypot(x - b[0] - i * b[2] / 2, y - b[1] - j * b[3] / 2);
                // on a small box the handles must not cover its middle
                if (d < nearest && !(onBox && d > Math.min(b[2], b[3]) / 3)) { nearest = d; mode = 2; edgeX = i; edgeY = j; }
            }
            if (mode == 0) {
                double[] q = clipQuad(r);
                boolean onClip = q != null && tracked() && data().enabled && !boxMoved && inside(q, x, y);
                boolean smaller = q != null && Math.hypot(q[2] - q[0], q[3] - q[1]) * Math.hypot(q[6] - q[0], q[7] - q[1]) < b[2] * b[3];
                mode = onClip && (!onBox || smaller) ? 3 : onBox ? 1 : 0;
            }
            lastX = x;
            lastY = y;
        });
        canvas.setOnMouseDragged(e -> {
            if (mode == 0 || tracking) return;
            double[] r = imageRect();
            if (r[2] <= 0 || r[3] <= 0) return;
            double du = (e.getX() - lastX) / r[2], dv = (e.getY() - lastY) / r[3];
            lastX = e.getX();
            lastY = e.getY();
            if (mode == 3) {
                double[] m = MotionTrackApply.pictureToCanvas(target, time, stage);
                adjust(m[0] * du + m[1] * dv, m[3] * du + m[4] * dv);
                return;
            }
            if (mode == 1) {
                box[0] = clamp(box[0] + du, 0, 1);
                box[1] = clamp(box[1] + dv, 0, 1);
            } else {
                resize(0, edgeX, (e.getX() - r[0]) / r[2]);
                resize(1, edgeY, (e.getY() - r[1]) / r[3]);
            }
            if (!boxMoved) hint.setText(I18n.t("Click Track to follow it from this moment on."));
            boxMoved = true;
            redraw();
        });
        canvas.setOnMouseReleased(e -> mode = 0);
    }

    private static boolean inside(double[] q, double x, double y) {
        int sign = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            double cross = (q[j * 2] - q[i * 2]) * (y - q[i * 2 + 1]) - (q[j * 2 + 1] - q[i * 2 + 1]) * (x - q[i * 2]);
            int here = cross >= 0 ? 1 : -1;
            if (sign == 0) sign = here; else if (sign != here) return false;
        }
        return true;
    }

    /** One side of the box goes to {@code to}, the other stays. */
    private void resize(int axis, int side, double to) {
        if (side == 0) return;
        double fixed = box[axis] - side * box[axis + 2] / 2, length = clamp((clamp(to, 0, 1) - fixed) * side, 0.02, 1);
        box[axis + 2] = length;
        box[axis] = fixed + side * length / 2;
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    /** Under the time bar: which part of the clip is tracked (red where the object was hard to find). */
    private void drawRange() {
        if (rangeBar == null) return;
        GraphicsContext g = rangeBar.getGraphicsContext2D();
        double left = 8, w = rangeBar.getWidth() - 2 * left;
        g.clearRect(0, 0, rangeBar.getWidth(), 8);
        g.setFill(Color.web("#33383b"));
        g.fillRect(left, 2, w, 4);
        if (!tracked() || to <= from) return;
        MotionTracking m = data();
        for (int i = 0; i + 1 < m.count(); i++) {
            if (m.time(i + 1) - m.time(i) > 3f / VideoFrameReader.FPS) continue;   // not found in between
            float a = MotionTrackApply.timelineTime(target, m.time(i)), b = MotionTrackApply.timelineTime(target, m.time(i + 1));
            float lo = Math.max(from, Math.min(a, b)), hi = Math.min(to, Math.max(a, b));
            if (hi <= lo) continue;
            g.setFill(Color.web(m.samples[i * MotionTracking.STRIDE + 5] < 0.6f ? "#e0563c" : "#4fc3b0"));
            g.fillRect(left + (lo - from) / (to - from) * w, 2, (hi - lo) / (to - from) * w + 1, 4);
        }
    }
}
