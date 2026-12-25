package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.TemplateContent;
import com.vanvatcorporation.doubleclips.helper.MediaHelper;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import com.vanvatcorporation.doubleclips.ui.components.TrimRangeSlider;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.File;
import java.util.List;
import java.util.Locale;

/** The dialogs of "Use template" for the template's texts and sounds ({@link TemplateContent}). */
final class TemplateContentDialogs {
    private TemplateContentDialogs() {}

    private static final List<String> SOUND_FILES = List.of("*.mp3", "*.m4a", "*.aac", "*.wav", "*.aif", "*.aiff", "*.caf", "*.flac", "*.ogg", "*.opus");

    static String time(double seconds) {
        double s = Math.max(0, seconds);
        int minutes = (int) (s / 60);
        return String.format(Locale.ROOT, "%d:%04.1f", minutes, s - minutes * 60);
    }

    private static Label label(String text, String style) {
        Label l = new Label(text);
        l.getStyleClass().add(style);
        l.setWrapText(true);
        return l;
    }

    private static Stage stage(Window owner, String title) {
        Stage stage = new Stage();
        stage.setTitle(title);
        if (owner != null) { stage.initOwner(owner); stage.initModality(Modality.WINDOW_MODAL); }
        return stage;
    }

    /** Original on the left, Cancel and Done on the right. */
    private static HBox buttons(Stage stage, Runnable reset, Runnable apply) {
        Button original = AppUi.button(I18n.t("Use the original"), null, false);
        Button cancel = AppUi.button(I18n.t("Cancel"), null, false);
        Button done = AppUi.button(I18n.t("Done"), null, true);
        original.setOnAction(e -> { stage.close(); reset.run(); });
        cancel.setOnAction(e -> stage.close());
        done.setOnAction(e -> { stage.close(); apply.run(); });
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox row = new HBox(10, original, gap, cancel, done);
        row.setAlignment(Pos.CENTER_RIGHT);
        return row;
    }

    private static void show(Stage stage, VBox root) {
        root.getStyleClass().add("storage-dialog");
        root.setPadding(new Insets(24));
        root.setPrefWidth(500);
        Scene scene = new Scene(root);
        AppUi.applyAppStyles(scene);
        stage.setScene(scene);
        stage.show();
    }

    // ---- text -------------------------------------------------------------------------------------------

    static void editText(Window owner, TemplateContent.Text text, Runnable done) {
        String title = String.format(Locale.ROOT, I18n.t("Text %d"), text.number);
        Stage stage = stage(owner, title);
        TextArea words = new TextArea(text.text);
        words.setPromptText(text.original);
        words.setWrapText(true);
        words.setPrefRowCount(3);
        VBox root = new VBox(14, label(title, "storage-dialog-title"), words, label(I18n.t("Leave it empty to remove this text."), "tpl-hint"));

        ColorPicker color = new ColorPicker(web(text.color == null ? text.originalColor : text.color));
        ComboBox<String> font = new ComboBox<>();
        final String own = I18n.t("The template's font"), standard = I18n.t("Default");
        if (text.styleAllowed) {
            font.getItems().addAll(own, standard);
            font.getItems().addAll(javafx.scene.text.Font.getFamilies());
            font.setValue(!text.fontChanged ? own : text.font == null ? standard : text.font);
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            Label fontLabel = new Label(I18n.t("Font")), colorLabel = new Label(I18n.t("Color"));
            fontLabel.setMinWidth(Region.USE_PREF_SIZE);
            colorLabel.setMinWidth(Region.USE_PREF_SIZE);
            font.setPrefWidth(170);
            HBox row = new HBox(10, fontLabel, font, gap, colorLabel, color);
            row.setAlignment(Pos.CENTER_LEFT);
            root.getChildren().add(row);
        }
        final Color before = color.getValue();
        root.getChildren().add(buttons(stage, () -> { text.reset(); done.run(); }, () -> {
            text.text = words.getText();
            if (text.styleAllowed) {
                if (!color.getValue().equals(before)) text.color = hex(color.getValue());
                int at = font.getSelectionModel().getSelectedIndex();
                text.fontChanged = at > 0;
                text.font = at > 1 ? font.getValue() : null;
            }
            done.run();
        }));
        show(stage, root);
    }

    /** "#RRGGBB" / "#RRGGBBAA" ({@code Color.web} reads both). */
    private static Color web(String hex) {
        try { return Color.web(hex); } catch (RuntimeException e) { return Color.WHITE; }
    }

    private static String hex(Color c) {
        String rgb = String.format(Locale.ROOT, "#%02X%02X%02X", Math.round(c.getRed() * 255), Math.round(c.getGreen() * 255), Math.round(c.getBlue() * 255));
        return c.getOpacity() >= 1 ? rgb : rgb + String.format(Locale.ROOT, "%02X", Math.round(c.getOpacity() * 255));
    }

    // ---- sound ------------------------------------------------------------------------------------------

    /** @param templateFile where the template's own file can be heard from (a link), "" when there is none */
    static void editSound(Window owner, TemplateContent.Sound sound, String templateFile, Runnable done) {
        String title = String.format(Locale.ROOT, I18n.t("Sound %d"), sound.number);
        Stage stage = stage(owner, title);
        VBox root = new VBox(14, label(title, "storage-dialog-title"),
                label(sound.isReplaced() ? sound.fileName : I18n.t("The template's sound"), "storage-row-name"));
        Label part = label("", "storage-meta");
        TrimRangeSlider slider = !sound.canTrim() ? null
                : new TrimRangeSlider(sound.length, sound.windowStart, Math.min(sound.windowEnd, sound.length), TemplateContent.MIN_WINDOW);
        final double[] now = {sound.windowStart, sound.windowEnd};
        final boolean[] moved = {false}, reopening = {false};
        Runnable refresh = () -> part.setText(String.format(Locale.ROOT, I18n.t("Plays %s \u2013 %s of %s"),
                time(now[0]), time(now[0] + Math.min(now[1] - now[0], sound.needed())), time(sound.length)));
        Player player = new Player(sound.isReplaced() ? new File(sound.path).toURI().toString() : templateFile);
        if (slider != null) {
            Runnable read = () -> {
                now[0] = slider.lowerProperty().get();
                now[1] = slider.upperProperty().get();
                moved[0] = true;
                player.stop();                                 // the part changed: Listen plays the new one
                refresh.run();
            };
            slider.lowerProperty().addListener((o, a, b) -> read.run());
            slider.upperProperty().addListener((o, a, b) -> read.run());
            root.getChildren().add(slider);
        }
        refresh.run();
        root.getChildren().addAll(part, label(String.format(Locale.ROOT, I18n.t("The template plays %s of this sound."), time(sound.needed())), "tpl-hint"));

        Button listen = AppUi.button(I18n.t("Listen"), null, false);
        listen.setDisable(player.link.isEmpty());
        player.onState = playing -> listen.setText(I18n.t(playing ? "Stop" : "Listen"));
        player.onFailed = () -> part.setText(I18n.t("This sound can't be played here."));
        listen.setOnAction(e -> {
            if (player.isPlaying()) player.stop();
            else player.play(now[0], now[0] + Math.min(now[1] - now[0], sound.needed()));
        });
        Button other = AppUi.button(I18n.t("Choose another sound\u2026"), null, false);
        root.getChildren().add(new HBox(10, listen, other));
        other.setOnAction(e -> {
            player.stop();
            FileChooser chooser = new FileChooser();
            chooser.setTitle(I18n.t("Choose another sound\u2026"));
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("Sound"), SOUND_FILES));
            File file = chooser.showOpenDialog(stage);
            if (file == null) return;
            other.setDisable(true);
            Thread t = new Thread(() -> {                       // reading a file's length runs ffmpeg
                double length = 0;
                try {
                    MediaHelper.MediaInfo m = MediaHelper.probeMediaInfo(file.getPath());
                    if (m.hasAudio) length = m.duration;
                } catch (RuntimeException ignored) { }
                final double seconds = length;
                Platform.runLater(() -> {
                    other.setDisable(false);
                    if (!stage.isShowing()) return;
                    if (seconds < TemplateContent.MIN_PIECE) {
                        part.setText(I18n.t("That file isn't a sound this device can read."));
                        return;
                    }
                    sound.replace(file.getPath(), file.getName(), seconds);
                    reopening[0] = true;
                    stage.close();
                    done.run();
                    editSound(owner, sound, templateFile, done); // choose the part that plays
                });
            }, "TemplateSoundRead");
            t.setDaemon(true);
            t.start();
        });

        root.getChildren().add(buttons(stage, () -> { sound.reset(); done.run(); }, () -> { if (moved[0]) sound.setWindow(now[0], now[1]); }));
        stage.setOnHidden(e -> {
            player.stop();
            if (!reopening[0]) Platform.runLater(() -> { askShort(owner, sound); done.run(); });
        });
        show(stage, root);
    }

    /** A sound shorter than the template needs: repeat it, silence after it, or keep the template's own. */
    private static void askShort(Window owner, TemplateContent.Sound sound) {
        if (!sound.needsAnswer()) return;
        ButtonType loop = new ButtonType(I18n.t("Repeat it"));
        ButtonType silence = new ButtonType(I18n.t("Silence after it"));
        ButtonType cancel = new ButtonType(I18n.t("Don't use it"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert a = new Alert(Alert.AlertType.NONE, String.format(Locale.ROOT, I18n.t("Your sound is %s and the template plays %s. What should happen for the rest?"),
                time(sound.window()), time(sound.needed())), loop, silence, cancel);
        a.setTitle(I18n.t("Use template"));
        a.setHeaderText(String.format(Locale.ROOT, I18n.t("Sound %d is shorter than the template needs"), sound.number));
        if (owner != null) a.initOwner(owner);
        ButtonType answer = a.showAndWait().orElse(cancel);
        if (answer == loop) sound.fix = TemplateContent.SoundFix.LOOP;
        else if (answer == silence) sound.fix = TemplateContent.SoundFix.SILENCE;
        else sound.reset();
    }

    /** Plays one part of a file or link. */
    private static final class Player {
        interface State { void changed(boolean playing); }

        final String link;
        State onState = p -> { };
        Runnable onFailed = () -> { };
        private MediaPlayer player;

        Player(String link) { this.link = link == null ? "" : link; }

        boolean isPlaying() { return player != null; }

        void play(double from, double to) {
            stop();
            try {
                MediaPlayer p = new MediaPlayer(new Media(link));
                player = p;
                p.setStartTime(Duration.seconds(from));
                p.setStopTime(Duration.seconds(Math.max(from + 0.1, to)));
                p.setOnEndOfMedia(() -> { if (player == p) stop(); });
                p.setOnError(() -> { if (player == p) { stop(); onFailed.run(); } });
                p.play();
                onState.changed(true);
            } catch (RuntimeException e) {
                stop();
                onFailed.run();
            }
        }

        void stop() {
            MediaPlayer p = player;
            player = null;
            if (p == null) return;
            p.dispose();
            onState.changed(false);
        }
    }
}
