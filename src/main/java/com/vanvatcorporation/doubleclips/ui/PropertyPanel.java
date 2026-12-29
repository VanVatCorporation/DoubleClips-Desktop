package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.vanvatcorporation.doubleclips.AnimationChoices;
import com.vanvatcorporation.doubleclips.ClipAnimation;
import com.vanvatcorporation.doubleclips.data.PropertyRanges;
import com.vanvatcorporation.doubleclips.data.PropertyRanges.Range;
import com.vanvatcorporation.doubleclips.data.editing.*;
import com.vanvatcorporation.doubleclips.history.PropertyChangeCommand;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import com.vanvatcorporation.doubleclips.ClipProcessingTracker;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

import java.util.function.Consumer;

public class PropertyPanel extends VBox {

    private final PropertyContext context;
    private final MaskSection maskSection;
    private final BlendSection blendSection;
    private final ClipEffectSection clipEffectSection;
    private final BackgroundSection backgroundSection;
    private final MotionSection motionSection;
    private final SpeedSection speedSection;
    private final ColorSection colorSection;
    private final EffectStrengthRow effectStrengthRow;
    private final AudioVolumeRow audioVolumeRow;
    private final AudioSection audioSection;

    /** The tabs of a selected clip's panel (CapCut style). Mask, Blend and Effect are for video, image and text clips; Background for video and image clips. */
    private enum Tab {
        PROPERTIES("Properties", org.kordamp.ikonli.materialdesign2.MaterialDesignT.TUNE_VARIANT),
        AUDIO("Audio", org.kordamp.ikonli.materialdesign2.MaterialDesignW.WAVEFORM),
        ADJUST("Adjust", org.kordamp.ikonli.materialdesign2.MaterialDesignP.PALETTE_OUTLINE),
        MASK("Mask", org.kordamp.ikonli.materialdesign2.MaterialDesignS.SELECTION_ELLIPSE),
        BLEND("Blend", org.kordamp.ikonli.materialdesign2.MaterialDesignC.CIRCLE_HALF_FULL),
        EFFECT("Effect", org.kordamp.ikonli.materialdesign2.MaterialDesignC.CREATION),
        BACKGROUND("Background", org.kordamp.ikonli.materialdesign2.MaterialDesignL.LAYERS_OUTLINE),
        SPEED("Speed", org.kordamp.ikonli.materialdesign2.MaterialDesignS.SPEEDOMETER),
        MOTION("Motion", org.kordamp.ikonli.materialdesign2.MaterialDesignM.MOTION_PLAY_OUTLINE),
        ANIMATION("Animation", org.kordamp.ikonli.materialdesign2.MaterialDesignA.ANIMATION_PLAY_OUTLINE);
        final String title;
        final org.kordamp.ikonli.Ikon icon;
        Tab(String title, org.kordamp.ikonli.Ikon icon) { this.title = title; this.icon = icon; }
    }

    private Tab activeTab = Tab.PROPERTIES;
    /** Several selected clips edited together: any of them, only the texts, only the effect clips. */
    private final ClipPeers anyPeers, textPeers, effectPeers;
    /** Sits above the scrolling panel (EditorWindow adds it); rebuilt by every update(), hidden when no clip is selected. */
    private final HBox tabStrip = new HBox(0);

    public PropertyPanel(PropertyContext context) {
        super(15);
        this.context = context;
        this.anyPeers = new ClipPeers(context, c -> true);
        this.textPeers = new ClipPeers(context, c -> c.type == ClipType.TEXT);
        this.effectPeers = new ClipPeers(context, c -> c.type == ClipType.EFFECT && c.effect != null);
        this.maskSection = new MaskSection(context);
        this.blendSection = new BlendSection(context);
        this.clipEffectSection = new ClipEffectSection(context);
        this.backgroundSection = new BackgroundSection(context);
        this.motionSection = new MotionSection(context);
        this.speedSection = new SpeedSection(context);
        this.colorSection = new ColorSection(context);
        this.effectStrengthRow = new EffectStrengthRow(context);
        this.audioVolumeRow = new AudioVolumeRow(context);
        this.audioSection = new AudioSection(context);
        this.setPadding(new Insets(16));
        tabStrip.getStyleClass().add("editor-tab-strip");
        tabStrip.setVisible(false);
        tabStrip.setManaged(false);
        PropertyRanges.revision.addListener(new javafx.beans.WeakInvalidationListener(rangesChanged));
    }

    private final javafx.beans.InvalidationListener rangesChanged = o -> rebuildLater();

    private void rebuildLater() {
        javafx.application.Platform.runLater(() -> context.updatePropertiesPane());
    }

    /** See {@link BackgroundSection#ensureCutout}. */
    void ensureCutout(Clip clip, boolean force) { backgroundSection.ensureCutout(clip, force); }

    /** The tab strip to put above this panel (it lives outside the scroll area so it never scrolls away). */
    public HBox getTabStrip() {
        return tabStrip;
    }

    private void hideTabStrip() {
        tabStrip.getChildren().clear();
        tabStrip.setVisible(false);
        tabStrip.setManaged(false);
    }

    /** Shows the tabs this clip has and marks the active one (falls back to Properties when the clip lacks it). */
    private void syncTabStrip(Clip clip) {
        java.util.List<Tab> available = new java.util.ArrayList<>();
        for (Tab tab : Tab.values()) if (applies(tab, clip)) available.add(tab);
        syncTabStrip(available);
    }

    private static boolean visual(Clip clip) {
        return clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE || clip.type == ClipType.TEXT;
    }

    /** Does this tab have anything for this clip? */
    private static boolean applies(Tab tab, Clip clip) {
        return switch (tab) {
            case PROPERTIES -> true;
            case ANIMATION -> clip.type != ClipType.AUDIO && clip.type != ClipType.SCRIPT;   // sound does not move, a script has no picture
            case MASK, BLEND, EFFECT -> visual(clip);
            // Chroma keys and the cut-out work on a picture: not on text
            case BACKGROUND -> clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE;
            case ADJUST -> ColorSection.supports(clip);
            // Optical flow and motion blur follow a video's own motion: video clips only
            case MOTION -> clip.type == ClipType.VIDEO;
            case SPEED -> SpeedSection.supports(clip);
            // The audio tab is for clips that carry sound
            case AUDIO -> AudioSection.supports(clip);
        };
    }

    private void syncTabStrip(java.util.List<Tab> available) {
        if (!available.contains(activeTab)) activeTab = Tab.PROPERTIES;
        tabStrip.getChildren().clear();
        ToggleGroup group = new ToggleGroup();
        for (Tab tab : available) {
            // An even row of icons: every tab fits however narrow the panel is, and the open tab's name heads its content
            boolean open = tab == activeTab;
            ToggleButton tb = new ToggleButton();
            tb.setGraphic(new org.kordamp.ikonli.javafx.FontIcon(tab.icon));
            tb.setToggleGroup(group);
            tb.getStyleClass().add("inspector-tab");
            tb.setTooltip(new javafx.scene.control.Tooltip(I18n.t(tab.title)));
            tb.setMinWidth(0);
            tb.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(tb, Priority.ALWAYS);
            tb.setSelected(open);
            tb.setOnAction(e -> {
                tb.setSelected(true); // a tab can't be switched off by clicking it again
                if (tab == activeTab) return;
                activeTab = tab;
                context.updatePropertiesPane();
            });
            tabStrip.getChildren().add(tb);
        }
        tabStrip.setVisible(true);
        tabStrip.setManaged(true);
    }

    public void update() {
        getChildren().clear();

        Clip selectedClip = context.getSelectedClip();
        if (selectedClip == null) {
            hideTabStrip();
            context.maskEditState().set(null, -1, false);
        }
        if (selectedClip == null) {
            // A selected transition (the cube between two clips) has the panel to itself.
            Clip transitionA = context.getSelectedTransitionSourceClip();
            if (transitionA != null && transitionA.endTransition != null) {
                buildTransitionPanel(transitionA);
                return;
            }
        }
        if (selectedClip == null) {
            // Nothing selected: say what this panel is for, and how to fill it
            javafx.scene.layout.StackPane art = new javafx.scene.layout.StackPane(
                    new org.kordamp.ikonli.javafx.FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignC.CURSOR_DEFAULT_CLICK_OUTLINE));
            art.getStyleClass().add("inspector-empty-art");
            Label title = new Label(I18n.t("Nothing selected"));
            title.getStyleClass().add("inspector-empty-title");
            Label placeholder = new Label(I18n.t("Select a clip, or a transition between two clips, to view properties"));
            placeholder.setWrapText(true);
            placeholder.getStyleClass().add("inspector-empty-hint");
            placeholder.setMaxWidth(230);
            Label keys = new Label(I18n.t("Ctrl / Cmd + click, or drag a box on the timeline, to pick several clips"));
            keys.setWrapText(true);
            keys.setMaxWidth(230);
            keys.getStyleClass().add("inspector-empty-keys");
            javafx.scene.layout.VBox empty = new javafx.scene.layout.VBox(art, title, placeholder, keys);
            empty.getStyleClass().add("inspector-empty");
            empty.setMaxWidth(Double.MAX_VALUE);
            javafx.scene.layout.VBox.setMargin(keys, new javafx.geometry.Insets(6, 0, 0, 0));
            getChildren().add(empty);
            return;
        }

        // Several clips selected: the same tabs, each editing all of them together ("-" where they differ).
        java.util.List<Clip> selection = context.getSelectedClips();
        if (selection.size() > 1) {
            buildForSeveral(selectedClip, selection);
            return;
        }

        syncTabStrip(selectedClip);
        if (activeTab != Tab.MASK) maskSection.suspend(selectedClip); // mask handles show on the canvas only on the Mask tab
        switch (activeTab) {
            case PROPERTIES: break;
            default: buildTab(activeTab, selectedClip); return;
        }

        Label sectionTitle = new Label(I18n.t("Clip Properties"));
        sectionTitle.getStyleClass().add("inspector-title");

        VBox fields = new VBox(10);
        fields.getChildren().add(buildModeSwitch());
        VBox basic = section(fields, "Basic");

        if (selectedClip.isMedia()) basic.getChildren().add(buildMediaNameField(selectedClip));
        else basic.getChildren().add(buildPropertyField(I18n.t("Name"), selectedClip.getClipName(), newValue -> {
            String oldVal = selectedClip.getClipName();
            if (newValue.equals(oldVal)) return;
            context.executePropertyChange("Change Name", () -> {
                selectedClip.setClipName(newValue);
                context.refreshTimelineUI();
                context.saveProject();
            }, () -> {
                selectedClip.setClipName(oldVal);
                context.refreshTimelineUI();
                context.saveProject();
            });
        }));

        VBox startTime = buildPropertyField(I18n.t("Start Time"), String.valueOf(selectedClip.startTime), newValue -> {
            try {
                float val = Float.parseFloat(newValue);
                float oldVal = selectedClip.startTime;
                if (val == oldVal) return;
                context.executePropertyChange("Change Start Time", () -> {
                    selectedClip.startTime = val;
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    selectedClip.startTime = oldVal;
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            } catch (Exception ignored) {}
        });
        basic.getChildren().add(startTime);
        follow(startTime, () -> selectedClip.startTime);

        VBox duration = buildPropertyField(I18n.t("Duration"), String.valueOf(selectedClip.duration), newValue -> {
            try {
                float val = Float.parseFloat(newValue);
                float oldVal = selectedClip.duration;
                if (val == oldVal) return;
                context.executePropertyChange("Change Duration", () -> {
                    selectedClip.duration = val;
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    selectedClip.duration = oldVal;
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            } catch (Exception ignored) {}
        });
        basic.getChildren().add(duration);
        follow(duration, () -> selectedClip.duration);

        // Advanced editing (experimental): a Script clip has no media properties, only its script
        if (selectedClip.type == ClipType.SCRIPT) {
            addScriptFields(fields, selectedClip);
            getChildren().addAll(sectionTitle, fields);
            return;
        }

        // A reversed video plays backwards, so the clip's LEFT edge is the source's end: the first field ("Start Trim", the left
        // edge, like the left timeline handle) edits endClipTrim and the second ("End Trim", the right edge) edits startClipTrim.
        final boolean reversedVideo = selectedClip.playsBackwards();
        basic.getChildren().add(buildTrimField(selectedClip, I18n.t("Start Trim"), reversedVideo));
        basic.getChildren().add(buildTrimField(selectedClip, I18n.t("End Trim"), !reversedVideo));
        if(selectedClip.type == ClipType.AUDIO || selectedClip.type == ClipType.VIDEO) {
            basic.getChildren().add(audioVolumeRow.build(selectedClip));
        }
        // Sound has no place, size or color: its speed is the only thing of the groups below that it has
        if (selectedClip.type == ClipType.AUDIO) addKeyframeableField(basic, I18n.t("Speed"), VideoProperties.ValueType.Speed, selectedClip);

        if (selectedClip.type == ClipType.TEXT) {
            VBox text = section(fields, "Text");
            text.getChildren().add(buildTextAreaPropertyField(I18n.t("Text Content"), selectedClip.textContent != null ? selectedClip.textContent : "", newValue -> {
                String oldVal = selectedClip.textContent;
                if (newValue.equals(oldVal)) return;
                context.executePropertyChange("Change Text Content", () -> {
                    selectedClip.textContent = newValue;
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    selectedClip.textContent = oldVal;
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            }));
            // Advanced editing (experimental): a formula for the text, e.g.  "Frame: " + str(frame)
            buildFormulaRow(fields, I18n.t("Text Content"), selectedClip, com.vanvatcorporation.doubleclips.Formulas.TEXT);

            Consumer<String> setFontSize = newValue -> {
                try {
                    float val = Float.parseFloat(newValue);
                    float oldVal = selectedClip.fontSize;
                    if (val == oldVal) return;
                    context.executePropertyChange("Change Font Size", () -> {
                        selectedClip.fontSize = val;
                        context.refreshTimelineUI();
                        context.saveProject();
                    }, () -> {
                        selectedClip.fontSize = oldVal;
                        context.refreshTimelineUI();
                        context.saveProject();
                    });
                } catch (Exception ignored) {}
            };
            text.getChildren().add(buildNumber(I18n.t("Font Size"), selectedClip.fontSize, Range.FONT_SIZE,
                    setFontSize));

            addTextStyleFields(text, selectedClip);
        }

        if (selectedClip.type == ClipType.EFFECT) {
            addEffectFields(fields, selectedClip);
        }

        if (selectedClip.type == ClipType.SCENE_3D) {   // everything in the scene has a window of its own
            VBox scene = section(fields, "3D scene");
            javafx.scene.control.Button edit = new javafx.scene.control.Button(I18n.t("Edit 3D scene..."));
            edit.setMaxWidth(Double.MAX_VALUE);
            edit.setOnAction(e -> Scene3dWindow.open(context, selectedClip));
            Label about = new Label(I18n.t("Objects, textures, lights, the camera and their keyframes are edited in a window of their own."));
            about.setWrapText(true);
            about.getStyleClass().add("text-muted");
            scene.getChildren().addAll(edit, about);
        }

        if (selectedClip.type != ClipType.EFFECT && selectedClip.type != ClipType.AUDIO && selectedClip.type != ClipType.SCENE_3D) {
            VBox transform = section(fields, "Transform", selectedClip, TRANSFORM_TYPES);
            addKeyframeableField(transform, I18n.t("Position X"), VideoProperties.ValueType.PosX, selectedClip);
            addKeyframeableField(transform, I18n.t("Position Y"), VideoProperties.ValueType.PosY, selectedClip);
            addKeyframeableField(transform, I18n.t("Rotation"), VideoProperties.ValueType.Rot, selectedClip);
            transform.getChildren().add(buildTogglePropertyField(I18n.t("Uniform Scale"), PropertyRanges.isUniformScale(),
                    PropertyRanges::setUniformScale));
            addKeyframeableField(transform, I18n.t("Scale X"), VideoProperties.ValueType.ScaleX, selectedClip);
            addKeyframeableField(transform, I18n.t("Scale Y"), VideoProperties.ValueType.ScaleY, selectedClip);
            addKeyframeableField(transform, I18n.t("Pivot X"), VideoProperties.ValueType.PivotX, selectedClip);
            addKeyframeableField(transform, I18n.t("Pivot Y"), VideoProperties.ValueType.PivotY, selectedClip);
            addHandleRows(transform, selectedClip);
            addPerspectiveRows(section(fields, "Perspective", selectedClip, VideoProperties.ValueType.PERSPECTIVE), selectedClip);

            VBox color = section(fields, "Color & Effects", selectedClip, COLOR_TYPES);
            addKeyframeableField(color, I18n.t("Opacity"), VideoProperties.ValueType.Opacity, selectedClip);
            addKeyframeableField(color, I18n.t("Speed"), VideoProperties.ValueType.Speed, selectedClip);
            addKeyframeableField(color, I18n.t("Hue"), VideoProperties.ValueType.Hue, selectedClip);
            addKeyframeableField(color, I18n.t("Saturation"), VideoProperties.ValueType.Saturation, selectedClip);
            addKeyframeableField(color, I18n.t("Brightness"), VideoProperties.ValueType.Brightness, selectedClip);
            addKeyframeableField(color, I18n.t("Temperature"), VideoProperties.ValueType.Temperature, selectedClip);
        }

        VBox toggles = section(fields, "Toggles");

        toggles.getChildren().add(buildTogglePropertyField(I18n.t("Lock for Template"), selectedClip.isLockedForTemplate, newValue -> {
            boolean oldVal = selectedClip.isLockedForTemplate;
            if (newValue == oldVal) return;
            context.executePropertyChange("Toggle Locking For Template", () -> {
                selectedClip.isLockedForTemplate = newValue;
                context.refreshTimelineUI();
                context.saveProject();
            }, () -> {
                selectedClip.isLockedForTemplate = oldVal;
                context.refreshTimelineUI();
                context.saveProject();
            });
        }));
        if (selectedClip.type == ClipType.TEXT) {
            toggles.getChildren().add(buildTogglePropertyField(I18n.t("Let template users change font and color"), selectedClip.allowTemplateStyle, newValue -> {
                boolean oldVal = selectedClip.allowTemplateStyle;
                if (newValue == oldVal) return;
                context.executePropertyChange("Toggle Template Text Style", () -> {
                    selectedClip.allowTemplateStyle = newValue;
                    context.saveProject();
                }, () -> {
                    selectedClip.allowTemplateStyle = oldVal;
                    context.saveProject();
                });
            }));
        }
        if (selectedClip.type == ClipType.VIDEO || selectedClip.type == ClipType.AUDIO) {
            toggles.getChildren().add(buildTogglePropertyField(I18n.t("Mute Audio"), selectedClip.isMute, newValue -> {
                boolean oldVal = selectedClip.isMute;
                if (newValue == oldVal) return;
                context.executePropertyChange("Toggle Mute", () -> {
                    selectedClip.isMute = newValue;
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    selectedClip.isMute = oldVal;
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            }));

            toggles.getChildren().add(buildTogglePropertyField(I18n.t("Reverse"), selectedClip.isReverse, newValue -> {
                boolean oldVal = selectedClip.isReverse;
                if (newValue == oldVal) return;
                context.executePropertyChange("Toggle Reverse", () -> {
                    selectedClip.isReverse = newValue;
                    context.applyReverse(selectedClip);
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    selectedClip.isReverse = oldVal;
                    context.applyReverse(selectedClip);
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            }));

            // "Processing xx%" while the reversed copy is being made (the same line the Motion tab shows for its features)
            reverseShown = selectedClip;
            reverseBusy = new Label();
            reverseBusy.getStyleClass().add("text-muted");
            reverseBusy.setStyle("-fx-font-size: 11px;");
            reverseBusy.setVisible(false);
            reverseBusy.setManaged(false);
            toggles.getChildren().add(reverseBusy);
            refreshReverseBusy();
        }

        getChildren().addAll(sectionTitle, fields);

        if (selectedClip.type != ClipType.EFFECT) {
            getChildren().add(buildScriptExportRow(selectedClip));
            getChildren().add(buildKeyframesSection(selectedClip));
        }
    }

    // ---- several clips -----------------------------------------------------------------------------------

    /** Every tab is there; one that suits none of the selected clips says why it is empty. */
    private void buildForSeveral(Clip primary, java.util.List<Clip> selection) {
        syncTabStrip(java.util.Arrays.asList(Tab.values()));
        if (activeTab != Tab.MASK) maskSection.suspend(primary);
        java.util.List<Clip> fit = new java.util.ArrayList<>();
        if (applies(activeTab, primary)) fit.add(primary);
        for (Clip c : selection) if (c != primary && applies(activeTab, c)) fit.add(c);
        if (activeTab == Tab.PROPERTIES) {
            getChildren().add(new MultiClipSection(context, selection, this::addSharedFields));
            return;
        }
        if (fit.isEmpty()) {
            maskSection.suspend(primary);
            Label why = new Label(I18n.t(whyEmpty(activeTab)));
            why.setWrapText(true);
            why.getStyleClass().add("inspector-empty-hint");
            VBox empty = new VBox(8, new FontIcon(activeTab.icon), why);
            empty.setAlignment(Pos.CENTER);
            empty.setPadding(new Insets(40, 12, 0, 12));
            getChildren().addAll(tabTitle(I18n.t(activeTab.title)), empty);
            return;
        }
        // The tab shows one clip: the first that already uses it, so its settings are there to change; the edits go to all.
        Clip shown = fit.get(0);
        for (Clip c : fit) if (uses(activeTab, c)) { shown = c; break; }
        buildTab(activeTab, shown);
        String count = fit.size() == selection.size() ? I18n.f("Changes apply to all %d selected clips. A \"-\" means they differ.", fit.size())
                : I18n.f("Changes apply to %d of the %d selected clips; this tab does not suit the others. A \"-\" means they differ.", fit.size(), selection.size());
        Label note = new Label(count);
        note.setWrapText(true);
        note.getStyleClass().add("text-muted");
        note.setStyle("-fx-font-size: 11px;");
        getChildren().add(1, note);
    }

    /** Has this clip something set in the tab already? */
    private static boolean uses(Tab tab, Clip clip) {
        return switch (tab) {
            case MASK -> clip.hasMasks();
            case EFFECT -> clip.clipEffect != null;
            case BACKGROUND -> clip.removeBackground || clip.chromaKeys != null && !clip.chromaKeys.isEmpty();
            case ADJUST -> clip.colorGrade != null;
            case MOTION -> clip.hasOpticalFlow() || clip.hasMotionBlur();
            case SPEED -> com.vanvatcorporation.doubleclips.SpeedCurveKeys.read(clip) != null;
            case ANIMATION -> AnimStrengthRow.moves(clip, true) || AnimStrengthRow.moves(clip, false);
            default -> true;
        };
    }

    private static String whyEmpty(Tab tab) {
        return switch (tab) {
            case AUDIO -> "None of the selected clips has sound, so there is nothing to change here.";
            case SPEED -> "Speed curves are for video and audio clips. None is selected.";
            case MOTION -> "Smooth slow-mo and motion blur follow the movement inside a video. No video clip is selected.";
            case ADJUST, BACKGROUND -> "This works on video and picture clips. None is selected.";
            default -> "This works on video, picture and text clips. None is selected.";
        };
    }

    /** The parts of the Properties tab only text or effect clips have, for all the selected ones together. */
    private void addSharedFields(VBox fields, Clip clip) {
        if (clip.type == ClipType.TEXT) addTextStyleFields(fields, clip);
        else if (clip.type == ClipType.EFFECT) addEffectFields(fields, clip);
    }

    // ---- the other tabs ---------------------------------------------------------------------------------

    private Label tabTitle(String text) {
        Label title = new Label(text);
        title.getStyleClass().add("inspector-title");
        return title;
    }

    private void buildTab(Tab tab, Clip clip) {
        switch (tab) {
            case AUDIO -> buildAudioTab(clip);
            case MASK -> buildMaskTab(clip);
            case ADJUST -> getChildren().addAll(tabTitle(I18n.t("Adjust")), colorSection.build(clip));
            case BLEND -> buildBlendTab(clip);
            case EFFECT -> buildClipEffectTab(clip);
            case BACKGROUND -> buildBackgroundTab(clip);
            case MOTION -> buildMotionTab(clip);
            case SPEED -> getChildren().addAll(tabTitle(I18n.t("Speed curve")), speedSection.build(clip));
            case ANIMATION -> buildAnimationTab(clip);
            default -> { }
        }
    }

    private void buildMaskTab(Clip clip) {
        getChildren().addAll(tabTitle(I18n.t("Mask")), maskSection.build(clip));
    }

    private void buildBlendTab(Clip clip) {
        getChildren().addAll(tabTitle(I18n.t("Blend")), blendSection.build(clip));
    }

    private void buildBackgroundTab(Clip clip) {
        getChildren().addAll(tabTitle(I18n.t("Background")), backgroundSection.build(clip));
    }

    private void buildMotionTab(Clip clip) {
        getChildren().addAll(tabTitle(I18n.t("Motion")), motionSection.build(clip));
    }

    /** A clip feature that is pre-processed moved (see ClipProcessingTracker): the Motion tab's "Processing xx%" lines follow. Call on the FX thread. */
    public void refreshProcessing() {
        motionSection.refreshProcessing();
        refreshReverseBusy();
    }

    /** The Reverse switch's own progress line (shown on the General tab); the clip it was built for is {@code reverseShown}. */
    private Clip reverseShown;
    private Label reverseBusy;

    private void refreshReverseBusy() {
        if (reverseBusy == null || reverseShown == null) return;
        ClipProcessingTracker.Job job = ClipProcessingTracker.get().find(reverseShown, ClipProcessingTracker.REVERSE);
        boolean busy = job != null;
        reverseBusy.setVisible(busy);
        reverseBusy.setManaged(busy);
        if (busy) reverseBusy.setText(I18n.f("Processing %s", ClipProcessingTracker.percent(job.progress())));
    }

    private void buildAudioTab(Clip clip) {
        getChildren().addAll(tabTitle(I18n.t("Audio")), audioSection.build(clip));
    }

    private void buildClipEffectTab(Clip clip) {
        getChildren().addAll(tabTitle(I18n.t("Effect")), buildModeSwitch(), clipEffectSection.build(clip));
    }

    /** In / out animations, the packs dialog, and the shortcut to the transition at this clip's end. */
    private void buildAnimationTab(Clip selectedClip) {
        VBox fields = new VBox(10, buildModeSwitch());     // how far the strengths go
        addAnimationFields(fields, selectedClip, ClipAnimation.Direction.IN);
        addAnimationFields(fields, selectedClip, ClipAnimation.Direction.OUT);
        Clip text = null;
        for (Clip c : anyPeers.of(selectedClip)) if (text == null && c.type == ClipType.TEXT) text = c;
        if (text != null) addTextAnimations(fields, text);
        fields.getChildren().add(buildButton(I18n.t("Animation packs..."), e -> {
            javafx.stage.Window owner = getScene() != null ? getScene().getWindow() : null;
            // the dropdowns re-read the registry once a pack was installed / updated / removed
            AnimationPackDialog.show(owner, () -> context.updatePropertiesPaneSoon());
        }, "import-media-button"));

        // The transition at this clip's end is one click away (it used to need a hunt for the small cube on the timeline).
        if (!anyPeers.several(selectedClip) && selectedClip.endTransition != null && context.getTransitionNextClip(selectedClip) != null) {
            fields.getChildren().add(buildTransitionShortcut(selectedClip));
        }
        getChildren().addAll(tabTitle(I18n.t("Animation")), fields);
    }

    private void addTextAnimations(VBox fields, Clip clip) {
        boolean moves = !AnimationChoices.NONE.equals(AnimationChoices.normalize(clip.inAnimation == null ? null : clip.inAnimation.type))
                || !AnimationChoices.NONE.equals(AnimationChoices.normalize(clip.outAnimation == null ? null : clip.outAnimation.type));
        if (moves || clip.effectiveTextStyle().unitMode != null) addTextUnitAnimationFields(fields, clip);
        addTextAnimationSection(fields, clip);
    }

    // ---- transitions: the panel of a selected transition, and the shortcut on its clip A ---------------------------

    /** The panel of a selected transition: which two clips it joins, then its type / timing / duration. */
    private void buildTransitionPanel(Clip clipA) {
        Label title = new Label(I18n.t("Transition"));
        title.getStyleClass().add("text-bold");
        title.setStyle("-fx-font-size: 16px;");
        Clip clipB = context.getTransitionNextClip(clipA);
        Label between = new Label(clipA.getClipName() + "  \u2192  " + (clipB != null ? clipB.getClipName() : "?"));
        between.getStyleClass().add("text-muted");
        between.setWrapText(true);
        getChildren().addAll(title, between, buildModeSwitch(), buildTransitionSection(clipA), buildApplyToAll(clipA));
    }

    /**
     * "Apply to all": gives every other transition on this track the look of this one (style, duration, mode, style settings),
     * as one undo step; the checkbox widens it to every track. Each transition stays its own object, so a later edit of one
     * never changes another.
     */
    private VBox buildApplyToAll(Clip clipA) {
        VBox box = new VBox(6);
        box.setPadding(new Insets(12, 0, 0, 0));
        CheckBox allTracks = new CheckBox(I18n.t("Include the other tracks"));
        Label count = new Label();
        count.getStyleClass().add("text-muted");
        count.setStyle("-fx-font-size: 11px;");
        Button apply = buildButton(I18n.t("Apply to all"), null, "tool-button");
        apply.setMaxWidth(Double.MAX_VALUE);

        Runnable refresh = () -> {
            int n = otherTransitions(clipA, allTracks.isSelected()).size();
            count.setText(I18n.f("Applies to %d other transition(s)", n));
            apply.setDisable(n == 0);
        };
        allTracks.setOnAction(e -> refresh.run());
        apply.setOnAction(e -> {
            final java.util.List<Clip> owners = otherTransitions(clipA, allTracks.isSelected());
            if (owners.isEmpty() || clipA.endTransition == null) return;
            final com.vanvatcorporation.doubleclips.TransitionLook look = com.vanvatcorporation.doubleclips.TransitionLook.of(clipA.endTransition);
            final java.util.List<TransitionClip> targets = new java.util.ArrayList<>();
            final java.util.List<com.vanvatcorporation.doubleclips.TransitionLook> before = new java.util.ArrayList<>();
            // What fits between each target's own clips (in the mode being applied): a short pair gets a shorter blend.
            final float[] limits = new float[owners.size()];
            for (int i = 0; i < owners.size(); i++) {
                Clip a = owners.get(i);
                Clip b = context.getTransitionNextClip(a);
                targets.add(a.endTransition);
                before.add(com.vanvatcorporation.doubleclips.TransitionLook.of(a.endTransition));
                limits[i] = clipA.endTransition.maxDuration(a.duration, b != null ? b.duration : a.duration);
            }
            context.executePropertyChange("Apply transition to all", () -> {
                for (int i = 0; i < targets.size(); i++) look.applyTo(targets.get(i), limits[i]);
                context.saveProject();
                context.updatePropertiesPane();
            }, () -> {
                for (int i = 0; i < targets.size(); i++) before.get(i).applyTo(targets.get(i));
                context.saveProject();
                context.updatePropertiesPane();
            });
        });
        refresh.run();
        Label fitNote = new Label(I18n.t("Durations longer than a clip are shortened to fit."));
        fitNote.getStyleClass().add("text-muted");
        fitNote.setStyle("-fx-font-size: 11px;");
        fitNote.setWrapText(true);
        box.getChildren().addAll(buildSectionDivider(I18n.t("Apply to all")), apply, allTracks, count, fitNote);
        return box;
    }

    /** The clips (other than {@code source}) whose end transition sits between two touching clips: on its track, or on every track. */
    private java.util.List<Clip> otherTransitions(Clip source, boolean allTracks) {
        java.util.List<Clip> out = new java.util.ArrayList<>();
        Timeline timeline = context.getTimeline();
        if (timeline == null) return out;
        for (int i = 0; i < timeline.tracks.size(); i++) {
            if (!allTracks && i != source.trackIndex) continue;
            for (Clip c : timeline.tracks.get(i).clips) {
                if (c == source || c.endTransition == null) continue;
                if (context.getTransitionNextClip(c) == null) continue;   // nothing touches its end: no knot, no transition
                out.add(c);
            }
        }
        return out;
    }

    /** On clip A: "Into <B>" and a button showing the transition's summary that selects it. */
    private VBox buildTransitionShortcut(Clip clipA) {
        VBox box = new VBox(4);
        box.getChildren().add(buildSectionDivider(I18n.t("Transition")));
        Clip clipB = context.getTransitionNextClip(clipA);
        Label into = new Label(I18n.f("Into \"%s\"", clipB != null ? clipB.getClipName() : "?"));
        into.getStyleClass().add("text-muted");
        into.setStyle("-fx-font-size: 11px;");
        Button open = buildButton(com.vanvatcorporation.doubleclips.TransitionSummary.of(clipA.endTransition) + "   \u203A", e -> context.selectTransition(clipA), "tool-button");
        open.setMaxWidth(Double.MAX_VALUE);
        box.getChildren().addAll(into, open);
        return box;
    }

    // ---- effect clips: which effect, and how strong ---------------------------------------------------------

    /**
     * An effect clip is an adjustment layer: it filters everything on the tracks above it for as long as it lasts.
     * Here: the effect (opens the tile picker with looping previews) and, for effects that have one, its strength.
     */
    private void addEffectFields(VBox parent, Clip clip) {
        EffectTemplate fx = clip.effect;
        if (fx == null) return;
        com.vanvatcorporation.doubleclips.EffectCatalog.Style style = com.vanvatcorporation.doubleclips.EffectCatalog.find(fx.style);

        VBox fields = section(parent, "Effect");
        Label label = new Label(I18n.t("Effect"));
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        Button open = buildButton((effectPeers.mixed(clip, c -> c.effect.style) ? ClipPeers.MIXED : style != null ? style.title : fx.style) + "   \u25B8", e -> showEffectBrowser(clip), "tool-button");
        open.setMaxWidth(Double.MAX_VALUE);
        fields.getChildren().add(new VBox(4, label, open));

        if (style == null) {
            Label note = new Label(I18n.t("This effect comes from a newer version of the app, so it isn't drawn here. Pick another to replace it."));
            note.setWrapText(true);
            note.getStyleClass().add("text-muted");
            note.setStyle("-fx-font-size: 11px;");
            fields.getChildren().add(note);
            return;
        }

        // The strength, with its keyframe diamond (see EffectStrengthRow).
        if (style.hasIntensity()) {
            fields.getChildren().add(effectStrengthRow.build(clip, style));
        }

        Label hint = new Label(I18n.t("Filters everything on the tracks above this one while it lasts. Clips on tracks below it are drawn over the result. Drawn by the OpenGL engine."));
        hint.setWrapText(true);
        hint.getStyleClass().add("text-muted");
        hint.setStyle("-fx-font-size: 11px;");
        fields.getChildren().add(hint);
    }

    /** One undo step: swaps the clip's whole effect (and its name, which is the effect's title) and back. */
    private void commitEffect(Clip clip, String undoName, EffectTemplate after, String newName) {
        final EffectTemplate before = new EffectTemplate(clip.effect);
        final String nameBefore = clip.getClipName();
        final EffectTemplate next = new EffectTemplate(after);
        context.executePropertyChange(undoName, () -> {
            clip.effect = new EffectTemplate(next);
            clip.setClipName(newName);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        }, () -> {
            clip.effect = new EffectTemplate(before);
            clip.setClipName(nameBefore);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        });
    }

    private void showEffectBrowser(Clip clip) {
        java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile> tiles = new java.util.ArrayList<>();
        for (com.vanvatcorporation.doubleclips.EffectCatalog.Style st : com.vanvatcorporation.doubleclips.EffectCatalog.styles()) {
            java.util.Set<String> engines = new java.util.LinkedHashSet<>();
            for (String engine : st.engines()) {
                engines.add(com.vanvatcorporation.doubleclips.EffectCatalog.ENGINE_FFMPEG.equals(engine)
                        ? com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.ENGINE_FFMPEG
                        : com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.ENGINE_OPENGL);
            }
            tiles.add(new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile(st.key, st.title, st.author, engines,
                    () -> context.tilePreviews().effectStill(st.key, 1f),
                    false,
                    () -> context.tilePreviews().effectLoop(st.key, 1f)));
        }
        java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section> sections = new java.util.ArrayList<>();
        sections.add(new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section(I18n.t("Effects"), tiles));
        javafx.stage.Window owner = getScene() != null ? getScene().getWindow() : null;
        com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.show(owner, I18n.t("Effect"), sections, effectPeers.text(clip, c -> c.effect.style),
                new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Listener() {
                    @Override
                    public void onPick(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
                        com.vanvatcorporation.doubleclips.EffectCatalog.Style chosen = com.vanvatcorporation.doubleclips.EffectCatalog.find(tile.id);
                        if (chosen == null) return;
                        effectPeers.each(clip, c -> {
                            if (chosen.key.equals(c.effect.style)) return;
                            EffectTemplate after = new EffectTemplate(c.effect);
                            after.style = chosen.key;
                            after.params = null; // another effect starts at its own default strength
                            commitEffect(c, "Change Effect", after, chosen.title);
                        });
                    }

                    @Override
                    public boolean onDelete(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
                        return false;
                    }
                }, null, null);
    }

    // ---- text style: font, bold / italic / alignment, colour, outline ---------------------------

    /** One entry of the font dropdown: the default, an imported font file, or an installed family. */
    private static final class FontChoice {
        final String label;
        final String family;   // null = the default font
        final String file;     // file name in the project's Fonts folder, or null

        FontChoice(String label, String family, String file) {
            this.label = label;
            this.family = family;
            this.file = file;
        }

        boolean matches(TextStyleData d) {
            if (file != null) return file.equals(d.fontFile);
            return d.fontFile == null && java.util.Objects.equals(family, emptyToNull(d.fontName));
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    /**
     * Changes the clip's text style as ONE undo step: {@code change} is applied to a copy, and the whole
     * style is swapped in (and back on undo). A clip from before text styles gets one built from its old
     * settings the first time, so it keeps looking the same. Changing a value by hand makes the look
     * "Custom" (it forgets which preset it came from) and keeps Android's spelling of it in step.
     */
    private void editTextStyle(Clip clip, String undoName, java.util.function.Consumer<TextStyleData> change) {
        textPeers.each(clip, c -> editOneTextStyle(c, undoName, change));
    }

    private void editOneTextStyle(Clip clip, String undoName, java.util.function.Consumer<TextStyleData> change) {
        TextStyleData before = new TextStyleData(clip.effectiveTextStyle());
        TextStyleData after = new TextStyleData(before);
        change.accept(after);
        if (before.sameAs(after)) return;
        after.clearPreset();
        after.withAndroidFields();
        commitTextStyle(clip, undoName, after, null, null);
    }

    /**
     * Puts {@code after} on the clip as one undo step; {@code inSlot} / {@code outSlot}, when not null, replace the
     * clip's In / Out animation in the same step (a preset can name them).
     */
    private void commitTextStyle(Clip clip, String undoName, TextStyleData after,
                                 com.vanvatcorporation.doubleclips.data.editing.AnimationClip inSlot,
                                 com.vanvatcorporation.doubleclips.data.editing.AnimationClip outSlot) {
        final TextStyleData before = new TextStyleData(clip.effectiveTextStyle());
        final com.vanvatcorporation.doubleclips.data.editing.AnimationClip inBefore = clip.inAnimation == null ? null
                : new com.vanvatcorporation.doubleclips.data.editing.AnimationClip(clip.inAnimation);
        final com.vanvatcorporation.doubleclips.data.editing.AnimationClip outBefore = clip.outAnimation == null ? null
                : new com.vanvatcorporation.doubleclips.data.editing.AnimationClip(clip.outAnimation);
        final TextStyleData next = new TextStyleData(after);
        context.executePropertyChange(undoName, () -> {
            clip.textStyle = new TextStyleData(next);
            if (inSlot != null) clip.inAnimation = new com.vanvatcorporation.doubleclips.data.editing.AnimationClip(inSlot);
            if (outSlot != null) clip.outAnimation = new com.vanvatcorporation.doubleclips.data.editing.AnimationClip(outSlot);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        }, () -> {
            clip.textStyle = new TextStyleData(before);
            clip.inAnimation = inBefore == null ? null : new com.vanvatcorporation.doubleclips.data.editing.AnimationClip(inBefore);
            clip.outAnimation = outBefore == null ? null : new com.vanvatcorporation.doubleclips.data.editing.AnimationClip(outBefore);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        });
    }

    private boolean textMixed(Clip clip, java.util.function.Function<TextStyleData, ?> value) { return textPeers.mixed(clip, c -> value.apply(c.effectiveTextStyle())); }

    // ---- style presets ----------------------------------------------------------------------------

    private static javafx.scene.image.Image thumbnailImage(TextStyleData preset, String fontsDir) {
        com.vanvatcorporation.doubleclips.TextPresetThumbnail.Pixels px = com.vanvatcorporation.doubleclips.TextPresetThumbnail.render(
                preset, null, fontsDir, com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.TILE_WIDTH,
                com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.PICTURE_HEIGHT);
        javafx.scene.image.WritableImage image = new javafx.scene.image.WritableImage(px.width, px.height);
        image.getPixelWriter().setPixels(0, 0, px.width, px.height, javafx.scene.image.PixelFormat.getIntArgbInstance(), px.argb, 0, px.width);
        return image;
    }

    private static java.util.Set<String> enginesOf(TextStyleData d) {
        java.util.Set<String> engines = new java.util.LinkedHashSet<>();
        if (d.supportsEngine(TextStyleData.ENGINE_FFMPEG)) engines.add(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.ENGINE_FFMPEG);
        if (d.supportsEngine(TextStyleData.ENGINE_OPENGL)) engines.add(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.ENGINE_OPENGL);
        return engines;
    }

    /** "Style: <name> >" - the preset the look came from, or Custom; opens the tile browser. */
    private void addStylePresetRow(VBox fields, Clip clip) {
        TextStyleData d = clip.effectiveTextStyle();
        Label label = new Label(I18n.t("Style"));
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        Button open = buildButton(textPeers.text(clip, c -> com.vanvatcorporation.doubleclips.TextPresets.labelOf(c.effectiveTextStyle())) + "   \u25B8", e -> showStyleBrowser(clip), "tool-button");
        open.setMaxWidth(Double.MAX_VALUE);
        fields.getChildren().add(new VBox(4, label, open));
    }

    private void showStyleBrowser(Clip clip) {
        com.vanvatcorporation.doubleclips.TextPresetLibrary library = com.vanvatcorporation.doubleclips.TextPresetLibrary.shared();
        String fontsDir = com.vanvatcorporation.doubleclips.TextStyle.fontsDirOf(context.getProject());
        java.util.List<TextStyleData> builtIns = com.vanvatcorporation.doubleclips.TextPresets.builtIns();
        java.util.List<TextStyleData> mine = library.load();
        java.util.List<TextStyleData> everything = new java.util.ArrayList<>(builtIns);
        everything.addAll(mine);

        java.util.function.Function<TextStyleData, com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile> tileOf = d ->
                new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile(d.id, d.name, d.author, enginesOf(d),
                        () -> thumbnailImage(d, fontsDir), com.vanvatcorporation.doubleclips.TextPresetLibrary.isUserStyle(d), null);
        java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile> builtInTiles = new java.util.ArrayList<>();
        for (TextStyleData d : builtIns) builtInTiles.add(tileOf.apply(d));
        java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile> myTiles = new java.util.ArrayList<>();
        for (TextStyleData d : mine) myTiles.add(tileOf.apply(d));
        java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section> sections = new java.util.ArrayList<>();
        sections.add(new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section(I18n.t("Styles"), builtInTiles));
        sections.add(new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section(I18n.t("My styles"), myTiles));

        javafx.stage.Window owner = getScene() != null ? getScene().getWindow() : null;
        com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.show(owner, I18n.t("Text style"), sections, textMixed(clip, s -> String.valueOf(s.id)) ? ClipPeers.MIXED : clip.effectiveTextStyle().id,
                new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Listener() {
                    @Override
                    public void onPick(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
                        TextStyleData preset = com.vanvatcorporation.doubleclips.TextPresets.find(everything, tile.id);
                        if (preset != null) textPeers.each(clip, c -> applyStylePreset(c, preset));
                    }

                    @Override
                    public boolean onDelete(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
                        try {
                            library.delete(tile.id);
                            return true;
                        } catch (java.io.IOException ex) {
                            Alert alert = new Alert(Alert.AlertType.ERROR, I18n.f("Could not delete the style: %s", ex.getMessage()));
                            alert.initOwner(owner);
                            alert.showAndWait();
                            return false;
                        }
                    }
                },
                textPeers.several(clip) ? null : I18n.t("Save current look as a style..."), textPeers.several(clip) ? null : () -> saveCurrentLookAsStyle(clip, owner));
    }

    /** Puts a preset on the clip (its look and, if it names them, its In / Out animations) as one undo step. */
    private void applyStylePreset(Clip clip, TextStyleData preset) {
        TextStyleData after = com.vanvatcorporation.doubleclips.TextPresets.apply(clip.effectiveTextStyle(), preset);
        java.util.function.Predicate<String> installed = id -> com.vanvatcorporation.doubleclips.ClipAnimationLoader.get(id) != null;
        commitTextStyle(clip, "Apply Text Style", after,
                com.vanvatcorporation.doubleclips.TextPresets.slotFor(clip.inAnimation, after.inAnimationId, installed),
                com.vanvatcorporation.doubleclips.TextPresets.slotFor(clip.outAnimation, after.outAnimationId, installed));
    }

    private void saveCurrentLookAsStyle(Clip clip, javafx.stage.Window owner) {
        javafx.scene.control.TextInputDialog ask = new javafx.scene.control.TextInputDialog("My style");
        ask.initOwner(owner);
        ask.setTitle(I18n.t("Save style"));
        ask.setHeaderText(I18n.t("Name this style"));
        ask.setContentText(I18n.t("Name:"));
        java.util.Optional<String> name = ask.showAndWait();
        if (!name.isPresent()) return;
        try {
            TextStyleData look = new TextStyleData(clip.effectiveTextStyle());
            // The saved style also takes this clip's In / Out animations if it animates per unit, as the built-in animated ones do.
            if (look.unitMode != null) {
                look.inAnimationId = clip.inAnimation != null && !"none".equals(clip.inAnimation.type) ? clip.inAnimation.type : null;
                look.outAnimationId = clip.outAnimation != null && !"none".equals(clip.outAnimation.type) ? clip.outAnimation.type : null;
            }
            TextStyleData saved = com.vanvatcorporation.doubleclips.TextPresetLibrary.shared().save(look, name.get());
            // The clip now IS that style.
            TextStyleData marked = new TextStyleData(clip.effectiveTextStyle());
            marked.id = saved.id;
            marked.name = saved.name;
            marked.author = saved.author;
            marked.withAndroidFields();
            commitTextStyle(clip, "Save Text Style", marked, null, null);
        } catch (java.io.IOException ex) {
            Alert alert = new Alert(Alert.AlertType.ERROR, I18n.f("Could not save the style: %s", ex.getMessage()));
            alert.initOwner(owner);
            alert.showAndWait();
        }
    }

    private static String numberText(float v) {
        return v == Math.rint(v) ? String.valueOf((int) v) : String.valueOf(v);
    }

    /** A labelled number box that clamps to [min, max] and edits one style field. */
    private VBox styleNumberField(Clip clip, String label, java.util.function.Function<TextStyleData, Float> get, float min, float max, String undoName,
                                  java.util.function.BiConsumer<TextStyleData, Float> setter) {
        Consumer<String> apply = text -> {
            try {
                float v = Math.max(min, Math.min(max, Float.parseFloat(text.trim())));
                editTextStyle(clip, undoName, d -> setter.accept(d, v));
            } catch (NumberFormatException ignored) {}
        };
        float value = get.apply(clip.effectiveTextStyle());
        boolean mixed = textMixed(clip, get);
        if (PropertyRanges.isAdvanced()) return buildPropertyField(label, mixed ? ClipPeers.MIXED : numberText(value), apply);
        PropertySlider slider = new PropertySlider(label, value, min, max, 0, null, v -> apply.accept(String.valueOf(v)));
        if (mixed) slider.showMixed();
        return slider;
    }

    private void addSectionLabel(VBox fields, String label) {
        Label heading = new Label(label);
        heading.getStyleClass().add("text-muted");
        heading.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-padding: 8 0 0 0;");
        fields.getChildren().add(heading);
    }

    private void addTextStyleFields(VBox fields, Clip clip) {
        TextStyleData d = clip.effectiveTextStyle();

        addStylePresetRow(fields, clip);

        // Font
        VBox fontBox = new VBox(4);
        Label fontLabel = new Label(I18n.t("Font"));
        fontLabel.getStyleClass().add("text-muted");
        fontLabel.setStyle("-fx-font-size: 11px;");
        ComboBox<FontChoice> fontCombo = new ComboBox<>();
        java.util.List<FontChoice> choices = fontChoices(clip);
        fontCombo.getItems().addAll(choices);
        fontCombo.setPromptText(ClipPeers.MIXED);
        final boolean fonts = textMixed(clip, s -> s.fontFile + "|" + emptyToNull(s.fontName));
        for (FontChoice c : choices) {
            if (!fonts && c.matches(d)) {
                fontCombo.setValue(c);
                break;
            }
        }
        fontCombo.setMaxWidth(Double.MAX_VALUE);
        // Set AFTER the initial value: showing a clip must not count as the user picking a font.
        fontCombo.setOnAction(e -> {
            FontChoice chosen = fontCombo.getValue();
            if (chosen == null || !fonts && chosen.matches(clip.effectiveTextStyle())) return;
            setFont(clip, chosen.family, chosen.file);
        });
        fontBox.getChildren().addAll(fontLabel, fontCombo);
        fields.getChildren().add(fontBox);
        fields.getChildren().add(buildButton(I18n.t("Import font..."), e -> importFont(clip), "tool-button"));

        // Bold / italic / alignment
        HBox styleRow = new HBox(8);
        styleRow.setAlignment(Pos.CENTER_LEFT);
        ToggleButton bold = new ToggleButton("B");
        bold.setStyle("-fx-font-weight: bold;");
        bold.setSelected(d.bold && !textMixed(clip, s -> s.bold));
        bold.setOnAction(e -> { boolean on = bold.isSelected(); editTextStyle(clip, "Change Text Bold", s -> s.bold = on); });
        ToggleButton italic = new ToggleButton("I");
        italic.setStyle("-fx-font-style: italic;");
        italic.setSelected(d.italic && !textMixed(clip, s -> s.italic));
        italic.setOnAction(e -> { boolean on = italic.isSelected(); editTextStyle(clip, "Change Text Italic", s -> s.italic = on); });
        Region gap = new Region();
        gap.setMinWidth(12);
        // Alignment: one of three, never none
        ToggleGroup alignGroup = new ToggleGroup();
        String[] alignNames = {"Left", "Center", "Right"};
        HBox alignRow = new HBox(4);
        for (int i = 0; i < alignNames.length; i++) {
            final int value = i;
            ToggleButton t = new ToggleButton(I18n.t(alignNames[i]));
            t.setToggleGroup(alignGroup);
            t.setSelected(d.alignmentIndex() == value && !textMixed(clip, TextStyleData::alignmentIndex));
            t.setOnAction(e -> {
                if (!t.isSelected()) { t.setSelected(true); return; } // clicking the active one must not clear it
                editTextStyle(clip, "Change Text Alignment", s -> s.setAlignmentIndex(value));
            });
            alignRow.getChildren().add(t);
        }
        styleRow.getChildren().addAll(bold, italic, gap, alignRow);
        fields.getChildren().add(styleRow);

        // Colour
        fields.getChildren().add(buildColorField(I18n.t("Color"), textMixed(clip, s -> String.valueOf(s.colorHex).toUpperCase(java.util.Locale.ROOT)), d.colorHex, "#FFFFFF", hex ->
                editTextStyle(clip, "Change Text Color", s -> s.colorHex = hex)));

        // Spacing (ranges as on iOS)
        addSectionLabel(fields, I18n.t("Spacing"));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Letters"), s -> s.letterSpacing, -5f, 30f, "Change Letter Spacing", (s, v) -> s.letterSpacing = v));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Lines"), s -> s.lineSpacing, -10f, 60f, "Change Line Spacing", (s, v) -> s.lineSpacing = v));
        String wrapText = textPeers.text(clip, c -> c.effectiveTextStyle().wrapWidth < 0f ? I18n.t("clip width") : numberText(Math.round(c.effectiveTextStyle().wrapWidth * 100f)));
        fields.getChildren().add(buildPropertyField(I18n.t("Wrap at (% of canvas, 0 = off)"), wrapText, text -> {
            try {
                float pct = Math.max(0f, Math.min(100f, Float.parseFloat(text.trim())));
                editTextStyle(clip, "Change Text Wrap", s -> s.wrapWidth = pct / 100f);
            } catch (NumberFormatException ignored) {}
        }));

        // Outline
        addSectionLabel(fields, I18n.t("Outline"));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Width"), s -> s.outlineWidth, 0f, 24f, "Change Text Outline Width", (s, v) -> s.outlineWidth = v));
        fields.getChildren().add(buildColorField(I18n.t("Outline Color"), textMixed(clip, s -> String.valueOf(s.outlineColorHex).toUpperCase(java.util.Locale.ROOT)), d.outlineColorHex, "#000000", hex ->
                editTextStyle(clip, "Change Text Outline Color", s -> s.outlineColorHex = hex)));

        // Shadow
        addSectionLabel(fields, I18n.t("Shadow"));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Blur"), s -> s.shadowBlur, 0f, 40f, "Change Shadow Blur", (s, v) -> s.shadowBlur = v));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Offset X"), s -> s.shadowOffsetX, -40f, 40f, "Change Shadow Offset", (s, v) -> s.shadowOffsetX = v));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Offset Y"), s -> s.shadowOffsetY, -40f, 40f, "Change Shadow Offset", (s, v) -> s.shadowOffsetY = v));
        fields.getChildren().add(buildColorField(I18n.t("Shadow Color"), textMixed(clip, s -> String.valueOf(s.shadowColorHex).toUpperCase(java.util.Locale.ROOT)), d.shadowColorHex, "#00000099", hex ->
                editTextStyle(clip, "Change Shadow Color", s -> s.shadowColorHex = hex)));

        // Background box
        addSectionLabel(fields, I18n.t("Background box"));
        fields.getChildren().add(buildColorField(I18n.t("Box Color (transparent = no box)"), textMixed(clip, s -> String.valueOf(s.backgroundColorHex).toUpperCase(java.util.Locale.ROOT)), d.backgroundColorHex, "#00000000", hex ->
                editTextStyle(clip, "Change Box Color", s -> s.backgroundColorHex = hex)));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Padding"), s -> s.backgroundPadding, 0f, 80f, "Change Box Padding", (s, v) -> s.backgroundPadding = v));
        fields.getChildren().add(styleNumberField(clip, I18n.t("Corners"), s -> s.backgroundRadius, 0f, 80f, "Change Box Corners", (s, v) -> s.backgroundRadius = v));

    }

    private static final String[] UNIT_LABELS = {"Whole text", "Character", "Word", "Line"};
    private static final String[] UNIT_VALUES = {null, "CHARACTER", "WORD", "LINE"};
    private static final String[] ORDER_LABELS = {"Forward", "Reverse", "Centre out", "Random"};
    private static final String[] ORDER_VALUES = {null, "REVERSE", "CENTER_OUT", "RANDOM"};

    /** The index of {@code value} in {@code values} (null counts as the first entry); 0 for anything unknown. */
    private static int indexOfValue(String[] values, String value) {
        if (value == null || value.isEmpty()) return 0;
        for (int i = 1; i < values.length; i++) if (values[i].equals(value)) return i;
        return 0;
    }

    /**
     * Per-character / word / line animation: the clip's own In / Out animation is played on each unit in turn
     * instead of on the whole text. OpenGL render engine only (FFmpeg's drawtext can't do it).
     */
    private void addTextUnitAnimationFields(VBox fields, Clip clip) {
        TextStyleData d = clip.effectiveTextStyle();
        addSectionLabel(fields, I18n.t("Clip animation on the text"));

        ComboBox<String> unitCombo = new ComboBox<>();
        unitCombo.getItems().addAll(I18n.all(UNIT_LABELS));
        unitCombo.setPromptText(ClipPeers.MIXED);
        if (!textMixed(clip, s -> indexOfValue(UNIT_VALUES, s.unitMode))) unitCombo.getSelectionModel().select(indexOfValue(UNIT_VALUES, d.unitMode));
        unitCombo.setMaxWidth(Double.MAX_VALUE);
        unitCombo.setOnAction(e -> {
            int i = unitCombo.getSelectionModel().getSelectedIndex();
            if (i < 0) return;
            editTextStyle(clip, "Change Text Animation Unit", s -> s.unitMode = UNIT_VALUES[i]);
        });
        fields.getChildren().add(new VBox(4, new Label(I18n.t("Animate by")), unitCombo));

        if (d.unitMode == null || d.unitMode.isEmpty()) return; // the rest only matters once a unit is chosen

        fields.getChildren().add(buildPropertyField(I18n.t("Stagger (%)"), textPeers.text(clip, c -> { float s = c.effectiveTextStyle().stagger; return String.valueOf(Math.round((s > 0f ? s : com.vanvatcorporation.doubleclips.OpenGLEdit.DEFAULT_TEXT_STAGGER) * 100f)); }), newValue -> {
            try {
                float pct = Math.max(5f, Math.min(95f, Float.parseFloat(newValue.trim())));
                editTextStyle(clip, "Change Text Stagger", s -> s.stagger = pct / 100f);
            } catch (NumberFormatException ignored) {}
        }));

        ComboBox<String> orderCombo = new ComboBox<>();
        orderCombo.getItems().addAll(I18n.all(ORDER_LABELS));
        orderCombo.setPromptText(ClipPeers.MIXED);
        if (!textMixed(clip, s -> indexOfValue(ORDER_VALUES, s.unitOrder))) orderCombo.getSelectionModel().select(indexOfValue(ORDER_VALUES, d.unitOrder));
        orderCombo.setMaxWidth(Double.MAX_VALUE);
        orderCombo.setOnAction(e -> {
            int i = orderCombo.getSelectionModel().getSelectedIndex();
            if (i < 0) return;
            editTextStyle(clip, "Change Text Animation Order", s -> s.unitOrder = ORDER_VALUES[i]);
        });
        fields.getChildren().add(new VBox(4, new Label(I18n.t("Order")), orderCombo));

        String note = I18n.t("Plays this clip's In and Out animation on each unit in turn. Needs the OpenGL render engine; FFmpeg export animates the text as one block.");
        Label hint = new Label(note);
        hint.setWrapText(true);
        hint.getStyleClass().add("text-muted");
        hint.setStyle("-fx-font-size: 11px;");
        fields.getChildren().add(hint);
    }

    /** A label and a color picker; reports "#RRGGBB" (or "#RRGGBBAA" when translucent) when the user picks one. */
    private VBox buildColorField(String label, boolean mixed, String hex, String defaultHex, Consumer<String> onPicked) {
        VBox box = new VBox(4);
        Label lbl = new Label(label);
        lbl.getStyleClass().add("text-muted");
        lbl.setStyle("-fx-font-size: 11px;");
        ClipPeers.mark(lbl, mixed);
        Color initial;
        try {
            initial = Color.web(hex != null ? hex : defaultHex);
        } catch (IllegalArgumentException ex) {
            initial = Color.web(defaultHex);
        }
        ColorPicker picker = new ColorPicker(mixed ? null : initial); // no colour chosen yet: picking any one counts
        picker.setMaxWidth(Double.MAX_VALUE);
        picker.setOnAction(e -> {
            Color c = picker.getValue();
            if (c == null) return;
            String rgb = String.format("#%02X%02X%02X",
                    Math.round(c.getRed() * 255), Math.round(c.getGreen() * 255), Math.round(c.getBlue() * 255));
            // "#RRGGBBAA" when not fully opaque (the iOS format), so shadows and boxes can be translucent
            onPicked.accept(c.getOpacity() >= 0.999 ? rgb : rgb + String.format("%02X", Math.round(c.getOpacity() * 255)));
        });
        box.getChildren().addAll(lbl, picker);
        return box;
    }

    /** One undoable change of a text property, then redraw, save and refresh the panel (so undo shows in the controls). */
    private <T> void setTextProperty(String name, T oldVal, T newVal, Consumer<T> setter) {
        if (java.util.Objects.equals(oldVal, newVal)) return;
        context.executePropertyChange(name, () -> {
            setter.accept(newVal);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        }, () -> {
            setter.accept(oldVal);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        });
    }

    /** Picking a font sets family and file together, as one undo step. */
    private void setFont(Clip clip, String family, String file) {
        editTextStyle(clip, "Change Font", d -> {
            d.fontName = family == null ? "" : family;
            d.fontFile = file;
        });
    }

    /** The dropdown's entries: default, this project's imported fonts, then every installed family. */
    private java.util.List<FontChoice> fontChoices(Clip clip) {
        java.util.List<FontChoice> choices = new java.util.ArrayList<>();
        choices.add(new FontChoice(I18n.t("Default"), null, null));

        java.util.List<String> importedNames = new java.util.ArrayList<>();
        String dir = com.vanvatcorporation.doubleclips.TextStyle.fontsDirOf(context.getProject());
        java.io.File[] imported = dir == null ? null : new java.io.File(dir).listFiles((d, n) -> {
            String lower = n.toLowerCase();
            return lower.endsWith(".ttf") || lower.endsWith(".otf");
        });
        if (imported != null) {
            java.util.Arrays.sort(imported);
            for (java.io.File f : imported) {
                choices.add(new FontChoice(f.getName() + "  (imported)", null, f.getName()));
                importedNames.add(f.getName());
            }
        }
        // A font the clip uses but this computer doesn't have stays selectable, so opening a project never drops it.
        TextStyleData current = clip.effectiveTextStyle();
        if (current.fontFile != null && !importedNames.contains(current.fontFile)) {
            choices.add(new FontChoice(current.fontFile + "  (missing)", null, current.fontFile));
        }
        java.util.List<String> families = javafx.scene.text.Font.getFamilies();
        for (String family : families) choices.add(new FontChoice(family, family, null));
        String wanted = emptyToNull(current.fontName);
        if (current.fontFile == null && wanted != null && !families.contains(wanted)) {
            choices.add(new FontChoice(I18n.f("%s (not installed)", wanted), wanted, null));
        }
        return choices;
    }

    /** Lets the user pick a .ttf/.otf, copies it into the project's Fonts folder, and uses it for this clip. */
    private void importFont(Clip clip) {
        javafx.stage.Window owner = getScene() != null ? getScene().getWindow() : null;
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle(I18n.t("Import font"));
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(I18n.t("Fonts (*.ttf, *.otf)"), "*.ttf", "*.otf"));
        java.io.File picked = chooser.showOpenDialog(owner);
        if (picked == null) return;

        if (!com.vanvatcorporation.doubleclips.TextLayoutEngine.isLoadableFont(picked)) {
            Alert alert = new Alert(Alert.AlertType.ERROR, I18n.t("That file isn't a font this editor can read."));
            alert.initOwner(owner);
            alert.showAndWait();
            return;
        }
        String dir = com.vanvatcorporation.doubleclips.TextStyle.fontsDirOf(context.getProject());
        if (dir == null) return;
        try {
            java.io.File folder = new java.io.File(dir);
            if (!folder.isDirectory() && !folder.mkdirs()) throw new java.io.IOException("could not create " + folder);
            // Never overwrite: another clip may use a different font that happens to share the file name.
            String name = picked.getName();
            java.io.File target = new java.io.File(folder, name);
            int n = 1;
            while (target.exists() && target.length() != picked.length()) {
                int dot = name.lastIndexOf('.');
                target = new java.io.File(folder, (dot > 0 ? name.substring(0, dot) : name) + "-" + n++ + (dot > 0 ? name.substring(dot) : ""));
            }
            if (!target.exists()) java.nio.file.Files.copy(picked.toPath(), target.toPath());
            String family = com.vanvatcorporation.doubleclips.TextLayoutEngine.familyOfFile(target);
            setFont(clip, family, target.getName());
        } catch (java.io.IOException ex) {
            Alert alert = new Alert(Alert.AlertType.ERROR, I18n.f("Could not import the font: %s", ex.getMessage()));
            alert.initOwner(owner);
            alert.showAndWait();
        }
    }

    // ---- in / out animation rows ------------------------------------------------------------

    private static AnimationClip animationSlot(Clip clip, ClipAnimation.Direction dir) {
        return dir == ClipAnimation.Direction.IN ? clip.inAnimation : clip.outAnimation;
    }

    private static String typeOf(Clip clip, ClipAnimation.Direction dir) {
        AnimationClip slot = animationSlot(clip, dir);
        return AnimationChoices.normalize(slot != null ? slot.type : null);
    }

    private static float lengthOf(Clip clip, ClipAnimation.Direction dir) {
        AnimationClip slot = animationSlot(clip, dir);
        return slot != null ? slot.duration : 0.5f;
    }

    /** Writes type + duration into the clip's in/out slot, creating the slot if the clip has none yet. */
    private static void setAnimation(Clip clip, ClipAnimation.Direction dir, String type, float duration) {
        AnimationClip slot = animationSlot(clip, dir);
        if (slot == null) {
            slot = new AnimationClip(type, duration);
            if (dir == ClipAnimation.Direction.IN) clip.inAnimation = slot;
            else clip.outAnimation = slot;
        } else {
            slot.type = type;
            slot.duration = duration;
        }
    }

    /**
     * One animation's two rows: a dropdown of the installed animations of this direction (the
     * registry's "none" + every built-in and pack animation, shown by display name) and a duration
     * field. Picking an animation by hand also sets the duration to that animation's own default
     * (e.g. 1.5 s for unfold); just showing a clip never changes its saved duration. Same behaviour
     * as Android's AnimationPicker. A saved animation that isn't installed stays selectable as
     * "<id> (not installed)", so opening and closing a project never drops it.
     */
    private void addAnimationFields(VBox fields, Clip clip, ClipAnimation.Direction dir) {
        String title = I18n.t(dir == ClipAnimation.Direction.IN ? "In Animation" : "Out Animation");
        AnimationClip slot = animationSlot(clip, dir);
        String currentType = AnimationChoices.normalize(slot != null ? slot.type : null);

        VBox typeBox = new VBox(4);
        Label typeLabel = new Label(title);
        typeLabel.getStyleClass().add("text-muted");
        typeLabel.setStyle("-fx-font-size: 11px;");

        java.util.List<AnimationChoices.Choice> choices = AnimationChoices.choices(dir, currentType);
        AnimationChoices.Choice current = choices.get(AnimationChoices.indexOf(choices, currentType));
        Button combo = new Button((anyPeers.mixed(clip, c -> typeOf(c, dir)) ? ClipPeers.MIXED : current.label) + "  \u25BE");
        combo.setMaxWidth(Double.MAX_VALUE);
        combo.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        // The same tile picker as the clip effect and the transitions: each tile is the animation as the real renderer plays it.
        combo.setOnAction(e -> {
            java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile> tiles = new java.util.ArrayList<>();
            for (AnimationChoices.Choice c : choices) {
                final com.vanvatcorporation.doubleclips.ClipAnimation def = AnimationChoices.NONE.equals(c.id)
                        ? null : com.vanvatcorporation.doubleclips.ClipAnimationLoader.get(c.id);
                tiles.add(new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile(c.id, c.label, null,
                        java.util.Collections.<String>emptySet(),
                        () -> context.tilePreviews().animationStill(c.id), false,
                        () -> {
                            javafx.scene.image.Image[] drawn = context.tilePreviews().animationLoop(c.id);
                            return drawn != null ? drawn // no GPU worker: the simple card, better than nothing
                                    : com.vanvatcorporation.doubleclips.ui.components.AnimationTilePreview.loop(def);
                        }));
            }
            java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section> sections = new java.util.ArrayList<>();
            sections.add(new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section(title, tiles));
            String selected = anyPeers.text(clip, c -> typeOf(c, dir));
            javafx.stage.Window owner = combo.getScene() != null ? combo.getScene().getWindow() : null;
            com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.show(owner, I18n.t(title), sections, selected,
                    new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Listener() {
                @Override public void onPick(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
                    anyPeers.each(clip, c -> pickAnimation(c, dir, title, tile.id));
                }
                @Override public boolean onDelete(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) { return false; }
            }, null, null, com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews.ANIMATION_FPS);
        });
        typeBox.getChildren().addAll(typeLabel, combo);
        fields.getChildren().add(typeBox);

        fields.getChildren().add(buildPropertyField(I18n.f("%s Duration (s)", title), anyPeers.text(clip, c -> String.valueOf(lengthOf(c, dir))), newValue -> {
            try {
                float val = Float.parseFloat(newValue.trim());
                if (!(val > 0f) || Float.isInfinite(val)) return; // keep the previous duration
                anyPeers.each(clip, c -> {
                    float oldVal = lengthOf(c, dir);
                    String type = typeOf(c, dir);
                    if (val == oldVal) return;
                    context.executePropertyChange("Change " + title + " Duration", () -> {
                        setAnimation(c, dir, type, val);
                        context.refreshTimelineUI();
                        context.saveProject();
                    }, () -> {
                        setAnimation(c, dir, type, oldVal);
                        context.refreshTimelineUI();
                        context.saveProject();
                    });
                });
            } catch (NumberFormatException ignored) {}
        }));
        for (Clip c : anyPeers.of(clip)) if (AnimStrengthRow.moves(c, dir == ClipAnimation.Direction.IN)) {
            fields.getChildren().add(new AnimStrengthRow(context).build(c, dir));
            break;
        }
    }

    /** The text's own In / Out / Loop (text clips only); one undo step per change. */
    private void addTextAnimationSection(VBox fields, Clip clip) {
        addSectionLabel(fields, I18n.t("Text animations"));
        fields.getChildren().add(new TextAnimationRows(context.tilePreviews(), clip::textAnimation, (d, next) -> {
            textPeers.each(clip, c -> setTextAnimation(c, d, next));
        }, !textPeers.several(clip) ? null : new TextAnimationRows.Several() {
            @Override public boolean mixed(ClipAnimation.Direction d, int what) {
                return textPeers.mixed(clip, c -> {
                    AnimationClip s = c.textAnimation(d);
                    return what == 0 ? (s == null ? "" : s.type) : s == null ? null : what == 1 ? (Object) s.duration : s.strength;
                });
            }
            @Override public void tune(ClipAnimation.Direction d, Float duration, Float strength) {
                textPeers.each(clip, c -> {
                    AnimationClip s = c.textAnimation(d);
                    if (s == null) return;
                    AnimationClip next = new AnimationClip(s);
                    if (duration != null) next.duration = duration;
                    if (strength != null) next.strength = strength;
                    if (next.duration != s.duration || next.strength != s.strength) setTextAnimation(c, d, next);
                });
            }
        }));
        Label hint = new Label(I18n.t("Letters, words or lines move on their own. Needs the OpenGL render engine; a background box stays still under them."));
        hint.setWrapText(true);
        hint.getStyleClass().add("text-muted");
        hint.setStyle("-fx-font-size: 11px;");
        fields.getChildren().add(hint);
    }

    private void setTextAnimation(Clip clip, ClipAnimation.Direction d, AnimationClip next) {
        AnimationClip before = clip.textAnimation(d);
        AnimationClip own = next == null ? null : new AnimationClip(next);   // never one object on two clips
        context.executePropertyChange("Change Text Animation", () -> showTextAnimation(clip, d, own), () -> showTextAnimation(clip, d, before));
    }

    private void showTextAnimation(Clip clip, ClipAnimation.Direction d, AnimationClip slot) {
        clip.setTextAnimation(d, slot);
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPaneSoon();
    }

    /** The picked tile: type (and that animation's own default duration) into the slot, as one undo step. */
    private void pickAnimation(Clip clip, ClipAnimation.Direction dir, String title, String pickedId) {
        AnimationClip now = animationSlot(clip, dir);
        String oldType = AnimationChoices.normalize(now != null ? now.type : null);
        float oldDuration = now != null ? now.duration : 0.5f;
        if (pickedId.equals(oldType)) return;
        float defaultDuration = AnimationChoices.defaultDurationOf(pickedId);
        String newType = pickedId;
        float newDuration = defaultDuration > 0f ? defaultDuration : oldDuration;
        context.executePropertyChange("Change " + title + " Type", () -> {
            setAnimation(clip, dir, newType, newDuration);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        }, () -> {
            setAnimation(clip, dir, oldType, oldDuration);
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPaneSoon();
        });
    }

    /** Is the playhead inside the clip (a keyframe can only be set there)? */
    private boolean playheadInside(Clip clip, float time) {
        return time >= clip.startTime - 0.001f && time <= clip.startTime + clip.duration + 0.001f;
    }

    /**
     * A property row. A property with keyframes shows and edits its value AT THE PLAYHEAD: a new value keys that
     * property there (updating the keyframe that is there, or adding one); a property without keyframes is
     * edited as a plain value.
     */
    private void addKeyframeableField(VBox parent, String label, VideoProperties.ValueType type, Clip clip) {
        // Show the value at the playhead (an animated property's static value is not what is on screen).
        float shown = clip.keyframes != null ? clip.keyframes.getValueAtTime(clip, context.getCurrentTime(), type) : clip.videoProperties.getValue(type);
        if (PropertyRanges.isAdvanced()) {
            parent.getChildren().add(buildKeyframeablePropertyField(label, String.valueOf(shown), newValue -> {
                try {
                    float val = Float.parseFloat(newValue.trim().replace(',', '.'));
                    float old = clip.keyframes.getValueAtTime(clip, context.getCurrentTime(), type);
                    // Leaving a box that only shows the value rounded must not count as an edit
                    if (!Float.isFinite(val) || val == old || newValue.equals(shortNumber(old))) return;
                    commitValues(clip, label, edit(clip, type, val, context.getCurrentTime()));
                } catch (NumberFormatException ignored) {}
            }, clip, type));
            addFormulaRow(parent, label, type, clip);
            return;
        }
        Range range = rangeOf(type);
        float min = range.min(), max = range.max();
        if (range == Range.POSITION) {
            VideoSettings vs = context.getVideoSettings();
            float side = type == VideoProperties.ValueType.PosX ? vs.videoWidth : vs.videoHeight;
            min *= side;
            max *= side;
        }
        final SliderDrag drag = new SliderDrag(clip);
        // Speed changes the clip's length, so it is applied on release only
        Consumer<Float> live = type == VideoProperties.ValueType.Speed ? null : v -> drag.preview(type, v);
        PropertySlider slider = new PropertySlider(label, shown, min, max, range.decimals, live,
                v -> drag.commit(label, type, v));
        HBox.setHgrow(slider, Priority.ALWAYS);
        context.addPropertyUpdater(() -> {
            float time = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
            if (clip.keyframes != null) slider.show(clip.keyframes.getValueAtTime(clip, time, type));
        });
        parent.getChildren().add(new HBox(4, slider, buildResetButton(label, false, clip, java.util.List.of(type)), buildKeyButton(label, clip, type)));
        addFormulaRow(parent, label, type, clip);
    }

    private static Range rangeOf(VideoProperties.ValueType type) {
        return switch (type) {
            case PosX, PosY -> Range.POSITION;
            case Rot -> Range.ROTATION;
            case ScaleX, ScaleY -> Range.SCALE;
            case PivotX, PivotY -> Range.PIVOT;
            case Speed -> Range.SPEED;
            case Hue -> Range.HUE;
            case Saturation -> Range.SATURATION;
            case Brightness -> Range.BRIGHTNESS;
            case Temperature -> Range.TEMPERATURE;
            case PerspX0, PerspY0, PerspX1, PerspY1, PerspX2, PerspY2, PerspX3, PerspY3 -> Range.PERSPECTIVE;
            default -> Range.OPACITY;
        };
    }

    /** What an edit of one property changes: itself, plus the other scale axis when Uniform Scale is on (ratio kept). A perspective corner stops where the picture can't be drawn any more. */
    private java.util.Map<VideoProperties.ValueType, Float> edit(Clip clip, VideoProperties.ValueType type, float val, float time) {
        java.util.Map<VideoProperties.ValueType, Float> values = new java.util.EnumMap<>(VideoProperties.ValueType.class);
        int corner = VideoProperties.ValueType.PERSPECTIVE.indexOf(type);
        if (corner >= 0) {
            float[] from = new float[8];
            for (int i = 0; i < 8; i++) from[i] = clip.keyframes.getValueAtTime(clip, time, VideoProperties.ValueType.PERSPECTIVE.get(i));
            float[] to = from.clone();
            to[corner] = val;
            val = com.vanvatcorporation.doubleclips.Perspective.limit(from, to)[corner];
        }
        values.put(type, val);
        boolean scale = type == VideoProperties.ValueType.ScaleX || type == VideoProperties.ValueType.ScaleY;
        if (scale && PropertyRanges.isUniformScale()) {
            VideoProperties.ValueType other = type == VideoProperties.ValueType.ScaleX
                    ? VideoProperties.ValueType.ScaleY : VideoProperties.ValueType.ScaleX;
            float old = clip.keyframes.getValueAtTime(clip, time, type);
            float otherOld = clip.keyframes.getValueAtTime(clip, time, other);
            values.put(other, Math.abs(old) < 1e-4f ? val : otherOld * (val / old));
        }
        return values;
    }

    /** One undo step: a key at the playhead for the animated properties, the plain value for the others. */
    private void commitValues(Clip clip, String label, java.util.Map<VideoProperties.ValueType, Float> values) {
        commitValues(clip, "Change " + label, values, () -> {});
    }

    private void commitValues(Clip clip, String undoName, java.util.Map<VideoProperties.ValueType, Float> values, Runnable after) {
        float time = context.getCurrentTime();
        boolean animated = values.keySet().stream().anyMatch(clip.keyframes::isAnimated);
        if (animated && !playheadInside(clip, time)) return; // nowhere to put a keyframe
        KeyframesSnapshot before = KeyframesSnapshot.of(clip);
        int frameRate = context.getVideoSettings().frameRate;
        // Speed changes how long the clip plays the source: the timeline length follows (video / audio), like iOS.
        final boolean refit = values.containsKey(VideoProperties.ValueType.Speed)
                && (clip.type == ClipType.VIDEO || clip.type == ClipType.AUDIO);
        final float oldDuration = clip.duration;
        context.executePropertyChange(undoName, () -> {
            values.forEach((t, v) -> {
                if (clip.keyframes.isAnimated(t)) clip.keyframes.setKey(clip, time, t, v, frameRate);
                else clip.videoProperties.setValue(v, t);
            });
            if (refit) clip.refitDuration();
            context.refreshTimelineUI();
            context.saveProject();
            after.run();
        }, () -> {
            before.restore(clip);
            if (refit) clip.duration = oldDuration;
            context.refreshTimelineUI();
            context.saveProject();
            after.run();
        });
    }

    /** A slider drag: streamed to the preview while held, then taken back and committed as one undo step. */
    private final class SliderDrag {
        private final Clip clip;
        private KeyframesSnapshot before;

        SliderDrag(Clip clip) { this.clip = clip; }

        void preview(VideoProperties.ValueType type, float val) {
            float time = context.getCurrentTime();
            java.util.Set<VideoProperties.ValueType> types = edit(clip, type, val, time).keySet();
            if (types.stream().anyMatch(clip.keyframes::isAnimated) && !playheadInside(clip, time)) return;
            if (before == null) {
                before = KeyframesSnapshot.of(clip);
                // Like the canvas gizmo: an animated property needs a key here before it can be previewed
                boolean inserted = false;
                for (VideoProperties.ValueType t : types) {
                    if (clip.keyframes.isAnimated(t) && clip.keyframes.getKeyframeAtTime(clip, time, t) == null) {
                        clip.keyframes.setKey(clip, time, t, clip.keyframes.plainValueAtTime(clip, time, t),
                                context.getVideoSettings().frameRate);
                        inserted = true;
                    }
                }
                if (inserted) context.syncPreview();
            }
            // The uniform ratio comes from the current values, so it survives every step of the drag
            java.util.Map<VideoProperties.ValueType, Float> values = edit(clip, type, val, time);
            VideoProperties look = new VideoProperties(clip.videoProperties);
            for (VideoProperties.ValueType t : VideoProperties.ValueType.CHANNELS) {
                if (clip.keyframes.isAnimated(t)) look.setValue(clip.keyframes.getValueAtTime(clip, time, t), t);
            }
            values.forEach((t, v) -> look.setValue(v, t));
            Keyframe key = clip.keyframes.getKeyframeAtTime(clip, time, type);
            context.showLiveProperties(clip, look, key == null ? -1 : clip.keyframes.keyframes.indexOf(key));
        }

        void commit(String label, VideoProperties.ValueType type, float val) {
            boolean previewed = before != null;
            if (previewed) before.restore(clip); // the legacy preview writes into the clip itself
            before = null;
            commitValues(clip, label, edit(clip, type, val, context.getCurrentTime()));
            if (previewed) context.syncPreview();
            if (clip.keyframes.isAnimated(type)) rebuildLater(); // the keyframe list changed
        }
    }

    private HBox buildModeSwitch() {
        ToggleGroup group = new ToggleGroup();
        HBox row = new HBox(4);
        for (boolean advanced : new boolean[]{false, true}) {
            ToggleButton b = new ToggleButton(I18n.t(advanced ? "Advanced" : "Simple"));
            b.setToggleGroup(group);
            b.getStyleClass().add("inspector-tab");
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
            b.setSelected(PropertyRanges.isAdvanced() == advanced);
            b.setOnAction(e -> {
                b.setSelected(true);
                if (PropertyRanges.isAdvanced() == advanced) return;
                PropertyRanges.setAdvanced(advanced);
                rebuildLater();
            });
            row.getChildren().add(b);
        }
        return row;
    }

    private VBox buildNumber(String label, float value, Range range, Consumer<String> apply) {
        if (PropertyRanges.isAdvanced()) return buildPropertyField(label, String.valueOf(value), apply);
        return new PropertySlider(label, value, range.min(), range.max(), range.decimals, null,
                v -> apply.accept(String.valueOf(v)));
    }

    private static String shortNumber(float v) {
        if (v == (long) v) return String.valueOf((long) v);
        return String.format("%.2f", v).replaceAll("0*$", "").replaceAll("\\.$", "");
    }

    /** Only the six main properties can have a formula. */
    private void addFormulaRow(VBox parent, String label, VideoProperties.ValueType type, Clip clip) {
        switch (type) {
            case PosX: case PosY: case ScaleX: case ScaleY: case Rot: case Opacity: buildFormulaRow(parent, label, clip, type.name()); break;
            default: break;
        }
    }

    /**
     * Advanced editing (experimental): the "f(x)" row under a property. Visible while the setting is on, or (greyed, "script disabled")
     * when the clip carries a formula but the setting is off. A formula replaces the property's value; empty = none.
     */
    private void buildFormulaRow(VBox parent, String label, Clip clip, String key) {
        boolean on = com.vanvatcorporation.doubleclips.Formulas.enabled;
        String current = com.vanvatcorporation.doubleclips.Formulas.get(clip, key);
        if (!on && current == null) return;
        Label fx = new Label("f(x)");
        fx.setMinWidth(34);
        fx.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: -color-accent-fg;");
        TextField field = new TextField(current == null ? "" : current);
        field.setPromptText(I18n.t(key.equals(com.vanvatcorporation.doubleclips.Formulas.TEXT) ? "formula, e.g. \"Frame: \" + str(frame)" : "formula, e.g. 100 * sin(time * 3)"));
        field.setDisable(!on);
        HBox.setHgrow(field, Priority.ALWAYS);
        Label status = new Label();
        status.setStyle("-fx-font-size: 10px;");
        if (!on) { status.setText(I18n.t("script disabled")); status.getStyleClass().add("text-muted"); }
        Runnable commit = () -> {
            String text = field.getText() == null ? "" : field.getText().trim();
            String before = com.vanvatcorporation.doubleclips.Formulas.get(clip, key);
            if (text.equals(before == null ? "" : before)) return;
            String problem = com.vanvatcorporation.doubleclips.Formulas.check(clip, key, text);
            if (problem != null) {
                status.setText(problem);
                status.setStyle("-fx-font-size: 10px; -fx-text-fill: -color-danger-fg;");
                return;                                  // an invalid formula is not stored
            }
            status.setText("");
            final String old = before, now = text.isEmpty() ? null : text;
            context.executePropertyChange("Change " + label + " formula", () -> {
                com.vanvatcorporation.doubleclips.Formulas.set(clip, key, now);
                context.refreshTimelineUI();
                context.saveProject();
            }, () -> {
                com.vanvatcorporation.doubleclips.Formulas.set(clip, key, old);
                field.setText(old == null ? "" : old);
                context.refreshTimelineUI();
                context.saveProject();
            });
        };
        field.setOnAction(e -> commit.run());
        field.focusedProperty().addListener((o, was, now) -> { if (!now) commit.run(); });
        HBox row = new HBox(6, fx, field);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        VBox box = new VBox(2, row, status);
        box.setPadding(new Insets(0, 0, 4, 0));
        parent.getChildren().add(box);
    }

    /** The panel of a Script clip: what it holds, whether it runs, its last error, and the button that opens the text editor window. */
    private void addScriptFields(VBox fields, Clip clip) {
        fields.getChildren().add(buildSectionDivider(I18n.t("Script")));
        String src = clip.scriptSource == null ? "" : clip.scriptSource;
        int lines = src.isBlank() ? 0 : src.split("\n", -1).length;
        Label summary = new Label(lines + " " + I18n.t("lines") + ", " + src.length() + " " + I18n.t("characters"));
        summary.getStyleClass().add("text-muted");
        Button open = new Button(I18n.t("Open script editor"));
        open.setGraphic(new org.kordamp.ikonli.javafx.FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignO.OPEN_IN_NEW));
        open.setTooltip(new javafx.scene.control.Tooltip(I18n.t("Open the script in its own window")));
        open.setOnAction(e -> com.vanvatcorporation.doubleclips.ui.ScriptEditorWindow.open(
                open.getScene() == null ? null : open.getScene().getWindow(), clip, context.getTimeline(), context::getCurrentTime,
                text -> {
                    String old = clip.scriptSource;
                    context.executePropertyChange("Change Script", () -> {
                        clip.scriptSource = text;
                        context.refreshTimelineUI();
                        context.saveProject();
                    }, () -> {
                        clip.scriptSource = old;
                        context.refreshTimelineUI();
                        context.saveProject();
                    });
                }));
        HBox row = new HBox(10, open, summary);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        fields.getChildren().add(row);
        if (!com.vanvatcorporation.doubleclips.Formulas.enabled) {
            Label off = new Label(I18n.t("Advanced editing is off: this script does not run."));
            off.setWrapText(true);
            off.setStyle("-fx-text-fill: #d9921f;");
            fields.getChildren().add(off);
        }
        String err = com.vanvatcorporation.doubleclips.ScriptFrame.errors.get(clip);
        if (err != null) {
            Label bad = new Label(err);
            bad.setWrapText(true);
            bad.setStyle("-fx-text-fill: #e5534b;");
            fields.getChildren().add(bad);
        }
    }

    /** Advanced editing (experimental): saves the clip's formulas as a script file (post it from Assets > Post). Empty box when there is nothing to save. */
    private VBox buildScriptExportRow(Clip clip) {
        VBox box = new VBox(4);
        if (!com.vanvatcorporation.doubleclips.Formulas.enabled || !com.vanvatcorporation.doubleclips.Formulas.hasAny(clip)) return box;
        Button save = new Button(I18n.t("Save formulas as a script\u2026"));
        save.setOnAction(e -> {
            javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
            chooser.setTitle(I18n.t("Save script"));
            chooser.setInitialFileName("script.json");
            chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("Script (*.json)", "*.json"));
            java.io.File out = chooser.showSaveDialog(save.getScene() == null ? null : save.getScene().getWindow());
            if (out == null) return;
            String name = out.getName().replaceFirst("\\.json$", "");
            String json = com.vanvatcorporation.doubleclips.ScriptAsset.toJson(name, null, null, clip.formulas);
            try {
                java.nio.file.Files.write(out.toPath(), json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION,
                        I18n.t("Saved. To share it, post this file as a Script in Assets.")).show();
            } catch (java.io.IOException ex) {
                new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR, String.valueOf(ex.getMessage())).show();
            }
        });
        box.getChildren().add(save);
        box.setPadding(new Insets(0, 0, 8, 0));
        return box;
    }

    private VBox buildKeyframesSection(Clip clip) {
        CollapsibleSection section = new CollapsibleSection("Keyframes");
        section.setPadding(new Insets(0, 0, 8, 0));
        VBox box = section.body;

        int count = clip.keyframes != null && clip.keyframes.keyframes != null ? clip.keyframes.keyframes.size() : 0;
        int outside = 0;   // trimmed away: kept for when the edge moves back, but not listed
        if (count > 0) for (Keyframe k : clip.keyframes.keyframes) if (!com.vanvatcorporation.doubleclips.data.editing.KeyframeCut.inside(k, clip)) outside++;
        Label countLbl = new Label(I18n.f(count - outside == 1 ? "%s keyframe%s" : "%s keyframes%s", count - outside, outside == 0 ? "" : I18n.f(" (+%s outside the clip)", outside)));
        countLbl.getStyleClass().add("text-muted");
        countLbl.setStyle("-fx-font-size: 11px;");

        HBox btnRow = new HBox(6);
        btnRow.setAlignment(Pos.CENTER_LEFT);

        Button addBtn = buildButton(I18n.t("+ Key All at Playhead"), e -> context.handleAddKeyframe(), "import-media-button");
        Button clearBtn = buildButton(I18n.t("Clear All"), e -> context.handleClearKeyframes(), "tool-button");
        Button importBtn = buildButton(I18n.t("Import"), e -> context.handleImportKeyframes(), "tool-button");
        Button exportBtn = buildButton(I18n.t("Export"), e -> context.handleExportKeyframes(), "tool-button");

        btnRow.getChildren().addAll(addBtn, clearBtn, importBtn, exportBtn);

        box.getChildren().addAll(countLbl, btnRow);

        if (count > 0) {
            VBox kfList = new VBox(4);
            java.util.Map<Keyframe, FontIcon> icons = new java.util.LinkedHashMap<>();
            java.util.Map<Keyframe, EasingChip> chips = new java.util.LinkedHashMap<>();
            for (Keyframe k : clip.keyframes.keyframes) {
                if (!com.vanvatcorporation.doubleclips.data.editing.KeyframeCut.inside(k, clip)) continue;
                HBox kfRow = new HBox(8);
                kfRow.setAlignment(Pos.CENTER_LEFT);
                kfRow.setPadding(new Insets(6, 8, 6, 8));
                kfRow.setStyle("-fx-background-color: transparent; -fx-background-radius: 4px; -fx-cursor: hand;");

                FontIcon icon = new FontIcon(MaterialDesignR.RHOMBUS);
                icon.setIconSize(12);
                icons.put(k, icon);

                // "0.50s" with the properties it holds under it ("All", or e.g. "Pos X, Scale Y")
                Label timeLbl = new Label(I18n.f("%.2fs", k.getLocalTime()));
                timeLbl.setStyle("-fx-font-size: 11px;");
                Label channelsLbl = new Label(k.channelSummary());
                channelsLbl.setStyle("-fx-font-size: 10px;");
                channelsLbl.getStyleClass().add("text-muted");
                channelsLbl.setMaxWidth(110);
                VBox labels = new VBox(1, timeLbl, channelsLbl);

                Region grow = new Region();
                HBox.setHgrow(grow, Priority.ALWAYS);

                // The easing of the curve that starts at this keyframe: a small graph that opens the grid.
                EasingChip chip = new EasingChip(k.easing);
                chip.setOnAction(e -> EasingPicker.show(chip.getScene() != null ? chip.getScene().getWindow() : null,
                        k.easing, newEasing -> changeEasing(k, newEasing, chips)));
                chips.put(k, chip);

                kfRow.getChildren().addAll(icon, labels, grow, chip);
                kfRow.setOnMouseClicked(e -> {
                    context.updateCurrentTime(k.getGlobalTime(clip));
                    context.refreshTimelineUI();
                });

                kfRow.setOnMouseEntered(e -> kfRow.setStyle("-fx-background-color: -color-bg-subtle; -fx-background-radius: 4px; -fx-cursor: hand;"));
                kfRow.setOnMouseExited(e -> kfRow.setStyle("-fx-background-color: transparent; -fx-background-radius: 4px; -fx-cursor: hand;"));

                kfList.getChildren().add(kfRow);
            }
            // Undo/redo changes the easing behind the chips' back: keep them showing the real one.
            context.addPropertyUpdater(() -> chips.forEach((k, chip) -> chip.setEasing(k.easing)));
            // The keyframe the playhead is on is the chosen one (purple); the rest are grey.
            Runnable paintIcons = () -> {
                float time = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
                Keyframe chosen = clip.keyframes.getKeyframeAtTime(clip, time);
                icons.forEach((k, icon) -> icon.setIconColor(k == chosen ? ClipNode.KNOT_ACTIVE : Color.valueOf("#888888")));
            };
            paintIcons.run();
            context.addPropertyUpdater(paintIcons);
            box.getChildren().add(kfList);
        }

        return section;
    }

    /** Sets the easing of the curve that starts at {@code k} (undoable) and refreshes its chip. */
    private void changeEasing(Keyframe k, EasingType newEasing, java.util.Map<Keyframe, EasingChip> chips) {
        EasingType oldEasing = k.easing;
        if (oldEasing == newEasing) return;
        context.executePropertyChange("Change Keyframe Easing", () -> {
            k.easing = newEasing;
            EasingChip chip = chips.get(k);
            if (chip != null) chip.setEasing(newEasing);
            context.saveProject();
        }, () -> {
            k.easing = oldEasing;
            EasingChip chip = chips.get(k);
            if (chip != null) chip.setEasing(oldEasing);
            context.saveProject();
        });
    }

    private Button buildButton(String text, Consumer<javafx.event.ActionEvent> action, String styleClass) {
        Button b = new Button(text);
        if (styleClass != null) b.getStyleClass().add(styleClass);
        if (action != null) b.setOnAction(e -> action.accept(e));
        return b;
    }

    private VBox buildTransitionSection(Clip clip) {
        TransitionClip tc = clip.endTransition;
        VBox box = new VBox(10);
        box.getStyleClass().add("transition-properties-panel");

        VBox typePicker = new VBox(4);
        Label typeLabel = new Label(I18n.t("Type"));
        typeLabel.getStyleClass().add("text-muted");
        typeLabel.setStyle("-fx-font-size: 11px;");

        // The duration spinner is created up here because picking a data-driven style resets it to the style's own default.
        final Spinner<Double> durSpinner = new Spinner<>(0.0, 10.0, (double) tc.duration, 0.1);

        // The picker's entries come from TransitionStyleCatalog: "none", the styles both engines draw, the data-driven
        // (OpenGL-only) ones, then the FFmpeg-only ones - each badged. A stored style that is in neither list stays
        // selectable as "[not installed]", so opening the picker and closing it again never overwrites it.
        final String currentStyle = tc.effect != null ? tc.effect.style : null;
        final java.util.List<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry> styleEntries =
                com.vanvatcorporation.doubleclips.ui.components.TransitionTiles.entries(currentStyle);
        // The type is picked in a grid of tiles (like the effect browser): each one is the style playing between two
        // pictures, drawn by the preview worker's real renderer. The button shows the current style and opens the grid.
        final java.util.function.Function<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry, String> plainTitle =
                com.vanvatcorporation.doubleclips.ui.components.TransitionTiles::plainTitle;
        Button typeButton = new Button();
        typeButton.getStyleClass().add("tool-button");
        typeButton.setMaxWidth(Double.MAX_VALUE);
        int currentIndex = com.vanvatcorporation.doubleclips.TransitionStyleCatalog.indexOf(styleEntries, currentStyle == null ? "none" : currentStyle);
        typeButton.setText(currentIndex >= 0 ? plainTitle.apply(styleEntries.get(currentIndex)) : I18n.t("None"));
        typeButton.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignV.VIEW_GRID));
        typeButton.setContentDisplay(ContentDisplay.RIGHT);

        // Every edit of this transition is one undo step: the look before and after it (style, mode, duration, settings).
        // Spinner ticks that follow each other quickly are one step too (see durSpinner below).
        final boolean[] quietSpinner = {false};
        java.util.function.Consumer<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry> pick = chosen -> {
            if (tc.effect != null && chosen.id.equals(tc.effect.style)) return;
            final com.vanvatcorporation.doubleclips.TransitionLook before = com.vanvatcorporation.doubleclips.TransitionLook.of(tc);
            if (tc.effect == null) tc.effect = new EffectTemplate(chosen.id, tc.duration, tc.startTime);
            else tc.effect.style = chosen.id;
            typeButton.setText(plainTitle.apply(chosen));
            // A data-driven style is authored for a duration (Glitch Blur: 2.3 s); start from it, in the same undo step.
            com.vanvatcorporation.doubleclips.TransitionStyle dataStyle = chosen.dataDriven
                    ? com.vanvatcorporation.doubleclips.TransitionStyleLoader.get(chosen.id) : null;
            if (dataStyle != null) {
                quietSpinner[0] = true;
                try {
                    durSpinner.getValueFactory().setValue((double) Math.round(dataStyle.getDefaultDuration() * 10f) / 10.0);
                } finally {
                    quietSpinner[0] = false;
                }
            }
            commitTransitionEdit("Change Transition Type", tc, before);
            rebuildLater();      // another style may have a strength, or none
        };
        typeButton.setOnAction(e -> showTransitionBrowser(styleEntries, plainTitle,
                tc.effect != null ? tc.effect.style : null, pick));
        typePicker.getChildren().addAll(typeLabel, typeButton);

        VBox modePicker = new VBox(4);
        Label modeLabel = new Label(I18n.t("Mode"));
        modeLabel.getStyleClass().add("text-muted");
        modeLabel.setStyle("-fx-font-size: 11px;");

        final Clip clipB = context.getTransitionNextClip(clip);
        final float bDuration = clipB != null ? clipB.duration : clip.duration;
        ComboBox<com.vanvatcorporation.doubleclips.TransitionTiming.Mode> modeCombo = new ComboBox<>();
        modeCombo.getItems().addAll(com.vanvatcorporation.doubleclips.TransitionTiming.Mode.values());
        modeCombo.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(com.vanvatcorporation.doubleclips.TransitionTiming.Mode mode) { return mode == null ? "" : I18n.t(transitionModeName(mode)); }
            @Override public com.vanvatcorporation.doubleclips.TransitionTiming.Mode fromString(String text) { return null; }
        });
        modeCombo.setValue(tc.timing());
        modeCombo.setMaxWidth(Double.MAX_VALUE);
        Label modeHint = new Label(I18n.t(transitionModeHint(tc.timing())));
        modeHint.getStyleClass().add("text-muted");
        modeHint.setStyle("-fx-font-size: 11px;");
        modeHint.setWrapText(true);

        // Custom: how far the middle of the blend sits from the cut (below 0 = earlier). Shown for that mode only.
        final double offsetLow = com.vanvatcorporation.doubleclips.TransitionTiming.clampOffset(-1e6f, clip.duration, bDuration), offsetHigh = com.vanvatcorporation.doubleclips.TransitionTiming.clampOffset(1e6f, clip.duration, bDuration);
        final Spinner<Double> offsetSpinner = new Spinner<>(offsetLow, offsetHigh, (double) com.vanvatcorporation.doubleclips.TransitionTiming.clampOffset(tc.offsetSeconds(), clip.duration, bDuration), 0.1);
        offsetSpinner.setEditable(true);
        offsetSpinner.setMaxWidth(Double.MAX_VALUE);
        Label offsetLabel = new Label(I18n.t("Offset from the cut (s)"));
        offsetLabel.getStyleClass().add("text-muted");
        offsetLabel.setStyle("-fx-font-size: 11px;");
        VBox offsetBox = new VBox(4, offsetLabel, offsetSpinner);

        // The longest blend depends on the mode and the offset: say what fits, and keep the spinner inside it.
        Label fitLabel = new Label();
        fitLabel.getStyleClass().add("text-muted");
        fitLabel.setStyle("-fx-font-size: 11px;");
        final Runnable showLimits = () -> {
            boolean custom = tc.timing() == com.vanvatcorporation.doubleclips.TransitionTiming.Mode.CUSTOM;
            offsetBox.setVisible(custom);
            offsetBox.setManaged(custom);
            modeHint.setText(I18n.t(transitionModeHint(tc.timing())));
            float limit = Math.min(10f, tc.maxDuration(clip.duration, bDuration));
            fitLabel.setText(I18n.f("Up to %.1f s fits here", Math.floor(limit * 10f + 1e-3f) / 10f));
        };
        // Shortens the blend when the new mode or offset has no room for it (part of the same undo step).
        final Runnable fitDuration = () -> {
            float limit = Math.min(10f, tc.maxDuration(clip.duration, bDuration));
            if (tc.duration <= limit + 1e-4f) return;
            quietSpinner[0] = true;
            try {
                durSpinner.getValueFactory().setValue(Math.floor(limit * 100f + 1e-3f) / 100.0);
            } finally {
                quietSpinner[0] = false;
            }
        };
        modeCombo.setOnAction(e -> {
            com.vanvatcorporation.doubleclips.TransitionTiming.Mode chosen = modeCombo.getValue();
            if (chosen == null || chosen == tc.timing()) return;
            final com.vanvatcorporation.doubleclips.TransitionLook before = com.vanvatcorporation.doubleclips.TransitionLook.of(tc);
            // Custom starts from where the blend is now, so nothing jumps until the offset is changed.
            float offset = com.vanvatcorporation.doubleclips.TransitionTiming.clampOffset(com.vanvatcorporation.doubleclips.TransitionTiming.centre(tc.timing(), tc.duration, tc.offsetSeconds()), clip.duration, bDuration);
            tc.setTiming(chosen, offset);
            quietSpinner[0] = true;
            try {
                offsetSpinner.getValueFactory().setValue(Math.round(offset * 100f) / 100.0);
            } finally {
                quietSpinner[0] = false;
            }
            fitDuration.run();
            showLimits.run();
            commitTransitionEdit("Change Transition Mode", tc, before);
        });
        final com.vanvatcorporation.doubleclips.TransitionLook[] offsetBefore = {null};
        final javafx.animation.PauseTransition offsetSettle = new javafx.animation.PauseTransition(javafx.util.Duration.millis(500));
        offsetSettle.setOnFinished(e -> {
            com.vanvatcorporation.doubleclips.TransitionLook before = offsetBefore[0];
            offsetBefore[0] = null;
            if (before != null) commitTransitionEdit("Change Transition Offset", tc, before);
        });
        offsetSpinner.valueProperty().addListener((obs, old, nv) -> {
            if (nv == null || quietSpinner[0] || tc.timing() != com.vanvatcorporation.doubleclips.TransitionTiming.Mode.CUSTOM) return;
            if (offsetBefore[0] == null) offsetBefore[0] = com.vanvatcorporation.doubleclips.TransitionLook.of(tc);
            tc.setTiming(com.vanvatcorporation.doubleclips.TransitionTiming.Mode.CUSTOM, nv.floatValue());
            fitDuration.run();
            showLimits.run();
            context.saveProject();
            offsetSettle.playFromStart();
        });
        showLimits.run();
        modePicker.getChildren().addAll(modeLabel, modeCombo, modeHint);

        VBox durBox = new VBox(4);
        Label durLabel = new Label(I18n.t("Duration (s)"));
        durLabel.getStyleClass().add("text-muted");
        durLabel.setStyle("-fx-font-size: 11px;");

        durSpinner.setEditable(true);
        durSpinner.setMaxWidth(Double.MAX_VALUE);
        // The value follows the spinner live; the undo step is made once the spinner has been still for a moment, so holding
        // an arrow (or several quick clicks) is one step, not one per tick.
        final com.vanvatcorporation.doubleclips.TransitionLook[] burstBefore = {null};
        final javafx.animation.PauseTransition settle = new javafx.animation.PauseTransition(javafx.util.Duration.millis(500));
        settle.setOnFinished(e -> {
            com.vanvatcorporation.doubleclips.TransitionLook before = burstBefore[0];
            burstBefore[0] = null;
            if (before != null) commitTransitionEdit("Change Transition Duration", tc, before);
        });
        durSpinner.valueProperty().addListener((obs, old, nv) -> {
            if (nv == null) return;
            if (!quietSpinner[0] && burstBefore[0] == null) burstBefore[0] = com.vanvatcorporation.doubleclips.TransitionLook.of(tc);
            // Never longer than what fits in this mode; the spinner shows the length that is used.
            float limit = Math.min(10f, tc.maxDuration(clip.duration, bDuration));
            if (nv > limit + 1e-3f) {
                double fits = Math.floor(limit * 100f + 1e-3f) / 100.0;
                if (Math.abs(nv - fits) > 1e-6) {
                    durSpinner.getValueFactory().setValue(fits);
                    return;
                }
            }
            tc.duration = nv.floatValue();
            if (tc.effect != null) tc.effect.duration = tc.duration;
            if (quietSpinner[0]) return;               // part of another edit that makes its own undo step
            context.saveProject();
            settle.playFromStart();
        });
        durBox.getChildren().addAll(durLabel, durSpinner, fitLabel);

        box.getChildren().addAll(typePicker, modePicker, offsetBox, durBox);
        com.vanvatcorporation.doubleclips.TransitionStyle moving = tc.effect == null ? null : com.vanvatcorporation.doubleclips.TransitionStyleLoader.get(tc.effect.style);
        if (moving != null && moving.hasStrength()) {
            float max = PropertyRanges.max(2f, com.vanvatcorporation.doubleclips.data.editing.AnimStrength.MAX, tc.strength());
            box.getChildren().add(new PropertySlider(I18n.t("Strength"), tc.strength(), 0f, max, 2, null, v -> {
                if (v == tc.strength()) return;
                com.vanvatcorporation.doubleclips.TransitionLook before = com.vanvatcorporation.doubleclips.TransitionLook.of(tc);
                tc.effect.setIntensity(v);
                commitTransitionEdit("Change Transition Strength", tc, before);
            }));
        }
        return box;
    }

    private static String transitionModeName(com.vanvatcorporation.doubleclips.TransitionTiming.Mode mode) {
        return switch (mode) {
            case END_FIRST -> "End First";
            case OVERLAP -> "Overlap";
            case BEGIN_SECOND -> "Begin Second";
            case CUSTOM -> "Custom";
        };
    }

    private static String transitionModeHint(com.vanvatcorporation.doubleclips.TransitionTiming.Mode mode) {
        return switch (mode) {
            case END_FIRST -> "Finishes at the cut: the first clip ends inside the blend.";
            case OVERLAP -> "Half before the cut, half after it.";
            case BEGIN_SECOND -> "Starts at the cut: the first clip plays on into the second.";
            case CUSTOM -> "You choose how far the blend sits from the cut.";
        };
    }

    /**
     * Records an edit already made to {@code tc} as one undo step, from the look {@code before} it to the look it has now. The
     * first run only saves (the panel already shows the new value); undo and redo rebuild the panel so it shows what they set.
     */
    private void commitTransitionEdit(String name, TransitionClip tc, com.vanvatcorporation.doubleclips.TransitionLook before) {
        final com.vanvatcorporation.doubleclips.TransitionLook after = com.vanvatcorporation.doubleclips.TransitionLook.of(tc);
        final boolean[] first = {true};
        context.executePropertyChange(name, () -> {
            after.applyTo(tc);
            context.saveProject();
            if (first[0]) first[0] = false;
            else context.updatePropertiesPane();
        }, () -> {
            before.applyTo(tc);
            context.saveProject();
            context.updatePropertiesPane();
        });
    }

    /** The transition grid: every style as a tile that plays it between two pictures; the worker's real renderer draws them. */
    private void showTransitionBrowser(java.util.List<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry> entries,
                                       java.util.function.Function<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry, String> plainTitle,
                                       String currentStyle,
                                       java.util.function.Consumer<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry> onChosen) {
        final com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews previews = context.tilePreviews();
        java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section> sections =
                com.vanvatcorporation.doubleclips.ui.components.TransitionTiles.sections(entries, plainTitle, previews);
        javafx.stage.Window owner = getScene() != null ? getScene().getWindow() : null;
        com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.show(owner, I18n.t("Transition"), sections,
                currentStyle == null ? "none" : currentStyle,
                new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Listener() {
                    @Override
                    public void onPick(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
                        int index = com.vanvatcorporation.doubleclips.TransitionStyleCatalog.indexOf(entries, tile.id);
                        if (index >= 0) onChosen.accept(entries.get(index));
                    }

                    @Override
                    public boolean onDelete(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
                        return false;
                    }
                }, null, null);
    }

    private static final java.util.List<VideoProperties.ValueType> TRANSFORM_TYPES = java.util.List.of(
            VideoProperties.ValueType.PosX, VideoProperties.ValueType.PosY, VideoProperties.ValueType.Rot,
            VideoProperties.ValueType.ScaleX, VideoProperties.ValueType.ScaleY,
            VideoProperties.ValueType.PivotX, VideoProperties.ValueType.PivotY);
    private static final java.util.List<VideoProperties.ValueType> COLOR_TYPES = java.util.List.of(
            VideoProperties.ValueType.Opacity, VideoProperties.ValueType.Speed, VideoProperties.ValueType.Hue,
            VideoProperties.ValueType.Saturation, VideoProperties.ValueType.Brightness, VideoProperties.ValueType.Temperature);

    /** Adds a group that opens and closes; the rows go into what is returned. */
    private static VBox section(VBox parent, String title, javafx.scene.Node... tools) {
        CollapsibleSection section = new CollapsibleSection(title, tools);
        parent.getChildren().add(section);
        return section.body;
    }

    /** A group of keyframeable properties: its title has a reset and a diamond for all of them. */
    private VBox section(VBox parent, String title, Clip clip, java.util.List<VideoProperties.ValueType> types) {
        return section(parent, title, buildResetButton(title, true, clip, types), buildGroupKeyButton(title, clip, types));
    }

    /**
     * Puts the properties back to their defaults, as one undo step: an animated one gets the default as a key at the playhead, and is
     * left alone when the playhead is not over the clip. The button is off while there is nothing to put back.
     */
    private Button buildResetButton(String label, boolean group, Clip clip, java.util.List<VideoProperties.ValueType> types) {
        final VideoProperties defaults = new VideoProperties();
        final java.util.function.Function<Float, java.util.Map<VideoProperties.ValueType, Float>> changes = time -> {
            java.util.Map<VideoProperties.ValueType, Float> values = new java.util.EnumMap<>(VideoProperties.ValueType.class);
            for (VideoProperties.ValueType t : MultiClipSection.withPair(types)) {
                if (clip.keyframes.isAnimated(t) && !playheadInside(clip, time)) continue;
                if (Math.abs(clip.keyframes.getValueAtTime(clip, time, t) - defaults.getValue(t)) > 1e-4f) values.put(t, defaults.getValue(t));
            }
            return values;
        };
        Button reset = CollapsibleSection.resetButton(group, () -> {
            java.util.Map<VideoProperties.ValueType, Float> values = changes.apply(context.getCurrentTime());
            if (!values.isEmpty()) commitValues(clip, "Reset " + label, values, context::updatePropertiesPaneSoon);
        });
        Runnable follow = () -> reset.setDisable(changes.apply(context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime()).isEmpty());
        follow.run();
        context.addPropertyUpdater(follow);
        return reset;
    }

    /** One diamond for all the keyframeable properties of a group: keys them all at the playhead, or removes those keys. */
    private Button buildGroupKeyButton(String label, Clip clip, java.util.List<VideoProperties.ValueType> types) {
        Button btn = new Button();
        btn.getStyleClass().add("tool-button");
        btn.setPadding(new Insets(4));
        KeyDiamond diamond = new KeyDiamond();
        diamond.setState(clip.keyframes.stateOfAll(clip, context.getCurrentTime(), types));
        btn.setGraphic(diamond);
        btn.setDisable(!playheadInside(clip, context.getCurrentTime()));
        Tooltip.install(btn, new Tooltip(I18n.t("Keyframe all in this section")));
        context.addPropertyUpdater(() -> {
            float time = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
            diamond.setState(clip.keyframes.stateOfAll(clip, time, types));
            btn.setDisable(!playheadInside(clip, time));
        });
        btn.setOnAction(e -> {
            float time = context.getCurrentTime();
            if (!playheadInside(clip, time)) return;
            KeyframesSnapshot before = KeyframesSnapshot.of(clip);
            int frameRate = context.getVideoSettings().frameRate;
            context.executePropertyChange("Keyframe " + label, () -> {
                clip.keyframes.toggleKeys(clip, time, types, frameRate);
                context.refreshTimelineUI();
                context.saveProject();
                context.updatePropertiesPane();
            }, () -> {
                before.restore(clip);
                context.refreshTimelineUI();
                context.saveProject();
                context.updatePropertiesPane();
            });
        });
        return btn;
    }

    /** What the handles on the preview do (box or perspective). */
    private void addHandleRows(VBox fields, Clip clip) {
        HBox modes = new HBox(6);
        ToggleGroup group = new ToggleGroup();
        String[] names = {"Box", "Perspective"};
        String[] tips = {"The handles on the preview move, scale and turn the clip", "Drag the corners or edges on the preview to pull the picture into a perspective"};
        for (GizmoMode mode : GizmoMode.values()) {
            ToggleButton button = new ToggleButton(I18n.t(names[mode.ordinal()]));
            button.getStyleClass().add("tool-button");
            button.setToggleGroup(group);
            button.setSelected(GizmoMode.of(clip) == mode);
            button.setTooltip(new Tooltip(I18n.t(tips[mode.ordinal()])));
            button.setOnAction(e -> {
                button.setSelected(true);
                GizmoMode.set(clip, mode);
            });
            modes.getChildren().add(button);
        }
        Label title = new Label(I18n.t("Handles on the preview"));
        title.getStyleClass().add("text-muted");
        Label pivotHint = new Label(I18n.t("Drag the cross on the preview: scaling and rotation happen around it"));
        pivotHint.getStyleClass().add("text-muted");
        pivotHint.setWrapText(true);
        pivotHint.setStyle("-fx-font-size: 11px;");
        fields.getChildren().addAll(title, modes, pivotHint);
    }

    /** The perspective: how far each corner is pulled. */
    private void addPerspectiveRows(VBox fields, Clip clip) {
        String[] corners = {"Top left X", "Top left Y", "Top right X", "Top right Y", "Bottom right X", "Bottom right Y", "Bottom left X", "Bottom left Y"};
        for (int i = 0; i < corners.length; i++) {
            VideoProperties.ValueType type = VideoProperties.ValueType.PERSPECTIVE.get(i);
            addKeyframeableField(fields, I18n.t(corners[i]), type, clip);
        }
    }

    private HBox buildSectionDivider(String label) {
        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(12, 0, 4, 0));
        Label lbl = new Label(label);
        lbl.getStyleClass().add("inspector-section-title");
        Region line = new Region();
        line.setPrefHeight(1);
        line.setMaxHeight(1);
        line.getStyleClass().add("inspector-section-line");
        HBox.setHgrow(line, Priority.ALWAYS);
        row.getChildren().addAll(lbl, line);
        return row;
    }

    /** One trim field. {@code editsEnd}: it edits {@code endClipTrim} (else {@code startClipTrim}). */
    private VBox buildTrimField(Clip clip, String label, boolean editsEnd) {
        final String undoName = "Change " + label;
        return buildPropertyField(label, String.valueOf(editsEnd ? clip.endClipTrim : clip.startClipTrim), newValue -> {
            try {
                float val = Float.parseFloat(newValue);
                float oldVal = editsEnd ? clip.endClipTrim : clip.startClipTrim;
                if (val == oldVal) return;
                context.executePropertyChange(undoName, () -> {
                    if (editsEnd) clip.setEndClipTrim(val); else clip.setStartClipTrim(val);
                    context.refreshTimelineUI();
                    context.saveProject();
                }, () -> {
                    if (editsEnd) clip.setEndClipTrim(oldVal); else clip.setStartClipTrim(oldVal);
                    context.refreshTimelineUI();
                    context.saveProject();
                });
            } catch (Exception ignored) {}
        });
    }

    /** A number field shows a value that something else changed (the clip was dragged), unless it is being typed in. */
    private void follow(VBox field, java.util.function.Supplier<Float> value) {
        TextField tf = (TextField) field.getUserData();
        context.addPropertyUpdater(() -> {
            String now = String.valueOf(value.get());
            if (!tf.isFocused() && !tf.getText().equals(now)) tf.setText(now);
        });
    }

    private VBox buildPropertyField(String label, String value, Consumer<String> onUpdate) {
        VBox box = new VBox(4);
        Label lbl = new Label(label);
        lbl.getStyleClass().add("text-muted");
        lbl.setStyle("-fx-font-size: 11px;");

        TextField tf = new TextField(value);
        tf.getStyleClass().add("editor-textfield");
        tf.setOnAction(e -> onUpdate.accept(tf.getText()));
        tf.focusedProperty().addListener((obs, oldVal, newVal) -> {
            if (!newVal) onUpdate.accept(tf.getText());
        });

        box.getChildren().addAll(lbl, tf);
        box.setUserData(tf);
        return box;
    }

    /**
     * The Name of a clip made from a media file: the file is renamed with it, for every clip that uses it. When it can't be, the old name
     * comes back and the reason shows under the field.
     */
    private VBox buildMediaNameField(Clip clip) {
        Label problem = new Label();
        problem.setWrapText(true);
        problem.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-danger-fg;");
        problem.setVisible(false);
        problem.setManaged(false);
        TextField[] field = new TextField[1];
        VBox box = buildPropertyField(I18n.t("Name"), clip.getClipName(), typed -> {
            if (typed.equals(clip.getClipName())) return;
            String why = null;
            try {
                com.vanvatcorporation.doubleclips.history.RenameMediaCommand rename = com.vanvatcorporation.doubleclips.history.RenameMediaCommand.start(
                        context.getTimeline(), context.getProject().getProjectPath(), clip.getClipName(), typed, "Change Name",
                        context::mediaFilesChanged, p -> context.notice(I18n.t(p)));
                if (rename != null) {
                    Runnable after = () -> {
                        context.refreshTimelineUI();
                        context.saveProject();
                        context.updatePropertiesPaneSoon();
                    };
                    context.executePropertyChange("Change Name", () -> { rename.execute(); after.run(); }, () -> { rename.undo(); after.run(); });
                }
            } catch (com.vanvatcorporation.doubleclips.ProjectLibrary.LibraryException e) {
                why = I18n.t(e.getMessage());
                context.notice(why);   // the panel may be gone already: the field was left by clicking another clip
            }
            field[0].setText(clip.getClipName());
            problem.setText(why == null ? "" : why);
            problem.setVisible(why != null);
            problem.setManaged(why != null);
        });
        field[0] = (TextField) box.getUserData();
        box.getChildren().add(problem);
        return box;
    }

    private VBox buildTextAreaPropertyField(String label, String value, Consumer<String> onUpdate) {
        VBox box = new VBox(4);
        Label lbl = new Label(label);
        lbl.getStyleClass().add("text-muted");
        lbl.setStyle("-fx-font-size: 11px;");

        TextArea ta = new TextArea(value);
        ta.getStyleClass().add("editor-textarea");
        ta.setPrefHeight(80);
        ta.setWrapText(true);
        ta.focusedProperty().addListener((obs, oldVal, newVal) -> {
            if (!newVal) onUpdate.accept(ta.getText());
        });

        box.getChildren().addAll(lbl, ta);
        return box;
    }

    private HBox buildKeyframeablePropertyField(String label, String value, Consumer<String> onUpdate, Clip clip, VideoProperties.ValueType vType) {
        VBox fieldBox = buildPropertyField(label, value, onUpdate);
        HBox.setHgrow(fieldBox, Priority.ALWAYS);
        TextField tf = (TextField) fieldBox.getUserData();

        context.addPropertyUpdater(() -> {
            float time = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
            if (clip.keyframes != null && !tf.isFocused()) tf.setText(shortNumber(clip.keyframes.getValueAtTime(clip, time, vType)));
        });

        return new HBox(4, fieldBox, buildResetButton(label, false, clip, java.util.List.of(vType)), buildKeyButton(label, clip, vType));
    }

    private Button buildKeyButton(String label, Clip clip, VideoProperties.ValueType vType) {
        // The diamond: hollow = not animated, half = animated but no keyframe at the playhead,
        // filled purple = this property has a keyframe at the playhead.
        Button kfBtn = new Button();
        kfBtn.getStyleClass().add("tool-button");
        kfBtn.setPadding(new Insets(4));
        kfBtn.setMaxHeight(Double.MAX_VALUE);

        KeyDiamond diamond = new KeyDiamond();
        diamond.setState(clip.keyframes.stateAt(clip, context.getCurrentTime(), vType));
        kfBtn.setGraphic(diamond);
        kfBtn.setDisable(!playheadInside(clip, context.getCurrentTime()));

        context.addPropertyUpdater(() -> {
            float time = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
            diamond.setState(clip.keyframes.stateAt(clip, time, vType));
            kfBtn.setDisable(!playheadInside(clip, time));
        });

        kfBtn.setOnAction(e -> {
            float time = context.getCurrentTime();
            if (!playheadInside(clip, time)) return;
            KeyframesSnapshot before = KeyframesSnapshot.of(clip);
            int frameRate = context.getVideoSettings().frameRate;
            context.executePropertyChange("Keyframe " + label, () -> {
                clip.keyframes.toggleKeyLinked(clip, time, vType, frameRate);   // X/Y pairs key together while neither is animated
                context.refreshTimelineUI();
                context.saveProject();
                context.updatePropertiesPane();
            }, () -> {
                before.restore(clip);
                context.refreshTimelineUI();
                context.saveProject();
                context.updatePropertiesPane();
            });
        });

        return kfBtn;
    }

    private HBox buildTogglePropertyField(String label, boolean isSelected, Consumer<Boolean> onUpdate) {
        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);
        Label lbl = new Label(label);
        lbl.getStyleClass().add("text-muted");
        lbl.setStyle("-fx-font-size: 11px;");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        ToggleButton toggle = new ToggleButton();
        toggle.getStyleClass().add("pill-toggle");
        toggle.setSelected(isSelected);
        toggle.setOnAction(e -> onUpdate.accept(toggle.isSelected()));
        row.getChildren().addAll(lbl, spacer, toggle);
        return row;
    }
}
