package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.auth.User;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;

/**
 * The small account pill next to Export in the editor's top bar: the avatar and the user name, or a crossed-out globe and
 * "Not signed in". A click opens the {@link AccountPopover} with the quick actions.
 */
public class AccountChip extends Button {

    private final AvatarCircle avatar = new AvatarCircle(11, false);
    private final Label nameLabel = new Label();
    private final AccountPopover popover = new AccountPopover(this);

    // kept in a field: the property only holds it weakly, so closing the editor doesn't leave a listener on the singleton
    private final ChangeListener<User> userListener = (obs, oldUser, newUser) -> refresh(newUser);

    public AccountChip() {
        getStyleClass().add("account-chip");
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        setFocusTraversable(false);

        nameLabel.setMaxWidth(150);
        HBox content = new HBox(7, avatar, nameLabel);
        content.setAlignment(Pos.CENTER_LEFT);
        setGraphic(content);

        AuthRepository.getInstance().userProperty().addListener(new WeakChangeListener<>(userListener));
        refresh(AuthRepository.getInstance().getCurrentUser());

        setOnAction(e -> popover.show());
    }

    private void refresh(User user) {
        avatar.setUser(user);
        nameLabel.getStyleClass().removeAll("account-chip-name", "account-chip-name-guest");
        if (user != null) {
            String name = user.getUsername();
            nameLabel.setText(name == null || name.isEmpty() ? user.getEmail() : name);
            nameLabel.getStyleClass().add("account-chip-name");
        } else {
            nameLabel.setText(I18n.t("Not signed in"));
            nameLabel.getStyleClass().addAll("account-chip-name", "account-chip-name-guest");
        }
        if (popover.isShowing()) popover.hide();   // its content belonged to the previous state
    }
}
