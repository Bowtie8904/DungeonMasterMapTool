package dmmt;

import dmmt.api.DmControlApi;
import dmmt.app.BackgroundRunner;
import dmmt.app.LocalApiRoutes;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorTool;
import dmmt.api.LocalApiServer;
import dmmt.lighting.LightingEngine;
import dmmt.model.DmProject;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.remote.RemoteSettingsLink;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemotePlayerLink;
import dmmt.remote.RemoteHandoutSession;
import dmmt.remote.RemoteHandoutLink;
import dmmt.remote.RemoteSaveLink;
import dmmt.remote.RemoteHandouts;
import dmmt.ui.RemoteSessionPanel;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.PerformanceMode;
import dmmt.service.Dd2vttImportService;
import dmmt.service.DuplicateCheckService;
import dmmt.service.FogService;
import dmmt.service.MapRotationService;
import dmmt.service.MapLibraryService;
import dmmt.service.ProjectService;
import dmmt.service.Tuning;
import dmmt.ui.AudioControls;
import dmmt.ui.ControlSection;
import dmmt.ui.ControlVisibility;
import dmmt.ui.HandoutWindow;
import dmmt.ui.RecentHandouts;
import dmmt.ui.Icons;
import dmmt.ui.MapBrowser;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Rectangle2D;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Tooltip;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleButton;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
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
import java.util.UUID;
import dmmt.log.Log;
import dmmt.service.AppSettings;
import dmmt.online.ActorTokenArtwork;
import dmmt.online.Campaign;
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
import dmmt.ui.HandoutsPanel;
import dmmt.ui.LinkOpener;
import dmmt.ui.OnlinePlayPanel;
import dmmt.ui.PartyDock;
import dmmt.ui.RemoteTransferOverlay;
import dmmt.ui.TokenBrowser;
import java.util.stream.IntStream;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.scene.Node;
import javafx.scene.control.OverrunStyle;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;

/**
 * The desktop application: builds the DM window, runs the render loop and wires the parts of the editor.
 *
 * <p>The open map, its files, the active tool and the selection live in {@link EditorState}; undo and redo in
 * {@link EditorHistory}. Each area of the editor is a collaborator declared at the end of this class (player window,
 * map session, editing of walls, overlays, text, tokens and lights, group selection, canvas input, controls, library,
 * remote workspace and online play). Collaborators reach shared parts through this class's package-private members.
 * Everything here runs on the JavaFX application thread unless a method says otherwise.
 */
public class DungeonMasterMapToolApplication extends Application {
    static final Log LOG = Log.of(DungeonMasterMapToolApplication.class);
    static final String PREF_PLAYER_SCREEN_INDEX = "player.screenIndex";
    static final String PREF_SCREEN_DIAGONAL_PREFIX = "player.screenDiagonalInches.";
    static final String PREF_TILE_INCHES = "player.tileInches";
    static final String PREF_PLAYER_SHOW_GRID = "player.showGrid";
    static final String PREF_FPS_TARGET = "render.targetFps";
    static final String PREF_FPS_ANIMATION = "render.animationFps";
    static final String PREF_FPS_IDLE = "render.idleFps";
    private static final String PREF_SIDEBAR_VISIBLE = "ui.sidebarVisible";
    static final String PREF_PARTY_PINNED = "ui.party.pinned";
    static final String PREF_PARTY_SHOW_DISABLED = "ui.party.showDisabled";
    static final String PREF_LIBRARY_LAST_TAB = "ui.library.lastTab";
    static final String PREF_ONLINE_LAST_CAMPAIGN = "online.lastCampaign";
    static final String PREF_ONLINE_RESTORE_LAST_CAMPAIGN = "online.restoreLastCampaign";
    private static final String PREF_PERFORMANCE_MODE = "ui.performanceMode";
    static final String PREF_LIGHT_FLICKER = "ui.lightFlicker";
    static final String PREF_EFFECT_ANIMATIONS = "ui.effectAnimations";
    static final String PREF_FOG_CELLS_PER_GRID = "fog.cellsPerGrid";
    static final String PREF_FOG_SOFTNESS = "fog.softness";
    static final String PREF_FOG_FADE = "fog.fadeAnimation";
    static final String PREF_AUTOSAVE_ENABLED = "autosave.enabled";
    static final String PREF_AUTOSAVE_MINUTES = "autosave.minutes";
    private static final String APP_ICON_RESOURCE = "/dmmt/icon.png";
    static List<Image> appIcons;

    /** Loaded first: it applies the tuning values that the field initializers below already read. */
    final AppSettings preferences = AppSettings.load();
    final ProjectService projectService = new ProjectService();
    /** The open map, its files, the active tool and the selection; package-private for tests. */
    final EditorState state = new EditorState();
    LocalApiServer localApiServer;
    DmControlApi controlApi;
    RemoteOperationLink remoteOperationLink;
    RemoteMaps remoteMapsHost;
    HBox applicationStatusBar;
    HBox audioStatusSection;
    boolean remoteOnlyAudioControls;
    RemoteSettingsLink remoteSettingsLink;
    RemotePlayerLink remotePlayerLink;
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

    Canvas dmBaseCanvas;
    Canvas dmCanvas;
    Canvas dmForegroundCanvas;
    Canvas dmFogCanvas;
    Label statusLabel;
    Label playerOutputLabel;
    private Tooltip statusTooltip;
    ComboBox<String> playerScreenSelector;
    Stage primaryStage;
    MapLibraryService mapLibrary;
    MapBrowser mapBrowser;
    TokenBrowser tokenBrowser;
    ToggleButton sidebarToggle;
    final TokenLibraryService tokenLibrary = TokenLibraryService.configured();
    HBox onlinePausedBanner;
    FearOverlay fearOverlay;
    ConnectedPlayersOverlay connectedPlayersOverlay;
    CountdownOverlay countdownOverlay;
    /** The DM chat: the browser chat page in a WebView. */
    DmChatView chatView;
    Runnable flyoutRelayout;
    ControlSection chatSection;

    /** Typing goes to embedded browser content (compendium, sheets, chat): map shortcuts must not react. */
    private boolean embeddedContentHasFocus(Scene scene) {
        return compendiumWindow.containsFocus() || onlinePlay.characterSheetHasFocus()
                || chatView != null && chatView.containsFocus(scene);
    }
    HandoutsPanel handoutsPanel;
    final CompendiumWindow compendiumWindow = new CompendiumWindow();

    final DoubleProperty brushSize = new SimpleDoubleProperty(Tuning.BRUSH_DEFAULT.get());
    boolean showPlayerGrid = preferences.getBoolean(PREF_PLAYER_SHOW_GRID, false);
    boolean showScaleTestSquare;
    HandoutWindow handoutWindow;
    HandoutWindow retainedLocalHandoutWindow;
    RemoteHandoutSession remoteHandoutHost;
    RemoteHandoutLink remoteHandoutLink;
    RemoteSaveLink remoteSaveLink;
    boolean remoteSaveQueued;
    UUID remoteSaveContext;
    RemoteHandoutLibrary remoteHandoutLibrary;
    StackPane mapCenter;
    Region dmControls;
    AudioControls audioControls;
    final ControlVisibility dmControlVisibility = new ControlVisibility();
    StackPane loadingOverlay;
    long lastInputNanos = System.nanoTime();
    boolean dmHoverPending;

    /** Package-private for tests. */
    final EditorHistory editorHistory = new EditorHistory(() -> state.getProject(), lightingEngine, new EditorHistory.Host() {
        @Override
        public boolean remoteReplica() {
            return remoteWorkspace.remoteWorkspaceReplica != null;
        }

        @Override
        public boolean remoteEditsReady() {
            return remoteWorkspace.remoteEditsReady();
        }

        @Override
        public void requestReplicaCommit(String label) {
            remoteWorkspace.requestReplicaCommit(label);
        }

        @Override
        public void changeRemoteHistory(RemoteWorkspaceAuthority.Operation operation) {
            remoteWorkspace.changeRemoteHistory(operation);
        }

        @Override
        public void finishGestures() {
            finishGesturesForHistory();
        }

        @Override
        public void finishNudge() {
            groupSelection.finishNudge();
        }

        @Override
        public void status(String text) {
            DungeonMasterMapToolApplication.this.status(text);
        }

        @Override
        public boolean wallLayerVisible() {
            return renderer.isWallLayerVisible();
        }

        @Override
        public boolean applyingRemoteWorkspace() {
            return remoteWorkspace.applyingRemoteWorkspace;
        }

        @Override
        public void requestRemoteWorkspaceCommit() {
            remoteWorkspace.requestRemoteWorkspaceCommit();
        }

        @Override
        public void updateWorkspaceLighting() {
            DungeonMasterMapToolApplication.this.updateWorkspaceLighting();
        }
    });

    /** Package-private for tests. */
    final LocalApiRoutes localApiRoutes = new LocalApiRoutes(state, new LocalApiRoutes.Host() {
        @Override
        public DmControlApi controlApi() {
            return controlApi;
        }

        @Override
        public MapLibraryService mapLibrary() {
            return mapLibrary;
        }

        @Override
        public String baseUrl() {
            return localApiBaseUrl();
        }

        @Override
        public boolean remoteReplica() {
            return remoteWorkspace.remoteWorkspaceReplica != null;
        }

        @Override
        public boolean gestureInProgress() {
            return canvas.canvasMouseDown || fogEditing.fogDragging;
        }

        @Override
        public void finishNudge() {
            groupSelection.finishNudge();
        }

        @Override
        public void markInput() {
            lastInputNanos = System.nanoTime();
        }

        @Override
        public void commitTextEdit() {
            textEditing.commitTextEdit();
        }

        @Override
        public boolean hasContent(DmProject project) {
            return mapSession.hasContent(project);
        }

        @Override
        public void switchToMap(Path file, String levelId) {
            mapSession.switchToMap(file, levelId);
        }

        @Override
        public Path openMapFile() {
            return mapSession.openMapFile();
        }

        @Override
        public boolean playerFrozen() {
            return playerWindow.frozenPlayerProject != null;
        }

        @Override
        public String mapDisplayName(Path file) {
            return MapBrowser.displayName(file);
        }

        @Override
        public void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label)
                throws IOException {
            lightEditing.setCharacterLight(lightId, settings, label);
        }
    });

    final BackgroundRunner background = new BackgroundRunner(state, new BackgroundRunner.Host() {
        @Override
        public boolean remoteReplica() {
            return remoteWorkspace.remoteWorkspaceReplica != null;
        }

        @Override
        public void ioBusyChanged() {
            onlineMaps.updateOnlineMapControls();
        }

        @Override
        public void status(String text) {
            DungeonMasterMapToolApplication.this.status(text);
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

    @Override
    public void start(Stage stage) {
        this.primaryStage = stage;
        LinkOpener.install(getHostServices());
        FogService.setCellsPerGrid(preferences.getInt(PREF_FOG_CELLS_PER_GRID, FogService.DEFAULT_CELLS_PER_GRID));
        CanvasMapRenderer.setFogSoftness(preferences.getDouble(PREF_FOG_SOFTNESS, CanvasMapRenderer.DEFAULT_FOG_SOFTNESS));
        CanvasMapRenderer.setFogFadeEnabled(preferences.getBoolean(PREF_FOG_FADE, true));
        CanvasMapRenderer.setTextQuarterTurns(Math.floorDiv(preferences.getInt(TextEditing.PREF_TEXT_ROTATION, 0), 90));
        frameLoop.loadFrameRates();
        state.setProject(DmProject.builder().build());
        startupProjectId = state.getProject().getId();
        state.getProject().getMap().setSourceType("custom");
        Path libraryRoot = resolveProjectsRoot();
        mapLibrary = new MapLibraryService(libraryRoot, projectService);
        duplicateCheckService = new DuplicateCheckService(mapLibrary, projectService);

        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-root");

        StackPane center = mapView.createLayerStack();
        mapCenter = center;
        Region controlsRegion = controls.createControlsPanel(stage);
        dmControls = controlsRegion;
        StackPane.setAlignment(controlsRegion, Pos.TOP_RIGHT);
        StackPane.setMargin(controlsRegion, new Insets(10));
        HBox chip = indicators.createToolChip();
        StackPane.setAlignment(chip, Pos.TOP_CENTER);
        StackPane.setMargin(chip, new Insets(12, 0, 0, 0));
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
        multiLevel.levelSwitcher = multiLevel.createLevelSwitcher();
        StackPane.setAlignment(multiLevel.levelSwitcher, Pos.TOP_LEFT);
        StackPane.setMargin(multiLevel.levelSwitcher, new Insets(10));
        onlineMaps.onlineMapControls = onlineMaps.createOnlineMapControls();
        onlineMaps.updateOnlineMapControls();
        center.getChildren().addAll(chip, topBanners, multiLevel.levelSwitcher, controlsRegion);
        fearOverlay = new FearOverlay(delta -> {
            if (onlineController != null) onlineController.adjustFear(delta);
        }, () -> {
            if (onlineController != null) onlineController.endScene();
        }, () -> {
            if (onlineController != null) onlineController.newSession();
        });
        fearOverlay.setLeadingControls(onlineMaps.onlineMapControls);
        center.getChildren().add(fearOverlay);
        connectedPlayersOverlay = new ConnectedPlayersOverlay();
        StackPane.setAlignment(connectedPlayersOverlay, Pos.BOTTOM_LEFT);
        StackPane.setMargin(connectedPlayersOverlay, new Insets(0, 0, 24, 25));
        center.getChildren().add(connectedPlayersOverlay);
        fearOverlay.onReservedHeightChanged(() -> {
            if (flyoutRelayout != null) flyoutRelayout.run();
        });
        countdownOverlay = new CountdownOverlay(onlinePlay::createCountdown,
                (id, delta) -> onlinePlay.editCountdown(() -> onlineController.stepCountdown(id, delta)),
                id -> onlinePlay.editCountdown(() -> onlineController.deleteCountdown(id)));
        StackPane.setAlignment(countdownOverlay, Pos.TOP_RIGHT);
        countdownOverlay.translateXProperty().bind(controlsRegion.widthProperty().add(20).negate());
        StackPane.setMargin(countdownOverlay, new Insets(10, 0, 0, 0));
        center.getChildren().add(countdownOverlay);
        dmControlVisibility.register("online.countdowns.add", countdownOverlay.addButton());
        center.getChildren().add(indicators.createBrushSizeLabel());
        remoteMaps.remoteTransferOverlay = new RemoteTransferOverlay();
        center.getChildren().add(remoteMaps.remoteTransferOverlay);
        if (audioControls != null && Tuning.AUDIO_ENABLED.get()) {
            center.getChildren().add(audioControls.overlayLayer());
        }
        mapView.bindLayerSizes(center);
        root.setCenter(center);

        library.createLibrarySidebar();
        root.setLeft(leftColumn);

        statusLabel = new Label("Ready");
        statusLabel.setMinWidth(0);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        statusLabel.getStyleClass().add("status-message");
        statusTooltip = Icons.tooltip("Current application activity");
        statusLabel.setTooltip(statusTooltip);
        sidebarToggle = Icons.toggle(MaterialDesignD.DOCK_LEFT, "Show / hide the map and token libraries");
        sidebarToggle.setSelected(preferences.getBoolean(PREF_SIDEBAR_VISIBLE, true));
        sidebarToggle.selectedProperty().addListener((obs, was, visible) -> {
            root.setLeft(visible ? leftColumn : null);
            preferences.putBoolean(PREF_SIDEBAR_VISIBLE, visible);
        });
        if (!sidebarToggle.isSelected()) {
            root.setLeft(null);
        }
        ToggleButton performanceToggle = Icons.toggle(MaterialDesignS.SPEEDOMETER,
                "Performance mode — temporarily lowers shadow quality, map image detail and soft edges, freezes animations and flicker, "
                        + "and limits FPS. Your settings and maps are not changed.");
        performanceToggle.setSelected(preferences.getBoolean(PREF_PERFORMANCE_MODE, false));
        PerformanceMode.setEnabled(performanceToggle.isSelected());
        performanceToggle.selectedProperty().addListener((obs, was, on) -> {
            PerformanceMode.setEnabled(on);
            preferences.putBoolean(PREF_PERFORMANCE_MODE, on);
            status(on ? "Performance mode on." : "Performance mode off.");
        });
        ToggleButton diagnosticsToggle = diagnostics.createToggle();
        playerOutputLabel = new Label();
        playerOutputLabel.setMinWidth(Region.USE_PREF_SIZE);
        playerOutputLabel.getStyleClass().add("player-output-status");
        playerWindow.updatePlayerOutputStatus();
        Label activityHeading = new Label("Activity");
        activityHeading.getStyleClass().add("status-heading");
        Button settingsButton = Icons.button(MaterialDesignC.COG_OUTLINE, "Settings", controls::openSettings);
        extraApiControls.put("ui.library", sidebarToggle);
        extraApiControls.put("ui.performance", performanceToggle);
        extraApiControls.put("ui.diagnostics", diagnosticsToggle);
        extraApiControls.put("ui.settings", settingsButton);
        extraApiControls.put("maps.previous", mapBrowser.previousMapButton());
        controlApi = new DmControlApi(dmControlVisibility);
        extraApiControls.forEach(controlApi::add);
        controlApi.replaceGroup("online.countdowns", countdownOverlay.apiControls());
        controlApi.attachUrlMenus(this::localApiBaseUrl, this::status);
        mapBrowser.setApiUrlProvider(this::mapApiUrl);
        controls.applyApiUrlOptionVisibility();
        HBox statusBar = new HBox(sidebarToggle, performanceToggle, diagnosticsToggle, settingsButton, activityHeading,
                statusLabel, playerOutputLabel);
        applicationStatusBar = statusBar;
        HBox.setHgrow(statusLabel, Priority.ALWAYS);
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

        // Clamp to the usable screen area (minus room for window decorations) so small displays never get an oversized window.
        Rectangle2D screenArea = Screen.getPrimary().getVisualBounds();
        double initialWidth = Math.min(Tuning.DM_WINDOW_WIDTH.get(), screenArea.getWidth() - 16);
        double initialHeight = Math.min(Tuning.DM_WINDOW_HEIGHT.get(), screenArea.getHeight() - 40);
        Scene scene = new Scene(root, initialWidth, initialHeight, Color.BLACK);
        scene.getStylesheets().add(Icons.STYLESHEET);
        // Clicks inside the popup never reach this scene, so any click here is "outside" the menu.
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            groupSelection.finishNudge();
            lightEditing.hideLightMenu();
        });
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (embeddedContentHasFocus(scene)) return;
            if (onlineController == null || !onlineController.running()) return;
            KeyCode key = OnlinePlayController.onlinePauseKey();
            if (key == null || event.getCode() != key || event.isControlDown() || event.isAltDown()
                    || event.isShiftDown() || event.isMetaDown() || event.isShortcutDown()) {
                return;
            }
            if (scene.getFocusOwner() instanceof TextInputControl || textEditing.textEditor.isFocused()) return;
            onlineController.setPaused(!onlineController.paused());
            event.consume();
        });
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            int number = PartyDock.shortcutNumber(event.getCode());
            if (number == 0 || event.isControlDown() || event.isAltDown()
                    || event.isShiftDown() || event.isMetaDown()) return;
            if (embeddedContentHasFocus(scene)
                    || scene.getFocusOwner() instanceof TextInputControl || textEditing.textEditor.isFocused()) return;
            if (state.getActiveTool() != EditorTool.SELECT || canvas.laserToolActive || canvas.interactionInProgress()) return;
            if (onlinePanel == null) return;
            Node focus = scene.getFocusOwner();
            if (focus != dmCanvas && !onlinePanel.partyDock().containsFocus(focus)) return;
            if (onlinePanel.partyDock().activateNumberShortcut(number)) event.consume();
        });
        scene.setOnKeyPressed(event -> {
            if (embeddedContentHasFocus(scene)) return;
            if (event.isControlDown() && event.getCode() == KeyCode.S) {
                mapSession.handleSave();
                event.consume();
                return;
            }
            if (textEditing.textEditor.isFocused()) {
                return;
            }
            if (event.isControlDown() && event.getCode() == KeyCode.Z) {
                editorHistory.undo();
                event.consume();
                return;
            }
            if (event.isControlDown() && event.getCode() == KeyCode.Y) {
                editorHistory.redo();
                event.consume();
                return;
            }
            if (scene.getFocusOwner() instanceof TextInputControl) {
                return;
            }
            if (canvas.laserToolActive && event.getCode() != KeyCode.ESCAPE && event.getCode() != KeyCode.P
                    && event.getCode() != KeyCode.L) {
                return;
            }
            if ((event.getCode() == KeyCode.PAGE_UP || event.getCode() == KeyCode.PAGE_DOWN) && state.getMultiLevelFile() != null) {
                multiLevel.stepLevel(event.getCode() == KeyCode.PAGE_UP ? 1 : -1);
                event.consume();
                return;
            }
            if (event.isControlDown() && event.getCode() == KeyCode.C) {
                if (groupSelection.copySelection()) {
                    event.consume();
                }
                return;
            }
            if (event.isControlDown() && event.getCode() == KeyCode.V) {
                if (groupSelection.pasteSelection()) {
                    event.consume();
                }
                return;
            }
            if (event.getCode() == KeyCode.P) {
                canvas.setPingArmed(true);
                return;
            }
            if (event.getCode() == KeyCode.G && !event.isControlDown() && !event.isAltDown()
                    && !event.isShiftDown() && !event.isMetaDown() && onlinePanel != null
                    && onlinePanel.partyDock().isVisible()) {
                onlinePanel.partyDock().toggleOpen();
                event.consume();
                return;
            }
            if (event.getCode() == KeyCode.M && !event.isControlDown() && !event.isAltDown()
                    && !event.isShiftDown() && !event.isMetaDown()) {
                if (audioControls != null && Tuning.AUDIO_ENABLED.get()) {
                    audioControls.toggleOverlay();
                    event.consume();
                }
                return;
            }
            if (event.getCode() == KeyCode.L && !event.isControlDown() && !event.isAltDown() && !event.isMetaDown()) {
                canvas.setLaserToolActive(!canvas.laserToolActive);
                event.consume();
                return;
            }
            if (event.getCode() == KeyCode.ESCAPE) {
                if (audioControls != null && audioControls.closeOverlay()) {
                    event.consume();
                    return;
                }
                if (onlinePanel != null && onlinePanel.partyDock().close()) {
                    event.consume();
                    return;
                }
                canvas.cancelActiveTool();
            }
            if (event.getCode() == KeyCode.DELETE || event.getCode() == KeyCode.BACK_SPACE) {
                if (state.getSelectedMeasurementId() != null && onlineController != null && onlineController.server() != null) {
                    onlineController.server().measurements().stream().filter(m -> m.id().equals(state.getSelectedMeasurementId()))
                            .findFirst().ifPresent(m -> onlineController.server().dmMeasurement(m, true));
                    state.setSelectedMeasurementId(null);
                    renderDm();
                    event.consume();
                    return;
                }
                groupSelection.finishNudge();
                groupSelection.pruneGroup();
                if (!state.getGroupKeys().isEmpty()) {
                    groupSelection.deleteGroup();
                } else if (tokenEditing.findToken(state.getSelectedTokenId()) != null) {
                    tokenEditing.removeToken(state.getSelectedTokenId());
                } else if (textEditing.findTextBox(state.getSelectedTextId()) != null) {
                    textEditing.deleteSelectedText();
                } else if (overlayEditing.findOverlay(state.getSelectedOverlayId()) != null) {
                    overlayEditing.deleteSelectedOverlay();
                } else if (state.getSelectedLight() != null && lightEditing.findLightById(state.getSelectedLight().getId()) != null) {
                    lightEditing.removeLight(state.getSelectedLight().getId());
                } else if (state.getSelectedLayer() != null && !imageLayers.isImageLayerLocked()) {
                    imageLayers.deleteSelectedLayer();
                }
                event.consume();
            }
        });
        stage.setScene(scene);
        stage.getIcons().setAll(appIcons());
        stage.setOnCloseRequest(event -> {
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
            mapSession.saveOnExit();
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
        });
        mapSession.updateWindowTitle();
        stage.show();
        LOG.info("Main window shown; map library at {}", libraryRoot);
        applyLocalApiSettings();

        stage.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                fogEditing.roomHidePreview = false;
                groupSelection.finishNudge();
                playerViewport.finishPlayerViewportDrag();
                mapSession.autoSaveIfDirty();
            } else if (preferences.pollExternalChange()) {
                // The reload already applied tuning values and texture settings edited by hand.
                controls.applySectionVisibility();
                playerWindow.applyPlayerGridSetting();
                atmosphere.syncWeatherIndoorsToggle();
                controls.applyApiUrlOptionVisibility();
                synchronizeAudioControls();
                status("Settings reloaded from " + preferences.getFile().getFileName()
                        + " (entries marked 'Restart required' apply after a restart)");
                applyLocalApiSettings();
            }
        });
        Timeline autoSaveTicker = new Timeline(
                new KeyFrame(Duration.seconds(Tuning.AUTOSAVE_CHECK_SECONDS.get()), e -> mapSession.autoSaveTick()));
        autoSaveTicker.setCycleCount(Animation.INDEFINITE);
        autoSaveTicker.play();

        scene.addEventFilter(InputEvent.ANY, frameLoop::recordInteractionInput);
        frameLoop.start();
    }

    // ---- DM controls panel (right side) ----

    private String localApiBaseUrl() {
        int port = localApiServer == null ? Tuning.API_PORT.get() : localApiServer.port();
        return Tuning.API_COPY_ADDRESS.get().equals("local")
                ? "http://127.0.0.1:" + port : LocalApiServer.baseUrl(port);
    }

    private String mapApiUrl(Path file) {
        try {
            var map = mapLibrary.findApiMap(file).orElseThrow(
                    () -> new LocalApiServer.ApiException(404, "Map is not in the library."));
            return localApiBaseUrl() + "/api/maps/" + map.id() + "/switch";
        } catch (IOException ex) {
            throw new LocalApiServer.ApiException(500, "Could not read map ID: " + ex.getMessage());
        }
    }

    void applyLocalApiSettings() {
        if (remoteWorkspace.retainedLocalWorkspace != null || !Tuning.API_ENABLED.get()) {
            if (localApiServer != null) {
                LocalApiServer previous = localApiServer;
                localApiServer = null;
                previous.close();
                status("Local control API disabled.");
            }
            return;
        }
        int port = Tuning.API_PORT.get();
        if (localApiServer != null && localApiServer.port() == port) {
            return;
        }
        LocalApiServer server = new LocalApiServer(port, localApiRoutes::handle);
        try {
            server.start();
            LocalApiServer previous = localApiServer;
            localApiServer = server;
            if (previous != null) {
                previous.close();
            }
            status("Local control API listening at " + server.baseUrl());
        } catch (IOException ex) {
            server.close();
            statusFailure("Could not start local control API: " + ex.getMessage()
                    + (localApiServer == null ? "" : ". Still listening at " + localApiServer.baseUrl()), ex);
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
        remoteWorkspace.endRemoteWorkspace();
        if (remoteSession.remoteSessionWorker != null) {
            remoteSession.remoteSessionWorker.shutdown();
        }
        mapSession.prefetchGeneration++;
        mapSession.cancelImageAdds();
        if (mapSession.adjacentPrefetch != null) {
            mapSession.adjacentPrefetch.close();
        }
        multiLevel.levelPreviews.close();
        if (localApiServer != null) {
            localApiServer.close();
            localApiServer = null;
        }
        WorkScheduler.shutdownShared();
        LOG.info("Application stopped.");
    }

    // ---- Active tool feedback (chip + cursor) ----

    // ---- Map library integration ----

    void openHandoutWindow(Stage owner) {
        if (remoteHandoutLibrary != null && remoteHandoutLibrary.store() == null) {
            status("Preparing host recent handouts; open the board again when preparation finishes.");
            return;
        }
        ensureHandoutWindow(owner);
        LOG.info("Opening the handout window");
        if (remoteHandoutLink != null) remoteHandoutLink.retryDownload();
        handoutWindow.show();
    }

    void ensureHandoutWindow(Stage owner) {
        if (handoutWindow == null) {
            handoutWindow = new HandoutWindow(owner, appIcons(), playerWindow::playerOutputVisible,
                    this::handoutsChanged, this::handoutsChanged,
                    remoteWorkspace.remoteWorkspaceReplica != null ? null : remoteHandoutLibrary != null
                            ? remoteHandoutLibrary.store() : RecentHandouts.open(preferences.getFile()));
            if (remoteWorkspace.remoteWorkspaceReplica != null) {
                handoutWindow.remoteStatus(true, "Loading host handouts...");
                handoutWindow.remoteFilePaste(files -> remoteHandoutLink.pasteFiles(
                        files.stream().map(File::toPath).toList()));
                handoutWindow.remoteRecents(id -> remoteHandoutLink.recent(RemoteHandouts.Operation.ADD_RECENT, id),
                        id -> remoteHandoutLink.recent(RemoteHandouts.Operation.REMOVE_RECENT, id));
            }
        }
    }

    private void handoutsChanged() {
        lastInputNanos = System.nanoTime();
        if (remoteHandoutHost != null) remoteHandoutHost.changed();
        if (remoteHandoutLink != null && !handoutWindow.isRemoteReadOnly()) remoteHandoutLink.changed(handoutWindow.snapshot());
    }

    void renderDm() {
        mapView.render();
    }

    // ---- New / import / open / save ----

    // ---- Tools & fog editing ----

    // ---- Project switching & control sync ----

    void switchProject(DmProject next, Path file) {
        switchProject(next, file, null);
    }

    void switchProject(DmProject next, Path file, MapSessionController.LevelContext level) {
        if (measuring.measureDraft != null) measuring.cancelMeasureDraft();
        measuring.measurementDrag = null;
        state.setSelectedMeasurementId(null);
        try {
            onlineMaps.prepareOnlineMapSwitch(next, file, level);
        } catch (IOException ex) {
            onlineMaps.reportOnlineMapFailure("Could not save the players' map", ex);
            throw new IllegalStateException("Could not save the players' map: " + ex.getMessage(), ex);
        }
        if (onlineMaps.onlineHosted() && state.getProject() != null && next != state.getProject()) {
            OnlineMapCoordinator.ParkedOnlineMap returning = onlineMaps.parkedOnlineMap(file, level, next);
            if (returning != null) {
                next = returning.map.project();
                if (level != null && level.manifest().getShared() != null) {
                    mapLibrary.multiLevels().applyShared(level.manifest().getShared(), next);
                }
                onlineMaps.onlinePlayerMaps.remove(returning.map.key());
            }
            if (Tuning.ONLINE_AUTO_PULL_PLAYERS.get()) onlineMaps.clearOnlinePlayerMaps();
        }
        LOG.info("Activating map {}{}", file, level == null ? "" : " (level " + level.levelId() + " of " + level.manifestFile() + ")");
        if (remoteMapsHost != null) remoteMapsHost.invalidate();
        mapSession.prefetchGeneration++;
        mapSession.cancelImageAdds();
        if (mapSession.adjacentPrefetch != null) {
            mapSession.adjacentPrefetch.close();
            mapSession.adjacentPrefetch = null;
        }
        multiLevel.levelPreviews.clear();
        groupSelection.finishNudge();
        playerViewport.finishPlayerViewportDrag();
        textEditing.commitTextEdit();
        if (playerWindow.frozenPlayerProject == null) {
            playerWindow.capturePlayerTransition();
        }
        state.setProject(next);
        if (onlinePanel != null && onlinePanel.selectedCampaign() != null) {
            ActorTokenArtwork.synchronize(state.getProject(), onlinePanel.selectedCampaign(), onlineController.store());
        }
        state.setSelectedTokenId(null);
        tokenEditing.tokenDragBefore = null;
        tokenEditing.draggingToken = false;
        tokenEditing.resizingToken = false;
        tokenEditing.rotatingToken = false;
        state.getProject().getViews().setPlayerFrozen(false);
        state.setProjectFile(file);
        state.setMultiLevelFile(level == null ? null : level.manifestFile());
        state.setMultiLevelManifest(level == null ? null : level.manifest());
        state.setCurrentLevelId(level == null ? null : level.levelId());
        multiLevel.updateLevelSwitcher();
        new FogService().ensureMask(state.getProject());
        mapSession.centerUnsetCameras(state.getProject());
        lightingEngine.reset();
        fogEditing.roomBarrier = null;
        fogEditing.roomPreview = null;
        canvas.geometryPreviewHover = false;
        groupSelection.clearGroup();
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        state.setSelectedOverlayId(null);
        overlayEditing.draftOverlay = null;
        wallEditing.draftWall = null;
        overlayEditing.draggingOverlay = false;
        overlayEditing.resizingOverlay = false;
        state.setSelectedTextId(null);
        textEditing.draftText = null;
        textEditing.draggingText = false;
        textEditing.resizingTextHandle = -1;
        fogEditing.fogDragging = false;
        editorHistory.clearStacks();
        editorHistory.bumpVersion();
        editorHistory.feedback().clear();
        mapSession.savedFingerprint = mapSession.fingerprintOrNull(state.getProject());
        controls.syncControlsFromProject();
        if (state.getActiveTool() == EditorTool.TEXT) {
            textEditing.loadTextSettingsIntoControls();
        }
        if (mapBrowser != null) {
            mapBrowser.updateCurrentMap();
        }
        onlineMaps.updateOnlineMapControls();
        if (onlineController != null && onlineController.running()) onlineController.publishNow();
        mapSession.updateWindowTitle();
        mapSession.scheduleAdjacentPrefetch();
        if (remoteWorkspace.remoteWorkspaceHost != null) {
            playerWindow.receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
            state.getProject().getViews().setPlayerFrozen(playerWindow.frozenPlayerProject != null);
            remoteWorkspace.remoteCommitPending = false;
            remoteWorkspace.remoteWorkspaceHost.switchedContext();
            remoteWorkspace.remoteViewStamp = remoteWorkspace.remoteViewStamp();
        }
    }

    // ---- Wall editing ----

    // ---- Player scale (1 inch per tile) ----

    // ---- Map switching ----

    // ---- Multilevel maps ----

    // ---- Effects (AOE overlays) ----

    // ---- Text boxes ----

    // Text style controls

    // ---- Multi-selection (rectangle / Ctrl+click) ----

    // ---- Light context menu ----

    /** Map library folder: setting library.folder, default 'dmmap-projects' beside the audio library. */
    private Path resolveProjectsRoot() {
        return AppSettings.resolveConfiguredFolder(AppSettings.resolveFile(), Tuning.LIBRARY_FOLDER.get(),
                "dmmap-projects");
    }

    void status(String text) {
        LOG.info("{}", text);
        showStatus(text);
    }

    void statusFailure(String text, Throwable failure) {
        LOG.warn("{}", text, failure);
        showStatus(text);
    }

    private void showStatus(String text) {
        if (statusLabel != null) {
            statusLabel.setText(text);
            if (statusTooltip != null) {
                statusTooltip.setText("Current activity: " + text);
            }
            statusLabel.setAccessibleText("Current activity: " + text);
        }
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

    // Collaborators that hold parts of the editor. Declared last: they may read the fields above while constructed.
    final PlayerWindowController playerWindow = new PlayerWindowController(this);
    final MapSessionController mapSession = new MapSessionController(this);
    final MultiLevelController multiLevel = new MultiLevelController(this);
    final WallPortalEditing wallEditing = new WallPortalEditing(this);
    final OverlayEditing overlayEditing = new OverlayEditing(this);
    final TextEditing textEditing = new TextEditing(this);
    final TokenEditing tokenEditing = new TokenEditing(this);
    final LightEditing lightEditing = new LightEditing(this);
    final GroupSelection groupSelection = new GroupSelection(this);
    final RemoteSessionCoordinator remoteSession = new RemoteSessionCoordinator(this);
    final RemoteMapOperations remoteMaps = new RemoteMapOperations(this);
    final RemoteWorkspaceCoordinator remoteWorkspace = new RemoteWorkspaceCoordinator(this);
    final OnlineMapCoordinator onlineMaps = new OnlineMapCoordinator(this);
    final OnlinePlayController onlinePlay = new OnlinePlayController(this);
    final PlayerViewportDragging playerViewport = new PlayerViewportDragging(this);
    final FogEditing fogEditing = new FogEditing(this);
    final DmCanvasController canvas = new DmCanvasController(this);
    final AtmosphereControls atmosphere = new AtmosphereControls(this);
    final ControlsPanel controls = new ControlsPanel(this);
    final LibraryActions library = new LibraryActions(this);
    final ImageLayerEditing imageLayers = new ImageLayerEditing(this);
    final OnlineMeasuring measuring = new OnlineMeasuring(this);
    final MapDropTarget mapDrops = new MapDropTarget(this);
    final MapToolIndicators indicators = new MapToolIndicators(this);
    final DmMapView mapView = new DmMapView(this);
    final RenderDiagnostics diagnostics = new RenderDiagnostics();
    final FrameLoop frameLoop = new FrameLoop(this);
}
