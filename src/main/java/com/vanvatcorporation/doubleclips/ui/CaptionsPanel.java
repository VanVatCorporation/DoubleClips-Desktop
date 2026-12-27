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
import javafx.scene.control.TextArea;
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
    private static final String PREF_WORDS = "captions_words_per_clip";
    private static final String AUTO = "auto";
    /** The choices of "Words per caption"; 0 = as the speech service hears it, usually a sentence. */
    private static final Integer[] WORDS = {0, 1, 2, 3, 4, 5, 6, 8, 10, 12, 15};

    private final Host host;
    private final SttClient stt = DoubleClipsDrive.stt;
    private final Preferences prefs = Preferences.userNodeForPackage(CaptionsPanel.class);

    private final ComboBox<SttClient.Language> language = new ComboBox<>();
    private final ComboBox<SttClient.Language> translateTo = new ComboBox<>();
    private final ComboBox<Integer> words = new ComboBox<>();
    private final CheckBox keepOriginal = new CheckBox(I18n.t("Also show the original text (two lines)"));
    /** Whose sound is heard: nothing chosen = the whole timeline. */
    private final ClipPickRow audioPick;
    /** The text clip the captions copy (look, place, keyframes, animations): nothing chosen = the text style. */
    private final ClipPickRow lookPick;
    private javafx.scene.Node animations;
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

        words.setMaxWidth(Double.MAX_VALUE);
        words.getItems().setAll(WORDS);
        words.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(Integer n) {
                return n == null || n == 0 ? I18n.t("Automatic (by sentence)") : n == 1 ? I18n.t("1 word") : I18n.f("Up to %d words", n);
            }
            @Override public Integer fromString(String s) { return null; }
        });
        words.setValue(java.util.Arrays.asList(WORDS).contains(prefs.getInt(PREF_WORDS, 0)) ? prefs.getInt(PREF_WORDS, 0) : 0);
        words.setTooltip(new Tooltip(I18n.t("How much text one caption clip shows. A number listens for the time of every word, which costs a little more.")));
        words.valueProperty().addListener((o, a, b) -> {
            if (b != null) prefs.putInt(PREF_WORDS, b);
            refreshState();
        });

        audioPick = new ClipPickRow("Use selected clips", "No clips chosen: the whole timeline is used.", host::timeline,
                this::selectedAudioClips, c -> c.getClipName() + " \u00B7 " + clock(c.startTime), this::refreshState);
        lookPick = new ClipPickRow("Use selected text", "No text clip chosen: the text style above is used.", host::timeline,
                this::selectedTextClip, CaptionsPanel::textTitle, this::refreshState);
        animations = animationPane();
        presetButton.setMaxWidth(Double.MAX_VALUE);
        presetButton.getStyleClass().add("tool-button");
        presetButton.setOnAction(e -> browsePresets());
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
                labelled(I18n.t("Words per caption"), words),
                labelled(I18n.t("Clips to caption"), audioPick),
                new VBox(6, label(I18n.t("Caption style")), presetButton, animations, label(I18n.t("Or copy a text clip with its keyframes")), lookPick),
                deleteOld, runBox, bottom);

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
        List<Clip> chosen = audioPick.picks();
        if (!chosen.isEmpty()) return CaptionAudio.rangeOf(chosen);
        float end = host.timeline().duration;
        return end > 0 ? new double[]{0, end} : new double[]{-1, -1};
    }

    private List<Clip> selectedAudioClips() {
        List<Clip> list = new ArrayList<>();
        for (Clip c : host.selectedClips()) if (c.type == ClipType.AUDIO || (c.type == ClipType.VIDEO && c.isClipHasAudio())) list.add(c);
        return list;
    }

    /** The text clip to copy: the one being edited, else the first one selected. One or none. */
    private List<Clip> selectedTextClip() {
        Clip c = host.primaryClip();
        if (c != null && c.type == ClipType.TEXT) return List.of(c);
        for (Clip other : host.selectedClips()) if (other.type == ClipType.TEXT) return List.of(other);
        return List.of();
    }

    private static String textTitle(Clip text) {
        String shown = text.textContent == null ? "" : text.textContent.replace('\n', ' ').trim();
        return (shown.isEmpty() ? text.getClipName() : shown) + " \u00B7 " + clock(text.startTime);
    }

    private static String clock(float seconds) { return String.format(java.util.Locale.ROOT, "%d:%04.1f", (int) (seconds / 60), seconds % 60); }

    private String languageCode() {
        SttClient.Language l = language.getValue();
        return l == null || AUTO.equals(l.code) ? null : l.code;
    }

    /** 0 = automatic. */
    private int wordsPerClip() { return words.getValue() == null ? 0 : words.getValue(); }

    /** The language the captions are translated to (an ISO code), or null for no translation. */
    private String translateCode() {
        SttClient.Language l = translateTo.getValue();
        return l == null || l.code == null || l.code.isEmpty() ? null : l.code;
    }

    /** How the captions come, go and move meanwhile: used with a text style (a copied clip brings its own). */
    private javafx.scene.Node animationPane() {
        TextAnimationRows[] rows = new TextAnimationRows[1];
        rows[0] = new TextAnimationRows(host.tilePreviews(), chosenAnimations::get, (d, next) -> {
            if (next == null) chosenAnimations.remove(d); else chosenAnimations.put(d, next);
            rows[0].refresh();
        });
        javafx.scene.control.TitledPane pane = new javafx.scene.control.TitledPane(I18n.t("Text animations"), rows[0]);
        pane.setExpanded(false);
        return pane;
    }

    private void updatePresetButton() {
        presetButton.setText(I18n.t("Text style") + ": " + TextPresets.labelOf(chosenPreset) + "   \u25B8");
    }

    /** Re-reads what the panel shows from the editor: the selection, the range, the price, whether Generate can be pressed. */
    private void refreshState() {
        audioPick.refresh();
        lookPick.refresh();
        boolean copying = !lookPick.picks().isEmpty();          // the copied clip brings its own style and animations
        presetButton.setDisable(copying);
        animations.setDisable(copying);
        boolean translating = translateCode() != null;
        keepOriginal.setVisible(translating);
        keepOriginal.setManaged(translating);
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
        else if (r[1] < 0) problem = I18n.t("The timeline is empty.");
        else if (m != null && m.maxAudioSeconds > 0 && r[1] - r[0] > m.maxAudioSeconds)
            problem = String.format(I18n.t("That part is longer than the %d minutes one run can take. Select fewer clips."), m.maxAudioSeconds / 60);
        if (m != null && r[1] >= 0) {
            estimate = SttPricing.estimate(r[1] - r[0], m.creditsPerAudioMinute, m.minBilledSeconds, m.autoDetectSurchargeCredits,
                    m.wordTimestampsMultiplier, languageCode() == null, wordsPerClip() > 0 && !translating, m.translateCreditsPerAudioMinute, translating);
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
        sections.add(new TileGridDialog.Section(I18n.t("Styles"), builtInTiles));
        if (!myTiles.isEmpty()) sections.add(new TileGridDialog.Section(I18n.t("My styles"), myTiles));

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

    /** What one run listens to and makes. */
    public static final class Job {
        /** Spoken language and the one to translate to (codes); null = detect it / don't translate. */
        public String language, translateTo;
        public boolean bothLines, replaceOld;
        /** 0 = by sentence. */
        public int wordsPerClip;
        /** Empty = the whole timeline. */
        public final List<Clip> sound = new ArrayList<>();
        /** A text clip the captions look like; null = the text style chosen in the panel. */
        public Clip look;
    }

    /** Hears how a run ended (FX thread): "done", "cancelled" or "failed", what the panel says about it, the captions, the credits spent. */
    public interface Ended { void ended(String outcome, String message, List<Clip> captions, double charged); }

    private Ended onEnded;

    public SttClient client() { return stt; }
    public boolean isRunning() { return running; }
    public String runStatus() { return status.getText() + (progress.getProgress() > 0 ? " " + Math.round(progress.getProgress() * 100) + "%" : ""); }
    public void cancelRun() { if (running) requestCancel(); }

    /** {start, end} of what the job listens to; {-1, -1} = nothing. */
    public double[] rangeOf(Job job) {
        if (!job.sound.isEmpty()) return CaptionAudio.rangeOf(job.sound);
        float end = host.timeline().duration;
        return end > 0 ? new double[]{0, end} : new double[]{-1, -1};
    }

    /** What the job costs, about, in credits. */
    public static double estimate(Job job, double seconds, SttClient.Me m) {
        return SttPricing.estimate(seconds, m.creditsPerAudioMinute, m.minBilledSeconds, m.autoDetectSurchargeCredits, m.wordTimestampsMultiplier,
                job.language == null, job.wordsPerClip > 0 && job.translateTo == null, m.translateCreditsPerAudioMinute, job.translateTo != null);
    }

    private void generate() {
        Job job = new Job();
        job.language = languageCode();
        job.translateTo = translateCode();
        job.wordsPerClip = wordsPerClip();
        job.bothLines = job.translateTo != null && keepOriginal.isSelected();
        job.replaceOld = deleteOld.isSelected();
        job.sound.addAll(audioPick.picks());
        job.look = lookPick.picks().isEmpty() ? null : lookPick.picks().get(0);
        run(job, null);
    }

    /** Starts a run: the panel shows it, the user can cancel it there. {@code ended} may be null. */
    public void run(Job wanted, Ended ended) {
        if (running) return;
        double[] r = rangeOf(wanted);
        if (r[1] < 0) return;
        onEnded = ended;
        final double rangeStart = r[0], rangeEnd = r[1];
        final String code = wanted.language;
        final String target = wanted.translateTo;                    // null = no translation
        final int perClip = wanted.wordsPerClip;
        final boolean bothLines = wanted.bothLines;
        final boolean replaceOld = wanted.replaceOld;
        final Timeline source = host.timeline();
        final List<Clip> chosen = wanted.sound;
        final Timeline mix = chosen.isEmpty() ? source : CaptionAudio.onlyClips(source, identitySet(chosen));
        // The look is fixed NOW, so editing the clip while the wanted runs changes nothing.
        final Clip lookClip = wanted.look == null ? null : new Clip(wanted.look);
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
                audio = CaptionAudio.extract(settings, mix, project, rangeStart, rangeEnd, null, () -> cancelRequested);
                if (cancelRequested) throw new CancellationFlow();

                ui(() -> setStatus(I18n.t("Sending the audio\u2026"), false));
                SttClient.Job job = stt.submit(audio, code, perClip > 0 && target == null, target);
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
            finish(last, heard, translated, target, bothLines, perClip, failure, rangeStart, rangeEnd, lookClip, lookPreset, replaceOld);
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
                        boolean bothLines, int perClip, String failure, double rangeStart, double rangeEnd,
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
            List<Clip> made = new ArrayList<>();
            if (canceled) {
                message = I18n.t("Canceled. The part that was not processed is refunded.");
            } else if (failure != null) {
                message = failure;
                error = true;
            } else {
                // done, or failed half way: whatever was heard is kept
                // What each caption says: the original, or (when translating) the translation of the same segment, falling back to the
                // original wherever a segment has none; with both lines, the original above it. Then cut to the words per caption: at the
                // times the words were said when they are known (they are only for the original).
                boolean useTranslation = target != null && !translations.isEmpty();
                List<CaptionPlanner.Seg> segs = new ArrayList<>();
                for (SttClient.Segment sg : segments) {
                    String t = useTranslation ? translations.get(sg.id) : null;
                    boolean translatedHere = t != null && !t.trim().isEmpty();
                    List<CaptionPlanner.Seg> said = null;
                    if (!translatedHere && sg.words != null) {
                        said = new ArrayList<>();
                        for (SttClient.Word w : sg.words) said.add(new CaptionPlanner.Seg(w.start, w.end, w.text));
                    }
                    segs.addAll(CaptionPlanner.split(new CaptionPlanner.Seg(sg.start, sg.end, translatedHere ? t : sg.text,
                            translatedHere && bothLines ? sg.text : null), said, perClip));
                }
                int fps = host.videoSettings().frameRate > 0 ? host.videoSettings().frameRate : 30;
                List<CaptionPlanner.Spec> specs = CaptionPlanner.plan(segs, rangeStart, rangeEnd, fps, AppSettings.MIN_CLIP_DURATION);
                if (specs.isEmpty()) {
                    message = jobFailed && jobError != null ? jobError : I18n.t("No speech was found in that part.");
                    error = jobFailed;
                } else {
                    String group = GROUP_PREFIX + ClipGrouping.newId().substring(2);
                    List<Clip> clips = new ArrayList<>();
                    for (int i = 0; i < specs.size(); i++) {
                        CaptionPlanner.Spec spec = specs.get(i);
                        clips.add(makeClip(spec, spec.text, group, lookClip, lookPreset));
                    }
                    host.placeCaptions(clips, replaceOld);
                    made.addAll(clips);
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
            Ended told = onEnded;
            onEnded = null;
            if (told != null) told.ended(canceled ? "cancelled" : error && made.isEmpty() ? "failed" : "done", message, made, charged);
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
            // The chosen text clip is the pattern: everything of it (look, place, animations) except time, words and grouping.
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
