package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.auth.User;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.overlays.LoginOverlay;
import com.vanvatcorporation.doubleclips.ui.overlays.SettingsOverlay;
import com.vanvatcorporation.doubleclips.ui.overlays.StatisticsOverlay;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.layout.Pane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Polyline;
import javafx.stage.Popup;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

/**
 * The quick-action card that drops from the {@link AccountChip}, with a small arrow pointing at it (like the macOS look-up
 * card). Signed out: Log in / Create account. Signed in: the account, Statistics, App Settings and Log Out. Everything opens
 * inside the editor window (the editor is its own window, so the main window's overlays would appear behind it).
 */
public class AccountPopover {

    private static final double CARD_WIDTH = 340;
    private static final double SHADOW_PAD = 16;
    private static final double ARROW = 8;
    private static final String REGISTER_URL = "https://account.vanvatcorp.com/register";

    private final Node anchor;
    private Popup popup;

    public AccountPopover(Node anchor) {
        this.anchor = anchor;
    }

    public boolean isShowing() {
        return popup != null && popup.isShowing();
    }

    public void hide() {
        if (popup != null) popup.hide();
    }

    public void show() {
        if (anchor.getScene() == null || anchor.getScene().getWindow() == null) return;
        hide();

        User user = AuthRepository.getInstance().getCurrentUser();
        VBox card = user == null ? signedOutCard() : signedInCard(user);
        card.getStyleClass().add("account-popover-card");
        card.setPrefWidth(CARD_WIDTH);
        card.setMinWidth(CARD_WIDTH);
        card.setMaxWidth(CARD_WIDTH);

        Bounds chip = anchor.localToScreen(anchor.getBoundsInLocal());
        if (chip == null) return;
        double popupX = chip.getMaxX() - CARD_WIDTH - SHADOW_PAD;      // right edges line up with the chip / Export button
        double popupY = chip.getMinY() + chip.getHeight() - SHADOW_PAD + 4;

        // the arrow points at the middle of the chip, kept clear of the card's rounded corners
        double arrowCentre = chip.getMinX() + chip.getWidth() / 2.0 - popupX;
        double arrowX = Math.max(SHADOW_PAD + 22, Math.min(SHADOW_PAD + CARD_WIDTH - 22, arrowCentre)) - ARROW;
        // the arrow: a fill that also covers the card's top border under it, and a line along its two slanted sides
        Polygon arrowFill = new Polygon(0, ARROW + 1, ARROW, 0, ARROW * 2, ARROW + 1);
        arrowFill.getStyleClass().add("account-popover-arrow");
        Polyline arrowLine = new Polyline(0, ARROW, ARROW, 0, ARROW * 2, ARROW);
        arrowLine.getStyleClass().add("account-popover-arrow-line");
        Pane arrowHolder = new Pane(arrowFill, arrowLine);
        arrowHolder.setMinHeight(ARROW);
        arrowHolder.setPrefHeight(ARROW);
        arrowHolder.setMaxHeight(ARROW);
        arrowHolder.setMouseTransparent(true);
        arrowHolder.setViewOrder(-1);                  // in front of the card
        arrowFill.setLayoutX(arrowX);
        arrowLine.setLayoutX(arrowX);

        VBox root = new VBox(0, arrowHolder, card);
        root.setPadding(new Insets(SHADOW_PAD));
        root.setStyle("-fx-background-color: transparent;");
        root.getStylesheets().add(DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());

        popup = new Popup();
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);
        popup.getContent().add(root);
        popup.show(anchor.getScene().getWindow(), popupX, popupY);
    }

    // ── Signed out ─────────────────────────────────────────────────────────────

    private VBox signedOutCard() {
        AvatarCircle avatar = new AvatarCircle(26, false);

        Label title = new Label(I18n.t("Not signed in"));
        title.getStyleClass().add("account-popover-title");

        Label desc = new Label(I18n.t("Sign in to sync your projects and use templates and assets."));
        desc.getStyleClass().add("text-muted");
        desc.setWrapText(true);
        desc.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        desc.setAlignment(Pos.CENTER);

        VBox header = new VBox(6, avatar, title, desc);
        header.setAlignment(Pos.CENTER);

        Button login = ProfileRows.row(I18n.t("Log in"), I18n.t("Use your DoubleClips account"),
                new FontIcon(MaterialDesignL.LOGIN), "tile-blue", false);
        login.setOnAction(e -> {
            hide();
            openOverlay(host -> {
                final LoginOverlay[] ref = new LoginOverlay[1];
                ref[0] = new LoginOverlay(v -> host.getChildren().remove(ref[0]));
                return ref[0];
            });
        });

        Button register = ProfileRows.row(I18n.t("Create account"), I18n.t("Opens the account page in your browser"),
                new FontIcon(MaterialDesignA.ACCOUNT_PLUS), "tile-green", false);
        register.setOnAction(e -> {
            hide();
            DoubleClipsDesktop.getInstance().getHostServices().showDocument(REGISTER_URL);
        });

        VBox card = new VBox(14, header,
                ProfileRows.group(CARD_WIDTH - 28, login, register),
                ProfileRows.group(CARD_WIDTH - 28, settingsRow(), feedbackRow()));
        card.setPadding(new Insets(18, 14, 14, 14));
        return card;
    }

    // ── Signed in ──────────────────────────────────────────────────────────────

    private VBox signedInCard(User user) {
        AvatarCircle avatar = new AvatarCircle(28, true);
        avatar.setUser(user);

        Label name = new Label(user.getUsername() == null ? "" : user.getUsername());
        name.getStyleClass().add("account-popover-title");
        name.setMaxWidth(CARD_WIDTH - 40);
        name.setAlignment(Pos.CENTER);

        Label email = new Label(user.getEmail() == null ? "" : user.getEmail());
        email.getStyleClass().add("text-muted");
        email.setMaxWidth(CARD_WIDTH - 40);
        email.setAlignment(Pos.CENTER);

        VBox header = new VBox(4, avatar, name, email);
        header.setAlignment(Pos.CENTER);
        VBox.setMargin(name, new Insets(8, 0, 0, 0));

        Button stats = ProfileRows.row(I18n.t("Statistics"), I18n.t("Your projects and templates at a glance"),
                new FontIcon(MaterialDesignP.POLL), "tile-blue", false);
        stats.setOnAction(e -> {
            hide();
            openOverlay(host -> {
                final StatisticsOverlay[] ref = new StatisticsOverlay[1];
                ref[0] = new StatisticsOverlay(v -> host.getChildren().remove(ref[0]));
                return ref[0];
            });
        });

        Button settings = settingsRow();

        Button logout = ProfileRows.row(I18n.t("Log Out"), null, new FontIcon(MaterialDesignL.LOGOUT), "tile-red", true);
        logout.setOnAction(e -> {
            hide();
            confirmLogout();
        });

        VBox card = new VBox(14, header,
                ProfileRows.group(CARD_WIDTH - 28, stats, settings, feedbackRow()),
                ProfileRows.group(CARD_WIDTH - 28, logout));
        card.setPadding(new Insets(18, 14, 14, 14));
        return card;
    }

    /** App Settings works without an account, so both cards have it. */
    private Button settingsRow() {
        Button settings = ProfileRows.row(I18n.t("App Settings"), I18n.t("Preferences"),
                new FontIcon(MaterialDesignC.COG), "tile-grey", false);
        settings.setOnAction(e -> {
            hide();
            openOverlay(host -> {
                final SettingsOverlay[] ref = new SettingsOverlay[1];
                ref[0] = new SettingsOverlay(v -> host.getChildren().remove(ref[0]));
                return ref[0];
            });
        });
        return settings;
    }

    /** Feedback: the early access window (known issues, GitHub issues, email). Works without an account. */
    private Button feedbackRow() {
        Button feedback = ProfileRows.row(I18n.t("Feedback"), I18n.t("Report a problem or share an idea"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignM.MESSAGE_ALERT), "tile-orange", false);
        feedback.setOnAction(e -> {
            Window owner = anchor.getScene() == null ? null : anchor.getScene().getWindow();
            hide();
            EarlyAccessWindow.show(owner);
        });
        return feedback;
    }

    private void confirmLogout() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        Window owner = anchor.getScene() == null ? null : anchor.getScene().getWindow();
        if (owner != null) alert.initOwner(owner);
        alert.setTitle(I18n.t("Log Out"));
        alert.setHeaderText(I18n.t("Log out from DoubleClips?"));
        alert.setContentText(I18n.t("Are you sure you want to log out?"));
        alert.showAndWait().ifPresent(response -> {
            if (response == ButtonType.OK) {
                AuthRepository.getInstance().logout(new AuthRepository.AuthCallback<Void>() {
                    @Override public void onSuccess(Void data) {}
                    @Override public void onError(String message) {}
                });
            }
        });
    }

    // ── Overlays inside the editor window ──────────────────────────────────────

    private interface OverlayFactory {
        Node create(Pane host);
    }

    private void openOverlay(OverlayFactory factory) {
        if (anchor.getScene() == null || !(anchor.getScene().getRoot() instanceof Pane)) return;
        Pane host = (Pane) anchor.getScene().getRoot();    // the editor's root stack: overlays cover the whole editor
        host.getChildren().add(factory.create(host));
    }
}
