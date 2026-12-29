package com.vanvatcorporation.doubleclips.mcp;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.prefs.Preferences;

/**
 * The MCP bridge's own settings: on/off (off by default: nothing runs and no port is open until the user turns it on), the access
 * token, and the AI clients the user ticked "Always allow" for. Kept apart from AppSettings so the bridge stays one package.
 */
public final class McpSettings {

    private static final McpSettings INSTANCE = new McpSettings();
    public static McpSettings get() { return INSTANCE; }

    public static final int DEFAULT_PORT = 17641;

    private final Preferences prefs = Preferences.userNodeForPackage(McpSettings.class);
    private final BooleanProperty enabled = new SimpleBooleanProperty(false);
    /** Clients the user chose to always allow (by the name they announce), shown in Settings with a Revoke button. */
    private final ObservableList<String> approvedClients = FXCollections.observableArrayList();
    /** An approved AI app may change the project (on by default; off = it can only look). */
    private final BooleanProperty allowEdits = new SimpleBooleanProperty(true);
    /** An AI app may ask for a picture of a frame (off by default: pictures cost the AI many tokens and show the project's content). */
    private final BooleanProperty contextFrames = new SimpleBooleanProperty(false);
    /** An AI app may list and describe the project's media files (off by default). */
    private final BooleanProperty mediaAccess = new SimpleBooleanProperty(false);
    private String token;

    private McpSettings() {
        enabled.set(prefs.getBoolean("mcp_enabled", false));
        enabled.addListener((o, was, now) -> prefs.putBoolean("mcp_enabled", now));
        allowEdits.set(prefs.getBoolean("mcp_allow_edits", true));
        allowEdits.addListener((o, was, now) -> prefs.putBoolean("mcp_allow_edits", now));
        contextFrames.set(prefs.getBoolean("mcp_ctx_frames", false));
        contextFrames.addListener((o, was, now) -> prefs.putBoolean("mcp_ctx_frames", now));
        mediaAccess.set(prefs.getBoolean("mcp_media_access", false));
        mediaAccess.addListener((o, was, now) -> prefs.putBoolean("mcp_media_access", now));
        String saved = prefs.get("mcp_approved_clients", "");
        for (String name : saved.split("\n")) if (!name.isBlank()) approvedClients.add(name);
        approvedClients.addListener((javafx.collections.ListChangeListener<String>) c ->
                prefs.put("mcp_approved_clients", String.join("\n", approvedClients)));
    }

    public BooleanProperty enabledProperty() { return enabled; }
    public boolean isEnabled() { return enabled.get(); }

    public BooleanProperty allowEditsProperty() { return allowEdits; }
    public boolean allowEdits() { return allowEdits.get(); }
    public BooleanProperty contextFramesProperty() { return contextFrames; }
    public boolean contextFrames() { return contextFrames.get(); }
    public BooleanProperty mediaAccessProperty() { return mediaAccess; }
    public boolean mediaAccess() { return mediaAccess.get(); }

    /** Files the user picked for an AI: it may use these even without media access. Forgotten when the app closes. */
    private final java.util.Set<String> picked = java.util.concurrent.ConcurrentHashMap.newKeySet();
    void letUse(String projectPath, String file) { picked.add(projectPath + "\n" + file); }
    boolean mayUse(String projectPath, String file) { return mediaAccess() || picked.contains(projectPath + "\n" + file); }

    /** The longest side, in pixels, of a frame picture sent to an AI app: 384, 512, 768 or 1024. */
    public int frameSize() {
        int v = prefs.getInt("mcp_frame_size", 768);
        return v == 384 || v == 512 || v == 768 || v == 1024 ? v : 768;
    }
    public void setFrameSize(int pixels) { prefs.putInt("mcp_frame_size", pixels); }

    public int port() {
        int p = prefs.getInt("mcp_port", DEFAULT_PORT);
        return p >= 1024 && p <= 65535 ? p : DEFAULT_PORT;
    }

    public ObservableList<String> approvedClients() { return approvedClients; }
    public boolean isApproved(String client) { return approvedClients.contains(client); }
    public void approve(String client) { if (!approvedClients.contains(client)) approvedClients.add(client); }
    public void revoke(String client) { approvedClients.remove(client); McpServer.get().endSessionsOf(client); }

    /** The token an AI client sends as "Authorization: Bearer ...". Made on first use; "Regenerate" invalidates the old one. */
    public synchronized String token() {
        if (token == null) token = prefs.get("mcp_token", null);
        if (token == null || token.length() < 32) token = newToken();
        return token;
    }

    public synchronized String regenerateToken() {
        token = newToken();
        McpServer.get().endAllSessions();
        return token;
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String made = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        prefs.put("mcp_token", made);
        return made;
    }
}
