package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ExportEstimate;
import com.vanvatcorporation.doubleclips.ExportFormat;
import com.vanvatcorporation.doubleclips.ExportSteps;
import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.animation.Interpolator;
import javafx.animation.TranslateTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;

import java.io.ByteArrayInputStream;
import java.io.File;

/**
 * The export window's "Overhaul" layout: one card with what the file will be (Basic open, Advanced folded), and one that slides in when
 * the export starts and shows it being made. Everything is read from and written to the project's video settings, like the Video
 * Settings window; the exporting itself is {@link ExportWindow}'s, the same as in the Legacy layout.
 */
final class ExportCards extends StackPane {

    private static final int[] SHORT_SIDES = {480, 720, 1080, 1440, 2160};
    private static final int[] FRAME_RATES = {24, 25, 30, 50, 60, 120};

    private final ExportWindow window;
    private final VideoSettings settings;
    private final VBox setup = new VBox(14), progress = new VBox(14);
    private boolean filling;

    // what the file will be
    private final ComboBox<Integer> sizeBox = new ComboBox<>(), rateBox = new ComboBox<>();
    private final TextField width = number("export-width"), height = number("export-height"), rate = number("export-fps");
    private final HBox customSize = new HBox(8, width, new Label("\u00D7"), height), customRate = new HBox(8, rate, new Label(I18n.t("fps")));
    private final TextField bitrate = number("export-bitrate"), crf = number("export-crf"), clipCap = number("export-clip-cap");
    private final ComboBox<String> preset = new ComboBox<>(), tune = new ComboBox<>();
    private final CheckBox hardware = new CheckBox(), stretch = new CheckBox();
    private final GridPane basic = grid(), advanced = grid();
    private final Label estimate = new Label();

    // the running export
    private final ExportFrameView frame = new ExportFrameView();
    private final Label percent = new Label(), detail = new Label(), headline = new Label();
    private final FlowPane stepChips = new FlowPane(8, 8);
    private final Button stop = new Button(I18n.t("Cancel export")), back = new Button(I18n.t("Back")),
            folder = new Button(I18n.t("Show in folder")), copyLog = new Button(I18n.t("Copy the log"));
    private ExportSteps steps;
    private File finishedFile;

    ExportCards(ExportWindow window, VideoSettings settings) {
        this.window = window;
        this.settings = settings;
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
        buildSetup();
        buildProgress();
        progress.setVisible(false);
        getChildren().addAll(setup, progress);
        refresh();
    }

    // ---- the first card ------------------------------------------------------------------------------------------

    private void buildSetup() {
        setup.setPadding(new Insets(20, 24, 20, 24));
        Label title = new Label(I18n.t("Export"));
        title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold;");

        sizeBox.setId("export-size");
        rateBox.setId("export-rate");
        for (int s : SHORT_SIDES) sizeBox.getItems().add(s);
        sizeBox.getItems().add(0);
        sizeBox.setConverter(new Shown<>(s -> {
            if (s == 0) return I18n.t("Custom");
            int[] size = sized(s);
            return (s == 1440 ? "2K" : s == 2160 ? "4K" : s + "p") + "  \u00B7  " + size[0] + " \u00D7 " + size[1];
        }));
        sizeBox.valueProperty().addListener((o, was, now) -> {
            if (filling || now == null) return;
            show(customSize, now == 0);
            if (now == 0) { width.requestFocus(); return; }
            int[] size = sized(now);
            window.changeSettings(() -> { settings.videoWidth = size[0]; settings.videoHeight = size[1]; });
        });
        for (int r : FRAME_RATES) rateBox.getItems().add(r);
        rateBox.getItems().add(0);
        rateBox.setConverter(new Shown<>(r -> r == 0 ? I18n.t("Custom") : r + " fps"));
        rateBox.valueProperty().addListener((o, was, now) -> {
            if (filling || now == null) return;
            show(customRate, now == 0);
            if (now == 0) { rate.requestFocus(); return; }
            window.changeSettings(() -> settings.frameRate = now);
        });
        customSize.setAlignment(Pos.CENTER_LEFT);
        customRate.setAlignment(Pos.CENTER_LEFT);
        for (TextField f : new TextField[]{width, height, rate, bitrate, crf, clipCap}) {
            f.setOnAction(e -> commit());
            f.focusedProperty().addListener((o, was, now) -> { if (!now) commit(); });
        }

        preset.getItems().addAll("ultrafast", "superfast", "veryfast", "faster", "fast", "medium", "slow", "slower", "veryslow", "placebo");
        tune.getItems().addAll("film", "animation", "grain", "stillimage", "fastdecode", "zerolatency");
        preset.valueProperty().addListener((o, was, now) -> { if (!filling && now != null) window.changeSettings(() -> settings.preset = now); });
        tune.valueProperty().addListener((o, was, now) -> { if (!filling && now != null) window.changeSettings(() -> settings.tune = now); });
        hardware.selectedProperty().addListener((o, was, now) -> { if (!filling) window.changeSettings(() -> settings.useHardwareAccel = now); });
        stretch.selectedProperty().addListener((o, was, now) -> { if (!filling) window.changeSettings(() -> settings.isStretchToFull = now); });

        VBox sections = new VBox(12, section(I18n.t("Basic"), basic, true), section(I18n.t("Advanced"), advanced, false));
        ScrollPane scroll = new ScrollPane(sections);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        estimate.getStyleClass().add("text-muted");
        estimate.setWrapText(true);
        HBox.setHgrow(estimate, Priority.ALWAYS);
        estimate.setMaxWidth(Double.MAX_VALUE);
        Button export = window.exportButton();
        export.setStyle("-fx-font-size: 15px; -fx-padding: 11 34;");
        export.setMinWidth(Region.USE_PREF_SIZE);
        HBox bottom = new HBox(16, estimate, export);
        bottom.setAlignment(Pos.CENTER_LEFT);
        setup.getChildren().addAll(title, scroll, bottom);
    }

    /** What was typed goes into the settings; an entry that makes no sense goes back to what it was. */
    void commit() {
        if (filling) return;
        int w = Math.max(VideoSettingsDialog.MIN_SIDE, parse(width, settings.videoWidth)) / 2 * 2;
        int h = Math.max(VideoSettingsDialog.MIN_SIDE, parse(height, settings.videoHeight)) / 2 * 2;
        int fps = Math.max(1, parse(rate, settings.frameRate)), mbps = Math.max(1, parse(bitrate, settings.bitrate));
        int quality = Math.max(0, Math.min(51, parse(crf, settings.crf))), cap = Math.max(1, parse(clipCap, settings.clipCap));
        boolean sizeTyped = customSize.isVisible(), rateTyped = customRate.isVisible();
        window.changeSettings(() -> {
            if (sizeTyped) { settings.videoWidth = w; settings.videoHeight = h; }
            if (rateTyped) settings.frameRate = fps;
            settings.bitrate = mbps;
            settings.crf = quality;
            settings.clipCap = cap;
        });
    }

    /** Shows the settings as they are now. */
    void refresh() {
        filling = true;
        try {
            ExportFormat format = window.exportFormat();
            // a size or rate the user is typing stays "Custom", also when it happens to be one of the list
            sizeBox.setValue(customSize.isVisible() && sizeBox.getValue() != null ? 0 : presetSide());
            rateBox.setValue(customRate.isVisible() && rateBox.getValue() != null ? 0 : rateBox.getItems().contains(settings.frameRate) ? settings.frameRate : 0);
            show(customSize, sizeBox.getValue() == 0);
            show(customRate, rateBox.getValue() == 0);
            width.setText(String.valueOf(settings.videoWidth));
            height.setText(String.valueOf(settings.videoHeight));
            rate.setText(String.valueOf(settings.frameRate));
            bitrate.setText(String.valueOf(settings.bitrate));
            crf.setText(String.valueOf(settings.crf));
            clipCap.setText(String.valueOf(settings.clipCap));
            preset.setValue(settings.preset);
            tune.setValue(settings.tune);
            hardware.setSelected(settings.useHardwareAccel);
            stretch.setSelected(settings.isStretchToFull);

            basic.getChildren().clear();
            row(basic, "Format", window.formatChoice());
            if (format.isGif()) row(basic, "Size", window.gifSizeChoice());
            if (!format.isAudioOnly()) {
                row(basic, "Resolution", sizeBox);
                if (customSize.isVisible()) row(basic, "", customSize);
                row(basic, "Frame rate", rateBox);
                if (customRate.isVisible()) row(basic, "", customRate);
            }
            basic.add(window.templateChoice(), 1, basic.getRowCount());

            advanced.getChildren().clear();
            boolean encodesHardware = settings.useHardwareAccel && hardwareEncoder();
            if (format.isVideo()) row(advanced, "Optical flow", window.opticalFlowChoice());
            if (!format.isAudioOnly()) {
                row(advanced, "Render engine", window.engineChoice());
                row(advanced, "Hardware encoding", hardware);
                if (encodesHardware) row(advanced, "Bitrate (Mbps)", bitrate);
                else {
                    row(advanced, "Quality (CRF)", crf);
                    row(advanced, "Preset", preset);
                    if (!settings.isOpenGlRenderEngine()) row(advanced, "Tune", tune);
                }
                if (!settings.isOpenGlRenderEngine()) row(advanced, "Clip Cap", clipCap);
                row(advanced, "Stretch to full", stretch);
            } else {
                advanced.add(new Label(I18n.t("Only the sound is exported, no picture is rendered.")), 0, 0);
            }
            estimate.setText(window.outputLine());
        } finally {
            filling = false;
        }
    }

    private static boolean hardwareEncoder() {
        try {
            return FFmpegEditNative.getHardwareAcceleratedName() != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The project's shape with this short side; H.264 needs even numbers. */
    private int[] sized(int shortSide) {
        double w = Math.max(1, settings.videoWidth), h = Math.max(1, settings.videoHeight), k = shortSide / Math.min(w, h);
        return new int[]{(int) Math.round(w * k / 2) * 2, (int) Math.round(h * k / 2) * 2};
    }

    private int presetSide() {
        for (int s : SHORT_SIDES) if (s == Math.min(settings.videoWidth, settings.videoHeight)) return s;
        return 0;
    }

    // ---- the second card -----------------------------------------------------------------------------------------

    private void buildProgress() {
        progress.setPadding(new Insets(24));
        progress.setAlignment(Pos.CENTER);
        VBox.setVgrow(frame, Priority.ALWAYS);
        frame.setMaxWidth(Double.MAX_VALUE);
        percent.setStyle("-fx-font-size: 34px; -fx-font-weight: bold;");
        headline.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        for (Label l : new Label[]{headline, detail}) {
            l.setWrapText(true);
            l.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        }
        detail.getStyleClass().add("text-muted");
        detail.setMinHeight(Region.USE_PREF_SIZE);
        stepChips.setAlignment(Pos.CENTER);
        for (Button b : new Button[]{stop, back, folder, copyLog}) {
            b.getStyleClass().add("app-button");
            b.setMinWidth(Region.USE_PREF_SIZE);
            b.managedProperty().bind(b.visibleProperty());
        }
        folder.getStyleClass().add("app-button-primary");
        folder.setGraphic(new FontIcon(MaterialDesignF.FOLDER_OPEN_OUTLINE));
        stop.setOnAction(e -> window.requestCancel());
        back.setOnAction(e -> slide(progress, setup, false));
        folder.setOnAction(e -> reveal(finishedFile));
        copyLog.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(window.logText());
            Clipboard.getSystemClipboard().setContent(content);
            copyLog.setText(I18n.t("Copied"));
        });
        HBox buttons = new HBox(10, back, copyLog, folder, stop);
        buttons.setAlignment(Pos.CENTER);
        progress.getChildren().addAll(frame, percent, headline, detail, stepChips, buttons);
    }

    void started(ExportSteps steps, File still) {
        this.steps = steps;
        finishedFile = null;
        frame.setAspect((double) settings.videoWidth / Math.max(1, settings.videoHeight));
        if (still != null && still.isFile()) frame.setImage(new Image(still.toURI().toString(), 960, 960, true, true, false));
        frame.start(steps);
        stop.setDisable(false);
        stop.setVisible(true);
        back.setVisible(false);
        folder.setVisible(false);
        copyLog.setVisible(false);
        copyLog.setText(I18n.t("Copy the log"));
        show(percent, true);
        show(stepChips, true);
        update("");
        slide(setup, progress, true);
    }

    void frame(byte[] jpeg) { frame.setImage(new Image(new ByteArrayInputStream(jpeg))); }

    void update(String numbers) {
        if (steps == null) return;
        percent.setText((int) Math.floor(steps.total() * 100) + "%");
        headline.setText(I18n.t(steps.step(steps.current()).title));
        long left = steps.secondsLeft();
        String time = left < 0 ? "" : I18n.f("about %s left", ExportEstimate.formatDuration(left));
        detail.setText(numbers.isEmpty() || time.isEmpty() ? numbers + time : numbers + " \u00B7 " + time);
        stepChips.getChildren().clear();
        if (steps.count() > 1) for (int i = 0; i < steps.count(); i++) {
            boolean done = steps.done(i) >= 1;
            Node mark = done ? new FontIcon(MaterialDesignC.CHECK) : new Circle(4, ExportFrameView.color(steps.step(i)));
            Label chip = new Label(I18n.t(steps.step(i).title), mark);
            chip.setGraphicTextGap(6);
            chip.setOpacity(done || i == steps.current() ? 1 : 0.5);
            chip.setStyle("-fx-font-size: 12px;" + (i == steps.current() && !done ? " -fx-font-weight: bold;" : ""));
            stepChips.getChildren().add(chip);
        }
    }

    void cancelling() {
        stop.setDisable(true);
        headline.setText(I18n.t("Cancelling\u2026"));
    }

    /** {@code file} is null for a template, which goes on in a window of its own. */
    void succeeded(File file) {
        if (steps == null) return;
        steps.finish();
        update("");
        show(percent, false);       // nothing is left to follow
        show(stepChips, false);
        headline.setText(I18n.t("Export Completed! \u2713"));
        detail.setText(file == null ? "" : file.getPath());
        finishedFile = file;
        ended();
        folder.setVisible(file != null);
    }

    void stopped(boolean cancelled, String reason) {
        frame.stop();
        headline.setText(I18n.t(cancelled ? "Export Cancelled" : "Export Failed \u2717"));
        detail.setText(cancelled || reason == null ? "" : reason);
        ended();
        copyLog.setVisible(!cancelled);
        if (cancelled) slide(progress, setup, false);
    }

    private void ended() {
        stop.setVisible(false);
        back.setVisible(true);
        refresh();
    }

    private void slide(Region from, Region to, boolean forward) {
        if (to.isVisible() && !from.isVisible()) return;
        double w = Math.max(getWidth(), 1);
        to.setVisible(true);
        to.setTranslateX(forward ? w : -w);
        TranslateTransition in = new TranslateTransition(Duration.millis(250), to), out = new TranslateTransition(Duration.millis(250), from);
        in.setToX(0);
        out.setToX(forward ? -w : w);
        in.setInterpolator(Interpolator.EASE_BOTH);
        out.setInterpolator(Interpolator.EASE_BOTH);
        out.setOnFinished(e -> { if (from.getTranslateX() != 0) from.setVisible(false); });
        out.play();
        in.play();
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private static void reveal(File file) {
        if (file == null) return;
        Thread t = new Thread(() -> {
            try {
                String os = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT);
                if (os.contains("mac")) new ProcessBuilder("open", "-R", file.getPath()).start();
                else if (os.contains("win")) new ProcessBuilder("explorer.exe", "/select," + file.getPath()).start();
                else new ProcessBuilder("xdg-open", file.getParent()).start();
            } catch (java.io.IOException ignored) {
                // no file manager: the path is on the card
            }
        }, "reveal-export");
        t.setDaemon(true);
        t.start();
    }

    private static VBox section(String title, Node content, boolean open) {
        FontIcon arrow = new FontIcon(open ? MaterialDesignC.CHEVRON_UP : MaterialDesignC.CHEVRON_DOWN);
        Label name = new Label(title);
        name.setStyle("-fx-font-size: 14px; -fx-font-weight: bold;");
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        HBox header = new HBox(8, name, space, arrow);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setStyle("-fx-cursor: hand;");
        header.setId("export-section-" + (open ? "basic" : "advanced"));
        VBox box = new VBox(12, header, content);
        box.getStyleClass().add("export-section");
        box.setPadding(new Insets(14, 16, 14, 16));
        show(content, open);
        header.setOnMouseClicked(e -> {
            show(content, !content.isVisible());
            arrow.setIconCode(content.isVisible() ? MaterialDesignC.CHEVRON_UP : MaterialDesignC.CHEVRON_DOWN);
        });
        return box;
    }

    private static GridPane grid() {
        GridPane grid = new GridPane();
        grid.setHgap(16);
        grid.setVgap(12);
        ColumnConstraints names = new ColumnConstraints(150), values = new ColumnConstraints();
        values.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().addAll(names, values);
        return grid;
    }

    private static void row(GridPane grid, String name, Node value) {
        int row = grid.getRowCount();
        if (!name.isEmpty()) grid.add(new Label(I18n.t(name)), 0, row);
        grid.add(value, 1, row);
        if (value instanceof ComboBox<?> box) box.setMaxWidth(Double.MAX_VALUE);
    }

    private static void show(Node node, boolean on) {
        node.setVisible(on);
        node.setManaged(on);
    }

    private static TextField number(String id) {
        TextField field = new TextField();
        field.setId(id);
        field.setPrefWidth(100);
        return field;
    }

    static int parse(TextField field, int old) {
        try {
            return Integer.parseInt(field.getText().trim());
        } catch (NumberFormatException e) {
            return old;
        }
    }

    private static final class Shown<T> extends javafx.util.StringConverter<T> {
        private final java.util.function.Function<T, String> name;
        Shown(java.util.function.Function<T, String> name) { this.name = name; }
        @Override public String toString(T value) { return value == null ? "" : name.apply(value); }
        @Override public T fromString(String text) { return null; }
    }
}
