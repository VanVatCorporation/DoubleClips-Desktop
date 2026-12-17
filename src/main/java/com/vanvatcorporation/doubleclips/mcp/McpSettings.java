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
    private String token;

    private McpSettings() {
        enabled.set(prefs.getBoolean("mcp_enabled", false));
        enabled.addListener((o, was, now) -> prefs.putBoolean("mcp_enabled", now));
        String saved = prefs.get("mcp_approved_clients", "");
        for (String name : saved.split("\n")) if (!name.isBlank()) approvedClients.add(name);
        approvedClients.addListener((javafx.collections.ListChangeListener<String>) c ->
                prefs.put("mcp_approved_clients", String.join("\n", approvedClients)));
    }

    public BooleanProperty enabledProperty() { return enabled; }
    public boolean isEnabled() { return enabled.get(); }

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
