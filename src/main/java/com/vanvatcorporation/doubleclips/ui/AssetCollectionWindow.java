package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/**
 * Profile: the assets I hearted / bookmarked, the way Liked / Saved templates are listed there. It is the Assets browser opened on
 * that list; a card opens the usual detail (heart, bookmark, comments, Get). Needs an account.
 */
public final class AssetCollectionWindow extends Stage {
    private static final double CARD_WIDTH = 170;

    public AssetCollectionWindow(int mode) {
        setTitle(I18n.t(mode == AssetsBrowser.MODE_BOOKMARKED ? "Saved assets" : "Liked assets"));
        AssetsBrowser browser = new AssetsBrowser(null, CARD_WIDTH);
        browser.showMode(mode);
        VBox content = new VBox(browser);
        content.setPadding(new Insets(16));
        VBox.setVgrow(browser, Priority.ALWAYS);
        Scene scene = new Scene(content, 780, 680);
        AppUi.applyAppStyles(scene);
        setScene(scene);
    }
}
