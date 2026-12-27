package com.vanvatcorporation.doubleclips.mcp;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * "@claude would like to use a sensitive tool" - asked every time an AI wants to do something that costs credits, reads or writes files,
 * or takes the computer for a while. The popup only says what the app itself found out (names, lengths, the price): nothing in it is
 * written by the AI, so an AI can't argue for a yes. Deny is the default button.
 */
final class McpPermission {
    private McpPermission() {}

    static final class Request {
        final String client, tool, title;
        final List<String> facts = new ArrayList<>();
        /** Shown in amber; null = none. */
        String warning;
        String allowText = "Allow";
        /** Offers "don't ask again" until the app closes: never for what costs something or can't be taken back. */
        boolean mayRemember;

        /** {@code title}: English, the tool's name as the user reads it. */
        Request(String client, String tool, String title) { this.client = client; this.tool = tool; this.title = title; }
        Request fact(String label, String value) { facts.add(I18n.t(label) + ": " + plain(value)); return this; }
    }

    private static final long WAIT_SECONDS = 300;
    private static final Set<String> REMEMBERED = ConcurrentHashMap.newKeySet();

    static String plain(String s) {
        String t = s == null ? "" : s.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        return t.length() > 160 ? t.substring(0, 160) + "..." : t;
    }

    /** Asks and waits (never on the FX thread). No answer in time counts as no. {@code closer} is given what closes the popup. */
    static boolean ask(Request r, java.util.function.Consumer<Runnable> closer) {
        String key = r.client + "|" + r.tool;
        if (r.mayRemember && REMEMBERED.contains(key)) return true;
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        final Dialog<ButtonType>[] shown = new Dialog[1];
        Runnable close = () -> Platform.runLater(() -> { result.complete(false); if (shown[0] != null) shown[0].close(); });
        closer.accept(close);
        Platform.runLater(() -> show(r, key, result, shown, 0));
        try {
            return result.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception timeoutOrInterrupt) {
            close.run();
            return false;
        }
    }

    private static void show(Request r, String key, CompletableFuture<Boolean> result, Dialog<ButtonType>[] shown, int waited) {
        if (result.isDone()) return;
        McpEditor active = McpRegistry.active();
        if (active != null && active.mcpGestureRunning() && waited < 100) {     // not in the middle of a drag
            PauseTransition later = new PauseTransition(Duration.millis(200));
            later.setOnFinished(e -> show(r, key, result, shown, waited + 1));
            later.play();
            return;
        }
        try {
            Dialog<ButtonType> dialog = new Dialog<>();
            shown[0] = dialog;
            dialog.setTitle(I18n.t("AI permission"));
            ButtonType allow = new ButtonType(I18n.t(r.allowText), ButtonBar.ButtonData.OK_DONE);
            ButtonType deny = new ButtonType(I18n.t("Deny"), ButtonBar.ButtonData.CANCEL_CLOSE);
            dialog.getDialogPane().getButtonTypes().addAll(deny, allow);

            Label title = new Label(I18n.f("%s would like to use a sensitive tool", McpActivity.handle(r.client)));
            title.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
            Label tool = new Label(I18n.t(r.title));
            tool.setStyle("-fx-font-size: 14px; -fx-font-weight: bold;");
            VBox box = new VBox(10, title, tool);
            VBox facts = new VBox(4);
            for (String f : r.facts) facts.getChildren().add(new Label(f));
            box.getChildren().add(facts);
            if (r.warning != null) {
                Label warning = new Label("\u26A0  " + r.warning);
                warning.setId("mcp-warning");
                warning.setStyle("-fx-text-fill: -color-warning-fg;");
                facts.getChildren().add(warning);
            }
            for (javafx.scene.Node n : facts.getChildren()) {
                ((Label) n).setWrapText(true);
                ((Label) n).setMinHeight(Region.USE_PREF_SIZE);
            }
            CheckBox again = new CheckBox(I18n.t("Don't ask again for this until the app closes"));
            if (r.mayRemember) box.getChildren().add(again);
            box.setPadding(new Insets(12));
            box.setPrefWidth(440);
            dialog.getDialogPane().setContent(box);
            dialog.getDialogPane().getStylesheets().add(DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());

            Button yes = (Button) dialog.getDialogPane().lookupButton(allow), no = (Button) dialog.getDialogPane().lookupButton(deny);
            yes.setId("mcp-allow");
            no.setId("mcp-deny");
            yes.setDefaultButton(false);
            no.setDefaultButton(true);
            yes.setDisable(true);          // a click or key meant for the editor must not land on it
            PauseTransition ready = new PauseTransition(Duration.millis(700));
            ready.setOnFinished(e -> yes.setDisable(false));

            DoubleClipsDesktop app = DoubleClipsDesktop.getInstance();
            Stage owner = active instanceof Stage ? (Stage) active : app == null ? null : app.getPrimaryStage();
            if (owner != null && owner.isShowing()) dialog.initOwner(owner);
            dialog.setResultConverter(b -> b);
            dialog.setOnHidden(e -> {
                boolean ok = dialog.getResult() == allow;
                if (ok && r.mayRemember && again.isSelected()) REMEMBERED.add(key);
                result.complete(ok);
            });
            dialog.show();
            no.requestFocus();
            ready.play();
        } catch (RuntimeException e) {
            result.complete(false);
        }
    }
}
