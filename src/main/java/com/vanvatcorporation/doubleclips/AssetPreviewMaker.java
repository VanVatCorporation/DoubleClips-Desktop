package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.drive.AssetKind;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The small picture sent with a post (iOS: AssetPreviewMaker): a JPEG of at most 200 KB that stands for the asset in the Assets tab.
 * The image itself, a frame of a video, or a sample line in a font. Audio, effects and packs have no picture (the tab then shows
 * the kind's icon). Every method blocks (a video frame runs ffmpeg): call them off the FX thread. They return null instead of throwing.
 */
public final class AssetPreviewMaker {
    private AssetPreviewMaker() {}

    /** The server refuses a larger preview. */
    public static final int MAX_BYTES = 200_000;
    private static final int EDGE = 640;

    /** The preview picture (JPEG, under the post limit) of a package draft, or null. */
    public static byte[] jpegForPackage(String json) { return encode(packageCard(json)); }

    /** The picture for a file of this kind, or null when the kind has none or the file can't give one. */
    public static byte[] jpegFor(File file, AssetKind kind) {
        try {
            switch (kind) {
                case IMAGE: return encode(ImageIO.read(file));     // webp / heic have no reader here: null, the user picks a picture
                case VIDEO: return encode(videoFrame(file));
                case FONT: return encode(fontSample(file));
                case PACKAGE: return encode(packageCard(file));
                case SCRIPT: return encode(scriptCard(file));
                case PRESET: return encode(presetCard(ClipPresetLibrary.read(file)));
                default: return null;
            }
        } catch (IOException | ClipPreset.PresetException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** A picture the user chose for it (any image file this computer can read), shrunk to fit. */
    public static byte[] jpegFromPicture(File picture) {
        try {
            return encode(ImageIO.read(picture));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ---- sources -----------------------------------------------------------------------------------------

    /** A frame about a second in (the very first frame is often black), or the first frame of a clip shorter than that. */
    private static BufferedImage videoFrame(File video) {
        BufferedImage frame = grabFrame(video, "1");
        return frame != null ? frame : grabFrame(video, "0");
    }

    private static BufferedImage grabFrame(File video, String seekSeconds) {
        File out = null;
        try {
            out = File.createTempFile("asset-preview-", ".jpg");
            final File target = out;
            CountDownLatch done = new CountDownLatch(1);
            FFmpegEdit.runAnyCommand(
                    "-ss " + seekSeconds + " -i \"" + video.getAbsolutePath() + "\" -vframes 1 -vf scale=" + EDGE + ":-2 -q:v 3 -y \""
                            + target.getAbsolutePath() + "\"",
                    "Asset preview", done::countDown, done::countDown, log -> { }, stats -> { });
            if (!done.await(60, TimeUnit.SECONDS)) return null;
            return target.length() > 0 ? ImageIO.read(target) : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (out != null) //noinspection ResultOfMethodCallIgnored
                out.delete();
        }
    }

    /** "Aa Bb / 0123456789 ABC xyz" in the font, on a plain card. */
    private static BufferedImage fontSample(File fontFile) {
        try {
            Font base = Font.createFont(Font.TRUETYPE_FONT, fontFile);
            BufferedImage img = new BufferedImage(EDGE, 360, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setColor(new Color(247, 247, 247));
                g.fillRect(0, 0, EDGE, 360);
                g.setColor(Color.BLACK);
                g.setFont(base.deriveFont(Font.PLAIN, 120f));
                g.drawString("Aa Bb", 36, 170);
                g.setColor(Color.DARK_GRAY);
                g.setFont(base.deriveFont(Font.PLAIN, 44f));
                g.drawString("0123456789 ABC xyz", 36, 290);
            } finally {
                g.dispose();
            }
            return img;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    /** A preset's card: the words of its text in their colour (else its name), and what it holds. */
    static BufferedImage presetCard(ClipPreset preset) {
        BufferedImage img = new BufferedImage(EDGE, 360, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setPaint(preset.hasDarkWords() ? new java.awt.GradientPaint(0, 0, new Color(244, 246, 250), EDGE, 360, new Color(176, 214, 222))
                    : new java.awt.GradientPaint(0, 0, new Color(20, 28, 48), EDGE, 360, new Color(30, 112, 128)));
            g.fillRect(0, 0, EDGE, 360);
            String words = preset.words().split("\\R")[0];
            g.setColor(preset.wordsColor().isEmpty() ? Color.WHITE : Color.decode(preset.wordsColor().substring(0, 7)));
            Font big = new Font(Font.SANS_SERIF, Font.BOLD, 64);
            String title = words.isEmpty() ? preset.name : words;
            int width = g.getFontMetrics(big).stringWidth(title);
            if (width > EDGE - 72) big = big.deriveFont(Math.max(28f, 64f * (EDGE - 72) / width));
            g.setFont(big);
            while (title.length() > 1 && g.getFontMetrics().stringWidth(title) > EDGE - 72) title = title.substring(0, title.length() - 1);
            g.drawString(title, (EDGE - g.getFontMetrics().stringWidth(title)) / 2, 190);
            g.setColor(preset.hasDarkWords() ? new Color(0, 0, 0, 170) : new Color(255, 255, 255, 200));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 24));
            int n = preset.clips().size();
            g.drawString("Clip preset  \u00b7  " + (n == 1 ? "1 clip" : n + " clips") + String.format(java.util.Locale.ROOT, "  \u00b7  %.1fs", preset.seconds()), 36, 316);
        } finally {
            g.dispose();
        }
        return img;
    }

    /** A package has no picture of its own: a card with its name and what it holds (the same idea as the font sample line). */
    /** The card for a script file: its name and the properties it drives. */
    static BufferedImage scriptCard(File file) {
        try {
            ScriptAsset script = ScriptAsset.parse(new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8));
            BufferedImage img = new BufferedImage(EDGE, 360, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setPaint(new java.awt.GradientPaint(0, 0, new Color(18, 62, 74), EDGE, 360, new Color(30, 150, 120)));
                g.fillRect(0, 0, EDGE, 360);
                g.setColor(Color.WHITE);
                g.setFont(new Font(Font.SERIF, Font.ITALIC | Font.BOLD, 72));
                g.drawString("f(x)", 36, 110);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 40));
                g.drawString(fit(g, script.name, EDGE - 72), 36, 188);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 24));
                g.setColor(new Color(255, 255, 255, 210));
                g.drawString(fit(g, String.join(" \u00b7 ", script.formulas.keySet()), EDGE - 72), 36, 232);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 20));
                g.setColor(new Color(255, 255, 255, 150));
                g.drawString("Script (Experimental)", 36, 300);
            } finally {
                g.dispose();
            }
            return img;
        } catch (IOException | ScriptAsset.BadScript | RuntimeException e) {
            return null;
        }
    }

    static BufferedImage packageCard(File file) {
        try {
            String json = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            return packageCard(json);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The card for a package json (a draft may be half-finished: names it can't read are left out). */
    public static BufferedImage packageCard(String json) {
        try {
            String name = CreatorProject.meta(json, "name");
            String author = CreatorProject.meta(json, "author");
            java.util.List<CreatorProject.Item> items = CreatorProject.items(json);
            int[] counts = new int[CreatorProject.SECTIONS.length];
            for (CreatorProject.Item it : items) for (int i = 0; i < counts.length; i++) if (CreatorProject.SECTIONS[i].equals(it.section)) counts[i]++;
            BufferedImage img = new BufferedImage(EDGE, 360, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setPaint(new java.awt.GradientPaint(0, 0, new Color(38, 32, 92), EDGE, 360, new Color(168, 62, 140)));
                g.fillRect(0, 0, EDGE, 360);
                g.setColor(new Color(255, 255, 255, 40));
                g.fillRoundRect(36, 36, 88, 88, 24, 24);
                g.setColor(Color.WHITE);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 54));
                g.drawString("{ }", 54, 100);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 40));
                g.drawString(fit(g, name.isEmpty() ? "Package" : name, EDGE - 72), 36, 188);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 24));
                g.setColor(new Color(255, 255, 255, 210));
                StringBuilder what = new StringBuilder();
                String[] labels = {"animation", "effect", "transition", "text animation"};
                for (int i = 0; i < counts.length; i++) {
                    if (counts[i] == 0) continue;
                    if (what.length() > 0) what.append("  \u00b7  ");
                    what.append(counts[i]).append(' ').append(labels[i]).append(counts[i] == 1 ? "" : "s");
                }
                g.drawString(fit(g, what.toString(), EDGE - 72), 36, 232);
                int y = 276;
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 20));
                g.setColor(new Color(255, 255, 255, 170));
                StringBuilder names = new StringBuilder();
                for (CreatorProject.Item it : items) {
                    if (it.name.isEmpty()) continue;
                    if (names.length() > 0) names.append(", ");
                    names.append(it.name);
                    if (names.length() > 90) break;
                }
                g.drawString(fit(g, names.toString(), EDGE - 72), 36, y);
                if (!author.isEmpty()) g.drawString(fit(g, "by " + author, EDGE - 72), 36, y + 36);
            } finally {
                g.dispose();
            }
            return img;
        } catch (Exception e) {
            return null;
        }
    }

    private static String fit(Graphics2D g, String text, int width) {
        java.awt.FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(text) <= width) return text;
        String t = text;
        while (t.length() > 1 && fm.stringWidth(t + "\u2026") > width) t = t.substring(0, t.length() - 1);
        return t + "\u2026";
    }

    // ---- JPEG under the cap ------------------------------------------------------------------------------

    /** Shrunk to 640 px on the long side, then JPEG: the quality steps down, then the picture gets smaller, until it fits 200 KB. */
    private static byte[] encode(BufferedImage source) {
        if (source == null) return null;
        BufferedImage img = scaled(source, Math.min(1.0, (double) EDGE / Math.max(source.getWidth(), source.getHeight())));
        for (int round = 0; round < 4; round++) {
            for (float quality : new float[] { 0.82f, 0.65f, 0.5f, 0.35f }) {
                byte[] out = jpeg(img, quality);
                if (out != null && out.length <= MAX_BYTES) return out;
            }
            img = scaled(img, 0.75);
        }
        return null;
    }

    /** An opaque RGB copy at this scale (JPEG has no transparency: a transparent PNG gets a white background). */
    private static BufferedImage scaled(BufferedImage src, double scale) {
        int w = Math.max(1, (int) Math.round(src.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(src.getHeight() * scale));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static byte[] jpeg(BufferedImage img, float quality) {
        ImageWriter writer = null;
        try {
            writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ImageOutputStream stream = ImageIO.createImageOutputStream(bytes)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(img, null, null), param);
            }
            return bytes.toByteArray();
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (writer != null) writer.dispose();
        }
    }
}
