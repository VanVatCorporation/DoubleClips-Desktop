package com.vanvatcorporation.doubleclips.live;

import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveClient;
import com.vanvatcorporation.doubleclips.drive.DriveNode;
import com.vanvatcorporation.doubleclips.drive.OpenEditzClient;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.mcp.McpEditor;
import com.vanvatcorporation.doubleclips.vcs.DriveRemote;
import com.vanvatcorporation.doubleclips.vcs.ProjectSync;
import com.vanvatcorporation.doubleclips.vcs.Vcs;
import com.vanvatcorporation.doubleclips.vcs.VcsRemote;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;

import java.io.File;
import java.util.List;

/** Who may open this project, and editing it together live. The sharing itself is the Drive's: people get a role on the project's folder. */
public final class ShareWindow {
    private final McpEditor editor;
    private final LiveSession live;
    private final OpenEditzClient drive;
    final Stage stage = new Stage();
    private final Label liveText = new Label(), shareText = new Label();
    private final Label lanText = new Label();
    private final Button lanButton = new Button(), joinButton = new Button(I18n.t("Join again"));
    private final VBox lanInfo = new VBox(8);
    private final Button liveButton = new Button(), invite = new Button(I18n.t("Invite"));
    private final VBox here = new VBox(4), access = new VBox(6);
    private final TextField who = new TextField();
    private final ComboBox<String> role = new ComboBox<>();
    private final VBox shareBox;

    public static void show(Window owner, McpEditor editor) { new ShareWindow(owner, editor, LiveSession.of(editor), DoubleClipsDrive.openEditz).stage.show(); }

    /** The mark for the editor's top bar: who else is in the project now; a click opens this window. */
    public static HBox createChip(Window owner, McpEditor editor) {
        LiveSession live = LiveSession.of(editor);
        Circle dot = new Circle(11);
        dot.getStyleClass().add("mcp-activity-dot");
        FontIcon icon = new FontIcon(MaterialDesignA.ACCOUNT_MULTIPLE);
        icon.getStyleClass().add("mcp-activity-icon");
        Label label = new Label();
        label.getStyleClass().add("mcp-activity-text");
        HBox chip = new HBox(8, new StackPane(dot, icon), label);
        chip.setAlignment(Pos.CENTER_LEFT);
        chip.getStyleClass().add("mcp-activity-chip");
        chip.setCursor(javafx.scene.Cursor.HAND);
        chip.setOnMouseClicked(e -> show(owner, editor));
        Runnable update = () -> {
            boolean on = live.isOn();
            chip.setVisible(on);
            chip.setManaged(on);
            label.setText(chipText(live.state(), live.others()));
        };
        live.stateProperty().addListener((o, a, b) -> update.run());
        live.people().addListener((ListChangeListener<LiveSession.Person>) c -> update.run());
        update.run();
        return chip;
    }

    static String chipText(LiveSession.State state, List<String> others) {
        if (state == LiveSession.State.RECONNECTING) return I18n.t("Reconnecting...");
        if (state != LiveSession.State.LIVE) return I18n.t("Connecting...");
        if (others.isEmpty()) return I18n.t("Live");
        if (others.size() == 1) return others.get(0) + " " + I18n.t("is here");
        if (others.size() == 2) return others.get(0) + ", " + others.get(1) + " " + I18n.t("are here");
        return others.get(0) + ", " + others.get(1) + " " + I18n.t("and") + " " + (others.size() - 2) + " " + I18n.t("others") + " " + I18n.t("are here");
    }

    ShareWindow(Window owner, McpEditor editor, LiveSession live, OpenEditzClient drive) {
        this.editor = editor;
        this.live = live;
        this.drive = drive;
        stage.setTitle(I18n.t("Share and edit together") + " - " + editor.mcpProjectTitle());
        if (owner != null) stage.initOwner(owner);

        Label liveTitle = title(I18n.t("Edit together, live"));
        liveText.setWrapText(true);
        liveText.getStyleClass().add("text-muted");
        liveButton.setOnAction(e -> { if (live.isOn()) live.leave(); else if (signedIn()) live.start(); });
        VBox liveBox = new VBox(8, liveTitle, liveText, here, liveButton);

        lanText.setWrapText(true);
        lanText.getStyleClass().add("text-muted");
        lanButton.setOnAction(e -> live.host());
        joinButton.setOnAction(e -> LanJoinWindow.show(stage, editor));
        boolean guestCopy = ProjectSync.linkedLanId(new File(editor.mcpProjectPath())) != null;
        joinButton.setVisible(guestCopy);
        joinButton.setManaged(guestCopy);
        HBox lanButtons = new HBox(8, lanButton, joinButton);
        lanButtons.managedProperty().bind(lanButtons.visibleProperty());
        lanButtons.visibleProperty().bind(live.stateProperty().isEqualTo(LiveSession.State.OFF));
        VBox lanBox = new VBox(8, title(I18n.t("On this network")), lanText, lanInfo, lanButtons);

        Label shareTitle = title(I18n.t("People with access"));
        who.setPromptText(I18n.t("Email or username of a Van Vat account"));
        HBox.setHgrow(who, Priority.ALWAYS);
        role.getItems().addAll(I18n.t("Can edit"), I18n.t("Can view"));
        role.getSelectionModel().select(0);
        invite.getStyleClass().add("accent");
        invite.disableProperty().bind(who.textProperty().isEmpty());
        invite.setOnAction(e -> invite());
        who.setOnAction(e -> invite());
        shareText.setWrapText(true);
        shareText.getStyleClass().add("text-muted");
        shareText.setText(I18n.t("The project is kept in your Van Vat Drive. People you invite find it under \"Shared with me\" on the Home screen."));
        shareBox = new VBox(8, shareTitle, shareText, new HBox(8, who, role, invite), access);

        VBox root = new VBox(16, liveBox, new Separator(), lanBox, new Separator(), shareBox);
        root.setPadding(new Insets(18));
        ScrollPane scroll = new ScrollPane(root);
        scroll.setFitToWidth(true);
        stage.setScene(new Scene(new StackPane(scroll), 520, 640));   // the theme paints its background on the root, which a scroll pane does not show
        if (owner != null && owner.getScene() != null) stage.getScene().getStylesheets().addAll(owner.getScene().getStylesheets());

        javafx.beans.value.ChangeListener<Object> changed = (o, a, b) -> showLive();
        ListChangeListener<LiveSession.Person> peopleChanged = c -> showLive();
        live.stateProperty().addListener(changed);
        live.messageProperty().addListener(changed);
        live.people().addListener(peopleChanged);
        stage.setOnHidden(e -> {
            live.stateProperty().removeListener(changed);
            live.messageProperty().removeListener(changed);
            live.people().removeListener(peopleChanged);
        });
        showLive();
        if (drive.drive().hasSession()) loadAccess();
    }

    private static Label title(String text) {
        Label l = new Label(text);
        l.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
        return l;
    }

    private void showLive() {
        LiveSession.State s = live.state();
        LanHost hosting = live.hosting();
        liveButton.setText(hosting != null ? I18n.t("Stop hosting") : live.isOn() ? I18n.t("Leave") : I18n.t("Start live editing"));
        liveButton.getStyleClass().remove("accent");
        if (!live.isOn()) liveButton.getStyleClass().add("accent");
        String m = live.messageProperty().get();
        liveText.setText(!m.isEmpty() ? m : s == LiveSession.State.LIVE
                ? I18n.t("You are live. Everybody here sees each change as it is made. Undo only takes back what you did.")
                : I18n.t("Everybody with access who starts live editing works on the same timeline at the same time."));
        here.getChildren().clear();
        for (LiveSession.Person p : live.people()) {
            Label name = new Label("\u2022 " + p.name() + (p.me() ? " (" + I18n.t("you") + ")" : p.host() ? " (" + I18n.t("host") + ")" : "") + (p.canEdit() ? "" : " - " + I18n.t("Can view")));
            if (hosting == null || p.me()) { here.getChildren().add(name); continue; }
            Button remove = new Button(I18n.t("Remove"));
            remove.setOnAction(e -> { hosting.remove(p.id()); showLive(); });   // the code they used changes with it
            HBox row = new HBox(10, name, gap(), remove);
            row.setAlignment(Pos.CENTER_LEFT);
            here.getChildren().add(row);
        }
        showLan(hosting);
    }

    private static Region gap() { Region r = new Region(); HBox.setHgrow(r, Priority.ALWAYS); return r; }

    private void showLan(LanHost hosting) {
        lanButton.setText(I18n.t("Host on this network"));
        lanInfo.getChildren().clear();
        lanInfo.setVisible(hosting != null);
        lanInfo.setManaged(hosting != null);
        if (hosting == null) {
            lanText.setText(live.isLan() && live.isOn() ? I18n.t("You are in a project hosted on this network.")
                    : I18n.t("Edit together with people on the same network, from this computer. Nobody needs a Van Vat account, and any number of people can join."));
            return;
        }
        lanText.setText(I18n.t("Others choose \"Join on this network\" on the Home screen, pick this project or type the address, then type one of the codes. Keep this project open while they work."));
        List<String> at = hosting.addresses();
        if (at.isEmpty()) lanInfo.getChildren().add(new Label(I18n.t("This computer is not connected to a network.")));
        else lanInfo.getChildren().add(copyRow(I18n.t("Address"), at.get(0)));
        lanInfo.getChildren().addAll(copyRow(I18n.t("Code to edit"), hosting.editCode()), copyRow(I18n.t("Code to view"), hosting.viewCode()));
        if (at.size() > 1) lanInfo.getChildren().add(muted(I18n.f("If that address does not work: %s", String.join(", ", at.subList(1, at.size())))));
        lanInfo.getChildren().add(muted(I18n.t("The connection is not encrypted. Use it on a network you trust, not on public Wi-Fi.")));
    }

    private static Label muted(String text) { Label l = new Label(text); l.setWrapText(true); l.getStyleClass().add("text-muted"); return l; }

    private static HBox copyRow(String what, String value) {
        Label name = new Label(what), text = new Label(value);
        name.setMinWidth(110);
        text.setStyle("-fx-font-family: monospace; -fx-font-size: 15px; -fx-font-weight: bold;");
        Button copy = new Button(I18n.t("Copy"));
        copy.setOnAction(e -> {
            javafx.scene.input.ClipboardContent c = new javafx.scene.input.ClipboardContent();
            c.putString(value);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(c);
            copy.setText(I18n.t("Copied"));
        });
        HBox row = new HBox(10, name, text, gap(), copy);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private boolean signedIn() {
        if (drive.drive().hasSession()) return true;
        shareText.setText(I18n.t("Sign in to your account first (the account button, top right)."));
        return false;
    }

    // ---- people with access --------------------------------------------------------------------------

    private interface Job<T> { T run() throws Exception; }

    private <T> void work(Job<T> job, java.util.function.Consumer<T> done) {
        Thread t = new Thread(() -> {
            try {
                T result = job.run();
                Platform.runLater(() -> done.accept(result));
            } catch (Exception ex) {
                Platform.runLater(() -> shareText.setText(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
            }
        }, "share");
        t.setDaemon(true);
        t.start();
    }

    private Vcs vcs() { return new Vcs(new File(editor.mcpProjectPath())); }

    private void loadAccess() {
        String id = ProjectSync.linkedId(new File(editor.mcpProjectPath()));
        if (id == null) return;
        work(() -> {
            DriveNode n = drive.project(id);
            if (n == null) return null;
            boolean manage = "owner".equals(n.myRole) || "manager".equals(n.myRole);
            return new Access(id, manage, manage ? drive.drive().people(id) : List.of());
        }, a -> { if (a != null) showAccess(a); });
    }

    private record Access(String folderId, boolean manage, List<DriveClient.Person> people) {}

    private void showAccess(Access a) {
        access.getChildren().clear();
        if (!a.manage()) {
            shareBox.getChildren().setAll(title(I18n.t("People with access")), shareText);
            shareText.setText(I18n.t("This project was shared with you. Only its owner can invite people."));
            return;
        }
        for (DriveClient.Person p : a.people()) {
            Label name = new Label(p.username() != null && !p.username().isEmpty() ? "@" + p.username() : p.email());
            Label what = new Label("viewer".equals(p.role()) ? I18n.t("Can view") : I18n.t("Can edit"));
            what.getStyleClass().add("text-muted");
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            Button remove = new Button(I18n.t("Remove"));
            remove.setOnAction(e -> { remove.setDisable(true); work(() -> { drive.drive().unshare(p.permissionId()); return null; }, x -> loadAccess()); });
            HBox row = new HBox(10, name, what, gap, remove);
            row.setAlignment(Pos.CENTER_LEFT);
            access.getChildren().add(row);
        }
    }

    private void invite() {
        String person = who.getText().trim();
        if (person.isEmpty() || !signedIn()) return;
        String as = role.getSelectionModel().getSelectedIndex() == 0 ? "editor" : "viewer";
        boolean alreadyUp = live.isOn() && !live.isLan();
        shareText.setText(I18n.t("Inviting..."));
        work(() -> {
            Vcs vcs = vcs();
            DriveRemote files = ProjectSync.remote(drive, vcs.store(), editor.mcpProjectTitle());
            DriveNode folder = files.projectFolder();
            // They need something to open: the project (and its media) goes up first. A live session keeps it there already.
            if (!alreadyUp) ProjectSync.syncBoth(editor, vcs, new VcsRemote(vcs, files), true, s -> Platform.runLater(() -> shareText.setText(s)));
            ProjectSync.link(vcs.store(), folder);
            drive.drive().share(folder.id, person, as);
            return null;
        }, x -> {
            who.clear();
            shareText.setText(I18n.t("Invited. They find the project under \"Shared with me\" on the Home screen."));
            loadAccess();
        });
    }
}
