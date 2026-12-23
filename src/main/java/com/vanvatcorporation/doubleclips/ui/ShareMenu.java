package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * "Send to" for the link of a template or an asset (the phones have a sheet: ShareSheet, ShareSheetView). A computer has no list of apps to
 * send to, so these open in the browser, or the mail app. It counts as a share once one was opened or the link was copied.
 */
public final class ShareMenu {
    private ShareMenu() { }

    /** Opens an address in the browser (or the mail app); false = the computer has nothing to open it with. Tests put their own here. */
    static java.util.function.Predicate<String> browser = url -> {
        try {
            DoubleClipsDesktop.getInstance().getHostServices().showDocument(url);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    };

    public static String templatePage(String id) { return "https://app.vanvatcorp.com/double-clips/templates/" + id; }
    public static String assetPage(String id) { return "https://app.vanvatcorp.com/double-clips/assets/" + id; }

    /**
     * @param shared it was opened somewhere or copied
     * @param say    what to tell the user
     */
    public static void show(Node under, String title, String link, Runnable shared, Consumer<String> say) {
        String name = title == null ? "" : title.trim();
        String text = name.isEmpty() ? link : name + "\n" + link;
        ContextMenu menu = new ContextMenu();

        MenuItem copy = item(I18n.t("Copy link"), MaterialDesignL.LINK_VARIANT);
        copy.setOnAction(e -> {
            ClipboardContent c = new ClipboardContent();
            c.putString(link);
            if (!Clipboard.getSystemClipboard().setContent(c)) return;
            say.accept(I18n.t("Link copied."));
            shared.run();
        });
        menu.getItems().addAll(copy, new SeparatorMenuItem(),
                web("Facebook", MaterialDesignF.FACEBOOK, "https://www.facebook.com/sharer/sharer.php?u=" + enc(link), shared, say),
                web("WhatsApp", MaterialDesignW.WHATSAPP, "https://wa.me/?text=" + enc(text), shared, say),
                web("Telegram", MaterialDesignS.SEND, "https://t.me/share/url?url=" + enc(link) + "&text=" + enc(name), shared, say),
                web(I18n.t("Email"), MaterialDesignE.EMAIL_OUTLINE, "mailto:?subject=" + enc(name) + "&body=" + enc(text), shared, say));
        menu.show(under, Side.BOTTOM, 0, 4);
    }

    private static MenuItem web(String name, Ikon icon, String url, Runnable shared, Consumer<String> say) {
        MenuItem item = item(name, icon);
        item.setOnAction(e -> {
            if (browser.test(url)) shared.run();
            else say.accept(I18n.t("Couldn't open the browser. Copy the link instead."));
        });
        return item;
    }

    private static MenuItem item(String name, Ikon icon) {
        FontIcon graphic = new FontIcon(icon);
        graphic.setIconSize(18);
        return new MenuItem(name, graphic);
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }
}
