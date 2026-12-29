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

    private final double radius;
    /** The round background, coloured by style.css so it follows the theme (light / dark). */
    private final Circle disc = new Circle();
    /** The picture on top of it. Its fill is set here, in code, and no stylesheet rule targets it. */
    private final Circle photo = new Circle();
    private final Label initial = new Label();
    private final FontIcon guestIcon = new FontIcon(MaterialDesignE.EARTH_OFF);
    /** The id whose picture is on show, so a slow download for a previous account can't overwrite the current one. */
    private String shownId;
    private javafx.beans.value.ChangeListener<Number> onProgress;

    public AvatarCircle(double radius, boolean withRing) {
        this.radius = radius;

        disc.setRadius(radius);
        disc.getStyleClass().add("account-avatar-disc");
        photo.setRadius(radius);
        photo.setFill(Color.TRANSPARENT);
        photo.setMouseTransparent(true);

        initial.getStyleClass().add("account-avatar-initial");
        initial.setStyle("-fx-font-weight: bold; -fx-font-size: " + Math.max(9, Math.round(radius * 0.95)) + "px;");
        initial.setMouseTransparent(true);

        guestIcon.setIconSize((int) Math.round(radius * 1.2));
        guestIcon.getStyleClass().add("account-avatar-icon");
        guestIcon.setMouseTransparent(true);

        if (withRing) {
            Circle ring = new Circle(radius + 4);
            ring.setFill(Color.TRANSPARENT);
            ring.getStyleClass().add("profile-avatar-ring");
            getChildren().add(ring);
        }
        getChildren().addAll(disc, initial, guestIcon, photo);

        setUser(null);
    }

    /** Shows this account, or the signed-out look for null. */
    public void setUser(User user) {
        if (user == null) {
            shownId = null;
            photo.setFill(Color.TRANSPARENT);
            initial.setVisible(false);
            guestIcon.setVisible(true);
            return;
        }

        guestIcon.setVisible(false);
        String name = user.getUsername();
        initial.setText(name == null || name.isEmpty() ? "" : name.substring(0, 1).toUpperCase());
        initial.setVisible(true);
        photo.setFill(Color.TRANSPARENT);

        final String id = user.getId();
        shownId = id;
        if (id == null || id.isEmpty()) return;
        load(id, null);
    }

    /** The pictures of other people by username (a comments list is redrawn on every like): the last 200. */
    private static final java.util.Map<String, Image> PEOPLE = new java.util.LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Image> e) { return size() > 200; }
    };

    /** Shows somebody by their username: the first letter, then their picture when they have one. */
    public void setPerson(String username) {
        guestIcon.setVisible(false);
        initial.setText(username == null || username.isEmpty() ? "?" : username.substring(0, username.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT));
        initial.setVisible(true);
        photo.setFill(Color.TRANSPARENT);
        shownId = username == null ? "" : username;
        if (shownId.isEmpty()) return;
        String key = com.vanvatcorporation.doubleclips.auth.CreatorApi.key(username);
        Image img = PEOPLE.get(key);
        if (img == null) {
            img = new Image(com.vanvatcorporation.doubleclips.auth.CreatorApi.avatarUrl(username), 192, 192, true, true, true);
            PEOPLE.put(key, img);
        }
        load(shownId, img);
    }

    /** @param known the picture (loaded or on its way), or null for the account picture of this id */
    private void load(String id, Image known) {

        double px = Math.max(64, radius * 4);
        final Image img = known != null ? known : new Image(AVATAR_URL + id, px, px, true, true, true);
        final Runnable apply = () -> {
            if (id.equals(shownId) && !img.isError() && img.getProgress() >= 1.0) {
                photo.setFill(new ImagePattern(img));
                initial.setVisible(false);          // the picture replaces the letter
            }
        };
        // Weak: a picture in the shared list must not keep every circle (and its window) that ever waited for it.
        onProgress = (obs, oldP, newP) -> apply.run();
        img.progressProperty().addListener(new javafx.beans.value.WeakChangeListener<>(onProgress));
        apply.run();                                  // already cached: the progress never changes
    }
}
