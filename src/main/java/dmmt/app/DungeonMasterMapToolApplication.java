package dmmt.app;

import dmmt.api.DmControlApi;
import dmmt.app.dice.DmDice;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorTool;
import dmmt.lighting.LightingEngine;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemoteHandoutSession;
import dmmt.remote.RemoteHandouts;
import dmmt.ui.RemoteSessionPanel;
import dmmt.render.CanvasMapRenderer;
import dmmt.service.Dd2vttImportService;
import dmmt.service.DuplicateCheckService;
import dmmt.service.FogService;
import dmmt.service.MapRotationService;
import dmmt.service.MapLibraryService;
import dmmt.service.ProjectService;
import dmmt.ui.AudioControls;
import dmmt.ui.ControlSection;
import dmmt.ui.ControlVisibility;
import dmmt.ui.HandoutWindow;
import dmmt.handout.RecentHandouts;
import dmmt.ui.SettingsWindow;
import dmmt.fx.Icons;
import dmmt.ui.MapBrowser;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Rectangle2D;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.stage.WindowEvent;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

import dmmt.service.WorkScheduler;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import dmmt.log.Log;
import dmmt.service.AppSettings;
import dmmt.online.OnlineSessionController;
import dmmt.remote.RemoteHandoutLibrary;
import dmmt.remote.RemoteMaps;
import dmmt.remote.RemoteOperationLink;
import dmmt.service.TokenLibraryService;
import dmmt.ui.CompendiumWindow;
import dmmt.ui.ConnectedPlayersOverlay;
import dmmt.ui.CountdownOverlay;
import dmmt.ui.DmChatView;
import dmmt.ui.FearOverlay;
import dmmt.ui.TagTeamOverlay;
import dmmt.ui.GroupActionOverlay;
import dmmt.ui.ReactionRollOverlay;
import dmmt.ui.HandoutsPanel;
import dmmt.ui.LinkOpener;
import dmmt.ui.OnlinePlayPanel;
import dmmt.ui.RemoteTransferOverlay;
import dmmt.ui.TokenBrowser;
import java.util.stream.IntStream;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.scene.Node;
import javafx.scene.input.InputEvent;

/**
 * The desktop application: builds the DM window, runs the render loop and wires the parts of the editor.
 *
 * <p>The open map, its files, the active tool and the selection live in {@link EditorState}; undo and redo in
 * {@link EditorHistory}. Each area of the editor is a collaborator declared at the end of this class (player window,
 * map session, editing of walls, overlays, text, tokens and lights, group selection, canvas input, controls, library,
 * remote workspace and online play). The editing, map session, player window and DM Link workspace classes get their
 * dependencies through their constructors ({@link EditingContext}, {@link SessionContext}, {@link RemoteContext},
 * peers and a {@code Host} from {@link EditingHosts}, {@link ControllerHosts} or {@link RemoteHosts}); the others
 * still reach shared parts through this class's package-private members.
 * Everything here runs on the JavaFX application thread unless a method says otherwise.
 */
public class DungeonMasterMapToolApplication extends Application implements StatusReporter {
    static final Log LOG = Log.of(DungeonMasterMapToolApplication.class);
    private static final String APP_ICON_RESOURCE = "/dmmt/icon.png";
    static List<Image> appIcons;

    /** Loaded first: it applies the tuning values that the field initializers below already read. */
    final AppSettings preferences = AppSettings.load();
    /** The values remembered between runs, stored in {@link #preferences}. */
    final AppPreferences prefs = new AppPreferences(preferences);
    final ProjectService projectService = new ProjectService();
    /** The open map, its files, the active tool and the selection; package-private for tests. */
    final EditorState state = new EditorState();
    /** Pointer position and gestures on the DM map, written by {@link DmCanvasController}. */
    final MapPointer pointer = new MapPointer();
    final OverlayControls overlayControls = new OverlayControls();
    final TextControls textControls = new TextControls();
    final ControlsSync controlsSync = new ControlsSync();
    final PlayerViewControls playerControls = new PlayerViewControls();
    final HistoryControls historyControls = new HistoryControls();
    final MapToolToggles toolToggles = new MapToolToggles();
    final SidebarTabs sidebarTabs = new SidebarTabs();
    DmControlApi controlApi;
    RemoteMaps remoteMapsHost;
    HBox applicationStatusBar;
    HBox audioStatusSection;
    boolean remoteOnlyAudioControls;
    RemotePlayerSession remotePlayerHost;
    OnlinePlayPanel onlinePanel;
    VBox leftColumn;
    Region onlineScroll;
    OnlineSessionController onlineController;
    RemoteSessionPanel sessionPanel;
    ScrollPane sessionScroll;
    final Map<String, Node> extraApiControls = new LinkedHashMap<>();
    final Dd2vttImportService dd2vttImportService = new Dd2vttImportService();
    /** Created once {@link #mapLibrary} exists, see {@link #start}. */
    DuplicateCheckService duplicateCheckService;
    final MapRotationService rotationService = new MapRotationService();
    final LightingEngine lightingEngine = new LightingEngine();
    final CanvasMapRenderer renderer = new CanvasMapRenderer(lightingEngine);

    String startupProjectId;

    boolean stopping;

    Stage primaryStage;
    MapLibraryService mapLibrary;
    MapBrowser mapBrowser;
    TokenBrowser tokenBrowser;
    /** The Encounter tab: adversaries and environments. */
    TokenBrowser encounterBrowser;
    /** The level switcher and the map's environment, top left on the map. */
    HBox mapTopLeft;
    ToggleButton sidebarToggle;
    final TokenLibraryService tokenLibrary = TokenLibraryService.configured();
    HBox onlinePausedBanner;
    FearOverlay fearOverlay;
    ConnectedPlayersOverlay connectedPlayersOverlay;
    CountdownOverlay countdownOverlay;
    TagTeamOverlay tagTeamOverlay;
    GroupActionOverlay groupActionOverlay;
    ReactionRollOverlay reactionRollOverlay;
    /** The DM chat: the browser chat page in a WebView. */
    DmChatView chatView;
    Runnable flyoutRelayout;
    ControlSection chatSection;

    HandoutsPanel handoutsPanel;
    final CompendiumWindow compendiumWindow = new CompendiumWindow();

    final DoubleProperty brushSize = new SimpleDoubleProperty(Tuning.BRUSH_DEFAULT.get());
    HandoutWindow handoutWindow;
    HandoutWindow retainedLocalHandoutWindow;
    RemoteHandoutSession remoteHandoutHost;
    RemoteHandoutLibrary remoteHandoutLibrary;
    StackPane mapCenter;
    Region dmControls;
    AudioControls audioControls;
    final ControlVisibility dmControlVisibility = new ControlVisibility();
    long lastInputNanos = System.nanoTime();
    boolean dmHoverPending;

    /** Package-private for tests. */
    final EditorHistory editorHistory = new EditorHistory(() -> state.getProject(), lightingEngine, new EditorHistoryHost(this));

    final BackgroundRunner background = new BackgroundRunner(state, new BackgroundRunner.Host() {
        @Override
        public boolean remoteReplica() {
            return remoteWorkspace.remoteWorkspaceReplica != null;
        }

        @Override
        public void ioBusyChanged() {
            if (!state.isIoBusy()) {
                statusBarView.showProgress(Double.NaN);
            }
            onlineMaps.updateOnlineMapControls();
        }

        @Override
        public void status(String text) {
            DungeonMasterMapToolApplication.this.status(text);
        }

        @Override
        public void statusBusy(String text) {
            statusDetail(text);
        }

        @Override
        public void statusFailure(String text, Throwable failure) {
            DungeonMasterMapToolApplication.this.statusFailure(text, failure);
        }
    });

    /** Pre-scaled copies of the app icon so window title bar and taskbar get a smooth image at their size. */
    static List<Image> appIcons() {
        if (appIcons == null) {
            var url = DungeonMasterMapToolApplication.class.getResource(APP_ICON_RESOURCE);
            appIcons = url == null ? List.of() : IntStream.of(16, 24, 32, 48, 64, 128, 256)
                    .mapToObj(size -> new Image(url.toExternalForm(), size, size, true, true))
                    .toList();
        }
        return appIcons;
    }

    /**
     * Builds the DM window: settings, an empty map and the library, the map with its overlays and controls, the
     * library sidebar, the status bar and the local API controls, the scene with its input, then shows the window and
     * starts autosave and the render loop.
     */
    @Override
    public void start(Stage stage) {
        this.primaryStage = stage;
        LinkOpener.install(getHostServices());
        applyRenderPreferences();
        Path libraryRoot = openEmptyMapAndLibrary();
        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-root");
        root.setCenter(createMapCenter(stage));
        library.createLibrarySidebar();
        root.setLeft(leftColumn);
        HBox statusBar = statusBarView.create(root);
        registerApiControls();
        applicationStatusBar = statusBar;
        if (audioControls != null && Tuning.AUDIO_ENABLED.get()) {
            HBox audioStatus = new HBox(audioControls.statusBarGroup());
            audioStatusSection = audioStatus;
            audioStatus.getStyleClass().add("status-audio-section");
            statusBar.getChildren().add(audioStatus);
            controls.registerAudioApiControls();
        }
        statusBar.getStyleClass().add("status-bar");
        root.setBottom(statusBar);
        canvas.installDmInteractions();
        Scene scene = createScene(root);
        stage.setScene(scene);
        stage.getIcons().setAll(appIcons());
        stage.setOnCloseRequest(this::onCloseRequest);
        mapSession.updateWindowTitle();
        stage.show();
        LOG.info("Main window shown; map library at {}", libraryRoot);
        localApi.applySettings();
        stage.focusedProperty().addListener((obs, was, focused) -> windowFocusChanged(focused));
        Timeline autoSaveTicker = new Timeline(
                new KeyFrame(Duration.seconds(Tuning.AUTOSAVE_CHECK_SECONDS.get()), e -> autoSave.autoSaveTick()));
        autoSaveTicker.setCycleCount(Animation.INDEFINITE);
        autoSaveTicker.play();
        scene.addEventFilter(InputEvent.ANY, frameLoop::recordInteractionInput);
        frameLoop.start();
    }

    /** Fog resolution, softness and fade, the player text rotation and the frame rates from the settings. */
    private void applyRenderPreferences() {
        FogService.setCellsPerGrid(prefs.get(AppPreferences.FOG_CELLS_PER_GRID));
        CanvasMapRenderer.setFogSoftness(prefs.get(AppPreferences.FOG_SOFTNESS));
        CanvasMapRenderer.setFogFadeEnabled(prefs.get(AppPreferences.FOG_FADE));
        CanvasMapRenderer.setTextQuarterTurns(Math.floorDiv(prefs.get(AppPreferences.TEXT_ROTATION), 90));
        frameLoop.loadFrameRates();
    }

    /** Opens an empty custom map and the map library; returns the library folder. */
    private Path openEmptyMapAndLibrary() {
        state.setProject(DmProject.builder().build());
        startupProjectId = state.getProject().getId();
        state.getProject().getMap().setSourceType("custom");
        Path libraryRoot = resolveProjectsRoot();
        mapLibrary = new MapLibraryService(libraryRoot, projectService);
        duplicateCheckService = new DuplicateCheckService(mapLibrary, projectService);
        return libraryRoot;
    }

    /**
     * The map area: the render layers, then the tool chip, banners, level switcher and DM controls on top, the fear,
     * connected players and countdown overlays, the brush label, the remote transfer overlay and the audio overlay.
     */
    private StackPane createMapCenter(Stage stage) {
        StackPane center = mapView.createLayerStack();
        mapCenter = center;
        Region controlsRegion = controls.createControlsPanel(stage);
        dmControls = controlsRegion;
        StackPane.setAlignment(controlsRegion, Pos.TOP_RIGHT);
        StackPane.setMargin(controlsRegion, new Insets(10));
        HBox chip = indicators.createToolChip();
        StackPane.setAlignment(chip, Pos.TOP_CENTER);
        StackPane.setMargin(chip, new Insets(12, 0, 0, 0));
        VBox topBanners = createTopBanners();
        multiLevel.levelSwitcher = multiLevel.createLevelSwitcher();
        multiLevel.levelSwitcher.managedProperty().bind(multiLevel.levelSwitcher.visibleProperty());
        var environmentOverlay = encounter.createOverlay();
        environmentOverlay.controls().forEach(dmControlVisibility::register);
        // The statblock below the pill never reaches past the map's lower edge.
        environmentOverlay.bindMaxPanelHeight(center.heightProperty().subtract(90));
        mapTopLeft = new HBox(8, multiLevel.levelSwitcher, environmentOverlay);
        mapTopLeft.setPickOnBounds(false);
        mapTopLeft.setAlignment(Pos.TOP_LEFT);
        mapTopLeft.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(mapTopLeft, Pos.TOP_LEFT);
        StackPane.setMargin(mapTopLeft, new Insets(10));
        onlineMaps.onlineMapControls = onlineMaps.createOnlineMapControls();
        onlineMaps.updateOnlineMapControls();
        center.getChildren().addAll(chip, topBanners, mapTopLeft, controlsRegion);
        addOnlineOverlays(center, controlsRegion);
        // The open environment statblock reaches down past the connected players list and must stay readable above it.
        mapTopLeft.toFront();
        center.getChildren().add(indicators.createBrushSizeLabel());
        remoteMaps.remoteTransferOverlay = new RemoteTransferOverlay();
        center.getChildren().add(remoteMaps.remoteTransferOverlay);
        if (audioControls != null && Tuning.AUDIO_ENABLED.get()) {
            center.getChildren().add(audioControls.overlayLayer());
        }
        mapView.bindLayerSizes(center);
        return center;
    }

    /** The paused-online-play and unlocked-image-layer banners, which take no space while hidden. */
    private VBox createTopBanners() {
        HBox imageUnlockBanner = imageLayers.createImageUnlockBanner();
        onlinePausedBanner = onlinePlay.createOnlinePausedBanner();
        for (Region banner : List.of(onlinePausedBanner, imageUnlockBanner)) {
            banner.managedProperty().bind(banner.visibleProperty());
        }
        VBox topBanners = new VBox(6, onlinePausedBanner, imageUnlockBanner);
        topBanners.setAlignment(Pos.TOP_CENTER);
        topBanners.setPickOnBounds(false);
        topBanners.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(topBanners, Pos.TOP_CENTER);
        StackPane.setMargin(topBanners, new Insets(58, 0, 0, 0));
        return topBanners;
    }

    /**
     * Fear, connected players and countdowns of online play; countdowns sit left of the DM controls, with the live Reaction Roll,
     * Group Action Roll and Tag Team Roll windows below them.
     */
    private void addOnlineOverlays(StackPane center, Region controlsRegion) {
        fearOverlay = new FearOverlay(delta -> {
            if (onlineController != null) onlineController.adjustFear(delta);
        }, () -> {
            if (onlineController != null) onlineController.endScene();
        }, () -> {
            if (onlineController != null) onlineController.newSession();
        }, () -> {
            if (onlineController != null) onlineController.restFear(false);
        }, () -> {
            if (onlineController != null) onlineController.restFear(true);
        });
        fearOverlay.setLeadingControls(onlineMaps.onlineMapControls);
        center.getChildren().add(fearOverlay);
        connectedPlayersOverlay = new ConnectedPlayersOverlay();
        StackPane.setAlignment(connectedPlayersOverlay, Pos.BOTTOM_LEFT);
        // Same left margin as the party strip above it; the strip's height leaves room for this list.
        StackPane.setMargin(connectedPlayersOverlay, new Insets(0, 0, 24, 10));
        center.getChildren().add(connectedPlayersOverlay);
        fearOverlay.onReservedHeightChanged(() -> {
            if (flyoutRelayout != null) flyoutRelayout.run();
        });
        countdownOverlay = new CountdownOverlay(onlinePlay::createCountdown,
                (id, delta) -> onlinePlay.editCountdown(() -> onlineController.stepCountdown(id, delta)),
                id -> onlinePlay.editCountdown(() -> onlineController.deleteCountdown(id)));
        tagTeamOverlay = new TagTeamOverlay();
        groupActionOverlay = onlinePlay.createGroupActionOverlay();
        reactionRollOverlay = onlinePlay.createReactionRollOverlay();
        VBox rightColumn = new VBox(8, countdownOverlay, reactionRollOverlay, groupActionOverlay, tagTeamOverlay);
        rightColumn.setAlignment(Pos.TOP_RIGHT);
        rightColumn.setPickOnBounds(false);
        rightColumn.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(rightColumn, Pos.TOP_RIGHT);
        rightColumn.translateXProperty().bind(controlsRegion.widthProperty().add(20).negate());
        StackPane.setMargin(rightColumn, new Insets(10, 0, 0, 0));
        center.getChildren().add(rightColumn);
        dmControlVisibility.register("online.countdowns.add", countdownOverlay.addButton());
    }

    /** Creates the local control API with every DM control and the extra buttons, and its URL menus. */
    private void registerApiControls() {
        extraApiControls.put("maps.previous", mapBrowser.previousMapButton());
        controlApi = new DmControlApi(dmControlVisibility);
        extraApiControls.forEach(controlApi::add);
        controlApi.replaceGroup("online.countdowns", countdownOverlay.apiControls());
        controlApi.attachUrlMenus(localApi::baseUrl, this::status);
        mapBrowser.setApiUrlProvider(localApi::mapApiUrl);
        controls.applyApiUrlOptionVisibility();
    }

    /** The scene sized to the usable screen area, so small displays never get an oversized window. */
    private Scene createScene(BorderPane root) {
        // Leave room for window decorations.
        Rectangle2D screenArea = Screen.getPrimary().getVisualBounds();
        double initialWidth = Math.min(Tuning.DM_WINDOW_WIDTH.get(), screenArea.getWidth() - 16);
        double initialHeight = Math.min(Tuning.DM_WINDOW_HEIGHT.get(), screenArea.getHeight() - 40);
        Scene scene = new Scene(root, initialWidth, initialHeight, Color.BLACK);
        scene.getStylesheets().add(Icons.STYLESHEET);
        sceneInput.install(scene);
        return scene;
    }

    /**
     * Closing the window saves the players' map and pending changes, closes the other windows and stops the remote
     * sessions before the application exits. It waits while a file operation runs during online play.
     */
    private void onCloseRequest(WindowEvent event) {
        event.consume();
        if (stopping) {
            return;
        }
        if (state.isIoBusy() && onlineController != null && onlineController.running()) {
            status("Wait for the current file operation before closing.");
            return;
        }
        if (!onlineMaps.onlinePlayerMaps.isEmpty()) {
            try {
                onlineMaps.saveOnlinePlayerMap();
            } catch (IOException | RuntimeException ex) {
                onlineMaps.reportOnlineMapFailure("Could not save the players' map", ex);
                return;
            }
        }
        stopping = true;
        LOG.info("Closing application window; saving pending changes and stopping services.");
        autoSave.saveOnExit();
        diagnostics.hide();
        if (handoutWindow != null) {
            handoutWindow.close();
        }
        if (audioControls != null) {
            audioControls.shutdown();
        }
        playerWindow.closePlayerWindow();
        remoteSession.stopRemoteSessions().whenComplete((unused, failure) -> Platform.runLater(() -> {
            if (failure != null) {
                LOG.warn("Remote session cleanup failed while closing the application.", failure);
            }
            Platform.exit();
        }));
    }

    /**
     * Leaving the window ends gestures and autosaves; returning picks up settings edited by hand in the meantime.
     */
    private void windowFocusChanged(boolean focused) {
        if (!focused) {
            fogEditing.roomHidePreview = false;
            groupSelection.finishNudge();
            playerViewport.finishPlayerViewportDrag();
            autoSave.autoSaveIfDirty();
        } else if (preferences.pollExternalChange()) {
            // The reload already applied tuning values and texture settings edited by hand.
            controls.applySectionVisibility();
            playerWindow.applyPlayerGridSetting();
            atmosphere.syncWeatherIndoorsToggle();
            controls.applyApiUrlOptionVisibility();
            synchronizeAudioControls();
            status("Settings reloaded from " + preferences.getFile().getFileName()
                    + " (entries marked 'Restart required' apply after a restart)");
            localApi.applySettings();
        }
    }

    @Override
    public void stop() {
        LOG.info("Application stopping.");
        stopping = true;
        if (sessionPanel != null) {
            sessionPanel.dispose();
        }
        remoteSession.stopRemoteSessions();
        if (onlineController != null) {
            onlineController.stop();
        }
        remoteWorkspace.endRemoteReplica();
        remoteHosting.endRemoteWorkspace();
        if (remoteSession.remoteSessionWorker != null) {
            remoteSession.remoteSessionWorker.shutdown();
        }
        imageImport.cancelImageAdds();
        mapSession.stopPrefetch();
        multiLevel.levelPreviews.close();
        localApi.close();
        WorkScheduler.shutdownShared();
        LOG.info("Application stopped.");
    }

    /** The recent handouts store next to the settings file, like the map and audio libraries. */
    static RecentHandouts openRecentHandouts(Path settingsFile) {
        return new RecentHandouts(AppSettings.resolveConfiguredFolder(settingsFile, RecentHandouts.DEFAULT_FOLDER,
                RecentHandouts.DEFAULT_FOLDER));
    }

    void openHandoutWindow(Stage owner) {
        if (remoteHandoutLibrary != null && remoteHandoutLibrary.store() == null) {
            status("Preparing host recent handouts; open the board again when preparation finishes.");
            return;
        }
        ensureHandoutWindow(owner);
        LOG.info("Opening the handout window");
        if (replicaLinks.handouts != null) replicaLinks.handouts.retryDownload();
        handoutWindow.show();
    }

    void ensureHandoutWindow(Stage owner) {
        if (handoutWindow == null) {
            handoutWindow = new HandoutWindow(owner, appIcons(), playerWindow::playerOutputVisible,
                    this::handoutsChanged, this::handoutsChanged,
                    remoteWorkspace.remoteWorkspaceReplica != null ? null : remoteHandoutLibrary != null
                            ? remoteHandoutLibrary.store() : openRecentHandouts(preferences.getFile()));
            if (remoteWorkspace.remoteWorkspaceReplica != null) {
                handoutWindow.remoteStatus(true, "Loading host handouts...");
                handoutWindow.remoteFilePaste(files -> replicaLinks.handouts.pasteFiles(
                        files.stream().map(File::toPath).toList()));
                handoutWindow.remoteRecents(id -> replicaLinks.handouts.recent(RemoteHandouts.Operation.ADD_RECENT, id),
                        id -> replicaLinks.handouts.recent(RemoteHandouts.Operation.REMOVE_RECENT, id));
            }
        }
    }

    /** Handouts changed locally: shared with the remote client or host; package-private for tests. */
    void handoutsChanged() {
        lastInputNanos = System.nanoTime();
        if (remoteHandoutHost != null) remoteHandoutHost.changed();
        if (replicaLinks.handouts != null && !handoutWindow.isRemoteReadOnly()) replicaLinks.handouts.changed(handoutWindow.snapshot());
    }

    void renderDm() {
        mapView.render();
    }

    void switchProject(DmProject next, Path file) {
        switchProject(next, file, null);
    }

    /** Makes {@code next} the open map; see {@link MapActivation#activate}. */
    void switchProject(DmProject next, Path file, MapSessionController.LevelContext level) {
        mapActivation.activate(next, file, level);
    }

    /** Map library folder: setting library.folder, default 'dmmap-projects' beside the audio library. */
    private Path resolveProjectsRoot() {
        return AppSettings.resolveConfiguredFolder(AppSettings.resolveFile(), Tuning.LIBRARY_FOLDER.get(),
                "dmmap-projects");
    }

    @Override
    public void status(String text) {
        LOG.info("{}", text);
        showStatus(text);
    }

    /**
     * Shows a status text that is guidance or progress, not an event (a tool's usage hint, a busy message, the auto-save
     * time); it is logged at DEBUG only, so the log keeps to what happened.
     */
    public void statusDetail(String text) {
        LOG.debug("{}", text);
        showStatus(text);
    }

    @Override
    public void statusFailure(String text, Throwable failure) {
        LOG.warn("{}", text, failure);
        showStatus(text);
    }

    /**
     * Shows the progress of the running background file operation in the status bar (a negative fraction is
     * indeterminate); the bar hides when the operation ends. Ignored when no operation runs.
     */
    void statusProgress(double fraction, String text) {
        if (!state.isIoBusy()) {
            return;
        }
        status(text);
        statusBarView.showProgress(fraction);
    }

    private void showStatus(String text) {
        statusBarView.show(text);
    }

    void attachAudioControls() {
        if (audioControls == null) return;
        if (mapCenter != null && !mapCenter.getChildren().contains(audioControls.overlayLayer())) {
            mapCenter.getChildren().add(audioControls.overlayLayer());
        }
        if (applicationStatusBar != null) {
            if (audioStatusSection == null) {
                audioStatusSection = new HBox(audioControls.statusBarGroup());
                audioStatusSection.getStyleClass().add("status-audio-section");
                applicationStatusBar.getChildren().add(audioStatusSection);
            }
            audioStatusSection.setVisible(Tuning.AUDIO_ENABLED.get());
            audioStatusSection.setManaged(Tuning.AUDIO_ENABLED.get());
        }
        audioControls.setApiControlsChangedHandler(controls::registerAudioApiControls);
        controls.registerAudioApiControls();
    }

    void synchronizeAudioControls() {
        if (preferences.usesHostSettings()) {
            if (audioControls != null) attachAudioControls();
            return;
        }
        if (Tuning.AUDIO_ENABLED.get() && audioControls == null) {
            audioControls = new AudioControls(preferences, () -> primaryStage);
        } else if (!Tuning.AUDIO_ENABLED.get() && audioControls != null) {
            audioControls.shutdown();
            if (mapCenter != null) mapCenter.getChildren().remove(audioControls.overlayLayer());
            if (applicationStatusBar != null && audioStatusSection != null) applicationStatusBar.getChildren().remove(audioStatusSection);
            audioControls = null;
            audioStatusSection = null;
            controls.registerAudioApiControls();
        }
        if (audioControls != null) {
            audioControls.applySettings();
            attachAudioControls();
        }
    }

    /** A DM Link client plays the host's audio: remote-only controls when audio is off locally. */
    void beginRemoteAudio(RemoteOperationLink operations) {
        if (audioControls == null) {
            audioControls = AudioControls.remoteReplica(preferences, () -> primaryStage, operations);
            remoteOnlyAudioControls = true;
        } else audioControls.beginRemote(operations);
        audioControls.setRemoteStatusHandler(this::status);
        attachAudioControls();
    }

    /** Ends the host's audio: remote-only controls are shut down, local ones return to local playback. */
    void endRemoteAudio() {
        if (audioControls == null) return;
        audioControls.endRemote();
        if (remoteOnlyAudioControls) {
            audioControls.shutdown();
            if (mapCenter != null) mapCenter.getChildren().remove(audioControls.overlayLayer());
            if (applicationStatusBar != null && audioStatusSection != null) applicationStatusBar.getChildren().remove(audioStatusSection);
            audioControls = null;
            audioStatusSection = null;
            controls.registerAudioApiControls();
            remoteOnlyAudioControls = false;
        } else attachAudioControls();
    }

    /** Stops local music and effects and closes the audio overlay. */
    void stopLocalAudio() {
        if (audioControls != null) {
            audioControls.engine().stopMusic();
            audioControls.engine().stopAllEffects();
            audioControls.closeOverlay();
        }
    }

    /** Closes the local handout window and keeps it while the host's handouts are shown. */
    void retainLocalHandoutWindow() {
        if (handoutWindow != null) {
            handoutWindow.close();
        }
        retainedLocalHandoutWindow = handoutWindow;
        handoutWindow = null;
    }

    /** Closes the host's handout window and makes the retained local one the handout window again. */
    void restoreLocalHandoutWindow() {
        if (handoutWindow != null) handoutWindow.close();
        handoutWindow = retainedLocalHandoutWindow;
        retainedLocalHandoutWindow = null;
    }

    /** Applies settings changed by the DM Link host, or by this host for its client, to the controls and audio. */
    void refreshRemoteSettings() {
        SettingsWindow.refresh(preferences);
        controls.applySectionVisibility();
        playerWindow.applyPlayerGridSetting();
        atmosphere.syncWeatherIndoorsToggle();
        controls.applyApiUrlOptionVisibility();
        playerWindow.refreshPlayerScreenSelector();
        boolean wasSyncing = controlsSync.active;
        controlsSync.active = true;
        try {
            if (playerControls.screenInchesSpinner != null) playerControls.screenInchesSpinner.getValueFactory().setValue(playerWindow.loadScreenDiagonal());
            if (playerControls.tileInchesSpinner != null) playerControls.tileInchesSpinner.getValueFactory().setValue(
                    prefs.get(AppPreferences.TILE_INCHES));
        } finally {
            controlsSync.active = wasSyncing;
        }
        synchronizeAudioControls();
    }

    void updateWorkspaceLighting() {
        if (remoteWorkspace.remoteWorkspaceReplica == null) {
            lightingEngine.update(state.getProject());
        } else {
            lightingEngine.updateReplica(state.getProject());
        }
    }

    /** Ends gestures that must not straddle an undo or redo step. */
    void finishGesturesForHistory() {
        if (state.getActiveTool() == EditorTool.WALL_DRAW) {
            wallEditing.draftWall = null;
        }
        groupSelection.finishNudge();
        playerViewport.finishPlayerViewportDrag();
        textEditing.commitTextEdit();
    }

    /** The players' physical dice replayed on the DM view and the player screen, with their sounds. */
    final DmDice dice = new DmDice();

    // Collaborators that hold parts of the editor. Declared last: they may read the fields above while constructed.
    final DmMapView mapView = new DmMapView(this);
    final EditingContext editing = new EditingContext(state, editorHistory, renderer, mapView, pointer,
            new MapContextMenu(mapView), this);
    final SessionContext session = new SessionContext(state, editorHistory, background, projectService, this,
            ControllerHosts.workspace(this));
    final PlayerWindowController playerWindow = new PlayerWindowController(session, renderer, pointer, prefs,
            playerControls, controlsSync, ControllerHosts.playerWindow(this));
    final ImageLayerImport imageImport = new ImageLayerImport(this);
    final ImageLayerEditing imageLayers = new ImageLayerEditing(editing, EditingHosts.imageLayers(this));
    final WallPortalEditing wallEditing = new WallPortalEditing(editing, EditingHosts.walls(this));
    final OverlayEditing overlayEditing = new OverlayEditing(editing, brushSize, overlayControls, controlsSync);
    final TextEditing textEditing = new TextEditing(editing, prefs, textControls, controlsSync,
            EditingHosts.text(this));
    final LightEditing lightEditing = new LightEditing(editing, lightingEngine, EditingHosts.lights(this));
    final CharacterLights characterLights = new CharacterLights(editing, lightEditing,
            EditingHosts.characterLights(this));
    final TokenEditing tokenEditing = new TokenEditing(editing, lightEditing, textEditing,
            EditingHosts.tokens(this));
    final GroupSelection groupSelection = new GroupSelection(editing, tokenEditing, lightEditing, textEditing,
            overlayEditing, imageLayers, EditingHosts.groupSelection(this));
    final SelectionClipboard clipboard = new SelectionClipboard(editing, groupSelection, tokenEditing, lightEditing,
            textEditing, overlayEditing);
    final RemoteHostSaving remoteSave = new RemoteHostSaving(this, ControllerHosts.remoteSave(this));
    final MapSessionController mapSession = new MapSessionController(session, remoteSave, playerWindow, mapView,
            textEditing, groupSelection, imageLayers, new MapLoadingOverlay(() -> mapCenter),
            ControllerHosts.mapSession(this));
    final AutoSave autoSave = new AutoSave(this, mapSession);
    final MultiLevelController multiLevel = new MultiLevelController(session, mapSession, playerWindow, textEditing,
            mapView, extraApiControls, ControllerHosts.multiLevel(this));
    final RemoteSessionCoordinator remoteSession = new RemoteSessionCoordinator(this);
    final RemoteMapOperations remoteMaps = new RemoteMapOperations(this);
    final RemoteEditGuard remoteGuard = new RemoteEditGuard(groupSelection, textEditing, overlayEditing,
            overlayControls, RemoteHosts.guard(this));
    final RemoteContext remote = new RemoteContext(state, editorHistory, projectService, lightingEngine, renderer,
            this, preferences, remoteGuard);
    final RemoteWorkspaceHosting remoteHosting = new RemoteWorkspaceHosting(remote, playerWindow, groupSelection,
            textEditing, RemoteHosts.hosting(this));
    final ReplicaLinks replicaLinks = new ReplicaLinks(preferences, this, remoteSession, remoteMaps, remoteSave,
            playerWindow, RemoteHosts.links(this));
    final RemoteWorkspaceCoordinator remoteWorkspace = new RemoteWorkspaceCoordinator(remote, pointer,
            new RemoteWorkspaceCoordinator.Editors(imageLayers, wallEditing, overlayEditing, textEditing, tokenEditing,
                    lightEditing, groupSelection),
            playerWindow, imageImport, multiLevel, remoteSession, remoteMaps, remoteSave, remoteHosting, replicaLinks,
            new LocalWorkspaceRetention(remote, pointer, playerWindow, mapSession, multiLevel, historyControls,
                    toolToggles, playerControls, RemoteHosts.localWorkspace(this)),
            historyControls, RemoteHosts.workspace(this));
    final OnlineMapCoordinator onlineMaps = new OnlineMapCoordinator(state, this, projectService, mapSession,
            dmControlVisibility, ControllerHosts.onlineMaps(this));
    final OnlinePlayController onlinePlay = new OnlinePlayController(this);
    final EncounterController encounter = new EncounterController(this);
    final PlayerViewportDragging playerViewport = new PlayerViewportDragging(this);
    final FogEditing fogEditing = new FogEditing(editing, brushSize, textEditing, () -> this.controls.syncControlsFromProject());
    final DmCanvasController canvas = new DmCanvasController(this);
    final AtmosphereControls atmosphere = new AtmosphereControls(this);
    final ControlsPanel controls = new ControlsPanel(this);
    final LibraryActions library = new LibraryActions(this);
    final OnlineMeasuring measuring = new OnlineMeasuring(this);
    final MapDropTarget mapDrops = new MapDropTarget(this);
    final MapToolIndicators indicators = new MapToolIndicators(state, new MapToolIndicators.Host() {
        @Override
        public Canvas mapCanvas() {
            return mapView.dmCanvas;
        }

        @Override
        public boolean laserPointerActive() {
            return pointer.laserToolActive;
        }

        @Override
        public boolean pingArmed() {
            return pointer.pingArmed;
        }

        @Override
        public boolean measuring() {
            return measuring.measureMode != null;
        }
    });
    final RenderDiagnostics diagnostics = new RenderDiagnostics();
    final FrameLoop frameLoop = new FrameLoop(this);
    final DmSceneInput sceneInput = new DmSceneInput(this);
    final LocalApiHosting localApi = new LocalApiHosting(this);
    final ApplicationStatusBar statusBarView = new ApplicationStatusBar(this);
    final MapActivation mapActivation = new MapActivation(this);
}
