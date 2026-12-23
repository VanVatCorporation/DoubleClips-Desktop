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

    // ---- live editing (live/LiveSession) ----

    /** {@code listener} runs after every save of the project. */
    default void mcpOnSaved(Runnable listener) {}

    /** The user holds the mouse button down (dragging a clip, a slider...): the timeline is in between two states. */
    default boolean mcpGestureRunning() { return false; }

    /** Other people changed these clips (by id): like {@link #mcpRefresh}, but the properties panel is only rebuilt when it shows one of them. */
    default void mcpLiveApplied(java.util.Set<String> clipIds) { mcpRefresh(); }
}
