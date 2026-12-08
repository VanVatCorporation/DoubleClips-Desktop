package com.vanvatcorporation.doubleclips.ui;

import com.google.gson.Gson;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignG;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * "Feedback" (the account menu): the early access warning with this version's known issues (the same list the Android and iOS
 * popups fetch), and two buttons: the project's GitHub issues, or an email to the team.
 */
public final class EarlyAccessWindow {
    private static final String ISSUES_API = "https://app.vanvatcorp.com/doubleclips/api/fetch-issues";

    private final Stage stage = new Stage();
    private final Label issuesText = new Label();
    private final ProgressIndicator spinner = new ProgressIndicator();
    private final Label note = new Label();

    public static void show(Window owner) {
        new EarlyAccessWindow(owner).stage.show();
    }

    private EarlyAccessWindow(Window owner) {
        FontIcon warning = new FontIcon(MaterialDesignA.ALERT);
        warning.setIconSize(26);
        warning.setIconColor(javafx.scene.paint.Color.web("#FF9500"));
        Label title = new Label(I18n.t("Early access warning"));
        title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold;");
        HBox titleRow = new HBox(10, warning, title);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        Label message = new Label(I18n.t("This app will undergo many core changes in the near future. If you update to the latest version and "
                + "find that a project can't be opened or edited, don't panic: back it up first with \"Back up a project\". Your work is "
                + "still there; it just needs to be migrated to the new version. Then visit our GitHub page and submit an issue including "
                + "the version. Thank you for using our app."));
        message.setWrapText(true);
        message.getStyleClass().add("text-muted");

        Label issuesTitle = new Label(I18n.t("Known issues in this version:"));
        issuesTitle.setStyle("-fx-font-weight: bold;");
        issuesText.setWrapText(true);
        issuesText.getStyleClass().add("text-muted");
        issuesText.setManaged(false);
        issuesText.setVisible(false);
        spinner.setPrefSize(22, 22);
        spinner.setMaxSize(22, 22);
        Label fetching = new Label(I18n.t("Fetching issues…"));
        fetching.getStyleClass().add("text-muted");
        HBox loading = new HBox(8, spinner, fetching);
        loading.setAlignment(Pos.CENTER_LEFT);
        VBox issuesBox = new VBox(8, issuesTitle, loading, issuesText);
        issuesBox.setPadding(new Insets(14));
        issuesBox.getStyleClass().add("profile-group");

        Button github = new Button(I18n.t("Report on GitHub"), new FontIcon(MaterialDesignG.GITHUB));
        github.setMaxWidth(Double.MAX_VALUE);
        github.setOnAction(e -> {
            if (!FeedbackLinks.open(FeedbackLinks.ISSUES_URL)) showNote(I18n.t("No browser was found to open this page.") + "\n" + FeedbackLinks.ISSUES_URL);
        });
        Button email = new Button(I18n.t("Send an email"), new FontIcon(MaterialDesignE.EMAIL_OUTLINE));
        email.setMaxWidth(Double.MAX_VALUE);
        email.setOnAction(e -> {
            if (!FeedbackLinks.open(FeedbackLinks.mailtoUri(I18n.t("DoubleClips feedback")))) {
                ClipboardContent content = new ClipboardContent();
                content.putString(String.join(", ", FeedbackLinks.EMAILS));
                Clipboard.getSystemClipboard().setContent(content);
                showNote(I18n.t("No mail app is set up on this computer. The addresses were copied."));
            }
        });
        HBox links = new HBox(10, github, email);
        HBox.setHgrow(github, Priority.ALWAYS);
        HBox.setHgrow(email, Priority.ALWAYS);

        note.setWrapText(true);
        note.getStyleClass().add("text-muted");
        note.setManaged(false);
        note.setVisible(false);

        Region grow = new Region();
        VBox.setVgrow(grow, Priority.ALWAYS);
        Button close = new Button(I18n.t("Close"));
        close.setOnAction(e -> stage.close());
        HBox closeRow = new HBox(close);
        closeRow.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(14, titleRow, message, issuesBox, links, note, grow, closeRow);
        root.setPadding(new Insets(22));

        stage.setTitle(I18n.t("Feedback"));
        if (owner != null) stage.initOwner(owner);
        Scene scene = new Scene(root, 520, 520);
        AppUi.applyAppStyles(scene);
        stage.setScene(scene);
        loadIssues();
    }

    private void showNote(String text) {
        note.setText(text);
        note.setManaged(true);
        note.setVisible(true);
    }

    /** The known issues of this version, from the server (a JSON array of lines), shown as bullets. */
    private void loadIssues() {
        Thread t = new Thread(() -> {
            String result;
            try {
                HttpURLConnection connection = (HttpURLConnection) new URL(ISSUES_API).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                StringBuilder body = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) body.append(line);
                }
                String[] issues = new Gson().fromJson(body.toString(), String[].class);
                if (issues == null || issues.length == 0) {
                    result = I18n.t("None");
                } else {
                    StringBuilder out = new StringBuilder();
                    for (String issue : issues) out.append("• ").append(issue).append('\n');
                    result = out.toString().trim();
                }
            } catch (Exception e) {
                result = I18n.t("Failed to get issues from server.");
            }
            final String shown = result;
            Platform.runLater(() -> {
                spinner.getParent().setManaged(false);
                spinner.getParent().setVisible(false);
                issuesText.setText(shown);
                issuesText.setManaged(true);
                issuesText.setVisible(true);
            });
        }, "early-access-issues");
        t.setDaemon(true);
        t.start();
    }
}
