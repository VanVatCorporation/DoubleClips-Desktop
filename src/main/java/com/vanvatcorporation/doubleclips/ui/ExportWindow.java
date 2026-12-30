package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ExportEstimate;
import com.vanvatcorporation.doubleclips.ExportFormat;
import com.vanvatcorporation.doubleclips.ExportSmoothing;
import com.vanvatcorporation.doubleclips.ExportSteps;
import javafx.scene.layout.GridPane;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.FFmpegEdit;
import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.OpenGLEdit;
import com.vanvatcorporation.doubleclips.OpenGLEditNative;
import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.helper.IOHelper;
import com.vanvatcorporation.doubleclips.helper.android.AlertDialog;
import com.vanvatcorporation.doubleclips.helper.android.Context;
import com.vanvatcorporation.doubleclips.manager.LoggingManager;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import okhttp3.*;
import okio.*;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignK;
import org.kordamp.ikonli.materialdesign2.MaterialDesignU;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.vanvatcorporation.doubleclips.constants.Constants;


/**
 * Desktop equivalent of Android's ExportActivity. Two layouts (Settings): "Overhaul", the two cards of {@link ExportCards}, and
 * "Legacy", described here. Both export the same way, and closing the window stops a running export.
 * <p>
 * Sections:
 *  - Top bar   : back, settings (video properties), export-as-template, export
 *  - Advanced  : generate-command button + editable FFmpeg command text area
 *  - Log       : current-task progress bar, global progress bar, log controls, log text area
 */
public class ExportWindow extends Stage {

    // ── Data ────────────────────────────────────────────────────────────────
    private final ProjectData  project;
    private final Timeline     timeline;
    private final VideoSettings settings;

    // ── Render engine row (mirrors Android ExportActivity's renderEngineRadioGroup) ─
    private final ToggleGroup renderEngineGroup = new ToggleGroup();
    private final RadioButton ffmpegEngineRadio = new RadioButton(I18n.t("FFmpeg (CPU)"));
    private final RadioButton openGlEngineRadio = new RadioButton(I18n.t("OpenGL (GPU) — Recommended"));

    // ── Advanced section ────────────────────────────────────────────────────
    private final TextArea commandTextArea = new TextArea();

    // ── Log / Progress section ───────────────────────────────────────────────
    private final Label      taskStatusLabel  = new Label(I18n.t("Current Task: 0%"));
    private final ProgressBar taskProgressBar  = new ProgressBar(0);
    private final Label      globalStatusLabel = new Label(I18n.t("Remaining Tasks: 0 / 0"));
    private final ProgressBar globalProgressBar = new ProgressBar(0);
    private final TextArea   logTextArea      = new TextArea();
    private final CheckBox   logCheckBox      = new CheckBox(I18n.t("Enable Log"));
    private final CheckBox   truncateCheckBox = new CheckBox(I18n.t("Truncate Log"));
    private final CheckBox   scrollLockCheckBox = new CheckBox(I18n.t("Scroll Lock"));

    // ── Action buttons ────────────────────────────────────────────────────────
    private final Button exportButton = new Button(I18n.t("Export"));
    /** Only there while an export runs. */
    private final Button cancelButton = new Button(I18n.t("Cancel export"));
    /** Ticked: the export becomes a template instead of a file (its preview is always an .mp4). Not remembered. */
    private final CheckBox exportAsTemplateCheckBox = new CheckBox(I18n.t("Export as Template"));

    // ── Optical flow for the whole video ──────────────────────────────────────
    private final CheckBox opticalFlowCheckBox = new CheckBox();
    private final TextField opticalFlowFps = new TextField();
    private final HBox opticalFlowRow = new HBox(10, opticalFlowCheckBox, opticalFlowFps, new Label(I18n.t("fps")));

    // ── Overhaul layout ───────────────────────────────────────────────────────
    /** Null in the Legacy layout. */
    private ExportCards cards;
    /** The running (or last) export's tasks. */
    private ExportSteps steps = new ExportSteps(ExportSteps.Step.RENDER);
    /** Why the last export failed, in a line or two. */
    private String failure;

    // ── State ─────────────────────────────────────────────────────────────────
    private boolean isExporting = false;
    /** The running export was asked to stop. Read by its threads. */
    private volatile boolean cancelRequested = false;
    private long exportStartedAt;
    /** The window's content, and the login over it. */
    private final StackPane windowRoot = new StackPane();

    // ── File format ───────────────────────────────────────────────────────────
    private final ComboBox<ExportFormat> formatBox = new ComboBox<>();
    private final ComboBox<ExportFormat.GifSize> gifSizeBox = new ComboBox<>();

    private ExportFormat chosenFormat() { return ExportFormat.of(settings.exportFormat); }
    private ExportFormat.GifSize gifSize() { return ExportFormat.GifSize.of(settings.exportGifSize); }

    // ─────────────────────────────────────────────────────────────────────────
    //  Factory / Show
    // ─────────────────────────────────────────────────────────────────────────

    /** Open (or replace) the singleton export window. */
    public static ExportWindow show(Stage owner, ProjectData project, Timeline timeline, VideoSettings settings) {
        ExportWindow win = new ExportWindow(owner, project, timeline, settings);
        win.show();
        return win;   // callers that need to know when it closes (template export) hook setOnHidden
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Constructor
    // ─────────────────────────────────────────────────────────────────────────

    private ExportWindow(Stage owner, ProjectData project, Timeline timeline, VideoSettings settings) {
        this.project  = project;
        this.timeline = timeline;
        this.settings = settings;

        setTitle(I18n.f("Export — %s", project.getProjectTitle()));
        initOwner(owner);
        initModality(Modality.NONE);
        final boolean overhaul = com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().isExportOverhaul();
        setWidth(overhaul ? 600 : 860);
        setHeight(720);
        setMinWidth(overhaul ? 480 : 640);
        setMinHeight(500);
        // However it is closed (the back arrow, its close button, the editor closing): a running export stops with it.
        addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, e -> requestCancel());
        buildOpticalFlowRow();

        // ── Root ───────────────────────────────────────────────────────────
        VBox root = new VBox(0);
        root.getStyleClass().add("export-window-root");

        // ── Top bar ────────────────────────────────────────────────────────
        HBox topBar = buildTopBar();        // also sets the Export button up, for both layouts
        if (overhaul) {
            engineRow = buildRenderEngineRow();
            engineRow.setPadding(Insets.EMPTY);
            buildOutputPane();
            buildLogPane();                 // not shown: "Copy the log" reads it
            cards = new ExportCards(this, settings);
            VBox.setVgrow(cards, Priority.ALWAYS);
            root.getChildren().add(cards);
            showIn(root);
            return;
        }
        root.getChildren().add(topBar);

        // ── Render engine choice ──────────────────────────────────────────
        engineRow = buildRenderEngineRow();
        root.getChildren().add(engineRow);

        // ── Scrollable body ────────────────────────────────────────────────
        ScrollPane scroll = new ScrollPane();
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        VBox body = new VBox(20);
        body.setPadding(new Insets(20));

        // The FFmpeg command only means something to the FFmpeg engine: with OpenGL chosen the whole card is gone.
        var advanced = buildSection(I18n.t("Advanced"), buildAdvancedPane());
        advanced.visibleProperty().bind(ffmpegEngineRadio.selectedProperty().and(soundOnly.not()));
        advanced.managedProperty().bind(advanced.visibleProperty());

        body.getChildren().addAll(
                buildSection(I18n.t("Output"), buildOutputPane()),
                advanced,
                buildSection(I18n.t("Log & Progress"), buildLogPane())
        );

        scroll.setContent(body);
        root.getChildren().add(scroll);

        showIn(root);
    }

    private void showIn(VBox root) {
        refreshOutputSummary();
        focusedProperty().addListener((obs, was, focused) -> { if (focused) refreshOutputSummary(); });

        windowRoot.getChildren().add(root);
        Scene scene = new Scene(windowRoot);
        scene.getStylesheets().add(
                DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());
        setScene(scene);
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  What the Overhaul layout uses
    // ─────────────────────────────────────────────────────────────────────────

    Button exportButton() { return exportButton; }
    javafx.scene.Node formatChoice() { return exportAsTemplateCheckBox.isSelected() ? new Label(ExportFormat.MP4.label) : formatBox; }
    javafx.scene.Node gifSizeChoice() { return gifSizeBox; }
    javafx.scene.Node templateChoice() { return exportAsTemplateCheckBox; }
    javafx.scene.Node engineChoice() { return engineRow; }
    javafx.scene.Node opticalFlowChoice() { return opticalFlowRow; }
    ExportFormat exportFormat() { return exportAsTemplateCheckBox.isSelected() ? ExportFormat.MP4 : chosenFormat(); }
    String logText() { return logTextArea.getText(); }

    /** "0:42, about 12 MB", and the note about the format when there is one. */
    String outputLine() {
        String note = outputEstimateNote.getText();
        return outputDuration.getText() + "  \u00B7  " + outputEstimate.getText() + (note.isEmpty() ? "" : "\n" + note);
    }

    /** Changes the project's video settings, saves them and tells the editor underneath when something it shows is different. */
    void changeSettings(Runnable change) {
        int w = settings.videoWidth, h = settings.videoHeight, fps = settings.frameRate;
        String before = settingsKey();
        change.run();
        if (!before.equals(settingsKey())) {
            ProjectRepository.getInstance().saveVideoSettings(project, settings);
            boolean size = w != settings.videoWidth || h != settings.videoHeight, rate = fps != settings.frameRate;
            if (getOwner() instanceof EditorWindow editor) editor.onVideoSettingsChanged(new VideoSettingsDialog.Change(size, rate, !size && !rate));
        }
        refreshOutputSummary();
    }

    private String settingsKey() {
        return settings.videoWidth + "," + settings.videoHeight + "," + settings.frameRate + "," + settings.bitrate + "," + settings.crf + ","
                + settings.clipCap + "," + settings.preset + "," + settings.tune + "," + settings.useHardwareAccel + "," + settings.isStretchToFull + ","
                + settings.exportOpticalFlow + "," + settings.exportOpticalFlowFps;
    }

    /** The switch and the frame rate the whole video ends up with, in both layouts. */
    private void buildOpticalFlowRow() {
        opticalFlowCheckBox.setId("export-optical-flow");
        opticalFlowFps.setId("export-optical-flow-fps");
        opticalFlowRow.setAlignment(Pos.CENTER_LEFT);
        opticalFlowFps.setPrefWidth(70);
        opticalFlowCheckBox.setSelected(settings.exportOpticalFlow);
        opticalFlowFps.setText(String.valueOf(ExportSmoothing.fps(settings.exportOpticalFlowFps)));
        for (int i = 1; i < 3; i++) opticalFlowRow.getChildren().get(i).visibleProperty().bind(opticalFlowCheckBox.selectedProperty());
        opticalFlowCheckBox.setTooltip(new Tooltip(I18n.t("Makes the frames in between for the whole video. This frame rate is the one the file gets.")));
        opticalFlowCheckBox.selectedProperty().addListener((obs, was, now) -> changeSettings(() -> settings.exportOpticalFlow = now));
        opticalFlowFps.setOnAction(e -> commitOpticalFlow());
        opticalFlowFps.focusedProperty().addListener((obs, was, now) -> { if (!now) commitOpticalFlow(); });
    }

    private void commitOpticalFlow() {
        int typed = ExportCards.parse(opticalFlowFps, 0);
        int fps = typed > 0 ? typed : ExportSmoothing.fps(settings.exportOpticalFlowFps);
        opticalFlowFps.setText(String.valueOf(fps));
        if (fps != ExportSmoothing.fps(settings.exportOpticalFlowFps)) changeSettings(() -> settings.exportOpticalFlowFps = fps);
    }

    private boolean smooths(ExportFormat format, boolean asTemplate) {
        return ExportSmoothing.applies(settings.exportOpticalFlow, settings.exportOpticalFlowFps, settings.getFrameRate(), format, asTemplate);
    }

    /** The frame rate of the finished file. */
    private int finalFrameRate(ExportFormat format, boolean asTemplate) {
        return smooths(format, asTemplate) ? ExportSmoothing.fps(settings.exportOpticalFlowFps) : settings.getFrameRate();
    }

    /** Where the export is, from any thread. {@code numbers} is what the step can count ("" = nothing). */
    private void stepAt(ExportSteps.Step step, double done, String numbers) {
        Platform.runLater(() -> {
            if (!isExporting) return;
            steps.at(step, done);
            if (steps.count() > 1) {
                globalProgressBar.setProgress(steps.total());
                globalStatusLabel.setText(I18n.f("Remaining Task: %d/%d", steps.current() + 1, steps.count()));
            }
            if (cards != null && !cancelRequested) cards.update(numbers);
        });
    }

    private static String frames(int frame, long total, float fps) {
        return frame + "/" + total + " " + I18n.t("frames") + (fps > 0 ? " \u00B7 " + Math.round(fps) + " " + I18n.t("frames per second") : "");
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Top bar
    // ─────────────────────────────────────────────────────────────────────────

    private HBox buildTopBar() {
        HBox bar = new HBox(10);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(10, 16, 10, 16));
        bar.getStyleClass().add("export-topbar");

        // Back
        Button backBtn = new Button();
        backBtn.setGraphic(new FontIcon(MaterialDesignK.KEYBOARD_RETURN));
        backBtn.getStyleClass().add("button-transparent");
        backBtn.setOnAction(e -> close());

        // Settings (video properties)
        Button settingsBtn = new Button();
        settingsBtn.setGraphic(new FontIcon(MaterialDesignC.COG));
        settingsBtn.getStyleClass().add("button-transparent");
        settingsBtn.setOnAction(e -> openVideoSettings());

        Label title = new Label(I18n.t("Export"));
        title.setStyle("-fx-font-weight: bold; -fx-font-size: 16px;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        // Export
        exportButton.setGraphic(new FontIcon(MaterialDesignU.UPLOAD_OUTLINE));
        exportButton.getStyleClass().add("export-button");
        exportButton.setOnAction(e -> {
            commitOpticalFlow();
            if (cards != null) cards.commit();
            if (!exportAsTemplateCheckBox.isSelected()) {
                exportClipViaChosenEngine(false);
                return;
            }
            // Refused before the long render, not after it.
            if (AuthRepository.getInstance().getCurrentUser() == null) {
                askToLogIn();
                return;
            }
            try {
                packageTemplate();
            } catch (com.vanvatcorporation.doubleclips.TemplatePackager.PackageException refused) {
                new AlertDialog.Builder().setTitle(I18n.t("Export as Template")).setMessage(I18n.t(refused.getMessage())).create().show();
                return;
            }
            exportClipViaChosenEngine(true);
        });

        cancelButton.setVisible(false);
        cancelButton.managedProperty().bind(cancelButton.visibleProperty());
        cancelButton.setOnAction(e -> requestCancel());

        bar.getChildren().addAll(backBtn, settingsBtn, title, spacer, cancelButton, exportButton);
        return bar;
    }

    /** A template is posted to an account: offers the login, over this window. */
    private void askToLogIn() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(this);
        alert.setTitle(I18n.t("Login required"));
        alert.setHeaderText(null);
        alert.setContentText(I18n.t("You need an account to post a template. Log in, then export again."));
        ButtonType logIn = new ButtonType(I18n.t("Log in"));
        alert.getButtonTypes().setAll(logIn, ButtonType.CANCEL);
        alert.showAndWait().filter(choice -> choice == logIn).ifPresent(choice -> {
            var login = new com.vanvatcorporation.doubleclips.ui.overlays.LoginOverlay[1];
            login[0] = new com.vanvatcorporation.doubleclips.ui.overlays.LoginOverlay(v -> windowRoot.getChildren().remove(login[0]));
            windowRoot.getChildren().add(login[0]);
        });
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Render engine row
    // ─────────────────────────────────────────────────────────────────────────

    private HBox engineRow;
    /** The chosen format has no picture: nothing about rendering applies. */
    private final javafx.beans.property.BooleanProperty soundOnly = new javafx.beans.property.SimpleBooleanProperty();

    private HBox buildRenderEngineRow() {
        HBox row = new HBox(16);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(0, 16, 10, 16));
        row.getStyleClass().add("export-render-engine-row");

        ffmpegEngineRadio.setToggleGroup(renderEngineGroup);
        openGlEngineRadio.setToggleGroup(renderEngineGroup);
        ffmpegEngineRadio.setUserData("ffmpeg");
        openGlEngineRadio.setUserData("opengl");

        if (settings.isOpenGlRenderEngine()) {
            openGlEngineRadio.setSelected(true);
        } else {
            ffmpegEngineRadio.setSelected(true);
        }

        renderEngineGroup.selectedToggleProperty().addListener((obs, oldToggle, newToggle) -> {
            if (newToggle == null) return;
            settings.setRenderEngine((String) newToggle.getUserData());
            ProjectRepository.getInstance().saveVideoSettings(project, settings);
            if (cards != null) refreshOutputSummary();
        });

        row.getChildren().addAll(ffmpegEngineRadio, openGlEngineRadio);
        return row;
    }

    /**
     * Desktop equivalent of Android's exportClipViaChosenEngine(). What the
     * OpenGL renderer can't reproduce yet is defined in ONE place -
     * OpenGLEdit's capability flags / getUnsupportedFeatures() - same as
     * Android, so this screen doesn't need updating when a feature there
     * gets implemented.
     */
    private void exportClipViaChosenEngine(boolean exportAsTemplate) {
        // A template's preview is always an .mp4, whatever the project exports to.
        if (!exportAsTemplate && chosenFormat().isAudioOnly()) {
            exportSoundOnly(chosenFormat());
            return;
        }
        if (!settings.isOpenGlRenderEngine()) {
            // FFmpeg plays every feature except a few animation channels (scale / rotation / temperature
            // animations, or animations that aren't installed) - tell the user before they wait for an export.
            List<String> animationGaps = FFmpegEdit.getUnsupportedAnimationFeatures(timeline);
            if (animationGaps.isEmpty()) {
                exportClip(exportAsTemplate);
                return;
            }
            StringBuilder gapMessage = new StringBuilder(I18n.t("FFmpeg export can't reproduce these animation effects:") + "\n");
            for (String gap : animationGaps) gapMessage.append("\n  \u2022 ").append(I18n.loose(gap));
            gapMessage.append("\n\n").append(I18n.t("Switch the render engine to OpenGL to get them, or continue and they will be left out of this export."));

            Alert gapAlert = new Alert(Alert.AlertType.CONFIRMATION);
            gapAlert.initOwner(this);
            gapAlert.setTitle(I18n.t("Some animation effects are not available"));
            gapAlert.setHeaderText(null);
            gapAlert.setContentText(gapMessage.toString());
            ButtonType continueFfmpeg = new ButtonType(I18n.t("Continue with FFmpeg"));
            gapAlert.getButtonTypes().setAll(continueFfmpeg, ButtonType.CANCEL);
            gapAlert.showAndWait().ifPresent(choice -> {
                if (choice == continueFfmpeg) exportClip(exportAsTemplate);
            });
            return;
        }

        // Desktop's OpenGL workers draw text (TextLayoutEngine), so text clips are not a gap here.
        OpenGLEdit.textRenderingAvailable = true;
        List<String> unsupported = OpenGLEdit.getUnsupportedFeatures(timeline);
        if (unsupported.isEmpty()) {
            exportClipViaOpenGl(exportAsTemplate);
            return;
        }

        StringBuilder message = new StringBuilder(I18n.t("OpenGL export can't reproduce these yet:") + "\n");
        for (String feature : unsupported) message.append("\n  \u2022 ").append(I18n.loose(feature));
        message.append("\n\n").append(I18n.t("Use FFmpeg to get them all, or continue with OpenGL and they will be left out of this export."));

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(this);
        alert.setTitle(I18n.t("OpenGL export not complete yet"));
        alert.setHeaderText(null);
        alert.setContentText(message.toString());

        ButtonType useFfmpeg = new ButtonType(I18n.t("Use FFmpeg"));
        ButtonType useOpenGlAnyway = new ButtonType(I18n.t("Use OpenGL anyway"));
        ButtonType cancel = ButtonType.CANCEL;
        alert.getButtonTypes().setAll(useFfmpeg, useOpenGlAnyway, cancel);

        alert.showAndWait().ifPresent(choice -> {
            if (choice == useFfmpeg) {
                exportClip(exportAsTemplate);
            } else if (choice == useOpenGlAnyway) {
                exportClipViaOpenGl(exportAsTemplate);
            }
            // cancel: do nothing
        });
    }

    /** Kept alongside cancelButton (if present) so a cancel click can reach the running worker process. */
    private OpenGLEditNative activeOpenGlExport;

    /**
     * Real GL export: OpenGLEditNative (video-only, via a separate worker
     * process - see its own javadoc for why) + a separate audio-only FFmpeg
     * pass + a final `-c copy` mux, same overall shape Android's own OpenGL
     * export activity uses (its OpenGLEditNative is video-only too; FFmpeg
     * handles audio there as well).
     * <p>
     * "Export as Template" runs through here too: the video it renders is the
     * template's preview (the template itself is the timeline file plus a
     * placeholder FFmpeg command, see {@link #finishTemplateExport()}).
     */
    private void exportClipViaOpenGl(boolean exportAsTemplate) {

        if (isExporting) return;
        final ExportFormat format = exportAsTemplate ? ExportFormat.MP4 : chosenFormat();
        final boolean smooth = smooths(format, exportAsTemplate);
        final int finalFps = finalFrameRate(format, exportAsTemplate);
        final VideoSettings chosen = settings;
        startExportRendering(new ExportSteps(reversedClips() ? ExportSteps.Step.PREPARE : null, ExportSteps.Step.RENDER,
                smooth ? ExportSteps.Step.SMOOTH : null, format.hasSound() ? ExportSteps.Step.SOUND : null, ExportSteps.Step.FINISH));
        appendLog("\n>>> STARTING OPENGL EXPORT <<<");

        int width = settings.getRenderVideoWidth(false);
        int height = settings.getRenderVideoHeight(false);
        int frameRate = settings.getFrameRate();

        String videoOnlyPath = IOHelper.CombinePath(project.getProjectPath(), "opengl_video_only_tmp.mp4");
        String audioOnlyPath = IOHelper.CombinePath(project.getProjectPath(), "opengl_audio_only_tmp.m4a");
        final String smoothPath = IOHelper.CombinePath(project.getProjectPath(), "opengl_smooth_tmp.mp4");
        String finalPath = format.fileIn(project.getProjectPath()).getPath();

        Thread worker = new Thread(() -> {
            // Identity-keyed (Clip has no equals); filled by the reversed-clip pre-pass below.
            final java.util.Map<Clip, String> reversedClipPaths = new java.util.IdentityHashMap<>();
            final OpenGLEditNative gl = new OpenGLEditNative();
            activeOpenGlExport = gl;
            gl.showFrames(cards != null && com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().isExportShowsFrames());
            final ExportSteps.Step[] pass = {ExportSteps.Step.RENDER};      // which of the two GPU passes is running
            if (cancelRequested) gl.cancel();       // asked before this thread got here
            // The sound is decoded while the video renders (a long recording takes as long as the video itself).
            final java.util.concurrent.atomic.AtomicBoolean audioUnwanted = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.Future<com.vanvatcorporation.doubleclips.ExportAudioSources.Result> audioDecode = null;
            // FPS tracking state for onProgress
            final long[] lastProgressTimeMs = {System.currentTimeMillis()};
            final int[] lastFrameIndex = {0};
            try {
                OpenGLEditNative.ExportListener listener = new OpenGLEditNative.ExportListener() {
                    @Override
                    public void onLog(String message) {
                        Platform.runLater(() -> {
                            if (logCheckBox.isSelected()) appendLog("OpenGL: " + message);
                        });
                    }

                    @Override
                    public void onFrame(byte[] jpeg) {
                        Platform.runLater(() -> { if (cards != null) cards.frame(jpeg); });
                    }

                    @Override
                    public void onProgress(int frameIndex, int totalFrames) {
                        // FPS tracking state
                        double fraction = totalFrames == 0 ? 0 : (double) frameIndex / totalFrames;
                        float percent = (float) (fraction * 100);

                        long now = System.currentTimeMillis();
                        long elapsedMs = now - lastProgressTimeMs[0];
                        float fps = 0f;
                        if (elapsedMs > 0) {
                            fps = (frameIndex - lastFrameIndex[0]) * 1000f / elapsedMs;
                        }
                        lastProgressTimeMs[0] = now;
                        lastFrameIndex[0] = frameIndex;

                        final String fpsStr = String.format(java.util.Locale.US, "%.2f", fps);
                        final String percentStr = String.format(java.util.Locale.US, "%.1f", percent);
                        final ExportSteps.Step step = pass[0];
                        stepAt(step, fraction, frames(frameIndex, totalFrames, fps));
                        Platform.runLater(() -> {
                            taskProgressBar.setProgress(!smooth ? fraction * 0.85 : step == ExportSteps.Step.RENDER ? fraction * 0.45 : 0.45 + fraction * 0.4);
                            taskStatusLabel.setText(
                                    new StringBuilder()
                                            .append(I18n.t(step == ExportSteps.Step.SMOOTH ? "Optical flow" : "Compositing Video (OpenGL)")).append("...")
                                            .append(" (")
                                            .append(frameIndex)
                                            .append("/")
                                            .append(totalFrames)
                                            .append(" ").append(I18n.t("frames")).append(" - ")
                                            .append(fpsStr)
                                            .append(" ").append(I18n.t("frames per second")).append(")")
                                            .append(" (")
                                            .append(percentStr)
                                            .append("%)")                                            
                                            .toString());
                        });
                    }
                };

                // Reversed-clip pre-pass (Android does the same): a forward-only decode
                // pipe can't play backward, so each reversed VIDEO clip's used range is
                // reversed into a temp file first. Fails the export rather than letting
                // GL quietly play that clip forward.
                Platform.runLater(() -> taskStatusLabel.setText(I18n.t("Preparing clips…")));
                reversedClipPaths.putAll(OpenGLEditNative.renderReversedIntermediates(timeline, project, gl::isCancelled, listener));
                if (gl.isCancelled()) {
                    cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                    Platform.runLater(this::cancelOpenGlExport);
                    return;
                }

                if (format.hasSound()) audioDecode = com.vanvatcorporation.doubleclips.ExportAudioSources.prepareAsync(timeline, project,
                        () -> gl.isCancelled() || audioUnwanted.get(),
                        msg -> Platform.runLater(() -> { if (logCheckBox.isSelected()) appendLog(msg); }));
                Platform.runLater(() -> taskStatusLabel.setText(I18n.t("Compositing video (OpenGL)…")));
                stepAt(ExportSteps.Step.RENDER, 0, "");
                gl.exportTimeline(timeline, smooth ? chosen.forIntermediate() : chosen, project.getProjectPath(), width, height, frameRate, videoOnlyPath,
                        reversedClipPaths, listener);
                if (smooth && !gl.isCancelled()) {
                    pass[0] = ExportSteps.Step.SMOOTH;
                    lastFrameIndex[0] = 0;
                    lastProgressTimeMs[0] = System.currentTimeMillis();
                    stepAt(ExportSteps.Step.SMOOTH, 0, "");
                    gl.smoothVideo(videoOnlyPath, timeline.duration, chosen, project.getProjectPath(), width, height, finalFps, smoothPath, listener);
                    if (!gl.isCancelled()) Files.move(Path.of(smoothPath), Path.of(videoOnlyPath), StandardCopyOption.REPLACE_EXISTING);
                }

                if (gl.isCancelled()) {
                    cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                    Platform.runLater(this::cancelOpenGlExport);
                    return;
                }

                if (format.isGif()) {
                    makeGif(videoOnlyPath, finalPath,
                            () -> {
                                cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                                Platform.runLater(() -> finishOpenGlExportSuccess(finalPath, false));
                            },
                            () -> {
                                cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                                Platform.runLater(this::failOpenGlExport);
                            });
                    return;
                }

                // Sound: decoded per source file (plain decode jobs), mixed natively with the preview's own mixer (no FFmpeg graph),
                // then muxed with the video (FFmpeg only encodes the finished mix to AAC).
                Platform.runLater(() -> {
                    taskStatusLabel.setText(I18n.t("Mixing audio…"));
                    appendLog("OpenGL: mixing audio (native)...");
                });
                stepAt(ExportSteps.Step.SOUND, 0, "");
                final com.vanvatcorporation.doubleclips.ExportAudioSources.Result sources = audioDecode.get();
                audioDecode = null;                     // its files are deleted below, not in the finally
                final java.io.File mixWav = new java.io.File(IOHelper.CombinePath(project.getProjectPath(), "opengl_audio_only_tmp.wav"));
                boolean mixed = false;
                if (!gl.isCancelled() && !sources.paths.isEmpty()) {
                    mixed = com.vanvatcorporation.doubleclips.ui.renderer.AudioEngine.renderMix(timeline, sources.paths,
                            timeline.duration, mixWav,
                            fraction -> { stepAt(ExportSteps.Step.SOUND, fraction, ""); Platform.runLater(() -> taskProgressBar.setProgress(0.88 + 0.04 * fraction)); },
                            gl::isCancelled,
                            msg -> Platform.runLater(() -> { if (logCheckBox.isSelected()) appendLog(msg); }));
                }
                com.vanvatcorporation.doubleclips.ExportAudioSources.cleanup(sources);
                if (gl.isCancelled()) {
                    mixWav.delete();
                    cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                    Platform.runLater(this::cancelOpenGlExport);
                    return;
                }
                if (!mixed && format == ExportFormat.MP4) {
                    // Nothing to mix - this timeline has no audio at all.
                    Files.move(Path.of(videoOnlyPath), Path.of(finalPath), StandardCopyOption.REPLACE_EXISTING);
                    cleanupOpenGlTemp(null, audioOnlyPath, reversedClipPaths);
                    Platform.runLater(() -> finishOpenGlExportSuccess(finalPath, exportAsTemplate));
                    return;
                }

                Platform.runLater(() -> {
                    taskProgressBar.setProgress(0.92);
                    taskStatusLabel.setText(I18n.t("Finalizing…"));
                    appendLog("OpenGL: muxing...");
                });
                stepAt(ExportSteps.Step.FINISH, 0, "");
                String muxCmd = format.muxCommand(videoOnlyPath, mixed ? mixWav.getPath() : null, finalPath, finalFps);
                runFfmpeg(muxCmd, "OpenGL export — mux",
                        () -> {
                            mixWav.delete();
                            cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                            Platform.runLater(() -> finishOpenGlExportSuccess(finalPath, exportAsTemplate));
                        },
                        () -> {
                            mixWav.delete();
                            new File(finalPath).delete();
                            cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                            Platform.runLater(this::failOpenGlExport);
                        },
                        log -> Platform.runLater(() -> { if (logCheckBox.isSelected()) appendLog(log); }),
                        stats -> {});
            } catch (Exception e) {
                cleanupOpenGlTemp(videoOnlyPath, audioOnlyPath, reversedClipPaths);
                // Always shown in full, unlike routine "LOG "/"[stderr] " lines
                // above which respect logCheckBox - a failure's detail (often
                // the worker's own crash report for a native abort) shouldn't
                // be hidden behind that preference right when it's needed most.
                java.io.StringWriter stackTrace = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(stackTrace));
                // The settings have no upper limit, so a canvas / frame rate the machine can't handle ends up here: say so in
                // plain words (the stack trace stays for the rest).
                final OpenGlExportDiagnosis.Advice advice = OpenGlExportDiagnosis.diagnose(width, height, frameRate,
                        e.getClass().getName() + " " + e.getMessage() + "\n" + stackTrace);
                String detail = "\n>>> OPENGL EXPORT ERROR <<<\n" + e.getMessage()
                        + (advice == null ? "" : "\n\n>>> LIKELY CAUSE: " + advice.summary + "\n>>> WHAT TO DO: " + advice.fix)
                        + "\n----- exception stack trace -----\n" + stackTrace
                        + "----------------------------------";
                Platform.runLater(() -> {
                    appendLog(detail);
                    failure = advice == null ? firstLine(e.getMessage()) : advice.summary + " " + advice.fix;
                    failOpenGlExport();
                    if (advice != null && cards == null) showOpenGlFailureAdvice(advice);
                });
            } finally {
                deleteQuietly(smoothPath);
                activeOpenGlExport = null;
                if (audioDecode != null) {              // the video failed or was cancelled: stop the decode and delete what it made
                    audioUnwanted.set(true);
                    try {
                        com.vanvatcorporation.doubleclips.ExportAudioSources.cleanup(audioDecode.get());
                    } catch (Exception ignored) {
                        // nothing was decoded
                    }
                }
            }
        });
        worker.setDaemon(true);
        worker.start();
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  The other formats
    // ─────────────────────────────────────────────────────────────────────────

    /** The last step's ffmpeg output: its log, and its progress against the length of the project. */
    private void runFinalStep(String command, String taskName, Runnable onDone, Runnable onFail) {
        Platform.runLater(() -> {
            taskProgressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            taskStatusLabel.setText(I18n.t("Finalizing…"));
        });
        stepAt(ExportSteps.Step.FINISH, 0, "");
        runFfmpeg(command, taskName, onDone, onFail,
                log -> Platform.runLater(() -> { if (logCheckBox.isSelected()) appendLog(log); }),
                stats -> Platform.runLater(() -> {
                    double seconds = timeline.duration;
                    if (isExporting && seconds > 0 && stats.getTimeInMs() > 0) {
                        double done = Math.min(1, stats.getTimeInMs() / 1000.0 / seconds);
                        taskProgressBar.setProgress(done);
                        stepAt(ExportSteps.Step.FINISH, done, "");
                    }
                    showRemainingTasks();
                }));
    }

    private void showRemainingTasks() {
        if (!isExporting || FFmpegEdit.queue.totalQueue == 0) return;
        globalProgressBar.setProgress((double) FFmpegEdit.queue.queueDone / FFmpegEdit.queue.totalQueue);
        globalStatusLabel.setText(I18n.f("Remaining Task: %d/%d", FFmpegEdit.queue.queueDone, FFmpegEdit.queue.totalQueue));
    }

    /** A rendered video into a GIF: its 256 colors first, then the pictures. The callbacks run on the ffmpeg thread. */
    private void makeGif(String video, String gif, Runnable onDone, Runnable onFail) {
        final String palette = IOHelper.CombinePath(project.getProjectPath(), "export_gif_palette_tmp.png");
        final int width = settings.getRenderVideoWidth(false), height = settings.getRenderVideoHeight(false), fps = settings.getFrameRate();
        final ExportFormat.GifSize size = gifSize();
        final Runnable failed = () -> {
            new File(palette).delete();
            new File(gif).delete();
            onFail.run();
        };
        runFinalStep(ExportFormat.gifPaletteCommand(video, palette, size, width, height, fps), "GIF colors",
                // queued from inside the first task, so the two count as one run of remaining tasks
                () -> runFinalStep(ExportFormat.gifCommand(video, palette, gif, size, width, height, fps), "GIF",
                        () -> {
                            new File(palette).delete();
                            onDone.run();
                        }, failed),
                failed);
    }

    /** MP3 / M4A / WAV: the project's sound, mixed as in the preview. No picture is rendered, so the engine doesn't matter. */
    private void exportSoundOnly(ExportFormat format) {
        if (isExporting) return;
        startExportRendering(new ExportSteps(ExportSteps.Step.SOUND, format == ExportFormat.WAV ? null : ExportSteps.Step.FINISH));
        appendLog("\n>>> STARTING SOUND EXPORT <<<");
        final File out = format.fileIn(project.getProjectPath());
        final File mix = new File(project.getProjectPath(), "export_sound_only_tmp.wav");

        Thread worker = new Thread(() -> {
            com.vanvatcorporation.doubleclips.ExportAudioSources.Result sources = null;
            try {
                java.util.function.Consumer<String> log = msg -> Platform.runLater(() -> { if (logCheckBox.isSelected()) appendLog(msg); });
                Platform.runLater(() -> taskStatusLabel.setText(I18n.t("Mixing audio…")));
                sources = com.vanvatcorporation.doubleclips.ExportAudioSources.prepare(timeline, project, () -> cancelRequested, log);
                boolean mixed = !cancelRequested && !sources.paths.isEmpty()
                        && com.vanvatcorporation.doubleclips.ui.renderer.AudioEngine.renderMix(timeline, sources.paths, timeline.duration, mix,
                                fraction -> { stepAt(ExportSteps.Step.SOUND, fraction, ""); Platform.runLater(() -> taskProgressBar.setProgress(fraction)); },
                                () -> cancelRequested, log);
                if (cancelRequested) {
                    mix.delete();
                    Platform.runLater(this::cancelOpenGlExport);
                    return;
                }
                if (!mixed) {
                    mix.delete();
                    Platform.runLater(() -> {
                        failOpenGlExport();
                        new AlertDialog.Builder().setTitle(I18n.t("Export")).setMessage(I18n.t("This project has no sound to export.")).create().show();
                    });
                    return;
                }
                if (format == ExportFormat.WAV) {       // the mix is that file already
                    Files.move(mix.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    Platform.runLater(() -> finishOpenGlExportSuccess(out.getPath(), false));
                    return;
                }
                runFinalStep(format.audioCommand(mix.getPath(), out.getPath()), "Sound",
                        () -> {
                            mix.delete();
                            Platform.runLater(() -> finishOpenGlExportSuccess(out.getPath(), false));
                        },
                        () -> {
                            mix.delete();
                            out.delete();
                            Platform.runLater(this::failOpenGlExport);
                        });
            } catch (Exception e) {
                mix.delete();
                Platform.runLater(() -> {
                    failure = firstLine(e.getMessage());
                    appendLog("Sound export failed: " + e.getMessage());
                    failOpenGlExport();
                });
            } finally {
                com.vanvatcorporation.doubleclips.ExportAudioSources.cleanup(sources);
            }
        }, "export-sound");
        worker.setDaemon(true);
        worker.start();
    }

    /** The timeline as it is now, packaged for posting: the document (with its canvas) and the files that go up with it. */
    private com.vanvatcorporation.doubleclips.TemplatePackager.Draft packageTemplate() throws com.vanvatcorporation.doubleclips.TemplatePackager.PackageException {
        return com.vanvatcorporation.doubleclips.TemplatePackager.make(project.getProjectPath(),
                com.vanvatcorporation.doubleclips.ProjectGson.forSave().toJson(timeline),
                settings.videoWidth, settings.videoHeight, settings.getFrameRate(), settings.isStretchToFull());
    }

    /**
     * The second half of "Export as Template", for BOTH engines (the FFmpeg and the OpenGL export call it once the preview
     * video has been rendered to the project's export file): the preview becomes preview.mp4, the template's own FFmpeg
     * command (placeholder marks instead of real files; the phones render a template with it, the desktop renders it from
     * the timeline file) is generated, and the uploader opens with the replaceable clips, the previews and the timeline.
     * Runs on the FX thread. Stops with a message, instead of uploading something half made, when the preview can't be put
     * in place or the command can't be generated.
     */
    private void finishTemplateExport() {
        com.vanvatcorporation.doubleclips.TemplatePackager.Draft draft;
        try {
            draft = packageTemplate();
        } catch (com.vanvatcorporation.doubleclips.TemplatePackager.PackageException e) {
            appendLog(I18n.t(e.getMessage()));
            failTemplateExport();
            return;
        }

        File exported = new File(project.getProjectPath(), Constants.DEFAULT_EXPORT_CLIP_FILENAME);
        File preview = new File(project.getProjectPath(), Constants.DEFAULT_PREVIEW_CLIP_FILENAME);
        try {
            // File.renameTo gives up silently when preview.mp4 is already there (Windows), leaving the last upload's preview.
            Files.move(exported.toPath(), preview.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            appendLog("Couldn't prepare the preview video: " + e.getMessage());
            failTemplateExport();
            return;
        }

        String ffmpegCommand;
        try {
            FFmpegEdit.RenderSettings renderSettings = new FFmpegEdit.RenderSettings(settings, timeline, new Clip[0], project, 0, false, true, false);
            ffmpegCommand = FFmpegEdit.generateCmdFull(renderSettings);
        } catch (Exception e) {
            appendLog("Couldn't generate the template command: " + e.getMessage());
            failTemplateExport();
            return;
        }

        ArrayList<String> strPreviewFiles = new ArrayList<>();
        File previewImage = new File(project.getProjectPath(), "preview.png");
        if (previewImage.isFile()) strPreviewFiles.add(previewImage.getAbsolutePath());
        strPreviewFiles.add(preview.getAbsolutePath());

        finishExportRendering();
        if (cards != null) cards.succeeded(null);
        taskStatusLabel.setText(I18n.t("Export Completed! ✓"));
        taskProgressBar.setProgress(1.0);
        appendLog("\n>>> EXPORT FINISHED SUCCESSFULLY <<<");
        for (String warning : draft.warnings) appendLog(warning);
        appendLog("\nPassing to the uploader...");

        com.vanvatcorporation.doubleclips.ui.PostTemplateWindow.show(
                (Stage) ExportWindow.this.getOwner(),
                ffmpegCommand,
                draft,
                strPreviewFiles,
                project.getProjectTitle(),
                project.getProjectPath(),
                com.vanvatcorporation.doubleclips.ProjectGson.forSave().toJson(timeline)
        );
    }

    private void failTemplateExport() {
        finishExportRendering();
        taskStatusLabel.setText(I18n.t("Export Failed ✗"));
        appendLog("\n>>> TEMPLATE EXPORT FAILED <<<");
        if (cards != null) cards.stopped(false, null);
    }

    private void finishOpenGlExportSuccess(String finalPath, boolean asTemplate) {
        if (cancelRequested) {          // the window was closed while the last command was ending
            deleteQuietly(finalPath);
            cancelOpenGlExport();
            return;
        }

        if (asTemplate) {
            finishTemplateExport();
        }
        else {
            finishExportRendering();
            notifyExportSucceeded();
            taskStatusLabel.setText(I18n.t("Export Completed! ✓"));
            taskProgressBar.setProgress(1.0);
            appendLog("\n>>> EXPORT FINISHED SUCCESSFULLY <<<");
            appendLog("Location: " + finalPath);

            String ext = finalPath.substring(finalPath.lastIndexOf('.') + 1);
            FileChooser fc = new FileChooser();
            fc.setTitle(I18n.t(ExportFormat.of(ext).isVideo() ? "Save Exported Video" : "Save Exported File"));
            fc.setInitialFileName(project.getProjectTitle() + "_export." + ext);
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(ext.toUpperCase(java.util.Locale.ROOT), "*." + ext));
            File userDest = fc.showSaveDialog(this);

            String shownPath = finalPath;
            if (userDest != null) {
                try {
                    Files.move(Path.of(finalPath), userDest.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    shownPath = userDest.getAbsolutePath();
                } catch (IOException e) {
                    appendLog("Error moving file to destination: " + e.getMessage());
                }
            }

            tellEnded(shownPath.equals(finalPath) ? "saved in the project" : "saved");
            if (cards != null) {        // the card says it, without another window
                cards.succeeded(new File(shownPath));
                return;
            }
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.initOwner(this);
            alert.setTitle(I18n.t("Export Complete"));
            alert.setHeaderText(I18n.t("Success!"));
            alert.setContentText(I18n.t("Exported to:") + "\n" + shownPath);
            alert.showAndWait();
        }


    }

    /**
     * The popup for a failure the user can fix in the video settings (the full reason is already in the log): what probably
     * happened, what to change, and a button straight into Video Settings.
     */
    private void showOpenGlFailureAdvice(OpenGlExportDiagnosis.Advice advice) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.initOwner(this);
        alert.setTitle(I18n.t("OpenGL export failed"));
        alert.setHeaderText(I18n.t("The video could not be exported"));
        alert.setContentText(I18n.f("%s\n\n%s\n\nThe full details are in the log.", advice.summary, advice.fix));
        javafx.scene.control.ButtonType settingsButton = new javafx.scene.control.ButtonType(I18n.t("Video Settings…"),
                javafx.scene.control.ButtonBar.ButtonData.LEFT);
        alert.getButtonTypes().setAll(settingsButton, javafx.scene.control.ButtonType.CLOSE);
        java.util.Optional<javafx.scene.control.ButtonType> answer = alert.showAndWait();
        if (answer.isPresent() && answer.get() == settingsButton) openVideoSettings();
    }

    private void failOpenGlExport() {
        if (cancelRequested) { cancelOpenGlExport(); return; }     // its command was stopped, that is no failure
        finishExportRendering();
        taskStatusLabel.setText(I18n.t("Export Failed ✗"));
        appendLog("\n>>> EXPORT FAILED <<<");
        if (cards != null) cards.stopped(false, failure);
        tellEnded("failed");
    }

    private void cancelOpenGlExport() {
        finishExportRendering();
        taskStatusLabel.setText(I18n.t("Export Cancelled"));
        taskProgressBar.setProgress(0);
        appendLog("\n>>> EXPORT CANCELLED <<<");
        if (cards != null) cards.stopped(true, null);
        tellEnded("cancelled");
    }

    /** Removes every temp file an OpenGL export can leave behind, on any exit path. Null paths are skipped. */
    private void cleanupOpenGlTemp(String videoOnlyPath, String audioOnlyPath, java.util.Map<Clip, String> reversedClipPaths) {
        if (videoOnlyPath != null) deleteQuietly(videoOnlyPath);
        if (audioOnlyPath != null) deleteQuietly(audioOnlyPath);
        OpenGLEditNative.deleteReversedIntermediates(reversedClipPaths);
    }

    private void deleteQuietly(String path) {
        try {
            Files.deleteIfExists(Path.of(path));
        } catch (IOException ignored) {
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Section wrapper (mirrors Android SectionView)
    // ─────────────────────────────────────────────────────────────────────────

    private VBox buildSection(String titleStr, javafx.scene.Node content) {
        VBox section = new VBox(10);
        section.getStyleClass().add("export-section");
        section.setPadding(new Insets(16));

        Label lbl = new Label(titleStr);
        lbl.getStyleClass().add("export-section-title");

        section.getChildren().addAll(lbl, content);
        return section;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Output summary (what will be made, and how big)
    // ─────────────────────────────────────────────────────────────────────────

    private final Label outputResolution = new Label();
    private final Label outputFrameRate = new Label();
    private final Label outputQualityName = new Label();
    private final Label outputQuality = new Label();
    private final Label outputDuration = new Label();
    private final Label outputEstimate = new Label();
    private final Label outputEstimateNote = new Label();
    private final GridPane outputGrid = new GridPane();

    /** Only the rows that mean something for the chosen format. */
    private void showOutputRows(ExportFormat format) {
        outputGrid.getChildren().clear();
        int row = 0;
        row = addOutputRow(outputGrid, row, new Label(I18n.t("Format")),
                exportAsTemplateCheckBox.isSelected() ? new Label(format.label) : formatBox);
        if (format.isGif()) row = addOutputRow(outputGrid, row, new Label(I18n.t("Size")), gifSizeBox);
        if (format.isVideo() && !exportAsTemplateCheckBox.isSelected()) row = addOutputRow(outputGrid, row, new Label(I18n.t("Optical flow")), opticalFlowRow);
        if (format.isVideo()) {
            row = addOutputRow(outputGrid, row, new Label(I18n.t("Resolution")), outputResolution);
            row = addOutputRow(outputGrid, row, new Label(I18n.t("Frame rate")), outputFrameRate);
            row = addOutputRow(outputGrid, row, outputQualityName, outputQuality);
        }
        row = addOutputRow(outputGrid, row, new Label(I18n.t("Duration")), outputDuration);
        addOutputRow(outputGrid, row, new Label(I18n.t("Estimated size")), outputEstimate);
    }

    /** The numbers the export will use and the estimated size of the file (like the iOS export screen). */
    private javafx.scene.Node buildOutputPane() {
        GridPane grid = outputGrid;
        grid.setHgap(24);
        grid.setVgap(8);
        outputEstimate.setStyle("-fx-font-weight: bold;");

        formatBox.getItems().setAll(ExportFormat.values());
        formatBox.setValue(chosenFormat());
        formatBox.setVisibleRowCount(ExportFormat.values().length);
        formatBox.valueProperty().addListener((obs, was, now) -> {
            if (now == null) return;
            settings.exportFormat = now.ext;
            ProjectRepository.getInstance().saveVideoSettings(project, settings);
            refreshOutputSummary();
        });
        gifSizeBox.getItems().setAll(ExportFormat.GifSize.values());
        gifSizeBox.setValue(gifSize());
        gifSizeBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(ExportFormat.GifSize size) {
                if (size == null) return "";
                String name = switch (size) {
                    case SMALL -> "Small";
                    case MEDIUM -> "Medium";
                    case LARGE -> "Large";
                    case FULL -> "Full size";
                };
                return I18n.t(name) + " \u00B7 " + size.describe(settings.videoWidth, settings.videoHeight, settings.frameRate);
            }
            @Override public ExportFormat.GifSize fromString(String s) { return null; }
        });
        gifSizeBox.valueProperty().addListener((obs, was, now) -> {
            if (now == null) return;
            settings.exportGifSize = now.id;
            ProjectRepository.getInstance().saveVideoSettings(project, settings);
            refreshOutputSummary();
        });

        outputEstimateNote.setWrapText(true);
        outputEstimateNote.getStyleClass().add("text-muted");
        outputEstimateNote.setStyle("-fx-font-size: 11px;");
        exportAsTemplateCheckBox.selectedProperty().addListener((obs, was, now) -> refreshOutputSummary());
        return new VBox(8, grid, exportAsTemplateCheckBox, outputEstimateNote);
    }

    private static int addOutputRow(GridPane grid, int row, Label name, javafx.scene.Node value) {
        if (!name.getStyleClass().contains("text-muted")) name.getStyleClass().add("text-muted");
        grid.add(name, 0, row);
        grid.add(value, 1, row);
        return row + 1;
    }

    private final class GifSizeCell extends ListCell<ExportFormat.GifSize> {
        @Override protected void updateItem(ExportFormat.GifSize size, boolean empty) {
            super.updateItem(size, empty);
            setText(empty || size == null ? "" : gifSizeBox.getConverter().toString(size));
        }
    }

    /** Re-reads the video settings and the timeline length: called when the window opens, regains focus or the settings change. */
    private void refreshOutputSummary() {
        boolean hardware = false;
        try {
            hardware = settings.isUseHardwareAccel() && FFmpegEditNative.getHardwareAcceleratedName() != null;
        } catch (RuntimeException ignored) {
            // no way to probe the encoders: assume the software one
        }
        final int fileFps = finalFrameRate(exportFormat(), exportAsTemplateCheckBox.isSelected());
        ExportEstimate estimate = ExportEstimate.of(settings.videoWidth, settings.videoHeight, fileFps,
                settings.getCRF(), settings.getBitrate(), hardware, timeline.duration);
        outputResolution.setText(settings.videoWidth + " \u00D7 " + settings.videoHeight);
        outputFrameRate.setText(fileFps + " fps");
        outputQualityName.setText(I18n.t(hardware ? "Bitrate (HW)" : "Quality (CRF)"));
        outputQuality.setText(hardware ? settings.getBitrate() + " Mbps" : String.valueOf(settings.getCRF()));
        outputDuration.setText(ExportEstimate.formatDuration(timeline.duration));
        boolean asTemplate = exportAsTemplateCheckBox.isSelected();
        ExportFormat format = asTemplate ? ExportFormat.MP4 : chosenFormat();
        outputEstimate.setText("\u2248 " + ExportEstimate.formatBytes(format.estimateBytes(estimate.bytes, timeline.duration, gifSize(),
                settings.videoWidth, settings.videoHeight, settings.frameRate)));
        String note = asTemplate ? "Renders an .mp4 preview, then opens the window to post it. Needs an account."
                : format.isGif() ? "A GIF has no sound and 256 colors, and gets big quickly: its size depends on the content."
                : format.isAudioOnly() ? "Only the sound is exported, no picture is rendered."
                : estimate.isRough() ? "The encoder chooses the bitrate, so this depends on the content." : "";
        outputEstimateNote.setText(note.isEmpty() ? "" : I18n.t(note));
        outputEstimateNote.setManaged(!note.isEmpty());
        outputEstimateNote.setVisible(!note.isEmpty());
        if (cards == null) showOutputRows(format);
        soundOnly.set(format.isAudioOnly());
        if (engineRow != null) engineRow.setDisable(format.isAudioOnly());      // nothing is rendered
        // the sizes in the list follow the project's
        gifSizeBox.setButtonCell(new GifSizeCell());
        gifSizeBox.setCellFactory(list -> new GifSizeCell());
        if (cards != null) cards.refresh();
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Advanced pane
    // ─────────────────────────────────────────────────────────────────────────

    private javafx.scene.Node buildAdvancedPane() {
        VBox pane = new VBox(10);

        HBox btns = new HBox(8);

        Button genCmdBtn = new Button(I18n.t("Generate Command"));
        genCmdBtn.setGraphic(new FontIcon(MaterialDesignC.CODE_TAGS));
        genCmdBtn.getStyleClass().add("secondary-action-button");
        genCmdBtn.setOnAction(e -> commandTextArea.setText(generateCommand()));

        Button genTemplateCmdBtn = new Button(I18n.t("Generate Template Command"));
        genTemplateCmdBtn.setGraphic(new FontIcon(MaterialDesignC.CODE_TAGS_CHECK));
        genTemplateCmdBtn.getStyleClass().add("secondary-action-button");
        genTemplateCmdBtn.setOnAction(e -> generateTemplateCommand());

        btns.getChildren().addAll(genCmdBtn, genTemplateCmdBtn);

        commandTextArea.setPromptText(I18n.t("FFmpeg command will appear here…"));
        commandTextArea.setWrapText(true);
        commandTextArea.setPrefHeight(180);
        commandTextArea.getStyleClass().add("export-command-area");

        pane.getChildren().addAll(btns, commandTextArea);
        return pane;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Log & Progress pane
    // ─────────────────────────────────────────────────────────────────────────

    private javafx.scene.Node buildLogPane() {
        VBox pane = new VBox(12);

        // Current-task progress
        VBox taskBox = new VBox(4);
        taskStatusLabel.getStyleClass().add("export-status-label");
        taskProgressBar.setMaxWidth(Double.MAX_VALUE);
        taskProgressBar.getStyleClass().add("export-progress-bar");
        taskBox.getChildren().addAll(taskStatusLabel, taskProgressBar);

        // Global progress
        VBox globalBox = new VBox(4);
        globalStatusLabel.getStyleClass().add("export-status-label");
        globalProgressBar.setMaxWidth(Double.MAX_VALUE);
        globalProgressBar.getStyleClass().add("export-progress-bar");
        globalBox.getChildren().addAll(globalStatusLabel, globalProgressBar);

        // Options row
        HBox options = new HBox(16);
        options.setAlignment(Pos.CENTER_LEFT);
        logCheckBox.setSelected(true);
        truncateCheckBox.setSelected(true);
        scrollLockCheckBox.setSelected(true);
        options.getChildren().addAll(logCheckBox, truncateCheckBox, scrollLockCheckBox);

        // Log text area
        logTextArea.setEditable(false);
        logTextArea.setWrapText(true);
        logTextArea.setPrefHeight(220);
        logTextArea.getStyleClass().add("export-log-area");
        VBox.setVgrow(logTextArea, Priority.ALWAYS);

        pane.getChildren().addAll(taskBox, globalBox, options, logTextArea);
        return pane;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Video Settings dialog
    // ─────────────────────────────────────────────────────────────────────────

    private void openVideoSettings() {
        VideoSettingsDialog.Change change = VideoSettingsDialog.show(this, settings);
        if (change == null) return;
        appendLog("Video settings updated.");
        ProjectRepository.getInstance().saveVideoSettings(project, settings);
        refreshOutputSummary();
        // The editor under this window holds the same settings: it rebuilds its canvas / ruler now, not at the next visit.
        if (getOwner() instanceof EditorWindow editor) editor.onVideoSettingsChanged(change);
    }

    private TextField makeField(String value) {
        TextField tf = new TextField(value);
        tf.setPrefWidth(120);
        return tf;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Command generation (mirrors Android generateCommand / generateTemplateCommand)
    // ─────────────────────────────────────────────────────────────────────────

    private String generateCommand() { return generateCommand(false); }

    private String generateCommand(boolean forTemplatePreview) {
        final boolean opticalFlow = settings.exportOpticalFlow;
        if (forTemplatePreview) settings.exportOpticalFlow = false;     // a template's preview keeps the project's frame rate
        try {
            FFmpegEdit.RenderSettings rs = new FFmpegEdit.RenderSettings(
                    settings, timeline, new com.vanvatcorporation.doubleclips.data.editing.Clip[0],
                    project, 0, false, false, false);
            appendLog("FFmpeg command generated.");
            return FFmpegEdit.generateCmdFull(rs);
        } catch (Exception e) {
            appendLog("Error generating command: " + e.getMessage());
            return "";
        } finally {
            settings.exportOpticalFlow = opticalFlow;
        }
    }

    private String generateTemplateCommand() {
        try {
            FFmpegEdit.RenderSettings rs = new FFmpegEdit.RenderSettings(
                    settings, timeline, new com.vanvatcorporation.doubleclips.data.editing.Clip[0],
                    project, 0, false, true, true);
            appendLog("Template FFmpeg command generated.");
            return FFmpegEdit.generateCmdFull(rs);
        } catch (Exception e) {
            appendLog("Error generating template command: " + e.getMessage());
            return "";
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Export
    // ─────────────────────────────────────────────────────────────────────────

    /** The FFmpeg engine always renders export.mp4; another format is made from it as one more task. */
    private void finishFfmpegRender(boolean asTemplate) {
        final ExportFormat format = asTemplate ? ExportFormat.MP4 : chosenFormat();
        final File mp4 = ExportFormat.MP4.fileIn(project.getProjectPath());
        if (format == ExportFormat.MP4) {
            Platform.runLater(() -> finishOpenGlExportSuccess(mp4.getPath(), asTemplate));
            return;
        }
        final File out = format.fileIn(project.getProjectPath());
        Runnable done = () -> {
            mp4.delete();
            Platform.runLater(() -> finishOpenGlExportSuccess(out.getPath(), false));
        };
        Runnable failed = () -> {
            mp4.delete();
            out.delete();
            Platform.runLater(this::failOpenGlExport);
        };
        if (format.isGif()) makeGif(mp4.getPath(), out.getPath(), done, failed);
        else runFinalStep(format.remuxCommand(mp4.getPath(), out.getPath(), finalFrameRate(format, false)), format.ext.toUpperCase(java.util.Locale.ROOT), done, failed);
    }

    /** The command the app wrote itself, as the text area shows it. */
    private String generatedCommand;

    private void exportClip(boolean asTemplate) {
        if (isExporting) return;

        // Written again for every export (the settings may have changed); a command changed by hand is run as it stands.
        String shown = commandTextArea.getText();
        if (shown.isBlank() || shown.equals(generatedCommand)) {
            generatedCommand = generateCommand(asTemplate);
            commandTextArea.setText(generatedCommand);
            generatedCommand = commandTextArea.getText();
        }

        String cmd = commandTextArea.getText().replace("\n", "");
        if (cmd.isBlank()) {
            appendLog("No command to run. Generate a command first.");
            return;
        }

        // Rendering is done to the project folder by default (export.mp4)


        final ExportFormat format = asTemplate ? ExportFormat.MP4 : chosenFormat();
        final int fileFps = finalFrameRate(format, asTemplate);
        startExportRendering(new ExportSteps(ExportSteps.Step.RENDER, format == ExportFormat.MP4 ? null : ExportSteps.Step.FINISH));

        String[] cmdAfterSplit = cmd.split(Constants.DEFAULT_MULTI_FFMPEG_COMMAND_REGEX);
        for (int i = 0; i < cmdAfterSplit.length; i++) {
            final int part = i, parts = cmdAfterSplit.length;

            appendLog("\n>>> STARTING EXPORT " + i + "/" + cmdAfterSplit.length + " <<<");
            appendLog("Binary: " + FFmpegEditNative.getFfmpegPath() + "\n");

            String cmdEach = cmdAfterSplit[i];
            runFfmpeg(
                    cmdEach,
                    I18n.f("Exporting — %s", project.getProjectTitle()),
                    (i == cmdAfterSplit.length - 1 ?
                            // onSuccess (on the ffmpeg thread, so what it queues still belongs to this run)
                            () -> finishFfmpegRender(asTemplate) : () -> {}),

                    // onFail
                    () -> {
                        File partial = ExportFormat.MP4.fileIn(project.getProjectPath());
                        if (cancelRequested && partial.lastModified() >= exportStartedAt) partial.delete();     // not a finished export of earlier
                        Platform.runLater(this::failOpenGlExport);
                    },
                    // onLog
                    log -> Platform.runLater(() -> {
                        if (logCheckBox.isSelected()) {
                            appendLog(log);
                        }
                    }),
                    // onStatistics
                    stats -> Platform.runLater(() -> {
                        long progressMs = stats.getTimeInMs();
                        long durationMs = project.getProjectDuration();
                        if (durationMs > 0 && progressMs > 0) {
                            float progress = (float) Math.min(100.0, (double) progressMs * 100 / durationMs);
                            double fraction = progress / 100.0;
                            taskProgressBar.setProgress(fraction);

                            long totalFrames = (long) (durationMs / 1000.0 * (part == parts - 1 ? fileFps : settings.getFrameRate()));
                            int frameNumber = stats.getVideoFrameNumber();
                            float fps = stats.getVideoFps();
                            stepAt(ExportSteps.Step.RENDER, (part + fraction) / parts, frames(frameNumber, totalFrames, fps));
                            String fpsStr = String.format(java.util.Locale.US, "%.2f", fps);
                            String percentStr = String.format(java.util.Locale.US, "%.1f", progress);
                            String taskName = FFmpegEdit.queue.currentRenderQueue != null
                                    ? FFmpegEdit.queue.currentRenderQueue.taskName
                                    : "Exporting";
                            taskStatusLabel.setText(
                                    new StringBuilder()
                                            .append(I18n.loose(taskName))
                                            .append("...")
                                            .append(" (")
                                            .append(frameNumber)
                                            .append("/")
                                            .append(totalFrames)
                                            .append(" ").append(I18n.t("frames")).append(" - ")
                                            .append(fpsStr)
                                            .append(" ").append(I18n.t("frames per second")).append(")")
                                            .append(" (")
                                            .append(percentStr)
                                            .append("%)")                                            
                                            .toString());
                        }

                        globalProgressBar.setProgress((double) FFmpegEdit.queue.queueDone / FFmpegEdit.queue.totalQueue);
                        globalStatusLabel.setText(String.format(
                                "Remaining Task: %d/%d", FFmpegEdit.queue.queueDone, FFmpegEdit.queue.totalQueue));
                    }));
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Export state helpers
    // ─────────────────────────────────────────────────────────────────────────

    private void startExportRendering(ExportSteps tasks) {
        steps = tasks;
        failure = null;
        isExporting = true;
        scenesDrawn = false;
        cancelRequested = false;
        exportStartedAt = System.currentTimeMillis();
        // Closing the window stops the export too: without this it would keep rendering with nobody watching.
        setOnCloseRequest(e -> requestCancel());
        cancelButton.setDisable(false);
        cancelButton.setVisible(true);
        exportButton.setDisable(true);
        exportAsTemplateCheckBox.setDisable(true);
        formatBox.setDisable(true);         // read again when the render is done: it can't change under a running export
        gifSizeBox.setDisable(true);
        taskProgressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        taskStatusLabel.setText(I18n.t("Preparing export…"));
        globalStatusLabel.setText(I18n.t("Running…"));
        opticalFlowRow.setDisable(true);
        if (cards != null) cards.started(tasks, new File(project.getProjectPath(), "preview.png"));
    }

    /** Set by a caller that wants to know when a render finished successfully (e.g. "Use template" counts a use). */
    private Runnable onExportSucceeded;

    public void setOnExportSucceeded(Runnable r) { this.onExportSucceeded = r; }

    /** Told once how an export an AI started ended (see McpEditor.mcpExport). */
    private java.util.function.Consumer<String> onEnded;

    private void tellEnded(String outcome) {
        java.util.function.Consumer<String> told = onEnded;
        onEnded = null;
        if (told != null) told.accept(outcome);
    }

    /** Starts exporting right away, as if the user had chosen the format and pressed Export. */
    public void exportFor(ExportFormat format, java.util.function.Consumer<String> ended) {
        onEnded = ended;
        addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, e -> { if (!isExporting) tellEnded("cancelled"); });     // a running one tells how it really ended
        formatBox.setValue(format);
        exportClipViaChosenEngine(false);
        if (!isExporting) tellEnded("cancelled");      // the user backed out of a question about it
    }

    /** Working, or waiting for the user to say where its file goes. */
    boolean isBusy() { return isExporting || onEnded != null; }

    public String exportProgress() {
        double p = taskProgressBar.getProgress();
        return taskStatusLabel.getText() + (p > 0 ? " " + Math.round(p * 100) + "%" : "");
    }

    /** Like closing the window. */
    public boolean cancelExport() {
        fireEvent(new javafx.stage.WindowEvent(this, javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST));
        return true;
    }

    /** Stops the running export, whichever engine or step it is at. It tells how it ended through {@link #cancelOpenGlExport}. */
    void requestCancel() {
        if (!isExporting || cancelRequested) return;
        cancelRequested = true;
        cancelButton.setDisable(true);
        taskStatusLabel.setText(I18n.t("Cancelling…"));
        if (cards != null) cards.cancelling();
        OpenGLEditNative running = activeOpenGlExport;
        if (running != null) running.cancel();
        FFmpegEdit.queue.cancel(this);
    }

    /** FFmpeg can't draw 3D scenes: their pictures are made first, and taken away when this window closes or the next export starts. */
    private boolean scenesDrawn;
    private void drawScenes(Runnable then, Runnable onFail) {
        taskStatusLabel.setText(I18n.t("Drawing the 3D scenes…"));
        Thread worker = new Thread(() -> {
            boolean done = false;
            try {
                done = com.vanvatcorporation.doubleclips.scene3d.Scenes.writeFrames(timeline, project.getProjectPath(), Math.max(1, (int) settings.getFrameRate()),
                        f -> Platform.runLater(() -> taskProgressBar.setProgress(f)), () -> cancelRequested, m -> Platform.runLater(() -> appendLog(m)));
            } catch (Exception e) {
                Platform.runLater(() -> appendLog("3D scenes: " + e.getMessage()));
            }
            final boolean ok = done;
            Platform.runLater(() -> {
                scenesDrawn = ok;
                if (ok) then.run();
                else if (cancelRequested) cancelOpenGlExport();
                else onFail.run();
            });
        }, "export-3d");
        worker.setDaemon(true);
        worker.start();
    }

    /** An FFmpeg command of this export: {@link #requestCancel} stops it, and none starts after that. */
    private void runFfmpeg(String command, String taskName, Runnable onDone, Runnable onFail,
                           java.util.function.Consumer<String> onLog, java.util.function.Consumer<FFmpegEditNative.FfmpegStatistics> onStatistics) {
        if (command.contains("temp_scenes") && !scenesDrawn && !com.vanvatcorporation.doubleclips.scene3d.Scenes.in(timeline).isEmpty()) {
            drawScenes(() -> runFfmpeg(command, taskName, onDone, onFail, onLog, onStatistics), onFail);
            return;
        }
        FFmpegEdit.runAnyCommand(this, command, taskName, onDone, onFail, onLog, onStatistics);
        if (cancelRequested) FFmpegEdit.queue.cancel(this);     // asked while it was being queued
    }

    private static String firstLine(String message) {
        if (message == null) return null;
        String line = message.strip().lines().findFirst().orElse("");
        return line.length() > 220 ? line.substring(0, 220) + "\u2026" : line;
    }

    private boolean reversedClips() {
        for (var track : timeline.tracks) for (Clip clip : track.clips) if (OpenGLEditNative.needsReversedIntermediate(clip)) return true;
        return false;
    }

    private void notifyExportSucceeded() {
        if (onExportSucceeded != null) onExportSucceeded.run();
    }

    private void finishExportRendering() {
        if (scenesDrawn) com.vanvatcorporation.doubleclips.scene3d.Scenes.removeFrames(timeline, project.getProjectPath());
        isExporting = false;
        cancelButton.setVisible(false);
        exportButton.setDisable(false);
        exportAsTemplateCheckBox.setDisable(false);
        formatBox.setDisable(false);
        gifSizeBox.setDisable(false);
        opticalFlowRow.setDisable(false);
        globalStatusLabel.setText(I18n.t("Done"));
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Log helpers
    // ─────────────────────────────────────────────────────────────────────────

    private static final int MAX_LOG_CHARS = 50_000;

    private void appendLog(String message) {
        // Already on FX thread when called from onLog / onStatistics via Platform.runLater
        String current = logTextArea.getText();
        String next = current + "\n" + message;
        if (truncateCheckBox.isSelected() && next.length() > MAX_LOG_CHARS) {
            next = next.substring(next.length() - MAX_LOG_CHARS);
        }
        logTextArea.setText(next);
        if (scrollLockCheckBox.isSelected()) {
            logTextArea.positionCaret(logTextArea.getText().length());
        }
    }





    // ─────────────────────────────────────────────────────────────────────────
    //  Export Upload helpers
    // ─────────────────────────────────────────────────────────────────────────


    public interface UploadCallback {
        void onResult(boolean success, String result);
        void onProgress(int progress);
    }
    public static class CountingRequestBody extends RequestBody {
        protected RequestBody delegate;
        protected UploadCallback listener;
        protected CountingSink countingSink;

        public CountingRequestBody(RequestBody delegate, UploadCallback listener) {
            this.delegate = delegate;
            this.listener = listener;
        }

        @Override
        public MediaType contentType() {
            return delegate.contentType();
        }

        @Override
        public long contentLength() {
            try {
                return delegate.contentLength();
            } catch (IOException e) {
                return -1;
            }
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            countingSink = new CountingSink(sink);
            BufferedSink bufferedSink = Okio.buffer(countingSink);
            delegate.writeTo(bufferedSink);
            bufferedSink.flush();
        }

        protected final class CountingSink extends ForwardingSink {
            private long bytesWritten = 0;
            private long contentLength = 0;

            public CountingSink(Sink delegate) {
                super(delegate);
            }

            @Override
            public void write(Buffer source, long byteCount) throws IOException {
                super.write(source, byteCount);
                bytesWritten += byteCount;
                if (listener != null) {
                    if (contentLength == 0) contentLength = contentLength();
                    if(contentLength > 0) {
                        int progress = (int) ((bytesWritten * 100) / contentLength);
                        listener.onProgress(progress);
                    }
                }
            }
        }
    }

    public static void uploadTemplateNecessityItems(Context context,
                                                    String serverUrl,
                                                    Map<String, String> fields,
                                                    List<com.vanvatcorporation.doubleclips.TemplatePackager.PostFile> videoFiles,
                                                    List<com.vanvatcorporation.doubleclips.TemplatePackager.PostFile> previewFiles,
                                                    File projectZip,
                                                    UploadCallback callback) {
        OkHttpClient client = new OkHttpClient();
        try {
            // Build multipart body
            MultipartBody.Builder multipartBuilder = new MultipartBody.Builder()
                    .setType(MultipartBody.FORM);

            // Add text fields
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                multipartBuilder.addFormDataPart(entry.getKey(), entry.getValue());
            }

            // Add video files
            if (videoFiles != null) {
                for (com.vanvatcorporation.doubleclips.TemplatePackager.PostFile post : videoFiles) {
                    RequestBody fileBody = RequestBody.create(post.file, MediaType.parse(post.mimeType()));
                    multipartBuilder.addFormDataPart("videoFiles", post.name, fileBody);
                }
            }

            // Add preview files
            if (previewFiles != null) {
                for (com.vanvatcorporation.doubleclips.TemplatePackager.PostFile post : previewFiles) {
                    RequestBody fileBody = RequestBody.create(post.file, MediaType.parse(post.mimeType()));
                    multipartBuilder.addFormDataPart("previewFiles", post.name, fileBody);
                }
            }

            // The author's project, when viewers may edit it with its resources
            if (projectZip != null) {
                multipartBuilder.addFormDataPart(com.vanvatcorporation.doubleclips.TemplateProjectZip.PART_NAME,
                        com.vanvatcorporation.doubleclips.TemplateProjectZip.POSTED_NAME,
                        RequestBody.create(projectZip, MediaType.parse("application/zip")));
            }

            RequestBody requestBody = multipartBuilder.build();
            CountingRequestBody countingBody = new CountingRequestBody(requestBody, callback);

            // Build request
            Request.Builder builder = new Request.Builder().url(serverUrl).post(countingBody);
            // The account's login: the server's proof of who posts (iOS sends it too).
            String token = com.vanvatcorporation.doubleclips.auth.RetrofitClient.getInstance().getAuthToken();
            if (token != null && !token.isEmpty()) builder.header("Authorization", "Bearer " + token);
            Request request = builder.build();

            // Execute asynchronously
            client.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    LoggingManager.LogExceptionToNoteOverlay(context, e);
                    if (callback != null) {
                        callback.onResult(false, e.getMessage());
                    }
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    if (response.isSuccessful()) {
                        String responseBody = response.body().string();
                        LoggingManager.LogToToast(context, "Server returned OK status: " + responseBody);
                        System.err.println(responseBody);
                        if (callback != null) {
                            callback.onResult(true, responseBody);
                        }
                    } else {
                        LoggingManager.LogToToast(context, "Server returned non-OK status: " + response.code());
                        if (callback != null) {
                            callback.onResult(false, I18n.f("Server returned non-OK status: %s", response.code()));
                        }
                    }
                }
            });

        } catch (Exception e) {
            LoggingManager.LogExceptionToNoteOverlay(context, e);
            if (callback != null) {
                callback.onResult(false, e.getMessage());
            }
        }
    }
}
