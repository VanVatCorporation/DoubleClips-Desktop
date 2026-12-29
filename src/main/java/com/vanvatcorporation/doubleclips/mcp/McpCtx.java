package com.vanvatcorporation.doubleclips.mcp;

import java.util.HashSet;
import java.util.Set;

/** What one AI session carries between its tool calls. */
final class McpCtx {
    final String client;
    final McpIds ids = new McpIds();
    /** Projects this session has already saved a safety version of before changing them. */
    final Set<String> snapshotted = new HashSet<>();
    McpCtx(String client) { this.client = client; }
}
