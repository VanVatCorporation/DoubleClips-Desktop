package com.vanvatcorporation.doubleclips.ui.overlays;

import com.vanvatcorporation.doubleclips.data.TemplateData;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import javafx.scene.Scene;
import javafx.scene.control.ScrollPane;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * The comments of a community asset. They are the template comments of the DoubleClips API (same list, replies, likes, attachments)
 * under the id "asset-&lt;assetId&gt;", so this is the template comments pane opened for that id.
 */
public final class AssetCommentsWindow {
    private AssetCommentsWindow() { }

    public static void show(String assetId, String assetTitle, String poster, Window owner) { open("asset-" + assetId, assetTitle, poster, owner); }

    /** The comments of a pack: the same pane under the id "pack-&lt;packId&gt;". */
    public static void showPack(String packId, String packTitle, String poster, Window owner) { open("pack-" + packId, packTitle, poster, owner); }

    private static void open(String key, String assetTitle, String poster, Window owner) {
        TemplateData target = new TemplateData();
        target.setTemplateId(key);
        target.setTemplateAuthor(poster);       // their comments carry the "Author" badge
        target.setCommentsEnabled(true);

        ScrollPane scroll = new ScrollPane(new TemplateCommentsPane(target));
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent; -fx-border-color: transparent;");

        Stage stage = new Stage();
        stage.setTitle(I18n.t("Comments") + " - " + assetTitle);
        if (owner != null) stage.initOwner(owner);
        Scene scene = new Scene(scroll, 460, 620);
        AppUi.applyAppStyles(scene);
        stage.setScene(scene);
        stage.show();
    }
}
