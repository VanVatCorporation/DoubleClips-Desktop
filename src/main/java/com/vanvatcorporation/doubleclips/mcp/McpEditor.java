package com.vanvatcorporation.doubleclips.mcp;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;

import java.util.List;

/** What the MCP bridge needs from an open editor window. Every method is called on the JavaFX thread. */
public interface McpEditor {
    String mcpProjectTitle();
    String mcpProjectPath();
    Timeline mcpTimeline();
    VideoSettings mcpVideoSettings();
    float mcpPlayhead();
    List<Clip> mcpSelectedClips();
}
