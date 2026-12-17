package com.vanvatcorporation.doubleclips.mcp;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** "@claude wants to connect" - the first connection of an AI client asks the user. */
final class McpApproval {
    private McpApproval() {}

    enum Answer { DENY, ALLOW_ONCE, ALLOW_ALWAYS }

    private static final long WAIT_SECONDS = 120;

    /** Asks and waits (call from a server thread, never the FX thread). No answer in time counts as Deny. */
    static Answer ask(String client) {
        CompletableFuture<Answer> result = new CompletableFuture<>();
        final Dialog<ButtonType>[] shown = new Dialog[1];
        Platform.runLater(() -> {
          try {
            Dialog<ButtonType> dialog = new Dialog<>();
            shown[0] = dialog;
            dialog.setTitle(I18n.t("AI connection"));
            ButtonType allow = new ButtonType(I18n.t("Allow"), ButtonBar.ButtonData.OK_DONE);
            ButtonType deny = new ButtonType(I18n.t("Deny"), ButtonBar.ButtonData.CANCEL_CLOSE);
            dialog.getDialogPane().getButtonTypes().addAll(deny, allow);

            Label title = new Label(McpActivity.handle(client) + " " + I18n.t("wants to connect"));
            title.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
            Label body = new Label(I18n.t("This AI app asks to see and work with your open project through OpenEditz. Only allow apps you started yourself."));
            body.setWrapText(true);
            body.setMaxWidth(380);
            CheckBox always = new CheckBox(I18n.t("Always allow this client"));
            VBox box = new VBox(12, title, body, always);
            box.setPadding(new Insets(8, 4, 0, 4));
            dialog.getDialogPane().setContent(box);
            dialog.getDialogPane().getStylesheets().add(DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());
            McpEditor active = McpRegistry.active();
            DoubleClipsDesktop app = DoubleClipsDesktop.getInstance();
            Stage owner = active instanceof Stage ? (Stage) active : app == null ? null : app.getPrimaryStage();
            if (owner != null && owner.isShowing()) dialog.initOwner(owner);
            dialog.setResultConverter(button -> button);
            dialog.setOnHidden(e -> {
                ButtonType picked = dialog.getResult();
                result.complete(picked == allow ? (always.isSelected() ? Answer.ALLOW_ALWAYS : Answer.ALLOW_ONCE) : Answer.DENY);
            });
            dialog.show();
            if (owner != null) dialog.getDialogPane().getScene().getWindow().requestFocus();
          } catch (RuntimeException e) {
            result.complete(Answer.DENY);      // never leave the connecting client waiting for a dialog that could not open
          }
        });
        try {
            return result.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception timeoutOrInterrupt) {
            Platform.runLater(() -> { if (shown[0] != null) shown[0].close(); });
            return Answer.DENY;
        }
    }
}
