package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.AudioDenoise;
import com.vanvatcorporation.doubleclips.data.editing.VoiceCleanup;
import com.vanvatcorporation.doubleclips.data.editing.AudioFx;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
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
        AudioFx.migrate(clip);
        VBox box = new VBox(10);
        box.getChildren().add(keyedRow(clip, ValueType.AudioGain, I18n.t("Gain (dB)"), -30, 30, 0.5, "%.1f", 1.0, false));
        box.getChildren().add(keyedRow(clip, ValueType.AudioPan, I18n.t("Pan (L -100 ... R 100)"), -100, 100, 1, "%.0f", 100.0, false));
        box.getChildren().add(keyedRow(clip, ValueType.AudioLeft, I18n.t("Left volume (%)"), 0, 200, 1, "%.0f", 100.0, false));
        box.getChildren().add(keyedRow(clip, ValueType.AudioRight, I18n.t("Right volume (%)"), 0, 200, 1, "%.0f", 100.0, false));
        double max = Math.max(0.1, clip.duration);
        box.getChildren().add(row(clip, I18n.t("Fade in (s)"), 0, max, 0.05, "%.2f",
                () -> clip.audioFadeIn, v -> clip.audioFadeIn = v));
        box.getChildren().add(row(clip, I18n.t("Fade out (s)"), 0, max, 0.05, "%.2f",
                () -> clip.audioFadeOut, v -> clip.audioFadeOut = v));

        box.getChildren().add(keyedRow(clip, ValueType.AudioPitch, I18n.t("Pitch (semitones)"), -12, 12, 0.5, "%.1f", 1.0, true));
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

        box.getChildren().add(normalizeBlock(clip));
        if (clip.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.AUDIO) box.getChildren().add(voiceCleanupBlock(clip));
        box.getChildren().add(denoiseBlock(clip));
        box.getChildren().add(duckBlock(clip));

        Button reset = new Button(I18n.t("Reset audio effects"));
        reset.getStyleClass().add("import-media-button");
        reset.setMaxWidth(Double.MAX_VALUE);
        reset.setDisable(AudioFx.isDefault(clip) && clip.videoProperties.valueAudioPitch == 0f && !AudioFx.isKeyed(clip, ValueType.AudioPitch)
                && !clip.audioNormalize && !clip.audioDuck && !clip.audioDenoise);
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
        final KeyframesSnapshot keysBefore = KeyframesSnapshot.of(clip);
        final float fi = clip.audioFadeIn, fo = clip.audioFadeOut;
        // Normalize, ducking and noise reduction go back to off too (their amounts to the defaults)
        final boolean norm = clip.audioNormalize, duck = clip.audioDuck, denoise = clip.audioDenoise;
        final float normDb = clip.audioNormalizeDb, duckDb = clip.audioDuckDb, denoiseDb = clip.audioDenoiseDb;
        context.executePropertyChange("Reset audio effects", () -> {
            for (ValueType t : AUDIO_TYPES) {
                for (Keyframe k : new java.util.ArrayList<>(clip.keyframes.keyframes)) {
                    if (!k.holds(t)) continue;
                    k.setHolds(t, false);
                    if (k.holdsNothing()) clip.keyframes.keyframes.remove(k);
                }
            }
            clip.videoProperties.valueAudioGain = 0f; clip.videoProperties.valueAudioPan = 0f;
            clip.videoProperties.valueAudioLeft = 1f; clip.videoProperties.valueAudioRight = 1f;
            clip.videoProperties.valueAudioPitch = 0f;
            clip.audioFadeIn = 0f; clip.audioFadeOut = 0f;
            clip.audioNormalize = false; clip.audioNormalizeDb = 0f;
            clip.audioDuck = false; clip.audioDuckDb = -12f;
            clip.audioDenoise = false; clip.audioDenoiseDb = AudioDenoise.DEFAULT_DB;
            context.saveProject();
            context.updatePropertiesPane();
            context.refreshTimelineUI();     // the preview mix: ducking zones and the plain (not denoised) sound
        }, () -> {
            keysBefore.restore(clip);
            clip.audioFadeIn = fi; clip.audioFadeOut = fo;
            clip.audioNormalize = norm; clip.audioNormalizeDb = normDb;
            clip.audioDuck = duck; clip.audioDuckDb = duckDb;
            clip.audioDenoise = denoise; clip.audioDenoiseDb = denoiseDb;
            context.saveProject();
            context.updatePropertiesPane();
            context.refreshTimelineUI();
        });
    }

    // ---- normalize and ducking ----------------------------------------------------------------------

    /** Peak normalize: ticking it measures the clip's loudest sample (off the UI thread) and keeps the gain that brings it to -2 dBFS. */
    private VBox normalizeBlock(Clip clip) {
        javafx.scene.control.CheckBox box = new javafx.scene.control.CheckBox(I18n.t("Normalize (peak)"));
        box.setSelected(clip.audioNormalize);
        Label info = new Label(clip.audioNormalize ? String.format(Locale.US, "%+.1f dB", clip.audioNormalizeDb) : "");
        info.getStyleClass().add("text-muted");
        info.setStyle("-fx-font-size: 10px;");
        box.setOnAction(e -> {
            final boolean on = box.isSelected();
            final boolean oldOn = clip.audioNormalize;
            final float oldDb = clip.audioNormalizeDb;
            if (on == oldOn) return;
            if (!on) { applyNormalize(clip, false, oldDb, oldOn, oldDb); return; }
            info.setText(I18n.t("Measuring..."));
            final double from = clip.startClipTrim;
            final double seconds = clip.timeMap().sourceOffset(clip.duration);
            final java.io.File wav = new java.io.File(clip.getAbsolutePreviewPath(context.getProject(), ".wav"));
            Thread t = new Thread(() -> {
                final float db = com.vanvatcorporation.doubleclips.data.editing.AudioNormalize.measureGainDb(wav, from, seconds);
                javafx.application.Platform.runLater(() -> {
                    if (Float.isNaN(db)) {
                        box.setSelected(false);
                        info.setText(I18n.t("Nothing to measure (no preview sound or silence)."));
                        return;
                    }
                    applyNormalize(clip, true, db, oldOn, oldDb);
                });
            }, "normalize-measure");
            t.setDaemon(true);
            t.start();
        });
        VBox v = new VBox(2, box, info);
        return v;
    }

    private void applyNormalize(Clip clip, boolean on, float db, boolean oldOn, float oldDb) {
        context.executePropertyChange("Change Normalize", () -> {
            clip.audioNormalize = on;
            clip.audioNormalizeDb = on ? db : 0f;
            context.saveProject();
            context.updatePropertiesPane();
        }, () -> {
            clip.audioNormalize = oldOn;
            clip.audioNormalizeDb = oldDb;
            context.saveProject();
            context.updatePropertiesPane();
        });
    }

    /**
     * Voice clean-up (VoiceCleanup): Off / Echo reduction / Enhance voice, one undo step. Non-destructive: a cleaned copy is
     * made in the background and played (preview and export) while it is on; Off plays the original again.
     */
    private VBox voiceCleanupBlock(Clip clip) {
        Label title = new Label(I18n.t("Voice clean-up"));
        title.getStyleClass().add("text-muted");
        title.setStyle("-fx-font-size: 11px;");
        javafx.scene.control.ToggleGroup group = new javafx.scene.control.ToggleGroup();
        String[][] options = {{null, "Off"}, {VoiceCleanup.ECHO, "Echo reduction"}, {VoiceCleanup.ENHANCE, "Enhance voice"}};
        HBox buttons = new HBox(4);
        String current = VoiceCleanup.mode(clip);
        for (String[] o : options) {
            javafx.scene.control.ToggleButton b = new javafx.scene.control.ToggleButton(I18n.t(o[1]));
            b.setToggleGroup(group);
            b.setSelected(java.util.Objects.equals(o[0], current));
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
            final String value = o[0];
            b.setOnAction(e -> {
                final String old = clip.voiceCleanup;
                if (java.util.Objects.equals(old, value)) { b.setSelected(true); return; }
                context.executePropertyChange("Change Voice Clean-up", () -> {
                    clip.voiceCleanup = value;
                    afterDenoiseChange(clip);
                }, () -> {
                    clip.voiceCleanup = old;
                    afterDenoiseChange(clip);
                });
            });
            buttons.getChildren().add(b);
        }
        String state = current == null ? "Removes the project's sound picked up while recording a voiceover, or background noise; Enhance voice does it more strongly and evens out the level."
                : VoiceCleanup.readyCopy(clip, context.getProject()) != null ? "The cleaned copy plays in the preview and the export. Off plays the original again."
                : "Cleaning in the background - the original plays until it is ready.";
        Label note = new Label(I18n.t(state));
        note.setWrapText(true);
        note.getStyleClass().add("text-muted");
        note.setStyle("-fx-font-size: 10px;");
        VBox v = new VBox(4, title, buttons, note);
        if (current != null && VoiceCleanup.readyCopy(clip, context.getProject()) == null) {
            VoiceCleanup.ensure(clip, context.getProject(), () -> javafx.application.Platform.runLater(() -> {
                context.refreshTimelineUI();
                context.updatePropertiesPane();
            }));
        }
        return v;
    }

    /** Noise reduction: a switch and its strength (AudioDenoise); the preview plays a denoised copy made in the background. */
    private VBox denoiseBlock(Clip clip) {
        javafx.scene.control.CheckBox box = new javafx.scene.control.CheckBox(I18n.t("Noise reduction"));
        box.setSelected(clip.audioDenoise);
        box.setDisable(VoiceCleanup.active(clip) && !clip.audioDenoise);   // the clean-up already removes the noise
        box.setOnAction(e -> {
            final boolean now = box.isSelected(), old = clip.audioDenoise;
            if (now == old) return;
            context.executePropertyChange("Change Noise Reduction", () -> {
                clip.audioDenoise = now;
                afterDenoiseChange(clip);
            }, () -> {
                clip.audioDenoise = old;
                afterDenoiseChange(clip);
            });
        });
        VBox v = new VBox(4, box);
        if (clip.audioDenoise) {
            v.getChildren().add(row(clip, I18n.t("Reduction (dB)"), AudioDenoise.MIN_DB, AudioDenoise.MAX_DB, 1, "%.0f",
                    () -> clip.audioDenoiseDb, val -> { clip.audioDenoiseDb = val; AudioDenoise.ensure(clip, context.getProject(), () -> javafx.application.Platform.runLater(context::refreshTimelineUI)); }));
            Label note = new Label(I18n.t("The preview plays a cleaned copy, made in the background; the export applies the same filter."));
            note.setWrapText(true);
            note.getStyleClass().add("text-muted");
            note.setStyle("-fx-font-size: 10px;");
            v.getChildren().add(note);
        }
        return v;
    }

    private void afterDenoiseChange(Clip clip) {
        context.saveProject();
        context.updatePropertiesPane();
        context.refreshTimelineUI();     // rebuilds the preview mix (and makes the denoised copy when it is missing)
    }

    /** "Duck other audio": this clip lowers every other clip while it plays, by the depth below (AudioDuck). */
    private VBox duckBlock(Clip clip) {
        javafx.scene.control.CheckBox box = new javafx.scene.control.CheckBox(I18n.t("Duck other audio while this plays"));
        box.setSelected(clip.audioDuck);
        box.setOnAction(e -> {
            final boolean now = box.isSelected(), old = clip.audioDuck;
            if (now == old) return;
            context.executePropertyChange("Change Ducking", () -> {
                clip.audioDuck = now;
                context.saveProject();
                context.updatePropertiesPane();
            }, () -> {
                clip.audioDuck = old;
                context.saveProject();
                context.updatePropertiesPane();
            });
        });
        VBox v = new VBox(4, box);
        if (clip.audioDuck) {
            v.getChildren().add(row(clip, I18n.t("Duck depth (dB)"), -30, 0, 0.5, "%.1f",
                    () -> clip.audioDuckDb, val -> clip.audioDuckDb = val));
        }
        return v;
    }

    private static final ValueType[] AUDIO_TYPES = {ValueType.AudioGain, ValueType.AudioPan, ValueType.AudioLeft, ValueType.AudioRight, ValueType.AudioPitch};

    // ---- keyframed rows --------------------------------------------------------------------------

    private float shownTime() {
        return context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
    }

    private static boolean playheadInside(Clip clip, float time) {
        return time >= clip.startTime - 0.001f && time <= clip.startTime + clip.duration + 0.001f;
    }

    /** What the row shows: the property at the playhead (through its keys when keyed), in the units shown ({@code scale} x the stored value). */
    private static float shown(Clip clip, ValueType type, float time, double scale) {
        float raw;
        if (type == ValueType.AudioPitch) raw = AudioFx.isKeyed(clip, type) ? AudioFx.valueAt(clip, type, time) : clip.videoProperties.valueAudioPitch;
        else raw = AudioFx.valueAt(clip, type, time);
        return (float) (raw * scale);
    }

    /** Writes the value into the clip live: through the key at the playhead (adding one) when keyed, else the plain value. */
    private void apply(Clip clip, ValueType type, float raw) {
        if (AudioFx.isKeyed(clip, type)) {
            float time = context.getCurrentTime();
            if (!playheadInside(clip, time)) return;
            clip.keyframes.setKey(clip, time, type, raw, context.getVideoSettings().frameRate);
        } else {
            clip.videoProperties.setValue(raw, type);
        }
    }

    private VBox keyedRow(Clip clip, ValueType type, String title, double min, double max, double step, String format,
                          double scale, boolean experimental) {
        Label label = new Label(experimental ? title + " " + I18n.t("(Experimental)") : title);
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");

        Slider slider = new Slider(min, max, clamp(shown(clip, type, shownTime(), scale), min, max));
        slider.setBlockIncrement(step);
        HBox.setHgrow(slider, Priority.ALWAYS);
        TextField field = new TextField(String.format(Locale.US, format, (double) shown(clip, type, shownTime(), scale)));
        field.getStyleClass().add("editor-textfield");
        field.setPrefColumnCount(5);
        field.setMaxWidth(70);

        Button keyButton = new Button();
        keyButton.getStyleClass().add("tool-button");
        keyButton.setPadding(new Insets(4));
        KeyDiamond diamond = new KeyDiamond();
        diamond.setState(stateAt(clip, type, shownTime()));
        keyButton.setGraphic(diamond);
        keyButton.setDisable(!playheadInside(clip, context.getCurrentTime()));

        Label note = new Label();
        note.setWrapText(true);
        note.getStyleClass().add("text-muted");
        note.setStyle("-fx-font-size: 10px;");
        Runnable refreshNote = () -> {
            boolean one = experimental && clip.keyframes.holderCount(type) == 1;
            note.setText(one ? I18n.t("One keyframe is just a value. Add a second keyframe to make a pitch curve.") : "");
            note.setManaged(one);
            note.setVisible(one);
        };
        refreshNote.run();

        final KeyframesSnapshot[] before = {null};
        slider.setOnMousePressed(e -> before[0] = KeyframesSnapshot.of(clip));
        slider.valueProperty().addListener((o, was, now) -> {
            if (slider.isValueChanging() || slider.isPressed()) {
                if (before[0] == null) before[0] = KeyframesSnapshot.of(clip);
                double v = snap(now.doubleValue(), step);
                apply(clip, type, (float) (v / scale));
                field.setText(String.format(Locale.US, format, v));
            }
        });
        Runnable finishDrag = () -> {
            if (before[0] == null) return;
            commitSnapshot(clip, title, before[0]);
            before[0] = null;
        };
        slider.setOnMouseReleased(e -> finishDrag.run());
        slider.setOnKeyReleased(e -> finishDrag.run());

        Runnable fromField = () -> {
            try {
                float v = (float) clamp(Float.parseFloat(field.getText().trim().replace(',', '.')), min, max);
                float old = shown(clip, type, shownTime(), scale);
                if (Math.abs(v - old) > 1e-4f) {
                    KeyframesSnapshot snap = KeyframesSnapshot.of(clip);
                    apply(clip, type, (float) (v / scale));
                    commitSnapshot(clip, title, snap);
                }
                slider.setValue(v);
                field.setText(String.format(Locale.US, format, (double) v));
            } catch (NumberFormatException ex) {
                field.setText(String.format(Locale.US, format, (double) shown(clip, type, shownTime(), scale)));
            }
        };
        field.setOnAction(e -> fromField.run());
        field.focusedProperty().addListener((o, was, focused) -> { if (!focused) fromField.run(); });

        keyButton.setOnAction(e -> {
            if (experimental && !AudioFx.isKeyed(clip, type) && !confirmExperimental()) return;
            toggleKey(clip, type, title);
            refreshNote.run();
        });

        // Follows the playhead: the value there and the diamond's state.
        context.addPropertyUpdater(() -> {
            float time = shownTime();
            if (!field.isFocused() && !slider.isPressed()) {
                float v = shown(clip, type, time, scale);
                field.setText(String.format(Locale.US, format, (double) v));
                slider.setValue(clamp(v, min, max));
            }
            diamond.setState(stateAt(clip, type, time));
            keyButton.setDisable(!playheadInside(clip, context.getCurrentTime()));
        });

        HBox line = new HBox(8, slider, field, keyButton);
        line.setAlignment(Pos.CENTER_LEFT);
        VBox box = new VBox(4, label, line, note);
        return box;
    }

    private static KeyState stateAt(Clip clip, ValueType type, float time) {
        if (!AudioFx.isKeyed(clip, type)) return KeyState.NONE;
        return clip.keyframes.stateAt(clip, time, type);
    }

    /** One undo step from the snapshot taken before the edit to what the clip is now. */
    private void commitSnapshot(Clip clip, String name, KeyframesSnapshot before) {
        final KeyframesSnapshot after = KeyframesSnapshot.of(clip);
        context.executePropertyChange("Change " + name, () -> {
            after.restore(clip);
            context.saveProject();
            context.refreshTimelineUI();
        }, () -> {
            before.restore(clip);
            context.saveProject();
            context.refreshTimelineUI();
            context.updatePropertiesPane();
        });
    }

    /** The diamond: key the property at the playhead (from its plain value), or take the key there off. */
    private void toggleKey(Clip clip, ValueType type, String name) {
        final float time = context.getCurrentTime();
        if (!playheadInside(clip, time)) return;
        final int fps = context.getVideoSettings().frameRate;
        final KeyframesSnapshot before = KeyframesSnapshot.of(clip);
        if (AudioFx.isKeyed(clip, type) && clip.keyframes.getKeyframeAtTime(clip, time, type) != null) {
            clip.keyframes.removeKey(clip, time, type);
        } else {
            float v = shown(clip, type, time, 1.0);
            clip.keyframes.setKey(clip, time, type, v, fps);
        }
        commitSnapshot(clip, "Keyframe " + name, before);
        context.updatePropertiesPane();
    }

    private boolean confirmExperimental() {
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION);
        alert.setTitle(I18n.t("Pitch keyframes (Experimental)"));
        alert.setHeaderText(I18n.t("Keyframing the pitch is experimental"));
        alert.setContentText(I18n.t("With two or more pitch keyframes the pitch follows a curve. The preview and the export may sound slightly different, and fast changes can make the sound a little rough. With a single keyframe the pitch stays one value. Continue?"));
        return alert.showAndWait().filter(b -> b == javafx.scene.control.ButtonType.OK).isPresent();
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    private static double snap(double v, double step) { return step > 0 ? Math.round(v / step) * step : v; }

    @SuppressWarnings("unused")
    private static Region spacer() { return new Region(); }
}
