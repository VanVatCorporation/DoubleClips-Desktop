package com.vanvatcorporation.doubleclips.ui.overlays;

import com.vanvatcorporation.doubleclips.i18n.AppLanguage;
import com.vanvatcorporation.doubleclips.i18n.I18n;

import atlantafx.base.controls.ToggleSwitch;
import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.event.EventHandler;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

import java.util.function.Consumer;

public class SettingsOverlay extends StackPane {

    private final Consumer<Void> onClose;
    private final AppSettings settings = AppSettings.getInstance();
    /** Every shortcut row by its title, so a new shortcut can be checked against the others. */
    private final java.util.Map<String, javafx.beans.property.StringProperty> keybindRows = new java.util.LinkedHashMap<>();

    public SettingsOverlay(Consumer<Void> onClose) {
        this.onClose = onClose;
        build();
    }

    /** Builds (or, after a language change, rebuilds) the whole settings card in the current language. */
    private void build() {
        getChildren().clear();
        keybindRows.clear();

        // Background Dimming
        getStyleClass().add("modal-overlay");

        // Main Settings Card
        VBox settingsCard = new VBox(20);
        settingsCard.getStyleClass().add("creation-dialog");
        settingsCard.setMaxSize(500, 600);
        settingsCard.setPadding(new Insets(30));

        // Header
        HBox header = new HBox();
        header.setAlignment(Pos.CENTER_LEFT);
        Label titleLabel = new Label(I18n.t("App Settings"));
        titleLabel.setStyle("-fx-font-size: 24px; -fx-font-weight: bold;");
        
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        
        Button closeBtn = new Button();
        closeBtn.setGraphic(new FontIcon(MaterialDesignC.CLOSE));
        closeBtn.getStyleClass().add("button-transparent");
        closeBtn.setOnAction(e -> onClose.accept(null));
        
        header.getChildren().addAll(titleLabel, spacer, closeBtn);

        // Scrollable content
        ScrollPane scrollPane = new ScrollPane();
        scrollPane.setFitToWidth(true);
        scrollPane.getStyleClass().add("edge-to-edge");
        scrollPane.setStyle("-fx-background-color: transparent;");

        VBox content = new VBox(25);
        content.setPadding(new Insets(10, 5, 10, 5));

        // --- GENERAL GROUP ---
        VBox generalGroup = createGroup(I18n.t("GENERAL"));
        
        // Theme Mode
        HBox themeRow = createSettingRow(I18n.t("Appearance"), I18n.t("Choose your preferred theme"), new FontIcon(MaterialDesignP.PALETTE));
        ComboBox<String> themeCombo = new ComboBox<>();
        themeCombo.getItems().addAll("Dark", "Light", "System");
        // The values stay "Dark" / "Light" / "System" (the setting is read from them); only what is shown is translated.
        themeCombo.setConverter(new javafx.util.StringConverter<String>() {
            @Override public String toString(String value) { return value == null ? "" : I18n.t(value); }
            @Override public String fromString(String text) { return text; }
        });
        themeCombo.setValue(capitalize(settings.getThemeMode()));
        themeCombo.setOnAction(e -> settings.setThemeMode(themeCombo.getValue().toLowerCase()));
        themeRow.getChildren().add(themeCombo);

        // Language: "System Default" first, then the languages alphabetically by their own names (they are never translated)
        HBox languageRow = createSettingRow(I18n.t("Language"), I18n.t("Choose the language of the app"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignT.TRANSLATE));
        ComboBox<LanguageChoice> languageCombo = new ComboBox<>();
        languageCombo.getItems().add(new LanguageChoice(AppLanguage.SYSTEM, I18n.t("System Default")));
        for (AppLanguage.Language language : AppLanguage.sortedForPicker()) {
            languageCombo.getItems().add(new LanguageChoice(language.code, language.nativeName));
        }
        LanguageChoice current = languageCombo.getItems().get(0);
        for (LanguageChoice choice : languageCombo.getItems()) {
            if (choice.code.equals(settings.getLanguage())) current = choice;
        }
        languageCombo.setValue(current);
        languageCombo.setOnAction(e -> {
            LanguageChoice picked = languageCombo.getValue();
            if (picked == null || picked.code.equals(settings.getLanguage())) return;
            settings.setLanguage(picked.code); // the app switches language (see DoubleClipsDesktop) ...
            javafx.application.Platform.runLater(this::build); // ... and this card shows it at once
        });
        languageRow.getChildren().add(languageCombo);

        // Ads Popup
        HBox adsRow = createSettingRow(I18n.t("Ads Popup"), I18n.t("Show occasional promotional popups"), new FontIcon(MaterialDesignB.BULLHORN));
        ToggleSwitch adsSwitch = new ToggleSwitch();
        adsSwitch.selectedProperty().bindBidirectional(settings.adsPopupProperty());
        adsRow.getChildren().add(adsSwitch);

        // Notifications
        HBox notifyRow = createSettingRow(I18n.t("Early Access Notifications"), I18n.t("Get notified about new features and issues"), new FontIcon(MaterialDesignB.BELL_RING));
        ToggleSwitch notifySwitch = new ToggleSwitch();
        notifySwitch.selectedProperty().bindBidirectional(settings.earlyAccessNotificationsProperty());
        notifyRow.getChildren().add(notifySwitch);

        HBox motionRow = createSettingRow(I18n.t("Layout animations"), I18n.t("Pages and cards of the main window move a little when they appear"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignM.MOTION_OUTLINE));
        ToggleSwitch motionSwitch = new ToggleSwitch();
        motionSwitch.selectedProperty().bindBidirectional(settings.layoutAnimationsProperty());
        motionRow.getChildren().add(motionSwitch);
        generalGroup.getChildren().addAll(themeRow, new Separator(), languageRow, new Separator(), motionRow, new Separator(), adsRow, new Separator(), notifyRow);
        
        // --- EDITING ---
        VBox editingGroup = createGroup(I18n.t("EDITING"));
        HBox durationRow = createSettingRow(I18n.t("Default clip duration"),
                I18n.t("Seconds given to text, images, effects and anything else without a length of its own"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignT.TIMER_OUTLINE));
        TextField durationField = new TextField(formatSeconds(settings.getDefaultClipDuration()));
        durationField.setPrefWidth(90);
        durationField.setMinWidth(Region.USE_PREF_SIZE);
        Runnable commitDuration = () -> {
            try {
                float v = Float.parseFloat(durationField.getText().trim().replace(',', '.'));
                if (v > 0f && !Float.isNaN(v) && !Float.isInfinite(v)) settings.setDefaultClipDuration(v);
            } catch (NumberFormatException ignored) { }
            durationField.setText(formatSeconds(settings.getDefaultClipDuration()));   // shows what was kept (clamped, or the old value)
        };
        durationField.setOnAction(e -> commitDuration.run());
        durationField.focusedProperty().addListener((obs, was, now) -> { if (!now) commitDuration.run(); });
        Label secondsLabel = new Label(I18n.t("s"));
        durationRow.getChildren().addAll(durationField, secondsLabel);
        // Auto-save, and how long nothing must happen before it (only shown while it is on)
        HBox autoSaveRow = createSettingRow(I18n.t("Auto-save"),
                I18n.t("Saves the project by itself. Off: it is saved when you press Save, export it or close it"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignC.CONTENT_SAVE_OUTLINE));
        ToggleSwitch autoSaveSwitch = new ToggleSwitch();
        autoSaveSwitch.setId("auto-save");
        autoSaveSwitch.selectedProperty().bindBidirectional(settings.autoSaveProperty());
        autoSaveRow.getChildren().add(autoSaveSwitch);
        HBox idleRow = createSettingRow(I18n.t("Save after"),
                I18n.t("Seconds without an edit before it saves. Any edit, click or key starts the wait over; playing the timeline doesn't"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignT.TIMER_SAND));
        TextField idleField = new TextField(formatSeconds(settings.getAutoSaveSeconds()));
        idleField.setId("auto-save-seconds");
        idleField.setPrefWidth(90);
        idleField.setMinWidth(Region.USE_PREF_SIZE);
        Runnable commitIdle = () -> {
            try {
                float v = Float.parseFloat(idleField.getText().trim().replace(',', '.'));
                if (v > 0f && !Float.isInfinite(v)) settings.setAutoSaveSeconds(v);
            } catch (NumberFormatException ignored) { }
            idleField.setText(formatSeconds(settings.getAutoSaveSeconds()));   // shows what was kept
        };
        idleField.setOnAction(e -> commitIdle.run());
        idleField.focusedProperty().addListener((obs, was, now) -> { if (!now) commitIdle.run(); });
        idleRow.getChildren().addAll(idleField, new Label(I18n.t("s")));
        VBox idleBox = new VBox(editingGroup.getSpacing(), new Separator(), idleRow);
        idleBox.visibleProperty().bind(autoSaveSwitch.selectedProperty());
        idleBox.managedProperty().bind(idleBox.visibleProperty());
        VBox autoSaveBox = new VBox(autoSaveRow, idleBox);
        VBox.setMargin(idleBox, new javafx.geometry.Insets(editingGroup.getSpacing(), 0, 0, 0));
        // Import: what a NEW project does with the media it imports (each project has its own switch in the editor's preview options).
        HBox importRow = createSettingRow(I18n.t("Copy imported media into new projects"),
                I18n.t("On: a copy goes into the project's Clips folder. Off: the project only points at the original file (a moved or deleted file then has to be linked again)"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignF.FILE_MOVE_OUTLINE));
        ToggleSwitch importSwitch = new ToggleSwitch();
        importSwitch.selectedProperty().bindBidirectional(settings.importCopiesMediaProperty());
        importRow.getChildren().add(importSwitch);
        // Export: from this speed on the nearest keyframe may stand in for the exact frame (FastSpeedup)
        HBox speedupRow = createSettingRow(I18n.t("Fast speedup"),
                I18n.t("Clips at this speed or faster export much quicker by using the nearest keyframe, at most a quarter of a frame off. 0 = always the exact frame"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignF.FAST_FORWARD_OUTLINE));
        TextField speedupField = new TextField(formatSeconds(settings.getFastSpeedup()));
        speedupField.setId("fast-speedup");
        speedupField.setPrefWidth(90);
        speedupField.setMinWidth(Region.USE_PREF_SIZE);
        Runnable commitSpeedup = () -> {
            try {
                float v = Float.parseFloat(speedupField.getText().trim().replace(',', '.').replaceAll("[xX]$", ""));
                if (v >= 0f && !Float.isInfinite(v)) settings.setFastSpeedup(v);
            } catch (NumberFormatException ignored) { }
            speedupField.setText(formatSeconds(settings.getFastSpeedup()));   // shows what was kept
        };
        speedupField.setOnAction(e -> commitSpeedup.run());
        speedupField.focusedProperty().addListener((obs, was, now) -> { if (!now) commitSpeedup.run(); });
        speedupRow.getChildren().addAll(speedupField, new Label("x"));
        // How fast the timeline scrolls while a clip or a trim handle is held at its edge
        HBox edgeRow = createSettingRow(I18n.t("Edge scroll speed"),
                I18n.t("How fast the timeline scrolls while a clip, a trim handle or a selection is held at its edge. 100% = normal"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignG.GESTURE_SWIPE_HORIZONTAL));
        javafx.scene.control.Slider edgeSlider = new javafx.scene.control.Slider(
                AppSettings.MIN_EDGE_SCROLL_SPEED, AppSettings.MAX_EDGE_SCROLL_SPEED, settings.getEdgeScrollSpeed());
        edgeSlider.setId("edge-scroll-speed");
        edgeSlider.setMajorTickUnit(25);
        edgeSlider.setMinorTickCount(0);
        edgeSlider.setBlockIncrement(25);
        edgeSlider.setSnapToTicks(true);
        edgeSlider.setPrefWidth(110);
        edgeSlider.setMinWidth(Region.USE_PREF_SIZE);
        Label edgeValue = new Label(settings.getEdgeScrollSpeed() + "%");
        edgeValue.setMinWidth(44);
        edgeSlider.valueProperty().addListener((obs, was, now) -> {
            settings.setEdgeScrollSpeed(now.intValue());
            edgeValue.setText(settings.getEdgeScrollSpeed() + "%");
        });
        edgeRow.getChildren().addAll(edgeSlider, edgeValue);
        // What clips catch while they are moved or trimmed on the timeline
        HBox snappingRow = createSettingRow(I18n.t("Clip snapping"),
                I18n.t("What clips catch when moved or trimmed. Nearby: the playhead, the same track and its neighbors. All: every track, clip edges and keyframes"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignM.MAGNET));
        ComboBox<String> snappingBox = new ComboBox<>();
        snappingBox.setId("clip-snapping");
        snappingBox.getItems().addAll(AppSettings.CLIP_SNAPPINGS);
        snappingBox.setValue(settings.getClipSnapping());
        snappingBox.setMinWidth(Region.USE_PREF_SIZE);
        snappingBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(String mode) {
                if (mode == null) return "";
                return switch (mode) {
                    case "none" -> I18n.t("None");
                    case "all" -> I18n.t("All tracks");
                    default -> I18n.t("Nearby tracks");
                };
            }
            @Override public String fromString(String text) { return settings.getClipSnapping(); }
        });
        snappingBox.valueProperty().addListener((obs, was, now) -> settings.setClipSnapping(now));
        snappingRow.getChildren().add(snappingBox);
        // The tiles of the pickers
        HBox autoplayRow = createSettingRow(I18n.t("Play previews in pickers"),
                I18n.t("Transitions, effects and animations play by themselves while you choose. Off: only the one under the mouse plays"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignP.PLAY_BOX_MULTIPLE_OUTLINE));
        CheckBox autoplayCheck = new CheckBox();
        autoplayCheck.setId("picker-autoplay");
        autoplayCheck.setSelected(settings.isPickerAutoplay());
        autoplayCheck.selectedProperty().addListener((obs, was, now) -> settings.setPickerAutoplay(now));
        autoplayRow.getChildren().add(autoplayCheck);
        editingGroup.getChildren().addAll(autoSaveBox, new Separator(), durationRow, new Separator(), importRow, new Separator(), speedupRow, new Separator(),
                snappingRow, new Separator(), com.vanvatcorporation.doubleclips.ui.TrackHeightRow.build(), new Separator(), autoplayRow, new Separator(), edgeRow);

        // --- EXPORT ---
        VBox exportGroup = createGroup(I18n.t("EXPORT"));
        HBox exportLayoutRow = createSettingRow(I18n.t("Export layout"),
                I18n.t("Overhaul: two simple cards. Legacy: the window with the FFmpeg command, the log and the progress bars"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignE.EXPORT_VARIANT));
        ComboBox<Boolean> exportLayoutBox = new ComboBox<>();
        exportLayoutBox.setId("export-layout");
        exportLayoutBox.getItems().addAll(true, false);
        exportLayoutBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(Boolean overhaul) { return overhaul == null ? "" : I18n.t(overhaul ? "Overhaul" : "Legacy"); }
            @Override public Boolean fromString(String text) { return settings.isExportOverhaul(); }
        });
        exportLayoutBox.setValue(settings.isExportOverhaul());
        exportLayoutBox.setMinWidth(Region.USE_PREF_SIZE);
        exportLayoutRow.getChildren().add(exportLayoutBox);
        HBox framesRow = createSettingRow(I18n.t("Show frames while exporting"),
                I18n.t("The Overhaul layout shows the frame being rendered. With the FFmpeg engine it shows the project's picture"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignI.IMAGE_OUTLINE));
        CheckBox framesCheck = new CheckBox();
        framesCheck.setId("export-show-frames");
        framesCheck.setSelected(settings.isExportShowsFrames());
        framesCheck.selectedProperty().addListener((obs, was, now) -> settings.setExportShowsFrames(now));
        framesRow.getChildren().add(framesCheck);
        framesRow.setDisable(!settings.isExportOverhaul());
        exportLayoutBox.valueProperty().addListener((obs, was, now) -> {
            settings.setExportOverhaul(now);
            framesRow.setDisable(!now);
        });
        exportGroup.getChildren().addAll(exportLayoutRow, new Separator(), framesRow);

        VBox rangesGroup = createGroup(I18n.t("PROPERTY SLIDERS"));
        com.vanvatcorporation.doubleclips.ui.PropertyRangeSettings.addTo(rangesGroup);

        // --- KEYBOARD SHORTCUTS ---
        VBox shortcutsGroup = createGroup(I18n.t("KEYBOARD SHORTCUTS"));
        HBox saveRow = createKeybindRow(I18n.t("Save"), I18n.t("Shortcut to save the project"), settings.saveKeybindProperty());
        HBox undoRow = createKeybindRow(I18n.t("Undo"), I18n.t("Shortcut to revert last action"), settings.undoKeybindProperty());
        HBox redoRow = createKeybindRow(I18n.t("Redo"), I18n.t("Shortcut to re-apply reverted action"), settings.redoKeybindProperty());
        HBox deleteRow = createKeybindRow(I18n.t("Delete Clip/Track"), I18n.t("Shortcut to delete selected items"), settings.deleteKeybindProperty());
        HBox selectAllRow = createKeybindRow(I18n.t("Select All"), I18n.t("Shortcut to select all clips"), settings.selectAllKeybindProperty());
        HBox togglePlayRow = createKeybindRow(I18n.t("Toggle Play/Pause"), I18n.t("Shortcut to play/pause preview"), settings.togglePlayKeybindProperty());
        HBox copyRow = createKeybindRow(I18n.t("Copy"), I18n.t("Shortcut to copy elements"), settings.toggleCopyProperty());
        HBox cutRow = createKeybindRow(I18n.t("Cut"), I18n.t("Shortcut to cut elements (they move when you paste)"), settings.toggleCutProperty());
        HBox pasteRow = createKeybindRow(I18n.t("Paste"), I18n.t("Shortcut to paste elements"), settings.togglePasteProperty());
        HBox groupRow = createKeybindRow(I18n.t("Group"), I18n.t("Shortcut to group the selected clips"), settings.groupKeybindProperty());
        HBox ungroupRow = createKeybindRow(I18n.t("Ungroup"), I18n.t("Shortcut to ungroup the selected clips"), settings.ungroupKeybindProperty());
        HBox prevFrameRow = createKeybindRow(I18n.t("Previous frame"), I18n.t("Shortcut to move the playhead one frame back"), settings.prevFrameKeybindProperty());
        HBox nextFrameRow = createKeybindRow(I18n.t("Next frame"), I18n.t("Shortcut to move the playhead one frame on"), settings.nextFrameKeybindProperty());
        shortcutsGroup.getChildren().addAll(
                saveRow, new Separator(),
                undoRow, new Separator(),
                redoRow, new Separator(),
                deleteRow, new Separator(),
                selectAllRow, new Separator(),
                togglePlayRow, new Separator(),
                prevFrameRow, new Separator(),
                nextFrameRow, new Separator(),
                copyRow, new Separator(),
                cutRow, new Separator(),
                pasteRow, new Separator(),
                groupRow, new Separator(),
                ungroupRow);

        // --- EDITOR LAYOUT ---
        VBox layoutGroup = createGroup(I18n.t("EDITOR LAYOUT"));
        HBox layoutRow = createSettingRow(I18n.t("Restore default layout"),
                I18n.t("Dock every panel back in its original place and size (the editor you have open updates right away)"),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignR.RESTORE));
        Button restoreLayoutBtn = new Button(I18n.t("Restore"));
        restoreLayoutBtn.setOnAction(e -> {
            com.vanvatcorporation.doubleclips.ui.DockManager.resetAllToDefault();
            restoreLayoutBtn.setText(I18n.t("Restored \u2713"));
        });
        restoreLayoutBtn.setMinWidth(Region.USE_PREF_SIZE);
        layoutRow.getChildren().add(restoreLayoutBtn);
        layoutGroup.getChildren().add(layoutRow);

        // --- HIDDEN CONTENT ---
        // Asset authors hidden in the Assets tab and templates hidden in the template preview (both only on this computer).
        VBox hiddenGroup = createGroup(I18n.t("HIDDEN CONTENT"));
        HBox hiddenRow = createSettingRow(I18n.t("Hidden content"),
                com.vanvatcorporation.doubleclips.ui.HiddenContentWindow.summary(),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignT.TUNE));
        Label hiddenSummary = (Label) ((VBox) hiddenRow.getChildren().get(1)).getChildren().get(1);
        Button manageHidden = new Button(I18n.t("Manage\u2026"));
        manageHidden.setMinWidth(Region.USE_PREF_SIZE);
        manageHidden.setOnAction(e -> com.vanvatcorporation.doubleclips.ui.HiddenContentWindow.show(
                manageHidden.getScene() == null ? null : manageHidden.getScene().getWindow(),
                () -> hiddenSummary.setText(com.vanvatcorporation.doubleclips.ui.HiddenContentWindow.summary())));
        hiddenRow.getChildren().add(manageHidden);
        hiddenGroup.getChildren().add(hiddenRow);

        // --- VANVATDRIVE ---
        // This setting lives on the account (shared with the web and the Drive apps), so it is not stored on this computer.
        VBox driveGroup = createGroup(I18n.t("VANVATDRIVE"));
        HBox thumbsRow = createSettingRow(I18n.t("Preview thumbnails"),
                I18n.t("Shows small previews of your images in the Storage tab. Every preview downloads the image once, so it uses your daily download allowance."),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignI.IMAGE_MULTIPLE_OUTLINE));
        ToggleSwitch thumbsSwitch = new ToggleSwitch();
        thumbsSwitch.setSelected(true);
        thumbsSwitch.setDisable(true);                                   // until the account's current value is known
        thumbsRow.getChildren().add(thumbsSwitch);
        driveGroup.getChildren().add(thumbsRow);
        // The full pages (web): the Terms of Service of Van Vat Drive and the shared Privacy Policy.
        javafx.scene.control.Hyperlink terms = new javafx.scene.control.Hyperlink(I18n.t("Van Vat Drive Terms of Service"));
        terms.setOnAction(e -> com.vanvatcorporation.doubleclips.ui.components.QuotaUi.openUrl(
                com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive.client.legalPageUrl("terms", null)));
        javafx.scene.control.Hyperlink privacy = new javafx.scene.control.Hyperlink(I18n.t("Privacy Policy"));
        privacy.setOnAction(e -> com.vanvatcorporation.doubleclips.ui.components.QuotaUi.openUrl(
                com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive.client.legalPageUrl("privacy", null)));
        driveGroup.getChildren().add(new HBox(18, terms, privacy));
        bindDriveThumbnails(thumbsSwitch);

        // --- ABOUT: the third-party software inside the app and its licences ---
        VBox aboutGroup = createGroup(I18n.t("ABOUT"));
        HBox licensesRow = createSettingRow(I18n.t("Open-source licences"),
                I18n.t("The third-party software DoubleClips is built with, and its licences."),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignS.SCALE_BALANCE));
        Button licensesBtn = new Button(I18n.t("View"));
        licensesBtn.setOnAction(e -> {
            final LicensesOverlay[] ref = new LicensesOverlay[1];
            ref[0] = new LicensesOverlay(v -> getChildren().remove(ref[0]));
            getChildren().add(ref[0]);         // over the settings card; closing it shows the card again
        });
        licensesRow.getChildren().add(licensesBtn);
        aboutGroup.getChildren().add(licensesRow);
        // The OpenEditz terms (the ones asked when you sign in) and the shared privacy policy: the full pages on the web.
        javafx.scene.control.Hyperlink appTerms = new javafx.scene.control.Hyperlink(I18n.t("OpenEditz Terms of Service"));
        appTerms.setOnAction(e -> com.vanvatcorporation.doubleclips.ui.components.QuotaUi.openUrl(
                com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms.pageUrl("terms")));
        javafx.scene.control.Hyperlink appPrivacy = new javafx.scene.control.Hyperlink(I18n.t("Privacy Policy"));
        appPrivacy.setOnAction(e -> com.vanvatcorporation.doubleclips.ui.components.QuotaUi.openUrl(
                com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms.pageUrl("privacy")));
        aboutGroup.getChildren().add(new HBox(18, appTerms, appPrivacy));

        // --- ADVANCED EDITING (EXPERIMENTAL): hidden until the ABOUT title is tapped 7 times, like a developer mode ---
        VBox advancedGroup = createGroup(I18n.t("ADVANCED EDITING (EXPERIMENTAL)"));
        HBox advancedRow = createSettingRow(I18n.t("Advanced editing (Experimental)"),
                I18n.t("Formulas on clip properties (text, position, scale, opacity...) and scripts from Assets. Experimental: it can break projects, and only this computer has it switched on."),
                new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignF.FUNCTION_VARIANT));
        ToggleSwitch advancedSwitch = new ToggleSwitch();
        advancedSwitch.setSelected(settings.isAdvancedEditing());
        advancedSwitch.selectedProperty().addListener((obs, was, now) -> {
            if (now && !settings.isAdvancedEditing() && !settings.isAdvancedEditingWarned()) {
                javafx.scene.control.Alert a = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING,
                        I18n.t("Advanced editing is EXPERIMENTAL. Formulas and scripts can break your projects or make them behave unexpectedly. Back up your projects before using it (Home > project menu > Backup).\n\nTurn it on?"),
                        javafx.scene.control.ButtonType.YES, javafx.scene.control.ButtonType.CANCEL);
                a.setTitle(I18n.t("Advanced editing (Experimental)"));
                a.setHeaderText(I18n.t("Experimental feature"));
                if (a.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL) != javafx.scene.control.ButtonType.YES) {
                    advancedSwitch.setSelected(false);
                    return;
                }
                settings.setAdvancedEditingWarned(true);
            }
            settings.setAdvancedEditing(now);
        });
        advancedRow.getChildren().add(advancedSwitch);
        advancedGroup.getChildren().add(advancedRow);
        advancedGroup.setVisible(settings.isAdvancedEditingUnlocked());
        advancedGroup.setManaged(settings.isAdvancedEditingUnlocked());
        // The 7 taps on the ABOUT title.
        final int[] taps = {0};
        javafx.scene.Node aboutTitle = aboutGroup.getChildren().isEmpty() ? null : aboutGroup.getChildren().get(0);
        if (aboutTitle != null) {
            aboutTitle.setOnMouseClicked(ev -> {
                if (settings.isAdvancedEditingUnlocked()) return;
                if (++taps[0] >= 7) {
                    settings.setAdvancedEditingUnlocked(true);
                    advancedGroup.setVisible(true);
                    advancedGroup.setManaged(true);
                }
            });
        }

        content.getChildren().addAll(generalGroup, editingGroup, exportGroup, rangesGroup, shortcutsGroup, layoutGroup, hiddenGroup, driveGroup, new com.vanvatcorporation.doubleclips.mcp.McpSettingsGroup(), advancedGroup, aboutGroup);
        scrollPane.setContent(content);

        settingsCard.getChildren().addAll(header, scrollPane);
        getChildren().add(settingsCard);

        // Background click to close
        this.setOnMouseClicked(e -> {
            if (e.getTarget() == this) {
                onClose.accept(null);
            }
        });
    }

    private static String formatSeconds(float v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    /** One entry of the language picker: the stored value ("system" or a code) and what is shown for it. */
    private static final class LanguageChoice {
        final String code;
        final String label;

        LanguageChoice(String code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private void bindDriveThumbnails(ToggleSwitch sw) {
        if (!com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive.hasSession()) {
            sw.setTooltip(new Tooltip(I18n.t("Sign in from the Profile tab to change this.")));
            return;
        }
        Thread loader = new Thread(() -> {
            try {
                boolean on = com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive.client.me().previewThumbnails;
                javafx.application.Platform.runLater(() -> { sw.setSelected(on); sw.setDisable(false); attachThumbnailsListener(sw); });
            } catch (Exception e) {
                javafx.application.Platform.runLater(() -> sw.setTooltip(new Tooltip(I18n.f("Couldn't load this setting: %s", e.getMessage()))));
            }
        }, "drive-settings-load");
        loader.setDaemon(true);
        loader.start();
    }

    private void attachThumbnailsListener(ToggleSwitch sw) {
        sw.selectedProperty().addListener((obs, was, on) -> {
            Thread saver = new Thread(() -> {
                try {
                    com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive.client.updateSettings(on);
                } catch (Exception e) {
                    javafx.application.Platform.runLater(() -> {      // the server refused: roll back
                        sw.setSelected(was);
                        new Alert(Alert.AlertType.ERROR, e.getMessage() == null ? I18n.t("Couldn't save the setting.") : e.getMessage()).showAndWait();
                    });
                }
            }, "drive-settings-save");
            saver.setDaemon(true);
            saver.start();
        });
    }

    private VBox createGroup(String title) {
        VBox group = new VBox(15);
        group.getStyleClass().add("settings-group");
        group.setPadding(new Insets(20));
        
        Label header = new Label(title);
        header.getStyleClass().add("settings-header");
        header.setStyle("-fx-font-size: 12px; -fx-text-fill: -color-fg-muted; -fx-font-weight: bold;");
        
        group.getChildren().add(header);
        return group;
    }

    private HBox createSettingRow(String title, String description, FontIcon icon) {
        HBox row = new HBox(15);
        row.setAlignment(Pos.CENTER_LEFT);
        
        icon.getStyleClass().add("settings-row-icon");   // colour + size from the stylesheet (inline styles break the icon font)
        
        VBox textVBox = new VBox(2);
        Label titleLabel = new Label(title);
        titleLabel.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        Label descLabel = new Label(description);
        descLabel.getStyleClass().add("text-muted");
        descLabel.setStyle("-fx-font-size: 12px;");
        descLabel.setWrapText(true);
        textVBox.getChildren().addAll(titleLabel, descLabel);
        textVBox.setMinWidth(0);
        HBox.setHgrow(textVBox, Priority.ALWAYS);

        row.getChildren().addAll(icon, textVBox);
        return row;
    }

    private HBox createKeybindRow(String title, String description, javafx.beans.property.StringProperty bindProperty) {
        HBox row = new HBox(15);
        row.setAlignment(Pos.CENTER_LEFT);
        
        FontIcon icon = new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignK.KEYBOARD);
        icon.getStyleClass().add("settings-row-icon");   // colour + size from the stylesheet (inline styles break the icon font)
        
        VBox textVBox = new VBox(2);
        Label titleLabel = new Label(title);
        titleLabel.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        Label descLabel = new Label(description);
        descLabel.getStyleClass().add("text-muted");
        descLabel.setStyle("-fx-font-size: 12px;");
        descLabel.setWrapText(true);
        textVBox.getChildren().addAll(titleLabel, descLabel);
        textVBox.setMinWidth(0);
        HBox.setHgrow(textVBox, Priority.ALWAYS);
        
        Button keyBtn = new Button(formatForDisplay(bindProperty.get()));
        keyBtn.setMinWidth(100);
        keyBtn.getStyleClass().add("button-transparent");
        keyBtn.setStyle("-fx-border-color: -color-border-default; -fx-border-radius: 4;");
        
        keybindRows.put(title, bindProperty);

        keyBtn.setOnAction(e -> {
            keyBtn.setText(I18n.t("Press key..."));
            settings.setRecordingKeybind(true); // the editor must not react to this key press
            keyBtn.requestFocus();

            // Both the key filter and the focus listener must be able to undo each other, hence the holders.
            final EventHandler<KeyEvent>[] keyFilter = new EventHandler[1];
            final javafx.beans.value.ChangeListener<Boolean>[] focusListener = new javafx.beans.value.ChangeListener[1];
            final Runnable finish = () -> {
                settings.setRecordingKeybind(false);
                keyBtn.removeEventFilter(KeyEvent.ANY, keyFilter[0]);
                keyBtn.focusedProperty().removeListener(focusListener[0]);
            };

            keyFilter[0] = ke -> {
                ke.consume();
                if (ke.getEventType() != KeyEvent.KEY_PRESSED) return;

                KeyCode code = ke.getCode();
                if (code == KeyCode.ESCAPE) {
                    keyBtn.setText(formatForDisplay(bindProperty.get()));
                    finish.run();
                    return;
                }

                String combo = "";
                if (ke.isControlDown() && code != KeyCode.CONTROL) {
                    combo += "Control+";
                }
                if (ke.isAltDown() && code != KeyCode.ALT) {
                    combo += "Alt+";
                }
                if (ke.isShiftDown() && code != KeyCode.SHIFT) {
                    combo += "Shift+";
                }
                if (ke.isMetaDown() && code != KeyCode.META && code != KeyCode.COMMAND && code != KeyCode.WINDOWS) {
                    combo += "Meta+";
                }

                if (!code.isModifierKey()) {
                    combo += code.name();

                    // Two actions on one shortcut would make one of them unreachable: refuse and say which.
                    String clash = findConflict(combo, bindProperty);
                    if (clash != null) {
                        keyBtn.setText(I18n.f("Used by %s", clash));
                        javafx.animation.PauseTransition back = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(1.6));
                        back.setOnFinished(ev -> keyBtn.setText(formatForDisplay(bindProperty.get())));
                        back.play();
                    } else {
                        bindProperty.set(combo);
                        keyBtn.setText(formatForDisplay(combo));
                    }
                    finish.run();
                }
            };
            focusListener[0] = (obs, was, now) -> {
                if (!now) { // clicked elsewhere: stop recording so the editor shortcuts come back
                    keyBtn.setText(formatForDisplay(bindProperty.get()));
                    finish.run();
                }
            };
            keyBtn.addEventFilter(KeyEvent.ANY, keyFilter[0]);
            keyBtn.focusedProperty().addListener(focusListener[0]);
        });

        bindProperty.addListener((obs, oldVal, newVal) -> keyBtn.setText(formatForDisplay(newVal)));
        
        row.getChildren().addAll(icon, textVBox, keyBtn);
        return row;
    }

    /** Title of the action that already uses {@code combo} (ignoring the property being edited), or null. */
    private String findConflict(String combo, javafx.beans.property.StringProperty editing) {
        String wanted = canonicalCombo(combo);
        for (java.util.Map.Entry<String, javafx.beans.property.StringProperty> en : keybindRows.entrySet()) {
            if (en.getValue() == editing) continue;
            if (canonicalCombo(en.getValue().get()).equals(wanted)) return en.getKey();
        }
        return null;
    }

    /** "Shortcut+Shift+Z", "Cmd+Shift+Z" and "Meta+Shift+Z" (on a Mac) are the same key: compare them as one. */
    private static String canonicalCombo(String combo) {
        if (combo == null) return "";
        boolean mac = System.getProperty("os.name").toLowerCase().contains("mac");
        java.util.List<String> mods = new java.util.ArrayList<>();
        String key = "";
        for (String part : combo.split("\\+")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            switch (p.toLowerCase()) {
                case "shortcut": mods.add(mac ? "meta" : "control"); break;
                case "ctrl": case "control": mods.add("control"); break;
                case "cmd": case "command": case "meta": mods.add("meta"); break;
                case "alt": mods.add("alt"); break;
                case "shift": mods.add("shift"); break;
                default: key = p.toUpperCase();
            }
        }
        java.util.Collections.sort(mods);
        return String.join("+", mods) + "+" + key;
    }

    private String formatForDisplay(String combo) {
        if (combo == null) return "";
        String display = combo;
        if (System.getProperty("os.name").toLowerCase().contains("mac")) {
            display = display.replace("Meta+", "Cmd+").replace("Shortcut+", "Cmd+");
        }
        return display.replace("Control+", "Ctrl+").replace("Shortcut+", "Ctrl+");
    }

    private String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.substring(0, 1).toUpperCase() + s.substring(1);
    }
}
