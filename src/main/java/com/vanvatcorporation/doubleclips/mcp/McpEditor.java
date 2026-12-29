package com.vanvatcorporation.doubleclips.mcp;

import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.history.HistoryManager;

import java.util.List;
import java.util.function.Consumer;

/** What the MCP bridge needs from an open editor window. Every method is called on the JavaFX thread. */
public interface McpEditor {
    String mcpProjectTitle();
    String mcpProjectPath();
    Timeline mcpTimeline();
    VideoSettings mcpVideoSettings();
    float mcpPlayhead();
    List<Clip> mcpSelectedClips();

    /** The editor's undo history: an AI request goes on it as one step, so the user can undo it with Ctrl+Z. */
    HistoryManager mcpHistory();

    /** The timeline changed behind the editor's back: redraw it and the properties panel, update the preview, save the project. */
    void mcpRefresh();

    /** A media file of the project was renamed: the media tab lists them again. */
    default void mediaFilesChanged() {}

    /** The project the editor has open (its media live in its folder). */
    ProjectData mcpProject();

    /**
     * Asks the preview for the picture at {@code seconds} and hands it to {@code out} on the JavaFX thread (once), then puts the
     * preview back where the user had it. Returns false when the preview is not running (nothing will be delivered).
     */
    boolean mcpCaptureFrame(float seconds, Consumer<javafx.scene.image.Image> out);

    /** A clip was reversed, cleaned or cut out by an AI (or that was undone): make or drop the copies it plays, in the background. */
    default void mcpMediaChanged(Clip clip) {}

    /** The canvas size or frame rate was changed, also by an undo: show it once the change is through. */
    default void mcpSettingsChanged() {}

    /** Puts the playhead there. */
    default void mcpShow(float seconds) {}

    default void mcpSelect(List<Clip> clips) {}

    // ---- what the user is asked about first (McpTasks) ----

    /** An export an AI started. FX thread. */
    interface Export {
        String progress();
        /** False: it can't be stopped any more. */
        boolean cancel();
    }

    /** Opens the file picker, then imports into {@code folder}; {@code done} gets the names in the project, null when nothing was picked. */
    default void mcpImport(com.vanvatcorporation.doubleclips.ProjectLibrary.Kind kind, String folder, Consumer<List<String>> done) { done.accept(null); }

    /** Exports in the export window. {@code ended}: "saved", "saved in the project", "cancelled", "failed" or a reason. Null = it could not start. */
    default Export mcpExport(com.vanvatcorporation.doubleclips.ExportFormat format, Consumer<String> ended) { return null; }

    default com.vanvatcorporation.doubleclips.ui.CaptionsPanel mcpCaptions() { return null; }
    default com.vanvatcorporation.doubleclips.ui.TranslatePanel mcpTranslate() { return null; }

    // ---- live editing (live/LiveSession) ----

    /** {@code listener} runs after every save of the project. */
    default void mcpOnSaved(Runnable listener) {}

    /** The user holds the mouse button down (dragging a clip, a slider...): the timeline is in between two states. */
    default boolean mcpGestureRunning() { return false; }

    /** Other people changed these clips (by id): like {@link #mcpRefresh}, but the properties panel is only rebuilt when it shows one of them. */
    default void mcpLiveApplied(java.util.Set<String> clipIds) { mcpRefresh(); }
}
