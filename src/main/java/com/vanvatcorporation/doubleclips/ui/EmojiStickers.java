package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.StyleSearch;
import com.vanvatcorporation.doubleclips.i18n.I18n;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The emoji of the Stickers tab, by group. One becomes a text clip, so every device draws it with its own emoji font, and it can be
 * sized, moved and animated like any text. A search finds them by their Unicode names ("heart", "cat face").
 */
final class EmojiStickers {
    private static final String[][] GROUPS = {
            {"Smileys", "😀 😂 🤣 😊 😍 🥰 😘 😎 🤩 🥳 😜 🤔 😏 😴 🥺 😢 😭 😱 😡 🤯 🥶 🤮 🤡 👻 💀 👽 🤖"},
            {"Hearts and love", "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 💔 💕 💖 💘 💝 💋 🌹"},
            {"Hands and people", "👍 👎 👏 🙌 🙏 👋 ✌️ 🤞 🤟 👌 💪 👉 👈 👆 👇 👀 🧠 💃 🕺"},
            {"Animals and nature", "🐶 🐱 🐭 🐰 🦊 🐻 🐼 🐯 🦁 🐸 🐵 🐔 🦄 🐝 🦋 🐢 🐬 🌸 🌻 🌴 🍀 🌈 ☀️ 🌙 ⭐ 🔥 💧 ❄️"},
            {"Food and drink", "🍎 🍉 🍓 🍑 🥑 🍔 🍟 🍕 🌮 🍜 🍣 🍰 🎂 🍩 🍦 🍿 ☕ 🧋 🍺 🥂"},
            {"Celebration", "🎉 🎊 🎈 🎁 🎄 🎅 🎃 🎆 🏆 🥇 👑 💎"},
            {"Travel and objects", "🚗 🏍️ ✈️ 🚀 🏖️ 🏠 📷 🎥 🎬 🎵 🎧 🎤 🎮 ⚽ 🏀 📱 💻 💡 💰 🛒 ⏰ 📍 🔔"},
            {"Symbols", "✨ 💥 💯 💢 💤 💬 ✅ ❌ ❓ ❗ ⚠️ 🚫 🔴 🟢 🔵 ➡️ ⬅️ ⬆️ ⬇️ 🔄 🆕 🆒"},
    };

    private EmojiStickers() { }

    /** Group title (translated) to its emoji that match; groups with none are left out. A group's own name finds all of it. */
    static Map<String, List<String>> find(String query) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String[] group : GROUPS) {
            String title = I18n.t(group[0]);
            boolean whole = StyleSearch.matches(query, group[0], title);
            List<String> found = new ArrayList<>();
            for (String emoji : group[1].split(" ")) if (whole || StyleSearch.matches(query, name(emoji))) found.add(emoji);
            if (!found.isEmpty()) out.put(title, found);
        }
        return out;
    }

    private static final Map<String, javafx.scene.image.Image> PICTURES = new java.util.HashMap<>();

    /** Drawn by the text engine, as the clip will be: JavaFX shows some of them (a red heart) as a plain black sign. */
    static javafx.scene.Node picture(String emoji, double size) {
        javafx.scene.image.ImageView view = new javafx.scene.image.ImageView(PICTURES.computeIfAbsent(emoji, e -> {
            int px = (int) (size * 2);
            com.vanvatcorporation.doubleclips.TextPresetThumbnail.Pixels p = com.vanvatcorporation.doubleclips.TextPresetThumbnail.render(
                    com.vanvatcorporation.doubleclips.TextPresets.defaultStyle(), e, null, px, px);
            javafx.scene.image.WritableImage image = new javafx.scene.image.WritableImage(px, px);
            image.getPixelWriter().setPixels(0, 0, px, px, javafx.scene.image.PixelFormat.getIntArgbInstance(), p.argb, 0, px);
            return image;
        }));
        view.setPreserveRatio(true);
        view.setFitHeight(size);
        return view;
    }

    /** "Smiling face with heart-shaped eyes". */
    static String name(String emoji) {
        String name = Character.getName(emoji.codePointAt(0));
        if (name == null) return emoji;
        name = name.toLowerCase(java.util.Locale.ROOT);
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}
