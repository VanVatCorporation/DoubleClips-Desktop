package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.ChromaKey;
import com.vanvatcorporation.doubleclips.data.editing.ChromaKeyframes;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The "Background" tab of a video / image clip (CapCut's "Remove BG"): the existing Remove Background cut-out switch, and
 * the clip's chroma keys, up to {@link ChromaKey#MAX_KEYS} of them (CapCut allows one): each a colour that goes transparent,
 * with its own intensity / shadow / feather edge / clean up edge, 0 ... {@link ChromaKey#SCALE_MAX}. See {@link ChromaKey}
 * for what each control does; GlCompositor does the keying, so only the OpenGL preview and export show it.
 *
 * <p>Each slider has a keyframe diamond like the other properties: it keys that slider at the playhead (the
 * {@link ValueType#chroma} channels, so the keys also show as knots on the clip and in the Keyframes list with their easing).
 * Not animated, a slider edits the key's plain value; animated, it edits the keyframe at the playhead (adding one there when
 * none is) and follows the playhead. A colour can be picked with the picker or taken from anywhere on the screen with the
 * eyedropper (see {@link ScreenEyedropper}).
 *
 * <p>Every change is ONE undo step that puts back the clip's whole key list AND its keyframes (copies, so a later edit never
 * touches what undo holds). While a slider is dragged the preview follows live without committing.
 */
final class BackgroundSection {

    private final PropertyContext context;
    private final ClipPeers peers;

    BackgroundSection(PropertyContext context) {
        this.context = context;
        this.peers = new ClipPeers(context, c -> c.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.VIDEO || c.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.IMAGE);
    }

    /**
     * Makes the clip's cut-out in the background when it isn't made yet (the model is downloaded first on the very first use). The
     * progress shows as "Applying Remove background..." over the preview; a failure turns the switch back off.
     */
    private void startCutout(Clip clip, ToggleButton toggle) {
        startCutout(clip, toggle, false);
    }

    /** For a change that came from outside the panel (an AI's): makes the cut-out when it is missing, or again with {@code force}. */
    void ensureCutout(Clip clip, boolean force) {
        if (clip.removeBackground) startCutout(clip, null, force);
    }

    /** The clips whose cut-out is being made right now, and the ones that asked again meanwhile (by identity). */
    private final java.util.Set<Clip> running = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    /** Two at a time: a cut-out needs a lot of memory, and a whole selection can ask for one at once. */
    private static final java.util.concurrent.Semaphore TURN = new java.util.concurrent.Semaphore(2, true);
    private final java.util.Set<Clip> again = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** {@code force}: finish it again even though it exists (the Edge sliders or the brush strokes changed). */
    private void startCutout(Clip clip, ToggleButton toggle, boolean force) {
        final com.vanvatcorporation.doubleclips.data.ProjectData project = context.getProject();
        if (project == null || (clip.type != com.vanvatcorporation.doubleclips.data.editing.ClipType.IMAGE
                && clip.type != com.vanvatcorporation.doubleclips.data.editing.ClipType.VIDEO)) return;
        if (!force && com.vanvatcorporation.doubleclips.helper.BackgroundCutout.exists(clip, project)) return;
        synchronized (running) {
            if (!running.add(clip)) {
                // already being made: once that is done, make it again for what the clip is NOW (an Edge setting moved meanwhile)
                again.add(clip);
                return;
            }
        }
        final com.vanvatcorporation.doubleclips.ClipProcessingTracker.Job job = com.vanvatcorporation.doubleclips.ClipProcessingTracker.get()
                .begin(clip, com.vanvatcorporation.doubleclips.ClipProcessingTracker.REMOVE_BACKGROUND);
        Thread worker = new Thread(() -> {
            try {
                TURN.acquire();
                try {
                    com.vanvatcorporation.doubleclips.helper.BackgroundCutout.run(clip, project, job::progress);
                } finally {
                    TURN.release();
                }
                // The cut-outs of this media that no clip uses any more (the settings moved on) are deleted; they can be made again quickly.
                java.util.List<Clip> all = new java.util.ArrayList<>();
                com.vanvatcorporation.doubleclips.data.editing.Timeline timeline = context.getTimeline();
                if (timeline != null && timeline.tracks != null) {
                    for (com.vanvatcorporation.doubleclips.data.editing.Track track : new java.util.ArrayList<>(timeline.tracks)) {
                        if (track != null && track.clips != null) all.addAll(new java.util.ArrayList<>(track.clips));
                    }
                }
                try {
                    com.vanvatcorporation.doubleclips.helper.BackgroundCutout.pruneUnused(clip, project, all);
                } catch (RuntimeException ignored) {
                    // tidying up is never worth failing the cut-out for
                }
                job.finish();
                javafx.application.Platform.runLater(context::refreshTimelineUI);
            } catch (Throwable e) {
                e.printStackTrace();
                final String why = e.getMessage() == null ? e.toString() : e.toString().equals(e.getMessage()) ? e.getMessage() : e.getClass().getSimpleName() + ": " + e.getMessage();
                job.fail(why);
                javafx.application.Platform.runLater(() -> {
                    clip.removeBackground = false;
                    if (toggle != null) toggle.setSelected(false);
                    context.refreshTimelineUI();
                    context.saveProject();
                    javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR);
                    alert.setTitle(I18n.t("Remove Background"));
                    alert.setHeaderText(I18n.t("The background could not be removed"));
                    alert.setContentText(why);
                    alert.show();
                });
            }
            finally {
                final boolean rerun;
                synchronized (running) {
                    running.remove(clip);
                    rerun = again.remove(clip);
                }
                if (rerun) javafx.application.Platform.runLater(() -> {
                    if (clip.removeBackground) startCutout(clip, toggle, true);
                });
            }
        }, "remove-background");
        worker.setDaemon(true);
        worker.start();
    }

    /** Feather / Edge / Sharpness sliders (and, for a video, the whole-original box) of the cut-out. Each change is one undo step and finishes the cut-out again. */
    private VBox edgeControls(Clip clip, ToggleButton toggle) {
        VBox box = new VBox(8);
        box.getChildren().add(edgeSlider(clip, toggle, I18n.t("Feather"), 0, 100, c -> c.removeBackgroundFeather, (c, v) -> c.removeBackgroundFeather = v));
        box.getChildren().add(edgeSlider(clip, toggle, I18n.t("Edge"), -100, 100, c -> c.removeBackgroundShift, (c, v) -> c.removeBackgroundShift = v));
        box.getChildren().add(edgeSlider(clip, toggle, I18n.t("Sharpness"), 0, 100, c -> c.removeBackgroundSharpness, (c, v) -> c.removeBackgroundSharpness = v));
        if (peers.of(clip).stream().anyMatch(c -> c.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.VIDEO)) {
            CheckBox whole = new CheckBox(I18n.t("Cut out the whole original"));
            whole.setWrapText(true);
            final java.util.function.Function<Clip, Boolean> wholeOf = c -> c.type == com.vanvatcorporation.doubleclips.data.editing.ClipType.VIDEO && c.removeBackground ? c.removeBackgroundWhole : null;
            ClipPeers.show(whole, peers.mixed(clip, wholeOf), peers.of(clip).stream().anyMatch(c -> Boolean.TRUE.equals(wholeOf.apply(c))));
            whole.setOnAction(e -> {
                final boolean now = whole.isSelected();
                peers.each(clip, c -> {
                    if (wholeOf.apply(c) == null || c.removeBackgroundWhole == now) return;
                    context.executePropertyChange("Cut out the whole original", () -> {
                        c.removeBackgroundWhole = now;
                        startCutout(c, toggle); // only what is missing is made
                        context.saveProject();
                        context.updatePropertiesPaneSoon();
                    }, () -> {
                        c.removeBackgroundWhole = !now;
                        startCutout(c, toggle);
                        context.saveProject();
                        context.updatePropertiesPaneSoon();
                    });
                });
            });
            VBox autoOnly = new VBox(8, whole, note(I18n.t("On: the whole file is cut out once and every clip of this media can use it. Off: only the part this clip shows is worked out (what was already worked out for another clip is reused).")));
            box.getChildren().add(autoOnly);
            box.getProperties().put("autoOnly", autoOnly); // only for the automatic cut-out: the brush alone has no model to run
        }
        return box;
    }

    private VBox edgeSlider(Clip clip, ToggleButton toggle, String title, double min, double max,
                            java.util.function.Function<Clip, Float> getter, java.util.function.BiConsumer<Clip, Float> setter) {
        final java.util.function.Supplier<String> shown = () -> peers.text(clip, c -> c.removeBackground ? String.valueOf(Math.round(getter.apply(c))) : null);
        Label label = new Label(title);
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        Label number = new Label(shown.get());
        number.setStyle("-fx-font-size: 11px;");
        number.setMinWidth(30);
        number.setAlignment(Pos.CENTER_RIGHT);
        Slider slider = new Slider(min, max, getter.apply(clip));
        slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(number.getText()), getter.apply(clip)));
        slider.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(slider, Priority.ALWAYS);
        final boolean[] fromCode = {false};
        Runnable commit = () -> {
            final float now = Math.round((float) slider.getValue());
            final Runnable follow = () -> { // the row shows what the clips have now, undo and redo included
                String s = shown.get();
                fromCode[0] = true;
                slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(s), getter.apply(clip)));
                fromCode[0] = false;
                number.setText(s);
            };
            peers.each(clip, c -> {
                final float old = getter.apply(c);
                if (c != clip && !c.removeBackground || Math.abs(now - old) < 0.5f) return;
                context.executePropertyChange("Change Remove Background " + title, () -> {
                    setter.accept(c, now);
                    follow.run();
                    startCutout(c, toggle, true);
                    context.saveProject();
                }, () -> {
                    setter.accept(c, old);
                    follow.run();
                    startCutout(c, toggle, true);
                    context.saveProject();
                });
            });
        };
        slider.valueProperty().addListener((o, was, now) -> {
            number.setText(String.valueOf(Math.round(now.floatValue())));
            if (!fromCode[0] && !slider.isValueChanging()) commit.run();
        });
        slider.valueChangingProperty().addListener((o, was, changing) -> {
            if (!changing) commit.run();
        });
        HBox row = new HBox(8, label, slider, number);
        row.setAlignment(Pos.CENTER_LEFT);
        label.setMinWidth(62);
        return new VBox(row);
    }

    VBox build(Clip clip) {
        context.cancelColorPick(); // a pick left waiting by the panel that this one replaces
        VBox box = new VBox(12);

        // ---- Auto Remove Background: the model finds the subject. Exclusive with the brush below: turning it on drops the strokes.
        HBox cutout = new HBox(8);
        cutout.setAlignment(Pos.CENTER_LEFT);
        Label cutoutLabel = new Label(I18n.t("Auto Remove Background"));
        cutoutLabel.getStyleClass().add("text-muted");
        cutoutLabel.setStyle("-fx-font-size: 11px;");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        ToggleButton toggle = new ToggleButton();
        toggle.getStyleClass().add("pill-toggle");
        cutout.getChildren().addAll(cutoutLabel, spacer, toggle);
        box.getChildren().add(cutout);

        // ---- Manual Remove Background: the brush on its own, no model. Exclusive with Auto: applying strokes turns it off.
        Label manualLabel = new Label(I18n.t("Manual Remove Background"));
        manualLabel.getStyleClass().add("text-muted");
        manualLabel.setStyle("-fx-font-size: 11px;");
        Region manualSpacer = new Region();
        HBox.setHgrow(manualSpacer, Priority.ALWAYS);
        Button brush = new Button(I18n.t("Brush…"));
        brush.getStyleClass().add("tool-button");
        HBox manual = new HBox(8, manualLabel, manualSpacer, brush);
        manual.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().addAll(manual, peers.several(clip) ? note(I18n.t("The brush paints on one clip: select a single clip to use it.")) : note(I18n.t("Paint red where the picture must go and green where it must stay. For a video the strokes hold for every frame. Using the brush replaces Auto Remove Background, and the other way round.")));

        // ---- the Edge controls, while a cut-out (either kind) is on
        VBox edge = edgeControls(clip, toggle);
        final javafx.scene.Node autoOnly = (javafx.scene.Node) edge.getProperties().get("autoOnly");
        // What the controls show follows the clip: called after every change, undo and redo included.
        final Runnable sync = () -> {
            final boolean auto = isAuto(clip);
            ClipPeers.show(toggle, cutoutLabel, peers.mixed(clip, BackgroundSection::isAuto), auto);
            edge.setVisible(clip.removeBackground);
            edge.setManaged(clip.removeBackground);
            if (autoOnly != null) {
                autoOnly.setVisible(auto);
                autoOnly.setManaged(auto);
            }
        };
        sync.run();

        toggle.setOnAction(e -> {
            final boolean on = toggle.isSelected();
            peers.each(clip, c -> {
                final boolean beforeRemove = c.removeBackground;
                final String beforeStrokes = c.removeBackgroundStrokes;
                final boolean wasAuto = beforeRemove && beforeStrokes == null;
                if (on == wasAuto) return;
                context.executePropertyChange("Toggle Auto Remove Background", () -> {
                    c.removeBackground = on;
                    c.removeBackgroundStrokes = null; // automatic and manual replace each other
                    if (on) startCutout(c, toggle);
                    sync.run();
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    c.removeBackground = beforeRemove;
                    c.removeBackgroundStrokes = beforeStrokes;
                    if (beforeRemove) startCutout(c, toggle);
                    sync.run();
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            });
        });

        if (peers.several(clip)) {
            brush.setDisable(true);
        }
        brush.setOnAction(e -> {
            final com.vanvatcorporation.doubleclips.data.ProjectData project = context.getProject();
            if (project == null) return;
            double inSource = Math.max(0.0, clip.startClipTrim + (context.getCurrentTime() - clip.startTime));
            javafx.stage.Window owner = brush.getScene() == null ? null : brush.getScene().getWindow();
            final boolean beforeRemove = clip.removeBackground;
            final String beforeStrokes = clip.removeBackgroundStrokes;
            BackgroundBrushWindow.show(owner, clip, project, inSource, (changed, keyAfter) -> {
                if (!changed) return;
                // The window has saved the strokes under a name made from their content. One undo step: strokes in (the manual
                // cut-out replaces the automatic one) or all cleared (nothing is cut out any more), and back.
                final boolean afterRemove = keyAfter != null;
                context.executePropertyChange("Manual Remove Background", () -> {
                    clip.removeBackgroundStrokes = keyAfter;
                    clip.removeBackground = afterRemove;
                    if (afterRemove) startCutout(clip, toggle);
                    sync.run();
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    clip.removeBackgroundStrokes = beforeStrokes;
                    clip.removeBackground = beforeRemove;
                    if (beforeRemove) startCutout(clip, toggle);
                    sync.run();
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            });
        });
        box.getChildren().add(edge);

        // A cut-out that doesn't cover what the clip shows now (trimmed longer, other Edge settings...) is completed in the background.
        for (Clip c : peers.of(clip)) if (c.removeBackground && context.getProject() != null
                && !com.vanvatcorporation.doubleclips.helper.BackgroundCutout.exists(c, context.getProject())) {
            startCutout(c, toggle);
        }

        box.getChildren().add(fillRow(clip));

        // ---- the chroma keys
        List<ChromaKey> keys = clip.chromaKeys == null ? new ArrayList<>() : clip.chromaKeys;
        Label title = new Label(I18n.t("Chroma key"));
        title.setStyle("-fx-font-weight: bold;");
        Label count = new Label(keys.size() + " / " + ChromaKey.MAX_KEYS);
        count.getStyleClass().add("text-muted");
        count.setStyle("-fx-font-size: 11px;");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        Button add = new Button(I18n.t("+ Add"));
        add.getStyleClass().add("tool-button");
        add.setDisable(keys.size() >= ChromaKey.MAX_KEYS);
        add.setOnAction(e -> commitAll(clip, "Add Chroma Key", list -> {
            if (list.size() < ChromaKey.MAX_KEYS) list.add(new ChromaKey());
        }));
        HBox header = new HBox(8, title, count, gap, add);
        header.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().add(header);

        if (keys.isEmpty()) {
            box.getChildren().add(note(I18n.t("Add a chroma key, then pick the colour to remove (use the eyedropper on the preview). Add more keys to remove more colours.")));
        }
        for (int i = 0; i < keys.size(); i++) box.getChildren().add(card(clip, keys.get(i), i));

        box.getChildren().add(note(I18n.t("The keys filter the clip's own picture before its colour grade and masks. Drawn by the OpenGL engine (the FFmpeg export skips them).")));
        return box;
    }

    /** "Background fill": a switch and the colour laid behind the clip, over the whole canvas. */
    private VBox fillRow(Clip clip) {
        Label label = new Label(I18n.t("Background fill"));
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        ToggleButton on = new ToggleButton();
        on.getStyleClass().add("pill-toggle");
        final boolean differ = peers.mixed(clip, c -> c.backgroundFill == null ? "" : c.backgroundFill);
        ClipPeers.show(on, label, differ, clip.backgroundFill != null);
        ColorPicker picker = new ColorPicker(clip.backgroundFill == null ? Color.BLACK : Color.web(clip.backgroundFill, 1.0));
        picker.setVisible(clip.backgroundFill != null);
        on.setOnAction(e -> setFill(clip, on.isSelected() ? "#000000" : null));
        picker.setOnAction(e -> {
            Color c = picker.getValue();
            if (c != null) setFill(clip, ChromaKey.toHex((float) c.getRed(), (float) c.getGreen(), (float) c.getBlue()));
        });
        HBox row = new HBox(8, label, gap, picker, on);
        row.setAlignment(Pos.CENTER_LEFT);
        return new VBox(4, row, note(I18n.t("A colour behind the clip: it fills the canvas around a smaller picture and shows through transparent parts.")));
    }

    private void setFill(Clip clip, String color) {
        peers.each(clip, c -> {
            final String before = c.backgroundFill;
            if (java.util.Objects.equals(before, color)) return;
            context.executePropertyChange("Background fill", () -> fillChanged(c, color), () -> fillChanged(c, before));
        });
    }

    private void fillChanged(Clip clip, String color) {
        clip.backgroundFill = color;
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPaneSoon();
    }

    // ---- one key -------------------------------------------------------------------------------

    private VBox card(Clip clip, ChromaKey key, int index) {
        VBox card = new VBox(8);
        card.setPadding(new Insets(8));
        card.setStyle("-fx-background-color: rgba(255,255,255,0.04); -fx-background-radius: 6;");

        ToggleButton on = new ToggleButton();
        on.getStyleClass().add("pill-toggle");
        on.setOnAction(e -> {
            final boolean value = on.isSelected();
            commitAll(clip, value ? "Enable Chroma Key" : "Disable Chroma Key", list -> list.get(index).enabled = value);
        });
        Label name = new Label(I18n.f("Key %s", index + 1));
        name.setStyle("-fx-font-weight: bold;");
        ClipPeers.show(on, name, peers.mixed(clip, c -> has(c, index) ? c.chromaKeys.get(index).enabled : null), key.enabled);
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        Button reset = new Button(I18n.t("Reset"));
        reset.getStyleClass().add("tool-button");
        reset.setOnAction(e -> peers.each(clip, c -> { if (has(c, index)) commitChange(c, "Reset Chroma Key", () -> {
            ChromaKeyframes.clearKey(c, index); // the sliders are plain values again ...
            List<ChromaKey> list = ChromaKey.copyAll(c.chromaKeys);
            if (list == null || index >= list.size()) return;
            ChromaKey k = list.get(index);
            k.intensity = ChromaKey.DEFAULT_INTENSITY; // ... at their defaults; the colour stays: it is what the key is for
            k.shadow = 0f;
            k.feather = 0f;
            k.cleanUpEdge = 0f;
            c.chromaKeys = list;
        }); }));
        Button delete = new Button(I18n.t("Remove"));
        delete.getStyleClass().add("tool-button");
        delete.setOnAction(e -> peers.each(clip, c -> { if (has(c, index)) commitChange(c, "Remove Chroma Key", () -> {
            List<ChromaKey> list = ChromaKey.copyAll(c.chromaKeys);
            if (list == null || index >= list.size()) return;
            list.remove(index);
            c.chromaKeys = list.isEmpty() ? null : list;
            ChromaKeyframes.keyRemoved(c, index); // the keys after it move down one place, and so do their keyframes
        }); }));
        HBox top = new HBox(8, on, name, gap, reset, delete);
        top.setAlignment(Pos.CENTER_LEFT);
        card.getChildren().add(top);

        // colour: the picker, and the eyedropper that takes it from the preview
        Label colorLabel = new Label(I18n.t("Color"));
        colorLabel.getStyleClass().add("text-muted");
        colorLabel.setStyle("-fx-font-size: 11px;");
        colorLabel.setMinWidth(50);
        float[] rgb = key.rgb();
        ColorPicker picker = new ColorPicker(new Color(rgb[0], rgb[1], rgb[2], 1.0));
        final boolean colors = peers.mixed(clip, c -> has(c, index) ? c.chromaKeys.get(index).color.toUpperCase(java.util.Locale.ROOT) : null);
        ClipPeers.mark(colorLabel, colors);
        picker.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(picker, Priority.ALWAYS);
        picker.setOnAction(e -> {
            Color c = picker.getValue();
            if (c == null) return;
            final String hex = ChromaKey.toHex((float) c.getRed(), (float) c.getGreen(), (float) c.getBlue());
            if (!colors && hex.equalsIgnoreCase(key.color)) return;
            commitAll(clip, "Change Chroma Key Color", list -> list.get(index).color = hex);
        });
        Button eyedropper = new Button(I18n.t("Pick"));
        eyedropper.getStyleClass().add("tool-button");
        Label hint = note("");
        hint.setVisible(false);
        hint.setManaged(false);
        eyedropper.setOnAction(e -> {
            Consumer<Color> take = c -> {
                if (c == null) return;
                final String hex = ChromaKey.toHex((float) c.getRed(), (float) c.getGreen(), (float) c.getBlue());
                commitAll(clip, "Pick Chroma Key Color", list -> list.get(index).color = hex);
            };
            // Anywhere on the screen; the preview is the fallback where the screen can't be captured.
            String text;
            if (ScreenEyedropper.pick(take)) {
                text = I18n.t("Click any colour on the screen (Esc cancels). On macOS the app needs Screen Recording permission to see other windows.");
            } else if (context.pickColorFromPreview(take)) {
                text = I18n.t("The screen can't be read here: click the colour in the preview…");
            } else {
                text = I18n.t("Nothing to pick from: the screen and the preview aren't available.");
            }
            hint.setText(text);
            hint.setVisible(true);
            hint.setManaged(true);
        });
        HBox colorRow = new HBox(8, colorLabel, picker, eyedropper);
        colorRow.setAlignment(Pos.CENTER_LEFT);
        card.getChildren().addAll(colorRow, hint);

        card.getChildren().add(slider(clip, index, ChromaKey.INTENSITY, I18n.t("Intensity"), "Change Chroma Key Intensity"));
        card.getChildren().add(slider(clip, index, ChromaKey.SHADOW, I18n.t("Shadow"), "Change Chroma Key Shadow"));
        card.getChildren().add(slider(clip, index, ChromaKey.FEATHER, I18n.t("Feather edge"), "Change Chroma Key Feather"));
        card.getChildren().add(slider(clip, index, ChromaKey.CLEAN_UP, I18n.t("Clean up edge"), "Change Chroma Key Clean Up"));
        card.setOpacity(key.enabled ? 1.0 : 0.55);
        return card;
    }

    /**
     * A 0 ... 100 slider with its number and its keyframe diamond. Dragging moves the preview live (see {@link #showLive});
     * the change is made, as one undo step, when it is let go: the key's plain value, or, when the slider is animated, the
     * keyframe at the playhead.
     */
    private VBox slider(Clip clip, int index, int param, String title, String undoName) {
        final ValueType type = ValueType.chroma(index, param);
        float shownTime = shownTime();
        float value = valueAt(clip, index, param, shownTime);
        final java.util.function.Function<Float, String> shownText = t -> peers.text(clip, c -> has(c, index) ? String.valueOf(Math.round(valueAt(c, index, param, t))) : null);

        Label label = new Label(title);
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        Label number = new Label(shownText.apply(shownTime));
        number.setStyle("-fx-font-size: 11px;");
        number.setMinWidth(30);
        number.setAlignment(Pos.CENTER_RIGHT);
        Slider slider = new Slider(0, ChromaKey.SCALE_MAX, value);
        slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(number.getText()), value));
        slider.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(slider, Priority.ALWAYS);

        Button keyButton = new Button();
        keyButton.getStyleClass().add("tool-button");
        keyButton.setPadding(new Insets(4));
        keyButton.setMaxHeight(Double.MAX_VALUE);
        KeyDiamond diamond = new KeyDiamond();
        diamond.setState(peers.state(clip, shownTime, c -> stateAt(c, type, shownTime)));
        keyButton.setGraphic(diamond);
        keyButton.setDisable(!peers.anyInside(clip, context.getCurrentTime()));
        keyButton.setOnAction(e -> peers.toggleKeys(clip, context.getCurrentTime(), c -> stateAt(c, type, context.getCurrentTime()), c -> toggleKey(c, index, param)));

        final boolean[] fromCode = {false};
        final float[] shown = {Math.round(value)}; // what the preview was last given while dragging
        Runnable commit = () -> {
            float v = Math.round((float) slider.getValue());
            final float time = context.getCurrentTime();
            if (peers.of(clip).stream().allMatch(c -> !has(c, index) || Math.abs(v - valueAt(c, index, param, time)) < 0.5f)) {
                if (Math.abs(v - shown[0]) >= 0.5f) { // dragged back to where it was: the preview must follow
                    shown[0] = v;
                    showLive(clip, index, param, v);
                }
                return;
            }
            shown[0] = v;
            peers.each(clip, c -> {
                if (!has(c, index) || Math.abs(v - valueAt(c, index, param, time)) < 0.5f) return;
                if (c.keyframes != null && c.keyframes.isAnimated(type)) {
                    if (!playheadInside(c, time)) return; // a keyframe can't be placed outside the clip
                    final int fps = context.getVideoSettings().frameRate;
                    commitChange(c, undoName, () -> c.keyframes.setKey(c, time, type, v, fps));
                } else {
                    commitChange(c, undoName, () -> {
                        List<ChromaKey> list = ChromaKey.copyAll(c.chromaKeys);
                        if (list == null || index >= list.size()) return;
                        list.get(index).set(param, v);
                        c.chromaKeys = list;
                    });
                }
            });
        };
        slider.valueProperty().addListener((o, was, now) -> {
            float v = Math.round(now.floatValue());
            number.setText(String.valueOf((int) v));
            if (fromCode[0]) return;
            if (slider.isValueChanging()) {
                if (Math.abs(v - shown[0]) >= 0.5f) { // only when the number moves: the worker renders the newest anyway
                    shown[0] = v;
                    showLive(clip, index, param, v);
                }
            } else {
                commit.run();
            }
        });
        slider.valueChangingProperty().addListener((o, was, changing) -> {
            if (!changing) commit.run();
        });

        // Follows the playhead (scrubbing, playing): the slider's value there and the diamond's state.
        context.addPropertyUpdater(() -> {
            if (clip.chromaKeys == null || index >= clip.chromaKeys.size()) return;
            float time = shownTime();
            if (!slider.isValueChanging()) {
                float v = valueAt(clip, index, param, time);
                String now = shownText.apply(time);
                fromCode[0] = true;
                slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(now), v));
                number.setText(now);
                fromCode[0] = false;
                shown[0] = Math.round(v);
            }
            diamond.setState(peers.state(clip, time, c -> stateAt(c, type, time)));
            keyButton.setDisable(!peers.anyInside(clip, time));
        });

        HBox row = new HBox(8, slider, number, keyButton);
        row.setAlignment(Pos.CENTER_LEFT);
        return new VBox(2, label, row);
    }

    /**
     * The preview shows the clip's key list with one slider changed, without committing it. The worker is given the sliders
     * as they are at the playhead (keyframes resolved) and lets go of the keyframed ones in its copy for the drag.
     */
    private void showLive(Clip clip, int index, int param, float value) {
        List<ChromaKey> work = ChromaKey.copyAll(clip.chromaKeys);
        if (work == null || index >= work.size()) return;
        float time = context.getCurrentTime();
        for (int i = 0; i < work.size(); i++) {
            for (int p = 0; p < ChromaKey.PARAM_COUNT; p++) work.get(i).set(p, valueAt(clip, i, p, time));
        }
        work.get(index).set(param, value);
        context.showLiveChromaKeys(clip, work);
    }

    // ---- keyframes -----------------------------------------------------------------------------

    private float shownTime() {
        return context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
    }

    private static boolean playheadInside(Clip clip, float time) {
        return time >= clip.startTime - 0.001f && time <= clip.startTime + clip.duration + 0.001f;
    }

    /** A slider at a global time: the keyframed value when some keyframe holds it, else the key's plain value. */
    private static float valueAt(Clip clip, int index, int param, float time) {
        return ChromaKey.valueAt(clip, index, param, time);
    }

    private static KeyState stateAt(Clip clip, ValueType type, float time) {
        return clip.keyframes == null ? KeyState.NONE : clip.keyframes.stateAt(clip, time, type);
    }

    /** The diamond: animate this slider from here on (a key at the playhead), or take the key there off. */
    private void toggleKey(Clip clip, int index, int param) {
        if (clip.keyframes == null || clip.chromaKeys == null || index >= clip.chromaKeys.size()) return;
        final float time = context.getCurrentTime();
        if (!playheadInside(clip, time)) return;
        final int fps = context.getVideoSettings().frameRate;
        final ValueType type = ValueType.chroma(index, param);
        commitChange(clip, "Keyframe Chroma Key", () -> {
            if (clip.chromaKeys == null || index >= clip.chromaKeys.size()) return;
            Keyframe at = clip.keyframes.getKeyframeAtTime(clip, time, type);
            if (at != null) {
                float held = at.value == null ? clip.chromaKeys.get(index).get(param) : at.value.getValue(type);
                boolean last = clip.keyframes.holderCount(type) == 1;
                clip.keyframes.removeKey(clip, time, type);
                if (last) clip.chromaKeys.get(index).set(param, held); // no longer animated: the slider stays where it was
            } else {
                clip.keyframes.setKey(clip, time, type, valueAt(clip, index, param, time), fps);
            }
        });
    }

    // ---- edits ---------------------------------------------------------------------------------

    /** What one undo step puts back: the clip's key list and every keyframe (the chroma keys live in the clip's keyframes). */
    private static final class Snap {
        private final KeyframesSnapshot keys;
        private final List<ChromaKey> list;

        private Snap(KeyframesSnapshot keys, List<ChromaKey> list) {
            this.keys = keys;
            this.list = list;
        }

        static Snap of(Clip clip) {
            return new Snap(KeyframesSnapshot.of(clip), ChromaKey.copyAll(clip.chromaKeys));
        }

        void restore(Clip clip) {
            keys.restore(clip); // the keyframes with their channels and values
            clip.chromaKeys = list == null || list.isEmpty() ? null : ChromaKey.copyAll(list);
        }
    }

    /** One undo step: runs {@code change} on the clip (again on redo); undo puts the key list and the keyframes back as they were. */
    private void commitChange(Clip clip, String undoName, Runnable change) {
        final Snap before = Snap.of(clip);
        context.executePropertyChange(undoName, () -> {
            change.run();
            changed();
        }, () -> {
            before.restore(clip);
            changed();
        });
    }

    private static boolean has(Clip clip, int index) { return clip.chromaKeys != null && index < clip.chromaKeys.size(); }

    /** The automatic cut-out is on (not the brush's). */
    private static boolean isAuto(Clip clip) { return clip.removeBackground && !com.vanvatcorporation.doubleclips.helper.BackgroundCutout.isManual(clip); }

    private void commitAll(Clip clip, String undoName, Consumer<List<ChromaKey>> edit) { peers.each(clip, c -> commit(c, undoName, edit)); }

    /** One undo step: {@code edit} changes a copy of the clip's key list, which then replaces it. */
    private void commit(Clip clip, String undoName, Consumer<List<ChromaKey>> edit) {
        commitChange(clip, undoName, () -> {
            List<ChromaKey> work = ChromaKey.copyAll(clip.chromaKeys);
            if (work == null) work = new ArrayList<>();
            try {
                edit.accept(work);
            } catch (IndexOutOfBoundsException stale) {
                return; // the panel showed a list that has changed since
            }
            clip.chromaKeys = work.isEmpty() ? null : work;
        });
    }

    private void changed() {
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPaneSoon();
    }

    private static Label note(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("text-muted");
        l.setStyle("-fx-font-size: 11px;");
        return l;
    }
}
