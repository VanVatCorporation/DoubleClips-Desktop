package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.CaptionAudio;
import com.vanvatcorporation.doubleclips.CaptionPlanner;
import com.vanvatcorporation.doubleclips.ClipGrouping;
import com.vanvatcorporation.doubleclips.SttPricing;
import com.vanvatcorporation.doubleclips.TextPresetLibrary;
import com.vanvatcorporation.doubleclips.TextPresetThumbnail;
import com.vanvatcorporation.doubleclips.TextPresets;
import com.vanvatcorporation.doubleclips.TextStyle;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.TextStyleData;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.drive.SttClient;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.QuotaUi;
import com.vanvatcorporation.doubleclips.ui.components.TileGridDialog;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.prefs.Preferences;

/**
 * The Captions tab of the media panel (the desktop twin of CapCut's Auto captions): pick the spoken language, the part of the
 * timeline and the look, see what it will cost against the daily compute quota, and Generate. The audio is mixed like the export
 * does, sent to speech-to-text, and every segment heard becomes a text clip on ONE new track; the clips of one run form a group.
 */
public final class CaptionsPanel extends VBox {

    /** What the panel needs from the editor. */
    public interface Host {
        Timeline timeline();
        VideoSettings videoSettings();
        ProjectData project();
        /** The selected clips, whatever their track. */
        List<Clip> selectedClips();
        /** The clip whose inspector is open (null when none). */
        Clip primaryClip();
        Window window();
        /** The moving pictures of the text animation tiles. */
        com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews tilePreviews();
        /**
         * FX thread. Adds the clips as one undo step: on a new track, or, when {@code replaceOld}, in place of the clips of the
         * previous captions (those whose group id starts with {@link CaptionsPanel#GROUP_PREFIX}).
         */
        void placeCaptions(List<Clip> clips, boolean replaceOld);
    }

    /** The group id of every caption clip starts with this: it is how "Delete current captions" finds them. */
    public static final String GROUP_PREFIX = "cap-";
    /** Captions sit low on the screen, like everywhere else: this much of the canvas height below the centre. */
    private static final float CAPTION_OFFSET_Y = 0.30f;
    private static final String PREF_LANGUAGE = "captions_language";
    private static final String AUTO = "auto";

    private final Host host;
    private final SttClient stt = DoubleClipsDrive.stt;
    private final Preferences prefs = Preferences.userNodeForPackage(CaptionsPanel.class);

    private final ComboBox<SttClient.Language> language = new ComboBox<>();
    private final ComboBox<SttClient.Language> translateTo = new ComboBox<>();
    private final CheckBox keepOriginal = new CheckBox(I18n.t("Also show the original text (two lines)"));
    private final ComboBox<String> range = new ComboBox<>();
    private final RadioButton stylePresetRadio = new RadioButton();
    private final RadioButton styleClipRadio = new RadioButton();
    private final Button presetButton = new Button();
    private final CheckBox deleteOld = new CheckBox(I18n.t("Delete current captions"));
    private final Label status = new Label();
    private final ProgressBar progress = new ProgressBar(0);
    private final Button cancel = new Button(I18n.t("Cancel"));
    private final TextArea transcript = new TextArea();
    private final ProgressBar quotaBar = new ProgressBar(0);
    private final Tooltip quotaTip = new Tooltip();
    private final Label quotaText = new Label("");
    private final Label cost = new Label("");
    private final Button generate = new Button(I18n.t("Generate captions"));

    private final SttClient.Language autoLanguage = new SttClient.Language(AUTO, I18n.t("Auto-detect"));
    /** The first entry of "Translate captions to": no translation (the default, because translating spends extra credits). */
    private final SttClient.Language noTranslation = new SttClient.Language("", I18n.t("Don't translate"));
    private volatile SttClient.Me me;
    private volatile boolean running;
    private volatile boolean cancelRequested;
    private volatile String jobId;
    private TextStyleData chosenPreset = TextPresets.defaultStyle();
    private final java.util.Map<com.vanvatcorporation.doubleclips.ClipAnimation.Direction, com.vanvatcorporation.doubleclips.data.editing.AnimationClip>
            chosenAnimations = new java.util.EnumMap<>(com.vanvatcorporation.doubleclips.ClipAnimation.Direction.class);
    private boolean loadingLanguages;
    private boolean resettingLanguages;
    private boolean languageListenerAdded;
    private javafx.animation.Timeline pulse;

    private static final String WHOLE = "Whole timeline", SELECTED = "Selected clips";

    public CaptionsPanel(Host host) {
        super(10);
        this.host = host;
        setPadding(new Insets(12));

        Label heading = new Label(I18n.t("Auto captions"));
        heading.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");

        language.setMaxWidth(Double.MAX_VALUE);
        language.getItems().add(autoLanguage);
        language.getSelectionModel().select(autoLanguage);

        translateTo.setMaxWidth(Double.MAX_VALUE);
        translateTo.getItems().add(noTranslation);
        translateTo.getSelectionModel().select(noTranslation);
        translateTo.valueProperty().addListener((o, a, b) -> refreshState());
        keepOriginal.selectedProperty().addListener((o, a, b) -> refreshState());
        keepOriginal.setVisible(false);
        keepOriginal.setManaged(false);

        range.getItems().addAll(WHOLE, SELECTED);
        range.getSelectionModel().select(WHOLE);
        range.setMaxWidth(Double.MAX_VALUE);
        range.setCellFactory(v -> rangeCell());
        range.setButtonCell(rangeCell());
        range.valueProperty().addListener((o, a, b) -> refreshState());

        ToggleGroup styleGroup = new ToggleGroup();
        stylePresetRadio.setToggleGroup(styleGroup);
        styleClipRadio.setToggleGroup(styleGroup);
        stylePresetRadio.setText(I18n.t("Text style"));
        stylePresetRadio.setSelected(true);
        styleGroup.selectedToggleProperty().addListener((o, a, b) -> refreshState());
        presetButton.setMaxWidth(Double.MAX_VALUE);
        presetButton.getStyleClass().add("tool-button");
        presetButton.setOnAction(e -> {
            stylePresetRadio.setSelected(true);
            browsePresets();
        });
        updatePresetButton();

        transcript.setEditable(false);
        transcript.setWrapText(true);
        transcript.setPrefRowCount(5);
        transcript.setVisible(false);
        transcript.setManaged(false);

        status.setWrapText(true);
        status.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setVisible(false);
        progress.setManaged(false);
        cancel.setVisible(false);
        cancel.setManaged(false);
        cancel.setOnAction(e -> requestCancel());

        VBox runBox = new VBox(6, status, new HBox(8, progress, cancel), transcript);
        HBox.setHgrow(progress, Priority.ALWAYS);

        // The bottom bar: quota bar, "?", the price, and Generate.
        quotaBar.setPrefWidth(90);
        quotaBar.setMinWidth(60);
        Tooltip.install(quotaBar, quotaTip);
        Label help = new Label("?");
        help.setAlignment(Pos.CENTER);
        help.setMinSize(18, 18);
        help.setMaxSize(18, 18);
        help.setStyle("-fx-border-color: -color-fg-muted; -fx-border-radius: 9; -fx-background-radius: 9; -fx-font-size: 11px;"
                + " -fx-text-fill: -color-fg-muted; -fx-cursor: hand;");
        Tooltip helpTip = new Tooltip(I18n.t("Computing quota: auto captions spend compute credits from your daily allowance, shared with the other Van Vat services. It refills every day. Click to open account.vanvatcorp.com for the details and to get more."));
        helpTip.setWrapText(true);
        helpTip.setMaxWidth(280);
        helpTip.setShowDelay(javafx.util.Duration.millis(80));
        helpTip.setShowDuration(javafx.util.Duration.seconds(30));
        Tooltip.install(help, helpTip);
        help.setOnMouseClicked(e -> QuotaUi.openPlans());
        quotaText.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");
        cost.setStyle("-fx-font-size: 11px;");
        generate.getStyleClass().add("accent");
        generate.setOnAction(e -> generate());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        VBox quotaBox = new VBox(2, new HBox(6, quotaBar, help), new HBox(6, quotaText, cost));
        HBox bottom = new HBox(10, quotaBox, spacer, generate);
        bottom.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(heading,
                labelled(I18n.t("Spoken language"), language),
                labelled(I18n.t("Translate captions to"), translateTo),
                keepOriginal,
                labelled(I18n.t("Part of the timeline"), range),
                new VBox(4, label(I18n.t("Caption style")), new HBox(6, stylePresetRadio, presetButton), animationPane(), styleClipRadio),
                deleteOld, runBox, bottom);
        HBox.setHgrow(presetButton, Priority.ALWAYS);

        // Keep the state (selection, price) fresh while the tab is on screen.
        sceneProperty().addListener((o, was, now) -> {
            if (now == null) stopPulse(); else startPulse();
        });
        // Signing out (or into another account) drops what belonged to the old account: its quota and the language list
        com.vanvatcorporation.doubleclips.auth.AuthRepository.getInstance().userProperty()
                .addListener(new javafx.beans.value.WeakChangeListener<>(accountListener));
        refreshState();
    }

    // kept in a field: the property only holds it weakly, so a closed editor leaves nothing behind
    private final javafx.beans.value.ChangeListener<com.vanvatcorporation.doubleclips.auth.User> accountListener =
            (obs, oldUser, newUser) -> onAccountChanged();

    /** Another account (or none): forget the old quota and languages, then load the new ones if this tab is on screen. */
    private void onAccountChanged() {
        me = null;
        resettingLanguages = true;                     // clearing the list must not overwrite the saved language choice
        try {
            language.getItems().setAll(autoLanguage);
            language.getSelectionModel().select(autoLanguage);
            translateTo.getItems().setAll(noTranslation);
            translateTo.getSelectionModel().select(noTranslation);
        } finally {
            resettingLanguages = false;
        }
        refreshState();
        if (pulse != null) {                           // the tab is showing: fetch for the new account right away
            loadMe();
            loadLanguages();
        }
    }

    // ---- small UI helpers -------------------------------------------------------------------------------

    private static Label label(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("text-muted");
        l.setStyle("-fx-font-size: 11px;");
        return l;
    }

    private static VBox labelled(String text, javafx.scene.Node field) {
        return new VBox(4, label(text), field);
    }

    private javafx.scene.control.ListCell<String> rangeCell() {
        return new javafx.scene.control.ListCell<String>() {
            @Override protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : I18n.t(item));
            }
        };
    }

    private void startPulse() {
        if (pulse != null) return;
        pulse = new javafx.animation.Timeline(new javafx.animation.KeyFrame(javafx.util.Duration.millis(600), e -> refreshState()));
        pulse.setCycleCount(javafx.animation.Animation.INDEFINITE);
        pulse.play();
        loadMe();
        loadLanguages();
    }

    private void stopPulse() {
        if (pulse != null) {
            pulse.stop();
            pulse = null;
        }
    }

    // ---- range, style, price ----------------------------------------------------------------------------

    /** {start, end} in timeline seconds of what would be transcribed; {-1, -1} when nothing can be. */
    private double[] currentRange() {
        if (SELECTED.equals(range.getValue())) return CaptionAudio.rangeOf(host.selectedClips());
        float end = host.timeline().duration;
        return end > 0 ? new double[]{0, end} : new double[]{-1, -1};
    }

    private Clip selectedTextClip() {
        Clip c = host.primaryClip();
        return c != null && c.type == ClipType.TEXT ? c : null;
    }

    private String languageCode() {
        SttClient.Language l = language.getValue();
        return l == null || AUTO.equals(l.code) ? null : l.code;
    }

    /** The language the captions are translated to (an ISO code), or null for no translation. */
    private String translateCode() {
        SttClient.Language l = translateTo.getValue();
        return l == null || l.code == null || l.code.isEmpty() ? null : l.code;
    }

    /** How the captions come, go and move meanwhile: used with a text style (a copied clip brings its own). */
    private javafx.scene.Node animationPane() {
        TextAnimationRows[] rows = new TextAnimationRows[1];
        rows[0] = new TextAnimationRows(host.tilePreviews(), chosenAnimations::get, (d, next) -> {
            stylePresetRadio.setSelected(true);
            if (next == null) chosenAnimations.remove(d); else chosenAnimations.put(d, next);
            rows[0].refresh();
        });
        javafx.scene.control.TitledPane pane = new javafx.scene.control.TitledPane(I18n.t("Text animations"), rows[0]);
        pane.setExpanded(false);
        pane.disableProperty().bind(styleClipRadio.selectedProperty());
        return pane;
    }

    private void updatePresetButton() {
        presetButton.setText(TextPresets.labelOf(chosenPreset) + "   \u25B8");
    }

    /** Re-reads what the panel shows from the editor: the selection, the range, the price, whether Generate can be pressed. */
    private void refreshState() {
        Clip text = selectedTextClip();
        styleClipRadio.setDisable(text == null);
        if (text == null) {
            styleClipRadio.setText(I18n.t("Look of the selected text clip (select one on the timeline)"));
            if (styleClipRadio.isSelected()) stylePresetRadio.setSelected(true);
        } else {
            String shown = text.textContent == null ? "" : text.textContent.replace('\n', ' ');
            if (shown.length() > 24) shown = shown.substring(0, 24) + "\u2026";
            styleClipRadio.setText(I18n.t("Look of the selected text clip") + ": " + shown);
        }
        boolean translating = translateCode() != null;
        keepOriginal.setVisible(translating);
        keepOriginal.setManaged(translating);
        boolean selectedMode = SELECTED.equals(range.getValue());
        double[] r = currentRange();
        if (!stt.hasSession()) me = null;              // signed out (or the session ended): the old quota is no longer valid
        SttClient.Me m = me;

        if (m != null) {
            quotaBar.setProgress(m.creditsLimit > 0 ? Math.min(1, m.creditsUsed / m.creditsLimit) : 0);
            QuotaUi.applyTone(quotaBar, m.creditsUsed, m.creditsLimit);
            quotaText.setText(QuotaUi.credits(m.remaining()) + " " + I18n.t("credits left"));
            quotaTip.setText(QuotaUi.credits(m.creditsUsed) + " / " + QuotaUi.credits(m.creditsLimit) + " "
                    + I18n.t("credits used today") + (m.resetsAt == null ? "" : " \u2022 " + I18n.t("resets") + " "
                    + DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(m.resetsAt)));
        } else {
            quotaBar.setProgress(0);
            quotaText.setText(stt.hasSession() ? I18n.t("Checking quota\u2026") : "");
        }

        String problem = null;
        double estimate = 0;
        if (!stt.hasSession()) problem = I18n.t("Sign in from the Profile tab to use auto captions.");
        else if (m != null && !m.ready) problem = I18n.t("The speech engine is offline right now. Try again in a little while.");
        else if (m != null && translating && !m.translateReady)
            problem = I18n.t("Translation is offline right now. Choose \"Don't translate\" or try again in a little while.");
        else if (r[1] < 0) problem = selectedMode ? I18n.t("Select the clips to transcribe on the timeline.") : I18n.t("The timeline is empty.");
        else if (m != null && m.maxAudioSeconds > 0 && r[1] - r[0] > m.maxAudioSeconds)
            problem = String.format(I18n.t("That part is longer than the %d minutes one run can take. Select fewer clips."), m.maxAudioSeconds / 60);
        if (m != null && r[1] >= 0) {
            estimate = SttPricing.estimate(r[1] - r[0], m.creditsPerAudioMinute, m.minBilledSeconds, m.autoDetectSurchargeCredits,
                    m.wordTimestampsMultiplier, languageCode() == null, false, m.translateCreditsPerAudioMinute, translating);
            boolean over = estimate > m.remaining();
            cost.setText("\u2248 " + QuotaUi.credits(Math.ceil(estimate * 10) / 10.0) + " " + I18n.t("credits"));
            cost.setStyle("-fx-font-size: 11px;" + (over ? " -fx-text-fill: #e5534b;" : ""));
        } else {
            cost.setText("");
        }

        if (!running) {
            generate.setDisable(problem != null || m == null);
            // A hint (what is missing) follows the state; the outcome of a run stays until the next run.
            if (statusIsHint || status.getText().isEmpty()) {
                status.setText(problem == null ? "" : problem);
                status.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
                statusIsHint = problem != null;
            }
        }
    }

    /** True while the status line shows a hint from refreshState (not the outcome of a run): it may be replaced or cleared. */
    private boolean statusIsHint;

    private void setStatus(String text, boolean error) {
        statusIsHint = false;
        status.setText(text);
        status.setStyle("-fx-font-size: 11px; -fx-text-fill: " + (error ? "#e5534b" : "-color-fg-muted") + ";");
    }

    // ---- loading ----------------------------------------------------------------------------------------

    private void loadMe() {
        if (!stt.hasSession()) {
            me = null;
            return;
        }
        Thread t = new Thread(() -> {
            try {
                SttClient.Me m = stt.me();
                Platform.runLater(() -> { me = m; refreshState(); });
            } catch (IOException e) {
                Platform.runLater(() -> { if (!running) setStatus(DriveError.describe(e), true); });
            }
        }, "captions-me");
        t.setDaemon(true);
        t.start();
    }

    private void loadLanguages() {
        if (loadingLanguages || language.getItems().size() > 1 || !stt.hasSession()) return;
        loadingLanguages = true;
        Thread t = new Thread(() -> {
            try {
                List<SttClient.Language> all = new ArrayList<>(stt.languages());
                // alphabetical by name ("Auto-detect" stays first, it is added separately below)
                final java.text.Collator collator = java.text.Collator.getInstance();
                all.sort((a, b) -> collator.compare(a.name == null ? "" : a.name, b.name == null ? "" : b.name));
                Platform.runLater(() -> {
                    if (!stt.hasSession()) { loadingLanguages = false; return; }   // signed out while it was loading
                    language.getItems().setAll(autoLanguage);
                    language.getItems().addAll(all);
                    translateTo.getItems().setAll(noTranslation);      // the same list; the choice always starts at "Don't translate"
                    translateTo.getItems().addAll(all);
                    translateTo.getSelectionModel().select(noTranslation);
                    String saved = prefs.get(PREF_LANGUAGE, AUTO);
                    SttClient.Language pick = autoLanguage;
                    for (SttClient.Language l : all) if (l.code.equals(saved)) pick = l;
                    language.getSelectionModel().select(pick);
                    if (!languageListenerAdded) {          // once only: a second sign-in must not stack another listener
                        languageListenerAdded = true;
                        language.valueProperty().addListener((o, a, b) -> {
                            if (b != null && !resettingLanguages && !loadingLanguages) prefs.put(PREF_LANGUAGE, b.code);
                            refreshState();
                        });
                    }
                    loadingLanguages = false;
                });
            } catch (IOException e) {
                Platform.runLater(() -> loadingLanguages = false);
            }
        }, "captions-languages");
        t.setDaemon(true);
        t.start();
    }

    // ---- the style browser ------------------------------------------------------------------------------

    private void browsePresets() {
        TextPresetLibrary library = TextPresetLibrary.shared();
        String fontsDir = TextStyle.fontsDirOf(host.project());
        List<TextStyleData> builtIns = TextPresets.builtIns();
        List<TextStyleData> mine = library.load();
        List<TextStyleData> everything = new ArrayList<>(builtIns);
        everything.addAll(mine);

        java.util.function.Function<TextStyleData, TileGridDialog.Tile> tileOf = d ->
                new TileGridDialog.Tile(d.id, d.name, d.author, enginesOf(d), () -> thumbnail(d, fontsDir),
                        TextPresetLibrary.isUserStyle(d), null);
        List<TileGridDialog.Tile> builtInTiles = new ArrayList<>();
        for (TextStyleData d : builtIns) builtInTiles.add(tileOf.apply(d));
        List<TileGridDialog.Tile> myTiles = new ArrayList<>();
        for (TextStyleData d : mine) myTiles.add(tileOf.apply(d));
        List<TileGridDialog.Section> sections = new ArrayList<>();
        sections.add(new TileGridDialog.Section("Styles", builtInTiles));
        if (!myTiles.isEmpty()) sections.add(new TileGridDialog.Section("My styles", myTiles));

        TileGridDialog.show(host.window(), I18n.t("Text style"), sections, chosenPreset.id, new TileGridDialog.Listener() {
            @Override public void onPick(TileGridDialog.Tile tile) {
                TextStyleData preset = TextPresets.find(everything, tile.id);
                if (preset != null) {
                    chosenPreset = preset;
                    updatePresetButton();
                }
            }

            @Override public boolean onDelete(TileGridDialog.Tile tile) {
                try {
                    library.delete(tile.id);
                    return true;
                } catch (IOException ex) {
                    javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR,
                            I18n.t("Could not delete the style") + ": " + ex.getMessage());
                    alert.initOwner(host.window());
                    alert.showAndWait();
                    return false;
                }
            }
        }, null, null);
    }

    private static Set<String> enginesOf(TextStyleData d) {
        Set<String> engines = new LinkedHashSet<>();
        if (d.supportsEngine(TextStyleData.ENGINE_FFMPEG)) engines.add(TileGridDialog.ENGINE_FFMPEG);
        if (d.supportsEngine(TextStyleData.ENGINE_OPENGL)) engines.add(TileGridDialog.ENGINE_OPENGL);
        return engines;
    }

    private static Image thumbnail(TextStyleData preset, String fontsDir) {
        TextPresetThumbnail.Pixels px = TextPresetThumbnail.render(preset, null, fontsDir, TileGridDialog.TILE_WIDTH, TileGridDialog.PICTURE_HEIGHT);
        WritableImage image = new WritableImage(px.width, px.height);
        image.getPixelWriter().setPixels(0, 0, px.width, px.height, PixelFormat.getIntArgbInstance(), px.argb, 0, px.width);
        return image;
    }

    // ---- generate ---------------------------------------------------------------------------------------

    private void requestCancel() {
        cancelRequested = true;
        cancel.setDisable(true);
        setStatus(I18n.t("Canceling\u2026"), false);
    }

    private void generate() {
        if (running) return;
        double[] r = currentRange();
        if (r[1] < 0) return;
        final double rangeStart = r[0], rangeEnd = r[1];
        final String code = languageCode();
        final String target = translateCode();                    // null = no translation
        final boolean bothLines = target != null && keepOriginal.isSelected();
        final boolean replaceOld = deleteOld.isSelected();
        final Timeline source = host.timeline();
        final Timeline mix = SELECTED.equals(range.getValue())
                ? CaptionAudio.onlyClips(source, identitySet(host.selectedClips()))
                : source;
        // The look is fixed NOW, so editing the clip while the job runs changes nothing.
        final Clip lookClip = styleClipRadio.isSelected() && selectedTextClip() != null ? new Clip(selectedTextClip()) : null;
        final TextStyleData lookPreset = chosenPreset;
        final VideoSettings settings = host.videoSettings();
        final ProjectData project = host.project();
        final Window owner = host.window();

        running = true;
        cancelRequested = false;
        jobId = null;
        generate.setDisable(true);
        cancel.setDisable(false);
        cancel.setVisible(true);
        cancel.setManaged(true);
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        progress.setVisible(true);
        progress.setManaged(true);
        transcript.clear();
        transcript.setVisible(true);
        transcript.setManaged(true);
        setStatus(I18n.t("Preparing the audio\u2026"), false);

        Thread worker = new Thread(() -> {
            File audio = null;
            List<SttClient.Segment> heard = new ArrayList<>();
            java.util.Map<Integer, String> translated = new java.util.LinkedHashMap<>();   // segment id -> its translation
            int translatedCount = 0;                                                           // how many items the server has sent (translationSince)
            SttClient.Job last = null;
            String failure = null;
            try {
                audio = CaptionAudio.extract(settings, mix, project, rangeStart, rangeEnd, null);
                if (cancelRequested) throw new CancellationFlow();

                ui(() -> setStatus(I18n.t("Sending the audio\u2026"), false));
                SttClient.Job job = stt.submit(audio, code, false, target);
                jobId = job.id;
                last = job;
                int errors = 0;
                boolean cancelSent = false;
                while (true) {
                    if (cancelRequested && !cancelSent) {
                        cancelSent = true;
                        try { stt.cancel(job.id); } catch (IOException ignored) { /* the final read below tells */ }
                    }
                    try {
                        job = stt.job(job.id, heard.size(), translatedCount);
                        errors = 0;
                    } catch (DriveError e) {
                        if ("not_found".equals(e.getCode()) || e.isUnauthorized()) throw e;
                        if (++errors >= 5) throw e;
                        Thread.sleep(2000);
                        continue;
                    } catch (IOException e) {
                        if (++errors >= 5) throw e;
                        Thread.sleep(2000);
                        continue;
                    }
                    last = job;
                    final List<SttClient.Segment> fresh = new ArrayList<>(job.segments);
                    heard.addAll(fresh);
                    if (job.translation != null) {
                        translatedCount += job.translation.items.size();
                        for (SttClient.TranslatedItem item : job.translation.items) translated.put(item.id, item.text);
                    }
                    final SttClient.Job shown = job;
                    ui(() -> showProgress(shown, fresh));
                    if (job.isOver()) break;
                    Thread.sleep(1500);
                }
            } catch (CancellationFlow e) {
                cancelRequested = true;
            } catch (CaptionAudio.NoAudioException e) {
                failure = I18n.t("There is no audio in that part of the timeline.");
            } catch (DriveError e) {
                final DriveError de = e;
                if (e instanceof SttClient.SttError && e.isQuotaLimit()) {
                    final SttClient.SttError q = (SttClient.SttError) e;
                    ui(() -> QuotaUi.blocked(owner, I18n.t("Compute quota"), quotaMessage(q)));
                    failure = I18n.t("Not enough compute quota for this.");
                } else if (de.isTosRequired()) {
                    // The popup was shown (and the call repeated if accepted): getting here means the user declined, or could not be asked.
                    failure = I18n.t("Accept the Terms of Service to use auto captions. Signing in again will ask you.");
                } else {
                    failure = DriveError.describe(de);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failure = I18n.t("Interrupted.");
            } catch (IOException e) {
                failure = DriveError.describe(e);
            } finally {
                if (audio != null) audio.delete();
            }
            finish(last, heard, translated, target, bothLines, failure, rangeStart, rangeEnd, lookClip, lookPreset, replaceOld);
        }, "captions-job");
        worker.setDaemon(true);
        worker.start();
    }

    /** Thrown inside the worker to leave through the normal ending when the user cancelled before the job existed. */
    private static final class CancellationFlow extends RuntimeException {
        CancellationFlow() { super(null, null, false, false); }
    }

    private static Set<Clip> identitySet(List<Clip> clips) {
        Set<Clip> set = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        set.addAll(clips);
        return set;
    }

    private static void ui(Runnable r) {
        Platform.runLater(r);
    }

    private void showProgress(SttClient.Job job, List<SttClient.Segment> fresh) {
        if ("queued".equals(job.status) || job.position > 0) {
            setStatus(String.format(I18n.t("Waiting in line (%d ahead)\u2026"), Math.max(0, job.position)), false);
            progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        } else if ("translating".equals(job.phase)) {
            setStatus(I18n.t("Translating\u2026"), false);
            progress.setProgress(Math.max(0.02, job.progress));
        } else {
            setStatus(I18n.t("Listening\u2026"), false);
            progress.setProgress(Math.max(0.02, job.progress));
        }
        for (SttClient.Segment s : fresh) {
            String line = s.text == null ? "" : s.text.trim();
            if (!line.isEmpty()) transcript.appendText(line + "\n");
        }
        if (job.translation != null) {
            for (SttClient.TranslatedItem item : job.translation.items) {
                String line = item.text == null ? "" : item.text.trim();
                if (!line.isEmpty()) transcript.appendText("\u2192 " + line + "\n");
            }
        }
    }

    private String quotaMessage(SttClient.SttError q) {
        if (!q.fitsOnAnotherDay) {
            return String.format(I18n.t("This needs about %s credits, more than the %s your plan allows in one day. Select a shorter part, or get more resources."),
                    QuotaUi.credits(q.neededCredits), QuotaUi.credits(q.dailyLimitCredits));
        }
        String when = q.resetsAt == null ? "" : " " + String.format(I18n.t("It refills %s."),
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(q.resetsAt));
        return String.format(I18n.t("This needs about %s credits and you have %s left today."),
                QuotaUi.credits(q.neededCredits), QuotaUi.credits(q.remainingCredits)) + when;
    }

    /** Worker thread, after the loop: turns what was heard into clips (on the FX thread) and puts the panel back. */
    private void finish(SttClient.Job last, List<SttClient.Segment> heard, java.util.Map<Integer, String> translated, String target,
                        boolean bothLines, String failure, double rangeStart, double rangeEnd,
                        Clip lookClip, TextStyleData lookPreset, boolean replaceOld) {
        final boolean canceled = cancelRequested;
        final boolean jobFailed = last != null && last.isFailed();
        final String jobError = last != null && last.errorMessage != null ? last.errorMessage : null;
        final double charged = last != null ? last.chargedCredits : 0;
        final String detected = last != null ? last.language : null;
        final List<SttClient.Segment> segments = new ArrayList<>(heard);
        final SttClient.Translation tr = last != null ? last.translation : null;
        final java.util.Map<Integer, String> translations = new java.util.LinkedHashMap<>(translated);
        ui(() -> {
            String message;
            boolean error = false;
            if (canceled) {
                message = I18n.t("Canceled. The part that was not processed is refunded.");
            } else if (failure != null) {
                message = failure;
                error = true;
            } else {
                // done, or failed half way: whatever was heard is kept
                // What each caption says: the original, or (when translating) the translation of the same segment, falling back to the
                // original wherever a segment has none. Both lists have the same times, so they plan into the same clips.
                boolean useTranslation = target != null && !translations.isEmpty();
                List<CaptionPlanner.Seg> originalSegs = new ArrayList<>();
                List<CaptionPlanner.Seg> segs = new ArrayList<>();
                for (SttClient.Segment s : segments) {
                    originalSegs.add(new CaptionPlanner.Seg(s.start, s.end, s.text));
                    String t = useTranslation ? translations.get(s.id) : null;
                    segs.add(new CaptionPlanner.Seg(s.start, s.end, t == null || t.trim().isEmpty() ? s.text : t));
                }
                int fps = host.videoSettings().frameRate > 0 ? host.videoSettings().frameRate : 30;
                List<CaptionPlanner.Spec> specs = CaptionPlanner.plan(segs, rangeStart, rangeEnd, fps, AppSettings.MIN_CLIP_DURATION);
                List<String> texts = null;                       // two-line captions: the original, then the translation
                if (useTranslation && bothLines) {
                    List<CaptionPlanner.Spec> originals = CaptionPlanner.plan(originalSegs, rangeStart, rangeEnd, fps, AppSettings.MIN_CLIP_DURATION);
                    boolean same = originals.size() == specs.size();
                    for (int i = 0; same && i < specs.size(); i++) same = originals.get(i).start == specs.get(i).start;
                    if (same) {
                        texts = new ArrayList<>();
                        for (int i = 0; i < specs.size(); i++) {
                            String a = originals.get(i).text, b = specs.get(i).text;
                            texts.add(a.equals(b) ? b : a + "\n" + b);
                        }
                    }
                }
                if (specs.isEmpty()) {
                    message = jobFailed && jobError != null ? jobError : I18n.t("No speech was found in that part.");
                    error = jobFailed;
                } else {
                    String group = GROUP_PREFIX + ClipGrouping.newId().substring(2);
                    List<Clip> clips = new ArrayList<>();
                    for (int i = 0; i < specs.size(); i++) {
                        CaptionPlanner.Spec spec = specs.get(i);
                        clips.add(makeClip(spec, texts == null ? spec.text : texts.get(i), group, lookClip, lookPreset));
                    }
                    host.placeCaptions(clips, replaceOld);
                    message = String.format(I18n.t("%d captions added"), clips.size())
                            + (detected != null && !detected.isEmpty() ? " \u2022 " + detected : "")
                            + (useTranslation ? " \u2192 " + target : "")
                            + (charged > 0 ? " \u2022 " + QuotaUi.credits(charged) + " " + I18n.t("credits") : "");
                    String translationNote = target == null ? null : translationNote(tr, useTranslation);
                    if (translationNote != null) message += "\n" + translationNote;
                    if (jobFailed) {
                        message += "\n" + I18n.t("The run stopped early, so these captions may be incomplete.");
                        error = true;
                    }
                }
            }
            running = false;
            cancel.setVisible(false);
            cancel.setManaged(false);
            progress.setVisible(false);
            progress.setManaged(false);
            transcript.setVisible(false);
            transcript.setManaged(false);
            setStatus(message, error);
            loadMe();
            refreshState();
        });
    }

    /** One line about the translation when it did not (fully) happen; null when all is well. The transcript is always kept. */
    private static String translationNote(SttClient.Translation tr, boolean translatedSome) {
        if (tr == null) return translatedSome ? null : I18n.t("The translation did not run, so the captions are in the original language.");
        if (tr.isSkipped()) {
            if ("same_language".equals(tr.skipReason)) return I18n.t("The speech is already in that language, so nothing was translated.");
            if ("unknown_source".equals(tr.skipReason)) return I18n.t("The spoken language could not be told, so nothing was translated. Choose the spoken language and try again.");
            return I18n.t("There was nothing to translate.");
        }
        if (tr.isFailed() && translatedSome) return I18n.t("The translation stopped early, so some captions are in the original language.");
        if (tr.isFailed() || !translatedSome) return I18n.t("The translation failed, so the captions are in the original language.");
        return null;
    }

    // ---- making the clips -------------------------------------------------------------------------------

    private Clip makeClip(CaptionPlanner.Spec spec, String text, String group, Clip lookClip, TextStyleData preset) {
        Clip c;
        if (lookClip != null) {
            // The selected text clip is the pattern: everything of it (look, place, animations) except time, words and grouping.
            c = new Clip(lookClip);
            c.startTime = spec.start;
            c.duration = spec.duration;
            c.originalDuration = spec.duration;
            c.startClipTrim = 0;
            c.endClipTrim = 0;
            c.endTransition = null;
            c.endTransitionEnabled = false;
            c.templateGroup = null;
            c.isLockedForTemplate = false;
        } else {
            c = new Clip("Caption", spec.start, spec.duration, 0, ClipType.TEXT, false, 1280, 720);
            c.fontSize = 48;
            c.textStyle = TextPresets.apply(TextPresets.defaultStyle(), preset);
            java.util.function.Predicate<String> installed = id -> com.vanvatcorporation.doubleclips.ClipAnimationLoader.get(id) != null;
            com.vanvatcorporation.doubleclips.data.editing.AnimationClip in = TextPresets.slotFor(c.inAnimation, c.textStyle.inAnimationId, installed);
            com.vanvatcorporation.doubleclips.data.editing.AnimationClip out = TextPresets.slotFor(c.outAnimation, c.textStyle.outAnimationId, installed);
            if (in != null) c.inAnimation = in;
            if (out != null) c.outAnimation = out;
            for (var chosen : chosenAnimations.entrySet()) {
                c.setTextAnimation(chosen.getKey(), new com.vanvatcorporation.doubleclips.data.editing.AnimationClip(chosen.getValue()));
            }
            VideoSettings vs = host.videoSettings();
            if (vs != null && vs.videoHeight > 0) c.videoProperties.valuePosY = CAPTION_OFFSET_Y * vs.videoHeight;
        }
        c.setClipName("Caption");
        c.textContent = text;
        c.groupId = group;
        return c;
    }
}
