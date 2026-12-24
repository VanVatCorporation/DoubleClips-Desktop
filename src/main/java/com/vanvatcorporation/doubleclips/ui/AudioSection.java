package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.StyleSearch;
import com.vanvatcorporation.doubleclips.VoiceFilter;
import com.vanvatcorporation.doubleclips.data.editing.AudioDenoise;
import com.vanvatcorporation.doubleclips.data.editing.VoiceCleanup;
import com.vanvatcorporation.doubleclips.data.editing.AudioFx;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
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
    private final ClipPeers peers;

    AudioSection(PropertyContext context) {
        this.context = context;
        this.peers = new ClipPeers(context, AudioSection::supports);
    }

    static boolean supports(Clip clip) { return clip.type == ClipType.AUDIO || clip.type == ClipType.VIDEO && clip.isClipHasAudio(); }

    /** A plain on / off change of one clip, as one undo step ({@code after} runs each time it was set). */
    private void setFlag(Clip clip, String name, boolean now, java.util.function.Predicate<Clip> get, java.util.function.BiConsumer<Clip, Boolean> set, Consumer<Clip> after) {
        if (get.test(clip) == now) return;
        context.executePropertyChange(name, () -> {
            set.accept(clip, now);
            after.accept(clip);
        }, () -> {
            set.accept(clip, !now);
            after.accept(clip);
        });
    }

    private void savedAndShown(Clip clip) {
        context.saveProject();
        context.updatePropertiesPane();
    }

    VBox build(Clip clip) {
        for (Clip c : peers.of(clip)) AudioFx.migrate(c);
        VBox box = new VBox(10);
        box.getChildren().add(voiceFilterBlock(clip));
        box.getChildren().add(keyedRow(clip, ValueType.AudioGain, I18n.t("Gain (dB)"), -30, 30, 0.5, "%.1f", 1.0, false));
        box.getChildren().add(keyedRow(clip, ValueType.AudioPan, I18n.t("Pan (L -100 ... R 100)"), -100, 100, 1, "%.0f", 100.0, false));
        box.getChildren().add(keyedRow(clip, ValueType.AudioLeft, I18n.t("Left volume (%)"), 0, 200, 1, "%.0f", 100.0, false));
        box.getChildren().add(keyedRow(clip, ValueType.AudioRight, I18n.t("Right volume (%)"), 0, 200, 1, "%.0f", 100.0, false));
        double longest = 0.1;
        for (Clip c : peers.of(clip)) longest = Math.max(longest, c.duration);
        final double max = longest;
        box.getChildren().add(row(clip, I18n.t("Fade in (s)"), 0, max, 0.05, "%.2f",
                c -> c.audioFadeIn, (c, v) -> c.audioFadeIn = v));
        box.getChildren().add(row(clip, I18n.t("Fade out (s)"), 0, max, 0.05, "%.2f",
                c -> c.audioFadeOut, (c, v) -> c.audioFadeOut = v));

        box.getChildren().add(keyedRow(clip, ValueType.AudioPitch, I18n.t("Pitch (semitones)"), -12, 12, 0.5, "%.1f", 1.0, true));
        javafx.scene.control.CheckBox adjust = new javafx.scene.control.CheckBox(I18n.t("Adjust pitch with speed"));
        ClipPeers.show(adjust, peers.mixed(clip, c -> c.audioAdjustPitch), clip.audioAdjustPitch);
        adjust.setOnAction(e -> {
            final boolean now = adjust.isSelected();
            peers.each(clip, c -> setFlag(c, "Change Adjust pitch", now, x -> x.audioAdjustPitch, (x, v) -> x.audioAdjustPitch = v, this::savedAndShown));
        });
        Label adjustNote = new Label(I18n.t("Off: speed does not change the pitch. On: faster is higher, slower is lower."));
        adjustNote.setWrapText(true);
        adjustNote.getStyleClass().add("text-muted");
        adjustNote.setStyle("-fx-font-size: 10px;");
        box.getChildren().addAll(adjust, adjustNote);

        box.getChildren().add(normalizeBlock(clip));
        for (Clip c : peers.of(clip)) if (c.type == ClipType.AUDIO) { box.getChildren().add(voiceCleanupBlock(c)); break; }
        box.getChildren().add(denoiseBlock(clip));
        box.getChildren().add(duckBlock(clip));

        Button reset = new Button(I18n.t("Reset audio effects"));
        reset.getStyleClass().add("import-media-button");
        reset.setMaxWidth(Double.MAX_VALUE);
        reset.setDisable(peers.of(clip).stream().allMatch(AudioSection::untouched));
        reset.setOnAction(e -> peers.each(clip, c -> { if (!untouched(c)) resetAll(c); }));
        box.getChildren().add(reset);
        box.setPadding(new Insets(0, 0, 8, 0));
        return box;
    }

    private static boolean untouched(Clip clip) {
        return AudioFx.isDefault(clip) && clip.videoProperties.valueAudioPitch == 0f && !AudioFx.isKeyed(clip, ValueType.AudioPitch)
                && !clip.audioNormalize && !clip.audioDuck && !clip.audioDenoise && clip.voiceFilter == null;
    }

    /** One labelled slider + number field; {@code get} (null: this clip doesn't take part) / {@code set} work in the units shown. */
    private VBox row(Clip clip, String title, double min, double max, double step, String format,
                     java.util.function.Function<Clip, Float> get, java.util.function.BiConsumer<Clip, Float> set) {
        final Supplier<String> shown = () -> peers.text(clip, c -> get.apply(c) == null ? null : String.format(Locale.US, format, (double) get.apply(c)));
        Label label = new Label(title);
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");

        TextField field = new TextField(shown.get());
        Slider slider = new Slider(min, max, clamp(get.apply(clip), min, max));
        slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(field.getText()), slider.getValue()));
        slider.setBlockIncrement(step);
        HBox.setHgrow(slider, Priority.ALWAYS);
        field.getStyleClass().add("editor-textfield");
        field.setPrefColumnCount(5);
        field.setMaxWidth(70);

        final java.util.Map<Clip, Float> before = new java.util.LinkedHashMap<>();
        Runnable remember = () -> {
            before.clear();
            for (Clip c : peers.of(clip)) if (get.apply(c) != null) before.put(c, get.apply(c));
        };
        remember.run();
        final boolean[] moved = {false};
        slider.setOnMousePressed(e -> { moved[0] = false; remember.run(); });
        slider.valueProperty().addListener((o, was, now) -> {
            double v = snap(now.doubleValue(), step);
            moved[0] = true;
            if (slider.isValueChanging() || slider.isPressed()) {
                before.keySet().forEach(c -> set.accept(c, (float) v));                       // heard while dragging; the undo step is added on release
                field.setText(String.format(Locale.US, format, v));
            }
        });
        Runnable release = () -> {
            if (!moved[0]) return;
            moved[0] = false;
            float v = (float) snap(slider.getValue(), step);
            peers.each(clip, c -> { if (before.containsKey(c)) commit(c, title, before.get(c), v, set); });
            remember.run();
        };
        slider.setOnMouseReleased(e -> release.run());
        slider.setOnKeyReleased(e -> release.run());

        Runnable fromField = () -> {
            try {
                float v = (float) clamp(Float.parseFloat(field.getText().trim().replace(',', '.')), min, max);
                peers.each(clip, c -> { if (get.apply(c) != null) commit(c, title, get.apply(c), v, set); });
                slider.setValue(v);
                moved[0] = false;
                field.setText(String.format(Locale.US, format, (double) v));
            } catch (NumberFormatException ex) {
                field.setText(shown.get());
            }
        };
        field.setOnAction(e -> fromField.run());
        field.focusedProperty().addListener((o, was, focused) -> { if (!focused) fromField.run(); });

        HBox line = new HBox(8, slider, field);
        line.setAlignment(Pos.CENTER_LEFT);
        return new VBox(4, label, line);
    }

    private void commit(Clip clip, String name, float old, float value, java.util.function.BiConsumer<Clip, Float> set) {
        if (value == old) return;
        context.executePropertyChange("Change " + name, () -> {
            set.accept(clip, value);
            context.saveProject();
        }, () -> {
            set.accept(clip, old);
            context.saveProject();
            context.updatePropertiesPane();
        });
    }

    private void resetAll(Clip clip) {
        final KeyframesSnapshot keysBefore = KeyframesSnapshot.of(clip);
        final float fi = clip.audioFadeIn, fo = clip.audioFadeOut;
        // Normalize, ducking and noise reduction go back to off too (their amounts to the defaults)
        final String voice = clip.voiceFilter;
        final float voiceAmount = clip.voiceFilterAmount;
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
            clip.voiceFilter = null; clip.voiceFilterAmount = 1f;
            clip.audioDenoise = false; clip.audioDenoiseDb = AudioDenoise.DEFAULT_DB;
            context.saveProject();
            context.updatePropertiesPane();
            context.refreshTimelineUI();     // the preview mix: ducking zones and the plain (not denoised) sound
        }, () -> {
            keysBefore.restore(clip);
            clip.audioFadeIn = fi; clip.audioFadeOut = fo;
            clip.audioNormalize = norm; clip.audioNormalizeDb = normDb;
            clip.audioDuck = duck; clip.audioDuckDb = duckDb;
            clip.voiceFilter = voice; clip.voiceFilterAmount = voiceAmount;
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
        ClipPeers.show(box, peers.mixed(clip, c -> c.audioNormalize), clip.audioNormalize);
        Label info = new Label(peers.text(clip, c -> c.audioNormalize ? String.format(Locale.US, "%+.1f dB", c.audioNormalizeDb) : ""));
        info.getStyleClass().add("text-muted");
        info.setStyle("-fx-font-size: 10px;");
        box.setOnAction(e -> {
            final boolean on = box.isSelected();
            final java.util.List<Clip> todo = new java.util.ArrayList<>();
            for (Clip c : peers.of(clip)) if (c.audioNormalize != on) todo.add(c);
            if (todo.isEmpty()) return;
            if (!on) {
                context.asOneStep(() -> todo.forEach(c -> applyNormalize(c, false, 0f, true, c.audioNormalizeDb)));
                return;
            }
            info.setText(I18n.t("Measuring..."));
            final int n = todo.size();
            final double[] from = new double[n], seconds = new double[n];
            final java.io.File[] wav = new java.io.File[n];
            for (int i = 0; i < n; i++) {
                Clip c = todo.get(i);
                from[i] = c.startClipTrim;
                seconds[i] = c.timeMap().sourceOffset(c.duration);
                wav[i] = new java.io.File(c.getAbsolutePreviewPath(context.getProject(), ".wav"));
            }
            Thread t = new Thread(() -> {
                final float[] db = new float[n];   // every clip has its own loudest sample, so its own gain
                for (int i = 0; i < n; i++) db[i] = com.vanvatcorporation.doubleclips.data.editing.AudioNormalize.measureGainDb(wav[i], from[i], seconds[i]);
                javafx.application.Platform.runLater(() -> {
                    boolean any = false;
                    for (float d : db) any |= !Float.isNaN(d);
                    if (!any) {
                        box.setSelected(false);
                        info.setText(I18n.t("Nothing to measure (no preview sound or silence)."));
                        return;
                    }
                    context.asOneStep(() -> {
                        for (int i = 0; i < n; i++) if (!Float.isNaN(db[i])) applyNormalize(todo.get(i), true, db[i], false, todo.get(i).audioNormalizeDb);
                    });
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

    private static final String[][] VOICE_GROUPS = {{"clean", "Everyday"}, {"device", "Devices"}, {"place", "Places"}, {"character", "Characters"}};
    /** Whether the list of voice filters is open, and what is typed in its search: kept while the panel is rebuilt by a pick. */
    private static boolean voicesOpen;
    private static String voiceSearch = "";

    /** The voice filters (VoiceFilter): a button with the one in use, which opens the list below it (it stays open, so filters can be tried while the clip plays). */
    private VBox voiceFilterBlock(Clip clip) {
        Label title = new Label(I18n.t("Voice filter"));
        title.getStyleClass().add("text-muted");
        title.setStyle("-fx-font-size: 11px;");
        final boolean differ = peers.mixed(clip, c -> String.valueOf(c.voiceFilter));
        final VoiceFilter now = VoiceFilter.find(clip.voiceFilter);
        javafx.scene.control.ToggleButton open = new javafx.scene.control.ToggleButton(differ ? "-" : now == null ? I18n.t("None") : I18n.t(now.name));
        open.setMaxWidth(Double.MAX_VALUE);
        open.setSelected(voicesOpen);
        VBox list = new VBox(6);
        list.setVisible(voicesOpen);
        list.setManaged(voicesOpen);
        open.setOnAction(e -> {
            voicesOpen = open.isSelected();
            list.setVisible(voicesOpen);
            list.setManaged(voicesOpen);
        });
        javafx.scene.control.TextField search = new javafx.scene.control.TextField(voiceSearch);
        search.setPromptText(I18n.t("Search"));
        VBox found = new VBox(6);
        Runnable fill = () -> {
            found.getChildren().clear();
            if (voiceSearch.isBlank()) found.getChildren().add(new javafx.scene.layout.FlowPane(4, 4, voiceButton(clip, null, I18n.t("None"), !differ && now == null)));
            for (String[] group : VOICE_GROUPS) {
                javafx.scene.layout.FlowPane row = new javafx.scene.layout.FlowPane(4, 4);
                for (VoiceFilter f : VoiceFilter.ALL) {
                    if (f.group.equals(group[0]) && StyleSearch.matches(voiceSearch, f.name, I18n.t(f.name), I18n.t(group[1])))
                        row.getChildren().add(voiceButton(clip, f.id, I18n.t(f.name), !differ && f == now));
                }
                if (row.getChildren().isEmpty()) continue;
                Label name = new Label(I18n.t(group[1]));
                name.getStyleClass().add("text-muted");
                name.setStyle("-fx-font-size: 10px;");
                found.getChildren().addAll(name, row);
            }
            if (found.getChildren().isEmpty()) found.getChildren().add(new Label(I18n.t("Nothing found")));
        };
        search.textProperty().addListener((o, was, text) -> { voiceSearch = text == null ? "" : text; fill.run(); });
        fill.run();
        list.getChildren().addAll(search, found);
        VBox v = new VBox(4, title, open, list);
        if (now != null) v.getChildren().add(row(clip, I18n.t("Strength (%)"), 0, 100, 1, "%.0f",
                c -> c.voiceFilter == null ? null : c.voiceFilterAmount * 100f, (c, val) -> { if (c.voiceFilter != null) c.voiceFilterAmount = val / 100f; }));
        return v;
    }

    private javafx.scene.control.ToggleButton voiceButton(Clip clip, String id, String name, boolean on) {
        javafx.scene.control.ToggleButton b = new javafx.scene.control.ToggleButton(name);
        b.setSelected(on);
        b.setStyle("-fx-font-size: 11px;");
        b.setOnAction(e -> {
            b.setSelected(true);
            peers.each(clip, c -> {
                final String old = c.voiceFilter;
                if (java.util.Objects.equals(old, id)) return;
                context.executePropertyChange("Change Voice Filter", () -> {
                    c.voiceFilter = id;
                    savedAndShown(c);
                }, () -> {
                    c.voiceFilter = old;
                    savedAndShown(c);
                });
            });
        });
        return b;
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
        final ClipPeers voices = new ClipPeers(context, c -> c.type == ClipType.AUDIO);
        final boolean differ = voices.mixed(clip, c -> String.valueOf(VoiceCleanup.mode(c)));
        String current = VoiceCleanup.mode(clip);
        for (String[] o : options) {
            javafx.scene.control.ToggleButton b = new javafx.scene.control.ToggleButton(I18n.t(o[1]));
            b.setToggleGroup(group);
            b.setSelected(!differ && java.util.Objects.equals(o[0], current));
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
            final String value = o[0];
            b.setOnAction(e -> {
                b.setSelected(true);   // clicking the one that is on leaves it on
                voices.each(clip, c -> {
                    final String old = c.voiceCleanup;
                    if (java.util.Objects.equals(old, value)) return;
                    context.executePropertyChange("Change Voice Clean-up", () -> {
                        c.voiceCleanup = value;
                        afterDenoiseChange(c);
                    }, () -> {
                        c.voiceCleanup = old;
                        afterDenoiseChange(c);
                    });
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
        for (Clip c : voices.of(clip)) if (VoiceCleanup.mode(c) != null && VoiceCleanup.readyCopy(c, context.getProject()) == null) {
            VoiceCleanup.ensure(c, context.getProject(), () -> javafx.application.Platform.runLater(() -> {
                context.refreshTimelineUI();
                context.updatePropertiesPane();
            }));
        }
        return v;
    }

    /** Noise reduction: a switch and its strength (AudioDenoise); the preview plays a denoised copy made in the background. */
    private VBox denoiseBlock(Clip clip) {
        javafx.scene.control.CheckBox box = new javafx.scene.control.CheckBox(I18n.t("Noise reduction"));
        ClipPeers.show(box, peers.mixed(clip, c -> c.audioDenoise), clip.audioDenoise);
        box.setDisable(peers.of(clip).stream().allMatch(c -> VoiceCleanup.active(c) && !c.audioDenoise));   // the clean-up already removes the noise
        box.setOnAction(e -> {
            final boolean now = box.isSelected();
            peers.each(clip, c -> { if (!now || !VoiceCleanup.active(c)) setFlag(c, "Change Noise Reduction", now, x -> x.audioDenoise, (x, v) -> x.audioDenoise = v, this::afterDenoiseChange); });
        });
        VBox v = new VBox(4, box);
        if (clip.audioDenoise) {
            v.getChildren().add(row(clip, I18n.t("Reduction (dB)"), AudioDenoise.MIN_DB, AudioDenoise.MAX_DB, 1, "%.0f",
                    c -> c.audioDenoise ? c.audioDenoiseDb : null, (c, val) -> { c.audioDenoiseDb = val; AudioDenoise.ensure(c, context.getProject(), () -> javafx.application.Platform.runLater(context::refreshTimelineUI)); }));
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
        ClipPeers.show(box, peers.mixed(clip, c -> c.audioDuck), clip.audioDuck);
        box.setOnAction(e -> {
            final boolean now = box.isSelected();
            peers.each(clip, c -> setFlag(c, "Change Ducking", now, x -> x.audioDuck, (x, v) -> x.audioDuck = v, this::savedAndShown));
        });
        VBox v = new VBox(4, box);
        if (clip.audioDuck) {
            v.getChildren().add(row(clip, I18n.t("Duck depth (dB)"), -30, 0, 0.5, "%.1f",
                    c -> c.audioDuck ? c.audioDuckDb : null, (c, val) -> c.audioDuckDb = val));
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

        final java.util.function.Function<Float, String> text = t -> peers.text(clip, c -> String.format(Locale.US, format, (double) shown(c, type, t, scale)));
        TextField field = new TextField(text.apply(shownTime()));
        Slider slider = new Slider(min, max, clamp(shown(clip, type, shownTime(), scale), min, max));
        slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(field.getText()), slider.getValue()));
        slider.setBlockIncrement(step);
        HBox.setHgrow(slider, Priority.ALWAYS);
        field.getStyleClass().add("editor-textfield");
        field.setPrefColumnCount(5);
        field.setMaxWidth(70);

        Button keyButton = new Button();
        keyButton.getStyleClass().add("tool-button");
        keyButton.setPadding(new Insets(4));
        KeyDiamond diamond = new KeyDiamond();
        diamond.setState(peers.state(clip, shownTime(), c -> stateAt(c, type, shownTime())));
        keyButton.setGraphic(diamond);
        keyButton.setDisable(!peers.anyInside(clip, context.getCurrentTime()));

        Label note = new Label();
        note.setWrapText(true);
        note.getStyleClass().add("text-muted");
        note.setStyle("-fx-font-size: 10px;");
        Runnable refreshNote = () -> {
            boolean one = experimental && !peers.several(clip) && clip.keyframes.holderCount(type) == 1;
            note.setText(one ? I18n.t("One keyframe is just a value. Add a second keyframe to make a pitch curve.") : "");
            note.setManaged(one);
            note.setVisible(one);
        };
        refreshNote.run();

        final java.util.Map<Clip, KeyframesSnapshot> before = new java.util.LinkedHashMap<>();
        Runnable remember = () -> {
            before.clear();
            for (Clip c : peers.of(clip)) before.put(c, KeyframesSnapshot.of(c));
        };
        final boolean[] moved = {false};
        slider.setOnMousePressed(e -> { moved[0] = false; remember.run(); });
        slider.valueProperty().addListener((o, was, now) -> {
            if (slider.isValueChanging() || slider.isPressed()) {
                if (before.isEmpty()) remember.run();
                moved[0] = true;
                double v = snap(now.doubleValue(), step);
                for (Clip c : before.keySet()) apply(c, type, (float) (v / scale));
                field.setText(String.format(Locale.US, format, v));
            }
        });
        Runnable finishDrag = () -> {
            if (moved[0]) peers.each(clip, c -> { if (before.containsKey(c)) commitSnapshot(c, title, before.get(c)); });
            moved[0] = false;
            before.clear();
        };
        slider.setOnMouseReleased(e -> finishDrag.run());
        slider.setOnKeyReleased(e -> finishDrag.run());

        Runnable fromField = () -> {
            try {
                float v = (float) clamp(Float.parseFloat(field.getText().trim().replace(',', '.')), min, max);
                if (!field.getText().equals(text.apply(shownTime()))) peers.each(clip, c -> { // only what was typed, not what was just shown
                    if (Math.abs(v - shown(c, type, shownTime(), scale)) <= 1e-4f) return;
                    KeyframesSnapshot snap = KeyframesSnapshot.of(c);
                    apply(c, type, (float) (v / scale));
                    commitSnapshot(c, title, snap);
                });
                slider.setValue(v);
                field.setText(String.format(Locale.US, format, (double) v));
            } catch (NumberFormatException ex) {
                field.setText(text.apply(shownTime()));
            }
        };
        field.setOnAction(e -> fromField.run());
        field.focusedProperty().addListener((o, was, focused) -> { if (!focused) fromField.run(); });

        keyButton.setOnAction(e -> {
            if (experimental && !AudioFx.isKeyed(clip, type) && !confirmExperimental()) return;
            peers.toggleKeys(clip, context.getCurrentTime(), c -> stateAt(c, type, context.getCurrentTime()), c -> toggleKey(c, type, title));
            context.updatePropertiesPane();
            refreshNote.run();
        });

        // Follows the playhead: the value there and the diamond's state.
        context.addPropertyUpdater(() -> {
            float time = shownTime();
            if (!field.isFocused() && !slider.isPressed()) {
                field.setText(text.apply(time));
                slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(field.getText()), clamp(shown(clip, type, time, scale), min, max)));
            }
            diamond.setState(peers.state(clip, time, c -> stateAt(c, type, time)));
            keyButton.setDisable(!peers.anyInside(clip, context.getCurrentTime()));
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
