package dmmt;

import dmmt.api.DmControlApi;
import dmmt.app.LocalApiRoutes;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorTool;
import dmmt.api.FxApiDispatcher;
import dmmt.api.LocalApiServer;
import dmmt.lighting.LightingEngine;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.model.MultiLevelManifest;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteProjectChanges;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.remote.RemoteWorkspaceHost;
import dmmt.remote.RemoteWorkspaceReplica;
import dmmt.remote.RemoteSettingsLink;
import dmmt.remote.RemoteProjectDocument;
import dmmt.remote.RemoteHostingController;
import dmmt.remote.RemoteConnectionController;
import dmmt.remote.RemoteSessionStorage;
import dmmt.remote.RemotePlayerSession;
import dmmt.remote.RemotePlayerLink;
import dmmt.remote.RemoteHandoutSession;
import dmmt.remote.RemoteHandoutLink;
import dmmt.remote.RemoteSaves;
import dmmt.remote.RemoteSaveLink;
import dmmt.remote.RemoteHandouts;
import dmmt.ui.RemoteSessionPanel;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.FrameProfiler;
import dmmt.render.HistoryFeedback;
import dmmt.render.OverlayTextures;
import dmmt.render.PerformanceMode;
import dmmt.render.WeatherEffects;
import dmmt.render.WeatherType;
import dmmt.service.BatchImportService;
import dmmt.service.Dd2vttImportService;
import dmmt.service.DuplicateCheckService;
import dmmt.service.FogService;
import dmmt.service.MapRotationService;
import dmmt.service.MapExportService;
import dmmt.service.MapLibraryService;
import dmmt.service.MapTagService;
import dmmt.service.MultiLevelService;
import dmmt.service.RoomFillService;
import dmmt.service.RecentMaps;
import dmmt.service.ProjectService;
import dmmt.service.Tuning;
import dmmt.ui.AudioControls;
import dmmt.ui.ControlSection;
import dmmt.ui.ControlVisibility;
import dmmt.ui.Dialogs;
import dmmt.ui.DuplicateMapsDialog;
import dmmt.ui.HandoutWindow;
import dmmt.ui.RecentHandouts;
import dmmt.ui.Icons;
import dmmt.ui.LevelListDialog;
import dmmt.ui.MapBrowser;
import dmmt.ui.MapLocationDialog;
import dmmt.ui.MapTagsDialog;
import dmmt.ui.PlayerViewTransition;
import dmmt.ui.SettingsWindow;
import dmmt.ui.WindowsPlayerWindow;
import dmmt.render.TextBoxGeometry;
import dmmt.ui.TextBoxEditor;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Rectangle2D;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.effect.BlendMode;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Tooltip;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignG;
import org.kordamp.ikonli.materialdesign2.MaterialDesignI;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;
import org.kordamp.ikonli.materialdesign2.MaterialDesignU;
import org.kordamp.ikonli.materialdesign2.MaterialDesignV;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;
import javafx.scene.image.Image;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import dmmt.render.ImagePyramidBuilder;
import dmmt.render.ImagePyramidStore;
import dmmt.service.AdjacentLevelPrefetch;
import dmmt.service.WorkScheduler;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import dmmt.log.Log;
import dmmt.service.AppSettings;

public class DungeonMasterMapToolApplication extends Application {
    static final Log LOG = Log.of(DungeonMasterMapToolApplication.class);
    private static final String PREF_LAST_IMPORT_DIRECTORY = "import.lastDirectory";
    static final String PREF_PLAYER_SCREEN_INDEX = "player.screenIndex";
    static final String PREF_SCREEN_DIAGONAL_PREFIX = "player.screenDiagonalInches.";
    static final String PREF_TILE_INCHES = "player.tileInches";
    static final String PREF_PLAYER_SHOW_GRID = "player.showGrid";
    private static final String PREF_FPS_TARGET = "render.targetFps";
    private static final String PREF_FPS_ANIMATION = "render.animationFps";
    private static final String PREF_FPS_IDLE = "render.idleFps";
    private static final int DEFAULT_FPS_TARGET = 60;
    private static final int DEFAULT_FPS_ANIMATION = 30;
    private static final int DEFAULT_FPS_IDLE = 10;
    private static final String PREF_SIDEBAR_VISIBLE = "ui.sidebarVisible";
    private static final String PREF_PARTY_PINNED = "ui.party.pinned";
    private static final String PREF_PARTY_SHOW_DISABLED = "ui.party.showDisabled";
    private static final String PREF_LIBRARY_LAST_TAB = "ui.library.lastTab";
    static final String PREF_ONLINE_LAST_CAMPAIGN = "online.lastCampaign";
    static final String PREF_ONLINE_RESTORE_LAST_CAMPAIGN = "online.restoreLastCampaign";
    private static final String PREF_PERFORMANCE_MODE = "ui.performanceMode";
    private static final String PREF_LIGHT_FLICKER = "ui.lightFlicker";
    private static final String PREF_EFFECT_ANIMATIONS = "ui.effectAnimations";
    private static final String PREF_FOG_CELLS_PER_GRID = "fog.cellsPerGrid";
    private static final String PREF_FOG_SOFTNESS = "fog.softness";
    private static final String PREF_FOG_FADE = "fog.fadeAnimation";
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
    dmmt.remote.RemoteOperationLink remoteOperationLink;
    dmmt.remote.RemoteMaps remoteMapsHost;
    HBox applicationStatusBar;
    HBox audioStatusSection;
    boolean remoteOnlyAudioControls;
    RemoteSettingsLink remoteSettingsLink;
    RemotePlayerLink remotePlayerLink;
    RemotePlayerSession remotePlayerHost;
    ToggleButton scaleTestToggle;
    Button undoButton;
    Button redoButton;
    ToggleButton sessionToggle;
    private ToggleButton onlineToggle;
    dmmt.ui.OnlinePlayPanel onlinePanel;
    private VBox leftColumn;
    Region onlineScroll;
    dmmt.online.OnlineSessionController onlineController;
    RemoteSessionPanel sessionPanel;
    private ScrollPane sessionScroll;
    final Map<String, javafx.scene.Node> extraApiControls = new java.util.LinkedHashMap<>();
    private final Dd2vttImportService dd2vttImportService = new Dd2vttImportService();
    /** Created once {@link #mapLibrary} exists, see {@link #start}. */
    private DuplicateCheckService duplicateCheckService;
    private final MapRotationService rotationService = new MapRotationService();
    final LightingEngine lightingEngine = new LightingEngine();
    final CanvasMapRenderer renderer = new CanvasMapRenderer(lightingEngine);

    String startupProjectId;

    boolean stopping;

    Canvas dmBaseCanvas;
    private Canvas dmFloorEffectsCanvas;
    private Canvas dmTokenCanvas = new Canvas(1280, 800);
    private final CanvasMapRenderer.TokenLayerState dmTokenState = new CanvasMapRenderer.TokenLayerState();
    private final CanvasMapRenderer.BaseLayerState dmBaseState = new CanvasMapRenderer.BaseLayerState();
    private Canvas dmBrightCoreCanvas;
    private Canvas dmAmbientCanvas;
    Canvas dmCanvas;
    private Canvas dmWeatherCanvas;
    private Canvas dmLightningCanvas;
    Canvas dmForegroundCanvas;
    private Canvas dmFogMaskCanvas;
    Canvas dmFogCanvas;
    Label statusLabel;
    Label playerOutputLabel;
    private javafx.scene.control.Tooltip statusTooltip;
    ComboBox<String> playerScreenSelector;
    Stage primaryStage;
    MapLibraryService mapLibrary;
    MapBrowser mapBrowser;
    dmmt.ui.TokenBrowser tokenBrowser;
    ToggleButton sidebarToggle;
    private VBox librarySidebar;
    private ToggleButton tokenBrowserToggle;
    private ToggleButton mapBrowserToggle;
    final dmmt.service.TokenLibraryService tokenLibrary = dmmt.service.TokenLibraryService.configured();
    ToggleButton pingToggle;
    ToggleButton laserToggle;
    ToggleButton wallLayerToggle;
    private ToggleButton imageLockToggle;
    HBox imageUnlockBanner;
    HBox onlinePausedBanner;
    dmmt.ui.FearOverlay fearOverlay;
    dmmt.ui.ConnectedPlayersOverlay connectedPlayersOverlay;
    dmmt.ui.CountdownOverlay countdownOverlay;
    /** The DM chat: the browser chat page (DC3) in a WebView; it replaced the former native chat panel. */
    dmmt.ui.DmChatView chatView;
    private Runnable flyoutRelayout;
    ControlSection chatSection;

    /** Typing goes to embedded browser content (compendium, sheets, chat): map shortcuts must not react. */
    private boolean embeddedContentHasFocus(Scene scene) {
        return compendiumWindow.containsFocus() || onlinePlay.characterSheetHasFocus()
                || chatView != null && chatView.containsFocus(scene);
    }
    private ToggleButton compendiumButton;
    private ToggleButton customEffectsButton;
    private ControlSection filesSection;
    private dmmt.ui.HandoutsPanel handoutsPanel;
    private final dmmt.ui.CompendiumWindow compendiumWindow = new dmmt.ui.CompendiumWindow();

    Label onlinePausedHint;
    ToggleButton playerWindowToggle;
    ToggleButton playerGridToggle;
    Slider gridOpacitySlider;
    final DoubleProperty brushSize = new SimpleDoubleProperty(Tuning.BRUSH_DEFAULT.get());
    Spinner<Double> screenInchesSpinner;
    Spinner<Double> tileInchesSpinner;
    boolean showPlayerGrid = preferences.getBoolean(PREF_PLAYER_SHOW_GRID, false);
    boolean showScaleTestSquare;
    HandoutWindow handoutWindow;
    HandoutWindow retainedLocalHandoutWindow;
    RemoteHandoutSession remoteHandoutHost;
    RemoteHandoutLink remoteHandoutLink;
    RemoteSaveLink remoteSaveLink;
    boolean remoteSaveQueued;
    java.util.UUID remoteSaveContext;
    dmmt.remote.RemoteHandoutLibrary remoteHandoutLibrary;
    private boolean snapLayersToGrid;
    StackPane mapCenter;
    Region dmControls;
    AudioControls audioControls;
    private final java.util.Map<String, ControlSection> dmSections = new java.util.LinkedHashMap<>();
    final ControlVisibility dmControlVisibility = new ControlVisibility();
    StackPane loadingOverlay;
    long lastInputNanos = System.nanoTime();
    private volatile int targetFps = DEFAULT_FPS_TARGET;
    private volatile int animationFps = DEFAULT_FPS_ANIMATION;
    private volatile int idleFps = DEFAULT_FPS_IDLE;
    private long lastFrameNanos;
    private List<?> dmOverlayKey;
    boolean dmHoverPending;
    private long dmOverlayRedraws;
    private Label metricsLabel;
    private javafx.scene.control.Tooltip metricsTooltip;
    private javafx.stage.Popup diagnosticsPopup;
    private ToggleButton diagnosticsToggle;
    private final Map<String, Long> metricsSectionNanos = new java.util.HashMap<>();
    private long metricsWindowStart;
    private int metricsFrames;
    private long metricsNanosSum;
    private long metricsNanosMax;
    boolean syncingControls;
    ComboBox<String> overlayTextureBox;
    ToggleButton overlayBorderToggle;
    ToggleButton overlayAboveToggle;
    ToggleButton overlayLightToggle;
    ToggleGroup measureGroup;
    ColorPicker measureColorPicker;
    ColorPicker overlayColorPicker;
    Slider overlayAlphaSlider;
    ToggleButton overlayPlayerToggle;
    Spinner<Integer> textSizeSpinner;
    ColorPicker textColorPicker;
    ColorPicker textBackgroundPicker;
    ColorPicker textBorderPicker;
    ToggleButton textLayerToggle;
    private ToggleButton effectAnimationsToggle;
    private ToggleButton lightFlickerToggle;
    ToggleButton textPlayerToggle;
    ToggleButton textAutoSizeToggle;
    private Button removeLightButton;
    final java.util.List<Button> lightRevealButtons = new java.util.ArrayList<>();
    private Button deleteTextButton;
    private Button deleteEffectButton;
    private ToggleButton fogToggleButton;
    Slider ambientBrightnessSlider;
    Slider playerZoomSlider;
    private Label playerZoomValue;
    private Label ambientBrightnessValue;
    /** Last committed ambient brightness of the current preset; the "before" value for undo. */
    private double ambientBrightnessCommitted;
    private ComboBox<WeatherType> weatherBox;
    private ToggleButton weatherIndoorsToggle;
    Slider weatherIntensitySlider;
    private Label weatherIntensityValue;
    private double weatherIntensityCommitted = WeatherEffects.defaultIntensity();
    Slider lightningIntervalSlider;
    private Label lightningIntervalValue;
    private double lightningIntervalCommitted = Tuning.WEATHER_LIGHTNING_INTERVAL.get();
    Slider lightTintSlider;
    private Label lightTintValue;
    /** Last committed light tint of the current map; the "before" value for undo. */
    private double lightTintCommitted = CanvasMapRenderer.defaultLightTint();
    Slider brightCoreSlider;
    private Label brightCoreValue;
    /** Last committed bright core strength of the current map; the "before" value for undo. */
    private double brightCoreCommitted = CanvasMapRenderer.defaultBrightCore();
    private ToggleButton freezePlayerButton;
    private final Map<TimeOfDayPreset, ToggleButton> timeButtons = new EnumMap<>(TimeOfDayPreset.class);
    final Map<EditorTool, ToggleButton> toolButtons = new EnumMap<>(EditorTool.class);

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
        public void setCharacterLight(String lightId, dmmt.online.Campaign.ActorLightSettings settings, String label)
                throws IOException {
            lightEditing.setCharacterLight(lightId, settings, label);
        }
    });

    /** Pre-scaled copies of the app icon so window title bar and taskbar get a smooth image at their size. */
    static List<Image> appIcons() {
        if (appIcons == null) {
            var url = DungeonMasterMapToolApplication.class.getResource(APP_ICON_RESOURCE);
            appIcons = url == null ? List.of() : java.util.stream.IntStream.of(16, 24, 32, 48, 64, 128, 256)
                    .mapToObj(size -> new Image(url.toExternalForm(), size, size, true, true))
                    .toList();
        }
        return appIcons;
    }

    @Override
    public void start(Stage stage) {
        this.primaryStage = stage;
        dmmt.ui.LinkOpener.install(getHostServices());
        FogService.setCellsPerGrid(preferences.getInt(PREF_FOG_CELLS_PER_GRID, FogService.DEFAULT_CELLS_PER_GRID));
        CanvasMapRenderer.setFogSoftness(preferences.getDouble(PREF_FOG_SOFTNESS, CanvasMapRenderer.DEFAULT_FOG_SOFTNESS));
        CanvasMapRenderer.setFogFadeEnabled(preferences.getBoolean(PREF_FOG_FADE, true));
        CanvasMapRenderer.setTextQuarterTurns(Math.floorDiv(preferences.getInt(TextEditing.PREF_TEXT_ROTATION, 0), 90));
        targetFps = clampFps(preferences.getInt(PREF_FPS_TARGET, DEFAULT_FPS_TARGET));
        animationFps = clampFps(preferences.getInt(PREF_FPS_ANIMATION, DEFAULT_FPS_ANIMATION));
        CanvasMapRenderer.setAnimationFps(animationFps);
        idleFps = clampFps(preferences.getInt(PREF_FPS_IDLE, DEFAULT_FPS_IDLE));
        state.setProject(DmProject.builder().build());
        startupProjectId = state.getProject().getId();
        state.getProject().getMap().setSourceType("custom");
        Path libraryRoot = resolveProjectsRoot();
        mapLibrary = new MapLibraryService(libraryRoot, projectService);
        duplicateCheckService = new DuplicateCheckService(mapLibrary, projectService);

        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-root");

        dmBaseCanvas = new Canvas(1280, 800);
        dmBaseCanvas.setMouseTransparent(true);
        dmFloorEffectsCanvas = new Canvas(1280, 800);
        dmFloorEffectsCanvas.setMouseTransparent(true);
        dmBrightCoreCanvas = new Canvas(1280, 800);
        dmBrightCoreCanvas.setMouseTransparent(true);
        dmBrightCoreCanvas.setBlendMode(BlendMode.ADD);
        dmAmbientCanvas = new Canvas(1280, 800);
        dmAmbientCanvas.setMouseTransparent(true);
        dmAmbientCanvas.setBlendMode(BlendMode.MULTIPLY);
        dmCanvas = new Canvas(1280, 800);
        dmWeatherCanvas = new Canvas(1280, 800);
        dmLightningCanvas = new Canvas(1280, 800);
        dmForegroundCanvas = new Canvas(1280, 800);
        dmFogMaskCanvas = new Canvas(1280, 800);
        dmFogMaskCanvas.setMouseTransparent(true);
        dmFogCanvas = new Canvas(1280, 800);
        dmFogCanvas.setMouseTransparent(true);
        textEditing.textEditor = new TextBoxEditor();
        textEditing.initTextEditor();
        StackPane center = new StackPane(dmBaseCanvas, dmFloorEffectsCanvas, dmTokenCanvas, dmBrightCoreCanvas, dmAmbientCanvas, dmCanvas,
                dmLightningCanvas, dmWeatherCanvas, dmForegroundCanvas,
                dmFogMaskCanvas, dmFogCanvas, textEditing.textEditor.node());
        for (Canvas layer : List.of(dmFloorEffectsCanvas, dmTokenCanvas, dmWeatherCanvas, dmLightningCanvas, dmForegroundCanvas)) {
            layer.setMouseTransparent(true);
            layer.widthProperty().bind(center.widthProperty());
            layer.heightProperty().bind(center.heightProperty());
        }
        center.setMinSize(0, 0);
        mapCenter = center;
        Region controls = createControlsPanel(stage);
        dmControls = controls;
        StackPane.setAlignment(controls, Pos.TOP_RIGHT);
        StackPane.setMargin(controls, new Insets(10));
        HBox chip = canvas.createToolChip();
        StackPane.setAlignment(chip, Pos.TOP_CENTER);
        StackPane.setMargin(chip, new Insets(12, 0, 0, 0));
        imageUnlockBanner = createImageUnlockBanner();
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
        center.getChildren().addAll(chip, topBanners, multiLevel.levelSwitcher, controls);
        fearOverlay = new dmmt.ui.FearOverlay(delta -> {
            if (onlineController != null) onlineController.adjustFear(delta);
        }, () -> {
            if (onlineController != null) onlineController.endScene();
        }, () -> {
            if (onlineController != null) onlineController.newSession();
        });
        fearOverlay.setLeadingControls(onlineMaps.onlineMapControls);
        center.getChildren().add(fearOverlay);
        connectedPlayersOverlay = new dmmt.ui.ConnectedPlayersOverlay();
        StackPane.setAlignment(connectedPlayersOverlay, Pos.BOTTOM_LEFT);
        StackPane.setMargin(connectedPlayersOverlay, new Insets(0, 0, 24, 25));
        center.getChildren().add(connectedPlayersOverlay);
        fearOverlay.onReservedHeightChanged(() -> {
            if (flyoutRelayout != null) flyoutRelayout.run();
        });
        countdownOverlay = new dmmt.ui.CountdownOverlay(onlinePlay::createCountdown,
                (id, delta) -> onlinePlay.editCountdown(() -> onlineController.stepCountdown(id, delta)),
                id -> onlinePlay.editCountdown(() -> onlineController.deleteCountdown(id)));
        StackPane.setAlignment(countdownOverlay, Pos.TOP_RIGHT);
        countdownOverlay.translateXProperty().bind(controls.widthProperty().add(20).negate());
        StackPane.setMargin(countdownOverlay, new Insets(10, 0, 0, 0));
        center.getChildren().add(countdownOverlay);
        dmControlVisibility.register("online.countdowns.add", countdownOverlay.addButton());
        center.getChildren().add(canvas.createBrushSizeLabel());
        remoteMaps.remoteTransferOverlay = new dmmt.ui.RemoteTransferOverlay();
        center.getChildren().add(remoteMaps.remoteTransferOverlay);
        if (audioControls != null && Tuning.AUDIO_ENABLED.get()) {
            center.getChildren().add(audioControls.overlayLayer());
        }
        dmBaseCanvas.widthProperty().bind(center.widthProperty());
        dmBaseCanvas.heightProperty().bind(center.heightProperty());
        dmBrightCoreCanvas.widthProperty().bind(center.widthProperty());
        dmBrightCoreCanvas.heightProperty().bind(center.heightProperty());
        dmAmbientCanvas.widthProperty().bind(center.widthProperty());
        dmAmbientCanvas.heightProperty().bind(center.heightProperty());
        dmCanvas.widthProperty().bind(center.widthProperty());
        dmCanvas.heightProperty().bind(center.heightProperty());
        dmCanvas.widthProperty().addListener((obs, oldValue, newValue) -> canvas.positionBrushSizeLabel());
        dmCanvas.heightProperty().addListener((obs, oldValue, newValue) -> canvas.positionBrushSizeLabel());
        dmFogMaskCanvas.widthProperty().bind(center.widthProperty());
        dmFogMaskCanvas.heightProperty().bind(center.heightProperty());
        dmFogCanvas.widthProperty().bind(center.widthProperty());
        dmFogCanvas.heightProperty().bind(center.heightProperty());
        root.setCenter(center);

        createLibrarySidebar();
        root.setLeft(leftColumn);

        statusLabel = new Label("Ready");
        statusLabel.setMinWidth(0);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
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
        metricsLabel = new Label("Waiting for the first frames...");
        metricsLabel.setWrapText(true);
        metricsLabel.setMaxWidth(460);
        metricsLabel.getStyleClass().add("diagnostics-metrics");
        metricsTooltip = Icons.tooltip("Waiting for the first frames...");
        javafx.scene.control.Tooltip.install(metricsLabel, metricsTooltip);
        Label diagnosticsTitle = new Label("Rendering diagnostics");
        diagnosticsTitle.getStyleClass().add("diagnostics-title");
        VBox diagnosticsContent = new VBox(6, diagnosticsTitle, metricsLabel);
        diagnosticsContent.getStyleClass().add("diagnostics-popup");
        diagnosticsContent.getStylesheets().add(Icons.STYLESHEET);
        diagnosticsPopup = new javafx.stage.Popup();
        diagnosticsPopup.getContent().add(diagnosticsContent);
        diagnosticsPopup.setAutoHide(false);
        diagnosticsPopup.setHideOnEscape(false);
        diagnosticsToggle = Icons.toggle(MaterialDesignC.CHART_BOX_OUTLINE,
                "Show rendering diagnostics (FPS, frame timing and memory)");
        diagnosticsToggle.setOnAction(event -> {
            if (diagnosticsToggle.isSelected()) {
                javafx.geometry.Bounds anchor = diagnosticsToggle.localToScreen(diagnosticsToggle.getBoundsInLocal());
                if (anchor == null) {
                    diagnosticsToggle.setSelected(false);
                    return;
                }
                diagnosticsPopup.show(diagnosticsToggle, anchor.getMinX(), anchor.getMinY());
                Platform.runLater(() -> {
                    if (!diagnosticsPopup.isShowing()) {
                        return;
                    }
                    javafx.geometry.Rectangle2D screen = javafx.stage.Screen.getScreensForRectangle(
                                    anchor.getMinX(), anchor.getMinY(), 1, 1).stream()
                            .findFirst().orElse(javafx.stage.Screen.getPrimary()).getVisualBounds();
                    double x = Math.max(screen.getMinX(),
                            Math.min(anchor.getMinX(), screen.getMaxX() - diagnosticsPopup.getWidth()));
                    double y = Math.max(screen.getMinY(), anchor.getMinY() - diagnosticsPopup.getHeight() - 8);
                    diagnosticsPopup.setX(x);
                    diagnosticsPopup.setY(y);
                });
            } else {
                diagnosticsPopup.hide();
            }
        });
        diagnosticsPopup.setOnHidden(event -> diagnosticsToggle.setSelected(false));
        playerOutputLabel = new Label();
        playerOutputLabel.setMinWidth(Region.USE_PREF_SIZE);
        playerOutputLabel.getStyleClass().add("player-output-status");
        playerWindow.updatePlayerOutputStatus();
        Label activityHeading = new Label("Activity");
        activityHeading.getStyleClass().add("status-heading");
        Button settingsButton = Icons.button(MaterialDesignC.COG_OUTLINE, "Settings", this::openSettings);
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
        applyApiUrlOptionVisibility();
        HBox statusBar = new HBox(sidebarToggle, performanceToggle, diagnosticsToggle, settingsButton, activityHeading,
                statusLabel, playerOutputLabel);
        applicationStatusBar = statusBar;
        HBox.setHgrow(statusLabel, Priority.ALWAYS);
        if (audioControls != null && Tuning.AUDIO_ENABLED.get()) {
            HBox audioStatus = new HBox(audioControls.statusBarGroup());
            audioStatusSection = audioStatus;
            audioStatus.getStyleClass().add("status-audio-section");
            statusBar.getChildren().add(audioStatus);
            registerAudioApiControls();
        }
        statusBar.getStyleClass().add("status-bar");
        root.setBottom(statusBar);

        canvas.installDmInteractions();

        // Clamp to the usable screen area (minus room for window decorations) so small displays never get an oversized window.
        javafx.geometry.Rectangle2D screenArea = javafx.stage.Screen.getPrimary().getVisualBounds();
        double initialWidth = Math.min(Tuning.DM_WINDOW_WIDTH.get(), screenArea.getWidth() - 16);
        double initialHeight = Math.min(Tuning.DM_WINDOW_HEIGHT.get(), screenArea.getHeight() - 40);
        Scene scene = new Scene(root, initialWidth, initialHeight, Color.BLACK);
        scene.getStylesheets().add(Icons.STYLESHEET);
        // Clicks inside the popup never reach this scene, so any click here is "outside" the menu.
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            groupSelection.finishNudge();
            lightEditing.hideLightMenu();
        });
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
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
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            int number = dmmt.ui.PartyDock.shortcutNumber(event.getCode());
            if (number == 0 || event.isControlDown() || event.isAltDown()
                    || event.isShiftDown() || event.isMetaDown()) return;
            if (embeddedContentHasFocus(scene)
                    || scene.getFocusOwner() instanceof TextInputControl || textEditing.textEditor.isFocused()) return;
            if (state.getActiveTool() != EditorTool.SELECT || canvas.laserToolActive || canvas.interactionInProgress()) return;
            if (onlinePanel == null) return;
            javafx.scene.Node focus = scene.getFocusOwner();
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
                } else if (state.getSelectedLayer() != null && !isImageLayerLocked()) {
                    deleteSelectedLayer();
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
            if (diagnosticsPopup != null) {
                diagnosticsPopup.hide();
            }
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
                applySectionVisibility();
                playerWindow.applyPlayerGridSetting();
                syncWeatherIndoorsToggle();
                applyApiUrlOptionVisibility();
                synchronizeAudioControls();
                status("Settings reloaded from " + preferences.getFile().getFileName()
                        + " (entries marked 'Restart required' apply after a restart)");
                applyLocalApiSettings();
            }
        });
        javafx.animation.Timeline autoSaveTicker = new javafx.animation.Timeline(
                new javafx.animation.KeyFrame(javafx.util.Duration.seconds(Tuning.AUTOSAVE_CHECK_SECONDS.get()), e -> mapSession.autoSaveTick()));
        autoSaveTicker.setCycleCount(javafx.animation.Animation.INDEFINITE);
        autoSaveTicker.play();

        scene.addEventFilter(javafx.scene.input.InputEvent.ANY, this::recordInteractionInput);
        AnimationTimer timer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                boolean viewportScrolling = playerViewport.playerViewportScrollVelocity().magnitude() > 0;
                if (!viewportScrolling) {
                    playerViewport.viewportScrollNanos = 0;
                }
                // Frame rates are configurable: target while interacting, animation for moving effects, idle otherwise.
                boolean fogFading = renderer.isFogAnimating() || playerWindow.playerRenderer.isFogAnimating();
                int fps = renderFps(now, fogFading, viewportScrolling);
                // 10% slack so vsync jitter does not push a frame to the next tick.
                long minInterval = (long) (900_000_000L / fps);
                if (now - lastFrameNanos < minInterval) {
                    if (dmHoverPending) {
                        renderDmPointerOverlay();
                    }
                    return;
                }
                lastFrameNanos = now;
                long frameStart = System.nanoTime();
                long section = FrameProfiler.start();
                updateWorkspaceLighting();
                playerWindow.applyPlayerScale();
                playerViewport.updatePlayerViewportDrag(now);
                remoteWorkspace.remoteFrameBoundary();
                if (playerWindow.frozenPlayerProject != null) {
                    playerWindow.playerLightingEngine.update(playerWindow.frozenPlayerProject);
                }
                FrameProfiler.lap("light engine", section);
                renderDm();
                FrameProfiler.measure("player overhead", () -> playerWindow.renderPlayer());
                recordFrame(System.nanoTime() - frameStart, now, fps);
            }
        };
        timer.start();
    }

    private int renderFps(long now, boolean fogFading, boolean viewportScrolling) {
        boolean animated = hasAnimation(state.getProject())
                || (playerWindow.frozenPlayerProject != null && hasAnimation(playerWindow.frozenPlayerProject));
        boolean recentInput = now - lastInputNanos < Tuning.RECENT_INPUT_MS.get() * 1_000_000L
                || playerWindow.laserActive || canvas.laserToolActive || !playerWindow.laserTrail.isEmpty() || !playerWindow.remoteLaserTrail.isEmpty()
                || fogFading || editorHistory.feedback().active(now) || viewportScrolling;
        return PerformanceMode.isEnabled()
                ? recentInput ? Math.min(PerformanceMode.interactionFps(), targetFps)
                : animated ? PerformanceMode.textureAnimationFps() : Math.min(PerformanceMode.idleFps(), idleFps)
                : recentInput ? targetFps : animated ? Math.min(animationFps, targetFps) : idleFps;
    }

    private void recordInteractionInput(javafx.scene.input.InputEvent event) {
        boolean editInput = event instanceof javafx.scene.input.MouseEvent mouse
                && (mouse.getButton() == javafx.scene.input.MouseButton.PRIMARY || mouse.isPrimaryButtonDown())
                || event instanceof javafx.scene.input.KeyEvent key
                && key.getEventType() == javafx.scene.input.KeyEvent.KEY_PRESSED && key.getCode() != KeyCode.ESCAPE
                || event instanceof javafx.scene.input.DragEvent;
        if (remoteWorkspace.remoteWorkspaceReplica != null && !remoteWorkspace.remoteEditsReady() && editInput) {
            if (!RemoteWorkspaceCoordinator.isRemoteLifecycleControl(event.getTarget())) {
                if (event instanceof javafx.scene.input.MouseEvent mouse
                        && mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_PRESSED
                        || event instanceof javafx.scene.input.KeyEvent key
                        && key.getEventType() == javafx.scene.input.KeyEvent.KEY_PRESSED) {
                    status("Remote editing is paused: " + remoteWorkspace.remoteWorkspaceReplica.status());
                }
                event.consume();
                return;
            }
        }
        if (event instanceof javafx.scene.input.MouseEvent mouse
                && !mouse.isPrimaryButtonDown() && !mouse.isSecondaryButtonDown() && !mouse.isMiddleButtonDown()
                && (mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_MOVED
                || mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_ENTERED
                || mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_EXITED
                || mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_ENTERED_TARGET
                || mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_EXITED_TARGET)) {
            return;
        }
        lastInputNanos = System.nanoTime();
    }

    /** Collects per-frame render times and refreshes the status bar readout about once a second. */
    private void recordFrame(long frameNanos, long nowNanos, int targetFramesPerSecond) {
        if (metricsWindowStart == 0) {
            metricsWindowStart = nowNanos;
        }
        metricsFrames++;
        metricsNanosSum += frameNanos;
        metricsNanosMax = Math.max(metricsNanosMax, frameNanos);
        FrameProfiler.drain().forEach((name, nanos) -> metricsSectionNanos.merge(name, nanos, Long::sum));
        long elapsed = nowNanos - metricsWindowStart;
        if (elapsed < 1_000_000_000L) {
            return;
        }
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long allocatedMb = rt.totalMemory() / (1024 * 1024);
        double frames = metricsFrames;
        List<Map.Entry<String, Long>> sections = metricsSectionNanos.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()).toList();
        StringBuilder top = new StringBuilder();
        StringBuilder detail = new StringBuilder("Exclusive application-thread elapsed time per frame (ms; not GPU time):");
        for (int i = 0; i < sections.size(); i++) {
            Map.Entry<String, Long> entry = sections.get(i);
            String ms = String.format(Locale.ROOT, "%.1f", entry.getValue() / 1e6 / frames);
            detail.append("\n").append(entry.getKey()).append(": ").append(ms);
            if (i < 2) {
                top.append(top.length() == 0 ? "" : ", ").append(entry.getKey()).append(' ').append(ms);
            }
        }
        detail.append("\n\n'base redraw' only appears when the map image layer had to be redrawn.");
        metricsLabel.setText(String.format(Locale.ROOT, "%.0f/%d fps | %.1f ms average (max %.1f) | %d/%d MB | %s",
                metricsFrames * 1e9 / elapsed, targetFramesPerSecond,
                        metricsNanosSum / 1e6 / metricsFrames, metricsNanosMax / 1e6, usedMb, allocatedMb, top));
        metricsTooltip.setText("Frames per second (actual/limit) | average and worst frame time | heap in use/allocated | slowest parts\n"
                + "Render-part timings are exclusive application-thread elapsed time, not GPU timings.\n\n" + detail);
        metricsSectionNanos.clear();
        metricsWindowStart = nowNanos;
        metricsFrames = 0;
        metricsNanosSum = 0;
        metricsNanosMax = 0;
    }

    // ---- DM controls panel (right side) ----

    private Region createControlsPanel(Stage stage) {
        brushSize.set(clamp(brushSize.get(), Math.min(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()),
                Math.max(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get())));
        ToggleGroup toolGroup = new ToggleGroup();
        for (EditorTool tool : EditorTool.values()) {
            ToggleButton button = Icons.toggle(tool.icon(), tool.label() + " — " + tool.description());
            button.setToggleGroup(toolGroup);
            button.setOnAction(e -> canvas.setActiveTool(button.isSelected() ? tool : EditorTool.SELECT));
            toolButtons.put(tool, button);
        }

        // Tools
        pingToggle = Icons.toggle(MaterialDesignC.CROSSHAIRS_GPS, "Ping (P) — click the map to flash a marker for the players");
        pingToggle.setOnAction(e -> canvas.setPingArmed(pingToggle.isSelected()));
        laserToggle = Icons.toggle(MaterialDesignL.LASER_POINTER,
                "Laser pointer (L) — shows a laser dot to the players that follows your cursor until you leave the tool. "
                        + "Holding the middle mouse button does the same briefly with any tool. No other interaction while it is active");
        laserToggle.setOnAction(e -> canvas.setLaserToolActive(laserToggle.isSelected()));
        wallLayerToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Show / hide the wall layer (wall lines, doors and windows) in the DM view — lights stay visible");
        wallLayerToggle.setSelected(renderer.isWallLayerVisible());
        wallLayerToggle.setOnAction(e -> wallEditing.setWallLayerVisible(wallLayerToggle.isSelected()));
        Region toolSpacer = new Region();
        HBox.setHgrow(toolSpacer, Priority.ALWAYS);
        undoButton = Icons.button(MaterialDesignU.UNDO, "Undo (Ctrl+Z)", editorHistory::undo);
        redoButton = Icons.button(MaterialDesignR.REDO, "Redo (Ctrl+Y)", editorHistory::redo);
        HBox toolsRow = row(toolButtons.get(EditorTool.SELECT), pingToggle, laserToggle, toolSpacer,
                undoButton, redoButton);

        // Fog of war
        fogToggleButton = Icons.toggle(MaterialDesignW.WEATHER_FOG,
                "Fog of war on / off — revealed areas are remembered while fog is off");
        fogToggleButton.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            boolean enabled = fogToggleButton.isSelected();
            editorHistory.executeWithFog(
                    enabled ? "Enable fog" : "Disable fog",
                    () -> fogEditing.setFogEnabled(enabled),
                    () -> fogEditing.setFogEnabled(!enabled)
            );
            status(enabled ? "Fog enabled." : "Fog disabled (reveals are kept).");
        });
        HBox fogToolsRow = row(fogToggleButton, Icons.separator(),
                toolButtons.get(EditorTool.REVEAL_BRUSH), toolButtons.get(EditorTool.HIDE_BRUSH),
                toolButtons.get(EditorTool.REVEAL_RECT), toolButtons.get(EditorTool.HIDE_RECT));
        HBox fogFillRow = row(
                Icons.button(MaterialDesignE.EYE_OUTLINE, "Reveal the whole map", () -> fogEditing.fillFog(true)),
                Icons.button(MaterialDesignE.EYE_OFF_OUTLINE, "Cover the whole map with fog", () -> fogEditing.fillFog(false)),
                toolButtons.get(EditorTool.REVEAL_ROOM),
                Icons.separator(),
                brushSlider());
        HBox fogSharpnessRow = fogSharpnessSlider();
        HBox fogEffectsRow = fogEffectsRow();

        // Lighting
        HBox timeSegment = new HBox();
        timeSegment.getStyleClass().add("segmented");
        ToggleGroup timeGroup = new ToggleGroup();
        for (TimeOfDayPreset preset : TimeOfDayPreset.values()) {
            ToggleButton button = Icons.toggle(timeOfDayIcon(preset), "Time of day: " + preset.label());
            button.setToggleGroup(timeGroup);
            button.setOnAction(e -> {
                if (syncingControls) {
                    return;
                }
                if (!button.isSelected()) {
                    button.setSelected(true);
                    return;
                }
                changeTimeOfDay(preset);
            });
            timeButtons.put(preset, button);
            timeSegment.getChildren().add(button);
        }
        removeLightButton = Icons.button(MaterialDesignL.LIGHTBULB_OFF_OUTLINE,
                "Remove the selected lights (Del) — select lights first by clicking one or dragging a box around them",
                lightEditing::removeSelectedLights);
        removeLightButton.setDisable(true);
        lightFlickerToggle = Icons.toggle(MaterialDesignP.PLAY_CIRCLE_OUTLINE,
                "Light flicker for all maps. Off = no light flickers; on = every light flickers according to its own flicker setting. "
                        + "Independent of the effect animations toggle; always off in performance mode");
        lightFlickerToggle.setSelected(preferences.getBoolean(PREF_LIGHT_FLICKER, true));
        CanvasMapRenderer.setLightFlickerEnabled(lightFlickerToggle.isSelected());
        lightFlickerToggle.setOnAction(e -> {
            boolean on = lightFlickerToggle.isSelected();
            CanvasMapRenderer.setLightFlickerEnabled(on);
            preferences.putBoolean(PREF_LIGHT_FLICKER, on);
            status(on ? "Light flicker on." : "Light flicker off.");
            renderDm();
            playerWindow.renderPlayer();
        });
        Label revealLabel = new Label("Fog reveal");
        revealLabel.getStyleClass().add("muted");
        HBox revealRow = row(revealLabel,
                lightEditing.lightRevealButton(MaterialDesignM.MAP_CHECK_OUTLINE, "Keep revealed", DmProject.RevealMode.PERSISTENT,
                        "the fog they uncover stays revealed"),
                lightEditing.lightRevealButton(MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE, "Only while lit", DmProject.RevealMode.WHILE_LIT,
                        "they reveal the fog only while they are on and lighting it"),
                lightEditing.lightRevealButton(MaterialDesignM.MAP_MARKER_OFF_OUTLINE, "Don't reveal", DmProject.RevealMode.NONE,
                        "they do not reveal any fog"));
        HBox lightRow = row(
                toolButtons.get(EditorTool.LIGHT_ADD),
                toolButtons.get(EditorTool.LIGHT_CANDLE),
                toolButtons.get(EditorTool.LIGHT_CAMPFIRE),
                toolButtons.get(EditorTool.LIGHT_MAGIC),
                Icons.separator(),
                removeLightButton,
                Icons.separator(),
                lightFlickerToggle);
        HBox timeRow = row(timeSegment, Icons.separator(),
                lightEditing.lightPowerButton(MaterialDesignL.LIGHTBULB_ON_OUTLINE, "Turn on the selected lights", true),
                lightEditing.lightPowerButton(MaterialDesignL.LIGHTBULB_OUTLINE, "Turn off the selected lights", false));
        Label lightHint = new Label("Right-click a light for range, color, flicker and on/off.");
        lightHint.getStyleClass().add("muted");
        lightHint.setWrapText(true);
        // Without a fixed pref width the label reports its single-line height, so the panel sizes
        // itself too short once the text wraps and shows a needless scrollbar.
        lightHint.setPrefWidth(220);
        lightHint.setMinHeight(Region.USE_PREF_SIZE);
        HBox lightTintRow = lightTintSlider();
        HBox brightCoreRow = brightCoreSlider();
        HBox ambientBrightnessRow = ambientBrightnessSlider();

        // Effects
        overlayColorPicker = new ColorPicker(Color.web(overlayEditing.overlayColor));
        Icons.tooltip(overlayColorPicker, "Effect color (also changes the selected effect)");
        overlayColorPicker.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayEditing.overlayColor = OverlayEditing.toHex(overlayColorPicker.getValue());
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                overlayEditing.executeOverlayChange("Change effect color", selected.getId(), s -> s.setColor(overlayEditing.overlayColor));
            }
        });
        overlayAlphaSlider = new Slider(0.1, 1.0, overlayEditing.overlayAlpha);
        Icons.tooltip(overlayAlphaSlider, "Effect opacity");
        HBox.setHgrow(overlayAlphaSlider, Priority.ALWAYS);
        overlayAlphaSlider.setPrefWidth(80);
        overlayAlphaSlider.setOnMousePressed(e -> overlayEditing.overlayStyleBefore = overlayEditing.cloneOverlayOrNull(overlayEditing.findOverlay(state.getSelectedOverlayId())));
        overlayAlphaSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (syncingControls) {
                return;
            }
            overlayEditing.overlayAlpha = newValue.doubleValue();
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                selected.setAlpha(overlayEditing.overlayAlpha);
            }
        });
        overlayAlphaSlider.setOnMouseReleased(e -> {
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null && overlayEditing.overlayStyleBefore != null && overlayEditing.overlayStyleBefore.getId().equals(selected.getId())
                    && !same(overlayEditing.overlayStyleBefore.getAlpha(), selected.getAlpha())) {
                overlayEditing.recordOverlayChange("Change effect opacity", selected.getId(), overlayEditing.overlayStyleBefore, overlayEditing.cloneOverlay(selected));
            }
            overlayEditing.overlayStyleBefore = null;
        });
        overlayPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see this effect — turn off for DM-only markings");
        overlayPlayerToggle.setSelected(overlayEditing.overlayPlayerVisible);
        overlayPlayerToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayEditing.overlayPlayerVisible = overlayPlayerToggle.isSelected();
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                overlayEditing.executeOverlayChange("Change effect visibility", selected.getId(), s -> s.setPlayerVisible(overlayEditing.overlayPlayerVisible));
            }
        });
        deleteEffectButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected effect (Del)",
                overlayEditing::deleteSelectedOverlay);
        Button clearEffects = Icons.button(MaterialDesignD.DELETE_SWEEP_OUTLINE, "Remove all effects", overlayEditing::clearOverlays);
        clearEffects.getStyleClass().add("danger");
        Region effectSpacer = new Region();
        HBox.setHgrow(effectSpacer, Priority.ALWAYS);
        HBox effectToolsRow = row(toolButtons.get(EditorTool.AOE_CIRCLE), toolButtons.get(EditorTool.AOE_RECT),
                toolButtons.get(EditorTool.AOE_BRUSH), toolButtons.get(EditorTool.AOE_PEN), toolButtons.get(EditorTool.AOE_LINE), effectSpacer, deleteEffectButton, clearEffects);
        HBox effectStyleRow = row(overlayColorPicker, overlayAlphaSlider, overlayPlayerToggle);
        overlayTextureBox = new ComboBox<>();
        overlayTextureBox.getItems().addAll(OverlayTextures.KINDS);
        overlayTextureBox.setValue(overlayEditing.overlayTexture);
        overlayTextureBox.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(String kind) {
                return kind == null ? "" : OverlayTextures.label(kind);
            }

            @Override
            public String fromString(String text) {
                return OverlayTextures.NONE;
            }
        });
        Icons.tooltip(overlayTextureBox, "Effect texture (also changes the selected effect). Picking one loads its default color and opacity (smoke grey, fire red, water blue, ...); adjust both afterwards.");
        overlayTextureBox.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(overlayTextureBox, Priority.ALWAYS);
        overlayTextureBox.setOnAction(e -> {
            if (syncingControls || overlayTextureBox.getValue() == null) {
                return;
            }
            overlayEditing.overlayTexture = overlayTextureBox.getValue();
            String textureColor = OverlayTextures.defaultColor(overlayEditing.overlayTexture);
            double textureAlpha = OverlayTextures.defaultAlpha(overlayEditing.overlayTexture);
            boolean textureLight = OverlayTextures.defaultEmitsLight(overlayEditing.overlayTexture);
            boolean textureAbove = OverlayTextures.defaultAboveTokens(overlayEditing.overlayTexture);
            syncingControls = true;
            try {
                overlayEditing.overlayEmitsLight = textureLight;
                overlayLightToggle.setSelected(textureLight);
                overlayEditing.overlayAboveTokens = textureAbove;
                overlayAboveToggle.setSelected(textureAbove);
                if (textureColor != null) {
                    overlayEditing.overlayColor = textureColor;
                    overlayColorPicker.setValue(Color.web(textureColor));
                }
                if (textureAlpha > 0) {
                    overlayEditing.overlayAlpha = textureAlpha;
                    overlayAlphaSlider.setValue(textureAlpha);
                }
            } finally {
                syncingControls = false;
            }
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                overlayEditing.executeOverlayChange("Change effect texture", selected.getId(), s -> {
                    s.setTexture(overlayEditing.overlayTexture);
                    s.setEmitsLight(textureLight);
                    s.setAboveTokens(textureAbove);
                    if (textureColor != null) {
                        s.setColor(textureColor);
                    }
                    if (textureAlpha > 0) {
                        s.setAlpha(textureAlpha);
                    }
                });
            }
        });
        overlayBorderToggle = Icons.toggle(MaterialDesignS.SQUARE_OUTLINE,
                "Border around textured effects (off by default) — also changes the selected effect");
        overlayBorderToggle.setSelected(overlayEditing.overlayBorder);
        overlayBorderToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayEditing.overlayBorder = overlayBorderToggle.isSelected();
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                overlayEditing.executeOverlayChange("Change effect border", selected.getId(), s -> s.setBorder(overlayEditing.overlayBorder));
            }
        });
        overlayLightToggle = Icons.toggle(MaterialDesignL.LIGHTBULB_ON_OUTLINE,
                "Effect emits light in its color (visible when the map is dark) — also changes the selected effect. Works for every texture; picking a texture applies its default from the settings file");
        overlayLightToggle.setSelected(overlayEditing.overlayEmitsLight);
        overlayLightToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayEditing.overlayEmitsLight = overlayLightToggle.isSelected();
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                overlayEditing.executeOverlayChange("Change effect light", selected.getId(), s -> s.setEmitsLight(overlayEditing.overlayEmitsLight));
            }
        });
        overlayAboveToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Effect is drawn above tokens and is not affected by light (smoke, gas, fire); off = on the floor, below tokens, lit and darkened with the map — also changes the selected effect. Picking a texture applies its default");
        overlayAboveToggle.setSelected(overlayEditing.overlayAboveTokens);
        overlayAboveToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayEditing.overlayAboveTokens = overlayAboveToggle.isSelected();
            DmProject.OverlayShape selected = overlayEditing.findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                overlayEditing.executeOverlayChange("Change effect layer", selected.getId(), s -> s.setAboveTokens(overlayEditing.overlayAboveTokens));
            }
        });
        effectAnimationsToggle = Icons.toggle(MaterialDesignP.PLAY_CIRCLE_OUTLINE,
                "Animate effect textures and weather on all maps (light flicker has its own toggle in the Lighting section; turn off to improve performance)");
        effectAnimationsToggle.setSelected(preferences.getBoolean(PREF_EFFECT_ANIMATIONS, true));
        CanvasMapRenderer.setEffectAnimationsEnabled(effectAnimationsToggle.isSelected());
        effectAnimationsToggle.setOnAction(e -> {
            boolean on = effectAnimationsToggle.isSelected();
            CanvasMapRenderer.setEffectAnimationsEnabled(on);
            preferences.putBoolean(PREF_EFFECT_ANIMATIONS, on);
            status(on ? "Effect animations on." : "Effect animations off.");
            renderDm();
            playerWindow.renderPlayer();
        });
        HBox effectTextureRow = row(overlayTextureBox, overlayBorderToggle, overlayLightToggle, overlayAboveToggle, effectAnimationsToggle);
        HBox effectBrushRow = row(brushSlider());

        // Text
        textLayerToggle = Icons.toggle(MaterialDesignE.EYE_OUTLINE,
                "Show / hide all text boxes (DM and player view) — text is drawn below the fog");
        textLayerToggle.setSelected(true);
        textLayerToggle.setOnAction(e -> {
            if (!syncingControls) {
                textEditing.setTextLayerVisible(textLayerToggle.isSelected());
            }
        });
        deleteTextButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected text box (Del)", textEditing::deleteSelectedText);
        Region textSpacer = new Region();
        HBox.setHgrow(textSpacer, Priority.ALWAYS);
        textAutoSizeToggle = Icons.toggle(MaterialDesignA.ARROW_EXPAND_ALL,
                "Auto-size: the selected text box grows and shrinks to fit its text");
        textAutoSizeToggle.setOnAction(e -> {
            if (!syncingControls) {
                textEditing.setTextAutoSize(textAutoSizeToggle.isSelected());
            }
        });
        Button rotateTextLeft = Icons.button(MaterialDesignR.ROTATE_LEFT,
                "Rotate all text boxes 90° counter-clockwise on the player view only (the DM view is not affected)",
                () -> textEditing.rotateTexts(-1));
        Button rotateTextRight = Icons.button(MaterialDesignR.ROTATE_RIGHT,
                "Rotate all text boxes 90° clockwise on the player view only (the DM view is not affected)",
                () -> textEditing.rotateTexts(1));
        textPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see the selected text box - turn off for DM-only notes");
        textPlayerToggle.setSelected(true);
        textPlayerToggle.setOnAction(e -> {
            if (!syncingControls && textEditing.findTextBox(state.getSelectedTextId()) != null && !textEditing.findTextBox(state.getSelectedTextId()).isRoomLabel()) {
                boolean value = textPlayerToggle.isSelected();
                textEditing.executeTextChange(value ? "Show text box to players" : "Hide text box from players", state.getSelectedTextId(),
                        b -> b.setPlayerVisible(value));
            }
        });
        HBox textToolsRow = row(toolButtons.get(EditorTool.TEXT), textLayerToggle, textAutoSizeToggle, textPlayerToggle, textSpacer, deleteTextButton);

        textSizeSpinner = new Spinner<>();
        textSizeSpinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(textMinFont(), textMaxFont(),
                Math.max(textMinFont(), Math.min(textMaxFont(), DmProject.DEFAULT_TEXT_SIZE)), 2));
        textSizeSpinner.setEditable(true);
        textSizeSpinner.setPrefWidth(84);
        Icons.tooltip(textSizeSpinner, "Font size — applies to the selected text while typing, or to new text; "
                + "with a text box selected it changes all of its text");
        textSizeSpinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    int typed = (int) Math.round(Double.parseDouble(textSizeSpinner.getEditor().getText().replace(',', '.')));
                    textSizeSpinner.getValueFactory().setValue(clampFontSize(typed));
                } catch (NumberFormatException ex) {
                    textSizeSpinner.getEditor().setText(String.valueOf(textSizeSpinner.getValue()));
                }
            }
        });
        textSizeSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!syncingControls && newValue != null) {
                textEditing.applyTextFontSize(newValue);
            }
        });
        textColorPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_COLOR));
        Icons.tooltip(textColorPicker, "Text color — applies to the selected text while typing, or to new text");
        textColorPicker.setOnAction(e -> {
            if (!syncingControls) {
                textEditing.applyTextColor(OverlayEditing.toHex(textColorPicker.getValue()));
            }
        });
        textBackgroundPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_BACKGROUND));
        Icons.tooltip(textBackgroundPicker, "Text box background color (light gray by default)");
        textBackgroundPicker.setOnAction(e -> {
            if (!syncingControls) {
                textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(TextEditing.toRgba(textBackgroundPicker.getValue())));
            }
        });
        textBorderPicker = new ColorPicker(Color.TRANSPARENT);
        Icons.tooltip(textBorderPicker, "Text box border color (transparent by default)");
        textBorderPicker.setOnAction(e -> {
            if (!syncingControls) {
                textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(TextEditing.toRgba(textBorderPicker.getValue())));
            }
        });
        Button noFill = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No background", () -> {
            textBackgroundPicker.setValue(Color.TRANSPARENT);
            textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(DmProject.TRANSPARENT));
        });
        Button noBorder = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No border", () -> {
            textBorderPicker.setValue(Color.TRANSPARENT);
            textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(DmProject.TRANSPARENT));
        });
        HBox textSizeRow = row(Icons.icon(MaterialDesignF.FORMAT_SIZE), textSizeSpinner,
                Icons.icon(MaterialDesignF.FORMAT_COLOR_TEXT), textColorPicker, rotateTextLeft, rotateTextRight);
        HBox textBoxColorRow = row(Icons.icon(MaterialDesignF.FORMAT_COLOR_FILL), textBackgroundPicker, noFill,
                Icons.icon(MaterialDesignB.BORDER_COLOR), textBorderPicker, noBorder);

        // Map building
        ToggleButton snapLayers = Icons.toggle(MaterialDesignM.MAGNET,
                "Snap image layers to half-tile steps while moving / resizing");
        snapLayers.setOnAction(e -> {
            snapLayersToGrid = snapLayers.isSelected();
            status(snapLayersToGrid ? "Image layers snap to half-tile steps while moving/resizing." : "Layer snapping off.");
        });
        imageLockToggle = Icons.toggle(MaterialDesignL.LOCK_OUTLINE,
                "Lock / unlock the image layer — while locked, map images can't be selected, moved, resized or deleted "
                        + "(lights, doors and all other tools still work)");
        imageLockToggle.setOnAction(e -> {
            if (!syncingControls) {
                setImageLayerLocked(imageLockToggle.isSelected());
            }
        });
        updateImageLockToggle();
        HBox portalRow = row(toolButtons.get(EditorTool.DOOR_DRAW), toolButtons.get(EditorTool.WINDOW_DRAW),
                toolButtons.get(EditorTool.ROOM_LABEL));
        HBox buildRow = row(toolButtons.get(EditorTool.WALL_DRAW), toolButtons.get(EditorTool.WALL_ERASE), wallLayerToggle,
                Icons.separator(), imageLockToggle, snapLayers,
                Icons.button(MaterialDesignI.IMAGE_PLUS,
                        "Add an image layer (or drag image files onto the map). Move it with Select, resize at the corner.",
                        () -> mapSession.chooseImageLayers(stage)));

        // Player view
        playerWindowToggle = Icons.toggle(MaterialDesignP.PROJECTOR,
                "Player window on / off (borderless fullscreen on the selected screen)");
        playerWindowToggle.setOnAction(e -> {
            if (playerWindowToggle.isSelected()) {
                playerWindow.openPlayerWindow();
            } else {
                playerWindow.closePlayerWindow();
            }
        });
        freezePlayerButton = Icons.toggle(MaterialDesignS.SNOWFLAKE,
                "Freeze — players keep seeing the current view while you prepare or switch maps");
        freezePlayerButton.setOnAction(e -> {
            playerWindow.setPlayerFrozen(freezePlayerButton.isSelected());
            status(freezePlayerButton.isSelected()
                    ? "Player view frozen. DM viewport can still be moved."
                    : "Player view unfrozen.");
        });
        ToggleButton scaleTest = Icons.toggle(MaterialDesignR.RULER_SQUARE,
                "Show a 1-inch test square on the player screen to check the scale");
        scaleTestToggle = scaleTest;
        scaleTest.setOnAction(e -> {
            if (remoteWorkspace.remoteWorkspaceReplica != null) {
                playerWindow.controlRemotePlayer(RemotePlayerSession.Action.SCALE_TEST, scaleTest.isSelected(), 0);
                return;
            }
            showScaleTestSquare = scaleTest.isSelected();
            if (remotePlayerHost != null) remotePlayerHost.outputChanged();
            status(showScaleTestSquare
                    ? "A 1-inch square is shown on the player screen. If it does not measure 1 inch, correct the screen size."
                    : "Test square hidden.");
        });
        Button handoutButton = Icons.button(MaterialDesignI.IMAGE_FRAME,
                "Handout — paste images from the clipboard and show them to the players", () -> openHandoutWindow(stage));
        playerGridToggle = Icons.toggle(MaterialDesignG.GRID,
                "Show grid over the player map (does not remove grid lines baked into the image)");
        playerGridToggle.setSelected(showPlayerGrid);
        playerGridToggle.setOnAction(e -> {
            showPlayerGrid = playerGridToggle.isSelected();
            preferences.putBoolean(PREF_PLAYER_SHOW_GRID, showPlayerGrid);
            status(showPlayerGrid ? "Player grid shown." : "Player grid hidden.");
        });
        HBox playerRow = row(playerWindowToggle, freezePlayerButton, scaleTest, handoutButton);
        gridOpacitySlider = new Slider(Tuning.GRID_OPACITY.min(), Tuning.GRID_OPACITY.max(), Tuning.GRID_OPACITY.get());
        gridOpacitySlider.setMajorTickUnit(0.01);
        gridOpacitySlider.setMinorTickCount(0);
        gridOpacitySlider.setSnapToTicks(true);
        gridOpacitySlider.setBlockIncrement(0.01);
        gridOpacitySlider.setPrefWidth(90);
        HBox.setHgrow(gridOpacitySlider, Priority.ALWAYS);
        Icons.tooltip(gridOpacitySlider, "Grid opacity (0-100%, shared with the DM background grid)");
        Label gridOpacityValue = new Label(Math.round(gridOpacitySlider.getValue() * 100) + "%");
        gridOpacityValue.getStyleClass().add("value-label");
        gridOpacitySlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            gridOpacityValue.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (!syncingControls) {
                preferences.applyEdit(Tuning.GRID_OPACITY.key(), String.valueOf(newValue.doubleValue()));
            }
        });
        HBox playerGridRow = row(playerGridToggle, gridOpacitySlider, gridOpacityValue);

        playerScreenSelector = new ComboBox<>();
        playerScreenSelector.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(playerScreenSelector, Priority.ALWAYS);
        Icons.tooltip(playerScreenSelector, "Screen used for the player window");
        playerWindow.refreshPlayerScreenSelector();
        playerScreenSelector.setOnAction(e -> {
            if (syncingControls) return;
            playerWindow.rememberSelectedPlayerScreenIndex();
            if (screenInchesSpinner != null) {
                syncingControls = true;
                try {
                    screenInchesSpinner.getValueFactory().setValue(playerWindow.loadScreenDiagonal());
                } finally {
                    syncingControls = false;
                }
            }
        });
        HBox screenRow = row(Icons.icon(MaterialDesignM.MONITOR_SHARE), playerScreenSelector);

        screenInchesSpinner = createDoubleSpinner(PlayerWindowController.diagonalMin(), PlayerWindowController.diagonalMax(), playerWindow.loadScreenDiagonal(), 0.5, 84);
        Icons.tooltip(screenInchesSpinner, "Diagonal of the player screen in inches (used for the 1-inch grid)");
        screenInchesSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!syncingControls && newValue != null) {
                preferences.putDouble(PREF_SCREEN_DIAGONAL_PREFIX + playerWindow.selectedScreenIndex(), newValue);
                LOG.info("Player screen diagonal set to {} in", newValue);
            }
        });
        tileInchesSpinner = createDoubleSpinner(Math.min(Tuning.PLAYER_TILE_INCHES_MIN.get(), Tuning.PLAYER_TILE_INCHES_MAX.get()),
                Math.max(Tuning.PLAYER_TILE_INCHES_MIN.get(), Tuning.PLAYER_TILE_INCHES_MAX.get()),
                preferences.getDouble(PREF_TILE_INCHES, 1.0), 0.05, 84);
        Icons.tooltip(tileInchesSpinner, "Size of one map tile on the player screen in inches");
        tileInchesSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!syncingControls && newValue != null) {
                preferences.putDouble(PREF_TILE_INCHES, newValue);
                LOG.info("Player tile size set to {} in", newValue);
            }
        });
        HBox diagonalRow = calibrationRow("Screen diagonal (in)", screenInchesSpinner);
        HBox tileSizeRow = calibrationRow("Tile size (in)", tileInchesSpinner);
        VBox scaleGrid = new VBox(4, diagonalRow, tileSizeRow);
        dmControlVisibility.registerRow("player", diagonalRow, "diagonal", "diagonal");
        dmControlVisibility.registerRow("player", tileSizeRow, "tileSize", "tileSize");
        dmControlVisibility.registerContainer(scaleGrid);

        playerZoomSlider = new Slider(Tuning.PLAYER_ZOOM_MIN_STEP.get(), Tuning.PLAYER_ZOOM_MAX_STEP.get(), 0);
        playerZoomSlider.setMajorTickUnit(0.05);
        playerZoomSlider.setMinorTickCount(0);
        playerZoomSlider.setSnapToTicks(true);
        playerZoomSlider.setBlockIncrement(0.05);
        playerZoomSlider.setPrefWidth(90);
        HBox.setHgrow(playerZoomSlider, Priority.ALWAYS);
        Icons.tooltip(playerZoomSlider, "Player view zoom for this map (saved with the map). 0 = calibrated tile size; "
                + "lower zooms out, higher zooms in. Double-click to reset (also via the Reset button in the player view box on the map).");
        playerZoomValue = new Label(formatPlayerZoom(0));
        playerZoomValue.getStyleClass().add("value-label");
        playerZoomSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            playerZoomValue.setText(formatPlayerZoom(newValue.doubleValue()));
            if (!syncingControls) {
                state.getProject().getViews().setPlayerZoomStep(newValue.doubleValue());
                if (!playerZoomSlider.isValueChanging()) LOG.info("Player view zoom step set to {}", formatPlayerZoom(newValue.doubleValue()));
            }
        });
        playerZoomSlider.valueChangingProperty().addListener((obs, was, changing) -> {
            if (!changing && !syncingControls) LOG.info("Player view zoom step set to {}", formatPlayerZoom(playerZoomSlider.getValue()));
        });
        playerZoomSlider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                playerZoomSlider.setValue(0);
            }
        });
        HBox playerZoomRow = row(Icons.icon(MaterialDesignM.MAGNIFY), playerZoomSlider, playerZoomValue);
        HBox.setHgrow(playerZoomRow, Priority.ALWAYS);

        HBox weatherRow = weatherRow();
        weatherIndoorsToggle = Icons.toggle(org.kordamp.ikonli.materialdesign2.MaterialDesignH.HOME_OUTLINE,
                "Weather indoors - allow the selected weather inside enclosed rooms; saved globally for this weather type.");
        weatherIndoorsToggle.setOnAction(e -> {
            WeatherType type = WeatherType.from(currentWeather().getType());
            if (type != WeatherType.NONE) {
                LOG.info("Weather indoors for {} set to {}", type.label(), weatherIndoorsToggle.isSelected());
                preferences.applyEdit(Tuning.weather(type.key()).indoors().key(),
                        String.valueOf(weatherIndoorsToggle.isSelected()));
            }
            syncWeatherIndoorsToggle();
        });
        HBox weatherIndoorsRow = row(weatherIndoorsToggle, new Label("Weather indoors"));
        HBox lightningIntervalRow = lightningIntervalRow();

        dmControlVisibility.registerRow("tools", toolsRow, "select", "ping", "laser", null, "undo", "redo");
        dmControlVisibility.registerRow("fog", fogToolsRow, "enabled", null, "revealBrush", "hideBrush", "revealRect", "hideRect");
        dmControlVisibility.registerRow("fog", fogFillRow, "revealAll", "hideAll", "revealRoom", null, "brushSize");
        dmControlVisibility.register("fog.sharpness", fogSharpnessRow);
        dmControlVisibility.registerRow("fog", fogEffectsRow, "fade", "softness", "softness", "softness");
        dmControlVisibility.registerRow("lighting", lightRow, "torch", "candle", "campfire", "magic", null, "remove", null, "flicker");
        dmControlVisibility.registerRow("lighting", revealRow, null, "revealPersistent", "revealWhileLit", "revealNone");
        dmControlVisibility.registerRow("lighting", timeSegment, "day", "dawn", "dusk", "night");
        dmControlVisibility.registerRow("lighting", timeRow, "", null, "on", "off");
        dmControlVisibility.register("lighting.ambient", ambientBrightnessRow);
        dmControlVisibility.register("lighting.tint", lightTintRow);
        dmControlVisibility.register("lighting.brightCore", brightCoreRow);
        dmControlVisibility.register("lighting.hint", lightHint);
        dmControlVisibility.registerRow("weather", weatherRow, "type", "intensity", "intensity");
        dmControlVisibility.register("weather.indoors", weatherIndoorsRow);
        dmControlVisibility.registerRow("weather", lightningIntervalRow,
                "lightningInterval", "lightningInterval", "lightningInterval");
        dmControlVisibility.registerRow("effects", effectToolsRow, "circle", "rectangle", "brush", "pen", "line", null, "delete", "clear");
        dmControlVisibility.registerRow("effects", effectStyleRow, "color", "opacity", "players");
        dmControlVisibility.registerRow("effects", effectTextureRow, "texture", "border", "light", "layer", "animations");
        dmControlVisibility.register("effects.brushSize", effectBrushRow);
        dmControlVisibility.registerRow("text", textToolsRow, "add", "layer", "autoSize", "players", null, "delete");
        dmControlVisibility.registerRow("text", textSizeRow, "size", "size", "color", "color", "rotateLeft", "rotateRight");
        dmControlVisibility.registerRow("text", textBoxColorRow, "background", "background", "noBackground", "border", "border", "noBorder");
        dmControlVisibility.registerRow("building", buildRow, "drawWall", "eraseWall", "wallLayer", null, "lock", "snap", "addImage");
        dmControlVisibility.registerRow("building", portalRow, "drawDoor", "drawWindow", "roomLabel");
        dmControlVisibility.registerRow("player", playerRow, "window", "freeze", "scaleTest", "handout");
        dmControlVisibility.registerRow("player", playerGridRow, "grid", "gridOpacity", "gridOpacity");
        dmControlVisibility.register("player.screen", screenRow);
        dmControlVisibility.register("player.zoom", playerZoomRow);

        if (Tuning.AUDIO_ENABLED.get()) {
            audioControls = new AudioControls(preferences, () -> primaryStage);
            audioControls.setApiControlsChangedHandler(this::registerAudioApiControls);
        }

        chatView = new dmmt.ui.DmChatView(preferences.getBoolean("ui.chat.secretRoll", false),
                secret -> preferences.putBoolean("ui.chat.secretRoll", secret));
        chatSection = new ControlSection("Chat", MaterialDesignC.CHAT_OUTLINE, "chat", chatView);
        chatSection.addHeaderAction(Icons.button(org.kordamp.ikonli.materialdesign2.MaterialDesignO.OPEN_IN_NEW,
                "Pop the chat out into its own window", onlinePlay::popOutChat));
        var chatIcon = Icons.icon(MaterialDesignC.CHAT_OUTLINE);
        var unreadDot = new javafx.scene.shape.Circle(4);
        unreadDot.getStyleClass().add("rail-unread-dot");
        unreadDot.setMouseTransparent(true);
        unreadDot.visibleProperty().bind(chatView.unreadProperty());
        StackPane chatGraphic = new StackPane(chatIcon, unreadDot);
        StackPane.setAlignment(unreadDot, Pos.TOP_RIGHT);
        chatSection.railButton().setGraphic(chatGraphic);
        compendiumButton = Icons.toggle(org.kordamp.ikonli.materialdesign2.MaterialDesignB.BOOK_OPEN_VARIANT, "Compendium");
        compendiumButton.getStyleClass().add("rail-toggle");
        compendiumButton.setOnAction(event -> {
            if (!compendiumButton.isSelected()) {
                compendiumWindow.requestClose();
                compendiumButton.setSelected(compendiumWindow.isShowing());
            } else if (onlineController != null && onlineController.running()) {
                compendiumWindow.show(mapCenter, onlineController.server(), () -> compendiumButton.setSelected(false));
            } else {
                compendiumButton.setSelected(false);
                status("Start hosting a campaign before opening the compendium.");
            }
        });
        customEffectsButton = Icons.toggle(org.kordamp.ikonli.materialdesign2.MaterialDesignA.AUTO_FIX,
                "Custom effects: give buffs and debuffs to player characters");
        customEffectsButton.getStyleClass().add("rail-toggle");
        customEffectsButton.setOnAction(event -> {
            customEffectsButton.setSelected(false);
            if (onlineController != null && onlineController.running()) {
                dmmt.ui.DmEffectsDialog.show(primaryStage, onlineController.campaign(), onlineController.server());
            } else {
                status("Start hosting a campaign before applying custom effects.");
            }
        });
        handoutsPanel = new dmmt.ui.HandoutsPanel(() -> mapCenter, this::status);
        filesSection = new ControlSection("Handouts", org.kordamp.ikonli.materialdesign2.MaterialDesignF.FOLDER_IMAGE, "files", handoutsPanel);

        measureGroup = new ToggleGroup();
        measureColorPicker = new ColorPicker(Color.web(dmmt.online.Campaign.DEFAULT_DM_COLOR));
        Icons.tooltip(measureColorPicker, "Color for new measurements");
        HBox measureRow = row();
        for (var spec : List.of(
                new Object[]{"distance", MaterialDesignR.RULER, "Distance: drag from a start point to an end point"},
                new Object[]{"radius", MaterialDesignC.CIRCLE_OUTLINE, "Radius: drag from the centre outward"},
                new Object[]{"cone", MaterialDesignT.TRIANGLE_OUTLINE, "Cone: drag from the tip outward (60 degrees)"},
                new Object[]{"rect", MaterialDesignR.RECTANGLE_OUTLINE, "Rectangle: drag corner to corner"})) {
            String kind = (String) spec[0];
            ToggleButton button = Icons.toggle((org.kordamp.ikonli.Ikon) spec[1], (String) spec[2]);
            button.setUserData(kind);
            button.setToggleGroup(measureGroup);
            button.setOnAction(e -> canvas.setMeasureMode(button.isSelected() ? kind : null));
            measureRow.getChildren().add(button);
        }
        Label measureHint = new Label("Drag on the map to measure in tiles and Daggerheart ranges (Melee 1, Very Close 3, "
                + "Close 6, Far 12, Very Far beyond). Shapes are shared with players and stay until you click their x. "
                + "Esc leaves the tool.");
        measureHint.getStyleClass().add("muted");
        measureHint.setWrapText(true);
        measureHint.setPrefWidth(220);
        measureHint.setMinHeight(Region.USE_PREF_SIZE);
        dmControlVisibility.registerRow("online.measure", measureRow, "distance", "radius", "cone", "rect");
        dmControlVisibility.register("online.measure.hint", measureHint);
        dmControlVisibility.register("online.measure.color", measureColorPicker);
        ControlSection measureSection = new ControlSection("Measure", MaterialDesignR.RULER, "measure",
                measureRow, measureColorPicker, measureHint);

        List<ControlSection> sectionList = List.of(
                chatSection,
                measureSection,
                filesSection,
                new ControlSection("Tools", MaterialDesignC.CURSOR_DEFAULT, "tools", toolsRow),
                new ControlSection("Fog of war", MaterialDesignW.WEATHER_FOG, "fog", fogToolsRow, fogFillRow, fogSharpnessRow, fogEffectsRow),
                new ControlSection("Lighting", MaterialDesignL.LIGHTBULB_OUTLINE, "lighting", lightRow, revealRow, timeRow, ambientBrightnessRow, lightTintRow, brightCoreRow, lightHint),
                new ControlSection("Weather", MaterialDesignW.WEATHER_PARTLY_RAINY, "weather",
                        weatherRow, weatherIndoorsRow, lightningIntervalRow),
                new ControlSection("Effects", MaterialDesignF.FORMAT_PAINT, "effects",
                        effectToolsRow, effectStyleRow, effectTextureRow, effectBrushRow),
                new ControlSection("Text", MaterialDesignT.TEXT_BOX_OUTLINE, "text",
                        textToolsRow, textSizeRow, textBoxColorRow),
                new ControlSection("Map building", MaterialDesignW.WALL, "building", buildRow, portalRow),
                new ControlSection("Player view", MaterialDesignP.PROJECTOR, "player",
                        playerRow, playerGridRow, screenRow, scaleGrid, playerZoomRow),
                new ControlSection("Performance", MaterialDesignS.SPEEDOMETER, "performance",
                        frameRateGrid()));

        // The flyout shows one section at a time; its icon on the rail opens and closes it.
        VBox flyout = new VBox();
        flyout.getStyleClass().add("dm-flyout");
        flyout.setPrefWidth(268);
        flyout.setMaxWidth(268);
        flyout.setVisible(false);
        flyout.setManaged(false);
        boolean[] chatShown = {false};
        ScrollPane scroll = new ScrollPane(flyout) {
            @Override
            protected double computePrefHeight(double width) {
                var in = getInsets();
                if (chatShown[0] && mapCenter != null) {
                    double reserved = fearOverlay == null ? 14 : fearOverlay.reservedHeight();
                    return Math.max(260, mapCenter.getHeight() - 10 - reserved);
                }
                double inner = width < 0 ? getPrefWidth() - in.getLeft() - in.getRight() : width - in.getLeft() - in.getRight();
                return Math.ceil(flyout.prefHeight(Math.max(0, inner)) + in.getTop() + in.getBottom()) + 2;
            }
        };
        flyoutRelayout = scroll::requestLayout;
        if (mapCenter != null) mapCenter.heightProperty().addListener((o, a, b) -> scroll.requestLayout());
        scroll.getStyleClass().add("dm-flyout-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setMinHeight(0);
        scroll.setPrefWidth(268);
        scroll.setMaxWidth(268);
        scroll.setMaxHeight(Region.USE_PREF_SIZE);
        scroll.setVisible(false);
        scroll.setManaged(false);

        ToggleGroup railGroup = new ToggleGroup();
        VBox rail = new VBox(4);
        rail.getStyleClass().add("dm-rail");
        rail.setMaxHeight(Region.USE_PREF_SIZE);
        for (ControlSection section : sectionList) {
            dmSections.put(section.id(), section);
            section.railButton().setToggleGroup(railGroup);
            rail.getChildren().add(section.railButton());
            if (section.id().equals("measure")) rail.getChildren().add(compendiumButton);
            if (section.id().equals("files")) rail.getChildren().add(customEffectsButton);
        }
        railGroup.selectedToggleProperty().addListener((observable, oldToggle, newToggle) -> {
            flyout.getChildren().clear();
            if (newToggle != null) {
                flyout.getChildren().add(dmSections.get((String) newToggle.getUserData()));
            }
            boolean open = newToggle != null;
            boolean chatOpen = open && "chat".equals(newToggle.getUserData());
            double width = chatOpen || open && "files".equals(newToggle.getUserData()) ? 320 : 268;
            flyout.setPrefWidth(width);
            flyout.setMaxWidth(width);
            scroll.setPrefWidth(width);
            scroll.setMaxWidth(width);
            chatShown[0] = chatOpen;
            scroll.setFitToHeight(chatOpen);
            if (chatOpen) {
                VBox.setVgrow(dmSections.get("chat"), javafx.scene.layout.Priority.ALWAYS);
            }
            scroll.requestLayout();
            // The page stays loaded while the flyout is closed; it only learns whether it is on screen.
            if (onlinePlay.chatStage == null) chatView.setShown(chatOpen);
            scroll.setVisible(open);
            scroll.setManaged(open);
            flyout.setVisible(open);
            flyout.setManaged(open);
        });
        applySectionVisibility();

        // Not shown in the rail: the status bar cog opens the settings, but both stay reachable through the local API.
        Button settingsButton = Icons.button(MaterialDesignC.COG_OUTLINE, "Settings: all options that are not part of the DM controls, "
                + "and which tabs and individual controls are shown", this::openSettings);
        Button toggleOverlay = Icons.button(MaterialDesignT.TUNE_VARIANT, "Close the open DM controls section, or open the first one", null);
        toggleOverlay.setOnAction(e -> {
            if (railGroup.getSelectedToggle() != null) {
                railGroup.selectToggle(null);
                return;
            }
            sectionList.stream().map(ControlSection::railButton).filter(ToggleButton::isManaged).findFirst()
                    .ifPresent(button -> railGroup.selectToggle(button));
        });
        extraApiControls.put("ui.controls", toggleOverlay);
        extraApiControls.put("ui.panelSettings", settingsButton);

        HBox panel = new HBox(6, scroll, rail);
        panel.setAlignment(Pos.TOP_RIGHT);
        panel.setFillHeight(false);
        panel.setMaxWidth(Region.USE_PREF_SIZE);
        panel.setMaxHeight(Region.USE_PREF_SIZE);
        panel.setPickOnBounds(false);
        canvas.setActiveTool(EditorTool.SELECT);
        syncControlsFromProject();
        return panel;
    }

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

    private void openSettings() {
        LOG.info("Opening the settings window");
        SettingsWindow.show(primaryStage, preferences, () -> {
            LOG.info("Settings applied from the settings window");
            applySectionVisibility();
            playerWindow.applyPlayerGridSetting();
            syncWeatherIndoorsToggle();
            applyApiUrlOptionVisibility();
            applyLocalApiSettings();
            synchronizeAudioControls();
        }, query -> remoteSession.remoteConnectionController == null
                ? java.util.concurrent.CompletableFuture.failedFuture(
                        new java.io.IOException("No connected host is available for folder browsing."))
                : remoteSession.remoteConnectionController.directories(query));
    }

    void applyApiUrlOptionVisibility() {
        boolean visible = Tuning.API_SHOW_URL_OPTIONS.get();
        if (controlApi != null) {
            controlApi.setUrlOptionsVisible(visible);
        }
        if (mapBrowser != null) {
            mapBrowser.setApiUrlOptionsVisible(visible);
        }
    }

    /**
     * Registers the audio endpoints of the status bar group and the overlay, including one toggle per music
     * category and per sound effect; called again whenever the library changed (3.35.6).
     */
    void registerAudioApiControls() {
        if (controlApi == null) return;
        if (audioControls == null || !Tuning.AUDIO_ENABLED.get()) {
            controlApi.replaceGroup("audio", Map.of());
            return;
        }
        controlApi.replaceGroup("audio", audioControls.apiControls());
    }

    /** Shows or hides the tabs of the DM controls according to the {@code ui.sections.hidden} setting. */
    void applySectionVisibility() {
        dmControlVisibility.apply(preferences.hiddenControls());
        onlinePlay.updateCountdownOverlay();
        updateSelectionControls();
        java.util.Set<String> hidden = preferences.hiddenSections();
        if (tokenBrowserToggle != null) {
            boolean visible = !hidden.contains("tokens") && !preferences.hiddenControls().contains("tokens.browser");
            tokenBrowserToggle.setVisible(visible);
            tokenBrowserToggle.setManaged(visible);
            if (!visible) mapBrowserToggle.setSelected(true);
        }
        if (sessionToggle != null) {
            boolean active = remoteSession.remoteSessionActive();
            boolean visible = active || !hidden.contains("session") && !preferences.hiddenControls().contains("session.browser");
            sessionToggle.setVisible(visible);
            sessionToggle.setManaged(visible);
            if (!visible && sessionToggle.isSelected()) mapBrowserToggle.setSelected(true);
        }
        if (onlineToggle != null) {
            boolean visible = onlineController != null && onlineController.running()
                    || !hidden.contains("online") && !preferences.hiddenControls().contains("online.browser");
            onlineToggle.setVisible(visible);
            onlineToggle.setManaged(visible);
            if (!visible && onlineToggle.isSelected()) mapBrowserToggle.setSelected(true);
        }
        updateOnlineSidebarVisibility();
        dmSections.forEach((id, section) -> {
            boolean hostingNow = onlineController != null && onlineController.running() && onlineController.campaign() != null;
            boolean show = "chat".equals(id)
                    ? hostingNow && !preferences.hiddenControls().contains("online.chat")
                    : "measure".equals(id)
                    ? hostingNow && !preferences.hiddenControls().contains("online.measure")
                    : "files".equals(id)
                    ? hostingNow && !preferences.hiddenControls().contains("online.files")
                    : !hidden.contains(id);
            section.railButton().setVisible(show);
            section.railButton().setManaged(show);
            if (!show) {
                section.railButton().setSelected(false);
                if ("measure".equals(id) && (canvas.measureMode != null || canvas.measureDraft != null)) {
                    canvas.cancelMeasureDraft();
                    canvas.setMeasureMode(null);
                }
            }
        });
        onlinePlay.syncDmChat();
        if (compendiumButton != null) {
            boolean hosting = onlineController != null && onlineController.running() && onlineController.campaign() != null;
            boolean visible = hosting && !preferences.hiddenControls().contains("online.compendium");
            compendiumButton.setVisible(visible);
            compendiumButton.setManaged(visible);
            compendiumWindow.syncSession(hosting ? onlineController.server() : null);
            for (var sheet : new ArrayList<>(onlinePlay.characterSheets.values()))
                sheet.syncSession(hosting ? onlineController.server() : null);
        }
        if (customEffectsButton != null) {
            boolean visible = onlineController != null && onlineController.running() && onlineController.campaign() != null
                    && !preferences.hiddenControls().contains("online.customEffects");
            customEffectsButton.setVisible(visible);
            customEffectsButton.setManaged(visible);
        }
        if (handoutsPanel != null) {
            boolean hosting = onlineController != null && onlineController.running() && onlineController.campaign() != null;
            handoutsPanel.bind(hosting ? onlineController.server() : null);
        }
    }

    /**
     * Floats the party strip at the left edge of the map, below the DM overlays, and moves the level switcher and the
     * connected-players overlay right so the strip (or the open panel) never covers them.
     */
    private void placePartyDock(dmmt.ui.PartyDock dock) {
        if (mapCenter == null) return;
        StackPane.setAlignment(dock, Pos.TOP_LEFT);
        StackPane.setMargin(dock, new Insets(10));
        mapCenter.getChildren().add(dock);
        Runnable fit = () -> {
            double bottom = connectedPlayersOverlay != null && connectedPlayersOverlay.isVisible()
                    && dock.openProperty().get() ? connectedPlayersOverlay.getHeight() + 24 + 8 : 0;
            dock.setMaxHeight(Math.max(120, mapCenter.getHeight() - 20 - bottom));
        };
        mapCenter.heightProperty().addListener((obs, was, now) -> fit.run());
        dock.openProperty().addListener((obs, was, now) -> fit.run());
        if (connectedPlayersOverlay != null) {
            connectedPlayersOverlay.heightProperty().addListener((obs, was, now) -> fit.run());
            connectedPlayersOverlay.visibleProperty().addListener((obs, was, now) -> fit.run());
            connectedPlayersOverlay.translateXProperty().bind(javafx.beans.binding.Bindings.when(dock.visibleProperty())
                    .then(dock.stripWidthProperty().add(4)).otherwise(0));
        }
        if (multiLevel.levelSwitcher != null) {
            multiLevel.levelSwitcher.translateXProperty().bind(javafx.beans.binding.Bindings.when(dock.visibleProperty())
                    .then(dock.widthProperty().add(8)).otherwise(0));
        }
        fit.run();
    }

    void updateOnlineSidebarVisibility() {
        if (onlinePanel == null || onlineController == null || leftColumn == null) return;
        java.util.Set<String> hiddenSections = preferences.hiddenSections();
        java.util.Set<String> hiddenControls = preferences.hiddenControls();
        boolean available = onlineController.running()
                || !hiddenSections.contains("online") && !hiddenControls.contains("online.browser");
        dmmt.ui.PartyDock dock = onlinePanel.partyDock();
        boolean showParty = available && !hiddenControls.contains("online.party")
                && (onlinePanel.selectedCampaign() != null || dock.hasMapAdversaries());
        dock.setVisible(showParty);
        dock.setManaged(showParty);
    }

    private HBox row(javafx.scene.Node... nodes) {
        HBox row = new HBox(nodes);
        row.getStyleClass().add("control-row");
        return row;
    }

    private HBox calibrationRow(String title, javafx.scene.Node control) {
        Label label = mutedLabel(title);
        label.setMinWidth(136);
        HBox box = new HBox(8, label, control);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    private Label mutedLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("muted");
        return label;
    }

    /** A brush size slider; all brush sliders share one value. */
    private HBox brushSlider() {
        Slider slider = new Slider(Math.min(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()), Math.max(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()), brushSize.get());
        slider.setMajorTickUnit(0.1);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.1);
        slider.valueProperty().bindBidirectional(brushSize);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Brush size in tiles — Alt + mouse wheel over the map with a fog brush, Draw or Line");
        Label value = new Label();
        value.getStyleClass().add("value-label");
        value.textProperty().bind(brushSize.asString("%.1f t"));
        FontIcon icon = Icons.icon(MaterialDesignB.BRUSH);
        icon.getStyleClass().add("muted-icon");
        HBox box = row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /**
     * Global fog edge sharpness (fog cells per grid cell). Stored in the settings file so it applies
     * to every project; the fog mask is resampled when the slider is released.
     */
    private HBox fogSharpnessSlider() {
        int initial = FogService.getCellsPerGrid();
        Slider slider = new Slider(FogService.minCellsPerGrid(), FogService.maxCellsPerGrid(), initial);
        slider.setMajorTickUnit(1);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(1);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Fog shadow edge sharpness (fog cells per tile, applies to all maps). "
                + "Higher is smoother but uses more memory and CPU.");
        Label value = new Label(initial + "/t");
        value.getStyleClass().add("value-label");
        Runnable apply = () -> {
            int cells = (int) Math.round(slider.getValue());
            if (cells != FogService.getCellsPerGrid()) {
                FogService.setCellsPerGrid(cells);
                preferences.putInt(PREF_FOG_CELLS_PER_GRID, FogService.getCellsPerGrid());
                status("Fog sharpness: " + FogService.getCellsPerGrid() + " cells per tile.");
            }
        };
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue()) + "/t");
            if (!slider.isValueChanging()) {
                apply.run();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing) {
                apply.run();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignB.BLUR);
        icon.getStyleClass().add("muted-icon");
        HBox box = row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /** Global soft fog edge width and the fade-in/out toggle; both are stored in the settings file. */
    private HBox fogEffectsRow() {
        ToggleButton fade = Icons.toggle(MaterialDesignA.ANIMATION_OUTLINE,
                "Fade fog in and out when it is revealed or hidden (applies to all maps)");
        fade.setSelected(CanvasMapRenderer.isFogFadeEnabled());
        fade.setOnAction(e -> {
            CanvasMapRenderer.setFogFadeEnabled(fade.isSelected());
            preferences.putBoolean(PREF_FOG_FADE, fade.isSelected());
            lastInputNanos = System.nanoTime();
        });
        Slider slider = new Slider(0, CanvasMapRenderer.maxFogSoftness(), CanvasMapRenderer.getFogSoftness());
        slider.setBlockIncrement(0.05);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Soft fog edge width in tiles (0 = hard edge, applies to all maps)");
        Label value = new Label(Math.round(slider.getValue() * 100) + "%");
        value.getStyleClass().add("value-label");
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            double softness = Math.round(newValue.doubleValue() * 20) / 20.0;
            value.setText(Math.round(softness * 100) + "%");
            CanvasMapRenderer.setFogSoftness(softness);
            preferences.putDouble(PREF_FOG_SOFTNESS, softness);
            lastInputNanos = System.nanoTime();
        });
        FontIcon icon = Icons.icon(MaterialDesignB.BLUR_LINEAR);
        icon.getStyleClass().add("muted-icon");
        HBox box = row(fade, icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /**
     * Global strength of the light colour tint over lit areas. Stored in the settings file so it
     * applies to every light in every project; the renderer picks it up on the next frame.
     */
    /**
     * Strength of the light colour tint over lit areas on this map. Saved with the map (in {@code lighting.lightTint}
     * of the project file) so different maps can use different strengths; the renderer picks it up on the next frame.
     */
    HBox lightTintSlider() {
        double initial = CanvasMapRenderer.defaultLightTint();
        Slider slider = new Slider(CanvasMapRenderer.MIN_LIGHT_TINT, CanvasMapRenderer.maxLightTint(), initial);
        slider.setMajorTickUnit(0.01);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.01);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Light colour tint strength on this map (saved with the map). "
                + "Lower keeps the map's own colours, higher tints lit areas with the light colour. Double-click to reset.");
        Label value = new Label(Math.round(initial * 100) + "%");
        value.getStyleClass().add("value-label");
        lightTintSlider = slider;
        lightTintValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (syncingControls) {
                return;
            }
            state.getProject().getLighting().setLightTint(CanvasMapRenderer.clampLightTint(newValue.doubleValue()));
            if (!slider.isValueChanging()) {
                commitLightTint();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !syncingControls) {
                commitLightTint();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(CanvasMapRenderer.defaultLightTint());
                commitLightTint();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignP.PALETTE_OUTLINE);
        icon.getStyleClass().add("muted-icon");
        HBox box = row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /**
     * Strength of each light's bright-core highlight on this map: a small additive hot-spot at each light's own
     * position that brightens the map art underneath (not a flat overlay). Saved with the map (in
     * {@code lighting.brightCore} of the project file); the renderer picks it up on the next frame.
     */
    HBox brightCoreSlider() {
        double initial = CanvasMapRenderer.defaultBrightCore();
        Slider slider = new Slider(CanvasMapRenderer.MIN_BRIGHT_CORE, CanvasMapRenderer.maxBrightCore(), initial);
        slider.setMajorTickUnit(0.01);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.01);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Bright core strength on this map (saved with the map). "
                + "0% is off; higher brightens the map art at each light's own center instead of covering it. Double-click to reset.");
        Label value = new Label(Math.round(initial * 100) + "%");
        value.getStyleClass().add("value-label");
        brightCoreSlider = slider;
        brightCoreValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (syncingControls) {
                return;
            }
            state.getProject().getLighting().setBrightCore(CanvasMapRenderer.clampBrightCore(newValue.doubleValue()));
            if (!slider.isValueChanging()) {
                commitBrightCore();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !syncingControls) {
                commitBrightCore();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(CanvasMapRenderer.defaultBrightCore());
                commitBrightCore();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignW.WHITE_BALANCE_SUNNY);
        icon.getStyleClass().add("muted-icon");
        HBox box = row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /**
     * Ambient brightness of the current time-of-day preset for this map (saved in the project).
     * Updates live while dragging; the change is recorded as one undo step on release.
     */
    HBox ambientBrightnessSlider() {
        Slider slider = new Slider(TimeOfDayPreset.MIN_BRIGHTNESS, TimeOfDayPreset.MAX_BRIGHTNESS, 0);
        slider.setMajorTickUnit(0.05);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.05);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Ambient brightness for the current time of day on this map "
                + "(saved with the map). Raise it if e.g. Night is too dark without a light. Double-click to reset.");
        Label value = new Label(formatAmbientBrightness(0));
        value.getStyleClass().add("value-label");
        ambientBrightnessSlider = slider;
        ambientBrightnessValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(formatAmbientBrightness(newValue.doubleValue()));
            if (syncingControls) {
                return;
            }
            state.getProject().getLighting().putAmbientBrightness(state.getProject().getLighting().getTimeOfDayPreset(), newValue.doubleValue());
            if (!slider.isValueChanging()) {
                commitAmbientBrightness();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !syncingControls) {
                commitAmbientBrightness();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(0);
                commitAmbientBrightness();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignB.BRIGHTNESS_6);
        icon.getStyleClass().add("muted-icon");
        HBox box = row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /** Ambient weather of this map: type dropdown plus a subtle-to-stronger intensity slider, both undoable. */
    private HBox weatherRow() {
        weatherBox = new ComboBox<>();
        weatherBox.getItems().addAll(WeatherType.values());
        weatherBox.setValue(WeatherType.NONE);
        weatherBox.setMaxWidth(Double.MAX_VALUE);
        Icons.tooltip(weatherBox, "Ambient weather for this map, shown to DM and players above the map and below fog and text.");
        weatherBox.setOnAction(e -> {
            if (!syncingControls && weatherBox.getValue() != null) {
                changeWeather(weatherBox.getValue().key(), currentWeather().getIntensity());
            }
        });

        Slider slider = new Slider(WeatherEffects.MIN_INTENSITY, WeatherEffects.MAX_INTENSITY,
                WeatherEffects.defaultIntensity());
        slider.setMajorTickUnit(0.05);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.05);
        slider.setPrefWidth(70);
        HBox.setHgrow(slider, Priority.ALWAYS);
        Icons.tooltip(slider, "Weather intensity (rain amount for thunderstorms, not lightning frequency). Double-click to reset.");
        Label value = new Label(Math.round(slider.getValue() * 100) + "%");
        value.getStyleClass().add("value-label");
        weatherIntensitySlider = slider;
        weatherIntensityValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (syncingControls) {
                return;
            }
            state.getProject().getWeather().setIntensity(newValue.doubleValue());
            if (!slider.isValueChanging()) {
                commitWeatherIntensity();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !syncingControls) {
                commitWeatherIntensity();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(WeatherEffects.defaultIntensity());
                commitWeatherIntensity();
            }
        });
        HBox box = row(weatherBox, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    private DmProject.WeatherState currentWeather() {
        if (state.getProject().getWeather() == null) {
            state.getProject().setWeather(DmProject.WeatherState.builder().build());
        }
        return state.getProject().getWeather();
    }

    void syncWeatherIndoorsToggle() {
        if (weatherIndoorsToggle != null) {
            WeatherType type = WeatherType.from(currentWeather().getType());
            weatherIndoorsToggle.setSelected(type.indoors());
            weatherIndoorsToggle.setDisable(type == WeatherType.NONE);
        }
    }

    private HBox lightningIntervalRow() {
        Label label = new Label("Lightning interval");
        Slider slider = new Slider(WeatherEffects.MIN_LIGHTNING_INTERVAL, WeatherEffects.MAX_LIGHTNING_INTERVAL,
                Tuning.WEATHER_LIGHTNING_INTERVAL.get());
        slider.setBlockIncrement(1);
        slider.setPrefWidth(70);
        HBox.setHgrow(slider, Priority.ALWAYS);
        Icons.tooltip(slider, "Seconds between lightning strikes, with natural variation. Lower = more frequent; independent of rain intensity. Double-click to reset.");
        Label value = new Label();
        value.getStyleClass().add("value-label");
        lightningIntervalSlider = slider;
        lightningIntervalValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(String.format(java.util.Locale.ROOT, "%.1f s", newValue.doubleValue()));
            if (syncingControls) {
                return;
            }
            currentWeather().setLightningIntervalSeconds(newValue.doubleValue());
            if (!slider.isValueChanging()) {
                commitLightningInterval();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !syncingControls) {
                commitLightningInterval();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(Tuning.WEATHER_LIGHTNING_INTERVAL.get());
                commitLightningInterval();
            }
        });
        slider.setDisable(true);
        value.setText(String.format(java.util.Locale.ROOT, "%.1f s", slider.getValue()));
        return row(label, slider, value);
    }

    private void commitLightningInterval() {
        double before = lightningIntervalCommitted;
        double after = currentWeather().getLightningIntervalSeconds();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        lightningIntervalCommitted = after;
        editorHistory.record("Change lightning interval",
                () -> setLightningInterval(after), () -> setLightningInterval(before));
    }

    private void setLightningInterval(double seconds) {
        currentWeather().setLightningIntervalSeconds(WeatherEffects.clampLightningInterval(seconds));
        syncControlsFromProject();
    }

    private void changeWeather(String typeKey, double intensity) {
        DmProject.WeatherState weather = currentWeather();
        String beforeType = weather.getType();
        double beforeIntensity = weather.getIntensity();
        if (WeatherType.from(beforeType) == WeatherType.from(typeKey)) {
            return;
        }
        editorHistory.execute(
                "Change weather",
                () -> setWeather(typeKey, intensity),
                () -> setWeather(beforeType, beforeIntensity)
        );
        status("Weather: " + WeatherType.from(typeKey).label());
    }

    private void commitWeatherIntensity() {
        double before = weatherIntensityCommitted;
        double after = currentWeather().getIntensity();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        weatherIntensityCommitted = after;
        String typeKey = currentWeather().getType();
        editorHistory.record(
                "Change weather intensity",
                () -> setWeather(typeKey, after),
                () -> setWeather(typeKey, before)
        );
    }

    private void setWeather(String typeKey, double intensity) {
        DmProject.WeatherState weather = currentWeather();
        weather.setType(WeatherType.from(typeKey).key());
        weather.setIntensity(WeatherEffects.clampIntensity(intensity));
        syncControlsFromProject();
    }

    private static String formatPlayerZoom(double step) {
        return Math.round(Math.pow(2, step) * 100) + "%";
    }

    private static String formatAmbientBrightness(double brightness) {
        long percent = Math.round(brightness * 100);
        return (percent > 0 ? "+" : "") + percent + "%";
    }

    private void commitAmbientBrightness() {
        String presetName = state.getProject().getLighting().getTimeOfDayPreset();
        double before = ambientBrightnessCommitted;
        double after = state.getProject().getLighting().ambientBrightnessFor(presetName);
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        ambientBrightnessCommitted = after;
        TimeOfDayPreset preset = TimeOfDayPreset.from(presetName);
        editorHistory.record(
                "Change " + preset.label().toLowerCase(Locale.ROOT) + " brightness",
                () -> setAmbientBrightness(presetName, after),
                () -> setAmbientBrightness(presetName, before)
        );
        status(preset.label() + " brightness on this map: " + formatAmbientBrightness(after) + ".");
    }

    private void setAmbientBrightness(String presetName, double brightness) {
        state.getProject().getLighting().putAmbientBrightness(presetName, brightness);
        syncControlsFromProject();
    }

    private void commitLightTint() {
        double before = lightTintCommitted;
        double after = state.getProject().getLighting().getLightTint();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        lightTintCommitted = after;
        editorHistory.record(
                "Change light tint",
                () -> setLightTint(after),
                () -> setLightTint(before)
        );
        status("Light tint on this map: " + Math.round(after * 100) + "%.");
    }

    private void setLightTint(double value) {
        state.getProject().getLighting().setLightTint(CanvasMapRenderer.clampLightTint(value));
        syncControlsFromProject();
    }

    private void commitBrightCore() {
        double before = brightCoreCommitted;
        double after = state.getProject().getLighting().getBrightCore();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        brightCoreCommitted = after;
        editorHistory.record(
                "Change bright core",
                () -> setBrightCore(after),
                () -> setBrightCore(before)
        );
        status("Bright core on this map: " + Math.round(after * 100) + "%.");
    }

    private void setBrightCore(double value) {
        state.getProject().getLighting().setBrightCore(CanvasMapRenderer.clampBrightCore(value));
        syncControlsFromProject();
    }

    private static Ikon timeOfDayIcon(TimeOfDayPreset preset) {
        return switch (preset) {
            case DAY -> MaterialDesignW.WEATHER_SUNNY;
            case DAWN -> MaterialDesignW.WEATHER_SUNSET_UP;
            case DUSK -> MaterialDesignW.WEATHER_SUNSET_DOWN;
            case NIGHT -> MaterialDesignW.WEATHER_NIGHT;
        };
    }

    private void changeTimeOfDay(TimeOfDayPreset preset) {
        String before = state.getProject().getLighting().getTimeOfDayPreset();
        String after = preset.name();
        if (after.equalsIgnoreCase(before)) {
            return;
        }
        editorHistory.execute(
                "Change time of day",
                () -> setTimeOfDay(after),
                () -> setTimeOfDay(before)
        );
        status("Time of day: " + preset.label());
    }

    // ---- Active tool feedback (chip + cursor) ----

    // ---- Map library integration ----

    private VBox createLibrarySidebar() {
        mapBrowser = new MapBrowser(mapLibrary, createBrowserHost(), new RecentMaps(preferences));
        mapBrowser.addAction(mapSession.createAutoSaveMenu());
        tokenBrowser = new dmmt.ui.TokenBrowser(tokenLibrary, tokenEditing::tokenDefinitionChanged);
        mapBrowserToggle = new ToggleButton("Maps");
        mapBrowserToggle.setGraphic(Icons.icon(MaterialDesignM.MAP_OUTLINE));
        tokenBrowserToggle = new ToggleButton("Tokens");
        tokenBrowserToggle.setGraphic(Icons.icon(org.kordamp.ikonli.materialdesign2.MaterialDesignA.ACCOUNT_CIRCLE_OUTLINE));
        sessionToggle = new ToggleButton("DM Link");
        sessionToggle.setGraphic(Icons.icon(org.kordamp.ikonli.materialdesign2.MaterialDesignL.LAN_CONNECT));
        sessionToggle.getProperties().put("remote.lifecycle", true);
        sessionPanel = new RemoteSessionPanel(new RemoteSessionPanel.Actions() {
            @Override public RemoteHostingController host() { return remoteSession.remoteHostingController; }
            @Override public RemoteConnectionController client() { return remoteSession.remoteConnectionController; }
            @Override public java.util.concurrent.CompletableFuture<RemoteHostingController.Details> start(
                    RemoteHostingController.Configuration configuration) {
                return remoteSession.startRemoteHosting(configuration);
            }
            @Override public void connect(RemoteConnectionController.Configuration configuration, String code) {
                remoteSession.connectRemoteSession(configuration, code);
            }
            @Override public void disconnect() { remoteSession.disconnectRemoteSession(); }
        }, remoteSession.defaultRemoteSessionStorage(), remoteSession.remoteSessionWorker());
        sessionScroll = new ScrollPane(sessionPanel);
        sessionScroll.setFitToWidth(true);
        sessionScroll.getStyleClass().add("session-scroll");
        sessionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        onlineToggle = new ToggleButton("Online Play");
        onlineToggle.setGraphic(Icons.icon(org.kordamp.ikonli.materialdesign2.MaterialDesignE.EARTH));
        onlinePlay.createOnlinePlay();
        ToggleGroup libraryTabs = new ToggleGroup();
        mapBrowserToggle.setToggleGroup(libraryTabs);
        tokenBrowserToggle.setToggleGroup(libraryTabs);
        sessionToggle.setToggleGroup(libraryTabs);
        onlineToggle.setToggleGroup(libraryTabs);
        mapBrowserToggle.setSelected(true);
        HBox tabs = new HBox(mapBrowserToggle, tokenBrowserToggle, sessionToggle, onlineToggle);
        for (ToggleButton tab : List.of(mapBrowserToggle, tokenBrowserToggle)) {
            tab.setMaxWidth(Double.MAX_VALUE);
            tab.setMinWidth(Region.USE_PREF_SIZE);
            HBox.setHgrow(tab, Priority.ALWAYS);
        }
        sessionToggle.setTooltip(new Tooltip("DM Link: let another DM control this app over the LAN"));
        onlineToggle.setTooltip(new Tooltip("Online Play: campaigns, players and the browser session"));
        for (ToggleButton tab : List.of(sessionToggle, onlineToggle)) {
            tab.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            tab.getStyleClass().add("library-icon-tab");
            tab.setMinWidth(Region.USE_PREF_SIZE);
        }
        tabs.getStyleClass().add("library-tabs");
        librarySidebar = new VBox(tabs, mapBrowser);
        librarySidebar.setPrefWidth(290);
        VBox.setVgrow(mapBrowser, Priority.ALWAYS);
        VBox.setVgrow(tokenBrowser, Priority.ALWAYS);
        VBox.setVgrow(sessionScroll, Priority.ALWAYS);
        VBox.setVgrow(onlineScroll, Priority.ALWAYS);
        libraryTabs.selectedToggleProperty().addListener((obs, was, selected) -> {
            if (selected == null) {
                libraryTabs.selectToggle(mapBrowserToggle);
                return;
            }
            if (selected == mapBrowserToggle || selected == tokenBrowserToggle) {
                preferences.put(PREF_LIBRARY_LAST_TAB, selected == tokenBrowserToggle ? "tokens" : "maps");
            }
            if (selected == onlineToggle) onlinePanel.show();
            librarySidebar.getChildren().set(1, selected == tokenBrowserToggle ? tokenBrowser
                    : selected == sessionToggle ? sessionScroll
                    : selected == onlineToggle ? onlineScroll : mapBrowser);
        });
        libraryTabs.selectToggle("tokens".equalsIgnoreCase(preferences.get(PREF_LIBRARY_LAST_TAB, "maps"))
                ? tokenBrowserToggle : mapBrowserToggle);
        dmControlVisibility.register("tokens.browser", tokenBrowserToggle);
        dmControlVisibility.register("session.browser", sessionToggle);
        dmControlVisibility.register("online.browser", onlineToggle);
        dmControlVisibility.register("online.chat", chatSection.railButton());
        dmControlVisibility.register("online.measure", dmSections.get("measure").railButton());
        dmControlVisibility.register("online.compendium", compendiumButton);
        dmControlVisibility.register("online.files", filesSection.railButton());
        dmControlVisibility.register("online.customEffects", customEffectsButton);
        handoutsPanel.controls().forEach((id, node) -> dmControlVisibility.register(id, node));
        onlinePanel.controls().forEach((id, node) -> dmControlVisibility.register(id, node));
        dmControlVisibility.register("online.party", onlinePanel.partyDock().openToggle());
        dmControlVisibility.register("online.party.showDisabled", onlinePanel.partyDock().showDisabledToggle());
        if (fearOverlay != null) fearOverlay.controls().forEach((id, node) -> dmControlVisibility.register(id, node));
        tokenBrowser.controls().forEach((id, node) -> dmControlVisibility.register(id, node));
        dmmt.ui.PartyDock partyDock = onlinePanel.partyDock();
        partyDock.pinnedProperty().set(preferences.getBoolean(PREF_PARTY_PINNED, false));
        partyDock.showDisabledProperty().set(preferences.getBoolean(PREF_PARTY_SHOW_DISABLED, false));
        partyDock.pinnedProperty().addListener((obs, oldValue, value) ->
                preferences.putBoolean(PREF_PARTY_PINNED, value));
        partyDock.showDisabledProperty().addListener((obs, oldValue, value) ->
                preferences.putBoolean(PREF_PARTY_SHOW_DISABLED, value));
        placePartyDock(partyDock);
        leftColumn = new VBox(librarySidebar);
        leftColumn.getStyleClass().add("left-column");
        leftColumn.setPrefWidth(290);
        VBox.setVgrow(librarySidebar, Priority.ALWAYS);
        applySectionVisibility();
        return librarySidebar;
    }

    private MapBrowser.Host createBrowserHost() {
        return new MapBrowser.Host() {
            @Override
            public void newMap() {
                mapSession.handleNewMap();
            }

            @Override
            public void newMapIn(Path folder) {
                mapSession.handleNewMapIn(folder);
            }

            @Override
            public void importMap(Path suggestedFolder) {
                handleImportDd2vtt(suggestedFolder);
            }

            @Override
            public void importMapFolder(Path suggestedFolder) {
                handleImportDd2vttFolder(suggestedFolder);
            }

            @Override
            public void saveMap() {
                mapSession.handleSave();
            }

            @Override
            public void rotateMap(boolean clockwise) {
                rotateMapInPlace(clockwise);
            }

            @Override
            public void openMap(Path mapFile) {
                mapSession.openMapFromLibrary(mapFile);
            }

            @Override
            public Path currentMapFile() {
                return mapSession.openMapFile();
            }

            @Override
            public String currentLevelName() {
                MultiLevelManifest.Level level = mapSession.currentLevel();
                return level == null ? null : level.getName();
            }

            @Override
            public List<MapBrowser.PlayerLocation> playerLocations() {
                if (!onlineMaps.onlineHosted() || state.getProject() == null) return List.of();
                OnlineMapCoordinator.OnlinePlayerMap live = onlineMaps.currentOnlineMap();
                List<OnlineMapCoordinator.OnlinePlayerMap> maps = new ArrayList<>();
                if (onlineMaps.onlineMapOccupied(live.key(), live.key())) maps.add(live);
                for (OnlineMapCoordinator.ParkedOnlineMap entry : onlineMaps.onlinePlayerMaps.values()) maps.add(entry.map);
                List<MapBrowser.PlayerLocation> locations = new ArrayList<>();
                for (OnlineMapCoordinator.OnlinePlayerMap map : maps) {
                    if (map.target() == null) continue;
                    Path file = map.target().manifest() == null ? map.target().file() : map.target().manifest();
                    String names = onlineMaps.onlinePlayerMaps.isEmpty() ? "" : onlineMaps.onlinePlayerNamesOn(map.key(), live.key());
                    locations.add(new MapBrowser.PlayerLocation(file, map.levelName(), names));
                }
                return locations;
            }

            @Override
            public void importMultiLevelMap(Path suggestedFolder) {
                multiLevel.handleImportMultiLevel(suggestedFolder);
            }

            @Override
            public void mergeIntoMultiLevelMap(List<MapLibraryService.Entry> maps) {
                multiLevel.handleMergeIntoMultiLevel(maps);
            }

            @Override
            public void manageLevels(Path manifestFile) {
                multiLevel.handleManageLevels(manifestFile);
            }

            @Override
            public void manageTags(List<MapLibraryService.Entry> maps) {
                handleManageTags(maps);
            }

            @Override
            public void exportMaps(List<MapLibraryService.Entry> maps) {
                handleExportMaps(maps);
            }

            @Override
            public void dropMapOnMap(List<MapLibraryService.Entry> dragged, MapLibraryService.Entry target) {
                multiLevel.handleDropMapOnMap(dragged, target);
            }

            @Override
            public void dissolveMultiLevel(Path manifestFile) {
                multiLevel.handleDissolveMultiLevel(manifestFile);
            }

            @Override
            public void runLibraryOperation(String busyMessage, Path affectedPath, MapBrowser.LibraryOperation operation,
                                            Consumer<MapLibraryService.Result> onDone) {
                mapSession.runLibraryOperation(busyMessage, affectedPath, operation, onDone);
            }
        };
    }

    private void rotateMapInPlace(boolean clockwise) {
        if (clockwise) {
            editorHistory.execute("Rotate map right",
                    () -> rotationService.rotateClockwise(state.getProject()),
                    () -> rotationService.rotateCounterClockwise(state.getProject()));
            status("Rotated map 90° clockwise.");
        } else {
            editorHistory.execute("Rotate map left",
                    () -> rotationService.rotateCounterClockwise(state.getProject()),
                    () -> rotationService.rotateClockwise(state.getProject()));
            status("Rotated map 90° counter-clockwise.");
        }
    }

    private record TagDialogData(List<String> tags, List<String> known) {
    }

    private void handleManageTags(List<MapLibraryService.Entry> maps) {
        MapTagService tags = new MapTagService(mapLibrary, projectService);
        runInBackground("Loading tags...", "Could not read map tags: ", () ->
                new TagDialogData(maps.size() == 1 ? tags.readTags(maps.getFirst().mapFile()) : List.of(),
                        tags.knownTags()), data -> {
            Optional<MapTagsDialog.Result> edited = MapTagsDialog.show(primaryStage, maps.getFirst().name(),
                    maps.size(), maps.getFirst().isMultiLevel(), data.tags(), data.known());
            if (edited.isEmpty() || (edited.get().additions().isEmpty() && edited.get().removals().isEmpty())) {
                return;
            }
            MapTagsDialog.Result changes = edited.get();
            Path openFile = state.getProjectFile();
            DmProject openProject = state.getProject();
            Path affected = openFile == null ? null : maps.stream()
                    .filter(map -> openFile.toAbsolutePath().normalize().startsWith(map.path().toAbsolutePath().normalize()))
                    .map(MapLibraryService.Entry::path).findFirst().orElse(null);
            List<String> liveTags = new ArrayList<>();
            mapSession.runLibraryOperation("Updating tags...", affected, () -> {
                tags.updateTags(maps.stream().map(MapLibraryService.Entry::mapFile).toList(),
                        changes.additions(), changes.removals());
                if (affected != null) {
                    liveTags.addAll(tags.readTags(openFile));
                }
                return new MapLibraryService.Result(Map.of(), null);
            }, result -> {
                if (affected != null && state.getProject() == openProject) {
                    boolean clean = !mapSession.hasUnsavedChanges();
                    state.getProject().getMap().setTags(new ArrayList<>(liveTags));
                    if (clean) {
                        mapSession.savedFingerprint = mapSession.fingerprintOrNull(state.getProject());
                    }
                }
                mapBrowser.refresh();
                status("Updated tags for " + (maps.size() == 1 ? maps.getFirst().name() : maps.size() + " maps") + ".");
            });
        });
    }

    private void openHandoutWindow(Stage owner) {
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
                        files.stream().map(java.io.File::toPath).toList()));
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
        renderer.beginWeatherFrame();
        if (groupSelection.nudgeStartPositions != null && !groupSelection.nudgeStartPositions.keySet().equals(groupSelection.selectedMovementKeys())) {
            groupSelection.finishNudge();
        }
        double playerZoomStep = state.getProject().getViews().getPlayerZoomStep();
        renderer.setViewportZoom(formatPlayerZoom(playerZoomStep), Math.abs(playerZoomStep) > 1e-9);
        renderer.renderBase(dmBaseCanvas.getGraphicsContext2D(), dmBaseState, state.getProject(), state.getProjectFile(),
                dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getViews().getDmCamera());
        renderer.renderFloorEffectsLayer(dmFloorEffectsCanvas.getGraphicsContext2D(), state.getProject(), dmCanvas.getWidth(),
                dmCanvas.getHeight(), state.getProject().getViews().getDmCamera(), false);
        renderer.renderTokenLayer(dmTokenCanvas.getGraphicsContext2D(), dmTokenState, state.getProject(),
                dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getViews().getDmCamera(), false);
        long section = FrameProfiler.start();
        renderer.renderBrightCore(dmBrightCoreCanvas.getGraphicsContext2D(), state.getProject(), dmCanvas.getWidth(),
                dmCanvas.getHeight(), state.getProject().getViews().getDmCamera(), false);
        FrameProfiler.lap("dm bright-core", section);
        section = FrameProfiler.start();
        renderer.renderAmbientLight(dmAmbientCanvas.getGraphicsContext2D(), state.getProject(), dmCanvas.getWidth(),
                dmCanvas.getHeight(), state.getProject().getViews().getDmCamera(), false);
        FrameProfiler.lap("dm ambient/light-map", section);
        GraphicsContext gc = dmCanvas.getGraphicsContext2D();
        renderer.renderEffectsLayer(gc, state.getProject(), dmCanvas.getWidth(), dmCanvas.getHeight(),
                state.getProject().getViews().getDmCamera(), false);
        section = FrameProfiler.start();
        renderer.renderWeatherLayer(dmWeatherCanvas, dmLightningCanvas, state.getProject(),
                dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getViews().getDmCamera(), false);
        FrameProfiler.lap("dm weather", section);
        renderer.renderForegroundLayer(dmForegroundCanvas.getGraphicsContext2D(), state.getProject(),
                dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getViews().getDmCamera(), false);
        section = FrameProfiler.start();
        renderer.renderFogMaskLayer(
                dmFogMaskCanvas.getGraphicsContext2D(),
                state.getProject(),
                dmFogMaskCanvas.getWidth(),
                dmFogMaskCanvas.getHeight(),
                state.getProject().getViews().getDmCamera(),
                false
        );
        FrameProfiler.lap("dm fog", section);
        long toolsStart = FrameProfiler.start();
        overlayEditing.updateEffectStyleControls();
        updateSelectionControls();
        renderDmPointerOverlay();
        textEditing.updateTextEditorPlacement();
        FrameProfiler.lap("dm tools/ui", toolsStart);
    }

    private void renderDmPointerOverlay() {
        dmHoverPending = false;
        playerWindow.pruneLaserTrail();
        long now = System.currentTimeMillis();
        state.getProject().getActivePings().removeIf(p -> now - p.getCreatedAtMillis() > p.getDurationMillis());
        String hoveredPortal = wallEditing.hoveredInteractableId();
        CanvasMapRenderer.WorldRect viewport = playerViewport.getPlayerViewportRect();
        var camera = state.getProject().getViews().getDmCamera();
        // Store hashes, not mutable model objects, so in-place edits invalidate retained decorations.
        List<?> key = java.util.Arrays.asList(dmFogCanvas, state.getProject(), dmFogCanvas.getWidth(), dmFogCanvas.getHeight(),
                camera.getX(), camera.getY(), camera.getZoom(), state.getProject().getMap().getGrid().getPixelsPerCell(),
                state.getProject().getLighting().getLights().hashCode(), state.getProject().getInteractables().hashCode(),
                renderer.isWallLayerVisible(), hoveredPortal, viewport, state.getProject().getViews().getPlayerZoomStep(),
                state.getSelectedLight() == null ? null : state.getSelectedLight().getId(),
                java.util.Objects.hashCode(state.getSelectedLayer()), isImageLayerLocked(),
                java.util.Objects.hashCode(overlayEditing.findOverlay(state.getSelectedOverlayId())),
                java.util.Objects.hashCode(textEditing.findTextBox(state.getSelectedTextId())), textEditing.editingTextId, state.getProject().isTextLayerVisible(),
                java.util.Objects.hashCode(tokenEditing.findToken(state.getSelectedTokenId())), List.copyOf(state.getGroupKeys()),
                state.getGroupKeys().isEmpty() ? 0 : java.util.Objects.hash(state.getProject().getImageLayers(), state.getProject().getTextBoxes(),
                        state.getProject().getOverlays(), state.getProject().getTokens()),
                Tuning.DOOR_OPEN_COLOR.get(), Tuning.DOOR_CLOSED_COLOR.get(),
                Tuning.WINDOW_OPEN_COLOR.get(), Tuning.WINDOW_CLOSED_COLOR.get());
        var onlineMeasurements = onlineController == null || onlineController.server() == null
                || !onlineController.server().isPublished(onlineController.mapKey())
                ? java.util.List.<dmmt.online.OnlineMeasurement>of() : onlineController.server().measurements();
        if (state.getSelectedMeasurementId() != null && onlineMeasurements.stream().noneMatch(m -> m.id().equals(state.getSelectedMeasurementId()))) {
            state.setSelectedMeasurementId(null);
        }
        if (canvas.measureDraft != null) {
            var draftId = canvas.measureDraft.id();
            var withDraft = new java.util.ArrayList<>(onlineMeasurements.stream().filter(m -> !m.id().equals(draftId)).toList());
            withDraft.add(canvas.measureDraft);
            onlineMeasurements = withDraft;
        }
        key = java.util.Arrays.asList(key, onlineMeasurements, state.getSelectedMeasurementId());
        boolean dynamic = state.getActiveTool() != EditorTool.SELECT || tokenEditing.resizingToken || tokenEditing.rotatingToken || overlayEditing.draftOverlay != null || wallEditing.draftWall != null
                || textEditing.draftText != null || fogEditing.fogDragging || groupSelection.marqueeActive || !playerWindow.laserTrail.isEmpty() || !playerWindow.remoteLaserTrail.isEmpty()
                || !state.getProject().getActivePings().isEmpty() || editorHistory.feedback().active(System.nanoTime());
        if (!dynamic && key.equals(dmOverlayKey)) {
            return;
        }
        dmOverlayKey = dynamic ? null : key;
        dmOverlayRedraws++;
        GraphicsContext fogGc = dmFogCanvas.getGraphicsContext2D();
        renderer.renderFogOverlayLayer(
                fogGc, state.getProject(), dmFogCanvas.getWidth(), dmFogCanvas.getHeight(),
                state.getProject().getViews().getDmCamera(), false,
                viewport,
                state.getSelectedLight() == null ? null : state.getSelectedLight().getId(),
                hoveredPortal
        );
        playerWindow.drawLaser(fogGc, dmFogCanvas, state.getProject().getViews().getDmCamera(), Tuning.LASER_DM_DOT.get());
        drawSelectionHandle(fogGc);
        overlayEditing.drawOverlaySelection(fogGc);
        textEditing.drawTextSelection(fogGc);
        tokenEditing.drawTokenSelection(fogGc);
        groupSelection.drawGroupSelection(fogGc);
        canvas.drawToolPreview(fogGc);
        dmmt.ui.OnlineMeasurementOverlay.draw(fogGc, onlineMeasurements, camera,
                dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getMap().getGrid().getPixelsPerCell(), state.getSelectedMeasurementId());
        editorHistory.feedback().draw(fogGc, dmCanvas.getWidth(), dmCanvas.getHeight(),
                state.getProject().getViews().getDmCamera(), System.nanoTime());
    }

    private void drawSelectionHandle(GraphicsContext gc) {
        if (state.getSelectedLayer() == null || isImageLayerLocked()) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double x = renderer.worldToScreenX(state.getSelectedLayer().getX(), dmCanvas.getWidth(), camera);
        double y = renderer.worldToScreenY(state.getSelectedLayer().getY(), dmCanvas.getHeight(), camera);
        double w = state.getSelectedLayer().getWidth() * camera.getZoom();
        double h = state.getSelectedLayer().getHeight() * camera.getZoom();
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(2);
        gc.strokeRect(x, y, w, h);
        gc.setFill(Color.YELLOW);
        gc.fillRect(x + w - 6, y + h - 6, 12, 12);
    }

    // ---- New / import / open / save ----

    /** True when the map has flickering lights or moving effect textures and animations are enabled. */
    private static boolean hasAnimation(DmProject candidate) {
        boolean animated = CanvasMapRenderer.effectAnimationsOn();
        boolean flicker = CanvasMapRenderer.flickerOn(candidate);
        if (animated && candidate.getWeather() != null && WeatherType.from(candidate.getWeather().getType()) != WeatherType.NONE) {
            return true;
        }
        return candidate.getOverlays().stream().anyMatch(o -> animated && OverlayTextures.isMoving(o.getTexture())
                || flicker && o.isEmitsLight() && OverlayTextures.lightFlicker(o.getTexture()) > 0)
                || flicker && candidate.effectiveLights().stream().anyMatch(l -> l.isEnabled()
                && l.getFlicker() != null && l.getFlicker().isEnabled() && l.getFlicker().getStrength() > 0);
    }

    private void handleExportMaps(List<MapLibraryService.Entry> maps) {
        if (remoteWorkspace.remoteWorkspaceReplica != null) {
            mapBrowser.remoteExportMaps();
            return;
        }
        if (maps.isEmpty()) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(maps.size() == 1 ? "Export map" : "Export " + maps.size() + " maps");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("DMMT map pack", "*" + MapExportService.EXTENSION));
        chooser.setInitialFileName((maps.size() == 1 ? maps.getFirst().name() : "Maps") + MapExportService.EXTENSION);
        applyInitialImportDirectory(chooser);
        File chosen = chooser.showSaveDialog(primaryStage);
        if (chosen == null) {
            return;
        }
        Path target = chosen.toPath();
        if (!MapExportService.isPackFile(target)) {
            target = target.resolveSibling(target.getFileName() + MapExportService.EXTENSION);
        }
        rememberImportDirectory(target.getParent());
        Path exportTarget = target;
        Path openFile = state.getProjectFile();
        Path affected = openFile == null ? null : maps.stream()
                .filter(map -> openFile.toAbsolutePath().normalize().startsWith(map.path().toAbsolutePath().normalize()))
                .map(MapLibraryService.Entry::path).findFirst().orElse(null);
        MapExportService exporter = new MapExportService(mapLibrary);
        mapSession.runLibraryOperation("Exporting maps...", affected, () -> {
            exporter.export(maps, exportTarget);
            return new MapLibraryService.Result(Map.of(), null);
        }, result -> status("Exported " + (maps.size() == 1 ? maps.getFirst().name() : maps.size() + " maps")
                + " to " + exportTarget.getFileName() + "."));
    }

    private void handleImportDd2vtt(Path suggestedFolder) {
        if (remoteWorkspace.remoteWorkspaceReplica != null) {
            mapBrowser.remoteImportMaps();
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Select maps to import");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Maps (Universal VTT, exported)",
                "*.dd2vtt", "*.uvtt", "*" + MapExportService.EXTENSION));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Universal VTT", "*.dd2vtt", "*.uvtt"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Exported maps", "*" + MapExportService.EXTENSION));
        applyInitialImportDirectory(chooser);
        List<File> selected = chooser.showOpenMultipleDialog(primaryStage);
        if (selected == null || selected.isEmpty()) {
            return;
        }
        rememberImportDirectory(selected.get(0).toPath().getParent());
        List<Path> sources = filterOutDuplicates(primaryStage, selected.stream().map(File::toPath).toList());
        if (sources == null) {
            return;
        }
        if (sources.isEmpty()) {
            status("Nothing to import: every selected file is already in the library.");
            return;
        }
        if (sources.size() > 1 || MapExportService.isPackFile(sources.get(0))) {
            importBatch(sources, suggestedFolder);
            return;
        }
        Path sourcePath = sources.get(0);
        String sourceName = sourcePath.getFileName().toString();

        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(primaryStage, mapLibrary,
                "Import map", MaterialDesignF.FILE_IMPORT_OUTLINE, "Import",
                MapLibraryService.stripExtension(sourceName), suggestedFolder);
        if (selection.isEmpty()) {
            return;
        }
        MapLocationDialog.Selection target = selection.get();
        mapSession.leaveCurrentMap(() -> {
            if (state.isIoBusy()) {
                status("Still working on the previous file operation.");
                return;
            }
            ImagePyramidStore.Viewport dm = MapSessionController.imageViewport(dmBaseCanvas);
            ImagePyramidStore.Viewport player = MapSessionController.imageViewport(playerWindow.playerBaseCanvas);
            mapSession.setMapLoading(true, "Importing " + sourceName + "...");
            runInBackground("Importing " + sourceName + "...", "Import failed: ", () -> {
                Path targetPath = mapLibrary.newMapFile(target.folder(), target.name());
                Path projectDir = targetPath.getParent();
                Files.createDirectories(projectDir);
                try {
                    DmProject imported = dd2vttImportService.importToProject(sourcePath, projectDir);
                    new MapTagService(mapLibrary, projectService).applyKnownTags(imported, sourcePath);
                    projectService.save(targetPath, imported);
                    return mapSession.prepareLoadedProject(imported, targetPath, null, dm, player);
                } catch (IOException | RuntimeException ex) {
                    try {
                        MapLibraryService.deleteRecursive(projectDir);
                    } catch (IOException ignored) {
                    }
                    throw ex;
                }
            }, loaded -> {
                try {
                    ImagePyramidStore.shared().adopt(loaded.images());
                    switchProject(loaded.project(), loaded.file());
                    mapBrowser.refresh();
                    mapBrowser.select(loaded.file());
                    status("Imported " + sourceName + " as " + MapBrowser.displayName(loaded.file()) + ".");
                } finally {
                    mapSession.setMapLoading(false, null);
                }
            }, ex -> mapSession.setMapLoading(false, null));
        });
    }

    /**
     * Compares {@code sources} against the library's original file names (see {@link DuplicateCheckService}) and,
     * if any match, applies {@code import.duplicateBehavior}: {@code always}/{@code never} silently keep/drop every
     * duplicate, {@code ask} (default) shows {@link DuplicateMapsDialog} to decide which of them to still import.
     * Returns the filtered list (non-duplicates are always kept), or {@code null} if the user cancelled the whole
     * import.
     */
    List<Path> filterOutDuplicates(javafx.stage.Window owner, List<Path> sources) {
        if (duplicateCheckService == null || sources.isEmpty()) {
            return sources;
        }
        List<Path> duplicates;
        try {
            duplicates = duplicateCheckService.findDuplicates(sources);
        } catch (IOException ex) {
            return sources;
        }
        if (duplicates.isEmpty()) {
            return sources;
        }
        String behavior = Tuning.IMPORT_DUPLICATE_BEHAVIOR.get();
        if ("always".equalsIgnoreCase(behavior)) {
            return sources;
        }
        if ("never".equalsIgnoreCase(behavior)) {
            Set<Path> duplicateSet = new HashSet<>(duplicates);
            return sources.stream().filter(source -> !duplicateSet.contains(source)).toList();
        }
        Optional<DuplicateMapsDialog.Result> decision = DuplicateMapsDialog.show(owner, duplicates);
        if (decision.isEmpty()) {
            return null;
        }
        Set<Path> accepted = decision.get().accepted();
        List<Path> filtered = new ArrayList<>();
        for (Path source : sources) {
            if (!duplicates.contains(source) || accepted.contains(source)) {
                filtered.add(source);
            }
        }
        return filtered;
    }

    private void handleImportDd2vttFolder(Path suggestedFolder) {
        if (remoteWorkspace.remoteWorkspaceReplica != null) {
            mapBrowser.remoteImportFolder();
            return;
        }
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Select a folder with maps to import");
        applyInitialImportDirectory(chooser);
        File folder = chooser.showDialog(primaryStage);
        if (folder == null) {
            return;
        }
        rememberImportDirectory(folder.toPath());
        List<Path> maps;
        try {
            maps = BatchImportService.findMaps(folder.toPath());
        } catch (IOException ex) {
            statusFailure("Could not read the folder: " + ex.getMessage(), ex);
            return;
        }
        if (maps.isEmpty()) {
            Dialogs.error(primaryStage, "No maps found", "The folder \"" + folder.getName()
                    + "\" (including its sub-folders) contains no .dd2vtt, .uvtt or .dmmpack files.");
            return;
        }
        List<Path> filtered = filterOutDuplicates(primaryStage, maps);
        if (filtered == null) {
            return;
        }
        if (filtered.isEmpty()) {
            status("Nothing to import: every map found is already in the library.");
            return;
        }
        importBatch(filtered, suggestedFolder, folder.toPath());
    }

    private void importBatch(List<Path> sources, Path suggestedFolder) {
        importBatch(sources, suggestedFolder, null);
    }

    /**
     * {@code sourceRoot} is the chosen folder for a folder import (its sub-folder structure is re-created in the
     * library, empty sub-folders are skipped), or {@code null} for a flat multi-file selection.
     */
    private void importBatch(List<Path> sources, Path suggestedFolder, Path sourceRoot) {
        Optional<Path> target = MapLocationDialog.showFolder(primaryStage, mapLibrary,
                "Import " + sources.size() + " maps", MaterialDesignF.FILE_IMPORT_OUTLINE, "Import", suggestedFolder);
        if (target.isEmpty()) {
            return;
        }
        BatchImportService batch = new BatchImportService(mapLibrary, projectService, dd2vttImportService);
        runInBackground("Importing " + sources.size() + " maps...", "Import failed: ", () -> batch.importAll(
                sources, target.get(), sourceRoot,
                (index, total, name) -> Platform.runLater(() -> status("Importing " + index + "/" + total + ": " + name + "..."))),
                result -> {
                    mapBrowser.refresh();
                    if (!result.imported().isEmpty()) {
                        mapBrowser.select(result.imported().get(0));
                    }
                    int multiLevel = (int) result.imported().stream().filter(MultiLevelService::isMultiLevelFile).count();
                    int failed = result.failures().size();
                    int importedFiles = result.imported().size();
                    status("Imported " + importedFiles + (failed == 0 ? " maps" : " of " + result.total() + " files")
                            + (multiLevel == 0 ? "." : " (" + multiLevel + (multiLevel == 1 ? " multilevel map" : " multilevel maps")
                            + " from files numbered like levels)."));
                    if (!result.failures().isEmpty()) {
                        StringBuilder text = new StringBuilder();
                        for (BatchImportService.Failure failure : result.failures()) {
                            text.append(failure.source().getFileName()).append(": ").append(failure.reason()).append('\n');
                        }
                        Dialogs.error(primaryStage, result.failures().size() + " maps could not be imported",
                                text.toString().trim());
                    }
                });
    }

    interface IoWork<T> {
        T run() throws IOException;
    }

    <T> void runInBackground(String busyMessage, String failurePrefix, IoWork<T> work, Consumer<T> onSuccess) {
        runInBackground(busyMessage, failurePrefix, work, onSuccess, null);
    }

    /** Runs blocking file work off the FX thread; result handling happens back on the FX thread. */
    <T> void runInBackground(String busyMessage, String failurePrefix, IoWork<T> work, Consumer<T> onSuccess,
                                     Consumer<Exception> onFailure) {
        if (remoteWorkspace.remoteWorkspaceReplica != null) {
            status("Local workspace file operations are unavailable while controlling host A.");
            return;
        }
        if (state.isIoBusy()) {
            status("Still working on the previous file operation.");
            return;
        }
        state.setIoBusy(true);
        onlineMaps.updateOnlineMapControls();
        status(busyMessage);
        Thread thread = new Thread(() -> {
            try {
                T result = work.run();
                Platform.runLater(() -> {
                    state.setIoBusy(false);
                    onlineMaps.updateOnlineMapControls();
                    onSuccess.accept(result);
                });
            } catch (IOException | RuntimeException ex) {
                Platform.runLater(() -> {
                    state.setIoBusy(false);
                    onlineMaps.updateOnlineMapControls();
                    statusFailure(failurePrefix + ex.getMessage(), ex);
                    if (onFailure != null) {
                        onFailure.accept(ex);
                    }
                });
            } catch (OutOfMemoryError ex) {
                IOException failure = new IOException("Not enough memory to prepare the map.", ex);
                Platform.runLater(() -> {
                    state.setIoBusy(false);
                    onlineMaps.updateOnlineMapControls();
                    statusFailure(failurePrefix + failure.getMessage(), failure);
                    if (onFailure != null) {
                        onFailure.accept(failure);
                    }
                });
            }
        }, "dmmt-io");
        thread.setDaemon(true);
        thread.start();
    }

    private void deleteSelectedLayer() {
        DmProject.ImageLayer layer = findLayerById(state.getSelectedLayer() == null ? null : state.getSelectedLayer().getId());
        if (layer == null) {
            state.setSelectedLayer(null);
            return;
        }
        DmProject.ImageLayer backup = cloneLayer(layer);
        editorHistory.execute(
                "Delete image layer",
                () -> {
                    state.getProject().getImageLayers().removeIf(l -> l.getId().equals(backup.getId()));
                    if (state.getSelectedLayer() != null && backup.getId().equals(state.getSelectedLayer().getId())) {
                        state.setSelectedLayer(null);
                    }
                },
                () -> {
                    if (findLayerById(backup.getId()) == null) {
                        state.getProject().getImageLayers().add(cloneLayer(backup));
                    }
                    state.setSelectedLayer(findLayerById(backup.getId()));
                }
        );
        status("Deleted image layer.");
    }

    // ---- Tools & fog editing ----

    boolean isImageLayerLocked() {
        return state.getProject() != null && state.getProject().getMap().imageLayersLockedOrDefault();
    }

    void setImageLayerLocked(boolean locked) {
        groupSelection.finishNudge();
        state.getProject().getMap().setImageLayersLocked(locked);
        if (locked) {
            state.setSelectedLayer(null);
            canvas.draggingLayer = false;
            canvas.resizingLayer = false;
        }
        updateImageLockToggle();
        canvas.updateCanvasCursor();
        status(locked ? "Image layer locked — map images can't be moved." : "Image layer unlocked — map images can be moved and resized with Select.");
    }

    private HBox createImageUnlockBanner() {
        Label label = new Label("Image layer is unlocked — map images can be moved and resized.");
        label.getStyleClass().add("image-unlock-banner-label");
        Button lockButton = new Button("Lock", Icons.icon(MaterialDesignL.LOCK_OUTLINE));
        lockButton.setOnAction(e -> {
            if (state.getProject() != null) {
                setImageLayerLocked(true);
            }
        });
        HBox banner = new HBox(new FontIcon(MaterialDesignL.LOCK_OPEN_VARIANT_OUTLINE), label, lockButton);
        banner.getStyleClass().add("image-unlock-banner");
        banner.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        banner.setVisible(false);
        return banner;
    }

    private void updateImageLockToggle() {
        if (imageUnlockBanner != null) {
            imageUnlockBanner.setVisible(state.getProject() != null && !isImageLayerLocked());
        }
        if (imageLockToggle == null) {
            return;
        }
        boolean locked = isImageLayerLocked();
        if (imageLockToggle.isSelected() != locked) {
            imageLockToggle.setSelected(locked);
        }
        imageLockToggle.setGraphic(Icons.icon(locked ? MaterialDesignL.LOCK_OUTLINE : MaterialDesignL.LOCK_OPEN_VARIANT_OUTLINE));
    }

    private void setTimeOfDay(String presetName) {
        state.getProject().getLighting().setTimeOfDayPreset(presetName);
        syncControlsFromProject();
    }

    // ---- Project switching & control sync ----

    void switchProject(DmProject next, Path file) {
        switchProject(next, file, null);
    }

    void switchProject(DmProject next, Path file, MapSessionController.LevelContext level) {
        if (canvas.measureDraft != null) canvas.cancelMeasureDraft();
        canvas.measurementDrag = null;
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
            dmmt.online.ActorTokenArtwork.synchronize(state.getProject(), onlinePanel.selectedCampaign(), onlineController.store());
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
        syncControlsFromProject();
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

    void syncControlsFromProject() {
        syncingControls = true;
        try {
            if (fogToggleButton != null) {
                fogToggleButton.setSelected(state.getProject().getFog().isEnabled());
            }
            TimeOfDayPreset preset = TimeOfDayPreset.from(state.getProject().getLighting().getTimeOfDayPreset());
            timeButtons.forEach((key, button) -> button.setSelected(key == preset));
            if (ambientBrightnessSlider != null) {
                double brightness = state.getProject().getLighting().ambientBrightnessFor(preset.name());
                ambientBrightnessCommitted = brightness;
                ambientBrightnessSlider.setValue(brightness);
                ambientBrightnessValue.setText(formatAmbientBrightness(brightness));
                // Day has no ambient darkness, so there is nothing to adjust.
                ambientBrightnessSlider.setDisable(preset.darkness() <= 0);
            }
            if (playerZoomSlider != null) {
                playerZoomSlider.setValue(state.getProject().getViews().getPlayerZoomStep());
            }
            if (freezePlayerButton != null) {
                freezePlayerButton.setSelected(remoteWorkspace.remoteWorkspaceReplica == null
                        ? playerWindow.frozenPlayerProject != null : state.getProject().getViews().isPlayerFrozen());
            }
            updateImageLockToggle();
            if (weatherBox != null) {
                DmProject.WeatherState weather = currentWeather();
                weatherBox.setValue(WeatherType.from(weather.getType()));
                weatherIntensityCommitted = weather.getIntensity();
                weatherIntensitySlider.setValue(weather.getIntensity());
                weatherIntensityValue.setText(Math.round(weather.getIntensity() * 100) + "%");
                weatherIntensitySlider.setDisable(WeatherType.from(weather.getType()) == WeatherType.NONE);
                lightningIntervalCommitted = weather.getLightningIntervalSeconds();
                lightningIntervalSlider.setValue(weather.getLightningIntervalSeconds());
                lightningIntervalValue.setText(String.format(java.util.Locale.ROOT, "%.1f s", weather.getLightningIntervalSeconds()));
                lightningIntervalSlider.setDisable(WeatherType.from(weather.getType()) != WeatherType.THUNDERSTORM);
                syncWeatherIndoorsToggle();
            }
            if (lightTintSlider != null) {
                double tint = CanvasMapRenderer.clampLightTint(state.getProject().getLighting().getLightTint());
                lightTintCommitted = tint;
                lightTintSlider.setValue(tint);
                lightTintValue.setText(Math.round(tint * 100) + "%");
            }
            if (brightCoreSlider != null) {
                double core = CanvasMapRenderer.clampBrightCore(state.getProject().getLighting().getBrightCore());
                brightCoreCommitted = core;
                brightCoreSlider.setValue(core);
                brightCoreValue.setText(Math.round(core * 100) + "%");
            }
            if (textLayerToggle != null) {
                textLayerToggle.setSelected(state.getProject().isTextLayerVisible());
            }
        } finally {
            syncingControls = false;
        }
    }

    // ---- Wall editing ----

    double snapLayer(double value) {
        if (!snapLayersToGrid) {
            return value;
        }
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() / 2.0;
        return Math.round(value / step) * step;
    }

    // ---- Player scale (1 inch per tile) ----

    private static int clampFps(int fps) {
        return Math.max(1, Math.min(Tuning.MAX_FPS.get(), fps));
    }

    private static int textMinFont() {
        return Math.min(Tuning.TEXT_MIN_FONT.get(), Tuning.TEXT_MAX_FONT.get());
    }

    private static int textMaxFont() {
        return Math.max(Tuning.TEXT_MIN_FONT.get(), Tuning.TEXT_MAX_FONT.get());
    }

    static int clampFontSize(int size) {
        return Math.max(textMinFont(), Math.min(textMaxFont(), size));
    }

    private VBox frameRateGrid() {
        HBox targetRow = calibrationRow("Target FPS", fpsSpinner(PREF_FPS_TARGET, targetFps, Math.min(10, Tuning.MAX_FPS.get()), Tuning.MAX_FPS.get(),
                "Frame rate while you interact with the map (mouse, keyboard, laser). Applies to DM and player view.",
                value -> targetFps = value));
        HBox animationRow = calibrationRow("Animation FPS", fpsSpinner(PREF_FPS_ANIMATION, animationFps, 1, Tuning.MAX_FPS.get(),
                "Frame rate of effect textures and light flicker. Flicker never updates faster than this, even while you interact (never above the target FPS).",
                value -> {
                    animationFps = value;
                    CanvasMapRenderer.setAnimationFps(value);
                }));
        HBox idleRow = calibrationRow("Idle FPS", fpsSpinner(PREF_FPS_IDLE, idleFps, 1, Math.min(60, Tuning.MAX_FPS.get()),
                "Frame rate when nothing moves and there was no input for a moment. Lower saves CPU.",
                value -> idleFps = value));
        VBox grid = new VBox(4, targetRow, animationRow, idleRow);
        dmControlVisibility.registerRow("performance", targetRow, "target", "target");
        dmControlVisibility.registerRow("performance", animationRow, "animation", "animation");
        dmControlVisibility.registerRow("performance", idleRow, "idle", "idle");
        dmControlVisibility.registerContainer(grid);
        return grid;
    }

    private Spinner<Integer> fpsSpinner(String key, int initial, int min, int max, String tooltip,
                                        java.util.function.IntConsumer apply) {
        Spinner<Integer> spinner = new Spinner<>();
        spinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(min, max,
                Math.max(min, Math.min(max, initial)), 5));
        spinner.setEditable(true);
        spinner.setPrefWidth(84);
        Icons.tooltip(spinner, tooltip);
        spinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    int typed = (int) Math.round(Double.parseDouble(spinner.getEditor().getText().replace(',', '.')));
                    spinner.getValueFactory().setValue(Math.max(min, Math.min(max, typed)));
                } catch (NumberFormatException ex) {
                    spinner.getEditor().setText(String.valueOf(spinner.getValue()));
                }
            }
        });
        spinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (newValue != null) {
                apply.accept(newValue);
                preferences.putInt(key, newValue);
            }
        });
        return spinner;
    }

    private Spinner<Double> createDoubleSpinner(double min, double max, double initial, double step, double width) {
        Spinner<Double> spinner = new Spinner<>();
        spinner.setValueFactory(new SpinnerValueFactory.DoubleSpinnerValueFactory(min, max, Math.max(min, Math.min(max, initial)), step));
        spinner.setEditable(true);
        spinner.setPrefWidth(width);
        // Commit typed text when focus leaves the editor.
        spinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    double typed = Double.parseDouble(spinner.getEditor().getText().replace(',', '.'));
                    spinner.getValueFactory().setValue(Math.max(min, Math.min(max, typed)));
                } catch (NumberFormatException ex) {
                    spinner.getEditor().setText(String.valueOf(spinner.getValue()));
                }
            }
        });
        return spinner;
    }

    // ---- Map switching ----

    // ---- Multilevel maps ----

    // ---- Effects (AOE overlays) ----

    /** The texture, border and light controls do not apply to pen lines; light also needs a light-emitting texture. */
    /** Enables buttons that act on a selection only while such an element is selected. */
    void updateSelectionControls() {
        if (removeLightButton == null || textPlayerToggle == null) {
            return;
        }
        boolean lightsSelected = !lightEditing.selectedLightIds().isEmpty();
        removeLightButton.setDisable(!lightsSelected);
        lightRevealButtons.forEach(button -> button.setDisable(!lightsSelected));
        deleteEffectButton.setDisable(overlayEditing.findOverlay(state.getSelectedOverlayId()) == null);
        DmProject.TextBox text = textEditing.findTextBox(state.getSelectedTextId());
        deleteTextButton.setDisable(text == null);
        textAutoSizeToggle.setDisable(text == null);
        boolean roomLabel = text != null && text.isRoomLabel();
        textPlayerToggle.setDisable(text == null || roomLabel);
        boolean showPlayerControl = !roomLabel && !preferences.hiddenControls().contains("text.players");
        textPlayerToggle.setVisible(showPlayerControl);
        textPlayerToggle.setManaged(showPlayerControl);
        if (text == null && (textPlayerToggle.isSelected() || textAutoSizeToggle.isSelected())) {
            syncingControls = true;
            try {
                textPlayerToggle.setSelected(false);
                textAutoSizeToggle.setSelected(false);
            } finally {
                syncingControls = false;
            }
        }
    }

    // ---- Text boxes ----

    // Text style controls

    // ---- Multi-selection (rectangle / Ctrl+click) ----

    // ---- Light context menu ----

    boolean contains(DmProject.ImageLayer layer, double x, double y) {
        return x >= layer.getX() && x <= layer.getX() + layer.getWidth()
                && y >= layer.getY() && y <= layer.getY() + layer.getHeight();
    }

    double pointToSegmentDistance(double px, double py, double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        if (dx == 0 && dy == 0) {
            return distance(px, py, x1, y1);
        }
        double t = ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy);
        t = clamp(t, 0, 1);
        double sx = x1 + t * dx;
        double sy = y1 + t * dy;
        return distance(px, py, sx, sy);
    }

    double distance(double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        return Math.sqrt(dx * dx + dy * dy);
    }

    boolean isImageFile(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp");
    }

    /** Map library folder: setting library.folder, default 'dmmap-projects' beside the audio library. */
    private Path resolveProjectsRoot() {
        return AppSettings.resolveConfiguredFolder(AppSettings.resolveFile(), Tuning.LIBRARY_FOLDER.get(),
                "dmmap-projects");
    }

    void applyInitialImportDirectory(FileChooser chooser) {
        lastImportDirectory().ifPresent(chooser::setInitialDirectory);
    }

    void applyInitialImportDirectory(DirectoryChooser chooser) {
        lastImportDirectory().ifPresent(chooser::setInitialDirectory);
    }

    private Optional<File> lastImportDirectory() {
        String lastImportDirectory = preferences.get(PREF_LAST_IMPORT_DIRECTORY, null);
        if (lastImportDirectory == null || lastImportDirectory.isBlank()) {
            return Optional.empty();
        }
        File dir = Path.of(lastImportDirectory).toFile();
        return dir.exists() && dir.isDirectory() ? Optional.of(dir) : Optional.empty();
    }

    void rememberImportDirectory(Path directory) {
        if (directory == null) {
            return;
        }
        preferences.put(PREF_LAST_IMPORT_DIRECTORY, directory.toAbsolutePath().normalize().toString());
    }

    double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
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
        audioControls.setApiControlsChangedHandler(this::registerAudioApiControls);
        registerAudioApiControls();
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
            registerAudioApiControls();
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

    DmProject.ImageLayer findLayerById(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getImageLayers().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    void applyLayerBounds(String layerId, double x, double y, double width, double height) {
        DmProject.ImageLayer layer = findLayerById(layerId);
        if (layer == null) {
            return;
        }
        layer.setX(x);
        layer.setY(y);
        layer.setWidth(width);
        layer.setHeight(height);
        state.setSelectedLayer(layer);
    }

    DmProject.ImageLayer cloneLayer(DmProject.ImageLayer source) {
        return DmProject.ImageLayer.builder()
                .id(source.getId())
                .path(source.getPath())
                .x(source.getX())
                .y(source.getY())
                .width(source.getWidth())
                .height(source.getHeight())
                .rotationDeg(source.getRotationDeg())
                .zIndex(source.getZIndex())
                .visible(source.isVisible())
                .build();
    }

    boolean same(double a, double b) {
        return Math.abs(a - b) < 0.00001;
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
}
