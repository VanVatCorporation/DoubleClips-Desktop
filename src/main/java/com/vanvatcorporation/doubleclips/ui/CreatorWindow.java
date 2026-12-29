package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.auth.CreatorApi;
import com.vanvatcorporation.doubleclips.auth.CreatorApi.Creator;
import com.vanvatcorporation.doubleclips.auth.TemplateFeedSource;
import com.vanvatcorporation.doubleclips.auth.TemplateRepository;
import com.vanvatcorporation.doubleclips.drive.BlockedAuthors;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * A creator's page (Android: CreatorActivity, iOS: CreatorView): picture, name, bio, links, numbers, Follow, and below their templates
 * and their assets. Opened from the picture on a template, a comment, an asset, or a list of followers. On my own page the Follow
 * button is "Edit page". With an older server the page still lists the templates and the assets.
 * <p>
 * It is a window of its own because the places it opens from are windows too; a template opens in its preview inside this window.
 */
public final class CreatorWindow extends Stage {

    /** One window per person: opening them again brings it to the front. */
    private static final Map<String, CreatorWindow> OPEN = new HashMap<>();

    public static void open(String username, Window from) {
        if (username == null || username.isBlank()) return;
        CreatorWindow w = OPEN.get(CreatorApi.key(username));
        if (w == null) {
            w = new CreatorWindow(username.trim(), from);
            w.show();
        }
        w.toFront();
        w.requestFocus();
    }

    private final String username;
    private final Label name = new Label();
    private final VBox details = new VBox(10);
    private final HBox actions = new HBox(8);
    private Creator creator;
    private boolean fullBio;

    private CreatorWindow(String username, Window from) {
        this.username = username;
        setTitle("@" + username);
        // Not owned by the window it came from: that one may be closed while this page stays open. It only decides the place.
        if (from != null) { setX(from.getX() + 40); setY(from.getY() + 40); }

        AvatarCircle face = new AvatarCircle(44, false);
        face.setPerson(username);
        name.setText(username);
        name.setStyle("-fx-font-size: 24px; -fx-font-weight: bold;");
        name.setWrapText(true);
        Label handle = new Label("@" + username);
        handle.setStyle("-fx-text-fill: -color-fg-muted;");
        VBox who = new VBox(3, name, handle);
        who.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(who, Priority.ALWAYS);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.setMinWidth(HBox.USE_PREF_SIZE);
        HBox top = new HBox(18, face, who, actions);
        top.setAlignment(Pos.CENTER_LEFT);

        StackPane root = new StackPane();
        TemplateGridView templates = new TemplateGridView(null, I18n.t("No templates yet"));
        templates.setCreatorPage(username, root);
        Tab templatesTab = new Tab(I18n.t("Templates"), templates);
        Tab assetsTab = new Tab(I18n.t("Assets"));
        assetsTab.setOnSelectionChanged(e -> { if (assetsTab.isSelected() && assetsTab.getContent() == null) assetsTab.setContent(AssetsBrowser.of(username, 200)); });
        TabPane tabs = new TabPane(templatesTab, assetsTab);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(tabs, Priority.ALWAYS);

        VBox page = new VBox(14, top, details, tabs);
        page.setPadding(new Insets(24, 28, 0, 28));
        root.getChildren().add(page);

        Scene scene = new Scene(root, 1130, 820);
        AppUi.applyAppStyles(scene);
        scene.addEventHandler(KeyEvent.KEY_PRESSED, e -> { if (e.getCode() == KeyCode.ESCAPE) { close(); e.consume(); } });   // a preview inside takes it first
        setScene(scene);

        OPEN.put(CreatorApi.key(username), this);
        setOnHidden(e -> OPEN.remove(CreatorApi.key(username)));

        draw();
        templates.start(TemplateFeedSource.author(username));
        load();
    }

    private void load() {
        // An older server has no pages (404), and without a connection the lists say so: the name and the lists stay.
        CreatorApi.fetch(username, c -> { creator = c; draw(); }, message -> { });
    }

    // ---- who they are ----------------------------------------------------------------------------------------------

    private void draw() {
        details.getChildren().clear();
        actions.getChildren().clear();
        boolean me = creator != null ? creator.isMe : CreatorApi.same(username, TemplateRepository.getInstance().viewer());
        if (creator != null) {
            name.setText(creator.title());
            HBox counts = new HBox(22,
                    count(creator.followingCount, I18n.t("Following"), () -> new PeopleWindow(creator, false, this).show()),
                    count(creator.followerCount, I18n.t("Followers"), () -> new PeopleWindow(creator, true, this).show()),
                    count(creator.likeCount, I18n.t("Likes"), null));
            details.getChildren().add(counts);
            if (creator.bio != null && !creator.bio.isEmpty()) details.getChildren().add(bio(creator.bio));
            FlowPane links = new FlowPane(16, 2);
            for (String link : creator.links()) {
                URI uri = webAddress(link);
                if (uri == null) continue;
                Hyperlink h = new Hyperlink("\uD83D\uDD17 " + shorten(link));
                h.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
                h.setMaxWidth(420);
                h.setOnAction(e -> openLink(uri));
                links.getChildren().add(h);
            }
            if (!links.getChildren().isEmpty()) details.getChildren().add(links);
        }
        if (me) {
            if (creator != null) {
                Button edit = new Button(I18n.t("Edit page"));
                edit.getStyleClass().add("app-button");
                edit.setOnAction(e -> edit());
                actions.getChildren().add(edit);
            }
        } else {
            if (CreatorApi.canFollow(username)) actions.getChildren().add(followButton(username, n -> { if (creator != null) { creator.followerCount = n; draw(); } }));
            MenuButton more = new MenuButton();
            more.setGraphic(new FontIcon(MaterialDesignD.DOTS_HORIZONTAL));
            more.getStyleClass().add("button-transparent");
            MenuItem hide = new MenuItem(I18n.f("Hide assets from %s", username));
            hide.setOnAction(e -> {
                Alert a = new Alert(Alert.AlertType.CONFIRMATION, I18n.f("Hide every asset from %s on this computer?", username), ButtonType.OK, ButtonType.CANCEL);
                a.initOwner(this);
                a.setHeaderText(null);
                if (a.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK) BlockedAuthors.block(username);
            });
            hide.setDisable(BlockedAuthors.contains(username));
            more.setOnShowing(e -> hide.setDisable(BlockedAuthors.contains(username)));
            more.getItems().add(hide);
            actions.getChildren().add(more);
        }
    }

    private static Node count(long n, String label, Runnable action) {
        Label number = new Label(AssetUi.count(n));
        number.setStyle("-fx-font-weight: bold; -fx-font-size: 15px;");
        Label what = new Label(label);
        what.setStyle("-fx-text-fill: -color-fg-muted;");
        HBox box = new HBox(6, number, what);
        box.setAlignment(Pos.CENTER_LEFT);
        if (action == null) return box;
        Button b = new Button();
        b.setGraphic(box);
        b.setAccessibleText(n + " " + label);
        b.setStyle("-fx-background-color: transparent; -fx-padding: 4 0 4 0; -fx-cursor: hand;");
        b.setOnAction(e -> action.run());
        HBox holder = new HBox(b);
        holder.setAlignment(Pos.CENTER_LEFT);
        return holder;
    }

    private Node bio(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        String[] lines = text.split("\n", -1);
        if (lines.length <= 4 || fullBio) return label;
        label.setText(String.join("\n", java.util.Arrays.copyOf(lines, 3)));
        Hyperlink more = new Hyperlink(I18n.t("See more"));
        more.setOnAction(e -> { fullBio = true; draw(); });
        return new VBox(2, label, more);
    }

    private static URI webAddress(String link) {
        try {
            URI uri = URI.create(link);
            return "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()) ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String shorten(String link) {
        String s = link.replaceFirst("^https?://(www\\.)?", "");
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    /** The address comes from a stranger: show where it goes before opening it. */
    private void openLink(URI uri) {
        ButtonType open = new ButtonType(I18n.t("Open"), ButtonBar.ButtonData.OK_DONE);
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, uri.toString(), open, ButtonType.CANCEL);
        a.initOwner(this);
        a.setHeaderText(I18n.t("Open this link?"));
        if (a.showAndWait().orElse(ButtonType.CANCEL) != open) return;
        Thread t = new Thread(() -> {
            try { java.awt.Desktop.getDesktop().browse(uri); } catch (Exception ignored) { }
        }, "open-link");
        t.setDaemon(true);
        t.start();
    }

    /** Follow / Following, up to date with every other button for the same person while it is on screen. */
    static Button followButton(String username, IntConsumer onCount) {
        Button b = new Button();
        Runnable paint = () -> {
            boolean on = Boolean.TRUE.equals(CreatorApi.isFollowing(username));
            b.setText(I18n.t(on ? "Following" : "Follow"));
            b.getStyleClass().removeAll("app-button", "app-button-primary");
            b.getStyleClass().add(on ? "app-button" : "app-button-primary");
        };
        paint.run();
        b.setMinWidth(Button.USE_PREF_SIZE);
        b.setOnAction(e -> CreatorApi.setFollowing(username, !Boolean.TRUE.equals(CreatorApi.isFollowing(username)), onCount::accept,
                message -> say(b.getScene() == null ? null : b.getScene().getWindow(), message)));
        Consumer<String> listener = who -> { if (CreatorApi.same(who, username)) paint.run(); };
        b.sceneProperty().addListener((o, was, scene) -> {
            if (scene != null) { CreatorApi.addListener(listener); paint.run(); } else CreatorApi.removeListener(listener);
        });
        return b;
    }

    private static void say(Window owner, String message) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, message, ButtonType.OK);
        if (owner != null) a.initOwner(owner);
        a.setHeaderText(null);
        a.show();
    }

    // ---- my page ---------------------------------------------------------------------------------------------------

    private void edit() {
        TextField nameField = new TextField(creator.displayName == null ? "" : creator.displayName);
        nameField.setPromptText(creator.username);
        limit(nameField, CreatorApi.MAX_NAME);
        TextArea bioField = new TextArea(creator.bio == null ? "" : creator.bio);
        bioField.setWrapText(true);
        bioField.setPrefRowCount(5);
        limit(bioField, CreatorApi.MAX_BIO);
        TextArea linksField = new TextArea(String.join("\n", creator.links()));
        linksField.setPrefRowCount(4);
        Label note = new Label(I18n.t("Everyone can see this. Your picture comes from your Van Vat account."));
        note.setWrapText(true);
        note.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        Label problem = new Label();
        problem.setWrapText(true);
        problem.setStyle("-fx-text-fill: -color-danger-fg;");

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.initOwner(this);
        dialog.setTitle(I18n.t("Edit page"));
        VBox form = new VBox(8, new Label(I18n.t("Name")), nameField, new Label(I18n.t("Bio")), bioField,
                new Label(I18n.t("Links, one per line")), linksField, note, problem);
        form.setPrefWidth(460);
        dialog.getDialogPane().setContent(form);
        ButtonType save = new ButtonType(I18n.t("Save"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, save);
        Node saveButton = dialog.getDialogPane().lookupButton(save);
        // The dialog closes only when the server took it: a refusal (a bad link) is shown with the text still in the form.
        saveButton.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            e.consume();
            List<String> links = new ArrayList<>();
            for (String line : linksField.getText().split("\\R")) if (!line.isBlank()) links.add(line.trim());
            if (links.size() > CreatorApi.MAX_LINKS) { problem.setText(I18n.f("At most %d links", CreatorApi.MAX_LINKS)); return; }
            problem.setText("");
            saveButton.setDisable(true);
            CreatorApi.saveMine(nameField.getText(), bioField.getText(), links,
                    () -> { dialog.setResult(save); dialog.close(); fullBio = false; load(); },
                    message -> { saveButton.setDisable(false); problem.setText(message); });
        });
        dialog.show();
    }

    private static void limit(TextInputControl field, int max) {
        field.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length() <= max || change.isDeleted() && !change.isAdded() ? change : null));
    }

    // ---- followers / following -------------------------------------------------------------------------------------

    /** A row opens that person's page; its button follows them. */
    private static final class PeopleWindow extends Stage {
        private final String username;
        private final TabPane tabs = new TabPane();

        PeopleWindow(Creator c, boolean followers, Window owner) {
            username = c.username;
            initOwner(owner);
            setTitle(c.title());
            tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
            tabs.getTabs().addAll(tab(I18n.t("Following") + " " + AssetUi.count(c.followingCount), false),
                    tab(I18n.t("Followers") + " " + AssetUi.count(c.followerCount), true));
            tabs.getSelectionModel().select(followers ? 1 : 0);
            Scene scene = new Scene(tabs, 440, 600);
            AppUi.applyAppStyles(scene);
            scene.addEventHandler(KeyEvent.KEY_PRESSED, e -> { if (e.getCode() == KeyCode.ESCAPE) close(); });
            setScene(scene);
        }

        private Tab tab(String title, boolean followers) {
            VBox rows = new VBox(4);
            Label status = new Label(I18n.t("Loading\u2026"));
            status.setWrapText(true);
            status.setStyle("-fx-text-fill: -color-fg-muted;");
            Button more = new Button(I18n.t("Load more"));
            more.getStyleClass().add("button-transparent");
            VBox box = new VBox(8, rows, status, more);
            box.setPadding(new Insets(12, 14, 14, 14));
            ScrollPane scroll = new ScrollPane(box);
            scroll.setFitToWidth(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
            final String[] cursor = {null};
            final Runnable[] next = new Runnable[1];
            next[0] = () -> {
                show(more, false);
                show(status, true);
                status.setText(I18n.t("Loading\u2026"));
                CreatorApi.fetchPeople(username, followers, cursor[0], page -> {
                    for (Creator person : page.items) rows.getChildren().add(row(person));
                    cursor[0] = page.nextCursor;
                    boolean again = page.hasMore && page.nextCursor != null;
                    if (again && page.items.isEmpty()) { next[0].run(); return; }      // a page of deleted accounts
                    show(more, again);
                    show(status, rows.getChildren().isEmpty());
                    status.setText(I18n.t(followers ? "No followers yet" : "Not following anyone yet"));
                }, message -> { status.setText(message); show(more, true); });
            };
            more.setOnAction(e -> next[0].run());
            next[0].run();
            return new Tab(title, scroll);
        }

        private Node row(Creator person) {
            AvatarCircle face = new AvatarCircle(20, false);
            face.setPerson(person.username);
            Label title = new Label(person.title());
            title.setStyle("-fx-font-weight: bold;");
            Label handle = new Label("@" + person.username);
            handle.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
            HBox who = new HBox(12, face, new VBox(1, title, handle));
            who.setAlignment(Pos.CENTER_LEFT);
            who.setStyle("-fx-cursor: hand;");
            who.setOnMouseClicked(e -> open(person.username, this));
            HBox.setHgrow(who, Priority.ALWAYS);
            HBox row = new HBox(10, who);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(6, 0, 6, 0));
            if (CreatorApi.canFollow(person.username)) row.getChildren().add(followButton(person.username, n -> { }));
            return row;
        }

        private static void show(Node n, boolean visible) { n.setVisible(visible); n.setManaged(visible); }
    }
}
