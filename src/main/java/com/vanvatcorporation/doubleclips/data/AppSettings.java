package com.vanvatcorporation.doubleclips.data;

import java.util.prefs.Preferences;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

public class AppSettings {

    private static final AppSettings instance = new AppSettings();
    private final Preferences prefs;

    private final StringProperty themeMode = new SimpleStringProperty();
    // The app's language: "system" (follow the computer) or a code from AppLanguage.SUPPORTED ("en", "vi"...).
    private final StringProperty language = new SimpleStringProperty();
    private final BooleanProperty adsPopup = new SimpleBooleanProperty();
    private final BooleanProperty earlyAccessNotifications = new SimpleBooleanProperty();
    // Editor preview. proxy: play the low-res proxy clips instead of the originals (off = originals, like iOS).
    // gpuPreview: composite the preview with the OpenGL worker (the same engine as the OpenGL export).
    private final BooleanProperty previewUseProxy = new SimpleBooleanProperty();
    /** Moves and scales on the preview canvas snap to its edges / centre and to other clips (Android / iOS "Snap to guides"). */
    private final BooleanProperty snapToGuides = new SimpleBooleanProperty(true);
    /** The tiles of the transition, effect and animation pickers play by themselves; off = the one under the mouse plays. */
    private final BooleanProperty pickerAutoplay = new SimpleBooleanProperty(true);
    /** The export window: true = the two cards ("Overhaul"), false = the window with the command and the log ("Legacy"). */
    private final BooleanProperty exportOverhaul = new SimpleBooleanProperty(true);
    /** The Overhaul export shows the frame being rendered (OpenGL engine). */
    private final BooleanProperty exportShowsFrames = new SimpleBooleanProperty(true);
    /** What a clip, or the edge of one being trimmed, catches on the timeline: one of {@link #CLIP_SNAPPINGS}. */
    private final StringProperty clipSnapping = new SimpleStringProperty();
    /** How tall the timeline's tracks are, in px. */
    private final javafx.beans.property.IntegerProperty trackHeight = new javafx.beans.property.SimpleIntegerProperty();
    public static final int TRACK_HEIGHT_MIN = 44, TRACK_HEIGHT_MAX = 180, TRACK_HEIGHT_DEFAULT = 70;
    /** Nothing; the playhead with the same and the neighbouring tracks; every track's clip ends and keyframes, and the timeline's start. */
    public static final String[] CLIP_SNAPPINGS = {"none", "near", "all"};
    private final BooleanProperty gpuPreview = new SimpleBooleanProperty();
    /** New projects copy the media they import into their own Clips folder (true, how every project has worked) or only point at the original files. */
    private final BooleanProperty importCopiesMedia = new SimpleBooleanProperty(true);
    // Hardware (e.g. VideoToolbox) decoding for the GPU preview. Off by default: it can corrupt frames after a seek.
    private final BooleanProperty previewHardwareDecode = new SimpleBooleanProperty();
    /**
     * The size the GPU preview is drawn at (the export is never affected): "full" = the project's own canvas, "high" = at most
     * 1280 px on the long edge (how it always was), "medium" = 960, "low" = 640. Smaller is lighter to draw, read back and show.
     */
    private final StringProperty previewQuality = new SimpleStringProperty();
    
    // Length (seconds) given to anything that has no length of its own: text, images, effects, stickers...
    public static final float DEFAULT_CLIP_DURATION = 3.0f;
    public static final float MIN_CLIP_DURATION = 0.1f;
    public static final float MAX_CLIP_DURATION = 3600f;
    private final javafx.beans.property.FloatProperty defaultClipDuration = new javafx.beans.property.SimpleFloatProperty();

    /**
     * Advanced editing (EXPERIMENTAL): formulas on clip properties. Hidden in Settings until unlocked (tap the About title 7 times), off by
     * default, and only on this computer. While it is off no formula ever runs and scripts stay hidden.
     */
    private final BooleanProperty advancedEditing = new SimpleBooleanProperty();

    /** The speed from which an export may use the nearest keyframe (see FastSpeedup); 0 = always the exact frame. */
    public static final float DEFAULT_FAST_SPEEDUP = 30f;
    private final javafx.beans.property.FloatProperty fastSpeedup = new javafx.beans.property.SimpleFloatProperty();

    /** Auto-save: the project is written once nothing was done for {@link #getAutoSaveSeconds} after an edit (see AutoSaver). */
    public static final float DEFAULT_AUTO_SAVE_SECONDS = 3f, MIN_AUTO_SAVE_SECONDS = 1f, MAX_AUTO_SAVE_SECONDS = 600f;
    private final BooleanProperty autoSave = new SimpleBooleanProperty(true);
    /** Pages, cards and overlays of the main window move a little when they come and go. */
    private final BooleanProperty layoutAnimations = new SimpleBooleanProperty(true);
    /** How the Projects page is sorted: new, old, name, duration or size. */
    private String projectSort = "new";
    private final javafx.beans.property.FloatProperty autoSaveSeconds = new javafx.beans.property.SimpleFloatProperty();

    private final StringProperty saveKeybind = new SimpleStringProperty();
    private final StringProperty deleteKeybind = new SimpleStringProperty();
    private final StringProperty selectAllKeybind = new SimpleStringProperty();
    private final StringProperty undoKeybind = new SimpleStringProperty();
    private final StringProperty redoKeybind = new SimpleStringProperty();
    private final StringProperty togglePlayKeybind = new SimpleStringProperty();
    private final StringProperty copyKeybind = new SimpleStringProperty();
    private final StringProperty cutKeybind = new SimpleStringProperty();
    private final StringProperty pasteKeybind = new SimpleStringProperty();
    private final StringProperty groupKeybind = new SimpleStringProperty();
    private final StringProperty ungroupKeybind = new SimpleStringProperty();
    private final StringProperty prevFrameKeybind = new SimpleStringProperty();
    private final StringProperty nextFrameKeybind = new SimpleStringProperty();

    private AppSettings() {
        prefs = Preferences.userNodeForPackage(AppSettings.class);
        
        // Load defaults or saved values
        themeMode.set(prefs.get("theme_mode", "dark")); // "dark", "light", "system"
        language.set(prefs.get("app_language", "system"));
        adsPopup.set(prefs.getBoolean("ads_popup", true));
        earlyAccessNotifications.set(prefs.getBoolean("early_access_notifications", true));
        previewUseProxy.set(prefs.getBoolean("preview_use_proxy", false));
        snapToGuides.set(prefs.getBoolean("preview_snap_guides", true));
        pickerAutoplay.set(prefs.getBoolean("picker_autoplay", true));
        clipSnapping.set(normalSnapping(prefs.get("clip_snapping", "near")));
        trackHeight.set(clampTrackHeight(prefs.getInt("track_height", TRACK_HEIGHT_DEFAULT)));
        exportOverhaul.set(!"legacy".equals(prefs.get("export_layout", "overhaul")));
        exportShowsFrames.set(prefs.getBoolean("export_show_frames", true));
        gpuPreview.set(prefs.getBoolean("gpu_preview", true));
        importCopiesMedia.set(prefs.getBoolean("import_copies_media", true));
        previewHardwareDecode.set(prefs.getBoolean("preview_hw_decode", false));
        previewQuality.set(normalQuality(prefs.get("preview_quality", "high")));
        defaultClipDuration.set(clampDuration(prefs.getFloat("default_clip_duration", DEFAULT_CLIP_DURATION)));
        advancedEditing.set(prefs.getBoolean("advanced_editing", false));
        com.vanvatcorporation.doubleclips.Formulas.enabled = advancedEditing.get();
        fastSpeedup.set(clampFastSpeedup(prefs.getFloat("fast_speedup", DEFAULT_FAST_SPEEDUP)));
        autoSave.set(prefs.getBoolean("auto_save", true));
        layoutAnimations.set(prefs.getBoolean("layout_animations", true));
        projectSort = prefs.get("project_sort", "new");
        autoSaveSeconds.set(clampAutoSaveSeconds(prefs.getFloat("auto_save_seconds", DEFAULT_AUTO_SAVE_SECONDS)));
        saveKeybind.set(prefs.get("save_keybind", "Shortcut+S"));
        deleteKeybind.set(prefs.get("delete_keybind", "DELETE"));
        selectAllKeybind.set(prefs.get("select_all_keybind", "Shortcut+A"));
        undoKeybind.set(prefs.get("undo_keybind", "Shortcut+Z"));
        redoKeybind.set(prefs.get("redo_keybind", "Shortcut+Shift+Z"));
        togglePlayKeybind.set(prefs.get("toggle_play_keybind", "SPACE"));
        copyKeybind.set(prefs.get("copy_keybind", "Shortcut+C"));
        cutKeybind.set(prefs.get("cut_keybind", "Shortcut+X"));
        pasteKeybind.set(prefs.get("paste_keybind", "Shortcut+V"));
        groupKeybind.set(prefs.get("group_keybind", "Shortcut+G"));
        ungroupKeybind.set(prefs.get("ungroup_keybind", "Shortcut+Shift+G"));
        prevFrameKeybind.set(prefs.get("prev_frame_keybind", "LEFT"));
        nextFrameKeybind.set(prefs.get("next_frame_keybind", "RIGHT"));

        // Save on change
        themeMode.addListener((obs, oldVal, newVal) -> prefs.put("theme_mode", newVal));
        language.addListener((obs, oldVal, newVal) -> prefs.put("app_language", newVal));
        adsPopup.addListener((obs, oldVal, newVal) -> prefs.putBoolean("ads_popup", newVal));
        earlyAccessNotifications.addListener((obs, oldVal, newVal) -> prefs.putBoolean("early_access_notifications", newVal));
        previewUseProxy.addListener((obs, oldVal, newVal) -> prefs.putBoolean("preview_use_proxy", newVal));
        snapToGuides.addListener((obs, oldVal, newVal) -> prefs.putBoolean("preview_snap_guides", newVal));
        pickerAutoplay.addListener((obs, oldVal, newVal) -> prefs.putBoolean("picker_autoplay", newVal));
        clipSnapping.addListener((obs, oldVal, newVal) -> prefs.put("clip_snapping", newVal));
        trackHeight.addListener((obs, oldVal, newVal) -> prefs.putInt("track_height", newVal.intValue()));
        exportOverhaul.addListener((obs, oldVal, newVal) -> prefs.put("export_layout", newVal ? "overhaul" : "legacy"));
        exportShowsFrames.addListener((obs, oldVal, newVal) -> prefs.putBoolean("export_show_frames", newVal));
        gpuPreview.addListener((obs, oldVal, newVal) -> prefs.putBoolean("gpu_preview", newVal));
        importCopiesMedia.addListener((obs, oldVal, newVal) -> prefs.putBoolean("import_copies_media", newVal));
        previewHardwareDecode.addListener((obs, oldVal, newVal) -> prefs.putBoolean("preview_hw_decode", newVal));
        previewQuality.addListener((obs, oldVal, newVal) -> prefs.put("preview_quality", normalQuality(newVal)));
        defaultClipDuration.addListener((obs, oldVal, newVal) -> prefs.putFloat("default_clip_duration", newVal.floatValue()));
        advancedEditing.addListener((obs, oldVal, newVal) -> {
            prefs.putBoolean("advanced_editing", newVal);
            com.vanvatcorporation.doubleclips.Formulas.enabled = newVal;
        });
        edgeScrollSpeed.set(clampEdgeScrollSpeed(prefs.getInt("edge_scroll_speed", DEFAULT_EDGE_SCROLL_SPEED)));
        edgeScrollSpeed.addListener((obs, oldVal, newVal) -> prefs.putInt("edge_scroll_speed", newVal.intValue()));
        fastSpeedup.addListener((obs, oldVal, newVal) -> prefs.putFloat("fast_speedup", newVal.floatValue()));
        autoSave.addListener((obs, oldVal, newVal) -> prefs.putBoolean("auto_save", newVal));
        layoutAnimations.addListener((obs, oldVal, newVal) -> prefs.putBoolean("layout_animations", newVal));
        autoSaveSeconds.addListener((obs, oldVal, newVal) -> prefs.putFloat("auto_save_seconds", newVal.floatValue()));
        saveKeybind.addListener((obs, oldVal, newVal) -> prefs.put("save_keybind", newVal));
        deleteKeybind.addListener((obs, oldVal, newVal) -> prefs.put("delete_keybind", newVal));
        selectAllKeybind.addListener((obs, oldVal, newVal) -> prefs.put("select_all_keybind", newVal));
        undoKeybind.addListener((obs, oldVal, newVal) -> prefs.put("undo_keybind", newVal));
        redoKeybind.addListener((obs, oldVal, newVal) -> prefs.put("redo_keybind", newVal));
        togglePlayKeybind.addListener((obs, oldVal, newVal) -> prefs.put("toggle_play_keybind", newVal));
        copyKeybind.addListener((obs, oldVal, newVal) -> prefs.put("copy_keybind", newVal));
        cutKeybind.addListener((obs, oldVal, newVal) -> prefs.put("cut_keybind", newVal));
        pasteKeybind.addListener((obs, oldVal, newVal) -> prefs.put("paste_keybind", newVal));
        groupKeybind.addListener((obs, oldVal, newVal) -> prefs.put("group_keybind", newVal));
        ungroupKeybind.addListener((obs, oldVal, newVal) -> prefs.put("ungroup_keybind", newVal));
        prevFrameKeybind.addListener((obs, oldVal, newVal) -> prefs.put("prev_frame_keybind", newVal));
        nextFrameKeybind.addListener((obs, oldVal, newVal) -> prefs.put("next_frame_keybind", newVal));
    }

    public static AppSettings getInstance() {
        return instance;
    }

    // Not persisted: true while the Settings screen is waiting for the user to press a new shortcut, so the
    // editor's own key handling stays out of the way and the key press reaches the recorder instead.
    private volatile boolean recordingKeybind = false;
    public boolean isRecordingKeybind() { return recordingKeybind; }
    public void setRecordingKeybind(boolean value) { recordingKeybind = value; }

    // The editor's panel layout (docked order, sizes, floating windows) as JSON, written by DockManager.
    // Empty = the default layout. A java.util.prefs value is limited to 8192 characters; the layout is far smaller.
    public String getEditorLayout() { return prefs.get("editor_layout", ""); }
    public void setEditorLayout(String json) {
        if (json == null || json.isEmpty() || json.length() > Preferences.MAX_VALUE_LENGTH) prefs.remove("editor_layout");
        else prefs.put("editor_layout", json);
    }

    public String getThemeMode() { return themeMode.get(); }
    public void setThemeMode(String value) { themeMode.set(value); }
    public StringProperty themeModeProperty() { return themeMode; }

    /** "system" or a language code (see AppLanguage). */
    public String getLanguage() { return language.get(); }
    public void setLanguage(String value) { language.set(value); }
    public StringProperty languageProperty() { return language; }

    public boolean isAdsPopup() { return adsPopup.get(); }
    public void setAdsPopup(boolean value) { adsPopup.set(value); }
    public BooleanProperty adsPopupProperty() { return adsPopup; }

    public boolean isEarlyAccessNotifications() { return earlyAccessNotifications.get(); }
    public void setEarlyAccessNotifications(boolean value) { earlyAccessNotifications.set(value); }
    public BooleanProperty earlyAccessNotificationsProperty() { return earlyAccessNotifications; }
    
    public boolean isPreviewUseProxy() { return previewUseProxy.get(); }
    public boolean isPickerAutoplay() { return pickerAutoplay.get(); }
    public void setPickerAutoplay(boolean value) { pickerAutoplay.set(value); }
    public boolean isExportOverhaul() { return exportOverhaul.get(); }
    public void setExportOverhaul(boolean value) { exportOverhaul.set(value); }
    public boolean isExportShowsFrames() { return exportShowsFrames.get(); }
    public void setExportShowsFrames(boolean value) { exportShowsFrames.set(value); }
    private static int clampTrackHeight(int v) { return Math.max(TRACK_HEIGHT_MIN, Math.min(TRACK_HEIGHT_MAX, v)); }
    public int getTrackHeight() { return trackHeight.get(); }
    public void setTrackHeight(int px) { trackHeight.set(clampTrackHeight(px)); }
    public javafx.beans.property.ReadOnlyIntegerProperty trackHeightProperty() { return trackHeight; }

    public String getClipSnapping() { return clipSnapping.get(); }
    public void setClipSnapping(String value) { clipSnapping.set(normalSnapping(value)); }
    private static String normalSnapping(String value) { return "none".equals(value) || "all".equals(value) ? value : "near"; }
    public boolean isSnapToGuides() { return snapToGuides.get(); }
    public void setSnapToGuides(boolean value) { snapToGuides.set(value); }
    public void setPreviewUseProxy(boolean value) { previewUseProxy.set(value); }
    public BooleanProperty previewUseProxyProperty() { return previewUseProxy; }

    public static final String[] PREVIEW_QUALITIES = {"full", "high", "medium", "low"};

    /**
     * A known quality, or "high". Spelled out instead of looking in {@link #PREVIEW_QUALITIES}: the constructor runs while the
     * class is still being set up (the instance above is created first), when that array is still null.
     */
    private static String normalQuality(String q) {
        if (q == null) return "high";
        return switch (q) {
            case "full", "high", "medium", "low" -> q;
            default -> "high";
        };
    }

    public String getPreviewQuality() { return previewQuality.get(); }
    public void setPreviewQuality(String value) { previewQuality.set(normalQuality(value)); }
    public StringProperty previewQualityProperty() { return previewQuality; }

    /**
     * The longest side the preview is drawn at for a canvas whose long side is {@code canvasLongEdge}: the canvas itself for
     * "full" (at most 4096, what a preview never needs more than), otherwise the level's cap.
     */
    public static int previewMaxEdge(String quality, int canvasLongEdge) {
        return switch (normalQuality(quality)) {
            case "full" -> Math.max(640, Math.min(4096, canvasLongEdge));
            case "medium" -> 960;
            case "low" -> 640;
            default -> 1280;
        };
    }

    public boolean isPreviewHardwareDecode() { return previewHardwareDecode.get(); }
    public void setPreviewHardwareDecode(boolean value) { previewHardwareDecode.set(value); }
    public BooleanProperty previewHardwareDecodeProperty() { return previewHardwareDecode; }

    public boolean isAdvancedEditing() { return advancedEditing.get(); }
    public void setAdvancedEditing(boolean value) { advancedEditing.set(value); }
    public BooleanProperty advancedEditingProperty() { return advancedEditing; }
    /** The Advanced editing group is shown in Settings only after the About title was tapped 7 times (kept, like Android's developer options). */
    public boolean isAdvancedEditingUnlocked() { return prefs.getBoolean("advanced_editing_unlocked", false); }
    public void setAdvancedEditingUnlocked(boolean v) { prefs.putBoolean("advanced_editing_unlocked", v); }
    /** The first-enable warning (it can break projects; make a backup) was already accepted. */
    public boolean isAdvancedEditingWarned() { return prefs.getBoolean("advanced_editing_warned", false); }
    public void setAdvancedEditingWarned(boolean v) { prefs.putBoolean("advanced_editing_warned", v); }

    public boolean isImportCopiesMedia() { return importCopiesMedia.get(); }
    public void setImportCopiesMedia(boolean value) { importCopiesMedia.set(value); }
    public BooleanProperty importCopiesMediaProperty() { return importCopiesMedia; }

    public boolean isGpuPreview() { return gpuPreview.get(); }
    public void setGpuPreview(boolean value) { gpuPreview.set(value); }
    public BooleanProperty gpuPreviewProperty() { return gpuPreview; }

    private static float clampDuration(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return DEFAULT_CLIP_DURATION;
        return Math.max(MIN_CLIP_DURATION, Math.min(MAX_CLIP_DURATION, v));
    }

    /** Seconds a clip without a length of its own (text, image, effect, sticker...) gets when it is added. */
    public float getDefaultClipDuration() { return defaultClipDuration.get(); }
    public void setDefaultClipDuration(float value) { defaultClipDuration.set(clampDuration(value)); }
    public javafx.beans.property.FloatProperty defaultClipDurationProperty() { return defaultClipDuration; }

    /** How fast the timeline scrolls while something is held at its edge, in percent of the normal speed. */
    public static final int DEFAULT_EDGE_SCROLL_SPEED = 100, MIN_EDGE_SCROLL_SPEED = 25, MAX_EDGE_SCROLL_SPEED = 300;
    private final javafx.beans.property.IntegerProperty edgeScrollSpeed = new javafx.beans.property.SimpleIntegerProperty(DEFAULT_EDGE_SCROLL_SPEED);
    public int getEdgeScrollSpeed() { return edgeScrollSpeed.get(); }
    public void setEdgeScrollSpeed(int percent) { edgeScrollSpeed.set(clampEdgeScrollSpeed(percent)); }
    /** To the nearest step the slider offers. */
    public static int clampEdgeScrollSpeed(int percent) {
        return Math.max(MIN_EDGE_SCROLL_SPEED, Math.min(MAX_EDGE_SCROLL_SPEED, Math.round(percent / 25f) * 25));
    }

    public float getFastSpeedup() { return fastSpeedup.get(); }
    public void setFastSpeedup(float value) { fastSpeedup.set(clampFastSpeedup(value)); }
    public static float clampFastSpeedup(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return DEFAULT_FAST_SPEEDUP;
        return v <= 0 ? 0 : Math.max(1f, Math.min(10000f, v));
    }

    public String getDeleteKeybind() { return deleteKeybind.get(); }
    public void setDeleteKeybind(String value) { deleteKeybind.set(value); }
    public StringProperty deleteKeybindProperty() { return deleteKeybind; }
    
    public String getSelectAllKeybind() { return selectAllKeybind.get(); }
    public void setSelectAllKeybind(String value) { selectAllKeybind.set(value); }
    public StringProperty selectAllKeybindProperty() { return selectAllKeybind; }

    public boolean isLayoutAnimations() { return layoutAnimations.get(); }
    public BooleanProperty layoutAnimationsProperty() { return layoutAnimations; }
    public String getProjectSort() { return projectSort; }
    public void setProjectSort(String sort) { projectSort = sort; prefs.put("project_sort", sort); }
    public boolean isAutoSave() { return autoSave.get(); }
    public BooleanProperty autoSaveProperty() { return autoSave; }
    public float getAutoSaveSeconds() { return autoSaveSeconds.get(); }
    public void setAutoSaveSeconds(float value) { autoSaveSeconds.set(clampAutoSaveSeconds(value)); }
    public javafx.beans.property.FloatProperty autoSaveSecondsProperty() { return autoSaveSeconds; }
    public static float clampAutoSaveSeconds(float v) {
        return Float.isNaN(v) ? DEFAULT_AUTO_SAVE_SECONDS : Math.max(MIN_AUTO_SAVE_SECONDS, Math.min(MAX_AUTO_SAVE_SECONDS, v));
    }

    public String getSaveKeybind() { return saveKeybind.get(); }
    public StringProperty saveKeybindProperty() { return saveKeybind; }

    public String getUndoKeybind() { return undoKeybind.get(); }
    public void setUndoKeybind(String value) { undoKeybind.set(value); }
    public StringProperty undoKeybindProperty() { return undoKeybind; }

    public String getRedoKeybind() { return redoKeybind.get(); }
    public void setRedoKeybind(String value) { redoKeybind.set(value); }
    public StringProperty redoKeybindProperty() { return redoKeybind; }

    public String getTogglePlayKeybind() { return togglePlayKeybind.get(); }
    public void setTogglePlayKeybind(String value) { togglePlayKeybind.set(value); }
    public StringProperty togglePlayKeybindProperty() { return togglePlayKeybind; }

    public String getCopyKeybind() { return copyKeybind.get(); }
    public void setCopyKeybind(String value) { copyKeybind.set(value); }
    public StringProperty toggleCopyProperty() { return copyKeybind; }

    public String getCutKeybind() { return cutKeybind.get(); }
    public void setCutKeybind(String value) { cutKeybind.set(value); }
    public StringProperty toggleCutProperty() { return cutKeybind; }

    public String getPasteKeybind() { return pasteKeybind.get(); }
    public void setPasteKeybind(String value) { pasteKeybind.set(value); }
    public StringProperty togglePasteProperty() { return pasteKeybind; }

    public String getGroupKeybind() { return groupKeybind.get(); }
    public void setGroupKeybind(String value) { groupKeybind.set(value); }
    public StringProperty groupKeybindProperty() { return groupKeybind; }

    public String getUngroupKeybind() { return ungroupKeybind.get(); }
    public void setUngroupKeybind(String value) { ungroupKeybind.set(value); }
    public StringProperty ungroupKeybindProperty() { return ungroupKeybind; }

    /** Moves the playhead one frame back (the transport's "Previous frame" button). */
    public String getPrevFrameKeybind() { return prevFrameKeybind.get(); }
    public void setPrevFrameKeybind(String value) { prevFrameKeybind.set(value); }
    public StringProperty prevFrameKeybindProperty() { return prevFrameKeybind; }

    /** Moves the playhead one frame on (the transport's "Next frame" button). */
    public String getNextFrameKeybind() { return nextFrameKeybind.get(); }
    public void setNextFrameKeybind(String value) { nextFrameKeybind.set(value); }
    public StringProperty nextFrameKeybindProperty() { return nextFrameKeybind; }
}
