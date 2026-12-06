package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.AudioFx;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The "Audio" tab of a video / audio clip's panel: gain, pan, separate left / right volume and fades (AudioFx). The sound mixer
 * reads the clip on every 20 ms chunk, so a slider is heard while it is dragged; each change is ONE undo step (from where the
 * drag began to where it ended). The clip's plain volume and its keyframes stay in the Properties tab.
 */
final class AudioSection {

    private final PropertyContext context;

    AudioSection(PropertyContext context) {
        this.context = context;
    }

    VBox build(Clip clip) {
        VBox box = new VBox(10);
        box.getChildren().add(row(clip, I18n.t("Gain (dB)"), -30, 30, 0.5, "%.1f",
                () -> clip.audioGainDb, v -> clip.audioGainDb = v));
        box.getChildren().add(row(clip, I18n.t("Pan (L -100 ... R 100)"), -100, 100, 1, "%.0f",
                () -> clip.audioPan * 100f, v -> clip.audioPan = v / 100f));
        box.getChildren().add(row(clip, I18n.t("Left volume (%)"), 0, 200, 1, "%.0f",
                () -> clip.audioVolumeL * 100f, v -> clip.audioVolumeL = v / 100f));
        box.getChildren().add(row(clip, I18n.t("Right volume (%)"), 0, 200, 1, "%.0f",
                () -> clip.audioVolumeR * 100f, v -> clip.audioVolumeR = v / 100f));
        double max = Math.max(0.1, clip.duration);
        box.getChildren().add(row(clip, I18n.t("Fade in (s)"), 0, max, 0.05, "%.2f",
                () -> clip.audioFadeIn, v -> clip.audioFadeIn = v));
        box.getChildren().add(row(clip, I18n.t("Fade out (s)"), 0, max, 0.05, "%.2f",
                () -> clip.audioFadeOut, v -> clip.audioFadeOut = v));

        box.getChildren().add(row(clip, I18n.t("Pitch (semitones)"), -12, 12, 0.5, "%.1f",
                () -> clip.audioPitchSemitones, v -> clip.audioPitchSemitones = v));
        javafx.scene.control.CheckBox adjust = new javafx.scene.control.CheckBox(I18n.t("Adjust pitch with speed"));
        adjust.setSelected(clip.audioAdjustPitch);
        adjust.setOnAction(e -> {
            final boolean now = adjust.isSelected(), old = clip.audioAdjustPitch;
            if (now == old) return;
            context.executePropertyChange("Change Adjust pitch", () -> {
                clip.audioAdjustPitch = now;
                context.saveProject();
            }, () -> {
                clip.audioAdjustPitch = old;
                context.saveProject();
                context.updatePropertiesPane();
            });
        });
        Label adjustNote = new Label(I18n.t("Off: speed does not change the pitch. On: faster is higher, slower is lower."));
        adjustNote.setWrapText(true);
        adjustNote.getStyleClass().add("text-muted");
        adjustNote.setStyle("-fx-font-size: 10px;");
        box.getChildren().addAll(adjust, adjustNote);

        Button reset = new Button(I18n.t("Reset audio effects"));
        reset.getStyleClass().add("import-media-button");
        reset.setMaxWidth(Double.MAX_VALUE);
        reset.setDisable(AudioFx.isDefault(clip) && clip.audioPitchSemitones == 0f);
        reset.setOnAction(e -> resetAll(clip));
        box.getChildren().add(reset);
        box.setPadding(new Insets(0, 0, 8, 0));
        return box;
    }

    /** One labelled slider + number field; {@code get} / {@code set} work in the units shown. */
    private VBox row(Clip clip, String title, double min, double max, double step, String format,
                     Supplier<Float> get, Consumer<Float> set) {
        Label label = new Label(title);
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");

        Slider slider = new Slider(min, max, clamp(get.get(), min, max));
        slider.setBlockIncrement(step);
        HBox.setHgrow(slider, Priority.ALWAYS);
        TextField field = new TextField(String.format(Locale.US, format, (double) get.get()));
        field.getStyleClass().add("editor-textfield");
        field.setPrefColumnCount(5);
        field.setMaxWidth(70);

        final float[] before = {get.get()};
        slider.setOnMousePressed(e -> before[0] = get.get());
        slider.valueProperty().addListener((o, was, now) -> {
            double v = snap(now.doubleValue(), step);
            if (slider.isValueChanging() || slider.isPressed()) {
                set.accept((float) v);                       // heard while dragging; the undo step is added on release
                field.setText(String.format(Locale.US, format, v));
            }
        });
        slider.setOnMouseReleased(e -> commit(clip, title, before[0], (float) snap(slider.getValue(), step), set));
        slider.setOnKeyReleased(e -> commit(clip, title, before[0], (float) snap(slider.getValue(), step), set));

        Runnable fromField = () -> {
            try {
                float v = (float) clamp(Float.parseFloat(field.getText().trim().replace(',', '.')), min, max);
                float old = get.get();
                if (v != old) commit(clip, title, old, v, set);
                slider.setValue(v);
                field.setText(String.format(Locale.US, format, (double) v));
            } catch (NumberFormatException ex) {
                field.setText(String.format(Locale.US, format, (double) get.get()));
            }
        };
        field.setOnAction(e -> fromField.run());
        field.focusedProperty().addListener((o, was, focused) -> { if (!focused) fromField.run(); });

        HBox line = new HBox(8, slider, field);
        line.setAlignment(Pos.CENTER_LEFT);
        return new VBox(4, label, line);
    }

    private void commit(Clip clip, String name, float old, float value, Consumer<Float> set) {
        if (value == old) return;
        context.executePropertyChange("Change " + name, () -> {
            set.accept(value);
            context.saveProject();
        }, () -> {
            set.accept(old);
            context.saveProject();
            context.updatePropertiesPane();
        });
    }

    private void resetAll(Clip clip) {
        final float g = clip.audioGainDb, p = clip.audioPan, l = clip.audioVolumeL, r = clip.audioVolumeR,
                fi = clip.audioFadeIn, fo = clip.audioFadeOut, pitch = clip.audioPitchSemitones;
        context.executePropertyChange("Reset audio effects", () -> {
            clip.audioGainDb = 0f; clip.audioPan = 0f; clip.audioVolumeL = 1f; clip.audioVolumeR = 1f;
            clip.audioFadeIn = 0f; clip.audioFadeOut = 0f; clip.audioPitchSemitones = 0f;
            context.saveProject();
            context.updatePropertiesPane();
        }, () -> {
            clip.audioGainDb = g; clip.audioPan = p; clip.audioVolumeL = l; clip.audioVolumeR = r;
            clip.audioFadeIn = fi; clip.audioFadeOut = fo; clip.audioPitchSemitones = pitch;
            context.saveProject();
            context.updatePropertiesPane();
        });
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    private static double snap(double v, double step) { return step > 0 ? Math.round(v / step) * step : v; }

    @SuppressWarnings("unused")
    private static Region spacer() { return new Region(); }
}
