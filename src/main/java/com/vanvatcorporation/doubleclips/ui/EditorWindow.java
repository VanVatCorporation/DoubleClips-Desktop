package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ClipPreset;
import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.vanvatcorporation.doubleclips.AudioUtils;
import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.FFmpegEditNative;
import com.vanvatcorporation.doubleclips.data.*;
import com.vanvatcorporation.doubleclips.data.editing.*;
import com.vanvatcorporation.doubleclips.history.*;
import com.vanvatcorporation.doubleclips.ui.renderer.TimelineRenderer;
import com.vanvatcorporation.doubleclips.ProjectLibrary;
import com.vanvatcorporation.doubleclips.helper.FrameHelper;
import com.vanvatcorporation.doubleclips.helper.MediaHelper;
import com.vanvatcorporation.doubleclips.helper.IOHelper;
import com.vanvatcorporation.doubleclips.constants.Constants;
import com.vanvatcorporation.doubleclips.FFmpegEdit;
import javafx.scene.Node;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.MouseEvent;
import javafx.stage.FileChooser;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import javafx.concurrent.Task;
import javafx.stage.Modality;
import java.util.concurrent.CountDownLatch;
import javafx.application.Platform;
import java.util.ArrayList;
import java.util.List;
import javafx.animation.AnimationTimer;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import org.kordamp.ikonli.javafx.FontIcon;
import com.vanvatcorporation.doubleclips.ClipGrouping;
import org.kordamp.ikonli.materialdesign2.*;
import com.vanvatcorporation.doubleclips.history.TrimClipCommand;
import com.vanvatcorporation.doubleclips.history.MoveClipCommand;
import com.vanvatcorporation.doubleclips.history.AddClipCommand;
import com.vanvatcorporation.doubleclips.history.DeleteClipCommand;
import com.vanvatcorporation.doubleclips.history.PropertyChangeCommand;
import com.vanvatcorporation.doubleclips.history.SplitClipCommand;
import com.vanvatcorporation.doubleclips.history.CombineClipsCommand;
import com.vanvatcorporation.doubleclips.data.editing.ClipCombiner;

public class EditorWindow extends Stage implements PropertyContext, com.vanvatcorporation.doubleclips.mcp.McpEditor {
    private DockManager dock;

    private final ProjectData project;
    private Timeline timeline;
    private VideoSettings videoSettings;

    private TimelineRenderer timelineRenderer;
    /** The Source view of the preview: a file clicked in the Media tab, shown alone with its own seek bar. */
    private SourcePreview sourcePreview;
    private com.vanvatcorporation.doubleclips.ui.renderer.PreviewGizmo previewGizmo;
    private final HistoryManager historyManager = new HistoryManager();
    { historyManager.setBeforeChange(this::endTakeFromEditor); }   // an edit / undo / redo ends a running voiceover take
    private final MaskEditState maskEditState = new MaskEditState();
    private final com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews tilePreviews =
            new com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews(
                    () -> this.timelineRenderer == null ? null : this.timelineRenderer.tileClient());

    @Override
    public com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews tilePreviews() { return tilePreviews; }

    @Override
    public MaskEditState maskEditState() { return maskEditState; }

    @Override
    public void showLiveMasks(Clip clip, java.util.List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> masks) {
        timelineRenderer.showLiveMasks(clip, masks, currentTime);
    }

    @Override
    public void showLiveProperties(Clip clip, com.vanvatcorporation.doubleclips.data.editing.VideoProperties props, int keyIndex) {
        if (timelineRenderer != null) timelineRenderer.showLiveProperties(clip, props, keyIndex, currentTime);
    }

    @Override
    public void syncPreview() { timelineRenderer.syncWorker(currentTime); }
    @Override
    public void showLiveGrade(Clip clip, com.vanvatcorporation.doubleclips.ColorGrade grade) { timelineRenderer.showLiveGrade(clip, grade, currentTime); }
    @Override
    public void showLiveChromaKeys(Clip clip, java.util.List<com.vanvatcorporation.doubleclips.data.editing.ChromaKey> keys) {
        timelineRenderer.showLiveChromaKeys(clip, keys, currentTime);
    }
    @Override
    public boolean pickColorFromPreview(java.util.function.Consumer<javafx.scene.paint.Color> onPicked) {
        return timelineRenderer != null && timelineRenderer.pickColor(onPicked);
    }
    @Override
    public void cancelColorPick() { if (timelineRenderer != null) timelineRenderer.cancelColorPick(); }

    // Editor State
    private float currentTime = 0f;
    private boolean isPlaying = false;
    private boolean isPlayingInReverse = false;

    // Voiceover (see VoiceoverController): while a take is recorded the clock must not stop at the end of the timeline.
    private VoiceoverController voiceover;
    private VoiceoverLiveClip voiceLive;      // the growing temporary clip, a view only
    private int voiceLiveTrack = -1;
    private float voiceLiveStart;
    private boolean recordingPlayback;
    private boolean clockTick;                // true only while the playback timer itself moves the playhead
    private float savedPreviewSpeed = 1.0f;
    private boolean savedReverse;
    private float pixelsPerSecond = 100f; // 100px = 1s

    // ── Zoom state (see requestZoom / applyPendingZoom) ───────────────────────
    private boolean zoomApplyScheduled = false;
    private double zoomTargetPps = -1;            // -1 = no zoom pending
    private double zoomAnchorTime = 0;            // timeline time that must stay put on screen ...
    private double zoomAnchorViewportX = 0;       // ... at this x, measured from the viewport's left edge
    private boolean suppressZoomSliderListener = false;
    private javafx.animation.PauseTransition thumbnailSettleTimer;
    // Direct references instead of tracksPane.lookup("#id"), which walks the ENTIRE node tree
    // (every clip, thumbnail tile, knot ...) once per lookup.
    private final java.util.Map<Integer, Rectangle> trackBands = new java.util.HashMap<>();
    private final java.util.Map<Clip, TransitionKnot> transitionCubes = new java.util.IdentityHashMap<>();
    /** Settings > Track height. */
    private float TRACK_HEIGHT = AppSettings.getInstance().getTrackHeight();
    private final javafx.beans.value.ChangeListener<Number> trackHeightChanged = (o, was, now) -> applyTrackHeight(now.floatValue());
    /** The track headers' column. */
    private static final double TRACK_SIDEBAR_WIDTH = 150;
    private final float TRACK_SPACING = 5f;

    // Preview Options (synced from Android)
    private float previewFpsRuntime = -1f;   // -1 = uncapped
    private float previewSpeed = 1.0f;
    private boolean keepPlayingWhenClipSelected = false;
    private int thumbnailAudioBarWidth = 1;
    private int thumbnailAudioBarGap = 0;

    /** The "primary" selected clip: the one the properties panel edits (the last one clicked). Always a member of selectedClips, or null. */
    private Clip selectedClip;
    /** Every selected clip (Ctrl/Cmd+click adds to it). Insertion-ordered. */
    private final java.util.Set<Clip> selectedClips = new java.util.LinkedHashSet<>();
    private Track selectedTrack;
    /** The track the user selected on purpose (header click / menu): shown highlighted, the target of Delete / Copy / Paste. */
    private Track explicitTrack;
    private Track shownTrackSelection;          // what the headers currently show, to rebuild them only on a change
    private Clip selectedTransitionSourceClip; // clip whose endTransition cube was clicked

    // Playback engine
    private AnimationTimer playbackTimer;
    /** The playback timing line (logged every 5 s while playing): ticks and the time spent in them. */
    private long playbackReportStart, playbackWorkNanos;
    private int playbackTicks;
    private long lastTimerUpdate = 0;

    // Background operations
    private final java.util.concurrent.ExecutorService thumbnailExecutor = java.util.concurrent.Executors
            .newFixedThreadPool(
                    // each job is an ffmpeg process of its own: half the processors left none for drawing the window
                    Math.max(2, Runtime.getRuntime().availableProcessors() / 4),
                    r -> {
                        Thread t = new Thread(r, "ThumbnailGenerator");
                        t.setDaemon(true);
                        return t;
                    });

    // UI Components for logic access
    private final Label currentTimeLabel = new Label("00:00:00:00");
    private final Label durationLabel = new Label("00:00:00:00");
    private final Button playBtn = new Button();
    private final Pane tracksPane = new Pane();
    private final VBox trackHeadersContainer = new VBox(0);
    /** Track reorder: grips are shown on the track headers while this is on; dragging a grip moves that track. */
    private boolean reorderingTracks = false;
    private Button reorderTracksButton;
    private com.vanvatcorporation.doubleclips.ui.TrackReorderDrag trackDrag;
    private double trackDragStartSceneY;
    private Line playheadLine;
    private Line ghostPlayheadLine;
    private float tempTime = -1;
    private Slider zoomSlider;
    private FlowPane mediaGrid;
    // Media tab (the project's files): what is on disk, how it is shown, and the badge that counts clips using each file
    private static final class MediaEntry {
        final com.vanvatcorporation.doubleclips.ProjectLibrary.Item item;
        final MediaHelper.MediaInfo info;

        MediaEntry(com.vanvatcorporation.doubleclips.ProjectLibrary.Item item, MediaHelper.MediaInfo info) {
            this.item = item;
            this.info = info;
        }
    }
    private final List<MediaEntry> mediaEntries = new ArrayList<>();
    private final java.util.Map<String, MediaHelper.MediaInfo> mediaInfoCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Label> usageBadges = new java.util.HashMap<>();
    /** The folder (inside Clips) the Media tab shows, "" for Clips itself. A file's name is its path inside Clips ("Intro/a.mp4"). */
    private String mediaFolder = "";
    private com.vanvatcorporation.doubleclips.ProjectLibrary.Filter mediaFilter = com.vanvatcorporation.doubleclips.ProjectLibrary.Filter.ALL;
    private com.vanvatcorporation.doubleclips.ProjectLibrary.Sort mediaSort = com.vanvatcorporation.doubleclips.ProjectLibrary.Sort.NEWEST;
    private HBox mediaToolbar;
    /** The left panel's open tab, and the search field over it (empty = no search). */
    private String leftTab = "Media";
    private javafx.scene.control.TextField leftSearch;
    private String leftQuery() { return leftSearch == null ? "" : leftSearch.getText().trim(); }
    /** "Media > Folder > Sub": where the Media tab is; each part is a click back to that folder. Only shown inside a folder. */
    private HBox mediaCrumbs;
    private com.vanvatcorporation.doubleclips.ui.components.TilePreviewAnimator effectAnimator;
    private final Label toastLabel = new Label();
    private javafx.animation.SequentialTransition toastAnimation;
    private boolean usageRefreshQueued = false;
    /** How wide a full-width part of a tab is: what is visible, not the grid (that one stays as wide as its widest content once was). */
    private final javafx.beans.property.DoubleProperty libraryWidth = new javafx.beans.property.SimpleDoubleProperty(200);
    private ToggleButton mediaTab;
    /** The row of tools over a tab: only the ones that do something there (see {@link #showLeftTools}). */
    private HBox importBar, searchRow;
    private Button importBtn, assetsBtn, searchBtn;

    /** The tabs that show files of the project; files dropped on them are imported. */
    private boolean showsFiles() { return "Media".equals(leftTab) || "Audio".equals(leftTab) || "Stickers".equals(leftTab); }
    private VBox mediaDropOverlay;

    // Icons for UI
    FontIcon playIcon = new FontIcon(MaterialDesignP.PLAY);
    FontIcon pauseIcon = new FontIcon(MaterialDesignP.PAUSE);

    // --- Scroll sync & Updaters ---
    private final ScrollPane rulerScrollPane = new ScrollPane();
    private final ScrollPane tracksScrollPane = new ScrollPane();
    private final List<Runnable> propertyUpdaters = new ArrayList<>();
    private PropertyPanel propertyPanel;

    // --- Drag & Drop ---
    private static final double SNAP_THRESHOLD = 8.0;

    /** Mutable drag state — one active drag at a time. */
    private static class DragContext {
        Clip clip;
        javafx.scene.Node source;   // what was pressed: its handlers carry the drag out
        javafx.scene.input.MouseEvent last;   // the latest movement of the drag, null until it moved
        ClipNode ghost; // semi-transparent clone in tracksPane
        int currentTrackIdx;
        double dragOffsetX; // mouse X offset from clip left edge
        boolean dragging; // becomes true once mouse moves > 0 px
        boolean isNewClip; // true if dragging from media browser
        double pressSceneX, pressSceneY; // where an existing clip was pressed: a drag starts once the mouse has left this spot by the slop threshold

        // ── Group drag (existing clips) ─────────────────────────────────────
        /** Every clip that moves with this drag (the selection), including {@link #clip}. Empty for media-browser drags. */
        final List<Clip> members = new ArrayList<>();
        /** One semi-transparent ghost per member. {@link #ghost} is the grabbed clip's. */
        final java.util.Map<Clip, ClipNode> ghosts = new java.util.IdentityHashMap<>();
        int anchorTrack;          // track of the grabbed clip when the drag started
        int minMemberTrack, maxMemberTrack;
        float minMemberStart;     // earliest start among members (seconds)
        double groupWidthPx;      // from the earliest start to the latest end, at the zoom the drag started with
        double deltaPx;           // current horizontal shift of the whole group
        int deltaTrack;           // current vertical shift of the whole group, in tracks
        /** Pressed (without Ctrl/Cmd) on a clip that was already part of a multi-selection: a plain click should collapse to it. */
        boolean collapseOnRelease;
    }

    // ── Cut: Ctrl/Cmd+X copies the selection and marks it; the clips only MOVE when pasted (like a file manager) ──
    private static final double CUT_OPACITY = 0.45;
    /** Clips waiting to be moved by the next paste. Empty when no cut is pending. */
    private final java.util.Set<Clip> pendingCut = new java.util.LinkedHashSet<>();
    /** The exact clipboard text the cut wrote: if the clipboard no longer holds it, the cut is stale. */
    private String pendingCutPayload;

    // ── Marquee: click-drag on empty timeline area draws a rectangle that selects every clip it touches ──
    private static final double MARQUEE_THRESHOLD = 4.0;  // px the pointer must travel before a press becomes a marquee
    private Rectangle marqueeRect;                        // null when no marquee is being drawn
    private boolean marqueeArmed;                         // pressed on empty space; may become a marquee
    private boolean marqueeActive;                        // the rectangle is being drawn
    private boolean marqueeAdditive;                      // Ctrl/Cmd held: add to the existing selection
    private boolean marqueeJustFinished;                  // swallow the click that follows the release
    private double marqueeStartX, marqueeStartY;          // press point, tracks-pane coordinates
    private Clip marqueePrimaryBefore;                    // primary clip when the marquee started (additive mode keeps it)
    private final java.util.Set<Clip> marqueeBaseline = new java.util.LinkedHashSet<>();
    private List<Clip> marqueeLastHits = new ArrayList<>();

    /** Dashed "this track will be created" rows shown below the last track while a group is dragged past it. */
    private final java.util.Map<Integer, Rectangle> phantomBands = new java.util.HashMap<>();

    private final DragContext activeDrag = new DragContext();
    private AnimationTimer edgeScrollTimer;
    private double edgeScrollVelocity = 0; // pixels per frame to scroll horizontally
    private double edgeScrollVelocityY = 0; // pixels per frame to scroll vertically
    private double lastDragSceneX;
    private double lastDragSceneY;

    /**
     * Press and hold on the ruler: the playhead follows the mouse (wherever it is, even far outside the ruler) and only lands
     * when the button is released. {@code rulerScrubbing} = the button is down on the ruler, {@code rulerDragged} = the mouse
     * has moved far enough for it to be a drag and not a click.
     */
    private boolean rulerScrubbing;
    private boolean rulerDragged;
    private double rulerPressSceneX;
    private double rulerPressSceneY;

    private final com.vanvatcorporation.doubleclips.ReverseManager reverseManager;
    /** Makes the missing PreviewClips files (preview sound, thumbnails, and the video proxies while "Use proxy clips" is on). */
    private final com.vanvatcorporation.doubleclips.PreviewMediaManager previewMedia;

    @Override
    public void applyReverse(Clip clip) {
        if (clip == null) return;
        if (clip.isReverse) reverseManager.apply(clip);
        else reverseManager.release(clip);
    }

    public EditorWindow(ProjectData project) {
        this(project, ProjectRepository.getInstance().loadTimeline(project), ProjectRepository.getInstance().loadVideoSettings(project));
    }

    /** With what the project's files hold, read already (in the background: see DoubleClipsDesktop.openEditor). */
    public EditorWindow(ProjectData project, Timeline timeline, VideoSettings videoSettings) {
        com.vanvatcorporation.doubleclips.TextLayoutEngine.warmUp();   // before the waveforms and thumbnails start drawing
        this.project = project;
        this.setTitle(project.getProjectTitle() + " — DoubleClips");
        this.setWidth(1440);
        this.setHeight(900);
        this.setMinWidth(1024);
        this.setMinHeight(640);

        this.timeline = timeline;
        this.videoSettings = videoSettings;
        rememberVideoSettings();


        for (Clip clip : timeline.getAllClips())
        {
            clip.keyframes.reassignKeyframes(videoSettings.frameRate);
        }

        // Reversed copies of the source files (a clip with Reverse on plays a whole-file reversed copy): made in the background, and
        // looked at once the window is up (a flagged clip that has no copy yet gets one, a copy nobody uses any more is removed).
        reverseManager = new com.vanvatcorporation.doubleclips.ReverseManager(
                FFmpegEditNative.getFfmpegPath(),
                () -> new java.io.File(project.getProjectPath(), com.vanvatcorporation.doubleclips.constants.Constants.DEFAULT_CLIP_DIRECTORY),
                () -> timeline.getAllClips(),
                Platform::runLater,
                () -> { refreshTimelineUI(); saveProject(); },
                message -> System.err.println("[Reverse] " + message),
                com.vanvatcorporation.doubleclips.ClipProcessingTracker.get());
        Platform.runLater(() -> { reverseManager.syncAll(); saveProject(); });

        // Media this project only points at: held while the project is open, and the Link media dialog when some is lost.
        com.vanvatcorporation.doubleclips.MediaLinks.of(project.getProjectPath()).holdAll();
        Platform.runLater(() -> LinkMediaDialog.showIfNeeded(this, project.getProjectPath(), this::afterMediaRelinked));

        // The preview files (preview sound, thumbnails and - while "Use proxy clips" is on - the proxies) are not part of a share, and an
        // imported or older project may lack them: check on EVERY open and make what is missing in the background, shown like the
        // reversed copies. With "Use proxy clips" off no video proxy is made.
        previewMedia = new com.vanvatcorporation.doubleclips.PreviewMediaManager(
                FFmpegEditNative.getFfmpegPath(),
                () -> project.getProjectPath(),
                () -> timeline.getAllClips(),
                Platform::runLater,
                made -> { if (made) refreshTimelineUI(); },   // waveforms and tiles read the new files
                (need, why) -> {
                    System.err.println("[PreviewMedia] " + need.fileName() + ": " + why);
                    showToast(I18n.t("Couldn't prepare the preview of ") + need.fileName());
                },
                com.vanvatcorporation.doubleclips.ClipProcessingTracker.get());
        Platform.runLater(() -> previewMedia.sync(AppSettings.getInstance().isPreviewUseProxy()));

        BorderPane mainContent = new BorderPane();
        mainContent.getStyleClass().add("editor-root");

        // === Main 3-column middle section ===
        HBox centerRow = new HBox();
        centerRow.setPadding(new Insets(6, 6, 0, 6));          // a gutter: the panels read as rounded cards
        HBox.setHgrow(centerRow, Priority.ALWAYS);

        VBox leftPanel = buildLeftPanel();
        VBox previewPanel = buildPreviewPanel();
        VBox rightPanel = buildRightPanel();

        // leftPanel / previewPanel / rightPanel are docked into centerRow by the DockManager below.

        // === Bottom Timeline ===
        VBox timelineArea = buildTimelineArea();

        StackPane root = new StackPane(mainContent);

        menus = new AppMenus(this, w -> dock != null && dock.isFloating(w), root);
        menuBar = buildMenuBar();

        mainContent.setTop(new VBox(menuBar, buildTopBar()));
        mainContent.setCenter(centerRow);
        // The timeline is docked into the bottom of mainContent by the DockManager below.

        Scene scene = new Scene(root);
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, ev -> PopupGuard.hideCurrent());
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, ev -> mouseHeld = true);
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, ev -> mouseHeld = false);
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_MOVED, ev -> {
            mouseHeld = false;   // moved without a button: a release we never saw
            if (activeDrag.clip != null || activeDrag.ghost != null) dragMaybeOver();
            else if (clipHeld) releaseHeldClip();
        });
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, this::keepDragOnItsNode);
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, this::keepDragOnItsNode);
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, ev -> {
            if (ev.getButton() == javafx.scene.input.MouseButton.PRIMARY && dragOverCheck.getStatus() == javafx.animation.Animation.Status.RUNNING) finishLostDrag();
        });
        scene.getStylesheets().add(DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());
        // The editor's own look (editor-studio.css): after style.css, so its rules win. Floating panels copy both.
        scene.getStylesheets().add(DoubleClipsDesktop.class.getResource("/editor-studio.css").toExternalForm());

        javafx.event.EventHandler<javafx.scene.input.KeyEvent> shortcutFilter = event -> {
            // While the user types into any text control, every key belongs to that control: Delete / Backspace must edit the
            // text, Cmd+A / C / V / X / Z must act on the text, and Space must type a space - not run the editor's shortcut.
            if ((event.getTarget() instanceof javafx.scene.Node && isTextEntry((javafx.scene.Node) event.getTarget()))
                    || isTextEntry(scene.getFocusOwner()))
                return;
            // Settings is recording a new shortcut: it needs the raw key press, not the action bound to it.
            if (AppSettings.getInstance().isRecordingKeybind())
                return;

            // The playhead is being dragged on the ruler: Esc drops the drag (the playhead stays where it was), and the
            // other plain keys must not start playback or move things underneath it.
            if (rulerScrubbing && rulerDragged) {
                if (event.getCode() == javafx.scene.input.KeyCode.ESCAPE) {
                    cancelRulerScrub();
                    event.consume();
                    return;
                }
                if (!event.isShortcutDown() && !event.isControlDown() && !event.isMetaDown() && !event.isAltDown()) {
                    event.consume();
                    return;
                }
            }

            // The Source view is up: I / O set the in / out points, Esc goes back to the whole file
            if (sourcePreview != null && sourcePreview.handleKey(event)) {
                event.consume();
                return;
            }

            AppSettings settings = AppSettings.getInstance();

            if (matchesKeybind(settings.getSaveKeybind(), event)) {
                saveByHand();
                event.consume();
            } else if (matchesKeybind(settings.getUndoKeybind(), event)) {
                historyManager.undo();
                event.consume();
            } else if (matchesKeybind(settings.getRedoKeybind(), event)) {
                historyManager.redo();
                event.consume();
            } else if (matchesKeybind(settings.getDeleteKeybind(), event)
                    || (event.getCode() == javafx.scene.input.KeyCode.BACK_SPACE
                    && sanitizeKeybind(settings.getDeleteKeybind()).equalsIgnoreCase("DELETE"))) {
                handleDelete();
                event.consume();
            } else if (matchesKeybind(settings.getSelectAllKeybind(), event)) {
                Track onlyTrack = selectedTrackOnly();
                if (onlyTrack != null) trackActions.selectAllClips(onlyTrack);   // a track is selected: its clips first
                else selectAllClips();
                event.consume();
            } else if (matchesKeybind(settings.getTogglePlayKeybind(), event)) {
                triggerPlayAction();
                event.consume();
            } else if (matchesKeybind(settings.getCopyKeybind(), event)) {
                handleCopy();
                event.consume();
            } else if (matchesKeybind(settings.getCutKeybind(), event)) {
                handleCut();
                event.consume();
            } else if (matchesKeybind(settings.getPasteKeybind(), event)) {
                handlePaste();
                event.consume();
            } else if (matchesKeybind(settings.getUngroupKeybind(), event)) {
                handleUngroup();
                event.consume();
            } else if (matchesKeybind(settings.getGroupKeybind(), event)) {
                handleGroup();
                event.consume();
            } else if (matchesKeybind(settings.getPrevFrameKeybind(), event)) {
                if (!frameStepKeyBusy(event)) { stepFrame(-1); event.consume(); }
            } else if (matchesKeybind(settings.getNextFrameKeybind(), event)) {
                if (!frameStepKeyBusy(event)) { stepFrame(1); event.consume(); }
            }
        };
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, shortcutFilter);
        menus.alsoInWindow(scene, zoomInItem, () -> requestZoomFactor(1.4));
        menus.alsoInWindow(scene, zoomOutItem, () -> requestZoomFactor(1 / 1.4));

        // Media, preview and properties are dockable panels: drag a panel's grip to move it or pop it out into its
        // own window (floating windows get the same shortcuts). Hover a docked panel's edge to resize it.
        dock = new DockManager(this, mainContent, centerRow, root, shortcutFilter);
        dock.addPanel("Media", leftPanel, 340, 250, 720, false, 250);
        dock.addPanel("Preview", previewPanel, 640, 360, 4000, true, 360);
        dock.addPanel("Properties", rightPanel, 320, 220, 720, false, 240);
        dock.addBottomPanel("Timeline", timelineArea, 280, 160, 900);
        AppSettings.getInstance().trackHeightProperty().addListener(trackHeightChanged);
        dock.start(); // applies the layout remembered from last time (floating windows included)

        this.setScene(scene);
        this.setOnCloseRequest(e -> {
            closeWindow();
        });
        // The AI bridge works on the editor that has the focus (it only runs when the user turned MCP on).
        com.vanvatcorporation.doubleclips.mcp.McpRegistry.register(this);
        this.focusedProperty().addListener((o, was, focused) -> { if (focused) { com.vanvatcorporation.doubleclips.mcp.McpRegistry.register(this); showNewStyles(); } });
        this.addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, e -> com.vanvatcorporation.doubleclips.mcp.McpRegistry.unregister(this));

        initPlaybackTimer();
        initEdgeScrollTimer();
        OPEN.add(this);

        if (this.timeline.tracks.isEmpty()) {
            addNewTrack("Video 1");
            addNewTrack("Audio 1");
        } else {
            // Rebuild sidebar headers
            refreshTrackHeaders();
            refreshTimelineUI();
        }
    }

    private AppMenus menus;
    private MenuBar menuBar;
    private MenuItem zoomInItem, zoomOutItem;

    /** File, Edit, Insert, Clip, Playback, View (AppMenus adds Window and Help). */
    private MenuBar buildMenuBar() {
        AppSettings s = AppSettings.getInstance();
        java.util.function.BooleanSupplier any = () -> !selectedClips.isEmpty(), one = () -> selectedClips.size() == 1;
        java.util.function.BooleanSupplier pictures = () -> !pictureClips().isEmpty();
        MenuItem save = menus.item("Save", s.getSaveKeybind(), this::saveByHand);
        Menu file = AppMenus.menu("File",
                menus.item("Import media...", "Shortcut+I", () -> handleImportMedia(mediaGrid)),
                menus.item("Import clip...", null, this::importClipsFromFile),
                menus.item("Export clip...", null, any, this::exportClipsToFile),
                AppMenus.line(),
                save,
                menus.item("Versions...", null, () -> com.vanvatcorporation.doubleclips.vcs.VersionsWindow.show(this, this)),
                menus.item("Share and edit together...", null, () -> com.vanvatcorporation.doubleclips.live.ShareWindow.show(this, this)),
                AppMenus.line(),
                menus.item("Video settings...", null, this::openVideoSettings),
                menus.item("Export video...", "Shortcut+E", this::openExport));
        file.getItems().addAll(menus.settingsItems());
        file.getItems().addAll(AppMenus.line(), menus.item("Close project", "Shortcut+W", this::closeWindow));

        MenuItem undo = menus.editItem("Undo", s.getUndoKeybind(), () -> historyManager.canUndoProperty().get(), TextInputControl::undo, historyManager::undo);
        MenuItem redo = menus.editItem("Redo", s.getRedoKeybind(), () -> historyManager.canRedoProperty().get(), TextInputControl::redo, historyManager::redo);
        MenuItem cut = menus.editItem("Cut", s.getCutKeybind(), any, TextInputControl::cut, this::handleCut);
        MenuItem copy = menus.editItem("Copy", s.getCopyKeybind(), any, TextInputControl::copy, this::handleCopy);
        MenuItem paste = menus.editItem("Paste", s.getPasteKeybind(), null, TextInputControl::paste, this::handlePaste);
        MenuItem delete = menus.editItem("Delete", s.getDeleteKeybind(), null, AppMenus::deleteText, this::handleDelete);
        MenuItem selectAll = menus.editItem("Select all", s.getSelectAllKeybind(), null, TextInputControl::selectAll, this::selectAllClips);
        Menu edit = AppMenus.menu("Edit", undo, redo, AppMenus.line(), cut, copy, paste, delete, AppMenus.line(),
                menus.item("Copy keyframes", null, () -> selectedClips.size() == 1 && KeyframeClipboard.canCopy(selectedClip), this::handleCopyKeyframes),
                menus.item("Paste keyframes", null, () -> !selectedClips.isEmpty() && keyframesOnClipboard() != null, this::handlePasteKeyframes),
                AppMenus.line(), selectAll,
                menus.editItem("Deselect all", null, any, TextInputControl::deselect, this::deselectAll));

        Menu insert = AppMenus.menu("Insert",
                menus.item("Text", null, this::handleAddText),
                menus.item("3D scene", null, this::handleAddScene),
                menus.item("Track", null, () -> addNewTrack("New Track")),
                menus.item("Keyframe", null, any, this::handleAddKeyframe),
                AppMenus.line(),
                menus.item("Assets...", null, () -> openAssets(null)));

        MenuItem group = menus.item("Group", null, () -> selectedClips.size() > 1, this::handleGroup);
        MenuItem ungroup = menus.item("Ungroup", null, () -> !ClipGrouping.planUngroup(orderedSelection(), timeline.getAllClips(), gc -> gc.groupId).isEmpty(), this::handleUngroup);
        Menu clip = AppMenus.menu("Clip",
                menus.item("Split at playhead", "Shortcut+B", this::handleSplit),
                menus.item("Join clips", null, () -> selectedClips.size() == 2, this::handleJoinSelection),
                AppMenus.line(), group, ungroup, AppMenus.line(),
                menus.item("Crop / Zoom / Pan...", null, () -> selectedClip != null && pictureClips().contains(selectedClip), () -> editClipCrop(selectedClip)),
                menus.item("Motion tracking...", null, () -> selectedClips.size() == 1 && com.vanvatcorporation.doubleclips.MotionTrackApply.canFollow(selectedClip), () -> editMotionTracking(selectedClip)),
                menus.item("Freeze frame", null, () -> selectedClips.size() == 1 && FreezeFrameCommand.canFreeze(selectedClip, currentTime), this::handleFreezeFrame),
                menus.item("Reverse", null, () -> selectedClips.size() == 1 && selectedClip != null && selectedClip.type == ClipType.VIDEO, this::handleToggleReverse),
                menus.item("Mirror left / right", null, pictures, () -> handleMirror(true)),
                menus.item("Mirror top / bottom", null, pictures, () -> handleMirror(false)),
                menus.item("Rotate 90\u00B0", null, pictures, this::handleRotate90),
                AppMenus.line(),
                menus.item("Detach audio from video", null, () -> selectedClips.size() == 1 && com.vanvatcorporation.doubleclips.history.DetachAudioCommand.canDetach(selectedClip), this::handleDetachAudio));

        MenuItem play = menus.item("Play or pause", null, this::triggerPlayAction);
        MenuItem back = menus.item("Previous frame", null, () -> stepFrame(-1));
        MenuItem next = menus.item("Next frame", null, () -> stepFrame(1));
        Menu playback = AppMenus.menu("Playback", play, AppMenus.line(), back, next,
                menus.item("Go to start", null, () -> seekFromTransport(0f)),
                menus.item("Go to end", null, () -> seekFromTransport(timeline.duration)));

        zoomInItem = menus.item("Zoom in", "Shortcut+Equals", () -> requestZoomFactor(1.4));
        zoomOutItem = menus.item("Zoom out", "Shortcut+Minus", () -> requestZoomFactor(1 / 1.4));
        Menu view = AppMenus.menu("View", zoomInItem, zoomOutItem);

        // Shortcuts are the user's (Settings): the menus follow a change.
        followKeybind(s.saveKeybindProperty(), save);
        followKeybind(s.undoKeybindProperty(), undo);
        followKeybind(s.redoKeybindProperty(), redo);
        followKeybind(s.toggleCutProperty(), cut);
        followKeybind(s.toggleCopyProperty(), copy);
        followKeybind(s.togglePasteProperty(), paste);
        followKeybind(s.deleteKeybindProperty(), delete);
        followKeybind(s.selectAllKeybindProperty(), selectAll);
        followKeybind(s.groupKeybindProperty(), group);
        followKeybind(s.ungroupKeybindProperty(), ungroup);
        followKeybind(s.togglePlayKeybindProperty(), play);
        followKeybind(s.prevFrameKeybindProperty(), back);
        followKeybind(s.nextFrameKeybindProperty(), next);
        return menus.bar(file, edit, insert, clip, playback, view);
    }

    /** Weak: the settings outlive this window. */
    private void followKeybind(javafx.beans.property.StringProperty keybind, MenuItem item) {
        AppMenus.accelerator(item, keybind.get());
        javafx.beans.value.ChangeListener<String> follow = (o, was, now) -> AppMenus.accelerator(item, now);
        item.getProperties().put("doubleclips.keybind", follow);      // lives as long as the item
        keybind.addListener(new javafx.beans.value.WeakChangeListener<>(follow));
    }

    /** Media this project points at that is gone can't be exported: offers to link it first (the same dialog as on opening). */
    private void openExport() { showExport(); }

    /** Null when lost media stands in the way. */
    private ExportWindow showExport() {
        if (!com.vanvatcorporation.doubleclips.MediaLinks.of(project.getProjectPath()).lostLinks().isEmpty()) {
            LinkMediaDialog.showIfNeeded(this, project.getProjectPath(), this::afterMediaRelinked);
            if (!com.vanvatcorporation.doubleclips.MediaLinks.of(project.getProjectPath()).lostLinks().isEmpty()) {
                showToast(I18n.t("Some media is lost: link it before exporting"));
                return null;
            }
        }
        if (autoSaver.hasUnsaved()) saveProjectNow();
        return ExportWindow.show(this, project, timeline, videoSettings);
    }

    @Override public Clip getSelectedClip() { return selectedClip; }
    @Override public void editClipCrop(Clip clip) { new ClipCropDialog(this, clip).show(); }
    @Override public void editMotionTracking(Clip clip) { MotionTrackWindow.open(this, clip); }
    @Override public java.util.List<Clip> getSelectedClips() { return new java.util.ArrayList<>(selectedClips); }
    @Override public Track getSelectedTrack() { return selectedTrack; }
    @Override public Clip getSelectedTransitionSourceClip() {
        // One rule keeps the transition selection honest without hooking every way of selecting a clip: a transition and a
        // clip are never selected together, and a transition whose clips were deleted or moved apart is gone.
        if (selectedTransitionSourceClip != null
                && (selectedClip != null || getTransitionNextClip(selectedTransitionSourceClip) == null)) {
            selectedTransitionSourceClip = null;
        }
        return selectedTransitionSourceClip;
    }

    @Override public void selectTransition(Clip clipA) {
        if (clipA == null || getTransitionNextClip(clipA) == null) return;
        selectedClips.clear();
        selectedClip = null;
        selectedTransitionSourceClip = clipA;
        refreshSelectionVisuals(); // also restyles the cubes
        updatePropertiesPane();
    }

    @Override public Clip getTransitionNextClip(Clip clipA) {
        if (clipA == null || clipA.trackIndex < 0 || clipA.trackIndex >= timeline.tracks.size()) return null;
        Track track = timeline.tracks.get(clipA.trackIndex);
        return track.clips.contains(clipA) ? findTransitionNext(track, clipA) : null;
    }

    /** The clip that touches the end of {@code clip} on its track (within SNAP_TOLERANCE) - the B of its transition - or null. */
    @Override public Clip getTransitionPreviousClip(Clip clip) {
        if (timeline == null || !clip.canTransition() || clip.trackIndex < 0 || clip.trackIndex >= timeline.tracks.size()) return null;
        for (Clip c : timeline.tracks.get(clip.trackIndex).clips) {
            if (c != clip && c.canTransition() && Math.abs(clip.startTime - (c.startTime + c.duration)) <= SNAP_TOLERANCE) return c;
        }
        return null;
    }

    /** The clips of a track a transition can join, by where they start (for {@link #touchingNext}). */
    private static List<Clip> joinable(Track track) {
        List<Clip> clips = new ArrayList<>();
        for (Clip c : track.clips) if (c.canTransition()) clips.add(c);
        clips.sort((a, b) -> Float.compare(a.startTime, b.startTime));
        return clips;
    }

    /** {@link #findTransitionNext} for a whole track: {@code byStart} is {@link #joinable}, looked up instead of gone through. */
    private static Clip touchingNext(List<Clip> byStart, Clip clip) {
        if (!clip.canTransition()) return null;
        float end = clip.startTime + clip.duration;
        int low = 0, high = byStart.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (byStart.get(mid).startTime - end < -SNAP_TOLERANCE) low = mid + 1; else high = mid;
        }
        for (; low < byStart.size() && byStart.get(low).startTime - end <= SNAP_TOLERANCE; low++)
            if (byStart.get(low) != clip) return byStart.get(low);
        return null;
    }

    private Clip findTransitionNext(Track track, Clip clip) {
        if (!clip.canTransition()) return null;
        Clip next = null;
        for (Clip c : track.clips) {
            if (c == clip || !c.canTransition()) continue;
            float gap = c.startTime - (clip.startTime + clip.duration);
            if (gap >= -SNAP_TOLERANCE && gap <= SNAP_TOLERANCE) {
                if (next == null || c.startTime < next.startTime) next = c;
            }
        }
        return next;
    }
    @Override public float getCurrentTime() { return currentTime; }
    // The MCP bridge (mcp package) reads the open project through these; all are called on the JavaFX thread.
    @Override public String mcpProjectTitle() { return project.getProjectTitle(); }
    @Override public String mcpProjectPath() { return project.getProjectPath(); }
    @Override public Timeline mcpTimeline() { return timeline; }
    @Override public VideoSettings mcpVideoSettings() { return videoSettings; }
    @Override public float mcpPlayhead() { return currentTime; }
    @Override public HistoryManager mcpHistory() { return historyManager; }
    @Override public ProjectData mcpProject() { return project; }
    /** Looks at the clip once the whole change (or its undo) is through: a step of it may still be taken back. */
    @Override public void mcpMediaChanged(Clip clip) {
        Platform.runLater(() -> {
            if (!timeline.getAllClips().contains(clip)) return;
            if (clip.isReverse || clip.reversedCopy != null) applyReverse(clip);
            if (propertyPanel != null) propertyPanel.ensureCutout(clip, true);
        });
    }
    @Override public void mcpImport(com.vanvatcorporation.doubleclips.ProjectLibrary.Kind kind, String folder, java.util.function.Consumer<java.util.List<String>> done) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Import Media"));
        if (kind != null) chooser.getExtensionFilters().add(kind.chooserFilter());
        List<File> files = chooser.showOpenMultipleDialog(this);
        if (files == null || files.isEmpty()) { done.accept(null); return; }
        mcpImportFiles(files, folder, done);
    }
    private void mcpImportFiles(List<File> files, String folder, java.util.function.Consumer<java.util.List<String>> done) {
        handleImportFiles(files, mediaGrid, -1f, -1, folder, done);
    }
    private ExportWindow aiExport;
    @Override public Export mcpExport(com.vanvatcorporation.doubleclips.ExportFormat format, java.util.function.Consumer<String> ended) {
        if (aiExport != null && aiExport.isShowing()) {
            if (aiExport.isBusy()) return null;
            aiExport.close();       // done, it only still shows how the last export went
        }
        ExportWindow window = showExport();
        if (window == null) return null;
        aiExport = window;
        window.exportFor(format, ended);
        return new Export() {
            @Override public String progress() { return window.exportProgress(); }
            @Override public boolean cancel() { return window.cancelExport(); }
        };
    }
    @Override public CaptionsPanel mcpCaptions() {
        if (captionsPanel == null) captionsPanel = new CaptionsPanel(captionHost());
        return captionsPanel;
    }
    @Override public TranslatePanel mcpTranslate() {
        if (translatePanel == null) translatePanel = new TranslatePanel(translateHost());
        return translatePanel;
    }
    @Override public void mcpSettingsChanged() { Platform.runLater(this::mcpRefresh); }
    @Override public void mcpShow(float seconds) { seekFromTransport(seconds); }
    @Override public void mcpSelect(java.util.List<Clip> clips) { selectClips(clips); }
    /** An AI (or a restore/merge/pull) changed the timeline behind the editor's back: redraw everything it shows and save. */
    @Override public void mcpRefresh() { refreshAfterOutsideChange(true); }
    private void refreshAfterOutsideChange(boolean properties) {
        // the video settings came along (a version, a pull, another person): the canvas, the badges and the preview worker follow
        boolean size = shownWidth != videoSettings.videoWidth || shownHeight != videoSettings.videoHeight;
        boolean fps = shownFrameRate != videoSettings.frameRate;
        boolean stretch = shownStretch != videoSettings.isStretchToFull();
        if (size || fps || stretch) onVideoSettingsChanged(new VideoSettingsDialog.Change(size || stretch, fps, true));
        refreshTrackHeaders();
        updateCurrentClipEnd();
        refreshTimelineUI();
        if (properties || size || fps) updatePropertiesPane();
        if (timelineRenderer != null) timelineRenderer.syncWorker(currentTime);
        saveProject();
    }
    /** The video settings the window was last built for. */
    private int shownWidth, shownHeight, shownFrameRate;
    private boolean shownStretch;
    private void rememberVideoSettings() {
        shownWidth = videoSettings.videoWidth;
        shownHeight = videoSettings.videoHeight;
        shownFrameRate = videoSettings.frameRate;
        shownStretch = videoSettings.isStretchToFull();
        if (videoSettings.frameRate > 0) com.vanvatcorporation.doubleclips.Formulas.fps = videoSettings.frameRate;   // the "frame" and "fps" of formulas
    }
    private final java.util.List<Runnable> savedListeners = new java.util.ArrayList<>();
    private boolean mouseHeld;
    @Override public void mcpOnSaved(Runnable listener) { savedListeners.add(listener); }
    @Override public boolean mcpGestureRunning() { return mouseHeld; }
    @Override public void mcpLiveApplied(java.util.Set<String> clipIds) {
        refreshAfterOutsideChange(mcpSelectedClips().stream().anyMatch(c -> clipIds.contains(c.uid)));
    }
    @Override public boolean mcpCaptureFrame(float seconds, java.util.function.Consumer<javafx.scene.image.Image> out) {
        if (timelineRenderer == null) return false;
        return timelineRenderer.captureFrame(seconds, image -> {
            try { out.accept(image); }
            finally { if (!isPlaying) timelineRenderer.updateTime(currentTime, true); }   // back to the playhead (playback asks by itself)
        });
    }
    @Override public java.util.List<Clip> mcpSelectedClips() {
        java.util.List<Clip> list = new java.util.ArrayList<>(selectedClips);
        if (list.isEmpty() && selectedClip != null) list.add(selectedClip);
        return list;
    }
    @Override public float getTempTime() { return tempTime; }
    @Override public void addPropertyUpdater(Runnable updater) { propertyUpdaters.add(updater); }
    @Override public Timeline getTimeline() { return timeline; }
    @Override public VideoSettings getVideoSettings() { return videoSettings; }
    @Override public ProjectData getProject() { return project; }

    /** An edit was reported and is waiting for the end of the current event (see {@link #saveProject}). */
    private boolean savePending;
    private final AutoSaver autoSaver = new AutoSaver(this::saveInBackground,
            () -> this.mouseHeld || this.clipHeld || (this.voiceover != null && this.voiceover.isRecording()));
    private static final java.util.Set<EditorWindow> OPEN = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    static {
        // The app is told to stop from outside (the IDE's stop button, a log out): what auto-save was still waiting for is written.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (OPEN.stream().noneMatch(e -> e.autoSaver.hasUnsaved())) return;
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            try {
                Platform.runLater(() -> { saveOpenEditors(); done.countDown(); });
                if (done.await(700, java.util.concurrent.TimeUnit.MILLISECONDS)) return;
            } catch (IllegalStateException | InterruptedException ignored) { }
            // The UI thread is gone already, or hangs: nothing edits the project any more, so it can be written from here.
            for (EditorWindow e : OPEN) {
                if (!e.autoSaver.hasUnsaved()) continue;
                try { ProjectRepository.getInstance().saveTimeline(e.project, e.timeline, e.videoSettings); }
                catch (RuntimeException ignored) { }   // the file on disk is still the last whole one
            }
        }, "save-on-exit"));
    }

    /** Writes every open project that differs from its file. UI thread. */
    public static void saveOpenEditors() {
        for (EditorWindow editor : OPEN) if (editor.autoSaver.hasUnsaved()) editor.saveProjectNow();
    }

    /**
     * The project was edited: it gets saved after a while without edits, or at once while it is edited together with others. One edit used to save it several times over (the action, its refresh, the panel...), each time writing the
     * whole timeline: now every save asked for during one event is done ONCE, right after it, on the UI thread as before.
     */
    @Override
    public void saveProject() {
        autoSaver.edited();     // every one: a save in the background must know when something came after it
        if (savePending) return;
        savePending = true;
        Platform.runLater(() -> {
            if (!savePending) return;   // saved meanwhile
            if (com.vanvatcorporation.doubleclips.live.LiveSession.of(this).isOn()) { saveProjectNow(); return; }
            savePending = false;
            timeline.recalculateDuration();
            timeline.ensureIds();
            for (Runnable r : savedListeners) r.run();
        });
    }

    /** Saves at once: by hand, on closing, before an export, and when files of the project were moved or deleted. */
    public boolean saveProjectNow() {
        savePending = false;
        boolean worked = ProjectRepository.getInstance().saveTimeline(project, timeline, videoSettings);
        if (worked) autoSaver.saved();
        else saveFailed();
        for (Runnable r : savedListeners) r.run();
        return worked;
    }

    /** Auto-save: only what the project looks like now is taken here, the files are written while the user goes on. */
    private void saveInBackground() {
        if (com.vanvatcorporation.doubleclips.live.LiveSession.of(this).isOn()) { saveProjectNow(); return; }
        long edit = autoSaver.edits();
        ProjectRepository.getInstance().saveTimelineLater(project, timeline, videoSettings, worked -> Platform.runLater(() -> {
            autoSaver.written(edit, worked);
            if (!worked) saveFailed();
        }));
    }

    private void saveFailed() { showToast(I18n.t("The project couldn't be saved. Is the disk full?")); }

    private void saveByHand() {
        if (saveProjectNow()) showToast(I18n.t("Project saved"));
    }

    private void initPlaybackTimer() {
        playbackTimer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                if (lastTimerUpdate > 0) {
                    long deltaNs = now - lastTimerUpdate;
                    float deltaSec = (deltaNs / 1_000_000_000f) * previewSpeed;
                    clockTick = true;
                    long work = System.nanoTime();
                    try {
                        if (isPlayingInReverse) {
                            updateCurrentTime(currentTime - deltaSec);
                        } else {
                            updateCurrentTime(currentTime + deltaSec);
                        }
                    } finally {
                        clockTick = false;
                        playbackTicks++;
                        playbackWorkNanos += System.nanoTime() - work;
                    }
                    if (now - playbackReportStart >= 5_000_000_000L) {
                        if (playbackReportStart > 0 && playbackTicks > 0) {
                            double seconds = (now - playbackReportStart) / 1e9;
                            com.vanvatcorporation.doubleclips.manager.LoggingManager.LogToPersistentDataPath(String.format(java.util.Locale.US,
                                    "Editor playback: %.0f ticks/s, %.1f ms apart; the playhead update takes %.2f ms of that,"
                                            + " the rest is JavaFX laying out and drawing the window",
                                    playbackTicks / seconds, seconds * 1000 / playbackTicks, playbackWorkNanos / 1e6 / playbackTicks));
                        }
                        playbackReportStart = now;
                        playbackTicks = 0;
                        playbackWorkNanos = 0;
                    }
                } else {
                    playbackReportStart = now;
                    playbackTicks = 0;
                    playbackWorkNanos = 0;
                }
                lastTimerUpdate = now;
            }
        };
    }

    private void initEdgeScrollTimer() {
        edgeScrollTimer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                if ((edgeScrollVelocity == 0 && edgeScrollVelocityY == 0) || (activeDrag.ghost == null && !marqueeActive && !rulerScrubbing && trimFollow == null)) {
                    stop();
                    return;
                }

                if (trimFollow != null) {
                    scrollForTrim();
                    return;
                }

                if (edgeScrollVelocity != 0) {
                    double contentWidth = tracksPane.getWidth();
                    double viewportWidth = tracksScrollPane.getViewportBounds().getWidth();
                    double maxScrollX = contentWidth - viewportWidth;
                    if (maxScrollX > 0) {
                        double currentScrollX = tracksScrollPane.getHvalue() * maxScrollX;
                        double newScrollX = Math.max(0, Math.min(maxScrollX, currentScrollX + edgeScrollVelocity));
                        tracksScrollPane.setHvalue(newScrollX / maxScrollX);
                    }
                }

                if (edgeScrollVelocityY != 0) {
                    double contentHeight = tracksScrollPane.getContent().getBoundsInLocal().getHeight();
                    double viewportHeight = tracksScrollPane.getViewportBounds().getHeight();
                    double maxScrollY = contentHeight - viewportHeight;
                    if (maxScrollY > 0) {
                        double currentScrollY = tracksScrollPane.getVvalue() * maxScrollY;
                        double newScrollY = Math.max(0, Math.min(maxScrollY, currentScrollY + edgeScrollVelocityY));
                        tracksScrollPane.setVvalue(newScrollY / maxScrollY);
                    }
                }

                // Keep the ghost / marquee in sync with the mouse scene position as we scroll
                if (marqueeActive) updateMarquee(lastDragSceneX, lastDragSceneY);
                else if (rulerScrubbing) updateRulerScrub(lastDragSceneX, lastDragSceneY);   // the time under the mouse moves as the ruler scrolls
                else updateActiveDragGhost(lastDragSceneX, lastDragSceneY);
            }
        };
    }

    /** A trim handle is being dragged: trims to a place of the window, see {@link ClipNode.TrimScroller}. */
    private java.util.function.DoubleUnaryOperator trimFollow;

    private final ClipNode.TrimScroller trimScroller = new ClipNode.TrimScroller() {
        @Override public void trimming(double sceneX, double sceneY, java.util.function.DoubleUnaryOperator follow) {
            trimFollow = follow;
            checkRulerEdgeScroll(sceneX);   // sideways only, and at full speed with the mouse past the edge
        }
        @Override public void trimEnded() {
            trimFollow = null;
            edgeScrollVelocity = 0;
            edgeScrollTimer.stop();
        }
    };

    /** One step of the edge scroll under a trim handle. It stops where the clip can't be trimmed further. */
    private void scrollForTrim() {
        double edge = trimFollow.applyAsDouble(lastDragSceneX);
        double mouse = tracksPane.sceneToLocal(lastDragSceneX, 0).getX();
        double viewport = tracksScrollPane.getViewportBounds().getWidth();
        double before = tracksScrollPane.getHvalue() * Math.max(0, tracksPane.getWidth() - viewport);
        if (edgeScrollVelocity > 0 ? mouse - edge > 40 : edge - mouse > 40) return;

        double width = Math.max(tracksPane.getWidth(), tracksPane.getPrefWidth());
        if (edgeScrollVelocity > 0 && width < edge + 1000) {        // the same space after the last clip as refreshTimelineUI leaves
            width = edge + 2000;
            buildRuler(width);
            tracksPane.setPrefWidth(width);
            // Both panes move their value themselves when their content grows (the same place stays in view): now, not after it is set below.
            rulerScrollPane.layout();
            tracksScrollPane.layout();
        }
        double max = width - viewport;
        if (max <= 0) return;
        tracksScrollPane.setHvalue(Math.max(0, Math.min(max, before + edgeScrollVelocity)) / max);
        trimFollow.applyAsDouble(lastDragSceneX);
    }

    /** Files dragged in from outside left the timeline or were dropped: their ghost and its line go. */
    private void endFileDrag() {
        if (activeDrag.ghost == null && !ghostPlayheadLine.isVisible()) return;
        ghostPlayheadLine.setVisible(false);
        tempTime = -1;
        updatePlayheadPosition();
        if (activeDrag.ghost != null) {
            tracksPane.getChildren().remove(activeDrag.ghost);
            activeDrag.ghost = null;
        }
    }

    private void updateActiveDragGhost(double sceneX, double sceneY) {
        if (activeDrag.ghost == null) return;

        javafx.geometry.Point2D local = tracksPane.sceneToLocal(sceneX, sceneY);

        // Media-browser drag: a single new clip, always lands on an existing track.
        if (activeDrag.isNewClip || activeDrag.members.isEmpty()) {
            double rawX = local.getX() - activeDrag.dragOffsetX;
            double clampedX = Math.max(0, rawX);

            double ghostW = activeDrag.ghost.getPrefWidth();
            double snappedX = applySnap(clampedX, ghostW, activeDrag.currentTrackIdx);
            activeDrag.ghost.setLayoutX(snappedX);

            activeDrag.currentTrackIdx = trackIdxFromLocalY(local.getY());
            activeDrag.ghost.setLayoutY(activeDrag.currentTrackIdx * (TRACK_HEIGHT + TRACK_SPACING) + 3);
            return;
        }

        // Existing clips: the whole selection moves as one group (see ClipGroupMath for the rules).
        double rowH = TRACK_HEIGHT + TRACK_SPACING;
        double groupLeftPx = activeDrag.minMemberStart * pixelsPerSecond;

        // Horizontal: where the grabbed clip wants to be, applied to the whole group, never before time 0.
        double wantedGrabbedX = local.getX() - activeDrag.dragOffsetX;
        double dxPx = wantedGrabbedX - activeDrag.clip.startTime * pixelsPerSecond;
        dxPx = ClipGroupMath.clampTimeDeltaPx(dxPx, groupLeftPx);

        // Vertical: relative to the track the grabbed clip started on. Stops at the top, may run past the bottom.
        int pointerTrack = ClipGroupMath.rawTrackFromY(local.getY(), rowH);
        int dTrack = ClipGroupMath.clampTrackDelta(pointerTrack - activeDrag.anchorTrack,
                activeDrag.minMemberTrack, activeDrag.maxMemberTrack, timeline.tracks.size());

        // Snap the group's outer edges (not just the grabbed clip) to the playhead / neighbouring clips.
        double snappedLeft = applySnap(groupLeftPx + dxPx, activeDrag.groupWidthPx, activeDrag.anchorTrack + dTrack);
        dxPx = ClipGroupMath.clampTimeDeltaPx(snappedLeft - groupLeftPx, groupLeftPx);

        activeDrag.deltaPx = dxPx;
        activeDrag.deltaTrack = dTrack;
        activeDrag.currentTrackIdx = activeDrag.anchorTrack + dTrack;

        for (Clip m : activeDrag.members) {
            ClipNode g = activeDrag.ghosts.get(m);
            if (g == null) continue;
            g.setLayoutX(m.startTime * pixelsPerSecond + dxPx);
            g.setLayoutY((m.trackIndex + dTrack) * rowH + 3);
        }

        updatePhantomTracks(ClipGroupMath.lowestTrackAfterMove(activeDrag.maxMemberTrack, dTrack));
    }

    /**
     * While a group is dragged past the last track, show the blank rows it would land on (and make the
     * scrollable area tall enough to see them). The real tracks are only created when the group is dropped.
     */
    private void updatePhantomTracks(int lowestTrack) {
        double rowH = TRACK_HEIGHT + TRACK_SPACING;
        int rows = Math.max(timeline.tracks.size(), lowestTrack + 1);
        tracksPane.setPrefHeight(rows * rowH);

        for (int i = timeline.tracks.size(); i < rows; i++) {
            Rectangle band = phantomBands.get(i);
            if (band == null || band.getParent() != tracksPane) {
                band = new Rectangle(0, i * rowH, tracksPane.getPrefWidth(), TRACK_HEIGHT);
                band.getStyleClass().add(i % 2 == 0 ? "track-band-even" : "track-band-odd");
                band.setOpacity(0.45);
                band.setMouseTransparent(true);
                tracksPane.getChildren().add(0, band);
                phantomBands.put(i, band);
            } else {
                band.setWidth(tracksPane.getPrefWidth());
            }
        }
        // Rows the group no longer reaches (pointer moved back up) disappear again.
        phantomBands.entrySet().removeIf(en -> {
            if (en.getKey() >= rows || en.getKey() < timeline.tracks.size()) {
                tracksPane.getChildren().remove(en.getValue());
                return true;
            }
            return false;
        });
    }

    private void clearPhantomTracks() {
        for (Rectangle band : phantomBands.values()) tracksPane.getChildren().remove(band);
        phantomBands.clear();
    }

    /** Settings > Editing > "Edge scroll speed": 1 = normal. */
    private static double edgeScrollFactor() {
        return com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().getEdgeScrollSpeed() / 100.0;
    }

    private void checkEdgeScroll(double sceneX, double sceneY) {
        lastDragSceneX = sceneX;
        lastDragSceneY = sceneY;

        if (activeDrag.ghost == null && !marqueeActive) {
            edgeScrollVelocity = 0;
            edgeScrollVelocityY = 0;
            edgeScrollTimer.stop();
            return;
        }

        javafx.geometry.Point2D viewportPoint = tracksScrollPane.sceneToLocal(sceneX, sceneY);
        double vx = viewportPoint.getX();
        double vy = viewportPoint.getY();
        double vw = tracksScrollPane.getViewportBounds().getWidth();
        double vh = tracksScrollPane.getViewportBounds().getHeight();

        double threshold = 60.0;
        double chosen = edgeScrollFactor();
        double maxSpeed = 12.0 * chosen; // pixels per frame

        if (vx < threshold && vx > -threshold) { // Mouse is near left edge
            double intensity = (threshold - Math.max(0, vx)) / threshold;
            edgeScrollVelocity = -maxSpeed * intensity;
        } else if (vx > vw - threshold && vx < vw + threshold) { // Mouse is near right edge
            double intensity = (threshold - Math.max(0, vw - vx)) / threshold;
            edgeScrollVelocity = maxSpeed * intensity;
        } else {
            edgeScrollVelocity = 0;
        }

        // Vertical: lets a group be dragged down to the blank rows below the last track
        // (or back up) when the track list is taller than the viewport.
        double thresholdY = 40.0;
        double maxSpeedY = 10.0 * chosen;
        if (vy < thresholdY && vy > -thresholdY) {
            edgeScrollVelocityY = -maxSpeedY * (thresholdY - Math.max(0, vy)) / thresholdY;
        } else if (vy > vh - thresholdY && vy < vh + thresholdY) {
            edgeScrollVelocityY = maxSpeedY * (thresholdY - Math.max(0, vh - vy)) / thresholdY;
        } else {
            edgeScrollVelocityY = 0;
        }

        if (edgeScrollVelocity != 0 || edgeScrollVelocityY != 0) edgeScrollTimer.start();
        else edgeScrollTimer.stop();
    }

    /**
     * The edge scroll of a ruler scrub, like the one of a clip drag, but it keeps going at full speed while the mouse is far
     * outside the timeline (a scrub is meant to be thrown way past the edge) and never scrolls vertically.
     */
    private void checkRulerEdgeScroll(double sceneX) {
        lastDragSceneX = sceneX;
        double vx = tracksScrollPane.sceneToLocal(sceneX, 0).getX();
        double vw = tracksScrollPane.getViewportBounds().getWidth();
        double threshold = 60.0;
        double maxSpeed = 14.0 * edgeScrollFactor(); // pixels per frame

        if (vx < threshold) {                       // near, or beyond, the left edge
            edgeScrollVelocity = -maxSpeed * Math.min(1.0, (threshold - vx) / threshold);
        } else if (vx > vw - threshold) {           // near, or beyond, the right edge
            edgeScrollVelocity = maxSpeed * Math.min(1.0, (threshold - (vw - vx)) / threshold);
        } else {
            edgeScrollVelocity = 0;
        }
        edgeScrollVelocityY = 0;

        if (edgeScrollVelocity != 0) edgeScrollTimer.start();
        else edgeScrollTimer.stop();
    }

    private void triggerPlayAction()
    {
        if (sourcePreview != null && sourcePreview.isActive()) {   // the Source view is up: Space plays / pauses the file
            sourcePreview.togglePlay();
            return;
        }
        if (voiceover != null && voiceover.isRecording()) {   // Space / the play button ends the take
            voiceover.stopFromEditor();
            return;
        }
        if (isPlaying) {
            stopPlayback();
            playBtn.setGraphic(playIcon);
        } else {
            startPlayback();
            playBtn.setGraphic(pauseIcon);
        }
    }
    private void startPlayback() {
        if (isPlaying)
            return;
        if (sourcePreview != null && sourcePreview.isActive()) sourcePreview.showProject();   // the project plays: back to it
        endRulerScrub();   // a hover scrub over the ruler stops being shown: playback follows the playhead
        isPlaying = true;
        lastTimerUpdate = System.nanoTime();
        playbackTimer.start();
        // Update play/pause button icon if needed

        double playheadX = currentTime * pixelsPerSecond;
        double contentWidth = tracksPane.getWidth();
        double viewportWidth = tracksScrollPane.getViewportBounds().getWidth();
        double hValue = tracksScrollPane.getHvalue();
        double scrollX = hValue * (contentWidth - viewportWidth);

        // If playhead is not visible or "away", snap to 0.25 position
        if (playheadX < scrollX || playheadX > scrollX + viewportWidth) {
            double targetScrollX = Math.max(0, playheadX - viewportWidth * 0.25);
            double maxScrollX = contentWidth - viewportWidth;
            if (maxScrollX > 0) {
                tracksScrollPane.setHvalue(Math.min(1.0, targetScrollX / maxScrollX));
            }
        }
    }

    private void stopPlayback() {
        if (!isPlaying)
            return;
        if (recordingPlayback) {              // any pause, from anywhere, ends the voiceover take; it calls back here
            endTakeFromEditor();
            if (recordingPlayback) recordingPlayback = false;   // no take was running: do not stay stuck
            if (!isPlaying) return;           // the take's end already stopped the clock
        }
        isPlaying = false;
        playbackTimer.stop();
        lastTimerUpdate = 0;

        // The clock runs between frames; a paused playhead sits on the frame that was showing.
        if (currentTime < timeline.duration) currentTime = floorToFrame(currentTime);
        currentTimeLabel.setText(formatTimecode(currentTime));
        updatePlayheadPosition();

        // Notify the renderer that we have paused
        if (timelineRenderer != null) {
            timelineRenderer.updateTime(currentTime, true);
        }
    }

    @Override
    public void updateCurrentTime(float newTime) {
        if (recordingPlayback && !clockTick) endTakeFromEditor();   // scrubbing / seeking during a take ends it
        this.currentTime = Math.max(0, newTime);
        currentTimeLabel.setText(formatTimecode(currentTime));

        // Update playhead position
        updatePlayheadPosition();

        if (timelineRenderer != null) {
            // Reverse need to be track back => seeking
            // non-playing, is in fact => seeking
            // previewSpeed != normal speed, indeed => seeking
            // The sound plays on at other preview speeds (time-stretched, pitch kept, like iOS); only reverse and paused seeks scrub it.
            boolean audioPlays = isPlaying && !isPlayingInReverse
                    && com.vanvatcorporation.doubleclips.ui.renderer.AudioEngine.playsContinuously(previewSpeed);
            timelineRenderer.updateTime(currentTime, (isPlayingInReverse || !isPlaying || previewSpeed != 1.0f),
                    audioPlays, isPlaying ? previewSpeed : 1f);
        }
        if (previewGizmo != null) previewGizmo.refresh();
        refreshKeyframeKnotHighlight();
        refreshSliceTool();

//        // Dynamically update property panel fields
//        propertyUpdaters.forEach(Runnable::run);

        // Auto-scroll if playing
        if (isPlaying) {
            double playheadX = currentTime * pixelsPerSecond;
            double contentWidth = tracksPane.getWidth();
            double viewportWidth = tracksScrollPane.getViewportBounds().getWidth();
            double hValue = tracksScrollPane.getHvalue();
            double scrollX = hValue * (contentWidth - viewportWidth);

            if (playheadX - scrollX > viewportWidth * 0.8) {
                // Scroll to keep playhead at 0.8 mark
                double targetScrollX = playheadX - viewportWidth * 0.8;
                double maxScrollX = contentWidth - viewportWidth;
                if (maxScrollX > 0) {
                    tracksScrollPane.setHvalue(Math.min(1.0, targetScrollX / maxScrollX));
                }
            }

            if (!recordingPlayback && ((currentTime >= timeline.duration) || (currentTime <= 0f && isPlayingInReverse))) {
                currentTime = isPlayingInReverse ? timeline.duration : 0f;
                stopPlayback();
            }
        }
    }

    /** The hover scrub over the ruler ends: the ghost line goes and the preview / time go back to the playhead. */
    private void endRulerScrub() {
        ghostPlayheadLine.setVisible(false);
        if (tempTime < 0) return;   // nothing was being shown
        tempTime = -1;
        currentTimeLabel.setText(formatTimecode(currentTime));
        updatePlayheadPosition();
        if (timelineRenderer != null) {
            timelineRenderer.updateTime(currentTime, !isPlaying);
        }
    }

    private void updatePlayheadPosition() {
        if (playheadLine == null || tracksScrollPane == null || tracksPane == null)
            return;

        double contentWidth = tracksPane.getWidth();
        double viewportWidth = tracksScrollPane.getViewportBounds().getWidth();
        double hValue = tracksScrollPane.getHvalue();

        // scrollX is the pixel offset of the left edge of the viewport. The scroll pane moves its content by the pane's own width:
        // the bounds would also count clips and shadows that stick out of it, and the line would drift from the clips.
        double scrollX = hValue * Math.max(0, contentWidth - viewportWidth);


        // Dynamically update property panel fields
        propertyUpdaters.forEach(Runnable::run);

        // Position relative to viewport left edge
        // While playing the clock is between frames: draw the line on the frame being shown, like the preview.
        float shownTime = (rulerScrubbing && rulerDragged && tempTime >= 0) ? tempTime   // being dragged on the ruler: it follows the mouse
                : isPlaying ? floorToFrame(currentTime) : currentTime;
        playheadLine.setTranslateX(shownTime * pixelsPerSecond - scrollX);

        if (tempTime >= 0) {
            ghostPlayheadLine.setTranslateX(tempTime * pixelsPerSecond - scrollX);
        }
    }

    void updateCurrentClipEnd() {
        float totalSeconds = 0;
        // 🧠 Recalculate max right edge of all clips in all tracks
        for (Track trackCpn : timeline.tracks) {
            for (int i = 0; i < trackCpn.clips.size(); i++) {
                Clip child = trackCpn.clips.get(i);
                if (child != null) { // It's a clip
                    if (totalSeconds < child.getStartTime() + child.getDuration()) {
                        totalSeconds = child.getStartTime() + child.getDuration();
                    }
                }
            }
        }

        durationLabel.setText(formatTimecode(totalSeconds));
        timeline.duration = totalSeconds;
    }

    private String formatTimecode(float seconds) {
        int h = (int) (seconds / 3600);
        int m = (int) ((seconds % 3600) / 60);
        int s = (int) (seconds % 60);
        int fps = rulerFps();
        // floor to the frame the time is in (the epsilon keeps 2.4999999 s at 30 fps in frame 15, not 14)
        int f = Math.min(fps - 1, (int) Math.floor((seconds - Math.floor(seconds)) * fps + 1e-4));
        return String.format("%02d:%02d:%02d:%02d", h, m, s, f);
    }

    /**
     * True when {@code node} is a text control, or sits inside one: the editable Spinner or ComboBox that owns a text field
     * (the key event may be targeted at the Spinner itself rather than at its inner editor, which a plain
     * "target instanceof TextInputControl" test misses - that is how Delete in the Duration box used to delete the selected clip).
     */
    private static boolean isTextEntry(javafx.scene.Node node) {
        for (javafx.scene.Node n = node; n != null; n = n.getParent()) {
            if (n instanceof javafx.scene.control.TextInputControl) return true;
            if (n instanceof javafx.scene.control.Spinner && ((javafx.scene.control.Spinner<?>) n).isEditable()) return true;
            if (n instanceof javafx.scene.control.ComboBox && ((javafx.scene.control.ComboBox<?>) n).isEditable()) return true;
        }
        return false;
    }

    /** True when {@code event} is the shortcut stored in {@code binding} ("Shortcut+C", "DELETE", "Meta+Shift+Z" ...). */
    private boolean matchesKeybind(String binding, javafx.scene.input.KeyEvent event) {
        String b = sanitizeKeybind(binding);
        if (b.isEmpty()) return false;
        try {
            return javafx.scene.input.KeyCombination.valueOf(b).match(event);
        } catch (Exception e) {
            return event.getCode().name().equalsIgnoreCase(b);
        }
    }

    private String sanitizeKeybind(String keybind) {
        if (keybind == null) return "";
        return keybind.replace("Cmd+", "Meta+").replace("Control+", "Ctrl+");   // "Ctrl" is the name KeyCombination knows
    }

    private ProcessingBadge processingBadge;
    private Runnable processingListener;
    private final java.util.concurrent.atomic.AtomicBoolean processingRefreshQueued = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Follows the processing tracker (a clip feature being pre-processed): the preview badge, the clip labels on the timeline and
     * the Motion tab's "Processing xx%" line are redrawn. Jobs report from worker threads and often, so the redraws are
     * coalesced into one FX-thread run at a time.
     */
    private void startProcessingWatch() {
        if (processingListener != null) return;
        processingListener = () -> {
            if (!processingRefreshQueued.compareAndSet(false, true)) return;
            Platform.runLater(() -> {
                processingRefreshQueued.set(false);
                refreshProcessingViews();
            });
        };
        com.vanvatcorporation.doubleclips.ClipProcessingTracker.get().addListener(processingListener);
    }

    private void refreshProcessingViews() {
        if (processingBadge != null) processingBadge.refresh();
        for (Clip clip : timeline.getAllClips()) {
            if (clip.viewRef instanceof ClipNode cn) cn.refreshLabels();
        }
        if (propertyPanel != null) propertyPanel.refreshProcessing();
    }

    /** Some lost media was linked again: the clips, the Media tab and the preview files catch up. */
    private void afterMediaRelinked() {
        if (previewMedia != null) previewMedia.sync(AppSettings.getInstance().isPreviewUseProxy());
        if (mediaGrid != null) loadMediaGrid(mediaGrid);
        refreshTimelineUI();
        saveProject();
        if (timelineRenderer != null) timelineRenderer.syncWorker(currentTime);
    }

    private void closeWindow() {
        com.vanvatcorporation.doubleclips.live.LiveSession.of(this).editorClosing();   // saves a version and says goodbye, while everything is still there
        com.vanvatcorporation.doubleclips.MediaLinks.close(project.getProjectPath());   // the held files are let go
        if (reverseManager != null) reverseManager.shutdown();
        if (previewMedia != null) previewMedia.destroy();
        if (processingListener != null) {
            com.vanvatcorporation.doubleclips.ClipProcessingTracker.get().removeListener(processingListener);
            processingListener = null;
        }
        if (voiceover != null) voiceover.shutdown();   // before the dock goes: a running take is dropped, not turned into a clip
        AppSettings.getInstance().trackHeightProperty().removeListener(trackHeightChanged);
        if (dock != null) dock.shutdown();
        stopPlayback();
        saveProjectNow();
        autoSaver.close();
        OPEN.remove(this);
        if (sourcePreview != null) sourcePreview.shutdown();
        if (timelineRenderer != null) timelineRenderer.shutdown();
        DoubleClipsDesktop.getInstance().closeEditor(this);
    }

    // ====================================================================
    // PREVIEW OPTIONS POPUP
    // ====================================================================
    private static String previewQualityName(String quality) {
        return switch (quality) {
            case "full" -> I18n.t("Full quality");
            case "medium" -> I18n.t("Medium quality");
            case "low" -> I18n.t("Low quality");
            default -> I18n.t("High quality");
        };
    }

    private String previewQualityNote(String quality) {
        int edge = AppSettings.previewMaxEdge(quality, Math.max(videoSettings.videoWidth, videoSettings.videoHeight));
        return switch (quality) {
            case "full" -> I18n.t("The project's own resolution");
            case "medium" -> I18n.f("Up to %s px, smoother playback", String.valueOf(edge));
            case "low" -> I18n.f("Up to %s px, smoothest playback", String.valueOf(edge));
            default -> I18n.f("Up to %s px, smooth playback", String.valueOf(edge));
        };
    }

    private javafx.stage.Popup buildPreviewOptionsPopup() {
        javafx.stage.Popup popup = new javafx.stage.Popup();
        popup.setAutoHide(true);

        VBox panel = new VBox(10);
        panel.setPadding(new Insets(14, 16, 14, 16));
        panel.setStyle(
            "-fx-background-color: -color-bg-subtle; " +
            "-fx-background-radius: 8; " +
            "-fx-border-color: -color-border-default; " +
            "-fx-border-radius: 8; " +
            "-fx-border-width: 1; " +
            "-fx-effect: dropshadow(gaussian, rgba(0,0,0,0.35), 12, 0, 0, 4);"
        );
        panel.setPrefWidth(260);

        Label title = new Label(I18n.t("Preview Options"));
        title.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");

        // ── Separator helper ──────────────────────────────────────────────
        javafx.scene.control.Separator sep1 = new javafx.scene.control.Separator();
        javafx.scene.control.Separator sep2 = new javafx.scene.control.Separator();



        // ── Playback FPS - Speed Correlation ──────────────────────────────────────────────
        float activeFps = previewFpsRuntime == -1f ? videoSettings.frameRate : previewFpsRuntime;


        // ── Preview FPS ───────────────────────────────────────────────────
        HBox fpsRow = new HBox(8);
        fpsRow.setAlignment(Pos.CENTER_LEFT);
        Label fpsLabel = new Label(I18n.t("Playback FPS:"));
        fpsLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        fpsLabel.setPrefWidth(130);
        javafx.scene.control.Spinner<Double> fpsSpinner = new javafx.scene.control.Spinner<>(
            new javafx.scene.control.SpinnerValueFactory.DoubleSpinnerValueFactory(-1, Double.MAX_VALUE, activeFps, 1)
        );
        fpsSpinner.setEditable(true);
        fpsSpinner.setPrefWidth(90);
        fpsSpinner.valueProperty().addListener((obs, o, n) -> previewFpsRuntime = n.floatValue());
        Label fpsHint = new Label(I18n.t("(-1 = original)"));
        fpsHint.setStyle("-fx-text-fill: -color-fg-subtle; -fx-font-size: 10px;");
        fpsRow.getChildren().addAll(fpsLabel, fpsSpinner);

        // ── Playback Speed ────────────────────────────────────────────────
        HBox speedRow = new HBox(8);
        speedRow.setAlignment(Pos.CENTER_LEFT);
        Label speedLabel = new Label(I18n.t("Playback speed:"));
        speedLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        speedLabel.setPrefWidth(130);
        javafx.scene.control.Spinner<Double> speedSpinner = new javafx.scene.control.Spinner<>(
            new javafx.scene.control.SpinnerValueFactory.DoubleSpinnerValueFactory(0.1, Double.MAX_VALUE, previewSpeed, 0.25)
        );
        speedSpinner.setEditable(true);
        speedSpinner.setPrefWidth(90);
//        speedSpinner.valueProperty().addListener((obs, o, n) -> previewSpeed = n.floatValue());
        speedRow.getChildren().addAll(speedLabel, speedSpinner);


        // ── Playback FPS - Speed Correlation ───────────────────────────────

        // Listener for FPS -> Updates Speed
        fpsSpinner.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (fpsSpinner.isFocused() && newVal != null) {
                double newSpeed = newVal / videoSettings.frameRate;
                speedSpinner.getValueFactory().setValue(newSpeed);
                previewFpsRuntime = newVal.floatValue();
                previewSpeed = (float) newSpeed;
            }
        });

        // Listener for Speed -> Updates FPS
        speedSpinner.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (speedSpinner.isFocused() && newVal != null) {
                double newFps = newVal * videoSettings.frameRate;
                fpsSpinner.getValueFactory().setValue(newFps);
                previewSpeed = newVal.floatValue();
                previewFpsRuntime = (float) newFps;
            }
        });

        // ── Reverse Playback toggle ────────────────────────────────────────
        HBox reverseRow = new HBox(8);
        reverseRow.setAlignment(Pos.CENTER_LEFT);
        Label reverseLabel = new Label(I18n.t("Reverse playback:"));
        reverseLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        reverseLabel.setPrefWidth(160);
        CheckBox reverseCheck = new CheckBox();
        reverseCheck.setSelected(isPlayingInReverse);
        reverseCheck.selectedProperty().addListener((obs, o, n) -> isPlayingInReverse = n);
        reverseRow.getChildren().addAll(reverseLabel, reverseCheck);

        // ── Keep playing when clip selected ───────────────────────────────
        HBox keepRow = new HBox(8);
        keepRow.setAlignment(Pos.CENTER_LEFT);
        Label keepLabel = new Label(I18n.t("Keep playing on select:"));
        keepLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        keepLabel.setPrefWidth(160);
        CheckBox keepCheck = new CheckBox();
        keepCheck.setSelected(keepPlayingWhenClipSelected);
        keepCheck.selectedProperty().addListener((obs, o, n) -> keepPlayingWhenClipSelected = n);
        keepRow.getChildren().addAll(keepLabel, keepCheck);

        // ── Audio bar width ───────────────────────────────────────────────
        HBox audioWidthRow = new HBox(8);
        audioWidthRow.setAlignment(Pos.CENTER_LEFT);
        Label audioWidthLabel = new Label(I18n.t("Audio bar width:"));
        audioWidthLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        audioWidthLabel.setPrefWidth(130);
        javafx.scene.control.Spinner<Integer> audioWidthSpinner = new javafx.scene.control.Spinner<>(
            new javafx.scene.control.SpinnerValueFactory.IntegerSpinnerValueFactory(1, 32, thumbnailAudioBarWidth, 1)
        );
        audioWidthSpinner.setEditable(true);
        audioWidthSpinner.setPrefWidth(90);
        audioWidthSpinner.valueProperty().addListener((obs, o, n) -> thumbnailAudioBarWidth = n);
        audioWidthRow.getChildren().addAll(audioWidthLabel, audioWidthSpinner);

        // ── Audio bar gap ─────────────────────────────────────────────────
        HBox audioGapRow = new HBox(8);
        audioGapRow.setAlignment(Pos.CENTER_LEFT);
        Label audioGapLabel = new Label(I18n.t("Audio bar gap:"));
        audioGapLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        audioGapLabel.setPrefWidth(130);
        javafx.scene.control.Spinner<Integer> audioGapSpinner = new javafx.scene.control.Spinner<>(
            new javafx.scene.control.SpinnerValueFactory.IntegerSpinnerValueFactory(0, 16, thumbnailAudioBarGap, 1)
        );
        audioGapSpinner.setEditable(true);
        audioGapSpinner.setPrefWidth(90);
        audioGapSpinner.valueProperty().addListener((obs, o, n) -> thumbnailAudioBarGap = n);
        audioGapRow.getChildren().addAll(audioGapLabel, audioGapSpinner);

        // ── GPU preview + proxy clips ─────────────────────────────────────
        AppSettings appSettings = AppSettings.getInstance();

        HBox gpuRow = new HBox(8);
        gpuRow.setAlignment(Pos.CENTER_LEFT);
        Label gpuLabel = new Label(I18n.t("GPU preview:"));
        gpuLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        gpuLabel.setPrefWidth(160);
        CheckBox gpuCheck = new CheckBox();
        gpuCheck.setSelected(appSettings.isGpuPreview() && timelineRenderer.isGpuPreviewActive());
        gpuCheck.setTooltip(new Tooltip(I18n.t("Composite the preview with the same OpenGL engine as the OpenGL export")));
        gpuRow.getChildren().addAll(gpuLabel, gpuCheck);

        HBox proxyRow = new HBox(8);
        proxyRow.setAlignment(Pos.CENTER_LEFT);
        Label proxyLabel = new Label(I18n.t("Use proxy clips:"));
        proxyLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        proxyLabel.setPrefWidth(160);
        CheckBox proxyCheck = new CheckBox();
        proxyCheck.setSelected(appSettings.isPreviewUseProxy());
        proxyCheck.setTooltip(new Tooltip(I18n.t("Off: the preview and the timeline thumbnails use the original clips. On: the lighter proxy copies, made in the background")));
        proxyCheck.selectedProperty().addListener((obs, o, n) -> {
            appSettings.setPreviewUseProxy(n);
            timelineRenderer.setUseProxy(n);
            if (n) Platform.runLater(() -> confirmProxyProcessing(proxyCheck));
        });
        proxyRow.getChildren().addAll(proxyLabel, proxyCheck);

        // Per project: copy imported media into the project (Clips/) or keep pointing at the original files.
        HBox copyRow = new HBox(8);
        copyRow.setAlignment(Pos.CENTER_LEFT);
        Label copyLabel = new Label(I18n.t("Copy imported media:"));
        copyLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        copyLabel.setPrefWidth(160);
        CheckBox copyCheck = new CheckBox();
        com.vanvatcorporation.doubleclips.MediaLinks mediaLinks = com.vanvatcorporation.doubleclips.MediaLinks.of(project.getProjectPath());
        copyCheck.setSelected(mediaLinks.copyImports());
        copyCheck.setTooltip(new Tooltip(I18n.t("On: imports are copied into this project's Clips folder. Off: new imports only point at the original file. Switching it on copies the media already pointed at (that is still there); switching it off keeps what is copied")));
        copyCheck.selectedProperty().addListener((obs, o, n) -> {
            copyCheck.setDisable(true);
            Thread worker = new Thread(() -> {
                int[] result = mediaLinks.setCopyImports(n);
                Platform.runLater(() -> {
                    copyCheck.setDisable(false);
                    if (mediaGrid != null) loadMediaGrid(mediaGrid);
                    if (n && result[0] + result[1] > 0) {
                        showToast(I18n.f("%s media copied into the project", String.valueOf(result[0]))
                                + (result[1] > 0 ? " \u00B7 " + I18n.f("%s not copied (file missing)", String.valueOf(result[1])) : ""));
                    }
                });
            }, "copy-imports-switch");
            worker.setDaemon(true);
            worker.start();
        });
        copyRow.getChildren().addAll(copyLabel, copyCheck);

        HBox snapRow = new HBox(8);
        snapRow.setAlignment(Pos.CENTER_LEFT);
        Label snapLabel = new Label(I18n.t("Snap to guides:"));
        snapLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        snapLabel.setPrefWidth(160);
        CheckBox snapCheck = new CheckBox();
        snapCheck.setSelected(appSettings.isSnapToGuides());
        snapCheck.setTooltip(new Tooltip(I18n.t("Moving or scaling a clip on the preview snaps it to the canvas edges and centre and to other clips. Hold Ctrl to skip snapping for one drag")));
        snapCheck.selectedProperty().addListener((obs, o, n) -> appSettings.setSnapToGuides(n));
        snapRow.getChildren().addAll(snapLabel, snapCheck);

        HBox hwRow = new HBox(8);
        hwRow.setAlignment(Pos.CENTER_LEFT);
        Label hwLabel = new Label(I18n.t("Hardware decoding:"));
        hwLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        hwLabel.setPrefWidth(160);
        CheckBox hwCheck = new CheckBox();
        hwCheck.setSelected(appSettings.isPreviewHardwareDecode());
        hwCheck.setTooltip(new Tooltip(I18n.t("Experimental. Only used when a clip starts from its beginning; seeks always decode in software, because hardware decoding after a seek can corrupt frames")));
        hwCheck.disableProperty().bind(gpuCheck.selectedProperty().not());
        hwCheck.selectedProperty().addListener((obs, o, n) -> {
            appSettings.setPreviewHardwareDecode(n);
            timelineRenderer.setHardwareDecode(n);
        });
        hwRow.getChildren().addAll(hwLabel, hwCheck);

        // Preview quality: the size the GPU preview is drawn at (the export is never affected). Works with or without proxy
        // clips: proxies make the decoded files smaller, this makes the drawn picture smaller.
        HBox qualityRow = new HBox(8);
        qualityRow.setAlignment(Pos.CENTER_LEFT);
        Label qualityLabel = new Label(I18n.t("Preview quality:"));
        qualityLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        qualityLabel.setPrefWidth(130);
        ComboBox<String> qualityBox = new ComboBox<>();
        qualityBox.getItems().addAll(AppSettings.PREVIEW_QUALITIES);
        qualityBox.setValue(appSettings.getPreviewQuality());
        qualityBox.setPrefWidth(110);
        qualityBox.setTooltip(new Tooltip(I18n.t("The size the preview is drawn at. Lower is smoother to play; the exported video is not affected")));
        qualityBox.setButtonCell(new ListCell<>() {
            @Override protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : previewQualityName(item));
            }
        });
        qualityBox.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                Label name = new Label(previewQualityName(item));
                name.setStyle("-fx-font-weight: bold;");
                Label note = new Label(previewQualityNote(item));
                note.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");
                setText(null);
                setGraphic(new VBox(1, name, note));
            }
        });
        qualityBox.disableProperty().bind(gpuCheck.selectedProperty().not());
        qualityBox.valueProperty().addListener((obs, o, n) -> {
            if (n == null || n.equals(appSettings.getPreviewQuality())) return;
            appSettings.setPreviewQuality(n);
            timelineRenderer.applyPreviewQuality();
        });
        qualityRow.getChildren().addAll(qualityLabel, qualityBox);

        gpuCheck.selectedProperty().addListener((obs, o, n) -> {
            appSettings.setGpuPreview(n);
            if (n) {
                timelineRenderer.enableGpuPreview(appSettings.isPreviewUseProxy());
            } else {
                timelineRenderer.disableGpuPreview();
            }
        });

        panel.getChildren().addAll(
            title,
            sep1,
            gpuRow,
            qualityRow,
            proxyRow,
            hwRow,
            snapRow,
            copyRow,
            new javafx.scene.control.Separator(),
            fpsRow, fpsHint,
            speedRow,
            sep2,
            reverseRow,
            keepRow,
            new javafx.scene.control.Separator(),
            audioWidthRow,
            audioGapRow
        );

        popup.getContent().add(panel);
        return popup;
    }

    // ====================================================================
    // TOP BAR
    // ====================================================================
    /** "1080p · 30 fps": under the project's name in the top bar (kept current by onVideoSettingsChanged). */
    private final Label topBarSubtitle = new Label();

    private String topBarSubtitleText() {
        return resolutionBadgeText() + "  \u00B7  " + videoSettings.frameRate + " fps  \u00B7  "
                + videoSettings.videoWidth + "\u00D7" + videoSettings.videoHeight;
    }

    private HBox buildTopBar() {
        HBox bar = new HBox(10);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("editor-topbar");

        Button backBtn = new Button();
        backBtn.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignA.ARROW_LEFT));
        backBtn.getStyleClass().add("studio-back");
        backBtn.setTooltip(new Tooltip(I18n.t("Back to projects")));
        backBtn.setOnAction(e -> closeWindow());

        // The app's mark and the project: name over its canvas size and frame rate
        StackPane logo = new StackPane(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignM.MOVIE_OPEN_OUTLINE));
        logo.getStyleClass().add("studio-logo");
        Label title = new Label(project.getProjectTitle());
        title.getStyleClass().add("studio-title");
        topBarSubtitle.getStyleClass().add("studio-subtitle");
        topBarSubtitle.setText(topBarSubtitleText());
        VBox titleBlock = new VBox(0, title, topBarSubtitle);
        titleBlock.setAlignment(Pos.CENTER_LEFT);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        // Undo / Redo in one pill
        Button undoBtn = new Button();
        undoBtn.setGraphic(new FontIcon(MaterialDesignU.UNDO));
        undoBtn.getStyleClass().add("studio-seg-button");
        undoBtn.setTooltip(new Tooltip(I18n.t("Undo")));
        undoBtn.disableProperty().bind(historyManager.canUndoProperty().not());
        undoBtn.setOnAction(e -> historyManager.undo());

        Button redoBtn = new Button();
        redoBtn.setGraphic(new FontIcon(MaterialDesignR.REDO));
        redoBtn.getStyleClass().add("studio-seg-button");
        redoBtn.setTooltip(new Tooltip(I18n.t("Redo")));
        redoBtn.disableProperty().bind(historyManager.canRedoProperty().not());
        redoBtn.setOnAction(e -> historyManager.redo());
        HBox history = new HBox(undoBtn, redoBtn);
        history.getStyleClass().add("studio-segment");
        history.setAlignment(Pos.CENTER);

        Region spacer2 = new Region();
        spacer2.setPrefWidth(8);

        Button exportBtn = new Button(I18n.t("Export"));
        exportBtn.getStyleClass().add("export-button");
        exportBtn.setPickOnBounds(false);   // its shadow must not take clicks meant for the account chip
        exportBtn.setGraphic(new FontIcon(MaterialDesignU.UPLOAD));
        exportBtn.setOnAction(e -> openExport());

        // Account chip beside Export: avatar + name (or a crossed-out globe when signed out); click = quick actions
        AccountChip accountChip = new AccountChip();
        Button versionsBtn = new Button();
        versionsBtn.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignH.HISTORY));
        versionsBtn.getStyleClass().add("studio-seg-button");
        versionsBtn.setTooltip(new Tooltip(I18n.t("Versions")));
        versionsBtn.setOnAction(e -> com.vanvatcorporation.doubleclips.vcs.VersionsWindow.show(this, this));

        Button shareBtn = new Button();
        shareBtn.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignA.ACCOUNT_MULTIPLE_PLUS_OUTLINE));
        shareBtn.getStyleClass().add("studio-seg-button");
        shareBtn.setTooltip(new Tooltip(I18n.t("Share and edit together")));
        shareBtn.setOnAction(e -> com.vanvatcorporation.doubleclips.live.ShareWindow.show(this, this));

        bar.getChildren().addAll(backBtn, logo, titleBlock, spacer, com.vanvatcorporation.doubleclips.mcp.McpActivity.createChip(),
                com.vanvatcorporation.doubleclips.live.ShareWindow.createChip(this, this), history, versionsBtn, shareBtn, spacer2, accountChip, exportBtn);
        return bar;
    }

    // ====================================================================
    // LEFT PANEL — Media Browser
    // ====================================================================
    private VBox buildLeftPanel() {
        VBox panel = new CardBox();
        panel.setPrefWidth(320);
        panel.setMinWidth(240);
        panel.setMaxWidth(400);
        panel.getStyleClass().add("editor-left-panel");

        // --- Tool tabs: a rail of icons down the panel's left side (the names fit, however narrow the panel is)
        String[] tabLabels = { "Media", "Audio", "Text", "Stickers", "Effects", "Transitions", "Presets", "Captions", "Translate" };
        org.kordamp.ikonli.Ikon[] tabIcons = {
                org.kordamp.ikonli.materialdesign2.MaterialDesignI.IMAGE_MULTIPLE_OUTLINE,
                org.kordamp.ikonli.materialdesign2.MaterialDesignM.MUSIC_NOTE_OUTLINE,
                org.kordamp.ikonli.materialdesign2.MaterialDesignF.FORMAT_TEXT,
                org.kordamp.ikonli.materialdesign2.MaterialDesignS.STICKER_EMOJI,
                org.kordamp.ikonli.materialdesign2.MaterialDesignC.CREATION,
                org.kordamp.ikonli.materialdesign2.MaterialDesignT.TRANSITION,
                org.kordamp.ikonli.materialdesign2.MaterialDesignB.BOOKMARK_OUTLINE,
                org.kordamp.ikonli.materialdesign2.MaterialDesignC.CLOSED_CAPTION_OUTLINE,
                org.kordamp.ikonli.materialdesign2.MaterialDesignT.TRANSLATE };
        VBox tabStrip = new VBox();
        tabStrip.getStyleClass().add("studio-rail");
        tabStrip.setMinWidth(70);
        ToggleGroup tabGroup = new ToggleGroup();
        Label panelTitle = new Label(I18n.t("Media"));
        panelTitle.getStyleClass().add("studio-panel-title");

        for (int t = 0; t < tabLabels.length; t++) {
            String tab = tabLabels[t];
            ToggleButton tb = new ToggleButton(I18n.t(tab));
            tb.setGraphic(new FontIcon(tabIcons[t]));
            tb.setToggleGroup(tabGroup);
            tb.setUserData(tab);
            tb.getStyleClass().add("rail-tab");
            tb.setTooltip(new Tooltip(I18n.t(tab)));
            tb.setTextOverrun(javafx.scene.control.OverrunStyle.CLIP);
            tb.setOnAction(e -> tb.setSelected(true));   // a tab stays on when clicked again
            tabStrip.getChildren().add(tb);
        }

        tabGroup.selectedToggleProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                String tabName = (String) newVal.getUserData();
                panelTitle.setText(I18n.t(tabName));
                leftTab = tabName;
                reloadLeftPanelContent(tabName);
            }
        });
        mediaTab = (ToggleButton) tabStrip.getChildren().get(0);
        mediaTab.setSelected(true);

        // --- Media import bar
        importBar = new HBox(6);
        importBar.setPadding(new Insets(4, 10, 8, 10));
        importBar.setAlignment(Pos.CENTER_LEFT);
        importBar.getStyleClass().add("editor-import-bar");

        importBtn = new Button(I18n.t("Import"));
        importBtn.setGraphic(new FontIcon(MaterialDesignP.PLUS));
        importBtn.getStyleClass().add("import-media-button");

        Region ibSpacer = new Region();
        HBox.setHgrow(ibSpacer, Priority.ALWAYS);

        searchBtn = new Button();
        searchBtn.setGraphic(new FontIcon(MaterialDesignM.MAGNIFY));
        searchBtn.getStyleClass().addAll("studio-soft-button", "studio-icon-only");
        searchBtn.setTooltip(new Tooltip(I18n.t("Search")));

        // Community assets (iOS: the Assets button next to Files): opens the live list beside the editor; what you get goes into this project.
        assetsBtn = new Button(I18n.t("Assets"));
        assetsBtn.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignP.PALETTE));
        assetsBtn.getStyleClass().add("studio-soft-button");
        assetsBtn.setOnAction(e -> openAssets(assetKindOf(leftTab)));

        importBtn.setMinWidth(Region.USE_PREF_SIZE);
        searchBtn.setMinWidth(Region.USE_PREF_SIZE);
        assetsBtn.setMinWidth(30);   // narrow panel: Assets gives way first (its icon stays)
        importBar.getChildren().addAll(importBtn, assetsBtn, ibSpacer, searchBtn);

        // --- Media grid (placeholder)
        mediaGrid = new FlowPane(4, 6);
        mediaGrid.setPadding(new Insets(2, 8, 10, 8));
        VBox.setVgrow(mediaGrid, Priority.ALWAYS);
        mediaGrid.getStyleClass().add("media-grid");

        Label emptyLabel = new Label(I18n.t("No media yet.\nClick Import to add files."));
        emptyLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-text-alignment: center;");
        emptyLabel.setAlignment(Pos.CENTER);
        mediaGrid.getChildren().add(emptyLabel);

        importBtn.setOnAction(e -> {
            if ("Presets".equals(leftTab)) clipPresets.importFiles();
            else handleImportMedia(mediaGrid);
        });

        loadMediaGrid(mediaGrid);

        ScrollPane mediaGridScroll = new ScrollPane(mediaGrid);
        libraryWidth.bind(javafx.beans.binding.Bindings.createDoubleBinding(() -> Math.max(140.0, mediaGridScroll.getViewportBounds().getWidth() - 24),
                mediaGridScroll.viewportBoundsProperty()));
        mediaGridScroll.setFitToWidth(true);
        mediaGridScroll.getStyleClass().add("edge-to-edge");
        mediaGridScroll.setStyle(
                "-fx-background-color: transparent; -fx-control-inner-background: transparent; -fx-border-color: transparent;");
        VBox.setVgrow(mediaGridScroll, Priority.ALWAYS);

        StackPane leftStack = new StackPane(mediaGridScroll);
        VBox.setVgrow(leftStack, Priority.ALWAYS);

        // --- Drop Overlay
        mediaDropOverlay = new VBox(20);
        mediaDropOverlay.setAlignment(Pos.CENTER);
        mediaDropOverlay.setStyle("-fx-background-color: rgba(0,0,0,0.7);");
        mediaDropOverlay.setVisible(false);
        mediaDropOverlay.setMouseTransparent(true);

        ImageView dropIcon = new ImageView(new Image(getClass().getResourceAsStream("/icons/import_media_graphic.png")));
        dropIcon.setFitWidth(150);
        dropIcon.setPreserveRatio(true);

        Label dropLabel = new Label(I18n.t("Drop here to import media"));
        dropLabel.setStyle("-fx-text-fill: white; -fx-font-size: 16px; -fx-font-weight: bold;");

        mediaDropOverlay.getChildren().addAll(dropIcon, dropLabel);
        leftStack.getChildren().add(mediaDropOverlay);

        // Filter / sort / more, for the Media tab only
        mediaToolbar = new HBox(6);
        mediaToolbar.setPadding(new Insets(0, 10, 8, 10));
        mediaToolbar.setAlignment(Pos.CENTER_LEFT);
        ComboBox<String> filterBox = new ComboBox<>();
        filterBox.getItems().addAll(I18n.t("All"), I18n.t("Video"), I18n.t("Image"), I18n.t("Audio"), I18n.t("Unused"));
        filterBox.getSelectionModel().select(0);
        filterBox.getStyleClass().add("studio-chip-combo");
        // A narrow panel squeezes the two boxes (their text shortens) instead of pushing the "more" button out of sight.
        filterBox.setMinWidth(44);
        filterBox.setTooltip(new Tooltip(I18n.t("Show")));
        filterBox.setOnAction(e -> {
            mediaFilter = com.vanvatcorporation.doubleclips.ProjectLibrary.Filter.values()[Math.max(0, filterBox.getSelectionModel().getSelectedIndex())];
            renderMediaGrid();
        });
        ComboBox<String> sortBox = new ComboBox<>();
        sortBox.getItems().addAll(I18n.t("Newest"), I18n.t("Name"), I18n.t("Size"));
        sortBox.getSelectionModel().select(0);
        sortBox.getStyleClass().add("studio-chip-combo");
        sortBox.setMinWidth(44);
        sortBox.setTooltip(new Tooltip(I18n.t("Sort by")));
        sortBox.setOnAction(e -> {
            mediaSort = com.vanvatcorporation.doubleclips.ProjectLibrary.Sort.values()[Math.max(0, sortBox.getSelectionModel().getSelectedIndex())];
            renderMediaGrid();
        });
        Region toolbarSpacer = new Region();
        HBox.setHgrow(toolbarSpacer, Priority.ALWAYS);
        MenuButton moreBtn = new MenuButton();
        moreBtn.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignD.DOTS_HORIZONTAL));
        moreBtn.getStyleClass().addAll("studio-soft-button", "studio-icon-only");
        MenuItem solidItem = new MenuItem(I18n.t("Solid colour..."));
        solidItem.setOnAction(e -> mediaActions.solidColor());
        MenuItem unusedItem = new MenuItem(I18n.t("Delete unused files..."));
        unusedItem.setOnAction(e -> mediaActions.deleteUnused(com.vanvatcorporation.doubleclips.ProjectLibrary.unused(
                libraryItems(), com.vanvatcorporation.doubleclips.ProjectLibrary.usage(timeline))));
        MenuItem newFolderItem = new MenuItem(I18n.t("New folder..."));
        newFolderItem.setOnAction(e -> mediaActions.newFolder(mediaFolder));
        moreBtn.getItems().addAll(newFolderItem, solidItem, unusedItem);
        moreBtn.setMinWidth(Region.USE_PREF_SIZE);
        mediaToolbar.getChildren().addAll(filterBox, sortBox, toolbarSpacer, moreBtn);
        mediaToolbar.setMinWidth(0);

        toastLabel.setStyle("-fx-background-color: rgba(0,0,0,0.82); -fx-text-fill: white; -fx-padding: 6 12 6 12; -fx-background-radius: 14; -fx-font-size: 11px;");
        toastLabel.setMouseTransparent(true);
        toastLabel.setWrapText(true);
        toastLabel.setMinHeight(Region.USE_PREF_SIZE);
        toastLabel.setVisible(false);
        StackPane.setAlignment(toastLabel, Pos.BOTTOM_CENTER);
        StackPane.setMargin(toastLabel, new Insets(0, 0, 14, 0));
        leftStack.getChildren().add(toastLabel);

        mediaCrumbs = new HBox(4);
        mediaCrumbs.setPadding(new Insets(0, 10, 6, 10));
        mediaCrumbs.setAlignment(Pos.CENTER_LEFT);
        mediaCrumbs.setVisible(false);
        mediaCrumbs.setManaged(false);

        // The tab's name over its tools and content, right of the rail
        HBox titleRow = new HBox(panelTitle);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        titleRow.setPadding(new Insets(12, 12, 6, 12));
        // Search: filters the tab that is open (the Media tab looks through every folder). Escape or the button closes it.
        leftSearch = new javafx.scene.control.TextField();
        leftSearch.setPromptText(I18n.t("Search"));
        searchRow = new HBox(leftSearch);
        HBox.setHgrow(leftSearch, Priority.ALWAYS);
        searchRow.setPadding(new Insets(0, 10, 8, 10));
        searchRow.setVisible(false);
        searchRow.setManaged(false);
        leftSearch.textProperty().addListener((obs, was, now) -> reloadLeftPanelContent(leftTab));
        Runnable toggleSearch = () -> {
            boolean open = !searchRow.isVisible();
            searchRow.setVisible(open);
            searchRow.setManaged(open);
            if (open) leftSearch.requestFocus();
            else leftSearch.clear();
        };
        showLeftTools(leftTab);
        searchBtn.setOnAction(e -> toggleSearch.run());
        leftSearch.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ESCAPE) toggleSearch.run();
            e.consume();   // typing here is never an editor shortcut
        });
        VBox contentColumn = new VBox(titleRow, importBar, searchRow, mediaToolbar, mediaCrumbs, leftStack);
        HBox.setHgrow(contentColumn, Priority.ALWAYS);
        contentColumn.setMinWidth(0);
        HBox railAndContent = new HBox(tabStrip, contentColumn);
        VBox.setVgrow(railAndContent, Priority.ALWAYS);
        panel.getChildren().add(railAndContent);

        leftStack.setOnDragEntered(event -> {
            if (event.getDragboard().hasFiles() && showsFiles()) {
                mediaDropOverlay.setVisible(true);
            }
        });

        leftStack.setOnDragExited(event -> {
            mediaDropOverlay.setVisible(false);
        });

        panel.setOnDragOver(event -> {
            if (event.getGestureSource() != panel && event.getDragboard().hasFiles() && showsFiles()) {
                event.acceptTransferModes(javafx.scene.input.TransferMode.COPY);
            }
            event.consume();
        });

        panel.setOnDragDropped(event -> {
            mediaDropOverlay.setVisible(false);
            javafx.scene.input.Dragboard db = event.getDragboard();
            boolean success = false;
            if (db.hasFiles()) {
                handleImportFiles(db.getFiles(), mediaGrid, -1f, -1);
                success = true;
            }
            event.setDropCompleted(success);
            event.consume();
        });

        return panel;
    }

    private List<com.vanvatcorporation.doubleclips.ProjectLibrary.Item> libraryItems() {
        List<com.vanvatcorporation.doubleclips.ProjectLibrary.Item> items = new ArrayList<>();
        for (MediaEntry entry : mediaEntries) items.add(entry.item);
        return items;
    }

    /** Reads the project's files from disk (their length and size are probed once and remembered), then shows them. */
    private void loadMediaGrid(FlowPane mediaGrid) {
        String projectPath = project.getProjectPath();
        Task<List<MediaEntry>> task = new Task<>() {
            @Override
            protected List<MediaEntry> call() {
                List<MediaEntry> loaded = new ArrayList<>();
                for (com.vanvatcorporation.doubleclips.ProjectLibrary.Item item : com.vanvatcorporation.doubleclips.ProjectLibrary.scan(projectPath)) {
                    String key = item.name + "|" + item.bytes + "|" + item.modified;
                    MediaHelper.MediaInfo info = mediaInfoCache.computeIfAbsent(key,
                            k -> MediaHelper.probeMediaInfo(item.file.getAbsolutePath()));
                    if (item.kind != com.vanvatcorporation.doubleclips.ProjectLibrary.Kind.IMAGE) item.duration = (double) info.duration;
                    loaded.add(new MediaEntry(item, info));
                }
                return loaded;
            }
        };
        task.setOnSucceeded(e -> {
            mediaEntries.clear();
            mediaEntries.addAll(task.getValue());
            // The user may have switched tab while this was reading; the grid then belongs to another tab.
            renderFiles();
        });
        Thread t = new Thread(task, "media-scan");
        t.setDaemon(true);
        t.start();
    }

    /** How many effects or transitions the open tab was drawn with. */
    private int stylesShown;

    private int styleCount() {
        return "Effects".equals(leftTab) ? com.vanvatcorporation.doubleclips.EffectCatalog.styles().size()
                : "Transitions".equals(leftTab) ? com.vanvatcorporation.doubleclips.ui.components.TransitionTiles.entries(null).size() : 0;
    }

    /** Back from the Assets window: an effect or package installed there is in the open tab. */
    private void showNewStyles() {
        if (mediaGrid != null && styleCount() != stylesShown) reloadLeftPanelContent(leftTab);
    }

    /** The open tab, if it shows files of the project. */
    private void renderFiles() {
        if ("Media".equals(leftTab)) renderMediaGrid();
        else if ("Audio".equals(leftTab)) renderAudioTab();
        else if ("Stickers".equals(leftTab)) renderStickersTab();
    }

    // ---- what the tabs offer ------------------------------------------------------------------------------------

    /** The community assets that belong to a tab, or null for all of them. */
    private static com.vanvatcorporation.doubleclips.drive.AssetKind assetKindOf(String tab) {
        switch (tab) {
            case "Audio": return com.vanvatcorporation.doubleclips.drive.AssetKind.AUDIO;
            case "Text": return com.vanvatcorporation.doubleclips.drive.AssetKind.FONT;
            case "Stickers": return com.vanvatcorporation.doubleclips.drive.AssetKind.IMAGE;
            case "Effects": return com.vanvatcorporation.doubleclips.drive.AssetKind.EFFECT;
            case "Transitions": return com.vanvatcorporation.doubleclips.drive.AssetKind.PACKAGE;   // they come in packages
            case "Presets": return com.vanvatcorporation.doubleclips.drive.AssetKind.PRESET;
            default: return null;
        }
    }

    /** Import only where something can be imported; Captions and Translate are forms, with nothing to import, find or search. */
    private void showLeftTools(String tab) {
        boolean form = "Captions".equals(tab) || "Translate".equals(tab);
        boolean imports = showsFiles() || "Presets".equals(tab);
        importBar.setVisible(!form);
        importBar.setManaged(!form);
        importBtn.setVisible(imports);
        importBtn.setManaged(imports);
        assetsBtn.setText(I18n.t("Text".equals(tab) ? "Fonts" : "Assets"));
        if (form && searchRow.isVisible()) {
            searchRow.setVisible(false);
            searchRow.setManaged(false);
            leftSearch.clear();
        }
    }

    /** A titled part of a tab, as wide as the tab. */
    private void addLibrarySection(String title, javafx.scene.Node... content) {
        Label name = new Label(title);
        name.getStyleClass().add("library-section-title");
        VBox box = new VBox(6, name);
        box.getChildren().addAll(content);
        box.prefWidthProperty().bind(javafx.beans.binding.Bindings.max(140.0, libraryWidth));
        box.setMaxWidth(Region.USE_PREF_SIZE);
        box.setPadding(new Insets(4, 0, 8, 4));
        mediaGrid.getChildren().add(box);
    }

    private static Label libraryHint(String text) {
        Label hint = new Label(text);
        hint.setWrapText(true);
        hint.getStyleClass().add("library-hint");
        return hint;
    }

    /** The project's files that {@code wanted} takes, as Media tiles, with the import tile after them. */
    private FlowPane fileTiles(java.util.function.Predicate<com.vanvatcorporation.doubleclips.ProjectLibrary.Item> wanted) {
        FlowPane tiles = new FlowPane(4, 6);
        tiles.prefWrapLengthProperty().bind(libraryWidth.subtract(4));
        java.util.Map<String, Integer> usage = com.vanvatcorporation.doubleclips.ProjectLibrary.usage(timeline);
        String query = leftQuery();
        for (MediaEntry entry : mediaEntries) {
            com.vanvatcorporation.doubleclips.ProjectLibrary.Item item = entry.item;
            if (!wanted.test(item) || !query.isEmpty() && !com.vanvatcorporation.doubleclips.StyleSearch.matches(query, item.name)) continue;
            addClipToMediaGrid(tiles, new Clip(item.name, 0, entry.info.duration, 0, item.kind.clipType(), entry.info.hasAudio, entry.info.width, entry.info.height),
                    item, usage.getOrDefault(item.name, 0));
        }
        if (query.isEmpty()) tiles.getChildren().add(importTile());
        return tiles;
    }

    private CommunityStrip audioStrip, stickerStrip;

    private void renderAudioTab() {
        mediaGrid.getChildren().clear();
        usageBadges.clear();
        FlowPane own = fileTiles(item -> item.kind == com.vanvatcorporation.doubleclips.ProjectLibrary.Kind.AUDIO);
        addLibrarySection(I18n.t("In this project"), own.getChildren().isEmpty() ? libraryHint(I18n.t("Nothing found")) : own);
        if (audioStrip == null) audioStrip = new CommunityStrip(com.vanvatcorporation.doubleclips.drive.AssetKind.AUDIO, "", false,
                I18n.t("Nobody has shared any audio yet."), this::assetTarget);
        audioStrip.setQuery(leftQuery());
        addLibrarySection(I18n.t("From the community"), audioStrip);
    }

    /** Where pictures imported on the Stickers tab go: a folder of the project's media, so the Media tab shows them too. */
    private static final String STICKER_FOLDER = "Stickers";

    private void renderStickersTab() {
        mediaGrid.getChildren().clear();
        usageBadges.clear();
        FlowPane own = fileTiles(item -> item.name.startsWith(STICKER_FOLDER + "/") && item.kind != com.vanvatcorporation.doubleclips.ProjectLibrary.Kind.AUDIO);
        if (!own.getChildren().isEmpty()) addLibrarySection(I18n.t("Your stickers"), own);
        EmojiStickers.find(leftQuery()).forEach((title, emoji) -> addLibrarySection(title, emojiTiles(emoji)));
        if (stickerStrip == null) stickerStrip = new CommunityStrip(com.vanvatcorporation.doubleclips.drive.AssetKind.IMAGE, "sticker", true,
                I18n.t("Nobody has shared a sticker yet. A picture posted with the tag \u201csticker\u201d shows up here."), this::assetTarget);
        stickerStrip.setQuery(leftQuery());
        addLibrarySection(I18n.t("From the community"), stickerStrip);
    }

    /** An emoji is a big text clip: a click puts it at the playhead, or it is dragged onto a track. */
    private FlowPane emojiTiles(List<String> emoji) {
        FlowPane tiles = new FlowPane(4, 4);
        tiles.prefWrapLengthProperty().bind(libraryWidth.subtract(4));
        for (String e : emoji) {
            StackPane tile = new StackPane(EmojiStickers.picture(e, 38));
            tile.getStyleClass().addAll("sticker-tile", "emoji-tile");
            Tooltip.install(tile, new Tooltip(EmojiStickers.name(e)));
            java.util.function.Supplier<Clip> clip = () -> {
                Clip c = new Clip(e, 0, defaultClipDuration(), 0, ClipType.TEXT, false, 1280, 720);
                c.textContent = e;
                c.fontSize = 200;
                c.textStyle = com.vanvatcorporation.doubleclips.TextPresets.defaultStyle();
                return c;
            };
            attachNewClipDrag(tile, clip, true, () -> {
                Clip c = clip.get();
                pasteClips(new ArrayList<>(List.of(c)), ClipGroupMath.planPaste(0f, 0, currentTime, trackOverPicture(currentTime, c.duration)));
            });
            tiles.getChildren().add(tile);
        }
        return tiles;
    }

    /** The first track under every clip of that time (a lower track is drawn on top); it may be one that doesn't exist yet. */
    private int trackOverPicture(float from, float length) {
        int track = 0;
        for (int i = 0; i < timeline.tracks.size(); i++)
            for (Clip c : timeline.tracks.get(i).clips) if (c.startTime < from + length && c.startTime + c.duration > from) track = i + 1;
        return track;
    }

    /** Draws the Media tab from {@link #mediaEntries} with the current filter and sort. */
    private void renderMediaGrid() {
        if (mediaGrid == null || mediaTab == null || !mediaTab.isSelected()) return;
        mediaGrid.getChildren().clear();
        usageBadges.clear();

        java.util.Map<String, Integer> usage = com.vanvatcorporation.doubleclips.ProjectLibrary.usage(timeline);
        List<String> folders = com.vanvatcorporation.doubleclips.ProjectLibrary.folders(project.getProjectPath());
        if (!mediaFolder.isEmpty() && !folders.contains(mediaFolder)) mediaFolder = "";   // it was deleted
        boolean inUnused = mediaFilter == com.vanvatcorporation.doubleclips.ProjectLibrary.Filter.UNUSED;
        final String query = leftQuery();   // a search looks through every folder
        updateMediaCrumbs(inUnused || !query.isEmpty());
        List<com.vanvatcorporation.doubleclips.ProjectLibrary.Item> here = new ArrayList<>();
        for (com.vanvatcorporation.doubleclips.ProjectLibrary.Item item : libraryItems()) {
            if (!query.isEmpty() ? com.vanvatcorporation.doubleclips.StyleSearch.matches(query, item.name)
                    : inUnused || com.vanvatcorporation.doubleclips.ProjectLibrary.parentOf(item.name).equals(mediaFolder)) here.add(item);
        }
        List<com.vanvatcorporation.doubleclips.ProjectLibrary.Item> shown = com.vanvatcorporation.doubleclips.ProjectLibrary.visible(
                here, mediaFilter, mediaSort, usage);
        if (!inUnused) {
            if (!mediaFolder.isEmpty() && query.isEmpty()) {
                mediaGrid.getChildren().add(folderTile(null, 0));   // ".." up one folder
            }
            for (String folder : folders) {
                if (!query.isEmpty() ? !com.vanvatcorporation.doubleclips.StyleSearch.matches(query, com.vanvatcorporation.doubleclips.ProjectLibrary.leafOf(folder))
                        : !com.vanvatcorporation.doubleclips.ProjectLibrary.parentOf(folder).equals(mediaFolder)) continue;
                int count = 0;
                for (com.vanvatcorporation.doubleclips.ProjectLibrary.Item item : libraryItems()) if (item.name.startsWith(folder + "/")) count++;
                mediaGrid.getChildren().add(folderTile(folder, count));
            }
        }
        if (shown.isEmpty() && !mediaGrid.getChildren().isEmpty()) return;   // only folders to show
        if (shown.isEmpty()) {
            Label empty = new Label(I18n.t(mediaEntries.isEmpty() ? "No media yet.\nClick Import to add files." : query.isEmpty() ? "No files match this filter." : "Nothing found"));
            empty.setStyle("-fx-text-fill: -color-fg-muted; -fx-text-alignment: center;");
            empty.setAlignment(Pos.CENTER);
            mediaGrid.getChildren().add(empty);
            return;
        }
        java.util.Map<String, MediaEntry> byName = new java.util.HashMap<>();
        for (MediaEntry entry : mediaEntries) byName.put(entry.item.name, entry);
        for (com.vanvatcorporation.doubleclips.ProjectLibrary.Item item : shown) {
            MediaHelper.MediaInfo info = byName.get(item.name).info;
            Clip clip = new Clip(item.name, 0, info.duration, 0, item.kind.clipType(), info.hasAudio, info.width, info.height);
            addClipToMediaGrid(mediaGrid, clip, item, usage.getOrDefault(item.name, 0));
        }
        if (!inUnused && query.isEmpty()) mediaGrid.getChildren().add(importTile());
    }

    /** The last tile of the Media tab: a dashed frame that imports files (they can also be dropped anywhere on the panel). */
    private VBox importTile() {
        FontIcon plus = new FontIcon(MaterialDesignP.PLUS);
        StackPane frame = new StackPane(plus);
        frame.getStyleClass().add("media-import-frame");
        frame.setMinSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        frame.setPrefSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        frame.setMaxSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        Label name = new Label(I18n.t("Import"));
        name.getStyleClass().add("media-tile-name");
        Label hint = new Label(I18n.t("or drop files here"));
        hint.getStyleClass().add("media-tile-meta");
        VBox.setMargin(name, new Insets(5, 2, 0, 2));
        VBox.setMargin(hint, new Insets(-1, 2, 1, 2));
        VBox box = new VBox(frame, name, hint);
        box.setPrefWidth(MEDIA_TILE_WIDTH);
        box.setMaxWidth(MEDIA_TILE_WIDTH);
        box.getStyleClass().addAll("media-tile", "media-import-tile");
        box.setOnMouseClicked(e -> {
            if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) handleImportMedia(mediaGrid);
        });
        return box;
    }

    /** The breadcrumb under the filter row: Media > a > b. Hidden at the top level and in the Unused list (which ignores folders). */
    private void updateMediaCrumbs(boolean inUnused) {
        if (mediaCrumbs == null) return;
        boolean show = !mediaFolder.isEmpty() && !inUnused;
        mediaCrumbs.setVisible(show);
        mediaCrumbs.setManaged(show);
        mediaCrumbs.getChildren().clear();
        if (!show) return;
        mediaCrumbs.getChildren().add(crumb(I18n.t("Media"), ""));
        String path = "";
        for (String part : mediaFolder.split("/")) {
            if (part.isEmpty()) continue;
            path = path.isEmpty() ? part : path + "/" + part;
            Label sep = new Label("\u203A");
            sep.setStyle("-fx-text-fill: -color-fg-muted;");
            mediaCrumbs.getChildren().addAll(sep, crumb(part, path));
        }
    }

    private Label crumb(String text, String folder) {
        Label label = new Label(text);
        boolean here = folder.equals(mediaFolder);
        label.setStyle("-fx-font-size: 11px; -fx-padding: 2 8 2 8; -fx-background-radius: 10; "
                + (here ? "-fx-background-color: -color-accent-subtle; -fx-text-fill: -color-accent-fg; -fx-font-weight: bold;"
                        : "-fx-background-color: -color-bg-default; -fx-text-fill: -color-fg-default; -fx-cursor: hand;"));
        if (!here) label.setOnMouseClicked(e -> { mediaFolder = folder; renderMediaGrid(); });
        return label;
    }

    /** A folder in the Media tab; {@code folder} null = the ".." tile that goes up one level. A click opens it, right-click deletes it. */
    private VBox folderTile(String folder, int files) {
        VBox box = new VBox();
        box.setAlignment(Pos.TOP_LEFT);
        box.setPrefWidth(MEDIA_TILE_WIDTH);
        box.setMaxWidth(MEDIA_TILE_WIDTH);
        box.getStyleClass().addAll("media-grid-item", "media-tile");
        // Drawn as a shape: the icon font showed this glyph as a stack of bars on some machines
        javafx.scene.shape.SVGPath icon = new javafx.scene.shape.SVGPath();
        icon.setContent("M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z");
        icon.setFill(Color.web("#4a8cff"));
        icon.setScaleX(1.7);
        icon.setScaleY(1.7);
        StackPane iconBox = new StackPane(icon);
        iconBox.getStyleClass().addAll("media-tile-thumb", "media-tile-thumb-folder");
        iconBox.setMinSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        iconBox.setPrefSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        iconBox.setMaxSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        if (folder == null) {
            Label up = new Label("\u2191");   // ".." goes up: an arrow on the folder
            up.setStyle("-fx-text-fill: white; -fx-font-size: 15px; -fx-font-weight: bold;");
            up.setTranslateY(3);
            iconBox.getChildren().add(up);
        }
        Label name = new Label(folder == null ? ".." : com.vanvatcorporation.doubleclips.ProjectLibrary.leafOf(folder));
        name.getStyleClass().add("media-tile-name");
        name.setMaxWidth(MEDIA_THUMB_W);
        name.setTextOverrun(javafx.scene.control.OverrunStyle.CENTER_ELLIPSIS);
        VBox.setMargin(name, new Insets(5, 2, 0, 2));
        box.getChildren().addAll(iconBox, name);
        if (folder != null) {
            Label count = new Label(I18n.f(files == 1 ? "%d file" : "%d files", files));
            count.getStyleClass().add("media-tile-meta");
            VBox.setMargin(count, new Insets(-1, 2, 1, 2));
            box.getChildren().add(count);
            ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
            MenuItem delete = new MenuItem(I18n.t("Delete folder..."));
            delete.setOnAction(e -> mediaActions.deleteFolder(folder));
            MenuItem openFolder = new MenuItem(I18n.t("Open folder in file manager"));
            openFolder.setOnAction(e -> mediaActions.openClipsFolder(folder));
            menu.getItems().addAll(openFolder, new SeparatorMenuItem(), delete);
            box.setOnContextMenuRequested(e -> { menu.show(box, e.getScreenX(), e.getScreenY()); e.consume(); });
        }
        box.setOnMouseClicked(e -> {
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            mediaFolder = folder == null ? com.vanvatcorporation.doubleclips.ProjectLibrary.parentOf(mediaFolder) : folder;
            renderMediaGrid();
        });
        return box;
    }

    private static void setUsageBadge(Label badge, int used) {
        badge.setText(used > 0 ? "\u00D7" + used : "");
        badge.setVisible(used > 0);
        if (!badge.getStyleClass().contains("media-usage-badge")) badge.getStyleClass().add("media-usage-badge");
    }

    /** Keeps the \u00D7N badges right as clips come and go. Cheap, and run once however many refreshes pile up. */
    private void scheduleUsageBadgeRefresh() {
        if (usageRefreshQueued) return;
        usageRefreshQueued = true;
        Platform.runLater(() -> {
            usageRefreshQueued = false;
            java.util.Map<String, Integer> usage = com.vanvatcorporation.doubleclips.ProjectLibrary.usage(timeline);
            usageBadges.forEach((name, badge) -> setUsageBadge(badge, usage.getOrDefault(name, 0)));
        });
    }

    private static String mediaCaption(com.vanvatcorporation.doubleclips.ProjectLibrary.Item item) {
        String size = com.vanvatcorporation.doubleclips.ui.MediaLibraryActions.readableSize(item.bytes);
        if (item.duration == null || item.duration <= 0) return size;
        int total = (int) Math.round(item.duration);
        return String.format("%d:%02d \u00B7 %s", total / 60, total % 60, size);
    }

    private void attachMediaMenu(VBox box, com.vanvatcorporation.doubleclips.ProjectLibrary.Item item) {
        ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
        MenuItem add = new MenuItem(I18n.t("Add to timeline"));
        add.setOnAction(e -> mediaActions.addToTimeline(item));
        MenuItem rename = new MenuItem(I18n.t("Rename..."));
        rename.setOnAction(e -> mediaActions.rename(item));
        MenuItem move = new MenuItem(I18n.t("Move to folder..."));
        move.setOnAction(e -> mediaActions.moveToFolder(item));
        MenuItem replace = new MenuItem(I18n.t("Replace file..."));
        replace.setOnAction(e -> mediaActions.replace(item));
        MenuItem delete = new MenuItem(I18n.t("Delete"));
        delete.setOnAction(e -> mediaActions.delete(item));
        MenuItem duplicate = new MenuItem(I18n.t("Duplicate"));
        duplicate.setOnAction(e -> mediaActions.duplicate(item));
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String manager = os.contains("win") ? "Explorer" : os.contains("mac") ? "Finder" : "file manager";
        boolean pointer = mediaActions.isPointer(item);
        MenuItem reveal = new MenuItem(I18n.f(pointer ? "Show original file in %s" : "Show in %s", manager));
        reveal.setOnAction(e -> mediaActions.revealInFileManager(item));
        MenuItem openFile = new MenuItem(I18n.t("Open with default app"));
        openFile.setOnAction(e -> mediaActions.openWithDefaultApp(item));
        MenuItem openClips = new MenuItem(I18n.t("Open Clips folder"));
        openClips.setOnAction(e -> mediaActions.openClipsFolder(com.vanvatcorporation.doubleclips.ProjectLibrary.parentOf(item.name)));
        MenuItem copyPath = new MenuItem(I18n.t("Copy path"));
        copyPath.setOnAction(e -> mediaActions.copyPath(item));
        // a file that is gone (a pointer whose original was moved) can still be renamed or deleted, but not shown or opened
        boolean present = item.file.exists();
        reveal.setDisable(!present);
        openFile.setDisable(!present);
        duplicate.setDisable(!present);
        menu.getItems().addAll(add, new SeparatorMenuItem(), rename, move, duplicate, replace, new SeparatorMenuItem(),
                reveal, openFile, openClips, copyPath, new SeparatorMenuItem(), delete);
        box.setOnContextMenuRequested(e -> {
            menu.show(box, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        box.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_CLICKED, e -> {
            if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY && e.getClickCount() == 2) mediaActions.addToTimeline(item);
        });
    }

    // ---- what the Media tab's actions need from the editor -----------------------------------------------------------

    private final MediaLibraryActions mediaActions = new MediaLibraryActions(new MediaLibraryActions.Host() {
        @Override public javafx.stage.Window window() { return EditorWindow.this; }
        @Override public String projectPath() { return project.getProjectPath(); }
        @Override public Timeline timeline() { return timeline; }
        @Override public float playhead() { return currentTime; }
        @Override public Track selectedTrack() { return selectedTrack; }

        @Override
        public void addClip(Clip clip, int trackIndex) {
            historyManager.execute(new AddClipCommand(timeline, clip, trackIndex, () -> {
                refreshTrackHeaders(); // the add may have made a track
                refreshTimelineUI();
                saveProject();
            }));
            selectClip(clip);
            updateCurrentTime(clip.startTime + clip.duration); // ready for the next one
        }

        @Override public void timelineChanged() { refreshTimelineUI(); saveProjectNow(); }   // files moved or went: the project must not name the old ones
        @Override public void reloadLibrary() { if (showsFiles()) loadMediaGrid(mediaGrid); }
        @Override public void clearHistory() { historyManager.clear(); }

        @Override
        public void rebuildProxies(File file, ClipType type, MediaHelper.MediaInfo info, Runnable done) {
            // The file changed, so its old preview files are stale: drop them and make them again in the background.
            for (File stale : ProjectLibrary.previewFiles(file.getName(), project.getProjectPath())) {
                //noinspection ResultOfMethodCallIgnored
                stale.delete();
            }
            previewMedia.sync(AppSettings.getInstance().isPreviewUseProxy());
            if (done != null) done.run();
        }

        @Override public void toast(String text) { showToast(text); }
    });

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /** Runs {@code work} off the FX thread behind a small modal "processing" dialog, then {@code onDone} on it. */
    private void runWithProgress(String title, ThrowingRunnable work, Runnable onDone) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(title);
        dialog.initOwner(this);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);
        dialog.getDialogPane().lookupButton(ButtonType.CANCEL).setVisible(false);
        VBox content = new VBox(10, new Label(I18n.t("Processing...")), new ProgressIndicator());
        content.setAlignment(Pos.CENTER);
        content.setPadding(new Insets(20));
        dialog.getDialogPane().setContent(content);

        Task<Void> task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                work.run();
                return null;
            }
        };
        task.setOnSucceeded(e -> dialog.setResult(ButtonType.OK));
        task.setOnFailed(e -> dialog.setResult(ButtonType.CANCEL));
        Thread thread = new Thread(task, "media-work");
        thread.setDaemon(true);
        thread.start();
        dialog.showAndWait();
        if (onDone != null) onDone.run();
    }

    /** A short message that fades by itself, at the bottom of the media panel. */
    private void showToast(String text) {
        toastLabel.setText(text);
        toastLabel.setOpacity(1);
        toastLabel.setVisible(true);
        if (toastAnimation != null) toastAnimation.stop();
        javafx.animation.PauseTransition pause = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(2));
        javafx.animation.FadeTransition fade = new javafx.animation.FadeTransition(javafx.util.Duration.millis(400), toastLabel);
        fade.setFromValue(1);
        fade.setToValue(0);
        toastAnimation = new javafx.animation.SequentialTransition(pause, fade);
        toastAnimation.setOnFinished(e -> toastLabel.setVisible(false));
        toastAnimation.play();
    }

    /** The editor's Assets window (null until first opened). One at a time: pressing the button again brings it forward. */
    private com.vanvatcorporation.doubleclips.ui.AssetsWindow assetsWindow;

    /** {@code kind}: what it opens on (the tab the button was pressed on), null = everything. */
    private void openAssets(com.vanvatcorporation.doubleclips.drive.AssetKind kind) {
        if (assetsWindow == null || !assetsWindow.isShowing()) {
            assetsWindow = new com.vanvatcorporation.doubleclips.ui.AssetsWindow(assetTarget());
            assetsWindow.show();
        }
        assetsWindow.toFront();
        assetsWindow.showKind(kind);
    }

    /** What the community assets go into: this project. */
    private com.vanvatcorporation.doubleclips.ui.AssetTarget assetTarget() {
        return new com.vanvatcorporation.doubleclips.ui.AssetTarget() {
            @Override public javafx.stage.Window window() { return EditorWindow.this; }
            @Override public String projectTitle() { return project.getProjectTitle(); }
            @Override public com.vanvatcorporation.doubleclips.data.ProjectData project() { return project; }
            @Override public void onFilesAdded() {
                previewMedia.sync(AppSettings.getInstance().isPreviewUseProxy());
                loadMediaGrid(mediaGrid);
            }
            @Override public String add(File file, com.vanvatcorporation.doubleclips.drive.AssetKind kind)
                    throws com.vanvatcorporation.doubleclips.AssetLibrary.InstallException {
                return addAssetFile(file, kind);
            }
            @Override public String scriptClipName() { return selectedClip == null ? null : selectedClip.getClipName(); }
            @Override public String applyScript(com.vanvatcorporation.doubleclips.ScriptAsset script)
                    throws com.vanvatcorporation.doubleclips.AssetLibrary.InstallException {
                final Clip clip = selectedClip;
                if (clip == null) throw new com.vanvatcorporation.doubleclips.AssetLibrary.InstallException(I18n.t("Select a clip first."));
                final java.util.Map<String, String> before = clip.formulas == null ? null : new java.util.LinkedHashMap<>(clip.formulas);
                final java.util.Map<String, String> after = before == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(before);
                after.putAll(script.formulas);
                executePropertyChange("Apply script", () -> {
                    clip.formulas = new java.util.LinkedHashMap<>(after);
                    refreshTimelineUI();
                    saveProject();
                }, () -> {
                    clip.formulas = before == null ? null : new java.util.LinkedHashMap<>(before);
                    refreshTimelineUI();
                    saveProject();
                });
                return I18n.f("Script \u201c%s\u201d applied. Find its formulas under the clip's properties (f(x)).", script.name);
            }
        };
    }

    /**
     * Puts a downloaded community asset into this project. A font goes into the project's Fonts folder (the text clip's font list shows
     * it); video, image and audio take the same road as the Import button (copy into Clips without overwriting, preview proxies).
     */
    private String addAssetFile(File file, com.vanvatcorporation.doubleclips.drive.AssetKind kind)
            throws com.vanvatcorporation.doubleclips.AssetLibrary.InstallException {
        if (kind == com.vanvatcorporation.doubleclips.drive.AssetKind.FONT) {
            String family = com.vanvatcorporation.doubleclips.AssetLibrary.addFont(file, project);
            return I18n.f("Font \u201c%s\u201d added. Pick it in a text clip's font list.", family);
        }
        // Audio and Stickers show what was added themselves; from anywhere else the Media tab opens
        boolean stays = "Audio".equals(leftTab) && kind == com.vanvatcorporation.doubleclips.drive.AssetKind.AUDIO
                || "Stickers".equals(leftTab) && kind == com.vanvatcorporation.doubleclips.drive.AssetKind.IMAGE;
        if (!stays) mediaTab.setSelected(true);
        String added = I18n.t(!stays ? "Added to the Media tab." : "Audio".equals(leftTab) ? "Added to the Audio tab." : "Added to the Stickers tab.");
        handleImportFiles(java.util.Collections.singletonList(file), mediaGrid, -1f, -1);
        return added;
    }

    private void handleImportMedia(FlowPane mediaGrid) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Import Media"));
        if ("Audio".equals(leftTab)) chooser.getExtensionFilters().add(com.vanvatcorporation.doubleclips.ProjectLibrary.Kind.AUDIO.chooserFilter());
        else if ("Stickers".equals(leftTab)) chooser.getExtensionFilters().add(com.vanvatcorporation.doubleclips.ProjectLibrary.Kind.IMAGE.chooserFilter());
        List<File> files = chooser.showOpenMultipleDialog(this);
        if (files == null || files.isEmpty())
            return;
        handleImportFiles(files, mediaGrid, -1f, -1);
    }

    /**
     * Imports files into the folder the Media tab shows (on the Stickers tab: into its own folder); a folder comes with all the media in it and in its subfolders, in folders of the
     * same names. {@code startTime} and {@code trackIdx} (or -1): also put them on that track, one after the other.
     */
    private void handleImportFiles(List<File> files, FlowPane mediaGrid, float startTime, int trackIdx) {
        handleImportFiles(files, mediaGrid, startTime, trackIdx, null, null);
    }

    /** {@code folder} null = the one the tab shows; {@code done} (or null) gets the names of what came in. */
    private void handleImportFiles(List<File> files, FlowPane mediaGrid, float startTime, int trackIdx, String folder, java.util.function.Consumer<List<String>> done) {
        final List<String> imported = java.util.Collections.synchronizedList(new ArrayList<>());
        final String into = folder != null ? folder : startTime >= 0 ? mediaFolder : "Stickers".equals(leftTab) ? STICKER_FOLDER : "Audio".equals(leftTab) ? "" : mediaFolder;
        Dialog<ButtonType> progressDialog = new Dialog<>();
        progressDialog.setTitle(I18n.t("Processing Media"));
        progressDialog.initOwner(this);
        progressDialog.initModality(Modality.WINDOW_MODAL);
        progressDialog.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);

        VBox content = new VBox(10);
        content.setAlignment(Pos.CENTER);
        content.setPadding(new Insets(20));
        Label desc = new Label(I18n.t("Processing..."));
        ProgressIndicator progress = new ProgressIndicator();
        content.getChildren().addAll(desc, progress);
        progressDialog.getDialogPane().setContent(content);

        final List<String> failed = java.util.Collections.synchronizedList(new ArrayList<>());
        Task<Void> task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                final List<ProjectLibrary.Incoming> incoming = ProjectLibrary.incoming(files, into);
                if (incoming.isEmpty()) Platform.runLater(() -> showToast(I18n.t("There is no video, image or audio in that folder")));
                float placeAt = startTime;
                long shown = System.currentTimeMillis();
                for (int i = 0; i < incoming.size() && !isCancelled(); i++) try {
                    File f = incoming.get(i).file;
                    updateMessage(I18n.t("Processing...") + " " + (incoming.size() > 1 ? (i + 1) + " / " + incoming.size() + "  " : "") + f.getName());
                    if (incoming.size() > 1) updateProgress(i, incoming.size());

                    String clipDir = IOHelper.CombinePath(project.getProjectPath(), Constants.DEFAULT_CLIP_DIRECTORY);
                    File clipDirFile = new File(clipDir);
                    if (!clipDirFile.exists())
                        clipDirFile.mkdirs();
                    final String intoFolder = incoming.get(i).folder;

                    String filename;
                    File targetFile;
                    MediaHelper.MediaInfo info;
                    if (com.vanvatcorporation.doubleclips.MediaLinks.of(project.getProjectPath()).copyImports()) {
                        // Never overwrite a different file that has this name: the clips using the old one would silently
                        // change. The same file imported again is reused; another one becomes "name (1).ext".
                        filename = ProjectLibrary.copyIn(f, project.getProjectPath(), intoFolder);
                        targetFile = new File(clipDir, filename);
                        info = MediaHelper.probeMediaInfo(targetFile.getAbsolutePath());
                    } else {
                        // "Keep the original where it is": only a pointer to the file goes into the project (see MediaLinks).
                        info = MediaHelper.probeMediaInfo(f.getAbsolutePath());
                        filename = ProjectLibrary.linkIn(f, project.getProjectPath(), intoFolder, info.duration);
                        targetFile = f;
                    }

                    String mime = Files.probeContentType(targetFile.toPath());
                    ClipType type = ClipType.VIDEO;
                    if (mime != null) {
                        if (mime.startsWith("audio"))
                            type = ClipType.AUDIO;
                        else if (mime.startsWith("image"))
                            type = ClipType.IMAGE;
                    } else {
                        if (filename.endsWith(".mp3") || filename.endsWith(".wav"))
                            type = ClipType.AUDIO;
                        else if (filename.endsWith(".png") || filename.endsWith(".jpg"))
                            type = ClipType.IMAGE;
                    }
                    ProjectLibrary.Kind kind = ProjectLibrary.Kind.ofName(filename);
                    if (kind != ProjectLibrary.Kind.OTHER) type = kind.clipType(); // the extension is more reliable than the OS's guess

                    Clip clip = new Clip(filename, 0, info.duration, 0, type, info.hasAudio, info.width, info.height);
                    imported.add(filename);

                    final float clipStart = placeAt;
                    if (startTime >= 0) placeAt += Math.max(0f, clip.duration);
                    // Many files: the tab is redrawn now and then, and at the end.
                    final boolean redraw = System.currentTimeMillis() - shown > 1500;
                    if (redraw) shown = System.currentTimeMillis();
                    Platform.runLater(() -> {
                        // The preview files of the new file are made in the background (a file that was already here keeps the ones
                        // it has: they are only made when missing).
                        if (redraw) previewMedia.sync(AppSettings.getInstance().isPreviewUseProxy());
                        if (redraw) loadMediaGrid(mediaGrid); // redraw from disk: the tile gets its badges and menu, and a renamed duplicate shows up
                        if (startTime >= 0 && trackIdx >= 0) {
                            clip.startTime = clipStart;
                            clip.trackIndex = trackIdx;
                            while (timeline.tracks.size() <= trackIdx) {
                                addNewTrack("Track " + (timeline.tracks.size() + 1));
                            }
                            timeline.tracks.get(trackIdx).addClip(clip);
                            timeline.tracks.get(trackIdx).sortClips();
                            saveProject();
                            refreshTimelineUI();
                        }
                    });
                } catch (Exception e) {   // the others still come in
                    failed.add(incoming.get(i).file.getName());
                }
                return null;
            }
        };

        desc.textProperty().bind(task.messageProperty());
        progress.progressProperty().bind(task.progressProperty());

        Runnable ended = () -> {
            previewMedia.sync(AppSettings.getInstance().isPreviewUseProxy());
            loadMediaGrid(mediaGrid);
            if (done != null) done.accept(new ArrayList<>(imported));
            if (!failed.isEmpty()) showToast(failed.size() == 1 ? I18n.f("Couldn't import %s", failed.get(0)) : I18n.f("Couldn't import %d files", failed.size()));
        };
        task.setOnSucceeded(e -> { progressDialog.setResult(ButtonType.OK); ended.run(); });
        task.setOnFailed(e -> { progressDialog.setResult(ButtonType.CANCEL); ended.run(); });
        progressDialog.setOnHidden(e -> {   // Cancel: the file being copied is finished, the rest stays out
            if (task.isRunning()) { task.cancel(false); ended.run(); }
        });

        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();

        progressDialog.showAndWait();
    }

    /**
     * "Use proxy clips" was just switched ON: if video files are missing their proxy, say how many will be processed. Agreeing makes them
     * in the background (shown like Reverse); declining switches the setting back off.
     */
    private void confirmProxyProcessing(CheckBox proxyCheck) {
        final String projectPath = project.getProjectPath();
        Thread counter = new Thread(() -> {
            final int missing = com.vanvatcorporation.doubleclips.PreviewMedia.countMissingProxies(projectPath);
            Platform.runLater(() -> {
                if (missing == 0 || !proxyCheck.isSelected()) return; // nothing to make: the proxies are all there
                ButtonType process = new ButtonType(I18n.t("Process"), ButtonBar.ButtonData.OK_DONE);
                ButtonType decline = new ButtonType(I18n.t("Don't use proxy"), ButtonBar.ButtonData.CANCEL_CLOSE);
                Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                        String.format(I18n.t("Proxy clips will be processed on %d clips. This runs in the background and the clips show its progress. Process them now?"), missing),
                        process, decline);
                alert.setTitle(I18n.t("Use proxy clips"));
                alert.setHeaderText(null);
                alert.initOwner(this);
                ButtonType answer = alert.showAndWait().orElse(decline);
                if (answer == process) previewMedia.sync(true);
                else proxyCheck.setSelected(false); // declined: the setting goes back off (its listener saves that)
            });
        }, "proxy-count");
        counter.setDaemon(true);
        counter.start();
    }

    private void addClipToMediaGrid(FlowPane mediaGrid, Clip clip) {
        addClipToMediaGrid(mediaGrid, clip, null, 0);
    }

    /** One tile. With a library {@code item} (the Media tab) it also shows length / size, how many clips use the file, and a right-click menu. */
    private void addClipToMediaGrid(FlowPane mediaGrid, Clip clip, com.vanvatcorporation.doubleclips.ProjectLibrary.Item item, int usedBy) {
        if (!mediaGrid.getChildren().isEmpty() && mediaGrid.getChildren().get(0) instanceof Label) {
            mediaGrid.getChildren().clear();
        }

        VBox box = new VBox();
        box.setAlignment(Pos.TOP_LEFT);
        box.setPrefWidth(MEDIA_TILE_WIDTH);
        box.setMaxWidth(MEDIA_TILE_WIDTH);
        box.getStyleClass().addAll("media-grid-item", "media-tile");
        box.getProperties().put("mediaClipName", clip.getClipName());
        markMediaTile(box, mediaRanges.containsKey(clip.getClipName()));   // an amber border when the file has a pre-trim range

        // The picture: a 16:9 frame with rounded corners; files without one show their kind's icon on it
        StackPane thumb = new StackPane();
        thumb.getStyleClass().add("media-tile-thumb");
        thumb.setMinSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        thumb.setPrefSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        thumb.setMaxSize(MEDIA_THUMB_W, MEDIA_THUMB_H);
        javafx.scene.shape.Rectangle thumbClip = new javafx.scene.shape.Rectangle(MEDIA_THUMB_W, MEDIA_THUMB_H);
        thumbClip.setArcWidth(18);
        thumbClip.setArcHeight(18);
        thumb.setClip(thumbClip);

        javafx.scene.Node graphicNode = null;
        if (clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE) {
            String imagePath = clip.type == ClipType.VIDEO
                    ? com.vanvatcorporation.doubleclips.PreviewMedia.thumbnailFile(project.getProjectPath(), clip.getClipName()).getPath()
                    : clip.getAbsolutePath(project);
            File imgFile = new File(imagePath);
            if (imgFile.exists()) {
                // Fills the frame (cropped to it), like a film strip
                Image img = new Image("file:" + imgFile.getAbsolutePath(), MEDIA_THUMB_W * 2, 0, true, true);
                ImageView imageView = new ImageView(img);
                double iw = img.getWidth(), ih = img.getHeight();
                if (iw > 0 && ih > 0) {
                    double want = MEDIA_THUMB_W / MEDIA_THUMB_H;
                    double cw = iw, ch = ih;
                    if (iw / ih > want) cw = ih * want; else ch = iw / want;
                    imageView.setViewport(new javafx.geometry.Rectangle2D((iw - cw) / 2, (ih - ch) / 2, cw, ch));
                }
                imageView.setFitWidth(MEDIA_THUMB_W);
                imageView.setFitHeight(MEDIA_THUMB_H);
                imageView.setSmooth(true);
                graphicNode = imageView;
            }
        }
        if (graphicNode == null) {
            FontIcon icon = new FontIcon(
                    clip.type == ClipType.VIDEO ? MaterialDesignM.MOVIE_OPEN_OUTLINE
                    : clip.type == ClipType.IMAGE ? MaterialDesignI.IMAGE_OUTLINE
                    : clip.type == ClipType.AUDIO ? MaterialDesignW.WAVEFORM
                    : clip.type == ClipType.TEXT ? MaterialDesignF.FORMAT_TEXT
                    : clip.type == ClipType.EFFECT ? MaterialDesignC.CREATION
                    : MaterialDesignF.FILE_QUESTION);
            graphicNode = icon;
            if (clip.type == ClipType.AUDIO) thumb.setStyle("-fx-background-color: #22a06b;");
            else if (clip.type == ClipType.TEXT) thumb.setStyle("-fx-background-color: #7c5ce0;");
            else if (clip.type == ClipType.EFFECT) thumb.setStyle("-fx-background-color: #d9921f;");
        }
        thumb.getChildren().add(graphicNode);
        if (com.vanvatcorporation.doubleclips.MediaLinks.isLost(project.getProjectPath(), clip.getClipName())) {
            // A pointer whose file is gone or changed (MediaLinks): Media Not Found, like CapCut
            Label lost = new Label(I18n.t("Media Not Found"));
            lost.setStyle("-fx-background-color: rgba(0,0,0,0.7); -fx-text-fill: #ff6b60; -fx-font-size: 11px; -fx-font-weight: bold; -fx-padding: 3 8 3 8; -fx-background-radius: 4;");
            thumb.getChildren().add(lost);
        }
        // What kind of file, bottom left of the picture
        String kind = clip.type == ClipType.VIDEO ? "Video" : clip.type == ClipType.IMAGE ? "Image" : clip.type == ClipType.AUDIO ? "Audio" : null;
        if (kind != null) {
            Label kindChip = new Label(I18n.t(kind).toUpperCase());
            kindChip.getStyleClass().add("media-kind-chip");
            StackPane.setAlignment(kindChip, Pos.BOTTOM_LEFT);
            StackPane.setMargin(kindChip, new Insets(0, 0, 5, 5));
            thumb.getChildren().add(kindChip);
        }

        Label nameLbl = new Label(com.vanvatcorporation.doubleclips.ProjectLibrary.leafOf(clip.getClipName()));
        nameLbl.getStyleClass().add("media-tile-name");
        nameLbl.setMaxWidth(MEDIA_THUMB_W);
        nameLbl.setTextOverrun(javafx.scene.control.OverrunStyle.CENTER_ELLIPSIS);
        VBox.setMargin(nameLbl, new Insets(1, 2, 0, 2));

        if (item == null) {
            box.getChildren().addAll(thumb, nameLbl);
        } else {
            Label badge = new Label();
            setUsageBadge(badge, usedBy);
            StackPane.setAlignment(badge, Pos.TOP_RIGHT);
            StackPane.setMargin(badge, new Insets(5, 5, 0, 0));
            thumb.getChildren().add(badge);
            usageBadges.put(item.name, badge);
            Label details = new Label(mediaCaption(item));
            details.getStyleClass().add("media-tile-meta");
            details.setMaxWidth(MEDIA_THUMB_W);
            VBox.setMargin(details, new Insets(-3, 2, 1, 2));
            box.getChildren().addAll(thumb, nameLbl, details);
            attachMediaMenu(box, item);
        }
        mediaGrid.getChildren().add(box);

        attachNewClipDrag(box, () -> mediaDragClip(clip), true, () -> {
            // A click (no drag): show the file in the preview's Source view. A drag adds the file (with its pre-trim range, if any).
            if (clip.type == ClipType.VIDEO || clip.type == ClipType.AUDIO || clip.type == ClipType.IMAGE) {
                selectMediaTile(clip.getClipName());
                openInSource(clip);
            }
        });
    }

    /**
     * Makes {@code node} a source of NEW clips: pressing it and dragging over the timeline shows a ghost, dropping adds the clip
     * {@code source} gives (a Media tab file; the Source view's chosen part). A click without a drag runs {@code onClick} (may be null).
     * {@code grabOffset}: the ghost keeps the grab point inside the node (a tile) instead of starting at the pointer.
     */
    private void attachNewClipDrag(javafx.scene.Node node, java.util.function.Supplier<Clip> source, boolean grabOffset, Runnable onClick) {
        attachNewClipDrag(node, source, grabOffset, onClick, null);
    }

    /** {@code onDrop}: what a drop does with the time and the track instead of adding the source's clip (a preset: it adds several). */
    private void attachNewClipDrag(javafx.scene.Node node, java.util.function.Supplier<Clip> source, boolean grabOffset, Runnable onClick,
                                   java.util.function.BiConsumer<Float, Integer> onDrop) {
        // A press only becomes a drag once the pointer has moved this far: a click with a shaky hand is still a click
        // (before, any movement started a drag, and releasing outside the timeline cancelled everything, even the click).

        final double[] pressAt = new double[2];
        node.setOnMousePressed(e -> {
            if (otherButtonWhileDragging(e)) { e.consume(); return; }
            if (activeDrag.clip != null || activeDrag.ghost != null) cancelActiveDrag();   // whatever the last drag left behind
            pressAt[0] = e.getSceneX();
            pressAt[1] = e.getSceneY();
            Clip copyClip = source.get();
            if (copyClip == null) return;
            copyClip.trackIndex = 0;

            activeDrag.clip = copyClip;
            activeDrag.source = node;
            activeDrag.last = null;
            activeDrag.currentTrackIdx = 0;
            activeDrag.dragOffsetX = grabOffset ? e.getX() : 0;
            activeDrag.dragging = false;
            activeDrag.ghost = null;
            activeDrag.isNewClip = true;
            e.consume();
        });

        node.setOnMouseDragged(e -> {
            if (activeDrag.clip == null || !activeDrag.isNewClip)
                return;

            if (!activeDrag.dragging) {
                if (Math.hypot(e.getSceneX() - pressAt[0], e.getSceneY() - pressAt[1]) < Constants.CLIP_DRAG_SLOP_THRESHOLD_PIXEL) { e.consume(); return; }
                activeDrag.dragging = true;
                ClipNode ghost = new ClipNode(activeDrag.clip, this);
                ghost.getStyleClass().add("clip-node-ghost");
                ghost.setOpacity(0.55);
                double targetWidth = Math.max(2, activeDrag.clip.duration * pixelsPerSecond);
                ghost.setPrefWidth(targetWidth);
                ghost.setPrefHeight(TRACK_HEIGHT);
                ghost.setMinWidth(targetWidth);
                ghost.setMinHeight(TRACK_HEIGHT);
                ghost.setMaxWidth(targetWidth);
                ghost.setMaxHeight(TRACK_HEIGHT);
                ghost.setMouseTransparent(true);
                tracksPane.getChildren().add(ghost);
                activeDrag.ghost = ghost;
            }

            updateActiveDragGhost(e.getSceneX(), e.getSceneY());
            checkEdgeScroll(e.getSceneX(), e.getSceneY());

            e.consume();
        });

        node.setOnMouseReleased(e -> {
            if (otherButtonWhileDragging(e)) { e.consume(); return; }
            edgeScrollTimer.stop();
            if (activeDrag.clip == null || !activeDrag.isNewClip)
                return;

            // A click (no drag), e.g. on a Media tab file: its own action. A drag adds the clip to the timeline.
            if (!activeDrag.dragging && onClick != null && e.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                onClick.run();
            }

            // The drag is over before the clip is added: whatever adding does (or if it fails), no ghost is left behind.
            Clip dropped = activeDrag.dragging && activeDrag.ghost != null ? activeDrag.clip : null;
            double finalX = dropped == null ? 0 : activeDrag.ghost.getLayoutX();
            int newTrackIdx = activeDrag.currentTrackIdx;
            if (activeDrag.ghost != null) tracksPane.getChildren().remove(activeDrag.ghost);
            activeDrag.clip = null;
            activeDrag.ghost = null;
            activeDrag.isNewClip = false;
            Platform.runLater(() -> { if (activeDrag.clip == null) activeDrag.dragging = false; });

            if (dropped != null) {
                javafx.geometry.Point2D spLocal = tracksScrollPane.sceneToLocal(e.getSceneX(), e.getSceneY());
                if (spLocal.getX() >= 0 && spLocal.getY() >= 0 && spLocal.getX() <= tracksScrollPane.getWidth()
                        && spLocal.getY() <= tracksScrollPane.getHeight()) {
                    dropped.startTime = Math.max(0f, (float) (finalX / pixelsPerSecond));
                    dropped.trackIndex = newTrackIdx;

                    if (onDrop != null) onDrop.accept(dropped.startTime, newTrackIdx);
                    else historyManager.execute(new AddClipCommand(timeline, dropped, newTrackIdx, () -> {
                        updateCurrentClipEnd();
                        refreshTimelineUI();
                        saveProject();
                    }));
                }
            }
            e.consume();
        });
    }

    // ---- Pre-trim (Source view) ----------------------------------------------------------------------------------

    /** The in / out range ({in, out} seconds of the file) chosen in the Source view for a Media tab file; kept while the editor is open. */
    private final java.util.Map<String, float[]> mediaRanges = new java.util.HashMap<>();
    /** A Media tab tile: its width, and the 16:9 picture inside it (editor-studio.css draws the rest). */
    private static final double MEDIA_TILE_WIDTH = 112, MEDIA_THUMB_W = 100, MEDIA_THUMB_H = 58;

    /** The file shown in the Source view: its tile is highlighted. */
    private String selectedMediaName;

    private void markMediaTile(javafx.scene.Node tile, boolean trimmed) {
        Object name = tile.getProperties().get("mediaClipName");
        boolean selected = name != null && name.equals(selectedMediaName);
        tile.getStyleClass().removeAll("media-tile-selected", "media-tile-trimmed");
        if (selected) tile.getStyleClass().add("media-tile-selected");
        else if (trimmed) tile.getStyleClass().add("media-tile-trimmed");
    }

    private void selectMediaTile(String clipName) {
        selectedMediaName = clipName;
        if (mediaGrid == null) return;
        for (javafx.scene.Node tile : mediaGrid.lookupAll(".media-tile")) {
            Object name = tile.getProperties().get("mediaClipName");
            if (name instanceof String) markMediaTile(tile, mediaRanges.containsKey((String) name));
        }
    }

    private void rememberMediaRange(String clipName, float in, float out, boolean whole) {
        if (whole) mediaRanges.remove(clipName);
        else mediaRanges.put(clipName, new float[]{in, out});
        if (mediaGrid == null) return;
        for (javafx.scene.Node n : mediaGrid.lookupAll(".media-tile")) {
            if (clipName.equals(n.getProperties().get("mediaClipName"))) markMediaTile(n, !whole);
        }
    }

    /** A new clip for a Media tab file being dragged out: the whole file, or the range chosen for it in the Source view. */
    private Clip mediaDragClip(Clip tileClip) {
        Clip c = new Clip(tileClip);
        c.trackIndex = 0;
        float[] r = mediaRanges.get(c.getClipName());
        if (r != null) SourcePreview.applyRange(c, r[0], r[1]);
        return c;
    }

    /** True when {@code clip} suits {@code track}: sound goes on tracks that hold only sound, pictures on tracks without any. */
    private static boolean trackFits(Track track, Clip clip) {
        boolean hasAudio = false, hasOther = false;
        for (Clip x : track.clips) {
            if (x.type == ClipType.AUDIO) hasAudio = true; else hasOther = true;
        }
        return clip.type == ClipType.AUDIO ? !hasOther : !hasAudio;
    }

    /** The track "Add to Timeline" uses: the selected track (or the selected clip's) when it suits the clip, else the first that does, else a new one. */
    private int sourceTargetTrack(Clip clip) {
        if (selectedTrack != null && timeline.tracks.contains(selectedTrack) && trackFits(selectedTrack, clip)) {
            return timeline.tracks.indexOf(selectedTrack);
        }
        for (int i = 0; i < timeline.tracks.size(); i++) {
            if (trackFits(timeline.tracks.get(i), clip)) return i;
        }
        return timeline.tracks.size();
    }

    /** Source view "Add to Timeline": the clip goes on the timeline at the playhead, and the playhead moves to its end so the next add follows. */
    private void addSourceClipToTimeline(Clip clip, PlaceClipCommand.Mode mode) {
        int trackIdx = sourceTargetTrack(clip);
        clip.startTime = currentTime;
        clip.trackIndex = trackIdx;
        historyManager.execute(new PlaceClipCommand(timeline, clip, trackIdx, mode, () -> {
            updateCurrentClipEnd();
            refreshTimelineUI();
            saveProject();
        }));
        updateCurrentTime(clip.startTime + clip.duration);
        Platform.runLater(this::revealPlayhead);
    }

    /** Scrolls the timeline so the playhead is in view (it is not moved by playing here, so nothing else would). */
    private void revealPlayhead() {
        double playheadX = currentTime * pixelsPerSecond;
        double contentWidth = tracksPane.getWidth();
        double viewportWidth = tracksScrollPane.getViewportBounds().getWidth();
        double room = Math.max(1, contentWidth - viewportWidth);
        double scrollX = tracksScrollPane.getHvalue() * room;
        if (playheadX < scrollX || playheadX > scrollX + viewportWidth) {
            tracksScrollPane.setHvalue(Math.max(0, Math.min(1, (playheadX - viewportWidth * 0.5) / room)));
        }
    }

    /** Click on a Media tab file: the project pauses and the preview shows that file alone (Source view). */
    private void openInSource(Clip mediaClip) {
        if (sourcePreview == null) return;
        if (isPlaying) {
            stopPlayback();
            playBtn.setGraphic(playIcon);
        }
        sourcePreview.open(mediaClip);
    }

    // ====================================================================
    // CENTER — Preview Player
    // ====================================================================
    private VBox buildPreviewPanel() {
        VBox panel = new CardBox();
        panel.getStyleClass().add("editor-preview-panel");

        // Canvas / Preview
        StackPane canvas = new StackPane();
        canvas.getStyleClass().add("canvas-wrapper");
        VBox.setVgrow(canvas, Priority.ALWAYS);
        // The canvas is independent of the editing UI around it: it never asks for room (min 0) and nothing the
        // picture or the gizmo draws may spill over the panels.
        canvas.setMinSize(0, 0);
        javafx.scene.shape.Rectangle canvasClip = new javafx.scene.shape.Rectangle();
        canvasClip.widthProperty().bind(canvas.widthProperty());
        canvasClip.heightProperty().bind(canvas.heightProperty());
        canvasClip.setArcWidth(20);    // the stage's rounded corners (editor-studio.css)
        canvasClip.setArcHeight(20);
        canvas.setClip(canvasClip);

        // Initialize TimelineRenderer
        timelineRenderer = new TimelineRenderer(project, videoSettings);
        if (AppSettings.getInstance().isGpuPreview()) {
            timelineRenderer.enableGpuPreview(AppSettings.getInstance().isPreviewUseProxy());
        }
        Pane renderPane = timelineRenderer.getRenderPane();

        // Wrap in a Group to detach bounds from StackPane's layout system
        javafx.scene.Group renderGroup = new javafx.scene.Group(renderPane);
        renderGroup.setManaged(false); // crucial for allowing canvas to shrink smaller than the video settings
        canvas.getChildren().add(renderGroup);

        // On-canvas selection box + move / scale / rotate, above the picture and outside its scaling.
        previewGizmo = new com.vanvatcorporation.doubleclips.ui.renderer.PreviewGizmo(new com.vanvatcorporation.doubleclips.ui.renderer.PreviewGizmo.Host() {
            @Override public Timeline timeline() { return timeline; }
            @Override public float currentTime() { return currentTime; }
            @Override public boolean isPlaying() { return isPlaying; }
            @Override public Clip primarySelectedClip() { return selectedClip; }
            @Override public void selectClip(Clip clip) { EditorWindow.this.selectClip(clip); }
            @Override public void commit(String name, Runnable redo, Runnable undo) { executePropertyChange(name, redo, undo); }
            @Override public String fontsDirectory() { return com.vanvatcorporation.doubleclips.TextStyle.fontsDirOf(project); }
            @Override public MaskEditState maskEdit() { return maskEditState; }
            @Override public boolean moveTracked(Clip clip, double dx, double dy, double scaleX, double scaleY) {
                return MotionTrackWindow.moveTracked(EditorWindow.this, clip, dx, dy, scaleX, scaleY);
            }
            @Override public void clipChanged(Clip clip) {
                if (clip.viewRef instanceof ClipNode cn) {
                    cn.updateKeyframes(pixelsPerSecond);
                }
                saveProject();
                updatePropertiesPane();
                timelineRenderer.syncWorker(currentTime);
                if (previewGizmo != null) previewGizmo.refresh();
            }
        }, timelineRenderer, videoSettings);
        canvas.getChildren().add(previewGizmo.getNode());
        // Source view: a file clicked in the Media tab, shown over the project's picture (and gizmo) with its own controls.
        sourcePreview = new SourcePreview(project, videoSettings, new SourcePreview.Host() {
            @Override public int fps() { return rulerFps(); }
            @Override public void modeChanged(boolean source) { if (sourceControlsSwap != null) sourceControlsSwap.accept(source); }
            @Override public void addToTimeline(Clip clip, PlaceClipCommand.Mode mode) { addSourceClipToTimeline(clip, mode); }
            @Override public float[] savedRange(String clipName) { return mediaRanges.get(clipName); }
            @Override public void rangeChanged(String clipName, float in, float out, boolean whole) { rememberMediaRange(clipName, in, out, whole); }
        });
        // Dragging the source picture onto the timeline adds the chosen part (in / out), like dragging a Media tab file
        attachNewClipDrag(sourcePreview.overlay(), sourcePreview::chosenClip, false, null);
        // "Applying N feature..." while a clip feature is being pre-processed (see ClipProcessingTracker)
        processingBadge = new ProcessingBadge();
        StackPane.setAlignment(processingBadge, Pos.TOP_LEFT);
        StackPane.setMargin(processingBadge, new Insets(10));
        canvas.getChildren().add(processingBadge);
        canvas.getChildren().add(sourcePreview.overlay());   // on top of everything: the Source view covers the project picture
        startProcessingWatch();
        maskEditState.setOnChange(() -> { if (previewGizmo != null) previewGizmo.refresh(); });

        // Fits the picture into the canvas; runs when the canvas is resized AND when the project's canvas size changes.
        relayoutPreview = () -> {
            javafx.geometry.Bounds newBounds = canvas.getLayoutBounds();
            double w = newBounds.getWidth() - 32;
            double h = newBounds.getHeight() - 32;
            if (w <= 0 || h <= 0)
                return;

            double scale = Math.min(w / videoSettings.videoWidth, h / videoSettings.videoHeight);

            renderPane.setScaleX(scale);
            renderPane.setScaleY(scale);

            // Center the group in the canvas based on the unscaled dimensions
            renderGroup.setLayoutX(newBounds.getWidth() / 2.0 - videoSettings.videoWidth / 2.0);
            renderGroup.setLayoutY(newBounds.getHeight() / 2.0 - videoSettings.videoHeight / 2.0);
            Platform.runLater(() -> { if (previewGizmo != null) previewGizmo.refresh(); });
        };
        canvas.layoutBoundsProperty().addListener((obs, oldBounds, newBounds) -> relayoutPreview.run());

        // Playback Controls Row: the time on the left, the transport in the middle, the project's settings on the right
        HBox controls = new HBox(10);
        controls.setAlignment(Pos.CENTER);
        controls.getStyleClass().add("playback-controls");

        // Time display: where the playhead is, over how long the project is
        currentTimeLabel.getStyleClass().add("timecode-label");
        Label timeSep = new Label("/");
        timeSep.getStyleClass().add("timecode-separator");
        durationLabel.getStyleClass().addAll("timecode-label", "timecode-duration");
        durationLabel.setText(formatTimecode(timeline.duration)); // Mock duration
        HBox timePill = new HBox(currentTimeLabel, timeSep, durationLabel);
        timePill.getStyleClass().add("timecode-pill");
        timePill.setMinWidth(Region.USE_PREF_SIZE);

        Region pbLeft = new Region();
        HBox.setHgrow(pbLeft, Priority.ALWAYS);

        playBtn.setGraphic(playIcon);
        playBtn.getStyleClass().add("play-button-main");
        playBtn.setPickOnBounds(false);   // its shadow must not take clicks meant for the frame buttons beside it
        playBtn.setTooltip(new Tooltip(I18n.t("Play / Pause (Space)")));
        playBtn.setOnAction(e -> {
            triggerPlayAction();
        });
        // Start / one frame back / [play] / one frame on / end
        Button toStartBtn = transportButton(MaterialDesignS.SKIP_PREVIOUS, I18n.t("Go to start"), () -> seekFromTransport(0f));
        Button frameBackBtn = transportButton(MaterialDesignS.STEP_BACKWARD, I18n.t("Previous frame"), () -> stepFrame(-1));
        Button frameNextBtn = transportButton(MaterialDesignS.STEP_FORWARD, I18n.t("Next frame"), () -> stepFrame(1));
        Button toEndBtn = transportButton(MaterialDesignS.SKIP_NEXT, I18n.t("Go to end"), () -> seekFromTransport(timeline.duration));
        HBox transport = new HBox(4, toStartBtn, frameBackBtn, playBtn, frameNextBtn, toEndBtn);
        transport.setAlignment(Pos.CENTER);
        transport.setMinWidth(Region.USE_PREF_SIZE);

        Region pbRight = new Region();
        HBox.setHgrow(pbRight, Priority.ALWAYS);

        // Quality labels (like CapCut)
        // They show the project's real settings and open them: a change takes effect here at once (see onVideoSettingsChanged).
        fpsBadge = buildStatBadge(String.valueOf(videoSettings.frameRate));
        resBadge = buildStatBadge(resolutionBadgeText());
        aspectBadge = buildStatBadge(AspectRatios.label(videoSettings.videoWidth, videoSettings.videoHeight));
        // One click on a chip changes just that setting (a short menu); the "more" chip opens all the video settings.
        quickEdit(fpsBadge, I18n.t("Change the frame rate"), this::frameRateMenu);
        quickEdit(resBadge, I18n.t("Change the resolution"), this::resolutionMenu);
        quickEdit(aspectBadge, I18n.t("Change the aspect ratio"), this::aspectRatioMenu);
        Label moreBadge = buildStatBadge("");
        moreBadge.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignD.DOTS_HORIZONTAL));
        moreBadge.setCursor(javafx.scene.Cursor.HAND);
        moreBadge.setTooltip(new Tooltip(I18n.t("Video settings")));
        moreBadge.setOnMouseClicked(e -> openVideoSettings());
        // The level bars (left / right) of what is being heard
        AudioMeter audioMeter = new AudioMeter(lr -> { if (timelineRenderer != null) timelineRenderer.audioLevels(lr); });
        Tooltip.install(audioMeter, new Tooltip(I18n.t("Audio level")));
        HBox specChips = new HBox(fpsBadge, resBadge, aspectBadge, moreBadge);
        specChips.getStyleClass().add("spec-chips");
        specChips.setMinWidth(Region.USE_PREF_SIZE);

        Button fullScreenBtn = new Button();
        fullScreenBtn.setGraphic(new FontIcon(MaterialDesignF.FULLSCREEN));
        fullScreenBtn.getStyleClass().add("transport-button");
        fullScreenBtn.setTooltip(new Tooltip(I18n.t("Full screen")));
        fullScreenBtn.setOnAction(e -> togglePreviewFullScreen(canvas, panel));

        fullScreenBtn.setMinWidth(Region.USE_PREF_SIZE);
        controls.getChildren().addAll(
                timePill,
                pbLeft, transport, pbRight,
                audioMeter, specChips, fullScreenBtn);
        // A narrow preview keeps what matters. The row may be squeezed below what its parts need (min width 0, so it never
        // pushes the panels beside it away or slides under them); then parts are hidden, least important first, until the
        // rest fits: the start / end buttons, the level meter, the settings chips, the duration, the frame steps. The current
        // time, play and full screen always stay.
        controls.setMinWidth(0);
        javafx.scene.Node[][] dropOrder = {
                {toStartBtn, toEndBtn}, {audioMeter}, {specChips}, {timeSep, durationLabel}, {frameBackBtn, frameNextBtn}
        };
        Runnable fitControls = () -> {
            for (javafx.scene.Node[] group : dropOrder) for (javafx.scene.Node n : group) { n.setVisible(true); n.setManaged(true); }
            double available = controls.getWidth();
            if (available <= 0) return;
            for (javafx.scene.Node[] group : dropOrder) {
                if (rowWidth(controls) <= available) break;
                for (javafx.scene.Node n : group) { n.setVisible(false); n.setManaged(false); }
            }
        };
        controls.widthProperty().addListener((o, was, now) -> fitControls.run());
        durationLabel.textProperty().addListener((o, was, now) -> Platform.runLater(fitControls));

        // The project's playback row gives way to the source's own while the Source view is up.
        sourceControlsSwap = on -> {
            controls.setVisible(!on);
            controls.setManaged(!on);
        };
        panel.getChildren().addAll(canvas, controls, sourcePreview.controls(), sourcePreview.tabs());
        return panel;
    }

    private java.util.function.Consumer<Boolean> sourceControlsSwap;
    private Label fpsBadge, resBadge, aspectBadge;

    /** What the managed children of a row need side by side: their preferred widths, the gaps and the padding. */
    private static double rowWidth(HBox row) {
        double w = row.getInsets().getLeft() + row.getInsets().getRight();
        int shown = 0;
        for (javafx.scene.Node n : row.getChildren()) {
            if (!n.isManaged()) continue;
            if (n instanceof Region r && HBox.getHgrow(r) == Priority.ALWAYS && r.getChildrenUnmodifiable().isEmpty()) {
                shown++;   // a spacer: it takes only what is left over
                continue;
            }
            w += n.prefWidth(-1);
            shown++;
        }
        return w + row.getSpacing() * Math.max(0, shown - 1);
    }

    // ── the chips under the player: one click changes that one setting ────────────────────────────────────

    private void quickEdit(Label chip, String tip, java.util.function.Supplier<ContextMenu> menu) {
        chip.setCursor(javafx.scene.Cursor.HAND);
        chip.setTooltip(new Tooltip(tip));
        chip.setOnMouseClicked(e -> {
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            menu.get().show(chip, javafx.geometry.Side.TOP, 0, -4);
        });
    }

    /** The common frame rates (and the project's own, if it is another), then "Custom..." for the full settings. */
    private ContextMenu frameRateMenu() {
        ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
        ToggleGroup group = new ToggleGroup();
        java.util.TreeSet<Integer> rates = new java.util.TreeSet<>(java.util.List.of(24, 25, 30, 50, 60, 120));
        rates.add(videoSettings.frameRate);
        for (int fps : rates) {
            RadioMenuItem item = new RadioMenuItem(fps + " fps");
            item.setToggleGroup(group);
            item.setSelected(fps == videoSettings.frameRate);
            item.setOnAction(e -> {
                if (fps == videoSettings.frameRate) return;
                if (isPlaying) triggerPlayAction();
                changeProjectFrameRate(fps);
            });
            menu.getItems().add(item);
        }
        menu.getItems().addAll(new SeparatorMenuItem(), customItem());
        return menu;
    }

    /**
     * The common resolutions in the canvas's own shape: the shorter side becomes 720 / 1080 / 1440 / 2160 and the longer one
     * keeps the aspect ratio (a vertical 1080 x 1920 goes to 720 x 1280, a square stays square), both sides even.
     */
    private ContextMenu resolutionMenu() {
        ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
        ToggleGroup group = new ToggleGroup();
        int w = videoSettings.videoWidth, h = videoSettings.videoHeight;
        int shortSide = Math.min(w, h);
        for (int target : new int[]{720, 1080, 1440, 2160}) {
            int longSide = Math.max(w, h) * target / Math.max(1, shortSide);
            longSide -= longSide % 2;
            final int newW = w >= h ? longSide : target, newH = w >= h ? target : longSide;
            String label = target + "p" + (target == 2160 ? " (4K)" : "") + "   " + newW + " \u00d7 " + newH;
            RadioMenuItem item = new RadioMenuItem(label);
            item.setToggleGroup(group);
            item.setSelected(newW == w && newH == h);
            item.setOnAction(e -> {
                if (newW == videoSettings.videoWidth && newH == videoSettings.videoHeight) return;
                if (isPlaying) triggerPlayAction();
                videoSettings.videoWidth = newW;
                videoSettings.videoHeight = newH;
                onVideoSettingsChanged(new VideoSettingsDialog.Change(true, false, false));
            });
            menu.getItems().add(item);
        }
        menu.getItems().addAll(new SeparatorMenuItem(), customItem());
        return menu;
    }

    /**
     * The popular aspect ratios (wide, then tall, then square). Picking one keeps the resolution - the shorter side - and
     * recomputes the longer one, so 1080p stays 1080p: 16:9 is 1920 x 1080, 9:16 is 1080 x 1920, 1:1 is 1080 x 1080.
     * Any other shape is typed in the Video settings.
     */
    private ContextMenu aspectRatioMenu() {
        ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
        ToggleGroup group = new ToggleGroup();
        int w = videoSettings.videoWidth, h = videoSettings.videoHeight;
        AspectRatios.Preset current = AspectRatios.presetOf(w, h);
        java.util.List<java.util.List<AspectRatios.Preset>> sections =
                java.util.List.of(AspectRatios.LANDSCAPE, AspectRatios.PORTRAIT, java.util.List.of(AspectRatios.SQUARE));
        for (int i = 0; i < sections.size(); i++) {
            if (i > 0) menu.getItems().add(new SeparatorMenuItem());
            for (AspectRatios.Preset preset : sections.get(i)) {
                int[] size = AspectRatios.withRatio(preset, w, h);
                RadioMenuItem item = new RadioMenuItem(preset.label + "   " + size[0] + " \u00d7 " + size[1], ratioShape(preset));
                item.setToggleGroup(group);
                item.setSelected(preset == current);
                item.setOnAction(e -> {
                    if (size[0] == videoSettings.videoWidth && size[1] == videoSettings.videoHeight) return;
                    if (isPlaying) triggerPlayAction();
                    videoSettings.videoWidth = size[0];
                    videoSettings.videoHeight = size[1];
                    onVideoSettingsChanged(new VideoSettingsDialog.Change(true, false, false));
                });
                menu.getItems().add(item);
            }
        }
        menu.getItems().addAll(new SeparatorMenuItem(), customItem());
        return menu;
    }

    /** A small outline of the ratio's shape (at most 16 x 16) for its menu item. */
    private static javafx.scene.Node ratioShape(AspectRatios.Preset preset) {
        double k = 16.0 / Math.max(preset.w, preset.h);
        javafx.scene.shape.Rectangle r = new javafx.scene.shape.Rectangle(Math.max(3, preset.w * k), Math.max(3, preset.h * k));
        r.setFill(javafx.scene.paint.Color.TRANSPARENT);
        r.setStroke(javafx.scene.paint.Color.GRAY);
        r.setStrokeWidth(1.2);
        javafx.scene.layout.StackPane box = new javafx.scene.layout.StackPane(r);
        box.setMinSize(18, 18);
        box.setPrefSize(18, 18);
        return box;
    }

    private MenuItem customItem() {
        MenuItem more = new MenuItem(I18n.t("More video settings..."));
        more.setOnAction(e -> openVideoSettings());
        return more;
    }

    // ── full screen ───────────────────────────────────────────────────────────────────────────────────────

    private Stage previewFullScreen;

    /**
     * Shows the preview canvas alone on a full-screen stage: the canvas itself is moved there (so the GPU picture, the
     * source view and the playback all carry on untouched) and put back where it was when full screen ends.
     * <p>
     * The stage has no owner on purpose: macOS can't put a window that belongs to another one into full screen (it silently
     * stays a small window). It is also sized to the whole screen the editor is on before it is shown, so even where full
     * screen isn't granted it covers the screen.
     * <p>
     * A floating control bar (play, time, scrubber, leave) sits at the bottom; it can be dragged anywhere and fades out,
     * with the mouse pointer, after 2 s without the mouse moving. Space plays / pauses, the arrow keys step a frame, Esc,
     * F or a double click on the picture leave.
     */
    private void togglePreviewFullScreen(StackPane canvas, VBox panel) {
        if (previewFullScreen != null) {
            if (previewFullScreen.isFullScreen()) previewFullScreen.setFullScreen(false);
            else previewFullScreen.close();
            return;
        }
        int index = panel.getChildren().indexOf(canvas);
        if (index < 0) return;
        javafx.scene.Node clip = canvas.getClip();
        String style = canvas.getStyle();
        panel.getChildren().remove(canvas);
        canvas.setClip(null);
        canvas.setStyle("-fx-background-color: black; -fx-background-radius: 0; -fx-border-width: 0;");
        if (previewGizmo != null) previewGizmo.getNode().setVisible(false);   // no selection box over a full-screen picture

        javafx.stage.Screen screen = javafx.stage.Screen.getScreensForRectangle(getX(), getY(), Math.max(1, getWidth()), Math.max(1, getHeight()))
                .stream().findFirst().orElse(javafx.stage.Screen.getPrimary());
        javafx.geometry.Rectangle2D area = screen.getBounds();

        FullScreenBar bar = new FullScreenBar(area.getWidth());
        StackPane root = new StackPane(canvas, bar.node);
        root.setStyle("-fx-background-color: black;");
        StackPane.setAlignment(bar.node, Pos.BOTTOM_CENTER);
        StackPane.setMargin(bar.node, new Insets(0, 0, 48, 0));
        Scene scene = new Scene(root, area.getWidth(), area.getHeight(), javafx.scene.paint.Color.BLACK);
        if (getScene() != null) scene.getStylesheets().setAll(getScene().getStylesheets());

        Stage stage = new Stage();
        stage.setTitle(getTitle());
        stage.getIcons().setAll(getIcons());
        stage.setScene(scene);
        stage.setX(area.getMinX());
        stage.setY(area.getMinY());
        stage.setWidth(area.getWidth());
        stage.setHeight(area.getHeight());
        stage.setFullScreenExitHint("");   // no banner over the picture: the bar has a leave button
        // Leaving: out of full screen FIRST, and the window closes once macOS has taken it out (the listener below), the way Esc
        // does it. Closing a window that is still in macOS full screen froze the app.
        Runnable leave = () -> {
            if (stage.isFullScreen()) stage.setFullScreen(false);
            else stage.close();
        };
        bar.onLeave = leave;
        bar.attach(scene, root);

        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            switch (e.getCode()) {
                case SPACE -> { triggerPlayAction(); e.consume(); }
                case LEFT -> { stepFrame(-1); e.consume(); }
                case RIGHT -> { stepFrame(1); e.consume(); }
                case F -> { leave.run(); e.consume(); }
                default -> { }
            }
        });
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_CLICKED, e -> {
            if (e.getClickCount() == 2 && !bar.contains(e.getTarget())) { leave.run(); e.consume(); }
        });
        // The preview goes back into the editor (once, whichever comes first: leaving full screen, or the window closing).
        final boolean[] restored = {false};
        Runnable restore = () -> {
            if (restored[0]) return;
            restored[0] = true;
            previewFullScreen = null;
            bar.detach();
            root.getChildren().remove(canvas);
            canvas.setClip(clip);
            canvas.setStyle(style);
            panel.getChildren().add(Math.min(index, panel.getChildren().size()), canvas);
            if (previewGizmo != null) {
                previewGizmo.getNode().setVisible(true);
                previewGizmo.refresh();
            }
            if (relayoutPreview != null) Platform.runLater(relayoutPreview);
            requestFocus();
        };
        // Out of full screen (Esc, the bar, F, a double click, the green button): the preview is back in the editor at once,
        // the emptied window turns invisible and is closed only after macOS has played its leave-full-screen animation.
        // Closing it during that animation left a black window behind (macOS keeps drawing the window being animated).
        stage.fullScreenProperty().addListener((o, was, now) -> {
            if (!was || now) return;
            restore.run();
            stage.setOpacity(0);
            javafx.animation.PauseTransition settle = new javafx.animation.PauseTransition(javafx.util.Duration.millis(900));
            settle.setOnFinished(ev -> stage.close());
            settle.play();
        });
        stage.setOnHidden(e -> restore.run());
        previewFullScreen = stage;
        stage.show();
        // After the window is on screen: a full-screen request made before that is dropped on macOS.
        Platform.runLater(() -> stage.setFullScreen(true));
    }

    /**
     * The full-screen player's controls: [grip] [play] 00:00:01:15 / 00:00:42:12 [----scrubber----] [leave]. It follows the
     * editor's playhead (an animation timer reads it every frame), can be dragged by its grip or background, and fades out
     * after {@link #IDLE} without the mouse moving - never while the mouse is over it or it is being used.
     */
    private final class FullScreenBar {
        private final javafx.util.Duration IDLE = javafx.util.Duration.seconds(2);
        final HBox node = new HBox(12);
        private final Button play = new Button();
        private final Label time = new Label();
        private final Slider scrub = new Slider(0, 1, 0);
        private final Button leave = new Button();
        private final FontIcon playGlyph = new FontIcon(MaterialDesignP.PLAY), pauseGlyph = new FontIcon(MaterialDesignP.PAUSE);
        private final javafx.animation.FadeTransition fade = new javafx.animation.FadeTransition(javafx.util.Duration.millis(350), node);
        private final javafx.animation.PauseTransition idle = new javafx.animation.PauseTransition(IDLE);
        private javafx.animation.AnimationTimer follow;
        private Scene scene;
        Runnable onLeave = () -> { };
        private boolean dragging, timerSetsValue, resumeAfterScrub;
        private double grabX, grabY;
        private boolean shownPlaying = false;

        FullScreenBar(double screenWidth) {
            node.setAlignment(Pos.CENTER_LEFT);
            node.setPadding(new Insets(10, 16, 10, 12));
            node.setStyle("-fx-background-color: rgba(18,18,20,0.86); -fx-background-radius: 14;"
                    + " -fx-effect: dropshadow(gaussian, rgba(0,0,0,0.45), 18, 0, 0, 4);");
            node.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            node.setPrefWidth(Math.max(420, Math.min(960, screenWidth * 0.55)));
            node.setCursor(javafx.scene.Cursor.MOVE);

            FontIcon grip = new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignD.DRAG_VERTICAL);
            for (FontIcon icon : new FontIcon[]{grip, playGlyph, pauseGlyph}) {
                icon.setIconColor(javafx.scene.paint.Color.WHITE);
                icon.setIconSize(20);
            }
            grip.setIconColor(javafx.scene.paint.Color.gray(0.55));
            FontIcon exitGlyph = new FontIcon(MaterialDesignF.FULLSCREEN_EXIT);
            exitGlyph.setIconColor(javafx.scene.paint.Color.WHITE);
            exitGlyph.setIconSize(20);

            String flat = "-fx-background-color: transparent; -fx-padding: 4; -fx-cursor: hand;";
            play.setGraphic(playGlyph);
            play.setStyle(flat);
            play.setFocusTraversable(false);
            play.setTooltip(new Tooltip(I18n.t("Play / Pause (Space)")));
            play.setOnAction(e -> triggerPlayAction());
            leave.setGraphic(exitGlyph);
            leave.setStyle(flat);
            leave.setFocusTraversable(false);
            leave.setTooltip(new Tooltip(I18n.t("Leave full screen (Esc)")));
            leave.setOnAction(e -> onLeave.run());

            time.setStyle("-fx-text-fill: white; -fx-font-family: 'Menlo', 'Consolas', monospace; -fx-font-size: 13px;");
            time.setMinWidth(Region.USE_PREF_SIZE);
            scrub.setFocusTraversable(false);
            scrub.setCursor(javafx.scene.Cursor.HAND);
            HBox.setHgrow(scrub, Priority.ALWAYS);
            scrub.setMaxWidth(Double.MAX_VALUE);
            node.getChildren().addAll(grip, play, time, scrub, leave);

            // Scrubbing: the playhead follows the thumb; a playing preview pauses while the thumb is held, then goes on.
            scrub.valueChangingProperty().addListener((o, was, now) -> {
                if (now) {
                    resumeAfterScrub = isPlaying;
                    if (isPlaying) triggerPlayAction();
                } else if (resumeAfterScrub) {
                    resumeAfterScrub = false;
                    if (!isPlaying) triggerPlayAction();
                }
            });
            scrub.valueProperty().addListener((o, was, now) -> {
                if (timerSetsValue) return;
                updateCurrentTime(snapToFrame(Math.max(0f, Math.min(now.floatValue(), timeline.duration))));
            });

            // Dragging the bar by anything but its controls.
            node.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
                if (isControl(e.getTarget())) return;
                dragging = true;
                grabX = e.getSceneX() - node.getTranslateX();
                grabY = e.getSceneY() - node.getTranslateY();
                e.consume();
            });
            node.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, e -> {
                if (!dragging) return;
                javafx.scene.Parent parent = node.getParent();
                double tx = e.getSceneX() - grabX, ty = e.getSceneY() - grabY;
                if (parent instanceof Region area) {
                    // keep the whole bar on the screen
                    tx = Math.max(-node.getLayoutX(), Math.min(area.getWidth() - node.getLayoutX() - node.getWidth(), tx));
                    ty = Math.max(-node.getLayoutY(), Math.min(area.getHeight() - node.getLayoutY() - node.getHeight(), ty));
                }
                node.setTranslateX(tx);
                node.setTranslateY(ty);
                e.consume();
            });
            node.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> dragging = false);
            node.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_CLICKED, javafx.event.Event::consume);

            fade.setToValue(0);
            idle.setOnFinished(e -> {
                if (node.isHover() || dragging || scrub.isValueChanging()) {
                    idle.playFromStart();
                    return;
                }
                fade.playFromStart();
                if (scene != null) scene.setCursor(javafx.scene.Cursor.NONE);
            });
        }

        private boolean isControl(Object target) {
            return within(target, play) || within(target, leave) || within(target, scrub);
        }

        boolean contains(Object target) {
            return within(target, node);
        }

        private boolean within(Object target, javafx.scene.Node container) {
            for (javafx.scene.Node n = target instanceof javafx.scene.Node t ? t : null; n != null; n = n.getParent()) {
                if (n == container) return true;
            }
            return false;
        }

        /** Shows the bar (and the pointer) and restarts the fade-out countdown. */
        private void wake() {
            fade.stop();
            node.setOpacity(1);
            if (scene != null) scene.setCursor(javafx.scene.Cursor.DEFAULT);
            idle.playFromStart();
        }

        void attach(Scene scene, StackPane root) {
            this.scene = scene;
            javafx.event.EventHandler<javafx.scene.input.MouseEvent> moved = e -> wake();
            scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_MOVED, moved);
            scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, moved);
            scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, moved);
            scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> wake());
            follow = new javafx.animation.AnimationTimer() {
                @Override public void handle(long now) { refresh(); }
            };
            follow.start();
            refresh();
            wake();
        }

        private void refresh() {
            float duration = Math.max(0.001f, timeline.duration);
            time.setText(formatTimecode(currentTime) + "  /  " + formatTimecode(timeline.duration));
            if (!scrub.isValueChanging()) {
                timerSetsValue = true;
                try {
                    if (scrub.getMax() != duration) scrub.setMax(duration);
                    scrub.setValue(Math.min(currentTime, duration));
                } finally {
                    timerSetsValue = false;
                }
            }
            if (shownPlaying != isPlaying) {
                shownPlaying = isPlaying;
                play.setGraphic(isPlaying ? pauseGlyph : playGlyph);
            }
        }

        void detach() {
            if (follow != null) follow.stop();
            idle.stop();
            fade.stop();
        }
    }    /** Re-fits the preview picture into its canvas (set when the canvas is built). */
    private Runnable relayoutPreview;

    /** "1080p": the shorter side of the canvas, so a vertical 1080 x 1920 also reads 1080p. */
    private String resolutionBadgeText() {
        return Math.min(videoSettings.videoWidth, videoSettings.videoHeight) + "p";
    }

    private void openVideoSettings() {
        if (isPlaying) triggerPlayAction(); // a canvas that changes under a playing preview helps nobody
        VideoSettingsDialog.Change change = VideoSettingsDialog.show(this, videoSettings);
        if (change != null) onVideoSettingsChanged(change);
    }

    /**
     * The project's video settings were changed (from the badges under the player, or from the export window): what each
     * change touches is rebuilt now, so there is no need to leave the editor and come back.
     *  - canvas size: the preview picture is resized and a new preview worker started at that size, the picture is re-fitted
     *    into the canvas and the on-canvas gizmo follows;
     *  - frame rate: the keyframes snap to the new frame grid (as when a project is opened), the clips follow in
     *    refreshTimelineUI, and the ruler and the timecodes count in the new frames.
     */
    @Override
    public void changeProjectFrameRate(int fps) {
        if (fps < 1 || fps == videoSettings.frameRate) return;
        videoSettings.frameRate = fps;
        onVideoSettingsChanged(new VideoSettingsDialog.Change(false, true, false));
    }

    public void onVideoSettingsChanged(VideoSettingsDialog.Change change) {
        rememberVideoSettings();
        ProjectRepository.getInstance().saveVideoSettings(project, videoSettings);
        fpsBadge.setText(String.valueOf(videoSettings.frameRate));
        resBadge.setText(resolutionBadgeText());
        aspectBadge.setText(AspectRatios.label(videoSettings.videoWidth, videoSettings.videoHeight));
        topBarSubtitle.setText(topBarSubtitleText());
        if (change.frameRate) {
            for (Clip clip : timeline.getAllClips()) clip.keyframes.reassignKeyframes(videoSettings.frameRate);
        }
        if (change.size || change.frameRate) {
            timelineRenderer.applyVideoSettings();
        }
        if (change.size && relayoutPreview != null) relayoutPreview.run();
        if (change.size && sourcePreview != null) sourcePreview.applyVideoSettings();
        if (change.frameRate && sourcePreview != null) sourcePreview.frameRateChanged();
        refreshTimelineUI(); // the ruler, the clips on the new frame grid, the duration
        currentTimeLabel.setText(formatTimecode(currentTime));
        durationLabel.setText(formatTimecode(timeline.duration));
        if (previewGizmo != null) previewGizmo.refresh();
        saveProject();
    }

    private Button transportButton(org.kordamp.ikonli.Ikon icon, String tip, Runnable action) {
        Button b = new Button();
        b.setGraphic(new FontIcon(icon));
        b.getStyleClass().add("transport-button");
        b.setTooltip(new Tooltip(tip));
        b.setOnAction(e -> action.run());
        return b;
    }

    /** One frame back ({@code -1}) or on ({@code +1}) from the frame the playhead is on: the transport's frame buttons and the arrow keys. */
    private void stepFrame(int frames) {
        seekFromTransport(snapToFrame(currentTime) + frames / (float) Math.max(1, videoSettings.frameRate));
    }

    /**
     * True when a frame-step key should be left alone: the Source view is up (it has its own timeline), or a control that
     * itself uses the arrow keys has the focus (a slider, a list, a menu button...). Only checked for keys without a modifier.
     */
    private boolean frameStepKeyBusy(javafx.scene.input.KeyEvent event) {
        if (sourcePreview != null && sourcePreview.isActive()) return true;
        if (event.isShortcutDown() || event.isControlDown() || event.isMetaDown() || event.isAltDown()) return false;
        javafx.scene.Node n = event.getTarget() instanceof javafx.scene.Node ? (javafx.scene.Node) event.getTarget() : null;
        for (; n != null; n = n.getParent()) {
            if (n instanceof javafx.scene.control.Slider || n instanceof javafx.scene.control.ListView
                    || n instanceof javafx.scene.control.TreeView || n instanceof javafx.scene.control.TableView
                    || n instanceof javafx.scene.control.ComboBox || n instanceof javafx.scene.control.ChoiceBox
                    || n instanceof javafx.scene.control.Spinner || n instanceof javafx.scene.control.TabPane) return true;
        }
        return false;
    }

    /** The transport's start / end / frame buttons: playback stops, and the playhead lands on a whole frame inside the project. */
    private void seekFromTransport(float time) {
        if (sourcePreview != null && sourcePreview.isActive()) sourcePreview.showProject();
        if (isPlaying) triggerPlayAction();
        updateCurrentTime(snapToFrame(Math.max(0f, Math.min(time, timeline.duration))));
    }

    private Label buildStatBadge(String text) {
        Label lbl = new Label(text);
        lbl.getStyleClass().add("stat-badge");
        return lbl;
    }

    // ====================================================================
    // RIGHT PANEL — Properties / Smart Suggestions
    // ====================================================================
    private VBox buildRightPanel() {
        VBox panel = new CardBox();
        panel.setPrefWidth(280);
        panel.setMinWidth(220);
        panel.setMaxWidth(360);
        panel.getStyleClass().add("editor-right-panel");

        // Smart suggestions card
        VBox suggestionsCard = new VBox(10);
        suggestionsCard.setPadding(new Insets(16));
        suggestionsCard.getStyleClass().add("suggestions-card");

        Label suggTitle = new Label(I18n.t("Smart suggestions"));
        suggTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");
        Label suggSub = new Label(I18n.t("Find out how your video\ncan be improved"));
        suggSub.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        Button analyzeBtn = new Button(I18n.t("+ Analyze"));
        analyzeBtn.getStyleClass().add("analyze-button");

        suggestionsCard.getChildren().addAll(suggTitle, suggSub, analyzeBtn);

        // Global edits section
        VBox globalEdits = new VBox(4);
        globalEdits.setPadding(new Insets(16));
        Label geTitle = new Label(I18n.t("Global edits"));
        geTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");
        globalEdits.getChildren().add(geTitle);

        String[] edits = { "Make colors better", "Make colors consistent", "Make volume consistent",
                "Make voice clearer" };
        for (String edit : edits) {
            HBox row = new HBox(10);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(8, 12, 8, 12));
            row.getStyleClass().add("global-edit-row");
            Label lbl = new Label(I18n.t(edit));
            lbl.setStyle("-fx-font-size: 12px;");
            Region rs = new Region();
            HBox.setHgrow(rs, Priority.ALWAYS);
            ToggleButton toggle = new ToggleButton();
            toggle.getStyleClass().add("pill-toggle");
            row.getChildren().addAll(lbl, rs, toggle);
            globalEdits.getChildren().add(row);
        }

        propertyPanel = new PropertyPanel(this);
        ScrollPane rightScroll = new ScrollPane(propertyPanel);
        rightScroll.setFitToWidth(true);
        VBox.setVgrow(rightScroll, Priority.ALWAYS);
        rightScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        panel.getChildren().addAll(propertyPanel.getTabStrip(), rightScroll);

        // Setup initial properties view
        updatePropertiesPane();

        return panel;
    }

    /** What the panel was made from, or null when that isn't one clip: see {@link #clipMoved}. */
    private java.util.List<Object> paneShows;

    private java.util.List<Object> paneContent() {
        if (propertyPanel == null || selectedClip == null || selectedClips.size() != 1) return null;
        com.google.gson.JsonObject clip = PANE_GSON.toJsonTree(selectedClip).getAsJsonObject();
        for (com.google.gson.JsonObject o : new com.google.gson.JsonObject[]{clip, clip.get("endTransition") instanceof com.google.gson.JsonObject t ? t : clip}) {
            o.remove("startTime");
            o.remove("trackIndex");
        }
        // Moving puts both ends on whole frames: the length changes by a rounding error.
        for (String length : new String[]{"duration", "startClipTrim", "endClipTrim"})
            if (clip.has(length)) clip.addProperty(length, Math.round(clip.get(length).getAsDouble() * 1000));
        Clip next = getTransitionNextClip(selectedClip);
        return java.util.Arrays.asList(System.identityHashCode(selectedClip), clip, next == null ? 0 : System.identityHashCode(next));
    }
    private static final com.google.gson.Gson PANE_GSON = com.vanvatcorporation.doubleclips.ProjectGson.forSave();

    /** A clip was let go: when the panel shows that clip and only its place changed, the values follow and nothing is built again. */
    private void clipMoved() {
        java.util.List<Object> now = paneShows == null || holdRefresh ? null : paneContent();
        if (now == null || !now.equals(paneShows)) { updatePropertiesPane(); return; }
        paneWaits = false;
        propertyUpdaters.forEach(Runnable::run);
        if (previewGizmo != null) previewGizmo.refresh();
    }

    @Override
    public void updatePropertiesPane() {
        if (holdRefresh) { heldPane = true; return; }
        if (clipHeld) { paneWaits = true; return; }
        paneWaits = false;
        if (propertyPanel != null) {
            propertyUpdaters.clear();
            propertyPanel.update();
            paneShows = paneContent();
        }
        if (previewGizmo != null) previewGizmo.refresh();
    }

    // ====================================================================
    // BOTTOM — Timeline
    // ====================================================================
    private VBox buildTimelineArea() {
        VBox timeline = new CardBox();
        timeline.setPrefHeight(280);
        timeline.setMinHeight(160);
        timeline.getStyleClass().add("editor-timeline");

        // --- Editing toolbar ---
        HBox toolbar = new HBox(2);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.getStyleClass().add("timeline-toolbar");

        // Selection / trim tools (left cluster)
        Button selectTool = buildToolBtn(MaterialDesignC.CURSOR_DEFAULT_OUTLINE);
        selectTool.setTooltip(new Tooltip(I18n.t("Select")));
        Button sliceTool = buildToolBtn(MaterialDesignS.SCISSORS_CUTTING);
        sliceTool.setTooltip(new Tooltip(I18n.t("Split at playhead")));
        sliceToolButton = sliceTool;
        sliceTool.setOnAction(e -> handleSplitOrJoin());

        Button detachTool = buildToolBtn(MaterialDesignW.WAVEFORM);
        detachTool.setTooltip(new Tooltip(I18n.t("Detach audio from video")));
        detachTool.setOnAction(e -> handleDetachAudio());
        detachAudioButton = detachTool;
        detachTool.setDisable(true);

        Button trimLeft = buildToolBtn(MaterialDesignF.FORMAT_INDENT_DECREASE);
        trimLeft.setTooltip(new Tooltip(I18n.t("Trim start")));
        Button trimRight = buildToolBtn(MaterialDesignF.FORMAT_INDENT_INCREASE);
        trimRight.setTooltip(new Tooltip(I18n.t("Trim end")));
        Button deleteTool = buildToolBtn(MaterialDesignT.TRASH_CAN_OUTLINE);
        deleteTool.setTooltip(new Tooltip(I18n.t("Delete")));
        deleteTool.setOnAction(e -> handleDelete());

        Button groupTool = buildToolBtn(MaterialDesignL.LINK);
        groupTool.setTooltip(new Tooltip(I18n.t("Group (select 2 or more clips)")));
        groupTool.setOnAction(e -> handleGroup());
        Button ungroupTool = buildToolBtn(MaterialDesignL.LINK_OFF);
        ungroupTool.setTooltip(new Tooltip(I18n.t("Ungroup")));
        ungroupTool.setOnAction(e -> handleUngroup());

        Region toolSpacer = new Region();
        HBox.setHgrow(toolSpacer, Priority.ALWAYS);

        // Right cluster (zoom, waveform toggle, snap)
        zoomSlider = new Slider(1, 2000, 100); // 1px to 1000px per second
        zoomSlider.setPrefWidth(110);
        zoomSlider.setTooltip(new Tooltip(I18n.t("Zoom")));
        // A step of zoom either way, around the playhead like the slider
        Button zoomOutBtn = buildToolBtn(MaterialDesignM.MAGNIFY_MINUS_OUTLINE);
        zoomOutBtn.setTooltip(new Tooltip(I18n.t("Zoom out")));
        zoomOutBtn.setOnAction(e -> requestZoomFactor(1 / 1.4));
        Button zoomInBtn = buildToolBtn(MaterialDesignM.MAGNIFY_PLUS_OUTLINE);
        zoomInBtn.setTooltip(new Tooltip(I18n.t("Zoom in")));
        zoomInBtn.setOnAction(e -> requestZoomFactor(1.4));
        zoomSlider.getStyleClass().add("timeline-zoom-slider");
        zoomSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (suppressZoomSliderListener) return; // our own sync after a cursor zoom
            requestZoom(newVal.doubleValue());
        });

        Button keyframeBtn = buildToolBtn(MaterialDesignD.DIAMOND);
        keyframeBtn.setTooltip(new Tooltip(I18n.t("Add Keyframe at Playhead")));
        keyframeBtn.setOnAction(e -> handleAddKeyframe());

        Button clearKfBtn = buildToolBtn(MaterialDesignD.DIAMOND_OUTLINE);
        clearKfBtn.setTooltip(new Tooltip(I18n.t("Clear All Keyframes")));
        clearKfBtn.setOnAction(e -> handleClearKeyframes());

        Button textTool = buildToolBtn(MaterialDesignF.FORMAT_TEXT);
        textTool.setTooltip(new Tooltip(I18n.t("Add Text Clip")));
        textTool.setOnAction(e -> handleAddText());

        // Advanced editing (experimental): only there while the setting is on
        Button scriptTool = buildToolBtn(MaterialDesignF.FUNCTION_VARIANT);
        scriptTool.setTooltip(new Tooltip(I18n.t("Add Script Clip (experimental)")));
        scriptTool.setOnAction(e -> handleAddScript());
        scriptTool.visibleProperty().bind(com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().advancedEditingProperty());
        scriptTool.managedProperty().bind(scriptTool.visibleProperty());

        Button markerTool = buildToolBtn(MaterialDesignF.FLAG_OUTLINE);
        markerTool.setTooltip(new Tooltip(I18n.t("Add or remove a trigger marker at the playhead (experimental)")));
        markerTool.setOnAction(e -> toggleTriggerMarker());
        markerTool.visibleProperty().bind(scriptTool.visibleProperty());
        markerTool.managedProperty().bind(markerTool.visibleProperty());

        Button micBtn = buildToolBtn(MaterialDesignM.MICROPHONE);
        micBtn.setTooltip(new Tooltip(I18n.t("Voiceover")));
        micBtn.setOnAction(e -> openVoiceover());

        // Preview options button (left of zoom slider)
        Button previewOptionsBtn = buildToolBtn(MaterialDesignT.TUNE_VARIANT);
        previewOptionsBtn.setTooltip(new Tooltip(I18n.t("Preview Options")));
        javafx.stage.Popup previewOptionsPopup = buildPreviewOptionsPopup();
        previewOptionsBtn.setOnAction(e -> {
            if (previewOptionsPopup.isShowing()) {
                previewOptionsPopup.hide();
            } else {
                javafx.geometry.Bounds b = previewOptionsBtn.localToScreen(previewOptionsBtn.getBoundsInLocal());
                previewOptionsPopup.show(previewOptionsBtn, b.getMinX(), b.getMaxY() + 4);
            }
        });

        // Grouped: edit | trim and delete | group | add | keyframes ... voiceover, preview options | zoom
        toolbar.getChildren().addAll(selectTool, sliceTool, detachTool, toolDivider(),
                trimLeft, trimRight, deleteTool, toolDivider(),
                groupTool, ungroupTool, toolDivider(),
                textTool, scriptTool, markerTool, toolDivider(),
                keyframeBtn, clearKfBtn,
                toolSpacer, micBtn, previewOptionsBtn, toolDivider(), zoomOutBtn, zoomSlider, zoomInBtn);

        // --- Ruler + Track content ---
        HBox trackLayout = new HBox(0);
        VBox.setVgrow(trackLayout, Priority.ALWAYS);

        // Left sidebar (track headers)
        VBox trackSidebar = new VBox(0);
        trackSidebar.setPrefWidth(TRACK_SIDEBAR_WIDTH);
        trackSidebar.setMinWidth(TRACK_SIDEBAR_WIDTH);
        trackSidebar.setMaxWidth(TRACK_SIDEBAR_WIDTH);
        trackSidebar.getStyleClass().add("track-sidebar");

        // Tiny "Add Track" at top of sidebar
        HBox sidebarTop = new HBox();
        sidebarTop.setPrefHeight(30);
        sidebarTop.setAlignment(Pos.CENTER_LEFT);
        sidebarTop.setPadding(new Insets(0, 6, 0, 6));
        sidebarTop.getStyleClass().add("sidebar-top-row");
        reorderTracksButton = new Button();
        reorderTracksButton.getStyleClass().add("button-transparent");
        reorderTracksButton.setStyle("-fx-padding: 2px;");
        reorderTracksButton.setOnAction(e -> toggleTrackReorder());
        updateReorderTracksButton();
        Region sidebarSpacer = new Region();
        HBox.setHgrow(sidebarSpacer, Priority.ALWAYS);
        Button addTrackBtn = new Button();
        addTrackBtn.setGraphic(new FontIcon(MaterialDesignP.PLUS));
        addTrackBtn.getStyleClass().add("button-transparent");
        addTrackBtn.setStyle("-fx-padding: 3px;");
        addTrackBtn.setTooltip(new Tooltip(I18n.t("Add track")));
        addTrackBtn.setOnAction(e -> addNewTrack("New Track"));
        sidebarTop.getChildren().addAll(reorderTracksButton, sidebarSpacer, addTrackBtn);

        // Tracks sidebar container
        ScrollPane trackHeadersScrollPane = new ScrollPane(trackHeadersContainer);
        trackHeadersScrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        trackHeadersScrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER); // Hide scrollbars, slaved to tracks
        trackHeadersScrollPane.setStyle("-fx-background-color: transparent; -fx-padding: 0;");
        trackHeadersScrollPane.setFitToWidth(true);

        VBox.setVgrow(trackHeadersScrollPane, Priority.ALWAYS);
        sidebarTop.setMinHeight(Region.USE_PREF_SIZE);     // tall tracks squeezed it: the headers slid up beside their rows
        // Beside the trigger markers' strip, so the headers stay beside their rows
        Region besideTriggers = new Region();
        besideTriggers.setMinHeight(TriggerStrip.HEIGHT);
        besideTriggers.setPrefHeight(TriggerStrip.HEIGHT);
        besideTriggers.visibleProperty().bind(com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().advancedEditingProperty());
        besideTriggers.managedProperty().bind(besideTriggers.visibleProperty());
        trackSidebar.getChildren().addAll(besideTriggers, sidebarTop, trackHeadersScrollPane);

        // Right: ruler + scrollable tracks
        VBox rulerAndTracks = new VBox(0);
        HBox.setHgrow(rulerAndTracks, Priority.ALWAYS);

        // Ruler
        buildRuler(8000); // Hardcoded 8000?
        rulerScrollPane.getStyleClass().add("ruler-scroll");
        rulerScrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        rulerScrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        rulerScrollPane.setPrefHeight(30);
        rulerScrollPane.setMinHeight(30);
        rulerScrollPane.setMaxHeight(30);

        // Tracks area
        tracksScrollPane.getStyleClass().add("tracks-scroll");
        tracksScrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        tracksScrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        VBox.setVgrow(tracksScrollPane, Priority.ALWAYS);

        // Sync scrollers (horizontal for ruler, vertical for headers)
        rulerScrollPane.hvalueProperty().bindBidirectional(tracksScrollPane.hvalueProperty());
        trackHeadersScrollPane.vvalueProperty().bindBidirectional(tracksScrollPane.vvalueProperty());

        // Tracks content container
        tracksPane.getStyleClass().add("timeline-tracks-pane");
        tracksPane.setPrefWidth(8000);
        tracksPane.setPrefHeight(0); // Will be updated by refreshTimelineUI

        // Press + drag on EMPTY space (clips and transition cubes handle their own presses, track bands are
        // mouse-transparent) draws a selection rectangle; a plain click on empty space deselects.
        tracksPane.setOnMousePressed(e -> {
            marqueeArmed = false;
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY || e.getTarget() != tracksPane || activeDrag.clip != null)
                return;
            marqueeArmed = true;
            marqueeActive = false;
            marqueeStartX = e.getX();
            marqueeStartY = e.getY();
            marqueeAdditive = e.isShortcutDown();
        });
        tracksPane.setOnMouseDragged(e -> {
            if (!marqueeArmed) return;
            if (!marqueeActive) {
                if (!MarqueeSelection.exceedsThreshold(marqueeStartX, marqueeStartY, e.getX(), e.getY(), MARQUEE_THRESHOLD))
                    return;
                beginMarquee();
            }
            updateMarquee(e.getSceneX(), e.getSceneY());
            checkEdgeScroll(e.getSceneX(), e.getSceneY());
            e.consume();
        });
        tracksPane.setOnMouseReleased(e -> {
            if (marqueeActive) endMarquee();
            marqueeArmed = false;
        });
        // Right-click on an EMPTY part of a track row: select that track and open its menu.
        tracksPane.setOnContextMenuRequested(e -> {
            if (e.getTarget() != tracksPane) return;
            javafx.geometry.Point2D local = tracksPane.sceneToLocal(e.getSceneX(), e.getSceneY());
            int row = (int) (local.getY() / (TRACK_HEIGHT + TRACK_SPACING));
            if (row < 0 || row >= this.timeline.tracks.size()) return;
            Track track = this.timeline.tracks.get(row);
            selectTrack(track);
            trackActions.menuFor(track).show(tracksPane, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        tracksPane.setOnMouseClicked(e -> {
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;   // a right-click opens the track menu, it must not deselect
            if (activeDrag.dragging || marqueeJustFinished) return;
            if (e.isShortcutDown()) return; // Ctrl/Cmd+click on empty space leaves the selection alone
            deselectAll();
        });

        tracksPane.setOnDragOver(event -> {
            if (event.getGestureSource() != tracksPane && event.getDragboard().hasFiles()) {
                event.acceptTransferModes(javafx.scene.input.TransferMode.COPY);

                ghostPlayheadLine.setVisible(true);

                javafx.geometry.Point2D local = tracksPane.sceneToLocal(event.getSceneX(), event.getSceneY());
                double rawX = local.getX();
                double clampedX = Math.max(0, rawX);
                int trackIdx = trackIdxFromLocalY(local.getY());

                tempTime = snapToFrame((float) (clampedX / pixelsPerSecond));
                updatePlayheadPosition();

                if (activeDrag.ghost == null) {
                    Clip ghostClip = new Clip("Importing...", 0, defaultClipDuration(), 0, ClipType.VIDEO, false, 1280, 720);
                    ClipNode ghost = new ClipNode(ghostClip, this);
                    ghost.getStyleClass().add("clip-node-ghost");
                    ghost.setOpacity(0.4);
                    double targetWidth = defaultClipDuration() * pixelsPerSecond;
                    ghost.setPrefWidth(targetWidth);
                    ghost.setPrefHeight(TRACK_HEIGHT);
                    ghost.setMinWidth(targetWidth);
                    ghost.setMinHeight(TRACK_HEIGHT);
                    ghost.setMaxWidth(targetWidth);
                    ghost.setMaxHeight(TRACK_HEIGHT);
                    ghost.setMouseTransparent(true);
                    tracksPane.getChildren().add(ghost);
                    activeDrag.ghost = ghost;
                }

                activeDrag.ghost.setLayoutX(clampedX);
                activeDrag.ghost.setLayoutY(trackIdx * (TRACK_HEIGHT + TRACK_SPACING) + 3);
            }
            event.consume();
        });

        tracksPane.setOnDragExited(event -> {
            endFileDrag();   // always: once the drag is over its dragboard may be empty
            event.consume();
        });

        tracksPane.setOnDragDropped(event -> {
            javafx.scene.input.Dragboard db = event.getDragboard();
            boolean success = false;
            endFileDrag();
            if (db.hasFiles()) {
                javafx.geometry.Point2D local = tracksPane.sceneToLocal(event.getSceneX(), event.getSceneY());
                float dropTime = snapToFrame((float) (Math.max(0, local.getX()) / pixelsPerSecond));
                int dropTrack = trackIdxFromLocalY(local.getY());

                handleImportFiles(db.getFiles(), this.mediaGrid, dropTime, dropTrack);
                success = true;
            }

            event.setDropCompleted(success);
            event.consume();
        });

        tracksScrollPane.setContent(tracksPane);
        // The pane is only as tall as its tracks; make it at least as tall as the viewport so a press on the blank
        // area below the last track still reaches it (marquee start, click to deselect).
        tracksScrollPane.viewportBoundsProperty().addListener((obs, oldB, newB) -> {
            if (newB != null) tracksPane.setMinHeight(newB.getHeight());
        });

        // Playhead overlay
        StackPane tracksWithPlayhead = new StackPane();
        VBox.setVgrow(tracksWithPlayhead, Priority.ALWAYS);
        tracksWithPlayhead.getChildren().add(tracksScrollPane);

        playheadLine = new Line(0, 0, 0, 1000);
        playheadLine.setStroke(Color.web("#FF375F"));
        playheadLine.setStrokeWidth(2);
        playheadLine.getStyleClass().add("playhead-line");
        playheadLine.setManaged(false);

        ghostPlayheadLine = new Line(0, 0, 0, 1000);
        ghostPlayheadLine.setStroke(Color.web("#FF375F"));
        ghostPlayheadLine.setStrokeWidth(1.5);
        ghostPlayheadLine.setOpacity(0.5);
        ghostPlayheadLine.getStyleClass().add("playhead-ghost");
        ghostPlayheadLine.getStrokeDashArray().addAll(4d, 4d);
        ghostPlayheadLine.setVisible(false);
        ghostPlayheadLine.setManaged(false);

        Pane playheadOverlay = new Pane(playheadLine, ghostPlayheadLine);
        playheadOverlay.setMouseTransparent(true);
        tracksWithPlayhead.getChildren().add(playheadOverlay);

        // --- Playhead Sync Listeners ---
        // Update position when scrolling
        tracksScrollPane.hvalueProperty().addListener((obs, old, newVal) -> { if (!settlingWidth) timelineScrolled(); });

        // Update position when resizing viewport
        tracksScrollPane.viewportBoundsProperty().addListener((obs, old, newVal) -> {
            updatePlayheadPosition();
            syncVirtualizedClips();
            placeRulerMarks();
            placeTriggers();
            scheduleVisibleThumbnailRefresh();
        });

        // Update position when content width changes (e.g. zoom)
        tracksPane.widthProperty().addListener((obs, old, newVal) -> updatePlayheadPosition());

        // Bind playhead height to container
        playheadLine.endYProperty().bind(tracksWithPlayhead.heightProperty());
        ghostPlayheadLine.endYProperty().bind(tracksWithPlayhead.heightProperty());

        // The playhead's cap on the ruler: a rounded tab with a point, riding with the line below it
        javafx.scene.shape.SVGPath playheadCap = new javafx.scene.shape.SVGPath();
        playheadCap.setContent("M-6 1 Q-6 0 -5 0 L5 0 Q6 0 6 1 L6 9 L0 15 L-6 9 Z");
        playheadCap.setFill(Color.web("#FF375F"));
        playheadCap.getStyleClass().add("playhead-cap");
        playheadCap.setManaged(false);
        playheadCap.setLayoutY(4);
        Line playheadStem = new Line(0, 18, 0, 30);
        playheadStem.getStyleClass().add("playhead-line");
        playheadStem.setManaged(false);
        playheadCap.translateXProperty().bind(playheadLine.translateXProperty());
        playheadStem.translateXProperty().bind(playheadLine.translateXProperty());
        Pane rulerOverlay = new Pane(playheadStem, playheadCap);
        rulerOverlay.setMouseTransparent(true);
        StackPane rulerWithCap = new StackPane(rulerScrollPane, rulerOverlay);
        // Ruler and tracks share the scroll VALUE (0..1), which is the same place only when both show the same width: the tracks lose
        // their vertical scroll bar's width, so the ruler ends where they do.
        StackPane.setAlignment(rulerScrollPane, Pos.CENTER_LEFT);
        rulerScrollPane.setMinWidth(0);
        rulerScrollPane.maxWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(() -> {
            double shown = tracksScrollPane.getViewportBounds().getWidth();
            return shown > 0 ? shown + rulerScrollPane.snappedLeftInset() + rulerScrollPane.snappedRightInset() : Double.MAX_VALUE;
        }, tracksScrollPane.viewportBoundsProperty(), rulerScrollPane.insetsProperty()));
        javafx.scene.shape.Rectangle rulerClip = new javafx.scene.shape.Rectangle();
        rulerClip.widthProperty().bind(rulerWithCap.widthProperty());
        rulerClip.heightProperty().bind(rulerWithCap.heightProperty());
        rulerWithCap.setClip(rulerClip);
        triggerStrip = new TriggerStrip(this::seekFromTransport);
        triggerStrip.visibleProperty().bind(com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().advancedEditingProperty());
        triggerStrip.managedProperty().bind(triggerStrip.visibleProperty());
        rulerAndTracks.getChildren().addAll(triggerStrip, rulerWithCap, tracksWithPlayhead);

        // Sync Ruler and Tracks scrolling
        rulerScrollPane.hvalueProperty().bindBidirectional(tracksScrollPane.hvalueProperty());

        // Zoom Gestures
        // Only handled while the cursor is over the ruler/tracks (the filter is on that node), and
        // they zoom around the playhead - see requestZoom.
        rulerAndTracks.addEventFilter(javafx.scene.input.ZoomEvent.ZOOM, e -> {
            requestZoomFactor(e.getZoomFactor());
            e.consume();
        });

        rulerAndTracks.addEventFilter(javafx.scene.input.ScrollEvent.SCROLL, e -> {
            // Move the keyboard to keybind
            if (e.isControlDown() || e.isShortcutDown()) {
                double delta = e.getDeltaY();
                // Map the delta dynamically (standard mouse notch is +/- 40 = 1.1 scale)
                double zoomFactor = 1.0 + (delta / 400.0);

                if (zoomFactor != 1.0 && zoomFactor > 0) {
                    requestZoomFactor(zoomFactor);
                }
                e.consume(); // prevent natural scrolling while zooming
            }
        });

        trackLayout.getChildren().addAll(trackSidebar, rulerAndTracks);
        timeline.getChildren().addAll(toolbar, trackLayout);
        return timeline;
    }

    // ═════════════════════════════════════════════════════════════════════════
    //  Timeline zoom
    //
    //  Zooming used to call refreshTimelineUI() on every slider change, and ctrl+scroll / pinch
    //  fire that many times per second. Each call re-sorted the timeline, rebuilt the preview
    //  renderer, searched the whole node tree by id, and queued new ffmpeg thumbnail decodes
    //  (one process per tile), waveform renders and image loads for EVERY clip - including ones
    //  far off-screen - whose results then flooded the FX thread with Platform.runLater calls.
    //
    //  Now a zoom (always anchored on the playhead) only re-lays-out geometry (ruler, clip x/width,
    //  knots, transition cubes), at most once per frame. Thumbnails are regenerated once the zoom settles, only for clips near
    //  the viewport, and only when what they show actually changed (see ensureThumbnails).
    // ═════════════════════════════════════════════════════════════════════════

    /** Multiplies the zoom by {@code factor} (relative to any zoom still waiting to be applied). */
    private void requestZoomFactor(double factor) {
        requestZoom((zoomTargetPps > 0 ? zoomTargetPps : pixelsPerSecond) * factor);
    }

    /**
     * Zooms around the PLAYHEAD: zooming never changes the playhead's time, so it stays exactly where
     * it is on screen while the rest of the timeline stretches or shrinks around it. (The mouse
     * position is deliberately not used: whatever is under the cursor moves relative to the
     * timeline as the zoom changes.) If the playhead is scrolled out of view, the centre of the
     * view is held instead - see {@link TimelineZoomMath#captureAnchorAtPlayhead}.
     */
    private void requestZoom(double targetPps) {
        zoomTargetPps = TimelineZoomMath.clamp(targetPps, zoomSlider.getMin(), zoomSlider.getMax());

        // Captured from the logical state (pixelsPerSecond, hvalue, content width), which only
        // changes inside applyPendingZoom, so it stays valid even if layout hasn't caught up yet.
        double[] anchor = TimelineZoomMath.captureAnchorAtPlayhead(currentTime, pixelsPerSecond,
                currentScrollPx(), tracksScrollPane.getViewportBounds().getWidth());
        zoomAnchorTime = anchor[0];
        zoomAnchorViewportX = anchor[1];

        if (!zoomApplyScheduled) {
            zoomApplyScheduled = true;
            Platform.runLater(this::applyPendingZoom); // coalesces a burst of events into one relayout
        }
    }

    /** What depends on the place the timeline is scrolled to. */
    private void timelineScrolled() {
        updatePlayheadPosition();
        syncVirtualizedClips();
        placeRulerMarks();
        placeTriggers();
        scheduleVisibleThumbnailRefresh();
    }

    /** The scroll value is on its way to where it belongs (see {@link #settleTimelineWidth}): nothing follows it meanwhile. */
    private boolean settlingWidth;

    /**
     * Call after the ruler and the tracks got another width: makes {@code scrollPx} the left edge of the view. Both scroll panes move
     * their value by themselves when their content changes its width, to keep the same pixel in view. They share that value, so the
     * second one corrected what the first had corrected already, and the timeline jumped to another time. Here they do it at once, and
     * the value is set after them.
     */
    private void settleTimelineWidth(double scrollPx) {
        double viewport = tracksScrollPane.getViewportBounds().getWidth();
        if (viewport <= 0) return;      // not laid out yet: nothing is scrolled
        settlingWidth = true;
        try {
            rulerScrollPane.layout();
            tracksScrollPane.layout();
            double room = tracksPane.getPrefWidth() - viewport;
            tracksScrollPane.setHvalue(room <= 0 ? 0 : Math.max(0, Math.min(1, scrollPx / room)));
        } finally {
            settlingWidth = false;
        }
    }

    private void applyPendingZoom() {
        zoomApplyScheduled = false;
        double newPps = zoomTargetPps;
        zoomTargetPps = -1;
        if (newPps <= 0) return;

        // pixelsPerSecond is a float, so compare with a tolerance rather than exactly
        if (Math.abs(newPps - pixelsPerSecond) > 1e-3) {
            applyZoomLayout((float) newPps);

            // Put the anchor back where it was on screen.
            settleTimelineWidth(zoomAnchorTime * newPps - zoomAnchorViewportX);
            timelineScrolled();
        }

        // Keep the slider in step with gesture zooms without re-triggering the listener.
        if (Math.abs(zoomSlider.getValue() - pixelsPerSecond) > 1e-3) {
            suppressZoomSliderListener = true;
            try {
                zoomSlider.setValue(pixelsPerSecond);
            } finally {
                suppressZoomSliderListener = false;
            }
        }
    }

    /** Geometry-only relayout for a new scale. Deliberately does NOT touch the timeline data, the preview, or thumbnails. */
    private void applyZoomLayout(float newPps) {
        pixelsPerSecond = newPps;
        double contentWidth = Math.max(1200, timeline.duration * newPps + 1000); // same padding as refreshTimelineUI

        buildRuler(contentWidth);
        tracksPane.setPrefWidth(contentWidth);

        for (Rectangle band : trackBands.values()) band.setWidth(contentWidth);

        for (Track track : timeline.tracks) {
            for (Clip clip : track.clips) {
                if (!(clip.viewRef instanceof ClipNode node) || node.getParent() != tracksPane) continue;
                double clipW = clip.duration * newPps;
                node.setLayoutX(clip.startTime * newPps);
                node.setPrefWidth(clipW);
                node.setMinWidth(clipW);
                node.setMaxWidth(clipW);
                node.relayoutKeyframeKnots(newPps);
                node.setupTrimInteractions(newPps); // trim drags convert pixels to time with this scale
                placeTiles(node);                   // the tiles follow the width; images refill once zoom settles
            }
        }

        for (java.util.Map.Entry<Clip, TransitionKnot> entry : transitionCubes.entrySet()) {
            placeTransitionKnot(entry.getValue(), entry.getKey(), getTransitionNextClip(entry.getKey()), newPps);
        }
    }

    /** Content x currently at the left edge of the tracks viewport. */
    private double currentScrollPx() {
        double contentWidth = tracksPane.getPrefWidth() > 0 ? tracksPane.getPrefWidth() : tracksPane.getWidth();
        return TimelineZoomMath.scrollPx(tracksScrollPane.getHvalue(), contentWidth,
                tracksScrollPane.getViewportBounds().getWidth());
    }

    // ── Thumbnails: only when needed, only near the viewport ─────────────────

    private boolean isNodeNearViewport(Clip clip) {
        double viewportWidth = tracksScrollPane.getViewportBounds().getWidth();
        return TimelineZoomMath.nearViewport(clip.startTime * pixelsPerSecond, clip.duration * pixelsPerSecond,
                currentScrollPx(), viewportWidth, viewportWidth);
    }

    /** What the clip's thumbnails/waveform depend on. Unchanged signature = nothing to regenerate. */
    private String thumbnailSignature(ClipNode node) {
        Clip clip = node.getContainerClip();
        switch (clip.type) {
            case VIDEO:
                return "V|" + node.computeTileCount() + "|" + node.getTileFirst() + "+" + node.getTileCount() + "|" + clip.startClipTrim + "|" + clip.duration + "|" + clip.speedSignature();
            case AUDIO:
                // The waveform bitmap is drawn for a specific scale.
                double[] stretch = waveStretch(clip);
                return "A|" + pixelsPerSecond + "|" + Math.round(stretch[0]) + "+" + Math.round(stretch[1]) + "|" + clip.isReverse() + "|" + clip.startClipTrim + "|" + clip.duration + "|" + clip.speedSignature()
                        + "|" + com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.signature(clip);
            case IMAGE:
                return "I|" + clip.getClipName();
            default:
                return "O|" + clip.type;
        }
    }

    /** The viewport's width as far as the pictures are concerned: before (and in) the first layout passes it is not known, or far too wide. */
    private double pictureViewport() {
        double viewport = tracksScrollPane.getViewportBounds().getWidth();
        return viewport <= 0 ? 1600 : Math.min(viewport, 4000);
    }

    /** Tiles the window of a video clip moves by, so that scrolling a little changes nothing. */
    private static final int TILE_WINDOW_STEP = 8;

    /** Gives a video clip views for the tiles on screen and up to a viewport either side, however long the clip is. */
    private void placeTiles(ClipNode node) {
        Clip clip = node.getContainerClip();
        double step = node.tileStep();
        if (clip.type != ClipType.VIDEO || step <= 0) return;
        double viewport = pictureViewport(), margin = Math.min(1500, viewport);
        double left = currentScrollPx() - margin - clip.startTime * pixelsPerSecond, right = left + viewport + 2 * margin;
        int first = Math.max(0, (int) Math.floor(left / step / TILE_WINDOW_STEP) * TILE_WINDOW_STEP);
        int end = Math.max(first, (int) Math.ceil(right / step / TILE_WINDOW_STEP) * TILE_WINDOW_STEP);
        node.setTileWindow(first, end - first);
    }

    /**
     * A video clip's own audio as a thin band along the bottom of its tiles (the iOS app does the same). Generated
     * like the audio clips' waveform: only near the viewport, only when what it shows changed, off the FX thread.
     */
    /** The widest stretch of a clip that gets a waveform bitmap (one bar per pixel column). */
    private static final double WAVE_WINDOW_PX = 4096.0;

    /** The stretch of a clip its waveform is drawn for now: {start, width} in pixels from the clip's left edge. */
    private double[] waveStretch(Clip clip) {
        final float scale = pixelsPerSecond;
        // A long clip at a high zoom is far wider than a bitmap can be, so only the stretch around the viewport is drawn (at one bar
        // per pixel, where the whole clip squeezed into 4096 columns and stretched back smeared each bar over dozens of pixels). The
        // stretch moves in quarter-window steps, so scrolling redraws it only now and then.
        final double clipPx = clip.duration * scale;
        final double windowPx = Math.min(clipPx, WAVE_WINDOW_PX);
        double startPx = 0;
        if (clipPx > WAVE_WINDOW_PX) {
            double centerPx = currentScrollPx() + pictureViewport() / 2.0 - clip.startTime * scale;
            double step = WAVE_WINDOW_PX / 4.0;
            startPx = Math.floor((centerPx - WAVE_WINDOW_PX / 2.0) / step) * step;
            startPx = Math.max(0, Math.min(clipPx - windowPx, startPx));
        }
        return new double[]{startPx, windowPx};
    }

    private void ensureWaveBand(ClipNode node) {
        Clip clip = node.getContainerClip();
        if (clip.type != ClipType.VIDEO || !clip.isClipHasAudio()) return;
        final float scale = pixelsPerSecond;
        final double[] stretch = waveStretch(clip);
        final double x = stretch[0], w = stretch[1];
        final double fromSeconds = x / scale, toSeconds = (x + w) / scale;

        final String sig = "W|" + scale + "|" + clip.startClipTrim + "|" + clip.duration + "|" + clip.speedSignature()
                + "|" + com.vanvatcorporation.doubleclips.data.editing.VolumeCurve.signature(clip)
                + "|" + Math.round(x) + "|" + Math.round(w);
        if (sig.equals(node.getWaveSignature())) return;
        node.setWaveSignature(sig);
        loadForNode(node, () -> {
            if (node.getParent() == null || !sig.equals(node.getWaveSignature())) return;     // removed / re-zoomed meanwhile
            Image band = AudioUtils.generateVideoWaveformBand(clip.getAbsolutePreviewPath(project, ".wav"), clip, scale, 20,
                    fromSeconds, toSeconds);
            javafx.application.Platform.runLater(() -> {
                if (!sig.equals(node.getWaveSignature())) return;
                if (band != null) node.setWaveformBand(band, x, w);
                else node.setWaveSignature(null);          // no preview audio yet: a later refresh tries again
            });
        });
    }

    /** Generates thumbnails for a clip only if it is near the viewport and what it shows has changed. */
    private void ensureThumbnails(ClipNode node) {
        if (!isNodeNearViewport(node.getContainerClip())) return; // picked up when scrolled/zoomed near
        ensureWaveBand(node);
        placeTiles(node);
        String signature = thumbnailSignature(node);
        if (signature.equals(node.getThumbSignature())) return;
        node.setThumbSignature(signature);
        generateThumbnailsForNode(node, signature);
    }

    /** Debounced: runs once scrolling/zooming has been quiet for a moment. */
    private void scheduleVisibleThumbnailRefresh() {
        if (thumbnailSettleTimer == null) {
            thumbnailSettleTimer = new javafx.animation.PauseTransition(javafx.util.Duration.millis(200));
            thumbnailSettleTimer.setOnFinished(e -> refreshVisibleThumbnails());
        }
        // Playback scrolls all the time, so it never gets quiet: what comes into view is asked for along the way.
        if (isPlaying && System.nanoTime() - lastThumbnailRefresh > 1_000_000_000L) refreshVisibleThumbnails();
        thumbnailSettleTimer.playFromStart();
    }

    private long lastThumbnailRefresh;

    private void refreshVisibleThumbnails() {
        lastThumbnailRefresh = System.nanoTime();
        if (timeline == null || timeline.tracks == null) return;
        for (Track track : timeline.tracks) {
            for (Clip clip : track.clips) {
                if (clip.viewRef instanceof ClipNode node && node.getParent() == tracksPane) ensureThumbnails(node);
            }
        }
    }

    /** The project's frame rate, as the ruler and the timecodes count in it. */
    private int rulerFps() {
        return Math.max(1, videoSettings.frameRate);
    }

    /** The time of the NEAREST frame (what a click or hover on the ruler lands on). */
    private float snapToFrame(float seconds) {
        return FrameHelper.calculateToNearestFrame(Math.max(0f, seconds), rulerFps());
    }

    /** The time at the start of the frame {@code seconds} is inside (what playback is showing at that moment). */
    private float floorToFrame(float seconds) {
        int fps = rulerFps();
        double frame = Math.floor(Math.max(0f, seconds) * (double) fps + 1e-4);
        return (float) (frame / fps);
    }

    private float getRulerInterval(float pixelsPerSecond) {
        int fps = rulerFps();
        // Preferred intervals in seconds: 1, 2, 5, 10, 15 frames (the ones shorter than a second), then whole seconds, doubling
        java.util.List<Float> intervals = new java.util.ArrayList<>();
        for (int frames : new int[]{1, 2, 5, 10, 15}) {
            if (frames < fps) intervals.add(frames / (float) fps);
        }
        for (float seconds = 1f; seconds <= 1024f; seconds *= 2f) intervals.add(seconds);

        // Aim for at least 80 pixels between major ticks for readability
        float minSpacing = 80f;
        for (float interval : intervals) {
            if (interval * pixelsPerSecond >= minSpacing) {
                return interval;
            }
        }
        return intervals.get(intervals.size() - 1);
    }

    /**
     * The label of a tick at a frame of the timeline: the whole seconds as "0s", "1s", "1m5s", every other frame as its
     * number inside its second ("1f" ... "29f" at 30 fps), so the frames count 0, 1, 2, 3 ... up to the next second.
     */
    private String rulerLabel(long frame, int fps) {
        long sec = frame / fps;
        int f = (int) (frame % fps);
        if (f == 0) {
            long m = sec / 60;
            long s = sec % 60;
            if (m > 0) return s == 0 ? m + "m" : m + "m" + s + "s";
            return s + "s";
        }
        return f + "f";
    }

    /** A tick of the ruler with its label. */
    private static final class RulerMark {
        final Line tick = new Line();
        final javafx.scene.text.Text label = new javafx.scene.text.Text();
    }
    /** The marks by kind (0 = the start of a second, 1 = major, 2 = minor). They are moved, never remade: styling a new node is slow. */
    private final java.util.List<java.util.List<RulerMark>> rulerMarks =
            java.util.List.of(new java.util.ArrayList<>(), new java.util.ArrayList<>(), new java.util.ArrayList<>());
    private final int[] rulerMarksUsed = new int[3];
    /** The stretch of the ruler (content x) that has marks now. */
    private double rulerFromX, rulerToX;

    /**
     * One tick of the ruler. The start of a second is drawn to stand out (taller, thicker, bold label, always labelled);
     * frames in between are plain, and minor ones fainter.
     */
    private void addRulerMark(Pane ruler, double x, long frame, int fps, boolean major, boolean labelled) {
        boolean second = frame % fps == 0;
        int kind = second ? 0 : major ? 1 : 2;
        java.util.List<RulerMark> pool = rulerMarks.get(kind);
        RulerMark m;
        if (rulerMarksUsed[kind] < pool.size()) {
            m = pool.get(rulerMarksUsed[kind]);
        } else {
            m = new RulerMark();
            m.tick.setManaged(false);
            m.label.setManaged(false);
            m.tick.getStyleClass().add(kind < 2 ? "ruler-tick-major" : "ruler-tick-minor");
            if (second) m.tick.setStyle("-fx-stroke-width: 2;");
            else if (!major) m.tick.setStyle("-fx-opacity: 0.5;");
            m.tick.setStartY(second ? 2 : (major ? 10 : 18));
            m.tick.setEndY(30);
            m.label.setY(9);
            m.label.getStyleClass().add("ruler-text");
            m.label.setStyle(second ? "-fx-font-weight: bold; -fx-fill: -color-fg-default;" : "-fx-opacity: 0.7;");
            ruler.getChildren().addAll(m.tick, m.label);
            pool.add(m);
        }
        rulerMarksUsed[kind]++;
        m.tick.setStartX(x);
        m.tick.setEndX(x);
        m.tick.setVisible(true);
        boolean text = labelled || second;
        m.label.setVisible(text);
        if (text) {
            m.label.setX(x + 3);
            m.label.setText(rulerLabel(frame, fps));
        }
    }

    /** What the ruler's ticks were last placed for (see placeRulerMarks). */
    private String rulerBuiltFor;
    private boolean rulerReady;

    /**
     * Puts the marks on the stretch of the ruler around the view (a view on either side). A long project zoomed in has tens of
     * thousands of ticks: all of them used to be made again at every step of a zoom.
     */
    private void placeRulerMarks() {
        if (!(rulerScrollPane.getContent() instanceof Pane ruler)) return;
        double view = tracksScrollPane == null ? 0 : tracksScrollPane.getViewportBounds().getWidth();
        if (view <= 0) view = Math.max(1200, getWidth());
        view = Math.min(view, 4000);                       // the first layout passes can report the whole content as the view
        double left = tracksScrollPane == null ? 0 : currentScrollPx();
        int fps = rulerFps();
        String key = pixelsPerSecond + "|" + fps + "|" + timeline.duration;
        if (key.equals(rulerBuiltFor) && left >= rulerFromX && left + view <= rulerToX) return;
        rulerBuiltFor = key;
        rulerFromX = left <= view ? Double.NEGATIVE_INFINITY : left - view;
        rulerToX = left + 2 * view;
        java.util.Arrays.fill(rulerMarksUsed, 0);

        float rulerInterval = getRulerInterval(pixelsPerSecond);
        long steps = (long) Math.ceil(timeline.duration / rulerInterval);
        // long and double: with a very high frame rate a second is more frames than an int holds
        long framesInInterval = Math.max(1L, Math.round((double) rulerInterval * fps));
        float pixelsPerFrame = pixelsPerSecond / fps;
        double stepPx = framesInInterval * (double) pixelsPerSecond / fps;
        long first = Math.max(0, (long) Math.floor(Math.max(0, rulerFromX) / stepPx));
        long last = Math.min(steps, (long) Math.ceil(rulerToX / stepPx));
        if (last >= steps) rulerToX = Double.POSITIVE_INFINITY;   // nothing further right to draw

        for (long step = first; step <= last; step++) {
            // counted in whole frames, so every tick and label is exact (no 1/30 s rounding)
            long frame = step * framesInInterval;
            addRulerMark(ruler, frame * (double) pixelsPerSecond / fps, frame, fps, true, true);

            // Minor ticks (frames) between this major tick and the next
            if (step < steps) {
                if (pixelsPerFrame >= 4f) {
                    // Enough space for every frame (at least 4px between ticks); very zoomed in, each carries its own
                    // number inside its second. The loop only runs when the frames are this wide, so it stays small.
                    for (long f = 1; f < framesInInterval; f++) {
                        long subFrame = frame + f;
                        addRulerMark(ruler, subFrame * (double) pixelsPerSecond / fps, subFrame, fps, false,
                                pixelsPerFrame >= 40f && framesInInterval > 1);
                    }
                } else if (framesInInterval >= 10) {
                    // Too dense for every frame, but wide enough for a midpoint tick. One tick, not a pass over every frame:
                    // at a very high frame rate a single interval holds more frames than anyone could loop over.
                    long mid = frame + framesInInterval / 2;
                    addRulerMark(ruler, mid * (double) pixelsPerSecond / fps, mid, fps, false, false);
                }
            }
        }
        for (int kind = 0; kind < 3; kind++) {
            java.util.List<RulerMark> pool = rulerMarks.get(kind);
            for (int i = rulerMarksUsed[kind]; i < pool.size(); i++) {
                pool.get(i).tick.setVisible(false);
                pool.get(i).label.setVisible(false);
            }
        }
    }

    private void buildRuler(double width) {
        Pane ruler;
        if (rulerScrollPane.getContent() instanceof Pane) {
            ruler = (Pane) rulerScrollPane.getContent();
        } else {
            ruler = new Pane();
            ruler.setPickOnBounds(true);
            ruler.getStyleClass().add("timeline-ruler-pane");
            rulerScrollPane.setContent(ruler);
        }

        ruler.setPrefWidth(width);
        ruler.setPrefHeight(30);
        placeRulerMarks();
        placeTriggers();
        if (rulerReady) return;   // the gestures below are set once
        rulerReady = true;

        // Hover scrubbing (the ghost line, and the preview following the mouse) only while stopped / paused. While playing, the
        // preview belongs to the playhead: hovering showed other frames in between and made the decoders jump back and forth.
        // A click still moves the playhead.
        ruler.setOnMouseEntered(e -> { if (!isPlaying) ghostPlayheadLine.setVisible(true); });
        ruler.setOnMouseMoved(e -> {
            if (isPlaying) {
                endRulerScrub();   // playback started while the mouse was on the ruler
                return;
            }
            ghostPlayheadLine.setVisible(true);
            double x = e.getX();
            tempTime = snapToFrame((float) (x / pixelsPerSecond));   // the ghost line sits on a whole frame
            currentTimeLabel.setText(formatTimecode(tempTime));
            updatePlayheadPosition();
            if (timelineRenderer != null) {
                timelineRenderer.updateTime(tempTime, true);
            }
        });
        ruler.setOnMouseExited(e -> { if (!rulerScrubbing) endRulerScrub(); });

        // Press and hold: drag the playhead around. The mouse is followed wherever it goes (JavaFX keeps sending the drag to the
        // ruler even far outside it), the timeline scrolls at its edges like a clip drag, and the playhead only lands when the
        // button is released. A plain click is the same press and release on one spot: the playhead lands there.
        ruler.setOnMousePressed(e -> {
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            rulerScrubbing = true;
            rulerDragged = false;
            rulerPressSceneX = e.getSceneX();
            rulerPressSceneY = e.getSceneY();
            lastDragSceneX = e.getSceneX();
            lastDragSceneY = e.getSceneY();
            e.consume();
        });
        ruler.setOnMouseDragged(e -> {
            if (!rulerScrubbing) return;
            if (!rulerDragged) {
                if (Math.abs(e.getSceneX() - rulerPressSceneX) < 3 && Math.abs(e.getSceneY() - rulerPressSceneY) < 3) return;   // still a click
                rulerDragged = true;
                tempTime = -1;   // the hover value is dropped so the first drag frame always redraws the playhead
                // Dragging takes over the preview: playback stops, and the Source view (if up) gives way to the project
                if (sourcePreview != null && sourcePreview.isActive()) sourcePreview.showProject();
                if (isPlaying) triggerPlayAction();
            }
            lastDragSceneX = e.getSceneX();
            lastDragSceneY = e.getSceneY();
            updateRulerScrub(e.getSceneX(), e.getSceneY());
            checkRulerEdgeScroll(e.getSceneX());
            e.consume();
        });
        ruler.setOnMouseReleased(e -> {
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY || !rulerScrubbing) return;
            float landed = snapToFrame(rulerTimeAtScene(e.getSceneX(), e.getSceneY()));   // a whole frame
            rulerScrubbing = false;
            rulerDragged = false;
            edgeScrollVelocity = 0;
            edgeScrollTimer.stop();
            ghostPlayheadLine.setVisible(false);
            tempTime = -1;
            updateCurrentTime(landed);
            e.consume();
        });
    }

    /** The time (seconds) at a point of the window, read along the ruler (not clamped to it: the mouse may be anywhere). */
    private float rulerTimeAtScene(double sceneX, double sceneY) {
        javafx.scene.Node content = rulerScrollPane.getContent();
        if (content == null) return currentTime;
        double x = content.sceneToLocal(sceneX, sceneY).getX();
        return (float) (Math.max(0, x) / pixelsPerSecond);
    }

    /** While the playhead is dragged on the ruler: the preview, the time and the playhead line show the frame under the mouse. */
    private void updateRulerScrub(double sceneX, double sceneY) {
        float t = snapToFrame(rulerTimeAtScene(sceneX, sceneY));
        ghostPlayheadLine.setVisible(false);   // the playhead itself is what moves now
        if (tempTime >= 0 && Math.abs(t - tempTime) < 1e-6f) return;   // same frame as a moment ago
        tempTime = t;
        currentTimeLabel.setText(formatTimecode(t));
        updatePlayheadPosition();
        if (timelineRenderer != null) timelineRenderer.updateTime(t, true);
    }

    /** Esc during a ruler drag: nothing lands, the playhead and the preview go back to where they were. */
    private void cancelRulerScrub() {
        rulerScrubbing = false;
        rulerDragged = false;
        edgeScrollVelocity = 0;
        edgeScrollTimer.stop();
        endRulerScrub();
    }

    private void addNewTrack(String name) {
        Track track = new Track();
        executePropertyChange("Add Track", () -> {
            timeline.addTrack(track);
            refreshTrackHeaders();
            refreshTimelineUI();
            saveProject();
        }, () -> {
            timeline.removeTrack(track);
            refreshTrackHeaders();
            refreshTimelineUI();
            saveProject();
        });
    }

    private void addClipToTrack(Track track, Clip clip) {
        track.addClip(clip);
        //renderClipUI(track, clip);
        refreshTimelineUI();
    }

    /**
     * @param signature what this generation is for (see thumbnailSignature). If the node's current
     *                  signature changes, or the node leaves the timeline, the job is stale: it
     *                  stops decoding and drops its results instead of flooding the FX thread.
     */
    private void generateThumbnailsForNode(ClipNode node, String signature) {
        Clip clip = node.getContainerClip();
        java.util.function.BooleanSupplier stale =
                () -> node.getParent() == null || !signature.equals(node.getThumbSignature());

        if (clip.type == ClipType.VIDEO) {
            final int tileCount = node.computeTileCount();
            final int tilesShown = node.getTileCount();
            if (tileCount <= 0 || tilesShown <= 0) {
                node.setThumbSignature(null); // not sized yet - try again on the next refresh
                return;
            }
            // Those on screen first, then the ones a scroll would bring in.
            final double middle = (currentScrollPx() + pictureViewport() / 2.0 - clip.startTime * pixelsPerSecond) / node.tileStep() - 0.5;
            final int firstTile = node.getTileFirst();
            final int[] order = java.util.stream.IntStream.range(firstTile, firstTile + tilesShown).boxed()
                    .sorted(java.util.Comparator.comparingDouble(i -> Math.abs(i - middle))).mapToInt(Integer::intValue).toArray();
            loadForNode(node, () -> {
                float tileDuration = (float) (clip.duration / tileCount);
                // A tile shows the source frame the clip plays at that moment (speed-aware), not the frame at trim + time.
                final com.vanvatcorporation.doubleclips.data.editing.ClipTimeMap speedMap = clip.timeMapSnapshot();
                int decoded = 0;
                for (int i : order) {
                    if (stale.getAsBoolean())
                        return; // node removed, or re-zoomed/re-trimmed since this job was queued
                    // A reversed clip plays its used range backwards from its end, so the tiles run from the source's end down.
                    final double elapsed = speedMap.sourceOffset(i * tileDuration);
                    float time = clip.isReverse()
                            ? Math.max(0f, (clip.originalDuration - clip.endClipTrim) - (float) elapsed)
                            : clip.startClipTrim + (float) elapsed;
                    Image img = thumbnailAt(clip, time);
                    if (img != null) {
                        decoded++;
                        int finalI = i;
                        javafx.application.Platform.runLater(() -> {
                            if (!stale.getAsBoolean()) node.setThumbnailImage(finalI, img);
                        });
                    }
                }
                if (decoded == 0) {
                    // Nothing could be decoded (file not ready yet?): allow a later refresh to retry.
                    javafx.application.Platform.runLater(() -> {
                        if (signature.equals(node.getThumbSignature())) node.setThumbSignature(null);
                    });
                }
            });
        } else if (clip.type == ClipType.AUDIO) {
            final float scale = pixelsPerSecond;
            final double clipPx = Math.max(1e-3, clip.duration * scale);
            final double[] stretch = waveStretch(clip);
            loadForNode(node, () -> {
                if (stale.getAsBoolean()) return;
                Image img = AudioUtils.generateAudioWaveformImage(clip.getAbsolutePreviewPath(project, ".wav"), clip, scale,
                        (int) TRACK_HEIGHT, stretch[0] / scale, (stretch[0] + stretch[1]) / scale);
                javafx.application.Platform.runLater(() -> {
                    if (stale.getAsBoolean()) return;
                    if (img != null) node.setSingleThumbnail(img, stretch[0] / clipPx, (stretch[0] + stretch[1]) / clipPx);
                    else node.setThumbSignature(null);      // no preview audio yet: a later refresh tries again
                });
            });
        } else if (clip.type == ClipType.IMAGE) {
            loadForNode(node, () -> {
                if (stale.getAsBoolean()) return;
                try {
                    java.io.File file = new java.io.File(clip.getAbsolutePath(project));
                    if (file.exists()) {
                        Image img = new Image(file.toURI().toString(), -1, TRACK_HEIGHT, true, true);
                        javafx.application.Platform.runLater(() -> {
                            if (!stale.getAsBoolean()) node.setSingleThumbnail(img);
                        });
                    }
                } catch (Exception ignored) {
                }
            });
        } else {
            thumbnailExecutor.submit(() -> {
                javafx.scene.image.WritableImage empty = new javafx.scene.image.WritableImage(1, (int) TRACK_HEIGHT);
                javafx.scene.paint.Color fill = clip.type == ClipType.TEXT ? javafx.scene.paint.Color.web("#AAFF0000")
                        : javafx.scene.paint.Color.web("#AAFFFF00");
                for (int y = 0; y < TRACK_HEIGHT; y++)
                    empty.getPixelWriter().setColor(0, y, fill);
                javafx.application.Platform.runLater(() -> node.setSingleThumbnail(empty));
            });
        }
    }

    /** A thumbnail / waveform job of a clip, with the loading circle on the clip while it waits and runs. */
    private void loadForNode(ClipNode node, Runnable job) {
        node.loadingStarted();
        thumbnailExecutor.submit(() -> {
            try { job.run(); }
            finally { javafx.application.Platform.runLater(node::loadingEnded); }
        });
    }

    /** Frames already decoded for the tiles, least recently used first out. A clip scrolled away and back used to decode them all again. */
    private final java.util.Map<String, Image> thumbnailCache = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Image> e) { return size() > 1500; }
            });
    private final Object thumbnailPlayGate = new Object();

    /** The tile picture at a time of the clip's source: from the cache, or decoded (one at a time while the project plays). */
    private Image thumbnailAt(Clip clip, float time) {
        java.io.File source = new java.io.File(clip.getAbsolutePath(project));
        String key = source.getPath() + "|" + source.lastModified() + "|" + Math.round(time * 1000);
        Image img = thumbnailCache.get(key);
        if (img != null) return img;
        if (isPlaying) {
            synchronized (thumbnailPlayGate) { img = decodeVideoFrame(clip, time); }   // the playback needs the processor more
        } else {
            img = decodeVideoFrame(clip, time);
        }
        if (img != null) thumbnailCache.put(key, img);
        return img;
    }

    private Image decodeVideoFrame(Clip clip, float clipTime) {
        // "Use proxy clips" off means off: the original is read, even when a proxy from an earlier time is still in PreviewClips.
        final boolean proxyOn = AppSettings.getInstance().isPreviewUseProxy();
        String previewPath = clip.getAbsolutePreviewPath(project);
        java.io.File previewFile = new java.io.File(previewPath);
        if (!proxyOn || !previewFile.exists()) {
            // Try with .mp4 extension
            String mp4Preview = clip.getAbsolutePreviewPath(project, ".mp4");
            java.io.File mp4File = new java.io.File(mp4Preview);
            if (proxyOn && mp4File.exists()) {
                previewFile = mp4File;
            } else {
                previewFile = new java.io.File(clip.getAbsolutePath(project));
                if (!previewFile.exists())
                    return null;
            }
        }

        // Standard low-res for thumbnails - Ensure EVEN dimensions for FFmpeg
        int sampleSize = com.vanvatcorporation.doubleclips.constants.Constants.SAMPLE_SIZE_PREVIEW_CLIP;
        int w = (1280 / sampleSize) & ~1; // Force even
        int h = (720 / sampleSize) & ~1; // Force even
        if (w <= 0)
            w = 80;
        if (h <= 0)
            h = 45; // Wait, 45 is odd. Let's use 44 or 46.
        if ((h % 2) != 0)
            h++;

        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add(FFmpegEditNative.getFfmpegPath());
        cmd.add("-threads");
        cmd.add("1");            // one picture: more threads only take them from the editor
        cmd.add("-accurate_seek");
        cmd.add("-ss");
        cmd.add(String.format(java.util.Locale.US, "%.6f", clipTime));
        cmd.add("-i");
        cmd.add(previewFile.getAbsolutePath());
        cmd.add("-vframes");
        cmd.add("1");
        cmd.add("-vf");
        cmd.add("scale=" + w + ":" + h);
        cmd.add("-f");
        cmd.add("rawvideo");
        cmd.add("-pix_fmt");
        cmd.add("bgra");
        cmd.add("pipe:1");

        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process proc = pb.start();

            int expectedBytes = w * h * 4;
            byte[] buf;
            try (java.io.InputStream is = proc.getInputStream()) {
                buf = is.readNBytes(expectedBytes);
            }
            proc.destroy(); // Ensure process is killed

            if (buf.length == expectedBytes) {
                int[] pixels = new int[w * h];
                for (int i = 0; i < pixels.length; i++) {
                    int base = i * 4;
                    int b = buf[base] & 0xFF;
                    int g = buf[base + 1] & 0xFF;
                    int r = buf[base + 2] & 0xFF;
                    int a = buf[base + 3] & 0xFF;
                    pixels[i] = (a << 24) | (r << 16) | (g << 8) | b;
                }
                javafx.scene.image.WritableImage fxImage = new javafx.scene.image.WritableImage(w, h);
                fxImage.getPixelWriter().setPixels(0, 0, w, h, javafx.scene.image.PixelFormat.getIntArgbInstance(),
                        pixels, 0, w);
                return fxImage;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @Override
    public void refreshTimelineUI() {
        if (holdRefresh) { heldTimeline = true; return; }
        timeline.reassignClips(videoSettings.frameRate);
        timeline.recalculateDuration();
        project.setProjectDuration((long) (timeline.duration * 1000));
        if (!usageBadges.isEmpty()) scheduleUsageBadgeRefresh();

        double totalDuration = timeline.duration;
        double contentWidth = Math.max(1200, totalDuration * pixelsPerSecond + 1000); // Add 1000px padding at end

        // Refresh Ruler
        final double scrolledTo = currentScrollPx();
        final boolean widthChanged = Math.abs(contentWidth - tracksPane.getPrefWidth()) > 0.5;
        buildRuler(contentWidth);
        if (triggerStrip != null) triggerStrip.show(com.vanvatcorporation.doubleclips.Triggers.of(timeline));

        // Update Tracks Pane dimensions
        tracksPane.setPrefWidth(contentWidth);
        tracksPane.setPrefHeight(timeline.tracks.size() * (TRACK_HEIGHT + TRACK_SPACING));
        if (widthChanged) {     // the project got longer or shorter: the view stays where it is
            settleTimelineWidth(scrolledTo);
            placeRulerMarks();
            placeTriggers();
        }

        // Use a set to track nodes that should remain in the pane
        java.util.Set<javafx.scene.Node> activeNodes = new java.util.HashSet<>();
        // Clips that exist after this refresh: used to drop deleted clips from the selection
        java.util.Set<Clip> liveClips = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Map<String, Integer> groupCounts = ClipGrouping.counts(timeline.getAllClips(), gc -> gc.groupId);

        for (Track track : timeline.tracks) {
            // Add track band
            double y = track.timelineIndex * (TRACK_HEIGHT + TRACK_SPACING);
            
            // 1. Manage Track Band (Background)
            String bandId = "track-band-" + track.timelineIndex;
            Rectangle band = trackBands.get(track.timelineIndex);
            if (band != null && band.getParent() != tracksPane) band = null; // was removed elsewhere
            if (band == null) {
                band = new Rectangle(0, y, contentWidth, TRACK_HEIGHT);
                band.setId(bandId);
                band.getStyleClass().add(track.timelineIndex % 2 == 0 ? "track-band-even" : "track-band-odd");
                band.setMouseTransparent(true); // Crucial: don't interrupt gestures
                tracksPane.getChildren().add(0, band); // Add at back
                trackBands.put(track.timelineIndex, band);
            } else {
                band.setY(y);
                band.setWidth(contentWidth);
                band.toBack();
            }
            activeNodes.add(band);

            // 2. Manage Clips. Only the clips on screen (and a viewport either side), plus the selected / dragged ones, have a node:
            // a long project used to make thousands of nodes at once. Scrolling makes the others as they come near (syncVirtualizedClips).
            List<Clip> byStart = joinable(track);
            for (Clip clip : track.clips) {
                liveClips.add(clip);
                boolean realize = shouldRealizeClip(clip);
                ClipNode node = null;
                if (realize) {
                    node = clip.viewRef instanceof ClipNode cn && cn.getParent() == tracksPane ? cn : createClipNode(clip); // O(1); contains() scanned every child
                    layoutClipNode(node, clip, y, groupCounts);
                    activeNodes.add(node);
                } else if (clip.viewRef instanceof ClipNode) {
                    clip.viewRef = null;   // its node leaves the pane below (not in activeNodes) and is let go
                }

                // 3. Manage Transitions (the transition's on / off state is kept for every clip; the cube only for those on screen)
                renderTransitionCubeIfNeededStable(track, byStart, clip, activeNodes, realize);

                // Regenerates only if this clip is near the viewport and what it shows changed
                if (node != null) ensureThumbnails(node);
            }
        }

        // Cleanup: remove any nodes that are no longer active (deleted clips/tracks)
        // We exclude playhead overlay components if they are in the same pane
        // (But in this app, playhead is in a separate Pane, so we're safe)
        if (marqueeRect != null) activeNodes.add(marqueeRect);
        if (voiceLive != null) {
            activeNodes.add(voiceLive);                       // the voiceover take in progress is not a clip of the project
            positionVoiceLive();
        }
        // A refresh in the middle of a drag (a preview file got ready, a shared edit came in): the drag goes on, unless a clip of it is gone.
        if (activeDrag.ghost != null) {
            activeNodes.add(activeDrag.ghost);
            activeNodes.addAll(activeDrag.ghosts.values());
            activeNodes.addAll(phantomBands.values());
            for (Clip m : activeDrag.members) if (activeDrag.ghosts.containsKey(m) && m.viewRef instanceof ClipNode cn) cn.setVisible(false);
        }
        tracksPane.getChildren().removeIf(n -> !activeNodes.contains(n));
        if (!activeDrag.members.isEmpty() && !liveClips.containsAll(activeDrag.members)) cancelActiveDrag();

        // A delete / undo can remove clips that were selected: forget them so nothing acts on a ghost.
        boolean selectionChanged = selectedClips.removeIf(c -> !liveClips.contains(c));
        if (selectedClip != null && !selectedClips.contains(selectedClip)) {
            selectedClip = null;
            for (Clip c : selectedClips) selectedClip = c;
            selectionChanged = true;
        }
        if (selectionChanged) updatePropertiesPane();
        if (pendingCut.removeIf(c -> !liveClips.contains(c)) && pendingCut.isEmpty()) pendingCutPayload = null;

        trackBands.values().removeIf(n -> !activeNodes.contains(n));
        transitionCubes.values().removeIf(n -> !activeNodes.contains(n));
        refreshTrackSelectionVisuals();                       // the selected track's band (bands may be new)
        applyTrackMuteVisuals();

        // Rebuild TimelineRenderer
        if (timelineRenderer != null) {
            timelineRenderer.buildTimeline(timeline);
        }

        // Update playhead
        updateCurrentTime(currentTime);
    }

    // ── Timeline virtualisation ──────────────────────────────────────────────

    /** Does this clip get a node now: near the viewport (one viewport either side), or selected / being dragged. */
    private boolean shouldRealizeClip(Clip clip) {
        if (clip == selectedClip || selectedClips.contains(clip)) return true;
        if (activeDrag.clip == clip || activeDrag.members.contains(clip)) return true;
        double viewport = tracksScrollPane == null ? 0 : tracksScrollPane.getViewportBounds().getWidth();
        if (viewport <= 0) viewport = Math.max(1200, getWidth());   // before the first layout: assume a wide window
        // During the very first layout passes a scroll pane can report its whole content as the viewport: never more than a screen.
        viewport = Math.min(viewport, 4000);
        double margin = Math.min(1500, Math.max(600, viewport));
        return TimelineZoomMath.nearViewport(clip.startTime * pixelsPerSecond, clip.duration * pixelsPerSecond,
                currentScrollPx(), viewport, margin);
    }

    /**
     * Scrolled / resized: makes the nodes of clips that came near the viewport and lets go of those that went far, without the rest
     * of a full refresh. Cheap when nothing changes (one pass over the clips, no node touched).
     */
    private void syncVirtualizedClips() {
        if (timeline == null || timeline.tracks == null || tracksPane == null) return;
        java.util.Map<String, Integer> groupCounts = null;
        for (Track track : timeline.tracks) {
            double y = track.timelineIndex * (TRACK_HEIGHT + TRACK_SPACING);
            for (Clip clip : track.clips) {
                boolean realize = shouldRealizeClip(clip);
                boolean has = clip.viewRef instanceof ClipNode cn && cn.getParent() == tracksPane;
                if (realize && !has) {
                    if (groupCounts == null) groupCounts = ClipGrouping.counts(timeline.getAllClips(), gc -> gc.groupId);
                    ClipNode node = createClipNode(clip);
                    layoutClipNode(node, clip, y, groupCounts);
                    node.setAudioMuted(track.muted);
                    renderTransitionCubeIfNeededStable(track, joinable(track), clip, new java.util.HashSet<>(), true);
                    // A scroll by hand: its tiles come when it settles (scheduleVisibleThumbnailRefresh). Decoding them while it moves
                    // took the processor from the drawing. Playback scrolls all the time, so there they come at once, one by one.
                    if (isPlaying) ensureThumbnails(node);
                } else if (realize) {
                    placeTiles((ClipNode) clip.viewRef);    // the pictures that are there go along; the rest come when the scroll settles
                } else if (has) {
                    tracksPane.getChildren().remove((ClipNode) clip.viewRef);
                    clip.viewRef = null;
                    TransitionKnot cube = transitionCubes.remove(clip);
                    if (cube != null) tracksPane.getChildren().remove(cube);
                }
            }
        }
    }

    /** A new timeline node for the clip, with all its gestures, added to the tracks pane. */
    private ClipNode createClipNode(Clip clip) {
        ClipNode node = new ClipNode(clip, this);
        setupClipInteraction(node);
        node.setOnKeyframeClicked(kf -> {
            selectClipForKeyframe(clip);   // picking a keyframe picks its clip too
            updateCurrentTime(kf.getGlobalTime(clip));
            refreshTimelineUI();
        });
        node.setOnKeyframeMoved((kf, oldT, newT) -> {
            if (oldT == newT) return;
            executePropertyChange("Move Keyframe", () -> {
                kf.setLocalTime(newT);
                clip.keyframes.sortKeyframe();
                refreshTimelineUI();
                updatePropertiesPane();
                saveProject();
            }, () -> {
                kf.setLocalTime(oldT);
                clip.keyframes.sortKeyframe();
                refreshTimelineUI();
                updatePropertiesPane();
                saveProject();
            });
        });
        node.setOnMaskKeyframeClicked(time -> {
            selectClipForKeyframe(clip);
            updateCurrentTime(time);
            refreshTimelineUI();
        });
        node.setOnMaskKeysEdited((c, before, after) -> {
            // One undo step for moving / deleting a mask keyframe on the timeline.
            final java.util.List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> redoState =
                    com.vanvatcorporation.doubleclips.data.editing.ClipMask.copyAll(after);
            final java.util.List<com.vanvatcorporation.doubleclips.data.editing.ClipMask> undoState =
                    com.vanvatcorporation.doubleclips.data.editing.ClipMask.copyAll(before);
            executePropertyChange("Edit Mask Keyframes", () -> {
                c.masks = com.vanvatcorporation.doubleclips.data.editing.ClipMask.copyAll(redoState);
                refreshTimelineUI();
                updatePropertiesPane();
                timelineRenderer.syncWorker(currentTime);
                if (previewGizmo != null) previewGizmo.refresh();
                saveProject();
            }, () -> {
                c.masks = com.vanvatcorporation.doubleclips.data.editing.ClipMask.copyAll(undoState);
                refreshTimelineUI();
                updatePropertiesPane();
                timelineRenderer.syncWorker(currentTime);
                if (previewGizmo != null) previewGizmo.refresh();
                saveProject();
            });
        });
        node.setOnKeyframesModified(() -> {
            saveProject();
            refreshTimelineUI();
            updatePropertiesPane();
        });
        node.setTrimSnapper(this::snapTrimEdge);
        node.setTrimScroller(trimScroller);
        node.setOnTrimFinished((c, os, ns, od, nd, ost, nst, oet, net) -> {
            if (os == ns && od == nd && ost == nst && oet == net) return;
            historyManager.execute(new TrimClipCommand(timeline, c,
                    os, ns, od, nd, ost, nst, oet, net,
                    videoSettings.frameRate,
                    () -> {
                        updateCurrentClipEnd();
                        refreshTimelineUI();
                        updatePropertiesPane();
                        saveProject();
                    }));
        });
        tracksPane.getChildren().add(node);
        clip.viewRef = node;
        return node;
    }

    /** Puts the clip's node where the clip is and shows its state (selection, group, cut, keyframes). */
    private void layoutClipNode(ClipNode node, Clip clip, double y, java.util.Map<String, Integer> groupCounts) {
        // Update existing or new node properties
        double clipX = clip.startTime * pixelsPerSecond;
        double clipW = clip.duration * pixelsPerSecond;
        double clipH = TRACK_HEIGHT - 6;

        node.setLayoutX(clipX);
        node.setLayoutY(y + 3);
        node.setPrefWidth(clipW);
        node.setMinWidth(clipW);
        node.setMaxWidth(clipW);
        node.setPrefHeight(clipH);
        node.setMinHeight(clipH);
        node.setMaxHeight(clipH);

        node.setSelected(selectedClips.contains(clip), clip == selectedClip);
        node.setGrouped(ClipGrouping.isGrouped(clip, groupCounts, gc -> gc.groupId), clip.groupId);
        node.setOpacity(pendingCut.contains(clip) ? CUT_OPACITY : 1.0);
        node.refreshLabels();   // a split or a trim changes the length it shows
        node.updateKeyframes(pixelsPerSecond);
        node.setupTrimInteractions(pixelsPerSecond);
    }

    // =========================================================================
    // Transition cube rendering
    // =========================================================================

    private static final double SNAP_TOLERANCE = 0.05f; // seconds — clips this close are "touching"

    /** Optimized transition cube rendering that reuses nodes. */
    private void renderTransitionCubeIfNeededStable(Track track, List<Clip> byStart, Clip clip, java.util.Set<javafx.scene.Node> activeNodes, boolean withCube) {
        Clip next = touchingNext(byStart, clip);
        if (next == null) {
            // Nothing touches its end any more: the transition is kept (it comes back if the clips meet again) but switched
            // off, so the export doesn't blend into a clip that is not next to it.
            clip.endTransitionEnabled = false;
            return;
        }

        if (clip.endTransition == null) {
            clip.endTransition = new TransitionClip(clip, next, 0.5f);
        }
        clip.endTransitionEnabled = true;
        if (!withCube) return;   // far from the viewport: no cube node (made when it comes near)

        TransitionKnot cube = transitionCubes.get(clip);
        if (cube != null && cube.getParent() != tracksPane) cube = null;
        if (cube == null) {
            cube = new TransitionKnot();
            cube.setId("transition-cube-" + clip.hashCode());
            cube.setUserData(clip);

            final TransitionKnot newCube = cube;
            final Clip finalClip = clip;
            newCube.setOnMouseEntered(e -> styleTransitionCube(newCube, finalClip, finalClip == selectedTransitionSourceClip, true));
            newCube.setOnMouseExited(e -> styleTransitionCube(newCube, finalClip, finalClip == selectedTransitionSourceClip, false));
            newCube.setOnMouseClicked(e -> {
                selectTransition(finalClip);
                e.consume();
            });
            // What it is, on hover. Read when it is shown, so a change made in the panel is always current.
            javafx.scene.control.Tooltip tip = new javafx.scene.control.Tooltip();
            tip.setOnShowing(e -> tip.setText(I18n.f("%s\nClick to edit", com.vanvatcorporation.doubleclips.TransitionSummary.of(finalClip.endTransition))));
            javafx.scene.control.Tooltip.install(newCube, tip);
            tracksPane.getChildren().add(newCube);
            transitionCubes.put(clip, newCube);
        }
        placeTransitionKnot(cube, clip, next, pixelsPerSecond);
        styleTransitionCube(cube, clip, clip == selectedTransitionSourceClip, cube.isHover());
        activeNodes.add(cube);
    }

    private void placeTransitionKnot(TransitionKnot knot, Clip clip, Clip next, double pps) {
        knot.place((clip.startTime + clip.duration) * pps, clip.trackIndex * (TRACK_HEIGHT + TRACK_SPACING), TRACK_HEIGHT,
                Math.min(clip.duration, next == null ? clip.duration : next.duration) * pps);
    }

    private static void styleTransitionCube(TransitionKnot knot, Clip clip, boolean selected, boolean hover) {
        TransitionClip t = clip.endTransition;
        knot.look(t != null && t.effect != null && t.effect.style != null && !t.effect.style.isEmpty() && !"none".equals(t.effect.style), selected, hover);
    }

    /** Restyle every cube after the selection changed. */
    private void refreshTransitionCubeVisuals() {
        Clip selected = getSelectedTransitionSourceClip();
        for (java.util.Map.Entry<Clip, TransitionKnot> entry : transitionCubes.entrySet()) {
            TransitionKnot cube = entry.getValue();
            styleTransitionCube(cube, entry.getKey(), entry.getKey() == selected, cube.isHover());
        }
    }

    // =========================================================================
    // Keyframe helpers
    // =========================================================================

    /** Recolours every clip's keyframe knots for the playhead: the keyframe it sits on is the chosen one. */
    private void refreshKeyframeKnotHighlight() {
        if (timeline == null) return;
        for (Track track : timeline.tracks) {
            for (Clip clip : track.clips) {
                if (clip.viewRef instanceof ClipNode cn) cn.refreshKeyframeHighlight();
            }
        }
    }

    /** Toolbar "Keyframe" button: keys every property at the playhead (per-property keys come from each property's own diamond). */
    @Override
    public void handleAddKeyframe() {
        if (selectedClip == null)
            return;
        Clip clip = selectedClip;

        // localTime of playhead within this clip
        float time = currentTime;
        float localTime = time - clip.startTime;
        if (localTime < 0 || localTime > clip.duration)
            return;

        KeyframesSnapshot before = KeyframesSnapshot.of(clip);
        int frameRate = videoSettings.frameRate;

        executePropertyChange("Add Keyframe", () -> {
            clip.keyframes.setAllKeys(clip, time, frameRate);
            if (clip.viewRef instanceof ClipNode cn) {
                cn.updateKeyframes(pixelsPerSecond);
            }
            saveProject();
            updatePropertiesPane();
        }, () -> {
            before.restore(clip);
            if (clip.viewRef instanceof ClipNode cn) {
                cn.updateKeyframes(pixelsPerSecond);
            }
            saveProject();
            updatePropertiesPane();
        });
    }

    @Override
    public void handleClearKeyframes() {
        if (selectedClip == null)
            return;
        Clip clip = selectedClip;
        KeyframesSnapshot before = KeyframesSnapshot.of(clip);
        // The clip keeps the look it has at the playhead instead of jumping back to its static values.
        VideoProperties lookNow = clip.keyframes.resolve(clip, currentTime);

        executePropertyChange("Clear Keyframes", () -> {
            clip.videoProperties = new VideoProperties(lookNow);
            clip.keyframes.keyframes.clear();
            clip.motionTracking = null;   // what it followed with is gone
            if (clip.viewRef instanceof ClipNode cn) {
                cn.clearKeyframeKnots();
            }
            saveProject();
            updatePropertiesPane();
        }, () -> {
            before.restore(clip);
            if (clip.viewRef instanceof ClipNode cn) {
                cn.updateKeyframes(pixelsPerSecond);
            }
            saveProject();
            updatePropertiesPane();
        });
    }

    @Override
    public void handleImportKeyframes() {
        if (selectedClip == null) return;
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(I18n.t("Import Keyframes"));
        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        File file = fileChooser.showOpenDialog(this);
        if (file != null) {
            try (Reader reader = new FileReader(file)) {
                Gson gson = com.vanvatcorporation.doubleclips.ProjectGson.forLoad();
                List<Keyframe> importedKfs = gson.fromJson(reader, new TypeToken<List<Keyframe>>(){}.getType());
                if (importedKfs != null) {
                    List<Keyframe> oldKfs = new ArrayList<>(selectedClip.keyframes.keyframes);
                    executePropertyChange("Import Keyframes", () -> {
                        selectedClip.keyframes.keyframes.clear();
                        selectedClip.keyframes.keyframes.addAll(importedKfs);
                        selectedClip.keyframes.sortKeyframe();
                        if (selectedClip.viewRef instanceof ClipNode cn) {
                            cn.updateKeyframes(pixelsPerSecond);
                        }
                        saveProject();
                        updatePropertiesPane();
                    }, () -> {
                        selectedClip.keyframes.keyframes.clear();
                        selectedClip.keyframes.keyframes.addAll(oldKfs);
                        selectedClip.keyframes.sortKeyframe();
                        if (selectedClip.viewRef instanceof ClipNode cn) {
                            cn.updateKeyframes(pixelsPerSecond);
                        }
                        saveProject();
                        updatePropertiesPane();
                    });
                }
            } catch (Exception e) {
                e.printStackTrace();
                Alert alert = new Alert(Alert.AlertType.ERROR, I18n.f("Failed to import keyframes: %s", e.getMessage()));
                alert.show();
            }
        }
    }

    @Override
    public void handleExportKeyframes() {
        if (selectedClip == null) return;
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(I18n.t("Export Keyframes"));
        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        fileChooser.setInitialFileName(selectedClip.getClipName() + "_keyframes.json");
        File file = fileChooser.showSaveDialog(this);
        if (file != null) {
            try (Writer writer = new FileWriter(file)) {
                Gson gson = com.vanvatcorporation.doubleclips.ProjectGson.forSavePretty();
                gson.toJson(selectedClip.keyframes.keyframes, writer);
            } catch (Exception e) {
                e.printStackTrace();
                Alert alert = new Alert(Alert.AlertType.ERROR, I18n.f("Failed to export keyframes: %s", e.getMessage()));
                alert.show();
            }
        }
    }

    // =========================================================================
    // Clip Interaction — CapCut-style: click = select, drag = immediate move
    // =========================================================================
    /**
     * A clip is held with the mouse: the properties panel is filled again only after it is let go. Making it takes a few hundred
     * milliseconds, which stood between the press and the first movement of the drag.
     */
    private boolean clipHeld;
    private boolean paneWaits;

    private void releaseHeldClip() {
        clipHeld = false;
        if (paneWaits) afterNextFrame(() -> { if (paneWaits && !clipHeld) clipMoved(); });
    }

    /** Runs {@code work} once the window has been drawn: what the mouse just did shows before anything slow starts. */
    private static void afterNextFrame(Runnable work) {
        new AnimationTimer() {
            private int frames;
            @Override public void handle(long now) {
                if (++frames < 3) return;
                stop();
                work.run();
            }
        }.start();
    }

    /**
     * JavaFX ends a press as soon as it sees the mouse move without a button, and macOS can report such a movement while the button is
     * still down. From then on the drag's events went to whatever was under the mouse: the ghost stood still and the release was never
     * seen. While a clip is dragged, its events therefore go to the node that was pressed, wherever JavaFX sends them.
     */
    private void keepDragOnItsNode(javafx.scene.input.MouseEvent e) {
        if (activeDrag.clip == null || activeDrag.source == null) return;
        dragOverCheck.stop();   // the button was down after all
        boolean released = e.getEventType() == javafx.scene.input.MouseEvent.MOUSE_RELEASED;
        if (!released) activeDrag.last = e;
        for (javafx.scene.Node n = e.getTarget() instanceof javafx.scene.Node t ? t : null; n != null; n = n.getParent())
            if (n == activeDrag.source) return;   // it gets there by itself
        javafx.event.EventHandler<? super javafx.scene.input.MouseEvent> handler = released ? activeDrag.source.getOnMouseReleased() : activeDrag.source.getOnMouseDragged();
        if (handler != null) handler.handle(e);
        e.consume();
    }

    /** How long the mouse may move without a button before the drag counts as let go. */
    private final javafx.animation.PauseTransition dragOverCheck = new javafx.animation.PauseTransition(javafx.util.Duration.millis(150));
    { dragOverCheck.setOnFinished(e -> finishLostDrag()); }

    private void dragMaybeOver() {
        if (activeDrag.source == null) { cancelActiveDrag(); return; }
        if (dragOverCheck.getStatus() != javafx.animation.Animation.Status.RUNNING) dragOverCheck.playFromStart();
    }

    /** The release never came: the clip is dropped where its ghost was last seen. */
    private void finishLostDrag() {
        dragOverCheck.stop();
        javafx.scene.input.MouseEvent at = activeDrag.last;
        var release = activeDrag.source == null ? null : activeDrag.source.getOnMouseReleased();
        if (activeDrag.clip != null && activeDrag.ghost != null && at != null && release != null) {
            release.handle(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_RELEASED, at.getSceneX(), at.getSceneY(),
                    at.getScreenX(), at.getScreenY(), javafx.scene.input.MouseButton.PRIMARY, 1, at.isShiftDown(), at.isControlDown(),
                    at.isAltDown(), at.isMetaDown(), false, false, false, true, false, false, null));
        }
        if (activeDrag.clip != null || activeDrag.ghost != null) cancelActiveDrag();
    }

    /** Ends a drag without dropping anything: the ghosts go, the clips show where they were. */
    private void cancelActiveDrag() {
        edgeScrollTimer.stop();
        edgeScrollVelocity = 0;
        edgeScrollVelocityY = 0;
        dragOverCheck.stop();
        activeDrag.clip = null;
        activeDrag.source = null;
        activeDrag.last = null;
        activeDrag.ghost = null;
        activeDrag.dragging = false;
        activeDrag.isNewClip = false;
        activeDrag.collapseOnRelease = false;
        activeDrag.members.clear();
        activeDrag.ghosts.clear();
        discardStaleDragGhosts();
        releaseHeldClip();
    }

    /** Another button pressed or let go while the left one drags: not the start or the end of anything. */
    private boolean otherButtonWhileDragging(javafx.scene.input.MouseEvent e) {
        return activeDrag.clip != null && activeDrag.dragging && e.getButton() != javafx.scene.input.MouseButton.PRIMARY && e.isPrimaryButtonDown();
    }

    /** Bumped on every clip press: a "drag is over" reset queued by an earlier release must not end a newer drag. */
    private int dragGeneration = 0;

    /**
     * Removes every drag ghost still in the timeline and shows every clip again. A fast second press can arrive before
     * the first drag was torn down (or the first clip's node was rebuilt mid-drag, so its release never came); the
     * ghosts of that drag were then forgotten by activeDrag and stayed on screen, on top of the real clips.
     */
    private void discardStaleDragGhosts() {
        tracksPane.getChildren().removeIf(n -> n instanceof ClipNode && n.getStyleClass().contains("clip-node-ghost"));
        clearPhantomTracks();
        for (Clip c : timeline.getAllClips()) {
            if (c.viewRef instanceof ClipNode cn && !cn.isVisible()) cn.setVisible(true);
        }
    }

    private void setupClipInteraction(ClipNode node) {
        Clip clip = node.getContainerClip();

        node.setOnMousePressed(e -> {
            if (otherButtonWhileDragging(e)) { e.consume(); return; }
            dragGeneration++;
            discardStaleDragGhosts();   // a new gesture starts clean, whatever the last one left behind
            activeDrag.collapseOnRelease = false;
            activeDrag.members.clear();
            activeDrag.ghosts.clear();

            // Right-click (Ctrl+click on a Mac trackpad): the clip menu. The clip is selected first, like in any editor.
            if (e.isPopupTrigger() || e.getButton() == javafx.scene.input.MouseButton.SECONDARY) {
                if (!selectedClips.contains(clip)) selectClip(clip);
                else makePrimary(clip);
                activeDrag.clip = null;
                activeDrag.dragging = false;
                activeDrag.ghost = null;
                releaseHeldClip();
                showClipMenu(node, e.getScreenX(), e.getScreenY());
                e.consume();
                return;
            }

            clipHeld = true;
            if (e.isShortcutDown()) {
                // Ctrl (Win/Linux) / Cmd (macOS) + click: add to / remove from the selection (Alt too: just this clip, not its group).
                toggleClipSelection(clip, !e.isAltDown());
                if (!selectedClips.contains(clip)) {
                    // It was just removed from the selection: nothing to drag.
                    activeDrag.clip = null;
                    activeDrag.dragging = false;
                    activeDrag.ghost = null;
                    releaseHeldClip();
                    e.consume();
                    return;
                }
            } else if (e.isAltDown()) {
                // Alt / Option + click: only this clip, even when it belongs to a group (to move or edit one member alone).
                selectSingleClip(clip);
            } else if (!selectedClips.contains(clip)) {
                // Plain click on an unselected clip: it becomes the only selection (with the rest of its group).
                selectClip(clip);
            } else {
                // Plain press on a clip that is already selected: keep the whole selection so it can be dragged
                // as a group. If it turns out to be a click, not a drag, it collapses to this clip on release.
                makePrimary(clip);
                activeDrag.collapseOnRelease = selectedClips.size() > 1;
            }

            // Prepare drag context
            activeDrag.clip = clip;
            activeDrag.source = node;
            activeDrag.last = null;
            activeDrag.currentTrackIdx = clip.trackIndex;
            activeDrag.anchorTrack = clip.trackIndex;
            activeDrag.dragOffsetX = e.getX(); // offset within the node
            activeDrag.dragging = false;
            activeDrag.ghost = null;
            activeDrag.isNewClip = false;
            activeDrag.deltaPx = 0;
            activeDrag.deltaTrack = 0;
            activeDrag.members.addAll(selectedClips);
            activeDrag.pressSceneX = e.getSceneX();
            activeDrag.pressSceneY = e.getSceneY();
            e.consume();
        });

        node.setOnMouseClicked(MouseEvent::consume);

        node.setOnMouseDragged(e -> {
            if (activeDrag.clip != clip || activeDrag.isNewClip)
                return;

            // A click that wobbles a few pixels is still a click: the drag (and its ghosts) starts once the mouse has left the
            // press point by CLIP_DRAG_SLOP_THRESHOLD_PIXEL, the same distance the media browser's drags use.
            if (!activeDrag.dragging) {
                if (Math.hypot(e.getSceneX() - activeDrag.pressSceneX, e.getSceneY() - activeDrag.pressSceneY)
                        < Constants.CLIP_DRAG_SLOP_THRESHOLD_PIXEL) { e.consume(); return; }
                activeDrag.dragging = true;

                int minTrack = Integer.MAX_VALUE, maxTrack = Integer.MIN_VALUE;
                float minStart = Float.MAX_VALUE, maxEnd = 0f;
                for (Clip m : activeDrag.members) {
                    minTrack = Math.min(minTrack, m.trackIndex);
                    maxTrack = Math.max(maxTrack, m.trackIndex);
                    minStart = Math.min(minStart, m.startTime);
                    maxEnd = Math.max(maxEnd, m.startTime + m.duration);
                }
                activeDrag.minMemberTrack = minTrack;
                activeDrag.maxMemberTrack = maxTrack;
                activeDrag.minMemberStart = minStart;
                activeDrag.groupWidthPx = (maxEnd - minStart) * pixelsPerSecond;

                for (Clip m : activeDrag.members) {
                    if (!(m.viewRef instanceof ClipNode orig)) continue;
                    ClipNode ghost = new ClipNode(m, this);
                    ghost.getStyleClass().add("clip-node-ghost");
                    ghost.setOpacity(0.55);
                    ghost.setPrefWidth(orig.getPrefWidth());
                    ghost.setPrefHeight(orig.getPrefHeight());
                    ghost.setMinWidth(orig.getPrefWidth());
                    ghost.setMinHeight(orig.getPrefHeight());
                    ghost.setMaxWidth(orig.getPrefWidth());
                    ghost.setMaxHeight(orig.getPrefHeight());
                    ghost.setLayoutX(orig.getLayoutX());
                    ghost.setLayoutY(orig.getLayoutY());
                    ghost.setMouseTransparent(true);
                    orig.setVisible(false); // hide original
                    tracksPane.getChildren().add(ghost);
                    activeDrag.ghosts.put(m, ghost);
                }
                activeDrag.ghost = activeDrag.ghosts.get(clip);
                if (activeDrag.ghost == null) { // should not happen; fall back to "no drag"
                    activeDrag.dragging = false;
                    return;
                }
            }

            updateActiveDragGhost(e.getSceneX(), e.getSceneY());
            checkEdgeScroll(e.getSceneX(), e.getSceneY());

            e.consume();
        });

        node.setOnMouseReleased(e -> {
            if (otherButtonWhileDragging(e)) { e.consume(); return; }
            releaseHeldClip();
            edgeScrollTimer.stop();
            edgeScrollVelocity = 0;
            edgeScrollVelocityY = 0;
            if (activeDrag.clip != clip || activeDrag.isNewClip)
                return;

            List<MoveClipsCommand.Entry> moves = null;
            if (activeDrag.dragging && activeDrag.ghost != null) {
                float dt = (float) (activeDrag.deltaPx / pixelsPerSecond);
                int dTrack = activeDrag.deltaTrack;
                if (Math.abs(dt) > 1e-6f || dTrack != 0) {
                    moves = new ArrayList<>();
                    for (Clip m : activeDrag.members) {
                        moves.add(new MoveClipsCommand.Entry(m,
                                m.startTime, Math.max(0f, m.startTime + dt),
                                m.trackIndex, m.trackIndex + dTrack));
                    }
                }
            } else if (activeDrag.collapseOnRelease && !e.isShortcutDown()) {
                // A plain click (no drag) on a member of a multi-selection: select just that clip.
                selectClip(clip);
            }

            // Tear the drag visuals down BEFORE committing so the refresh sees a clean pane.
            for (ClipNode g : activeDrag.ghosts.values()) tracksPane.getChildren().remove(g);
            clearPhantomTracks();
            for (Clip m : activeDrag.members) {
                if (m.viewRef instanceof ClipNode cn) cn.setVisible(true);
            }
            node.setVisible(true);

            // The drag is over before the move is carried out: whatever the move does, nothing of the drag is left behind.
            activeDrag.clip = null;
            activeDrag.ghost = null;
            activeDrag.members.clear();
            activeDrag.ghosts.clear();
            activeDrag.collapseOnRelease = false;
            final int releasedGeneration = dragGeneration;
            Platform.runLater(() -> { if (dragGeneration == releasedGeneration) activeDrag.dragging = false; });

            if (moves != null) {
                historyManager.execute(new MoveClipsCommand(timeline, moves, () -> {
                    updateCurrentClipEnd();
                    refreshTrackHeaders();   // the group may have created tracks
                    refreshTimelineUI();
                    // The clip shows in its new place first, then the panel gets its new start time and the project is saved.
                    paneWaits = true;
                    releaseHeldClip();
                    afterNextFrame(this::saveProject);
                }));
            } else {
                refreshTimelineUI();
            }
            e.consume();
        });
    }

    /** Map a Y position in tracksPane-local coords to a track index. */
    private int trackIdxFromLocalY(double localY) {
        int idx = (int) (localY / (TRACK_HEIGHT + TRACK_SPACING));
        return Math.max(0, Math.min(timeline.tracks.size() - 1, idx));
    }

    /**
     * Apply playhead + clip-edge snapping to a proposed ghost X position.
     * Mirrors Android: snaps start-to-end and end-to-start on ±1 neighbour tracks, or what Settings > "Clip snapping" says.
     */
    private double applySnap(double ghostX, double ghostWidth, int currentTrackIdx) {
        String mode = AppSettings.getInstance().getClipSnapping();
        if (mode.equals("none")) return ghostX;
        if (mode.equals("all")) return applySnapToAll(ghostX, ghostWidth, currentTrackIdx);
        double ghostEnd = ghostX + ghostWidth;

        // 1. Snap to playhead
        double playheadX = currentTime * pixelsPerSecond;
        if (Math.abs(ghostX - playheadX) < SNAP_THRESHOLD)
            return playheadX;
        if (Math.abs(ghostEnd - playheadX) < SNAP_THRESHOLD)
            return playheadX - ghostWidth;

        // 2. Snap to clip edges on current + neighbour tracks
        for (int j = 0; j < timeline.tracks.size(); j++) {
            if (Math.abs(j - currentTrackIdx) > 1)
                continue; // only neighbours
            for (Clip other : timeline.tracks.get(j).clips) {
                if (other == activeDrag.clip || activeDrag.members.contains(other))
                    continue;
                double otherStart = other.startTime * pixelsPerSecond;
                double otherEnd = (other.startTime + other.duration) * pixelsPerSecond;

                if (Math.abs(ghostX - otherEnd) < SNAP_THRESHOLD)
                    return otherEnd;
                if (Math.abs(ghostEnd - otherStart) < SNAP_THRESHOLD)
                    return otherStart - ghostWidth;
            }
        }
        return ghostX;
    }

    /** "All tracks": the nearest of everything there is to line up with, either end of the ghost. */
    private double applySnapToAll(double ghostX, double ghostWidth, int currentTrackIdx) {
        double playheadX = currentTime * pixelsPerSecond;
        List<Double> places = new ArrayList<>(List.of(0.0, playheadX, playheadX - ghostWidth));
        // The rows the dragged clips land on: there they can only meet another clip end to end.
        boolean group = !activeDrag.isNewClip && !activeDrag.members.isEmpty();
        int first = group ? activeDrag.minMemberTrack + currentTrackIdx - activeDrag.anchorTrack : currentTrackIdx;
        int last = group ? activeDrag.maxMemberTrack + currentTrackIdx - activeDrag.anchorTrack : currentTrackIdx;
        for (int j = 0; j < timeline.tracks.size(); j++) {
            for (Clip other : timeline.tracks.get(j).clips) {
                if (other == activeDrag.clip || activeDrag.members.contains(other)) continue;
                double start = other.startTime * pixelsPerSecond, end = (other.startTime + other.duration) * pixelsPerSecond;
                places.add(end);
                places.add(start - ghostWidth);
                if (j >= first && j <= last) continue;
                places.add(start);
                places.add(end - ghostWidth);
                for (Keyframe k : other.keyframes.keyframes) {
                    double at = k.getGlobalTime(other) * pixelsPerSecond;
                    places.add(at);
                    places.add(at - ghostWidth);
                }
            }
        }
        double best = ghostX, distance = SNAP_THRESHOLD;
        for (double place : places) {
            double d = Math.abs(place - ghostX);
            if (place >= 0 && d < distance) { distance = d; best = place; }
        }
        return best;
    }

    /**
     * A trimmed clip edge (timeline seconds) pulled to the nearest of: the playhead, and the start / end of every other clip on the
     * clip's own track and the tracks right above and below it (or what Settings > "Clip snapping" says) - within SNAP_THRESHOLD
     * pixels at the current zoom. The edge as given when nothing is that near.
     */
    private float snapTrimEdge(Clip clip, float edge) {
        String mode = AppSettings.getInstance().getClipSnapping();
        if (mode.equals("none")) return edge;
        boolean all = mode.equals("all");
        List<Float> places = new ArrayList<>(List.of(currentTime));
        if (all) places.add(0f);
        for (int j = 0; j < timeline.tracks.size(); j++) {
            if (!all && Math.abs(j - clip.trackIndex) > 1) continue;
            for (Clip other : timeline.tracks.get(j).clips) {
                if (other == clip) continue;
                places.add(other.startTime);
                places.add(other.startTime + other.duration);
                if (all) for (Keyframe k : other.keyframes.keyframes) places.add(k.getGlobalTime(other));
            }
        }
        float best = edge;
        double distance = SNAP_THRESHOLD / pixelsPerSecond;
        for (float place : places) {
            double d = Math.abs(edge - place);
            if (d < distance) { distance = d; best = place; }
        }
        return best;
    }

    private void beginMarquee() {
        marqueeActive = true;
        marqueeBaseline.clear();
        marqueePrimaryBefore = marqueeAdditive ? selectedClip : null;
        if (marqueeAdditive) marqueeBaseline.addAll(selectedClips);
        marqueeLastHits = new ArrayList<>();

        marqueeRect = new Rectangle();
        marqueeRect.setFill(Color.web("#00D4FF", 0.15));
        marqueeRect.setStroke(Color.web("#00D4FF"));
        marqueeRect.setStrokeWidth(1);
        marqueeRect.setMouseTransparent(true);
        marqueeRect.setViewOrder(-2);                         // over the transition knots too
        tracksPane.getChildren().add(marqueeRect);

        if (!marqueeAdditive) {
            // Starting a fresh marquee drops the old selection right away, like a file manager.
            selectedClips.clear();
            selectedClip = null;
            selectedTransitionSourceClip = null;
            refreshSelectionVisuals();
        }
    }

    /** Resize the rectangle to the pointer and select exactly (baseline + clips it touches). */
    private void updateMarquee(double sceneX, double sceneY) {
        if (!marqueeActive || marqueeRect == null) return;

        double rowH = TRACK_HEIGHT + TRACK_SPACING;
        javafx.geometry.Point2D local = tracksPane.sceneToLocal(sceneX, sceneY);
        double maxX = Math.max(tracksPane.getWidth(), tracksPane.getPrefWidth());
        double maxY = Math.max(tracksPane.getHeight(), timeline.tracks.size() * rowH);
        double x = Math.max(0, Math.min(maxX, local.getX()));
        double y = Math.max(0, Math.min(maxY, local.getY()));

        marqueeRect.setX(Math.min(marqueeStartX, x));
        marqueeRect.setY(Math.min(marqueeStartY, y));
        marqueeRect.setWidth(Math.abs(x - marqueeStartX));
        marqueeRect.setHeight(Math.abs(y - marqueeStartY));
        marqueeRect.toFront();

        List<Clip> hits = MarqueeSelection.clipsInRect(timeline, marqueeStartX, marqueeStartY, x, y,
                pixelsPerSecond, rowH, 3, TRACK_HEIGHT - 6);
        if (hits.equals(marqueeLastHits)) return; // nothing changed: skip the repaint
        marqueeLastHits = hits;

        selectedClips.clear();
        selectedClips.addAll(marqueeBaseline);
        // Touching one member of a group takes the whole group.
        selectedClips.addAll(ClipGrouping.expand(hits, timeline.getAllClips(), gc -> gc.groupId));

        Clip primary = null;
        for (Clip c : hits) primary = c;                       // the last clip the rectangle touched
        if (primary == null) {
            if (marqueePrimaryBefore != null && selectedClips.contains(marqueePrimaryBefore)) primary = marqueePrimaryBefore;
            else for (Clip c : selectedClips) primary = c;
        }
        selectedClip = primary;
        refreshSelectionVisuals();
    }

    private void endMarquee() {
        marqueeActive = false;
        if (marqueeRect != null) {
            tracksPane.getChildren().remove(marqueeRect);
            marqueeRect = null;
        }
        marqueeLastHits = new ArrayList<>();
        marqueeBaseline.clear();
        edgeScrollTimer.stop();
        edgeScrollVelocity = 0;
        edgeScrollVelocityY = 0;

        // The click that follows the release must not deselect what the marquee just selected.
        marqueeJustFinished = true;
        Platform.runLater(() -> marqueeJustFinished = false);

        selectedTrack = selectedClip != null ? timeline.tracks.get(selectedClip.trackIndex) : null;
        explicitTrack = null;
        refreshTrackSelectionVisuals();
        updatePropertiesPane(); // once, at the end, not on every mouse move
    }

    /**
     * A keyframe was clicked on the timeline: its clip becomes the selected one (so the properties panel shows the
     * keyframe's clip). A clip that is already part of a multi-selection stays in it and just becomes the primary.
     */
    private void selectClipForKeyframe(Clip clip) {
        if (selectedClips.contains(clip)) makePrimary(clip);
        else selectClip(clip);
    }

    /** Select this clip and the rest of its group (just the clip when it is not grouped). */
    private void selectClip(Clip clip) {
        selectClip(clip, true);
    }

    /** Select ONLY this clip, even when it is part of a group. */
    private void selectSingleClip(Clip clip) {
        selectClip(clip, false);
    }

    private void selectClip(Clip clip, boolean wholeGroup) {
        // Move playhead at the beginning of the clip
        if(currentTime < clip.startTime) {
            updateCurrentTime(clip.startTime);
        }

        selectedClips.clear();
        selectedClips.add(clip);
        if (wholeGroup) selectedClips.addAll(groupMembersOf(clip));
        selectedClip = clip;
        selectedTrack = timeline.tracks.get(clip.trackIndex);

        refreshSelectionVisuals();
        updatePropertiesPane();
    }

    /** Ctrl/Cmd+click: add the clip to the selection, or take it out if it is already in. */
    private void toggleClipSelection(Clip clip) {
        toggleClipSelection(clip, true);
    }

    /** @param wholeGroup true: the clip's group goes in / out together; false: only this clip */
    private void toggleClipSelection(Clip clip, boolean wholeGroup) {
        List<Clip> members = wholeGroup ? groupMembersOf(clip) : java.util.Collections.singletonList(clip);
        if (selectedClips.contains(clip)) {
            selectedClips.removeAll(members);
            if (selectedClip != null && !selectedClips.contains(selectedClip)) {
                selectedClip = null;
                for (Clip c : selectedClips) selectedClip = c; // last one left becomes the primary
            }
        } else {
            selectedClips.addAll(members);
            selectedClip = clip;
        }
        if (selectedClip != null) selectedTrack = timeline.tracks.get(selectedClip.trackIndex);

        refreshSelectionVisuals();
        updatePropertiesPane();
    }

    /** Make an already-selected clip the primary one (the properties panel follows it). */
    private void makePrimary(Clip clip) {
        if (selectedClip == clip) return;
        selectedClip = clip;
        selectedTrack = timeline.tracks.get(clip.trackIndex);
        refreshSelectionVisuals();
        updatePropertiesPane();
    }

    /** Select exactly these clips; the last one is the primary. */
    private void selectClips(List<Clip> clips) {
        selectedClips.clear();
        selectedClips.addAll(clips);
        selectedClip = null;
        for (Clip c : clips) selectedClip = c;
        if (selectedClip != null) selectedTrack = timeline.tracks.get(selectedClip.trackIndex);

        refreshSelectionVisuals();
        updatePropertiesPane();
    }

    private void selectAllClips() {
        List<Clip> all = timeline.getAllClips();
        if (all.isEmpty()) return;
        Clip keepPrimary = selectedClip != null && all.contains(selectedClip) ? selectedClip : all.get(all.size() - 1);
        selectedClips.clear();
        selectedClips.addAll(all);
        selectedClip = keepPrimary;
        selectedTrack = timeline.tracks.get(keepPrimary.trackIndex);

        refreshSelectionVisuals();
        updatePropertiesPane();
    }

    private void deselectAll() {
        selectedClips.clear();
        selectedClip = null;
        selectedTransitionSourceClip = null;
        selectedTrack = null;
        explicitTrack = null;
        refreshSelectionVisuals();
        updatePropertiesPane();
    }

    /** Push the selection state onto every clip node. Only the primary clip shows trim handles. */
    private void refreshSelectionVisuals() {
        if (!selectedClips.isEmpty()) explicitTrack = null;       // selecting a clip ends "a track is selected"
        refreshTrackSelectionVisuals();
        for (Track t : timeline.tracks) {
            for (Clip c : t.clips) {
                if (c.viewRef instanceof ClipNode cn) {
                    cn.setSelected(selectedClips.contains(c), c == selectedClip);
                }
            }
        }
        refreshTransitionCubeVisuals();
        if (previewGizmo != null) previewGizmo.refresh();
        refreshSliceTool();
    }

    /** Selected clips in timeline order (track, then start time): the order they are copied in. */
    private List<Clip> orderedSelection() {
        List<Clip> list = new ArrayList<>(selectedClips);
        list.sort((x, y) -> x.trackIndex != y.trackIndex
                ? Integer.compare(x.trackIndex, y.trackIndex)
                : Float.compare(x.startTime, y.startTime));
        return list;
    }

    // ---- Clips Grouping ---------------------------------------------------------------------------------------------

    /** The clip's group in timeline order; just the clip when it is not grouped. */
    private List<Clip> groupMembersOf(Clip clip) {
        return ClipGrouping.membersOf(clip, timeline.getAllClips(), gc -> gc.groupId);
    }

    /** Group the selected clips (two or more). One undo step. */
    private void handleGroup() {
        applyGroupPlan("Group clips", ClipGrouping.planGroup(orderedSelection()));
    }

    /** Ungroup the selected clips. One undo step. */
    private void handleUngroup() {
        applyGroupPlan("Ungroup clips", ClipGrouping.planUngroup(orderedSelection(), timeline.getAllClips(), gc -> gc.groupId));
    }

    private void applyGroupPlan(String name, java.util.Map<Clip, String> plan) {
        if (plan.isEmpty()) return;
        final java.util.Map<Clip, String> after = new java.util.LinkedHashMap<>(plan);
        final java.util.Map<Clip, String> before = new java.util.LinkedHashMap<>();
        for (Clip c : after.keySet()) before.put(c, c.groupId);
        executePropertyChange(name, () -> {
            for (java.util.Map.Entry<Clip, String> en : after.entrySet()) en.getKey().groupId = en.getValue();
            refreshTimelineUI();
            saveProject();
        }, () -> {
            for (java.util.Map.Entry<Clip, String> en : before.entrySet()) en.getKey().groupId = en.getValue();
            refreshTimelineUI();
            saveProject();
        });
    }

    /** Right-click menu of a clip. */
    private void showClipMenu(javafx.scene.Node anchor, double screenX, double screenY) {
        ContextMenu menu = com.vanvatcorporation.doubleclips.ui.PopupGuard.menu();
        MenuItem copy = new MenuItem(I18n.t("Copy"));
        copy.setOnAction(e -> handleCopy());
        MenuItem cut = new MenuItem(I18n.t("Cut"));
        cut.setOnAction(e -> handleCut());
        MenuItem paste = new MenuItem(I18n.t("Paste"));
        paste.setOnAction(e -> handlePaste());
        MenuItem delete = new MenuItem(I18n.t("Delete"));
        delete.setOnAction(e -> handleDelete());
        MenuItem copyKeys = new MenuItem(I18n.t("Copy keyframes"));
        copyKeys.setDisable(selectedClips.size() != 1 || !KeyframeClipboard.canCopy(selectedClip));
        copyKeys.setOnAction(e -> handleCopyKeyframes());
        MenuItem pasteKeys = new MenuItem(I18n.t("Paste keyframes"));
        pasteKeys.setDisable(selectedClips.isEmpty() || keyframesOnClipboard() == null);
        pasteKeys.setOnAction(e -> handlePasteKeyframes());
        MenuItem group = new MenuItem(I18n.t("Group"));
        group.setDisable(selectedClips.size() < 2);
        group.setOnAction(e -> handleGroup());
        MenuItem ungroup = new MenuItem(I18n.t("Ungroup"));
        ungroup.setDisable(ClipGrouping.planUngroup(orderedSelection(), timeline.getAllClips(), gc -> gc.groupId).isEmpty());
        ungroup.setOnAction(e -> handleUngroup());
        MenuItem join = new MenuItem(I18n.t("Join clips"));
        join.setDisable(selectedClips.size() != 2);
        join.setOnAction(e -> handleJoinSelection());
        MenuItem exportClip = new MenuItem(I18n.t("Export clip..."));
        exportClip.setDisable(selectedClips.isEmpty());
        exportClip.setOnAction(e -> exportClipsToFile());
        MenuItem importClip = new MenuItem(I18n.t("Import clip..."));
        importClip.setOnAction(e -> importClipsFromFile());
        MenuItem savePreset = new MenuItem(I18n.t("Save as preset..."));
        savePreset.setDisable(selectedClips.isEmpty());
        savePreset.setOnAction(e -> clipPresets.save(orderedSelection()));
        // Quick picture actions (the CapCut toolbar's: Freeze, Reverse, Mirror, Rotate) and the crop window.
        List<Clip> pictures = pictureClips();
        MenuItem crop = new MenuItem(I18n.t("Crop / Zoom / Pan..."));
        crop.setDisable(selectedClip == null || !pictures.contains(selectedClip));
        crop.setOnAction(e -> editClipCrop(selectedClip));
        MenuItem tracking = new MenuItem(I18n.t("Motion tracking..."));
        tracking.setDisable(selectedClips.size() != 1 || !com.vanvatcorporation.doubleclips.MotionTrackApply.canFollow(selectedClip));
        tracking.setOnAction(e -> editMotionTracking(selectedClip));
        MenuItem freeze = new MenuItem(I18n.t("Freeze frame"));
        freeze.setDisable(!FreezeFrameCommand.canFreeze(selectedClip, currentTime) || selectedClips.size() != 1);
        freeze.setOnAction(e -> handleFreezeFrame());
        MenuItem reverse = new MenuItem(I18n.t("Reverse"));
        reverse.setDisable(selectedClip == null || selectedClip.type != ClipType.VIDEO || selectedClips.size() != 1);
        reverse.setOnAction(e -> handleToggleReverse());
        MenuItem mirrorH = new MenuItem(I18n.t("Mirror left / right"));
        mirrorH.setDisable(pictures.isEmpty());
        mirrorH.setOnAction(e -> handleMirror(true));
        MenuItem mirrorV = new MenuItem(I18n.t("Mirror top / bottom"));
        mirrorV.setDisable(pictures.isEmpty());
        mirrorV.setOnAction(e -> handleMirror(false));
        MenuItem rotate = new MenuItem(I18n.t("Rotate 90\u00B0"));
        rotate.setDisable(pictures.isEmpty());
        rotate.setOnAction(e -> handleRotate90());
        menu.getItems().addAll(copy, cut, paste, delete, new SeparatorMenuItem(), copyKeys, pasteKeys, keyframePresetMenu(), new SeparatorMenuItem(), group, ungroup, join,
                new SeparatorMenuItem(), crop, tracking, freeze, reverse, mirrorH, mirrorV, rotate,
                new SeparatorMenuItem(), savePreset, exportClip, importClip);
        menu.show(anchor, screenX, screenY);
    }

    /** Right-click "Copy keyframes": the one selected clip's keyframes, without going through a file. */
    private void handleCopyKeyframes() {
        if (selectedClips.size() != 1 || !KeyframeClipboard.canCopy(selectedClip)) return;
        cancelPendingCut();   // the clipboard no longer holds the cut
        ClipboardContent content = new ClipboardContent();
        content.putString(KeyframeClipboard.toText(selectedClip));
        Clipboard.getSystemClipboard().setContent(content);
    }

    private static List<Keyframe> keyframesOnClipboard() {
        Clipboard clipboard = Clipboard.getSystemClipboard();
        return clipboard.hasString() ? KeyframeClipboard.parse(clipboard.getString()) : null;
    }

    private static final java.io.File KEYFRAME_PRESETS = new java.io.File(com.vanvatcorporation.doubleclips.data.storage.StorageHelper.getAppDirectory(), "keyframe-presets");

    /** Right-click "Keyframe presets": the ready-made motions, the user's own, and saving / deleting those. */
    private Menu keyframePresetMenu() {
        Menu menu = new Menu(I18n.t("Keyframe presets"));
        List<Clip> clips = new ArrayList<>(orderedSelection());
        clips.removeIf(c -> !KeyframePresets.suits(c));
        for (int i = 0; i < KeyframePresets.BUILT_IN.length; i++) {
            final int which = i;
            MenuItem item = new MenuItem(I18n.t(KeyframePresets.BUILT_IN[i]));
            item.setDisable(clips.isEmpty());
            item.setOnAction(e -> changeKeyframes("Keyframe preset", clips, c ->
                    KeyframePresets.applyBuiltIn(which, c, videoSettings.videoWidth, videoSettings.videoHeight, videoSettings.frameRate)));
            menu.getItems().add(item);
        }
        menu.getItems().add(new SeparatorMenuItem());
        List<java.io.File> own = KeyframePresets.saved(KEYFRAME_PRESETS);
        Menu delete = new Menu(I18n.t("Delete preset"));
        for (java.io.File file : own) {
            MenuItem item = new MenuItem(KeyframePresets.nameOf(file));
            item.setMnemonicParsing(false);
            item.setDisable(selectedClips.isEmpty());
            item.setOnAction(e -> changeKeyframes("Keyframe preset", orderedSelection(), c -> {
                List<Keyframe> keys = KeyframePresets.load(file, c.duration);
                if (keys != null) KeyframeClipboard.apply(c, keys, videoSettings.frameRate);
            }));
            menu.getItems().add(item);
            MenuItem gone = new MenuItem(KeyframePresets.nameOf(file));
            gone.setMnemonicParsing(false);
            gone.setOnAction(e -> {
                Alert ask = new Alert(Alert.AlertType.CONFIRMATION, I18n.f("Delete the preset \"%s\"? This can't be undone.", KeyframePresets.nameOf(file)));
                ask.setHeaderText(null);
                if (ask.showAndWait().filter(b -> b == ButtonType.OK).isPresent()) file.delete();
            });
            delete.getItems().add(gone);
        }
        MenuItem save = new MenuItem(I18n.t("Save keyframes as a preset..."));
        save.setDisable(selectedClips.size() != 1 || !KeyframeClipboard.canCopy(selectedClip));
        save.setOnAction(e -> {
            TextInputDialog name = new TextInputDialog();
            name.setTitle(I18n.t("Keyframe presets"));
            name.setHeaderText(null);
            name.setContentText(I18n.t("Name"));
            name.showAndWait().ifPresent(n -> {
                try { KeyframePresets.save(KEYFRAME_PRESETS, n, selectedClip); }
                catch (java.io.IOException failed) { new Alert(Alert.AlertType.ERROR, I18n.t("The preset could not be saved.")).show(); }
            });
        });
        menu.getItems().add(save);
        if (!own.isEmpty()) menu.getItems().add(delete);
        return menu;
    }

    /** Right-click "Paste keyframes": every selected clip gets the copied keyframes in place of its own. One undo step. */
    private void handlePasteKeyframes() {
        List<Keyframe> keys = keyframesOnClipboard();
        if (keys != null) changeKeyframes("Paste keyframes", orderedSelection(), c -> KeyframeClipboard.apply(c, keys, videoSettings.frameRate));
    }

    /** One undo step that changes the clips' keyframes. */
    private void changeKeyframes(String name, List<Clip> clips, java.util.function.Consumer<Clip> change) {
        if (clips.isEmpty()) return;
        final java.util.Map<Clip, KeyframesSnapshot> before = new java.util.LinkedHashMap<>();
        final java.util.Map<Clip, Float> lengths = new java.util.HashMap<>();
        for (Clip c : clips) {
            before.put(c, KeyframesSnapshot.of(c));
            lengths.put(c, c.duration);
        }
        Runnable changed = () -> { updateCurrentClipEnd(); syncPreview(); refreshTimelineUI(); saveProject(); updatePropertiesPane(); };
        executePropertyChange(name, () -> {
            for (Clip c : clips) change.accept(c);
            changed.run();
        }, () -> {
            for (Clip c : clips) {
                before.get(c).restore(c);
                c.duration = lengths.get(c);
            }
            changed.run();
        });
    }

    /** The selected clips that have a picture of their own (video, image). */
    private List<Clip> pictureClips() {
        List<Clip> out = new ArrayList<>();
        for (Clip c : orderedSelection()) if (c.type == ClipType.VIDEO || c.type == ClipType.IMAGE) out.add(c);
        return out;
    }

    /** One undo step over the selected picture clips' properties and keyframes. */
    private void editPictures(String name, List<Clip> clips, java.util.function.Consumer<Clip> edit) {
        if (clips.isEmpty()) return;
        final java.util.Map<Clip, com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot> before = new java.util.LinkedHashMap<>();
        for (Clip c : clips) before.put(c, com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot.of(c));
        final java.util.Map<Clip, com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot> after = new java.util.LinkedHashMap<>();
        for (Clip c : clips) {
            edit.accept(c);
            after.put(c, com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot.of(c));
            before.get(c).restore(c);
        }
        executePropertyChange(name, () -> {
            for (java.util.Map.Entry<Clip, com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot> en : after.entrySet()) en.getValue().restore(en.getKey());
            syncPreview(); refreshTimelineUI(); saveProject(); updatePropertiesPane();
        }, () -> {
            for (java.util.Map.Entry<Clip, com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot> en : before.entrySet()) en.getValue().restore(en.getKey());
            syncPreview(); refreshTimelineUI(); saveProject(); updatePropertiesPane();
        });
    }

    /** Mirror: left / right or top / bottom. Mixed selection: every clip ends up flipped the way the first one will be. */
    private void handleMirror(boolean horizontal) {
        List<Clip> clips = pictureClips();
        if (clips.isEmpty()) return;
        final boolean target = !(horizontal ? clips.get(0).videoProperties.flipH : clips.get(0).videoProperties.flipV);
        editPictures(horizontal ? "Mirror left / right" : "Mirror top / bottom", clips, c -> {
            if (horizontal) c.videoProperties.flipH = target; else c.videoProperties.flipV = target;
        });
    }

    /** Turns the picture a quarter turn clockwise (keyframes of the rotation turn with it). */
    private void handleRotate90() {
        editPictures("Rotate 90\u00B0", pictureClips(), c -> {
            com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType rot = com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType.Rot;
            c.videoProperties.setValue(c.videoProperties.getValue(rot) + 90f, rot);
            for (com.vanvatcorporation.doubleclips.data.editing.Keyframe k : c.keyframes.keyframesHolding(rot)) {
                if (k.value != null) k.value.setValue(k.value.getValue(rot) + 90f, rot);
            }
        });
    }

    private void handleToggleReverse() {
        final Clip clip = selectedClip;
        if (clip == null || clip.type != ClipType.VIDEO) return;
        final boolean now = !clip.isReverse;
        executePropertyChange("Toggle Reverse", () -> { clip.isReverse = now; applyReverse(clip); refreshTimelineUI(); saveProject(); updatePropertiesPane(); },
                () -> { clip.isReverse = !now; applyReverse(clip); refreshTimelineUI(); saveProject(); updatePropertiesPane(); });
    }

    /** Freeze frame: holds the picture at the playhead for 3 s (the clip is cut there and the track ripples). */
    private void handleFreezeFrame() {
        Clip clip = selectedClip;
        if (!FreezeFrameCommand.canFreeze(clip, currentTime)) return;
        historyManager.execute(new FreezeFrameCommand(timeline, clip, currentTime, FreezeFrameCommand.DEFAULT_HOLD, videoSettings.frameRate, () -> {
            refreshTimelineUI();
            saveProject();
        }));
    }

    // ---- Join (the opposite of Split) -------------------------------------------------------------------------------

    /** The Split button; it reads "Join" while the playhead sits on the seam of the one selected clip and its other half. */
    private Button sliceToolButton;
    private Button detachAudioButton;
    private boolean sliceToolIsJoin;

    /** The clips that would be joined by the toolbar button right now, or null (then the button splits). */
    private Clip[] joinPairAtPlayhead() {
        if (selectedClip == null || selectedClips.size() != 1 || videoSettings == null) return null;
        return ClipCombiner.pairAtSeam(timeline, selectedClip, currentTime, videoSettings.frameRate);
    }

    /** "Detach audio from video": one video clip with sound selected. */
    private void handleDetachAudio() {
        Clip c = selectedClip;
        if (selectedClips.size() != 1 || !com.vanvatcorporation.doubleclips.history.DetachAudioCommand.canDetach(c)) return;
        historyManager.execute(new com.vanvatcorporation.doubleclips.history.DetachAudioCommand(timeline, c, () -> {
            refreshTimelineUI();
            saveProject();
        }));
    }

    private void refreshSliceTool() {
        if (detachAudioButton != null) {
            detachAudioButton.setDisable(selectedClips.size() != 1
                    || !com.vanvatcorporation.doubleclips.history.DetachAudioCommand.canDetach(selectedClip));
        }
        if (sliceToolButton == null) return;
        boolean join = joinPairAtPlayhead() != null;
        if (join == sliceToolIsJoin) return;
        sliceToolIsJoin = join;
        sliceToolButton.setGraphic(new FontIcon(join ? MaterialDesignM.MERGE : MaterialDesignS.SCISSORS_CUTTING));
        sliceToolButton.setTooltip(new Tooltip(I18n.t(join ? "Join the two clips at the playhead" : "Split at the playhead")));
    }

    private void handleSplitOrJoin() {
        Clip[] pair = joinPairAtPlayhead();
        if (pair != null) joinClips(pair[0], pair[1]);
        else handleSplit();
    }

    /** Right-click "Join clips": exactly two selected clips. */
    private void handleJoinSelection() {
        if (selectedClips.size() != 2) return;
        List<Clip> two = new ArrayList<>(selectedClips);
        joinClips(two.get(0), two.get(1));
    }

    private void joinClips(Clip a, Clip b) {
        Clip[] ordered = ClipCombiner.inTimelineOrder(a, b);
        final Clip left = ordered[0], right = ordered[1];
        final int fps = videoSettings.frameRate;
        ClipCombiner.Plan plan = ClipCombiner.plan(left, right, fps);
        if (!plan.ok()) {
            Alert alert = new Alert(Alert.AlertType.INFORMATION, I18n.t(joinRefusalText(plan.refusal)), ButtonType.OK);
            alert.initOwner(this);
            alert.setHeaderText(I18n.t("These clips can't be joined"));
            alert.showAndWait();
            return;
        }
        ClipCombiner.Policy policy = ClipCombiner.Policy.SAME;
        if (!plan.differences.isEmpty()) {
            policy = askJoinPolicy(left, right, plan, fps);
            if (policy == null) return;
        }
        Clip merged = ClipCombiner.combine(left, right, policy, fps);
        historyManager.execute(new CombineClipsCommand(timeline, left, right, merged, () -> {
            refreshTimelineUI();
            saveProject();
        }));
        selectSingleClip(merged);
    }

    private static String joinRefusalText(ClipCombiner.Refusal r) {
        switch (r) {
            case TRACK: return "The two clips are on different tracks.";
            case TYPE: return "The two clips are not the same kind of clip.";
            case SOURCE: return "The two clips come from different files.";
            case REVERSE: return "One clip is reversed and the other is not.";
            case SOURCE_GAP: return "Some footage between the two clips was cut out, and joining them would bring it back.";
            case TIME_GAP: return "The two clips don't touch on the timeline.";
            case TRANSITION: return "There is a transition between the two clips. Remove it to join them.";
            default: return "Only video, audio and image clips can be joined.";
        }
    }

    /** One question for all the differences. null = cancelled. */
    private ClipCombiner.Policy askJoinPolicy(Clip left, Clip right, ClipCombiner.Plan plan, int fps) {
        StringBuilder text = new StringBuilder(I18n.t("These differ where the two clips meet:")).append("\n");
        for (ClipCombiner.Difference d : plan.differences) text.append("\n  \u2022 ").append(I18n.t(d.label));
        text.append("\n\n").append(I18n.t("Which look should the joined clip have?"));

        ButtonType first = new ButtonType(I18n.t("Use the first clip"), ButtonBar.ButtonData.OTHER);
        ButtonType second = new ButtonType(I18n.t("Use the second clip"), ButtonBar.ButtonData.OTHER);
        ButtonType hold = new ButtonType(I18n.t("Hold at the cut"), ButtonBar.ButtonData.OTHER);
        ButtonType cancel = new ButtonType(I18n.t("Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, text.toString(), first, second, hold, cancel);
        alert.initOwner(this);
        alert.setTitle(I18n.t("Join clips"));
        alert.setHeaderText(I18n.t("The two clips look different"));

        // A look that changes the speed changes the length too: it must not run into the next clip.
        boolean firstFits = ClipCombiner.fits(timeline, left, right, ClipCombiner.combine(left, right, ClipCombiner.Policy.FIRST, fps), fps);
        boolean secondFits = ClipCombiner.fits(timeline, left, right, ClipCombiner.combine(left, right, ClipCombiner.Policy.SECOND, fps), fps);
        disableChoice(alert, first, !firstFits, "The joined clip would run into the next clip.");
        disableChoice(alert, second, !secondFits, "The joined clip would run into the next clip.");
        disableChoice(alert, hold, !plan.canHold, "Only things that can be keyframed (position, scale, opacity, volume, speed...) can be held.");

        ButtonType answer = alert.showAndWait().orElse(cancel);
        if (answer == first) return ClipCombiner.Policy.FIRST;
        if (answer == second) return ClipCombiner.Policy.SECOND;
        if (answer == hold) return ClipCombiner.Policy.HOLD;
        return null;
    }

    private void disableChoice(Alert alert, ButtonType type, boolean disabled, String why) {
        if (!disabled) return;
        javafx.scene.Node node = alert.getDialogPane().lookupButton(type);
        if (node == null) return;
        node.setDisable(true);
        Tooltip.install(node, new Tooltip(I18n.t(why)));
    }

    private void handleSplit() {
        // The selected track only, else every track. A clip is split only when the playhead is strictly inside it: a cut on
        // its very start or end would leave a part with no length.
        List<Track> tracks = selectedTrack != null ? List.of(selectedTrack) : timeline.tracks;
        List<Command> splits = new ArrayList<>();
        for (Track t : tracks) {
            for (Clip c : new ArrayList<>(t.clips)) {
                if (SplitClipCommand.canSplit(c, currentTime)) {
                    splits.add(new SplitClipCommand(timeline, c, currentTime, videoSettings.frameRate, null));
                }
            }
        }
        if (splits.isEmpty()) return;
        // Clips that exist before the cut: the new ones are the right-hand halves.
        final java.util.Set<Clip> clipsBeforeSplit = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        clipsBeforeSplit.addAll(timeline.getAllClips());
        // One undo step for the whole cut, however many clips it went through.
        historyManager.execute(new CompositeCommand(splits.size() == 1 ? splits.get(0).getName() : "Split " + splits.size() + " clips",
                splits, () -> {
                    refreshTimelineUI();
                    updatePropertiesPane();   // the selected clip is shorter now
                    saveProject();
                }));
        // Several clips of one group cut at once: their right halves form a group of their own (a lone one stays in the group).
        // The halves are the same objects on undo / redo, so this needs doing only once.
        List<Clip> rightHalves = new ArrayList<>();
        for (Clip rc : timeline.getAllClips()) if (!clipsBeforeSplit.contains(rc)) rightHalves.add(rc);
        ClipGrouping.separateRightHalves(rightHalves, gc -> gc.groupId, (gc, gid) -> gc.groupId = gid);
        refreshTimelineUI();
        saveProject();
    }

    @Override public void notice(String text) { showToast(text); }

    @Override public void mediaFilesChanged() { if (showsFiles()) loadMediaGrid(mediaGrid); }

    @Override
    public void executePropertyChange(String name, Runnable redo, Runnable undo) {
        if (stepParts != null) {
            stepParts.add(new StepPart(name, redo, undo));
            return;
        }
        // the knots show whether a cut has a transition: they follow every change, its undo and its redo
        historyManager.execute(new PropertyChangeCommand(name, () -> { redo.run(); refreshTransitionCubeVisuals(); },
                () -> { undo.run(); refreshTransitionCubeVisuals(); }));
    }

    private boolean panePending;

    @Override
    public void updatePropertiesPaneSoon() {
        if (panePending) return;
        panePending = true;
        Platform.runLater(() -> {
            panePending = false;
            updatePropertiesPane();
        });
    }

    private record StepPart(String name, Runnable redo, Runnable undo) {}
    /** The edits being gathered into one undo step, or null. */
    private java.util.List<StepPart> stepParts;
    /** While the parts of one step run, the timeline and the panel wait: they are redrawn once, after the last part. */
    private boolean holdRefresh, heldTimeline, heldPane;

    @Override
    public void asOneStep(Runnable edits) {
        if (stepParts != null) { edits.run(); return; }
        final java.util.List<StepPart> parts = stepParts = new java.util.ArrayList<>();
        try {
            edits.run();
        } finally {
            stepParts = null;
        }
        if (parts.isEmpty()) return;
        executePropertyChange(parts.get(0).name(), () -> refreshOnce(() -> parts.forEach(p -> p.redo().run())), () -> refreshOnce(() -> {
            for (int i = parts.size() - 1; i >= 0; i--) parts.get(i).undo().run();
        }));
    }

    private void refreshOnce(Runnable work) {
        holdRefresh = true;
        heldTimeline = heldPane = false;
        try {
            work.run();
        } finally {
            holdRefresh = false;
            if (heldTimeline) refreshTimelineUI();
            if (heldPane) updatePropertiesPane();
        }
    }

    /** Length of anything without a length of its own (text, effect, image...), from the preferences. */
    private static float defaultClipDuration() {
        return com.vanvatcorporation.doubleclips.data.AppSettings.getInstance().getDefaultClipDuration();
    }
    /** Trigger markers above the ruler (Advanced editing, experimental); made with the timeline area. */
    private TriggerStrip triggerStrip;

    private void placeTriggers() {
        if (triggerStrip != null && tracksScrollPane != null) triggerStrip.place(currentScrollPx(), pixelsPerSecond);
    }

    /** Puts a trigger marker at the playhead, or takes the one there away. One undo step. */
    private void toggleTriggerMarker() {
        var old = timeline.triggers;
        var now = com.vanvatcorporation.doubleclips.Triggers.toggled(old, snapToFrame(currentTime), rulerFps());
        java.util.function.Consumer<java.util.List<com.vanvatcorporation.doubleclips.Triggers.Marker>> set = v -> {
            timeline.triggers = v;
            refreshTimelineUI();
            saveProject();
        };
        historyManager.execute(new PropertyChangeCommand(I18n.t("Trigger marker"), () -> set.accept(now), () -> set.accept(old)));
    }

    /** Advanced editing (experimental): a Script clip, a timeline clip that holds a render script. */
    private void handleAddScript() {
        Clip scriptClip = new Clip("Script", currentTime, defaultClipDuration(), 0, ClipType.SCRIPT, false, 0, 0);
        scriptClip.scriptSource = "# Runs every frame while the playhead is on this clip.\n"
                + "# Example: fade in the clip on track 0 over this script clip's length.\n"
                + "c = timeline.track(0).clipAt(timeline.time)\n"
                + "if c:\n"
                + "    c.opacity = progress\n";
        historyManager.execute(new AddClipCommand(timeline, scriptClip, 0, () -> {
            refreshTimelineUI();
            saveProject();
        }));
    }

    /** Insert > 3D scene: a new scene with one box, as large as the canvas. Its editor opens at once. */
    private void handleAddScene() {
        Clip c = new Clip(I18n.t("3D scene"), currentTime, defaultClipDuration(), 0, ClipType.SCENE_3D, false, videoSettings.videoWidth, videoSettings.videoHeight);
        c.sceneConfig = com.vanvatcorporation.doubleclips.scene3d.Scene3d.fresh().toJson();
        historyManager.execute(new AddClipCommand(timeline, c, 0, () -> {
            refreshTimelineUI();
            saveProject();
        }));
        Scene3dWindow.open(this, c);
    }

    private void handleAddText() {
        Clip textClip = new Clip("Text", currentTime, defaultClipDuration(), 0, ClipType.TEXT, false, 1280, 720);
        textClip.textContent = "New Text";
        textClip.fontSize = 48;
        textClip.textStyle = com.vanvatcorporation.doubleclips.TextPresets.defaultStyle(); // iOS format; the Classic look: white, centred
        
        historyManager.execute(new AddClipCommand(timeline, textClip, 0, () -> {
            refreshTimelineUI();
            saveProject();
        }));
    }

    private void reloadLeftPanelContent(String tabName) {
        if (mediaGrid == null) return;   // the first tab is selected while the panel is still being built; it loads once the grid exists
        if (searchRow != null) showLeftTools(tabName);   // first: closing the search draws the tab, which is then drawn anew
        if (effectAnimator != null) { // the Effects tab's looping previews belong to that tab only
            effectAnimator.stop();
            effectAnimator = null;
        }
        mediaGrid.getChildren().clear();
        usageBadges.clear();
        if (mediaToolbar != null) {
            boolean media = "Media".equals(tabName);
            mediaToolbar.setVisible(media);
            mediaToolbar.setManaged(media);
        }
        stylesShown = styleCount();
        if (mediaCrumbs != null && !"Media".equals(tabName)) { mediaCrumbs.setVisible(false); mediaCrumbs.setManaged(false); }
        switch (tabName) {
            case "Media":
                if (leftQuery().isEmpty()) loadMediaGrid(mediaGrid);
                else renderMediaGrid();   // while typing: what was read already
                break;
            case "Audio":
            case "Stickers":
                renderFiles();           // what was read already is there at once
                if (leftQuery().isEmpty()) loadMediaGrid(mediaGrid);
                break;
            case "Presets":
                clipPresets.fill(mediaGrid, leftQuery());
                break;
            case "Text":
                loadTextPresets();
                break;
            case "Effects":
                loadEffectSamples();
                break;
            case "Transitions":
                loadTransitionTiles();
                break;
            case "Captions":
                loadCaptionsTab();
                break;
            case "Translate":
                loadTranslateTab();
                break;
        }
        if (mediaGrid.getChildren().isEmpty() && !leftQuery().isEmpty()) {
            Label nothing = new Label(I18n.t("Nothing found"));
            nothing.setStyle("-fx-text-fill: -color-fg-muted;");
            mediaGrid.getChildren().add(nothing);
        }
    }

    // ---- Presets ------------------------------------------------------------------------------------------------

    private final ClipPresetsPanel clipPresets = new ClipPresetsPanel(new ClipPresetsPanel.Host() {
        @Override public javafx.stage.Window window() { return EditorWindow.this; }
        @Override public String projectPath() { return project.getProjectPath(); }
        @Override public VideoSettings settings() { return videoSettings; }
        @Override public void paste(List<Clip> clips, ClipPresetsPanel.Drop at) {
            for (Clip c : clips) if (c.keyframes != null) c.keyframes.reassignKeyframes(videoSettings.frameRate);   // saved at another frame rate
            if (at == null) pasteClips(clips);
            else pasteClips(clips, ClipGroupMath.planPaste((float) clips.stream().mapToDouble(c -> c.startTime).min().orElse(0),
                    Math.max(0, clips.stream().mapToInt(c -> c.trackIndex).min().orElse(0)), at.time, at.track));
        }
        @Override public void draggable(javafx.scene.Node tile, java.util.function.Supplier<Clip> shown, Runnable onClick, java.util.function.Consumer<ClipPresetsPanel.Drop> onDrop) {
            attachNewClipDrag(tile, shown, true, onClick, (time, track) -> onDrop.accept(new ClipPresetsPanel.Drop(time, track)));
        }
        @Override public void filesAdded() {
            previewMedia.sync(AppSettings.getInstance().isPreviewUseProxy());
            if (!"Presets".equals(leftTab)) reloadLeftPanelContent(leftTab);      // the Media tab reads its files when it opens
        }
        @Override public void toast(String text) { showToast(text); }
        @Override public void presetsChanged() { if ("Presets".equals(leftTab)) reloadLeftPanelContent(leftTab); }
    });

    // ---- Captions (speech-to-text) ------------------------------------------------------------------------------

    /** Built once and kept: switching tabs must not drop a run that is in progress. */
    private CaptionsPanel captionsPanel;

    private void loadCaptionsTab() {
        if (captionsPanel == null) captionsPanel = new CaptionsPanel(captionHost());
        captionsPanel.prefWidthProperty().bind(libraryWidth);
        mediaGrid.getChildren().add(captionsPanel);
    }

    private CaptionsPanel.Host captionHost() {
        return new CaptionsPanel.Host() {
            @Override public Timeline timeline() { return timeline; }
            @Override public VideoSettings videoSettings() { return videoSettings; }
            @Override public ProjectData project() { return project; }
            @Override public List<Clip> selectedClips() { return orderedSelection(); }
            @Override public Clip primaryClip() { return selectedClip; }
            @Override public javafx.stage.Window window() { return EditorWindow.this; }
            @Override public com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews tilePreviews() { return tilePreviews; }
            @Override public void placeCaptions(List<Clip> clips, boolean replaceOld) { placeCaptionClips(clips, replaceOld); }
        };
    }

    /**
     * Puts the generated captions on ONE new track (or, replacing the previous captions, on the track they were on), as a single
     * undo step, and selects them. They already share one group id, so the whole transcript moves as one.
     */
    private void placeCaptionClips(List<Clip> clips, boolean replaceOld) {
        if (clips.isEmpty()) return;
        List<Command> steps = new ArrayList<>();
        int track = timeline.tracks.size();   // a new track on top
        if (replaceOld) {
            List<Clip> old = new ArrayList<>();
            for (Clip c : timeline.getAllClips()) {
                if (c.groupId != null && c.groupId.startsWith(CaptionsPanel.GROUP_PREFIX)) old.add(c);
            }
            if (!old.isEmpty()) {
                int first = old.get(0).trackIndex;
                boolean oneTrack = true;
                for (Clip c : old) if (c.trackIndex != first) oneTrack = false;
                if (oneTrack) track = first;
                steps.add(new DeleteClipsCommand(timeline, old, () -> { }));
            }
        }
        List<AddClipsCommand.Entry> entries = new ArrayList<>();
        for (Clip c : clips) entries.add(new AddClipsCommand.Entry(c, track));
        steps.add(new AddClipsCommand(timeline, entries, () -> { }));
        historyManager.execute(new CompositeCommand("Generate captions", steps, () -> {
            refreshTimelineUI();
            saveProject();
        }));
        selectClips(clips);
    }

    // ---- Translate (text clips) ---------------------------------------------------------------------------------

    /** Built once and kept, like the Captions panel: a translation in progress survives a change of tab. */
    private TranslatePanel translatePanel;

    private void loadTranslateTab() {
        if (translatePanel == null) translatePanel = new TranslatePanel(translateHost());
        translatePanel.prefWidthProperty().bind(libraryWidth);
        mediaGrid.getChildren().add(translatePanel);
    }

    private TranslatePanel.Host translateHost() {
        return new TranslatePanel.Host() {
            @Override public Timeline timeline() { return timeline; }
            @Override public List<Clip> selectedClips() { return orderedSelection(); }
            @Override public javafx.stage.Window window() { return EditorWindow.this; }
            @Override public void replaceTexts(java.util.Map<Clip, String> newText) { applyTranslatedTexts(newText); }
            @Override public void addTranslatedCopies(java.util.Map<Clip, Clip> copies) { placeTranslatedCopies(copies); }
        };
    }

    /** Replaces the text of the clips in one undo step. */
    private void applyTranslatedTexts(java.util.Map<Clip, String> newText) {
        final java.util.Map<Clip, String> before = new java.util.LinkedHashMap<>();
        for (Clip c : newText.keySet()) before.put(c, c.textContent);
        final java.util.Map<Clip, String> after = new java.util.LinkedHashMap<>(newText);
        Runnable redo = () -> { for (java.util.Map.Entry<Clip, String> e : after.entrySet()) e.getKey().textContent = e.getValue(); refreshTimelineUI(); saveProject(); };
        Runnable undo = () -> { for (java.util.Map.Entry<Clip, String> e : before.entrySet()) e.getKey().textContent = e.getValue(); refreshTimelineUI(); saveProject(); };
        historyManager.execute(new PropertyChangeCommand("Translate text", redo, undo));
    }

    /** Adds each translated twin on one new track above everything, at the time of its original, as one undo step. */
    private void placeTranslatedCopies(java.util.Map<Clip, Clip> copies) {
        if (copies.isEmpty()) return;
        int track = timeline.tracks.size();
        List<Clip> twins = new ArrayList<>(copies.values());
        List<AddClipsCommand.Entry> entries = new ArrayList<>();
        for (Clip c : twins) entries.add(new AddClipsCommand.Entry(c, track));
        List<Command> steps = new ArrayList<>();
        steps.add(new AddClipsCommand(timeline, entries, () -> { }));
        historyManager.execute(new CompositeCommand("Translate text", steps, () -> {
            refreshTimelineUI();
            saveProject();
        }));
        selectClips(twins);
    }

    private void loadTextPresets() {
        String[] presets = {"Default Text", "Small Text", "Big Text"};
        float[] sizes = {48, 24, 96};
        
        for (int i = 0; i < presets.length; i++) {
            if (!com.vanvatcorporation.doubleclips.StyleSearch.matches(leftQuery(), presets[i], I18n.t(presets[i]))) continue;
            String words = I18n.t(presets[i]);
            Clip textClip = new Clip(words, 0, defaultClipDuration(), 0, ClipType.TEXT, false, 1280, 720);
            textClip.textContent = words;
            textClip.fontSize = sizes[i];
            textClip.textStyle = com.vanvatcorporation.doubleclips.TextPresets.defaultStyle();
            addClipToMediaGrid(mediaGrid, textClip);
        }
    }

    /**
     * The Transitions tab: the picker's grid of tiles (every style playing between two pictures), shown in the pane. A tile is dragged
     * onto the knot between two clips to give that transition the style; a drop on the track, a clip or anywhere else does nothing.
     */
    private void loadTransitionTiles() {
        effectAnimator = new com.vanvatcorporation.doubleclips.ui.components.TilePreviewAnimator(12); // this tab's looping previews
        final java.util.List<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry> entries =
                com.vanvatcorporation.doubleclips.ui.components.TransitionTiles.entries(null);
        java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section> sections =
                com.vanvatcorporation.doubleclips.ui.components.TransitionTiles.sections(entries,
                        com.vanvatcorporation.doubleclips.ui.components.TransitionTiles::plainTitle, tilePreviews);

        if (!leftQuery().isEmpty()) {
            java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section> matching = new ArrayList<>();
            for (com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section s : sections) {
                java.util.List<com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile> tiles = new ArrayList<>(s.tiles);
                tiles.removeIf(t -> !com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.found(t, leftQuery()));
                if (!tiles.isEmpty()) matching.add(new com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Section(s.title, tiles));
            }
            sections = matching;
            if (sections.isEmpty()) return;
        }

        Label hint = new Label(com.vanvatcorporation.doubleclips.i18n.I18n.t("Drag a transition onto the knot between two clips."));
        hint.setWrapText(true);
        hint.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 11px;");

        VBox grid = com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.buildContent(sections, null, null, effectAnimator, null,
                (tile, node) -> attachTransitionDrag(tile, node, entries));
        VBox pane = new VBox(8, hint, grid);
        pane.prefWidthProperty().bind(javafx.beans.binding.Bindings.max(140.0, libraryWidth));
        pane.setMaxWidth(Region.USE_PREF_SIZE);
        mediaGrid.getChildren().add(pane);
    }

    /** The picture that follows the cursor while a transition tile is dragged (null when none is). */
    private javafx.stage.Popup transitionGhost;

    /** Makes a tile of the Transitions tab draggable onto a transition knot (the same press-drag-release the media tiles use). */
    private void attachTransitionDrag(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile, javafx.scene.Node node,
                                      java.util.List<com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry> entries) {
        node.setOnMouseDragged(e -> {
            if (transitionGhost == null) {
                transitionGhost = buildTransitionGhost(tile);
                transitionGhost.show(this, e.getScreenX() + 14, e.getScreenY() + 14);
            } else {
                transitionGhost.setX(e.getScreenX() + 14);
                transitionGhost.setY(e.getScreenY() + 14);
            }
            Clip over = transitionClipAt(e.getSceneX(), e.getSceneY());
            highlightTransitionDropTarget(over);
            if (!transitionGhost.getContent().isEmpty()) transitionGhost.getContent().get(0).setOpacity(over != null ? 1.0 : 0.55);
            e.consume();
        });
        node.setOnMouseReleased(e -> {
            boolean dragged = transitionGhost != null;
            if (dragged) {
                transitionGhost.hide();
                transitionGhost = null;
            }
            highlightTransitionDropTarget(null);
            if (dragged) {
                Clip target = transitionClipAt(e.getSceneX(), e.getSceneY());
                int index = com.vanvatcorporation.doubleclips.TransitionStyleCatalog.indexOf(entries, tile.id);
                if (target != null && index >= 0) applyTransitionStyle(target, entries.get(index));
                // anywhere else the drop is discarded
            }
            e.consume();
        });
    }

    private javafx.stage.Popup buildTransitionGhost(com.vanvatcorporation.doubleclips.ui.components.TileGridDialog.Tile tile) {
        ImageView picture = new ImageView(tile.thumbnail != null ? tile.thumbnail.get() : null);
        picture.setFitWidth(96);
        picture.setPreserveRatio(true);
        Label name = new Label(tile.title == null ? "" : tile.title);
        name.setStyle("-fx-text-fill: white; -fx-font-size: 11px;");
        VBox box = new VBox(2, picture, name);
        box.setPadding(new Insets(4));
        box.setStyle("-fx-background-color: #262626; -fx-background-radius: 6;");
        box.setMouseTransparent(true);
        box.setOpacity(0.55); // dim until it is over a knot
        javafx.stage.Popup popup = new javafx.stage.Popup();
        popup.setAutoFix(false);
        popup.setAutoHide(false);
        popup.getContent().add(box);
        return popup;
    }

    /** The clip whose end knot is under the point (scene coordinates), or null: a knot is the only place a transition can be dropped. */
    private Clip transitionClipAt(double sceneX, double sceneY) {
        javafx.geometry.Point2D inScroll = tracksScrollPane.sceneToLocal(sceneX, sceneY);
        if (inScroll == null || !tracksScrollPane.contains(inScroll)) return null; // a knot scrolled out of view can't be reached
        Clip best = null;
        double bestDistance = Double.MAX_VALUE;
        for (java.util.Map.Entry<Clip, TransitionKnot> entry : transitionCubes.entrySet()) {
            TransitionKnot cube = entry.getValue();
            if (cube.getParent() != tracksPane || !cube.isVisible()) continue;
            javafx.geometry.Bounds b = cube.localToScene(cube.getBoundsInLocal());
            double distance = Math.hypot(sceneX - (b.getMinX() + b.getMaxX()) / 2.0, sceneY - (b.getMinY() + b.getMaxY()) / 2.0);
            double reach = Math.max(b.getWidth(), b.getHeight()) / 2.0 + 8.0; // a little forgiving: the knot is small
            if (distance <= reach && distance < bestDistance) {
                best = entry.getKey();
                bestDistance = distance;
            }
        }
        return best;
    }

    /** Lights up the knot a dragged tile would land on (null = none). */
    private void highlightTransitionDropTarget(Clip clip) {
        refreshTransitionCubeVisuals();
        if (clip == null) return;
        TransitionKnot cube = transitionCubes.get(clip);
        if (cube != null) styleTransitionCube(cube, clip, true, true);
    }

    /** Gives the transition after {@code clipA} the dropped style, as one undoable step, and shows it in the properties panel. */
    private void applyTransitionStyle(Clip clipA, com.vanvatcorporation.doubleclips.TransitionStyleCatalog.Entry chosen) {
        final TransitionClip tc = clipA.endTransition;
        if (tc == null || getTransitionNextClip(clipA) == null) return;
        if (tc.effect != null && chosen.id.equals(tc.effect.style)) {
            selectTransition(clipA); // already that style
            return;
        }
        final com.vanvatcorporation.doubleclips.TransitionStyleApply.Before before = com.vanvatcorporation.doubleclips.TransitionStyleApply.capture(tc);
        final String title = com.vanvatcorporation.doubleclips.ui.components.TransitionTiles.plainTitle(chosen);
        executePropertyChange("Transition " + title, () -> {
            com.vanvatcorporation.doubleclips.TransitionStyleApply.apply(tc, chosen);
            saveProject();
            selectTransition(clipA);
        }, () -> {
            com.vanvatcorporation.doubleclips.TransitionStyleApply.restore(tc, before);
            saveProject();
            updatePropertiesPane();
        });
    }

    /** Every effect as a tile with a looping preview of the real effect; drag one onto the timeline for an effect clip. */
    private void loadEffectSamples() {
        effectAnimator = new com.vanvatcorporation.doubleclips.ui.components.TilePreviewAnimator(12);
        for (com.vanvatcorporation.doubleclips.EffectCatalog.Style style : com.vanvatcorporation.doubleclips.EffectCatalog.styles()) {
            if (!com.vanvatcorporation.doubleclips.StyleSearch.matches(leftQuery(), style.title, I18n.t(style.title), style.author, style.key)) continue;
            Clip effectClip = new Clip(style.title, 0, defaultClipDuration(), 0, ClipType.EFFECT, false, 1280, 720);
            effectClip.effect = new EffectTemplate(style.key, defaultClipDuration(), 0);
            addClipToMediaGrid(mediaGrid, effectClip);
            decorateEffectTile((VBox) mediaGrid.getChildren().get(mediaGrid.getChildren().size() - 1), style);
        }
    }

    /** Swaps a plain effect tile's star icon for the effect's own looping picture, and adds "@author" and engine badges. */
    private void decorateEffectTile(VBox box, com.vanvatcorporation.doubleclips.EffectCatalog.Style style) {
        final int side = 72;
        // The picture is made by the preview worker's real renderer: a neutral square until its frames are ready.
        ImageView picture = new ImageView(tilePreviews.effectStill(style.key, 1f));
        picture.setFitWidth(side);
        picture.setFitHeight(side);
        picture.setPreserveRatio(true);
        picture.setMouseTransparent(true); // the whole tile is the drag handle
        if (effectAnimator != null) {
            effectAnimator.add(picture, () -> tilePreviews.effectLoop(style.key, 1f));
        }
        box.getChildren().set(0, picture);

        Label author = new Label(style.author);
        author.setStyle("-fx-text-fill: #999; -fx-font-size: 9px;");
        HBox badges = new HBox(3);
        badges.setAlignment(Pos.CENTER);
        for (String engine : style.engines()) {
            boolean gl = com.vanvatcorporation.doubleclips.EffectCatalog.ENGINE_OPENGL.equals(engine);
            Label pill = new Label(gl ? "OpenGL" : "FFmpeg");
            pill.setStyle("-fx-background-color: " + (gl ? "#2E9B5B" : "#2E6BD8")
                    + "; -fx-text-fill: white; -fx-font-size: 8px; -fx-background-radius: 7; -fx-padding: 0 4 0 4;");
            badges.getChildren().add(pill);
        }
        box.getChildren().addAll(author, badges);
        box.setPrefWidth(84);
        box.setPrefHeight(124);
    }

    @Override
    public void refreshTrackHeaders() {
        trackHeadersContainer.getChildren().clear();
        for (Track t : timeline.tracks) {
            trackHeadersContainer.getChildren().add(buildTrackHeader("Track " + (t.timelineIndex + 1), t.timelineIndex));
        }
        shownTrackSelection = selectedTrackOnly();
        updateReorderTracksButton();
    }

    // ---- track reorder ------------------------------------------------------------------------

    private void toggleTrackReorder() {
        reorderingTracks = !reorderingTracks;
        trackDrag = null;
        refreshTrackHeaders(); // grips appear / disappear
    }

    private void updateReorderTracksButton() {
        if (reorderTracksButton == null) return;
        reorderTracksButton.setGraphic(new FontIcon(reorderingTracks
                ? org.kordamp.ikonli.materialdesign2.MaterialDesignC.CHECK
                : org.kordamp.ikonli.materialdesign2.MaterialDesignS.SWAP_VERTICAL));
        reorderTracksButton.setTooltip(new Tooltip(I18n.t(reorderingTracks
                ? "Done reordering"
                : "Reorder tracks (a lower track is drawn on top of the ones above it)")));
        reorderTracksButton.setDisable(timeline.tracks.size() < 2 && !reorderingTracks);
    }

    private void trackGripPressed(int index, javafx.scene.input.MouseEvent e) {
        if (index < 0 || index >= timeline.tracks.size()) return;
        if (isPlaying) stopPlayback();
        trackDrag = new com.vanvatcorporation.doubleclips.ui.TrackReorderDrag(index, timeline.tracks.size(), TRACK_HEIGHT + TRACK_SPACING);
        trackDragStartSceneY = e.getSceneY();
        javafx.scene.Node grabbed = trackHeadersContainer.getChildren().get(index);
        grabbed.setViewOrder(-1); // above the rows it slides over
        e.consume();
    }

    private void trackGripDragged(javafx.scene.input.MouseEvent e) {
        if (trackDrag == null) return;
        trackDrag.setTranslation(e.getSceneY() - trackDragStartSceneY);
        applyTrackDragOffsets();
        e.consume();
    }

    private void trackGripReleased(javafx.scene.input.MouseEvent e) {
        if (trackDrag == null) return;
        int from = trackDrag.startIndex;
        int to = trackDrag.targetIndex();
        trackDrag = null;
        clearTrackDragOffsets();
        e.consume();
        if (from == to) return;
        // The tracks are only reordered now, in one undoable step.
        historyManager.execute(new com.vanvatcorporation.doubleclips.history.MoveTrackCommand(timeline, from, to, () -> {
            refreshTrackHeaders();
            refreshTimelineUI();
            saveProject();
        }));
    }

    /** Slides each track's header and its clips by the drag's offset for that row. */
    private void applyTrackDragOffsets() {
        for (int i = 0; i < timeline.tracks.size(); i++) {
            double offset = trackDrag.offsetOfRow(i);
            if (i < trackHeadersContainer.getChildren().size()) trackHeadersContainer.getChildren().get(i).setTranslateY(offset);
            for (Clip clip : timeline.tracks.get(i).clips) {
                if (clip.viewRef instanceof ClipNode cn) cn.setTranslateY(offset);
            }
        }
    }

    private void clearTrackDragOffsets() {
        for (javafx.scene.Node header : trackHeadersContainer.getChildren()) {
            header.setTranslateY(0);
            header.setViewOrder(0);
        }
        for (Track track : timeline.tracks) {
            for (Clip clip : track.clips) {
                if (clip.viewRef instanceof ClipNode cn) cn.setTranslateY(0);
            }
        }
    }

    private void handleDelete() {
        if (!selectedClips.isEmpty()) {
            // Everything selected goes in ONE undo step.
            historyManager.execute(new DeleteClipsCommand(timeline, orderedSelection(), () -> {
                refreshTimelineUI();
                saveProject();
            }));
            // refreshTimelineUI() has already dropped the deleted clips from the selection.
        } else if (selectedTrackOnly() != null) {
            trackActions.delete(selectedTrackOnly());           // one undo step; undo puts it back in place
        }
    }
    private void handleClone()
    {
        if(selectedClip != null) {
            Clip clipToClone = new Clip(selectedClip);
            clipToClone.startTime = Math.max(0f, selectedClip.getDuration() + selectedClip.getStartTime());
            clipToClone.trackIndex = selectedClip.trackIndex;
            clipToClone.groupId = null;   // a clone is a new clip, not another member of the group

            historyManager.execute(new AddClipCommand(timeline, clipToClone, selectedClip.trackIndex, () -> {
                updateCurrentClipEnd();
                refreshTimelineUI();
                saveProject();
            }));
        } else if (selectedTrackOnly() != null) {
            trackActions.duplicate(selectedTrackOnly());        // a real copy of every clip, right below the original
        }
    }

    /** Same JSON layout as the project file (only @Expose fields), so what is copied is exactly what is saved. */
    private final Gson clipboardGson = com.vanvatcorporation.doubleclips.ProjectGson.forSave();
    private final Gson clipboardLoadGson = com.vanvatcorporation.doubleclips.ProjectGson.forLoad();

    /**
     * Copies the selected clips to the system clipboard as a JSON ARRAY of clips (one element when a single
     * clip is selected), in timeline order. With no clip selected, a selected track is copied instead.
     */
    private void handleCopy() {
        Clipboard clipboard = Clipboard.getSystemClipboard();
        ClipboardContent content = new ClipboardContent();
        if (!selectedClips.isEmpty() || selectedTrackOnly() != null) cancelPendingCut(); // a new copy replaces the cut
        if (!selectedClips.isEmpty()) {
            content.putString(clipboardGson.toJson(orderedSelection().toArray(new Clip[0])));
            clipboard.setContent(content);
        } else if (selectedTrackOnly() != null) {
            content.putString(clipboardGson.toJson(selectedTrackOnly()));   // same layout as the project file
            clipboard.setContent(content);
        }
    }

    /**
     * Pastes from the clipboard. Understood formats: a JSON array of clips (what Copy writes), a single clip
     * object (older copies) and a track object. Anything else (plain text ...) is ignored.
     */
    private void handlePaste() {
        Clipboard clipboard = Clipboard.getSystemClipboard();
        if (!clipboard.hasString()) return;
        String pasteText = clipboard.getString();

        if (!pendingCut.isEmpty()) {
            if (pasteText.equals(pendingCutPayload) && cutSourcesStillInTimeline()) {
                pasteCut();   // moves the cut clips: "paste into the track and delete the old one"
                return;
            }
            cancelPendingCut(); // the clipboard moved on, or the cut clips are gone: treat this as a normal paste
        }

        JsonElement root;
        try {
            root = new JsonParser().parse(pasteText);
        } catch (RuntimeException e) {
            return; // not JSON
        }

        if (root.isJsonObject() && root.getAsJsonObject().has("clips") && !root.getAsJsonObject().has("type")) {
            pasteTrack(pasteText);
            return;
        }

        List<Clip> pasted = new ArrayList<>();
        try {
            if (root.isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray()) {
                    Clip c = parseClipFromJson(el);
                    if (c != null) pasted.add(c);
                }
            } else {
                Clip c = parseClipFromJson(root);
                if (c != null) pasted.add(c);
            }
        } catch (RuntimeException e) {
            e.printStackTrace();
            return;
        }
        if (!pasted.isEmpty()) pasteClips(pasted);
    }

    /** One clip from clipboard JSON, or null when the element does not look like a clip. */
    private Clip parseClipFromJson(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject obj = el.getAsJsonObject();
        if (!obj.has("clipName") && !obj.has("type")) return null;
        Clip c = clipboardLoadGson.fromJson(obj, Clip.class);
        if (c == null) return null;
        c.filterNullAfterLoad();
        return c;
    }

    /**
     * Pastes a group so it keeps its internal layout (the same gaps in time, the same track spacing):
     *  - time: the earliest pasted clip starts at the playhead; if the playhead sits exactly on the start of
     *    the current selection, the group goes right after the selection instead so it doesn't land on top of it;
     *  - tracks: the topmost pasted clip goes on the topmost selected track, or on its original track when
     *    nothing is selected. Tracks that don't exist yet are created.
     * The pasted clips become the selection. One undo step.
     */
    private void pasteClips(List<Clip> pasted) {
        pasteClips(pasted, computePastePlan(pasted, null));
    }

    private void pasteClips(List<Clip> pasted, ClipGroupMath.PastePlan plan) {
        // The copies form their own groups: they never join the groups of the originals.
        ClipGrouping.remapForCopy(pasted, gc -> gc.groupId, (gc, gid) -> gc.groupId = gid);
        List<AddClipsCommand.Entry> entries = new ArrayList<>();
        for (Clip c : pasted) {
            int newTrack = Math.max(0, c.trackIndex + plan.trackShift);
            float newStart = Math.max(0f, c.startTime + plan.timeShift);
            float shift = newStart - c.startTime;
            if (c.endTransition != null) { // keep its settings, move it along with the clip
                c.endTransition.trackIndex = newTrack;
                c.endTransition.startTime += shift;
                if (c.endTransition.effect != null) c.endTransition.effect.startTime += shift;
            }
            c.startTime = newStart;
            c.trackIndex = newTrack;
            entries.add(new AddClipsCommand.Entry(c, newTrack));
        }

        historyManager.execute(new AddClipsCommand(timeline, entries, () -> {
            updateCurrentClipEnd();
            refreshTrackHeaders();   // the paste may have created tracks
            refreshTimelineUI();
            saveProject();
        }));
        selectClips(pasted);
    }

    /**
     * Where a pasted (or cut-and-pasted) group lands: its earliest clip at the playhead, its topmost clip on the topmost
     * selected track (or on its own track when nothing is selected). If the playhead sits exactly on the start of the
     * selection, the group goes right after the selection instead of on top of it.
     *
     * @param ignoreInSelection clips that must not count as "the selection" (the cut clips themselves, which are about to move)
     */
    private ClipGroupMath.PastePlan computePastePlan(List<Clip> group, java.util.Set<Clip> ignoreInSelection) {
        float groupMinStart = Float.MAX_VALUE;
        int groupMinTrack = Integer.MAX_VALUE;
        for (Clip c : group) {
            groupMinStart = Math.min(groupMinStart, c.startTime);
            groupMinTrack = Math.min(groupMinTrack, c.trackIndex);
        }
        groupMinTrack = Math.max(0, groupMinTrack);

        float anchorStart = Math.max(0f, currentTime);
        int baseTrack = groupMinTrack;

        float selMinStart = Float.MAX_VALUE, selMaxEnd = 0f;
        int selMinTrack = Integer.MAX_VALUE;
        boolean haveSelection = false;
        for (Clip c : selectedClips) {
            if (ignoreInSelection != null && ignoreInSelection.contains(c)) continue;
            haveSelection = true;
            selMinStart = Math.min(selMinStart, c.startTime);
            selMaxEnd = Math.max(selMaxEnd, c.startTime + c.duration);
            selMinTrack = Math.min(selMinTrack, c.trackIndex);
        }
        if (haveSelection) {
            baseTrack = selMinTrack;
            if (Math.abs(currentTime - selMinStart) < 0.001f) anchorStart = selMaxEnd;
        } else if (selectedTrackOnly() != null) {
            baseTrack = selectedTrackOnly().timelineIndex;      // a track is selected, no clip: paste onto that track
        }
        return ClipGroupMath.planPaste(groupMinStart, groupMinTrack, anchorStart, baseTrack);
    }

    /** Ctrl/Cmd+X: copy the selected clips to the clipboard and dim them; they are only moved when pasted. */
    private void handleCut() {
        if (selectedClips.isEmpty()) return;
        List<Clip> ordered = orderedSelection();
        String json = clipboardGson.toJson(ordered.toArray(new Clip[0]));

        ClipboardContent content = new ClipboardContent();
        content.putString(json);
        Clipboard.getSystemClipboard().setContent(content);

        pendingCut.clear();
        pendingCut.addAll(ordered);
        pendingCutPayload = json;
        refreshCutVisuals();
    }

    private void cancelPendingCut() {
        if (pendingCut.isEmpty() && pendingCutPayload == null) return;
        pendingCut.clear();
        pendingCutPayload = null;
        refreshCutVisuals();
    }

    private void refreshCutVisuals() {
        for (Track t : timeline.tracks) {
            for (Clip c : t.clips) {
                if (c.viewRef instanceof ClipNode cn) cn.setOpacity(pendingCut.contains(c) ? CUT_OPACITY : 1.0);
            }
        }
    }

    private boolean cutSourcesStillInTimeline() {
        for (Clip c : pendingCut) {
            if (c.trackIndex < 0 || c.trackIndex >= timeline.tracks.size()) return false;
            if (!timeline.tracks.get(c.trackIndex).clips.contains(c)) return false;
        }
        return true;
    }

    /**
     * Paste after a cut: the SAME clips are moved to the paste position (so they keep their identity, thumbnails
     * and settings) instead of being copied and the old ones deleted. One undo step. The cut is then used up:
     * pasting again inserts copies from the clipboard as usual.
     */
    private void pasteCut() {
        List<Clip> group = new ArrayList<>(pendingCut);
        ClipGroupMath.PastePlan plan = computePastePlan(group, pendingCut);

        List<MoveClipsCommand.Entry> moves = new ArrayList<>();
        for (Clip c : group) {
            moves.add(new MoveClipsCommand.Entry(c,
                    c.startTime, Math.max(0f, c.startTime + plan.timeShift),
                    c.trackIndex, Math.max(0, c.trackIndex + plan.trackShift)));
        }

        boolean nothingChanges = true;
        for (MoveClipsCommand.Entry m : moves) {
            if (Math.abs(m.newStart - m.oldStart) > 1e-6f || m.newTrack != m.oldTrack) { nothingChanges = false; break; }
        }

        cancelPendingCut(); // before the refresh, so the clips come back at full opacity
        if (nothingChanges) return;

        historyManager.execute(new MoveClipsCommand(timeline, moves, () -> {
            updateCurrentClipEnd();
            refreshTrackHeaders();   // the move may have created tracks
            refreshTimelineUI();
            saveProject();
        }));
        selectClips(group);
    }

    /**
     * "Export clip...": the selected clip as a JSON file, in the project file's layout (what Android's Export clip writes, so
     * either app can import it). Several selected clips are written as a JSON array (Desktop and iOS read that; Android reads one clip).
     */
    private void exportClipsToFile() {
        List<Clip> clips = orderedSelection();
        if (clips.isEmpty()) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Export clip..."));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        chooser.setInitialFileName("export_clip_" + (clips.size() == 1 ? String.valueOf(clips.get(0).getClipName()).replaceAll("[\\\\/:*?\"<>|]", "_") : "selection") + ".json");   // Android's name
        File file = chooser.showSaveDialog(this);
        if (file == null) return;
        try (Writer writer = new java.io.OutputStreamWriter(new java.io.FileOutputStream(file), java.nio.charset.StandardCharsets.UTF_8)) {
            Gson pretty = com.vanvatcorporation.doubleclips.ProjectGson.forSavePretty();
            if (clips.size() == 1) pretty.toJson(clips.get(0), writer);
            else pretty.toJson(clips.toArray(new Clip[0]), writer);
        } catch (Exception e) {
            new Alert(Alert.AlertType.ERROR, I18n.t("The clip could not be saved.") + "\n\n" + e.getMessage()).show();
        }
    }

    /**
     * "Import clip...": a clip file goes in like a paste (its earliest clip at the playhead, on the selected track), one undo step.
     * Its clip names a file of the project it came from: a file missing here shows as missing media.
     */
    private void importClipsFromFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Import clip..."));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        File file = chooser.showOpenDialog(this);
        if (file == null) return;
        try {
            String json = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            JsonElement root = new JsonParser().parse(json);
            if (root.isJsonObject() && ClipPreset.FORMAT.equals(root.getAsJsonObject().has("format") ? root.getAsJsonObject().get("format").getAsString() : "")) {
                clipPresets.add(ClipPreset.parse(json));   // a preset file: its clips go in the same way
                return;
            }
            List<Clip> imported = new ArrayList<>();
            if (root.isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray()) {
                    Clip c = parseClipFromJson(el);
                    if (c != null) imported.add(c);
                }
            } else {
                Clip c = parseClipFromJson(root);
                if (c != null) imported.add(c);
            }
            if (imported.isEmpty()) throw new JsonSyntaxException(I18n.t("This file is not a clip."));
            pasteClips(imported);
        } catch (Exception e) {
            new Alert(Alert.AlertType.ERROR, I18n.t("The clip could not be imported.") + "\n\n" + e.getMessage()).show();
        }
    }

    /** "Export track...": the track as a JSON file, in the project file's layout (what Android's Export track writes). */
    private void exportTrackToFile(Track track) {
        if (track == null) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Export track..."));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        chooser.setInitialFileName("export_track_" + track.timelineIndex + ".json");   // Android's name
        File file = chooser.showSaveDialog(this);
        if (file == null) return;
        try (Writer writer = new java.io.OutputStreamWriter(new java.io.FileOutputStream(file), java.nio.charset.StandardCharsets.UTF_8)) {
            com.vanvatcorporation.doubleclips.ProjectGson.forSavePretty().toJson(track, writer);
        } catch (Exception e) {
            new Alert(Alert.AlertType.ERROR, I18n.t("The track could not be saved.") + "\n\n" + e.getMessage()).show();
        }
    }

    /**
     * "Import track...": a track file goes right below the selected track (or at the end), one undo step, like a paste.
     * Its clips name files of the project they came from: files missing here show as missing media.
     */
    private void importTrackFromFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("Import track..."));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("JSON Files"), "*.json"));
        File file = chooser.showOpenDialog(this);
        if (file == null) return;
        try {
            String json = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            Track check = clipboardLoadGson.fromJson(json, Track.class);
            if (check == null || check.clips == null) throw new JsonSyntaxException(I18n.t("This file is not a track."));
            pasteTrack(json);
        } catch (Exception e) {
            new Alert(Alert.AlertType.ERROR, I18n.t("The track could not be imported.") + "\n\n" + e.getMessage()).show();
        }
    }

    /** A copied track goes right below the selected track (or at the end); one undo step. */
    private void pasteTrack(String json) {
        Track pasteTrack;
        try {
            pasteTrack = clipboardLoadGson.fromJson(json, Track.class);
        } catch (JsonSyntaxException e) {
            return;
        }
        if (pasteTrack == null) return;
        for (Clip c : pasteTrack.clips) c.filterNullAfterLoad();
        ClipGrouping.remapForCopy(pasteTrack.clips, gc -> gc.groupId, (gc, gid) -> gc.groupId = gid);
        final Track after = selectedTrackOnly();
        executePropertyChange("Paste Track", () -> {
            int at = after == null ? timeline.tracks.size() : timeline.tracks.indexOf(after) + 1;
            if (at <= 0) at = timeline.tracks.size();
            timeline.tracks.add(Math.min(at, timeline.tracks.size()), pasteTrack);
            timeline.reloadTrackIndex();
            timeline.recalculateDuration();
            afterTrackEdit();
        }, () -> {
            timeline.tracks.remove(pasteTrack);
            timeline.reloadTrackIndex();
            timeline.recalculateDuration();
            afterTrackEdit();
        });
    }

    // =========================================================================
    // Track selection and actions
    // =========================================================================

    private boolean isTrackSelected(Track t) {
        return t != null && t == explicitTrack && selectedClips.isEmpty();
    }

    /** The track selected on purpose, when no clip is selected; else null. */
    private Track selectedTrackOnly() {
        return explicitTrack != null && selectedClips.isEmpty() && timeline.tracks.contains(explicitTrack) ? explicitTrack : null;
    }

    /** Selects a track (clears the clip selection); null clears the track selection. */
    private void selectTrack(Track t) {
        selectedClips.clear();
        selectedClip = null;
        selectedTransitionSourceClip = null;
        explicitTrack = t;
        selectedTrack = t;
        refreshSelectionVisuals();
        updatePropertiesPane();
    }

    /** Header highlight (rebuilt only when the selection changed) and the selected track's band. */
    private void refreshTrackSelectionVisuals() {
        if (explicitTrack != null && !timeline.tracks.contains(explicitTrack)) {   // deleted, or its creation undone
            if (selectedTrack == explicitTrack) selectedTrack = null;
            explicitTrack = null;
        }
        Track now = selectedTrackOnly();
        if (now != shownTrackSelection && trackHeadersContainer != null) refreshTrackHeaders();
        for (Track t : timeline.tracks) {
            Rectangle band = trackBands.get(t.timelineIndex);
            if (band == null) continue;
            boolean on = t == now;
            if (on && !band.getStyleClass().contains("track-band-selected")) band.getStyleClass().add("track-band-selected");
            else if (!on) band.getStyleClass().remove("track-band-selected");
        }
    }

    /** Clips of a muted track show their waveform faded. */
    private void applyTrackMuteVisuals() {
        for (Track t : timeline.tracks) {
            for (Clip c : t.clips) {
                if (c.viewRef instanceof ClipNode n) n.setAudioMuted(t.muted);
            }
        }
    }

    /** What every track action does after it edited the timeline. */
    private void afterTrackEdit() {
        updateCurrentClipEnd();
        refreshTrackHeaders();
        refreshTimelineUI();
        saveProject();
    }

    private final TrackActions trackActions = new TrackActions(new TrackActions.Host() {
        @Override public Timeline timeline() { return timeline; }
        @Override public HistoryManager history() { return historyManager; }
        @Override public float playhead() { return currentTime; }
        @Override public void selectTrack(Track track) { EditorWindow.this.selectTrack(track); }
        @Override public void selectClips(List<Clip> clips) { EditorWindow.this.selectClips(clips); }
        @Override public void afterEdit() { afterTrackEdit(); }
        @Override public void afterMute() {
            refreshTrackHeaders();
            applyTrackMuteVisuals();
            saveProject();
        }
        @Override public void copyTrack() { handleCopy(); }
        @Override public void pasteHere() { handlePaste(); }
        @Override public void exportTrack(Track track) { exportTrackToFile(track); }
        @Override public void importTrack() { importTrackFromFile(); }
        @Override public void importClip() { importClipsFromFile(); }
        @Override public void splitHere() { handleSplit(); }
    });

    // =========================================================================
    // Voiceover
    // =========================================================================

    /**
     * The one rule for "the user interfered while a take is running": the take ends (and is kept). Called for a pause
     * from any path, a seek or scrub, and any edit / undo / redo. Zoom and scrolling do not touch the take.
     */
    private void endTakeFromEditor() {
        if (voiceover != null && voiceover.isRecording()) voiceover.stopFromEditor();
        else recordingPlayback = false;
    }

    private void openVoiceover() {
        if (voiceover == null) voiceover = new VoiceoverController(voiceoverHost);
        voiceover.open();
    }

    private void positionVoiceLive() {
        if (voiceLive == null) return;
        double rowH = TRACK_HEIGHT + TRACK_SPACING;
        voiceLive.setLayoutX(voiceLiveStart * pixelsPerSecond);
        voiceLive.setLayoutY(voiceLiveTrack * rowH + 3);
    }

    /** Puts the pane back to the size the project alone needs (after the live clip is gone). */
    private void restoreTracksPaneSize() {
        double rowH = TRACK_HEIGHT + TRACK_SPACING;
        double contentWidth = Math.max(1200, timeline.duration * pixelsPerSecond + 1000);
        buildRuler(contentWidth);
        tracksPane.setPrefWidth(contentWidth);
        tracksPane.setPrefHeight(timeline.tracks.size() * rowH);
        for (Rectangle b : trackBands.values()) b.setWidth(contentWidth);
    }

    private final VoiceoverController.Host voiceoverHost = new VoiceoverController.Host() {
        @Override public DockManager dock() { return dock; }

        @Override public double[] windowPosition() {
            return new double[]{EditorWindow.this.getX() + 70, EditorWindow.this.getY() + 90};
        }

        @Override public float playhead() { return currentTime; }

        @Override public int chooseTrack(float start) {
            // An existing audio track that is free from the playhead on; otherwise a new track at the end.
            for (int i = 0; i < timeline.tracks.size(); i++) {
                Track t = timeline.tracks.get(i);
                if (t.clips.isEmpty()) continue;
                boolean audioOnly = true;
                for (Clip c : t.clips) if (c.type != ClipType.AUDIO) { audioOnly = false; break; }
                if (audioOnly && t.getTrackEndTime() <= start + 0.001f) return i;
            }
            return timeline.tracks.size();
        }

        @Override public void beginPlayback() {
            recordingPlayback = true;
            savedPreviewSpeed = previewSpeed;
            savedReverse = isPlayingInReverse;
            previewSpeed = 1.0f;                // a take is recorded at normal speed, forward
            isPlayingInReverse = false;
            startPlayback();
            playBtn.setGraphic(pauseIcon);
        }

        @Override public void endPlayback() {
            recordingPlayback = false;
            stopPlayback();
            playBtn.setGraphic(playIcon);
            previewSpeed = savedPreviewSpeed;
            isPlayingInReverse = savedReverse;
        }

        @Override public void setProjectMuted(boolean muted) {
            if (timelineRenderer != null) timelineRenderer.setProjectMuted(muted);
        }

        @Override public void liveShow(int track, float start) {
            liveHide();
            voiceLiveTrack = track;
            voiceLiveStart = start;
            voiceLive = new VoiceoverLiveClip(TRACK_HEIGHT - 6);
            tracksPane.getChildren().add(voiceLive);
            positionVoiceLive();
            updatePhantomTracks(track);          // a blank row when the take goes on a new track
        }

        @Override public void liveUpdate(double seconds, float[] peaks, int blocks) {
            if (voiceLive == null) return;
            double contentWidth = tracksPane.getWidth();
            double viewportWidth = tracksScrollPane.getViewportBounds().getWidth();
            double scrollX = tracksScrollPane.getHvalue() * Math.max(0, contentWidth - viewportWidth);
            double nodeX = voiceLiveStart * pixelsPerSecond;
            double needW = (voiceLiveStart + seconds) * pixelsPerSecond + 1000;
            if (tracksPane.getPrefWidth() < needW) {
                buildRuler(needW);
                tracksPane.setPrefWidth(needW);
                for (Rectangle b : trackBands.values()) b.setWidth(needW);
            }
            positionVoiceLive();
            voiceLive.update(pixelsPerSecond, seconds, peaks, blocks, scrollX - nodeX, scrollX + viewportWidth - nodeX);
        }

        @Override public void liveHide() {
            if (voiceLive == null) return;
            tracksPane.getChildren().remove(voiceLive);
            voiceLive = null;
            voiceLiveTrack = -1;
            clearPhantomTracks();
            restoreTracksPaneSize();
        }

        @Override public float[] audioReference(double t0, double seconds, int rate) {
            return timelineRenderer == null ? new float[0] : timelineRenderer.renderAudioReference(t0, seconds, rate);
        }

        @Override public ProjectData project() { return project; }

        @Override public void addClip(Clip clip, int trackIndex) {
            trackIndex = Math.min(trackIndex, timeline.tracks.size());   // an edit may have removed tracks meanwhile
            clip.trackIndex = trackIndex;
            historyManager.execute(new AddClipCommand(timeline, clip, trackIndex, () -> {
                refreshTrackHeaders();           // the add may have made a track
                refreshTimelineUI();
                saveProject();
            }));
            selectClip(clip);
        }

        @Override public void showError(String title, String message) {
            Alert a = new Alert(Alert.AlertType.ERROR, message, ButtonType.OK);
            a.setTitle(title);
            a.setHeaderText(null);
            a.initOwner(EditorWindow.this);
            a.show();
        }
    };

    /** The kind of clip a track mostly holds, for the coloured chip on its header ("video", "text", "audio", ... or null when empty). */
    private static String trackKind(Track track) {
        if (track == null || track.clips == null || track.clips.isEmpty()) return null;
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (Clip c : track.clips) {
            String k = switch (c.type) {
                case VIDEO -> "video";
                case IMAGE -> "image";
                case AUDIO -> "audio";
                case TEXT -> "text";
                default -> "effect";
            };
            counts.merge(k, 1, Integer::sum);
        }
        return java.util.Collections.max(counts.entrySet(), java.util.Map.Entry.comparingByValue()).getKey();
    }

    /** Settings > Track height was changed: rows, headers and clips take it; pictures are made again for it. */
    private void applyTrackHeight(float height) {
        if (height == TRACK_HEIGHT) return;
        TRACK_HEIGHT = height;
        for (Rectangle band : trackBands.values()) band.setHeight(height);
        for (Clip clip : timeline.getAllClips()) if (clip.viewRef instanceof ClipNode node) node.setThumbSignature(null);
        refreshTrackHeaders();
        refreshTimelineUI();
    }

    private HBox buildTrackHeader(String name, int index) {
        final Track track = index >= 0 && index < timeline.tracks.size() ? timeline.tracks.get(index) : null;
        final boolean selected = isTrackSelected(track);
        HBox header = new HBox(7);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setMinHeight(TRACK_HEIGHT + TRACK_SPACING);
        header.setPrefHeight(TRACK_HEIGHT + TRACK_SPACING);
        header.setMaxHeight(TRACK_HEIGHT + TRACK_SPACING);
        header.getStyleClass().add("track-header");
        if (selected) header.getStyleClass().add("track-header-selected");

        final Node[] gripHolder = new Node[1];
        if (reorderingTracks) {
            Label grip = new Label();
            grip.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignD.DRAG));
            grip.setStyle("-fx-cursor: move; -fx-padding: 6 0 6 0;");
            grip.setTooltip(new Tooltip(I18n.t("Drag to reorder - a lower track is drawn on top")));
            grip.setOnMousePressed(e -> trackGripPressed(index, e));
            grip.setOnMouseDragged(this::trackGripDragged);
            grip.setOnMouseReleased(this::trackGripReleased);
            gripHolder[0] = grip;
            header.getChildren().add(grip);
        }

        // A chip in the colour of what the track holds (the clips use the same colours)
        String kind = trackKind(track);
        FontIcon kindIcon = new FontIcon(kind == null ? MaterialDesignL.LAYERS_OUTLINE
                : switch (kind) {
                    case "video" -> MaterialDesignF.FILMSTRIP;
                    case "image" -> MaterialDesignI.IMAGE_OUTLINE;
                    case "audio" -> MaterialDesignW.WAVEFORM;
                    case "text" -> MaterialDesignF.FORMAT_TEXT;
                    default -> MaterialDesignC.CREATION;
                });
        StackPane kindChip = new StackPane(kindIcon);
        kindChip.getStyleClass().add("track-type-chip");
        if (kind != null) kindChip.getStyleClass().add("track-type-" + kind);

        Label lbl = new Label(name);
        lbl.getStyleClass().add("track-name");
        lbl.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
        lbl.setMinWidth(0);
        int clipCount = track == null || track.clips == null ? 0 : track.clips.size();
        Label meta = new Label(clipCount == 0 ? I18n.t("Empty") : I18n.f(clipCount == 1 ? "%d clip" : "%d clips", clipCount));
        meta.getStyleClass().add("track-meta");
        VBox names = new VBox(0, lbl, meta);
        names.setAlignment(Pos.CENTER_LEFT);
        names.setMinWidth(0);
        HBox.setHgrow(names, Priority.ALWAYS);

        final boolean muted = track != null && track.muted;
        Button muteBtn = new Button();
        muteBtn.setGraphic(new FontIcon(muted ? MaterialDesignV.VOLUME_OFF : MaterialDesignV.VOLUME_HIGH));
        muteBtn.getStyleClass().add("button-transparent");
        if (muted) muteBtn.getStyleClass().add("track-muted");
        muteBtn.setTooltip(new Tooltip(muted ? I18n.t("Unmute track") : I18n.t("Mute track")));
        if (track != null) muteBtn.setOnAction(e -> trackActions.toggleMute(track));
        if (muted) names.setOpacity(0.5);

        header.getChildren().addAll(kindChip, names);
        if (selected) {
            // The track's actions, for anyone who does not think of right-click.
            Button more = new Button();
            more.setGraphic(new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignD.DOTS_HORIZONTAL));
            more.getStyleClass().add("button-transparent");
            more.setTooltip(new Tooltip(I18n.t("Track actions")));
            more.setOnAction(e -> trackActions.menuFor(track).show(more, javafx.geometry.Side.BOTTOM, 0, 0));
            header.getChildren().add(more);
        }
        header.getChildren().add(muteBtn);

        if (track != null) {
            // Click selects the track (click it again to let go); the buttons and the grip keep their own clicks.
            header.setOnMouseClicked(e -> {
                if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
                if (e.getTarget() instanceof Node n) {
                    for (Node p = n; p != null && p != header; p = p.getParent()) {
                        if (p instanceof Button || p == gripHolder[0]) return;
                    }
                }
                selectTrack(isTrackSelected(track) ? null : track);
            });
            header.setOnContextMenuRequested(e -> {
                if (!isTrackSelected(track)) selectTrack(track);
                trackActions.menuFor(track).show(header, e.getScreenX(), e.getScreenY());
                e.consume();
            });
        }
        return header;
    }

    /** A thin line between groups of timeline tools. */
    private Region toolDivider() {
        Region r = new Region();
        r.getStyleClass().add("tool-divider");
        HBox.setMargin(r, new Insets(0, 6, 0, 6));
        return r;
    }

    private Button buildToolBtn(org.kordamp.ikonli.Ikon icon) {
        Button b = new Button();
        b.setGraphic(new FontIcon(icon));
        b.getStyleClass().add("tool-button");
        return b;
    }

    private String formatSeconds(int totalSeconds) {
        int m = totalSeconds / 60;
        int s = totalSeconds % 60;
        return String.format("%d:%02d", m, s);
    }
}
