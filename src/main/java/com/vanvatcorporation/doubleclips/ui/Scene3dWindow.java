package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.EasingType;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.scene3d.Mesh3d;
import com.vanvatcorporation.doubleclips.scene3d.Scene3d;
import com.vanvatcorporation.doubleclips.scene3d.Scene3dEdit;
import com.vanvatcorporation.doubleclips.scene3d.Scene3dSource;
import com.vanvatcorporation.doubleclips.scene3d.Scenes;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The editor of a 3D scene clip, in a window of its own: the scene's things on the left, the picture (drag things in it) with the clip's
 * own time under it, and what the picked thing is made of on the right. Undo works inside; Done is ONE undo step on the timeline and
 * Cancel leaves the clip as it was. Android: Scene3dEditorActivity, iOS: Scene3DEditor.
 */
public final class Scene3dWindow {
    private final PropertyContext context;
    private final Clip clip;
    private final int fps;
    /** The clip's length and first moment in the scene's own time. */
    private final float length, start;
    private final Scene3dSource source, picker;   // one for the drawing thread, one for this thread
    private final ExecutorService drawer = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "scene3d-editor"); t.setDaemon(true); return t; });

    private Scene3d scene;
    private int picked = -1, mode = Scene3dEdit.MOVE;
    private float time;
    private boolean playing, drawing, drawAgain, closed, building;
    private long playedFrom;
    private float playedAt;
    private String saved;   // the scene before the change being made
    private final Deque<String> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();

    private Stage stage;
    private Canvas canvas, keyBar;
    private WritableImage picture;
    private Slider timeSlider;
    private Label timeLabel;
    private Button play, undoButton, redoButton;
    private final ListView<Scene3d.Node> list = new ListView<>();
    private final VBox fields = new VBox(10);
    private final List<Runnable> followers = new ArrayList<>();
    private double lastX, lastY, downX, downY;
    private boolean dragged;

    private Scene3dWindow(PropertyContext context, Clip clip) {
        this.context = context;
        this.clip = clip;
        fps = Math.max(1, (int) context.getVideoSettings().getFrameRate());
        start = clip.startClipTrim;
        length = (float) Scenes.sourceSeconds(clip);
        String project = context.getProject().getProjectPath();
        source = Scenes.source(project, m -> Platform.runLater(() -> message(m)));
        picker = Scenes.source(project, null);
        scene = Scene3d.parse(clip.sceneConfig);
        float here = context.getCurrentTime() - clip.startTime;
        time = here >= 0 && here <= clip.duration ? start + (float) clip.timeMap().sourceOffset(here) : start;
        for (int i = 0; i < scene.nodes.size() && picked < 0; i++) if (scene.nodes.get(i).isObject()) picked = i;
    }

    public static void open(PropertyContext context, Clip clip) { new Scene3dWindow(context, clip).show(); }

    private Scene3d.Node node() { return picked >= 0 && picked < scene.nodes.size() ? scene.nodes.get(picked) : null; }

    // ---- the window ----

    private void show() {
        canvas = new Canvas();
        StackPane view = new StackPane(canvas);
        view.setStyle("-fx-background-color: #17181b;");
        view.setMinSize(320, 220);
        canvas.setManaged(false);
        canvas.widthProperty().bind(view.widthProperty());
        canvas.heightProperty().bind(view.heightProperty());
        canvas.widthProperty().addListener(o -> draw());
        canvas.heightProperty().addListener(o -> draw());
        mouse();

        ToggleGroup modes = new ToggleGroup();
        HBox tools = new HBox(6);
        String[] names = {"Move", "Rotate", "Scale"};
        for (int i = 0; i < 3; i++) {
            final int which = i;
            ToggleButton b = new ToggleButton(I18n.t(names[i]));
            b.getStyleClass().add("tool-button");
            b.setToggleGroup(modes);
            b.setSelected(i == 0);
            b.setFocusTraversable(false);
            b.setOnAction(e -> { b.setSelected(true); mode = which; });
            tools.getChildren().add(b);
        }
        Label hint = new Label(I18n.t("Drag an object to change it. Drag beside it to look around, scroll to zoom."));
        hint.getStyleClass().add("text-muted");
        hint.setStyle("-fx-font-size: 11px;");
        undoButton = tool("Undo", () -> step(undo, redo));
        redoButton = tool("Redo", () -> step(redo, undo));
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        tools.getChildren().addAll(hint, gap, undoButton, redoButton);
        hint.setMinWidth(0);
        tools.setAlignment(Pos.CENTER_LEFT);
        tools.setPadding(new Insets(8));

        play = tool("Play", this::togglePlay);
        play.setMinWidth(70);
        timeSlider = new Slider(start, start + length, time);
        timeSlider.setMaxWidth(Double.MAX_VALUE);
        timeSlider.valueProperty().addListener((o, a, b) -> { if (!building) { stop(); seek(b.floatValue()); } });
        keyBar = new Canvas(10, 12);
        Pane keys = new Pane(keyBar);
        keys.setMinWidth(0);
        keys.setPrefHeight(12);
        keyBar.widthProperty().bind(keys.widthProperty());
        keyBar.widthProperty().addListener(o -> drawKeys());
        VBox line = new VBox(2, timeSlider, keys);
        HBox.setHgrow(line, Priority.ALWAYS);
        timeLabel = new Label();
        timeLabel.setStyle("-fx-font-family: monospace;");
        HBox transport = new HBox(8, play, tool("‹ ◆", () -> toKey(-1)), line, tool("◆ ›", () -> toKey(1)), timeLabel);
        transport.setAlignment(Pos.CENTER);
        transport.setPadding(new Insets(8));

        list.setCellFactory(v -> new NodeCell());
        list.setMinHeight(80);
        list.getSelectionModel().selectedIndexProperty().addListener((o, a, b) -> { if (!building && b.intValue() >= 0) pick(b.intValue()); });
        VBox.setVgrow(list, Priority.ALWAYS);
        MenuButton add = new MenuButton(I18n.t("Add"));
        for (int i = 0; i < Scene3d.SHAPES.length; i++) {
            String kind = Scene3d.SHAPES[i], name = Scene3d.SHAPE_NAMES[i];
            add.getItems().add(item(name, () -> add(new Scene3d.Node(kind, I18n.t(name)))));
        }
        add.getItems().addAll(item("3D model (.glb, .obj)...", this::addModel), item("Picture...", this::addPicture), new SeparatorMenuItem(),
                item("Sun", () -> add(new Scene3d.Node("sun", I18n.t("Sun")))), item("Lamp", () -> add(new Scene3d.Node("point", I18n.t("Lamp")))));
        HBox.setHgrow(add, Priority.ALWAYS);
        add.setMaxWidth(Double.MAX_VALUE);
        MenuButton motions = new MenuButton(I18n.t("Motion"));
        for (int i = 0; i < Scene3d.MOTIONS.length; i++) {
            final int which = i;
            motions.getItems().add(item(Scene3d.MOTIONS[i], () -> change(() -> scene.applyMotion(which, node(), start + length, fps))));
        }
        VBox left = new VBox(8, new HBox(6, add, motions), list,
                new HBox(6, tool("Duplicate", this::duplicate), tool("Delete", this::delete)));
        left.setPadding(new Insets(8));
        left.setPrefWidth(210);
        left.setMinWidth(170);

        fields.setPadding(new Insets(10));
        ScrollPane right = new ScrollPane(fields);
        right.setFitToWidth(true);
        right.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        right.setPrefWidth(290);
        right.setMinWidth(240);

        Button done = new Button(I18n.t("Done"));
        done.setDefaultButton(true);
        done.setOnAction(e -> done());
        Button cancel = new Button(I18n.t("Cancel"));
        cancel.setOnAction(e -> cancel());
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        HBox bottom = new HBox(8, sceneColor(), space, cancel, done);
        bottom.setAlignment(Pos.CENTER_RIGHT);
        bottom.setPadding(new Insets(8, 12, 10, 12));

        BorderPane middle = new BorderPane(view, tools, null, transport, null);
        SplitPane split = new SplitPane(left, middle, right);
        split.setDividerPositions(0.18, 0.75);
        SplitPane.setResizableWithParent(left, false);
        SplitPane.setResizableWithParent(right, false);
        BorderPane root = new BorderPane(split, null, null, bottom, null);

        stage = new Stage();
        stage.initModality(Modality.APPLICATION_MODAL);
        if (context instanceof Stage) stage.initOwner((Stage) context);
        stage.setTitle(I18n.t("3D scene") + " - " + clip.getClipName());
        Scene s = new Scene(root, 1120, 680);
        s.getStylesheets().add(DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());
        s.getStylesheets().add(DoubleClipsDesktop.class.getResource("/editor-studio.css").toExternalForm());
        s.addEventFilter(KeyEvent.KEY_PRESSED, this::key);
        stage.setScene(s);
        stage.setOnCloseRequest(e -> { e.consume(); cancel(); });
        stage.setOnHidden(e -> { closed = true; timer.stop(); drawer.shutdownNow(); });
        refresh();
        stage.show();
        timer.start();
    }

    private Button tool(String text, Runnable action) {
        Button b = new Button(I18n.t(text));
        b.getStyleClass().add("tool-button");
        b.setMinWidth(Region.USE_PREF_SIZE);
        b.setFocusTraversable(false);
        b.setOnAction(e -> action.run());
        return b;
    }
    private MenuItem item(String text, Runnable action) {
        MenuItem m = new MenuItem(I18n.t(text));
        m.setOnAction(e -> action.run());
        return m;
    }

    private HBox sceneColor() {
        CheckBox on = new CheckBox(I18n.t("Background colour"));
        on.setSelected(scene.background != null);
        ColorPicker color = new ColorPicker(scene.background == null ? Color.web("#202830") : Color.web(scene.background));
        color.disableProperty().bind(on.selectedProperty().not());
        Runnable set = () -> change(() -> scene.background = on.isSelected() ? hex(color.getValue()) : null);
        on.setOnAction(e -> set.run());
        color.setOnAction(e -> set.run());
        followers.add(() -> {
            on.setSelected(scene.background != null);
            if (scene.background != null) color.setValue(Color.web(scene.background));
        });
        always = new ArrayList<>(followers);
        HBox box = new HBox(8, on, color);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }
    private List<Runnable> always = new ArrayList<>();

    private static String hex(Color c) {
        return String.format("#%02X%02X%02X", Math.round(c.getRed() * 255), Math.round(c.getGreen() * 255), Math.round(c.getBlue() * 255));
    }

    private final class NodeCell extends ListCell<Scene3d.Node> {
        @Override protected void updateItem(Scene3d.Node n, boolean empty) {
            super.updateItem(n, empty);
            if (empty || n == null) { setText(null); setGraphic(null); return; }
            setText(I18n.t(n.name));
            setOpacity(n.hidden ? 0.45 : 1);
            setGraphic(null);
            if (!n.isCamera()) {
                Button eye = new Button(n.hidden ? "○" : "●");
                eye.getStyleClass().add("tool-button");
                eye.setTooltip(new Tooltip(I18n.t(n.hidden ? "Show" : "Hide")));
                eye.setOnAction(e -> change(() -> n.hidden = !n.hidden));
                setGraphic(eye);
            }
        }
    }

    // ---- changes ----

    /** One undo step of this window. */
    private void change(Runnable what) {
        begin();
        what.run();
        end();
        refresh();
    }
    private void begin() { if (saved == null) saved = scene.toJson(); }
    private void end() {
        if (saved != null && !saved.equals(scene.toJson())) {
            undo.push(saved);
            redo.clear();
            while (undo.size() > 100) undo.removeLast();
        }
        saved = null;
        undoButton.setDisable(undo.isEmpty());
        redoButton.setDisable(redo.isEmpty());
    }
    private void step(Deque<String> from, Deque<String> to) {
        if (from.isEmpty()) return;
        to.push(scene.toJson());
        scene = Scene3d.parse(from.pop());
        if (picked >= scene.nodes.size()) picked = scene.nodes.size() - 1;
        refresh();
    }

    private void add(Scene3d.Node n) {
        if (scene.nodes.size() >= Scene3d.MAX_NODES) return;
        n.name = Scene3dEdit.freeName(scene, n.name);
        if (n.isObject() && n.texture == null && !n.kind.equals("model")) n.color = new String[]{"#4C8DFF", "#FF6B4C", "#46C46A", "#FFC53D", "#B46BFF", "#FF5FA2"}[scene.nodes.size() % 6];
        change(() -> { scene.nodes.add(n); picked = scene.nodes.size() - 1; });
    }
    private void duplicate() {
        Scene3d.Node n = node();
        if (n == null || n.isCamera()) return;
        Scene3d.Node copy = scene.copy().nodes.get(picked);
        copy.name = Scene3dEdit.freeName(scene, n.name);
        change(() -> {
            scene.nodes.add(copy);
            picked = scene.nodes.size() - 1;
            if (copy.animated("px")) for (Scene3d.Key k : copy.k.get("px")) k.v += 1; else copy.setBase("px", copy.base("px") + 1);
        });
    }
    private void delete() {
        Scene3d.Node n = node();
        if (n == null || n.isCamera()) return;
        change(() -> { scene.nodes.remove(picked); picked = Math.min(picked, scene.nodes.size() - 1); });
    }

    /** Copies a file into the project's Clips folder, unless the project has it already. Null = nothing was chosen or it failed. */
    private String bring(String what, String... endings) {
        FileChooser chooser = new FileChooser();
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t(what), endings));
        File file = chooser.showOpenDialog(stage);
        if (file == null) return null;
        try {
            File clips = new File(context.getProject().getProjectPath(), "Clips");
            clips.mkdirs();
            String name = file.getName();
            int dot = name.lastIndexOf('.');
            File target = new File(clips, name);
            for (int i = 1; target.exists() && Files.mismatch(file.toPath(), target.toPath()) >= 0; i++)
                target = new File(clips, name.substring(0, dot) + " (" + i + ")" + name.substring(dot));
            if (!target.exists()) Files.copy(file.toPath(), target.toPath());
            return target.getName();
        } catch (java.io.IOException e) {
            message(I18n.f("The file couldn't be added: %s", e.getMessage()));
            return null;
        }
    }
    private void addModel() {
        String name = bring("3D model", "*.glb", "*.obj");
        if (name == null) return;
        if (picker.model(name) == null) {
            message(I18n.t("This model can't be opened. Use a .glb or .obj file, exported without compression."));
            return;
        }
        Scene3d.Node n = new Scene3d.Node("model", name.substring(0, name.lastIndexOf('.')));
        n.file = name;
        add(n);
    }
    private void addPicture() {
        String name = bring("Picture", "*.png", "*.jpg", "*.jpeg", "*.gif", "*.bmp");
        Mesh3d.Texture t = name == null ? null : picker.texture(name);
        if (t == null) { if (name != null) message(I18n.t("This picture can't be opened.")); return; }
        Scene3d.Node n = new Scene3d.Node("plane", name.substring(0, name.lastIndexOf('.')));
        n.texture = name;
        n.setBase("sx", Math.min(1f, t.w / (float) t.h));
        n.setBase("sy", Math.min(1f, t.h / (float) t.w));
        add(n);
    }
    private void message(String text) {
        if (closed) return;
        Alert a = new Alert(Alert.AlertType.INFORMATION, text);
        a.initOwner(stage);
        a.setHeaderText(null);
        a.show();
    }

    // ---- what is shown ----

    private void refresh() {
        building = true;
        list.getItems().setAll(scene.nodes);
        list.getSelectionModel().select(picked);
        building = false;
        undoButton.setDisable(undo.isEmpty());
        redoButton.setDisable(redo.isEmpty());
        buildFields();
        seek(time);
    }
    private void pick(int index) {
        picked = index;
        building = true;
        list.getSelectionModel().select(index);
        building = false;
        buildFields();
        drawKeys();
        draw();
    }

    private void buildFields() {
        fields.getChildren().clear();
        followers.clear();
        followers.addAll(always);
        Scene3d.Node n = node();
        if (n == null) return;
        TextField name = new TextField(n.name);
        Runnable rename = () -> { if (!name.getText().equals(n.name) && !name.getText().trim().isEmpty()) change(() -> n.name = name.getText().trim()); };
        name.setOnAction(e -> rename.run());
        name.focusedProperty().addListener((o, a, b) -> { if (!b && scene.nodes.contains(n)) rename.run(); });
        fields.getChildren().add(name);

        if (!n.isCamera()) {
            ColorPicker color = new ColorPicker(Color.web(n.color));
            color.setOnAction(e -> change(() -> n.color = hex(color.getValue())));
            fields.getChildren().add(row("Color", color));
        }
        if (n.isObject()) {
            Button choose = tool(n.texture == null ? "Choose..." : "Change...", () -> {
                String file = bring("Picture", "*.png", "*.jpg", "*.jpeg", "*.gif", "*.bmp");
                if (file == null) return;
                if (picker.texture(file) == null) message(I18n.t("This picture can't be opened.")); else change(() -> n.texture = file);
            });
            HBox texture = row("Texture", choose);
            if (n.texture != null) {
                texture.getChildren().add(tool("Remove", () -> change(() -> n.texture = null)));
                choose.setTooltip(new Tooltip(n.texture));
            }
            fields.getChildren().add(texture);
        }
        if (n.kind.equals("sun")) {
            CheckBox shadow = new CheckBox(I18n.t("Shadows"));
            shadow.setSelected(!Boolean.FALSE.equals(n.shadow));
            shadow.setOnAction(e -> change(() -> n.shadow = shadow.isSelected() ? null : Boolean.FALSE));
            fields.getChildren().add(shadow);
        }
        String group = "";
        for (Scene3d.Channel c : Scene3d.channels(n.kind)) {
            if (!c.group.equals(group)) {
                group = c.group;
                Label title = new Label(I18n.t(group));
                title.setStyle("-fx-font-weight: bold;");
                title.setPadding(new Insets(6, 0, 0, 0));
                fields.getChildren().add(title);
            }
            fields.getChildren().add(number(n, c));
        }
    }

    private HBox row(String label, javafx.scene.Node control) {
        Label l = new Label(I18n.t(label));
        l.getStyleClass().add("text-muted");
        l.setMinWidth(86);
        HBox h = new HBox(8, l, control);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    /** A number: slider, box, and the diamond that puts a keyframe at the moment shown. */
    private VBox number(Scene3d.Node n, Scene3d.Channel c) {
        Label label = new Label(I18n.t(c.label));
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        TextField box = new TextField();
        box.setPrefWidth(66);
        box.setMaxWidth(66);
        KeyDiamond diamond = new KeyDiamond();
        diamond.setOnMouseClicked(e -> change(() -> n.toggleKey(c.id, time, fps)));
        Button ease = tool("∿", () -> {
            int i = keyBefore(n, c.id);
            if (i < 0) return;
            Scene3d.Key k = n.k.get(c.id).get(i);
            EasingType now;
            try { now = EasingType.valueOf(k.e); } catch (RuntimeException e) { now = EasingType.LINEAR; }
            EasingPicker.show(stage, now, picked -> change(() -> k.e = picked.name()));
        });
        ease.setTooltip(new Tooltip(I18n.t("Easing")));
        Slider slider = new Slider(c.min, c.max, c.def);
        slider.setMaxWidth(Double.MAX_VALUE);
        slider.setFocusTraversable(false);
        boolean[] self = {false};
        slider.valueProperty().addListener((o, a, b) -> {
            if (self[0]) return;
            stop();
            begin();
            n.set(c.id, Math.round(b.floatValue() * 100) / 100f, time, fps);
            follow();
            draw();
            if (!slider.isPressed()) end();
        });
        slider.pressedProperty().addListener((o, a, b) -> { if (!b) { end(); drawKeys(); } });
        Runnable type = () -> {
            try {
                float v = Float.parseFloat(box.getText().trim().replace(',', '.'));
                if (Float.isFinite(v) && Math.abs(v - n.at(c.id, time)) > 0.0005f) change(() -> n.set(c.id, v, time, fps));
            } catch (NumberFormatException notANumber) { follow(); }
        };
        box.setOnAction(e -> type.run());
        box.focusedProperty().addListener((o, a, b) -> { if (!b && scene.nodes.contains(n)) type.run(); });
        followers.add(() -> {
            float v = n.at(c.id, time);
            self[0] = true;
            slider.setValue(v);
            self[0] = false;
            if (!box.isFocused()) box.setText(String.format(Locale.ROOT, "%.2f", v).replaceAll("\\.?0+$", ""));
            diamond.setState(!n.animated(c.id) ? KeyState.NONE : n.keyAt(c.id, time, fps) >= 0 ? KeyState.AT_PLAYHEAD : KeyState.ANIMATED);
            ease.setVisible(n.animated(c.id));
        });
        followers.get(followers.size() - 1).run();
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox head = new HBox(6, label, gap, ease, box, diamond);
        head.setAlignment(Pos.CENTER_LEFT);
        return new VBox(2, head, slider);
    }
    private int keyBefore(Scene3d.Node n, String id) {
        List<Scene3d.Key> keys = n.k.get(id);
        if (keys == null) return -1;
        int at = 0;
        for (int i = 0; i < keys.size(); i++) if (keys.get(i).t <= time + 0.5f / fps) at = i;
        return at;
    }
    private void follow() { for (Runnable r : new ArrayList<>(followers)) r.run(); }

    // ---- time ----

    private void seek(float t) {
        time = Math.max(start, Math.min(start + length, t));
        building = true;
        timeSlider.setValue(time);
        building = false;
        timeLabel.setText(String.format(Locale.ROOT, "%5.2f / %.2f s", time - start, length));
        follow();
        drawKeys();
        draw();
    }
    private final AnimationTimer timer = new AnimationTimer() {
        @Override public void handle(long now) {
            if (!playing) return;
            float t = playedAt + (now - playedFrom) / 1e9f;
            if (t > start + length) { playedFrom = now; playedAt = start; t = start; }
            seek(t);
        }
    };
    private void togglePlay() {
        if (playing) { stop(); return; }
        playing = true;
        playedAt = time >= start + length - 0.02f ? start : time;
        playedFrom = System.nanoTime();
        play.setText(I18n.t("Pause"));
    }
    private void stop() {
        if (!playing) return;
        playing = false;
        play.setText(I18n.t("Play"));
    }
    private void toKey(int way) {
        Scene3d.Node n = node();
        if (n == null) return;
        stop();
        float best = Float.NaN;
        for (float k : Scene3dEdit.keyTimes(n)) {
            if (way > 0 && k > time + 0.5f / fps) { best = k; break; }
            if (way < 0 && k < time - 0.5f / fps) best = k;
        }
        if (!Float.isNaN(best)) seek(best);
    }
    private void drawKeys() {
        GraphicsContext g = keyBar.getGraphicsContext2D();
        g.clearRect(0, 0, keyBar.getWidth(), keyBar.getHeight());
        Scene3d.Node n = node();
        if (n == null) return;
        g.setFill(Color.web("#ffd60a"));
        double w = keyBar.getWidth() - 16;
        for (float k : Scene3dEdit.keyTimes(n)) {
            if (k < start - 0.001f || k > start + length + 0.001f) continue;
            double x = 8 + (k - start) / length * w;
            g.fillPolygon(new double[]{x - 4, x, x + 4, x}, new double[]{6, 2, 6, 10}, 4);
        }
    }

    // ---- the picture ----

    /** x, y, width, height of the picture inside the view. */
    private double[] frame() {
        double k = Math.min((canvas.getWidth() - 16) / Math.max(1, clip.width), (canvas.getHeight() - 16) / Math.max(1, clip.height));
        double w = Math.max(2, clip.width * k), h = Math.max(2, clip.height * k);
        return new double[]{(canvas.getWidth() - w) / 2, (canvas.getHeight() - h) / 2, w, h};
    }

    private void draw() {
        paint();
        if (closed || canvas.getWidth() < 20 || canvas.getHeight() < 20) return;
        if (drawing) { drawAgain = true; return; }
        drawing = true;
        double[] f = frame();
        double dpi = stage == null ? 1 : Math.max(1, stage.getOutputScaleX()), most = playing || saved != null ? 960 : 1920, k = Math.min(dpi, most / Math.max(f[2], f[3]));
        final int w = Math.max(2, (int) (f[2] * k)), h = Math.max(2, (int) (f[3] * k));
        final String json = scene.toJson();
        final float t = time;
        drawer.execute(() -> {
            byte[] rgba;
            try { rgba = source.render(json, t, w, h); } catch (RuntimeException e) { rgba = null; }
            if (rgba != null) for (int i = 0; i < rgba.length; i += 4) {   // JavaFX wants b, g, r, a
                byte r = rgba[i];
                rgba[i] = rgba[i + 2];
                rgba[i + 2] = r;
            }
            final byte[] bgra = rgba;
            Platform.runLater(() -> {
                drawing = false;
                if (closed) return;
                if (bgra != null) {
                    if (picture == null || picture.getWidth() != w || picture.getHeight() != h) picture = new WritableImage(w, h);
                    picture.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getByteBgraInstance(), bgra, 0, w * 4);
                }
                paint();
                if (drawAgain) { drawAgain = false; draw(); }
            });
        });
    }

    private void paint() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        double[] f = frame();
        g.setFill(Color.web("#2a2c31"));
        g.fillRect(f[0], f[1], f[2], f[3]);
        g.setFill(Color.web("#24262a"));
        for (int y = 0; y * 16 < f[3]; y++) for (int x = y % 2; x * 16 < f[2]; x += 2)
            g.fillRect(f[0] + x * 16, f[1] + y * 16, Math.min(16, f[2] - x * 16), Math.min(16, f[3] - y * 16));
        if (picture != null) g.drawImage(picture, f[0], f[1], f[2], f[3]);
        Scene3d.Node n = node();
        if (n == null || playing || n.isCamera() || n.kind.equals("ambient")) return;
        // The picked thing's middle and its three directions.
        float x = n.at("px", time), y = n.at("py", time), z = n.at("pz", time);
        float[] mid = Scene3dEdit.project(scene, time, x, y, z, (float) f[2], (float) f[3]);
        if (mid == null) return;
        g.setLineWidth(2);
        float[][] axes = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
        String[] colors = {"#ff453a", "#32d74b", "#0a84ff"};
        for (int i = 0; i < 3; i++) {
            float[] end = Scene3dEdit.project(scene, time, x + axes[i][0], y + axes[i][1], z + axes[i][2], (float) f[2], (float) f[3]);
            if (end == null) continue;
            g.setStroke(Color.web(colors[i]));
            g.strokeLine(f[0] + mid[0], f[1] + mid[1], f[0] + end[0], f[1] + end[1]);
        }
        g.setFill(n.isLight() ? Color.web("#ffd60a") : Color.WHITE);
        g.fillOval(f[0] + mid[0] - 4, f[1] + mid[1] - 4, 8, 8);
    }

    private void mouse() {
        canvas.setOnMousePressed(e -> {
            canvas.requestFocus();
            stop();
            lastX = downX = e.getX();
            lastY = downY = e.getY();
            dragged = false;
            double[] f = frame();
            onThing = e.getButton() == MouseButton.PRIMARY ? Scene3dEdit.pick(scene, time, (float) (e.getX() - f[0]), (float) (e.getY() - f[1]), (float) f[2], (float) f[3], picker) : -1;
            Scene3d.Node n = node();
            if (onThing < 0 && n != null && n.isLight() && !n.kind.equals("ambient")) {   // a lamp has no body: near its dot
                float[] at = Scene3dEdit.project(scene, time, n.at("px", time), n.at("py", time), n.at("pz", time), (float) f[2], (float) f[3]);
                if (at != null && Math.hypot(at[0] + f[0] - e.getX(), at[1] + f[1] - e.getY()) < 16) onThing = picked;
            }
            if (onThing >= 0 && onThing != picked) pick(onThing);
        });
        canvas.setOnMouseDragged(e -> {
            if (!dragged && Math.hypot(e.getX() - downX, e.getY() - downY) < 3) return;
            dragged = true;
            begin();
            double[] f = frame();
            Scene3dEdit.drag(scene, onThing >= 0 ? node() : null, mode, (float) (e.getX() - lastX), (float) (e.getY() - lastY), (float) f[2], (float) f[3], time, fps);
            lastX = e.getX();
            lastY = e.getY();
            follow();
            draw();
        });
        canvas.setOnMouseReleased(e -> { if (dragged) { end(); drawKeys(); draw(); } });
        canvas.setOnScroll(e -> {
            if (e.getDeltaY() == 0) return;
            stop();
            begin();
            Scene3dEdit.zoom(scene, (float) Math.exp(-e.getDeltaY() / 400), time, fps);
            end();
            follow();
            draw();
        });
    }
    private int onThing = -1;

    private void key(KeyEvent e) {
        if (stage.getScene().getFocusOwner() instanceof TextInputControl) return;
        if (e.isShortcutDown() && e.getCode() == KeyCode.Z) { if (e.isShiftDown()) step(redo, undo); else step(undo, redo); }
        else if (e.isShortcutDown() && e.getCode() == KeyCode.Y) step(redo, undo);
        else if (e.getCode() == KeyCode.SPACE) togglePlay();
        else if (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) delete();
        else return;
        e.consume();
    }

    // ---- leaving ----

    private void done() {
        canvas.requestFocus();   // a number still being typed counts
        final String before = clip.sceneConfig, after = scene.toJson();
        stage.close();
        if (after.equals(before)) return;
        context.executePropertyChange("Edit 3D scene", () -> put(after), () -> put(before));
    }
    private void put(String config) {
        clip.sceneConfig = config;
        context.refreshTimelineUI();
        context.saveProject();
    }
    private void cancel() {
        if (!undo.isEmpty()) {
            Alert ask = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("Leave without keeping the changes to this 3D scene?"));
            ask.initOwner(stage);
            ask.setHeaderText(null);
            if (ask.showAndWait().filter(b -> b == ButtonType.OK).isEmpty()) return;
        }
        stage.close();
    }
}
