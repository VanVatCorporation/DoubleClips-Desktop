package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ClipAnimationLoader;
import com.vanvatcorporation.doubleclips.PackageDraftPreview;
import com.vanvatcorporation.doubleclips.TextPresets;
import com.vanvatcorporation.doubleclips.data.editing.AnimationClip;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.EffectTemplate;
import com.vanvatcorporation.doubleclips.data.editing.TextStyleData;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.TransitionClip;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.renderer.PreviewClient;
import javafx.animation.AnimationTimer;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/**
 * The small looping preview in the package editor. The selected item plays on stand-in clips in a worker of its own, the very
 * renderer of the editor's preview ({@link PreviewClient}), so what is seen here is what the package does once installed: an
 * animation moves a picture, a transition goes from picture A to B, an effect lies over a picture, a text animation plays on a line
 * of text. The item reaches the worker as a draft ({@link PackageDraftPreview}); nothing is installed and no picker sees it.
 */
final class PackagePreviewPane extends VBox {

    private static final int W = 640, H = 360, FPS = 30;
    private static final double SHOWN_W = 320, SHOWN_H = 180;

    private final ImageView view = new ImageView();
    private final Label message = new Label();
    private final Button play = new Button();
    private final Slider position = new Slider(0, 1, 0);
    private final AnimationTimer clock;
    private PreviewClient client;
    private File project;
    private Timeline timeline;
    private double seconds;
    private boolean playing = true, ready, moving;
    private long last;

    PackagePreviewPane() {
        super(6);
        view.setFitWidth(SHOWN_W);
        view.setFitHeight(SHOWN_H);
        view.setPreserveRatio(true);
        message.setWrapText(true);
        message.setMaxWidth(SHOWN_W - 24);
        message.setStyle("-fx-text-fill: #C8C8CE; -fx-font-size: 12px;");
        StackPane screen = new StackPane(view, message);
        screen.setMinSize(SHOWN_W, SHOWN_H);
        screen.setMaxSize(SHOWN_W, SHOWN_H);
        screen.setStyle("-fx-background-color: #121214;");
        play.setMinWidth(76);
        play.setOnAction(e -> setPlaying(!playing));
        HBox.setHgrow(position, Priority.ALWAYS);
        position.valueProperty().addListener((o, was, now) -> {
            if (moving) return;         // the clock moved it
            setPlaying(false);
            draw(false);
        });
        HBox bar = new HBox(8, play, position);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setMaxWidth(SHOWN_W);
        getChildren().addAll(screen, bar);
        setMinWidth(SHOWN_W);
        setMaxWidth(SHOWN_W);
        clock = new AnimationTimer() {
            @Override public void handle(long now) {
                double dt = last == 0 ? 0 : Math.min(0.1, (now - last) / 1e9);
                last = now;
                if (!ready || timeline == null) return;
                moving = true;
                position.setValue((position.getValue() + dt / seconds) % 1.0);
                moving = false;
                draw(true);
            }
        };
        setPlaying(true);
        message.setText(I18n.t("Starting the preview…"));
        start();
    }

    private void start() {
        try {
            project = Files.createTempDirectory("openeditz-package").toFile();
            File clips = new File(project, "Clips");
            if (!clips.mkdirs()) throw new IOException("no folder");
            ImageIO.write(picture("A", new Color(46, 107, 255), new Color(0, 194, 168)), "png", new File(clips, "A.png"));
            ImageIO.write(picture("B", new Color(255, 140, 26), new Color(242, 51, 140)), "png", new File(clips, "B.png"));
            ImageIO.write(scene(), "png", new File(clips, "scene.png"));
        } catch (IOException e) {
            unavailable();
            return;
        }
        client = new PreviewClient(new PreviewClient.Listener() {
            @Override public void onReady() { ready = true; if (!playing) draw(false); }
            @Override public void onFrame() {
                if (client == null || client.image() == null || timeline == null) return;
                view.setImage(client.image());
                message.setText("");
            }
            @Override public void onFailed(String reason) { unavailable(); }
        }, W, H, FPS);
        client.start(project.getPath(), false, false, false, W, H);
    }

    private void unavailable() {
        ready = false;
        clock.stop();
        play.setDisable(true);
        position.setDisable(true);
        view.setImage(null);
        message.setText(I18n.t("The preview can't run on this computer. Use \"Test in the editor\" to try the item."));
    }

    /** Stops the worker and deletes the stand-in files. */
    void close() {
        clock.stop();
        if (client != null) client.close();
        client = null;
        if (project == null) return;
        File[] files = new File(project, "Clips").listFiles();
        if (files != null) for (File f : files) { //noinspection ResultOfMethodCallIgnored
            f.delete(); }
        //noinspection ResultOfMethodCallIgnored
        new File(project, "Clips").delete();
        //noinspection ResultOfMethodCallIgnored
        project.delete();
    }

    private void setPlaying(boolean on) {
        playing = on;
        play.setText(I18n.t(on ? "Pause" : "Play"));
        last = 0;
        if (on) clock.start(); else clock.stop();
    }

    private void draw(boolean moving) {
        if (ready && client != null && timeline != null) {
            client.requestFrame(timeline, (float) Math.min(position.getValue() * seconds, seconds - 0.001), moving);
        }
    }

    /** Nothing is selected. */
    void clear() {
        timeline = null;
        view.setImage(null);
        if (!play.isDisabled()) message.setText(I18n.t("Add an item to see it here."));
    }

    /** Shows this text as an item of the draft. Throws the parser's message and keeps the last good picture when it can't be read. */
    void show(String draft, String section, String itemText) throws ClipAnimationLoader.FormatException {
        PackageDraftPreview.Item item = PackageDraftPreview.load(draft, section, itemText);
        if (client == null) return;
        client.setPackageDraft(draft, section, itemText);
        timeline = timelineOf(item);
        seconds = timeline.duration;
        client.markTimelineDirty();
        draw(false);
    }

    // ---- the stand-in clips -------------------------------------------------------------------------------

    private static Timeline timelineOf(PackageDraftPreview.Item item) {
        Timeline timeline = new Timeline();
        Track track = new Track();
        timeline.addTrack(track);
        switch (item.text != null ? "textAnimations" : item.section) { // a loop alone is an animation shown on text
            case "animations": {
                Clip clip = image("scene.png", 0f, item.seconds + 0.9f);
                putSlots(clip, item);
                track.addClip(clip);
                timeline.duration = clip.duration;
                break;
            }
            case "effects": {
                timeline.duration = 3f;
                track.addClip(image("scene.png", 0f, timeline.duration));
                Track over = new Track();
                timeline.addTrack(over);
                Clip fx = new Clip("fx", 0f, timeline.duration, 1, ClipType.EFFECT, false, W, H);
                fx.effect = new EffectTemplate(PackageDraftPreview.EFFECT, timeline.duration, 0f);
                over.addClip(fx);
                break;
            }
            case "transitions": {
                float d = item.seconds, each = d + 0.6f;
                Clip a = image("A.png", 0f, each), b = image("B.png", each, each);
                track.addClip(a);
                track.addClip(b);
                TransitionClip t = new TransitionClip(a, b, d);
                t.effect = new EffectTemplate(PackageDraftPreview.TRANSITION, d, t.startTime);
                t.mode = TransitionClip.TransitionMode.OVERLAP;
                a.endTransition = t;
                a.endTransitionEnabled = true;
                timeline.duration = each + 0.6f + d;
                break;
            }
            default: {
                timeline.duration = item.loopId != null ? 4f : 2.4f;
                Clip clip = new Clip("text", 0f, timeline.duration, 0, ClipType.TEXT, false, W, H);
                clip.textContent = I18n.t("Your text here");
                clip.fontSize = 64;
                TextStyleData look = TextPresets.apply(TextPresets.defaultStyle(), TextPresets.ofPackage(item.text).withAndroidFields());
                clip.textStyle = look;
                putSlots(clip, item);
                track.addClip(clip);
            }
        }
        return timeline;
    }

    private static Clip image(String name, float start, float duration) {
        return new Clip(name, start, duration, 0, ClipType.IMAGE, false, W, H);
    }

    private static void putSlots(Clip clip, PackageDraftPreview.Item item) {
        if (item.text != null) {
            if (item.inId != null) clip.textInAnimation = new AnimationClip(item.inId, item.seconds);
            if (item.outId != null) clip.textOutAnimation = new AnimationClip(item.outId, item.seconds);
            if (item.loopId != null) {
                com.vanvatcorporation.doubleclips.ClipAnimation loop = item.text.part(com.vanvatcorporation.doubleclips.ClipAnimation.Direction.LOOP);
                clip.textLoopAnimation = new AnimationClip(item.loopId, loop == null ? 1f : loop.getDefaultDuration());
            }
            return;
        }
        if (item.inId != null) clip.inAnimation = new AnimationClip(item.inId, item.seconds);
        if (item.outId != null) clip.outAnimation = new AnimationClip(item.outId, item.seconds);
    }

    // ---- the stand-in pictures ------------------------------------------------------------------------------

    private static BufferedImage picture(String letter, Color from, Color to) {
        BufferedImage image = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(image);
        g.setPaint(new GradientPaint(0, 0, from, W, H, to));
        g.fillRect(0, 0, W, H);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 200));
        g.setColor(new Color(255, 255, 255, 235));
        FontMetrics m = g.getFontMetrics();
        g.drawString(letter, (W - m.stringWidth(letter)) / 2f, (H - m.getHeight()) / 2f + m.getAscent());
        g.dispose();
        return image;
    }

    /** Sky, sun, hills and a few stripes: colour, edges and shapes for every kind of filter and distortion to act on. */
    private static BufferedImage scene() {
        BufferedImage image = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(image);
        g.setPaint(new GradientPaint(0, 0, new Color(0x2D7DD2), 0, H, new Color(0xFFB45A)));
        g.fillRect(0, 0, W, H);
        g.setColor(new Color(0xFFF3B0));
        g.fill(new Ellipse2D.Float(W * 0.66f, H * 0.16f, H * 0.28f, H * 0.28f));
        g.setColor(new Color(0x1F5F3A));
        g.fill(new Ellipse2D.Float(-W * 0.15f, H * 0.6f, W * 0.85f, H * 0.9f));
        g.setColor(new Color(0x143D27));
        g.fill(new Ellipse2D.Float(W * 0.3f, H * 0.68f, W * 0.95f, H * 0.9f));
        g.setColor(new Color(255, 255, 255, 204));
        for (int i = 1; i <= 3; i++) g.fillRect(Math.round(W * 0.07f * i), Math.round(H * 0.1f), 7, Math.round(H * 0.24f));
        g.dispose();
        return image;
    }

    private static Graphics2D graphics(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return g;
    }
}
