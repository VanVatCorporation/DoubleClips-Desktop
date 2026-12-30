package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.i18n.AppLanguage;
import com.vanvatcorporation.doubleclips.i18n.I18n;

import atlantafx.base.theme.CupertinoDark;
import atlantafx.base.theme.CupertinoLight;
import com.jthemedetecor.OsThemeDetector;
import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.auth.User;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.ui.panes.*;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

public class DoubleClipsDesktop extends Application {

    private static DoubleClipsDesktop instance;
    private static boolean isGlobalProcessing = false;
    private Stage primaryStage;
    private StackPane rootLayer;
    private StackPane contentArea;

    public static boolean isGlobalProcessing() {
        return isGlobalProcessing;
    }

    public static void setGlobalProcessing(boolean processing) {
        isGlobalProcessing = processing;
    }

    public static DoubleClipsDesktop getInstance() {
        return instance;
    }

    public Stage getPrimaryStage() {
        return primaryStage;
    }

    @Override
    public void start(Stage stage) {
        instance = this;
        this.primaryStage = stage;
        com.vanvatcorporation.doubleclips.manager.FreezeWatch.start(javafx.application.Platform::runLater, Thread.currentThread());
        TextLayoutEngine.startGraphics();   // before anything works in the background
        com.vanvatcorporation.doubleclips.mcp.McpServer.get().install();   // starts only if the user turned MCP on in Settings



        // Detect register.
        final OsThemeDetector detector = OsThemeDetector.getDetector();
        detector.registerListener(isDark -> {
            if("system".equalsIgnoreCase(AppSettings.getInstance().getThemeMode()))
            {
                if (isDark) {
                    updateTheme("dark");
                } else {
                    updateTheme("light");
                }
            }
        });

        // The language (Settings > General > Language): set before any screen is built, and followed when the user changes it.
        I18n.setLanguage(AppLanguage.resolve(AppSettings.getInstance().getLanguage(), AppLanguage.systemLanguages()));
        AppSettings.getInstance().languageProperty().addListener((obs, oldVal, newVal) ->
                I18n.setLanguage(AppLanguage.resolve(newVal, AppLanguage.systemLanguages())));
        I18n.addChangeListener(this::rebuildMainLayout);

        // Use the AtlantaFX theme - set this early
        updateTheme(AppSettings.getInstance().getThemeMode());

        // Listen for theme changes
        AppSettings.getInstance().themeModeProperty().addListener((obs, oldVal, newVal) -> {
            updateTheme(newVal);
        });

        // Initialize with an empty root layer so we can show the window instantly
        rootLayer = new StackPane();
        Scene scene = new Scene(rootLayer, 1200, 800);
        
        // Add custom styles
        String styleSheet = getClass().getResource("/style.css").toExternalForm();
        scene.getStylesheets().add(styleSheet);

        stage.setScene(scene);
        stage.setTitle(I18n.t("DoubleClips Desktop"));

        stage.setOnCloseRequest(event -> {
            if (isGlobalProcessing) {
                Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
                alert.setTitle(I18n.t("Processing in progress"));
                alert.setHeaderText(I18n.t("A task is currently running."));
                alert.setContentText(I18n.t("Closing the app now may cause data loss or corruption. Are you sure you want to exit?"));
                
                if (alert.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
                    event.consume();
                }
            }
        });
        
        // Critical: Show the stage BEFORE building the complex layout to prevent OS timeouts
        stage.show();

        com.vanvatcorporation.doubleclips.ui.EmojiPicker.install();

        // Defer heavy UI construction and asset loading to the next pulse
        javafx.application.Platform.runLater(() -> {
            // Build and show the real layout
            rootLayer.getChildren().setAll(createMainLayout());
            AppLinks.setOpener(this::openLink);     // "Open in OpenEditz" on the web
            EditorPreload.start();
            
            // Large assets like icons can be loaded last
            try {
                stage.getIcons().add(new Image(getClass().getResourceAsStream("/icons/app.png")));
            } catch (Exception ignored) {}

            // Setup macOS preferences handler if supported
            try {
                if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_PREFERENCES)) {
                    java.awt.Desktop.getDesktop().setPreferencesHandler(e -> {
                        javafx.application.Platform.runLater(() -> {
                            final com.vanvatcorporation.doubleclips.ui.overlays.SettingsOverlay[] overlayRef = new com.vanvatcorporation.doubleclips.ui.overlays.SettingsOverlay[1];
                            overlayRef[0] = new com.vanvatcorporation.doubleclips.ui.overlays.SettingsOverlay(v -> {
                                hideOverlay(overlayRef[0]);
                            });
                            showOverlay(overlayRef[0]);
                        });
                    });
                }
            } catch (Exception ignored) {}
        });




        // Initial session check. A restored session is a signed-in account like any other: if it has not accepted the current
        // OpenEditz terms yet (they are new, or were updated), the popup asks now; declining signs it out.
        com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms.install();
        AuthRepository.getInstance().checkSession(new AuthRepository.AuthCallback<>() {
            @Override public void onSuccess(User data) {
                com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms.ensureAccepted();
            }
            @Override public void onError(String message) {}
        });
    }

    /**
     * Called by JavaFX on the FX thread once the last window has closed (or on Cmd+Q). Without
     * this the JVM only exits when every non-daemon thread has finished, and on macOS a process
     * that outlives its event loop sits in the Dock as "Application Not Responding" (see
     * {@link AppShutdown}). Kills ffmpeg / the OpenGL worker and exits explicitly.
     */
    @Override
    public void stop() {
        com.vanvatcorporation.doubleclips.ui.EditorWindow.saveOpenEditors();
        AppShutdown.shutdownAndExit(0);
    }

    /** A package (creator) project opens its own window; the main window stays. */
    public void openCreator(com.vanvatcorporation.doubleclips.data.ProjectData project) {
        com.vanvatcorporation.doubleclips.ui.CreatorProjectWindow.show(primaryStage, project);
    }

    public void openEditor(com.vanvatcorporation.doubleclips.data.ProjectData project) {
        if (project.isCreator()) { openCreator(project); return; }
        openEditor(project, null);
    }

    private boolean opening;

    /**
     * Opens a project. Its files are read in the background and the main window stays, saying so, until the editor is there.
     * @param opened gets the editor once it shows, or null
     */
    public void openEditor(com.vanvatcorporation.doubleclips.data.ProjectData project, java.util.function.Consumer<com.vanvatcorporation.doubleclips.ui.EditorWindow> opened) {
        if (opening) return;    // a second click while the first project opens
        opening = true;
        Label text = new Label(I18n.f("Opening %s…", project.getProjectTitle()));
        text.setStyle("-fx-font-size: 16px; -fx-text-fill: white;");
        StackPane cover = new StackPane(text);
        cover.setStyle("-fx-background-color: rgba(0,0,0,0.6);");
        showOverlay(cover);
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            var files = com.vanvatcorporation.doubleclips.data.ProjectRepository.getInstance();
            return java.util.Map.entry(files.loadTimeline(project), files.loadVideoSettings(project));
        }, work -> { Thread t = new Thread(work, "project-reader"); t.setDaemon(true); t.start(); })
        .whenComplete((read, failure) -> javafx.application.Platform.runLater(() -> new javafx.animation.AnimationTimer() {
            private int frames;
            @Override public void handle(long now) {
                if (++frames < 3) return;       // the cover is on screen: making the editor keeps the window busy for a moment
                stop();
                try {
                    if (failure != null) throw new IllegalStateException(failure);
                    var editor = new com.vanvatcorporation.doubleclips.ui.EditorWindow(project, read.getKey(), read.getValue());
                    editor.show();
                    primaryStage.hide();
                    if (opened != null) opened.accept(editor);
                } catch (RuntimeException e) {
                    com.vanvatcorporation.doubleclips.manager.LoggingManager.LogExceptionToNoteOverlay(null, e);
                    if (primaryStage.isShowing()) couldNotOpen("The project couldn't be opened", String.valueOf(e.getMessage()));
                } finally {
                    opening = false;
                    hideOverlay(cover);
                }
            }
        }.start()));
    }

    public void closeEditor(Stage editorStage) {
        editorStage.close();
        primaryStage.show();
        // The ProjectRepository is already synchronized, HomePane uses ObservableList
    }

    private void openLink(String link) {
        String asset = AppLinks.assetIdOf(link);
        if (asset != null) openAsset(asset); else openTemplate(AppLinks.idOf(link));
    }

    /** A link asked for this asset: its window opens, over the main window or on its own while a project is open in the editor. */
    private void openAsset(String id) {
        Thread t = new Thread(() -> {
            try {
                com.vanvatcorporation.doubleclips.drive.CommunityAsset asset = com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive.assets.open(id);
                javafx.application.Platform.runLater(() -> {
                    Stage main = primaryStage.isShowing() ? primaryStage : null;
                    bringToFront(main);
                    com.vanvatcorporation.doubleclips.ui.AssetDetailWindow.show(asset, null, main);
                });
            } catch (java.io.IOException | RuntimeException e) {
                String why = com.vanvatcorporation.doubleclips.drive.DriveError.describe(e);
                javafx.application.Platform.runLater(() -> couldNotOpen("Couldn't open the asset", why));
            }
        }, "asset-link");
        t.setDaemon(true);
        t.start();
    }

    private void couldNotOpen(String what, String why) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION, I18n.t(why));
        alert.setTitle("OpenEditz");
        alert.setHeaderText(I18n.t(what));
        bringToFront(primaryStage.isShowing() ? primaryStage : null);
        alert.show();
    }

    /**
     * A link asked for this template: its preview opens in the main window, or in a window of its own while a project is open in the editor
     * (the main window is hidden then, and the project stays as it is).
     */
    private void openTemplate(String templateId) {
        com.vanvatcorporation.doubleclips.auth.TemplateRepository.getInstance().fetchOne(templateId, data -> {
            boolean here = primaryStage.isShowing();
            Stage stage = here ? primaryStage : new Stage();
            StackPane host = here ? rootLayer : new StackPane();
            final Node[] preview = new Node[1];
            preview[0] = new com.vanvatcorporation.doubleclips.ui.overlays.TemplatePreviewOverlay(data, v -> {
                host.getChildren().remove(preview[0]);
                if (!here) stage.close();
            }, null);
            if (!here) {
                Scene scene = new Scene(host, 1200, 800);
                com.vanvatcorporation.doubleclips.ui.components.AppUi.applyAppStyles(scene);
                stage.setScene(scene);
                stage.setTitle(data.getTemplateTitle());
                stage.setOnCloseRequest(e -> host.getChildren().clear());    // the video stops with it
                stage.show();
            }
            host.getChildren().add(preview[0]);
            bringToFront(stage);
        }, message -> couldNotOpen("Couldn't open the template", message));
    }

    /** The browser is in front when a link is opened. */
    private static void bringToFront(Stage stage) {
        if (stage != null) {
            stage.setIconified(false);
            stage.toFront();
            stage.requestFocus();
        }
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_REQUEST_FOREGROUND)) {
                java.awt.Desktop.getDesktop().requestForeground(true);
            }
        } catch (RuntimeException ignored) { }
    }

    private final java.util.Map<String, Node> paneCache = new java.util.HashMap<>();
    /** The pages in the sidebar's order. */
    private static final java.util.List<String> PAGES = java.util.List.of("Home", "Template", "Assets", "Storage", "Profile");
    private String shownPage = "Home";
    /** Held here because the account only knows it weakly: the sidebar is built again when the language changes. */
    private javafx.beans.value.ChangeListener<User> accountListener;

    /**
     * The language changed: the main window is built again in the new one (its panes too). Overlays that are open (the
     * settings card, a dialog) stay on top. Windows opened from here (the editor, export...) read the language when they are
     * created, so an open one keeps the language it was opened in.
     */
    private void rebuildMainLayout() {
        if (rootLayer == null || rootLayer.getChildren().isEmpty()) return; // the window isn't built yet
        java.util.List<Node> overlays = new java.util.ArrayList<>(rootLayer.getChildren());
        overlays.remove(0); // the first child is the main layout
        paneCache.clear();
        java.util.List<Node> all = new java.util.ArrayList<>();
        all.add(createMainLayout());
        all.addAll(overlays);
        rootLayer.getChildren().setAll(all);
    }

    private Region createMainLayout() {
        BorderPane root = new BorderPane();
        
        // 1. Sidebar: the app's name, Create, the pages, and the account at the bottom
        Label brand = new Label("OpenEditz");
        brand.getStyleClass().add("sidebar-brand");
        try {
            javafx.scene.image.ImageView logo = new javafx.scene.image.ImageView(new Image(getClass().getResourceAsStream("/icons/app.png"), 56, 56, true, true));
            logo.setFitWidth(28);
            logo.setFitHeight(28);
            brand.setGraphic(logo);
            brand.setGraphicTextGap(10);
        } catch (RuntimeException ignored) { }

        Button startCreatingBtn = new Button(I18n.t("Create"), new FontIcon(MaterialDesignP.PLUS));
        startCreatingBtn.getStyleClass().addAll("app-button-primary", "sidebar-create");
        startCreatingBtn.setMaxWidth(Double.MAX_VALUE);

        ToggleGroup navGroup = new ToggleGroup();
        ToggleButton homeBtn = createNavButton(I18n.t("Home"), org.kordamp.ikonli.materialdesign2.MaterialDesignH.HOME_OUTLINE, navGroup);
        ToggleButton templateBtn = createNavButton(I18n.t("Templates"), org.kordamp.ikonli.materialdesign2.MaterialDesignV.VIEW_DASHBOARD_OUTLINE, navGroup);
        ToggleButton assetsBtn = createNavButton(I18n.t("Assets"), org.kordamp.ikonli.materialdesign2.MaterialDesignS.SHAPE_OUTLINE, navGroup);
        ToggleButton storageBtn = createNavButton(I18n.t("Storage"), org.kordamp.ikonli.materialdesign2.MaterialDesignC.CLOUD_OUTLINE, navGroup);
        ToggleButton profileBtn = createNavButton(I18n.t("Profile"), null, navGroup);
        com.vanvatcorporation.doubleclips.ui.AvatarCircle face = new com.vanvatcorporation.doubleclips.ui.AvatarCircle(13, false);
        profileBtn.setGraphic(face);
        accountListener = (o, was, user) -> {
            face.setUser(user);
            profileBtn.setText(user == null || user.getUsername() == null ? I18n.t("Profile") : user.getUsername());
        };
        AuthRepository.getInstance().userProperty().addListener(new javafx.beans.value.WeakChangeListener<>(accountListener));
        accountListener.changed(null, null, AuthRepository.getInstance().getCurrentUser());

        Region space = new Region();
        VBox.setVgrow(space, Priority.ALWAYS);
        com.vanvatcorporation.doubleclips.ui.SidebarMark mark = new com.vanvatcorporation.doubleclips.ui.SidebarMark(navGroup);
        VBox sidebar = new VBox(4, mark, brand, startCreatingBtn, homeBtn, templateBtn, assetsBtn, storageBtn, space, profileBtn);
        VBox.setMargin(brand, new Insets(0, 0, 14, 6));
        VBox.setMargin(startCreatingBtn, new Insets(0, 0, 14, 0));
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(224);
        sidebar.setMinWidth(224);

        ((ToggleButton) navGroup.getToggles().get(PAGES.indexOf(shownPage))).setSelected(true);
        // the page on show stays picked: a second click on it must not leave the sidebar without a selection
        navGroup.selectedToggleProperty().addListener((o, was, now) -> { if (now == null && was != null) was.setSelected(true); });

        // 2. Content Area Construction
        contentArea = new StackPane();
        contentArea.setClip(clipOf(contentArea));     // a page that slides in never shows over the sidebar
        contentArea.getChildren().setAll(getOrCreatePane(shownPage));

        com.vanvatcorporation.doubleclips.ui.AppMenus menus = new com.vanvatcorporation.doubleclips.ui.AppMenus(primaryStage, w -> false, rootLayer);
        javafx.scene.control.Menu file = com.vanvatcorporation.doubleclips.ui.AppMenus.menu("File", menus.item("New project...", "Shortcut+N", this::showCreateProject));
        file.getItems().addAll(menus.settingsItems());
        file.getItems().addAll(com.vanvatcorporation.doubleclips.ui.AppMenus.line(), menus.item("Close window", "Shortcut+W",
                () -> primaryStage.fireEvent(new javafx.stage.WindowEvent(primaryStage, javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST))));
        root.setTop(menus.bar(file, menus.textEditMenu(), com.vanvatcorporation.doubleclips.ui.AppMenus.menu("View",
                menus.item("Home", "Shortcut+1", homeBtn::fire),
                menus.item("Templates", "Shortcut+2", templateBtn::fire),
                menus.item("Assets", "Shortcut+3", assetsBtn::fire),
                menus.item("Storage", "Shortcut+4", storageBtn::fire),
                menus.item("Profile", "Shortcut+5", profileBtn::fire))));

        root.setLeft(sidebar);
        root.setCenter(contentArea);

        // 3. Navigation Switch Logic
        startCreatingBtn.setOnAction(e -> showCreateProject());
        
        homeBtn.setOnAction(e -> switchPane("Home"));
        templateBtn.setOnAction(e -> switchPane("Template"));
        assetsBtn.setOnAction(e -> switchPane("Assets"));
        storageBtn.setOnAction(e -> switchPane("Storage"));
        profileBtn.setOnAction(e -> switchPane("Profile"));

        return root;
    }

    private void showCreateProject() { showCreateProject(com.vanvatcorporation.doubleclips.ui.overlays.CreateProjectOverlay.Start.CHOOSE); }

    /** The card that makes or imports a project, once. */
    public void showCreateProject(com.vanvatcorporation.doubleclips.ui.overlays.CreateProjectOverlay.Start start) {
        for (Node n : rootLayer.getChildren()) if (n instanceof com.vanvatcorporation.doubleclips.ui.overlays.CreateProjectOverlay && n != leaving) return;
        showOverlay(new com.vanvatcorporation.doubleclips.ui.overlays.CreateProjectOverlay(start));
    }

    private void switchPane(String key) {
        if (key.equals(shownPage) && !contentArea.getChildren().isEmpty()) return;
        boolean down = PAGES.indexOf(key) > PAGES.indexOf(shownPage);
        shownPage = key;
        Node page = getOrCreatePane(key);
        contentArea.getChildren().setAll(page);
        com.vanvatcorporation.doubleclips.ui.components.Motion.enter(page, down ? 18 : -18, javafx.util.Duration.ZERO);
    }

    private static javafx.scene.shape.Rectangle clipOf(Region area) {
        javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(area.widthProperty());
        clip.heightProperty().bind(area.heightProperty());
        return clip;
    }

    private Node getOrCreatePane(String key) {
        return paneCache.computeIfAbsent(key, k -> {
            switch (k) {
                case "Home": return new HomePane();
                case "Template": return new TemplatePane();
                case "Assets": return new AssetsPane();
                case "Storage": return new StoragePane();
                case "Profile": return new ProfilePane();
                default: return new HomePane();
            }
        });
    }

    private ToggleButton createNavButton(String text, org.kordamp.ikonli.Ikon icon, ToggleGroup group) {
        ToggleButton btn = new ToggleButton(text, icon == null ? null : new FontIcon(icon));
        btn.setGraphicTextGap(12);
        btn.setToggleGroup(group);
        btn.setAlignment(Pos.CENTER_LEFT);
        btn.getStyleClass().add("sidebar-button");
        btn.setMaxWidth(Double.MAX_VALUE);
        return btn;
    }

    /** The overlay fading out right now: still in the window, but already closed. */
    private Node leaving;

    public void showOverlay(Node overlay) {
        com.vanvatcorporation.doubleclips.ui.components.Motion.settle(overlay);
        overlay.setMouseTransparent(false);
        if (leaving == overlay) leaving = null;
        if (!rootLayer.getChildren().contains(overlay)) rootLayer.getChildren().add(overlay);
        com.vanvatcorporation.doubleclips.ui.components.Motion.fadeIn(overlay);
    }

    public void hideOverlay(Node overlay) {
        if (overlay == null || !rootLayer.getChildren().contains(overlay)) return;
        leaving = overlay;
        com.vanvatcorporation.doubleclips.ui.components.Motion.fadeOut(overlay, () -> {
            rootLayer.getChildren().remove(overlay);
            if (leaving == overlay) leaving = null;
        });
    }

    private void updateTheme(String themeMode) {
        if ("light".equalsIgnoreCase(themeMode)) {
            Application.setUserAgentStylesheet(new CupertinoLight().getUserAgentStylesheet());
        } else if ("dark".equalsIgnoreCase(themeMode)) {
            Application.setUserAgentStylesheet(new CupertinoDark().getUserAgentStylesheet());
        }
        // One time change.
        else if ("system".equalsIgnoreCase(themeMode)){
            if(OsThemeDetector.getDetector().isDark())
                Application.setUserAgentStylesheet(new CupertinoDark().getUserAgentStylesheet());
            else
                Application.setUserAgentStylesheet(new CupertinoLight().getUserAgentStylesheet());
        }
    }

    public static void main(String[] args) {
        if (AppLinks.start(args)) return;     // only a link for the app that is already running
        FastStart.begin();
        launch(args);
    }
}
