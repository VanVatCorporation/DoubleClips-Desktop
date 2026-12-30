package com.vanvatcorporation.doubleclips.ui.overlays;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import javafx.scene.control.PasswordField;
import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.auth.EmailCodeWait;
import com.vanvatcorporation.doubleclips.auth.User;
import com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;

import java.util.function.Consumer;

public class LoginOverlay extends StackPane {

    private final Consumer<Void> onClose;
    
    // UI Components
    private final TextField emailField;
    private final PasswordField passwordField;
    private final CheckBox rememberMeCheckbox;
    private final Button loginButton;
    private final Label errorLabel;
    private final StackPane loadingOverlay;

    // The second step, for accounts with two-factor on: takes the place of the password form
    private final VBox passwordStep;
    private final VBox codeStep;
    private final TextField codeField;
    private final Label codeInfoLabel;
    private final Label codeErrorLabel;
    private final Button emailCodeBtn;
    /** Counts the seconds down on the button until another code may be asked for. */
    private final javafx.animation.Timeline emailCodeTick = new javafx.animation.Timeline(
            new javafx.animation.KeyFrame(javafx.util.Duration.seconds(1), e -> showEmailCodeWait()));

    public LoginOverlay(Consumer<Void> onClose) {
        this.onClose = onClose;
        
        // Background Dimming
        getStyleClass().add("modal-overlay");
        
        // Main Login Card
        VBox loginCard = new VBox(25);
        loginCard.getStyleClass().add("login-card");
        loginCard.setMaxSize(400, 600);
        loginCard.setPadding(new Insets(40));
        loginCard.setAlignment(Pos.CENTER);
        
        // --- 1. Branding ---
        VBox branding = new VBox(15);
        branding.setAlignment(Pos.CENTER);
        
        ImageView logoView = new ImageView();
        try {
            Image logo = new Image(getClass().getResourceAsStream("/icons/app.png"));
            logoView.setImage(logo);
            logoView.setFitWidth(80);
            logoView.setPreserveRatio(true);
            // rounded app-icon corners (the icon is square)
            javafx.scene.shape.Rectangle logoClip = new javafx.scene.shape.Rectangle(80, 80);
            logoClip.setArcWidth(36);
            logoClip.setArcHeight(36);
            logoView.setClip(logoClip);
        } catch (Exception e) {
            System.err.println("Could not load logo: " + e.getMessage());
        }
        
        Label titleLabel = new Label(I18n.t("DoubleClips"));
        titleLabel.setStyle("-fx-font-size: 28px; -fx-font-weight: bold;");
        
        Label subtitleLabel = new Label(I18n.t("Sign in to your account"));
        subtitleLabel.getStyleClass().add("text-muted");
        
        branding.getChildren().addAll(logoView, titleLabel, subtitleLabel);
        
        // --- 2. Form Fields ---
        VBox form = new VBox(15);
        form.setAlignment(Pos.CENTER_LEFT);
        
        Label emailLabel = new Label(I18n.t("Email or Username"));
        emailField = new TextField();
        emailField.setPromptText(I18n.t("Enter your email"));
        emailField.setPrefHeight(45);
        
        Label passwordLabel = new Label(I18n.t("Password"));
        passwordField = new PasswordField();
        passwordField.setPromptText(I18n.t("Enter your password"));
        passwordField.setPrefHeight(45);
        
        rememberMeCheckbox = new CheckBox(I18n.t("Remember Me"));
        rememberMeCheckbox.setSelected(true);
        
        errorLabel = messageLabel("-color-danger-fg");
        
        form.getChildren().addAll(emailLabel, emailField, passwordLabel, passwordField, rememberMeCheckbox, errorLabel);
        
        // --- 3. Buttons ---
        VBox buttons = new VBox(12);
        buttons.setAlignment(Pos.CENTER);
        
        loginButton = new Button(I18n.t("Sign In"));
        loginButton.getStyleClass().addAll("app-button-primary", "app-button-large");
        loginButton.setMaxWidth(Double.MAX_VALUE);
        loginButton.setPrefHeight(50);
        loginButton.setOnAction(e -> handleLogin());
        
        Button registerBtn = linkButton(I18n.t("Don't have an account? Register"));
        registerBtn.setOnAction(e -> {
            DoubleClipsDesktop.getInstance().getHostServices().showDocument("https://account.vanvatcorp.com/register");
        });
        
        buttons.getChildren().addAll(loginButton, registerBtn);
        
        passwordStep = new VBox(25, form, buttons);
        
        // --- 3b. Two-step verification ---
        Label codeTitle = new Label(I18n.t("Two-step verification"));
        codeTitle.setStyle("-fx-font-size: 18px; -fx-font-weight: bold;");
        Label codeHelp = new Label(I18n.t("Enter the 6-digit code from your authenticator app, the code we emailed you, or a recovery code."));
        codeHelp.getStyleClass().add("text-muted");
        codeHelp.setWrapText(true);
        codeField = new TextField();
        codeField.setPromptText(I18n.t("Verification code"));
        codeField.setPrefHeight(45);
        codeField.setOnAction(e -> handleVerify());
        codeInfoLabel = messageLabel("-color-accent-fg");
        codeErrorLabel = messageLabel("-color-danger-fg");
        
        Button verifyBtn = new Button(I18n.t("Verify"));
        verifyBtn.getStyleClass().addAll("app-button-primary", "app-button-large");
        verifyBtn.setMaxWidth(Double.MAX_VALUE);
        verifyBtn.setPrefHeight(50);
        verifyBtn.setOnAction(e -> handleVerify());
        emailCodeBtn = linkButton(I18n.t("Email me a code"));
        emailCodeTick.setCycleCount(javafx.animation.Animation.INDEFINITE);
        sceneProperty().addListener((o, old, now) -> { if (now == null) emailCodeTick.stop(); });
        emailCodeBtn.setOnAction(e -> handleEmailCode());
        Button backBtn = linkButton(I18n.t("Back to sign in"));
        backBtn.setOnAction(e -> showPasswordStep(null));
        VBox codeButtons = new VBox(12, verifyBtn, emailCodeBtn, backBtn);
        codeButtons.setAlignment(Pos.CENTER);
        
        codeStep = new VBox(15, codeTitle, codeHelp, codeField, codeInfoLabel, codeErrorLabel, codeButtons);
        codeStep.setAlignment(Pos.CENTER_LEFT);
        setShown(codeStep, false);
        
        loginCard.getChildren().addAll(branding, passwordStep, codeStep);
        
        // --- 4. Loading Overlay ---
        loadingOverlay = new StackPane();
        loadingOverlay.setStyle("-fx-background-color: rgba(0,0,0,0.6); -fx-background-radius: 24;");
        loadingOverlay.setVisible(false);
        
        ProgressIndicator progress = new ProgressIndicator();
        progress.setMaxSize(50, 50);
        loadingOverlay.getChildren().add(progress);
        
        StackPane container = new StackPane(loginCard, loadingOverlay);
        container.setMaxSize(400, 600);
        
        // --- 5. Close Button ---
        Button closeBtn = new Button();
        closeBtn.setGraphic(new FontIcon(MaterialDesignC.CLOSE));
        closeBtn.getStyleClass().add("button-transparent");
        closeBtn.setStyle("-fx-background-color: rgba(0,0,0,0.4); -fx-background-radius: 20; -fx-min-width: 40; -fx-min-height: 40;");
        closeBtn.setCursor(javafx.scene.Cursor.HAND);
        closeBtn.setOnAction(e -> onClose.accept(null));
        
        StackPane.setAlignment(closeBtn, Pos.TOP_LEFT);
        StackPane.setMargin(closeBtn, new Insets(30));
        
        getChildren().addAll(container, closeBtn);
        
        // Background click to close
        this.setOnMouseClicked(e -> {
            if (e.getTarget() == this) {
                onClose.accept(null);
            }
        });
        
        // Enter key to login
        passwordField.setOnKeyPressed(e -> {
            if (e.getCode().toString().equals("ENTER")) handleLogin();
        });
    }

    private void handleLogin() {
        String email = emailField.getText().trim();
        String password = passwordField.getText();
        
        if (email.isEmpty() || password.isEmpty()) {
            showError(I18n.t("Please enter both email and password."));
            return;
        }
        
        showMessage(errorLabel, null);
        setLoading(true);
        AuthRepository.getInstance().login(email, password, new AuthRepository.LoginCallback() {
            @Override
            public void onSuccess(User data) {
                signedIn();
            }

            @Override
            public void onTwoFactorRequired(String preferredMethod) {
                Platform.runLater(() -> {
                    setLoading(false);
                    showCodeStep();
                    if (!"email".equals(preferredMethod)) return;
                    if (EmailCodeWait.left() == 0) handleEmailCode();
                    else if (EmailCodeWait.justMailed()) showMessage(codeInfoLabel, I18n.t("We emailed you a code a moment ago. Check your inbox."));
                });
            }

            @Override
            public void onError(String message) {
                Platform.runLater(() -> {
                    setLoading(false);
                    showError(message);   // already a full sentence from AuthRepository (the reason, or a plain text for the HTTP code)
                });
            }
        });
    }

    private void signedIn() {
        // Signing in is where the account starts, so it is where the Terms of Service are asked: the popup shows (on top of
        // this card) when the account has not accepted the current ones; declining signs the user out again.
        OpenEditzTerms.ensureAccepted().thenAccept(ok -> Platform.runLater(() -> {
            setLoading(false);
            if (ok) {
                onClose.accept(null);
            } else {
                showPasswordStep(I18n.t("You need to accept the Terms of Service and the Privacy Policy to use your account. You have been signed out."));
            }
        }));
    }

    private void handleVerify() {
        String code = codeField.getText().replaceAll("\\s", "");   // authenticator apps show "123 456"
        if (code.isEmpty()) {
            showMessage(codeErrorLabel, I18n.t("Enter the code first."));
            return;
        }
        startCodeRequest();
        AuthRepository.getInstance().verifyTwoFactor(code, new AuthRepository.AuthCallback<User>() {
            @Override
            public void onSuccess(User data) {
                signedIn();
            }

            @Override
            public void onError(String message) {
                codeFailed(message);
            }
        });
    }

    private void handleEmailCode() {
        startCodeRequest();
        AuthRepository.getInstance().requestEmailOtp(new AuthRepository.AuthCallback<String>() {
            @Override
            public void onSuccess(String message) {
                Platform.runLater(() -> {
                    setLoading(false);
                    showMessage(codeInfoLabel, message);
                    codeField.requestFocus();
                });
            }

            @Override
            public void onError(String message) {
                codeFailed(message);
            }
        });
    }

    private void startCodeRequest() {
        showMessage(codeInfoLabel, null);
        showMessage(codeErrorLabel, null);
        setLoading(true);
    }

    private void codeFailed(String message) {
        Platform.runLater(() -> {
            setLoading(false);
            if (AuthRepository.getInstance().isTwoFactorPending()) {
                showMessage(codeErrorLabel, message);
                codeField.requestFocus();
            } else {
                showPasswordStep(I18n.t("The time to enter the code is over. Please sign in again."));   // no code can work any more
            }
        });
    }

    private void showCodeStep() {
        codeField.clear();
        showMessage(codeInfoLabel, null);
        showMessage(codeErrorLabel, null);
        setShown(passwordStep, false);
        setShown(codeStep, true);
        showEmailCodeWait();
        codeField.requestFocus();
    }

    private void showEmailCodeWait() {
        int left = EmailCodeWait.left();
        emailCodeBtn.setDisable(left > 0);
        emailCodeBtn.setText(left > 0 ? I18n.f("Send a new code in %s", EmailCodeWait.text(left)) : I18n.t("Email me a code"));
        if (left > 0 && codeStep.isVisible() && getScene() != null) emailCodeTick.play();
        else emailCodeTick.stop();
    }

    private void showPasswordStep(String error) {
        setShown(codeStep, false);
        setShown(passwordStep, true);
        showMessage(errorLabel, error);
    }

    private static Label messageLabel(String color) {
        Label label = new Label();
        label.setStyle("-fx-font-size: 13px; -fx-text-fill: " + color + ";");
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        setShown(label, false);
        return label;
    }

    private static Button linkButton(String text) {
        Button button = new Button(text);
        button.setStyle("-fx-background-color: transparent; -fx-border-color: transparent; -fx-text-fill: -color-accent-fg; -fx-cursor: hand;");
        return button;
    }

    private static void showMessage(Label label, String message) {
        label.setText(message);
        setShown(label, message != null && !message.isEmpty());
    }

    private static void setShown(Region node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    private void setLoading(boolean loading) {
        loadingOverlay.setVisible(loading);
        loginButton.setDisable(loading);
        emailField.setDisable(loading);
        passwordField.setDisable(loading);
        rememberMeCheckbox.setDisable(loading);
        codeStep.setDisable(loading);
        showEmailCodeWait();
    }
    
    private void showError(String message) {
        showMessage(errorLabel, message);
    }
}
