package com.vanvatcorporation.doubleclips.mcp;

import atlantafx.base.controls.ToggleSwitch;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The "AI (MCP)" block of Settings: the on / off switch (off by default), the address and token an AI app needs, a copy-ready
 * config, and the apps the user chose to always allow, each with a Revoke button.
 */
public final class McpSettingsGroup extends VBox {

    private final McpSettings settings = McpSettings.get();
    private final VBox details = new VBox(12);
    private final VBox clientList = new VBox(6);
    private final Label status = new Label();
    private final TextField tokenField = new TextField();

    public McpSettingsGroup() {
        super(15);
        getStyleClass().add("settings-group");
        setPadding(new Insets(20));

        Label header = new Label(I18n.t("AI (MCP)"));
        header.getStyleClass().add("settings-header");
        header.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted; -fx-font-weight: bold;");

        Label title = new Label(I18n.t("Let AI apps work with your project"));
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        Label description = new Label(I18n.t("Lets an AI app you connect (for example Claude) look at your open project. It is off until you turn it on, and an app has to be approved by you before it connects."));
        description.getStyleClass().add("text-muted");
        description.setStyle("-fx-font-size: 12px;");
        description.setWrapText(true);
        VBox text = new VBox(2, title, description);
        HBox.setHgrow(text, Priority.ALWAYS);
        text.setMinWidth(0);
        ToggleSwitch toggle = new ToggleSwitch();
        toggle.selectedProperty().bindBidirectional(settings.enabledProperty());
        HBox switchRow = new HBox(15, text, toggle);
        switchRow.setAlignment(Pos.CENTER_LEFT);

        // Address + token
        TextField address = readOnly(McpServer.get().endpoint());
        tokenField.setEditable(false);
        tokenField.setText(masked());
        Button show = new Button(I18n.t("Show"));
        show.setOnAction(e -> {
            boolean hidden = tokenField.getText().startsWith("•");
            tokenField.setText(hidden ? settings.token() : masked());
            show.setText(I18n.t(hidden ? "Hide" : "Show"));
        });
        Button copyToken = new Button(I18n.t("Copy token"));
        copyToken.setOnAction(e -> copy(settings.token()));
        Button regenerate = new Button(I18n.t("Regenerate"));
        regenerate.setOnAction(e -> { settings.regenerateToken(); tokenField.setText(masked()); show.setText(I18n.t("Show")); });
        HBox tokenRow = new HBox(8, tokenField, show, copyToken, regenerate);
        HBox.setHgrow(tokenField, Priority.ALWAYS);
        tokenRow.setAlignment(Pos.CENTER_LEFT);

        Button copyConfig = new Button(I18n.t("Copy config for an AI app"));
        copyConfig.setOnAction(e -> copy(configSnippet()));

        Label addressLabel = muted(I18n.t("Address (this computer only)"));
        Label tokenLabel = muted(I18n.t("Access token. An app needs it to connect. Regenerating it disconnects every app."));
        status.getStyleClass().add("text-muted");
        status.setStyle("-fx-font-size: 12px;");
        status.setWrapText(true);

        Label allowedHeader = muted(I18n.t("Apps you always allow"));
        details.getChildren().addAll(addressLabel, address, tokenLabel, tokenRow, copyConfig, new Separator(), allowedHeader, clientList, status);
        details.visibleProperty().bind(settings.enabledProperty());
        details.managedProperty().bind(settings.enabledProperty());

        getChildren().addAll(header, switchRow, details);

        settings.approvedClients().addListener((javafx.collections.ListChangeListener<String>) c -> rebuildClients());
        settings.enabledProperty().addListener((o, was, now) -> refreshStatus());
        rebuildClients();
        refreshStatus();
    }

    private String masked() { return "••••••••••••••••••••••••••••••••"; }

    private void refreshStatus() {
        javafx.application.Platform.runLater(() -> {
            String error = McpServer.get().lastError();
            status.setText(settings.isEnabled() && McpServer.get().isRunning()
                    ? I18n.t("Running on this computer only.")
                    : error != null ? I18n.t("Could not start: ") + error : "");
        });
    }

    private void rebuildClients() {
        clientList.getChildren().clear();
        if (settings.approvedClients().isEmpty()) {
            clientList.getChildren().add(muted(I18n.t("None yet. Apps you approve with \"Always allow\" appear here.")));
            return;
        }
        for (String client : new java.util.ArrayList<>(settings.approvedClients())) {
            Label name = new Label(McpActivity.handle(client) + "  ·  " + client);
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            Button revoke = new Button(I18n.t("Revoke"));
            revoke.setOnAction(e -> settings.revoke(client));
            HBox row = new HBox(10, name, spacer, revoke);
            row.setAlignment(Pos.CENTER_LEFT);
            clientList.getChildren().add(row);
        }
    }

    /** The JSON most MCP apps take for a server reached over HTTP. */
    private String configSnippet() {
        return "{\n  \"mcpServers\": {\n    \"openeditz\": {\n      \"url\": \"" + McpServer.get().endpoint() + "\",\n"
                + "      \"headers\": { \"Authorization\": \"Bearer " + settings.token() + "\" }\n    }\n  }\n}\n";
    }

    private static TextField readOnly(String value) {
        TextField f = new TextField(value);
        f.setEditable(false);
        return f;
    }

    private static Label muted(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("text-muted");
        l.setStyle("-fx-font-size: 12px;");
        l.setWrapText(true);
        return l;
    }

    private static void copy(String value) {
        ClipboardContent content = new ClipboardContent();
        content.putString(value);
        Clipboard.getSystemClipboard().setContent(content);
    }
}
