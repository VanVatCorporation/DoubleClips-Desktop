package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import java.util.ArrayList;
import java.util.List;

import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.input.MouseEvent;

/**
 * A timeline clip node with a CapCut-style repeating thumbnail strip.
 *
 * Layout (front → back):
 *   ┌────────────────────────────────────────────┐
 *   │  name  timecode            [selection rim] │  ← overlay (mouse-transparent)
 *   │  [thumb][thumb][thumb][thumb]...           │  ← thumbnail HBox (clipped)
 *   │  teal background                           │
 *   └────────────────────────────────────────────┘
 *
 * Thumbnails expand / retract automatically when the node width changes
 * (i.e. when the zoom level changes).  Each tile is (height × 16/9) px wide.
 * Real frame images can be pushed in via {@link #setThumbnailImage(int, Image)}.
 */
public class ClipNode extends Pane {

    /** Aspect ratio used to compute each thumbnail tile's width. */
    private static final double THUMB_ASPECT = 16.0 / 9.0;

    private final Clip    clip;
    private final PropertyContext context;
    /** The clip's opacity / volume curves drawn on it (editable while the clip is selected). */
    private final ClipCurveLayer curves;
    /** The tiles of a video clip: plain image views placed by {@link #refreshThumbnails}. They are reused, never remade, when the zoom
        changes: a new node has to be styled, which made every step of a zoom slow. The first {@link #tileCount} are in use. */
    private final Pane    thumbnailRow;
    /** Only the tiles around the viewport have a view: view 0 shows tile {@link #tileFirst} of the clip's {@link #tileTotal}. */
    private int tileFirst, tileCount, tileTotal;
    private int wantedFirst, wantedCount;
    /** The tile total the pictures shown were made for: at another zoom they belong to other moments. */
    private int picturesTotal = -1;
    private final ImageView singleImageOverlay;
    private final javafx.beans.property.DoubleProperty singleFrom = new javafx.beans.property.SimpleDoubleProperty(0);
    private final javafx.beans.property.DoubleProperty singlePart = new javafx.beans.property.SimpleDoubleProperty(1);
    /** A video clip's own audio as a thin waveform band along the bottom edge (like the iOS app). */
    private final ImageView waveBand;
    private final javafx.beans.property.DoubleProperty waveBandWidth = new javafx.beans.property.SimpleDoubleProperty(0);
    private static final double WAVE_BAND_HEIGHT = 20;
    private volatile String waveSignature;
    private final Label   nameLabel;
    private final Label   timecodeLabel;
    private final Rectangle selBorder;
    /** Dashed coloured outline shown while the clip is part of a group (same colour for the whole group). */
    private final Rectangle groupMark;
    
    /**
     * Identifies what the current thumbnails / waveform were generated for (tile count, trim,
     * duration, zoom for waveforms ...). EditorWindow only regenerates when this changes, so a
     * zoom or an unrelated edit no longer re-decodes every clip. Volatile: background thumbnail
     * jobs read it to notice they have become stale.
     */
    private volatile String thumbSignature;
    /** Scale the keyframe knots were last laid out with; their drag maths must use the CURRENT one. */
    private float keyframePps = 100f;
    private double lastTileWidth = -1, lastTileHeight = -1;

    private java.util.function.Consumer<Keyframe> onKeyframeClicked;
    private Runnable onKeyframesModified;
    public interface KeyframeMoveHandler { void onKeyframeMoved(Keyframe kf, float oldTime, float newTime); }
    private KeyframeMoveHandler onKeyframeMoved;
    /** A mask keyframe edited on the timeline (moved or deleted): the clip's masks before and after, for one undo step. */
    public interface MaskKeysHandler { void edited(Clip clip, List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> before,
                                                  List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> after); }
    private MaskKeysHandler onMaskKeysEdited;
    private java.util.function.Consumer<Float> onMaskKeyframeClicked;   // the keyframe's time on the timeline

    public interface TrimHandler {
        void onTrimFinished(Clip clip,
                            float oldStart, float newStart,
                            float oldDur, float newDur,
                            float oldSTrim, float newSTrim,
                            float oldETrim, float newETrim);
    }
    private TrimHandler onTrimFinished;

    /** Pulls an edge being trimmed (timeline seconds) onto the playhead / a neighbouring clip's edge; returns the edge unchanged when nothing is near. */
    public interface TrimSnapper { float snapEdge(Clip clip, float edgeTime); }
    private TrimSnapper trimSnapper;

    /** Scrolls the timeline while a trim handle is held near its edge. {@code follow} trims again to where the mouse is, after a scroll. */
    public interface TrimScroller {
        /** @param follow trims to a place of the window and returns where the edge ended up, in pixels from time 0 */
        void trimming(double sceneX, double sceneY, java.util.function.DoubleUnaryOperator follow);
        void trimEnded();
    }
    private TrimScroller trimScroller;
    public void setTrimScroller(TrimScroller scroller) { this.trimScroller = scroller; }

    /** A place of the window along the timeline's content: it keeps counting while the timeline scrolls under the mouse. */
    private double contentX(double sceneX) { return getParent() == null ? sceneX : getParent().sceneToLocal(sceneX, 0).getX(); }

    private final Rectangle leftHandle;
    private final Rectangle rightHandle;

    /** The corners of a clip (the arc is twice the radius). */
    private static final double CLIP_ARC = 14;
    /** Widest clip (in timeline pixels) kept as a cached bitmap, see the constructor. */
    private static final double MAX_CACHED_WIDTH = 3000;
    private static final javafx.css.PseudoClass SELECTED_PSEUDO = javafx.css.PseudoClass.getPseudoClass("selected");

    /** clip-video, clip-text, ...: what editor-studio.css colours the clip by. */
    private static String kindStyleClass(com.vanvatcorporation.doubleclips.data.editing.ClipType type) {
        if (type == null) return "clip-video";
        return switch (type) {
            case VIDEO -> "clip-video";
            case AUDIO -> "clip-audio";
            case IMAGE -> "clip-image";
            case TEXT -> "clip-text";
            case EFFECT -> "clip-effect";
            case SCENE_3D -> "clip-scene";
            case TRANSITION -> "clip-transition";
            case SCRIPT -> "clip-script";
        };
    }

    /** A short dark line in the middle of a trim handle, shown with it. */
    private Rectangle trimGrip(Rectangle handle) {
        Rectangle grip = new Rectangle(2, 14);
        grip.getStyleClass().add("clip-trim-grip");
        grip.setArcWidth(2);
        grip.setArcHeight(2);
        grip.setMouseTransparent(true);
        grip.translateXProperty().bind(handle.translateXProperty().add(handle.widthProperty().subtract(2).divide(2)));
        grip.layoutYProperty().bind(heightProperty().subtract(14).divide(2));
        grip.visibleProperty().bind(handle.visibleProperty());
        return grip;
    }

    public ClipNode(Clip clip, PropertyContext context) {
        this.clip = clip;
        this.context = context;
        // The right-click menu of a clip belongs to the editor (EditorWindow.showClipMenu): one menu, not two.

        // Scrolling the timeline (it auto-scrolls every frame while playing) only moves the clips: each is drawn once into a
        // bitmap and that is moved, instead of redrawing its shadows and the rounded mask of its thumbnails every frame. Not for
        // a very wide clip (a zoomed-in long clip), whose bitmap would cost more than it saves.
        setCacheHint(javafx.scene.CacheHint.DEFAULT);
        widthProperty().addListener((o, was, w) -> setCache(w.doubleValue() > 0 && w.doubleValue() <= MAX_CACHED_WIDTH));

        // ── Teal background ───────────────────────────────────────────────────
        Rectangle bg = new Rectangle();
        bg.widthProperty().bind(widthProperty());
        bg.heightProperty().bind(heightProperty());
        bg.setArcWidth(CLIP_ARC);
        bg.setArcHeight(CLIP_ARC);
        bg.getStyleClass().add("clip-bg");

        // ── Thumbnail strip ───────────────────────────────────────────────────
        thumbnailRow = new Pane();
        thumbnailRow.setLayoutX(0);
        thumbnailRow.setLayoutY(0);
        thumbnailRow.prefWidthProperty().bind(widthProperty());
        thumbnailRow.prefHeightProperty().bind(heightProperty());
        thumbnailRow.maxWidthProperty().bind(widthProperty());
        thumbnailRow.maxHeightProperty().bind(heightProperty());
        // Clip so thumbs never overflow the rounded corners
        Rectangle thumbMask = new Rectangle();
        thumbMask.widthProperty().bind(widthProperty());
        thumbMask.heightProperty().bind(heightProperty());
        thumbMask.setArcWidth(CLIP_ARC);
        thumbMask.setArcHeight(CLIP_ARC);
        thumbnailRow.setClip(thumbMask);

        // ── Dark gradient scrim so labels are readable ────────────────────────
        Region scrim = new Region();
        scrim.getStyleClass().add("clip-label-scrim");
        scrim.prefWidthProperty().bind(widthProperty());
        scrim.prefHeightProperty().bind(heightProperty());
        scrim.setMouseTransparent(true);

        // ── Selection border ──────────────────────────────────────────────────
        selBorder = new Rectangle();
        selBorder.widthProperty().bind(widthProperty());
        selBorder.heightProperty().bind(heightProperty());
        selBorder.setArcWidth(CLIP_ARC);
        selBorder.setArcHeight(CLIP_ARC);
        selBorder.getStyleClass().add("clip-sel-border");
        selBorder.setFill(Color.TRANSPARENT);
        selBorder.setStroke(Color.TRANSPARENT);
        selBorder.setStrokeWidth(2.5);
        selBorder.setMouseTransparent(true);

        // ── Group outline ─────────────────────────────────────────────────────
        groupMark = new Rectangle();
        groupMark.widthProperty().bind(widthProperty());
        groupMark.heightProperty().bind(heightProperty());
        groupMark.setArcWidth(CLIP_ARC);
        groupMark.setArcHeight(CLIP_ARC);
        groupMark.setFill(Color.TRANSPARENT);
        groupMark.setStroke(Color.TRANSPARENT);
        groupMark.setStrokeWidth(1.5);
        groupMark.getStrokeDashArray().setAll(5.0, 3.0);
        groupMark.setMouseTransparent(true);
        groupMark.setVisible(false);

        // ── Overlay labels ────────────────────────────────────────────────────
        nameLabel = new Label(clip.getClipName());
        nameLabel.getStyleClass().add("clip-name-label");
        nameLabel.setMouseTransparent(true);
        nameLabel.setLayoutX(6);
        nameLabel.setLayoutY(3);
        // A label never reaches past the clip's end: text that is too long is cut with "...". An overflowing label widened this
        // node's bounds, and a click on the empty track right after the clip still hit it (see setPickOnBounds below).
        nameLabel.maxWidthProperty().bind(javafx.beans.binding.Bindings.max(0.0, widthProperty().subtract(12)));
        nameLabel.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);

        timecodeLabel = new Label(formatDuration(clip.duration));
        timecodeLabel.getStyleClass().add("clip-timecode-label");
        timecodeLabel.setMouseTransparent(true);
        timecodeLabel.setLayoutX(6);
        timecodeLabel.setLayoutY(17);
        timecodeLabel.maxWidthProperty().bind(javafx.beans.binding.Bindings.max(0.0, widthProperty().subtract(12)));
        timecodeLabel.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);

        // The clip's media is a pointer to a file that is gone or changed (see MediaLinks): say so on the clip.
        Label lostLabel = new Label(com.vanvatcorporation.doubleclips.i18n.I18n.t("Media lost"));
        lostLabel.setStyle("-fx-background-color: rgba(150,28,28,0.9); -fx-text-fill: white; -fx-font-size: 10px; -fx-font-weight: bold;"
                + " -fx-padding: 1 6 1 6; -fx-background-radius: 4;");
        lostLabel.setMouseTransparent(true);
        lostLabel.setLayoutX(6);
        lostLabel.setLayoutY(32);
        boolean mediaLost = context != null && context.getProject() != null
                && com.vanvatcorporation.doubleclips.MediaLinks.isLost(context.getProject().getProjectPath(), clip.getClipName());
        lostLabel.setVisible(mediaLost);
        lostLabel.setManaged(false);

        // ── Single Image Overlay ──────────────────────────────────────────────
        singleImageOverlay = new ImageView();
        singleImageOverlay.setMouseTransparent(true);
        singleImageOverlay.setPreserveRatio(false);
        singleImageOverlay.xProperty().bind(widthProperty().multiply(singleFrom));
        singleImageOverlay.fitWidthProperty().bind(widthProperty().multiply(singlePart));
        singleImageOverlay.fitHeightProperty().bind(heightProperty());
        singleImageOverlay.setVisible(false);

        // ── Audio band over the bottom of a video clip ────────────────────────
        waveBand = new ImageView();
        waveBand.setMouseTransparent(true);
        waveBand.setPreserveRatio(false);
        // The band covers one stretch of the clip (the part around the viewport), placed by setWaveformBand; it never reaches past the clip
        // (a trim in progress makes the clip shorter before the band is redrawn).
        waveBand.fitWidthProperty().bind(javafx.beans.binding.Bindings.max(0.0,
                javafx.beans.binding.Bindings.min(waveBandWidth, widthProperty().subtract(waveBand.layoutXProperty()))));
        waveBand.setFitHeight(WAVE_BAND_HEIGHT);
        waveBand.layoutYProperty().bind(heightProperty().subtract(WAVE_BAND_HEIGHT));
        waveBand.setVisible(false);

        // ── Trim Handles ──────────────────────────────────────────────────────
        double handleWidth = 12.0;
        leftHandle = new Rectangle(handleWidth, 0);
        leftHandle.heightProperty().bind(heightProperty());
        leftHandle.getStyleClass().add("clip-trim-handle");
        leftHandle.setFill(Color.web("#00D4FF"));
        leftHandle.setCursor(Cursor.H_RESIZE);
        leftHandle.setVisible(false);

        rightHandle = new Rectangle(handleWidth, 0);
        rightHandle.heightProperty().bind(heightProperty());
        rightHandle.translateXProperty().bind(widthProperty().subtract(handleWidth));
        rightHandle.getStyleClass().add("clip-trim-handle");
        rightHandle.setFill(Color.web("#00D4FF"));
        rightHandle.setCursor(Cursor.H_RESIZE);
        rightHandle.setVisible(false);
        // Trimming snaps to the playhead and nearby clip edges; say how to turn it off for one drag.
        String trimHint = com.vanvatcorporation.doubleclips.i18n.I18n.t("Drag to trim. Hold Alt to turn snapping off.");
        javafx.scene.control.Tooltip.install(leftHandle, new javafx.scene.control.Tooltip(trimHint));
        javafx.scene.control.Tooltip.install(rightHandle, new javafx.scene.control.Tooltip(trimHint));

        // A notch on each trim handle, so it reads as something to grab
        Rectangle leftGrip = trimGrip(leftHandle);
        Rectangle rightGrip = trimGrip(rightHandle);

        curves = new ClipCurveLayer(clip, new ClipCurveLayer.Host() {
            @Override public float pixelsPerSecond() { return keyframePps; }
            @Override public int frameRate() { return context != null && context.getVideoSettings() != null ? context.getVideoSettings().getFrameRate() : 30; }
            @Override public void commit(String name, com.vanvatcorporation.doubleclips.data.editing.ClipCurve.Snap before,
                                         com.vanvatcorporation.doubleclips.data.editing.ClipCurve.Snap after) { commitCurveEdit(name, before, after); }
            @Override public void seek(float globalTime) {
                if (context == null) return;
                context.updateCurrentTime(globalTime);   // no rebuild: a double-click on a point must find the same point twice
            }
        }, WAVE_BAND_HEIGHT);
        getChildren().addAll(bg, thumbnailRow, singleImageOverlay, waveBand, scrim, curves, nameLabel, timecodeLabel, lostLabel, groupMark, selBorder, leftHandle, rightHandle, leftGrip, rightGrip);

        // ── Refresh thumbnails when size changes (zoom) ───────────────────────
        widthProperty().addListener((o, ov, nv)  -> { if (nv.doubleValue() > 0) refreshThumbnails(); curves.setSize(getWidth(), getHeight()); });
        heightProperty().addListener((o, ov, nv) -> { if (nv.doubleValue() > 0) refreshThumbnails(); curves.setSize(getWidth(), getHeight()); });

        getStyleClass().addAll("clip-node", kindStyleClass(clip.type));
        // Only the clip's own shape takes clicks, not the bounds of everything drawn inside it.
        setPickOnBounds(false);
        refreshLabels();
    }

    /** Refresh name and duration labels. */
    public void refreshLabels() {
        // A text clip shows what it says (all text clips share a name); everything else its file
        boolean text = clip.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.TEXT
                && clip.textContent != null && !clip.textContent.isBlank();
        nameLabel.setText(text ? "T   " + clip.textContent.replace('\n', ' ').strip() : clip.getClipName());
        // A feature being pre-processed (optical flow, motion blur...) shows its progress beside the duration.
        String busy = com.vanvatcorporation.doubleclips.ClipProcessingTracker.get().clipLabel(clip);
        timecodeLabel.setText(busy == null ? formatDuration(clip.duration) : formatDuration(clip.duration) + "   " + busy);
    }

    // ── Public API ─────────────────────────────────────────────────────────────

    /**
     * Shows or hides the group outline. The colour comes from the group id, so two neighbouring groups look different.
     *
     * @param groupId the clip's id; ignored when {@code grouped} is false
     */
    public void setGrouped(boolean grouped, String groupId) {
        groupMark.setVisible(grouped);
        if (grouped) {
            int hue = Math.floorMod(groupId == null ? 0 : groupId.hashCode(), 360);
            groupMark.setStroke(Color.hsb(hue, 0.55, 1.0));
        }
    }

    /** Select / deselect visual highlight. */
    public void setSelected(boolean selected) {
        setSelected(selected, selected);
    }

    /**
     * @param showTrimHandles false for the non-primary clips of a multi-selection: they get the border
     *                        but not the trim handles (trimming acts on one clip at a time).
     */
    public void setSelected(boolean selected, boolean showTrimHandles) {
        selBorder.setStroke(selected ? Color.web("#00D4FF") : Color.TRANSPARENT);
        pseudoClassStateChanged(SELECTED_PSEUDO, selected);   // editor-studio.css draws the selection from this
        curves.setActive(selected && showTrimHandles);
        leftHandle.setVisible(selected && showTrimHandles);
        rightHandle.setVisible(selected && showTrimHandles);
        if (selected) toFront();
    }

    /**
     * Feed a decoded video-frame image into the given tile slot.
     * Call this from a background thread result once frames are decoded.
     */
    public void setThumbnailImage(int tileIndex, Image image) {
        int view = tileIndex - tileFirst;
        if (view < 0 || view >= tileCount) return;
        picturesTotal = tileTotal;
        ((ImageView) thumbnailRow.getChildren().get(view)).setImage(image);
    }

    /**
     * Sets a single image spanning the entire clip width.
     * Used for AUDIO, TEXT, EFFECT, and IMAGE clips instead of tiled thumbnails.
     */
    public void setSingleThumbnail(Image image) {
        thumbnailRow.setVisible(false);
        singleImageOverlay.setImage(image);
        singleImageOverlay.setVisible(true);
    }

    /** Tile count implied by the assigned size (same formula as {@link #refreshThumbnails()}). */
    public int computeTileCount() {
        double w = getPrefWidth() > 0 ? getPrefWidth() : getWidth();
        double h = getPrefHeight() > 0 ? getPrefHeight() : getHeight();
        if (w <= 0 || h <= 0) return 0;
        return (int) Math.ceil(w / (h * THUMB_ASPECT)) + 1;
    }

    /** Pixels from one tile to the next; 0 while the clip has no size. */
    public double tileStep() {
        double h = getPrefHeight() > 0 ? getPrefHeight() : getHeight();
        return h <= 0 ? 0 : h * THUMB_ASPECT + 1;
    }

    /** Which tiles are near the screen: a long clip has thousands, and each picture is a decode of its own. */
    public void setTileWindow(int first, int count) {
        wantedFirst = Math.max(0, first);
        wantedCount = Math.max(0, count);
        refreshThumbnails();
    }

    public int getTileFirst() { return tileFirst; }

    /**
     * The picture of a clip that is one image (a waveform), for the stretch from {@code from} to {@code to} of the clip's width (0..1).
     * It stretches with the clip while the zoom changes.
     */
    public void setSingleThumbnail(Image image, double from, double to) {
        singleFrom.set(from);
        singlePart.set(to - from);
        setSingleThumbnail(image);
    }

    /**
     * The audio band of a video clip; null hides it. The image shows the stretch of the clip that starts {@code x} pixels from its left
     * edge and is {@code width} pixels wide (a long clip only gets the stretch around the viewport, one bar per pixel).
     */
    public void setWaveformBand(Image image, double x, double width) {
        waveBand.setImage(image);
        waveBand.setLayoutX(x);
        waveBandWidth.set(width);
        waveBand.setVisible(image != null);
    }

    /** A small circle while the clip's pictures or sound are being read. FX thread; every start is followed by one end. */
    private javafx.scene.control.ProgressIndicator loadingCircle;
    private javafx.animation.PauseTransition loadingDelay;
    private int loadingJobs;

    public void loadingStarted() {
        if (loadingJobs++ > 0) return;
        if (loadingDelay == null) {
            loadingDelay = new javafx.animation.PauseTransition(javafx.util.Duration.millis(200));   // quick ones show nothing
            loadingDelay.setOnFinished(e -> {
                if (loadingJobs <= 0 || loadingCircle != null) return;
                loadingCircle = new javafx.scene.control.ProgressIndicator();
                loadingCircle.setManaged(false);
                loadingCircle.setMouseTransparent(true);
                loadingCircle.resizeRelocate(8, Math.max(0, (getHeight() - 16) / 2), 16, 16);
                getChildren().add(getChildren().indexOf(curves), loadingCircle);
            });
        }
        loadingDelay.playFromStart();
    }

    public void loadingEnded() {
        if (--loadingJobs > 0) return;
        loadingJobs = 0;
        if (loadingDelay != null) loadingDelay.stop();
        if (loadingCircle != null) getChildren().remove(loadingCircle);   // off the scene, its animation stops
        loadingCircle = null;
    }

    public String getWaveSignature() { return waveSignature; }
    public void setWaveSignature(String signature) { this.waveSignature = signature; }

    /** The clip's track is muted: its waveform is shown faded (the picture itself is not touched). */
    public void setAudioMuted(boolean muted) {
        double o = muted ? 0.3 : 1.0;
        waveBand.setOpacity(o);
        if (clip.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.AUDIO) singleImageOverlay.setOpacity(muted ? 0.4 : 1.0);
    }

    public String getThumbSignature() { return thumbSignature; }
    public void setThumbSignature(String signature) { this.thumbSignature = signature; }

    /** Number of currently rendered thumbnail tiles. */
    public int getTileCount() {
        if (tileCount == 0) refreshThumbnails();
        return tileCount;
    }

    public Clip getContainerClip() { return clip; }
    
    public void setOnKeyframeClicked(java.util.function.Consumer<Keyframe> handler) { this.onKeyframeClicked = handler; }
    public void setOnKeyframesModified(Runnable handler) { this.onKeyframesModified = handler; }
    public void setOnKeyframeMoved(KeyframeMoveHandler handler) { this.onKeyframeMoved = handler; }
    public void setOnMaskKeysEdited(MaskKeysHandler handler) { this.onMaskKeysEdited = handler; }
    public void setOnMaskKeyframeClicked(java.util.function.Consumer<Float> handler) { this.onMaskKeyframeClicked = handler; }
    public void setOnTrimFinished(TrimHandler handler) { this.onTrimFinished = handler; }
    public void setTrimSnapper(TrimSnapper snapper) { this.trimSnapper = snapper; }

    /** The scale a trim converts pixels to time with. */
    private double trimPps = 100;
    private boolean trimWired;

    /**
     * Gives the trim handles the timeline's scale. The editor calls this on every refresh, also in the middle of a drag (a save, a
     * thumbnail...), so the handles are only wired the first time: wiring them again forgot where the drag began, and the clip
     * jumped to -0.1 s with a length of 0.1 s.
     */
    public void setupTrimInteractions(double pixelsPerSecond) {
        trimPps = pixelsPerSecond;
        if (trimWired) return;
        trimWired = true;
        final boolean[] trimming = new boolean[1];       // between a press on a handle and its release
        final double[] dragStartTime = new double[1];    // where the mouse went down, in timeline seconds
        final float[] initialStartTime = new float[1];
        final float[] initialDuration = new float[1];
        final float[] initialStartTrim = new float[1];
        final float[] initialEndTrim = new float[1];
        final com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap[] dragMap = new com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap[1];
        // Reverse is fixed for the length of a drag (read at press time, see the handlers below).
        final boolean[] reversedDrag = new boolean[1];

        // --- Left Handle Drag ---
        leftHandle.setOnMousePressed(e -> {
            trimming[0] = true;
            dragStartTime[0] = contentX(e.getSceneX()) / trimPps;
            initialStartTime[0] = clip.startTime;
            initialDuration[0] = clip.duration;
            initialStartTrim[0] = clip.startClipTrim;
            initialEndTrim[0] = clip.endClipTrim;
            dragMap[0] = clip.timeMapSnapshot();
            reversedDrag[0] = clip.playsBackwards();
            e.consume();
        });

        final boolean[] freely = new boolean[1];     // Alt: no snapping
        final java.util.function.DoubleUnaryOperator trimLeft = sceneX -> {
            float deltaTime = (float) (contentX(sceneX) / trimPps - dragStartTime[0]);

            // Clamp delta so we don't trim before 0 or after originalDuration
            // and don't make clip too small
            float minDuration = 0.1f;

            // The dragged edge snaps to the playhead and to the edges of clips on this and the neighbouring tracks
            // (hold Alt to place it freely).
            float proposedDelta = deltaTime;
            if (trimSnapper != null && !freely[0]) proposedDelta = trimSnapper.snapEdge(clip, initialStartTime[0] + deltaTime) - initialStartTime[0];
            // The clip never starts before 0 on the timeline.
            proposedDelta = Math.max(-initialStartTime[0], proposedDelta);
            // Limit by minimum duration
            proposedDelta = Math.min(initialDuration[0] - minDuration, proposedDelta);

            if (clip.type == ClipType.VIDEO || clip.type == ClipType.AUDIO) {
                // The handle moves in TIMELINE seconds; the trim is in SOURCE seconds (they differ when the speed isn't 1).
                double s = dragMap[0].sourceOffset(proposedDelta);
                if (reversedDrag[0]) {
                    // A reversed video plays its used range backwards, so what sits at the clip's LEFT edge is the
                    // source's END: the left handle eats endClipTrim, never startClipTrim.
                    // Limit by source end (cannot extend past the end of the file)
                    if (s < -initialEndTrim[0]) { s = -initialEndTrim[0]; proposedDelta = (float) (s / dragMap[0].speedAt(0)); }
                    clip.endClipTrim = initialEndTrim[0] + (float) s;
                } else {
                    // Limit by source start (cannot trim before 0 of file)
                    if (s < -initialStartTrim[0]) { s = -initialStartTrim[0]; proposedDelta = (float) (s / dragMap[0].speedAt(0)); }
                    clip.startClipTrim = initialStartTrim[0] + (float) s;
                }
                clip.startTime = initialStartTime[0] + proposedDelta;
                clip.duration = initialDuration[0] - proposedDelta;
            } else {
                // Unlimited resources: IMAGE, TEXT, EFFECT, etc.
                // Just move start time and adjust duration, no trim needed
                clip.startTime = initialStartTime[0] + proposedDelta;
                clip.duration = initialDuration[0] - proposedDelta;
            }

            // Visual update
            updateVisuals(trimPps);
            return clip.startTime * trimPps;
        };
        leftHandle.setOnMouseDragged(e -> {
            if (!trimming[0]) { e.consume(); return; }
            freely[0] = e.isAltDown();
            trimLeft.applyAsDouble(e.getSceneX());
            if (trimScroller != null) trimScroller.trimming(e.getSceneX(), e.getSceneY(), trimLeft);
            e.consume();
        });

        leftHandle.setOnMouseReleased(e -> {
            if (!trimming[0]) { e.consume(); return; }
            trimming[0] = false;
            if (trimScroller != null) trimScroller.trimEnded();
            if (onTrimFinished != null) {
                onTrimFinished.onTrimFinished(clip,
                        initialStartTime[0], clip.startTime,
                        initialDuration[0], clip.duration,
                        initialStartTrim[0], clip.startClipTrim,
                        initialEndTrim[0], clip.endClipTrim);
            }
            e.consume();
        });

        // --- Right Handle Drag ---
        rightHandle.setOnMousePressed(e -> {
            trimming[0] = true;
            dragStartTime[0] = contentX(e.getSceneX()) / trimPps;
            initialStartTime[0] = clip.startTime;
            initialDuration[0] = clip.duration;
            initialStartTrim[0] = clip.startClipTrim;
            initialEndTrim[0] = clip.endClipTrim;
            dragMap[0] = clip.timeMapSnapshot();
            reversedDrag[0] = clip.playsBackwards();
            e.consume();
        });

        final java.util.function.DoubleUnaryOperator trimRight = sceneX -> {
            float deltaTime = (float) (contentX(sceneX) / trimPps - dragStartTime[0]);

            float minDuration = 0.1f;
            float proposedDelta = deltaTime;
            // The dragged edge snaps to the playhead and to the edges of clips on this and the neighbouring tracks
            // (hold Alt to place it freely).
            if (trimSnapper != null && !freely[0]) {
                float end = initialStartTime[0] + initialDuration[0];
                proposedDelta = trimSnapper.snapEdge(clip, end + deltaTime) - end;
            }

            // Limit by minimum duration
            proposedDelta = Math.max(-(initialDuration[0] - minDuration), proposedDelta);

            if (clip.type == ClipType.VIDEO || clip.type == ClipType.AUDIO) {
                // Source seconds the clip gains (+) or gives back (-) at its right edge.
                double base = dragMap[0].sourceOffset(initialDuration[0]);
                double s = dragMap[0].sourceOffset(initialDuration[0] + proposedDelta) - base;
                // Forward: the right edge is the source's END, so the right handle eats endClipTrim.
                // Reversed: the right edge is the source's START, so it eats startClipTrim instead.
                float room = reversedDrag[0] ? initialStartTrim[0] : initialEndTrim[0];
                if (s > room) {
                    s = room;
                    proposedDelta = (float) (dragMap[0].localTime(base + s) - initialDuration[0]);
                }

                clip.duration = initialDuration[0] + proposedDelta;
                if (reversedDrag[0]) clip.startClipTrim = initialStartTrim[0] - (float) s;
                else clip.endClipTrim = initialEndTrim[0] - (float) s;
            } else {
                // Unlimited resources: IMAGE, TEXT, EFFECT, etc.
                // Just adjust duration, no trim needed
                clip.duration = initialDuration[0] + proposedDelta;
            }

            // Visual update
            updateVisuals(trimPps);
            return (clip.startTime + clip.duration) * trimPps;
        };
        rightHandle.setOnMouseDragged(e -> {
            if (!trimming[0]) { e.consume(); return; }
            freely[0] = e.isAltDown();
            trimRight.applyAsDouble(e.getSceneX());
            if (trimScroller != null) trimScroller.trimming(e.getSceneX(), e.getSceneY(), trimRight);
            e.consume();
        });

        rightHandle.setOnMouseReleased(e -> {
            if (!trimming[0]) { e.consume(); return; }
            trimming[0] = false;
            if (trimScroller != null) trimScroller.trimEnded();
            if (onTrimFinished != null) {
                onTrimFinished.onTrimFinished(clip,
                        initialStartTime[0], clip.startTime,
                        initialDuration[0], clip.duration,
                        initialStartTrim[0], clip.startClipTrim,
                        initialEndTrim[0], clip.endClipTrim);
            }
            e.consume();
        });
    }

    private void updateVisuals(double pixelsPerSecond) {
        double w = clip.duration * pixelsPerSecond;
        setPrefWidth(w);
        setMinWidth(w);
        setMaxWidth(w);
        setLayoutX(clip.startTime * pixelsPerSecond);
        refreshLabels();
        updateKeyframes((float) pixelsPerSecond);
    }

    /** A finished edit of the opacity / volume curve: back to the state it started from, then one undoable change to the new one. */
    private void commitCurveEdit(String name, com.vanvatcorporation.doubleclips.data.editing.ClipCurve.Snap before,
                                 com.vanvatcorporation.doubleclips.data.editing.ClipCurve.Snap after) {
        if (context == null) return;
        before.restore(clip);
        Runnable refresh = () -> {
            context.refreshTimelineUI();
            context.saveProject();
            javafx.application.Platform.runLater(context::updatePropertiesPane);
        };
        context.executePropertyChange(name, () -> { after.restore(clip); refresh.run(); }, () -> { before.restore(clip); refresh.run(); });
    }

    /** What the knots were last built from (see {@link #knotSignature}). */
    private String knotsBuiltFrom;

    /** A keyframe outside the clip (trimmed, or pasted from a longer clip) is kept but not drawn: it would sit on another clip. */
    private boolean hidden(Keyframe k) {
        return !com.vanvatcorporation.doubleclips.data.editing.KeyframeCut.inside(k, clip);
    }

    /** Is a transition knot on the clip's start / end? */
    private boolean knotAtStart, knotAtEnd;

    /** A diamond's middle: halfway down the clip, or below the transition knot where that would cover it. */
    private double diamondY(double x, double h) {
        double reach = TransitionKnot.SIZE / 2 + 7;
        boolean covered = (knotAtStart && x < reach) || (knotAtEnd && x > clip.duration * keyframePps - reach);
        return covered ? h / 2 + TransitionKnot.SIZE / 2 + 10 : h / 2;
    }

    private String knotSignature(float pixelsPerSecond) {
        StringBuilder sb = new StringBuilder(32).append(pixelsPerSecond).append('|').append(getHeight() > 0 ? getHeight() : getPrefHeight())
                .append('|').append(clip.type).append(clip.isClipHasAudio).append('|').append(clip.duration).append(knotAtStart).append(knotAtEnd);
        if (clip.keyframes != null && clip.keyframes.keyframes != null) {
            for (Keyframe k : clip.keyframes.keyframes) {
                sb.append(';').append(System.identityHashCode(k)).append('@').append(k.getLocalTime()).append(k.channels).append(hidden(k));
            }
        }
        if (clip.hasMasks()) {
            for (int mi = 0; mi < clip.masks.size(); mi++) {
                com.vanvatcorporation.doubleclips.data.editing.ClipMask m = clip.masks.get(mi);
                sb.append("|m").append(mi);
                if (m.keys != null) for (com.vanvatcorporation.doubleclips.data.editing.ClipMask.MaskKeyframe k : m.keys) {
                    sb.append(';').append(System.identityHashCode(k)).append('@').append(k.time).append(k.values.keySet());
                }
            }
        }
        return sb.toString();
    }

    // ── Keyframe diamonds ──────────────────────────────────────────────────────

    /**
     * Rebuild keyframe diamond knots from the clip's keyframe list.
     * Called by EditorWindow after any keyframe add/remove and on zoom changes.
     */
    public void updateKeyframes(float pixelsPerSecond) {
        keyframePps = pixelsPerSecond;
        curves.setSize(getWidth() > 0 ? getWidth() : getPrefWidth(), getHeight() > 0 ? getHeight() : getPrefHeight());
        curves.refresh();
        boolean any = clip.keyframes != null && clip.keyframes.keyframes != null && !clip.keyframes.keyframes.isEmpty();
        knotAtStart = any && context.getTransitionPreviousClip(clip) != null;
        knotAtEnd = any && context.getTransitionNextClip(clip) != null;
        // The timeline refreshes on every click: the knots are only remade when what they show changed (else just recoloured).
        String knots = knotSignature(pixelsPerSecond);
        if (knots.equals(knotsBuiltFrom)) {
            refreshKeyframeHighlight();
            return;
        }
        // Remove existing knots first
        clearKeyframeKnots();
        knotsBuiltFrom = knots;
        buildMaskKnots(pixelsPerSecond);

        if (clip.keyframes == null || clip.keyframes.keyframes == null) return;

        double h = getHeight() > 0 ? getHeight() : getPrefHeight();
        double knotSize = 10.0;

        for (Keyframe kf : clip.keyframes.keyframes) {
            if (com.vanvatcorporation.doubleclips.data.editing.ClipCurve.drawnAsCurvePoint(clip, kf)) continue;   // it is a point on a curve
            if (hidden(kf)) continue;
            Rectangle knot = new Rectangle(knotSize, knotSize);
            styleKnot(knot, kf);
            knot.setStrokeWidth(1.5);
            knot.setArcWidth(0);
            knot.setArcHeight(0);
            knot.setRotate(45);
            knot.setMouseTransparent(false);
            knot.getStyleClass().add("keyframe-knot");
            // Which properties this keyframe belongs to ("All", or e.g. "Pos X, Scale Y").
            javafx.scene.control.Tooltip.install(knot, new javafx.scene.control.Tooltip(
                    I18n.f("Keyframe at %.2fs - %s", kf.getLocalTime(), kf.channelSummary())));

            // Tag so we can identify and remove these later
            knot.setUserData(kf);

            // Position: X = localTime * pps centred, Y = vertical centre
            double cx = kf.getLocalTime() * pixelsPerSecond;
            double cy = diamondY(cx, h);

            // A rotated 10×10 square has a visual diagonal of √2 * 10 ≈ 14
            // LayoutX/Y refer to the top-left of the un-rotated bounding box
            knot.setLayoutX(cx - knotSize / 2.0);
            knot.setLayoutY(cy - knotSize / 2.0);

            // Interaction
            knot.setOnMouseClicked(e -> {
                if (e.isStillSincePress() && onKeyframeClicked != null) {
                    onKeyframeClicked.accept(kf);
                    e.consume();
                }
            });

            final double[] dragStartX = new double[1];
            final double[] originalKnotX = new double[1];
            final float[] oldTime = new float[1];

            knot.setOnMousePressed(e -> {
                dragStartX[0] = e.getSceneX();
                originalKnotX[0] = knot.getLayoutX();
                oldTime[0] = kf.getLocalTime();
                e.consume();
            });

            knot.setOnMouseDragged(e -> {
                double deltaX = e.getSceneX() - dragStartX[0];
                double newLayoutX = originalKnotX[0] + deltaX;
                
                // Clamp to clip bounds (0 to width)
                double minX = -knotSize / 2.0;
                double maxX = getWidth() - knotSize / 2.0;
                newLayoutX = Math.max(minX, Math.min(maxX, newLayoutX));
                
                knot.setLayoutX(newLayoutX);
                
                // Update keyframe time temporarily
                double newCx = newLayoutX + knotSize / 2.0;
                double newLocalTime = newCx / keyframePps; // current scale, even after a zoom that only repositioned the knots
                kf.setLocalTime((float) newLocalTime);
                
                e.consume();
            });

            knot.setOnMouseReleased(e -> {
                if (!e.isStillSincePress()) {
                    if (clip.keyframes != null) {
                        if (context != null && context.getVideoSettings() != null) {
                            clip.keyframes.reassignKeyframes(context.getVideoSettings().getFrameRate());
                        }
                        clip.keyframes.sortKeyframe();
                    }
                    if (onKeyframeMoved != null) {
                        onKeyframeMoved.onKeyframeMoved(kf, oldTime[0], kf.getLocalTime());
                    }
                    if (onKeyframesModified != null) {
                        onKeyframesModified.run();
                    }
                }
                e.consume();
            });

            getChildren().add(knot);
        }
    }

    // ── Mask keyframe knots ──────────────────────────────────────────────────────

    /** Which keyframe of which mask a knot stands for. */
    private static final class MaskKnot {
        final int maskIndex;
        final com.vanvatcorporation.doubleclips.data.editing.ClipMask.MaskKeyframe key;

        MaskKnot(int maskIndex, com.vanvatcorporation.doubleclips.data.editing.ClipMask.MaskKeyframe key) {
            this.maskIndex = maskIndex;
            this.key = key;
        }
    }

    private static final Color MASK_KNOT = Color.web("#FFD23F");

    /**
     * One small amber diamond per mask keyframe, on a lower row than the clip's own (white / cyan) keyframes, so the
     * two kinds never sit on top of each other. Click = playhead there, drag = move it, right-click = delete.
     */
    private void buildMaskKnots(float pixelsPerSecond) {
        if (!clip.hasMasks()) return;
        double h = getHeight() > 0 ? getHeight() : getPrefHeight();
        final double size = 8.0;
        for (int mi = 0; mi < clip.masks.size(); mi++) {
            final int maskIndex = mi;
            com.vanvatcorporation.doubleclips.data.editing.ClipMask mask = clip.masks.get(mi);
            if (mask.keys == null) continue;
            for (com.vanvatcorporation.doubleclips.data.editing.ClipMask.MaskKeyframe key : mask.keys) {
                if (key.time < -0.01f || key.time > clip.duration + 0.01f) continue;   // like the clip's own, outside it
                Rectangle knot = new Rectangle(size, size);
                knot.setRotate(45);
                knot.setStrokeWidth(1.5);
                knot.setArcWidth(0);
                knot.setArcHeight(0);
                knot.getStyleClass().add("keyframe-knot");
                knot.setUserData(new MaskKnot(maskIndex, key));
                styleMaskKnot(knot, key);
                StringBuilder what = new StringBuilder();
                for (String raw : key.values.keySet()) {
                    com.vanvatcorporation.doubleclips.data.editing.ClipMask.Param p =
                            com.vanvatcorporation.doubleclips.data.editing.ClipMask.Param.byRaw(raw);
                    if (what.length() > 0) what.append(", ");
                    what.append(p == null ? raw : p.titleFor(mask.shape));
                }
                javafx.scene.control.Tooltip.install(knot, new javafx.scene.control.Tooltip(
                        I18n.f("Mask %d keyframe at %.2fs - %s", maskIndex + 1, key.time, what)));
                knot.setLayoutX(key.time * pixelsPerSecond - size / 2.0);
                knot.setLayoutY(Math.max(0, h - 14) - size / 2.0);

                knot.setOnMouseClicked(e -> {
                    if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY && e.isStillSincePress()
                            && onMaskKeyframeClicked != null) {
                        onMaskKeyframeClicked.accept(clip.startTime + key.time);
                        e.consume();
                    }
                });
                final double[] dragStartX = new double[1];
                final double[] originalX = new double[1];
                knot.setOnMousePressed(e -> {
                    dragStartX[0] = e.getSceneX();
                    originalX[0] = knot.getLayoutX();
                    e.consume();
                });
                knot.setOnMouseDragged(e -> {
                    if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
                    // Only the knot moves while dragging; the masks change once, on release (one undo step).
                    double x = originalX[0] + e.getSceneX() - dragStartX[0];
                    knot.setLayoutX(Math.max(-size / 2.0, Math.min(getWidth() - size / 2.0, x)));
                    e.consume();
                });
                knot.setOnMouseReleased(e -> {
                    if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY && !e.isStillSincePress()) {
                        float newTime = (float) ((knot.getLayoutX() + size / 2.0) / keyframePps);
                        int fps = context != null && context.getVideoSettings() != null ? context.getVideoSettings().getFrameRate() : 0;
                        editMaskKeys(maskIndex, key, (m, k) -> m.moveKeyframe(k, newTime, clip.duration, fps));
                    }
                    e.consume();
                });
                javafx.scene.control.ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
                javafx.scene.control.MenuItem delete = new javafx.scene.control.MenuItem(I18n.t("Delete mask keyframe"));
                delete.setOnAction(e -> editMaskKeys(maskIndex, key, (m, k) -> m.removeKeyframe(k)));
                menu.getItems().add(delete);
                knot.setOnContextMenuRequested(e -> {
                    menu.show(knot, e.getScreenX(), e.getScreenY());
                    e.consume();
                });
                getChildren().add(knot);
            }
        }
    }

    /** Applies an edit of one mask keyframe to a copy of the masks and reports before / after as one undo step. */
    private void editMaskKeys(int maskIndex, com.vanvatcorporation.doubleclips.data.editing.ClipMask.MaskKeyframe key,
                              java.util.function.BiConsumer<com.vanvatcorporation.doubleclips.data.editing.ClipMask,
                                      com.vanvatcorporation.doubleclips.data.editing.ClipMask.MaskKeyframe> edit) {
        List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> before =
                com.vanvatcorporation.doubleclips.data.editing.ClipMask.copyAll(clip.masks);
        List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> after =
                com.vanvatcorporation.doubleclips.data.editing.ClipMask.copyAll(clip.masks);
        com.vanvatcorporation.doubleclips.data.editing.ClipMask mask = after.get(maskIndex);
        int keyIndex = clip.masks.get(maskIndex).keys.indexOf(key);
        if (keyIndex >= 0) edit.accept(mask, mask.keys.get(keyIndex));
        if (java.util.Objects.equals(before, after)) {
            updateKeyframes(keyframePps); // a drag that changed nothing: put the knot back
            return;
        }
        if (onMaskKeysEdited != null) onMaskKeysEdited.edited(clip, before, after);
    }

    /** A mask knot is solid amber while the playhead is on it, an amber outline otherwise. */
    private void styleMaskKnot(Rectangle knot, com.vanvatcorporation.doubleclips.data.editing.ClipMask.MaskKeyframe key) {
        boolean active = context != null && Math.abs(clip.startTime + key.time - context.getCurrentTime())
                <= com.vanvatcorporation.doubleclips.constants.Constants.TRACK_CLIPS_MINIMUM_KEYFRAME_SPACE_SECONDS;
        knot.setFill(active ? MASK_KNOT : Color.web("#1e1e22"));
        knot.setStroke(MASK_KNOT);
    }

    /** The knot colour of a keyframe the playhead is on ("chosen": the properties panel edits it) vs the others. */
    public static final Color KNOT_ACTIVE = Color.web("#4A5FFF");
    private static final Color KNOT_IDLE_STROKE = Color.web("#00D4FF");

    private void styleKnot(Rectangle knot, Keyframe kf) {
        boolean active = context != null && Math.abs(kf.getGlobalTime(clip) - context.getCurrentTime())
                <= com.vanvatcorporation.doubleclips.constants.Constants.TRACK_CLIPS_MINIMUM_KEYFRAME_SPACE_SECONDS;
        knot.setFill(active ? KNOT_ACTIVE : Color.WHITE);
        knot.setStroke(active ? KNOT_ACTIVE : KNOT_IDLE_STROKE);
    }

    /** Recolours the knots for the current playhead (cheap; EditorWindow calls it whenever the time moves). */
    public void refreshKeyframeHighlight() {
        boolean clipKeys = clip.keyframes != null && clip.keyframes.keyframes != null && !clip.keyframes.keyframes.isEmpty();
        if (!clipKeys && !clip.hasMasks()) return;
        for (javafx.scene.Node n : getChildren()) {
            if (n instanceof Rectangle r) {
                if (r.getUserData() instanceof Keyframe kf) styleKnot(r, kf);
                else if (r.getUserData() instanceof MaskKnot mk) styleMaskKnot(r, mk.key);
            }
        }
    }

    /**
     * Zoom-time update: moves the existing knots to the new scale instead of destroying and
     * recreating every knot (and its handlers) for every clip on every zoom step.
     */
    public void relayoutKeyframeKnots(float pixelsPerSecond) {
        keyframePps = pixelsPerSecond;
        double knotSize = 10.0;
        for (javafx.scene.Node n : getChildren()) {
            if (n instanceof Rectangle r && r.getUserData() instanceof Keyframe kf) {
                double x = kf.getLocalTime() * pixelsPerSecond;
                r.setLayoutX(x - knotSize / 2.0);
                r.setLayoutY(diamondY(x, getHeight() > 0 ? getHeight() : getPrefHeight()) - knotSize / 2.0);
            } else if (n instanceof Rectangle r && r.getUserData() instanceof MaskKnot mk) {
                r.setLayoutX(mk.key.time * pixelsPerSecond - 8.0 / 2.0);
            }
        }
    }

    /** Remove all keyframe diamond knots (Rectangle nodes tagged with a Keyframe). */
    public void clearKeyframeKnots() {
        knotsBuiltFrom = null;   // the next update rebuilds them
        List<javafx.scene.Node> toRemove = new ArrayList<>();
        for (javafx.scene.Node n : getChildren()) {
            if (n instanceof Rectangle r && (r.getUserData() instanceof Keyframe || r.getUserData() instanceof MaskKnot)) {
                toRemove.add(n);
            }
        }
        getChildren().removeAll(toRemove);
    }

    // ── Thumbnail management ───────────────────────────────────────────────────

    /**
     * Recalculate tile count and widths to fill the current node width.
     * Called automatically on zoom (width change).
     */
    public void refreshThumbnails() {
        // Prefer the size the timeline assigned (pref == min == max) over the laid-out size: it is
        // correct immediately, whereas getWidth() lags a layout pass behind after a zoom.
        double w = getPrefWidth() > 0 ? getPrefWidth() : getWidth();
        double h = getPrefHeight() > 0 ? getPrefHeight() : getHeight();
        if (w <= 0 || h <= 0) return;

        double tw      = h * THUMB_ASPECT;                    // tile pixel width
        int    total   = clip.type == ClipType.VIDEO ? (int) Math.ceil(w / tw) + 1 : 0;   // +1 for partial right tile; the other kinds show one picture
        int    first   = Math.min(wantedFirst, total);
        int    needed  = Math.min(wantedCount, total - first);
        boolean resized = tw != lastTileWidth || h != lastTileHeight;
        if (first == tileFirst && needed == tileCount && total == tileTotal && !resized) return; // nothing changed

        List<javafx.scene.Node> tiles = thumbnailRow.getChildren();
        while (tiles.size() < needed) {
            ImageView iv = new ImageView();
            iv.setManaged(false);
            iv.setPreserveRatio(false);
            iv.setSmooth(true);
            iv.setVisible(false);
            tiles.add(iv);
        }
        // Scrolled: each picture goes along with its tile. While the zoom changes they stay where they are on the screen instead, so the
        // clip isn't empty until the pictures for the new zoom are there.
        int moved = first - tileFirst;
        if (moved != 0 && total == picturesTotal) {
            Image[] shown = new Image[tileCount];
            for (int i = 0; i < tileCount; i++) shown[i] = ((ImageView) tiles.get(i)).getImage();
            for (int i = 0; i < needed; i++) {
                int from = i + moved;
                ((ImageView) tiles.get(i)).setImage(from >= 0 && from < shown.length ? shown[from] : null);
            }
        }
        tileFirst = first;
        tileCount = needed;
        tileTotal = total;
        lastTileWidth = tw;
        lastTileHeight = h;
        for (int i = 0; i < tiles.size(); i++) {
            ImageView iv = (ImageView) tiles.get(i);
            boolean used = i < needed;
            if (used) {
                iv.setX((first + i) * (tw + 1));
                iv.setFitWidth(tw);
                iv.setFitHeight(h);
            } else {
                iv.setImage(null);   // out of use: its picture is not kept
            }
            iv.setVisible(used);
        }
    }

    // ── Private helpers ────────────────────────────────────────────────────────

    private static String formatDuration(float secs) {
        int total = (int) secs;
        int mm = total / 60, ss = total % 60;
        int ff = (int) ((secs - total) * 30);
        return String.format("%02d:%02d:%02d", mm, ss, ff);
    }
}
