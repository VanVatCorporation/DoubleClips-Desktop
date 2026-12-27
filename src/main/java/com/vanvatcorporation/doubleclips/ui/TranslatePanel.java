package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ClipGrouping;
import com.vanvatcorporation.doubleclips.TranslatePlan;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.drive.SttClient;
import com.vanvatcorporation.doubleclips.drive.TranslateClient;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.QuotaUi;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.prefs.Preferences;

/**
 * The Translate tab of the media panel: translates the text of text clips, whatever made them (captions, titles, anything typed).
 * Which clips: the selected text clips and every text clip in the same group as one of them (the captions of one run are one
 * group), or all the text on the timeline. The result either replaces the text in place or is added as copies on new tracks;
 * both are one undo step. The price is a compute estimate against the daily quota, settled by the server afterwards.
 */
public final class TranslatePanel extends VBox {

    /** What the panel needs from the editor. */
    public interface Host {
        Timeline timeline();
        /** The selected clips, whatever their track. */
        List<Clip> selectedClips();
        Window window();
        /** FX thread. Sets the text of these clips as one undo step. */
        void replaceTexts(Map<Clip, String> newText);
        /** FX thread. Adds the copies (each is the translated twin of its original, same time) on new tracks, as one undo step. */
        void addTranslatedCopies(Map<Clip, Clip> copies);
    }

    /** Copies made here share a group id with this prefix (captions use "cap-", so "Delete current captions" leaves them alone). */
    public static final String GROUP_PREFIX = "tr-";
    private static final String PREF_SOURCE = "translate_source";
    private static final String PREF_TARGET = "translate_target";
    private static final String SELECTED = "Selected text and its group", ALL = "All text on the timeline";

    private final Host host;
    private final TranslateClient client = DoubleClipsDrive.translate;
    private final Preferences prefs = Preferences.userNodeForPackage(TranslatePanel.class);

    private final ComboBox<String> scope = new ComboBox<>();
    private final ComboBox<SttClient.Language> source = new ComboBox<>();
    private final ComboBox<SttClient.Language> target = new ComboBox<>();
    private final RadioButton replaceRadio = new RadioButton(I18n.t("Replace the text"));
    private final RadioButton copyRadio = new RadioButton(I18n.t("Keep the original, add the translation on a new track"));
    private final Label found = new Label();
    private final Label status = new Label();
    private final ProgressBar progress = new ProgressBar(0);
    private final Button cancel = new Button(I18n.t("Cancel"));
    private final ProgressBar quotaBar = new ProgressBar(0);
    private final Label quotaText = new Label("");
    private final Label cost = new Label("");
    private final Button translate = new Button(I18n.t("Translate"));

    private volatile TranslateClient.Me me;
    private volatile boolean running;
    private volatile boolean cancelRequested;
    private boolean loadingLanguages;
    private boolean languagesReady;
    private boolean statusIsHint;
    private javafx.animation.Timeline pulse;

    public TranslatePanel(Host host) {
        super(10);
        this.host = host;
        setPadding(new Insets(12));

        Label heading = new Label(I18n.t("Translate text"));
        heading.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");

        scope.getItems().addAll(SELECTED, ALL);
        scope.getSelectionModel().select(SELECTED);
        scope.setMaxWidth(Double.MAX_VALUE);
        scope.setCellFactory(v -> scopeCell());
        scope.setButtonCell(scopeCell());
        scope.valueProperty().addListener((o, a, b) -> refreshState());

        source.setMaxWidth(Double.MAX_VALUE);
        target.setMaxWidth(Double.MAX_VALUE);

        ToggleGroup mode = new ToggleGroup();
        replaceRadio.setToggleGroup(mode);
        copyRadio.setToggleGroup(mode);
        replaceRadio.setSelected(true);
        copyRadio.setWrapText(true);

        found.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
        found.setWrapText(true);
        status.setWrapText(true);
        status.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setVisible(false);
        progress.setManaged(false);
        cancel.setVisible(false);
        cancel.setManaged(false);
        cancel.setOnAction(e -> { cancelRequested = true; cancel.setDisable(true); setStatus(I18n.t("Canceling…"), false); });
        VBox runBox = new VBox(6, status, new HBox(8, progress, cancel));
        HBox.setHgrow(progress, Priority.ALWAYS);

        quotaBar.setPrefWidth(90);
        quotaBar.setMinWidth(60);
        Label help = new Label("?");
        help.setAlignment(Pos.CENTER);
        help.setMinSize(18, 18);
        help.setMaxSize(18, 18);
        help.setStyle("-fx-border-color: -color-fg-muted; -fx-border-radius: 9; -fx-background-radius: 9; -fx-font-size: 11px;"
                + " -fx-text-fill: -color-fg-muted; -fx-cursor: hand;");
        Tooltip helpTip = new Tooltip(I18n.t("Computing quota: translation spends compute credits from your daily allowance, shared with the other Van Vat services. The price shown is an estimate; the real amount is settled afterwards. Click to open account.vanvatcorp.com for the details and to get more."));
        helpTip.setWrapText(true);
        helpTip.setMaxWidth(280);
        helpTip.setShowDelay(javafx.util.Duration.millis(80));
        helpTip.setShowDuration(javafx.util.Duration.seconds(30));
        Tooltip.install(help, helpTip);
        help.setOnMouseClicked(e -> QuotaUi.openPlans());
        quotaText.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");
        cost.setStyle("-fx-font-size: 11px;");
        translate.getStyleClass().add("accent");
        translate.setOnAction(e -> start());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        VBox quotaBox = new VBox(2, new HBox(6, quotaBar, help), new HBox(6, quotaText, cost));
        HBox bottom = new HBox(10, quotaBox, spacer, translate);
        bottom.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(heading,
                labelled(I18n.t("Which text"), scope), found,
                labelled(I18n.t("From (the language of the text)"), source),
                labelled(I18n.t("Translate to"), target),
                new VBox(4, label(I18n.t("Result")), replaceRadio, copyRadio),
                runBox, bottom);

        sceneProperty().addListener((o, was, now) -> { if (now == null) stopPulse(); else startPulse(); });
        com.vanvatcorporation.doubleclips.auth.AuthRepository.getInstance().userProperty()
                .addListener(new javafx.beans.value.WeakChangeListener<>(accountListener));
        refreshState();
    }

    private final javafx.beans.value.ChangeListener<com.vanvatcorporation.doubleclips.auth.User> accountListener =
            (obs, oldUser, newUser) -> {
                me = null;
                languagesReady = false;
                refreshState();
                if (pulse != null) { loadMe(); loadLanguages(); }
            };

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

    private javafx.scene.control.ListCell<String> scopeCell() {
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

    // ---- what will be translated -------------------------------------------------------------------------

    /** The text clips to translate now, in timeline order. */
    private List<Clip> targets() {
        List<Clip> all = host.timeline().getAllClips();
        Set<Clip> picked = Collections.newSetFromMap(new IdentityHashMap<>());
        if (ALL.equals(scope.getValue())) {
            for (Clip c : all) if (isText(c)) picked.add(c);
        } else {
            Set<String> groups = new LinkedHashSet<>();
            for (Clip c : host.selectedClips()) {
                if (!isText(c)) continue;
                picked.add(c);
                if (c.groupId != null && !c.groupId.isEmpty()) groups.add(c.groupId);
            }
            if (!groups.isEmpty()) for (Clip c : all) if (isText(c) && groups.contains(c.groupId)) picked.add(c);
        }
        List<Clip> list = new ArrayList<>(picked);
        list.sort((x, y) -> x.trackIndex != y.trackIndex ? Integer.compare(x.trackIndex, y.trackIndex) : Float.compare(x.startTime, y.startTime));
        return list;
    }

    public static boolean isText(Clip c) {
        return c != null && c.type == ClipType.TEXT && c.textContent != null && !c.textContent.trim().isEmpty();
    }

    private String code(ComboBox<SttClient.Language> box) {
        SttClient.Language l = box.getValue();
        return l == null ? null : l.code;
    }

    private TranslatePlan plan(List<Clip> clips) { return plan(clips, me); }

    public static TranslatePlan plan(List<Clip> clips, TranslateClient.Me m) {
        List<String> texts = new ArrayList<>();
        for (Clip c : clips) texts.add(c.textContent);
        return TranslatePlan.of(texts, m == null ? 20 : m.maxItems, m == null ? 500 : m.maxCharsPerItem, m == null ? 1500 : m.maxCharsPerRequest);
    }

    /** Re-reads what the panel shows from the editor: the selection, the price, whether Translate can be pressed. */
    private void refreshState() {
        boolean signedIn = client.hasSession();
        if (!signedIn) me = null;
        TranslateClient.Me m = me;
        List<Clip> clips = targets();
        TranslatePlan plan = plan(clips);

        found.setText(clips.isEmpty() ? "" : String.format(I18n.t("%d text clips, %d different texts"), clips.size(), plan.texts.size()));
        if (m != null) {
            quotaBar.setProgress(m.creditsLimit > 0 ? Math.min(1, m.creditsUsed / m.creditsLimit) : 0);
            QuotaUi.applyTone(quotaBar, m.creditsUsed, m.creditsLimit);
            quotaText.setText(QuotaUi.credits(m.remaining()) + " " + I18n.t("credits left"));
        } else {
            quotaBar.setProgress(0);
            quotaText.setText(signedIn ? I18n.t("Checking quota…") : "");
        }

        String problem = null;
        String from = code(source), to = code(target);
        if (!signedIn) problem = I18n.t("Sign in from the Profile tab to translate text.");
        else if (m != null && !m.ready) problem = I18n.t("Translation is offline right now. Try again in a little while.");
        else if (clips.isEmpty()) problem = SELECTED.equals(scope.getValue())
                ? I18n.t("Select the text clips to translate on the timeline.") : I18n.t("There is no text on the timeline.");
        else if (plan.texts.isEmpty()) problem = String.format(I18n.t("None of that text can be translated (each text can have at most %d characters)."), m == null ? 500 : m.maxCharsPerItem);
        else if (from != null && from.equals(to)) problem = I18n.t("Choose two different languages.");
        if (m != null && !plan.texts.isEmpty()) {
            double estimate = m.estimate(plan.chars);
            boolean over = estimate > m.remaining();
            cost.setText("≈ " + QuotaUi.credits(Math.ceil(estimate * 10) / 10.0) + " " + I18n.t("credits"));
            cost.setStyle("-fx-font-size: 11px;" + (over ? " -fx-text-fill: #e5534b;" : ""));
        } else {
            cost.setText("");
        }

        if (!running) {
            translate.setDisable(problem != null || m == null || !languagesReady || from == null || to == null);
            if (statusIsHint || status.getText().isEmpty()) {
                status.setText(problem == null ? "" : problem);
                status.setStyle("-fx-font-size: 11px; -fx-text-fill: -color-fg-muted;");
                statusIsHint = problem != null;
            }
        }
    }

    private void setStatus(String text, boolean error) {
        statusIsHint = false;
        status.setText(text);
        status.setStyle("-fx-font-size: 11px; -fx-text-fill: " + (error ? "#e5534b" : "-color-fg-muted") + ";");
    }

    // ---- loading ----------------------------------------------------------------------------------------

    private void loadMe() {
        if (!client.hasSession()) { me = null; return; }
        Thread t = new Thread(() -> {
            try {
                TranslateClient.Me m = client.me();
                Platform.runLater(() -> { me = m; refreshState(); });
            } catch (IOException e) {
                Platform.runLater(() -> { if (!running) setStatus(DriveError.describe(e), true); });
            }
        }, "translate-me");
        t.setDaemon(true);
        t.start();
    }

    private void loadLanguages() {
        if (loadingLanguages || languagesReady || !client.hasSession()) return;
        loadingLanguages = true;
        Thread t = new Thread(() -> {
            try {
                List<SttClient.Language> all = new ArrayList<>(client.languages());
                final java.text.Collator collator = java.text.Collator.getInstance();
                all.sort((a, b) -> collator.compare(a.name == null ? "" : a.name, b.name == null ? "" : b.name));
                Platform.runLater(() -> {
                    loadingLanguages = false;
                    if (!client.hasSession()) return;
                    String savedFrom = prefs.get(PREF_SOURCE, "en");
                    String savedTo = prefs.get(PREF_TARGET, "vi".equals(I18n.currentCode()) ? "en" : "vi");
                    source.getItems().setAll(all);
                    target.getItems().setAll(all);
                    source.getSelectionModel().select(find(all, savedFrom));
                    target.getSelectionModel().select(find(all, savedTo));
                    languagesReady = true;
                    source.valueProperty().addListener((o, a, b) -> { if (b != null) prefs.put(PREF_SOURCE, b.code); refreshState(); });
                    target.valueProperty().addListener((o, a, b) -> { if (b != null) prefs.put(PREF_TARGET, b.code); refreshState(); });
                    refreshState();
                });
            } catch (IOException e) {
                Platform.runLater(() -> loadingLanguages = false);
            }
        }, "translate-languages");
        t.setDaemon(true);
        t.start();
    }

    private static SttClient.Language find(List<SttClient.Language> all, String code) {
        for (SttClient.Language l : all) if (l.code.equals(code)) return l;
        return all.isEmpty() ? null : all.get(0);
    }

    // ---- translate --------------------------------------------------------------------------------------

    private void start() {
        if (running) return;
        run(targets(), plan(targets()), code(source), code(target), copyRadio.isSelected(), null);
    }

    /** Hears how a run ended (FX thread): "done", "cancelled" or "failed", what the panel says about it, the clips with the translation, the credits spent. */
    public interface Ended { void ended(String outcome, String message, List<Clip> clips, double charged); }

    private Ended onEnded;

    public TranslateClient client() { return client; }
    public boolean isRunning() { return running; }
    public String runStatus() { return status.getText() + (progress.getProgress() > 0 ? " " + Math.round(progress.getProgress() * 100) + "%" : ""); }
    public void cancelRun() { if (running) cancel.fire(); }

    /** Starts a run: the panel shows it, the user can cancel it there. {@code ended} may be null. */
    public void run(List<Clip> clips, TranslatePlan plan, String from, String to, boolean copies, Ended ended) {
        if (running || plan.texts.isEmpty() || from == null || to == null || from.equals(to)) return;
        onEnded = ended;
        final Window owner = host.window();

        running = true;
        cancelRequested = false;
        translate.setDisable(true);
        cancel.setDisable(false);
        cancel.setVisible(true);
        cancel.setManaged(true);
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        progress.setVisible(true);
        progress.setManaged(true);
        setStatus(I18n.t("Translating…"), false);

        Thread worker = new Thread(() -> {
            final Map<String, String> done = new LinkedHashMap<>();      // original text -> translation
            double charged = 0;
            String failure = null;
            int finished = 0;
            try {
                for (List<Integer> batch : plan.batches) {
                    if (cancelRequested) break;
                    List<String> texts = new ArrayList<>();
                    for (int i : batch) texts.add(plan.texts.get(i));
                    TranslateClient.Result r = client.translate(from, to, texts);
                    charged += r.chargedCredits;
                    for (int k = 0; k < texts.size(); k++) done.put(texts.get(k), r.items.get(k));
                    finished++;
                    final double p = finished / (double) plan.batches.size();
                    Platform.runLater(() -> progress.setProgress(Math.max(0.02, p)));
                }
            } catch (SttClient.SttError e) {
                if (e.isQuotaLimit()) {
                    final SttClient.SttError q = e;
                    Platform.runLater(() -> QuotaUi.blocked(owner, I18n.t("Compute quota"), quotaMessage(q)));
                    failure = I18n.t("Not enough compute quota for this.");
                } else if (e.isTosRequired()) {
                    failure = I18n.t("Accept the Terms of Service to translate text. Signing in again will ask you.");
                } else {
                    failure = DriveError.describe(e);
                }
            } catch (IOException e) {
                failure = DriveError.describe(e);
            }
            finish(clips, plan, done, charged, failure, copies);
        }, "translate-job");
        worker.setDaemon(true);
        worker.start();
    }

    private String quotaMessage(SttClient.SttError q) {
        if (!q.fitsOnAnotherDay) {
            return String.format(I18n.t("This needs about %s credits, more than the %s your plan allows in one day. Select less text, or get more resources."),
                    QuotaUi.credits(q.neededCredits), QuotaUi.credits(q.dailyLimitCredits));
        }
        String when = q.resetsAt == null ? "" : " " + String.format(I18n.t("It refills %s."),
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(q.resetsAt));
        return String.format(I18n.t("This needs about %s credits and you have %s left today."),
                QuotaUi.credits(q.neededCredits), QuotaUi.credits(q.remainingCredits)) + when;
    }

    /** Worker thread, at the end: applies whatever was translated (even when the run stopped early) on the FX thread. */
    private void finish(List<Clip> clips, TranslatePlan plan, Map<String, String> done, double charged, String failure, boolean copies) {
        final boolean canceled = cancelRequested;
        Platform.runLater(() -> {
            Map<Clip, String> newText = new LinkedHashMap<>();
            for (Clip c : clips) {
                String t = done.get(c.textContent == null ? "" : c.textContent.trim());
                if (t != null && !t.trim().isEmpty()) newText.put(c, t.trim());
            }
            String message;
            boolean error = failure != null;
            List<Clip> made = new ArrayList<>();
            if (newText.isEmpty()) {
                message = failure != null ? failure : I18n.t("Canceled.");
            } else {
                if (copies) {
                    Map<Clip, Clip> twins = new LinkedHashMap<>();
                    String group = GROUP_PREFIX + ClipGrouping.newId().substring(2);
                    for (Map.Entry<Clip, String> e : newText.entrySet()) {
                        Clip twin = new Clip(e.getKey());
                        twin.textContent = e.getValue();
                        twin.groupId = group;
                        twins.put(e.getKey(), twin);
                    }
                    host.addTranslatedCopies(twins);
                    made.addAll(twins.values());
                } else {
                    host.replaceTexts(newText);
                    made.addAll(newText.keySet());
                }
                message = String.format(I18n.t("%d text clips translated"), newText.size())
                        + (charged > 0 ? " • " + QuotaUi.credits(charged) + " " + I18n.t("credits") : "");
                if (failure != null) message += "\n" + failure + " " + I18n.t("The rest was not translated.");
                else if (canceled) message += "\n" + I18n.t("Canceled before the end: the rest was not translated.");
                if (plan.tooLong > 0) message += "\n" + String.format(I18n.t("%d texts were too long to translate and were left as they are."), plan.tooLong);
            }
            running = false;
            cancel.setVisible(false);
            cancel.setManaged(false);
            progress.setVisible(false);
            progress.setManaged(false);
            setStatus(message, error);
            loadMe();
            refreshState();
            Ended told = onEnded;
            onEnded = null;
            if (told != null) told.ended(!made.isEmpty() ? "done" : canceled ? "cancelled" : "failed", message, made, charged);
        });
    }
}
