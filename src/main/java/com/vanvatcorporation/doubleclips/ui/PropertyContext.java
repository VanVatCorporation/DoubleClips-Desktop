package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

public interface PropertyContext {
    Clip getSelectedClip();
    /** Every selected clip (the primary included); just the primary when only one is selected. */
    default java.util.List<Clip> getSelectedClips() {
        Clip c = getSelectedClip();
        return c == null ? java.util.List.of() : java.util.List.of(c);
    }
    Track getSelectedTrack();
    /**
     * The clip A of the selected transition (the cube between two touching clips), or null. A transition and a clip are
     * never selected together, and a transition whose clips were deleted or moved apart is no longer selected.
     */
    Clip getSelectedTransitionSourceClip();
    /** Select the transition that ends this clip (clears the clip selection); no-op when no clip touches its end. */
    void selectTransition(Clip clipA);
    /** The clip B of the transition that ends {@code clipA} - the clip touching its end on the same track - or null. */
    Clip getTransitionNextClip(Clip clipA);
    /** The clip that touches the start of this one (null: none, no transition knot there). */
    default Clip getTransitionPreviousClip(Clip clip) { return null; }
    float getCurrentTime();
    float getTempTime();
    
    void refreshTimelineUI();
    void saveProject();
    /**
     * The clip's Reverse flag just changed (by the toggle, its undo or its redo): the editor makes the clip's reversed copy when the
     * flag is on, and lets go of it when it is off. The flag itself is already set. Default: nothing (no editor behind the panel).
     */
    default void applyReverse(Clip clip) {}
    /** Opens the internal crop / zoom / pan dialog for one clip (clip-level, not the media file). */
    default void editClipCrop(Clip clip) {}
    /** Opens the motion tracking window: the clip follows an object in a video clip it overlaps. */
    default void editMotionTracking(Clip clip) {}
    /** A slider drag: shows {@code props} for the clip in the preview without committing ({@code keyIndex} -1 = no keyframe). */
    default void showLiveProperties(Clip clip, com.vanvatcorporation.doubleclips.data.editing.VideoProperties props, int keyIndex) {}
    /** A short message that fades by itself. */
    default void notice(String text) {}
    /** The media files of the project changed (one was renamed): the media tab lists them again. */
    default void mediaFilesChanged() {}
    void executePropertyChange(String name, Runnable redo, Runnable undo);
    /** Runs {@code edits}, each of which calls {@link #executePropertyChange}; together they become ONE undo step. */
    default void asOneStep(Runnable edits) { edits.run(); }
    void addPropertyUpdater(Runnable updater);
    Timeline getTimeline();
    void refreshTrackHeaders();
    void updateCurrentTime(float time);
    void handleAddKeyframe();
    void handleClearKeyframes();
    void handleImportKeyframes();
    void handleExportKeyframes();
    void updatePropertiesPane();
    /** Rebuilds the panel after the current event; asked for several times, it is still done once. */
    default void updatePropertiesPaneSoon() { javafx.application.Platform.runLater(this::updatePropertiesPane); }
    com.vanvatcorporation.doubleclips.data.editing.VideoSettings getVideoSettings();
    /** Makes {@code fps} the project's frame rate, taking effect at once like a change in the video settings (ruler, keyframe grid, saved). */
    void changeProjectFrameRate(int fps);
    com.vanvatcorporation.doubleclips.data.ProjectData getProject();
    /** Which clip mask the canvas is editing (shared by the Mask panel and the preview gizmo). */
    MaskEditState maskEditState();
    /** Streams a mask edit that is still in flight (a slider drag) to the preview without committing it. */
    void showLiveMasks(com.vanvatcorporation.doubleclips.data.editing.Clip clip,
                       java.util.List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> masks);
    /** Puts the preview back on the committed project after a live edit ended. */
    void syncPreview();
    /** A chroma-key slider is being dragged: shows {@code keys} (the clip's whole list as the drag would commit it) in the preview without committing. */
    void showLiveChromaKeys(com.vanvatcorporation.doubleclips.data.editing.Clip clip,
                            java.util.List<com.vanvatcorporation.doubleclips.data.editing.ChromaKey> keys);
    /** An Adjust slider, wheel or point is being dragged: shows the clip with {@code grade} in the preview without committing. */
    default void showLiveGrade(Clip clip, com.vanvatcorporation.doubleclips.ColorGrade grade) {}
    /**
     * The eyedropper: the next click on the preview hands {@code onPicked} the colour of the pixel clicked (the frame as shown,
     * every layer composited). Returns false when there is no preview picture to pick from. One shot: it ends with the click
     * or with {@link #cancelColorPick()}.
     */
    boolean pickColorFromPreview(java.util.function.Consumer<javafx.scene.paint.Color> onPicked);
    /** Ends an eyedropper that is still waiting for its click (nothing happens when none is). */
    void cancelColorPick();
    /** Picker tile pictures made by the preview worker's real renderer (transitions and effects). */
    com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews tilePreviews();
}
