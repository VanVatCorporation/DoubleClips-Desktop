package com.vanvatcorporation.doubleclips.mcp;

import atlantafx.base.controls.ToggleSwitch;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

/**
 * The "AI (MCP)" block of Settings. Off by default. When on it shows, top to bottom: whether the bridge is running, the one thing
 * most people need (Copy config for an AI app), the address and token for those who set an app up by hand (one labelled row each,
 * with icon buttons so nothing is cut off), and the apps the user chose to always allow, each with Revoke.
 */
public final class McpSettingsGroup extends VBox {

    private static final String MASK = "••••••••••••••••••••••••••••••••";

    private final McpSettings settings = McpSettings.get();
    private final VBox details = new VBox(18);
    private final VBox clientList = new VBox(8);
    private final Label statusText = new Label();
    private final Circle statusDot = new Circle(4);
    private final TextField tokenField = new TextField(MASK);
    private boolean tokenShown;

    public McpSettingsGroup() {
        super(16);
        getStyleClass().add("settings-group");
        setPadding(new Insets(20));

        Label header = new Label(I18n.t("AI (MCP)"));
        header.getStyleClass().add("settings-header");
        header.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted; -fx-font-weight: bold;");

        // Switch row
        Label title = new Label(I18n.t("Let AI apps work with your project"));
        title.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        Label description = muted(I18n.t("Lets an AI app you connect (for example Claude) look at your open project. It is off until you turn it on, and an app has to be approved by you before it connects."));
        VBox text = new VBox(2, title, description);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        ToggleSwitch toggle = new ToggleSwitch();
        toggle.selectedProperty().bindBidirectional(settings.enabledProperty());
        HBox switchRow = new HBox(16, text, toggle);
        switchRow.setAlignment(Pos.TOP_LEFT);

        // Status
        statusDot.getStyleClass().add("mcp-status-dot");
        statusText.getStyleClass().add("text-muted");
        statusText.setStyle("-fx-font-size: 12px;");
        statusText.setWrapText(true);
        HBox statusRow = new HBox(8, statusDot, statusText);
        statusRow.setAlignment(Pos.CENTER_LEFT);

        details.getChildren().addAll(statusRow, connectBlock(), new Separator(), permissionsBlock(), new Separator(), new McpStylesBlock(), new Separator(), allowedBlock());
        details.visibleProperty().bind(settings.enabledProperty());
        details.managedProperty().bind(settings.enabledProperty());

        getChildren().addAll(header, switchRow, details);

        settings.approvedClients().addListener((javafx.collections.ListChangeListener<String>) c -> rebuildClients());
        settings.enabledProperty().addListener((o, was, now) -> refreshStatus());
        rebuildClients();
        refreshStatus();
    }

    // ── Connect ───────────────────────────────────────────────────────────────────────────────────────

    private VBox connectBlock() {
        Button copyConfig = new Button(I18n.t("Copy config for an AI app"));
        copyConfig.getStyleClass().add("accent");
        copyConfig.setMinWidth(Region.USE_PREF_SIZE);
        copyConfig.setOnAction(e -> { copy(configSnippet()); flash(copyConfig, I18n.t("Copied")); });
        Label hint = muted(I18n.t("Paste it into the AI app's MCP settings. It holds the address and the token."));

        // Address
        TextField address = new TextField(McpServer.get().endpoint());
        address.setEditable(false);
        Button copyAddress = iconButton(MaterialDesignC.CONTENT_COPY, I18n.t("Copy address"));
        copyAddress.setOnAction(e -> copy(address.getText()));

        // Token
        tokenField.setEditable(false);
        Button eye = iconButton(MaterialDesignE.EYE_OUTLINE, I18n.t("Show token"));
        eye.setOnAction(e -> {
            tokenShown = !tokenShown;
            tokenField.setText(tokenShown ? settings.token() : MASK);
            eye.setGraphic(new FontIcon(tokenShown ? MaterialDesignE.EYE_OFF_OUTLINE : MaterialDesignE.EYE_OUTLINE));
            eye.getTooltip().setText(I18n.t(tokenShown ? "Hide token" : "Show token"));
        });
        Button copyToken = iconButton(MaterialDesignC.CONTENT_COPY, I18n.t("Copy token"));
        copyToken.setOnAction(e -> copy(settings.token()));
        Button regenerate = iconButton(MaterialDesignR.REFRESH, I18n.t("Regenerate token"));
        regenerate.setOnAction(e -> confirmRegenerate(eye));

        Label tokenNote = muted(I18n.t("Regenerating the token disconnects every app."));
        VBox box = new VBox(10,
                new VBox(6, copyConfig, hint),
                labelled(I18n.t("Address (this computer only)"), address, copyAddress),
                labelled(I18n.t("Access token"), tokenField, eye, copyToken, regenerate),
                tokenNote);
        return box;
    }

    private void confirmRegenerate(Button eye) {
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION,
                I18n.t("Every connected AI app will be disconnected and needs the new token."),
                javafx.scene.control.ButtonType.OK, javafx.scene.control.ButtonType.CANCEL);
        alert.setHeaderText(I18n.t("Regenerate the access token?"));
        alert.showAndWait().ifPresent(answer -> {
            if (answer != javafx.scene.control.ButtonType.OK) return;
            settings.regenerateToken();
            tokenShown = false;
            tokenField.setText(MASK);
            eye.setGraphic(new FontIcon(MaterialDesignE.EYE_OUTLINE));
            eye.getTooltip().setText(I18n.t("Show token"));
        });
    }

    // ── What an AI app may do ─────────────────────────────────────────────────────────────────────────

    private VBox permissionsBlock() {
        Label heading = new Label(I18n.t("What AI apps may do"));
        heading.setStyle("-fx-font-size: 13px; -fx-font-weight: bold;");

        ToggleSwitch edits = new ToggleSwitch();
        edits.selectedProperty().bindBidirectional(settings.allowEditsProperty());
        ToggleSwitch frames = new ToggleSwitch();
        frames.selectedProperty().bindBidirectional(settings.contextFramesProperty());
        ToggleSwitch media = new ToggleSwitch();
        media.selectedProperty().bindBidirectional(settings.mediaAccessProperty());

        javafx.scene.control.ComboBox<Integer> size = new javafx.scene.control.ComboBox<>(javafx.collections.FXCollections.observableArrayList(384, 512, 768, 1024));
        size.setValue(settings.frameSize());
        size.setOnAction(e -> { if (size.getValue() != null) settings.setFrameSize(size.getValue()); });
        HBox sizeRow = new HBox(8, muted(I18n.t("Picture size (longest side, pixels)")), size);
        sizeRow.setAlignment(Pos.CENTER_LEFT);
        sizeRow.visibleProperty().bind(settings.contextFramesProperty());
        sizeRow.managedProperty().bind(settings.contextFramesProperty());

        return new VBox(12,
                heading,
                permissionRow(I18n.t("Allow AI to change the project"),
                        I18n.t("Lets an approved app edit clips, text and effects. Every request is one undo step, and a version is saved before its first change."), edits),
                permissionRow(I18n.t("Provide more context for AI"),
                        I18n.t("Lets the AI look at the preview picture, so it sees how the video looks, not only the clip list. It uses more of the AI's tokens, and the picture is sent to that AI app."), frames),
                sizeRow,
                permissionRow(I18n.t("Let AI see your media files"),
                        I18n.t("Lets the AI list media on this computer and add it to the timeline. Off by default."), media),
                muted(I18n.t("Every sensitive action (importing, exporting, moving files, captions, translation) asks you first.")));
    }

    private static HBox permissionRow(String title, String description, ToggleSwitch toggle) {
        Label t = new Label(title);
        t.setStyle("-fx-font-weight: bold;");
        VBox text = new VBox(2, t, muted(description));
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        HBox row = new HBox(16, text, toggle);
        row.setAlignment(Pos.TOP_LEFT);
        return row;
    }

    // ── Always allowed ────────────────────────────────────────────────────────────────────────────────

    private VBox allowedBlock() {
        Label heading = new Label(I18n.t("Apps you always allow"));
        heading.setStyle("-fx-font-size: 13px; -fx-font-weight: bold;");
        return new VBox(8, heading, clientList);
    }

    private void rebuildClients() {
        clientList.getChildren().clear();
        if (settings.approvedClients().isEmpty()) {
            clientList.getChildren().add(muted(I18n.t("None yet. Apps you approve with \"Always allow\" appear here.")));
            return;
        }
        for (String client : new java.util.ArrayList<>(settings.approvedClients())) {
            Label handle = new Label(McpActivity.handle(client));
            handle.setStyle("-fx-font-weight: bold;");
            Label name = muted(client);
            VBox who = new VBox(1, handle, name);
            HBox.setHgrow(who, Priority.ALWAYS);
            Button revoke = new Button(I18n.t("Revoke"));
            revoke.setMinWidth(Region.USE_PREF_SIZE);
            revoke.setOnAction(e -> settings.revoke(client));
            HBox row = new HBox(10, who, revoke);
            row.setAlignment(Pos.CENTER_LEFT);
            clientList.getChildren().add(row);
        }
    }

    // ── Status ────────────────────────────────────────────────────────────────────────────────────────

    private void refreshStatus() {
        javafx.application.Platform.runLater(() -> {
            String error = McpServer.get().lastError();
            boolean running = settings.isEnabled() && McpServer.get().isRunning();
            statusDot.getStyleClass().removeAll("mcp-status-on", "mcp-status-off");
            statusDot.getStyleClass().add(running ? "mcp-status-on" : "mcp-status-off");
            statusText.setText(running ? I18n.t("Running. Reachable from this computer only.")
                    : error != null ? I18n.t("Could not start: ") + error : I18n.t("Starting..."));
        });
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────────────────────

    /** The JSON most MCP apps take for a server reached over HTTP. */
    private String configSnippet() {
        return "{\n  \"mcpServers\": {\n    \"openeditz\": {\n      \"url\": \"" + McpServer.get().endpoint() + "\",\n"
                + "      \"headers\": { \"Authorization\": \"Bearer " + settings.token() + "\" }\n    }\n  }\n}\n";
    }

    /** A small label over a field and its icon buttons. */
    private static VBox labelled(String label, TextField field, Button... buttons) {
        HBox row = new HBox(6, field);
        HBox.setHgrow(field, Priority.ALWAYS);
        field.setMinWidth(0);
        row.getChildren().addAll(buttons);
        row.setAlignment(Pos.CENTER_LEFT);
        Label l = muted(label);
        return new VBox(4, l, row);
    }

    static Button iconButton(org.kordamp.ikonli.Ikon icon, String tip) {
        Button b = new Button();
        b.setGraphic(new FontIcon(icon));
        b.getStyleClass().add("button-transparent");
        b.setTooltip(new Tooltip(tip));
        b.setMinWidth(Region.USE_PREF_SIZE);
        return b;
    }

    private static void flash(Button button, String text) {
        String original = button.getText();
        button.setText(text);
        PauseTransition back = new PauseTransition(Duration.millis(1500));
        back.setOnFinished(e -> button.setText(original));
        back.play();
    }

    static Label muted(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("text-muted");
        l.setStyle("-fx-font-size: 12px;");
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);   // never cut a wrapped line short
        return l;
    }

    private static void copy(String value) {
        ClipboardContent content = new ClipboardContent();
        content.putString(value);
        Clipboard.getSystemClipboard().setContent(content);
    }
}
