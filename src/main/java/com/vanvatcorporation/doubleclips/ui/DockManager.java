package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.google.gson.Gson;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.event.EventHandler;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.DropShadow;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Popup;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * The editor's dockable panels - media, preview, properties in a row and the timeline below or above it - the way
 * CapCut does it.
 * <ul>
 * <li>Every panel has a grip bar on top. Drag it: a ghost of the panel follows the cursor and, over the place the
 *     panel docks (the row, or the strip under or over it for the timeline), a blue zone shows where it would land.
 *     Release there to dock (or reorder) it.</li>
 * <li>Release anywhere else and the panel pops out into its own OS window - on this screen or another one - that
 *     you can move and resize freely. The other panels reflow to take the room.</li>
 * <li>A floating panel is dragged by its grip the same way: over its dock zone it shows the blue zone, release
 *     docks it. Closing its window, or double-clicking the grip, docks it back where it was. (Double-clicking a
 *     docked panel's grip pops it out.)</li>
 * <li>The layout - docked order, sizes, and every floating window's place and size - is remembered between
 *     sessions; {@link #resetAllToDefault()} (Settings) puts everything back.</li>
 * </ul>
 * A transient panel ({@link #openDismissablePanel}, the Voiceover panel) behaves differently: it opens as a window, it is
 * never saved in the layout and has no default slot - closing its window (or the X on its grip when docked) makes it
 * disappear. It can still be dragged into the row like any other panel.
 * One row panel is the "grower": it takes whatever width the others leave (the preview, or the first docked panel
 * when the preview is floating). Every other docked row panel has a resize strip on the edge facing the grower.
 */
public final class DockManager {
    private static final double MAX = Double.MAX_VALUE;
    private static final double DRAG_THRESHOLD = 6;
    private static final String HIGHLIGHT_STYLE = "-fx-background-color: rgba(74,95,255,0.28);"
            + " -fx-border-color: rgba(74,95,255,0.95); -fx-border-width: 2; -fx-background-radius: 8; -fx-border-radius: 8;";

    private static final List<DockManager> INSTANCES = new ArrayList<>();

    /**
     * On macOS a window that has an owner is shown as a CHILD window of it, and a child window lives on its owner's
     * screen only: with "Displays have separate Spaces" (the default) it is not drawn on another display at all until
     * the owner itself moves there. So a floating panel dragged to a second monitor vanished. On macOS the floating
     * windows therefore have no owner, and {@link #followMainWindow()} gives back what the owner did (stay above the
     * editor, minimise with it). Everywhere else they keep the owner.
     */
    private static final boolean MAC = System.getProperty("os.name", "").toLowerCase().contains("mac");

    // ---- what is saved ---------------------------------------------------------------------------

    private static final class PanelState {
        double size;            // docked width (row panels) or height (the timeline)
        boolean floating;
        double x, y, w, h;      // a floating window: position and content size
        int index;              // where it docks back
    }

    private static final class State {
        List<String> order = new ArrayList<>();                 // docked row panels, left to right
        Map<String, PanelState> panels = new LinkedHashMap<>();
        boolean timelineOnTop;
    }

    /** A panel plus its grip bar. Created by {@link #addPanel} / {@link #addBottomPanel}. */
    public static final class DockPanel extends VBox {
        final String title;
        final StackPane grip = new StackPane();
        final boolean bottom;               // the timeline slot instead of a middle-row slot
        final boolean grows;
        final double minSize, maxSize;      // docked width (row) or height (bottom) limits
        final double defaultSize, growMin;
        double dockedSize;
        boolean floating;
        boolean pendingFloat;               // a saved floating panel waiting for the window to be showing
        boolean dismissOnClose;             // a transient panel (Voiceover): closing it makes it disappear, see openDismissablePanel
        Runnable onDismiss;
        Stage stage;
        int lastIndex;
        // drag state
        double pressX, pressY, grabDX, grabDY;
        boolean dragging;

        DockPanel(String title, Region content, boolean bottom, double size, double minSize, double maxSize,
                  boolean grows, double growMin) {
            this.title = title;
            this.bottom = bottom;
            this.grows = grows;
            this.minSize = minSize;
            this.maxSize = maxSize;
            this.growMin = growMin;
            this.defaultSize = size;
            this.dockedSize = size;

            // The content used to carry its own size limits; the dock owns the size now.
            content.setMaxWidth(MAX);
            if (bottom) {
                content.setMinHeight(0);
                content.setPrefHeight(Region.USE_COMPUTED_SIZE);
                content.setMaxHeight(MAX);
            } else {
                content.setMinWidth(0);
                content.setPrefWidth(Region.USE_COMPUTED_SIZE);
            }
            VBox.setVgrow(content, Priority.ALWAYS);

            // A small grabber bar (editor-studio.css: it lights up and widens under the mouse)
            Region grabber = new Region();
            grabber.getStyleClass().add("dock-grabber");
            grabber.setMouseTransparent(true);
            grip.getChildren().add(grabber);
            grip.getStyleClass().add("dock-grip");
            grip.setAlignment(Pos.CENTER);
            grip.setMinHeight(14);
            grip.setPrefHeight(14);
            grip.setMaxHeight(14);
            grip.setCursor(Cursor.MOVE);
            getStyleClass().add(bottom ? "dock-panel-bottom" : "dock-panel");
            // The card inside casts a shadow, and a Region's bounds include its children's shadows: picked by bounds, this panel
            // would take the mouse from the resize strips beside it. It has no background of its own, so only its grip and card count.
            setPickOnBounds(false);
            Tooltip.install(grip, new Tooltip(I18n.t("Drag to move or pop out \u2022 double-click to float / dock")));

            getChildren().addAll(grip, content);
            if (bottom) setPrefHeight(size); else setPrefWidth(size);
        }
    }

    private final Stage mainStage;
    /** What is under the menus: the row, and the timeline under or over it. */
    private final BorderPane body = new BorderPane();
    private final HBox row;
    private final StackPane overlayRoot;
    private final EventHandler<KeyEvent> keyFilter;
    private final List<DockPanel> docked = new ArrayList<>();   // docked row panels, left to right
    private final List<DockPanel> panels = new ArrayList<>();   // every panel, in creation (= default) order
    private DockPanel bottomPanel;
    private boolean timelineOnTop, dropOnTop;
    private final Region highlight = new Region();
    private final PauseTransition saveDebounce = new PauseTransition(Duration.millis(500));
    private Popup ghost;
    private boolean dropOver;
    private int dropIndex = -1;
    private boolean closed;

    /**
     * @param mainContent the editor's BorderPane: the row and the timeline fill its center
     * @param row         the editor's middle row the docked panels live in
     * @param overlayRoot the main window's root, where the blue drop zone is drawn
     * @param keyFilter   the editor's keyboard shortcuts, also installed on every floating window
     */
    public DockManager(Stage mainStage, BorderPane mainContent, HBox row, StackPane overlayRoot, EventHandler<KeyEvent> keyFilter) {
        this.mainStage = mainStage;
        this.row = row;
        mainContent.setCenter(body);
        body.setCenter(row);
        this.overlayRoot = overlayRoot;
        this.keyFilter = keyFilter;
        highlight.setManaged(false);
        highlight.setMouseTransparent(true);
        highlight.setVisible(false);
        highlight.setStyle(HIGHLIGHT_STYLE);
        overlayRoot.getChildren().add(highlight);
        saveDebounce.setOnFinished(e -> saveLayout());
        if (MAC) followMainWindow();
        INSTANCES.add(this);
    }

    /** True while the editor is taking the keyboard focus back after its panels were raised (see {@link #followMainWindow}). */
    private boolean restoringEditorFocus;

    /** macOS: the floating windows have no owner (see {@link #MAC}); this keeps them behaving like owned ones. */
    private void followMainWindow() {
        // Clicking the editor brings its panels back in front of it, as an owned window would stay.
        mainStage.focusedProperty().addListener((o, was, focused) -> {
            if (!focused || closed || restoringEditorFocus) return;
            boolean raised = false;
            for (DockPanel p : panels) {
                if (p.floating && p.stage != null && !p.stage.isIconified()) {
                    p.stage.toFront();
                    raised = true;
                }
            }
            if (raised) {
                // On macOS toFront() makes the panel's window the KEY window too, which took the keyboard focus straight back from
                // whatever was just clicked in the editor (a text box in the properties wouldn't take the caret after the preview
                // panel had been used). Give the editor the focus back once the panels are in front; the flag keeps the focus
                // changes of this round trip from starting another one.
                restoringEditorFocus = true;
                Platform.runLater(() -> {
                    if (!closed && !mainStage.isFocused()) mainStage.requestFocus();
                    Platform.runLater(() -> restoringEditorFocus = false);
                });
            }
        });
        // ... and they minimise / come back with it.
        mainStage.iconifiedProperty().addListener((o, was, iconified) -> {
            if (closed) return;
            for (DockPanel p : panels) if (p.floating && p.stage != null) p.stage.setIconified(iconified);
        });
    }

    /** Adds a middle-row panel, docked at the right end of the row (call {@link #start()} once all are added). */
    public DockPanel addPanel(String title, Region content, double width, double minW, double maxW, boolean grows, double growMin) {
        DockPanel p = new DockPanel(title, content, false, width, minW, maxW, grows, growMin);
        installGrip(p);
        panels.add(p);
        docked.add(p);
        return p;
    }

    /** Adds the timeline slot (under the row, or over it once it was dragged there). */
    public DockPanel addBottomPanel(String title, Region content, double height, double minH, double maxH) {
        DockPanel p = new DockPanel(title, content, true, height, minH, maxH, false, 0);
        installGrip(p);
        panels.add(p);
        bottomPanel = p;
        return p;
    }

    /**
     * Opens a transient panel as a window with its content area at (x, y), w x h: a panel that is not part of the saved
     * layout and disappears when it is closed - the window's close button, or the X on its grip once it has been
     * dragged into the row. {@code onDismiss} runs whenever it goes away (also when the editor closes). Returns null
     * when {@code content} is already shown in one.
     */
    public DockPanel openDismissablePanel(String title, Region content, double w, double h, double x, double y,
                                          Runnable onDismiss) {
        for (DockPanel q : panels) if (q.dismissOnClose && q.title.equals(title)) return null;
        DockPanel p = new DockPanel(title, content, false, w, 260, 520, false, 0);
        p.dismissOnClose = true;
        p.onDismiss = onDismiss;
        p.lastIndex = docked.size();
        installGrip(p);

        Label close = new Label("\u2715");
        close.setStyle("-fx-font-size: 10px; -fx-opacity: 0.6; -fx-cursor: hand;");
        close.setPadding(new Insets(0, 8, 0, 8));
        Tooltip.install(close, new Tooltip(I18n.t("Close")));
        StackPane.setAlignment(close, Pos.CENTER_RIGHT);
        close.setOnMousePressed(e -> e.consume());                    // not the start of a grip drag
        close.setOnMouseClicked(e -> { dismissPanel(p); e.consume(); });
        p.grip.getChildren().add(close);

        panels.add(p);
        floatPanel(p, x, y, w, h, false);
        return p;
    }

    /** Makes a transient panel disappear (window closed, or removed from the row) and frees its content for reuse. */
    public void dismissPanel(DockPanel p) {
        if (p == null || !p.dismissOnClose || !panels.contains(p)) return;
        if (p.floating) releaseFloating(p);
        docked.remove(p);
        panels.remove(p);
        p.pendingFloat = false;
        p.getChildren().clear();                                       // the content can go into a new panel next time
        hideHighlight();
        layout();
        Runnable r = p.onDismiss;
        p.onDismiss = null;
        if (r != null) r.run();
    }

    /** Applies the remembered layout (if any) and builds the editor's layout. */
    public void start() {
        restoreSavedLayout();
        layout();
    }

    // ---- layout -------------------------------------------------------------------------------

    /** Rebuilds the middle row and the timeline slot from the docked panels. */
    public void layout() {
        captureSizes();
        layoutRow();
        layoutBottom();
    }

    /** Remembers the size each docked panel has right now, so a rebuild keeps what the user dragged them to. */
    private void captureSizes() {
        for (DockPanel p : panels) {
            if (p.floating || p.pendingFloat || p.getScene() == null) continue;
            double size = p.bottom ? p.getHeight() : p.getWidth();
            if (size > 50) p.dockedSize = size;
        }
    }

    private void layoutRow() {
        row.getChildren().clear();
        DockPanel grower = null;
        for (DockPanel p : docked) if (p.grows) grower = p;
        if (grower == null && !docked.isEmpty()) grower = docked.get(0);
        final DockPanel growerFinal = grower;
        int gi = docked.indexOf(grower);

        for (int i = 0; i < docked.size(); i++) {
            DockPanel p = docked.get(i);
            p.setMinHeight(Region.USE_COMPUTED_SIZE);
            p.setPrefHeight(Region.USE_COMPUTED_SIZE);
            p.setMaxHeight(MAX);
            if (p == growerFinal) {
                HBox.setHgrow(p, Priority.ALWAYS);
                p.setMinWidth(120);
                p.setMaxWidth(MAX);
            } else {
                HBox.setHgrow(p, Priority.NEVER);
                p.setMinWidth(p.minSize);
                p.setMaxWidth(p.maxSize);
            }
            p.setPrefWidth(p.dockedSize);
            row.getChildren().add(p);

            if (i < docked.size() - 1) {
                // The strip between two panels resizes whichever of them is not on the grower's side of it.
                DockPanel next = docked.get(i + 1);
                final DockPanel target = i < gi ? p : next;
                row.getChildren().add(PanelResizeHandle.horizontal(target, target == p, target.minSize, target.maxSize,
                        () -> limitFor(target, growerFinal)).onFinished(this::requestSave));
            }
        }
    }

    private void layoutBottom() {
        if (bottomPanel == null) return;
        clearBottomWrapper();
        DockPanel p = bottomPanel;
        body.setTop(null);
        body.setBottom(null);
        if (p.floating || p.pendingFloat) return;
        p.setMinWidth(0);
        p.setPrefWidth(Region.USE_COMPUTED_SIZE);
        p.setMaxWidth(MAX);
        p.setPrefHeight(p.dockedSize);
        DoubleSupplier limit = () -> body.getHeight() - 200 - PanelResizeHandle.THICKNESS;
        if (timelineOnTop) {
            body.setTop(new VBox(p, PanelResizeHandle.verticalBelow(p, p.minSize, p.maxSize, limit).onFinished(this::requestSave)));
        } else {
            body.setBottom(new VBox(PanelResizeHandle.verticalAbove(p, p.minSize, p.maxSize, limit).onFinished(this::requestSave), p));
        }
    }

    /** The timeline sits in a small wrapper (strip + panel); it must let go of the panel before the panel moves. */
    private void clearBottomWrapper() {
        for (Node n : new Node[]{body.getTop(), body.getBottom()}) if (n instanceof Pane pane) pane.getChildren().clear();
    }

    /** The widest a row panel may get right now: the others (and the grower's minimum) still need their room. */
    private double limitFor(DockPanel target, DockPanel grower) {
        double others = 0;
        for (DockPanel q : docked) if (q != target && q != grower) others += q.getWidth();
        double handles = Math.max(0, docked.size() - 1) * PanelResizeHandle.THICKNESS;
        double growerRoom = grower == null ? 0 : grower.growMin;
        return row.getWidth() - others - handles - growerRoom;
    }

    // ---- docking / floating --------------------------------------------------------------------

    /** Pops the panel out into its own OS window with its content area at (x, y), w x h. */
    private void floatPanel(DockPanel p, double x, double y, double w, double h, boolean rememberSize) {
        if (p.floating) return;
        if (!p.bottom && docked.contains(p)) p.lastIndex = docked.indexOf(p);
        if (rememberSize) p.dockedSize = p.bottom ? h : w;

        if (p.bottom) {
            p.pendingFloat = true;
        } else {
            docked.remove(p);
        }
        layout(); // lets the panel go (out of the row / the timeline wrapper)

        // A panel keeps the x/y the row gave it; as a window's root that would shift it right of the window's edge.
        p.setLayoutX(0);
        p.setLayoutY(0);
        p.setTranslateX(0);
        p.setTranslateY(0);
        p.setMinSize(p.bottom ? 320 : 180, 120);
        p.setMaxSize(MAX, MAX);
        p.setPrefSize(w, h);
        if (!p.getStyleClass().contains("editor-root")) p.getStyleClass().add("editor-root");

        Stage st = new Stage(StageStyle.UTILITY);
        if (!MAC) st.initOwner(mainStage); // on macOS an owner would pin the window to the editor's screen, see MAC
        st.setTitle(I18n.t(p.title));
        Scene sc = new Scene(p, w, h);
        if (mainStage.getScene() != null) sc.getStylesheets().addAll(mainStage.getScene().getStylesheets());
        sc.addEventFilter(KeyEvent.KEY_PRESSED, keyFilter);
        st.setScene(sc);
        st.setX(x);
        st.setY(y);
        st.setOnCloseRequest(e -> {
            e.consume();
            if (p.dismissOnClose) dismissPanel(p); else dock(p, p.lastIndex);
        });
        ChangeListener<Number> geometry = (o, a, b) -> requestSave();
        st.xProperty().addListener(geometry);
        st.yProperty().addListener(geometry);
        sc.widthProperty().addListener(geometry);
        sc.heightProperty().addListener(geometry);
        p.pendingFloat = false;
        p.floating = true;
        p.stage = st;
        st.show();
        saveLayout();
    }

    /** Lets a floating panel go: its window is hidden and the panel is free to be put somewhere else. */
    private void releaseFloating(DockPanel p) {
        Stage st = p.stage;
        p.floating = false;
        p.pendingFloat = false;
        p.stage = null;
        if (st != null) {
            st.setOnCloseRequest(null);
            if (st.getScene() != null) st.getScene().setRoot(new Region()); // frees the panel from the window's scene
            st.hide();
        }
        p.getStyleClass().remove("editor-root");
    }

    /** Docks the panel at {@code index} in the row (also used to reorder an already docked panel). */
    private void dock(DockPanel p, int index) {
        if (p.floating) releaseFloating(p);
        else if (!p.bottom) docked.remove(p);
        if (!p.bottom) docked.add(Math.max(0, Math.min(index, docked.size())), p);
        layout();
        saveLayout();
    }

    /** Is {@code window} one of the panels popped out of the editor? */
    public boolean isFloating(javafx.stage.Window window) {
        for (DockPanel p : panels) if (p.stage != null && p.stage == window) return true;
        return false;
    }

    /** Closes the floating windows (the editor is closing); their panels die with it. The layout is saved first. */
    public void shutdown() {
        if (closed) return;
        saveLayout();
        closed = true;
        for (DockPanel p : new ArrayList<>(panels)) {
            if (p.floating) releaseFloating(p);
            if (p.dismissOnClose && p.onDismiss != null) { Runnable r = p.onDismiss; p.onDismiss = null; r.run(); }
        }
        hideHighlight();
        hideGhost();
        INSTANCES.remove(this);
    }

    // ---- remembering the layout --------------------------------------------------------------------

    private void requestSave() {
        saveDebounce.playFromStart();
    }

    private void saveLayout() {
        if (closed) return;
        try {
            captureSizes();
            State st = new State();
            st.timelineOnTop = timelineOnTop;
            for (DockPanel p : docked) if (!p.dismissOnClose) st.order.add(p.title);
            for (DockPanel p : panels) {
                if (p.dismissOnClose) continue;                          // transient panels are never remembered
                PanelState s = new PanelState();
                s.size = p.dockedSize;
                s.floating = p.floating;
                s.index = p.bottom ? 0 : (docked.contains(p) ? docked.indexOf(p) : p.lastIndex);
                if (p.floating && p.stage != null && p.stage.getScene() != null) {
                    s.x = p.stage.getX();
                    s.y = p.stage.getY();
                    s.w = p.stage.getScene().getWidth();
                    s.h = p.stage.getScene().getHeight();
                }
                st.panels.put(p.title, s);
            }
            AppSettings.getInstance().setEditorLayout(new Gson().toJson(st));
        } catch (Exception ignored) {
            // A layout that can't be saved is only a missed convenience.
        }
    }

    private DockPanel byTitle(String title) {
        for (DockPanel p : panels) if (p.title.equals(title)) return p;
        return null;
    }

    private void restoreSavedLayout() {
        String json = AppSettings.getInstance().getEditorLayout();
        if (json == null || json.isBlank()) return;
        State st;
        try {
            st = new Gson().fromJson(json, State.class);
        } catch (Exception e) {
            return;
        }
        if (st == null || st.panels == null) return;
        final State saved = st;
        timelineOnTop = st.timelineOnTop;

        List<DockPanel> floats = new ArrayList<>();
        for (DockPanel p : panels) {
            PanelState s = st.panels.get(p.title);
            if (s == null) continue;
            if (s.size >= p.minSize && s.size <= 4000) p.dockedSize = Math.min(s.size, Math.max(p.maxSize, p.dockedSize));
            p.lastIndex = Math.max(0, s.index);
            if (s.floating) {
                p.pendingFloat = true;
                floats.add(p);
            }
        }

        // Docked row panels in the saved order; any panel the save doesn't know keeps its default place at the end.
        List<DockPanel> order = new ArrayList<>();
        if (st.order != null) {
            for (String title : st.order) {
                DockPanel p = byTitle(title);
                if (p != null && !p.bottom && !p.pendingFloat && !order.contains(p)) order.add(p);
            }
        }
        for (DockPanel p : panels) if (!p.bottom && !p.pendingFloat && !order.contains(p)) order.add(p);
        docked.clear();
        docked.addAll(order);

        if (floats.isEmpty()) return;
        Runnable openFloats = () -> {
            for (DockPanel p : floats) {
                PanelState s = saved.panels.get(p.title);
                double w = Math.max(240, s.w), h = Math.max(160, s.h);
                double x = s.x, y = s.y;
                // A monitor that is gone since the layout was saved: bring the window back onto the main one.
                if (Screen.getScreensForRectangle(x, y, w, h).isEmpty()) {
                    x = mainStage.getX() + 60;
                    y = mainStage.getY() + 80;
                }
                floatPanel(p, x, y, w, h, false);
            }
        };
        if (mainStage.isShowing()) {
            Platform.runLater(openFloats);
        } else {
            mainStage.showingProperty().addListener(new ChangeListener<Boolean>() {
                @Override public void changed(javafx.beans.value.ObservableValue<? extends Boolean> o, Boolean was, Boolean now) {
                    if (now) {
                        mainStage.showingProperty().removeListener(this);
                        Platform.runLater(openFloats);
                    }
                }
            });
        }
    }

    /** Settings > "Restore default layout": forgets the saved layout and puts every open editor back to the default. */
    public static void resetAllToDefault() {
        AppSettings.getInstance().setEditorLayout("");
        for (DockManager m : new ArrayList<>(INSTANCES)) m.resetToDefault();
    }

    private void resetToDefault() {
        for (DockPanel p : new ArrayList<>(panels)) if (p.dismissOnClose) dismissPanel(p);
        for (DockPanel p : panels) {
            if (p.floating) releaseFloating(p);
            p.pendingFloat = false;
            p.dockedSize = p.defaultSize;
        }
        timelineOnTop = false;
        docked.clear();
        for (DockPanel p : panels) if (!p.bottom) docked.add(p);
        row.getChildren().clear();
        layout();
        saveLayout();
    }

    // ---- dragging a grip -----------------------------------------------------------------------

    private void installGrip(DockPanel p) {
        p.grip.setOnMousePressed(e -> {
            p.pressX = e.getScreenX();
            p.pressY = e.getScreenY();
            p.dragging = false;
            if (p.floating && p.stage != null) {
                p.grabDX = e.getScreenX() - p.stage.getX();
                p.grabDY = e.getScreenY() - p.stage.getY();
            } else {
                Bounds b = p.localToScreen(p.getBoundsInLocal());
                p.grabDX = b == null ? 20 : e.getScreenX() - b.getMinX();
                p.grabDY = b == null ? 7 : e.getScreenY() - b.getMinY();
            }
            e.consume();
        });

        p.grip.setOnMouseDragged(e -> {
            if (!p.dragging) {
                if (Math.hypot(e.getScreenX() - p.pressX, e.getScreenY() - p.pressY) < DRAG_THRESHOLD) return;
                p.dragging = true;
                if (!p.floating) showGhost(p);
            }
            if (p.floating && p.stage != null) {
                p.stage.setX(e.getScreenX() - p.grabDX);
                p.stage.setY(e.getScreenY() - p.grabDY);
            } else {
                moveGhost(e.getScreenX(), e.getScreenY());
            }
            updateDropTarget(p, e.getScreenX(), e.getScreenY());
            e.consume();
        });

        p.grip.setOnMouseReleased(e -> {
            if (!p.dragging) return;
            p.dragging = false;
            finishDrag(p, e.getScreenX(), e.getScreenY());
            e.consume();
        });

        p.grip.setOnMouseClicked(e -> {
            if (e.getClickCount() != 2 || !e.isStillSincePress()) return;
            if (p.floating) {
                dock(p, p.lastIndex);
            } else {
                Bounds b = p.localToScreen(p.getBoundsInLocal());
                if (b != null) floatPanel(p, b.getMinX() + 36, b.getMinY() + 36, b.getWidth(), b.getHeight(), true);
            }
            e.consume();
        });
    }

    private void finishDrag(DockPanel p, double sx, double sy) {
        boolean over = dropOver, onTop = dropOnTop;
        int target = dropIndex;
        if (over && p.bottom) timelineOnTop = onTop;
        hideHighlight();
        if (!p.floating) {
            // Where the pop-out window will go, and how big - read before the panel leaves its slot.
            double w = p.getWidth(), h = p.getHeight();
            double gx = ghost != null ? ghost.getAnchorX() : sx - p.grabDX;
            double gy = ghost != null ? ghost.getAnchorY() : sy - p.grabDY;
            hideGhost();
            if (over) {
                dock(p, target);
            } else {
                floatPanel(p, gx, gy, w, h, true);
            }
        } else if (over) {
            dock(p, p.bottom ? 0 : target);
        }
        // a floating panel released outside its dock zone simply stays where it was dropped
    }

    // ---- the ghost (a faded picture of a docked panel being dragged) ------------------------------

    private void showGhost(DockPanel p) {
        SnapshotParameters sp = new SnapshotParameters();
        sp.setFill(Color.TRANSPARENT);
        WritableImage img = p.snapshot(sp, null);
        ImageView iv = new ImageView(img);
        iv.setPreserveRatio(true);
        iv.setFitWidth(Math.min(img.getWidth(), 420));
        iv.setOpacity(0.8);
        iv.setMouseTransparent(true);
        iv.setEffect(new DropShadow(18, Color.rgb(0, 0, 0, 0.45)));
        ghost = new Popup();
        ghost.setAutoFix(false);
        ghost.setAutoHide(false);
        ghost.setHideOnEscape(false);
        ghost.getContent().add(iv);
        ghost.show(mainStage, p.pressX - iv.getFitWidth() / 2, p.pressY - 8);
    }

    private void moveGhost(double sx, double sy) {
        if (ghost == null || ghost.getContent().isEmpty()) return;
        double w = ((ImageView) ghost.getContent().get(0)).getFitWidth();
        ghost.setAnchorX(sx - w / 2);
        ghost.setAnchorY(sy - 8);
    }

    private void hideGhost() {
        if (ghost != null) { ghost.hide(); ghost = null; }
    }

    // ---- the blue drop zone ------------------------------------------------------------------------

    /**
     * Works out where the panel would dock and lights it up: a middle-row panel over the row (the slot among the
     * other docked panels), the timeline over the lower or the upper part of the editor.
     */
    private void updateDropTarget(DockPanel p, double sx, double sy) {
        if (p.bottom) {
            updateBottomDropTarget(p, sx, sy);
            return;
        }
        Bounds rb = row.localToScreen(row.getBoundsInLocal());
        if (rb == null || !rb.contains(sx, sy)) {
            hideHighlight();
            return;
        }
        List<DockPanel> others = new ArrayList<>(docked);
        others.remove(p);
        int idx = 0;
        for (DockPanel o : others) {
            Bounds ob = o.localToScreen(o.getBoundsInLocal());
            if (ob != null && sx > (ob.getMinX() + ob.getMaxX()) / 2) idx++;
        }
        dropOver = true;
        dropIndex = idx;

        double w = Math.max(240, Math.min(p.floating ? p.getWidth() : p.dockedSize, 420));
        double x;
        if (others.isEmpty()) {
            x = rb.getMinX();
            w = rb.getWidth();
        } else if (idx == 0) {
            x = rb.getMinX();
        } else if (idx >= others.size()) {
            x = rb.getMaxX() - w;
        } else {
            Bounds nb = others.get(idx).localToScreen(others.get(idx).getBoundsInLocal());
            x = nb != null ? nb.getMinX() : rb.getMinX();
        }
        showHighlight(x, rb.getMinY(), w, rb.getHeight());
    }

    private void updateBottomDropTarget(DockPanel p, double sx, double sy) {
        Bounds mb = body.localToScreen(body.getBoundsInLocal());
        if (mb == null) { hideHighlight(); return; }
        double zoneH = Math.min(Math.max(200, p.dockedSize), mb.getHeight() * 0.5);
        boolean upper = sy <= mb.getMinY() + zoneH;
        // The grip is the timeline's own top edge: right there the drag has only begun, and it stays where it is.
        if (!mb.contains(sx, sy) || (!upper && sy < mb.getMaxY() - zoneH - 24)) {
            hideHighlight();
            return;
        }
        double top = upper ? mb.getMinY() : mb.getMaxY() - zoneH;
        dropOnTop = upper;
        dropOver = true;
        dropIndex = 0;
        showHighlight(mb.getMinX(), top, mb.getWidth(), zoneH);
    }

    private void showHighlight(double screenX, double screenY, double w, double h) {
        Point2D local = overlayRoot.screenToLocal(screenX, screenY);
        if (local == null) return;
        highlight.resizeRelocate(local.getX(), local.getY(), w, h);
        highlight.setVisible(true);
    }

    private void hideHighlight() {
        highlight.setVisible(false);
        dropOver = false;
        dropIndex = -1;
    }
}
