package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.auth.User;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.ImagePattern;
import javafx.scene.shape.Circle;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;

/**
 * A round account picture: the user's avatar from the account server (the first letter of the name until it has loaded, or
 * when there is none), or a crossed-out globe when nobody is signed in. Used by the editor's account chip and its popover.
 */
public class AvatarCircle extends StackPane {

    private static final String AVATAR_URL = "https://account.vanvatcorp.com/api/avatar/";
    private static final Color DISC = Color.web("#3a3a40");

    private final double radius;
    private final Circle disc;
    private final Label initial = new Label();
    private final FontIcon guestIcon = new FontIcon(MaterialDesignE.EARTH_OFF);
    /** The id whose picture is on show, so a slow download for a previous account can't overwrite the current one. */
    private String shownId;

    public AvatarCircle(double radius, boolean withRing) {
        this.radius = radius;

        disc = new Circle(radius);
        disc.setFill(DISC);

        initial.setStyle("-fx-text-fill: white; -fx-font-weight: bold; -fx-font-size: " + Math.max(9, Math.round(radius * 0.95)) + "px;");
        initial.setMouseTransparent(true);

        guestIcon.setIconSize((int) Math.round(radius * 1.2));
        guestIcon.setIconColor(Color.WHITE);
        guestIcon.setMouseTransparent(true);

        if (withRing) {
            Circle ring = new Circle(radius + 4);
            ring.setFill(Color.TRANSPARENT);
            ring.getStyleClass().add("profile-avatar-ring");
            getChildren().add(ring);
        }
        getChildren().addAll(disc, initial, guestIcon);

        setUser(null);
    }

    /** Shows this account, or the signed-out look for null. */
    public void setUser(User user) {
        if (user == null) {
            shownId = null;
            disc.setFill(DISC);
            initial.setVisible(false);
            guestIcon.setVisible(true);
            return;
        }

        guestIcon.setVisible(false);
        String name = user.getUsername();
        initial.setText(name == null || name.isEmpty() ? "" : name.substring(0, 1).toUpperCase());
        initial.setVisible(true);
        disc.setFill(DISC);

        final String id = user.getId();
        shownId = id;
        if (id == null || id.isEmpty()) return;

        double px = Math.max(64, radius * 4);
        final Image img = new Image(AVATAR_URL + id, px, px, true, true, true);
        final Runnable apply = () -> {
            if (id.equals(shownId) && !img.isError() && img.getProgress() >= 1.0) {
                disc.setFill(new ImagePattern(img));
                initial.setVisible(false);          // the picture replaces the letter
            }
        };
        img.progressProperty().addListener((obs, oldP, newP) -> apply.run());
        apply.run();                                  // already cached: the progress never changes
    }
}
