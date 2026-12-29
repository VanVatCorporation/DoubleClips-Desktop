package com.vanvatcorporation.doubleclips.ui.overlays;

import com.vanvatcorporation.doubleclips.auth.TemplateRepository;
import com.vanvatcorporation.doubleclips.data.TemplateData;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The Comments tab of the template preview, on the real server: newest first and paged ("Load more"), replies grouped
 * under their top-level comment (a reply to a reply stays under the same one), like, reply, delete (your own; its
 * replies go too) and an input. When the author turned comments off the list is still readable and the input says so.
 * Posting is text only for now; attachments other clients posted show as links.
 *
 * Everything runs on the JavaFX thread (TemplateRepository calls back there).
 */
public final class TemplateCommentsPane extends VBox {

    private final TemplateData data;
    private final TemplateRepository repo = TemplateRepository.getInstance();
    private final List<TemplateRepository.Comment> loaded = new ArrayList<>();
    private final VBox listBox = new VBox(14);
    private final VBox inputBox = new VBox(6);
    private final Label status = new Label();
    private final Button moreBtn = new Button(I18n.t("Load more"));
    private final Label replyingTo = new Label();
    private final Button cancelReply = new Button("✕");
    private final TextArea input = new TextArea();
    private final Button sendBtn = new Button(I18n.t("Post"));
    private final Button attachBtn = new Button("\uD83D\uDCCE");
    private final Label attachedLabel = new Label();
    private final List<java.io.File> attachments = new ArrayList<>();
    private TemplateRepository.Comment replyTarget;
    private boolean commentsEnabled;
    private boolean loading, hasMore = true, posting, firstDone;
    private int nextPage = 1;
    private int session;

    public TemplateCommentsPane(TemplateData data) {
        super(10);
        this.data = data;
        this.commentsEnabled = data.isCommentsEnabled();
        setPadding(new Insets(16, 4, 10, 4));

        status.setWrapText(true);
        status.setStyle("-fx-text-fill: -color-fg-muted;");
        moreBtn.getStyleClass().add("button-transparent");
        moreBtn.setOnAction(e -> loadMore());

        replyingTo.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        cancelReply.getStyleClass().add("button-transparent");
        cancelReply.setOnAction(e -> setReply(null));
        input.setPromptText(I18n.t("Add a comment..."));
        input.setWrapText(true);
        input.setPrefRowCount(2);
        input.textProperty().addListener((o, was, now) -> {
            if (now != null && now.length() > TemplateRepository.COMMENT_MAX_CHARS) input.setText(now.substring(0, TemplateRepository.COMMENT_MAX_CHARS));
            updateSend();
        });
        sendBtn.getStyleClass().add("button-primary");
        sendBtn.setDisable(true);
        attachBtn.getStyleClass().add("button-transparent");
        attachBtn.setTooltip(new javafx.scene.control.Tooltip(I18n.t("Attach files")));
        attachBtn.setOnAction(e -> pickFiles());
        for (Button b : new Button[]{attachBtn, sendBtn}) b.setMinWidth(USE_PREF_SIZE);      // the text field gives way, not their words
        attachedLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px; -fx-cursor: hand;");
        attachedLabel.setOnMouseClicked(e -> { attachments.clear(); refreshAttachments(); });
        sendBtn.setOnAction(e -> post());

        getChildren().addAll(inputBox, status, listBox, moreBtn);
        rebuildInput();
        reload();
    }

    // ---- input ----

    private void setReply(TemplateRepository.Comment target) {
        replyTarget = target;
        rebuildInput();
        if (target != null) input.requestFocus();
    }

    private void rebuildInput() {
        inputBox.getChildren().clear();
        if (!commentsEnabled) {
            Label off = new Label(I18n.t("Comments are turned off"));
            off.setStyle("-fx-text-fill: -color-fg-muted;");
            inputBox.getChildren().add(off);
            return;
        }
        if (!repo.isLoggedIn()) {
            Label login = new Label(I18n.t("Log in to comment"));
            login.setStyle("-fx-text-fill: -color-fg-muted;");
            inputBox.getChildren().add(login);
            return;
        }
        if (replyTarget != null) {
            replyingTo.setText(String.format(I18n.t("Replying to @%s"), replyTarget.username));
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            HBox bar = new HBox(6, replyingTo, spacer, cancelReply);
            bar.setAlignment(Pos.CENTER_LEFT);
            inputBox.getChildren().add(bar);
        }
        inputBox.getChildren().add(attachedLabel);
        refreshAttachments();
        HBox row = new HBox(8, input, attachBtn, sendBtn);
        row.setAlignment(Pos.BOTTOM_LEFT);
        HBox.setHgrow(input, Priority.ALWAYS);
        inputBox.getChildren().add(row);
    }

    private void updateSend() {
        boolean empty = (input.getText() == null || input.getText().trim().isEmpty()) && attachments.isEmpty();
        sendBtn.setDisable(posting || empty);
    }

    private void refreshAttachments() {
        attachedLabel.setText(attachments.isEmpty() ? "" : String.format(I18n.t("%d file(s) attached - click to remove"), attachments.size()));
        attachedLabel.setVisible(!attachments.isEmpty());
        attachedLabel.setManaged(!attachments.isEmpty());
        updateSend();
    }

    private void pickFiles() {
        if (attachments.size() >= TemplateRepository.COMMENT_MAX_FILES) {
            toast(String.format(I18n.t("You can attach up to %d files"), TemplateRepository.COMMENT_MAX_FILES));
            return;
        }
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle(I18n.t("Attach files"));
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(I18n.t("Images, videos and audio"),
                "*.jpg", "*.jpeg", "*.png", "*.gif", "*.webp", "*.mp4", "*.webm", "*.mov", "*.mp3", "*.wav", "*.ogg"));
        List<java.io.File> picked = chooser.showOpenMultipleDialog(getScene() == null ? null : getScene().getWindow());
        if (picked == null) return;
        for (java.io.File f : picked) {
            if (attachments.size() >= TemplateRepository.COMMENT_MAX_FILES) { toast(String.format(I18n.t("You can attach up to %d files"), TemplateRepository.COMMENT_MAX_FILES)); break; }
            String problem = TemplateRepository.checkCommentFile(f);
            if (problem != null) { toast(problem); continue; }
            if (!attachments.contains(f)) attachments.add(f);
        }
        refreshAttachments();
    }

    // ---- loading ----

    private void reload() {
        session++;
        loaded.clear();
        nextPage = 1;
        hasMore = true;
        loading = false;
        firstDone = false;
        loadMore();
    }

    private void loadMore() {
        if (!hasMore || loading) return;
        loading = true;
        final int mine = session;
        status.setText(I18n.t("Loading..."));
        repo.fetchComments(data, nextPage, page -> {
            if (mine != session) return;
            loading = false;
            firstDone = true;
            nextPage++;
            hasMore = page.hasMore;
            if (commentsEnabled != page.commentsEnabled) { commentsEnabled = page.commentsEnabled; rebuildInput(); }
            for (TemplateRepository.Comment c : page.comments) {
                boolean known = false;
                for (TemplateRepository.Comment k : loaded) if (k.id.equals(c.id)) { known = true; break; }
                if (!known) loaded.add(c);
            }
            rebuildList();
        }, error -> {
            if (mine != session) return;
            loading = false;
            firstDone = true;
            status.setText(I18n.t("Couldn't load the comments") + ": " + error);
            moreBtn.setVisible(hasMore);
            moreBtn.setManaged(hasMore);
        });
    }

    // ---- list ----

    private void rebuildList() {
        listBox.getChildren().clear();
        Map<String, TemplateRepository.Comment> byId = new HashMap<>();
        for (TemplateRepository.Comment c : loaded) byId.put(c.id, c);
        List<TemplateRepository.Comment> roots = new ArrayList<>();
        Map<String, List<TemplateRepository.Comment>> replies = new HashMap<>();
        for (TemplateRepository.Comment c : loaded) {
            TemplateRepository.Comment root = c;
            int guard = 0;
            while (root.replyTo != null && byId.containsKey(root.replyTo) && guard++ < 50) root = byId.get(root.replyTo);
            if (root == c) roots.add(c);
            else replies.computeIfAbsent(root.id, k -> new ArrayList<>()).add(c);
        }
        for (TemplateRepository.Comment root : roots) {
            listBox.getChildren().add(row(root, false));
            List<TemplateRepository.Comment> list = replies.get(root.id);
            if (list == null) continue;
            list.sort((a, b) -> Long.compare(a.createdAt, b.createdAt));
            for (TemplateRepository.Comment r : list) listBox.getChildren().add(row(r, true));
        }
        status.setText(loaded.isEmpty() && firstDone ? I18n.t("No comments yet.") : "");
        moreBtn.setVisible(hasMore);
        moreBtn.setManaged(hasMore);
    }

    private HBox row(TemplateRepository.Comment c, boolean isReply) {
        Label who = new Label("@" + c.username);
        who.setStyle("-fx-font-weight: bold; -fx-cursor: hand;");
        who.setOnMouseClicked(e -> openCreator(c.username));
        com.vanvatcorporation.doubleclips.ui.AvatarCircle face = new com.vanvatcorporation.doubleclips.ui.AvatarCircle(isReply ? 13 : 17, false);
        face.setPerson(c.username);
        face.setStyle("-fx-cursor: hand;");
        face.setMinSize(isReply ? 26 : 34, isReply ? 26 : 34);
        face.setMaxSize(isReply ? 26 : 34, isReply ? 26 : 34);      // stays level with the name, not in the middle of a long comment
        face.setOnMouseClicked(e -> openCreator(c.username));
        HBox head = new HBox(8, who);
        head.setAlignment(Pos.CENTER_LEFT);
        if (com.vanvatcorporation.doubleclips.auth.CreatorApi.same(c.username, data.getTemplateAuthor())) {
            Label badge = new Label(I18n.t("Author"));
            badge.setStyle("-fx-font-size: 10px; -fx-text-fill: -color-accent-fg; -fx-background-color: -color-accent-subtle; -fx-background-radius: 8; -fx-padding: 1 7 1 7;");
            head.getChildren().add(badge);
        }
        if (c.createdAt > 0) {
            Label when = new Label(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(c.createdAt)));
            when.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");
            head.getChildren().add(when);
        }
        VBox body = new VBox(3, head);
        if (!c.text.isEmpty()) {
            Label text = new Label(c.text);
            text.setWrapText(true);
            body.getChildren().add(text);
        }
        for (String m : c.media) {
            int bar = m.indexOf('|');
            String type = m.substring(0, bar), url = m.substring(bar + 1);
            Hyperlink link = new Hyperlink("📎 " + type);
            link.setOnAction(e -> openLink(url));
            body.getChildren().add(link);
        }
        HBox actions = new HBox(12);
        if (commentsEnabled) {
            Hyperlink reply = new Hyperlink(I18n.t("Reply"));
            reply.setOnAction(e -> setReply(c));
            actions.getChildren().add(reply);
        }
        String me = repo.viewer();
        if (me != null && me.equalsIgnoreCase(c.username)) {
            Hyperlink delete = new Hyperlink(I18n.t("Delete"));
            delete.setOnAction(e -> confirmDelete(c));
            actions.getChildren().add(delete);
        }
        if (!actions.getChildren().isEmpty()) body.getChildren().add(actions);

        Button like = new Button((c.isLiked ? "♥ " : "♡ ") + (c.likeCount > 0 ? String.valueOf(c.likeCount) : ""));
        like.getStyleClass().add("button-transparent");
        like.setOnAction(e -> toggleLike(c));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(10, face, body, spacer, like);
        row.setAlignment(Pos.TOP_LEFT);
        if (isReply) row.setPadding(new Insets(0, 0, 0, 36));
        return row;
    }

    /** A commenter was clicked: their page. */
    private void openCreator(String username) {
        com.vanvatcorporation.doubleclips.ui.CreatorWindow.open(username, getScene() == null ? null : getScene().getWindow());
    }

    private static void openLink(String url) {
        try {
            java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
        } catch (Exception ignored) { }
    }

    // ---- actions ----

    private void toast(String message) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, I18n.t(message), ButtonType.OK);
        a.setHeaderText(null);
        a.show();
    }

    private void post() {
        String text = input.getText() == null ? "" : input.getText().trim();
        if ((text.isEmpty() && attachments.isEmpty()) || posting || !commentsEnabled) return;
        posting = true;
        sendBtn.setDisable(true);
        final String parent = replyTarget == null ? null : replyTarget.id;
        repo.postComment(data, text, parent, new ArrayList<>(attachments), () -> {
            posting = false;
            input.clear();
            attachments.clear();
            replyTarget = null;
            rebuildInput();
            reload();   // from the newest again: the new comment is on top (or under its parent)
        }, error -> {
            posting = false;
            updateSend();
            toast(error);
        });
    }

    private void toggleLike(TemplateRepository.Comment c) {
        if (!repo.isLoggedIn()) { toast(I18n.t("Log in to comment")); return; }
        final boolean wasLiked = c.isLiked;
        final int wasCount = c.likeCount;
        c.isLiked = !wasLiked;
        c.likeCount = Math.max(0, wasCount + (c.isLiked ? 1 : -1));
        rebuildList();
        repo.setCommentLike(c.id, c.isLiked, count -> {
            if (count >= 0) { c.likeCount = count; rebuildList(); }
        }, error -> {
            c.isLiked = wasLiked;
            c.likeCount = wasCount;
            rebuildList();
            toast(error);
        });
    }

    private void confirmDelete(TemplateRepository.Comment c) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("Its replies will be deleted too."), ButtonType.OK, ButtonType.CANCEL);
        a.setHeaderText(I18n.t("Delete this comment?"));
        a.showAndWait().ifPresent(b -> {
            if (b != ButtonType.OK) return;
            repo.deleteComment(data, c.id, gone -> {
                loaded.removeIf(x -> gone.contains(x.id));
                if (replyTarget != null && gone.contains(replyTarget.id)) { replyTarget = null; rebuildInput(); }
                rebuildList();
            }, this::toast);
        });
    }
}
