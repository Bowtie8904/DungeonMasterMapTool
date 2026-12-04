package dmmt;

import dmmt.api.DmControlApi;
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
    private static final Log LOG = Log.of(DungeonMasterMapToolApplication.class);
    private static final String PREF_LAST_IMPORT_DIRECTORY = "import.lastDirectory";
    private static final String PREF_PLAYER_SCREEN_INDEX = "player.screenIndex";
    private static final String PREF_SCREEN_DIAGONAL_PREFIX = "player.screenDiagonalInches.";
    private static final String PREF_TILE_INCHES = "player.tileInches";
    private static final String PREF_PLAYER_SHOW_GRID = "player.showGrid";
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
    private static final String PREF_ONLINE_LAST_CAMPAIGN = "online.lastCampaign";
    private static final String PREF_ONLINE_RESTORE_LAST_CAMPAIGN = "online.restoreLastCampaign";
    private static final String PREF_PERFORMANCE_MODE = "ui.performanceMode";
    private static final String PREF_LIGHT_FLICKER = "ui.lightFlicker";
    private static final String PREF_EFFECT_ANIMATIONS = "ui.effectAnimations";
    private static final String PREF_FOG_CELLS_PER_GRID = "fog.cellsPerGrid";
    private static final String PREF_FOG_SOFTNESS = "fog.softness";
    private static final String PREF_FOG_FADE = "fog.fadeAnimation";
    private static final String PREF_AUTOSAVE_ENABLED = "autosave.enabled";
    private static final String PREF_AUTOSAVE_MINUTES = "autosave.minutes";
    private static final String APP_ICON_RESOURCE = "/dmmt/icon.png";
    private static List<Image> appIcons;

    /** Loaded first: it applies the tuning values that the field initializers below already read. */
    private final AppSettings preferences = AppSettings.load();
    private final ProjectService projectService = new ProjectService();
    /** The open map, its files, the active tool and the selection; package-private for tests. */
    final EditorState state = new EditorState();
    private LocalApiServer localApiServer;
    private DmControlApi controlApi;
    private boolean apiActionRunning;
    private RemoteWorkspaceHost remoteWorkspaceHost;
    private RemoteWorkspaceReplica remoteWorkspaceReplica;
    private dmmt.remote.RemoteOperationLink remoteOperationLink;
    private dmmt.remote.RemoteMaps remoteMapsHost;
    private HBox applicationStatusBar;
    private HBox audioStatusSection;
    private boolean remoteOnlyAudioControls;
    private record QueuedMapOperation(String action, com.fasterxml.jackson.databind.JsonNode payload,
                                      UUID context, java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> result) { }
    private QueuedMapOperation queuedMapOperation;
    private boolean preparingRemoteMapOperation;
    private String remoteLevelStamp;
    private RemoteSettingsLink remoteSettingsLink;
    private RemotePlayerLink remotePlayerLink;
    private RemotePlayerSession remotePlayerHost;
    private ToggleButton scaleTestToggle;
    private final java.util.ArrayList<CanvasMapRenderer.LaserPoint> remoteLaserTrail = new java.util.ArrayList<>();
    private boolean remoteLaserActive;
    private long remoteLaserReceivedMillis;
    private UUID remotePointerContext;
    private LocalWorkspace retainedLocalWorkspace;
    private UUID remoteDisplayedContext;
    private boolean applyingReplica;
    private String remoteEditLabel;
    private Button undoButton;
    private Button redoButton;
    private RemoteWorkspaceAuthority.History displayedRemoteHistory;
    private ToggleButton sessionToggle;
    private ToggleButton onlineToggle;
    private dmmt.ui.OnlinePlayPanel onlinePanel;
    private VBox leftColumn;
    private Region onlineScroll;
    private dmmt.online.OnlineSessionController onlineController;
    private final dmmt.online.ActorTokenResources.Reader actorResourceReader = new dmmt.online.ActorTokenResources.Reader();
    private Map<String, dmmt.online.ActorTokenResources> actorResourceCache = Map.of();
    private String actorResourceCampaignId;
    private RemoteSessionPanel sessionPanel;
    private ScrollPane sessionScroll;
    private dmmt.ui.RemoteBusyDialog remoteBusyDialog;
    private dmmt.ui.RemoteTransferOverlay remoteTransferOverlay;
    private Runnable remoteMapBusyEnd;
    private long remoteMapBusyDeadline;
    private boolean sessionWasActive;
    private UUID displayedRemoteApproval;
    private RemoteSessionStorage remoteSessionStorage;
    private RemoteHostingController remoteHostingController;
    private RemoteConnectionController remoteConnectionController;
    private java.util.concurrent.ExecutorService remoteSessionWorker;
    private DmProject remoteTransitionProject;
    private long remoteTransitionVersion;
    private String remoteTransitionFingerprint;
    private boolean remoteCommitPending;
    private boolean remoteCommitScheduled;
    private boolean applyingRemoteWorkspace;
    private boolean remoteControlsPending;
    private RemoteViewStamp remoteViewStamp;
    private volatile Path apiStateMapFile;
    private volatile String apiStateMapId = "";
    private final Map<String, javafx.scene.Node> extraApiControls = new java.util.LinkedHashMap<>();
    private final Dd2vttImportService dd2vttImportService = new Dd2vttImportService();
    /** Created once {@link #mapLibrary} exists, see {@link #start}. */
    private DuplicateCheckService duplicateCheckService;
    private final MapRotationService rotationService = new MapRotationService();
    private final LightingEngine lightingEngine = new LightingEngine();
    private final CanvasMapRenderer renderer = new CanvasMapRenderer(lightingEngine);

    private String startupProjectId;
    /** Maps online players are on other than the open DM map, keyed by {@link OnlinePlayerMap#key()}. */
    private final Map<String, ParkedOnlineMap> onlinePlayerMaps = new LinkedHashMap<>();
    /** Player id to map key for players explicitly placed on a map; others use {@link #onlineDefaultMapKey}. */
    private final Map<String, String> onlinePlayerLocations = new LinkedHashMap<>();
    /** Map key for players without an explicit location; {@code null} means the open DM map. */
    private String onlineDefaultMapKey;
    private HBox onlineMapControls;
    private Button pullPlayersButton;
    private Button returnToPlayersButton;
    private long lastOnlineMapSaveNanos = System.nanoTime();

    private record OnlinePlayerMap(DmProject project, SaveTarget target, String mapId, String levelId,
                                   String mapName, String levelName, boolean showGrid) {
        String key() {
            return mapId + "/" + levelId;
        }

    }

    private static final class ParkedOnlineMap {
        final OnlinePlayerMap map;
        final LightingEngine lighting = new LightingEngine();
        boolean dirty = true;

        ParkedOnlineMap(OnlinePlayerMap map) {
            this.map = map;
        }
    }
    private HBox levelSwitcher;
    private ComboBox<MultiLevelManifest.Level> levelSelector;
    private Button levelDownButton;
    private Button levelUpButton;
    private Label levelPositionLabel;
    private boolean syncingLevelSelector;
    private final dmmt.ui.LevelPreviewCache levelPreviews = new dmmt.ui.LevelPreviewCache(projectService);
    private AdjacentLevelPrefetch<ImagePyramidStore.PreparedImages> adjacentPrefetch;
    private long prefetchGeneration;
    private boolean stopping;
    private final java.util.ArrayDeque<Path> pendingImageAdds = new java.util.ArrayDeque<>();
    private java.util.concurrent.Future<?> imageAddTask;
    private long imageAddGeneration;

    private Canvas dmBaseCanvas;
    private Canvas dmFloorEffectsCanvas;
    private Canvas playerFloorEffectsCanvas;
    private Canvas dmTokenCanvas = new Canvas(1280, 800);
    private final CanvasMapRenderer.TokenLayerState dmTokenState = new CanvasMapRenderer.TokenLayerState();
    private Canvas playerTokenCanvas;
    private CanvasMapRenderer.TokenLayerState playerTokenState = new CanvasMapRenderer.TokenLayerState();
    private final CanvasMapRenderer.BaseLayerState dmBaseState = new CanvasMapRenderer.BaseLayerState();
    private Canvas playerBaseCanvas;
    private CanvasMapRenderer.BaseLayerState playerBaseState = new CanvasMapRenderer.BaseLayerState();
    private Canvas dmBrightCoreCanvas;
    private Canvas playerBrightCoreCanvas;
    private Canvas dmAmbientCanvas;
    private Canvas playerAmbientCanvas;
    private Canvas dmCanvas;
    private Canvas dmWeatherCanvas;
    private Canvas dmLightningCanvas;
    private Canvas dmForegroundCanvas;
    private Canvas dmFogMaskCanvas;
    private Canvas dmFogCanvas;
    private Canvas playerCanvas;
    private Canvas playerWeatherCanvas;
    private Canvas playerLightningCanvas;
    private Canvas playerForegroundCanvas;
    private Canvas playerFogMaskCanvas;
    private Canvas playerFogCanvas;
    private Stage playerStage;
    private PlayerViewTransition playerTransition;
    private CanvasMapRenderer lastPlayerLayerRenderer;
    private Label statusLabel;
    private Label playerOutputLabel;
    private javafx.scene.control.Tooltip statusTooltip;
    private ComboBox<String> playerScreenSelector;
    private DmProject.CameraState frozenPlayerCamera;
    private DmProject frozenPlayerProject;
    private Path frozenPlayerProjectFile;
    private final LightingEngine playerLightingEngine = new LightingEngine();
    private final CanvasMapRenderer playerRenderer = new CanvasMapRenderer(playerLightingEngine);
    private Stage primaryStage;
    private MapLibraryService mapLibrary;
    private MapBrowser mapBrowser;
    private dmmt.ui.TokenBrowser tokenBrowser;
    private ToggleButton sidebarToggle;
    private VBox librarySidebar;
    private ToggleButton tokenBrowserToggle;
    private ToggleButton mapBrowserToggle;
    private final dmmt.service.TokenLibraryService tokenLibrary = dmmt.service.TokenLibraryService.configured();
    private DmProject.TokenInstance tokenDragBefore;
    private boolean draggingToken;
    private boolean resizingToken;
    private boolean rotatingToken;
    private double tokenPressX;
    private double tokenPressY;
    private double groupPressX;
    private double groupPressY;
    private ToggleButton pingToggle;
    private ToggleButton laserToggle;
    private ToggleButton wallLayerToggle;
    private ToggleButton imageLockToggle;
    private HBox imageUnlockBanner;
    private HBox onlinePausedBanner;
    private dmmt.ui.FearOverlay fearOverlay;
    private dmmt.ui.ConnectedPlayersOverlay connectedPlayersOverlay;
    private dmmt.ui.CountdownOverlay countdownOverlay;
    /** The DM chat: the browser chat page (DC3) in a WebView; it replaced the former native chat panel. */
    private dmmt.ui.DmChatView chatView;
    private final Map<String, dmmt.ui.AdversaryStatblockWindow> adversaryWindows = new java.util.HashMap<>();
    private Runnable flyoutRelayout;
    private ControlSection chatSection;
    private Stage chatStage;

    /**
     * Moves the chat out of the DM controls into a separate window; closing that window docks it again.
     * The same WebView is re-parented: WebKit keeps the page (log, socket, input) alive and renders it in the new scene.
     */
    private void popOutChat() {
        if (chatStage != null) {
            chatStage.toFront();
            return;
        }
        Label placeholder = new Label("The chat is open in its own window.");
        placeholder.setWrapText(true);
        placeholder.setPadding(new Insets(8));
        Button dock = new Button("Bring it back");
        dock.setOnAction(event -> chatStage.close());
        chatSection.body().getChildren().setAll(new VBox(8, placeholder, dock));

        chatStage = new Stage();
        chatStage.initOwner(primaryStage);
        chatStage.setTitle("Chat");
        chatStage.getIcons().setAll(appIcons());
        Scene scene = new Scene(chatView, 380, 640);
        scene.getStylesheets().add(Icons.STYLESHEET);
        chatStage.setScene(scene);
        chatStage.setMinWidth(300);
        chatStage.setMinHeight(300);
        chatStage.setOnHidden(event -> {
            chatStage = null;
            scene.setRoot(new javafx.scene.layout.Region());
            chatSection.body().getChildren().setAll(chatView);
            chatView.setShown(chatSection.railButton().isSelected());
        });
        chatStage.focusedProperty().addListener((observable, was, focused) -> {
            if (focused) chatView.markRead();
        });
        chatStage.show();
        chatView.setShown(true);
    }

    /** Loads the chat page for the current hosting session (new token = new URL), or the placeholder when not hosting or hidden. */
    private void syncDmChat() {
        if (chatView == null) return;
        String url = null;
        boolean hosting = onlineController != null && onlineController.running() && onlineController.campaign() != null;
        if (hosting && !preferences.hiddenControls().contains("online.chat") && onlineController.server() != null) {
            try {
                url = onlineController.server().dmChatUrl();
            } catch (IllegalStateException notHosting) {
                url = null;
            }
        }
        chatView.syncUrl(url);
        if (url == null && chatStage != null && preferences.hiddenControls().contains("online.chat")) chatStage.close();
    }

    /** The chat's secret-roll toggle, shared with adversary statblock rolls. */
    private boolean adversaryRollsSecret() {
        return preferences.getBoolean("ui.chat.secretRoll", false);
    }

    /** Typing goes to embedded browser content (compendium, sheets, chat): map shortcuts must not react. */
    private boolean embeddedContentHasFocus(Scene scene) {
        return compendiumWindow.containsFocus() || characterSheetHasFocus()
                || chatView != null && chatView.containsFocus(scene);
    }
    private ToggleButton compendiumButton;
    private ToggleButton customEffectsButton;
    private ControlSection filesSection;
    private dmmt.ui.HandoutsPanel handoutsPanel;
    private final dmmt.ui.CompendiumWindow compendiumWindow = new dmmt.ui.CompendiumWindow();
    private final Map<String, dmmt.ui.CompendiumWindow> characterSheets = new java.util.LinkedHashMap<>();

    private boolean characterSheetHasFocus() {
        return characterSheets.values().stream().anyMatch(dmmt.ui.CompendiumWindow::containsFocus);
    }

    private void openCharacterSheet(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor) {
        if (onlineController == null || !onlineController.running() || campaign == null || actor == null
                || !campaign.getId().equals(onlineController.campaign().getId())) {
            status("Start hosting this actor's campaign before opening its character sheet.");
            return;
        }
        if (!"daggerheart".equalsIgnoreCase(campaign.getSystem())) {
            status("Character sheets are available for Daggerheart campaigns.");
            return;
        }
        var server = onlineController.server();
        var existing = characterSheets.get(actor.getId());
        if (existing != null) {
            existing.toFront();
            return;
        }
        try {
            String url = server.dmSheetUrl(actor.getId());
            var window = new dmmt.ui.CompendiumWindow();
            characterSheets.put(actor.getId(), window);
            window.showSheet(mapCenter, server, actor.getName() + " - Character sheet", url, () -> {
                characterSheets.remove(actor.getId());
                server.revokeDmSheet(url);
            });
        } catch (IllegalArgumentException e) {
            status(e.getMessage());
        }
    }
    private Label onlinePausedHint;
    private ToggleButton playerWindowToggle;
    private ToggleButton playerGridToggle;
    private Slider gridOpacitySlider;
    private HBox toolChip;
    private FontIcon toolChipIcon;
    private Label toolChipLabel;
    private boolean rightClickCancelCandidate;
    private double rightPressScreenX;
    private double rightPressScreenY;
    private final DoubleProperty brushSize = new SimpleDoubleProperty(Tuning.BRUSH_DEFAULT.get());
    private Label brushSizeLabel;
    private final PauseTransition brushSizeLabelTimeout = new PauseTransition(Duration.millis(900));
    private double brushLabelCursorX;
    private double brushLabelCursorY;
    private Spinner<Double> screenInchesSpinner;
    private Spinner<Double> tileInchesSpinner;
    private boolean showPlayerGrid = preferences.getBoolean(PREF_PLAYER_SHOW_GRID, false);
    private boolean showScaleTestSquare;
    private HandoutWindow handoutWindow;
    private HandoutWindow retainedLocalHandoutWindow;
    private RemoteHandoutSession remoteHandoutHost;
    private RemoteHandoutLink remoteHandoutLink;
    private RemoteSaveLink remoteSaveLink;
    private boolean remoteSaveQueued;
    private java.util.UUID remoteSaveContext;
    private dmmt.remote.RemoteHandoutLibrary remoteHandoutLibrary;
    private DmProject.WallSegment draftWall;
    /** One-tile door/window suggested on the wall under the cursor when the current portal stroke was pressed. */
    private PortalSuggestion pressedPortalSuggestion;
    private boolean snapLayersToGrid;
    private StackPane mapCenter;
    private Region dmControls;
    private AudioControls audioControls;
    private final java.util.Map<String, ControlSection> dmSections = new java.util.LinkedHashMap<>();
    private final ControlVisibility dmControlVisibility = new ControlVisibility();
    private StackPane loadingOverlay;
    private String savedFingerprint;
    private long lastAutoSaveNanos = System.nanoTime();
    private long lastInputNanos = System.nanoTime();
    private volatile int targetFps = DEFAULT_FPS_TARGET;
    private volatile int animationFps = DEFAULT_FPS_ANIMATION;
    private volatile int idleFps = DEFAULT_FPS_IDLE;
    private long lastFrameNanos;
    private List<?> dmOverlayKey;
    private boolean dmHoverPending;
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
    private boolean fogDragging;
    private double fogDragStartWorldX;
    private double fogDragStartWorldY;
    private double fogLastWorldX;
    private double fogLastWorldY;
    private double fogCurrentWorldX;
    private double fogCurrentWorldY;
    private FogMask.Snapshot fogBeforeSnapshot;
    private FogMask.Snapshot lightDragFogBefore;
    private FogMask.Snapshot tokenDragFogBefore;
    private BitSet roomBarrier;
    private long roomBarrierSignature;
    private RoomFillService.Result roomPreview;
    private boolean roomHidePreview;
    private boolean hoverInsideCanvas;
    private boolean geometryPreviewHover;
    private String lastDoorToggleId;
    private long lastDoorToggleNanos;
    private double hoverWorldX;
    private double hoverWorldY;
    private boolean syncingControls;
    private ContextMenu activeLightMenu;
    private String overlayColor = Tuning.EFFECT_DEFAULT_COLOR.get();
    private double overlayAlpha = Tuning.EFFECT_DEFAULT_OPACITY.get();
    private boolean overlayPlayerVisible = true;
    private String overlayTexture = OverlayTextures.NONE;
    private ComboBox<String> overlayTextureBox;
    private boolean overlayBorder;
    private ToggleButton overlayBorderToggle;
    private boolean overlayEmitsLight;
    private boolean overlayAboveTokens = true;
    private ToggleButton overlayAboveToggle;
    private ToggleButton overlayLightToggle;
    private DmProject.OverlayShape draftOverlay;
    private String measureMode;
    private dmmt.online.OnlineMeasurement measureDraft;
    private boolean measureDraftPublished;
    private long measureLastSend;
    private ToggleGroup measureGroup;
    private ColorPicker measureColorPicker;
    private String colorCampaignId;
    private dmmt.online.OnlineMeasurement measurementDrag;
    private double measurementStartX;
    private double measurementStartY;
    private String measurementMapKey;
    private double overlayStartX;
    private double overlayStartY;
    private boolean draggingOverlay;
    private boolean resizingOverlay;
    private DmProject.OverlayShape overlayDragBefore;
    private DmProject.OverlayShape overlayStyleBefore;
    private double overlayLastX;
    private double overlayLastY;
    private ColorPicker overlayColorPicker;
    private Slider overlayAlphaSlider;
    private ToggleButton overlayPlayerToggle;
    private static final String PREF_TEXT_FONT_SIZE = "text.fontSize";
    private static final String PREF_TEXT_COLOR = "text.textColor";
    private static final String PREF_TEXT_BACKGROUND = "text.backgroundColor";
    private static final String PREF_TEXT_BORDER = "text.borderColor";
    private static final String PREF_TEXT_ROTATION = "text.rotation";
    private static final int TEXT_HANDLE_COUNT = 8;
    private TextBoxEditor textEditor;
    private String editingTextId;
    private boolean editingTextIsNew;
    private DmProject.TextBox editingTextBefore;
    private DmProject.TextBox draftText;
    private double textStartX;
    private double textStartY;
    private boolean draggingText;
    private int resizingTextHandle = -1;
    private DmProject.TextBox textDragBefore;
    private double textLastX;
    private double textLastY;
    private CopiedItems CopiedItems;
    private Spinner<Integer> textSizeSpinner;
    private ColorPicker textColorPicker;
    private ColorPicker textBackgroundPicker;
    private ColorPicker textBorderPicker;
    private ToggleButton textLayerToggle;
    private ToggleButton effectAnimationsToggle;
    private ToggleButton lightFlickerToggle;
    private ToggleButton textPlayerToggle;
    private ToggleButton textAutoSizeToggle;
    private Button removeLightButton;
    private final java.util.List<Button> lightRevealButtons = new java.util.ArrayList<>();
    private Button deleteTextButton;
    private Button deleteEffectButton;
    private ToggleButton fogToggleButton;
    private Slider ambientBrightnessSlider;
    private Slider playerZoomSlider;
    private Label playerZoomValue;
    private Label ambientBrightnessValue;
    /** Last committed ambient brightness of the current preset; the "before" value for undo. */
    private double ambientBrightnessCommitted;
    private ComboBox<WeatherType> weatherBox;
    private ToggleButton weatherIndoorsToggle;
    private Slider weatherIntensitySlider;
    private Label weatherIntensityValue;
    private double weatherIntensityCommitted = WeatherEffects.defaultIntensity();
    private Slider lightningIntervalSlider;
    private Label lightningIntervalValue;
    private double lightningIntervalCommitted = Tuning.WEATHER_LIGHTNING_INTERVAL.get();
    private Slider lightTintSlider;
    private Label lightTintValue;
    /** Last committed light tint of the current map; the "before" value for undo. */
    private double lightTintCommitted = CanvasMapRenderer.defaultLightTint();
    private Slider brightCoreSlider;
    private Label brightCoreValue;
    /** Last committed bright core strength of the current map; the "before" value for undo. */
    private double brightCoreCommitted = CanvasMapRenderer.defaultBrightCore();
    private ToggleButton freezePlayerButton;
    private final Map<TimeOfDayPreset, ToggleButton> timeButtons = new EnumMap<>(TimeOfDayPreset.class);
    private final Map<EditorTool, ToggleButton> toolButtons = new EnumMap<>(EditorTool.class);

    private boolean draggingGroup;
    private double groupLastX;
    private double groupLastY;
    private Map<String, double[]> groupStartPositions;
    private FogMask.Snapshot groupFogBefore;
    private final java.util.Set<KeyCode> nudgeArrowKeys = java.util.EnumSet.noneOf(KeyCode.class);
    private Map<String, double[]> nudgeStartPositions;
    private FogMask.Snapshot nudgeFogBefore;
    private boolean canvasMouseDown;
    private boolean marqueeActive;
    private double marqueeStartX;
    private double marqueeStartY;
    private double marqueeCurrentX;
    private double marqueeCurrentY;

    private boolean draggingLayer;
    private boolean resizingLayer;
    private boolean draggingLight;
    private boolean panningDmCamera;
    private boolean draggingPlayerViewport;
    private boolean pingArmed;
    private final java.util.ArrayList<CanvasMapRenderer.LaserPoint> laserTrail = new java.util.ArrayList<>();
    private boolean laserActive;
    private boolean laserToolActive;
    private double dragOffsetX;
    private double dragOffsetY;
    private double lastMouseX;
    private double lastMouseY;
    private double viewportDragOffsetX;
    private double viewportDragOffsetY;
    private double viewportDragSceneX;
    private double viewportDragSceneY;
    private long viewportScrollNanos;
    private javafx.scene.control.Tooltip viewportTitleTooltip;
    private boolean viewportTitleTooltipInstalled;
    private double startCameraX;
    private double startCameraY;
    private double startPlayerCameraX;
    private double startPlayerCameraY;
    private double startLightX;
    private double startLightY;
    private double startLayerX;
    private double startLayerY;
    private double startLayerWidth;
    private double startLayerHeight;

    /** Package-private for tests. */
    final EditorHistory editorHistory = new EditorHistory(() -> state.getProject(), lightingEngine, new EditorHistory.Host() {
        @Override
        public boolean remoteReplica() {
            return remoteWorkspaceReplica != null;
        }

        @Override
        public boolean remoteEditsReady() {
            return DungeonMasterMapToolApplication.this.remoteEditsReady();
        }

        @Override
        public void requestReplicaCommit(String label) {
            DungeonMasterMapToolApplication.this.requestReplicaCommit(label);
        }

        @Override
        public void changeRemoteHistory(RemoteWorkspaceAuthority.Operation operation) {
            DungeonMasterMapToolApplication.this.changeRemoteHistory(operation);
        }

        @Override
        public void finishGestures() {
            finishGesturesForHistory();
        }

        @Override
        public void finishNudge() {
            DungeonMasterMapToolApplication.this.finishNudge();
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
            return applyingRemoteWorkspace;
        }

        @Override
        public void requestRemoteWorkspaceCommit() {
            DungeonMasterMapToolApplication.this.requestRemoteWorkspaceCommit();
        }

        @Override
        public void updateWorkspaceLighting() {
            DungeonMasterMapToolApplication.this.updateWorkspaceLighting();
        }
    });

    /** Pre-scaled copies of the app icon so window title bar and taskbar get a smooth image at their size. */
    private static List<Image> appIcons() {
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
        CanvasMapRenderer.setTextQuarterTurns(Math.floorDiv(preferences.getInt(PREF_TEXT_ROTATION, 0), 90));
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
        textEditor = new TextBoxEditor();
        initTextEditor();
        StackPane center = new StackPane(dmBaseCanvas, dmFloorEffectsCanvas, dmTokenCanvas, dmBrightCoreCanvas, dmAmbientCanvas, dmCanvas,
                dmLightningCanvas, dmWeatherCanvas, dmForegroundCanvas,
                dmFogMaskCanvas, dmFogCanvas, textEditor.node());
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
        HBox chip = createToolChip();
        StackPane.setAlignment(chip, Pos.TOP_CENTER);
        StackPane.setMargin(chip, new Insets(12, 0, 0, 0));
        imageUnlockBanner = createImageUnlockBanner();
        onlinePausedBanner = createOnlinePausedBanner();
        for (Region banner : List.of(onlinePausedBanner, imageUnlockBanner)) {
            banner.managedProperty().bind(banner.visibleProperty());
        }
        VBox topBanners = new VBox(6, onlinePausedBanner, imageUnlockBanner);
        topBanners.setAlignment(Pos.TOP_CENTER);
        topBanners.setPickOnBounds(false);
        topBanners.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(topBanners, Pos.TOP_CENTER);
        StackPane.setMargin(topBanners, new Insets(58, 0, 0, 0));
        levelSwitcher = createLevelSwitcher();
        StackPane.setAlignment(levelSwitcher, Pos.TOP_LEFT);
        StackPane.setMargin(levelSwitcher, new Insets(10));
        onlineMapControls = createOnlineMapControls();
        updateOnlineMapControls();
        center.getChildren().addAll(chip, topBanners, levelSwitcher, controls);
        fearOverlay = new dmmt.ui.FearOverlay(delta -> {
            if (onlineController != null) onlineController.adjustFear(delta);
        }, () -> {
            if (onlineController != null) onlineController.endScene();
        }, () -> {
            if (onlineController != null) onlineController.newSession();
        });
        fearOverlay.setLeadingControls(onlineMapControls);
        center.getChildren().add(fearOverlay);
        connectedPlayersOverlay = new dmmt.ui.ConnectedPlayersOverlay();
        StackPane.setAlignment(connectedPlayersOverlay, Pos.BOTTOM_LEFT);
        StackPane.setMargin(connectedPlayersOverlay, new Insets(0, 0, 24, 25));
        center.getChildren().add(connectedPlayersOverlay);
        fearOverlay.onReservedHeightChanged(() -> {
            if (flyoutRelayout != null) flyoutRelayout.run();
        });
        countdownOverlay = new dmmt.ui.CountdownOverlay(this::createCountdown,
                (id, delta) -> editCountdown(() -> onlineController.stepCountdown(id, delta)),
                id -> editCountdown(() -> onlineController.deleteCountdown(id)));
        StackPane.setAlignment(countdownOverlay, Pos.TOP_RIGHT);
        countdownOverlay.translateXProperty().bind(controls.widthProperty().add(20).negate());
        StackPane.setMargin(countdownOverlay, new Insets(10, 0, 0, 0));
        center.getChildren().add(countdownOverlay);
        dmControlVisibility.register("online.countdowns.add", countdownOverlay.addButton());
        center.getChildren().add(createBrushSizeLabel());
        remoteTransferOverlay = new dmmt.ui.RemoteTransferOverlay();
        center.getChildren().add(remoteTransferOverlay);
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
        dmCanvas.widthProperty().addListener((obs, oldValue, newValue) -> positionBrushSizeLabel());
        dmCanvas.heightProperty().addListener((obs, oldValue, newValue) -> positionBrushSizeLabel());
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
        updatePlayerOutputStatus();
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

        installDmInteractions();

        // Clamp to the usable screen area (minus room for window decorations) so small displays never get an oversized window.
        javafx.geometry.Rectangle2D screenArea = javafx.stage.Screen.getPrimary().getVisualBounds();
        double initialWidth = Math.min(Tuning.DM_WINDOW_WIDTH.get(), screenArea.getWidth() - 16);
        double initialHeight = Math.min(Tuning.DM_WINDOW_HEIGHT.get(), screenArea.getHeight() - 40);
        Scene scene = new Scene(root, initialWidth, initialHeight, Color.BLACK);
        scene.getStylesheets().add(Icons.STYLESHEET);
        // Clicks inside the popup never reach this scene, so any click here is "outside" the menu.
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            finishNudge();
            hideLightMenu();
        });
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (embeddedContentHasFocus(scene)) return;
            if (onlineController == null || !onlineController.running()) return;
            KeyCode key = onlinePauseKey();
            if (key == null || event.getCode() != key || event.isControlDown() || event.isAltDown()
                    || event.isShiftDown() || event.isMetaDown() || event.isShortcutDown()) {
                return;
            }
            if (scene.getFocusOwner() instanceof TextInputControl || textEditor.isFocused()) return;
            onlineController.setPaused(!onlineController.paused());
            event.consume();
        });
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            int number = dmmt.ui.PartyDock.shortcutNumber(event.getCode());
            if (number == 0 || event.isControlDown() || event.isAltDown()
                    || event.isShiftDown() || event.isMetaDown()) return;
            if (embeddedContentHasFocus(scene)
                    || scene.getFocusOwner() instanceof TextInputControl || textEditor.isFocused()) return;
            if (state.getActiveTool() != EditorTool.SELECT || laserToolActive || interactionInProgress()) return;
            if (onlinePanel == null) return;
            javafx.scene.Node focus = scene.getFocusOwner();
            if (focus != dmCanvas && !onlinePanel.partyDock().containsFocus(focus)) return;
            if (onlinePanel.partyDock().activateNumberShortcut(number)) event.consume();
        });
        scene.setOnKeyPressed(event -> {
            if (embeddedContentHasFocus(scene)) return;
            if (event.isControlDown() && event.getCode() == KeyCode.S) {
                handleSave();
                event.consume();
                return;
            }
            if (textEditor.isFocused()) {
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
            if (laserToolActive && event.getCode() != KeyCode.ESCAPE && event.getCode() != KeyCode.P
                    && event.getCode() != KeyCode.L) {
                return;
            }
            if ((event.getCode() == KeyCode.PAGE_UP || event.getCode() == KeyCode.PAGE_DOWN) && state.getMultiLevelFile() != null) {
                stepLevel(event.getCode() == KeyCode.PAGE_UP ? 1 : -1);
                event.consume();
                return;
            }
            if (event.isControlDown() && event.getCode() == KeyCode.C) {
                if (copySelection()) {
                    event.consume();
                }
                return;
            }
            if (event.isControlDown() && event.getCode() == KeyCode.V) {
                if (pasteSelection()) {
                    event.consume();
                }
                return;
            }
            if (event.getCode() == KeyCode.P) {
                setPingArmed(true);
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
                setLaserToolActive(!laserToolActive);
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
                cancelActiveTool();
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
                finishNudge();
                pruneGroup();
                if (!state.getGroupKeys().isEmpty()) {
                    deleteGroup();
                } else if (findToken(state.getSelectedTokenId()) != null) {
                    removeToken(state.getSelectedTokenId());
                } else if (findTextBox(state.getSelectedTextId()) != null) {
                    deleteSelectedText();
                } else if (findOverlay(state.getSelectedOverlayId()) != null) {
                    deleteSelectedOverlay();
                } else if (state.getSelectedLight() != null && findLightById(state.getSelectedLight().getId()) != null) {
                    removeLight(state.getSelectedLight().getId());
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
            if (!onlinePlayerMaps.isEmpty()) {
                try {
                    saveOnlinePlayerMap();
                } catch (IOException | RuntimeException ex) {
                    reportOnlineMapFailure("Could not save the players' map", ex);
                    return;
                }
            }
            stopping = true;
            LOG.info("Closing application window; saving pending changes and stopping services.");
            saveOnExit();
            if (diagnosticsPopup != null) {
                diagnosticsPopup.hide();
            }
            if (handoutWindow != null) {
                handoutWindow.close();
            }
            if (audioControls != null) {
                audioControls.shutdown();
            }
            closePlayerWindow();
            stopRemoteSessions().whenComplete((unused, failure) -> Platform.runLater(() -> {
                if (failure != null) {
                    LOG.warn("Remote session cleanup failed while closing the application.", failure);
                }
                Platform.exit();
            }));
        });
        updateWindowTitle();
        stage.show();
        LOG.info("Main window shown; map library at {}", libraryRoot);
        applyLocalApiSettings();

        stage.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                roomHidePreview = false;
                finishNudge();
                finishPlayerViewportDrag();
                autoSaveIfDirty();
            } else if (preferences.pollExternalChange()) {
                // The reload already applied tuning values and texture settings edited by hand.
                applySectionVisibility();
                applyPlayerGridSetting();
                syncWeatherIndoorsToggle();
                applyApiUrlOptionVisibility();
                synchronizeAudioControls();
                status("Settings reloaded from " + preferences.getFile().getFileName()
                        + " (entries marked 'Restart required' apply after a restart)");
                applyLocalApiSettings();
            }
        });
        javafx.animation.Timeline autoSaveTicker = new javafx.animation.Timeline(
                new javafx.animation.KeyFrame(javafx.util.Duration.seconds(Tuning.AUTOSAVE_CHECK_SECONDS.get()), e -> autoSaveTick()));
        autoSaveTicker.setCycleCount(javafx.animation.Animation.INDEFINITE);
        autoSaveTicker.play();

        scene.addEventFilter(javafx.scene.input.InputEvent.ANY, this::recordInteractionInput);
        AnimationTimer timer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                boolean viewportScrolling = playerViewportScrollVelocity().magnitude() > 0;
                if (!viewportScrolling) {
                    viewportScrollNanos = 0;
                }
                // Frame rates are configurable: target while interacting, animation for moving effects, idle otherwise.
                boolean fogFading = renderer.isFogAnimating() || playerRenderer.isFogAnimating();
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
                applyPlayerScale();
                updatePlayerViewportDrag(now);
                remoteFrameBoundary();
                if (frozenPlayerProject != null) {
                    playerLightingEngine.update(frozenPlayerProject);
                }
                FrameProfiler.lap("light engine", section);
                renderDm();
                FrameProfiler.measure("player overhead", () -> renderPlayer());
                recordFrame(System.nanoTime() - frameStart, now, fps);
            }
        };
        timer.start();
    }

    private int renderFps(long now, boolean fogFading, boolean viewportScrolling) {
        boolean animated = hasAnimation(state.getProject())
                || (frozenPlayerProject != null && hasAnimation(frozenPlayerProject));
        boolean recentInput = now - lastInputNanos < Tuning.RECENT_INPUT_MS.get() * 1_000_000L
                || laserActive || laserToolActive || !laserTrail.isEmpty() || !remoteLaserTrail.isEmpty()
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
        if (remoteWorkspaceReplica != null && !remoteEditsReady() && editInput) {
            if (!isRemoteLifecycleControl(event.getTarget())) {
                if (event instanceof javafx.scene.input.MouseEvent mouse
                        && mouse.getEventType() == javafx.scene.input.MouseEvent.MOUSE_PRESSED
                        || event instanceof javafx.scene.input.KeyEvent key
                        && key.getEventType() == javafx.scene.input.KeyEvent.KEY_PRESSED) {
                    status("Remote editing is paused: " + remoteWorkspaceReplica.status());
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

    private void mapHoverChanged(String previousPortal) {
        if (!java.util.Objects.equals(previousPortal, hoveredInteractableId())) {
            dmHoverPending = true;
        }
        if (hoverInsideCanvas && (state.getActiveTool() != EditorTool.SELECT || pingArmed || laserToolActive)) {
            lastInputNanos = System.nanoTime();
        }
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
            button.setOnAction(e -> setActiveTool(button.isSelected() ? tool : EditorTool.SELECT));
            toolButtons.put(tool, button);
        }

        // Tools
        pingToggle = Icons.toggle(MaterialDesignC.CROSSHAIRS_GPS, "Ping (P) — click the map to flash a marker for the players");
        pingToggle.setOnAction(e -> setPingArmed(pingToggle.isSelected()));
        laserToggle = Icons.toggle(MaterialDesignL.LASER_POINTER,
                "Laser pointer (L) — shows a laser dot to the players that follows your cursor until you leave the tool. "
                        + "Holding the middle mouse button does the same briefly with any tool. No other interaction while it is active");
        laserToggle.setOnAction(e -> setLaserToolActive(laserToggle.isSelected()));
        wallLayerToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Show / hide the wall layer (wall lines, doors and windows) in the DM view — lights stay visible");
        wallLayerToggle.setSelected(renderer.isWallLayerVisible());
        wallLayerToggle.setOnAction(e -> setWallLayerVisible(wallLayerToggle.isSelected()));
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
                    () -> setFogEnabled(enabled),
                    () -> setFogEnabled(!enabled)
            );
            status(enabled ? "Fog enabled." : "Fog disabled (reveals are kept).");
        });
        HBox fogToolsRow = row(fogToggleButton, Icons.separator(),
                toolButtons.get(EditorTool.REVEAL_BRUSH), toolButtons.get(EditorTool.HIDE_BRUSH),
                toolButtons.get(EditorTool.REVEAL_RECT), toolButtons.get(EditorTool.HIDE_RECT));
        HBox fogFillRow = row(
                Icons.button(MaterialDesignE.EYE_OUTLINE, "Reveal the whole map", () -> fillFog(true)),
                Icons.button(MaterialDesignE.EYE_OFF_OUTLINE, "Cover the whole map with fog", () -> fillFog(false)),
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
                this::removeSelectedLights);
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
            renderPlayer();
        });
        Label revealLabel = new Label("Fog reveal");
        revealLabel.getStyleClass().add("muted");
        HBox revealRow = row(revealLabel,
                lightRevealButton(MaterialDesignM.MAP_CHECK_OUTLINE, "Keep revealed", DmProject.RevealMode.PERSISTENT,
                        "the fog they uncover stays revealed"),
                lightRevealButton(MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE, "Only while lit", DmProject.RevealMode.WHILE_LIT,
                        "they reveal the fog only while they are on and lighting it"),
                lightRevealButton(MaterialDesignM.MAP_MARKER_OFF_OUTLINE, "Don't reveal", DmProject.RevealMode.NONE,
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
                lightPowerButton(MaterialDesignL.LIGHTBULB_ON_OUTLINE, "Turn on the selected lights", true),
                lightPowerButton(MaterialDesignL.LIGHTBULB_OUTLINE, "Turn off the selected lights", false));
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
        overlayColorPicker = new ColorPicker(Color.web(overlayColor));
        Icons.tooltip(overlayColorPicker, "Effect color (also changes the selected effect)");
        overlayColorPicker.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayColor = toHex(overlayColorPicker.getValue());
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                executeOverlayChange("Change effect color", selected.getId(), s -> s.setColor(overlayColor));
            }
        });
        overlayAlphaSlider = new Slider(0.1, 1.0, overlayAlpha);
        Icons.tooltip(overlayAlphaSlider, "Effect opacity");
        HBox.setHgrow(overlayAlphaSlider, Priority.ALWAYS);
        overlayAlphaSlider.setPrefWidth(80);
        overlayAlphaSlider.setOnMousePressed(e -> overlayStyleBefore = cloneOverlayOrNull(findOverlay(state.getSelectedOverlayId())));
        overlayAlphaSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (syncingControls) {
                return;
            }
            overlayAlpha = newValue.doubleValue();
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                selected.setAlpha(overlayAlpha);
            }
        });
        overlayAlphaSlider.setOnMouseReleased(e -> {
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null && overlayStyleBefore != null && overlayStyleBefore.getId().equals(selected.getId())
                    && !same(overlayStyleBefore.getAlpha(), selected.getAlpha())) {
                recordOverlayChange("Change effect opacity", selected.getId(), overlayStyleBefore, cloneOverlay(selected));
            }
            overlayStyleBefore = null;
        });
        overlayPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see this effect — turn off for DM-only markings");
        overlayPlayerToggle.setSelected(overlayPlayerVisible);
        overlayPlayerToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayPlayerVisible = overlayPlayerToggle.isSelected();
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                executeOverlayChange("Change effect visibility", selected.getId(), s -> s.setPlayerVisible(overlayPlayerVisible));
            }
        });
        deleteEffectButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected effect (Del)",
                this::deleteSelectedOverlay);
        Button clearEffects = Icons.button(MaterialDesignD.DELETE_SWEEP_OUTLINE, "Remove all effects", this::clearOverlays);
        clearEffects.getStyleClass().add("danger");
        Region effectSpacer = new Region();
        HBox.setHgrow(effectSpacer, Priority.ALWAYS);
        HBox effectToolsRow = row(toolButtons.get(EditorTool.AOE_CIRCLE), toolButtons.get(EditorTool.AOE_RECT),
                toolButtons.get(EditorTool.AOE_BRUSH), toolButtons.get(EditorTool.AOE_PEN), toolButtons.get(EditorTool.AOE_LINE), effectSpacer, deleteEffectButton, clearEffects);
        HBox effectStyleRow = row(overlayColorPicker, overlayAlphaSlider, overlayPlayerToggle);
        overlayTextureBox = new ComboBox<>();
        overlayTextureBox.getItems().addAll(OverlayTextures.KINDS);
        overlayTextureBox.setValue(overlayTexture);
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
            overlayTexture = overlayTextureBox.getValue();
            String textureColor = OverlayTextures.defaultColor(overlayTexture);
            double textureAlpha = OverlayTextures.defaultAlpha(overlayTexture);
            boolean textureLight = OverlayTextures.defaultEmitsLight(overlayTexture);
            boolean textureAbove = OverlayTextures.defaultAboveTokens(overlayTexture);
            syncingControls = true;
            try {
                overlayEmitsLight = textureLight;
                overlayLightToggle.setSelected(textureLight);
                overlayAboveTokens = textureAbove;
                overlayAboveToggle.setSelected(textureAbove);
                if (textureColor != null) {
                    overlayColor = textureColor;
                    overlayColorPicker.setValue(Color.web(textureColor));
                }
                if (textureAlpha > 0) {
                    overlayAlpha = textureAlpha;
                    overlayAlphaSlider.setValue(textureAlpha);
                }
            } finally {
                syncingControls = false;
            }
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                executeOverlayChange("Change effect texture", selected.getId(), s -> {
                    s.setTexture(overlayTexture);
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
        overlayBorderToggle.setSelected(overlayBorder);
        overlayBorderToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayBorder = overlayBorderToggle.isSelected();
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                executeOverlayChange("Change effect border", selected.getId(), s -> s.setBorder(overlayBorder));
            }
        });
        overlayLightToggle = Icons.toggle(MaterialDesignL.LIGHTBULB_ON_OUTLINE,
                "Effect emits light in its color (visible when the map is dark) — also changes the selected effect. Works for every texture; picking a texture applies its default from the settings file");
        overlayLightToggle.setSelected(overlayEmitsLight);
        overlayLightToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayEmitsLight = overlayLightToggle.isSelected();
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                executeOverlayChange("Change effect light", selected.getId(), s -> s.setEmitsLight(overlayEmitsLight));
            }
        });
        overlayAboveToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Effect is drawn above tokens and is not affected by light (smoke, gas, fire); off = on the floor, below tokens, lit and darkened with the map — also changes the selected effect. Picking a texture applies its default");
        overlayAboveToggle.setSelected(overlayAboveTokens);
        overlayAboveToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            overlayAboveTokens = overlayAboveToggle.isSelected();
            DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
            if (selected != null) {
                executeOverlayChange("Change effect layer", selected.getId(), s -> s.setAboveTokens(overlayAboveTokens));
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
            renderPlayer();
        });
        HBox effectTextureRow = row(overlayTextureBox, overlayBorderToggle, overlayLightToggle, overlayAboveToggle, effectAnimationsToggle);
        HBox effectBrushRow = row(brushSlider());

        // Text
        textLayerToggle = Icons.toggle(MaterialDesignE.EYE_OUTLINE,
                "Show / hide all text boxes (DM and player view) — text is drawn below the fog");
        textLayerToggle.setSelected(true);
        textLayerToggle.setOnAction(e -> {
            if (!syncingControls) {
                setTextLayerVisible(textLayerToggle.isSelected());
            }
        });
        deleteTextButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected text box (Del)", this::deleteSelectedText);
        Region textSpacer = new Region();
        HBox.setHgrow(textSpacer, Priority.ALWAYS);
        textAutoSizeToggle = Icons.toggle(MaterialDesignA.ARROW_EXPAND_ALL,
                "Auto-size: the selected text box grows and shrinks to fit its text");
        textAutoSizeToggle.setOnAction(e -> {
            if (!syncingControls) {
                setTextAutoSize(textAutoSizeToggle.isSelected());
            }
        });
        Button rotateTextLeft = Icons.button(MaterialDesignR.ROTATE_LEFT,
                "Rotate all text boxes 90° counter-clockwise on the player view only (the DM view is not affected)",
                () -> rotateTexts(-1));
        Button rotateTextRight = Icons.button(MaterialDesignR.ROTATE_RIGHT,
                "Rotate all text boxes 90° clockwise on the player view only (the DM view is not affected)",
                () -> rotateTexts(1));
        textPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see the selected text box - turn off for DM-only notes");
        textPlayerToggle.setSelected(true);
        textPlayerToggle.setOnAction(e -> {
            if (!syncingControls && findTextBox(state.getSelectedTextId()) != null && !findTextBox(state.getSelectedTextId()).isRoomLabel()) {
                boolean value = textPlayerToggle.isSelected();
                executeTextChange(value ? "Show text box to players" : "Hide text box from players", state.getSelectedTextId(),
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
                applyTextFontSize(newValue);
            }
        });
        textColorPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_COLOR));
        Icons.tooltip(textColorPicker, "Text color — applies to the selected text while typing, or to new text");
        textColorPicker.setOnAction(e -> {
            if (!syncingControls) {
                applyTextColor(toHex(textColorPicker.getValue()));
            }
        });
        textBackgroundPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_BACKGROUND));
        Icons.tooltip(textBackgroundPicker, "Text box background color (light gray by default)");
        textBackgroundPicker.setOnAction(e -> {
            if (!syncingControls) {
                applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(toRgba(textBackgroundPicker.getValue())));
            }
        });
        textBorderPicker = new ColorPicker(Color.TRANSPARENT);
        Icons.tooltip(textBorderPicker, "Text box border color (transparent by default)");
        textBorderPicker.setOnAction(e -> {
            if (!syncingControls) {
                applyTextBoxStyle("Change text border", b -> b.setBorderColor(toRgba(textBorderPicker.getValue())));
            }
        });
        Button noFill = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No background", () -> {
            textBackgroundPicker.setValue(Color.TRANSPARENT);
            applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(DmProject.TRANSPARENT));
        });
        Button noBorder = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No border", () -> {
            textBorderPicker.setValue(Color.TRANSPARENT);
            applyTextBoxStyle("Change text border", b -> b.setBorderColor(DmProject.TRANSPARENT));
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
                        () -> chooseImageLayers(stage)));

        // Player view
        playerWindowToggle = Icons.toggle(MaterialDesignP.PROJECTOR,
                "Player window on / off (borderless fullscreen on the selected screen)");
        playerWindowToggle.setOnAction(e -> {
            if (playerWindowToggle.isSelected()) {
                openPlayerWindow();
            } else {
                closePlayerWindow();
            }
        });
        freezePlayerButton = Icons.toggle(MaterialDesignS.SNOWFLAKE,
                "Freeze — players keep seeing the current view while you prepare or switch maps");
        freezePlayerButton.setOnAction(e -> {
            setPlayerFrozen(freezePlayerButton.isSelected());
            status(freezePlayerButton.isSelected()
                    ? "Player view frozen. DM viewport can still be moved."
                    : "Player view unfrozen.");
        });
        ToggleButton scaleTest = Icons.toggle(MaterialDesignR.RULER_SQUARE,
                "Show a 1-inch test square on the player screen to check the scale");
        scaleTestToggle = scaleTest;
        scaleTest.setOnAction(e -> {
            if (remoteWorkspaceReplica != null) {
                controlRemotePlayer(RemotePlayerSession.Action.SCALE_TEST, scaleTest.isSelected(), 0);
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
        refreshPlayerScreenSelector();
        playerScreenSelector.setOnAction(e -> {
            if (syncingControls) return;
            rememberSelectedPlayerScreenIndex();
            if (screenInchesSpinner != null) {
                syncingControls = true;
                try {
                    screenInchesSpinner.getValueFactory().setValue(loadScreenDiagonal());
                } finally {
                    syncingControls = false;
                }
            }
        });
        HBox screenRow = row(Icons.icon(MaterialDesignM.MONITOR_SHARE), playerScreenSelector);

        screenInchesSpinner = createDoubleSpinner(diagonalMin(), diagonalMax(), loadScreenDiagonal(), 0.5, 84);
        Icons.tooltip(screenInchesSpinner, "Diagonal of the player screen in inches (used for the 1-inch grid)");
        screenInchesSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!syncingControls && newValue != null) {
                preferences.putDouble(PREF_SCREEN_DIAGONAL_PREFIX + selectedScreenIndex(), newValue);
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
                "Pop the chat out into its own window", this::popOutChat));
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
            button.setOnAction(e -> setMeasureMode(button.isSelected() ? kind : null));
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
            if (chatStage == null) chatView.setShown(chatOpen);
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
        setActiveTool(EditorTool.SELECT);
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

    private void applyLocalApiSettings() {
        if (retainedLocalWorkspace != null || !Tuning.API_ENABLED.get()) {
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
        LocalApiServer server = new LocalApiServer(port, this::handleLocalApi);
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
        stopRemoteSessions();
        if (onlineController != null) {
            onlineController.stop();
        }
        endRemoteReplica();
        endRemoteWorkspace();
        if (remoteSessionWorker != null) {
            remoteSessionWorker.shutdown();
        }
        prefetchGeneration++;
        cancelImageAdds();
        if (adjacentPrefetch != null) {
            adjacentPrefetch.close();
        }
        levelPreviews.close();
        if (localApiServer != null) {
            localApiServer.close();
            localApiServer = null;
        }
        WorkScheduler.shutdownShared();
        LOG.info("Application stopped.");
    }

    private Object handleLocalApi(String path, Map<String, String> query) {
        try {
            if (path.equals("/api/controls")) {
                requireApiParameters(query, Set.of("ids"));
                if (query.containsKey("ids")) {
                    List<String> ids = apiControlIds(query.get("ids"));
                    return FxApiDispatcher.call(() -> controlApi.describe(ids));
                }
                return FxApiDispatcher.call(controlApi::describe);
            }
            if (path.startsWith("/api/controls/") && path.endsWith("/image")) {
                requireApiParameters(query, Set.of("operation"));
                String id = path.substring("/api/controls/".length(), path.length() - "/image".length())
                        .replace('/', '.');
                String operation = query.get("operation");
                if (operation != null && !operation.equals("increment") && !operation.equals("decrement")) {
                    throw new LocalApiServer.ApiException(400,
                            "Key image operation must be 'increment' or 'decrement'.");
                }
                return new LocalApiServer.Binary("image/png",
                        FxApiDispatcher.call(() -> controlApi.keyImage(id, operation)), 60);
            }
            if (path.startsWith("/api/controls/")) {
                String id = path.substring("/api/controls/".length()).replace('/', '.');
                return FxApiDispatcher.call(() -> {
                    ensureApiCanAct();
                    finishNudge();
                    lastInputNanos = System.nanoTime();
                    apiActionRunning = true;
                    try {
                        return controlApi.execute(id, query);
                    } finally {
                        apiActionRunning = false;
                    }
                });
            }
            if (path.equals("/api/character-lights")) {
                requireApiParameters(query, Set.of());
                return FxApiDispatcher.call(() -> state.getProject().getTokens().stream()
                        .filter(token -> token.getActorId() != null && token.getCampaignId() != null
                                && token.getEquipmentLight() != null)
                        .map(this::characterLightApiState).toList());
            }
            if (path.startsWith("/api/character-lights/")) {
                requireApiParameters(query, Set.of("rangeTiles", "color", "brightness", "enabled", "castsShadows",
                        "revealMode", "flicker", "flickerSpeed", "reset"));
                String tokenId = path.substring("/api/character-lights/".length());
                return FxApiDispatcher.call(() -> characterLightApi(tokenId, query));
            }
            if (path.equals("/api/maps")) {
                requireApiParameters(query, Set.of());
                FxApiDispatcher.call(() -> {
                    if (state.isIoBusy()) {
                        throw new LocalApiServer.ApiException(409, "A map file operation is in progress.");
                    }
                    return null;
                });
                return mapLibrary.listApiMaps().stream().map(map -> Map.of(
                        "id", map.id(), "name", map.name(), "multilevel", map.multilevel(),
                        "url", localApiBaseUrl() + "/api/maps/" + map.id() + "/switch")).toList();
            }
            if (path.startsWith("/api/maps/") && path.endsWith("/switch")) {
                requireApiParameters(query, Set.of("level"));
                FxApiDispatcher.call(() -> {
                    if (state.isIoBusy()) {
                        throw new LocalApiServer.ApiException(409, "A map file operation is in progress.");
                    }
                    return null;
                });
                String id = path.substring("/api/maps/".length(), path.length() - "/switch".length());
                try {
                    if (!UUID.fromString(id).toString().equalsIgnoreCase(id)) {
                        throw new IllegalArgumentException("UUID must use its canonical form.");
                    }
                } catch (IllegalArgumentException ex) {
                    throw new LocalApiServer.ApiException(400, "Invalid map UUID.");
                }
                var map = mapLibrary.resolveApiMap(id).orElseThrow(
                        () -> new LocalApiServer.ApiException(404, "Map ID is not in the library."));
                String levelId = null;
                if (query.containsKey("level")) {
                    if (!map.multilevel()) {
                        throw new LocalApiServer.ApiException(400, "Only multilevel maps accept a level index.");
                    }
                    int index;
                    try {
                        index = Integer.parseInt(query.get("level"));
                    } catch (NumberFormatException ex) {
                        throw new LocalApiServer.ApiException(400, "Level index must be an integer.");
                    }
                    MultiLevelManifest manifest = mapLibrary.multiLevels().loadManifest(map.path());
                    if (index < 0 || index >= manifest.getLevels().size()) {
                        throw new LocalApiServer.ApiException(400, "Level index is outside this map's range.");
                    }
                    levelId = manifest.getLevels().get(index).getId();
                }
                String desiredLevel = levelId;
                return FxApiDispatcher.call(() -> {
                    ensureApiCanAct();
                    commitTextEdit();
                    if (state.getProjectFile() == null && hasContent(state.getProject())) {
                        throw new LocalApiServer.ApiException(409, "Save the new map before switching via the API.");
                    }
                    finishNudge();
                    switchToMap(map.path(), desiredLevel);
                    boolean alreadyOpen = openMapFile() != null
                            && map.path().toAbsolutePath().normalize().equals(openMapFile().toAbsolutePath().normalize())
                            && (desiredLevel == null || desiredLevel.equals(state.getCurrentLevelId()));
                    if (!state.isIoBusy() && !alreadyOpen) {
                        throw new LocalApiServer.ApiException(500, "Map switch could not be started; see the DM status bar.");
                    }
                    return Map.of("accepted", true, "id", id, "message",
                            "Map switch requested; loading and any errors are shown in the DM window.");
                });
            }
            if (path.equals("/api/state")) {
                requireApiParameters(query, Set.of());
                AtomicReference<Path> openFile = new AtomicReference<>();
                Map<String, Object> state = FxApiDispatcher.call(() -> {
                    openFile.set(openMapFile());
                    Map<String, Object> values = new LinkedHashMap<>();
                    values.put("busy", this.state.isIoBusy());
                    values.put("map", openMapFile() == null ? "" : MapBrowser.displayName(openMapFile()));
                    values.put("level", this.state.getMultiLevelManifest() == null ? -1 : this.state.getMultiLevelManifest().indexOf(this.state.getCurrentLevelId()));
                    values.put("frozen", frozenPlayerProject != null);
                    return values;
                });
                // Resolved off the JavaFX thread and cached, so polling never scans the library per request.
                state.put("id", apiMapId(openFile.get()));
                return Map.copyOf(state);
            }
            throw new LocalApiServer.ApiException(404, "Unknown API endpoint.");
        } catch (IOException ex) {
            throw new LocalApiServer.ApiException(500, "Map library operation failed: " + ex.getMessage());
        }
    }

    private Map<String, Object> characterLightApiState(DmProject.TokenInstance token) {
        return Map.of("tokenId", token.getId(), "actorId", token.getActorId(), "campaignId", token.getCampaignId(),
                "lightId", token.getEquipmentLight().getId(), "settings",
                dmmt.online.Campaign.ActorLightSettings.from(token.getEquipmentLight(), state.getProject().getMap().getGrid().getPixelsPerCell()));
    }

    private Object characterLightApi(String tokenId, Map<String, String> query) {
        var token = findToken(tokenId);
        if (token == null || token.getEquipmentLight() == null || token.getActorId() == null || token.getCampaignId() == null)
            throw new LocalApiServer.ApiException(404, "Token has no equipped character light.");
        if (query.isEmpty()) return characterLightApiState(token);
        ensureApiCanAct(true);
        var current = dmmt.online.Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                state.getProject().getMap().getGrid().getPixelsPerCell());
        try {
            dmmt.online.Campaign.ActorLightSettings next;
            if (query.containsKey("reset")) {
                if (query.size() != 1 || !"true".equals(query.get("reset")))
                    throw new IllegalArgumentException("Use reset=true alone to restore the equipped weapon's light values.");
                next = null;
            } else {
                next = new dmmt.online.Campaign.ActorLightSettings(
                        characterLightApiNumber(query, "rangeTiles", current.rangeTiles()), query.getOrDefault("color", current.color()),
                        characterLightApiNumber(query, "brightness", current.brightness()),
                        characterLightApiBoolean(query, "enabled", current.enabled()),
                        characterLightApiBoolean(query, "castsShadows", current.castsShadows()),
                        DmProject.RevealMode.valueOf(query.getOrDefault("revealMode", current.revealMode().name())),
                        characterLightApiNumber(query, "flicker", current.flicker()),
                        characterLightApiNumber(query, "flickerSpeed", current.flickerSpeed()));
            }
            setCharacterLight(token.getEquipmentLight().getId(), next, next == null ? "Reset character light" : "Change character light");
            return Map.of("accepted", true, "actorId", token.getActorId(), "campaignId", token.getCampaignId());
        } catch (IllegalArgumentException ex) {
            throw new LocalApiServer.ApiException(400, ex.getMessage());
        } catch (IOException ex) {
            throw new LocalApiServer.ApiException(500, "Could not save the character light: " + ex.getMessage());
        }
    }

    private static double characterLightApiNumber(Map<String, String> query, String key, double current) {
        if (!query.containsKey(key)) return current;
        try {
            return Double.parseDouble(query.get(key));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " must be a number.");
        }
    }

    private static boolean characterLightApiBoolean(Map<String, String> query, String key, boolean current) {
        if (!query.containsKey(key)) return current;
        if (!"true".equals(query.get(key)) && !"false".equals(query.get(key)))
            throw new IllegalArgumentException(key + " must be true or false.");
        return Boolean.parseBoolean(query.get(key));
    }

    private static void requireApiParameters(Map<String, String> query, Set<String> allowed) {
        if (!allowed.containsAll(query.keySet())) {
            throw new LocalApiServer.ApiException(400, "Unsupported query parameter.");
        }
    }

    /**
     * The library UUID of the open map for {@code /api/state} (3.36.1), cached per map file so that polling a
     * map key does not rescan the library. Called on an API worker thread, never on the JavaFX thread.
     */
    private String apiMapId(Path file) {
        if (file == null) {
            apiStateMapFile = null;
            apiStateMapId = "";
            return "";
        }
        if (file.equals(apiStateMapFile)) {
            return apiStateMapId;
        }
        String id;
        try {
            id = mapLibrary.findApiMap(file).map(MapLibraryService.ApiMap::id).orElse("");
        } catch (IOException ex) {
            return "";
        }
        apiStateMapFile = file;
        apiStateMapId = id;
        return id;
    }

    /** Parses the comma-separated {@code ids} filter of batched control discovery (3.36.1). */    private static List<String> apiControlIds(String value) {
        List<String> ids = new ArrayList<>();
        for (String part : value.split(",", -1)) {
            String id = part.trim();
            if (id.isEmpty()) {
                throw new LocalApiServer.ApiException(400, "The ids parameter contains an empty control id.");
            }
            if (!ids.contains(id)) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            throw new LocalApiServer.ApiException(400, "The ids parameter must list at least one control id.");
        }
        if (ids.size() > 128) {
            throw new LocalApiServer.ApiException(400, "At most 128 control ids can be requested at once.");
        }
        return List.copyOf(ids);
    }

    private void ensureApiCanAct() {
        ensureApiCanAct(false);
    }

    private void ensureApiCanAct(boolean allowRemote) {
        if ((!allowRemote && remoteWorkspaceReplica != null) || state.isIoBusy() || apiActionRunning || canvasMouseDown || fogDragging) {
            throw new LocalApiServer.ApiException(409, "A DM operation is in progress.");
        }
        boolean modalDialog = javafx.stage.Window.getWindows().stream()
                .anyMatch(window -> window instanceof Stage stage && stage.isShowing()
                        && stage.getModality() != javafx.stage.Modality.NONE);
        if (modalDialog) {
            throw new LocalApiServer.ApiException(409, "Close the modal DM dialog before sending commands.");
        }
    }

    private void openSettings() {
        LOG.info("Opening the settings window");
        SettingsWindow.show(primaryStage, preferences, () -> {
            LOG.info("Settings applied from the settings window");
            applySectionVisibility();
            applyPlayerGridSetting();
            syncWeatherIndoorsToggle();
            applyApiUrlOptionVisibility();
            applyLocalApiSettings();
            synchronizeAudioControls();
        }, query -> remoteConnectionController == null
                ? java.util.concurrent.CompletableFuture.failedFuture(
                        new java.io.IOException("No connected host is available for folder browsing."))
                : remoteConnectionController.directories(query));
    }

    private void applyApiUrlOptionVisibility() {
        boolean visible = Tuning.API_SHOW_URL_OPTIONS.get();
        if (controlApi != null) {
            controlApi.setUrlOptionsVisible(visible);
        }
        if (mapBrowser != null) {
            mapBrowser.setApiUrlOptionsVisible(visible);
        }
    }

    private void applyPlayerGridSetting() {
        showPlayerGrid = preferences.getBoolean(PREF_PLAYER_SHOW_GRID, false);
        if (playerGridToggle != null) {
            playerGridToggle.setSelected(showPlayerGrid);
        }
        if (gridOpacitySlider != null) {
            boolean wasSyncing = syncingControls;
            syncingControls = true;
            try {
                gridOpacitySlider.setValue(Tuning.GRID_OPACITY.get());
            } finally {
                syncingControls = wasSyncing;
            }
        }
    }

    /**
     * Registers the audio endpoints of the status bar group and the overlay, including one toggle per music
     * category and per sound effect; called again whenever the library changed (3.35.6).
     */
    private void registerAudioApiControls() {
        if (controlApi == null) return;
        if (audioControls == null || !Tuning.AUDIO_ENABLED.get()) {
            controlApi.replaceGroup("audio", Map.of());
            return;
        }
        controlApi.replaceGroup("audio", audioControls.apiControls());
    }

    /** Shows or hides the tabs of the DM controls according to the {@code ui.sections.hidden} setting. */    private void applySectionVisibility() {
        dmControlVisibility.apply(preferences.hiddenControls());
        updateCountdownOverlay();
        updateSelectionControls();
        java.util.Set<String> hidden = preferences.hiddenSections();
        if (tokenBrowserToggle != null) {
            boolean visible = !hidden.contains("tokens") && !preferences.hiddenControls().contains("tokens.browser");
            tokenBrowserToggle.setVisible(visible);
            tokenBrowserToggle.setManaged(visible);
            if (!visible) mapBrowserToggle.setSelected(true);
        }
        if (sessionToggle != null) {
            boolean active = remoteSessionActive();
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
                if ("measure".equals(id) && (measureMode != null || measureDraft != null)) {
                    cancelMeasureDraft();
                    setMeasureMode(null);
                }
            }
        });
        syncDmChat();
        if (compendiumButton != null) {
            boolean hosting = onlineController != null && onlineController.running() && onlineController.campaign() != null;
            boolean visible = hosting && !preferences.hiddenControls().contains("online.compendium");
            compendiumButton.setVisible(visible);
            compendiumButton.setManaged(visible);
            compendiumWindow.syncSession(hosting ? onlineController.server() : null);
            for (var sheet : new ArrayList<>(characterSheets.values()))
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
        if (levelSwitcher != null) {
            levelSwitcher.translateXProperty().bind(javafx.beans.binding.Bindings.when(dock.visibleProperty())
                    .then(dock.widthProperty().add(8)).otherwise(0));
        }
        fit.run();
    }

    private void updateOnlineSidebarVisibility() {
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
    private HBox lightTintSlider() {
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
    private HBox brightCoreSlider() {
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
    private HBox ambientBrightnessSlider() {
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

    private void syncWeatherIndoorsToggle() {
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

    private void chooseImageLayers(Stage stage) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Add image layer");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.webp"));
        applyInitialImportDirectory(chooser);
        List<File> files = chooser.showOpenMultipleDialog(stage);
        if (files == null || files.isEmpty()) {
            return;
        }
        rememberImportDirectory(files.get(0).toPath().getParent());
        for (File file : files) {
            addImageLayerFromFile(file.toPath());
        }
    }

    // ---- Active tool feedback (chip + cursor) ----

    private HBox createToolChip() {
        toolChipIcon = new FontIcon(MaterialDesignC.CURSOR_DEFAULT);
        toolChipLabel = new Label();
        toolChipLabel.getStyleClass().add("tool-chip-label");
        Label hint = new Label("Esc or right-click to exit");
        hint.getStyleClass().add("tool-chip-hint");
        toolChip = new HBox(toolChipIcon, toolChipLabel, hint);
        toolChip.getStyleClass().add("tool-chip");
        toolChip.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        toolChip.setMouseTransparent(true);
        toolChip.setVisible(false);
        return toolChip;
    }

    private void updateToolChip() {
        if (toolChip == null) {
            return;
        }
        if (laserToolActive) {
            toolChipIcon.setIconCode(MaterialDesignL.LASER_POINTER);
            toolChipLabel.setText("Laser pointer");
            toolChip.setVisible(true);
        } else if (pingArmed) {
            toolChipIcon.setIconCode(MaterialDesignC.CROSSHAIRS_GPS);
            toolChipLabel.setText("Ping — click the map");
            toolChip.setVisible(true);
        } else if (measureMode != null) {
            toolChipIcon.setIconCode(MaterialDesignR.RULER);
            toolChipLabel.setText("Measure — drag on the map");
            toolChip.setVisible(true);
        } else if (state.getActiveTool() != EditorTool.SELECT) {
            toolChipIcon.setIconCode(state.getActiveTool().icon());
            toolChipLabel.setText(state.getActiveTool().label());
            toolChip.setVisible(true);
        } else {
            toolChip.setVisible(false);
        }
    }

    private void setLaserToolActive(boolean active) {
        if (active) {
            setPingArmed(false);
            setMeasureMode(null);
            setActiveTool(EditorTool.SELECT);
        }
        laserToolActive = active;
        if (laserToggle != null && laserToggle.isSelected() != active) {
            laserToggle.setSelected(active);
        }
        if (active) {
            status("Laser pointer: move the mouse to point at the map.");
            if (hoverInsideCanvas) {
                addLaserPoint(hoverWorldX, hoverWorldY);
            }
        } else {
            laserTrail.clear();
        }
        updateToolChip();
        updateCanvasCursor();
    }

    private void setPingArmed(boolean armed) {
        if (armed && state.getActiveTool() == EditorTool.WALL_DRAW) {
            draftWall = null;
        }
        if (armed && laserToolActive) {
            setLaserToolActive(false);
        }
        if (armed) {
            setMeasureMode(null);
        }
        pingArmed = armed;
        if (pingToggle != null && pingToggle.isSelected() != armed) {
            pingToggle.setSelected(armed);
        }
        if (armed) {
            status("Ping mode: click the map to ping players.");
        }
        updateToolChip();
        updateCanvasCursor();
    }

    private Cursor toolCursor() {
        if (laserToolActive) {
            return Cursor.CROSSHAIR;
        }
        if (pingArmed) {
            return Icons.cursor(MaterialDesignC.CROSSHAIRS_GPS, 0.5, 0.5);
        }
        if (measureMode != null) {
            return Cursor.CROSSHAIR;
        }
        return switch (state.getActiveTool()) {
            case SELECT -> Cursor.DEFAULT;
            case REVEAL_BRUSH -> Icons.cursor(MaterialDesignE.ERASER, 0.2, 0.82);
            case HIDE_BRUSH -> Icons.cursor(MaterialDesignB.BRUSH, 0.15, 0.85);
            case AOE_BRUSH -> Icons.tipCursor(MaterialDesignB.BRUSH, 0.0, 1.0);
            case AOE_PEN -> Icons.tipCursor(MaterialDesignP.PEN, 0.0, 1.0);
            case AOE_LINE -> Cursor.CROSSHAIR;
            case TEXT, ROOM_LABEL -> Cursor.TEXT;
            case WALL_DRAW, DOOR_DRAW, WINDOW_DRAW -> Icons.tipCursor(MaterialDesignP.PENCIL, 0.0, 1.0);
            case WALL_ERASE -> Icons.cursor(MaterialDesignE.ERASER_VARIANT, 0.2, 0.82);
            case LIGHT_ADD, LIGHT_CANDLE, LIGHT_CAMPFIRE, LIGHT_MAGIC ->
                    Icons.cursor(state.getActiveTool().icon(), 0.5, 0.5);
            default -> Cursor.CROSSHAIR;
        };
    }

    /** Cursor for the current tool, or for what is under the mouse in Select mode. */
    private void updateCanvasCursor() {
        if (dmCanvas == null) {
            return;
        }
        Cursor cursor;
        if (panningDmCamera || draggingLight || draggingLayer || draggingOverlay || draggingText || draggingToken || draggingPlayerViewport
                || draggingGroup) {
            cursor = Cursor.CLOSED_HAND;
        } else if (rotatingToken) {
            cursor = Cursor.CLOSED_HAND;
        } else if (resizingTextHandle >= 0) {
            cursor = textResizeCursor(resizingTextHandle);
        } else if (resizingLayer || resizingOverlay || resizingToken) {
            cursor = Cursor.SE_RESIZE;
        } else if (pingArmed || laserToolActive || measureMode != null || state.getActiveTool() != EditorTool.SELECT) {
            cursor = toolCursor();
        } else {
            cursor = hoverInsideCanvas ? selectHoverCursor(hoverWorldX, hoverWorldY) : Cursor.DEFAULT;
        }
        if (dmCanvas.getCursor() != cursor) {
            dmCanvas.setCursor(cursor);
        }
    }

    private Cursor selectHoverCursor(double worldX, double worldY) {
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        if (isOnPlayerViewportResetButton(worldX, worldY)) {
            return Cursor.HAND;
        }
        if (isOnPlayerViewportTitleBar(worldX, worldY)) {
            return Cursor.MOVE;
        }
        if (onTokenRotationHandle(findToken(state.getSelectedTokenId()), worldX, worldY, zoom)) return Cursor.HAND;
        if (onTokenHandle(findToken(state.getSelectedTokenId()), worldX, worldY, zoom)) return Cursor.SE_RESIZE;
        if (pickToken(worldX, worldY) != null) return Cursor.OPEN_HAND;
        if (renderer.isWallLayerVisible() && pickInteractableBadge(worldX, worldY) != null) {
            return Cursor.HAND;
        }
        if (pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / zoom) != null) {
            return Cursor.HAND;
        }
        if (renderer.isWallLayerVisible() && pickInteractableLine(worldX, worldY) != null) {
            return Cursor.HAND;
        }
        if (state.getProject().isTextLayerVisible()) {
            DmProject.TextBox selectedText = findTextBox(state.getSelectedTextId());
            int handle = selectedText == null ? -1 : pickTextHandle(selectedText, worldX, worldY, zoom);
            if (handle >= 0) {
                return textResizeCursor(handle);
            }
            if (pickTextBox(worldX, worldY) != null) {
                return Cursor.OPEN_HAND;
            }
        }
        if (isOnOverlayHandle(findOverlay(state.getSelectedOverlayId()), worldX, worldY, zoom)) {
            return Cursor.SE_RESIZE;
        }
        if (pickOverlay(worldX, worldY, zoom) != null) {
            return Cursor.OPEN_HAND;
        }
        DmProject.ImageLayer layer = isImageLayerLocked() ? null : pickTopmostLayer(worldX, worldY);
        if (layer != null
                && distance(worldX, worldY, layer.getX() + layer.getWidth(), layer.getY() + layer.getHeight()) < Tuning.LAYER_HANDLE_RADIUS.get() / zoom) {
            return Cursor.SE_RESIZE;
        }
        return layer != null ? Cursor.OPEN_HAND : Cursor.DEFAULT;
    }

    // ---- Map library integration ----

    private VBox createLibrarySidebar() {
        mapBrowser = new MapBrowser(mapLibrary, createBrowserHost(), new RecentMaps(preferences));
        mapBrowser.addAction(createAutoSaveMenu());
        tokenBrowser = new dmmt.ui.TokenBrowser(tokenLibrary, this::tokenDefinitionChanged);
        mapBrowserToggle = new ToggleButton("Maps");
        mapBrowserToggle.setGraphic(Icons.icon(MaterialDesignM.MAP_OUTLINE));
        tokenBrowserToggle = new ToggleButton("Tokens");
        tokenBrowserToggle.setGraphic(Icons.icon(org.kordamp.ikonli.materialdesign2.MaterialDesignA.ACCOUNT_CIRCLE_OUTLINE));
        sessionToggle = new ToggleButton("DM Link");
        sessionToggle.setGraphic(Icons.icon(org.kordamp.ikonli.materialdesign2.MaterialDesignL.LAN_CONNECT));
        sessionToggle.getProperties().put("remote.lifecycle", true);
        sessionPanel = new RemoteSessionPanel(new RemoteSessionPanel.Actions() {
            @Override public RemoteHostingController host() { return remoteHostingController; }
            @Override public RemoteConnectionController client() { return remoteConnectionController; }
            @Override public java.util.concurrent.CompletableFuture<RemoteHostingController.Details> start(
                    RemoteHostingController.Configuration configuration) {
                return startRemoteHosting(configuration);
            }
            @Override public void connect(RemoteConnectionController.Configuration configuration, String code) {
                connectRemoteSession(configuration, code);
            }
            @Override public void disconnect() { disconnectRemoteSession(); }
        }, defaultRemoteSessionStorage(), remoteSessionWorker());
        sessionScroll = new ScrollPane(sessionPanel);
        sessionScroll.setFitToWidth(true);
        sessionScroll.getStyleClass().add("session-scroll");
        sessionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        onlineToggle = new ToggleButton("Online Play");
        onlineToggle.setGraphic(Icons.icon(org.kordamp.ikonli.materialdesign2.MaterialDesignE.EARTH));
        createOnlinePlay();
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
                handleNewMap();
            }

            @Override
            public void newMapIn(Path folder) {
                handleNewMapIn(folder);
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
                handleSave();
            }

            @Override
            public void rotateMap(boolean clockwise) {
                rotateMapInPlace(clockwise);
            }

            @Override
            public void openMap(Path mapFile) {
                openMapFromLibrary(mapFile);
            }

            @Override
            public Path currentMapFile() {
                return openMapFile();
            }

            @Override
            public String currentLevelName() {
                MultiLevelManifest.Level level = currentLevel();
                return level == null ? null : level.getName();
            }

            @Override
            public List<MapBrowser.PlayerLocation> playerLocations() {
                if (!onlineHosted() || state.getProject() == null) return List.of();
                OnlinePlayerMap live = currentOnlineMap();
                List<OnlinePlayerMap> maps = new ArrayList<>();
                if (onlineMapOccupied(live.key(), live.key())) maps.add(live);
                for (ParkedOnlineMap entry : onlinePlayerMaps.values()) maps.add(entry.map);
                List<MapBrowser.PlayerLocation> locations = new ArrayList<>();
                for (OnlinePlayerMap map : maps) {
                    if (map.target() == null) continue;
                    Path file = map.target().manifest() == null ? map.target().file() : map.target().manifest();
                    String names = onlinePlayerMaps.isEmpty() ? "" : onlinePlayerNamesOn(map.key(), live.key());
                    locations.add(new MapBrowser.PlayerLocation(file, map.levelName(), names));
                }
                return locations;
            }

            @Override
            public void importMultiLevelMap(Path suggestedFolder) {
                handleImportMultiLevel(suggestedFolder);
            }

            @Override
            public void mergeIntoMultiLevelMap(List<MapLibraryService.Entry> maps) {
                handleMergeIntoMultiLevel(maps);
            }

            @Override
            public void manageLevels(Path manifestFile) {
                handleManageLevels(manifestFile);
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
                handleDropMapOnMap(dragged, target);
            }

            @Override
            public void dissolveMultiLevel(Path manifestFile) {
                handleDissolveMultiLevel(manifestFile);
            }

            @Override
            public void runLibraryOperation(String busyMessage, Path affectedPath, MapBrowser.LibraryOperation operation,
                                            Consumer<MapLibraryService.Result> onDone) {
                DungeonMasterMapToolApplication.this.runLibraryOperation(busyMessage, affectedPath, operation, onDone);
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
            runLibraryOperation("Updating tags...", affected, () -> {
                tags.updateTags(maps.stream().map(MapLibraryService.Entry::mapFile).toList(),
                        changes.additions(), changes.removals());
                if (affected != null) {
                    liveTags.addAll(tags.readTags(openFile));
                }
                return new MapLibraryService.Result(Map.of(), null);
            }, result -> {
                if (affected != null && state.getProject() == openProject) {
                    boolean clean = !hasUnsavedChanges();
                    state.getProject().getMap().setTags(new ArrayList<>(liveTags));
                    if (clean) {
                        savedFingerprint = fingerprintOrNull(state.getProject());
                    }
                }
                mapBrowser.refresh();
                status("Updated tags for " + (maps.size() == 1 ? maps.getFirst().name() : maps.size() + " maps") + ".");
            });
        });
    }

    private void installDmInteractions() {
        viewportTitleTooltip = Icons.tooltip("Drag the Player view title bar to move the player viewport. "
                + "Hold near a map edge to scroll across the map.");
        dmCanvas.setFocusTraversable(true);
        dmCanvas.setOnKeyPressed(this::handleNudgePressed);
        dmCanvas.setOnKeyReleased(event -> {
            if (nudgeArrowKeys.remove(event.getCode())) {
                event.consume();
                if (nudgeArrowKeys.isEmpty()) {
                    finishNudge();
                }
            }
        });
        dmCanvas.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                finishNudge();
                finishPlayerViewportDrag();
            }
        });
        dmCanvas.sceneProperty().addListener((obs, oldScene, scene) -> {
            if (scene != null) {
                installNudgeFocusListener(scene);
                installRoomPreviewKeyFilter(scene);
            }
        });
        if (dmCanvas.getScene() != null) {
            installNudgeFocusListener(dmCanvas.getScene());
            installRoomPreviewKeyFilter(dmCanvas.getScene());
        }
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.ANY, event ->
                roomHidePreview = event.isShiftDown());
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            finishNudge();
            canvasMouseDown = true;
        });
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event ->
                canvasMouseDown = event.isPrimaryButtonDown() || event.isSecondaryButtonDown() || event.isMiddleButtonDown());
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            if (measureMode == null || state.getProject() == null || onlineController == null || onlineController.server() == null
                    || event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            if (!onlineController.server().isPublished(onlineController.mapKey())) {
                status("Go to a map online players are on before using online measurements.");
                event.consume();
                return;
            }
            dmCanvas.requestFocus();
            var camera = state.getProject().getViews().getDmCamera();
            var point = renderer.screenToWorld(event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(), camera);
            var deleteHit = dmmt.ui.OnlineMeasurementOverlay.pickDelete(onlineController.server().measurements(),
                    point.x(), point.y(), camera.getZoom());
            if (deleteHit != null) {
                onlineController.server().dmMeasurement(deleteHit, true);
            } else {
                measureDraft = new dmmt.online.OnlineMeasurement("dm-" + java.util.UUID.randomUUID(), "dm", measureMode,
                        point.x(), point.y(), point.x(), point.y(), toHex(measureColorPicker.getValue()));
                measureDraftPublished = false;
                measureLastSend = 0;
                measurementMapKey = onlineController.mapKey();
            }
            event.consume();
            renderDm();
        });
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, event -> {
            if (measureDraft == null) return;
            event.consume();
            if (onlineController == null || onlineController.server() == null
                    || !java.util.Objects.equals(measurementMapKey, onlineController.mapKey())) {
                cancelMeasureDraft();
                return;
            }
            var point = renderer.screenToWorld(event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(),
                    state.getProject().getViews().getDmCamera());
            measureDraft = new dmmt.online.OnlineMeasurement(measureDraft.id(), "dm", measureDraft.kind(),
                    measureDraft.x1(), measureDraft.y1(), point.x(), point.y(), measureDraft.color());
            long now = System.currentTimeMillis();
            if (now - measureLastSend >= 100) {
                measureLastSend = now;
                measureDraftPublished = onlineController.server().dmMeasurementUpsert(measureDraft);
            }
            renderDm();
        });
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event -> {
            if (measureDraft == null || event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            event.consume();
            var draft = measureDraft;
            measureDraft = null;
            if (onlineController != null && onlineController.server() != null
                    && java.util.Objects.equals(measurementMapKey, onlineController.mapKey())
                    && !onlineController.server().dmMeasurementUpsert(draft)) {
                status("Measurement limit reached; delete old measurements.");
            }
            renderDm();
        });
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            if (state.getProject() == null || state.getActiveTool() != EditorTool.SELECT || measureMode != null || onlineController == null
                    || onlineController.server() == null
                    || !onlineController.server().isPublished(onlineController.mapKey())) return;
            var camera = state.getProject().getViews().getDmCamera();
            var point = renderer.screenToWorld(event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(), camera);
            var deleteHit = dmmt.ui.OnlineMeasurementOverlay.pickDelete(onlineController.server().measurements(),
                    point.x(), point.y(), camera.getZoom());
            if (deleteHit != null && event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                onlineController.server().dmMeasurement(deleteHit, true);
                state.setSelectedMeasurementId(null);
                event.consume();
                renderDm();
                return;
            }
            var hit = dmmt.ui.OnlineMeasurementOverlay.pick(onlineController.server().measurements(),
                    point.x(), point.y(), 10 / camera.getZoom());
            state.setSelectedMeasurementId(hit == null ? null : hit.id());
            if (hit == null) return;
            dmCanvas.requestFocus();
            if (event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            measurementDrag = hit;
            measurementStartX = point.x(); measurementStartY = point.y();
            measurementMapKey = onlineController.mapKey();
            event.consume();
            renderDm();
        });
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, event -> {
            if (measurementDrag == null) return;
            if (onlineController != null && onlineController.server() != null
                    && java.util.Objects.equals(measurementMapKey, onlineController.mapKey())) {
                var point = renderer.screenToWorld(event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(),
                        state.getProject().getViews().getDmCamera());
                onlineController.server().dmMeasurement(measurementDrag.translate(point.x() - measurementStartX,
                        point.y() - measurementStartY), false);
                renderDm();
            }
            event.consume();
        });
        dmCanvas.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event -> {
            if (measurementDrag != null) {
                measurementDrag = null;
                event.consume();
            }
        });
        dmCanvas.setOnDragOver(event -> {
            Dragboard board = event.getDragboard();
            if (board.hasContent(dmmt.ui.TokenBrowser.TOKEN)
                    || board.hasContent(dmmt.ui.OnlinePlayPanel.ACTOR) && state.getProject() != null
                    || board.hasFiles() && board.getFiles().stream().anyMatch(this::isImageFile)) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });

        dmCanvas.setOnDragDropped(event -> {
            Dragboard board = event.getDragboard();
            boolean success = false;
            if (board.hasContent(dmmt.ui.OnlinePlayPanel.ACTOR) && onlinePanel != null && state.getProject() != null) {
                dmmt.online.Campaign campaign = onlinePanel.selectedCampaign();
                dmmt.online.Campaign.Actor actor = onlinePanel.actorForDrop((String) board.getContent(dmmt.ui.OnlinePlayPanel.ACTOR));
                if (campaign != null && actor != null) {
                    var world = renderer.screenToWorld(event.getX(), event.getY(), dmCanvas.getWidth(),
                            dmCanvas.getHeight(), state.getProject().getViews().getDmCamera());
                    placeCampaignActor(campaign, actor, world.x(), world.y());
                    success = true;
                }
            } else if (board.hasContent(dmmt.ui.TokenBrowser.TOKEN)) {
                DmProject.TokenDefinition definition = tokenBrowser.resolveDefinition((String) board.getContent(dmmt.ui.TokenBrowser.TOKEN));
                if (definition != null) {
                    var world = renderer.screenToWorld(event.getX(), event.getY(), dmCanvas.getWidth(),
                            dmCanvas.getHeight(), state.getProject().getViews().getDmCamera());
                    addToken(definition, world.x(), world.y());
                    success = true;
                } else {
                    status("The token no longer exists in the library.");
                }
            } else if (board.hasFiles()) {
                for (File file : board.getFiles()) {
                    if (isImageFile(file)) {
                        addImageLayerFromFile(file.toPath());
                        success = true;
                    }
                }
            }
            event.setDropCompleted(success);
            event.consume();
        });

        dmCanvas.setOnScroll(event -> {
            finishNudge();
            if (event.isControlDown()) {
                if (event.getDeltaY() != 0 && playerZoomSlider != null) {
                    double delta = Math.log(Tuning.PLAYER_ZOOM_WHEEL_FACTOR.get()) / Math.log(2);
                    double oldStep = playerZoomSlider.getValue();
                    CanvasMapRenderer.WorldRect box = getPlayerViewportRect();
                    CanvasMapRenderer.WorldPoint cursor = renderer.screenToWorld(
                            event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(),
                            state.getProject().getViews().getDmCamera());
                    playerZoomSlider.setValue(oldStep + (event.getDeltaY() > 0 ? delta : -delta));
                    double ratio = Math.pow(2, oldStep - playerZoomSlider.getValue());
                    boolean inside = box != null && cursor.x() >= box.x() && cursor.x() <= box.x() + box.width()
                            && cursor.y() >= box.y() && cursor.y() <= box.y() + box.height();
                    if (inside) {
                        // Keep the world point under the cursor at the same spot inside the box.
                        DmProject.CameraState playerCamera = state.getProject().getViews().getPlayerCamera();
                        double anchoredX = cursor.x() + (playerCamera.getX() - cursor.x()) * ratio;
                        double anchoredY = cursor.y() + (playerCamera.getY() - cursor.y()) * ratio;
                        // When zooming in, also pull the box centre towards the cursor so the target ends up centred.
                        double pull = ratio < 1 ? Tuning.PLAYER_ZOOM_CURSOR_PULL.get() : 0;
                        playerCamera.setX(anchoredX + (cursor.x() - anchoredX) * pull);
                        playerCamera.setY(anchoredY + (cursor.y() - anchoredY) * pull);
                    }
                }
                return;
            }
            if (event.isAltDown()) {
                event.consume();
                if (event.getDeltaY() == 0 || fogDragging
                        || draftOverlay != null || pingArmed || laserActive || laserToolActive) {
                    return;
                }
                if (state.getActiveTool() == EditorTool.SELECT) {
                    if (interactionInProgress() || draggingGroup || marqueeActive) {
                        return;
                    }
                    java.util.List<String> ids = selectedLightIds();
                    if (ids.isEmpty()) {
                        return;
                    }
                    double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
                    java.util.List<DmProject.LightSource> before = new java.util.ArrayList<>();
                    java.util.List<DmProject.LightSource> after = new java.util.ArrayList<>();
                    double minRadius = Double.POSITIVE_INFINITY;
                    double maxRadius = Double.NEGATIVE_INFINITY;
                    for (String id : ids) {
                        DmProject.LightSource light = findLightById(id);
                        double radius = Math.max(cell, light.getRange() + Math.copySign(cell, event.getDeltaY()));
                        minRadius = Math.min(minRadius, radius);
                        maxRadius = Math.max(maxRadius, radius);
                        if (!same(radius, light.getRange())) {
                            before.add(cloneLight(light));
                            DmProject.LightSource changed = cloneLight(light);
                            changed.setRange(radius);
                            after.add(changed);
                        }
                    }
                    if (!after.isEmpty()) {
                        editorHistory.executeWithFog("Change light range",
                                () -> after.forEach(this::applyLightState),
                                () -> before.forEach(this::applyLightState));
                        status("Change light range.");
                    }
                    updateHover(event.getX(), event.getY());
                    String label = ids.size() == 1
                            ? String.format(Locale.ROOT, "Light radius: %.1f tiles", minRadius / cell)
                            : String.format(Locale.ROOT, "Light radii: %.1f-%.1f tiles (%d lights)",
                                    minRadius / cell, maxRadius / cell, ids.size());
                    showSizeLabel(label, event.getX(), event.getY());
                    renderDm();
                    return;
                }
                if (!state.getActiveTool().supportsBrushSize()) {
                    return;
                }
                double size = Math.round((brushSize.get() + Math.copySign(0.1, event.getDeltaY())) * 1e10) / 1e10;
                brushSize.set(clamp(size, Math.min(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()),
                        Math.max(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get())));
                updateHover(event.getX(), event.getY());
                showSizeLabel(String.format(Locale.ROOT, "Brush: %.1f tiles", brushSize.get()),
                        event.getX(), event.getY());
                renderDm();
                return;
            }
            DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
            DmProject.TokenInstance selectedToken = findToken(state.getSelectedTokenId());
            CanvasMapRenderer.WorldPoint wheelPoint = renderer.screenToWorld(
                    event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(), camera);
            if (!event.isShiftDown() && state.getActiveTool() == EditorTool.SELECT && state.getGroupKeys().isEmpty()
                    && !pingArmed && !laserActive && !laserToolActive && selectedToken != null
                    && dmmt.render.TokenGeometry.contains(state.getProject(), selectedToken, wheelPoint.x(), wheelPoint.y())) {
                event.consume();
                if (event.getDeltaY() != 0 && !interactionInProgress() && !draggingGroup && !marqueeActive) {
                    changeToken(selectedToken.getId(), "Rotate token",
                            token -> token.setRotationDeg(dmmt.render.TokenGeometry.normalizeDegrees(
                                    token.getRotationDeg() + event.getDeltaY() / 4.0)));
                    renderDm();
                }
                return;
            }
            double wheel = Tuning.DM_ZOOM_WHEEL_FACTOR.get();
            double factor = event.getDeltaY() > 0 ? wheel : 1 / wheel;
            double newZoom = clamp(camera.getZoom() * factor, Math.min(Tuning.DM_ZOOM_MIN.get(), Tuning.DM_ZOOM_MAX.get()),
                    Math.max(Tuning.DM_ZOOM_MIN.get(), Tuning.DM_ZOOM_MAX.get()));
            CanvasMapRenderer.WorldPoint before = renderer.screenToWorld(
                    event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(), camera);
            camera.setZoom(newZoom);
            CanvasMapRenderer.WorldPoint after = renderer.screenToWorld(
                    event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(), camera);
            camera.setX(camera.getX() + (before.x() - after.x()));
            camera.setY(camera.getY() + (before.y() - after.y()));
            if (state.getActiveTool() == EditorTool.WALL_DRAW) {
                updateHover(event.getX(), event.getY());
            }
        });

        dmCanvas.setOnMouseMoved(event -> {
            String previousPortal = hoveredInteractableId();
            updateHover(event.getX(), event.getY());
            showViewportTitleTooltip(state.getActiveTool() == EditorTool.SELECT
                    && isOnPlayerViewportTitleBar(hoverWorldX, hoverWorldY));
            brushLabelCursorX = event.getX();
            brushLabelCursorY = event.getY();
            positionBrushSizeLabel();
            if (laserToolActive) {
                addLaserPoint(hoverWorldX, hoverWorldY);
            }
            updateCanvasCursor();
            mapHoverChanged(previousPortal);
        });
        dmCanvas.setOnMouseExited(event -> {
            String previousPortal = hoveredInteractableId();
            showViewportTitleTooltip(false);
            hoverInsideCanvas = false;
            geometryPreviewHover = false;
            roomPreview = null;
            hideBrushSizeLabel();
            if (laserToolActive && !event.isPrimaryButtonDown()) {
                laserTrail.clear();
            }
            dmHoverPending = true;
            mapHoverChanged(previousPortal);
        });

        // Runs after the press/release handlers below have updated the drag state.
        dmCanvas.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            // Take keyboard focus away from the map tree so Delete/F2 act on the canvas selection.
            dmCanvas.requestFocus();
            Platform.runLater(this::updateCanvasCursor);
        });
        dmCanvas.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_RELEASED, event -> Platform.runLater(this::updateCanvasCursor));

        dmCanvas.setOnMousePressed(event -> {
            if (onlinePanel != null) onlinePanel.partyDock().closeUnlessPinned();
            hideBrushSizeLabel();
            commitTextEdit();
            lastMouseX = event.getX();
            lastMouseY = event.getY();
            DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
            CanvasMapRenderer.WorldPoint world = renderer.screenToWorld(
                    event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(), camera);

            if (event.getButton() == MouseButton.SECONDARY) {
                finishPlayerViewportDrag();
                rightClickCancelCandidate = pingArmed || laserToolActive || measureMode != null || state.getActiveTool() != EditorTool.SELECT;
                rightPressScreenX = event.getX();
                rightPressScreenY = event.getY();
                DmProject.TokenInstance token = rightClickCancelCandidate ? null : pickToken(world.x(), world.y());
                if (token != null) {
                    clearGroup();
                    clearSingleSelection();
                    state.setSelectedTokenId(token.getId());
                    showTokenContextMenu(token, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.Interactable portal = rightClickCancelCandidate ? null : pickInteractableForClick(world.x(), world.y());
                if (portal != null) {
                    showInteractableContextMenu(portal, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.LightSource light = rightClickCancelCandidate ? null : pickNearestLight(world.x(), world.y(), Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, camera.getZoom()));
                if (light != null) {
                    state.setSelectedTokenId(null);
                    state.setSelectedLight(light);
                    state.setSelectedLayer(null);
                    showLightContextMenu(light, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.TextBox textBox = rightClickCancelCandidate ? null : pickTextBox(world.x(), world.y());
                if (textBox != null) {
                    state.setSelectedTokenId(null);
                    state.setSelectedTextId(textBox.getId());
                    state.setSelectedOverlayId(null);
                    state.setSelectedLayer(null);
                    state.setSelectedLight(null);
                    syncTextControls(textBox);
                    showTextContextMenu(textBox, event.getScreenX(), event.getScreenY());
                    return;
                }
                DmProject.OverlayShape shape = rightClickCancelCandidate ? null : pickOverlay(world.x(), world.y(), camera.getZoom());
                if (shape != null) {
                    state.setSelectedTokenId(null);
                    state.setSelectedOverlayId(shape.getId());
                    state.setSelectedLayer(null);
                    state.setSelectedLight(null);
                    syncOverlayControls(shape);
                    showOverlayContextMenu(shape, event.getScreenX(), event.getScreenY());
                    return;
                }
                panningDmCamera = true;
                startCameraX = camera.getX();
                startCameraY = camera.getY();
                return;
            }

            if (event.getButton() == MouseButton.MIDDLE) {
                laserActive = true;
                addLaserPoint(world.x(), world.y());
                return;
            }

            if (event.getButton() != MouseButton.PRIMARY) {
                return;
            }

            if (laserToolActive) {
                addLaserPoint(world.x(), world.y());
                return;
            }

            if (pingArmed) {
                addPing(world.x(), world.y());
                setPingArmed(false);
                status("Ping placed.");
                return;
            }

            if (state.getActiveTool().isLightPlaceTool()) {
                LightPreset preset = LightPreset.forTool(state.getActiveTool());
                addLightAt(world.x(), world.y(), preset);
                setActiveTool(EditorTool.SELECT);
                String name = state.getActiveTool() == EditorTool.LIGHT_ADD ? "torch" : state.getActiveTool().label().toLowerCase(Locale.ROOT);
                status("Added " + name + ". Drag it to move; right-click for range, flicker, color and fog reveal.");
                return;
            }

            if (state.getActiveTool() == EditorTool.REVEAL_ROOM) {
                revealRoomAt(world.x(), world.y(), !event.isShiftDown());
                return;
            }
            if (state.getActiveTool() == EditorTool.ROOM_LABEL) {
                placeRoomLabel(world.x(), world.y());
                return;
            }

            if (state.getActiveTool().isFogTool()) {
                if (!state.getProject().getFog().isEnabled()) {
                    status("Fog is off. Turn fog on to edit it.");
                    return;
                }
                FogMask mask = state.getProject().getFog().getMask();
                if (mask == null) {
                    return;
                }
                fogDragging = true;
                fogDragStartWorldX = world.x();
                fogDragStartWorldY = world.y();
                fogLastWorldX = world.x();
                fogLastWorldY = world.y();
                fogCurrentWorldX = world.x();
                fogCurrentWorldY = world.y();
                fogBeforeSnapshot = mask.snapshot();
                if (!state.getActiveTool().rect()) {
                    mask.applyCircle(world.x(), world.y(), brushRadiusWorld(), state.getActiveTool().reveal());
                }
                return;
            }

            if (state.getActiveTool().isAoeTool()) {
                beginOverlayDraw(world.x(), world.y());
                return;
            }

            if (state.getActiveTool() == EditorTool.TEXT) {
                pressWithTextTool(world.x(), world.y());
                return;
            }

            if (state.getActiveTool() == EditorTool.WALL_DRAW) {
                updateHover(event.getX(), event.getY());
                placeWallPoint(world.x(), world.y(), event.isShiftDown());
                return;
            }

            if (state.getActiveTool().isSegmentDrawTool()) {
                pressedPortalSuggestion = event.isShiftDown() ? null
                        : suggestPortalOnWall(world.x(), world.y(), camera.getZoom());
                double[] p = snapWallPoint(world.x(), world.y(), event.isShiftDown());
                draftWall = DmProject.WallSegment.builder().x1(p[0]).y1(p[1]).x2(p[0]).y2(p[1]).build();
                return;
            }

            if (state.getActiveTool() == EditorTool.WALL_ERASE) {
                eraseWallAt(world.x(), world.y(), camera.getZoom());
                return;
            }

            // The viewport grab bar sits on top of everything else, like a window title bar.
            if (isOnPlayerViewportResetButton(world.x(), world.y())) {
                resetPlayerZoom();
                return;
            }
            if (isOnPlayerViewportTitleBar(world.x(), world.y())) {
                CanvasMapRenderer.WorldRect playerRect = getPlayerViewportRect();
                draggingPlayerViewport = true;
                viewportDragSceneX = event.getSceneX();
                viewportDragSceneY = event.getSceneY();
                viewportScrollNanos = 0;
                showViewportTitleTooltip(false);
                viewportDragOffsetX = world.x() - playerRect.x();
                viewportDragOffsetY = world.y() - playerRect.y();
                startPlayerCameraX = state.getProject().getViews().getPlayerCamera().getX();
                startPlayerCameraY = state.getProject().getViews().getPlayerCamera().getY();
                return;
            }

            DmProject.Interactable door = pickInteractableForClick(world.x(), world.y());
            if (door != null) {
                // Debounce only mouse switch chatter (a few ms); real human double-clicks toggle twice.
                long nowNanos = System.nanoTime();
                boolean chatter = door.getId() != null && door.getId().equals(lastDoorToggleId)
                        && nowNanos - lastDoorToggleNanos < (Tuning.DOOR_DEBOUNCE_MS.get() * 1_000_000L);
                if (!chatter) {
                    toggleInteractable(door);
                    lastDoorToggleId = door.getId();
                    lastDoorToggleNanos = nowNanos;
                }
                return;
            }

            if (pressGroupSelection(world.x(), world.y(), camera.getZoom(), event.isControlDown())) {
                return;
            }

            DmProject.TokenInstance tokenHandle = findToken(state.getSelectedTokenId());
            boolean handle = onTokenHandle(tokenHandle, world.x(), world.y(), camera.getZoom());
            boolean rotationHandle = onTokenRotationHandle(tokenHandle, world.x(), world.y(), camera.getZoom());
            DmProject.TokenInstance token = handle || rotationHandle ? tokenHandle : pickToken(world.x(), world.y());
            if (token != null) {
                if (state.getActiveTool() == EditorTool.SELECT && !handle && !rotationHandle
                        && event.getClickCount() == 2 && isAdversary(token)) {
                    clearSingleSelection();
                    state.setSelectedTokenId(token.getId());
                    openAdversaryStatblock(token.getId());
                    event.consume();
                    return;
                }
                if (state.getActiveTool() == EditorTool.SELECT && !handle && !rotationHandle
                        && event.getClickCount() == 2 && token.getActorId() != null) {
                    var campaign = onlineController == null ? null : onlineController.campaign();
                    if (campaign != null && campaign.getId().equals(token.getCampaignId())) {
                        var actor = campaign.actor(token.getActorId());
                        if (actor != null && campaign.player(actor.getOwnerId()) != null) {
                            clearSingleSelection();
                            state.setSelectedTokenId(token.getId());
                            openCharacterSheet(campaign, actor);
                            event.consume();
                            return;
                        }
                    }
                }
                clearSingleSelection();
                state.setSelectedTokenId(token.getId());
                tokenDragBefore = cloneToken(token);
                tokenDragFogBefore = token.getLight() == null && token.getEquipmentLight() == null ? null : editorHistory.snapshotFog();
                tokenPressX = world.x();
                tokenPressY = world.y();
                draggingToken = !handle && !rotationHandle;
                resizingToken = handle;
                rotatingToken = rotationHandle;
                return;
            }
            state.setSelectedTokenId(null);

            state.setSelectedLight(pickNearestLight(world.x(), world.y(), Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, camera.getZoom())));
            if (state.getSelectedLight() != null) {
                draggingLight = true;
                dragOffsetX = world.x() - state.getSelectedLight().getX();
                dragOffsetY = world.y() - state.getSelectedLight().getY();
                startLightX = state.getSelectedLight().getX();
                startLightY = state.getSelectedLight().getY();
                lightDragFogBefore = editorHistory.snapshotFog();
                state.setSelectedLayer(null);
                state.setSelectedOverlayId(null);
                state.setSelectedTextId(null);
                return;
            }

            if (pressTextWithSelectTool(world.x(), world.y(), camera.getZoom(), event.getClickCount())) {
                return;
            }
            state.setSelectedTextId(null);

            DmProject.OverlayShape handleOverlay = findOverlay(state.getSelectedOverlayId());
            if (isOnOverlayHandle(handleOverlay, world.x(), world.y(), camera.getZoom())) {
                state.setSelectedLayer(null);
                state.setSelectedLight(null);
                resizingOverlay = true;
                overlayDragBefore = cloneOverlay(handleOverlay);
                return;
            }

            DmProject.OverlayShape hitOverlay = pickOverlay(world.x(), world.y(), camera.getZoom());
            if (hitOverlay != null) {
                state.setSelectedOverlayId(hitOverlay.getId());
                state.setSelectedLayer(null);
                state.setSelectedLight(null);
                draggingOverlay = true;
                overlayDragBefore = cloneOverlay(hitOverlay);
                overlayLastX = world.x();
                overlayLastY = world.y();
                syncOverlayControls(hitOverlay);
                return;
            }
            state.setSelectedOverlayId(null);

            state.setSelectedLayer(isImageLayerLocked() ? null : pickTopmostLayer(world.x(), world.y()));
            if (state.getSelectedLayer() == null) {
                return;
            }
            state.setSelectedLight(null);
            startLayerX = state.getSelectedLayer().getX();
            startLayerY = state.getSelectedLayer().getY();
            startLayerWidth = state.getSelectedLayer().getWidth();
            startLayerHeight = state.getSelectedLayer().getHeight();

            double handleX = state.getSelectedLayer().getX() + state.getSelectedLayer().getWidth();
            double handleY = state.getSelectedLayer().getY() + state.getSelectedLayer().getHeight();
            double handleDistance = distance(world.x(), world.y(), handleX, handleY);
            if (handleDistance < Tuning.LAYER_HANDLE_RADIUS.get() / Math.max(0.01, camera.getZoom())) {
                resizingLayer = true;
            } else {
                draggingLayer = true;
                dragOffsetX = world.x() - state.getSelectedLayer().getX();
                dragOffsetY = world.y() - state.getSelectedLayer().getY();
            }
        });

        dmCanvas.setOnMouseDragged(event -> {
            if (draggingPlayerViewport) {
                if (!event.isPrimaryButtonDown()) {
                    finishPlayerViewportDrag();
                    return;
                }
                viewportDragSceneX = event.getSceneX();
                viewportDragSceneY = event.getSceneY();
                if (playerViewportScrollVelocity().magnitude() == 0) {
                    viewportScrollNanos = 0;
                }
                movePlayerViewportToCursor(event.getX(), event.getY());
                return;
            }
            updateHover(event.getX(), event.getY());
            DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
            CanvasMapRenderer.WorldPoint world = renderer.screenToWorld(
                    event.getX(), event.getY(), dmCanvas.getWidth(), dmCanvas.getHeight(), camera);

            if (laserToolActive && !panningDmCamera) {
                addLaserPoint(world.x(), world.y());
                return;
            }

            if (laserActive) {
                if (event.isMiddleButtonDown()) {
                    addLaserPoint(world.x(), world.y());
                }
                return;
            }

            if (panningDmCamera) {
                double dxScreen = event.getX() - lastMouseX;
                double dyScreen = event.getY() - lastMouseY;
                camera.setX(camera.getX() - dxScreen / camera.getZoom());
                camera.setY(camera.getY() - dyScreen / camera.getZoom());
                lastMouseX = event.getX();
                lastMouseY = event.getY();
                return;
            }

            if (marqueeActive) {
                marqueeCurrentX = world.x();
                marqueeCurrentY = world.y();
                return;
            }

            if (draggingGroup) {
                if (state.getGroupKeys().stream().anyMatch(k -> k.startsWith("token:"))) {
                    double[] anchor = groupStartPositions.entrySet().stream()
                            .filter(entry -> entry.getKey().startsWith("token:")).findFirst().orElseThrow().getValue();
                    double dx = snapToken(anchor[0] + world.x() - groupPressX, event.isShiftDown()) - anchor[0];
                    double dy = snapToken(anchor[1] + world.y() - groupPressY, event.isShiftDown()) - anchor[1];
                    groupStartPositions.forEach((key, position) -> moveGroupItemTo(key, position[0] + dx, position[1] + dy));
                } else {
                    moveGroupBy(world.x() - groupLastX, world.y() - groupLastY);
                    groupLastX = world.x();
                    groupLastY = world.y();
                }
                return;
            }

            if (draggingToken || resizingToken || rotatingToken) {
                DmProject.TokenInstance moving = findToken(state.getSelectedTokenId());
                if (moving != null && tokenDragBefore != null) {
                    if (draggingToken) {
                        moving.setX(snapToken(tokenDragBefore.getX() + world.x() - tokenPressX, event.isShiftDown()));
                        moving.setY(snapToken(tokenDragBefore.getY() + world.y() - tokenPressY, event.isShiftDown()));
                    } else if (rotatingToken) {
                        double angle = Math.atan2(world.y() - moving.getY(), world.x() - moving.getX());
                        double start = Math.atan2(tokenPressY - moving.getY(), tokenPressX - moving.getX());
                        if (distance(world.x(), world.y(), moving.getX(), moving.getY()) > 0.001) {
                            moving.setRotationDeg(dmmt.render.TokenGeometry.normalizeDegrees(
                                    tokenDragBefore.getRotationDeg() + Math.toDegrees(angle - start)));
                        }
                    } else {
                        var local = dmmt.render.TokenGeometry.toLocal(moving, world.x(), world.y());
                        double radius = Math.max(Math.abs(local.getX()), Math.abs(local.getY()));
                        moving.setSizeTiles(Math.max(.5, Math.round(radius * 4 / state.getProject().getMap().getGrid().getPixelsPerCell()) / 2.0));
                    }
                }
                return;
            }

            if (fogDragging) {
                FogMask mask = state.getProject().getFog().getMask();
                fogCurrentWorldX = world.x();
                fogCurrentWorldY = world.y();
                if (mask != null && !state.getActiveTool().rect()) {
                    paintBrushSegment(mask, fogLastWorldX, fogLastWorldY, world.x(), world.y());
                }
                fogLastWorldX = world.x();
                fogLastWorldY = world.y();
                return;
            }

            if (draftOverlay != null) {
                updateOverlayDraw(world.x(), world.y());
                return;
            }

            if (draftWall != null) {
                if (state.getActiveTool() == EditorTool.WALL_DRAW) {
                    return;
                }
                double[] p = snapWallPoint(world.x(), world.y(), event.isShiftDown());
                draftWall.setX2(p[0]);
                draftWall.setY2(p[1]);
                return;
            }

            if (draftText != null) {
                updateTextDraft(world.x(), world.y());
                return;
            }

            if (draggingText) {
                DmProject.TextBox moving = findTextBox(state.getSelectedTextId());
                if (moving != null) {
                    if (!same(world.x(), textLastX) || !same(world.y(), textLastY)) {
                        moving.setRoomLabelAnchored(false);
                    }
                    moving.setX(moving.getX() + world.x() - textLastX);
                    moving.setY(moving.getY() + world.y() - textLastY);
                }
                textLastX = world.x();
                textLastY = world.y();
                return;
            }

            if (resizingTextHandle >= 0) {
                DmProject.TextBox resizing = findTextBox(state.getSelectedTextId());
                if (resizing != null && textDragBefore != null) {
                    resizeText(resizing, textDragBefore, resizingTextHandle, world.x(), world.y());
                }
                return;
            }

            if (draggingOverlay) {
                DmProject.OverlayShape moving = findOverlay(state.getSelectedOverlayId());
                if (moving != null) {
                    translateOverlay(moving, world.x() - overlayLastX, world.y() - overlayLastY);
                }
                overlayLastX = world.x();
                overlayLastY = world.y();
                return;
            }

            if (resizingOverlay) {
                DmProject.OverlayShape resizing = findOverlay(state.getSelectedOverlayId());
                if (resizing != null && overlayDragBefore != null) {
                    resizeOverlay(resizing, overlayDragBefore, world.x(), world.y());
                }
                return;
            }

            if (state.getSelectedLight() != null && draggingLight) {
                state.getSelectedLight().setX(world.x() - dragOffsetX);
                state.getSelectedLight().setY(world.y() - dragOffsetY);
                return;
            }

            if (state.getSelectedLayer() == null) {
                return;
            }
            if (draggingLayer) {
                state.getSelectedLayer().setX(snapLayer(world.x() - dragOffsetX));
                state.getSelectedLayer().setY(snapLayer(world.y() - dragOffsetY));
            } else if (resizingLayer) {
                state.getSelectedLayer().setWidth(Math.max(16, snapLayer(world.x()) - state.getSelectedLayer().getX()));
                state.getSelectedLayer().setHeight(Math.max(16, snapLayer(world.y()) - state.getSelectedLayer().getY()));
            }
        });

        dmCanvas.setOnMouseReleased(event -> {
            if (state.getActiveTool() == EditorTool.WALL_DRAW) {
                updateHover(event.getX(), event.getY());
            }
            if (event.getButton() == MouseButton.PRIMARY) {
                finishPlayerViewportDrag();
            }
            if (event.getButton() == MouseButton.MIDDLE) {
                laserActive = false;
                return;
            }
            if (event.getButton() == MouseButton.SECONDARY && rightClickCancelCandidate) {
                rightClickCancelCandidate = false;
                if (panningDmCamera && Math.hypot(event.getX() - rightPressScreenX, event.getY() - rightPressScreenY)
                        <= Tuning.RIGHT_CLICK_MAX_MOVE.get()) {
                    DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
                    camera.setX(startCameraX);
                    camera.setY(startCameraY);
                    panningDmCamera = false;
                    cancelActiveTool();
                    return;
                }
            }
            if (marqueeActive) {
                marqueeActive = false;
                selectInMarquee();
                return;
            }
            if (draggingGroup) {
                finishGroupDrag();
                return;
            }

            if (panningDmCamera) {
                DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
                if (!same(startCameraX, camera.getX()) || !same(startCameraY, camera.getY())) {
                    double beforeX = startCameraX;
                    double beforeY = startCameraY;
                    double afterX = camera.getX();
                    double afterY = camera.getY();
                    editorHistory.execute(
                            "Pan DM camera",
                            () -> {
                                camera.setX(afterX);
                                camera.setY(afterY);
                            },
                            () -> {
                                camera.setX(beforeX);
                                camera.setY(beforeY);
                            }
                    );
                }
            }

            if (fogDragging) {
                fogDragging = false;
                FogMask mask = state.getProject().getFog().getMask();
                if (mask != null && fogBeforeSnapshot != null) {
                    if (state.getActiveTool().rect()) {
                        mask.applyRect(
                                Math.min(fogDragStartWorldX, fogCurrentWorldX),
                                Math.min(fogDragStartWorldY, fogCurrentWorldY),
                                Math.abs(fogCurrentWorldX - fogDragStartWorldX),
                                Math.abs(fogCurrentWorldY - fogDragStartWorldY),
                                state.getActiveTool().reveal());
                    }
                    FogMask.Snapshot before = fogBeforeSnapshot;
                    FogMask.Snapshot after = mask.snapshot();
                    if (!before.sameBits(after)) {
                        String label = state.getActiveTool().reveal() ? "Reveal fog" : "Hide fog";
                        editorHistory.record(label, () -> editorHistory.restoreFog(after), () -> editorHistory.restoreFog(before));
                    }
                }
                fogBeforeSnapshot = null;
                return;
            }

            if (draftOverlay != null) {
                finishOverlayDraw();
                return;
            }

            if (draftWall != null && state.getActiveTool() != EditorTool.WALL_DRAW) {
                finishWallDraw();
                return;
            }

            if (draftText != null) {
                finishTextDraft();
                return;
            }

            if (draggingToken || resizingToken || rotatingToken) {
                finishTokenDrag();
                return;
            }

            if (draggingText || resizingTextHandle >= 0) {
                DmProject.TextBox changed = findTextBox(state.getSelectedTextId());
                if (changed != null && textDragBefore != null && !textDragBefore.equals(changed)) {
                    recordTextChange(draggingText ? "Move text" : "Resize text", changed.getId(), textDragBefore, cloneText(changed));
                }
                draggingText = false;
                resizingTextHandle = -1;
                textDragBefore = null;
                return;
            }

            if (draggingOverlay) {
                DmProject.OverlayShape moved = findOverlay(state.getSelectedOverlayId());
                if (moved != null && overlayDragBefore != null
                        && (!same(moved.getX(), overlayDragBefore.getX()) || !same(moved.getY(), overlayDragBefore.getY())
                        || !moved.getPoints().equals(overlayDragBefore.getPoints()))) {
                    recordOverlayChange("Move effect", moved.getId(), overlayDragBefore, cloneOverlay(moved));
                }
                draggingOverlay = false;
                overlayDragBefore = null;
                return;
            }

            if (resizingOverlay) {
                DmProject.OverlayShape resized = findOverlay(state.getSelectedOverlayId());
                if (resized != null && overlayDragBefore != null && !overlayDragBefore.equals(resized)) {
                    recordOverlayChange("Resize effect", resized.getId(), overlayDragBefore, cloneOverlay(resized));
                }
                resizingOverlay = false;
                overlayDragBefore = null;
                return;
            }

            if (draggingLight && state.getSelectedLight() != null) {
                if (!same(startLightX, state.getSelectedLight().getX()) || !same(startLightY, state.getSelectedLight().getY())) {
                    String lightId = state.getSelectedLight().getId();
                    double beforeX = startLightX;
                    double beforeY = startLightY;
                    double afterX = state.getSelectedLight().getX();
                    double afterY = state.getSelectedLight().getY();
                    editorHistory.recordWithFog(
                            "Move light",
                            lightDragFogBefore,
                            () -> {
                                DmProject.LightSource light = findLightById(lightId);
                                if (light != null) {
                                    light.setX(afterX);
                                    light.setY(afterY);
                                }
                            },
                            () -> {
                                DmProject.LightSource light = findLightById(lightId);
                                if (light != null) {
                                    light.setX(beforeX);
                                    light.setY(beforeY);
                                }
                            }
                    );
                }
                lightDragFogBefore = null;
            }

            if (state.getSelectedLayer() != null && (draggingLayer || resizingLayer)) {
                if (!same(startLayerX, state.getSelectedLayer().getX())
                        || !same(startLayerY, state.getSelectedLayer().getY())
                        || !same(startLayerWidth, state.getSelectedLayer().getWidth())
                        || !same(startLayerHeight, state.getSelectedLayer().getHeight())) {
                    String layerId = state.getSelectedLayer().getId();
                    double beforeX = startLayerX;
                    double beforeY = startLayerY;
                    double beforeW = startLayerWidth;
                    double beforeH = startLayerHeight;
                    double afterX = state.getSelectedLayer().getX();
                    double afterY = state.getSelectedLayer().getY();
                    double afterW = state.getSelectedLayer().getWidth();
                    double afterH = state.getSelectedLayer().getHeight();
                    editorHistory.execute(
                            "Edit image layer",
                            () -> applyLayerBounds(layerId, afterX, afterY, afterW, afterH),
                            () -> applyLayerBounds(layerId, beforeX, beforeY, beforeW, beforeH)
                    );
                }
            }

            draggingLayer = false;
            resizingLayer = false;
            draggingLight = false;
            panningDmCamera = false;
            draggingPlayerViewport = false;
            fogDragging = false;
            fogBeforeSnapshot = null;
        });
    }

    private void openPlayerWindow() {
        if (remoteWorkspaceReplica != null) {
            controlRemotePlayer(RemotePlayerSession.Action.WINDOW, true, 0);
            return;
        }
        refreshPlayerScreenSelector();
        if (playerStage != null) {
            LOG.debug("Player window already open; bringing it to the front.");
            playerStage.toFront();
            return;
        }
        LOG.info("Opening player window.");
        playerBaseCanvas = new Canvas(1280, 720);
        playerTokenCanvas = new Canvas(1280, 720);
        playerTokenState = new CanvasMapRenderer.TokenLayerState();
        lastPlayerLayerRenderer = null;
        playerBaseCanvas.setMouseTransparent(true);
        playerFloorEffectsCanvas = new Canvas(1280, 720);
        playerBaseState = new CanvasMapRenderer.BaseLayerState();
        playerBrightCoreCanvas = new Canvas(1280, 720);
        playerBrightCoreCanvas.setMouseTransparent(true);
        playerBrightCoreCanvas.setBlendMode(BlendMode.ADD);
        playerAmbientCanvas = new Canvas(1280, 720);
        playerAmbientCanvas.setMouseTransparent(true);
        playerAmbientCanvas.setBlendMode(BlendMode.MULTIPLY);
        playerCanvas = new Canvas(1280, 720);
        playerWeatherCanvas = new Canvas(1280, 720);
        playerLightningCanvas = new Canvas(1280, 720);
        playerForegroundCanvas = new Canvas(1280, 720);
        playerFogMaskCanvas = new Canvas(1280, 720);
        playerFogMaskCanvas.setMouseTransparent(true);
        playerFogCanvas = new Canvas(1280, 720);
        playerFogCanvas.setMouseTransparent(true);
        StackPane root = new StackPane(playerBaseCanvas, playerFloorEffectsCanvas, playerTokenCanvas, playerBrightCoreCanvas, playerAmbientCanvas,
                playerCanvas, playerLightningCanvas, playerWeatherCanvas, playerForegroundCanvas,
                playerFogMaskCanvas, playerFogCanvas);
        for (Canvas layer : List.of(playerFloorEffectsCanvas, playerTokenCanvas, playerWeatherCanvas, playerLightningCanvas, playerForegroundCanvas)) {
            layer.setMouseTransparent(true);
            layer.widthProperty().bind(root.widthProperty());
            layer.heightProperty().bind(root.heightProperty());
        }
        playerBaseCanvas.widthProperty().bind(root.widthProperty());
        playerBaseCanvas.heightProperty().bind(root.heightProperty());
        playerBrightCoreCanvas.widthProperty().bind(root.widthProperty());
        playerBrightCoreCanvas.heightProperty().bind(root.heightProperty());
        playerAmbientCanvas.widthProperty().bind(root.widthProperty());
        playerAmbientCanvas.heightProperty().bind(root.heightProperty());
        playerCanvas.widthProperty().bind(root.widthProperty());
        playerCanvas.heightProperty().bind(root.heightProperty());
        playerFogMaskCanvas.widthProperty().bind(root.widthProperty());
        playerFogMaskCanvas.heightProperty().bind(root.heightProperty());
        playerFogCanvas.widthProperty().bind(root.widthProperty());
        playerFogCanvas.heightProperty().bind(root.heightProperty());
        playerTransition = new PlayerViewTransition(root);
        Scene scene = new Scene(root, 1280, 720, Color.BLACK);

        playerStage = new Stage(StageStyle.UNDECORATED);
        playerStage.setTitle("Player View");
        playerStage.getIcons().setAll(Icons.playerWindowIcons());
        playerStage.setScene(scene);
        playerStage.setOnHidden(event -> {
            finishPlayerViewportDrag();
            playerTransition.cancel();
            playerTransition = null;
            playerStage = null;
            playerCanvas = null;
            playerWeatherCanvas = null;
            playerLightningCanvas = null;
            playerForegroundCanvas = null;
            playerBaseCanvas = null;
            playerTokenCanvas = null;
            playerTokenState = new CanvasMapRenderer.TokenLayerState();
            playerBrightCoreCanvas = null;
            playerAmbientCanvas = null;
            playerFogMaskCanvas = null;
            playerFogCanvas = null;
            if (remotePlayerHost != null) remotePlayerHost.outputChanged();
            syncPlayerWindowToggle();
            updatePlayerOutputStatus();
        });

        Screen target = resolveSelectedPlayerScreen();
        Rectangle2D bounds = target.getBounds();
        playerStage.setX(bounds.getMinX());
        playerStage.setY(bounds.getMinY());
        playerStage.setWidth(bounds.getWidth());
        playerStage.setHeight(bounds.getHeight());
        playerStage.show();
        if (remotePlayerHost != null) remotePlayerHost.outputChanged();
        boolean windowsIntegrationReady = WindowsPlayerWindow.configure(playerStage);
        syncPlayerWindowToggle();
        updatePlayerOutputStatus();
        status(windowsIntegrationReady ? "Player window opened."
                : "Player window opened, but Windows taskbar/Peek integration failed; see error output.");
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

    private void ensureHandoutWindow(Stage owner) {
        if (handoutWindow == null) {
            handoutWindow = new HandoutWindow(owner, appIcons(), this::playerOutputVisible,
                    this::handoutsChanged, this::handoutsChanged,
                    remoteWorkspaceReplica != null ? null : remoteHandoutLibrary != null
                            ? remoteHandoutLibrary.store() : RecentHandouts.open(preferences.getFile()));
            if (remoteWorkspaceReplica != null) {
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

    private void syncPlayerWindowToggle() {
        if (handoutWindow != null) {
            if (remoteHandoutLink == null) handoutWindow.playerWindowChanged();
            else handoutWindow.refreshPlayerAvailability();
        }
        if (playerWindowToggle != null) {
            playerWindowToggle.setSelected(playerOutputVisible());
        }
        updatePlayerOutputStatus();
    }

    private void closePlayerWindow() {
        if (remoteWorkspaceReplica != null && !stopping) {
            finishPlayerViewportDrag();
            controlRemotePlayer(RemotePlayerSession.Action.WINDOW, false, 0);
            return;
        }
        finishPlayerViewportDrag();
        if (playerStage != null) {
            LOG.info("Closing player window.");
            playerStage.close();
            playerStage = null;
            playerCanvas = null;
            playerWeatherCanvas = null;
            playerLightningCanvas = null;
            playerForegroundCanvas = null;
            playerBaseCanvas = null;
            playerTokenCanvas = null;
            playerTokenState = new CanvasMapRenderer.TokenLayerState();
            playerBrightCoreCanvas = null;
            playerAmbientCanvas = null;
            playerFogMaskCanvas = null;
            playerFogCanvas = null;
            if (remotePlayerHost != null) remotePlayerHost.outputChanged();
        }
        syncPlayerWindowToggle();
    }

    private void addLaserPoint(double worldX, double worldY) {
        laserTrail.add(new CanvasMapRenderer.LaserPoint(worldX, worldY, System.currentTimeMillis()));
    }

    private RemotePlayerSession.Output remotePlayerOutput() {
        return remotePlayerLink == null || remotePlayerLink.state() == null
                || !java.util.Objects.equals(remoteDisplayedContext, remotePlayerLink.state().contextId())
                ? null : remotePlayerLink.state().output();
    }

    private boolean playerOutputVisible() {
        return remoteWorkspaceReplica == null ? playerStage != null
                : remotePlayerOutput() != null && remotePlayerOutput().visible();
    }

    private void controlRemotePlayer(RemotePlayerSession.Action action, boolean enabled, int screenIndex) {
        if (remotePlayerLink == null) status("The host player-output controls are not available yet.");
        else remotePlayerLink.control(action, enabled, screenIndex);
        syncPlayerWindowToggle();
        if (scaleTestToggle != null) scaleTestToggle.setSelected(
                remotePlayerOutput() != null && remotePlayerOutput().scaleTest());
        refreshPlayerScreenSelector();
    }

    private void displayRemotePlayer(RemotePlayerSession.State state) {
        showScaleTestSquare = state.output().scaleTest();
        syncPlayerWindowToggle();
        refreshPlayerScreenSelector();
        if (scaleTestToggle != null) scaleTestToggle.setSelected(showScaleTestSquare);
        if (screenInchesSpinner != null) {
            boolean wasSyncing = syncingControls;
            syncingControls = true;
            try {
                screenInchesSpinner.getValueFactory().setValue(loadScreenDiagonal());
            } finally {
                syncingControls = wasSyncing;
            }
        }
    }

    private RemotePlayerSession.Output capturePlayerOutput() {
        var screens = Screen.getScreens();
        var monitors = screens.stream().map(screen -> {
            var bounds = screen.getBounds();
            String label = "Screen " + (screens.indexOf(screen) + 1) + " (" + (int) bounds.getWidth()
                    + "x" + (int) bounds.getHeight() + " at " + (int) bounds.getMinX() + "," + (int) bounds.getMinY() + ")";
            return new RemotePlayerSession.Monitor(label, Math.max(1, bounds.getWidth()), Math.max(1, bounds.getHeight()),
                    validScale(screen.getOutputScaleX()), validScale(screen.getOutputScaleY()),
                    screen.getDpi() > 0 && screen.getDpi() <= 10_000 ? screen.getDpi() : 96);
        }).toList();
        return new RemotePlayerSession.Output(playerStage != null, showScaleTestSquare,
                playerCanvas == null ? 0 : playerCanvas.getWidth(), playerCanvas == null ? 0 : playerCanvas.getHeight(),
                Math.clamp(selectedScreenIndex(), 0, monitors.size() - 1), monitors);
    }

    private static double validScale(double scale) {
        return scale > 0 && scale <= 32 ? scale : 1;
    }

    private RemotePlayerSession.Point localLaserPoint() {
        if (!(laserActive || laserToolActive) || !hoverInsideCanvas || laserTrail.isEmpty()) return null;
        var point = laserTrail.getLast();
        return new RemotePlayerSession.Point(point.x(), point.y());
    }

    private void receiveRemotePointer(RemotePlayerSession.Pointer pointer) {
        long now = System.currentTimeMillis();
        if (!java.util.Objects.equals(remotePointerContext, pointer.contextId())) remoteLaserTrail.clear();
        remotePointerContext = pointer.contextId();
        remoteLaserActive = pointer.laser() != null;
        remoteLaserReceivedMillis = now;
        if (pointer.contextId() == null) remoteLaserTrail.clear();
        if (pointer.laser() != null) {
            if (remoteLaserTrail.size() >= 256) remoteLaserTrail.removeFirst();
            remoteLaserTrail.add(new CanvasMapRenderer.LaserPoint(pointer.laser().x(), pointer.laser().y(), now));
        }
        for (var ping : pointer.pings()) {
            if (state.getProject().getActivePings().size() >= 256) state.getProject().getActivePings().removeFirst();
            state.getProject().getActivePings().add(DmProject.PingEvent.builder().x(ping.point().x()).y(ping.point().y())
                    .createdAtMillis(now).durationMillis(ping.remainingMillis()).build());
        }
        if (remoteLaserActive || !pointer.pings().isEmpty()) lastInputNanos = System.nanoTime();
    }

    /** Drops expired trail points; while the button is held the newest point stays so the dot remains visible. */
    private void pruneLaserTrail() {
        long now = System.currentTimeMillis();
        if (!remoteLaserTrail.isEmpty()) {
            if (now - remoteLaserReceivedMillis > 500) remoteLaserActive = false;
            var remoteHead = remoteLaserActive ? remoteLaserTrail.getLast() : null;
            remoteLaserTrail.removeIf(p -> p != remoteHead && now - p.millis() > CanvasMapRenderer.laserTrailMillis());
        }
        if ((laserActive || laserToolActive) && !laserTrail.isEmpty()) {
            CanvasMapRenderer.LaserPoint last = laserTrail.getLast();
            if (now - last.millis() > 50) {
                laserTrail.set(laserTrail.size() - 1,
                        new CanvasMapRenderer.LaserPoint(last.x(), last.y(), now));
            }
        }
        laserTrail.removeIf(p -> now - p.millis() > CanvasMapRenderer.laserTrailMillis());
    }

    private void drawLaser(GraphicsContext gc, Canvas canvas, DmProject.CameraState camera, double dotRadius) {
        if (!remoteLaserTrail.isEmpty()) {
            renderer.drawLaser(gc, remoteLaserTrail, remoteLaserActive, dotRadius,
                    canvas.getWidth(), canvas.getHeight(), camera);
        }
        if (!laserTrail.isEmpty()) {
            renderer.drawLaser(gc, laserTrail, laserActive || laserToolActive, dotRadius,
                    canvas.getWidth(), canvas.getHeight(), camera);
        }
    }

    private void renderDm() {
        renderer.beginWeatherFrame();
        if (nudgeStartPositions != null && !nudgeStartPositions.keySet().equals(selectedMovementKeys())) {
            finishNudge();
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
        updateEffectStyleControls();
        updateSelectionControls();
        renderDmPointerOverlay();
        updateTextEditorPlacement();
        FrameProfiler.lap("dm tools/ui", toolsStart);
    }

    private void renderDmPointerOverlay() {
        dmHoverPending = false;
        pruneLaserTrail();
        long now = System.currentTimeMillis();
        state.getProject().getActivePings().removeIf(p -> now - p.getCreatedAtMillis() > p.getDurationMillis());
        String hoveredPortal = hoveredInteractableId();
        CanvasMapRenderer.WorldRect viewport = getPlayerViewportRect();
        var camera = state.getProject().getViews().getDmCamera();
        // Store hashes, not mutable model objects, so in-place edits invalidate retained decorations.
        List<?> key = java.util.Arrays.asList(dmFogCanvas, state.getProject(), dmFogCanvas.getWidth(), dmFogCanvas.getHeight(),
                camera.getX(), camera.getY(), camera.getZoom(), state.getProject().getMap().getGrid().getPixelsPerCell(),
                state.getProject().getLighting().getLights().hashCode(), state.getProject().getInteractables().hashCode(),
                renderer.isWallLayerVisible(), hoveredPortal, viewport, state.getProject().getViews().getPlayerZoomStep(),
                state.getSelectedLight() == null ? null : state.getSelectedLight().getId(),
                java.util.Objects.hashCode(state.getSelectedLayer()), isImageLayerLocked(),
                java.util.Objects.hashCode(findOverlay(state.getSelectedOverlayId())),
                java.util.Objects.hashCode(findTextBox(state.getSelectedTextId())), editingTextId, state.getProject().isTextLayerVisible(),
                java.util.Objects.hashCode(findToken(state.getSelectedTokenId())), List.copyOf(state.getGroupKeys()),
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
        if (measureDraft != null) {
            var draftId = measureDraft.id();
            var withDraft = new java.util.ArrayList<>(onlineMeasurements.stream().filter(m -> !m.id().equals(draftId)).toList());
            withDraft.add(measureDraft);
            onlineMeasurements = withDraft;
        }
        key = java.util.Arrays.asList(key, onlineMeasurements, state.getSelectedMeasurementId());
        boolean dynamic = state.getActiveTool() != EditorTool.SELECT || resizingToken || rotatingToken || draftOverlay != null || draftWall != null
                || draftText != null || fogDragging || marqueeActive || !laserTrail.isEmpty() || !remoteLaserTrail.isEmpty()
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
        drawLaser(fogGc, dmFogCanvas, state.getProject().getViews().getDmCamera(), Tuning.LASER_DM_DOT.get());
        drawSelectionHandle(fogGc);
        drawOverlaySelection(fogGc);
        drawTextSelection(fogGc);
        drawTokenSelection(fogGc);
        drawGroupSelection(fogGc);
        drawToolPreview(fogGc);
        dmmt.ui.OnlineMeasurementOverlay.draw(fogGc, onlineMeasurements, camera,
                dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getMap().getGrid().getPixelsPerCell(), state.getSelectedMeasurementId());
        editorHistory.feedback().draw(fogGc, dmCanvas.getWidth(), dmCanvas.getHeight(),
                state.getProject().getViews().getDmCamera(), System.nanoTime());
    }

    private void renderPlayer() {
        if (playerCanvas == null || playerStage == null) {
            return;
        }
        GraphicsContext gc = playerCanvas.getGraphicsContext2D();
        if (handoutWindow != null && handoutWindow.isShownToPlayers()) {
            playerTransition.cancel();
            renderer.invalidatePlayerLayerCaches();
            playerRenderer.invalidatePlayerLayerCaches();
            for (Canvas layer : List.of(playerBaseCanvas, playerFloorEffectsCanvas, playerTokenCanvas, playerWeatherCanvas, playerLightningCanvas,
                    playerForegroundCanvas, playerFogMaskCanvas, playerFogCanvas, playerBrightCoreCanvas, playerAmbientCanvas)) {
                layer.setVisible(false);
            }
            playerCanvas.setVisible(true);
            gc.setFill(Color.BLACK);
            gc.fillRect(0, 0, playerCanvas.getWidth(), playerCanvas.getHeight());
            HandoutWindow.drawBoard(gc, handoutWindow.getImages(), handoutWindow.getRotation(),
                    playerCanvas.getWidth(), playerCanvas.getHeight(), handoutWindow.isMirrored());
            return;
        }
        boolean frozen = frozenPlayerProject != null;
        playerBaseCanvas.setVisible(true);
        DmProject shown = frozen ? frozenPlayerProject : state.getProject();
        CanvasMapRenderer playerView = frozen ? playerRenderer : renderer;
        if (lastPlayerLayerRenderer != playerView) {
            playerView.invalidatePlayerLayerCaches();
            lastPlayerLayerRenderer = playerView;
        }
        playerView.beginWeatherFrame();
        playerView.renderBase(playerBaseCanvas.getGraphicsContext2D(), playerBaseState, shown,
                frozen ? frozenPlayerProjectFile : state.getProjectFile(), playerCanvas.getWidth(), playerCanvas.getHeight(),
                getEffectivePlayerCamera(), showPlayerGrid
                        ? CanvasMapRenderer.GridMode.OVERLAY : CanvasMapRenderer.GridMode.HIDDEN);
        playerView.renderFloorEffectsLayer(playerFloorEffectsCanvas.getGraphicsContext2D(), shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        playerView.renderTokenLayer(playerTokenCanvas.getGraphicsContext2D(), playerTokenState, shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        long section = FrameProfiler.start();
        playerView.renderBrightCore(playerBrightCoreCanvas.getGraphicsContext2D(), shown, playerCanvas.getWidth(),
                playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        FrameProfiler.lap("player bright-core", section);
        section = FrameProfiler.start();
        playerView.renderAmbientLight(playerAmbientCanvas.getGraphicsContext2D(), shown, playerCanvas.getWidth(),
                playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        FrameProfiler.lap("player ambient/light-map", section);
        playerView.renderEffectsLayer(gc, shown, playerCanvas.getWidth(), playerCanvas.getHeight(),
                getEffectivePlayerCamera(), true);
        section = FrameProfiler.start();
        playerView.renderWeatherLayer(playerWeatherCanvas, playerLightningCanvas, shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        FrameProfiler.lap("player weather", section);
        playerView.renderForegroundLayer(playerForegroundCanvas.getGraphicsContext2D(), shown,
                playerCanvas.getWidth(), playerCanvas.getHeight(), getEffectivePlayerCamera(), true);
        section = FrameProfiler.start();
        playerView.renderFogMaskLayer(
                playerFogMaskCanvas.getGraphicsContext2D(),
                shown,
                playerFogMaskCanvas.getWidth(),
                playerFogMaskCanvas.getHeight(),
                getEffectivePlayerCamera(),
                true
        );
        FrameProfiler.lap("player fog", section);
        long pointerTime = System.currentTimeMillis();
        shown.getActivePings().removeIf(p -> pointerTime - p.getCreatedAtMillis() > p.getDurationMillis());
        boolean pointers = showScaleTestSquare || (!frozen && (!laserTrail.isEmpty() || !remoteLaserTrail.isEmpty()))
                || !shown.getActivePings().isEmpty();
        if (pointers || playerFogCanvas.isVisible()) {
            playerView.renderFogOverlayLayer(
                    playerFogCanvas.getGraphicsContext2D(), shown,
                    playerFogCanvas.getWidth(), playerFogCanvas.getHeight(),
                    getEffectivePlayerCamera(), true, null, null, null);
            if (!frozen) {
                drawLaser(playerFogCanvas.getGraphicsContext2D(), playerFogCanvas, getEffectivePlayerCamera(),
                        Math.max(Tuning.LASER_PLAYER_DOT_MIN.get(), Tuning.LASER_PLAYER_DOT_INCHES.get() * playerPixelsPerInch()));
            }
            if (showScaleTestSquare) {
                drawScaleTestSquare(playerFogCanvas.getGraphicsContext2D());
            }
        }
        playerFogCanvas.setVisible(pointers);
        playerTransition.frameRendered();
    }

    private void capturePlayerTransition() {
        if (playerTransition != null && (handoutWindow == null || !handoutWindow.isShownToPlayers())) {
            playerTransition.capture();
            lastInputNanos = System.nanoTime();
        }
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

    private DmProject freshProject() {
        DmProject fresh = DmProject.builder().build();
        fresh.getMap().setSourceType("custom");
        return fresh;
    }

    private boolean hasContent(DmProject candidate) {
        return !candidate.getImageLayers().isEmpty()
                || !candidate.getWalls().isEmpty()
                || !candidate.getLighting().getLights().isEmpty()
                || !candidate.getOverlays().isEmpty()
                || !candidate.getTextBoxes().isEmpty()
                || !candidate.getTokens().isEmpty()
                || (candidate.getMap().getImagePath() != null && !candidate.getMap().getImagePath().isBlank());
    }

    /**
     * Runs {@code next} once the current map may be left: saved maps are saved automatically, unsaved new maps
     * with content ask whether to save them into the library first.
     */
    private void leaveCurrentMap(Runnable next) {
        if (state.getProjectFile() != null) {
            saveCurrentThen(next);
            return;
        }
        if (!hasContent(state.getProject())) {
            next.run();
            return;
        }
        switch (Dialogs.askSaveChanges(primaryStage, "Save the new map first?",
                "This map has not been saved yet. Save it to your map library before leaving it?")) {
            case SAVE -> saveNewMap(next);
            case DISCARD -> next.run();
            case CANCEL -> {
            }
        }
    }

    private void handleNewMap() {
        if (remoteWorkspaceReplica != null) {
            mapBrowser.remoteNewMap();
            return;
        }
        leaveCurrentMap(() -> {
            switchProject(freshProject(), null);
            status("New empty map. Drop images onto it to build it, then save with Ctrl+S.");
        });
    }

    private void handleNewMapIn(Path folder) {
        if (remoteWorkspaceReplica != null) {
            mapBrowser.remoteNewMap();
            return;
        }
        String folderName = folder.equals(mapLibrary.getRoot()) ? "Library" : folder.getFileName().toString();
        Optional<String> name = Dialogs.askText(primaryStage, "New map", "Create an empty map in \"" + folderName + "\"",
                MaterialDesignM.MAP_PLUS, "Create", "New map", text -> {
                    try {
                        mapLibrary.newMapFile(folder, text);
                        return null;
                    } catch (IOException ex) {
                        return ex.getMessage();
                    }
                });
        if (name.isEmpty()) {
            return;
        }
        leaveCurrentMap(() -> runInBackground("Creating map...", "Could not create the map: ", () -> {
            Path file = mapLibrary.newMapFile(folder, name.get());
            DmProject fresh = freshProject();
            new FogService().ensureMask(fresh);
            projectService.save(file, fresh);
            return new LoadedProject(fresh, file);
        }, loaded -> {
            switchProject(loaded.project(), loaded.file());
            mapBrowser.refresh();
            mapBrowser.select(loaded.file());
            status("Created " + MapBrowser.displayName(loaded.file()) + ". Drop images onto it to build the map.");
        }));
    }

    private void handleExportMaps(List<MapLibraryService.Entry> maps) {
        if (remoteWorkspaceReplica != null) {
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
        runLibraryOperation("Exporting maps...", affected, () -> {
            exporter.export(maps, exportTarget);
            return new MapLibraryService.Result(Map.of(), null);
        }, result -> status("Exported " + (maps.size() == 1 ? maps.getFirst().name() : maps.size() + " maps")
                + " to " + exportTarget.getFileName() + "."));
    }

    private void handleImportDd2vtt(Path suggestedFolder) {
        if (remoteWorkspaceReplica != null) {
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
        leaveCurrentMap(() -> {
            if (state.isIoBusy()) {
                status("Still working on the previous file operation.");
                return;
            }
            ImagePyramidStore.Viewport dm = imageViewport(dmBaseCanvas);
            ImagePyramidStore.Viewport player = imageViewport(playerBaseCanvas);
            setMapLoading(true, "Importing " + sourceName + "...");
            runInBackground("Importing " + sourceName + "...", "Import failed: ", () -> {
                Path targetPath = mapLibrary.newMapFile(target.folder(), target.name());
                Path projectDir = targetPath.getParent();
                Files.createDirectories(projectDir);
                try {
                    DmProject imported = dd2vttImportService.importToProject(sourcePath, projectDir);
                    new MapTagService(mapLibrary, projectService).applyKnownTags(imported, sourcePath);
                    projectService.save(targetPath, imported);
                    return prepareLoadedProject(imported, targetPath, null, dm, player);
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
                    setMapLoading(false, null);
                }
            }, ex -> setMapLoading(false, null));
        });
    }

    /**
     * Compares {@code sources} against the library's original file names (see {@link DuplicateCheckService}) and,
     * if any match, applies {@code import.duplicateBehavior}: {@code always}/{@code never} silently keep/drop every
     * duplicate, {@code ask} (default) shows {@link DuplicateMapsDialog} to decide which of them to still import.
     * Returns the filtered list (non-duplicates are always kept), or {@code null} if the user cancelled the whole
     * import.
     */
    private List<Path> filterOutDuplicates(javafx.stage.Window owner, List<Path> sources) {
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
        if (remoteWorkspaceReplica != null) {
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

    private void openMapFromLibrary(Path file) {
        Path open = openMapFile();
        if (open != null && file.toAbsolutePath().normalize().equals(open.toAbsolutePath().normalize())) {
            status("That map is already open.");
            return;
        }
        if (apiActionRunning) {
            commitTextEdit();
            if (state.getProjectFile() == null && hasContent(state.getProject())) {
                throw new LocalApiServer.ApiException(409, "Save the new map before switching via the API.");
            }
        }
        if (state.getProjectFile() == null && hasContent(state.getProject())) {
            switch (Dialogs.askSaveChanges(primaryStage, "Save the new map first?",
                    "This map has not been saved yet. Save it to your map library before opening another one?")) {
                case SAVE -> saveNewMap(() -> switchToMap(file));
                case DISCARD -> switchToMap(file);
                case CANCEL -> {
                }
            }
            return;
        }
        switchToMap(file);
        if (apiActionRunning && !state.isIoBusy()) {
            throw new LocalApiServer.ApiException(500, "Map switch could not be started; see the DM status bar.");
        }
    }

    private void handleSave() {
        finishNudge();
        if (remoteWorkspaceReplica != null) {
            commitTextEdit();
            if (remoteSaveLink == null) {
                status("The host save service is unavailable.");
            } else if (remoteWorkspaceReplica.accepted() == null) {
                status("Wait for the host map to synchronize before saving.");
            } else if (remoteSaveQueued || remoteSaveLink.busy()) {
                status("A host save is already pending; wait for its acknowledgement.");
            } else {
                remoteSaveQueued = true;
                remoteSaveContext = remoteWorkspaceReplica.accepted().contextId();
                status("Waiting for completed edits to be accepted before saving on host A.");
                flushReplicaCommit();
                flushRemoteSave();
            }
            return;
        }
        if (state.getProjectFile() == null) {
            saveNewMap(null);
        } else {
            saveCurrentThen(null);
        }
    }

    private void flushRemoteSave() {
        if (!remoteSaveQueued || remoteSaveLink == null || !remoteEditsReady()
                || remoteWorkspaceGestureInProgress() || remoteEditLabel != null) return;
        remoteSaveQueued = false;
        if (remoteSaveContext != null && !remoteSaveContext.equals(remoteWorkspaceReplica.accepted().contextId())) {
            status("The host switched maps. The queued save was cancelled.");
            return;
        }
        remoteSaveLink.save(remoteWorkspaceReplica.accepted(), this::chooseRemoteSaveDestination);
    }

    private RemoteSaveLink.Destination chooseRemoteSaveDestination(RemoteSaves.Target target) {
        var dialog = new javafx.scene.control.Dialog<RemoteSaveLink.Destination>();
        dialog.initOwner(primaryStage);
        dialog.setTitle("Save map on host A");
        var name = new TextField("New map");
        name.setId("remote-save-name");
        var folder = new TextField(target.libraryFolder());
        folder.setId("remote-save-folder");
        var browse = new Button("Browse host");
        browse.setOnAction(event -> dmmt.ui.RemoteDirectoryWindow.show(dialog.getDialogPane().getScene().getWindow(),
                query -> remoteConnectionController == null
                        ? java.util.concurrent.CompletableFuture.failedFuture(new IOException("Host folder browsing is unavailable."))
                        : remoteConnectionController.directories(query),
                selected -> { if (dialog.isShowing()) folder.setText(selected); }));
        dialog.getDialogPane().setContent(new VBox(10,
                new Label("Name and destination in A's map library. Nothing is saved on this PC."),
                new Label("Map name"), name, new Label("Host library folder"), new HBox(8, folder, browse)));
        var save = new javafx.scene.control.ButtonType("Save on host", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save, javafx.scene.control.ButtonType.CANCEL);
        dialog.getDialogPane().lookupButton(save).disableProperty().bind(
                name.textProperty().isEmpty().or(folder.textProperty().isEmpty()));
        dialog.setResultConverter(button -> button == save
                ? new RemoteSaveLink.Destination(name.getText().strip(), folder.getText().strip()) : null);
        return dialog.showAndWait().orElse(null);
    }

    private java.util.concurrent.CompletableFuture<String> saveRemoteSnapshot(RemoteSaves.Request request) {
        var completion = new java.util.concurrent.CompletableFuture<String>();
        if (state.isIoBusy() || stopping || remoteWorkspaceReplica != null) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IOException("The host cannot start a save now."));
        }
        SaveTarget existing = currentSaveTarget();
        DmProject savedProject = state.getProject();
        long version = editorHistory.version();
        DmProject snapshot;
        try {
            snapshot = projectService.copy(state.getProject());
        } catch (IOException failure) {
            statusFailure("Save failed: " + failure.getMessage(), failure);
            return java.util.concurrent.CompletableFuture.failedFuture(failure);
        }
        var library = mapLibrary;
        var service = projectService;
        var originalLayerPaths = new java.util.HashMap<String, String>();
        for (var layer : snapshot.getImageLayers()) originalLayerPaths.put(layer.getId(), layer.getPath());
        String originalMapPath = snapshot.getMap() == null ? null : snapshot.getMap().getImagePath();
        runInBackground("Saving remote request on host...", "Save failed: ", () -> {
            SaveTarget destination = existing;
            if (destination == null) {
                Path folder = Path.of(request.folder());
                if (!folder.isAbsolute() || !java.nio.file.Files.isDirectory(folder)) {
                    throw new IOException("Choose an existing absolute host map-library folder.");
                }
                destination = new SaveTarget(library.newMapFile(folder, request.name()), null, null);
            }
            saveTo(destination, snapshot, library, service);
            return destination;
        }, saved -> {
            try {
                if (state.getProject() == savedProject) {
                    if (existing == null) state.setProjectFile(saved.file());
                    for (var layer : snapshot.getImageLayers()) {
                        var live = findLayerById(layer.getId());
                        if (live != null && java.util.Objects.equals(live.getPath(), originalLayerPaths.get(layer.getId()))) {
                            live.setPath(layer.getPath());
                        }
                    }
                    if (state.getProject().getMap() != null && snapshot.getMap() != null
                            && java.util.Objects.equals(state.getProject().getMap().getImagePath(), originalMapPath)) {
                        state.getProject().getMap().setImagePath(snapshot.getMap().getImagePath());
                    }
                    requestRemoteWorkspaceCommit();
                    markSaved(snapshot, version);
                    updateWindowTitle();
                }
                if (mapBrowser != null) {
                    if (existing == null) {
                        mapBrowser.refresh();
                        mapBrowser.select(saved.file());
                    } else {
                        mapBrowser.invalidateThumbnails();
                    }
                }
                String message = "Saved " + saved.displayName() + " on host A."
                        + (state.getProject() == savedProject && editorHistory.version() != version ? " Newer edits remain unsaved." : "");
                status(message);
                completion.complete(message);
            } catch (RuntimeException failure) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,
                        "Map persisted but host save reconciliation failed.", failure);
                status("Map persisted, but host reconciliation failed; inspect the saved map before retrying.");
                completion.completeExceptionally(failure);
            }
        }, completion::completeExceptionally);
        return completion;
    }

    private void saveCurrentThen(Runnable next) {
        SaveTarget target = currentSaveTarget();
        DmProject savedProject = state.getProject();
        DmProject snapshot;
        long version = editorHistory.version();
        try {
            snapshot = projectService.copy(state.getProject());
        } catch (IOException ex) {
            statusFailure("Save failed: " + ex.getMessage(), ex);
            return;
        }
        runInBackground("Saving...", "Save failed: ", () -> {
            saveTo(target, snapshot);
            return target;
        }, saved -> {
            if (state.getProject() == savedProject) {
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
            }
            mapBrowser.invalidateThumbnails();
            status("Saved " + saved.displayName() + ".");
            if (next != null) {
                next.run();
            }
        });
    }

    /** Where the open map is saved: a plain map file, or a level of a multilevel map. */
    private record SaveTarget(Path file, Path manifest, String levelId) {
        String displayName() {
            return MapBrowser.displayName(manifest != null ? manifest : file);
        }
    }

    private SaveTarget currentSaveTarget() {
        return state.getProjectFile() == null ? null : new SaveTarget(state.getProjectFile(), state.getMultiLevelFile(), state.getCurrentLevelId());
    }

    /** Blocking save (background thread); a level also stores the shared settings of its multilevel map. */
    private void saveTo(SaveTarget target, DmProject snapshot) throws IOException {
        saveTo(target, snapshot, mapLibrary, projectService);
    }

    private static void saveTo(SaveTarget target, DmProject snapshot,
                               MapLibraryService library, ProjectService service) throws IOException {
        if (target.manifest() != null) {
            library.multiLevels().saveLevel(target.manifest(), target.levelId(), snapshot);
        } else {
            service.save(target.file(), snapshot);
        }
    }

    /** The open map as the library knows it: the multilevel map's manifest, else the map file. */
    private Path openMapFile() {
        return state.getMultiLevelFile() != null ? state.getMultiLevelFile() : state.getProjectFile();
    }

    private MultiLevelManifest.Level currentLevel() {
        return state.getMultiLevelManifest() == null ? null : state.getMultiLevelManifest().findLevel(state.getCurrentLevelId());
    }

    private String fingerprintOrNull(DmProject candidate) {
        try {
            return projectService.fingerprint(candidate);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    /** Records the just-saved state; edits made while the save ran keep the map dirty. */
    private void markSaved(DmProject snapshot, long versionAtSnapshot) {
        if (remoteMapsHost != null) remoteMapsHost.invalidate();
        savedFingerprint = fingerprintOrNull(editorHistory.version() == versionAtSnapshot ? state.getProject() : snapshot);
    }

    private boolean autoSaveEnabled() {
        return preferences.getBoolean(PREF_AUTOSAVE_ENABLED, true);
    }

    private int autoSaveMinutes() {
        return preferences.getInt(PREF_AUTOSAVE_MINUTES, 2);
    }

    private HBox createAutoSaveMenu() {
        CheckMenuItem enabled = new CheckMenuItem("Auto-save");
        enabled.setSelected(autoSaveEnabled());
        enabled.selectedProperty().addListener((obs, was, on) -> {
            preferences.putBoolean(PREF_AUTOSAVE_ENABLED, on);
            lastAutoSaveNanos = System.nanoTime();
        });
        javafx.scene.control.MenuButton button = new javafx.scene.control.MenuButton();
        button.setGraphic(Icons.icon(MaterialDesignA.AUTORENEW));
        Icons.tooltip(button, "Auto-save settings: saves maps that are already on disk in the background");
        button.getItems().add(enabled);
        button.getItems().add(new SeparatorMenuItem());
        ToggleGroup group = new ToggleGroup();
        int[] minuteOptions = Tuning.AUTOSAVE_MINUTE_OPTIONS.get().stream()
                .mapToInt(v -> (int) Math.round(v)).distinct().toArray();
        for (int minutes : minuteOptions) {
            RadioMenuItem item = new RadioMenuItem("Every " + minutes + (minutes == 1 ? " minute" : " minutes"));
            item.setToggleGroup(group);
            item.setSelected(minutes == autoSaveMinutes());
            item.setOnAction(e -> {
                preferences.putInt(PREF_AUTOSAVE_MINUTES, minutes);
                lastAutoSaveNanos = System.nanoTime();
            });
            button.getItems().add(item);
        }
        return new HBox(button);
    }

    private void autoSaveTick() {
        long intervalNanos = autoSaveMinutes() * 60_000_000_000L;
        if (onlinePlayerMaps.values().stream().anyMatch(entry -> entry.dirty && entry.map.target() != null)
                && !state.isIoBusy() && System.nanoTime() - lastOnlineMapSaveNanos >= intervalNanos) {
            lastOnlineMapSaveNanos = System.nanoTime();
            for (ParkedOnlineMap entry : List.copyOf(onlinePlayerMaps.values())) {
                if (entry.map.target() == null) continue;
                try {
                    saveOnlinePlayerMap(entry);
                } catch (IOException | RuntimeException ex) {
                    statusFailure("Could not save the players' map: " + ex.getMessage(), ex);
                }
            }
        }
        if (System.nanoTime() - lastAutoSaveNanos >= intervalNanos) {
            autoSaveIfDirty();
        }
    }

    private boolean interactionInProgress() {
        return draggingToken || resizingToken || rotatingToken || draggingLayer || resizingLayer || draggingLight || fogDragging || draggingOverlay || resizingOverlay
                || draggingText || resizingTextHandle >= 0 || draftText != null
                || draggingPlayerViewport || panningDmCamera
                || (draftWall != null && (state.getActiveTool() != EditorTool.WALL_DRAW || canvasMouseDown))
                || draftOverlay != null;
    }

    private void installNudgeFocusListener(Scene scene) {
        scene.focusOwnerProperty().addListener((obs, oldOwner, owner) -> {
            if (owner != dmCanvas) {
                finishNudge();
                finishPlayerViewportDrag();
            }
        });
    }

    private void installRoomPreviewKeyFilter(Scene scene) {
        scene.addEventFilter(javafx.scene.input.KeyEvent.ANY, event -> {
            if (event.getEventType() == javafx.scene.input.KeyEvent.KEY_PRESSED
                    || event.getEventType() == javafx.scene.input.KeyEvent.KEY_RELEASED) {
                roomHidePreview = event.getCode() == KeyCode.SHIFT
                        ? event.getEventType() == javafx.scene.input.KeyEvent.KEY_PRESSED
                        : event.isShiftDown();
            }
        });
    }

    private boolean hasUnsavedChanges() {
        if (state.getProjectFile() == null || state.getProject() == null) {
            return false;
        }
        String current = fingerprintOrNull(state.getProject());
        return current != null && !current.equals(savedFingerprint);
    }

    /** Background save of a map that already exists on disk; postponed during drags, skipped while another save runs. */
    private void autoSaveIfDirty() {
        if (remoteWorkspaceReplica != null) {
            return;
        }
        if (!autoSaveEnabled() || state.getProjectFile() == null || state.isIoBusy() || interactionInProgress()
                || nudgeStartPositions != null || !hasUnsavedChanges()) {
            return;
        }
        lastAutoSaveNanos = System.nanoTime();
        SaveTarget target = currentSaveTarget();
        DmProject savedProject = state.getProject();
        long version = editorHistory.version();
        DmProject snapshot;
        try {
            snapshot = projectService.copy(state.getProject());
        } catch (IOException ex) {
            statusFailure("Auto-save failed: " + ex.getMessage(), ex);
            return;
        }
        runInBackground("Auto-saving...", "Auto-save failed: ", () -> {
            saveTo(target, snapshot);
            return target;
        }, saved -> {
            if (state.getProject() == savedProject) {
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
            }
            mapBrowser.invalidateThumbnails();
            status("Auto-saved " + java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")));
        });
    }

    /** The app is about to exit, so the save has to finish before the window closes. */
    private void saveOnExit() {
        if (remoteWorkspaceReplica != null) {
            return;
        }
        if (!autoSaveEnabled() || state.isIoBusy() || !hasUnsavedChanges()) {
            return;
        }
        try {
            saveTo(currentSaveTarget(), projectService.copy(state.getProject()));
        } catch (IOException | RuntimeException ex) {
            statusFailure("Auto-save failed: " + ex.getMessage(), ex);
        }
    }

    /** Saving a new map asks for a name and a folder inside the map library. */
    private void saveNewMap(Runnable next) {
        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(primaryStage, mapLibrary, "Save map",
                MaterialDesignC.CONTENT_SAVE_OUTLINE, "Save", "New map", mapBrowser.selectedFolder());
        if (selection.isEmpty()) {
            return;
        }
        Path target;
        DmProject snapshot;
        try {
            target = mapLibrary.newMapFile(selection.get().folder(), selection.get().name());
            snapshot = projectService.copy(state.getProject());
        } catch (IOException ex) {
            Dialogs.error(primaryStage, "Could not save the map", ex.getMessage());
            return;
        }
        DmProject savedProject = state.getProject();
        long version = editorHistory.version();
        runInBackground("Saving...", "Save failed: ", () -> {
            projectService.save(target, snapshot);
            return target;
        }, saved -> {
            if (state.getProject() == savedProject) {
                state.setProjectFile(saved);
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
                updateWindowTitle();
            }
            mapBrowser.refresh();
            mapBrowser.select(saved);
            status("Saved " + MapBrowser.displayName(saved) + " to the map library.");
            if (next != null) {
                next.run();
            }
        });
    }

    private record LibraryOutcome(MapLibraryService.Result result, Path openMapMovedTo, DmProject reloadedOpenMap,
                                  Path manifestMovedTo) {
    }

    /**
     * Runs a map library operation (move, rename, copy, delete, ...). If it touches the open map, the map is saved
     * first and its file reference is updated afterwards.
     */
    private void runLibraryOperation(String busyMessage, Path affectedPath, MapBrowser.LibraryOperation operation,
                                     Consumer<MapLibraryService.Result> onDone) {
        if (onlineController != null && onlineController.running()) {
            status("Stop Online Play before changing the map library.");
            return;
        }
        Path openFile = state.getProjectFile() == null ? null : state.getProjectFile().toAbsolutePath().normalize();
        Path openManifest = state.getMultiLevelFile() == null ? null : state.getMultiLevelFile().toAbsolutePath().normalize();
        SaveTarget saveTarget = currentSaveTarget();
        boolean touchesOpenMap = openFile != null && affectedPath != null
                && openFile.startsWith(affectedPath.toAbsolutePath().normalize());
        DmProject savedProject = state.getProject();
        long version = editorHistory.version();
        DmProject snapshot = null;
        if (touchesOpenMap) {
            try {
                snapshot = projectService.copy(state.getProject());
            } catch (IOException ex) {
                statusFailure("Could not save the open map: " + ex.getMessage(), ex);
                return;
            }
        }
        DmProject toSave = snapshot;
        if (touchesOpenMap && adjacentPrefetch != null) {
            prefetchGeneration++;
            adjacentPrefetch.clear();
        }
        runInBackground(busyMessage, "Library operation failed: ", () -> {
            if (toSave != null) {
                saveTo(saveTarget, toSave);
            }
            MapLibraryService.Result result = operation.run();
            Path movedTo = touchesOpenMap ? movedLocation(result, openFile) : null;
            DmProject reloaded = movedTo != null ? projectService.load(movedTo) : null;
            Path manifestMovedTo = touchesOpenMap && openManifest != null ? movedLocation(result, openManifest) : null;
            return new LibraryOutcome(result, movedTo, reloaded, manifestMovedTo);
        }, outcome -> {
            if (touchesOpenMap && state.getProject() == savedProject) {
                if (toSave != null) {
                    markSaved(toSave, version);
                }
                if (outcome.openMapMovedTo() != null) {
                    state.setProjectFile(outcome.openMapMovedTo());
                    if (outcome.manifestMovedTo() != null) {
                        state.setMultiLevelFile(outcome.manifestMovedTo());
                    }
                    adoptCopiedAssetPaths(outcome.reloadedOpenMap());
                } else if (!Files.exists(openFile)) {
                    switchProject(freshProject(), null);
                    status("The open map was deleted.");
                }
            }
            if (frozenPlayerProjectFile != null) {
                Path frozenMoved = movedLocation(outcome.result(), frozenPlayerProjectFile.toAbsolutePath().normalize());
                if (frozenMoved != null) {
                    frozenPlayerProjectFile = frozenMoved;
                }
            }
            onDone.accept(outcome.result());
            if (remoteMapsHost != null) remoteMapsHost.invalidate();
            mapBrowser.updateCurrentMap();
            updateWindowTitle();
            if (touchesOpenMap) {
                scheduleAdjacentPrefetch();
            }
            if (statusLabel.getText().equals(busyMessage)) {
                status("Done.");
            }
        }, ex -> {
            Dialogs.error(primaryStage, "That did not work", ex.getMessage());
            mapBrowser.refresh();
            if (touchesOpenMap) {
                scheduleAdjacentPrefetch();
            }
        });
    }

    private static Path movedLocation(MapLibraryService.Result result, Path file) {
        for (Map.Entry<Path, Path> entry : result.movedMaps().entrySet()) {
            if (entry.getKey().toAbsolutePath().normalize().equals(file)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void updateWindowTitle() {
        if (primaryStage != null) {
            String name;
            if (state.getProjectFile() == null) {
                name = "Unsaved new map";
            } else if (state.getMultiLevelFile() != null) {
                MultiLevelManifest.Level level = currentLevel();
                name = MapBrowser.displayName(state.getMultiLevelFile()) + (level == null ? "" : " — " + level.getName());
            } else {
                name = MapBrowser.displayName(state.getProjectFile());
            }
            primaryStage.setTitle("Dungeon Master Map Tool — " + name);
        }
    }

    /** After a save the snapshot points at the copies inside the project folder; the live project should too. */
    private void adoptCopiedAssetPaths(DmProject saved) {
        if (saved == null) {
            return;
        }
        for (DmProject.ImageLayer savedLayer : saved.getImageLayers()) {
            DmProject.ImageLayer live = findLayerById(savedLayer.getId());
            if (live != null) {
                live.setPath(savedLayer.getPath());
            }
        }
        if (saved.getMap() != null && saved.getMap().getImagePath() != null) {
            state.getProject().getMap().setImagePath(saved.getMap().getImagePath());
        }
        requestRemoteWorkspaceCommit();
    }

    private record LoadedProject(DmProject project, Path file, LevelContext level,
                                 ImagePyramidStore.PreparedImages images) {
        LoadedProject(DmProject project, Path file) {
            this(project, file, null, null);
        }

        LoadedProject(DmProject project, Path file, LevelContext level) {
            this(project, file, level, null);
        }
    }

    private LoadedProject prepareLoadedProject(DmProject loaded, Path file, LevelContext level,
                                               ImagePyramidStore.Viewport dm, ImagePyramidStore.Viewport player)
            throws IOException {
        if (onlineController != null) onlineController.refreshEquipmentLights(loaded);
        centerUnsetCameras(loaded);
        ImagePyramidStore.PreparedImages images = ImagePyramidStore.shared().prepareProject(
                loaded, file, dm, player, false, () -> false);
        return new LoadedProject(loaded, file, level, images);
    }

    /** The multilevel map a loaded level belongs to. */
    private record LevelContext(Path manifestFile, MultiLevelManifest manifest, String levelId) {
        static LevelContext of(Path manifestFile, MultiLevelService.LoadedLevel loaded) {
            return new LevelContext(manifestFile.toAbsolutePath().normalize(), loaded.manifest(), loaded.level().getId());
        }
    }

    private interface IoWork<T> {
        T run() throws IOException;
    }

    private <T> void runInBackground(String busyMessage, String failurePrefix, IoWork<T> work, Consumer<T> onSuccess) {
        runInBackground(busyMessage, failurePrefix, work, onSuccess, null);
    }

    /** Runs blocking file work off the FX thread; result handling happens back on the FX thread. */
    private <T> void runInBackground(String busyMessage, String failurePrefix, IoWork<T> work, Consumer<T> onSuccess,
                                     Consumer<Exception> onFailure) {
        if (remoteWorkspaceReplica != null) {
            status("Local workspace file operations are unavailable while controlling host A.");
            return;
        }
        if (state.isIoBusy()) {
            status("Still working on the previous file operation.");
            return;
        }
        state.setIoBusy(true);
        updateOnlineMapControls();
        status(busyMessage);
        Thread thread = new Thread(() -> {
            try {
                T result = work.run();
                Platform.runLater(() -> {
                    state.setIoBusy(false);
                    updateOnlineMapControls();
                    onSuccess.accept(result);
                });
            } catch (IOException | RuntimeException ex) {
                Platform.runLater(() -> {
                    state.setIoBusy(false);
                    updateOnlineMapControls();
                    statusFailure(failurePrefix + ex.getMessage(), ex);
                    if (onFailure != null) {
                        onFailure.accept(ex);
                    }
                });
            } catch (OutOfMemoryError ex) {
                IOException failure = new IOException("Not enough memory to prepare the map.", ex);
                Platform.runLater(() -> {
                    state.setIoBusy(false);
                    updateOnlineMapControls();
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

    private void addImageLayerFromFile(Path imagePath) {
        if (pendingImageAdds.size() >= 128) {
            status("Too many queued images. Wait for the current images to finish.");
            return;
        }
        pendingImageAdds.addLast(imagePath);
        startNextImageAdd();
    }

    private void cancelImageAdds() {
        imageAddGeneration++;
        pendingImageAdds.clear();
        if (imageAddTask != null) {
            imageAddTask.cancel(true);
            imageAddTask = null;
        }
    }

    private void startNextImageAdd() {
        if (imageAddTask != null || pendingImageAdds.isEmpty()) {
            return;
        }
        Path imagePath = pendingImageAdds.removeFirst();
        DmProject destination = state.getProject();
        long generation = imageAddGeneration;
        try {
            imageAddTask = WorkScheduler.shared().submit(WorkScheduler.Kind.IMAGE, true, () -> {
                try {
                    int[] size = ImagePyramidBuilder.requireDimensions(imagePath);
                    Platform.runLater(() -> {
                        if (generation == imageAddGeneration && state.getProject() == destination) {
                            imageAddTask = null;
                            applyImageLayer(imagePath, size);
                            startNextImageAdd();
                        }
                    });
                } catch (IOException | RuntimeException ex) {
                    Platform.runLater(() -> {
                        if (generation == imageAddGeneration) {
                            imageAddTask = null;
                            statusFailure("Could not add image: " + ex.getMessage(), ex);
                            startNextImageAdd();
                        }
                    });
                }
                return null;
            });
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            statusFailure("Could not queue image: " + ex.getMessage(), ex);
            pendingImageAdds.clear();
        }
    }

    private void applyImageLayer(Path imagePath, int[] size) {
        if (state.getProject() == null) {
            state.setProject(DmProject.builder().build());
        }
        state.getProject().getMap().setSourceType("custom");
        if (isImageLayerLocked()) {
            setImageLayerLocked(false);
        }
        DmProject.ImageLayer layer = DmProject.ImageLayer.builder()
                .id("layer-" + UUID.randomUUID())
                .path(imagePath.toAbsolutePath().toString())
                .x(0)
                .y(0)
                .width(size[0])
                .height(size[1])
                .zIndex(state.getProject().getImageLayers().size())
                .build();
        state.getProject().getImageLayers().add(layer);
        clearGroup();
        state.setSelectedLayer(layer);
        state.setSelectedLight(null);
        editorHistory.execute(
                "Add image layer",
                () -> {
                    if (findLayerById(layer.getId()) == null) {
                        state.getProject().getImageLayers().add(cloneLayer(layer));
                    }
                },
                () -> state.getProject().getImageLayers().removeIf(l -> l.getId().equals(layer.getId()))
        );
        status("Added image layer: " + imagePath.getFileName());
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

    private DmProject.ImageLayer pickTopmostLayer(double worldX, double worldY) {
        return state.getProject().getImageLayers().stream()
                .filter(layer -> contains(layer, worldX, worldY))
                .max(Comparator.comparingInt(DmProject.ImageLayer::getZIndex))
                .orElse(null);
    }

    private boolean toggleInteractable(DmProject.Interactable target) {
        if (target == null) {
            return false;
        }
        String previous = target.getState();
        String next = "open".equalsIgnoreCase(previous) ? "closed" : "open";
        String interactableId = target.getId();
        editorHistory.executeWithFog(
                "Toggle " + target.getType(),
                () -> setInteractableState(interactableId, next),
                () -> setInteractableState(interactableId, previous)
        );
        status("Set " + target.getType() + " to " + target.getState());
        return true;
    }

    private void changeInteractableType(DmProject.Interactable portal, String type) {
        if (portal == null || !List.of("door", "window").contains(type) || type.equals(portal.getType())) {
            return;
        }
        String before = portal.getType();
        editorHistory.executeWithFog("Change portal type", () -> portal.setType(type), () -> portal.setType(before));
    }

    private void showInteractableContextMenu(DmProject.Interactable portal, double screenX, double screenY) {
        ContextMenu menu = new ContextMenu();
        CheckMenuItem locked = new CheckMenuItem("Locked");
        locked.setSelected(portal.isLocked());
        locked.setOnAction(e -> {
            boolean before = portal.isLocked();
            boolean after = locked.isSelected();
            editorHistory.executeWithFog("Set portal lock", () -> portal.setLocked(after), () -> portal.setLocked(before));
        });
        menu.getItems().addAll(locked, new SeparatorMenuItem());
        ToggleGroup types = new ToggleGroup();
        for (String type : List.of("door", "window")) {
            RadioMenuItem item = new RadioMenuItem(type.equals("door") ? "Door" : "Window");
            item.setToggleGroup(types);
            item.setSelected(type.equalsIgnoreCase(portal.getType()));
            item.setOnAction(e -> changeInteractableType(portal, type));
            menu.getItems().add(item);
        }
        MenuItem delete = new MenuItem("Delete");
        delete.setOnAction(e -> deleteInteractable(portal));
        menu.getItems().addAll(new SeparatorMenuItem(), delete);
        hideLightMenu();
        activeLightMenu = menu;
        menu.setOnHidden(e -> {
            if (activeLightMenu == menu) {
                activeLightMenu = null;
            }
        });
        menu.show(dmCanvas, screenX, screenY);
    }

    /** Door/window whose icon badge (drawn at the middle of the door line) is under the given world point. */
    private DmProject.Interactable pickInteractableBadge(double worldX, double worldY) {
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        double tolerance = (CanvasMapRenderer.INTERACTABLE_BADGE_RADIUS + 3) / zoom;
        DmProject.Interactable nearest = null;
        double best = tolerance;
        for (DmProject.Interactable interactable : state.getProject().getInteractables()) {
            double d = distance(worldX, worldY,
                    (interactable.getX1() + interactable.getX2()) / 2.0,
                    (interactable.getY1() + interactable.getY2()) / 2.0);
            if (d <= best) {
                best = d;
                nearest = interactable;
            }
        }
        return nearest;
    }

    /** Door/window whose line is within a few screen pixels of the given world point. */
    private DmProject.Interactable pickInteractableLine(double worldX, double worldY) {
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        DmProject.Interactable nearest = null;
        double best = Tuning.WALL_PICK_RADIUS.get() / zoom;
        for (DmProject.Interactable interactable : state.getProject().getInteractables()) {
            double d = pointToSegmentDistance(worldX, worldY, interactable.getX1(), interactable.getY1(), interactable.getX2(), interactable.getY2());
            if (d <= best) {
                best = d;
                nearest = interactable;
            }
        }
        return nearest;
    }

    /** Door/window under the mouse in Select mode, respecting the same priority as clicks (badge, light, line). */
    private DmProject.Interactable pickInteractableForClick(double worldX, double worldY) {
        if (!renderer.isWallLayerVisible()) {
            return null;
        }
        DmProject.Interactable badge = pickInteractableBadge(worldX, worldY);
        if (badge != null) {
            return badge;
        }
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        if (pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / zoom) != null) {
            return null;
        }
        return pickInteractableLine(worldX, worldY);
    }

    private String hoveredInteractableId() {
        if (!hoverInsideCanvas || pingArmed || laserToolActive || measureMode != null || state.getActiveTool() != EditorTool.SELECT
                || panningDmCamera || draggingLight || draggingLayer || draggingOverlay || resizingOverlay || draggingPlayerViewport || resizingLayer) {
            return null;
        }
        DmProject.Interactable hovered = pickInteractableForClick(hoverWorldX, hoverWorldY);
        return hovered == null ? null : hovered.getId();
    }

    private void showViewportTitleTooltip(boolean enabled) {
        if (enabled == viewportTitleTooltipInstalled) {
            return;
        }
        viewportTitleTooltipInstalled = enabled;
        if (enabled) {
            javafx.scene.control.Tooltip.install(dmCanvas, viewportTitleTooltip);
        } else {
            javafx.scene.control.Tooltip.uninstall(dmCanvas, viewportTitleTooltip);
            viewportTitleTooltip.hide();
        }
    }

    private Rectangle2D playerViewportInteractionArea() {
        double right = dmCanvas.getWidth();
        double top = 0;
        if (dmControls != null && dmControls.isVisible()) {
            var bounds = dmCanvas.sceneToLocal(dmControls.localToScene(dmControls.getBoundsInLocal()));
            right = clamp(bounds.getMinX(), 0, right);
        }
        for (javafx.scene.Node overlay : new javafx.scene.Node[]{toolChip, imageUnlockBanner, onlinePausedBanner,
                levelSwitcher}) {
            if (overlay != null && overlay.isVisible()) {
                var bounds = dmCanvas.sceneToLocal(overlay.localToScene(overlay.getBoundsInLocal()));
                if (bounds.getMinX() < right && bounds.getMaxX() > 0) {
                    top = Math.max(top, bounds.getMaxY());
                }
            }
        }
        top = clamp(top, 0, dmCanvas.getHeight());
        return new Rectangle2D(0, top, right, dmCanvas.getHeight() - top);
    }

    private javafx.geometry.Point2D playerViewportScrollVelocity() {
        if (!draggingPlayerViewport || !playerOutputVisible() || state.getActiveTool() != EditorTool.SELECT
                || !Tuning.PLAYER_VIEWPORT_EDGE_SCROLL.get() || state.isIoBusy()
                || (primaryStage != null && !primaryStage.isFocused())) {
            return javafx.geometry.Point2D.ZERO;
        }
        var cursor = dmCanvas.sceneToLocal(viewportDragSceneX, viewportDragSceneY);
        if (dmControls != null && dmControls.isVisible()
                && dmCanvas.sceneToLocal(dmControls.localToScene(dmControls.getBoundsInLocal())).contains(cursor)) {
            return javafx.geometry.Point2D.ZERO;
        }
        // Mouse drags are captured by the canvas, so the event target does not identify overlays beneath the cursor.
        if (mapCenter != null) {
            for (javafx.scene.Node overlay : mapCenter.getChildren()) {
                if (overlay == dmCanvas || overlay.isMouseTransparent() || !overlay.isVisible()) {
                    continue;
                }
                var bounds = dmCanvas.sceneToLocal(overlay.localToScene(overlay.getBoundsInLocal()));
                if (bounds.contains(cursor)) {
                    return javafx.geometry.Point2D.ZERO;
                }
            }
        }
        return dmmt.ui.ViewportEdgeScroll.velocity(playerViewportInteractionArea(), cursor.getX(), cursor.getY(),
                Tuning.PLAYER_VIEWPORT_EDGE_ZONE.get(), Tuning.PLAYER_VIEWPORT_EDGE_SPEED.get());
    }

    private void updatePlayerViewportDrag(long now) {
        if (!draggingPlayerViewport || !playerOutputVisible()) {
            viewportScrollNanos = 0;
            return;
        }
        var velocity = playerViewportScrollVelocity();
        if (velocity.magnitude() > 0) {
            if (viewportScrollNanos != 0) {
                double seconds = (now - viewportScrollNanos) / 1_000_000_000.0;
                var camera = state.getProject().getViews().getDmCamera();
                camera.setX(camera.getX() + velocity.getX() * seconds / camera.getZoom());
                camera.setY(camera.getY() + velocity.getY() * seconds / camera.getZoom());
            }
            viewportScrollNanos = now;
        } else {
            viewportScrollNanos = 0;
        }
        var cursor = dmCanvas.sceneToLocal(viewportDragSceneX, viewportDragSceneY);
        movePlayerViewportToCursor(cursor.getX(), cursor.getY());
    }

    private void movePlayerViewportToCursor(double x, double y) {
        var rect = getPlayerViewportRect();
        if (rect == null) {
            return;
        }
        updateHover(x, y);
        var playerCamera = state.getProject().getViews().getPlayerCamera();
        playerCamera.setX(hoverWorldX - viewportDragOffsetX + rect.width() / 2.0);
        playerCamera.setY(hoverWorldY - viewportDragOffsetY + rect.height() / 2.0);
    }

    private void finishPlayerViewportDrag() {
        viewportScrollNanos = 0;
        if (!draggingPlayerViewport) {
            return;
        }
        draggingPlayerViewport = false;
        var playerCamera = state.getProject().getViews().getPlayerCamera();
        if (!same(startPlayerCameraX, playerCamera.getX()) || !same(startPlayerCameraY, playerCamera.getY())) {
            double beforeX = startPlayerCameraX;
            double beforeY = startPlayerCameraY;
            double afterX = playerCamera.getX();
            double afterY = playerCamera.getY();
            editorHistory.execute("Move player viewport",
                    () -> {
                        playerCamera.setX(afterX);
                        playerCamera.setY(afterY);
                    },
                    () -> {
                        playerCamera.setX(beforeX);
                        playerCamera.setY(beforeY);
                    });
        }
    }

    private CanvasMapRenderer.WorldRect getPlayerViewportRect() {
        if (remoteWorkspaceReplica != null) {
            var output = remotePlayerOutput();
            if (output == null || !output.visible()) return null;
            var camera = state.getProject().getViews().getPlayerCamera();
            double zoom = Math.max(camera.getZoom(), 0.01);
            return new CanvasMapRenderer.WorldRect(camera.getX() - output.width() / zoom / 2,
                    camera.getY() - output.height() / zoom / 2, output.width() / zoom, output.height() / zoom);
        }
        if (playerCanvas == null || playerStage == null) {
            return null;
        }
        DmProject.CameraState playerCamera = state.getProject().getViews().getPlayerCamera();
        double worldWidth = playerCanvas.getWidth() / Math.max(playerCamera.getZoom(), 0.01);
        double worldHeight = playerCanvas.getHeight() / Math.max(playerCamera.getZoom(), 0.01);
        return new CanvasMapRenderer.WorldRect(
                playerCamera.getX() - worldWidth / 2.0,
                playerCamera.getY() - worldHeight / 2.0,
                worldWidth,
                worldHeight
        );
    }

    private boolean isOnPlayerViewportResetButton(double worldX, double worldY) {
        CanvasMapRenderer.WorldRect rect = getPlayerViewportRect();
        if (!playerOutputVisible() || rect == null || dmCanvas == null) {
            return false;
        }
        DmProject.CameraState dmCamera = state.getProject().getViews().getDmCamera();
        double w = dmCanvas.getWidth();
        double h = dmCanvas.getHeight();
        return renderer.isOnViewportResetButton(rect,
                renderer.worldToScreenX(worldX, w, dmCamera), renderer.worldToScreenY(worldY, h, dmCamera),
                w, h, dmCamera);
    }

    private void resetPlayerZoom() {
        playerZoomSlider.setValue(0);
        status("Player view zoom reset to normal (100%).");
    }

    /** True if the world point is on the player viewport's grab bar (only when the player window is open). */
    private boolean isOnPlayerViewportTitleBar(double worldX, double worldY) {
        CanvasMapRenderer.WorldRect rect = getPlayerViewportRect();
        if (!playerOutputVisible() || rect == null || dmCanvas == null) {
            return false;
        }
        DmProject.CameraState dmCamera = state.getProject().getViews().getDmCamera();
        double w = dmCanvas.getWidth();
        double h = dmCanvas.getHeight();
        return renderer.isOnViewportTitleBar(rect,
                renderer.worldToScreenX(worldX, w, dmCamera), renderer.worldToScreenY(worldY, h, dmCamera),
                w, h, dmCamera);
    }

    private void addPing(double worldX, double worldY) {
        if (remoteWorkspaceReplica != null && (remotePlayerLink == null || !remotePlayerLink.ping(
                remoteDisplayedContext, worldX, worldY, Tuning.PING_DURATION_MS.get()))) {
            status("The player ping was not sent; wait for the host connection.");
            return;
        }
        if (remotePlayerHost != null && remoteWorkspaceHost.ready()) {
            remotePlayerHost.ping(new RemotePlayerSession.Point(worldX, worldY), Tuning.PING_DURATION_MS.get());
        }
        if (state.getProject().getActivePings().size() >= 256) state.getProject().getActivePings().removeFirst();
        state.getProject().getActivePings().add(DmProject.PingEvent.builder()
                .x(worldX)
                .y(worldY)
                .createdAtMillis(System.currentTimeMillis())
                .durationMillis(Tuning.PING_DURATION_MS.get())
                .build());
    }

    // ---- Tools & fog editing ----

    private Label createBrushSizeLabel() {
        brushSizeLabel = new Label();
        brushSizeLabel.setManaged(false);
        brushSizeLabel.setMouseTransparent(true);
        brushSizeLabel.setVisible(false);
        brushSizeLabel.setStyle("-fx-background-color: rgba(0,0,0,0.75); -fx-text-fill: white; "
                + "-fx-padding: 4 8; -fx-background-radius: 4;");
        brushSizeLabelTimeout.setOnFinished(event -> brushSizeLabel.setVisible(false));
        return brushSizeLabel;
    }

    private void hideBrushSizeLabel() {
        brushSizeLabelTimeout.stop();
        if (brushSizeLabel != null) {
            brushSizeLabel.setVisible(false);
        }
    }

    private void showSizeLabel(String text, double x, double y) {
        brushSizeLabel.setText(text);
        brushSizeLabel.setVisible(true);
        brushLabelCursorX = x;
        brushLabelCursorY = y;
        positionBrushSizeLabel();
        brushSizeLabelTimeout.playFromStart();
    }

    private void positionBrushSizeLabel() {
        if (brushSizeLabel == null || !brushSizeLabel.isVisible()) {
            return;
        }
        double width = Math.min(brushSizeLabel.prefWidth(-1), dmCanvas.getWidth());
        double height = Math.min(brushSizeLabel.prefHeight(width), dmCanvas.getHeight());
        brushSizeLabel.resize(width, height);
        brushSizeLabel.relocate(clamp(brushLabelCursorX + 16, 0, dmCanvas.getWidth() - width),
                clamp(brushLabelCursorY + 20, 0, dmCanvas.getHeight() - height));
    }

    private void updateHover(double screenX, double screenY) {
        CanvasMapRenderer.WorldPoint world = renderer.screenToWorld(
                screenX, screenY, dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getViews().getDmCamera());
        hoverInsideCanvas = true;
        geometryPreviewHover = screenX >= 0 && screenY >= 0
                && screenX < dmCanvas.getWidth() && screenY < dmCanvas.getHeight();
        hoverWorldX = world.x();
        hoverWorldY = world.y();
    }

    private void setWallLayerVisible(boolean visible) {
        renderer.setWallLayerVisible(visible);
        if (wallLayerToggle != null && wallLayerToggle.isSelected() != visible) {
            wallLayerToggle.setSelected(visible);
        }
        updateCanvasCursor();
        status(visible ? "Wall layer shown (walls, doors and windows)." : "Wall layer hidden — doors and windows can't be clicked until it is shown again.");
    }

    private boolean isImageLayerLocked() {
        return state.getProject() != null && state.getProject().getMap().imageLayersLockedOrDefault();
    }

    private void setImageLayerLocked(boolean locked) {
        finishNudge();
        state.getProject().getMap().setImageLayersLocked(locked);
        if (locked) {
            state.setSelectedLayer(null);
            draggingLayer = false;
            resizingLayer = false;
        }
        updateImageLockToggle();
        updateCanvasCursor();
        status(locked ? "Image layer locked — map images can't be moved." : "Image layer unlocked — map images can be moved and resized with Select.");
    }

    private HBox createOnlinePausedBanner() {
        Label label = new Label("Online game paused — players can't move tokens.");
        label.getStyleClass().add("image-unlock-banner-label");
        onlinePausedHint = new Label();
        onlinePausedHint.getStyleClass().add("tool-chip-hint");
        Button resume = new Button("Resume", Icons.icon(MaterialDesignP.PLAY));
        resume.setOnAction(e -> {
            if (onlineController != null) onlineController.setPaused(false);
        });
        HBox banner = new HBox(new FontIcon(MaterialDesignP.PAUSE_CIRCLE_OUTLINE), label, onlinePausedHint, resume);
        banner.getStyleClass().addAll("image-unlock-banner", "online-paused-banner");
        banner.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        banner.setVisible(false);
        return banner;
    }

    private void updateOnlinePausedBanner() {
        if (onlinePausedBanner == null) return;
        boolean paused = onlineController != null && onlineController.running() && onlineController.paused();
        onlinePausedBanner.setVisible(paused);
        KeyCode key = onlinePauseKey();
        onlinePausedHint.setText(key == null ? "" : "(" + key.getName() + ")");
    }

    /** Shows the GM's Fear count only while a campaign is actively hosted. */
    private void updateFearOverlay() {
        if (fearOverlay == null) return;
        boolean hosted = onlineController != null && onlineController.running() && onlineController.campaign() != null;
        fearOverlay.setHosted(hosted);
        if (hosted) fearOverlay.setFear(onlineController.fear());
    }

    private void updateCountdownOverlay() {
        if (countdownOverlay == null) return;
        boolean hosted = onlineController != null && onlineController.running() && onlineController.campaign() != null;
        countdownOverlay.setHosted(hosted, preferences.hiddenControls().contains("online.countdowns"));
        boolean changed = countdownOverlay.setCountdowns(hosted ? onlineController.campaign().getCountdowns() : List.of());
        if (changed && controlApi != null) {
            controlApi.replaceGroup("online.countdowns", countdownOverlay.apiControls());
        }
    }

    private void createCountdown() {
        if (onlineController == null || !onlineController.running()) {
            status("Online Play: no campaign is being hosted.");
            return;
        }
        dmmt.ui.OnlineDialogs.createCountdown(primaryStage).ifPresent(value ->
                editCountdown(() -> onlineController.addCountdown(value.name(), value.initialValue())));
    }

    @FunctionalInterface
    private interface CountdownEdit {
        void run() throws IOException;
    }

    private void editCountdown(CountdownEdit edit) {
        try {
            edit.run();
        } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
            statusFailure("Online Play: could not update countdowns: " + ex.getMessage(), ex);
        }
    }

    /** The configured online pause key, or {@code null} when disabled or invalid. */
    private static KeyCode onlinePauseKey() {
        String name = Tuning.ONLINE_PAUSE_KEY.get().trim();
        if (name.isEmpty()) return null;
        try {
            return KeyCode.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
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

    private void cancelActiveTool() {
        finishPlayerViewportDrag();
        if (fogDragging) {
            editorHistory.restoreFog(fogBeforeSnapshot);
        }
        if (measureDraft != null) {
            cancelMeasureDraft();
            return;
        }
        setPingArmed(false);
        setLaserToolActive(false);
        setMeasureMode(null);
        setActiveTool(EditorTool.SELECT);
    }

    /** Drops an unfinished measurement, also removing it from players if it was already shared. */
    private void cancelMeasureDraft() {
        var draft = measureDraft;
        measureDraft = null;
        if (draft != null && measureDraftPublished && onlineController != null && onlineController.server() != null) {
            onlineController.server().dmMeasurement(draft, true);
        }
        measureDraftPublished = false;
        renderDm();
    }

    private void setMeasureMode(String kind) {
        if (kind == null && measureMode == null) {
            return;
        }
        if (measureMode != null && kind == null || kind != null && !kind.equals(measureMode)) {
            measureDraft = null;
            measureDraftPublished = false;
        }
        measureMode = kind;
        if (kind != null) {
            setPingArmed(false);
            setLaserToolActive(false);
            setActiveTool(EditorTool.SELECT);
            status("Measure: drag on the map. Shapes stay until you click their x. Esc leaves the tool.");
        }
        if (measureGroup != null) {
            measureGroup.getToggles().stream().filter(t -> t.getUserData().equals(kind)).findFirst()
                    .ifPresentOrElse(measureGroup::selectToggle, () -> measureGroup.selectToggle(null));
        }
        updateToolChip();
        updateCanvasCursor();
    }

    private void setActiveTool(EditorTool tool) {
        finishTokenDrag();
        state.setSelectedTokenId(null);
        finishPlayerViewportDrag();
        hideBrushSizeLabel();
        commitTextEdit();
        clearGroup();
        if (draftText != null) {
            DmProject.TextBox abandoned = draftText;
            state.getProject().getTextBoxes().remove(abandoned);
        }
        draftText = null;
        draggingText = false;
        resizingTextHandle = -1;
        state.setActiveTool(tool == null ? EditorTool.SELECT : tool);
        if (state.getActiveTool().isAoeTool()) {
            state.setSelectedOverlayId(null);
            overlayColorPicker.setValue(Color.web(overlayColor));
        }
        if (state.getActiveTool() != EditorTool.SELECT) {
            setMeasureMode(null);
        }
        roomPreview = null;
        geometryPreviewHover = false;
        if (state.getActiveTool() == EditorTool.TEXT || state.getActiveTool() == EditorTool.ROOM_LABEL) {
            if (!state.getProject().isTextLayerVisible()) {
                setTextLayerVisible(true);
            }
            state.setSelectedTextId(null);
            loadTextSettingsIntoControls();
        }
        if (state.getActiveTool().isWallTool() && !renderer.isWallLayerVisible()) {
            setWallLayerVisible(true);
        }
        fogDragging = false;
        fogBeforeSnapshot = null;
        draftOverlay = null;
        draftWall = null;
        toolButtons.forEach((key, button) -> button.setSelected(key == state.getActiveTool()));
        if (pingArmed) {
            setPingArmed(false);
        }
        if (laserToolActive && tool != null && tool != EditorTool.SELECT) {
            setLaserToolActive(false);
        }
        updateToolChip();
        updateCanvasCursor();
        switch (state.getActiveTool()) {
            case SELECT -> status("Select: click a door/window icon to open or close it; drag lights, layers and the player viewport. Right-click an element for options.");
            case REVEAL_BRUSH -> status("Reveal brush: paint to uncover the map.");
            case HIDE_BRUSH -> status("Hide brush: paint to cover the map with fog.");
            case REVEAL_RECT -> status("Reveal rectangle: drag to uncover an area.");
            case HIDE_RECT -> status("Hide rectangle: drag to cover an area with fog.");
            case REVEAL_ROOM -> status("Reveal room: click inside a room to uncover it (Shift+click covers it).");
            case AOE_CIRCLE -> status("Circle effect: drag from the center outward.");
            case AOE_RECT -> status("Box effect: drag from corner to corner.");
            case AOE_BRUSH -> status("Draw effect: paint a freeform area (brush size sets thickness).");
            case AOE_PEN -> status("Pen: draw a thin freehand line in the selected color.");
            case AOE_LINE -> status("Line: drag to draw a straight line (brush size and color, no texture).");
            case TEXT -> status("Text box: drag to draw a box and type; click a text box to edit it.");
            case WALL_DRAW -> status("Wall: click points to draw connected walls; Esc or right-click ends the chain (half-tile snap; Shift for free placement).");
            case DOOR_DRAW, WINDOW_DRAW -> status(state.getActiveTool().label() + ": click a wall to place a one-tile " + state.getActiveTool().label().substring(5).toLowerCase(java.util.Locale.ROOT)
                    + " there, or drag endpoints (half-tile snap; Shift for free placement without wall suggestion).");
            case ROOM_LABEL -> status("Room label: preview a room in blue; click and type its DM-only name.");
            case WALL_ERASE -> status("Erase walls: hover to highlight a wall, door or window; click to remove it (doors/windows become walls).");
            case LIGHT_ADD -> status("Add light: click the map where the torch should go.");
            case LIGHT_CANDLE, LIGHT_CAMPFIRE, LIGHT_MAGIC ->
                    status(state.getActiveTool().label() + ": click the map where the light should go.");
        }
    }

    private double brushRadiusWorld() {
        return brushSize.get() * state.getProject().getMap().getGrid().getPixelsPerCell() / 2.0;
    }

    private void paintBrushSegment(FogMask mask, double fromX, double fromY, double toX, double toY) {
        double radius = brushRadiusWorld();
        double length = distance(fromX, fromY, toX, toY);
        double step = Math.max(mask.getCellSize(), radius / 2.0);
        int steps = Math.max(1, (int) Math.ceil(length / step));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            mask.applyCircle(fromX + (toX - fromX) * t, fromY + (toY - fromY) * t, radius, state.getActiveTool().reveal());
        }
    }

    private void fillFog(boolean reveal) {
        FogMask mask = state.getProject().getFog().getMask();
        if (mask == null) {
            return;
        }
        FogMask.Snapshot before = mask.snapshot();
        mask.applyRect(mask.getOriginX(), mask.getOriginY(), mask.getWidth(), mask.getHeight(), reveal);
        FogMask.Snapshot after = mask.snapshot();
        if (!before.sameBits(after)) {
            editorHistory.record(reveal ? "Reveal all fog" : "Hide all fog", () -> editorHistory.restoreFog(after), () -> editorHistory.restoreFog(before));
        }
        status(reveal ? "Revealed the whole map." : "Covered the whole map with fog.");
    }

    private void setFogEnabled(boolean enabled) {
        state.getProject().getFog().setEnabled(enabled);
        syncControlsFromProject();
    }

    private void setTimeOfDay(String presetName) {
        state.getProject().getLighting().setTimeOfDayPreset(presetName);
        syncControlsFromProject();
    }

    private RoomFillService.Result roomAt(double worldX, double worldY) {
        FogMask mask = state.getProject().getFog().getMask();
        if (mask == null) {
            return null;
        }
        long signature = RoomFillService.geometrySignature(mask, state.getProject().getWalls(), state.getProject().getInteractables());
        if (roomBarrier == null || signature != roomBarrierSignature) {
            roomBarrier = RoomFillService.buildBarrier(mask, state.getProject().getWalls(), state.getProject().getInteractables());
            roomBarrierSignature = signature;
            roomPreview = null;
        }
        int col = (int) Math.floor((worldX - mask.getOriginX()) / mask.getCellSize());
        int row = (int) Math.floor((worldY - mask.getOriginY()) / mask.getCellSize());
        if (col < 0 || row < 0 || col >= mask.getCols() || row >= mask.getRows()) {
            return new RoomFillService.Result(new BitSet(), false);
        }
        int index = row * mask.getCols() + col;
        if (roomPreview != null && !roomBarrier.get(index) && roomPreview.cells().get(index)) {
            return roomPreview;
        }
        roomPreview = RoomFillService.fill(mask, roomBarrier, worldX, worldY);
        return roomPreview;
    }

    private void revealRoomAt(double worldX, double worldY, boolean reveal) {
        if (!state.getProject().getFog().isEnabled()) {
            status("Fog is off. Turn fog on to edit it.");
            return;
        }
        FogMask mask = state.getProject().getFog().getMask();
        RoomFillService.Result room = mask == null ? null : roomAt(worldX, worldY);
        if (room == null || room.isEmpty()) {
            status("Click inside a room, not on a wall.");
            return;
        }
        FogMask.Snapshot before = mask.snapshot();
        mask.applyCells(room.cells().stream().toArray(), reveal);
        FogMask.Snapshot after = mask.snapshot();
        if (!before.sameBits(after)) {
            editorHistory.record(reveal ? "Reveal room" : "Hide room", () -> editorHistory.restoreFog(after), () -> editorHistory.restoreFog(before));
        }
        String verb = reveal ? "Revealed" : "Covered";
        status(room.leaked()
                ? verb + " an area that is not closed off — check for gaps in the walls."
                : verb + " the room.");
    }

    private void drawRoomPreview(GraphicsContext gc) {
        FogMask mask = state.getProject().getFog().getMask();
        boolean labelPreview = state.getActiveTool() == EditorTool.ROOM_LABEL;
        if (!hoverInsideCanvas || (labelPreview && !geometryPreviewHover) || mask == null
                || editingTextId != null || pingArmed || laserToolActive
                || panningDmCamera || (!labelPreview && !state.getProject().getFog().isEnabled())) {
            return;
        }
        RoomFillService.Result room = roomAt(hoverWorldX, hoverWorldY);
        if (room == null || room.isEmpty()) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        CanvasMapRenderer.WorldPoint topLeft = renderer.screenToWorld(0, 0, w, h, camera);
        CanvasMapRenderer.WorldPoint bottomRight = renderer.screenToWorld(w, h, w, h, camera);
        double cell = mask.getCellSize();
        int cols = mask.getCols();
        int minCol = Math.max(0, (int) Math.floor((Math.min(topLeft.x(), bottomRight.x()) - mask.getOriginX()) / cell));
        int maxCol = Math.min(cols - 1, (int) Math.floor((Math.max(topLeft.x(), bottomRight.x()) - mask.getOriginX()) / cell));
        int minRow = Math.max(0, (int) Math.floor((Math.min(topLeft.y(), bottomRight.y()) - mask.getOriginY()) / cell));
        int maxRow = Math.min(mask.getRows() - 1, (int) Math.floor((Math.max(topLeft.y(), bottomRight.y()) - mask.getOriginY()) / cell));
        gc.setFill(labelPreview ? Color.web("#429BFF", 0.3) : roomHidePreview ? Color.web("#FF8A7A", 0.3)
                : room.leaked() ? Color.web("#FFB020", 0.35) : Color.web("#7CFFB2", 0.3));
        BitSet cells = room.cells();
        double cellScreen = cell * camera.getZoom();
        for (int row = minRow; row <= maxRow; row++) {
            double y = renderer.worldToScreenY(mask.getOriginY() + row * cell, h, camera);
            int col = minCol;
            while (col <= maxCol) {
                if (!cells.get(row * cols + col)) {
                    col++;
                    continue;
                }
                int runStart = col;
                while (col <= maxCol && cells.get(row * cols + col)) {
                    col++;
                }
                double x = renderer.worldToScreenX(mask.getOriginX() + runStart * cell, w, camera);
                gc.fillRect(x, y, (col - runStart) * cellScreen + 0.5, cellScreen + 0.5);
            }
        }
    }

    private void drawOverlaySizeLabel(GraphicsContext gc) {
        DmProject.OverlayShape shape = draftOverlay;
        boolean circle = "circle".equals(shape.getType());
        if (!circle && !"rect".equals(shape.getType())) {
            return;
        }
        DmProject.CameraState cam = state.getProject().getViews().getDmCamera();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
        double cx;
        double cy;
        String text;
        if (circle) {
            cx = renderer.worldToScreenX(shape.getX(), w, cam);
            cy = renderer.worldToScreenY(shape.getY(), h, cam);
            text = formatTiles(shape.getRadius() / cell);
        } else {
            cx = renderer.worldToScreenX(shape.getX() + shape.getWidth() / 2.0, w, cam);
            cy = renderer.worldToScreenY(shape.getY() + shape.getHeight() / 2.0, h, cam);
            text = formatTiles(shape.getWidth() / cell) + " x " + formatTiles(shape.getHeight() / cell);
        }
        drawSizeLabel(gc, text, cx, cy);
    }

    private void drawSizeLabel(GraphicsContext gc, String text, double cx, double cy) {
        javafx.scene.text.Text measure = new javafx.scene.text.Text(text);
        measure.setFont(javafx.scene.text.Font.font("System", javafx.scene.text.FontWeight.BOLD, 16));
        double tw = measure.getLayoutBounds().getWidth();
        double th = measure.getLayoutBounds().getHeight();
        gc.setFill(Color.web("#000000", 0.65));
        gc.fillRoundRect(cx - tw / 2 - 8, cy - th / 2 - 4, tw + 16, th + 8, 8, 8);
        gc.setFont(measure.getFont());
        gc.setFill(Color.WHITE);
        gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.fillText(text, cx, cy);
        gc.setTextAlign(javafx.scene.text.TextAlignment.LEFT);
        gc.setTextBaseline(javafx.geometry.VPos.BASELINE);
    }

    private static String formatTiles(double tiles) {
        double rounded = Math.round(tiles * 10.0) / 10.0;
        return rounded == Math.floor(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
    }

    private void drawToolPreview(GraphicsContext gc) {
        if (resizingToken) {
            DmProject.TokenInstance token = findToken(state.getSelectedTokenId());
            if (token != null) {
                DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
                drawSizeLabel(gc, formatTiles(token.getSizeTiles()) + " tiles",
                        renderer.worldToScreenX(token.getX(), dmFogCanvas.getWidth(), camera),
                        renderer.worldToScreenY(token.getY(), dmFogCanvas.getHeight(), camera));
            }
        }
        if (state.getActiveTool() == EditorTool.ROOM_LABEL) {
            drawRoomPreview(gc);
            return;
        }
        if (state.getActiveTool() == EditorTool.WALL_ERASE) {
            drawErasePreview(gc);
            return;
        }
        if (draftOverlay != null) {
            drawOverlaySizeLabel(gc);
        }
        PortalSuggestion portalSuggestion = previewPortalSuggestion();
        if (portalSuggestion != null) {
            drawPortalSuggestion(gc, portalSuggestion);
        } else if (draftWall != null && (state.getActiveTool() != EditorTool.WALL_DRAW
                || (hoverInsideCanvas && geometryPreviewHover && !panningDmCamera && !pingArmed && !laserToolActive))) {
            DmProject.CameraState wallCamera = state.getProject().getViews().getDmCamera();
            double ww = dmFogCanvas.getWidth();
            double wh = dmFogCanvas.getHeight();
            double[] endpoint = state.getActiveTool() == EditorTool.WALL_DRAW
                    ? snapWallPoint(hoverWorldX, hoverWorldY, roomHidePreview)
                    : new double[]{draftWall.getX2(), draftWall.getY2()};
            gc.setStroke(Color.web("#FFD24A"));
            gc.setLineWidth(3);
            gc.strokeLine(renderer.worldToScreenX(draftWall.getX1(), ww, wallCamera), renderer.worldToScreenY(draftWall.getY1(), wh, wallCamera),
                    renderer.worldToScreenX(endpoint[0], ww, wallCamera), renderer.worldToScreenY(endpoint[1], wh, wallCamera));
            if (state.getActiveTool() == EditorTool.WALL_DRAW) {
                gc.setFill(Color.web("#FFD24A"));
                gc.fillOval(renderer.worldToScreenX(draftWall.getX1(), ww, wallCamera) - 4,
                        renderer.worldToScreenY(draftWall.getY1(), wh, wallCamera) - 4, 8, 8);
                gc.fillOval(renderer.worldToScreenX(endpoint[0], ww, wallCamera) - 4,
                        renderer.worldToScreenY(endpoint[1], wh, wallCamera) - 4, 8, 8);
            }
        }
        if ((state.getActiveTool() == EditorTool.AOE_BRUSH || state.getActiveTool() == EditorTool.AOE_LINE) && hoverInsideCanvas) {
            DmProject.CameraState brushCamera = state.getProject().getViews().getDmCamera();
            double bcx = renderer.worldToScreenX(hoverWorldX, dmFogCanvas.getWidth(), brushCamera);
            double bcy = renderer.worldToScreenY(hoverWorldY, dmFogCanvas.getHeight(), brushCamera);
            double br = brushRadiusWorld() * brushCamera.getZoom();
            gc.setStroke(Color.web("#FFFFFF", 0.9));
            gc.setLineWidth(1.5);
            gc.setLineDashes(6, 4);
            gc.strokeOval(bcx - br, bcy - br, br * 2, br * 2);
            gc.setLineDashes((double[]) null);
            return;
        }
        if (!state.getActiveTool().isFogTool()) {
            return;
        }
        if (state.getActiveTool() == EditorTool.REVEAL_ROOM) {
            drawRoomPreview(gc);
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        Color stroke = state.getActiveTool().reveal() ? Color.web("#7CFFB2") : Color.web("#FF8A7A");
        gc.setStroke(stroke);
        gc.setLineWidth(1.5);
        gc.setLineDashes(6, 4);
        if (state.getActiveTool().rect()) {
            if (fogDragging) {
                double x1 = renderer.worldToScreenX(fogDragStartWorldX, w, camera);
                double y1 = renderer.worldToScreenY(fogDragStartWorldY, h, camera);
                double x2 = renderer.worldToScreenX(fogCurrentWorldX, w, camera);
                double y2 = renderer.worldToScreenY(fogCurrentWorldY, h, camera);
                gc.setFill(stroke.deriveColor(0, 1, 1, 0.15));
                gc.fillRect(Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
                gc.strokeRect(Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
            }
        } else if (hoverInsideCanvas) {
            double cx = renderer.worldToScreenX(hoverWorldX, w, camera);
            double cy = renderer.worldToScreenY(hoverWorldY, h, camera);
            double r = brushRadiusWorld() * camera.getZoom();
            gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
        }
        gc.setLineDashes((double[]) null);
    }

    // ---- Project switching & control sync ----

    private OnlinePlayerMap currentOnlineMap() {
        return new OnlinePlayerMap(state.getProject(), currentSaveTarget(),
                state.getMultiLevelManifest() != null ? state.getMultiLevelManifest().getId() : state.getProject().getId(),
                state.getCurrentLevelId() != null ? state.getCurrentLevelId() : state.getProject().getId(),
                openMapFile() == null ? "Unsaved new map" : MapBrowser.displayName(openMapFile()),
                currentLevel() == null ? null : currentLevel().getName(), showPlayerGrid);
    }

    private static boolean sameOnlineMap(OnlinePlayerMap map, Path file, LevelContext level, DmProject next) {
        if (map.target() == null) return file == null && map.project().getId().equals(next.getId());
        Path wanted = level == null ? file : level.manifestFile();
        Path existing = map.target().manifest() == null ? map.target().file() : map.target().manifest();
        if (wanted == null || !wanted.toAbsolutePath().normalize().equals(existing.toAbsolutePath().normalize())) return false;
        return level == null ? map.target().manifest() == null
                : java.util.Objects.equals(map.target().levelId(), level.levelId());
    }

    private boolean onlineHosted() {
        return onlineController != null && onlineController.running();
    }

    private String liveOnlineMapKey() {
        return currentOnlineMap().key();
    }

    private List<dmmt.online.Campaign.Player> onlineCampaignPlayers() {
        var campaign = onlineController == null ? null : onlineController.campaign();
        return campaign == null || campaign.getPlayers() == null ? List.of() : campaign.getPlayers();
    }

    private String validOnlineMapKey(String key, String live) {
        return key != null && (key.equals(live) || onlinePlayerMaps.containsKey(key)) ? key : null;
    }

    /** The map key a player is on; {@code null} resolves the default location for players without one. */
    private String onlineMapKeyOf(String playerId, String live) {
        String key = playerId == null ? null : validOnlineMapKey(onlinePlayerLocations.get(playerId), live);
        if (key == null) key = validOnlineMapKey(onlineDefaultMapKey, live);
        return key == null ? live : key;
    }

    private boolean onlineMapOccupied(String key, String live) {
        List<dmmt.online.Campaign.Player> players = onlineCampaignPlayers();
        if (players.isEmpty()) return key.equals(onlineMapKeyOf(null, live));
        return players.stream().anyMatch(player -> key.equals(onlineMapKeyOf(player.getId(), live)));
    }

    private String onlinePlayerNamesOn(String key, String live) {
        return onlineCampaignPlayers().stream()
                .filter(player -> key.equals(onlineMapKeyOf(player.getId(), live)))
                .map(player -> player.getName() == null || player.getName().isBlank() ? player.getId() : player.getName())
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static String onlineMapLabel(OnlinePlayerMap map) {
        return map.levelName() == null || map.levelName().isBlank() ? map.mapName() : map.mapName() + " - " + map.levelName();
    }

    private ParkedOnlineMap parkedOnlineMap(DmProject candidate) {
        if (candidate == null) return null;
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            if (entry.map.project() == candidate) return entry;
        }
        return null;
    }

    private ParkedOnlineMap parkedOnlineMap(Path file, LevelContext level, DmProject next) {
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            if (sameOnlineMap(entry.map, file, level, next)) return entry;
        }
        return null;
    }

    private static dmmt.online.OnlineSessionController.PlayerMap toControllerMap(OnlinePlayerMap map) {
        return new dmmt.online.OnlineSessionController.PlayerMap(map.project(),
                map.target() == null ? null : map.target().file(), map.mapId(), map.levelId(),
                map.mapName(), map.showGrid());
    }

    private void clearOnlinePlayerMaps() {
        onlinePlayerMaps.clear();
        onlinePlayerLocations.clear();
        onlineDefaultMapKey = null;
    }

    private void saveOnlinePlayerMap(ParkedOnlineMap entry) throws IOException {
        if (!entry.dirty) return;
        OnlinePlayerMap map = entry.map;
        SaveTarget target = map.target();
        if (target == null && map.project().getId().equals(startupProjectId)
                && !hasContent(map.project()) && map.project().getInteractables().isEmpty()) {
            return;
        }
        if (target == null) throw new IOException("The players' map has not been saved. Return to it and save it first.");
        if (!Files.isRegularFile(target.file()) || target.manifest() != null && !Files.isRegularFile(target.manifest())) {
            throw new IOException("The players' map no longer exists at " + target.displayName() + ".");
        }
        DmProject snapshot = projectService.copy(map.project());
        if (target.manifest() == null) projectService.save(target.file(), snapshot);
        else mapLibrary.multiLevels().saveInactiveLevel(target.manifest(), target.levelId(), snapshot);
        entry.dirty = false;
        lastOnlineMapSaveNanos = System.nanoTime();
    }

    /** Saves every changed map online players are on but the DM is not; reports the first failure after trying all. */
    private void saveOnlinePlayerMap() throws IOException {
        IOException failure = null;
        for (ParkedOnlineMap entry : List.copyOf(onlinePlayerMaps.values())) {
            try {
                saveOnlinePlayerMap(entry);
            } catch (IOException ex) {
                if (failure == null) failure = ex;
            }
        }
        if (failure != null) throw failure;
    }

    /** Saves and drops parked maps no player is on and forgets stale locations; nothing is dropped if a save fails. */
    private void pruneOnlinePlayerMaps() throws IOException {
        String live = liveOnlineMapKey();
        List<ParkedOnlineMap> unused = new ArrayList<>();
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            if (!onlineMapOccupied(entry.map.key(), live)) unused.add(entry);
        }
        for (ParkedOnlineMap entry : unused) saveOnlinePlayerMap(entry);
        for (ParkedOnlineMap entry : unused) onlinePlayerMaps.remove(entry.map.key());
        onlinePlayerLocations.values().removeIf(key -> validOnlineMapKey(key, live) == null);
        if (live.equals(onlineDefaultMapKey) || validOnlineMapKey(onlineDefaultMapKey, live) == null) {
            onlineDefaultMapKey = null;
        }
        List<dmmt.online.Campaign.Player> players = onlineCampaignPlayers();
        if (onlineDefaultMapKey != null && !players.isEmpty() && players.stream()
                .noneMatch(player -> onlineDefaultMapKey.equals(onlineMapKeyOf(player.getId(), live)))) {
            onlineDefaultMapKey = null;
        }
    }

    private void reportOnlineMapFailure(String header, Throwable failure) {
        statusFailure(header + ": " + failure.getMessage(), failure);
        if (!apiActionRunning && primaryStage != null && primaryStage.isShowing()) {
            Dialogs.error(primaryStage, header, failure.getMessage());
        }
    }

    /** Pulls every online player to the open map and level. */
    private void pullOnlinePlayers() {
        pullOnlinePlayers(null);
    }

    /** Pulls the given players (all when {@code null}) to the open map and level; others stay where they are. */
    private void pullOnlinePlayers(Set<String> selected) {
        if (!onlineHosted() || state.getProject() == null) return;
        if (state.isIoBusy()) {
            status("Wait for the current map operation before pulling players.");
            return;
        }
        try {
            String live = liveOnlineMapKey();
            List<dmmt.online.Campaign.Player> players = onlineCampaignPlayers();
            boolean all = selected == null
                    || players.stream().allMatch(player -> selected.contains(player.getId()));
            Map<String, String> previousLocations = new LinkedHashMap<>(onlinePlayerLocations);
            String previousDefault = onlineDefaultMapKey;
            if (all) {
                onlinePlayerLocations.clear();
                onlineDefaultMapKey = null;
            } else {
                Map<String, String> pinned = new LinkedHashMap<>();
                for (var player : players) {
                    pinned.put(player.getId(), selected.contains(player.getId())
                            ? live : onlineMapKeyOf(player.getId(), live));
                }
                onlinePlayerLocations.clear();
                onlinePlayerLocations.putAll(pinned);
            }
            try {
                pruneOnlinePlayerMaps();
            } catch (IOException | RuntimeException failure) {
                onlinePlayerLocations.clear();
                onlinePlayerLocations.putAll(previousLocations);
                onlineDefaultMapKey = previousDefault;
                throw failure;
            }
            onlineController.publishNow();
            updateOnlineMapControls();
            if (mapBrowser != null) mapBrowser.updateCurrentMap();
            status(all ? "Players moved to the current map and level."
                    : "Selected players moved to the current map and level.");
        } catch (IOException | RuntimeException ex) {
            reportOnlineMapFailure("Could not pull players", ex);
            if (apiActionRunning) {
                throw new LocalApiServer.ApiException(500, "Could not pull players: " + ex.getMessage());
            }
        }
    }

    /** Menus only open for a click on a visible button; API commands and hidden controls act directly. */
    private boolean canShowOnlineMapMenu(Button button) {
        return !apiActionRunning && button.isVisible() && button.getScene() != null
                && button.getScene().getWindow() != null && button.getScene().getWindow().isShowing();
    }

    private void showPullPlayersMenu() {
        if (!onlineHosted() || state.isIoBusy() || state.getProject() == null) return;
        if (!canShowOnlineMapMenu(pullPlayersButton)) {
            pullOnlinePlayers();
            return;
        }
        List<dmmt.online.Campaign.Player> players = onlineCampaignPlayers();
        if (players.isEmpty()) {
            pullOnlinePlayers();
            return;
        }
        String live = liveOnlineMapKey();
        Set<String> connected = new HashSet<>();
        for (var entry : onlineController.roster()) {
            if (entry.connections() > 0 && entry.playerId() != null) connected.add(entry.playerId());
        }
        ContextMenu menu = new ContextMenu();
        javafx.scene.control.CheckBox selectAll = new javafx.scene.control.CheckBox("Select all");
        List<javafx.scene.control.CheckBox> boxes = new ArrayList<>();
        Button pull = new Button("Pull");
        pull.setDefaultButton(true);
        pull.setDisable(true);
        Runnable sync = () -> {
            long count = boxes.stream().filter(javafx.scene.control.CheckBox::isSelected).count();
            selectAll.setIndeterminate(count > 0 && count < boxes.size());
            selectAll.setSelected(count == boxes.size());
            pull.setDisable(count == 0);
        };
        VBox list = new VBox(4);
        for (var player : players) {
            String key = onlineMapKeyOf(player.getId(), live);
            ParkedOnlineMap parked = onlinePlayerMaps.get(key);
            String where = key.equals(live) || parked == null ? "this map" : onlineMapLabel(parked.map);
            String name = player.getName() == null || player.getName().isBlank() ? player.getId() : player.getName();
            javafx.scene.control.CheckBox box = new javafx.scene.control.CheckBox(name + " (" + where
                    + (connected.contains(player.getId()) ? "" : ", offline") + ")");
            box.setUserData(player.getId());
            box.setOnAction(event -> sync.run());
            boxes.add(box);
            list.getChildren().add(box);
        }
        selectAll.setOnAction(event -> {
            boolean select = selectAll.isSelected();
            boxes.forEach(box -> box.setSelected(select));
            sync.run();
        });
        pull.setOnAction(event -> {
            Set<String> chosen = new HashSet<>();
            for (var box : boxes) if (box.isSelected()) chosen.add((String) box.getUserData());
            menu.hide();
            pullOnlinePlayers(chosen);
        });
        VBox content = new VBox(6, selectAll, new javafx.scene.control.Separator(), list, pull);
        content.setPadding(new Insets(4));
        javafx.scene.control.CustomMenuItem item = new javafx.scene.control.CustomMenuItem(content, false);
        menu.getItems().add(item);
        menu.show(pullPlayersButton, javafx.geometry.Side.BOTTOM, 0, 0);
    }

    private void returnToOnlinePlayers() {
        if (state.isIoBusy() || onlinePlayerMaps.isEmpty()) return;
        returnToOnlinePlayers(onlinePlayerMaps.values().iterator().next());
    }

    private void returnToOnlinePlayers(ParkedOnlineMap entry) {
        if (state.isIoBusy() || !onlinePlayerMaps.containsValue(entry)) return;
        SaveTarget target = entry.map.target();
        if (target == null) {
            leaveCurrentMap(() -> switchProject(entry.map.project(), null));
        } else {
            switchToMap(target.manifest() == null ? target.file() : target.manifest(), target.levelId());
        }
    }

    private void showReturnToPlayersMenu() {
        if (state.isIoBusy() || onlinePlayerMaps.isEmpty()) return;
        if (onlinePlayerMaps.size() == 1 || !canShowOnlineMapMenu(returnToPlayersButton)) {
            returnToOnlinePlayers();
            return;
        }
        String live = liveOnlineMapKey();
        ContextMenu menu = new ContextMenu();
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            String names = onlinePlayerNamesOn(entry.map.key(), live);
            MenuItem item = new MenuItem(onlineMapLabel(entry.map) + (names.isEmpty() ? "" : " (" + names + ")"));
            item.setOnAction(event -> returnToOnlinePlayers(entry));
            menu.getItems().add(item);
        }
        menu.show(returnToPlayersButton, javafx.geometry.Side.BOTTOM, 0, 0);
    }

    private void updateOnlineMapControls() {
        if (onlineMapControls == null) return;
        boolean hosted = onlineHosted();
        onlineMapControls.setVisible(hosted);
        onlineMapControls.setManaged(hosted);
        pullPlayersButton.setDisable(!hosted || onlinePlayerMaps.isEmpty() || state.isIoBusy());
        returnToPlayersButton.setDisable(!hosted || onlinePlayerMaps.isEmpty() || state.isIoBusy());
    }

    private HBox createOnlineMapControls() {
        pullPlayersButton = new Button("Pull players");
        Icons.tooltip(pullPlayersButton, "Choose online players to pull to this map and level");
        pullPlayersButton.setOnAction(event -> showPullPlayersMenu());
        returnToPlayersButton = new Button("Return to players' map");
        Icons.tooltip(returnToPlayersButton, "Return to a map and level online players are on");
        returnToPlayersButton.setOnAction(event -> showReturnToPlayersMenu());
        dmControlVisibility.register("online.pullPlayers", pullPlayersButton);
        dmControlVisibility.register("online.returnToPlayers", returnToPlayersButton);
        HBox controls = new HBox(6, pullPlayersButton, returnToPlayersButton);
        controls.getStyleClass().add("level-switcher");
        controls.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        return controls;
    }

    private void switchProject(DmProject next, Path file) {
        switchProject(next, file, null);
    }

    private void prepareOnlineMapSwitch(DmProject next, Path file, LevelContext level) throws IOException {
        if (onlineHosted() && state.getProject() != null && next != state.getProject()) {
            OnlinePlayerMap live = currentOnlineMap();
            String previousDefault = onlineDefaultMapKey;
            boolean parkedHere = false;
            try {
                if (!onlinePlayerMaps.containsKey(live.key()) && onlineMapOccupied(live.key(), live.key())) {
                    ParkedOnlineMap entry = new ParkedOnlineMap(live);
                    entry.lighting.acceptCommittedState(live.project());
                    onlinePlayerMaps.put(live.key(), entry);
                    parkedHere = true;
                    if (onlineDefaultMapKey == null) onlineDefaultMapKey = live.key();
                }
                ParkedOnlineMap returning = parkedOnlineMap(file, level, next);
                if (returning != null && returning.map.target() != null) saveOnlinePlayerMap(returning);
                if (Tuning.ONLINE_AUTO_PULL_PLAYERS.get()) {
                    for (ParkedOnlineMap entry : List.copyOf(onlinePlayerMaps.values())) {
                        if (entry != returning) saveOnlinePlayerMap(entry);
                    }
                }
            } catch (IOException | RuntimeException failure) {
                if (parkedHere) onlinePlayerMaps.remove(live.key());
                onlineDefaultMapKey = previousDefault;
                throw failure;
            }
        }
    }

    private void switchProject(DmProject next, Path file, LevelContext level) {
        if (measureDraft != null) cancelMeasureDraft();
        measurementDrag = null;
        state.setSelectedMeasurementId(null);
        try {
            prepareOnlineMapSwitch(next, file, level);
        } catch (IOException ex) {
            reportOnlineMapFailure("Could not save the players' map", ex);
            throw new IllegalStateException("Could not save the players' map: " + ex.getMessage(), ex);
        }
        if (onlineHosted() && state.getProject() != null && next != state.getProject()) {
            ParkedOnlineMap returning = parkedOnlineMap(file, level, next);
            if (returning != null) {
                next = returning.map.project();
                if (level != null && level.manifest().getShared() != null) {
                    mapLibrary.multiLevels().applyShared(level.manifest().getShared(), next);
                }
                onlinePlayerMaps.remove(returning.map.key());
            }
            if (Tuning.ONLINE_AUTO_PULL_PLAYERS.get()) clearOnlinePlayerMaps();
        }
        LOG.info("Activating map {}{}", file, level == null ? "" : " (level " + level.levelId() + " of " + level.manifestFile() + ")");
        if (remoteMapsHost != null) remoteMapsHost.invalidate();
        prefetchGeneration++;
        cancelImageAdds();
        if (adjacentPrefetch != null) {
            adjacentPrefetch.close();
            adjacentPrefetch = null;
        }
        levelPreviews.clear();
        finishNudge();
        finishPlayerViewportDrag();
        commitTextEdit();
        if (frozenPlayerProject == null) {
            capturePlayerTransition();
        }
        state.setProject(next);
        if (onlinePanel != null && onlinePanel.selectedCampaign() != null) {
            dmmt.online.ActorTokenArtwork.synchronize(state.getProject(), onlinePanel.selectedCampaign(), onlineController.store());
        }
        state.setSelectedTokenId(null);
        tokenDragBefore = null;
        draggingToken = false;
        resizingToken = false;
        rotatingToken = false;
        state.getProject().getViews().setPlayerFrozen(false);
        state.setProjectFile(file);
        state.setMultiLevelFile(level == null ? null : level.manifestFile());
        state.setMultiLevelManifest(level == null ? null : level.manifest());
        state.setCurrentLevelId(level == null ? null : level.levelId());
        updateLevelSwitcher();
        new FogService().ensureMask(state.getProject());
        centerUnsetCameras(state.getProject());
        lightingEngine.reset();
        roomBarrier = null;
        roomPreview = null;
        geometryPreviewHover = false;
        clearGroup();
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        state.setSelectedOverlayId(null);
        draftOverlay = null;
        draftWall = null;
        draggingOverlay = false;
        resizingOverlay = false;
        state.setSelectedTextId(null);
        draftText = null;
        draggingText = false;
        resizingTextHandle = -1;
        fogDragging = false;
        editorHistory.clearStacks();
        editorHistory.bumpVersion();
        editorHistory.feedback().clear();
        savedFingerprint = fingerprintOrNull(state.getProject());
        syncControlsFromProject();
        if (state.getActiveTool() == EditorTool.TEXT) {
            loadTextSettingsIntoControls();
        }
        if (mapBrowser != null) {
            mapBrowser.updateCurrentMap();
        }
        updateOnlineMapControls();
        if (onlineController != null && onlineController.running()) onlineController.publishNow();
        updateWindowTitle();
        scheduleAdjacentPrefetch();
        if (remoteWorkspaceHost != null) {
            receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
            state.getProject().getViews().setPlayerFrozen(frozenPlayerProject != null);
            remoteCommitPending = false;
            remoteWorkspaceHost.switchedContext();
            remoteViewStamp = remoteViewStamp();
        }
    }

    private static ImagePyramidStore.Viewport imageViewport(Canvas canvas) {
        if (canvas == null) {
            return null;
        }
        var window = canvas.getScene() == null ? null : canvas.getScene().getWindow();
        double scale = window == null ? 1 : Math.max(window.getOutputScaleX(), window.getOutputScaleY());
        return new ImagePyramidStore.Viewport(canvas.getWidth(), canvas.getHeight(), Math.max(1, scale));
    }

    private void scheduleAdjacentPrefetch() {
        long generation = ++prefetchGeneration;
        if (adjacentPrefetch != null) {
            adjacentPrefetch.close();
            adjacentPrefetch = null;
        }
        if (stopping || state.getMultiLevelFile() == null || state.getMultiLevelManifest() == null) {
            return;
        }
        Path manifestFile = state.getMultiLevelFile();
        List<MultiLevelManifest.Level> levels = List.copyOf(state.getMultiLevelManifest().getLevels());
        DmProject expectedProject = state.getProject();
        ImagePyramidStore.Viewport dm = imageViewport(dmBaseCanvas);
        ImagePyramidStore.Viewport player = imageViewport(playerBaseCanvas);
        adjacentPrefetch = new AdjacentLevelPrefetch<>((file, cancelled) -> {
            String id = levels.stream().filter(level -> MultiLevelService.levelFile(manifestFile, level).equals(file))
                    .map(MultiLevelManifest.Level::getId).findFirst().orElseThrow();
            DmProject floor = mapLibrary.multiLevels().loadLevelForPreparation(manifestFile, id).project();
            centerUnsetCameras(floor);
            return ImagePyramidStore.shared().prepareProject(floor, file, dm, player, true, cancelled);
        }, (file, failure) -> Platform.runLater(() -> {
            if (generation == prefetchGeneration && state.getProject() == expectedProject) {
                statusFailure("Could not prepare adjacent level " + MapBrowser.displayName(file) + ": " + failure.getMessage(), failure);
            }
        }));
        adjacentPrefetch.update(AdjacentLevelPrefetch.adjacentFiles(state.getMultiLevelFile(), state.getMultiLevelManifest(), state.getCurrentLevelId()));
    }

    /** Cameras still at the origin have never been positioned, so start them at the middle of the map. */
    private void centerUnsetCameras(DmProject target) {
        double[] bounds = new FogService().contentBounds(target);
        double centerX = (bounds[0] + bounds[2]) / 2.0;
        double centerY = (bounds[1] + bounds[3]) / 2.0;
        for (DmProject.CameraState camera : List.of(target.getViews().getDmCamera(), target.getViews().getPlayerCamera())) {
            if (camera.getX() == 0 && camera.getY() == 0) {
                camera.setX(centerX);
                camera.setY(centerY);
            }
        }
    }

    private void syncControlsFromProject() {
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
                freezePlayerButton.setSelected(remoteWorkspaceReplica == null
                        ? frozenPlayerProject != null : state.getProject().getViews().isPlayerFrozen());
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

    private double snapLayer(double value) {
        if (!snapLayersToGrid) {
            return value;
        }
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() / 2.0;
        return Math.round(value / step) * step;
    }

    private double[] snapWallPoint(double worldX, double worldY, boolean free) {
        if (free) {
            return new double[]{worldX, worldY};
        }
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() / 2.0;
        return new double[]{Math.round(worldX / step) * step, Math.round(worldY / step) * step};
    }

    private void placeWallPoint(double worldX, double worldY, boolean free) {
        double[] point = snapWallPoint(worldX, worldY, free);
        if (draftWall != null) {
            if (distance(draftWall.getX1(), draftWall.getY1(), point[0], point[1]) < 2) {
                return;
            }
            DmProject.WallSegment wall = DmProject.WallSegment.builder()
                    .x1(draftWall.getX1()).y1(draftWall.getY1()).x2(point[0]).y2(point[1]).build();
            editorHistory.executeWithFog("Add wall", () -> state.getProject().getWalls().add(wall),
                    () -> state.getProject().getWalls().remove(wall));
        }
        draftWall = DmProject.WallSegment.builder()
                .x1(point[0]).y1(point[1]).x2(point[0]).y2(point[1]).build();
    }

    private void finishWallDraw() {
        DmProject.WallSegment wall = draftWall;
        PortalSuggestion suggestion = pressedPortalSuggestion;
        draftWall = null;
        pressedPortalSuggestion = null;
        boolean portalTool = state.getActiveTool() == EditorTool.DOOR_DRAW || state.getActiveTool() == EditorTool.WINDOW_DRAW;
        if (distance(wall.getX1(), wall.getY1(), wall.getX2(), wall.getY2()) < 2) {
            if (portalTool && suggestion != null) {
                placeSuggestedPortal(suggestion, state.getActiveTool() == EditorTool.DOOR_DRAW ? "door" : "window");
            }
            return;
        }
        if (portalTool) {
            DmProject.Interactable portal = DmProject.Interactable.builder()
                    .id("portal-" + UUID.randomUUID())
                    .type(state.getActiveTool() == EditorTool.DOOR_DRAW ? "door" : "window")
                    .x1(wall.getX1()).y1(wall.getY1()).x2(wall.getX2()).y2(wall.getY2()).build();
            editorHistory.executeWithFog("Add " + portal.getType(), () -> state.getProject().getInteractables().add(portal),
                    () -> state.getProject().getInteractables().remove(portal));
        } else {
            editorHistory.execute("Add wall", () -> state.getProject().getWalls().add(wall), () -> state.getProject().getWalls().remove(wall));
        }
    }

    record PortalSuggestion(DmProject.WallSegment wall, double x1, double y1, double x2, double y2) {
    }

    /** One-tile door/window on the wall nearest the cursor, or {@code null} when no wall is close enough. */
    private PortalSuggestion suggestPortalOnWall(double worldX, double worldY, double zoom) {
        if (!renderer.isWallLayerVisible()) {
            return null;
        }
        double tile = state.getProject().getMap().getGrid().getPixelsPerCell();
        if (tile <= 0) {
            return null;
        }
        double tolerance = Tuning.WALL_PICK_RADIUS.get() / Math.max(0.01, zoom);
        DmProject.WallSegment nearest = null;
        double best = tolerance;
        for (DmProject.WallSegment wall : state.getProject().getWalls()) {
            if (distance(wall.getX1(), wall.getY1(), wall.getX2(), wall.getY2()) < 2) {
                continue;
            }
            double d = distanceToSegment(worldX, worldY, wall);
            if (d <= best) {
                best = d;
                nearest = wall;
            }
        }
        if (nearest == null) {
            return null;
        }
        double dx = nearest.getX2() - nearest.getX1();
        double dy = nearest.getY2() - nearest.getY1();
        double length = Math.hypot(dx, dy);
        double[] run = collinearWallRun(nearest, length);
        double ux = dx / length;
        double uy = dy / length;
        if (run[1] - run[0] < tile - 1e-6) {
            return new PortalSuggestion(nearest,
                    nearest.getX1() + ux * run[0], nearest.getY1() + uy * run[0],
                    nearest.getX1() + ux * run[1], nearest.getY1() + uy * run[1]);
        }
        double half = tile / 2.0;
        double start = (worldX - nearest.getX1()) * ux + (worldY - nearest.getY1()) * uy - half;
        boolean horizontal = Math.abs(dy) < 1e-6;
        boolean vertical = Math.abs(dx) < 1e-6;
        if (horizontal || vertical) {
            double origin = horizontal ? nearest.getX1() : nearest.getY1();
            double sign = Math.signum(horizontal ? dx : dy);
            double low = sign > 0 ? origin + start : origin - start - tile;
            low = Math.round(low / half) * half;
            start = sign > 0 ? low - origin : origin - low - tile;
        } else {
            start = Math.round(start / half) * half;
        }
        start = clamp(start, run[0], run[1] - tile);
        return new PortalSuggestion(nearest,
                nearest.getX1() + ux * start, nearest.getY1() + uy * start,
                nearest.getX1() + ux * (start + tile), nearest.getY1() + uy * (start + tile));
    }

    /**
     * Extent, measured along {@code base} from its first endpoint, of the continuous line formed by {@code base}
     * and every collinear wall that touches or overlaps it (directly or through other such walls).
     */
    private double[] collinearWallRun(DmProject.WallSegment base, double length) {
        double eps = 0.5;
        double ux = (base.getX2() - base.getX1()) / length;
        double uy = (base.getY2() - base.getY1()) / length;
        List<double[]> intervals = new ArrayList<>();
        for (DmProject.WallSegment wall : state.getProject().getWalls()) {
            double off1 = Math.abs((wall.getX1() - base.getX1()) * uy - (wall.getY1() - base.getY1()) * ux);
            double off2 = Math.abs((wall.getX2() - base.getX1()) * uy - (wall.getY2() - base.getY1()) * ux);
            if (off1 > eps || off2 > eps) {
                continue;
            }
            double a = (wall.getX1() - base.getX1()) * ux + (wall.getY1() - base.getY1()) * uy;
            double b = (wall.getX2() - base.getX1()) * ux + (wall.getY2() - base.getY1()) * uy;
            intervals.add(new double[]{Math.min(a, b), Math.max(a, b)});
        }
        double lo = 0;
        double hi = length;
        boolean grown = true;
        while (grown) {
            grown = false;
            for (double[] interval : intervals) {
                if (interval[0] <= hi + eps && interval[1] >= lo - eps
                        && (interval[0] < lo || interval[1] > hi)) {
                    lo = Math.min(lo, interval[0]);
                    hi = Math.max(hi, interval[1]);
                    grown = true;
                }
            }
        }
        return new double[]{lo, hi};
    }

    /** Pieces of {@code wall} left after cutting out the portal span, or {@code null} if the wall does not run through it. */
    static List<DmProject.WallSegment> cutWallAroundPortal(DmProject.WallSegment wall,
                                                           double px1, double py1, double px2, double py2) {
        double eps = 0.5;
        double dx = px2 - px1;
        double dy = py2 - py1;
        double span = Math.hypot(dx, dy);
        if (span < 1e-9) {
            return null;
        }
        double ux = dx / span;
        double uy = dy / span;
        double off1 = Math.abs((wall.getX1() - px1) * uy - (wall.getY1() - py1) * ux);
        double off2 = Math.abs((wall.getX2() - px1) * uy - (wall.getY2() - py1) * ux);
        if (off1 > eps || off2 > eps) {
            return null;
        }
        double a = (wall.getX1() - px1) * ux + (wall.getY1() - py1) * uy;
        double b = (wall.getX2() - px1) * ux + (wall.getY2() - py1) * uy;
        if (Math.max(a, b) <= eps || Math.min(a, b) >= span - eps) {
            return null;
        }
        List<DmProject.WallSegment> pieces = new ArrayList<>();
        double nearEnd = a < b ? 0 : span;
        double farEnd = a < b ? span : 0;
        if (Math.abs(nearEnd - a) > eps && (a < b ? a < nearEnd : a > nearEnd)) {
            pieces.add(DmProject.WallSegment.builder().x1(wall.getX1()).y1(wall.getY1())
                    .x2(px1 + ux * nearEnd).y2(py1 + uy * nearEnd).build());
        }
        if (Math.abs(b - farEnd) > eps && (a < b ? b > farEnd : b < farEnd)) {
            pieces.add(DmProject.WallSegment.builder().x1(px1 + ux * farEnd).y1(py1 + uy * farEnd)
                    .x2(wall.getX2()).y2(wall.getY2()).build());
        }
        return pieces;
    }

    private void placeSuggestedPortal(PortalSuggestion suggestion, String type) {
        DmProject.Interactable portal = DmProject.Interactable.builder()
                .id("portal-" + UUID.randomUUID())
                .type(type)
                .x1(suggestion.x1()).y1(suggestion.y1()).x2(suggestion.x2()).y2(suggestion.y2()).build();
        List<DmProject.WallSegment> before = new ArrayList<>(state.getProject().getWalls());
        List<DmProject.WallSegment> after = new ArrayList<>();
        for (DmProject.WallSegment wall : before) {
            List<DmProject.WallSegment> pieces = cutWallAroundPortal(wall,
                    suggestion.x1(), suggestion.y1(), suggestion.x2(), suggestion.y2());
            if (pieces == null) {
                after.add(wall);
            } else {
                after.addAll(pieces);
            }
        }
        editorHistory.executeWithFog("Add " + type, () -> {
            state.getProject().getWalls().clear();
            state.getProject().getWalls().addAll(after);
            state.getProject().getInteractables().add(portal);
        }, () -> {
            state.getProject().getInteractables().remove(portal);
            state.getProject().getWalls().clear();
            state.getProject().getWalls().addAll(before);
        });
    }

    private PortalSuggestion previewPortalSuggestion() {
        if (state.getActiveTool() != EditorTool.DOOR_DRAW && state.getActiveTool() != EditorTool.WINDOW_DRAW) {
            return null;
        }
        if (draftWall != null) {
            return distance(draftWall.getX1(), draftWall.getY1(), draftWall.getX2(), draftWall.getY2()) < 2
                    ? pressedPortalSuggestion : null;
        }
        if (!hoverInsideCanvas || !geometryPreviewHover || roomHidePreview || editingTextId != null
                || panningDmCamera || pingArmed || laserToolActive) {
            return null;
        }
        return suggestPortalOnWall(hoverWorldX, hoverWorldY, state.getProject().getViews().getDmCamera().getZoom());
    }

    private void drawPortalSuggestion(GraphicsContext gc, PortalSuggestion suggestion) {
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        double sx1 = renderer.worldToScreenX(suggestion.x1(), w, camera);
        double sy1 = renderer.worldToScreenY(suggestion.y1(), h, camera);
        double sx2 = renderer.worldToScreenX(suggestion.x2(), w, camera);
        double sy2 = renderer.worldToScreenY(suggestion.y2(), h, camera);
        gc.save();
        gc.setStroke(Color.web("#FFD24A", 0.95));
        gc.setLineWidth(6);
        gc.setLineCap(javafx.scene.shape.StrokeLineCap.BUTT);
        gc.strokeLine(sx1, sy1, sx2, sy2);
        gc.setFill(Color.web("#FFD24A"));
        gc.fillOval(sx1 - 4, sy1 - 4, 8, 8);
        gc.fillOval(sx2 - 4, sy2 - 4, 8, 8);
        gc.restore();
    }

    private record EraseTarget(DmProject.WallSegment wall, DmProject.Interactable portal) {
    }

    private EraseTarget pickEraseTarget(double worldX, double worldY, double zoom) {
        if (!renderer.isWallLayerVisible()) {
            return null;
        }
        DmProject.Interactable badge = pickInteractableBadge(worldX, worldY);
        if (badge != null) {
            return new EraseTarget(null, badge);
        }
        double tolerance = Tuning.WALL_PICK_RADIUS.get() / Math.max(0.01, zoom);
        DmProject.WallSegment nearest = null;
        double best = tolerance;
        for (DmProject.WallSegment wall : state.getProject().getWalls()) {
            double d = distanceToSegment(worldX, worldY, wall);
            if (d <= best) {
                best = d;
                nearest = wall;
            }
        }
        DmProject.Interactable portal = pickInteractableLine(worldX, worldY);
        if (portal != null && pointToSegmentDistance(worldX, worldY,
                portal.getX1(), portal.getY1(), portal.getX2(), portal.getY2()) <= best) {
            return new EraseTarget(null, portal);
        }
        return nearest == null ? null : new EraseTarget(nearest, null);
    }

    private void eraseWallAt(double worldX, double worldY, double zoom) {
        EraseTarget target = pickEraseTarget(worldX, worldY, zoom);
        if (target == null) {
            return;
        }
        if (target.portal() != null) {
            deleteInteractable(target.portal());
        } else {
            DmProject.WallSegment wall = target.wall();
            int index = state.getProject().getWalls().indexOf(wall);
            editorHistory.executeWithFog("Erase wall", () -> state.getProject().getWalls().remove(wall),
                    () -> state.getProject().getWalls().add(Math.min(index, state.getProject().getWalls().size()), wall));
        }
    }

    private void deleteInteractable(DmProject.Interactable portal) {
        int index = state.getProject().getInteractables().indexOf(portal);
        if (index < 0) {
            return;
        }
        DmProject.WallSegment wall = DmProject.WallSegment.builder()
                .x1(portal.getX1()).y1(portal.getY1()).x2(portal.getX2()).y2(portal.getY2()).build();
        editorHistory.executeWithFog("Delete " + portal.getType(), () -> {
            state.getProject().getInteractables().remove(portal);
            state.getProject().getWalls().add(wall);
        }, () -> {
            state.getProject().getWalls().removeIf(existing -> existing == wall);
            state.getProject().getInteractables().add(Math.min(index, state.getProject().getInteractables().size()), portal);
        });
    }

    private void drawErasePreview(GraphicsContext gc) {
        if (!hoverInsideCanvas || !geometryPreviewHover || editingTextId != null
                || panningDmCamera || pingArmed || laserToolActive) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        EraseTarget target = pickEraseTarget(hoverWorldX, hoverWorldY, camera.getZoom());
        if (target == null) {
            return;
        }
        double x1 = target.portal() == null ? target.wall().getX1() : target.portal().getX1();
        double y1 = target.portal() == null ? target.wall().getY1() : target.portal().getY1();
        double x2 = target.portal() == null ? target.wall().getX2() : target.portal().getX2();
        double y2 = target.portal() == null ? target.wall().getY2() : target.portal().getY2();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        double sx1 = renderer.worldToScreenX(x1, w, camera);
        double sy1 = renderer.worldToScreenY(y1, h, camera);
        double sx2 = renderer.worldToScreenX(x2, w, camera);
        double sy2 = renderer.worldToScreenY(y2, h, camera);
        gc.save();
        gc.setStroke(Color.web("#FF6B6B", 0.95));
        gc.setLineWidth(8);
        gc.setLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        gc.strokeLine(sx1, sy1, sx2, sy2);
        if (target.portal() != null) {
            double radius = CanvasMapRenderer.INTERACTABLE_BADGE_RADIUS + 3;
            gc.setLineWidth(3);
            gc.strokeOval((sx1 + sx2) / 2 - radius, (sy1 + sy2) / 2 - radius, radius * 2, radius * 2);
        }
        gc.restore();
    }

    private double distanceToSegment(double px, double py, DmProject.WallSegment wall) {
        double dx = wall.getX2() - wall.getX1();
        double dy = wall.getY2() - wall.getY1();
        double lengthSq = dx * dx + dy * dy;
        double t = lengthSq == 0 ? 0 : clamp(((px - wall.getX1()) * dx + (py - wall.getY1()) * dy) / lengthSq, 0, 1);
        return distance(px, py, wall.getX1() + t * dx, wall.getY1() + t * dy);
    }

    // ---- Player scale (1 inch per tile) ----

    private int selectedScreenIndex() {
        if (remoteWorkspaceReplica != null) {
            return remotePlayerOutput() == null ? preferences.getInt(PREF_PLAYER_SCREEN_INDEX, 0)
                    : remotePlayerOutput().screenIndex();
        }
        int index = playerScreenSelector == null ? -1 : playerScreenSelector.getSelectionModel().getSelectedIndex();
        return index >= 0 ? index : preferences.getInt(PREF_PLAYER_SCREEN_INDEX, 0);
    }

    /** Stored diagonal for the selected screen, or an estimate from the OS-reported DPI. */
    private double loadScreenDiagonal() {
        if (remoteWorkspaceReplica != null) {
            var output = remotePlayerOutput();
            int index = output == null ? preferences.getInt(PREF_PLAYER_SCREEN_INDEX, 0) : output.screenIndex();
            double stored = preferences.getDouble(PREF_SCREEN_DIAGONAL_PREFIX + index, 0);
            if (stored >= diagonalMin()) return stored;
            if (output == null) return Tuning.PLAYER_DIAGONAL_FALLBACK.get();
            var screen = output.monitors().get(index);
            double guess = Math.hypot(screen.width() * screen.scaleX(), screen.height() * screen.scaleY())
                    / Math.max(48, screen.dpi());
            return Math.clamp(Math.round(guess * 2) / 2.0, diagonalMin(), diagonalMax());
        }
        List<Screen> screens = Screen.getScreens();
        int index = Math.max(0, Math.min(selectedScreenIndex(), screens.size() - 1));
        double stored = preferences.getDouble(PREF_SCREEN_DIAGONAL_PREFIX + index, 0);
        if (stored >= diagonalMin()) {
            return stored;
        }
        Screen screen = screens.isEmpty() ? Screen.getPrimary() : screens.get(index);
        Rectangle2D bounds = screen.getBounds();
        double physicalWidth = bounds.getWidth() * screen.getOutputScaleX();
        double physicalHeight = bounds.getHeight() * screen.getOutputScaleY();
        double dpi = Math.max(48, screen.getDpi());
        double guess = Math.hypot(physicalWidth, physicalHeight) / dpi;
        return Math.max(diagonalMin(), Math.min(diagonalMax(), Math.round(guess * 2) / 2.0));
    }

    /** Player-canvas pixels (device-independent) per physical inch on the selected screen. */
    private double playerPixelsPerInch() {
        if (remoteWorkspaceReplica != null) {
            var output = remotePlayerOutput();
            if (output == null) return 0;
            var monitor = output.monitors().get(output.screenIndex());
            return Math.hypot(monitor.width(), monitor.height()) / Math.max(1, loadScreenDiagonal());
        }
        Screen screen = resolveSelectedPlayerScreen();
        Rectangle2D bounds = screen.getBounds();
        double diagonal = screenInchesSpinner == null || screenInchesSpinner.getValue() == null
                ? Tuning.PLAYER_DIAGONAL_FALLBACK.get() : screenInchesSpinner.getValue();
        return Math.hypot(bounds.getWidth(), bounds.getHeight()) / Math.max(1, diagonal);
    }

    /** Keeps the player camera zoom so that one map tile measures the configured number of inches. */
    private void applyPlayerScale() {
        if (remoteWorkspaceReplica != null || playerStage == null
                || tileInchesSpinner == null || tileInchesSpinner.getValue() == null) {
            return;
        }
        double ppi = playerPixelsPerInch();
        applyScaleTo(state.getProject().getViews().getPlayerCamera(), state.getProject(), ppi);
        if (frozenPlayerProject != null && frozenPlayerCamera != null) {
            applyScaleTo(frozenPlayerCamera, frozenPlayerProject, ppi);
        }
    }

    private void applyScaleTo(DmProject.CameraState camera, DmProject target, double ppi) {
        double cell = Math.max(1, target.getMap().getGrid().getPixelsPerCell());
        double step = clamp(target.getViews().getPlayerZoomStep(), Tuning.PLAYER_ZOOM_MIN_STEP.get(), Tuning.PLAYER_ZOOM_MAX_STEP.get());
        double zoom = clamp(ppi * tileInchesSpinner.getValue() * Math.pow(2, step) / cell,
                Math.min(Tuning.PLAYER_ZOOM_MIN.get(), Tuning.PLAYER_ZOOM_MAX.get()), Math.max(Tuning.PLAYER_ZOOM_MIN.get(), Tuning.PLAYER_ZOOM_MAX.get()));
        if (Math.abs(camera.getZoom() - zoom) > 1e-4) {
            camera.setZoom(zoom);
        }
    }

    private void drawScaleTestSquare(GraphicsContext gc) {
        double size = playerPixelsPerInch();
        double x = (playerFogCanvas.getWidth() - size) / 2.0;
        double y = (playerFogCanvas.getHeight() - size) / 2.0;
        gc.setFill(Color.color(1, 1, 1, 0.85));
        gc.fillRect(x, y, size, size);
        gc.setStroke(Color.RED);
        gc.setLineWidth(2);
        gc.strokeRect(x, y, size, size);
        gc.setFill(Color.BLACK);
        gc.fillText("1 inch", x + size / 2.0 - 16, y + size / 2.0 + 4);
    }

    private static int clampFps(int fps) {
        return Math.max(1, Math.min(Tuning.MAX_FPS.get(), fps));
    }

    private static double diagonalMin() {
        return Math.min(Tuning.PLAYER_DIAGONAL_MIN.get(), Tuning.PLAYER_DIAGONAL_MAX.get());
    }

    private static double diagonalMax() {
        return Math.max(Tuning.PLAYER_DIAGONAL_MIN.get(), Tuning.PLAYER_DIAGONAL_MAX.get());
    }

    private static int textMinFont() {
        return Math.min(Tuning.TEXT_MIN_FONT.get(), Tuning.TEXT_MAX_FONT.get());
    }

    private static int textMaxFont() {
        return Math.max(Tuning.TEXT_MIN_FONT.get(), Tuning.TEXT_MAX_FONT.get());
    }

    private static int clampFontSize(int size) {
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

    private void switchToMap(Path file) {
        switchToMap(file, null);
    }

    /**
     * Saves the open map and opens {@code file}. For a multilevel map {@code levelId} picks the level ({@code null}:
     * the level opened last, else the lowest one).
     */
    private void switchToMap(Path file, String levelId) {
        switchToMapAsync(file, levelId);
    }

    private java.util.concurrent.CompletableFuture<Void> switchToMapAsync(Path file, String levelId) {
        var completion = new java.util.concurrent.CompletableFuture<Void>();
        if (remoteWorkspaceReplica != null) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IOException("Use the host map browser to switch remote maps."));
        }
        Path target = file.toAbsolutePath().normalize();
        boolean multiLevel = MultiLevelService.isMultiLevelFile(target);
        if (multiLevel) {
            if (state.getMultiLevelFile() != null && target.equals(state.getMultiLevelFile().toAbsolutePath().normalize())
                    && (levelId == null || levelId.equals(state.getCurrentLevelId()))) {
                status("That level is already open.");
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
        } else if (state.getProjectFile() != null && target.equals(state.getProjectFile().toAbsolutePath().normalize())) {
            status("That map is already open.");
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        SaveTarget current = currentSaveTarget();
        DmProject snapshot;
        try {
            snapshot = current == null ? null : projectService.copy(state.getProject());
        } catch (IOException ex) {
            statusFailure("Could not switch map: " + ex.getMessage(), ex);
            return java.util.concurrent.CompletableFuture.failedFuture(ex);
        }
        if (state.isIoBusy()) {
            status("Still working on the previous file operation.");
            updateLevelSwitcher();
            return java.util.concurrent.CompletableFuture.failedFuture(new IOException("The host is finishing another file operation."));
        }
        boolean sameMultiLevel = multiLevel && state.getMultiLevelFile() != null
                && target.equals(state.getMultiLevelFile().toAbsolutePath().normalize());
        MultiLevelManifest.Level wanted = sameMultiLevel ? state.getMultiLevelManifest().findLevel(levelId) : null;
        ImagePyramidStore.PreparedImages prefetched = adjacentPrefetch != null && wanted != null
                ? adjacentPrefetch.take(MultiLevelService.levelFile(target, wanted)) : null;
        prefetchGeneration++;
        if (adjacentPrefetch != null) {
            adjacentPrefetch.clear();
        }
        levelPreviews.clear();
        ImagePyramidStore.Viewport dmViewport = imageViewport(dmBaseCanvas);
        ImagePyramidStore.Viewport playerViewport = imageViewport(playerBaseCanvas);
        String loadingName = wanted != null ? wanted.getName() : MapBrowser.displayName(file);
        setMapLoading(true, "Loading " + loadingName + "...");
        runInBackground(sameMultiLevel ? "Switching level..." : "Loading map...", "Could not switch map: ", () -> {
            if (snapshot != null) {
                saveTo(current, snapshot);
            }
            if (multiLevel) {
                MultiLevelService.LoadedLevel loaded = mapLibrary.multiLevels().loadLevelForPreparation(target, levelId);
                centerUnsetCameras(loaded.project());
                ImagePyramidStore.PreparedImages images = prefetched != null
                        && prefetched.matches(loaded.project(), loaded.levelFile(), dmViewport, playerViewport)
                        ? prefetched : ImagePyramidStore.shared().prepareProject(loaded.project(), loaded.levelFile(),
                        dmViewport, playerViewport, false, () -> false);
                return new LoadedProject(loaded.project(), loaded.levelFile(), LevelContext.of(target, loaded), images);
            }
            DmProject loaded = projectService.load(file);
            centerUnsetCameras(loaded);
            ImagePyramidStore.PreparedImages images = ImagePyramidStore.shared().prepareProject(loaded, file,
                    dmViewport, playerViewport, false, () -> false);
            return new LoadedProject(loaded, file, null, images);
        }, loaded -> {
            try {
                prepareOnlineMapSwitch(loaded.project(), loaded.file(), loaded.level());
                if (loaded.level() != null) {
                    LevelContext context = loaded.level();
                    var level = context.manifest().findLevel(context.levelId());
                    mapLibrary.multiLevels().activateLevel(context.manifestFile(),
                            new MultiLevelService.LoadedLevel(context.manifest(), level, loaded.file(), loaded.project()));
                }
                ImagePyramidStore.shared().adopt(loaded.images());
                switchProject(loaded.project(), loaded.file(), loaded.level());
                String frozenNote = frozenPlayerProject != null
                        ? ". Player view is still frozen on the previous " + (sameMultiLevel ? "level." : "map.") : ".";
                if (sameMultiLevel) {
                    MultiLevelManifest.Level level = currentLevel();
                    status("Switched to " + (level == null ? "level" : level.getName()) + frozenNote);
                } else {
                    status("Switched to " + MapBrowser.displayName(file) + frozenNote);
                }
                if (multiLevel) {
                    mapBrowser.invalidateThumbnails();
                }
                completion.complete(null);
            } catch (IOException | RuntimeException failure) {
                ParkedOnlineMap failedParked = parkedOnlineMap(state.getProject());
                if (failedParked != null) onlinePlayerMaps.remove(failedParked.map.key());
                completion.completeExceptionally(failure);
                reportOnlineMapFailure("Could not display the map", failure);
            } finally {
                setMapLoading(false, null);
            }
        }, ex -> {
            setMapLoading(false, null);
            updateLevelSwitcher();
            scheduleAdjacentPrefetch();
            completion.completeExceptionally(ex);
        });
        return completion;
    }

    // ---- Multilevel maps ----

    private HBox createLevelSwitcher() {
        FontIcon icon = Icons.icon(MaterialDesignL.LAYERS_TRIPLE_OUTLINE);
        icon.getStyleClass().add("level-switcher-icon");
        levelDownButton = Icons.button(MaterialDesignA.ARROW_DOWN_BOLD, "One level down (Page Down)", () -> stepLevel(-1));
        levelUpButton = Icons.button(MaterialDesignA.ARROW_UP_BOLD, "One level up (Page Up)", () -> stepLevel(1));
        levelSelector = new ComboBox<>();
        levelSelector.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(MultiLevelManifest.Level level) {
                return level == null ? "" : level.getName();
            }

            @Override
            public MultiLevelManifest.Level fromString(String name) {
                return levelSelector.getItems().stream().filter(level -> level.getName().equals(name))
                        .findFirst().orElse(null);
            }
        });
        levelSelector.getStyleClass().add("level-selector");
        levelSelector.setPrefWidth(190);
        levelSelector.setVisibleRowCount(12);
        Icons.tooltip(levelSelector, "Go to a level (lowest level at the top)");
        levelSelector.setCellFactory(view -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(MultiLevelManifest.Level item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.getName());
                if (empty || item == null || state.getMultiLevelFile() == null) {
                    setTooltip(null);
                    return;
                }
                Image preview = levelPreviews.get(MultiLevelService.levelFile(state.getMultiLevelFile(), item), () -> {
                    if (getItem() == item) {
                        updateItem(item, false);
                    }
                });
                javafx.scene.control.Tooltip tooltip = MapBrowser.previewTooltip(item.getName()
                        + (item.getId().equals(state.getCurrentLevelId()) ? " (open)" : ""), preview);
                tooltip.setShowDelay(javafx.util.Duration.millis(250));
                setTooltip(tooltip);
            }
        });
        levelSelector.setButtonCell(new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(MultiLevelManifest.Level item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.getName());
            }
        });
        levelSelector.setOnAction(event -> {
            MultiLevelManifest.Level level = levelSelector.getValue();
            if (!syncingLevelSelector && level != null && !level.getId().equals(state.getCurrentLevelId())) {
                switchLevel(level.getId());
            }
        });
        levelPositionLabel = new Label();
        levelPositionLabel.getStyleClass().add("level-position");
        Button manage = Icons.button(MaterialDesignP.PENCIL_OUTLINE, "Manage levels: add, remove, rename, reorder",
                () -> {
                    if (remoteWorkspaceReplica != null) {
                        mapBrowser.remoteManageCurrentLevels();
                        return;
                    }
                    if (state.getMultiLevelFile() != null) {
                        handleManageLevels(state.getMultiLevelFile());
                    }
                });
        extraApiControls.put("levels.down", levelDownButton);
        extraApiControls.put("levels.up", levelUpButton);
        extraApiControls.put("levels.manage", manage);
        extraApiControls.put("levels.select", levelSelector);
        HBox box = new HBox(6, icon, levelSelector, levelDownButton, levelUpButton, levelPositionLabel, manage);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("level-switcher");
        box.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        box.setVisible(false);
        return box;
    }

    /** Shows the level switcher for multilevel maps with at least two levels and syncs it with the open level. */
    private void updateLevelSwitcher() {
        if (levelSwitcher == null) {
            return;
        }
        if (remoteWorkspaceReplica != null && mapBrowser != null) {
            var levels = mapBrowser.remoteLevels();
            int index = -1;
            for (int i = 0; i < levels.size(); i++) {
                if (levels.get(i).id().equals(mapBrowser.remoteCurrentLevelId())) index = i;
            }
            syncingLevelSelector = true;
            try {
                levelSelector.getItems().setAll(levels.stream().map(level ->
                        MultiLevelManifest.Level.builder().id(level.id()).name(level.name()).build()).toList());
                levelSelector.getSelectionModel().select(index);
            } finally {
                syncingLevelSelector = false;
            }
            levelSwitcher.setVisible(levels.size() >= 2);
            levelDownButton.setDisable(index <= 0);
            levelUpButton.setDisable(index < 0 || index >= levels.size() - 1);
            levelPositionLabel.setText(index < 0 ? "" : (index + 1) + " / " + levels.size());
            return;
        }
        List<MultiLevelManifest.Level> levels = state.getMultiLevelManifest() == null ? List.of() : state.getMultiLevelManifest().getLevels();
        levelSwitcher.setVisible(state.getMultiLevelFile() != null && levels.size() >= 2);
        int index = state.getMultiLevelManifest() == null ? -1 : state.getMultiLevelManifest().indexOf(state.getCurrentLevelId());
        syncingLevelSelector = true;
        try {
            levelSelector.getItems().setAll(levels);
            levelSelector.getSelectionModel().select(index);
        } finally {
            syncingLevelSelector = false;
        }
        levelDownButton.setDisable(index <= 0);
        levelUpButton.setDisable(index < 0 || index >= levels.size() - 1);
        levelPositionLabel.setText(index < 0 ? "" : (index + 1) + " / " + levels.size());
    }

    /** {@code +1} goes one level up, {@code -1} one level down. */
    private void stepLevel(int delta) {
        if (remoteWorkspaceReplica != null && mapBrowser != null) {
            var levels = mapBrowser.remoteLevels();
            for (int i = 0; i < levels.size(); i++) {
                if (levels.get(i).id().equals(mapBrowser.remoteCurrentLevelId())) {
                    int next = i + delta;
                    if (next >= 0 && next < levels.size()) switchLevel(levels.get(next).id());
                    else status(delta > 0 ? "This is the highest level." : "This is the lowest level.");
                    return;
                }
            }
            return;
        }
        if (state.getMultiLevelManifest() == null) {
            return;
        }
        List<MultiLevelManifest.Level> levels = state.getMultiLevelManifest().getLevels();
        int index = state.getMultiLevelManifest().indexOf(state.getCurrentLevelId()) + delta;
        if (index < 0 || index >= levels.size()) {
            status(delta > 0 ? "This is the highest level." : "This is the lowest level.");
            return;
        }
        switchLevel(levels.get(index).getId());
    }

    private void switchLevel(String levelId) {
        if (remoteWorkspaceReplica != null) {
            mapBrowser.remoteOpenLevel(levelId);
            return;
        }
        if (state.getMultiLevelFile() == null) {
            return;
        }
        commitTextEdit();
        switchToMap(state.getMultiLevelFile(), levelId);
    }

    private List<Path> pickDd2vttFiles(javafx.stage.Window owner) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Select the levels (DD2VTT)");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Universal VTT", "*.dd2vtt", "*.uvtt"));
        applyInitialImportDirectory(chooser);
        List<File> selected = chooser.showOpenMultipleDialog(owner);
        if (selected == null || selected.isEmpty()) {
            return List.of();
        }
        rememberImportDirectory(selected.get(0).toPath().getParent());
        List<Path> filtered = filterOutDuplicates(owner, selected.stream().map(File::toPath).toList());
        return filtered == null ? List.of() : filtered;
    }

    private void handleImportMultiLevel(Path suggestedFolder) {
        if (remoteWorkspaceReplica != null) {
            mapBrowser.remoteImportMultiLevelMap();
            return;
        }
        List<Path> files = new ArrayList<>(pickDd2vttFiles(primaryStage));
        if (files.isEmpty()) {
            return;
        }
        files.sort((a, b) -> MultiLevelService.NATURAL_ORDER.compare(LevelListDialog.stem(a), LevelListDialog.stem(b)));
        List<String> stems = files.stream().map(LevelListDialog::stem).toList();
        List<String> names = MultiLevelService.defaultLevelNames(stems);
        List<LevelListDialog.Row> rows = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            rows.add(new LevelListDialog.Row(new MultiLevelService.Dd2vtt(files.get(i)), names.get(i),
                    "Import " + files.get(i).getFileName()));
        }
        Optional<LevelListDialog.Result> plan = LevelListDialog.show(primaryStage, mapLibrary,
                "Import multilevel map", "Order the levels — the lowest level is at the top",
                MaterialDesignL.LAYERS_PLUS, "Next", rows, false, this::pickDd2vttFiles);
        if (plan.isEmpty() || plan.get().plan().isEmpty()) {
            return;
        }
        Path folder = suggestedFolder != null ? suggestedFolder : mapLibrary.getRoot();
        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(primaryStage, mapLibrary,
                "Import multilevel map", MaterialDesignL.LAYERS_PLUS, "Import",
                unusedMapName(folder, MultiLevelService.commonName(stems)), suggestedFolder);
        if (selection.isEmpty()) {
            return;
        }
        MapLocationDialog.Selection target = selection.get();
        List<MultiLevelService.PlanItem> items = plan.get().plan();
        leaveCurrentMap(() -> runLevelChange("Creating multilevel map...", "Could not create the multilevel map", true,
                (levels, progress) -> levels.create(target.folder(), target.name(), items, progress),
                result -> "Created the multilevel map " + MapBrowser.displayName(result.manifestFile()) + " with "
                        + items.size() + " levels."));
    }

    private void handleMergeIntoMultiLevel(List<MapLibraryService.Entry> maps) {
        handleMergeIntoMultiLevel(maps, null, true);
    }

    /**
     * Creates a multilevel map from library maps; {@code folder} is where it goes ({@code null}: the first map's
     * folder). {@code sortByName} orders the maps by name, else they keep the given order (lowest first).
     */
    private void handleMergeIntoMultiLevel(List<MapLibraryService.Entry> maps, Path folder, boolean sortByName) {
        if (maps.isEmpty()) {
            return;
        }
        List<MapLibraryService.Entry> sorted = new ArrayList<>(maps);
        if (sortByName) {
            sorted.sort((a, b) -> MultiLevelService.NATURAL_ORDER.compare(a.name(), b.name()));
        }
        List<String> mapNames = sorted.stream().map(MapLibraryService.Entry::name).toList();
        List<String> names = MultiLevelService.defaultLevelNames(mapNames);
        List<LevelListDialog.Row> rows = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            rows.add(LevelListDialog.libraryRow(mapLibrary, sorted.get(i), names.get(i)));
        }
        Optional<LevelListDialog.Result> plan = LevelListDialog.show(primaryStage, mapLibrary,
                "Create multilevel map", "Order the levels — the lowest level is at the top.\n"
                        + "The maps are moved into the new multilevel map.",
                MaterialDesignL.LAYERS_PLUS, "Next", rows, false, this::pickDd2vttFiles);
        if (plan.isEmpty() || plan.get().plan().isEmpty()) {
            return;
        }
        Path targetFolder = folder != null ? folder : sorted.get(0).containingFolder();
        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(primaryStage, mapLibrary,
                "Create multilevel map", MaterialDesignL.LAYERS_PLUS, "Create",
                unusedMapName(targetFolder, MultiLevelService.commonName(mapNames)), targetFolder);
        if (selection.isEmpty()) {
            return;
        }
        MapLocationDialog.Selection target = selection.get();
        List<MultiLevelService.PlanItem> items = plan.get().plan();
        runLevelChange("Creating multilevel map...", "Could not create the multilevel map", false,
                (levels, progress) -> levels.create(target.folder(), target.name(), items, progress),
                result -> "Created the multilevel map " + MapBrowser.displayName(result.manifestFile()) + " with "
                        + items.size() + " levels.");
    }

    private void handleManageLevels(Path manifestFile) {
        showLevelDialog(manifestFile, List.of(), "Manage levels",
                MapBrowser.displayName(manifestFile) + " — the lowest level is at the top", "Apply");
    }

    /** Drag and drop of library maps onto another map (see {@link MapBrowser.Host#dropMapOnMap}). */
    private void handleDropMapOnMap(List<MapLibraryService.Entry> dragged, MapLibraryService.Entry target) {
        if (dragged.isEmpty()) {
            return;
        }
        boolean anyMulti = target.isMultiLevel() || dragged.stream().anyMatch(MapLibraryService.Entry::isMultiLevel);
        if (!anyMulti) {
            List<MapLibraryService.Entry> maps = new ArrayList<>();
            maps.add(target);
            maps.addAll(dragged);
            handleMergeIntoMultiLevel(maps, target.containingFolder(), false);
            return;
        }
        MapLibraryService.Entry main = target.isMultiLevel() ? target
                : dragged.stream().filter(MapLibraryService.Entry::isMultiLevel).findFirst().orElseThrow();
        List<MapLibraryService.Entry> others = new ArrayList<>();
        if (main != target) {
            others.add(target);
        }
        for (MapLibraryService.Entry entry : dragged) {
            if (entry != main) {
                others.add(entry);
            }
        }
        List<LevelListDialog.Row> rows = new ArrayList<>();
        List<String> removedMaps = new ArrayList<>();
        for (MapLibraryService.Entry other : others) {
            if (!other.isMultiLevel()) {
                rows.add(LevelListDialog.libraryRow(mapLibrary, other, other.name()));
                continue;
            }
            MultiLevelManifest manifest;
            try {
                manifest = mapLibrary.multiLevels().loadManifest(other.mapFile());
            } catch (IOException | RuntimeException ex) {
                Dialogs.error(primaryStage, "Could not read the multilevel map " + other.name(), ex.getMessage());
                return;
            }
            for (MultiLevelManifest.Level level : manifest.getLevels()) {
                rows.add(new LevelListDialog.Row(new MultiLevelService.ForeignLevel(other.mapFile(), level.getId()),
                        level.getName(), "Level of " + other.name()));
            }
            removedMaps.add(other.name());
        }
        String names = others.size() == 1 ? others.get(0).name() : others.size() + " maps";
        String header = "Add " + names + " to " + main.name() + " — the lowest level is at the top.\n"
                + (removedMaps.isEmpty() ? (others.size() == 1 ? "The map is" : "The maps are")
                + " moved into the multilevel map."
                : "Multilevel maps whose levels are all taken (" + String.join(", ", removedMaps)
                + ") are removed afterwards.");
        boolean merge = !removedMaps.isEmpty();
        showLevelDialog(main.mapFile(), rows, merge ? "Merge multilevel maps" : (rows.size() == 1 ? "Add level" : "Add levels"),
                header, merge ? "Merge" : "Add");
    }

    /** The level dialog of a multilevel map, with {@code extraRows} (new levels) appended at the top end. */
    private void showLevelDialog(Path manifestFile, List<LevelListDialog.Row> extraRows, String title, String header,
                                 String actionLabel) {
        MultiLevelManifest manifest;
        try {
            manifest = mapLibrary.multiLevels().loadManifest(manifestFile);
        } catch (IOException | RuntimeException ex) {
            Dialogs.error(primaryStage, "Could not read the multilevel map", ex.getMessage());
            return;
        }
        boolean open = state.getMultiLevelFile() != null
                && state.getMultiLevelFile().toAbsolutePath().normalize().equals(manifestFile.toAbsolutePath().normalize());
        List<LevelListDialog.Row> rows = new ArrayList<>();
        for (MultiLevelManifest.Level level : manifest.getLevels()) {
            String detail = open && level.getId().equals(state.getCurrentLevelId()) ? "Open level" : null;
            rows.add(new LevelListDialog.Row(new MultiLevelService.Existing(level.getId()), level.getName(), detail,
                    MultiLevelService.suggestedMapName(manifestFile, level)));
        }
        rows.addAll(extraRows);
        Optional<LevelListDialog.Result> edited = LevelListDialog.show(primaryStage, mapLibrary, title, header,
                MaterialDesignL.LAYERS_TRIPLE_OUTLINE, actionLabel, rows, true, this::pickDd2vttFiles);
        if (edited.isEmpty()) {
            return;
        }
        LevelListDialog.Result result = edited.get();
        String name = MapBrowser.displayName(manifestFile);
        runLevelChange("Updating levels...", "Could not change the levels", false,
                (levels, progress) -> levels.apply(manifestFile, result.plan(), result.extractions(), progress),
                applied -> levelChangeMessage(name, applied, result.extractions().size()));
    }

    private void handleDissolveMultiLevel(Path manifestFile) {
        MultiLevelManifest manifest;
        try {
            manifest = mapLibrary.multiLevels().loadManifest(manifestFile);
        } catch (IOException | RuntimeException ex) {
            Dialogs.error(primaryStage, "Could not read the multilevel map", ex.getMessage());
            return;
        }
        String name = MapBrowser.displayName(manifestFile);
        List<String> mapNames = manifest.getLevels().stream()
                .map(level -> MultiLevelService.suggestedMapName(manifestFile, level)).toList();
        if (!Dialogs.confirm(primaryStage, "Dissolve multilevel map", "Split " + name + " into separate maps?",
                MaterialDesignL.LAYERS_OFF_OUTLINE, "Every level becomes a separate map next to it:\n\n• "
                        + String.join("\n• ", mapNames) + "\n\nThe multilevel map itself is removed. Nothing is deleted.",
                "Dissolve")) {
            return;
        }
        runLevelChange("Dissolving multilevel map...", "Could not dissolve the multilevel map", false,
                (levels, progress) -> levels.dissolve(manifestFile, progress),
                applied -> "Split " + name + " into " + mapNames.size() + " separate maps.");
    }

    private static String levelChangeMessage(String name, MultiLevelService.ApplyResult result, int movedOut) {
        String moved = movedOut == 0 ? "" : " " + movedOut + (movedOut == 1 ? " level was" : " levels were")
                + " moved out as separate maps.";
        if (result.collapsedMap() != null) {
            return name + " has only one level left and is now an ordinary map." + moved;
        }
        if (result.manifestFile() == null) {
            return movedOut > 0 ? "Removed the multilevel map " + name + "." + moved
                    : "Deleted the multilevel map " + name + ".";
        }
        return "Updated the levels of " + name + "." + moved;
    }

    /** {@code name}, or a variation of it that is still free in {@code folder}. */
    private String unusedMapName(Path folder, String name) {
        List<String> candidates = new ArrayList<>(List.of(name, name + " (multilevel)"));
        for (int i = 2; i < 100; i++) {
            candidates.add(name + " " + i);
        }
        for (String candidate : candidates) {
            try {
                mapLibrary.newMapFile(folder, candidate);
                return candidate;
            } catch (IOException ex) {
                // taken or invalid: try the next one
            }
        }
        return name;
    }

    @FunctionalInterface
    private interface LevelWork {
        MultiLevelService.ApplyResult run(MultiLevelService levels, MultiLevelService.Progress progress) throws IOException;
    }

    /** {@code loaded}: the map to open afterwards; {@code fresh}: the open map is gone; else {@code manifest} refreshes the switcher. */
    private record LevelPlanOutcome(MultiLevelService.ApplyResult result, LoadedProject loaded, boolean fresh,
                                    MultiLevelManifest manifest) {
    }

    /**
     * Creates or changes multilevel maps in the background. The open map is saved first and cannot be edited while
     * the change runs. Afterwards it is re-targeted: a map/level that was moved is reopened at its new place (as a
     * level or as an ordinary map), a deleted open level is replaced by the nearest remaining level (or the map the
     * multilevel map collapsed into), and an untouched open level stays open with its undo history.
     *
     * @param openResult open the resulting multilevel map (imports)
     */
    private void runLevelChange(String busy, String failureTitle, boolean openResult, LevelWork work,
                                Function<MultiLevelService.ApplyResult, String> doneMessage) {
        if (!openResult && onlineController != null && onlineController.running()) {
            status("Stop Online Play before changing multilevel maps.");
            return;
        }
        if (state.isIoBusy()) {
            status("Still working on the previous file operation.");
            return;
        }
        Path openFile = state.getProjectFile() == null ? null : state.getProjectFile().toAbsolutePath().normalize();
        Path openManifest = state.getMultiLevelFile() == null ? null : state.getMultiLevelFile().toAbsolutePath().normalize();
        SaveTarget saveTarget = currentSaveTarget();
        DmProject savedProject = state.getProject();
        long version = editorHistory.version();
        DmProject snapshot = null;
        if (saveTarget != null && !openResult) {
            try {
                snapshot = projectService.copy(state.getProject());
            } catch (IOException ex) {
                statusFailure("Could not save the open map: " + ex.getMessage(), ex);
                return;
            }
        }
        DmProject toSave = snapshot;
        // The open map may be moved or replaced, so it must not be edited while the change runs.
        ImagePyramidStore.Viewport dm = imageViewport(dmBaseCanvas);
        ImagePyramidStore.Viewport player = imageViewport(playerBaseCanvas);
        prefetchGeneration++;
        if (adjacentPrefetch != null) {
            adjacentPrefetch.clear();
        }
        levelPreviews.clear();
        setMapLoading(true, busy);
        runInBackground(busy, failureTitle + ": ", () -> {
            if (toSave != null) {
                saveTo(saveTarget, toSave);
            }
            MultiLevelService levels = mapLibrary.multiLevels();
            MultiLevelService.Progress progress = (index, total, levelName) -> Platform.runLater(
                    () -> status(busy.replace("...", "") + " " + index + "/" + total + ": " + levelName + "..."));
            MultiLevelService.ApplyResult result = work.run(levels, progress);
            Path movedTo = openFile == null ? null
                    : movedLocation(new MapLibraryService.Result(result.movedMaps(), null), openFile);
            if (openResult && result.manifestFile() != null) {
                MultiLevelService.LoadedLevel loaded = levels.loadLevelForPreparation(result.manifestFile(), null);
                LoadedProject ready = prepareLoadedProject(loaded.project(), loaded.levelFile(),
                        LevelContext.of(result.manifestFile(), loaded), dm, player);
                levels.activateLevel(result.manifestFile(), loaded);
                return new LevelPlanOutcome(result, ready, false, null);
            }
            if (movedTo != null) {
                return new LevelPlanOutcome(result, loadAnyMap(levels, movedTo, null, dm, player), false, null);
            }
            if (openFile != null && !Files.exists(openFile)) {
                if (openManifest != null && Files.isRegularFile(openManifest)) {
                    return new LevelPlanOutcome(result, loadAnyMap(levels, openManifest, null, dm, player), false, null);
                }
                Path collapsed = result.collapsedMap();
                if (openManifest != null && collapsed != null
                        && collapsed.toAbsolutePath().normalize().getParent().equals(openManifest.getParent())) {
                    return new LevelPlanOutcome(result, loadAnyMap(levels, collapsed, null, dm, player), false, null);
                }
                return new LevelPlanOutcome(result, null, true, null);
            }
            if (openManifest != null && Files.isRegularFile(openManifest)) {
                return new LevelPlanOutcome(result, null, false, levels.loadManifest(openManifest));
            }
            return new LevelPlanOutcome(result, null, false, null);
        }, outcome -> {
            try {
                MultiLevelService.ApplyResult result = outcome.result();
                if (toSave != null && state.getProject() == savedProject) {
                    markSaved(toSave, version);
                }
                if (outcome.loaded() != null) {
                    ImagePyramidStore.shared().adopt(outcome.loaded().images());
                    switchProject(outcome.loaded().project(), outcome.loaded().file(), outcome.loaded().level());
                } else if (outcome.fresh()) {
                    switchProject(freshProject(), null);
                } else if (outcome.manifest() != null && state.getProject() == savedProject) {
                    state.setMultiLevelManifest(outcome.manifest());
                    updateLevelSwitcher();
                    updateWindowTitle();
                    mapBrowser.updateCurrentMap();
                    scheduleAdjacentPrefetch();
                }
                if (frozenPlayerProjectFile != null) {
                    Path frozenMoved = movedLocation(new MapLibraryService.Result(result.movedMaps(), null),
                            frozenPlayerProjectFile.toAbsolutePath().normalize());
                    if (frozenMoved != null) {
                        frozenPlayerProjectFile = frozenMoved;
                    }
                }
                mapBrowser.refresh();
                mapBrowser.invalidateThumbnails();
                Path select = result.manifestFile() != null ? result.manifestFile() : result.collapsedMap();
                if (select == null && !result.movedMaps().isEmpty()) {
                    select = result.movedMaps().values().iterator().next();
                }
                if (select != null) {
                    mapBrowser.select(select);
                }
                status(doneMessage.apply(result));
                if (remoteMapsHost != null) remoteMapsHost.invalidate();
            } finally {
                setMapLoading(false, null);
            }
        }, ex -> {
            setMapLoading(false, null);
            Dialogs.error(primaryStage, failureTitle, ex.getMessage());
            mapBrowser.refresh();
        });
    }

    /** Loads {@code file} as whatever it is now: a multilevel map, a level of one, or an ordinary map. */
    private LoadedProject loadAnyMap(MultiLevelService levels, Path file, String levelId,
                                     ImagePyramidStore.Viewport dm, ImagePyramidStore.Viewport player) throws IOException {
        Path manifestFile = file;
        String id = levelId;
        if (!MultiLevelService.isMultiLevelFile(file)) {
            MultiLevelService.LevelRef ref = levels.locateLevel(file);
            if (ref == null) {
                return prepareLoadedProject(projectService.load(file), file, null, dm, player);
            }
            manifestFile = ref.manifestFile();
            id = ref.levelId();
        }
        MultiLevelService.LoadedLevel loaded = levels.loadLevelForPreparation(manifestFile, id);
        LoadedProject ready = prepareLoadedProject(loaded.project(), loaded.levelFile(),
                LevelContext.of(manifestFile, loaded), dm, player);
        levels.activateLevel(manifestFile, loaded);
        return ready;
    }

    /** Shows or hides a spinner over the DM canvas while a map is being switched. */
    private void setMapLoading(boolean loading, String message) {
        if (loadingOverlay == null) {
            javafx.scene.control.ProgressIndicator spinner = new javafx.scene.control.ProgressIndicator();
            spinner.setPrefSize(56, 56);
            Label label = new Label();
            label.setStyle("-fx-text-fill: white; -fx-font-size: 14px;");
            VBox box = new VBox(12, spinner, label);
            box.setAlignment(Pos.CENTER);
            loadingOverlay = new StackPane(box);
            loadingOverlay.setStyle("-fx-background-color: rgba(0, 0, 0, 0.55);");
            loadingOverlay.setVisible(false);
            loadingOverlay.setUserData(label);
            mapCenter.getChildren().add(loadingOverlay);
        }
        if (loading) {
            ((Label) loadingOverlay.getUserData()).setText(message);
        }
        loadingOverlay.setVisible(loading);
        loadingOverlay.toFront();
    }

    // ---- Effects (AOE overlays) ----

    private DmProject.OverlayShape findOverlay(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getOverlays().stream().filter(o -> id.equals(o.getId())).findFirst().orElse(null);
    }

    private DmProject.OverlayShape cloneOverlay(DmProject.OverlayShape source) {
        return DmProject.OverlayShape.builder()
                .id(source.getId())
                .ownerId(source.getOwnerId())
                .ownerCampaignId(source.getOwnerCampaignId())
                .type(source.getType())
                .x(source.getX())
                .y(source.getY())
                .width(source.getWidth())
                .height(source.getHeight())
                .radius(source.getRadius())
                .strokeWidth(source.getStrokeWidth())
                .points(new java.util.ArrayList<>(source.getPoints()))
                .color(source.getColor())
                .alpha(source.getAlpha())
                .playerVisible(source.isPlayerVisible())
                .texture(source.getTexture())
                .border(source.isBorder())
                .emitsLight(source.isEmitsLight())
                .aboveTokens(source.getAboveTokens())
                .build();
    }

    private DmProject.OverlayShape cloneOverlayOrNull(DmProject.OverlayShape source) {
        return source == null ? null : cloneOverlay(source);
    }

    /** Sets the overlay to the given state, inserting it if missing, or removes it when state is null. */
    private void applyOverlayState(String id, DmProject.OverlayShape state) {
        List<DmProject.OverlayShape> overlays = this.state.getProject().getOverlays();
        int index = -1;
        for (int i = 0; i < overlays.size(); i++) {
            if (id.equals(overlays.get(i).getId())) {
                index = i;
                break;
            }
        }
        if (state == null) {
            if (index >= 0) {
                overlays.remove(index);
            }
            if (id.equals(this.state.getSelectedOverlayId())) {
                this.state.setSelectedOverlayId(null);
            }
            return;
        }
        DmProject.OverlayShape copy = cloneOverlay(state);
        if (index >= 0) {
            overlays.set(index, copy);
        } else {
            overlays.add(copy);
        }
    }

    private void recordOverlayChange(String label, String id, DmProject.OverlayShape before, DmProject.OverlayShape after) {
        DmProject.OverlayShape beforeCopy = cloneOverlayOrNull(before);
        DmProject.OverlayShape afterCopy = cloneOverlayOrNull(after);
        editorHistory.push(new EditorHistory.Action(
                label,
                () -> applyOverlayState(id, afterCopy),
                () -> applyOverlayState(id, beforeCopy)
        ));
    }

    private void executeOverlayChange(String label, String id, Consumer<DmProject.OverlayShape> mutator) {
        DmProject.OverlayShape shape = findOverlay(id);
        if (shape == null) {
            return;
        }
        DmProject.OverlayShape before = cloneOverlay(shape);
        mutator.accept(shape);
        recordOverlayChange(label, id, before, cloneOverlay(shape));
    }

    private void beginOverlayDraw(double worldX, double worldY) {
        double pixelsPerCell = state.getProject().getMap().getGrid().getPixelsPerCell();
        String type = switch (state.getActiveTool()) {
            case AOE_CIRCLE -> "circle";
            case AOE_RECT -> "rect";
            case AOE_PEN -> "pen";
            case AOE_LINE -> "line";
            default -> "brush";
        };
        boolean pen = "pen".equals(type) || "line".equals(type);
        DmProject.OverlayShape shape = DmProject.OverlayShape.builder()
                .id("overlay-" + UUID.randomUUID())
                .type(type)
                .x(worldX)
                .y(worldY)
                .strokeWidth("pen".equals(type) ? Tuning.PEN_WIDTH_CELLS.get() * pixelsPerCell : brushSize.get() * pixelsPerCell)
                .color(overlayColor)
                .alpha(overlayAlpha)
                .playerVisible(overlayPlayerVisible)
                .texture(pen ? OverlayTextures.NONE : overlayTexture)
                .border(!pen && overlayBorder)
                .emitsLight(!pen && overlayEmitsLight)
                .aboveTokens(pen || overlayAboveTokens)
                .build();
        if (isStrokeOverlay(shape)) {
            shape.getPoints().add(worldX);
            shape.getPoints().add(worldY);
            if ("line".equals(type)) {
                shape.getPoints().add(worldX);
                shape.getPoints().add(worldY);
            }
        }
        overlayStartX = worldX;
        overlayStartY = worldY;
        state.setSelectedOverlayId(null);
        state.getProject().getOverlays().add(shape);
        draftOverlay = shape;
    }

    private void updateOverlayDraw(double worldX, double worldY) {
        DmProject.OverlayShape shape = draftOverlay;
        switch (shape.getType()) {
            case "circle" -> shape.setRadius(distance(overlayStartX, overlayStartY, worldX, worldY));
            case "rect" -> {
                shape.setX(Math.min(overlayStartX, worldX));
                shape.setY(Math.min(overlayStartY, worldY));
                shape.setWidth(Math.abs(worldX - overlayStartX));
                shape.setHeight(Math.abs(worldY - overlayStartY));
            }
            case "line" -> {
                List<Double> points = shape.getPoints();
                points.set(2, worldX);
                points.set(3, worldY);
            }
            default -> {
                List<Double> points = shape.getPoints();
                double lastX = points.get(points.size() - 2);
                double lastY = points.getLast();
                if (distance(lastX, lastY, worldX, worldY) >= Math.max(2, shape.getStrokeWidth() / 8.0)) {
                    points.add(worldX);
                    points.add(worldY);
                }
            }
        }
    }

    private void finishOverlayDraw() {
        DmProject.OverlayShape shape = draftOverlay;
        draftOverlay = null;
        boolean tooSmall = switch (shape.getType()) {
            case "circle" -> shape.getRadius() < 3;
            case "rect" -> shape.getWidth() < 3 || shape.getHeight() < 3;
            case "line" -> distance(shape.getPoints().get(0), shape.getPoints().get(1),
                    shape.getPoints().get(2), shape.getPoints().get(3)) < 3;
            default -> false;
        };
        if (tooSmall) {
            state.getProject().getOverlays().removeIf(o -> o.getId().equals(shape.getId()));
            return;
        }
        state.setSelectedOverlayId(shape.getId());
        recordOverlayChange("Draw effect", shape.getId(), null, cloneOverlay(shape));
    }

    private DmProject.OverlayShape pickOverlay(double worldX, double worldY, double zoom) {
        List<DmProject.OverlayShape> overlays = state.getProject().getOverlays();
        double tolerance = Tuning.SHAPE_PICK_RADIUS.get() / Math.max(0.01, zoom);
        for (int i = overlays.size() - 1; i >= 0; i--) {
            DmProject.OverlayShape shape = overlays.get(i);
            boolean hit = switch (shape.getType() == null ? "" : shape.getType()) {
                case "circle" -> distance(worldX, worldY, shape.getX(), shape.getY()) <= shape.getRadius();
                case "rect" -> worldX >= shape.getX() && worldX <= shape.getX() + shape.getWidth()
                        && worldY >= shape.getY() && worldY <= shape.getY() + shape.getHeight();
                case "brush", "pen", "line" -> brushHit(shape, worldX, worldY, shape.getStrokeWidth() / 2.0 + tolerance);
                default -> false;
            };
            if (hit) {
                return shape;
            }
        }
        return null;
    }

    private boolean brushHit(DmProject.OverlayShape shape, double worldX, double worldY, double reach) {
        List<Double> points = shape.getPoints();
        int n = points.size() / 2;
        if (n == 1) {
            return distance(worldX, worldY, points.get(0), points.get(1)) <= reach;
        }
        for (int i = 0; i + 1 < n; i++) {
            if (pointToSegmentDistance(worldX, worldY,
                    points.get(2 * i), points.get(2 * i + 1), points.get(2 * i + 2), points.get(2 * i + 3)) <= reach) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStrokeOverlay(DmProject.OverlayShape shape) {
        return "brush".equals(shape.getType()) || "pen".equals(shape.getType()) || "line".equals(shape.getType());
    }

    /** Bounds {minX, minY, maxX, maxY} of the point path of a freehand/pen shape, without stroke padding. */
    private static double[] pointBounds(DmProject.OverlayShape shape) {
        List<Double> points = shape.getPoints();
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (int i = 0; i + 1 < points.size(); i += 2) {
            minX = Math.min(minX, points.get(i));
            maxX = Math.max(maxX, points.get(i));
            minY = Math.min(minY, points.get(i + 1));
            maxY = Math.max(maxY, points.get(i + 1));
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    /** World position of the resize handle: bottom-right corner of the shape's bounds, or null if it has none. */
    private static double[] overlayHandle(DmProject.OverlayShape shape) {
        if (shape == null) {
            return null;
        }
        if ("circle".equals(shape.getType())) {
            return new double[]{shape.getX() + shape.getRadius(), shape.getY() + shape.getRadius()};
        }
        if ("rect".equals(shape.getType())) {
            return new double[]{shape.getX() + shape.getWidth(), shape.getY() + shape.getHeight()};
        }
        if (isStrokeOverlay(shape) && shape.getPoints().size() >= 2) {
            double[] b = pointBounds(shape);
            double pad = shape.getStrokeWidth() / 2.0;
            return new double[]{b[2] + pad, b[3] + pad};
        }
        return null;
    }

    private boolean isOnOverlayHandle(DmProject.OverlayShape shape, double worldX, double worldY, double zoom) {
        double[] handle = overlayHandle(shape);
        return handle != null && distance(worldX, worldY, handle[0], handle[1]) < Tuning.SHAPE_HANDLE_RADIUS.get() / Math.max(0.01, zoom);
    }

    /** Stretches the shape so that its bottom-right handle follows the mouse; always derived from the state before the drag. */
    private void resizeOverlay(DmProject.OverlayShape shape, DmProject.OverlayShape before, double worldX, double worldY) {
        double min = 8;
        switch (before.getType() == null ? "" : before.getType()) {
            case "circle" -> shape.setRadius(Math.max(min / 2, ((worldX - before.getX()) + (worldY - before.getY())) / 2.0));
            case "rect" -> {
                shape.setWidth(Math.max(min, worldX - before.getX()));
                shape.setHeight(Math.max(min, worldY - before.getY()));
            }
            default -> {
                List<Double> original = before.getPoints();
                if (original.size() < 2) {
                    return;
                }
                double[] b = pointBounds(before);
                double stroke = before.getStrokeWidth();
                double extentX = b[2] - b[0];
                double extentY = b[3] - b[1];
                double boxW = extentX + stroke;
                double boxH = extentY + stroke;
                double left = b[0] - stroke / 2.0;
                double top = b[1] - stroke / 2.0;
                double factorX = Math.max(min, worldX - left) / boxW;
                double factorY = Math.max(min, worldY - top) / boxH;
                // Freehand blobs scale as a whole (stroke included) so they do not turn into rings; pen lines keep their width.
                double newStroke = "pen".equals(before.getType()) || "line".equals(before.getType()) ? stroke : stroke * (factorX + factorY) / 2.0;
                double newExtentX = Math.max(0, boxW * factorX - newStroke);
                double newExtentY = Math.max(0, boxH * factorY - newStroke);
                double scaleX = extentX < 1 ? 1 : newExtentX / extentX;
                double scaleY = extentY < 1 ? 1 : newExtentY / extentY;
                double originX = left + newStroke / 2.0;
                double originY = top + newStroke / 2.0;
                shape.setStrokeWidth(newStroke);
                List<Double> points = shape.getPoints();
                for (int i = 0; i + 1 < original.size(); i += 2) {
                    points.set(i, originX + (original.get(i) - b[0]) * scaleX);
                    points.set(i + 1, originY + (original.get(i + 1) - b[1]) * scaleY);
                }
            }
        }
    }

    /** The texture, border and light controls do not apply to pen lines; light also needs a light-emitting texture. */
    /** Enables buttons that act on a selection only while such an element is selected. */
    private void updateSelectionControls() {
        if (removeLightButton == null || textPlayerToggle == null) {
            return;
        }
        boolean lightsSelected = !selectedLightIds().isEmpty();
        removeLightButton.setDisable(!lightsSelected);
        lightRevealButtons.forEach(button -> button.setDisable(!lightsSelected));
        deleteEffectButton.setDisable(findOverlay(state.getSelectedOverlayId()) == null);
        DmProject.TextBox text = findTextBox(state.getSelectedTextId());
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

    private void updateEffectStyleControls() {
        if (overlayTextureBox == null) {
            return;
        }
        DmProject.OverlayShape selected = findOverlay(state.getSelectedOverlayId());
        boolean pen = state.getActiveTool() == EditorTool.AOE_PEN || state.getActiveTool() == EditorTool.AOE_LINE
                || selected != null && ("pen".equals(selected.getType()) || "line".equals(selected.getType()));
        overlayTextureBox.setDisable(pen);
        overlayBorderToggle.setDisable(pen);
        overlayLightToggle.setDisable(pen);
        overlayAboveToggle.setDisable(pen);
    }

    private void translateOverlay(DmProject.OverlayShape shape, double dx, double dy) {
        shape.setX(shape.getX() + dx);
        shape.setY(shape.getY() + dy);
        List<Double> points = shape.getPoints();
        for (int i = 0; i + 1 < points.size(); i += 2) {
            points.set(i, points.get(i) + dx);
            points.set(i + 1, points.get(i + 1) + dy);
        }
    }

    private void deleteSelectedOverlay() {
        DmProject.OverlayShape shape = findOverlay(state.getSelectedOverlayId());
        if (shape == null) {
            return;
        }
        DmProject.OverlayShape before = cloneOverlay(shape);
        applyOverlayState(shape.getId(), null);
        recordOverlayChange("Delete effect", before.getId(), before, null);
        status("Deleted effect.");
    }

    private void clearOverlays() {
        if (state.getProject().getOverlays().isEmpty()) {
            return;
        }
        List<DmProject.OverlayShape> backup = new java.util.ArrayList<>();
        for (DmProject.OverlayShape shape : state.getProject().getOverlays()) {
            backup.add(cloneOverlay(shape));
        }
        editorHistory.execute(
                "Clear effects",
                () -> {
                    state.getProject().getOverlays().clear();
                    state.setSelectedOverlayId(null);
                },
                () -> {
                    state.getProject().getOverlays().clear();
                    for (DmProject.OverlayShape shape : backup) {
                        state.getProject().getOverlays().add(cloneOverlay(shape));
                    }
                }
        );
        status("Cleared all effects.");
    }

    private void syncOverlayControls(DmProject.OverlayShape shape) {
        syncingControls = true;
        try {
            overlayColorPicker.setValue(Color.web(shape.getColor()));
            overlayAlphaSlider.setValue(shape.getAlpha());
            overlayPlayerToggle.setSelected(shape.isPlayerVisible());
            overlayTexture = OverlayTextures.normalize(shape.getTexture());
            overlayTextureBox.setValue(overlayTexture);
            overlayBorder = shape.isBorder();
            overlayBorderToggle.setSelected(overlayBorder);
            overlayEmitsLight = shape.isEmitsLight();
            overlayLightToggle.setSelected(overlayEmitsLight);
            overlayAboveTokens = OverlayTextures.isAboveTokens(shape);
            overlayAboveToggle.setSelected(overlayAboveTokens);
            overlayAlpha = shape.getAlpha();
            overlayPlayerVisible = shape.isPlayerVisible();
        } finally {
            syncingControls = false;
        }
    }

    private void drawOverlaySelection(GraphicsContext gc) {
        DmProject.OverlayShape shape = findOverlay(state.getSelectedOverlayId());
        if (shape == null) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        double zoom = camera.getZoom();
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(1.5);
        gc.setLineDashes(8, 6);
        switch (shape.getType()) {
            case "circle" -> {
                double cx = renderer.worldToScreenX(shape.getX(), w, camera);
                double cy = renderer.worldToScreenY(shape.getY(), h, camera);
                double r = shape.getRadius() * zoom;
                gc.strokeOval(cx - r, cy - r, r * 2, r * 2);
            }
            case "rect" -> gc.strokeRect(
                    renderer.worldToScreenX(shape.getX(), w, camera),
                    renderer.worldToScreenY(shape.getY(), h, camera),
                    shape.getWidth() * zoom, shape.getHeight() * zoom);
            default -> {
                List<Double> points = shape.getPoints();
                double minX = Double.MAX_VALUE;
                double minY = Double.MAX_VALUE;
                double maxX = -Double.MAX_VALUE;
                double maxY = -Double.MAX_VALUE;
                for (int i = 0; i + 1 < points.size(); i += 2) {
                    minX = Math.min(minX, points.get(i));
                    maxX = Math.max(maxX, points.get(i));
                    minY = Math.min(minY, points.get(i + 1));
                    maxY = Math.max(maxY, points.get(i + 1));
                }
                double pad = shape.getStrokeWidth() / 2.0;
                gc.strokeRect(
                        renderer.worldToScreenX(minX - pad, w, camera),
                        renderer.worldToScreenY(minY - pad, h, camera),
                        (maxX - minX + 2 * pad) * zoom, (maxY - minY + 2 * pad) * zoom);
            }
        }
        gc.setLineDashes((double[]) null);
        double[] handle = overlayHandle(shape);
        if (handle != null) {
            double hx = renderer.worldToScreenX(handle[0], w, camera);
            double hy = renderer.worldToScreenY(handle[1], h, camera);
            gc.setFill(Color.YELLOW);
            gc.fillRect(hx - 5, hy - 5, 10, 10);
            gc.setStroke(Color.BLACK);
            gc.setLineWidth(1);
            gc.strokeRect(hx - 5, hy - 5, 10, 10);
        }
    }

    private static String toHex(Color color) {
        return String.format(Locale.ROOT, "#%02X%02X%02X",
                (int) Math.round(color.getRed() * 255),
                (int) Math.round(color.getGreen() * 255),
                (int) Math.round(color.getBlue() * 255));
    }

    // ---- Text boxes ----

    private void initTextEditor() {
        textEditor.setOnContentChanged(() -> {
            DmProject.TextBox box = findTextBox(editingTextId);
            if (box != null) {
                box.setRuns(textEditor.runs());
                if (box.isAutoSize()) {
                    fitTextBox(box);
                    updateTextEditorPlacement();
                }
            }
        });
        textEditor.setOnCaretStyleChanged((size, color) -> syncTextStyleControls(size, color));
        textEditor.setOnFinish(this::commitTextEdit);
    }

    private void showTextContextMenu(DmProject.TextBox box, double screenX, double screenY) {
        String id = box.getId();
        ContextMenu menu = new ContextMenu();
        CheckMenuItem visible = new CheckMenuItem("Visible to players");
        visible.setSelected(box.isPlayerVisible());
        visible.setOnAction(e -> {
            boolean value = visible.isSelected();
            executeTextChange(value ? "Show text box to players" : "Hide text box from players", id, b -> b.setPlayerVisible(value));
            DmProject.TextBox current = findTextBox(id);
            if (current != null) {
                syncTextControls(current);
            }
        });
        if (!box.isRoomLabel()) {
            menu.getItems().add(visible);
        }
        MenuItem edit = new MenuItem("Edit text");
        edit.setOnAction(e -> beginTextEdit(box, false));
        MenuItem delete = new MenuItem("Delete text");
        delete.setOnAction(e -> deleteSelectedText());
        menu.getItems().addAll(edit, delete);
        hideLightMenu();
        activeLightMenu = menu;
        menu.setOnHidden(e -> {
            if (activeLightMenu == menu) {
                activeLightMenu = null;
            }
        });
        menu.show(dmCanvas, screenX, screenY);
    }

    private DmProject.TextBox findTextBox(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getTextBoxes().stream().filter(t -> id.equals(t.getId())).findFirst().orElse(null);
    }

    private DmProject.TextBox cloneText(DmProject.TextBox source) {
        List<DmProject.TextRun> runs = new java.util.ArrayList<>();
        for (DmProject.TextRun run : source.getRuns()) {
            runs.add(DmProject.TextRun.builder().text(run.getText()).fontSize(run.getFontSize()).color(run.getColor()).build());
        }
        return DmProject.TextBox.builder()
                .id(source.getId())
                .x(source.getX())
                .y(source.getY())
                .width(source.getWidth())
                .height(source.getHeight())
                .runs(runs)
                .backgroundColor(source.getBackgroundColor())
                .borderColor(source.getBorderColor())
                .autoSize(source.isAutoSize())
                .playerVisible(source.isPlayerVisible())
                .roomLabel(source.isRoomLabel())
                .roomLabelAnchored(source.isRoomLabelAnchored())
                .roomLabelCenterX(source.getRoomLabelCenterX())
                .roomLabelCenterY(source.getRoomLabelCenterY())
                .build();
    }

    /** Fits an auto-size box to its text; while editing, an empty box is sized for the typing font. */
    private void fitTextBox(DmProject.TextBox box) {
        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
        int emptySize = editingTextId != null && editingTextId.equals(box.getId())
                ? textEditor.typingSize() : textSizeSpinner.getValue();
        renderer.fitTextBox(box, Tuning.TEXT_AUTO_MAX_CELLS.get() * cell, emptySize);
    }

    private void setTextAutoSize(boolean enabled) {
        applyTextBoxStyle("Toggle text auto-size", box -> {
            box.setAutoSize(enabled);
            if (enabled) {
                fitTextBox(box);
            }
        });
        if (editingTextId != null) {
            updateTextEditorPlacement();
        }
    }

    private DmProject.TextBox cloneTextOrNull(DmProject.TextBox source) {
        return source == null ? null : cloneText(source);
    }

    /** Sets the text box to the given state, inserting it if missing, or removes it when state is null. */
    private void applyTextState(String id, DmProject.TextBox state) {
        if (id.equals(editingTextId)) {
            editingTextId = null;
            editingTextBefore = null;
            textEditor.hide();
            renderer.setEditingTextBoxId(null);
        }
        List<DmProject.TextBox> boxes = this.state.getProject().getTextBoxes();
        int index = -1;
        for (int i = 0; i < boxes.size(); i++) {
            if (id.equals(boxes.get(i).getId())) {
                index = i;
                break;
            }
        }
        if (state == null) {
            if (index >= 0) {
                boxes.remove(index);
            }
            if (id.equals(this.state.getSelectedTextId())) {
                this.state.setSelectedTextId(null);
            }
            return;
        }
        DmProject.TextBox copy = cloneText(state);
        if (index >= 0) {
            boxes.set(index, copy);
        } else {
            boxes.add(copy);
        }
    }

    private void recordTextChange(String label, String id, DmProject.TextBox before, DmProject.TextBox after) {
        DmProject.TextBox beforeCopy = cloneTextOrNull(before);
        DmProject.TextBox afterCopy = cloneTextOrNull(after);
        editorHistory.push(new EditorHistory.Action(
                label,
                () -> applyTextState(id, afterCopy),
                () -> applyTextState(id, beforeCopy)
        ));
    }

    private void executeTextChange(String label, String id, Consumer<DmProject.TextBox> mutator) {
        DmProject.TextBox box = findTextBox(id);
        if (box == null) {
            return;
        }
        DmProject.TextBox before = cloneText(box);
        mutator.accept(box);
        if (box.isAutoSize()) {
            fitTextBox(box);
        }
        if (!before.equals(box)) {
            recordTextChange(label, id, before, cloneText(box));
        }
    }

    private DmProject.TextBox pickTextBox(double worldX, double worldY) {
        if (!state.getProject().isTextLayerVisible()) {
            return null;
        }
        List<DmProject.TextBox> boxes = state.getProject().getTextBoxes();
        for (int i = boxes.size() - 1; i >= 0; i--) {
            DmProject.TextBox box = boxes.get(i);
            if (worldX >= box.getX() && worldX <= box.getX() + box.getWidth()
                    && worldY >= box.getY() && worldY <= box.getY() + box.getHeight()) {
                return box;
            }
        }
        return null;
    }

    /** Handle order: NW, N, NE, E, SE, S, SW, W. */
    private double[] textHandlePosition(DmProject.TextBox box, int handle) {
        double left = box.getX();
        double top = box.getY();
        double right = left + box.getWidth();
        double bottom = top + box.getHeight();
        double midX = (left + right) / 2.0;
        double midY = (top + bottom) / 2.0;
        return switch (handle) {
            case 0 -> new double[]{left, top};
            case 1 -> new double[]{midX, top};
            case 2 -> new double[]{right, top};
            case 3 -> new double[]{right, midY};
            case 4 -> new double[]{right, bottom};
            case 5 -> new double[]{midX, bottom};
            case 6 -> new double[]{left, bottom};
            default -> new double[]{left, midY};
        };
    }

    private void rotateTexts(int steps) {
        int turns = TextBoxGeometry.normalize(CanvasMapRenderer.getTextQuarterTurns() + steps);
        CanvasMapRenderer.setTextQuarterTurns(turns);
        preferences.putInt(PREF_TEXT_ROTATION, turns * 90);
        status("Text boxes rotated to " + turns * 90 + "° on the player view.");
    }

    private int pickTextHandle(DmProject.TextBox box, double worldX, double worldY, double zoom) {
        double reach = Tuning.TEXT_HANDLE_RADIUS.get() / Math.max(0.01, zoom);
        int best = -1;
        double bestDistance = reach;
        for (int handle = 0; handle < TEXT_HANDLE_COUNT; handle++) {
            double[] p = textHandlePosition(box, handle);
            double d = distance(worldX, worldY, p[0], p[1]);
            if (d <= bestDistance) {
                bestDistance = d;
                best = handle;
            }
        }
        return best;
    }

    private Cursor textResizeCursor(int handle) {
        return switch (handle) {
            case 0 -> Cursor.NW_RESIZE;
            case 1 -> Cursor.N_RESIZE;
            case 2 -> Cursor.NE_RESIZE;
            case 3 -> Cursor.E_RESIZE;
            case 4 -> Cursor.SE_RESIZE;
            case 5 -> Cursor.S_RESIZE;
            case 6 -> Cursor.SW_RESIZE;
            default -> Cursor.W_RESIZE;
        };
    }

    private void resizeText(DmProject.TextBox box, DmProject.TextBox original, int handle, double worldX, double worldY) {
        boolean moveLeft = handle == 0 || handle == 6 || handle == 7;
        boolean moveRight = handle == 2 || handle == 3 || handle == 4;
        boolean moveTop = handle == 0 || handle == 1 || handle == 2;
        boolean moveBottom = handle == 4 || handle == 5 || handle == 6;
        double left = original.getX();
        double top = original.getY();
        double right = left + original.getWidth();
        double bottom = top + original.getHeight();
        if (moveLeft) {
            left = Math.min(worldX, right - Tuning.TEXT_MIN_BOX.get());
        }
        if (moveRight) {
            right = Math.max(worldX, left + Tuning.TEXT_MIN_BOX.get());
        }
        if (moveTop) {
            top = Math.min(worldY, bottom - Tuning.TEXT_MIN_BOX.get());
        }
        if (moveBottom) {
            bottom = Math.max(worldY, top + Tuning.TEXT_MIN_BOX.get());
        }
        box.setAutoSize(false);
        box.setX(left);
        box.setY(top);
        box.setWidth(right - left);
        box.setHeight(bottom - top);
        box.recenterRoomLabel();
    }

    private boolean pressTextWithSelectTool(double worldX, double worldY, double zoom, int clickCount) {
        if (!state.getProject().isTextLayerVisible()) {
            return false;
        }
        DmProject.TextBox selected = findTextBox(state.getSelectedTextId());
        if (selected != null) {
            int handle = pickTextHandle(selected, worldX, worldY, zoom);
            if (handle >= 0) {
                resizingTextHandle = handle;
                textDragBefore = cloneText(selected);
                return true;
            }
        }
        DmProject.TextBox hit = pickTextBox(worldX, worldY);
        if (hit == null) {
            return false;
        }
        state.setSelectedTextId(hit.getId());
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        syncTextControls(hit);
        if (clickCount >= 2) {
            beginTextEdit(hit, false);
            return true;
        }
        draggingText = true;
        textDragBefore = cloneText(hit);
        textLastX = worldX;
        textLastY = worldY;
        return true;
    }

    private void pressWithTextTool(double worldX, double worldY) {
        DmProject.TextBox hit = pickTextBox(worldX, worldY);
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        if (hit != null) {
            state.setSelectedTextId(hit.getId());
            syncTextControls(hit);
            beginTextEdit(hit, false);
            return;
        }
        DmProject.TextBox box = DmProject.TextBox.builder()
                .id("text-" + UUID.randomUUID())
                .x(worldX)
                .y(worldY)
                .backgroundColor(toRgba(textBackgroundPicker.getValue()))
                .borderColor(toRgba(textBorderPicker.getValue()))
                .build();
        textStartX = worldX;
        textStartY = worldY;
        state.getProject().getTextBoxes().add(box);
        state.setSelectedTextId(box.getId());
        draftText = box;
    }

    private void placeRoomLabel(double worldX, double worldY) {
        if (!state.getProject().isTextLayerVisible()) {
            setTextLayerVisible(true);
        }
        RoomFillService.Result room = roomAt(worldX, worldY);
        FogMask mask = state.getProject().getFog().getMask();
        double[] position = mask == null ? new double[]{worldX, worldY}
                : RoomFillService.labelPosition(mask, roomBarrier, room, worldX, worldY);
        DmProject.TextBox box = DmProject.TextBox.builder()
                .id("text-" + UUID.randomUUID()).x(position[0]).y(position[1])
                .roomLabel(true).playerVisible(false).autoSize(true)
                .roomLabelAnchored(true).roomLabelCenterX(position[0]).roomLabelCenterY(position[1])
                .backgroundColor(Tuning.ROOM_LABEL_BACKGROUND_COLOR.get())
                .borderColor(Tuning.ROOM_LABEL_BORDER_COLOR.get()).build();
        state.getProject().getTextBoxes().add(box);
        state.setSelectedTextId(box.getId());
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
        state.setSelectedLight(null);
        syncTextControls(box);
        syncTextStyleControls(clampFontSize(Tuning.ROOM_LABEL_FONT_SIZE.get()), Tuning.ROOM_LABEL_TEXT_COLOR.get());
        beginTextEdit(box, true);
        updateSelectionControls();
    }

    private void updateTextDraft(double worldX, double worldY) {
        DmProject.TextBox box = draftText;
        box.setX(Math.min(textStartX, worldX));
        box.setY(Math.min(textStartY, worldY));
        box.setWidth(Math.abs(worldX - textStartX));
        box.setHeight(Math.abs(worldY - textStartY));
    }

    private void finishTextDraft() {
        DmProject.TextBox box = draftText;
        draftText = null;
        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
        if (box.getWidth() < 30 && box.getHeight() < 30) {
            box.setX(textStartX);
            box.setY(textStartY);
            box.setAutoSize(true);
            fitTextBox(box);
        } else {
            box.setWidth(Math.max(Tuning.TEXT_MIN_BOX.get(), box.getWidth()));
            box.setHeight(Math.max(Tuning.TEXT_MIN_BOX.get(), box.getHeight()));
        }
        beginTextEdit(box, true);
    }

    private void beginTextEdit(DmProject.TextBox box, boolean isNew) {
        commitTextEdit();
        roomPreview = null;
        geometryPreviewHover = false;
        editingTextId = box.getId();
        editingTextIsNew = isNew;
        editingTextBefore = isNew ? null : cloneText(box);
        state.setSelectedTextId(box.getId());
        renderer.setEditingTextBoxId(box.getId());
        textEditor.setBoxColors(box.getBackgroundColor(), box.getBorderColor());
        int typingSize = isNew && box.isRoomLabel() ? Tuning.ROOM_LABEL_FONT_SIZE.get() : textSizeSpinner.getValue();
        textEditor.show(box.getRuns(), typingSize, toHex(textColorPicker.getValue()));
        if (box.isAutoSize()) {
            fitTextBox(box);
        }
        syncingControls = true;
        try {
            textAutoSizeToggle.setSelected(box.isAutoSize());
            textPlayerToggle.setSelected(box.isPlayerVisible());
        } finally {
            syncingControls = false;
        }
        updateSelectionControls();
        updateTextEditorPlacement();
        syncTextStyleControls(textEditor.typingSize(), textEditor.typingColor());
        status("Editing text — Esc or click outside to finish. Change size and color with the Text controls.");
    }

    /** Writes the editor content into its box, records one undo step, and closes the editor. */
    private void commitTextEdit() {
        if (editingTextId == null) {
            return;
        }
        roomPreview = null;
        geometryPreviewHover = false;
        String id = editingTextId;
        boolean isNew = editingTextIsNew;
        DmProject.TextBox before = editingTextBefore;
        List<DmProject.TextRun> runs = textEditor.runs();
        editingTextId = null;
        editingTextBefore = null;
        editingTextIsNew = false;
        textEditor.hide();
        renderer.setEditingTextBoxId(null);
        if (dmCanvas != null) {
            dmCanvas.requestFocus();
        }
        DmProject.TextBox box = findTextBox(id);
        if (box == null) {
            return;
        }
        box.setRuns(runs);
        if (isNew) {
            if (runs.isEmpty()) {
                state.getProject().getTextBoxes().remove(box);
                state.setSelectedTextId(null);
            } else {
                recordTextChange("Add text", id, null, cloneText(box));
                rememberTextSettings();
            }
        } else if (before != null && !before.equals(box)) {
            recordTextChange("Edit text", id, before, cloneText(box));
        }
    }

    private void updateTextEditorPlacement() {
        if (editingTextId == null) {
            return;
        }
        DmProject.TextBox box = findTextBox(editingTextId);
        if (box == null) {
            editingTextId = null;
            textEditor.hide();
            renderer.setEditingTextBoxId(null);
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        textEditor.place(
                renderer.worldToScreenX(box.getX(), dmCanvas.getWidth(), camera),
                renderer.worldToScreenY(box.getY(), dmCanvas.getHeight(), camera),
                box.getWidth(), box.getHeight(), camera.getZoom());
    }

    private void deleteSelectedText() {
        DmProject.TextBox box = findTextBox(state.getSelectedTextId());
        if (box == null) {
            return;
        }
        commitTextEdit();
        DmProject.TextBox before = cloneText(box);
        applyTextState(box.getId(), null);
        recordTextChange("Delete text", before.getId(), before, null);
        status("Deleted text box.");
    }

    private void setTextLayerVisible(boolean visible) {
        commitTextEdit();
        state.getProject().setTextLayerVisible(visible);
        if (textLayerToggle != null && textLayerToggle.isSelected() != visible) {
            syncingControls = true;
            try {
                textLayerToggle.setSelected(visible);
            } finally {
                syncingControls = false;
            }
        }
        if (!visible) {
            state.setSelectedTextId(null);
            draggingText = false;
            resizingTextHandle = -1;
            if (state.getActiveTool() == EditorTool.TEXT) {
                setActiveTool(EditorTool.SELECT);
            }
        }
        updateCanvasCursor();
        status(visible ? "Text layer shown." : "Text layer hidden for DM and players.");
    }

    /** Keys of the copyable items (lights, text boxes, effect shapes) in the current selection. */
    private java.util.List<String> copyableKeys() {
        pruneGroup();
        java.util.List<String> keys = new java.util.ArrayList<>(state.getGroupKeys());
        if (keys.isEmpty()) {
            if (findToken(state.getSelectedTokenId()) != null) {
                keys.add(groupKey("token", state.getSelectedTokenId()));
            }
            if (state.getSelectedLight() != null && findLightById(state.getSelectedLight().getId()) != null) {
                keys.add(groupKey("light", state.getSelectedLight().getId()));
            }
            if (findTextBox(state.getSelectedTextId()) != null) {
                keys.add(groupKey("text", state.getSelectedTextId()));
            }
            if (findOverlay(state.getSelectedOverlayId()) != null) {
                keys.add(groupKey("overlay", state.getSelectedOverlayId()));
            }
        }
        keys.removeIf(key -> key.startsWith("layer:"));
        return keys;
    }

    private boolean copySelection() {
        java.util.List<String> keys = copyableKeys();
        if (keys.isEmpty()) {
            status("Select tokens, lights, effects or text boxes first, then copy them with Ctrl+C.");
            return false;
        }
        CopiedItems content = new CopiedItems();
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (String key : keys) {
            String id = keyId(key);
            if (key.startsWith("token:")) {
                DmProject.TokenInstance token = findToken(id);
                DmProject.TokenInstance copy = cloneToken(token);
                if (isAdversary(token)) {
                    copy.setPlayerVisible(false);
                    copy.setConditions(new java.util.ArrayList<>());
                    copy.setAdversaryState(new dmmt.model.DaggerheartAdversary.CombatState(0, 0, 0, false));
                }
                content.tokens.add(copy);
                content.definitions.put(token.getDefinitionId(),
                        dmmt.service.TokenLibraryService.copy(state.getProject().getTokenDefinitions().get(token.getDefinitionId())));
            } else if (key.startsWith("light:")) {
                content.lights.add(cloneLight(findLightById(id)));
            } else if (key.startsWith("text:")) {
                content.texts.add(cloneText(findTextBox(id)));
            } else {
                content.overlays.add(cloneOverlay(findOverlay(id)));
            }
            double[] bounds = groupBounds(key);
            if (bounds != null) {
                minX = Math.min(minX, bounds[0]);
                minY = Math.min(minY, bounds[1]);
                maxX = Math.max(maxX, bounds[2]);
                maxY = Math.max(maxY, bounds[3]);
            }
        }
        content.centerX = (minX + maxX) / 2.0;
        content.centerY = (minY + maxY) / 2.0;
        CopiedItems = content;
        // A leftover adversary export on the system clipboard would otherwise win over the copied tokens when pasting.
        javafx.scene.input.Clipboard.getSystemClipboard().clear();
        status("Copied " + keys.size() + (keys.size() == 1 ? " item" : " items")
                + ". Paste with Ctrl+V, also on another map.");
        return true;
    }

    /** Pastes the copied items centered on the cursor as one undo step. */
    private boolean pasteSelection() {
        String systemText = javafx.scene.input.Clipboard.getSystemClipboard().getString();
        if (systemText != null && systemText.contains(dmmt.service.DaggerheartAdversaryClipboard.FORMAT)) {
            pasteAdversary(systemText);
            return true;
        }
        CopiedItems content = CopiedItems;
        if (content == null || content.isEmpty()) {
            return false;
        }
        commitTextEdit();
        if (!content.texts.isEmpty() && !state.getProject().isTextLayerVisible()) {
            setTextLayerVisible(true);
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double targetDx = (hoverInsideCanvas ? hoverWorldX : camera.getX()) - content.centerX;
        double targetDy = (hoverInsideCanvas ? hoverWorldY : camera.getY()) - content.centerY;
        double dx = content.tokens.isEmpty() ? targetDx : snapToken(targetDx, false);
        double dy = content.tokens.isEmpty() ? targetDy : snapToken(targetDy, false);

        java.util.List<DmProject.LightSource> lights = new java.util.ArrayList<>();
        for (DmProject.LightSource source : content.lights) {
            DmProject.LightSource copy = cloneLight(source);
            copy.setId("light-" + UUID.randomUUID());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            lights.add(copy);
        }
        java.util.List<DmProject.OverlayShape> overlays = new java.util.ArrayList<>();
        for (DmProject.OverlayShape source : content.overlays) {
            DmProject.OverlayShape copy = cloneOverlay(source);
            copy.setId("overlay-" + UUID.randomUUID());
            translateOverlay(copy, dx, dy);
            overlays.add(copy);
        }
        java.util.List<DmProject.TextBox> texts = new java.util.ArrayList<>();
        for (DmProject.TextBox source : content.texts) {
            DmProject.TextBox copy = cloneText(source);
            copy.setRoomLabelAnchored(false);
            copy.setId("text-" + UUID.randomUUID());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            texts.add(copy);
        }

        java.util.List<DmProject.TokenInstance> tokens = new java.util.ArrayList<>();
        Map<String, DmProject.TokenDefinition> adversaryDefinitions = new java.util.LinkedHashMap<>();
        for (DmProject.TokenInstance source : content.tokens) {
            var copy = cloneToken(source);
            copy.setId(UUID.randomUUID().toString());
            DmProject.TokenDefinition sourceDefinition = content.definitions.get(source.getDefinitionId());
            if (sourceDefinition != null && sourceDefinition.getAdversary() != null) {
                // Each adversary token owns its definition; the copy keeps the original's color, shape and artwork.
                DmProject.TokenDefinition own = dmmt.service.TokenLibraryService.copy(sourceDefinition);
                own.setId("adversary:" + UUID.randomUUID());
                adversaryDefinitions.put(own.getId(), own);
                copy.setDefinitionId(own.getId());
                copy.setPlayerVisible(false);
                copy.setConditions(new java.util.ArrayList<>());
                copy.setAdversaryState(new dmmt.model.DaggerheartAdversary.CombatState(0, 0, 0, false));
            }
            if (copy.getLight() != null) {
                copy.getLight().setId(DmProject.tokenLightId(copy.getId()));
            }
            if (copy.getEquipmentLight() != null) copy.getEquipmentLight().setId("equipment-torch-" + copy.getId());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            tokens.add(copy);
        }

        Runnable redo = () -> {
            content.definitions.forEach((id, definition) -> {
                if (definition.getAdversary() == null) state.getProject().getTokenDefinitions().putIfAbsent(id,
                        dmmt.service.TokenLibraryService.copy(definition));
            });
            adversaryDefinitions.forEach((id, definition) -> state.getProject().getTokenDefinitions().put(id,
                    dmmt.service.TokenLibraryService.copy(definition)));
            tokens.forEach(token -> applyTokenState(token.getId(), token));
            for (DmProject.LightSource light : lights) {
                if (findLightById(light.getId()) == null) {
                    state.getProject().getLighting().getLights().add(cloneLight(light));
                }
            }
            overlays.forEach(shape -> applyOverlayState(shape.getId(), shape));
            texts.forEach(box -> applyTextState(box.getId(), box));
        };
        Runnable undo = () -> {
            tokens.forEach(token -> applyTokenState(token.getId(), null));
            lights.forEach(light -> state.getProject().getLighting().getLights()
                    .removeIf(l -> light.getId().equals(l.getId())));
            overlays.forEach(shape -> applyOverlayState(shape.getId(), null));
            texts.forEach(box -> applyTextState(box.getId(), null));
            pruneGroup();
        };
        editorHistory.executeWithFog("Paste", redo, undo);

        clearGroup();
        clearSingleSelection();
        java.util.List<String> pasted = new java.util.ArrayList<>();
        tokens.forEach(t -> pasted.add(groupKey("token", t.getId())));
        lights.forEach(l -> pasted.add(groupKey("light", l.getId())));
        overlays.forEach(o -> pasted.add(groupKey("overlay", o.getId())));
        texts.forEach(t -> pasted.add(groupKey("text", t.getId())));
        if (pasted.size() == 1) {
            if (!tokens.isEmpty()) {
                state.setSelectedTokenId(tokens.get(0).getId());
            } else if (!lights.isEmpty()) {
                state.setSelectedLight(findLightById(lights.get(0).getId()));
            } else if (!overlays.isEmpty()) {
                state.setSelectedOverlayId(overlays.get(0).getId());
            } else {
                state.setSelectedTextId(texts.get(0).getId());
                syncTextControls(findTextBox(state.getSelectedTextId()));
            }
        } else {
            state.getGroupKeys().addAll(pasted);
        }
        status("Pasted " + pasted.size() + (pasted.size() == 1 ? " item." : " items."));
        return true;
    }

    private void pasteAdversary(String json) {
        final dmmt.service.DaggerheartAdversaryClipboard.Import imported;
        try {
            imported = new dmmt.service.DaggerheartAdversaryClipboard().parse(json);
        } catch (IllegalArgumentException exception) {
            status("Could not paste adversary: " + exception.getMessage());
            return;
        }
        commitTextEdit();
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double x = snapToken(hoverInsideCanvas ? hoverWorldX : camera.getX(), false);
        double y = snapToken(hoverInsideCanvas ? hoverWorldY : camera.getY(), false);
        String definitionId = "adversary:" + UUID.randomUUID();
        DmProject.TokenDefinition definition = imported.tokenDefinition();
        definition.setId(definitionId);
        DmProject.TokenInstance token = DmProject.TokenInstance.builder()
                .id(UUID.randomUUID().toString())
                .definitionId(definitionId)
                .x(x)
                .y(y)
                .sizeTiles(1)
                .playerVisible(false)
                .adversaryState(new dmmt.model.DaggerheartAdversary.CombatState(0, 0, 0, false))
                .conditions(new java.util.ArrayList<>())
                .build();
        editorHistory.execute("Paste adversary", () -> {
            state.getProject().getTokenDefinitions().put(definitionId, dmmt.service.TokenLibraryService.copy(definition));
            applyTokenState(token.getId(), token);
        }, () -> {
            applyTokenState(token.getId(), null);
            state.getProject().getTokenDefinitions().remove(definitionId);
            parkedAdversaryDefinitions.remove(definitionId);
        });
        state.setSelectedTokenId(token.getId());
        clearGroup();
        status("Pasted " + imported.adversary().getName() + ".");
        if (imported.imageUrl() != null && !imported.imageUrl().isBlank()) {
            Thread.startVirtualThread(() -> {
                final String image;
                try {
                    image = dmmt.service.DaggerheartAdversaryClipboard.downloadLocalImage(imported.imageUrl());
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    LOG.warn("Adversary artwork import was interrupted", exception);
                    return;
                } catch (java.io.IOException | IllegalArgumentException exception) {
                    LOG.warn("Could not import adversary token artwork", exception);
                    Platform.runLater(() -> {
                        if (findToken(token.getId()) != null) status("Could not load adversary artwork; see the application log.");
                    });
                    return;
                }
                Platform.runLater(() -> {
                    DmProject.TokenInstance current = findToken(token.getId());
                    DmProject.TokenDefinition currentDefinition = current == null ? null
                            : state.getProject().getTokenDefinitions().get(current.getDefinitionId());
                    if (currentDefinition == null || !definitionId.equals(currentDefinition.getId())) return;
                    try {
                        dmmt.render.TokenArt.applySource(currentDefinition, dmmt.render.TokenArt.decode(image), image);
                    } catch (java.io.IOException | IllegalArgumentException exception) {
                        LOG.warn("Could not prepare adversary token artwork", exception);
                        status("Could not load adversary artwork; see the application log.");
                        return;
                    }
                    tokenDefinitionChanged(currentDefinition);
                });
            });
        }
    }

    /** Copied items in the coordinates of the map they came from; survives map switches. */
    private static final class CopiedItems {
        private final java.util.List<DmProject.TokenInstance> tokens = new java.util.ArrayList<>();
        private final Map<String, DmProject.TokenDefinition> definitions = new java.util.LinkedHashMap<>();
        private final java.util.List<DmProject.LightSource> lights = new java.util.ArrayList<>();
        private final java.util.List<DmProject.OverlayShape> overlays = new java.util.ArrayList<>();
        private final java.util.List<DmProject.TextBox> texts = new java.util.ArrayList<>();
        private double centerX;
        private double centerY;

        private boolean isEmpty() {
            return tokens.isEmpty() && lights.isEmpty() && overlays.isEmpty() && texts.isEmpty();
        }
    }

    // Text style controls

    private void applyTextFontSize(int size) {
        if (editingTextId != null) {
            textEditor.applyFontSize(size);
            DmProject.TextBox editing = findTextBox(editingTextId);
            if (editing != null && editing.isAutoSize()) {
                fitTextBox(editing);
                updateTextEditorPlacement();
            }
            textEditor.focus();
        } else {
            executeTextChange("Change text size", state.getSelectedTextId(),
                    box -> box.getRuns().forEach(run -> run.setFontSize(size)));
        }
        rememberTextSettings();
    }

    private void applyTextColor(String color) {
        if (editingTextId != null) {
            textEditor.applyTextColor(color);
            textEditor.focus();
        } else {
            executeTextChange("Change text color", state.getSelectedTextId(),
                    box -> box.getRuns().forEach(run -> run.setColor(color)));
        }
        rememberTextSettings();
    }

    /** Background and border belong to the whole box, so they change live while editing and undo with the edit. */
    private void applyTextBoxStyle(String label, Consumer<DmProject.TextBox> mutator) {
        if (editingTextId != null) {
            DmProject.TextBox box = findTextBox(editingTextId);
            if (box != null) {
                mutator.accept(box);
                textEditor.setBoxColors(box.getBackgroundColor(), box.getBorderColor());
                textEditor.focus();
            }
        } else {
            executeTextChange(label, state.getSelectedTextId(), mutator);
        }
        rememberTextSettings();
    }

    private DmProject.TextSettings currentTextSettings() {
        return DmProject.TextSettings.builder()
                .fontSize(textSizeSpinner.getValue())
                .textColor(toHex(textColorPicker.getValue()))
                .backgroundColor(toRgba(textBackgroundPicker.getValue()))
                .borderColor(toRgba(textBorderPicker.getValue()))
                .build();
    }

    /** Stores the current text settings as this map's last used ones and as the global fallback. */
    private void rememberTextSettings() {
        DmProject.TextBox selected = findTextBox(editingTextId != null ? editingTextId : state.getSelectedTextId());
        if (selected != null && selected.isRoomLabel()) {
            return;
        }
        DmProject.TextSettings settings = currentTextSettings();
        state.getProject().setLastTextSettings(settings);
        preferences.putInt(PREF_TEXT_FONT_SIZE, settings.getFontSize());
        preferences.put(PREF_TEXT_COLOR, settings.getTextColor());
        preferences.put(PREF_TEXT_BACKGROUND, settings.getBackgroundColor());
        preferences.put(PREF_TEXT_BORDER, settings.getBorderColor());
    }

    /** The map's own last used settings, or the globally last used ones when the map has none yet. */
    private void loadTextSettingsIntoControls() {
        DmProject.TextSettings settings = state.getProject().getLastTextSettings();
        if (settings == null) {
            settings = DmProject.TextSettings.builder()
                    .fontSize(preferences.getInt(PREF_TEXT_FONT_SIZE, DmProject.DEFAULT_TEXT_SIZE))
                    .textColor(preferences.get(PREF_TEXT_COLOR, DmProject.DEFAULT_TEXT_COLOR))
                    .backgroundColor(preferences.get(PREF_TEXT_BACKGROUND, DmProject.DEFAULT_TEXT_BACKGROUND))
                    .borderColor(preferences.get(PREF_TEXT_BORDER, DmProject.TRANSPARENT))
                    .build();
        }
        syncingControls = true;
        try {
            textSizeSpinner.getValueFactory().setValue(clampFontSize(settings.getFontSize()));
            textColorPicker.setValue(CanvasMapRenderer.parseColor(settings.getTextColor()));
            textBackgroundPicker.setValue(CanvasMapRenderer.parseColor(settings.getBackgroundColor()));
            textBorderPicker.setValue(CanvasMapRenderer.parseColor(settings.getBorderColor()));
        } finally {
            syncingControls = false;
        }
    }

    /** Shows the selected box's style in the controls without treating it as a user change. */
    private void syncTextControls(DmProject.TextBox box) {
        syncingControls = true;
        try {
            if (!box.getRuns().isEmpty()) {
                DmProject.TextRun last = box.getRuns().get(box.getRuns().size() - 1);
                textSizeSpinner.getValueFactory().setValue(clampFontSize(last.getFontSize()));
                textColorPicker.setValue(CanvasMapRenderer.parseColor(last.getColor()));
            }
            textBackgroundPicker.setValue(CanvasMapRenderer.parseColor(box.getBackgroundColor()));
            textBorderPicker.setValue(CanvasMapRenderer.parseColor(box.getBorderColor()));
            textAutoSizeToggle.setSelected(box.isAutoSize());
            textPlayerToggle.setSelected(box.isPlayerVisible());
        } finally {
            syncingControls = false;
        }
        updateSelectionControls();
    }

    private void syncTextStyleControls(int size, String color) {
        syncingControls = true;
        try {
            textSizeSpinner.getValueFactory().setValue(clampFontSize(size));
            textColorPicker.setValue(CanvasMapRenderer.parseColor(color));
        } finally {
            syncingControls = false;
        }
    }

    private void drawTextSelection(GraphicsContext gc) {
        DmProject.TextBox box = findTextBox(state.getSelectedTextId());
        if (box == null || !state.getProject().isTextLayerVisible() || box.getId().equals(editingTextId)) {
            return;
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        double x = renderer.worldToScreenX(box.getX(), w, camera);
        double y = renderer.worldToScreenY(box.getY(), h, camera);
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(1.5);
        gc.setLineDashes(8, 6);
        gc.strokeRect(x, y, box.getWidth() * camera.getZoom(), box.getHeight() * camera.getZoom());
        gc.setLineDashes((double[]) null);
        if (draftText != null) {
            return;
        }
        gc.setFill(Color.YELLOW);
        for (int handle = 0; handle < TEXT_HANDLE_COUNT; handle++) {
            double[] p = textHandlePosition(box, handle);
            gc.fillRect(renderer.worldToScreenX(p[0], w, camera) - 5, renderer.worldToScreenY(p[1], h, camera) - 5, 10, 10);
        }
    }

    private static String toRgba(Color color) {
        return String.format(Locale.ROOT, "#%02X%02X%02X%02X",
                (int) Math.round(color.getRed() * 255),
                (int) Math.round(color.getGreen() * 255),
                (int) Math.round(color.getBlue() * 255),
                (int) Math.round(color.getOpacity() * 255));
    }

    private void tokenDefinitionChanged(DmProject.TokenDefinition definition) {
        if (state.getProject().getTokenDefinitions().containsKey(definition.getId())) {
            state.getProject().getTokenDefinitions().put(definition.getId(), dmmt.service.TokenLibraryService.copy(definition));
            editorHistory.bumpVersion();
            requestRemoteWorkspaceCommit();
        }
        if (CopiedItems != null && CopiedItems.definitions.containsKey(definition.getId())) {
            CopiedItems.definitions.put(definition.getId(), dmmt.service.TokenLibraryService.copy(definition));
        }
        renderDm();
        renderPlayer();
    }

    private DmProject.TokenInstance findToken(String id) {
        return id == null ? null : state.getProject().getTokens().stream().filter(t -> id.equals(t.getId())).findFirst().orElse(null);
    }

    private boolean isAdversary(DmProject.TokenInstance token) {
        DmProject.TokenDefinition definition = token == null ? null
                : state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        return definition != null && definition.getAdversary() != null;
    }

    private void openAdversaryStatblock(String id) {
        DmProject.TokenInstance token = findToken(id);
        DmProject.TokenDefinition definition = token == null ? null
                : state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        if (definition == null || definition.getAdversary() == null) return;
        dmmt.ui.AdversaryStatblockWindow existing = adversaryWindows.get(id);
        if (existing != null && existing.isShowing()) {
            existing.refresh();
            existing.focus();
            return;
        }
        var window = new dmmt.ui.AdversaryStatblockWindow(primaryStage, () -> findToken(id),
                () -> {
                    DmProject.TokenInstance current = findToken(id);
                    return current == null ? null : state.getProject().getTokenDefinitions().get(current.getDefinitionId());
                },
                (label, mutation) -> changeToken(id, label, mutation),
                (label, expression, attack, experiences) -> {
                    if (onlineController == null || !onlineController.running()) {
                        status("Start an online session to roll into the chat.");
                        return;
                    }
                    java.util.Optional<String> roll = attack
                            ? dmmt.ui.AdversaryRollWindow.show(primaryStage, label, expression, experiences)
                            : java.util.Optional.of(expression);
                    roll.ifPresent(value -> {
                        // Public roll, secret when the chat's secret-roll toggle (ui.chat.secretRoll) is on.
                        String error = value == null || value.isBlank() ? "Enter dice to roll."
                                : onlineController.rollDice(value, null, adversaryRollsSecret());
                        if (error != null) status(error);
                    });
                },
                (label, trait) -> {
                    if (onlineController == null || !onlineController.running()) {
                        status("Start an online session to send player reaction prompts.");
                    } else {
                        onlineController.sendReactionPrompt(trait);
                    }
                },
                (adversaryName, name, classification, text) -> {
                    if (onlineController == null || !onlineController.running()) {
                        status("Start an online session to link features in the chat.");
                        return;
                    }
                    String error = onlineController.shareAdversaryFeature(adversaryName, name, classification, text);
                    status(error != null ? error : name + " linked in chat.");
                });
        adversaryWindows.put(id, window);
    }

    private static DmProject.TokenInstance cloneToken(DmProject.TokenInstance token) {
        return DmProject.TokenInstance.builder().id(token.getId()).definitionId(token.getDefinitionId())
                .x(token.getX()).y(token.getY()).sizeTiles(token.getSizeTiles())
                .rotationDeg(token.getRotationDeg())
                .playerVisible(token.isPlayerVisible()).nameVisible(token.isNameVisible())
                .actorId(token.getActorId()).campaignId(token.getCampaignId())
                .conditions(token.getConditions() == null ? new java.util.ArrayList<>()
                        : token.getConditions().stream().map(condition -> condition == null ? null
                        : new DmProject.TokenCondition(condition.getId(), condition.getType(),
                        condition.getName(), condition.getIconId()))
                        .collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new)))
                .adversaryState(token.getAdversaryState() == null ? null
                        : new dmmt.model.DaggerheartAdversary.CombatState(token.getAdversaryState().getMarkedHp(),
                        token.getAdversaryState().getMarkedStress(), token.getAdversaryState().getTokens(),
                        token.getAdversaryState().isDead()))
                .light(token.getLight() == null ? null : cloneLight(token.getLight()))
                .equipmentLight(token.getEquipmentLight() == null ? null : cloneLight(token.getEquipmentLight())).build();
    }

                    private void applyTokenState(String id, DmProject.TokenInstance state) {
                        int index = -1;
        for (int i = 0; i < this.state.getProject().getTokens().size(); i++) {
            if (id.equals(this.state.getProject().getTokens().get(i).getId())) { index = i; break; }
        }
        if (state == null) {
           if (index >= 0) {
               String definitionId = this.state.getProject().getTokens().remove(index).getDefinitionId();
               dropUnusedAdversaryDefinition(definitionId);
           }
           if (id.equals(this.state.getSelectedTokenId())) this.state.setSelectedTokenId(null);
       } else {
           DmProject.TokenDefinition parked = parkedAdversaryDefinitions.remove(state.getDefinitionId());
           if (parked != null) this.state.getProject().getTokenDefinitions().putIfAbsent(parked.getId(), parked);
           if (index >= 0) this.state.getProject().getTokens().set(index, cloneToken(state));
           else this.state.getProject().getTokens().add(cloneToken(state));
       }
    }

    /** Definitions of removed adversary tokens, kept only so undo can restore them. */
    private final Map<String, DmProject.TokenDefinition> parkedAdversaryDefinitions = new java.util.HashMap<>();

    /** Adversary definitions belong to a single token, so they are dropped from the project with it. */
    private void dropUnusedAdversaryDefinition(String definitionId) {
       DmProject.TokenDefinition definition = state.getProject().getTokenDefinitions().get(definitionId);
       if (definition == null || definition.getAdversary() == null
               || state.getProject().getTokens().stream().anyMatch(t -> definitionId.equals(t.getDefinitionId()))) return;
       parkedAdversaryDefinitions.put(definitionId, state.getProject().getTokenDefinitions().remove(definitionId));
    }

    private double snapToken(double value, boolean free) {
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() / 2;
        return free ? value : Math.round(value / step) * step;
    }

    private String tokenName(DmProject.TokenInstance token) {
        DmProject.TokenDefinition definition = state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        return definition == null || definition.getName() == null ? token.getDefinitionId() : definition.getName();
    }

    private void addToken(DmProject.TokenDefinition definition, double x, double y) {
        setActiveTool(EditorTool.SELECT);
        clearSingleSelection();
        DmProject.TokenDefinition placed = dmmt.service.TokenLibraryService.copy(definition);
        if (placed.getAdversary() != null)
            placed.setId("adversary:" + UUID.randomUUID());
        state.getProject().getTokenDefinitions().put(placed.getId(), placed);
        DmProject.TokenInstance token = DmProject.TokenInstance.builder().id(UUID.randomUUID().toString())
                .definitionId(placed.getId()).x(snapToken(x, false)).y(snapToken(y, false))
                .sizeTiles(placed.getSizeTiles())
                .adversaryState(placed.getAdversary() == null ? null
                        : new dmmt.model.DaggerheartAdversary.CombatState(0, 0, 0, false)).build();
        editorHistory.execute("Place token", () -> applyTokenState(token.getId(), token),
                () -> applyTokenState(token.getId(), null));
        state.setSelectedTokenId(token.getId());
        dmCanvas.requestFocus();
        status("Placed " + definition.getName() + " (hidden from players). Drag to move; Shift moves freely.");
    }

    private void removeToken(String id) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null) return;
        LOG.info("Removing token '{}'", tokenName(token));
        DmProject.TokenInstance before = cloneToken(token);
        editorHistory.execute("Remove token", () -> applyTokenState(id, null), () -> applyTokenState(id, before));
    }

    private void changeToken(String id, String label, Consumer<DmProject.TokenInstance> change) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null) return;
        DmProject.TokenInstance before = cloneToken(token), after = cloneToken(token);
        change.accept(after);
        if (!before.equals(after)) {
            LOG.info("Token '{}': {}", tokenName(token), label);
            editorHistory.execute(label, () -> applyTokenState(id, after), () -> applyTokenState(id, before));
        }
    }

    private EditorHistory.Action lastPlayerMove;
    private String lastPlayerMoveToken;
    private long lastPlayerMoveAt;

    /** Applies a player's move tick; ticks of one drag are merged into a single undo step. */
    private void applyPlayerMove(String id, double x, double y) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null) return;
        long now = System.nanoTime();
        EditorHistory.Action top = editorHistory.peekUndo();
        if (remoteWorkspaceReplica == null && top != null && top == lastPlayerMove && id.equals(lastPlayerMoveToken)
                && now - lastPlayerMoveAt < 2_000_000_000L) {
            DmProject.TokenInstance after = cloneToken(token);
            after.setX(x);
            after.setY(y);
            applyTokenState(id, after);
            lastPlayerMove = new EditorHistory.Action(top.label(), () -> applyTokenState(id, after), top.undo());
            editorHistory.replaceLatest(lastPlayerMove);
            requestRemoteWorkspaceCommit();
        } else {
            changeToken(id, "Move token (player)", t -> { t.setX(x); t.setY(y); });
            EditorHistory.Action pushed = editorHistory.peekUndo();
            lastPlayerMove = pushed != null && "Move token (player)".equals(pushed.label()) ? pushed : null;
            lastPlayerMoveToken = id;
        }
        lastPlayerMoveAt = now;
    }

    private DmProject.TokenInstance pickToken(double x, double y) {
        for (int i = state.getProject().getTokens().size() - 1; i >= 0; i--) {
            DmProject.TokenInstance token = state.getProject().getTokens().get(i);
            if (dmmt.render.TokenGeometry.contains(state.getProject(), token, x, y)) return token;
        }
        return null;
    }

    private boolean onTokenHandle(DmProject.TokenInstance token, double x, double y, double zoom) {
        if (token == null) return false;
        double r = token.getSizeTiles() * state.getProject().getMap().getGrid().getPixelsPerCell() / 2;
        var point = dmmt.render.TokenGeometry.toWorld(token, r, r);
        return distance(x, y, point.getX(), point.getY()) <= 10 / Math.max(.01, zoom);
    }

    private boolean onTokenRotationHandle(DmProject.TokenInstance token, double x, double y, double zoom) {
        if (token == null) return false;
        double r = token.getSizeTiles() * state.getProject().getMap().getGrid().getPixelsPerCell() / 2;
        var point = dmmt.render.TokenGeometry.toWorld(token, 0, -r - 24 / Math.max(.01, zoom));
        return distance(x, y, point.getX(), point.getY()) <= 10 / Math.max(.01, zoom);
    }

    /** True when moving these group keys can change persistent light reveals (free lights or tokens with a light). */
    private boolean movesFogLight(java.util.Collection<String> keys) {
        return keys.stream().anyMatch(key -> key.startsWith("light:")
                || key.startsWith("token:") && findToken(keyId(key)) != null
                && (findToken(keyId(key)).getLight() != null || findToken(keyId(key)).getEquipmentLight() != null));
    }

    private void finishTokenDrag() {
        if (tokenDragBefore != null) {
            DmProject.TokenInstance current = findToken(tokenDragBefore.getId());
            if (current != null && !current.equals(tokenDragBefore)) {
                var before = tokenDragBefore;
                var after = cloneToken(current);
                LOG.info("Token '{}': {}", tokenName(current),
                        rotatingToken ? "rotated" : resizingToken ? "resized" : "moved");
                String label = rotatingToken ? "Rotate token" : resizingToken ? "Resize token" : "Move token";
                Runnable redo = () -> applyTokenState(after.getId(), after);
                Runnable undo = () -> applyTokenState(before.getId(), before);
                if (tokenDragFogBefore != null) {
                    editorHistory.recordWithFog(label, tokenDragFogBefore, redo, undo);
                } else {
                    editorHistory.record(label, redo, undo);
                }
            }
        }
        tokenDragBefore = null;
        tokenDragFogBefore = null;
        draggingToken = false;
        resizingToken = false;
        rotatingToken = false;
    }

    private void showTokenContextMenu(DmProject.TokenInstance token, double screenX, double screenY) {
        String id = token.getId();
        CheckMenuItem visible = new CheckMenuItem("Visible to players");
        visible.setSelected(token.isPlayerVisible());
        visible.setOnAction(e -> changeToken(id, "Change token visibility", t -> t.setPlayerVisible(visible.isSelected())));
        CheckMenuItem name = new CheckMenuItem("Show name (DM only)");
        name.setSelected(token.isNameVisible());
        name.setOnAction(e -> changeToken(id, "Change token name tag", t -> t.setNameVisible(name.isSelected())));
        MenuItem size = new MenuItem("Resize...");
        size.setOnAction(e -> Dialogs.askText(primaryStage, "Token size", "Diameter / side length in tiles (0.5-tile steps)",
                MaterialDesignR.RESIZE, "Resize", Double.toString(token.getSizeTiles()), value -> {
                    try {
                        double number = Double.parseDouble(value);
                        return Double.isFinite(number) && number >= .5 && number * 2 == Math.rint(number * 2)
                                ? null : "Enter a positive multiple of 0.5 tiles.";
                    } catch (NumberFormatException ex) { return "Enter a number."; }
                }).ifPresent(value -> changeToken(id, "Resize token", t -> t.setSizeTiles(Double.parseDouble(value)))));
        MenuItem remove = new MenuItem("Remove token from map");
        remove.setOnAction(e -> removeToken(id));
        java.util.List<MenuItem> items = new java.util.ArrayList<>(java.util.List.of(visible, name, size));
        if (isAdversary(token)) {
            items.add(adversaryTrackMenu(token, true));
            items.add(adversaryTrackMenu(token, false));
            MenuItem edit = new MenuItem("Edit token appearance...");
            edit.setOnAction(e -> editAdversaryToken(token));
            items.add(edit);
        }
        if (onlinePanel != null) {
            items.add(tokenConditionsMenu(token));
        }
        if (onlinePanel != null && token.getActorId() == null) {
            String mapId = state.getMultiLevelManifest() != null ? state.getMultiLevelManifest().getId() : state.getProject().getId();
            items.add(onlinePanel.tokenControlMenu(mapId, token));
        }
        items.addAll(tokenLightMenuItems(token));
        items.add(new SeparatorMenuItem());
        items.add(remove);
        hideLightMenu();
        activeLightMenu = new ContextMenu(items.toArray(new MenuItem[0]));
        activeLightMenu.show(dmCanvas, screenX, screenY);
    }

    private java.util.List<MenuItem> tokenLightMenuItems(DmProject.TokenInstance token) {
        String id = token.getId();
        var items = new java.util.ArrayList<MenuItem>();
        DmProject.LightSource attached = token.getLight();
        DmProject.LightSource equipment = token.getEquipmentLight();
        if (attached == null) {
            MenuItem addLight = new MenuItem(equipment == null ? "Add light (torch)" : "Add additional light (torch)");
            addLight.setOnAction(e -> addTokenLight(id));
            items.add(addLight);
        } else {
            Menu lightMenu = new Menu("Light");
            lightMenu.getItems().addAll(lightMenuItems(attached, false));
            items.add(lightMenu);
        }
        if (equipment != null && Tuning.ONLINE_CHARACTER_LIGHT_CONTROLS.get()) {
            Menu lightMenu = new Menu(attached == null ? "Light" : "Character light");
            lightMenu.getItems().addAll(lightMenuItems(equipment, false));
            MenuItem reset = new MenuItem("Reset character light");
            reset.setOnAction(e -> {
                try {
                    setCharacterLight(equipment.getId(), null, "Reset character light");
                } catch (IOException | IllegalArgumentException ex) {
                    Dialogs.error(primaryStage, "Could not reset character light", ex.getMessage());
                }
            });
            lightMenu.getItems().addAll(new SeparatorMenuItem(), reset);
            items.add(lightMenu);
        }
        return items;
    }

    /** Quick HP / Stress marking for an adversary token, so the statblock does not need to be open. */
    private MenuItem adversaryTrackMenu(DmProject.TokenInstance token, boolean hp) {
        String id = token.getId();
        var adversary = state.getProject().getTokenDefinitions().get(token.getDefinitionId()).getAdversary();
        int max = Math.max(0, hp ? adversary.getMaxHp() : adversary.getMaxStress());
        var state = token.getAdversaryState();
        int[] marked = {state == null ? 0 : hp ? state.getMarkedHp() : state.getMarkedStress()};
        Label name = new Label(hp ? "HP" : "Stress");
        name.setMinWidth(46);
        Label value = new Label();
        value.setMinWidth(40);
        value.setAlignment(javafx.geometry.Pos.CENTER);
        Button less = new Button("-");
        Button more = new Button("+");
        Runnable update = () -> {
            value.setText(marked[0] + " / " + max);
            less.setDisable(marked[0] <= 0);
            more.setDisable(marked[0] >= max);
        };
        less.setOnAction(e -> {
            marked[0] = Math.max(0, marked[0] - 1);
            setAdversaryMarks(id, hp, marked[0]);
            update.run();
        });
        more.setOnAction(e -> {
            marked[0] = Math.min(max, marked[0] + 1);
            setAdversaryMarks(id, hp, marked[0]);
            update.run();
        });
        update.run();
        HBox row = new HBox(6, name, less, value, more);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        javafx.scene.control.CustomMenuItem item = new javafx.scene.control.CustomMenuItem(row, false);
        return item;
    }

    private void setAdversaryMarks(String id, boolean hp, int value) {
        changeToken(id, hp ? "Change adversary HP" : "Change adversary Stress", t -> {
            var state = t.getAdversaryState() == null
                    ? new dmmt.model.DaggerheartAdversary.CombatState(0, 0, 0, false) : t.getAdversaryState();
            if (hp) state.setMarkedHp(value);
            else state.setMarkedStress(value);
            t.setAdversaryState(state);
        });
        var window = adversaryWindows.get(id);
        if (window != null && window.isShowing()) window.refresh();
    }

    private void editAdversaryToken(DmProject.TokenInstance token) {
        DmProject.TokenDefinition current = state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        if (current == null) return;
        dmmt.ui.TokenEditor.show(primaryStage, current, null).ifPresent(edited -> {
            DmProject.TokenDefinition before = dmmt.service.TokenLibraryService.copy(current);
            DmProject.TokenDefinition after = dmmt.service.TokenLibraryService.copy(edited);
            after.setId(before.getId());
            after.setAdversary(before.getAdversary());
            String definitionId = before.getId();
            editorHistory.execute("Edit adversary token", () -> {
                state.getProject().getTokenDefinitions().put(definitionId, dmmt.service.TokenLibraryService.copy(after));
                tokenDefinitionChanged(after);
            }, () -> {
                state.getProject().getTokenDefinitions().put(definitionId, dmmt.service.TokenLibraryService.copy(before));
                tokenDefinitionChanged(before);
            });
        });
    }

    private Menu tokenConditionsMenu(DmProject.TokenInstance token) {
        Menu menu = new Menu("Conditions");
        java.util.List<DmProject.TokenCondition> active = token.getConditions() == null
                ? java.util.List.of() : token.getConditions();
        for (String type : java.util.List.of("hidden", "restrained", "vulnerable")) {
            String conditionName = dmmt.online.OnlineTokenConditions.builtInName(type);
            DmProject.TokenCondition condition = active.stream()
                    .filter(item -> type.equals(item.getType())).findFirst().orElse(null);
            CheckMenuItem item = new CheckMenuItem(conditionName);
            item.setSelected(condition != null);
            item.setOnAction(event -> setOnlineTokenCondition(token, type, conditionName,
                    condition == null ? type : condition.getId(),
                    dmmt.online.OnlineTokenConditions.iconId(type, null), item.isSelected()));
            menu.getItems().add(item);
        }
        for (DmProject.TokenCondition condition : active) {
            if (!"custom".equals(condition.getType())) continue;
            CheckMenuItem item = new CheckMenuItem(condition.getName());
            item.setSelected(true);
            item.setOnAction(event -> setOnlineTokenCondition(token, "custom", condition.getName(),
                    condition.getId(), dmmt.online.OnlineTokenConditions.iconId("custom", condition.getIconId()),
                    item.isSelected()));
            menu.getItems().add(item);
        }
        menu.getItems().add(new SeparatorMenuItem());
        MenuItem custom = new MenuItem("Add custom condition...");
        custom.setOnAction(event -> dmmt.ui.OnlineConditionDialog.show(primaryStage)
                .ifPresent(value -> setOnlineTokenCondition(token, "custom", value.name(), null,
                        value.iconId(), true)));
        menu.getItems().add(custom);
        return menu;
    }

    private void setOnlineTokenCondition(DmProject.TokenInstance token, String type, String name,
                                        String conditionId, String iconId, boolean enabled) {
        if (onlinePanel == null) return;
        onlinePanel.setTokenCondition(token.getId(), type, name, conditionId, iconId, enabled)
                .whenComplete((result, error) -> Platform.runLater(() -> {
                    if (error != null) {
                        Dialogs.error(primaryStage, "Could not update condition",
                                java.util.Objects.requireNonNullElse(error.getMessage(), "The condition update failed."));
                    } else if (result == null || !result.ok()) {
                        Dialogs.error(primaryStage, "Could not update condition",
                                result == null ? "The condition update failed." : result.reason());
                    }
                }));
    }

    private void addTokenLight(String id) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null || token.getLight() != null) return;
        DmProject.LightSource light = presetLight(DmProject.tokenLightId(id), token.getX(), token.getY(), LightPreset.TORCH);
        DmProject.TokenInstance before = cloneToken(token);
        DmProject.TokenInstance after = cloneToken(token);
        after.setLight(light);
        LOG.info("Token '{}': added light", tokenName(token));
        editorHistory.executeWithFog("Add token light", () -> applyTokenState(id, after), () -> applyTokenState(id, before));
        status("Added a torch to the token. Right-click it to change the light.");
    }

    private void drawTokenSelection(GraphicsContext gc) {
        DmProject.TokenInstance token = findToken(state.getSelectedTokenId());
        if (token == null) return;
        var camera = state.getProject().getViews().getDmCamera();
        double x = renderer.worldToScreenX(token.getX(), dmCanvas.getWidth(), camera);
        double y = renderer.worldToScreenY(token.getY(), dmCanvas.getHeight(), camera);
        double r = token.getSizeTiles() * state.getProject().getMap().getGrid().getPixelsPerCell() * camera.getZoom() / 2;
        gc.save();
        gc.translate(x, y);
        gc.rotate(token.getRotationDeg());
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(1.5);
        gc.setLineDashes(6, 4);
        gc.strokeRect(-r, -r, r * 2, r * 2);
        gc.setFill(Color.YELLOW);
        gc.fillRect(r - 4, r - 4, 8, 8);
        gc.setLineDashes();
        gc.strokeLine(0, -r, 0, -r - 16);
        gc.setFill(Color.web("#222222"));
        gc.fillOval(-9, -r - 33, 18, 18);
        gc.strokeOval(-9, -r - 33, 18, 18);
        gc.setFill(Color.YELLOW);
        gc.setFont(javafx.scene.text.Font.font("System", 15));
        gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
        gc.fillText("\u21bb", 0, -r - 24);
        gc.restore();
    }

    // ---- Multi-selection (rectangle / Ctrl+click) ----

    private static String groupKey(String kind, String id) {
        return kind + ":" + id;
    }

    private void clearGroup() {
        finishNudge();
        state.getGroupKeys().clear();
        draggingGroup = false;
        marqueeActive = false;
        groupStartPositions = null;
        groupFogBefore = null;
    }

    private void clearSingleSelection() {
        finishNudge();
        state.setSelectedTokenId(null);
        state.setSelectedLight(null);
        state.setSelectedTextId(null);
        state.setSelectedOverlayId(null);
        state.setSelectedLayer(null);
    }

    /** Drops group members that no longer exist (deleted, undone, or image layers that got locked). */
    private void pruneGroup() {
        state.getGroupKeys().removeIf(key -> groupBounds(key) == null);
    }

    private void seedGroupFromSingleSelection() {
        if (findToken(state.getSelectedTokenId()) != null) state.getGroupKeys().add(groupKey("token", state.getSelectedTokenId()));
        if (state.getSelectedLight() != null && findLightById(state.getSelectedLight().getId()) != null) {
            state.getGroupKeys().add(groupKey("light", state.getSelectedLight().getId()));
        }
        if (findTextBox(state.getSelectedTextId()) != null) {
            state.getGroupKeys().add(groupKey("text", state.getSelectedTextId()));
        }
        if (findOverlay(state.getSelectedOverlayId()) != null) {
            state.getGroupKeys().add(groupKey("overlay", state.getSelectedOverlayId()));
        }
        if (state.getSelectedLayer() != null && !isImageLayerLocked() && findLayerById(state.getSelectedLayer().getId()) != null) {
            state.getGroupKeys().add(groupKey("layer", state.getSelectedLayer().getId()));
        }
    }

    /** Topmost selectable item under the point, in the same priority order as single selection. */
    private String pickGroupKey(double worldX, double worldY, double zoom) {
        DmProject.TokenInstance token = pickToken(worldX, worldY);
        if (token != null) return groupKey("token", token.getId());
        DmProject.LightSource light = pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, zoom));
        if (light != null) {
            return groupKey("light", light.getId());
        }
        DmProject.TextBox box = pickTextBox(worldX, worldY);
        if (box != null) {
            return groupKey("text", box.getId());
        }
        DmProject.OverlayShape overlay = pickOverlay(worldX, worldY, zoom);
        if (overlay != null) {
            return groupKey("overlay", overlay.getId());
        }
        DmProject.ImageLayer layer = isImageLayerLocked() ? null : pickTopmostLayer(worldX, worldY);
        return layer == null ? null : groupKey("layer", layer.getId());
    }

    private boolean onSingleSelectionHandle(double worldX, double worldY, double zoom) {
        if (onTokenHandle(findToken(state.getSelectedTokenId()), worldX, worldY, zoom)
                || onTokenRotationHandle(findToken(state.getSelectedTokenId()), worldX, worldY, zoom)) return true;
        DmProject.TextBox text = state.getProject().isTextLayerVisible() ? findTextBox(state.getSelectedTextId()) : null;
        if (text != null && pickTextHandle(text, worldX, worldY, zoom) >= 0) {
            return true;
        }
        if (isOnOverlayHandle(findOverlay(state.getSelectedOverlayId()), worldX, worldY, zoom)) {
            return true;
        }
        return state.getSelectedLayer() != null && !isImageLayerLocked()
                && distance(worldX, worldY, state.getSelectedLayer().getX() + state.getSelectedLayer().getWidth(),
                state.getSelectedLayer().getY() + state.getSelectedLayer().getHeight()) < Tuning.LAYER_HANDLE_RADIUS.get() / Math.max(0.01, zoom);
    }

    /** Handles Select-tool presses for group selection; returns true when the press was consumed. */
    private boolean pressGroupSelection(double worldX, double worldY, double zoom, boolean ctrl) {
        pruneGroup();
        String hit = pickGroupKey(worldX, worldY, zoom);
        if (ctrl) {
            if (hit == null) {
                return true;
            }
            if (state.getGroupKeys().isEmpty()) {
                seedGroupFromSingleSelection();
            }
            if (!state.getGroupKeys().remove(hit)) {
                state.getGroupKeys().add(hit);
            }
            clearSingleSelection();
            status(state.getGroupKeys().size() + " selected. Drag to move, Del to delete, Ctrl+click to add or remove.");
            return true;
        }
        if (!state.getGroupKeys().isEmpty()) {
            if (hit != null && state.getGroupKeys().contains(hit)) {
                draggingGroup = true;
                groupLastX = worldX;
                groupLastY = worldY;
                groupPressX = worldX;
                groupPressY = worldY;
                groupStartPositions = captureGroupPositions();
                groupFogBefore = movesFogLight(state.getGroupKeys()) ? editorHistory.snapshotFog() : null;
                return true;
            }
            clearGroup();
        }
        if (hit == null && !onSingleSelectionHandle(worldX, worldY, zoom)) {
            clearSingleSelection();
            marqueeActive = true;
            marqueeStartX = worldX;
            marqueeStartY = worldY;
            marqueeCurrentX = worldX;
            marqueeCurrentY = worldY;
            return true;
        }
        return false;
    }

    private static String keyId(String key) {
        return key.substring(key.indexOf(':') + 1);
    }

    private double[] groupPosition(String key) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = findToken(id);
            return token == null ? null : new double[]{token.getX(), token.getY()};
        }
        if (key.startsWith("light:")) {
            DmProject.LightSource light = findLightById(id);
            return light == null ? null : new double[]{light.getX(), light.getY()};
        }
        if (key.startsWith("text:")) {
            DmProject.TextBox box = findTextBox(id);
            return box == null ? null : box.isRoomLabel()
                    ? new double[]{box.getX(), box.getY(), box.isRoomLabelAnchored() ? 1 : 0,
                    box.getRoomLabelCenterX(), box.getRoomLabelCenterY()}
                    : new double[]{box.getX(), box.getY()};
        }
        if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = findOverlay(id);
            return shape == null ? null : new double[]{shape.getX(), shape.getY()};
        }
        DmProject.ImageLayer layer = findLayerById(id);
        return layer == null ? null : new double[]{layer.getX(), layer.getY()};
    }

    private Map<String, double[]> captureGroupPositions() {
        return capturePositions(state.getGroupKeys());
    }

    private Map<String, double[]> capturePositions(java.util.Set<String> keys) {
        Map<String, double[]> positions = new java.util.LinkedHashMap<>();
        for (String key : keys) {
            double[] position = groupPosition(key);
            if (position != null) {
                positions.put(key, position);
            }
        }
        return positions;
    }

    private void moveGroupBy(double dx, double dy) {
        for (String key : state.getGroupKeys()) {
            double[] p = groupPosition(key);
            if (p != null) {
                moveGroupItemTo(key, p[0] + dx, p[1] + dy);
            }
        }
    }

    private void moveGroupItemTo(String key, double x, double y) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = findToken(id);
            if (token != null) { token.setX(x); token.setY(y); }
        } else if (key.startsWith("light:")) {
            DmProject.LightSource light = findLightById(id);
            if (light != null) {
                light.setX(x);
                light.setY(y);
            }
        } else if (key.startsWith("text:")) {
            DmProject.TextBox box = findTextBox(id);
            if (box != null) {
                if (!same(box.getX(), x) || !same(box.getY(), y)) {
                    box.setRoomLabelAnchored(false);
                }
                box.setX(x);
                box.setY(y);
            }
        } else if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = findOverlay(id);
            if (shape != null) {
                translateOverlay(shape, x - shape.getX(), y - shape.getY());
            }
        } else {
            DmProject.ImageLayer layer = findLayerById(id);
            if (layer != null) {
                layer.setX(x);
                layer.setY(y);
            }
        }
    }

    private void finishGroupDrag() {
        draggingGroup = false;
        Map<String, double[]> before = groupStartPositions;
        FogMask.Snapshot fogBefore = groupFogBefore;
        groupStartPositions = null;
        groupFogBefore = null;
        if (before == null) {
            return;
        }
        recordPositionMove(before, capturePositions(before.keySet()), fogBefore);
    }

    private void recordPositionMove(Map<String, double[]> before, Map<String, double[]> after,
                                    FogMask.Snapshot fogBefore) {
        boolean changed = before.entrySet().stream().anyMatch(e -> {
            double[] now = after.get(e.getKey());
            return now != null && !java.util.Arrays.equals(e.getValue(), now);
        });
        if (!changed) {
            FogMask.Snapshot fogAfter = fogBefore == null ? null : editorHistory.snapshotFog();
            if (fogAfter == null || fogBefore.sameBits(fogAfter)) {
                return;
            }
        }
        Runnable redo = () -> after.forEach(this::restoreGroupPosition);
        Runnable undo = () -> before.forEach(this::restoreGroupPosition);
        if (fogBefore != null) {
            editorHistory.recordWithFog("Move selection", fogBefore, redo, undo);
        } else {
            editorHistory.record("Move selection", redo, undo);
        }
    }

    private void restoreGroupPosition(String key, double[] position) {
        moveGroupItemTo(key, position[0], position[1]);
        if (key.startsWith("text:") && position.length >= 5) {
            DmProject.TextBox box = findTextBox(keyId(key));
            if (box != null) {
                box.setRoomLabelAnchored(position[2] != 0);
                box.setRoomLabelCenterX(position[3]);
                box.setRoomLabelCenterY(position[4]);
            }
        }
    }

    private java.util.Set<String> selectedMovementKeys() {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>(state.getGroupKeys());
        if (keys.isEmpty()) {
            if (state.getSelectedTokenId() != null) keys.add(groupKey("token", state.getSelectedTokenId()));
            if (state.getSelectedLight() != null) {
                keys.add(groupKey("light", state.getSelectedLight().getId()));
            }
            if (state.getSelectedTextId() != null) {
                keys.add(groupKey("text", state.getSelectedTextId()));
            }
            if (state.getSelectedOverlayId() != null) {
                keys.add(groupKey("overlay", state.getSelectedOverlayId()));
            }
            if (state.getSelectedLayer() != null) {
                keys.add(groupKey("layer", state.getSelectedLayer().getId()));
            }
        }
        keys.removeIf(key -> groupBounds(key) == null);
        return keys;
    }

    private void handleNudgePressed(javafx.scene.input.KeyEvent event) {
        KeyCode code = event.getCode();
        if (code != KeyCode.UP && code != KeyCode.DOWN && code != KeyCode.LEFT && code != KeyCode.RIGHT) {
            return;
        }
        if (dmCanvas.getScene() == null || dmCanvas.getScene().getFocusOwner() != dmCanvas
                || (dmCanvas.getScene().getWindow() != null && !dmCanvas.getScene().getWindow().isFocused())
                || event.isControlDown() || event.isAltDown() || event.isMetaDown()
                || editingTextId != null
                || (textEditor != null && textEditor.isShowing())
                || interactionInProgress() || draggingGroup || marqueeActive || canvasMouseDown
                || pingArmed || laserActive || laserToolActive) {
            return;
        }
        java.util.Set<String> keys = selectedMovementKeys();
        if (nudgeStartPositions != null && !nudgeStartPositions.keySet().equals(keys)) {
            finishNudge();
        }
        if (keys.isEmpty()) {
            return;
        }
        if (nudgeStartPositions == null) {
            nudgeStartPositions = capturePositions(keys);
            nudgeFogBefore = movesFogLight(keys) ? editorHistory.snapshotFog() : null;
        }
        nudgeArrowKeys.add(code);
        double step = state.getProject().getMap().getGrid().getPixelsPerCell() * (event.isShiftDown() ? 1.0 : 0.1);
        double dx = code == KeyCode.LEFT ? -step : code == KeyCode.RIGHT ? step : 0;
        double dy = code == KeyCode.UP ? -step : code == KeyCode.DOWN ? step : 0;
        for (String key : keys) {
            double[] position = groupPosition(key);
            moveGroupItemTo(key, position[0] + dx, position[1] + dy);
        }
        // Rotation transforms the model itself; world axes already match the displayed DM axes.
        updateWorkspaceLighting();
        if (remoteWorkspaceReplica == null) {
            editorHistory.bumpVersion();
        }
        lastInputNanos = System.nanoTime();
        renderDm();
        renderPlayer();
        event.consume();
    }

    private void finishNudge() {
        Map<String, double[]> before = nudgeStartPositions;
        FogMask.Snapshot fogBefore = nudgeFogBefore;
        nudgeStartPositions = null;
        nudgeFogBefore = null;
        nudgeArrowKeys.clear();
        if (before != null) {
            recordPositionMove(before, capturePositions(before.keySet()), fogBefore);
        }
    }

    private void deleteGroup() {
        commitTextEdit();
        java.util.List<String> keys = new java.util.ArrayList<>(state.getGroupKeys());
        Map<String, Object> backups = new java.util.LinkedHashMap<>();
        for (String key : keys) {
            String id = keyId(key);
            if (key.startsWith("token:")) {
                backups.put(key, cloneToken(findToken(id)));
            } else if (key.startsWith("light:")) {
                backups.put(key, cloneLight(findLightById(id)));
            } else if (key.startsWith("text:")) {
                backups.put(key, cloneText(findTextBox(id)));
            } else if (key.startsWith("overlay:")) {
                backups.put(key, cloneOverlay(findOverlay(id)));
            } else {
                backups.put(key, cloneLayer(findLayerById(id)));
            }
        }
        Runnable redo = () -> {
            for (String key : keys) {
                String id = keyId(key);
                if (key.startsWith("token:")) {
                    applyTokenState(id, null);
                } else if (key.startsWith("light:")) {
                    state.getProject().getLighting().getLights().removeIf(l -> id.equals(l.getId()));
                } else if (key.startsWith("text:")) {
                    applyTextState(id, null);
                } else if (key.startsWith("overlay:")) {
                    applyOverlayState(id, null);
                } else {
                    state.getProject().getImageLayers().removeIf(l -> id.equals(l.getId()));
                }
            }
            clearGroup();
            clearSingleSelection();
        };
        Runnable undo = () -> {
            for (Map.Entry<String, Object> entry : backups.entrySet()) {
                String key = entry.getKey();
                String id = keyId(key);
                if (key.startsWith("token:")) {
                    applyTokenState(id, (DmProject.TokenInstance) entry.getValue());
                } else if (key.startsWith("light:")) {
                    if (findLightById(id) == null) {
                        state.getProject().getLighting().getLights().add(cloneLight((DmProject.LightSource) entry.getValue()));
                    }
                } else if (key.startsWith("text:")) {
                    applyTextState(id, (DmProject.TextBox) entry.getValue());
                } else if (key.startsWith("overlay:")) {
                    applyOverlayState(id, (DmProject.OverlayShape) entry.getValue());
                } else if (findLayerById(id) == null) {
                    state.getProject().getImageLayers().add(cloneLayer((DmProject.ImageLayer) entry.getValue()));
                }
            }
            state.getGroupKeys().clear();
            state.getGroupKeys().addAll(keys);
        };
        int count = keys.size();
        editorHistory.executeWithFog("Delete selection", redo, undo);
        status("Deleted " + count + " selected items.");
    }

    /** World bounds {minX, minY, maxX, maxY} of a group member, or null when it no longer exists / is not selectable. */
    private double[] groupBounds(String key) {
        String id = keyId(key);
        if (key.startsWith("token:")) {
            DmProject.TokenInstance token = findToken(id);
            if (token == null) return null;
            double r = dmmt.render.TokenGeometry.halfExtent(state.getProject(), token);
            return new double[]{token.getX() - r, token.getY() - r, token.getX() + r, token.getY() + r};
        }
        if (key.startsWith("light:")) {
            DmProject.LightSource light = findLightById(id);
            return light == null ? null : new double[]{light.getX(), light.getY(), light.getX(), light.getY()};
        }
        if (key.startsWith("text:")) {
            DmProject.TextBox box = state.getProject().isTextLayerVisible() ? findTextBox(id) : null;
            return box == null ? null
                    : new double[]{box.getX(), box.getY(), box.getX() + box.getWidth(), box.getY() + box.getHeight()};
        }
        if (key.startsWith("overlay:")) {
            DmProject.OverlayShape shape = findOverlay(id);
            if (shape == null) {
                return null;
            }
            HistoryFeedback.Target bounds = HistoryFeedback.overlayBounds(shape);
            return bounds == null ? null : new double[]{bounds.x1(), bounds.y1(), bounds.x2(), bounds.y2()};
        }
        DmProject.ImageLayer layer = isImageLayerLocked() ? null : findLayerById(id);
        return layer == null ? null
                : new double[]{layer.getX(), layer.getY(), layer.getX() + layer.getWidth(), layer.getY() + layer.getHeight()};
    }

    private void selectInMarquee() {
        double zoom = Math.max(0.01, state.getProject().getViews().getDmCamera().getZoom());
        if (Math.abs(marqueeCurrentX - marqueeStartX) < Tuning.MARQUEE_MIN_DRAG.get() / zoom
                && Math.abs(marqueeCurrentY - marqueeStartY) < Tuning.MARQUEE_MIN_DRAG.get() / zoom) {
            return;
        }
        state.getGroupKeys().clear();
        state.getGroupKeys().addAll(keysInMarquee());
        if (!state.getGroupKeys().isEmpty()) {
            status(state.getGroupKeys().size() + " selected. Drag to move, Del to delete, Ctrl+click to add or remove.");
        }
    }

    private java.util.List<String> keysInMarquee() {
        double minX = Math.min(marqueeStartX, marqueeCurrentX);
        double maxX = Math.max(marqueeStartX, marqueeCurrentX);
        double minY = Math.min(marqueeStartY, marqueeCurrentY);
        double maxY = Math.max(marqueeStartY, marqueeCurrentY);
        java.util.List<String> candidates = new java.util.ArrayList<>();
        state.getProject().getTokens().forEach(t -> candidates.add(groupKey("token", t.getId())));
        state.getProject().getLighting().getLights().forEach(l -> candidates.add(groupKey("light", l.getId())));
        state.getProject().getTextBoxes().forEach(t -> candidates.add(groupKey("text", t.getId())));
        state.getProject().getOverlays().forEach(o -> candidates.add(groupKey("overlay", o.getId())));
        state.getProject().getImageLayers().forEach(l -> candidates.add(groupKey("layer", l.getId())));
        java.util.List<String> result = new java.util.ArrayList<>();
        for (String key : candidates) {
            double[] b = groupBounds(key);
            if (b == null) {
                continue;
            }
            // Big image layers only count when fully enclosed; everything else when touched by the rectangle.
            boolean selected = key.startsWith("layer:")
                    ? b[0] >= minX && b[1] >= minY && b[2] <= maxX && b[3] <= maxY
                    : b[2] >= minX && b[0] <= maxX && b[3] >= minY && b[1] <= maxY;
            if (selected) {
                result.add(key);
            }
        }
        return result;
    }

    private void strokeGroupItem(GraphicsContext gc, String key, DmProject.CameraState camera, double w, double h) {
        double[] b = groupBounds(key);
        if (b == null) {
            return;
        }
        double zoom = camera.getZoom();
        double x = renderer.worldToScreenX(b[0], w, camera);
        double y = renderer.worldToScreenY(b[1], h, camera);
        if (key.startsWith("light:")) {
            gc.strokeOval(x - 14, y - 14, 28, 28);
        } else {
            gc.strokeRect(x - 2, y - 2, (b[2] - b[0]) * zoom + 4, (b[3] - b[1]) * zoom + 4);
        }
    }

    private void drawGroupSelection(GraphicsContext gc) {
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double w = dmFogCanvas.getWidth();
        double h = dmFogCanvas.getHeight();
        double zoom = camera.getZoom();
        gc.setLineDashes(8, 6);
        if (!state.getGroupKeys().isEmpty()) {
            gc.setStroke(Color.YELLOW);
            gc.setLineWidth(1.5);
            for (String key : state.getGroupKeys()) {
                strokeGroupItem(gc, key, camera, w, h);
            }
        }
        if (marqueeActive) {
            java.util.List<String> inside = keysInMarquee();
            boolean any = !inside.isEmpty();
            Color accent = any ? Color.LIMEGREEN : Color.CYAN;
            double x = renderer.worldToScreenX(Math.min(marqueeStartX, marqueeCurrentX), w, camera);
            double y = renderer.worldToScreenY(Math.min(marqueeStartY, marqueeCurrentY), h, camera);
            double rw = Math.abs(marqueeCurrentX - marqueeStartX) * zoom;
            double rh = Math.abs(marqueeCurrentY - marqueeStartY) * zoom;
            gc.setFill(Color.color(accent.getRed(), accent.getGreen(), accent.getBlue(), any ? 0.22 : 0.12));
            gc.fillRect(x, y, rw, rh);
            gc.setStroke(accent);
            gc.setLineWidth(1.5);
            gc.strokeRect(x, y, rw, rh);
            gc.setLineDashes((double[]) null);
            gc.setLineWidth(2.5);
            for (String key : inside) {
                strokeGroupItem(gc, key, camera, w, h);
            }
            if (any) {
                gc.setFill(accent);
                gc.fillText(String.valueOf(inside.size()), x + 6, y + 16);
            }
        }
        gc.setLineDashes((double[]) null);
    }

    // ---- Light context menu ----

    private void showLightContextMenu(DmProject.LightSource light, double screenX, double screenY) {
        ContextMenu menu = new ContextMenu();
        menu.getItems().addAll(lightMenuItems(light, true));
        hideLightMenu();
        activeLightMenu = menu;
        menu.setOnHidden(e -> {
            if (activeLightMenu == menu) {
                activeLightMenu = null;
            }
        });
        menu.show(dmCanvas, screenX, screenY);
    }

    /** The shared light options; token lights omit removal because they are switched off instead. */
    private java.util.List<MenuItem> lightMenuItems(DmProject.LightSource light, boolean withRemove) {
        String id = light.getId();

        CheckMenuItem power = new CheckMenuItem("Light on");
        power.setSelected(light.isEnabled());
        power.setOnAction(e -> updateLight(id, power.isSelected() ? "Turn light on" : "Turn light off", l -> l.setEnabled(power.isSelected())));

        Menu revealMenu = new Menu("Fog reveal");
        ToggleGroup revealGroup = new ToggleGroup();
        Object[][] revealOptions = {
                {"Keep revealed", DmProject.RevealMode.PERSISTENT},
                {"Only while lit", DmProject.RevealMode.WHILE_LIT},
                {"Don't reveal", DmProject.RevealMode.NONE}
        };
        DmProject.RevealMode currentMode = light.getRevealMode() == null ? DmProject.RevealMode.WHILE_LIT : light.getRevealMode();
        for (Object[] option : revealOptions) {
            DmProject.RevealMode mode = (DmProject.RevealMode) option[1];
            RadioMenuItem item = new RadioMenuItem((String) option[0]);
            item.setToggleGroup(revealGroup);
            item.setSelected(mode == currentMode);
            item.setOnAction(e -> updateLight(id, "Change light reveal mode", l -> l.setRevealMode(mode)));
            revealMenu.getItems().add(item);
        }

        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
        Menu rangeMenu = new Menu("Range (" + lightValue(light.getRange() / cell) + " tiles)");
        ToggleGroup rangeGroup = new ToggleGroup();
        for (double tiles : Tuning.lightMenuRanges()) {
            RadioMenuItem item = new RadioMenuItem((tiles == Math.floor(tiles) ? String.valueOf((int) tiles) : String.valueOf(tiles)) + " tiles");
            item.setToggleGroup(rangeGroup);
            item.setSelected(Math.abs(light.getRange() - tiles * cell) < 0.5);
            item.setOnAction(e -> updateLight(id, "Change light range", l -> l.setRange(tiles * cell)));
            rangeMenu.getItems().add(item);
        }

        var currentFlicker = light.getFlicker();
        Menu flickerMenu = new Menu(currentFlicker == null || !currentFlicker.isEnabled() ? "Flicker (off)"
                : "Flicker (" + lightValue(currentFlicker.getStrength()) + ", speed " + lightValue(currentFlicker.getSpeed()) + ")");
        ToggleGroup flickerGroup = new ToggleGroup();
        for (Tuning.Choice<double[]> preset : Tuning.lightMenuFlicker()) {
            String name = preset.name();
            double strength = preset.value()[0];
            double speed = preset.value()[1];
            boolean off = strength <= 0;
            DmProject.Flicker current = light.getFlicker();
            boolean selected = off
                    ? current == null || !current.isEnabled()
                    : current != null && current.isEnabled() && same(current.getStrength(), strength) && same(current.getSpeed(), speed);
            RadioMenuItem item = new RadioMenuItem(name);
            item.setToggleGroup(flickerGroup);
            item.setSelected(selected);
            item.setOnAction(e -> updateLight(id, "Change light flicker", l -> {
                DmProject.Flicker flicker = l.getFlicker() == null ? DmProject.Flicker.builder().build() : l.getFlicker();
                flicker.setEnabled(!off);
                if (!off) {
                    flicker.setStrength(strength);
                    flicker.setSpeed(speed);
                }
                l.setFlicker(flicker);
            }));
            flickerMenu.getItems().add(item);
        }

        Menu colorMenu = new Menu("Color (" + light.getColor() + ")");
        ToggleGroup colorGroup = new ToggleGroup();
        for (Tuning.Choice<String> option : Tuning.lightMenuColors()) {
            String color = option.value();
            RadioMenuItem item = new RadioMenuItem(option.name());
            item.setToggleGroup(colorGroup);
            item.setSelected(color.equalsIgnoreCase(light.getColor()));
            javafx.scene.shape.Rectangle swatch = new javafx.scene.shape.Rectangle(12, 12, Color.web(color));
            item.setGraphic(swatch);
            item.setOnAction(e -> updateLight(id, "Change light color", l -> l.setColor(color)));
            colorMenu.getItems().add(item);
        }

        Menu brightnessMenu = new Menu("Brightness (" + lightValue(light.getIntensity() * 100) + "%)");
        ToggleGroup brightnessGroup = new ToggleGroup();
        for (Tuning.Choice<Double> option : Tuning.lightMenuBrightness()) {
            double value = option.value();
            RadioMenuItem item = new RadioMenuItem(option.name());
            item.setToggleGroup(brightnessGroup);
            item.setSelected(Math.abs(light.getIntensity() - value) < 0.05);
            item.setOnAction(e -> updateLight(id, "Change light brightness", l -> l.setIntensity(value)));
            brightnessMenu.getItems().add(item);
        }

        CheckMenuItem shadows = new CheckMenuItem("Blocked by walls");
        shadows.setSelected(light.isCastsShadows());
        shadows.setOnAction(e -> updateLight(id, "Toggle light wall blocking", l -> l.setCastsShadows(shadows.isSelected())));

        java.util.List<MenuItem> items = new java.util.ArrayList<>(java.util.List.of(power, new SeparatorMenuItem(), revealMenu, rangeMenu, brightnessMenu, flickerMenu, colorMenu, shadows));
        if (withRemove) {
            MenuItem remove = new MenuItem("Remove light");
            remove.setOnAction(e -> removeLight(id));
            items.add(new SeparatorMenuItem());
            items.add(remove);
        }
        return items;
    }

    private static String lightValue(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }

    private void showOverlayContextMenu(DmProject.OverlayShape shape, double screenX, double screenY) {
        String id = shape.getId();
        ContextMenu menu = new ContextMenu();
        CheckMenuItem visible = new CheckMenuItem("Visible to players");
        visible.setSelected(shape.isPlayerVisible());
        visible.setOnAction(e -> {
            boolean value = visible.isSelected();
            executeOverlayChange(value ? "Show effect to players" : "Hide effect from players", id, s -> s.setPlayerVisible(value));
            DmProject.OverlayShape current = findOverlay(id);
            if (current != null) {
                syncOverlayControls(current);
            }
        });
        menu.getItems().add(visible);
        hideLightMenu();
        activeLightMenu = menu;
        menu.setOnHidden(e -> {
            if (activeLightMenu == menu) {
                activeLightMenu = null;
            }
        });
        menu.show(dmCanvas, screenX, screenY);
    }

    private void hideLightMenu() {
        if (activeLightMenu != null) {
            activeLightMenu.hide();
            activeLightMenu = null;
        }
    }

    private void updateLight(String id, String label, Consumer<DmProject.LightSource> mutator) {
        DmProject.LightSource light = findAnyLightById(id);
        if (light == null) {
            return;
        }
        DmProject.LightSource before = cloneLight(light);
        DmProject.LightSource after = cloneLight(light);
        mutator.accept(after);
        if (equipmentLightToken(id) != null) {
            try {
                setCharacterLight(id, dmmt.online.Campaign.ActorLightSettings.from(after,
                        state.getProject().getMap().getGrid().getPixelsPerCell()), label);
            } catch (IOException | IllegalArgumentException ex) {
                Dialogs.error(primaryStage, "Could not change character light", ex.getMessage());
            }
            return;
        }
        editorHistory.executeWithFog(label, () -> applyLightState(after), () -> applyLightState(before));
        status(label + ".");
    }

    private DmProject.TokenInstance equipmentLightToken(String lightId) {
        return state.getProject() == null ? null : state.getProject().getTokens().stream()
                .filter(token -> token.getActorId() != null && token.getCampaignId() != null
                        && token.getEquipmentLight() != null && lightId.equals(token.getEquipmentLight().getId()))
                .findFirst().orElse(null);
    }

    private void setCharacterLight(String lightId, dmmt.online.Campaign.ActorLightSettings settings, String label) throws IOException {
        var token = equipmentLightToken(lightId);
        if (token == null) throw new IllegalArgumentException("This token no longer has an equipped character light.");
        if (remoteWorkspaceReplica != null) {
            if (!remoteEditsReady() || remoteWorkspaceGestureInProgress() || remoteOperationLink == null)
                throw new IOException("Wait for host confirmation and finish the current edit before changing character lights.");
            var mapper = dmmt.service.JsonMappers.create();
            var payload = mapper.createObjectNode().put("context", remoteWorkspaceReplica.accepted().contextId().toString())
                    .put("lightId", lightId);
            payload.set("before", mapper.valueToTree(dmmt.online.Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                    state.getProject().getMap().getGrid().getPixelsPerCell())));
            payload.set("after", mapper.valueToTree(settings));
            remoteOperationLink.command("actorLights", "update", payload).whenComplete((reply, failure) -> Platform.runLater(() -> {
                if (failure != null) reportRemoteError(new IOException("Could not change character light.", failure));
                else status(label + ".");
            }));
            return;
        }
        if (onlineController == null) throw new IllegalArgumentException("Open Online Play before editing character lights.");
        String campaignId = token.getCampaignId(), actorId = token.getActorId();
        var previous = onlineController.actorLightSettings(campaignId, actorId);
        List<DmProject> players = new ArrayList<>();
        List<FogMask.Snapshot> playerBefore = new ArrayList<>();
        for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
            DmProject parked = entry.map.project();
            if (parked == state.getProject() || parked.getFog().getMask() == null) continue;
            players.add(parked);
            playerBefore.add(parked.getFog().getMask().snapshot());
        }
        List<FogMask.Snapshot> playerAfter = new ArrayList<>();
        try {
            editorHistory.executeWithFog(label, () -> {
                applyCharacterLight(campaignId, actorId, settings);
                if (playerAfter.isEmpty()) {
                    for (DmProject parked : players) playerAfter.add(parked.getFog().getMask().snapshot());
                } else {
                    for (int i = 0; i < players.size(); i++) restoreCharacterLightPlayerFog(players.get(i), playerAfter.get(i));
                }
            }, () -> {
                applyCharacterLight(campaignId, actorId, previous);
                for (int i = 0; i < players.size(); i++) restoreCharacterLightPlayerFog(players.get(i), playerBefore.get(i));
            });
        } catch (java.io.UncheckedIOException ex) {
            throw ex.getCause();
        }
        status(label + ". Applies to every token for this character.");
    }

    private void restoreCharacterLightPlayerFog(DmProject players, FogMask.Snapshot snapshot) {
        players.getFog().getMask().restore(snapshot);
        ParkedOnlineMap parked = parkedOnlineMap(players);
        if (parked != null) parked.lighting.markPersistentRevealsApplied(players);
    }

    private void applyCharacterLight(String campaignId, String actorId, dmmt.online.Campaign.ActorLightSettings settings) {
        try {
            onlineController.setActorLightSettings(campaignId, actorId, settings);
        } catch (IOException | IllegalArgumentException ex) {
            throw new java.io.UncheckedIOException(ex instanceof IOException io ? io : new IOException(ex.getMessage(), ex));
        }
    }

    private void applyLightState(DmProject.LightSource state) {
        DmProject.LightSource light = findAnyLightById(state.getId());
        if (light == null) {
            return;
        }
        if (light.getRevealMode() != state.getRevealMode()) {
            lightingEngine.invalidatePersistentReveal(light.getId());
        }
        DmProject.LightSource copy = cloneLight(state);
        light.setX(copy.getX());
        light.setY(copy.getY());
        light.setRange(copy.getRange());
        light.setColor(copy.getColor());
        light.setIntensity(copy.getIntensity());
        light.setCastsShadows(copy.isCastsShadows());
        light.setEnabled(copy.isEnabled());
        light.setRevealMode(copy.getRevealMode());
        light.setFlicker(copy.getFlicker());
    }

    private java.util.List<String> selectedLightIds() {
        pruneGroup();
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (String key : state.getGroupKeys()) {
            if (key.startsWith("light:")) {
                ids.add(keyId(key));
            }
        }
        if (ids.isEmpty() && state.getSelectedLight() != null && findLightById(state.getSelectedLight().getId()) != null) {
            ids.add(state.getSelectedLight().getId());
        }
        return ids;
    }

    private Button lightRevealButton(Ikon icon, String name, DmProject.RevealMode mode, String effect) {
        Button button = Icons.button(icon, "Set the selected lights to \"" + name + "\": " + effect
                + " (select lights first by clicking one or dragging a box around them)", () -> setSelectedLightsReveal(mode));
        button.setDisable(true);
        lightRevealButtons.add(button);
        return button;
    }

    private Button lightPowerButton(Ikon icon, String text, boolean on) {
        Button button = Icons.button(icon, text + " (select lights first by clicking one or dragging a box around them)",
                () -> setSelectedLightsEnabled(on));
        button.setDisable(true);
        lightRevealButtons.add(button);
        return button;
    }

    private void setSelectedLightsEnabled(boolean on) {
        java.util.List<DmProject.LightSource> before = new java.util.ArrayList<>();
        java.util.List<DmProject.LightSource> after = new java.util.ArrayList<>();
        for (String id : selectedLightIds()) {
            DmProject.LightSource light = findLightById(id);
            if (light != null && light.isEnabled() != on) {
                before.add(cloneLight(light));
                DmProject.LightSource changed = cloneLight(light);
                changed.setEnabled(on);
                after.add(changed);
            }
        }
        if (after.isEmpty()) {
            return;
        }
        editorHistory.executeWithFog(on ? "Turn lights on" : "Turn lights off",
                () -> after.forEach(this::applyLightState),
                () -> before.forEach(this::applyLightState));
        status("Turned " + after.size() + (after.size() == 1 ? " light " : " lights ") + (on ? "on." : "off."));
    }

    private void setSelectedLightsReveal(DmProject.RevealMode mode) {
        java.util.List<DmProject.LightSource> before = new java.util.ArrayList<>();
        java.util.List<DmProject.LightSource> after = new java.util.ArrayList<>();
        for (String id : selectedLightIds()) {
            DmProject.LightSource light = findLightById(id);
            DmProject.RevealMode current = light == null || light.getRevealMode() == null
                    ? DmProject.RevealMode.WHILE_LIT : light.getRevealMode();
            if (light != null && current != mode) {
                before.add(cloneLight(light));
                DmProject.LightSource changed = cloneLight(light);
                changed.setRevealMode(mode);
                after.add(changed);
            }
        }
        if (after.isEmpty()) {
            return;
        }
        editorHistory.executeWithFog("Change light reveal mode",
                () -> after.forEach(this::applyLightState),
                () -> before.forEach(this::applyLightState));
        status("Changed the fog reveal of " + after.size() + (after.size() == 1 ? " light." : " lights."));
    }

    private void removeSelectedLights() {
        java.util.List<String> ids = selectedLightIds();
        if (ids.isEmpty()) {
            return;
        }
        if (ids.size() == 1) {
            removeLight(ids.get(0));
            return;
        }
        java.util.List<DmProject.LightSource> backups = new java.util.ArrayList<>();
        for (String id : ids) {
            backups.add(cloneLight(findLightById(id)));
        }
        editorHistory.execute(
                "Remove lights",
                () -> {
                    state.getProject().getLighting().getLights().removeIf(l -> ids.contains(l.getId()));
                    state.getGroupKeys().removeIf(key -> key.startsWith("light:"));
                    state.setSelectedLight(null);
                },
                () -> {
                    for (DmProject.LightSource backup : backups) {
                        if (findLightById(backup.getId()) == null) {
                            state.getProject().getLighting().getLights().add(cloneLight(backup));
                        }
                    }
                }
        );
        status("Removed " + ids.size() + " lights.");
    }

    private void removeLight(String id) {
        DmProject.LightSource light = findLightById(id);
        if (light == null) {
            return;
        }
        DmProject.LightSource backup = cloneLight(light);
        editorHistory.execute(
                "Remove light",
                () -> {
                    state.getProject().getLighting().getLights().removeIf(l -> l.getId().equals(id));
                    if (state.getSelectedLight() != null && id.equals(state.getSelectedLight().getId())) {
                        state.setSelectedLight(null);
                    }
                },
                () -> {
                    if (findLightById(id) == null) {
                        state.getProject().getLighting().getLights().add(cloneLight(backup));
                    }
                }
        );
        status("Removed light.");
    }

    private boolean contains(DmProject.ImageLayer layer, double x, double y) {
        return x >= layer.getX() && x <= layer.getX() + layer.getWidth()
                && y >= layer.getY() && y <= layer.getY() + layer.getHeight();
    }

    private double pointToSegmentDistance(double px, double py, double x1, double y1, double x2, double y2) {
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

    private double distance(double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        return Math.sqrt(dx * dx + dy * dy);
    }

    private boolean isImageFile(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".webp");
    }

    /** Map library folder: setting library.folder, default 'dmmap-projects' beside the audio library. */
    private Path resolveProjectsRoot() {
        return AppSettings.resolveConfiguredFolder(AppSettings.resolveFile(), Tuning.LIBRARY_FOLDER.get(),
                "dmmap-projects");
    }

    private void applyInitialImportDirectory(FileChooser chooser) {
        lastImportDirectory().ifPresent(chooser::setInitialDirectory);
    }

    private void applyInitialImportDirectory(DirectoryChooser chooser) {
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

    private void rememberImportDirectory(Path directory) {
        if (directory == null) {
            return;
        }
        preferences.put(PREF_LAST_IMPORT_DIRECTORY, directory.toAbsolutePath().normalize().toString());
    }

    private void refreshPlayerScreenSelector() {
        if (playerScreenSelector == null) {
            return;
        }
        if (remoteWorkspaceReplica != null) {
            var output = remotePlayerOutput();
            boolean wasSyncing = syncingControls;
            syncingControls = true;
            try {
                playerScreenSelector.getItems().setAll(output == null ? List.of("Loading host monitors...")
                        : output.monitors().stream().map(m -> "Host " + m.label()).toList());
                playerScreenSelector.setDisable(output == null);
                if (output != null) playerScreenSelector.getSelectionModel().select(output.screenIndex());
            } finally {
                syncingControls = wasSyncing;
            }
            return;
        }
        playerScreenSelector.setDisable(false);
        List<Screen> screens = Screen.getScreens();
        playerScreenSelector.getItems().clear();
        for (int i = 0; i < screens.size(); i++) {
            Rectangle2D bounds = screens.get(i).getVisualBounds();
            String label = "Screen " + (i + 1) + " (" + (int) bounds.getWidth() + "x" + (int) bounds.getHeight()
                    + " at " + (int) bounds.getMinX() + "," + (int) bounds.getMinY() + ")";
            playerScreenSelector.getItems().add(label);
        }

        int preferredIndex = preferences.getInt(PREF_PLAYER_SCREEN_INDEX, 0);
        int safeIndex = Math.max(0, Math.min(preferredIndex, Math.max(0, screens.size() - 1)));
        if (!playerScreenSelector.getItems().isEmpty()) {
            playerScreenSelector.getSelectionModel().select(safeIndex);
        }
    }

    private void rememberSelectedPlayerScreenIndex() {
        if (playerScreenSelector == null || syncingControls) {
            return;
        }
        int selected = playerScreenSelector.getSelectionModel().getSelectedIndex();
        if (selected >= 0) {
            if (remoteWorkspaceReplica != null) controlRemotePlayer(RemotePlayerSession.Action.SCREEN, false, selected);
            else {
                if (remotePlayerHost != null && preferences.getInt(PREF_PLAYER_SCREEN_INDEX, 0) != selected) {
                    remotePlayerHost.outputChanged();
                }
                preferences.putInt(PREF_PLAYER_SCREEN_INDEX, selected);
            }
        }
    }

    private Screen resolveSelectedPlayerScreen() {
        List<Screen> screens = Screen.getScreens();
        if (screens.isEmpty()) {
            return Screen.getPrimary();
        }
        int preferred = preferences.getInt(PREF_PLAYER_SCREEN_INDEX, 0);
        if (playerScreenSelector != null) {
            int selected = playerScreenSelector.getSelectionModel().getSelectedIndex();
            if (selected >= 0) {
                preferred = selected;
            }
        }
        int safe = Math.max(0, Math.min(preferred, screens.size() - 1));
        return screens.get(safe);
    }

    private double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private void status(String text) {
        LOG.info("{}", text);
        showStatus(text);
    }

    private void statusFailure(String text, Throwable failure) {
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

    private void updatePlayerOutputStatus() {
        if (playerOutputLabel == null) {
            return;
        }
        String text;
        String tooltip;
        String stateClass;
        if (frozenPlayerProject != null || remoteWorkspaceReplica != null && state.getProject().getViews().isPlayerFrozen()) {
            text = !playerOutputVisible() ? "Player view: Frozen (window off)" : "Player view: Frozen";
            tooltip = !playerOutputVisible()
                    ? "The player window is closed. Its frozen snapshot is retained for when it is reopened."
                    : "Players see a frozen snapshot while you prepare changes in the DM view.";
            stateClass = "player-output-frozen";
        } else if (!playerOutputVisible()) {
            text = "Player view: Off";
            tooltip = "The player window is closed; no player output is currently visible.";
            stateClass = "player-output-off";
        } else {
            text = "Player view: Live";
            tooltip = "The player window is open and follows the current DM player view.";
            stateClass = "player-output-live";
        }
        playerOutputLabel.setText(text);
        playerOutputLabel.setAccessibleText(text);
        playerOutputLabel.setTooltip(Icons.tooltip(tooltip));
        playerOutputLabel.getStyleClass().removeAll(
                "player-output-off", "player-output-frozen", "player-output-live");
        playerOutputLabel.getStyleClass().add(stateClass);
    }

    /**
     * Freezing snapshots the whole project (map, fog, lights, effects, camera) for the player view,
     * so the DM can edit or switch maps without the players seeing any of it until unfreezing.
     */
    private void setPlayerFrozen(boolean frozen) {
        if (remoteWorkspaceReplica != null) {
            state.getProject().getViews().setPlayerFrozen(frozen);
            requestReplicaCommit("Change player freeze");
            return;
        }
        if (!frozen) {
            if (frozenPlayerProject != null && PlayerViewTransition.contentChanged(
                    frozenPlayerProject, frozenPlayerProjectFile, frozenPlayerCamera,
                    state.getProject(), state.getProjectFile(), state.getProject().getViews().getPlayerCamera())) {
                capturePlayerTransition();
            }
            LOG.info("Unfreezing player view.");
            frozenPlayerProject = null;
            frozenPlayerProjectFile = null;
            frozenPlayerCamera = null;
            playerRenderer.setWeatherFrozen(false);
            playerLightingEngine.reset();
            state.getProject().getViews().setPlayerFrozen(false);
            requestRemoteWorkspaceCommit();
            updatePlayerOutputStatus();
            return;
        }
        LOG.info("Freezing player view.");
        try {
            frozenPlayerProject = projectService.copy(state.getProject());
            frozenPlayerProjectFile = state.getProjectFile();
            frozenPlayerCamera = copyCamera(state.getProject().getViews().getPlayerCamera());
            playerRenderer.setWeatherFrozen(true);
            playerLightingEngine.reset();
            state.getProject().getViews().setPlayerFrozen(true);
            requestRemoteWorkspaceCommit();
            updatePlayerOutputStatus();
        } catch (IOException ex) {
            frozenPlayerProject = null;
            state.getProject().getViews().setPlayerFrozen(false);
            requestRemoteWorkspaceCommit();
            updatePlayerOutputStatus();
            statusFailure("Could not freeze player view: " + ex.getMessage(), ex);
            syncControlsFromProject();
        }
    }

    /** Light placed by a light tool; the values come from the {@code lightPreset.<id>.*} settings. */
    private record LightPreset(String id) {
        static final LightPreset TORCH = new LightPreset("torch");
        static final LightPreset CANDLE = new LightPreset("candle");
        static final LightPreset CAMPFIRE = new LightPreset("campfire");
        static final LightPreset MAGIC = new LightPreset("magic");

        private Tuning.LightPresetSettings settings() {
            return Tuning.lightPreset(id);
        }

        double rangeTiles() {
            return settings().rangeTiles().get();
        }

        String color() {
            return settings().color().get();
        }

        boolean flicker() {
            return settings().flicker().get() > 0;
        }

        double flickerStrength() {
            return flicker() ? settings().flicker().get() : Tuning.LIGHT_DEFAULT_FLICKER.get();
        }

        double flickerSpeed() {
            double speed = settings().flickerSpeed().get();
            return flicker() && speed > 0 ? speed : Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get();
        }

        static LightPreset forTool(EditorTool tool) {
            return switch (tool) {
                case LIGHT_CANDLE -> CANDLE;
                case LIGHT_CAMPFIRE -> CAMPFIRE;
                case LIGHT_MAGIC -> MAGIC;
                default -> TORCH;
            };
        }
    }

    private DmProject.LightSource presetLight(String id, double x, double y, LightPreset preset) {
        return DmProject.LightSource.builder()
                .id(id)
                .x(x)
                .y(y)
                .range(state.getProject().getMap().getGrid().getPixelsPerCell() * preset.rangeTiles())
                .color(preset.color())
                .flicker(DmProject.Flicker.builder().enabled(preset.flicker())
                        .strength(preset.flickerStrength()).speed(preset.flickerSpeed()).build())
                .build();
    }

    private void addLightAt(double x, double y, LightPreset preset) {
        DmProject.LightSource light = presetLight("light-" + UUID.randomUUID(), x, y, preset);
        editorHistory.executeWithFog(
                "Add light",
                () -> {
                    if (findLightById(light.getId()) == null) {
                        state.getProject().getLighting().getLights().add(cloneLight(light));
                    }
                    state.setSelectedLight(findLightById(light.getId()));
                    state.setSelectedLayer(null);
                },
                () -> state.getProject().getLighting().getLights().removeIf(l -> l.getId().equals(light.getId()))
        );
    }

    java.util.concurrent.CompletableFuture<RemoteHostingController.Details> startRemoteHosting(
            RemoteHostingController.Configuration configuration) {
        if (stopping || retainedLocalWorkspace != null
                || remoteConnectionController != null && remoteConnectionController.active()) {
            throw new IllegalStateException("Return to the standalone workspace before hosting.");
        }
        remoteSessionStorage = configuration.storage();
        if (remoteHostingController == null) {
            remoteHostingController = new RemoteHostingController(preferences, new RemoteHostingController.Workspace() {
                @Override
                public dmmt.remote.RemoteWorkspaceEndpoint open(RemoteAssetStore store, Path cache,
                                                                java.util.concurrent.Executor worker) {
                    return beginRemoteWorkspace(store, cache, worker);
                }
                @Override public void close() { endRemoteWorkspace(); }
            }, Platform::runLater, remoteSessionWorker());
        }
        LOG.info("Remote host: starting hosting session");
        return remoteHostingController.start(configuration);
    }

    void connectRemoteSession(RemoteConnectionController.Configuration configuration, String pairingCode) {
        java.util.Objects.requireNonNull(configuration, "configuration");
        if (pairingCode == null) new dmmt.remote.RemoteProtocol.ControlRequest(configuration.clientName());
        else new dmmt.remote.RemoteProtocol.Pair(pairingCode, configuration.clientName());
        remoteSessionStorage = configuration.storage();
        LOG.info("Remote connect requested as '{}' ({})", configuration.clientName(),
                pairingCode == null ? "control request" : "pairing code");
        if (stopping || remoteWorkspaceReplica != null || remoteWorkspaceHost != null
                || remoteHostingController != null && remoteHostingController.active()
                || remoteConnectionController != null && remoteConnectionController.active()
                || state.isIoBusy() || imageAddTask != null || !pendingImageAdds.isEmpty()) {
            throw new IllegalStateException("Finish or stop the current workspace operation before connecting.");
        }
        finishNudge();
        finishPlayerViewportDrag();
        commitTextEdit();
        if (remoteWorkspaceGestureInProgress()) {
            throw new IllegalStateException("Finish the local gesture before connecting.");
        }
        Runnable connect = () -> {
            if (stopping || retainedLocalWorkspace != null || remoteWorkspaceHost != null
                    || remoteHostingController != null && remoteHostingController.active()
                    || remoteConnectionController != null && remoteConnectionController.active()
                    || state.isIoBusy() || imageAddTask != null || !pendingImageAdds.isEmpty()
                    || remoteWorkspaceGestureInProgress()) {
                status("The local workspace is busy or its session role changed; remote connection was not started.");
                return;
            }
            DmProject expectedLocal = state.getProject();
            long expectedVersion = editorHistory.version();
            String expectedFingerprint = fingerprintOrNull(state.getProject());
            if (expectedFingerprint == null) {
                status("Could not capture the local workspace before connecting; no connection was started.");
                return;
            }
            if (remoteConnectionController == null) {
                remoteConnectionController = createRemoteConnectionController();
            }
            remoteTransitionProject = expectedLocal;
            remoteTransitionVersion = expectedVersion;
            remoteTransitionFingerprint = expectedFingerprint;
            remoteConnectionController.connect(configuration, pairingCode).whenComplete((unused, failure) ->
                    Platform.runLater(() -> {
                        remoteTransitionProject = null;
                        remoteTransitionFingerprint = null;
                        if (failure != null && !stopping) {
                            status(remoteConnectionController.status().message());
                        }
                    }));
        };
        if (state.getProjectFile() == null && hasContent(state.getProject()) || hasUnsavedChanges()) {
            switch (Dialogs.askSaveChanges(primaryStage, "Save the local workspace before connecting?",
                    "Remote control uses the host's workspace. Your local workspace is retained for Disconnect. "
                            + "Save its current changes before connecting?")) {
                case SAVE -> {
                    if (state.getProjectFile() == null) saveNewMap(connect);
                    else saveCurrentThen(connect);
                }
                case DISCARD -> connect.run();
                case CANCEL -> { }
            }
        } else {
            connect.run();
        }
    }

    private RemoteConnectionController createRemoteConnectionController() {
        return new RemoteConnectionController(new RemoteConnectionController.Workspace() {
                    @Override
                    public RemoteWorkspaceReplica open(RemoteWorkspaceReplica.Connection workspace,
                                                       RemoteSettingsLink.Connection settings, RemoteAssetStore store,
                                                       Path cache, java.util.concurrent.Executor worker) {
                        if (state.getProject() != remoteTransitionProject || editorHistory.version() != remoteTransitionVersion
                                || !java.util.Objects.equals(remoteTransitionFingerprint, fingerprintOrNull(state.getProject()))) {
                            throw new RemoteConnectionController.LocalWorkspaceChangedException();
                        }
                        return beginRemoteReplica(workspace, settings, store, cache, worker);
                    }
                    @Override public void close() { endRemoteReplica(); }
                }, Platform::runLater, remoteSessionWorker());
    }

    private java.util.concurrent.ExecutorService remoteSessionWorker() {
        if (remoteSessionWorker == null) {
            var worker = new java.util.concurrent.ThreadPoolExecutor(2, 2, 1,
                    java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(),
                    Thread.ofPlatform().daemon().name("dmmt-remote-prepare-", 0).factory());
            worker.allowCoreThreadTimeOut(true);
            remoteSessionWorker = worker;
        }
        return remoteSessionWorker;
    }

    private RemoteSessionStorage defaultRemoteSessionStorage() {
        if (remoteSessionStorage == null) {
            long gibibyte = 1024L * 1024 * 1024;
            remoteSessionStorage = new RemoteSessionStorage(
                    preferences.getFile().toAbsolutePath().getParent().resolve("remote-session"),
                    gibibyte, 16 * gibibyte, 2 * gibibyte);
        }
        return remoteSessionStorage;
    }

    private java.util.concurrent.CompletableFuture<Void> disconnectRemoteSession() {
        if (remoteConnectionController != null && remoteConnectionController.active()) LOG.info("Remote: disconnecting from the host");
        return remoteConnectionController != null && remoteConnectionController.active()
                ? remoteConnectionController.disconnect()
                : closeInternalReplica();
    }

    private java.util.concurrent.CompletableFuture<Void> closeInternalReplica() {
        endRemoteReplica();
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    private java.util.concurrent.CompletableFuture<Void> stopRemoteSessions() {
        if (remoteHostingController != null && remoteHostingController.active()) LOG.info("Remote host: stopping hosting session");
        var host = remoteHostingController == null ? java.util.concurrent.CompletableFuture.<Void>completedFuture(null)
                : remoteHostingController.stop();
        var client = disconnectRemoteSession();
        return java.util.concurrent.CompletableFuture.allOf(host, client);
    }

    private void remoteSessionLifecycleBoundary() {
        if (remoteWorkspaceHost != null && preferences.consumeAppliedChange()) refreshRemoteSettings();
        if (remoteHandoutHost != null && handoutWindow != null && handoutWindow.isShowing()) handoutWindow.refreshRecents();
        if (remoteConnectionController != null && remoteConnectionController.active()) {
            remoteConnectionController.tick();
            var failure = remoteConnectionController.workspaceFailure();
            if (failure != null) remoteErrorDialogs().report(failure);
        } else if (remoteHostingController != null && remoteHostingController.active()) {
            var host = remoteHostingController.status();
            var pending = host.access() == null ? null : host.access().pending();
            if (pending != null && !pending.id().equals(displayedRemoteApproval) && primaryStage != null) {
                displayedRemoteApproval = pending.id();
                showRemoteApprovalDialog(pending, host.access().client());
            } else if (pending == null && remoteApprovalDialog != null) {
                remoteApprovalDialog.dismiss();
                remoteApprovalDialog = null;
            }
        }
        boolean active = remoteSessionActive();
        if (active != sessionWasActive) {
            sessionWasActive = active;
            applySectionVisibility();
            if (active) revealRemoteSessionTab();
        }
    }

    private boolean remoteSessionActive() {
        return remoteWorkspaceReplica != null || remoteWorkspaceHost != null
                || remoteHostingController != null && remoteHostingController.active()
                || remoteConnectionController != null && remoteConnectionController.active();
    }

    private dmmt.ui.RemoteApprovalDialog remoteApprovalDialog;

    /** Shows a modal prompt for an incoming request; the Session tab buttons stay usable as an alternative. */
    private void showRemoteApprovalDialog(dmmt.remote.RemoteSessionAccess.ApprovalRequest request,
                                          dmmt.remote.RemoteSessionAccess.Client current) {
        Platform.runLater(() -> {
            if (remoteHostingController == null || !remoteHostingController.active()) return;
            var access = remoteHostingController.status().access();
            if (access == null || access.pending() == null || !access.pending().id().equals(request.id())) return;
            if (remoteApprovalDialog != null) remoteApprovalDialog.dismiss();
            if (primaryStage.isIconified()) primaryStage.setIconified(false);
            primaryStage.toFront();
            var client = request.client();
            var dialog = new dmmt.ui.RemoteApprovalDialog(primaryStage, client.name(), client.address(),
                    current == null ? null : current.name(), decision -> {
                remoteApprovalDialog = null;
                LOG.info("Remote access request from '{}' ({}): {}", client.name(), client.address(), decision);
                if (remoteHostingController == null || !remoteHostingController.active()) return;
                try {
                    switch (decision) {
                        case ALLOW_ONCE -> remoteHostingController.approve(request.id());
                        case ALWAYS_ALLOW -> remoteHostingController.approveAlways(request.id());
                        case BLOCK -> remoteHostingController.block(request.id());
                        case DENY -> remoteHostingController.reject(request.id());
                    }
                } catch (IllegalStateException | dmmt.remote.RemoteSessionAccess.AccessException expired) {
                    // The request expired or was cancelled while the prompt was open.
                }
            });
            remoteApprovalDialog = dialog;
            dialog.show();
        });
    }

    private void createOnlinePlay() {
        Path campaigns = AppSettings.resolveConfiguredFolder(preferences.getFile(), Tuning.ONLINE_CAMPAIGNS_DIR.get(),
                "dmmap-campaigns");
        onlineController = new dmmt.online.OnlineSessionController(campaigns, new dmmt.online.OnlineSessionController.App() {
            @Override public DmProject project() { return state.getProject(); }
            @Override public Path projectFile() { return state.getProjectFile(); }
            @Override public String mapId() {
                return state.getMultiLevelManifest() != null ? state.getMultiLevelManifest().getId() : state.getProject().getId();
            }
            @Override public String levelId() {
                return state.getMultiLevelManifest() != null && state.getCurrentLevelId() != null ? state.getCurrentLevelId() : state.getProject().getId();
            }
            @Override public boolean showGrid() { return showPlayerGrid; }
            @Override public String mapName() {
                return state.getProjectFile() == null ? "" : MapBrowser.displayName(state.getMultiLevelFile() != null ? state.getMultiLevelFile() : state.getProjectFile());
            }
            @Override public dmmt.online.OnlineSessionController.PlayerMap playerMap() {
                OnlinePlayerMap live = currentOnlineMap();
                ParkedOnlineMap parked = onlinePlayerMaps.get(onlineMapKeyOf(null, live.key()));
                return toControllerMap(parked == null ? live : parked.map);
            }
            @Override public List<dmmt.online.OnlineSessionController.PlayerMap> playerMaps() {
                OnlinePlayerMap live = currentOnlineMap();
                List<dmmt.online.OnlineSessionController.PlayerMap> maps = new ArrayList<>();
                if (onlineMapOccupied(live.key(), live.key())) maps.add(toControllerMap(live));
                for (ParkedOnlineMap entry : onlinePlayerMaps.values()) {
                    if (!entry.map.key().equals(live.key())) maps.add(toControllerMap(entry.map));
                }
                if (maps.isEmpty()) maps.add(playerMap());
                return maps;
            }
            @Override public Map<String, String> playerMapAssignments() {
                String live = liveOnlineMapKey();
                Map<String, String> assignments = new LinkedHashMap<>();
                onlinePlayerLocations.forEach((playerId, key) -> {
                    if (validOnlineMapKey(key, live) != null) assignments.put(playerId, key);
                });
                return assignments;
            }
            @Override public void applyMove(String tokenId, double x, double y) {
                DungeonMasterMapToolApplication.this.applyPlayerMove(tokenId, x, y);
                renderDm();
                renderPlayer();
            }
            @Override public void applyRotation(String tokenId, double rotationDeg) {
                changeToken(tokenId, "Rotate player token", token -> token.setRotationDeg(rotationDeg));
                renderDm();
                renderPlayer();
            }
            @Override public void togglePortal(DmProject.Interactable portal) {
                toggleInteractable(portal);
            }
            @Override public void applyOverlay(String id, DmProject.OverlayShape shape) {
                DmProject.OverlayShape before = cloneOverlayOrNull(findOverlay(id));
                applyOverlayState(id, shape);
                recordOverlayChange("Player drawing", id, before, shape);
                renderDm();
                renderPlayer();
            }
            private ParkedOnlineMap requireParked(DmProject target) {
                ParkedOnlineMap entry = parkedOnlineMap(target);
                if (entry == null) throw new IllegalStateException("Players are no longer on that map.");
                return entry;
            }
            @Override public void applyPlayerMove(DmProject target, String tokenId, double x, double y) {
                if (target == state.getProject()) {
                    applyMove(tokenId, x, y);
                } else {
                    var token = requireParked(target).map.project().getTokens().stream()
                            .filter(t -> tokenId.equals(t.getId())).findFirst().orElseThrow();
                    token.setX(x);
                    token.setY(y);
                    playerStateChanged(target);
                }
            }
            @Override public void applyPlayerRotation(DmProject target, String tokenId, double rotationDeg) {
                if (target == state.getProject()) {
                    applyRotation(tokenId, rotationDeg);
                } else {
                    var token = requireParked(target).map.project().getTokens().stream()
                            .filter(t -> tokenId.equals(t.getId())).findFirst().orElseThrow();
                    token.setRotationDeg(rotationDeg);
                    playerStateChanged(target);
                }
            }
            @Override public void togglePlayerPortal(DmProject target, DmProject.Interactable portal) {
                if (target == state.getProject()) {
                    togglePortal(portal);
                } else {
                    requireParked(target);
                    portal.setState("open".equalsIgnoreCase(portal.getState()) ? "closed" : "open");
                    playerStateChanged(target);
                }
            }
            @Override public void applyPlayerOverlay(DmProject target, String id, DmProject.OverlayShape shape) {
                if (target == state.getProject()) {
                    applyOverlay(id, shape);
                } else {
                    var overlays = requireParked(target).map.project().getOverlays();
                    int index = -1;
                    for (int i = 0; i < overlays.size(); i++) {
                        if (id.equals(overlays.get(i).getId())) { index = i; break; }
                    }
                    if (shape == null) {
                        if (index >= 0) overlays.remove(index);
                    } else if (index >= 0) {
                        overlays.set(index, cloneOverlay(shape));
                    } else {
                        overlays.add(cloneOverlay(shape));
                    }
                    playerStateChanged(target);
                }
            }
            @Override public void playerStateChanged(DmProject changed) {
                ParkedOnlineMap entry = parkedOnlineMap(changed);
                if (entry != null) {
                    entry.dirty = true;
                    entry.lighting.update(entry.map.project());
                }
            }
            @Override public void beforeStop() throws IOException {
                if (state.isIoBusy()) throw new IOException("Wait for the current file operation.");
                try {
                    saveOnlinePlayerMap();
                } catch (IOException | RuntimeException ex) {
                    reportOnlineMapFailure("Could not stop Online Play", ex);
                    throw ex;
                }
                clearOnlinePlayerMaps();
            }
            @Override public void measurementsChanged() {
                if (dmBaseCanvas != null) renderDm();
            }
            @Override public void status(String text) { DungeonMasterMapToolApplication.this.status(text); }
            @Override public void actorResourcesChanged() { refreshActorTokenResources(); }
            @Override public dmmt.audio.AudioEngine audioEngine() {
                return audioControls == null || audioControls.engine().isRemote() ? null : audioControls.engine();
            }
            @Override public dmmt.audio.AudioLibraryService audioLibrary() {
                return audioControls == null || audioControls.engine().isRemote() ? null : audioControls.library();
            }
            @Override public void changed() {
                if (onlinePanel != null) onlinePanel.refresh();
                updateOnlinePausedBanner();
                updateFearOverlay();
                applySectionVisibility();
                updateOnlineMapControls();
                if (mapBrowser != null) mapBrowser.updateCurrentMap();
            }
            @Override public void actorLightSettingsChanged(String campaignId, String actorId,
                                                           dmmt.online.Campaign.ActorLightSettings settings) {
                if (onlinePanel != null) onlinePanel.actorLightSettingsChanged(campaignId, actorId, settings);
            }
            @Override public void equipmentLightRevealChanged(DmProject changedProject, String lightId) {
                if (changedProject == state.getProject()) lightingEngine.invalidatePersistentReveal(lightId);
                ParkedOnlineMap parked = parkedOnlineMap(changedProject);
                if (parked != null) parked.lighting.invalidatePersistentReveal(lightId);
            }
        });
        // Task CE3: with the setting empty, the working catalog folder beside the settings file is brought up to the shipped
        // catalogs once per run (entries the DM saved or edited are kept and reported, never replaced).
        onlineController.setCompendiumDirectory(() -> dmmt.online.ShippedCatalogs.compendiumFolder(preferences.getFile(),
                Tuning.ONLINE_DAGGERHEART_DIR.get()));
        try {
            onlineController.refreshEquipmentLights(state.getProject());
        } catch (IOException | IllegalArgumentException ex) {
            statusFailure("Could not refresh character lights: " + ex.getMessage(), ex);
        }
        onlinePanel = new dmmt.ui.OnlinePlayPanel(onlineController, new dmmt.ui.OnlinePlayPanel.Actions() {
            @Override public void rosterChanged(List<dmmt.online.OnlineSessionServer.RosterEntry> entries) {
                if (connectedPlayersOverlay != null) {
                    connectedPlayersOverlay.update(onlineController.running() ? onlineController.campaign() : null,
                            entries, onlineController.paused());
                }
            }
            @Override public void placeActor(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor) {
                placeCampaignActor(campaign, actor);
            }
            @Override public void locateOrPlaceActor(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor) {
                locateOrPlaceCampaignActor(campaign, actor);
            }
            @Override public void selectActorToken(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor) {
                if (state.getProject() == null || campaign == null || actor == null) return;
                state.getProject().getTokens().stream()
                        .filter(token -> actor.getId().equals(token.getActorId())
                                && campaign.getId().equals(token.getCampaignId()))
                        .findFirst().ifPresent(token -> {
                            clearSingleSelection();
                            state.setSelectedTokenId(token.getId());
                            renderDm();
                        });
            }
            @Override public void openSheet(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor) {
                openCharacterSheet(campaign, actor);
            }
            @Override public List<dmmt.ui.OnlinePlayPanel.MapAdversary> mapAdversaries() {
                if (state.getProject() == null) return List.of();
                return state.getProject().getTokens().stream().filter(DungeonMasterMapToolApplication.this::isAdversary)
                        .map(token -> {
                            DmProject.TokenDefinition definition =
                                    state.getProject().getTokenDefinitions().get(token.getDefinitionId());
                            dmmt.model.DaggerheartAdversary adversary = definition.getAdversary();
                            dmmt.model.DaggerheartAdversary.CombatState state = token.getAdversaryState();
                            return new dmmt.ui.OnlinePlayPanel.MapAdversary(token.getId(),
                                    java.util.Objects.requireNonNullElse(definition.getName(),
                                            java.util.Objects.requireNonNullElse(adversary.getName(),
                                                    token.getDefinitionId())),
                                    state == null ? 0 : state.getMarkedHp(), adversary.getMaxHp(),
                                    state != null && state.isDead());
                        }).toList();
            }
            @Override public void locateToken(String tokenId) {
                focusTokenOnMap(tokenId);
            }
            @Override public void mapAdversariesChanged() {
                updateOnlineSidebarVisibility();
            }
            @Override public int foreignActorTokens(dmmt.online.Campaign campaign) {
                return state.getProject() == null ? 0 : (int) state.getProject().getTokens().stream()
                        .filter(t -> isForeignActorToken(t, campaign)).count();
            }
            @Override public java.util.Set<String> actorsOnMap(dmmt.online.Campaign campaign) {
                if (state.getProject() == null || campaign == null) return java.util.Set.of();
                return state.getProject().getTokens().stream()
                        .filter(t -> t.getActorId() != null && campaign.getId().equals(t.getCampaignId()))
                        .map(DmProject.TokenInstance::getActorId)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
            }
            @Override public Map<String, dmmt.online.ActorTokenResources> actorResources(
                    dmmt.online.Campaign campaign) {
                return campaign != null && campaign.getId().equals(actorResourceCampaignId)
                        ? actorResourceCache : Map.of();
            }
            @Override public void removeForeignActorTokens(dmmt.online.Campaign campaign) {
                removeForeignActorTokensOf(campaign);
            }
            @Override public void campaignSelected(dmmt.online.Campaign campaign) {
                refreshActorTokenResources(campaign);
                updateOnlineSidebarVisibility();
                String id = campaign == null ? null : campaign.getId();
                if (java.util.Objects.equals(colorCampaignId, id)) return;
                colorCampaignId = id;
                overlayColor = campaign == null ? Tuning.EFFECT_DEFAULT_COLOR.get() : campaign.getDmColor();
                if (overlayColorPicker != null && state.getSelectedOverlayId() == null) {
                    overlayColorPicker.setValue(Color.web(overlayColor));
                }
                if (measureColorPicker != null) {
                    measureColorPicker.setValue(Color.web(campaign == null
                            ? dmmt.online.Campaign.DEFAULT_DM_COLOR : campaign.getDmColor()));
                }
            }
        });
        if (preferences.getBoolean(PREF_ONLINE_RESTORE_LAST_CAMPAIGN, true)) {
            onlinePanel.restoreCampaign(preferences.get(PREF_ONLINE_LAST_CAMPAIGN, ""));
        }
        onlinePanel.setCampaignMemory(id -> {
            preferences.put(PREF_ONLINE_LAST_CAMPAIGN, id);
            preferences.putBoolean(PREF_ONLINE_RESTORE_LAST_CAMPAIGN, true);
        });
        onlinePanel.setCampaignCloseHandler(() ->
                preferences.putBoolean(PREF_ONLINE_RESTORE_LAST_CAMPAIGN, false));
        onlineScroll = onlinePanel;
        // The chat page gets messages and card stock over its own socket (docs/dm-chat/protocol.md).
    }

    private static boolean isForeignActorToken(DmProject.TokenInstance token, dmmt.online.Campaign campaign) {
        return token.getActorId() != null && (campaign == null || !campaign.getId().equals(token.getCampaignId()));
    }

    private void placeCampaignActor(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor) {
        if (state.getProject() == null) return;
        var world = renderer.screenToWorld(dmCanvas.getWidth() / 2, dmCanvas.getHeight() / 2, dmCanvas.getWidth(),
                dmCanvas.getHeight(), state.getProject().getViews().getDmCamera());
        placeCampaignActor(campaign, actor, world.x(), world.y());
    }

    private void locateOrPlaceCampaignActor(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor) {
        if (state.getProject() == null || campaign == null || actor == null) return;
        DmProject.TokenInstance placed = state.getProject().getTokens().stream()
                .filter(token -> actor.getId().equals(token.getActorId())
                        && campaign.getId().equals(token.getCampaignId()))
                .filter(token -> token.getId().equals(state.getSelectedTokenId()))
                .findFirst()
                .orElseGet(() -> state.getProject().getTokens().stream()
                        .filter(token -> actor.getId().equals(token.getActorId())
                                && campaign.getId().equals(token.getCampaignId()))
                        .findFirst().orElse(null));
        if (placed == null) placeCampaignActor(campaign, actor);
        else focusTokenOnMap(placed.getId());
    }

    private void focusTokenOnMap(String tokenId) {
        DmProject.TokenInstance token = findToken(tokenId);
        if (token == null || state.getProject() == null) return;
        clearSingleSelection();
        state.setSelectedTokenId(token.getId());
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        camera.setX(token.getX());
        camera.setY(token.getY());
        dmCanvas.requestFocus();
        renderDm();
        status("Located " + tokenName(token) + ".");
    }

    private void placeCampaignActor(dmmt.online.Campaign campaign, dmmt.online.Campaign.Actor actor,
                                    double worldX, double worldY) {
        if (state.getProject() == null || campaign == null || actor == null) return;
        refreshActorTokenResources(campaign);
        String definitionId = "actor:" + actor.getId();
        DmProject.TokenDefinition definition = DmProject.TokenDefinition.builder().id(definitionId)
                .name(actor.getName()).build();
        if (actor.getArtwork() != null) {
            definition.setImage(onlineController.store().artworkPath(campaign.getId(), actor.getArtwork()).toUri().toString());
        }
        if (actor.getTokenArtwork() != null) {
            definition.setSizeTiles(actor.getTokenArtwork().getSizeTiles());
            definition.setColor(actor.getTokenArtwork().getColor());
            definition.setBorder(false);
        }
        state.getProject().getTokenDefinitions().put(definitionId, definition);
        DmProject.TokenInstance token = DmProject.TokenInstance.builder().id(UUID.randomUUID().toString())
                .definitionId(definitionId).x(snapToken(worldX, false)).y(snapToken(worldY, false))
                .sizeTiles(definition.getSizeTiles())
                .actorId(actor.getId()).campaignId(campaign.getId()).build();
        try {
            onlineController.inheritActorConditions(campaign, token, state.getProject().getMap().getGrid().getPixelsPerCell());
        } catch (IOException | IllegalArgumentException ex) {
            status("Could not place actor: could not load character conditions or lights: " + ex.getMessage());
            return;
        }
        editorHistory.execute("Place actor", () -> applyTokenState(token.getId(), token),
                () -> applyTokenState(token.getId(), null));
        state.setSelectedTokenId(token.getId());
        status("Placed actor " + actor.getName() + " (hidden from players until revealed).");
    }

    private void refreshActorTokenResources() {
        refreshActorTokenResources(onlinePanel == null ? null : onlinePanel.selectedCampaign());
        if (onlinePanel != null) onlinePanel.actorResourcesChanged();
    }

    private void refreshActorTokenResources(dmmt.online.Campaign campaign) {
        try {
            actorResourceCampaignId = campaign == null ? null : campaign.getId();
            actorResourceCache = actorResourceReader.load(campaign, onlineController.store());
            renderer.setActorResources(actorResourceCampaignId, actorResourceCache);
        } catch (IOException ex) {
            actorResourceCampaignId = campaign == null ? null : campaign.getId();
            actorResourceCache = Map.of();
            renderer.setActorResources(null, Map.of());
            status("Could not load actor token HP and Stress: " + ex.getMessage());
        }
        if (state.getProject() != null && dmForegroundCanvas != null) {
            renderer.renderForegroundLayer(dmForegroundCanvas.getGraphicsContext2D(), state.getProject(),
                    dmCanvas.getWidth(), dmCanvas.getHeight(), state.getProject().getViews().getDmCamera(), false);
        }
    }

    private void removeForeignActorTokensOf(dmmt.online.Campaign campaign) {
        if (state.getProject() == null) return;
        List<DmProject.TokenInstance> doomed = state.getProject().getTokens().stream()
                .filter(t -> isForeignActorToken(t, campaign)).map(DungeonMasterMapToolApplication::cloneToken).toList();
        if (doomed.isEmpty()) return;
        editorHistory.execute("Remove actor tokens of other campaigns",
                () -> doomed.forEach(t -> applyTokenState(t.getId(), null)),
                () -> doomed.forEach(t -> applyTokenState(t.getId(), t)));
        status("Removed " + doomed.size() + " actor token(s) of other campaigns.");
        renderDm();
        renderPlayer();
    }

    /** Brings the Session tab to the front, re-showing the sidebar if it was collapsed. */
    private void revealRemoteSessionTab() {
        if (sessionToggle == null) return;
        if (sidebarToggle != null && !sidebarToggle.isSelected()) sidebarToggle.setSelected(true);
        sessionToggle.setSelected(true);
        sessionPanel.show();
    }

    private dmmt.ui.RemoteErrorDialogs remoteErrors;

    private dmmt.ui.RemoteErrorDialogs remoteErrorDialogs() {
        if (remoteErrors == null) remoteErrors = new dmmt.ui.RemoteErrorDialogs(primaryStage);
        return remoteErrors;
    }

    private void reportRemoteError(Throwable failure) {
        remoteErrorDialogs().report(failure);
    }

    private void remoteFrameBoundary() {
        if (remoteWorkspaceHost != null) remoteWorkspaceFrameBoundary();
        if (remoteWorkspaceReplica != null) remoteReplicaFrameBoundary();
        if (remoteWorkspaceHost != null || remoteWorkspaceReplica != null
                || remoteHostingController != null && remoteHostingController.active()
                || remoteConnectionController != null && remoteConnectionController.active()
                || sessionWasActive) {
            remoteSessionLifecycleBoundary();
        }
    }

    private record LocalWorkspace(DmProject project, Path file, Path manifestFile, MultiLevelManifest manifest,
                                  String levelId, List<EditorHistory.Action> undo, List<EditorHistory.Action> redo,
                                  long historyVersion, String savedFingerprint, EditorTool tool,
                                  String tokenId, DmProject.ImageLayer layer, DmProject.LightSource light,
                                  String overlayId, String textId, Set<String> group,
                                  DmProject frozenProject, Path frozenFile, DmProject.CameraState frozenCamera,
                                  boolean scaleTest, boolean laserTool, boolean pingTool) {
    }

    RemoteWorkspaceReplica beginRemoteReplica(RemoteWorkspaceReplica.Connection connection,
                                               RemoteSettingsLink.Connection settingsConnection,
                                               RemoteAssetStore store, Path cache,
                                               java.util.concurrent.Executor workerExecutor) {
        if (!Platform.isFxApplicationThread() || remoteWorkspaceReplica != null || remoteWorkspaceHost != null
                || state.isIoBusy() || imageAddTask != null || !pendingImageAdds.isEmpty()) {
            throw new IllegalStateException("Finish local file operations before entering remote control.");
        }
        finishNudge();
        finishPlayerViewportDrag();
        commitTextEdit();
        if (remoteWorkspaceGestureInProgress() || remoteModalShowing()) {
            throw new IllegalStateException("Finish the local edit and close its dialog before entering remote control.");
        }
        retainedLocalWorkspace = new LocalWorkspace(state.getProject(), state.getProjectFile(), state.getMultiLevelFile(), state.getMultiLevelManifest(),
                state.getCurrentLevelId(), editorHistory.undoEntries(), editorHistory.redoEntries(), editorHistory.version(), savedFingerprint,
                state.getActiveTool(), state.getSelectedTokenId(), state.getSelectedLayer(), state.getSelectedLight(), state.getSelectedOverlayId(), state.getSelectedTextId(),
                Set.copyOf(state.getGroupKeys()), frozenPlayerProject, frozenPlayerProjectFile, frozenPlayerCamera,
                showScaleTestSquare, laserToolActive, pingArmed);
        closePlayerWindow();
        if (handoutWindow != null) {
            handoutWindow.close();
        }
        retainedLocalHandoutWindow = handoutWindow;
        handoutWindow = null;
        if (audioControls != null) {
            audioControls.engine().stopMusic();
            audioControls.engine().stopAllEffects();
            audioControls.closeOverlay();
        }
        if (localApiServer != null) {
            localApiServer.close();
            localApiServer = null;
        }
        prefetchGeneration++;
        if (adjacentPrefetch != null) {
            adjacentPrefetch.close();
            adjacentPrefetch = null;
        }
        // Keep the original object exclusively in the retained local context, even before assets finish loading.
        try {
            state.setProject(projectService.copy(state.getProject()));
            frozenPlayerProject = null;
            frozenPlayerProjectFile = null;
            frozenPlayerCamera = null;
            state.setProjectFile(null);
            state.setMultiLevelFile(null);
            state.setMultiLevelManifest(null);
            state.setCurrentLevelId(null);
            editorHistory.clearStacks();
            remoteSettingsLink = new RemoteSettingsLink(preferences, settingsConnection,
                    this::refreshRemoteSettings, this::status, Platform::runLater);
            remoteWorkspaceReplica = new RemoteWorkspaceReplica(settingsAwareConnection(connection), store, cache, () -> state.getProject(),
                    this::remoteWorkspaceGestureInProgress, this::cancelReplicaGesture,
                    this::displayRemoteReplica, this::status, Platform::runLater, workerExecutor);
            remoteWorkspaceReplica.setErrorHandler(this::reportRemoteError);
            remoteOperationLink = new dmmt.remote.RemoteOperationLink(
                    () -> connection.connected() && remoteSettingsLink != null && remoteSettingsLink.usable(),
                    connection::operation, connection::transfer, store, cache.resolve("operations"),
                    workerExecutor, Platform::runLater);
            remoteOperationLink.setErrorHandler(this::reportRemoteError);
            remoteOperationLink.setUploadObserver(this::beginRemoteUploadBusy);
            remoteOperationLink.setProgressSource(() -> remoteConnectionController != null
                    && remoteConnectionController.active()
                    ? remoteConnectionController.transferProgress() : java.util.List.of());
            if (tokenBrowser != null) tokenBrowser.beginRemote(remoteOperationLink);
            if (audioControls == null) {
                audioControls = AudioControls.remoteReplica(preferences, () -> primaryStage, remoteOperationLink);
                remoteOnlyAudioControls = true;
            } else audioControls.beginRemote(remoteOperationLink);
            audioControls.setRemoteStatusHandler(this::status);
            attachAudioControls();
            if (mapBrowser != null) {
                mapBrowser.getProperties().put("remote.lifecycle", true);
                mapBrowser.setRemoteErrorHandler(this::reportRemoteError);
                mapBrowser.beginRemote(remoteLibraryConnection());
            }
            var player = connection.player();
            var saves = connection.saves();
            if (saves != null) {
                remoteSaveLink = new RemoteSaveLink(saves, Platform::runLater, this::status);
            }
            if (player != null) {
                remotePlayerLink = new RemotePlayerLink(player, this::displayRemotePlayer,
                        this::receiveRemotePointer, this::status, Platform::runLater);
            }
            var handouts = connection.handouts();
            if (handouts != null) {
                remoteHandoutLink = new RemoteHandoutLink(handouts, store,
                        new RemoteHandouts.Artwork(store, cache.resolve("handouts")),
                        workerExecutor, Platform::runLater, snapshot -> {
                            ensureHandoutWindow(primaryStage);
                            handoutWindow.applySnapshot(snapshot);
                        }, (readOnly, message) -> {
                            if (handoutWindow != null) handoutWindow.remoteStatus(readOnly, message);
                        }, this::status);
                remoteHandoutLink.configureLibrary((library, thumbnails) -> handoutWindow.applyRemoteRecents(thumbnails, library.max()));
            }
            laserTrail.clear();
            receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
            refreshPlayerScreenSelector();
            remoteViewStamp = remoteViewStamp();
            remoteWorkspaceReplica.tick();
            return remoteWorkspaceReplica;
        } catch (IOException | RuntimeException failure) {
            endRemoteReplica();
            throw new IllegalStateException("Could not enter remote control; the local workspace was restored.", failure);
        }
    }

    void endRemoteReplica() {
        if (queuedMapOperation != null) queuedMapOperation.result().completeExceptionally(
                new IOException("Remote workspace closed before the map operation was confirmed."));
        queuedMapOperation = null;
        preparingRemoteMapOperation = false;
        remoteLevelStamp = null;
        endRemoteMapBusy();
        remoteDmCameras.clear();
        if (remoteBusyDialog != null) remoteBusyDialog.close();
        if (remoteTransferOverlay != null) remoteTransferOverlay.update(null);
        if (remoteOperationLink != null) {
            remoteOperationLink.close();
            remoteOperationLink = null;
        }
        remoteSaveQueued = false;
        remoteSaveContext = null;
        if (remoteSaveLink != null) {
            remoteSaveLink.close();
            remoteSaveLink = null;
        }
        if (remoteHandoutLink != null) {
            remoteHandoutLink.close();
            remoteHandoutLink = null;
        }
        if (retainedLocalWorkspace != null) {
            if (handoutWindow != null) handoutWindow.close();
            handoutWindow = retainedLocalHandoutWindow;
            retainedLocalHandoutWindow = null;
        }
        if (remotePlayerLink != null) {
            remotePlayerLink.close();
            remotePlayerLink = null;
        }
        if (remoteWorkspaceReplica != null) {
            remoteWorkspaceReplica.close();
            remoteWorkspaceReplica = null;
        }
        if (remoteSettingsLink != null) {
            remoteSettingsLink.close();
            remoteSettingsLink = null;
        }
        if (audioControls != null) {
            audioControls.endRemote();
            if (remoteOnlyAudioControls) {
                audioControls.shutdown();
                if (mapCenter != null) mapCenter.getChildren().remove(audioControls.overlayLayer());
                if (applicationStatusBar != null && audioStatusSection != null) applicationStatusBar.getChildren().remove(audioStatusSection);
                audioControls = null;
                audioStatusSection = null;
                registerAudioApiControls();
                remoteOnlyAudioControls = false;
            } else attachAudioControls();
        }
        if (retainedLocalWorkspace == null) {
            return;
        }
        cancelImageAdds();
        cancelReplicaGesture();
        var local = retainedLocalWorkspace;
        retainedLocalWorkspace = null;
        state.setProject(local.project());
        frozenPlayerProject = local.frozenProject();
        frozenPlayerProjectFile = local.frozenFile();
        frozenPlayerCamera = local.frozenCamera();
        showScaleTestSquare = local.scaleTest();
        state.setProjectFile(local.file());
        state.setMultiLevelFile(local.manifestFile());
        state.setMultiLevelManifest(local.manifest());
        state.setCurrentLevelId(local.levelId());
        editorHistory.restore(local.undo(), local.redo(), local.historyVersion());
        savedFingerprint = local.savedFingerprint();
        state.setActiveTool(local.tool());
        laserToolActive = local.laserTool();
        pingArmed = local.pingTool();
        if (laserToggle != null) laserToggle.setSelected(laserToolActive);
        if (pingToggle != null) pingToggle.setSelected(pingArmed);
        updateToolChip();
        updateCanvasCursor();
        state.setSelectedTokenId(local.tokenId());
        state.setSelectedLayer(local.layer());
        state.setSelectedLight(local.light());
        state.setSelectedOverlayId(local.overlayId());
        state.setSelectedTextId(local.textId());
        state.getGroupKeys().addAll(local.group());
        remoteDisplayedContext = null;
        remoteEditLabel = null;
        remoteViewStamp = null;
        displayedRemoteHistory = null;
        if (undoButton != null) {
            undoButton.setTooltip(new javafx.scene.control.Tooltip("Undo (Ctrl+Z)"));
            redoButton.setTooltip(new javafx.scene.control.Tooltip("Redo (Ctrl+Y)"));
            undoButton.setDisable(false);
            redoButton.setDisable(false);
        }
        lightingEngine.reset();
        editorHistory.feedback().clear();
        syncControlsFromProject();
        refreshPlayerScreenSelector();
        syncPlayerWindowToggle();
        if (scaleTestToggle != null) scaleTestToggle.setSelected(showScaleTestSquare);
        updateLevelSwitcher();
        updateWindowTitle();
        if (mapBrowser != null) {
            mapBrowser.endRemote();
            mapBrowser.getProperties().remove("remote.lifecycle");
            mapBrowser.updateCurrentMap();
        }
        if (!stopping) {
            applyLocalApiSettings();
            scheduleAdjacentPrefetch();
        }
        status("Returned to the local workspace. Local player output and audio remain stopped.");
    }

    private void refreshRemoteSettings() {
        SettingsWindow.refresh(preferences);
        applySectionVisibility();
        applyPlayerGridSetting();
        syncWeatherIndoorsToggle();
        applyApiUrlOptionVisibility();
        refreshPlayerScreenSelector();
        boolean wasSyncing = syncingControls;
        syncingControls = true;
        try {
            if (screenInchesSpinner != null) screenInchesSpinner.getValueFactory().setValue(loadScreenDiagonal());
            if (tileInchesSpinner != null) tileInchesSpinner.getValueFactory().setValue(
                    preferences.getDouble(PREF_TILE_INCHES, 1.0));
        } finally {
            syncingControls = wasSyncing;
        }
        synchronizeAudioControls();
    }

    private RemoteWorkspaceReplica.Connection settingsAwareConnection(RemoteWorkspaceReplica.Connection workspace) {
        return new RemoteWorkspaceReplica.Connection() {
            @Override public java.util.concurrent.CompletableFuture<dmmt.remote.RemoteOperations.Reply> operation(
                    dmmt.remote.RemoteOperations.Query query) {
                return workspace.operation(query);
            }

            @Override public java.util.function.Supplier<java.util.concurrent.CompletableFuture<dmmt.remote.RemoteMapCatalog.Listing>> maps() {
                return workspace.maps();
            }
            @Override public RemoteSaveLink.Connection saves() { return workspace.saves(); }
            @Override public RemoteHandoutLink.Connection handouts() { return workspace.handouts(); }
            @Override public RemotePlayerLink.Connection player() { return workspace.player(); }
            @Override public boolean connected() {
                return workspace.connected() && remoteSettingsLink.usable();
            }
            @Override public boolean ready() {
                return workspace.ready() && (remotePlayerLink == null || remotePlayerLink.state() != null
                        && workspace.latest() != null
                        && remotePlayerLink.state().contextId().equals(workspace.latest().contextId()))
                        && (remoteHandoutLink == null || remoteHandoutLink.hasBaseline());
            }
            @Override public String unavailableReason() { return workspace.unavailableReason(); }
            @Override public RemoteWorkspaceAuthority.State latest() { return workspace.latest(); }
            @Override public java.util.concurrent.CompletableFuture<RemoteWorkspaceAuthority.Result> send(
                    RemoteWorkspaceAuthority.Request request) { return workspace.send(request); }
            @Override public java.util.concurrent.CompletableFuture<RemoteAssetStore.AssetDescriptor> transfer(
                    dmmt.remote.RemoteAssetTransfer.Direction direction, RemoteAssetStore.AssetDescriptor asset) {
                return workspace.transfer(direction, asset);
            }
            @Override public void close() { workspace.close(); }
        };
    }

    private void attachAudioControls() {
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

    private void synchronizeAudioControls() {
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

    private boolean remoteEditsReady() {
        return remoteWorkspaceReplica != null && remoteSettingsLink.usable() && remoteWorkspaceReplica.canEdit();
    }

    private static boolean isRemoteLifecycleControl(Object target) {
        if (target instanceof javafx.scene.Node node) {
            for (var current = node; current != null; current = current.getParent()) {
                if (Boolean.TRUE.equals(current.getProperties().get("remote.lifecycle"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private void cancelReplicaGesture() {
        laserActive = false;
        laserTrail.clear();
        remoteLaserActive = false;
        remoteLaserTrail.clear();
        draggingToken = resizingToken = rotatingToken = false;
        draggingLayer = resizingLayer = draggingLight = false;
        draggingOverlay = resizingOverlay = draggingText = false;
        draggingGroup = draggingPlayerViewport = panningDmCamera = fogDragging = false;
        canvasMouseDown = false;
        resizingTextHandle = -1;
        draftWall = null;
        draftOverlay = null;
        draftText = null;
        overlayStyleBefore = null;
        editingTextId = null;
        editingTextBefore = null;
        editingTextIsNew = false;
        groupStartPositions = null;
        nudgeStartPositions = null;
        nudgeArrowKeys.clear();
        state.getGroupKeys().clear();
        if (textEditor != null) {
            textEditor.hide();
        }
        renderer.setEditingTextBoxId(null);
        remoteEditLabel = null;
    }

    /** B's own DM camera per host map; it is never sent to the host. */
    private final Map<String, DmProject.CameraState> remoteDmCameras = new java.util.HashMap<>();

    private void rememberRemoteDmCamera(DmProject left) {
        if (left == null || left.getId() == null) return;
        var camera = left.getViews().getDmCamera();
        remoteDmCameras.put(left.getId(), new DmProject.CameraState(camera.getX(), camera.getY(), camera.getZoom()));
    }

    /** Returns to the remembered camera of this map, or centers on its content like a local map does. */
    private void restoreRemoteDmCamera(DmProject shown) {
        var camera = shown.getViews().getDmCamera();
        var remembered = shown.getId() == null ? null : remoteDmCameras.get(shown.getId());
        if (remembered != null) {
            camera.setX(remembered.getX());
            camera.setY(remembered.getY());
            camera.setZoom(remembered.getZoom());
            return;
        }
        camera.setX(0);
        camera.setY(0);
        camera.setZoom(1.0);
        double[] bounds = new FogService().contentBounds(shown);
        camera.setX((bounds[0] + bounds[2]) / 2.0);
        camera.setY((bounds[1] + bounds[3]) / 2.0);
    }

    private void displayRemoteReplica(RemoteWorkspaceReplica.Display shown) {
        applyingReplica = true;
        try {
            boolean contextChanged = !shown.contextId().equals(remoteDisplayedContext);
            if (contextChanged) {
                cancelReplicaGesture();
                if (remoteDisplayedContext != null) rememberRemoteDmCamera(state.getProject());
                state.setProject(shown.project());
                restoreRemoteDmCamera(state.getProject());
                endRemoteMapBusy();
                state.setProjectFile(null);
                state.setSelectedTokenId(null);
                state.setSelectedOverlayId(null);
                state.setSelectedTextId(null);
                state.setSelectedLayer(null);
                state.setSelectedLight(null);
                remoteDisplayedContext = shown.contextId();
                lightingEngine.reset();
                editorHistory.feedback().clear();
            } else {
                var before = RemoteProjectDocument.capture(state.getProject()).parts();
                var after = RemoteProjectDocument.capture(shown.project()).parts();
                Set<String> changed = new java.util.LinkedHashSet<>(before.keySet());
                changed.addAll(after.keySet());
                changed.removeIf(key -> java.util.Objects.equals(before.get(key), after.get(key)));
                RemoteProjectChanges.apply(state.getProject(), shown.project(), changed);
                state.setSelectedLayer(state.getSelectedLayer() == null ? null : findLayerById(state.getSelectedLayer().getId()));
                state.setSelectedLight(state.getSelectedLight() == null ? null : findLightById(state.getSelectedLight().getId()));
                if (findToken(state.getSelectedTokenId()) == null) state.setSelectedTokenId(null);
                if (findTextBox(state.getSelectedTextId()) == null) state.setSelectedTextId(null);
                if (findOverlay(state.getSelectedOverlayId()) == null) state.setSelectedOverlayId(null);
                state.getGroupKeys().removeIf(key -> groupPosition(key) == null);
            }
            lightingEngine.updateReplica(state.getProject());
            roomBarrier = null;
            roomPreview = null;
            renderer.invalidatePlayerLayerCaches();
            syncControlsFromProject();
            if (mapBrowser != null) mapBrowser.remoteContext(shown.contextId());
            remoteViewStamp = remoteViewStamp();
        } finally {
            applyingReplica = false;
        }
    }

    private void requestReplicaCommit(String label) {
        if (applyingReplica) {
            return;
        }
        if (!remoteEditsReady()) {
            remoteWorkspaceReplica.discardUnsentEdit();
            return;
        }
        remoteEditLabel = label;
        flushReplicaCommit();
        if (remoteEditLabel != null) {
            Platform.runLater(this::flushReplicaCommit);
        }
    }

    private void flushReplicaCommit() {
        if (remoteWorkspaceReplica == null || remoteEditLabel == null || applyingReplica
                || remoteWorkspaceGestureInProgress() || !remoteEditsReady()) {
            return;
        }
        String label = remoteEditLabel;
        remoteEditLabel = null;
        remoteWorkspaceReplica.committed(label);
        remoteViewStamp = remoteViewStamp();
    }

    private void remoteReplicaFrameBoundary() {
        if (remoteWorkspaceReplica == null) {
            return;
        }
        remoteSettingsLink.tick();
        updateRemoteBusyProgress();
        if (remoteOperationLink != null) remoteOperationLink.tick();
        if (tokenBrowser != null) tokenBrowser.tickRemote();
        if (audioControls != null) audioControls.tickRemote();
        if (mapBrowser != null) {
            mapBrowser.tickRemote();
            String stamp = mapBrowser.remoteCurrentLevelId() + ":" + mapBrowser.remoteLevels();
            if (!stamp.equals(remoteLevelStamp)) {
                remoteLevelStamp = stamp;
                updateLevelSwitcher();
            }
        }
        flushRemoteMapOperation();
        if (!remoteEditsReady()) {
            remoteWorkspaceReplica.tick();
        }
        flushReplicaCommit();
        if (remoteWorkspaceReplica.canEdit() && !remoteWorkspaceGestureInProgress()
                && !java.util.Objects.equals(remoteViewStamp, remoteViewStamp())) {
            requestReplicaCommit("Change player view");
        }
        remoteWorkspaceReplica.tick();
        if (remotePlayerLink != null) remotePlayerLink.tick(remoteDisplayedContext,
                remoteEditsReady() ? localLaserPoint() : null);
        if (remoteHandoutLink != null) remoteHandoutLink.tick();
        if (remoteSaveLink != null) {
            remoteSaveLink.tick();
            flushRemoteSave();
        }
        var accepted = remoteWorkspaceReplica.accepted();
        if (undoButton != null && accepted != null) {
            var history = accepted.history();
            if (!history.equals(displayedRemoteHistory)) {
                displayedRemoteHistory = history;
                undoButton.setTooltip(new javafx.scene.control.Tooltip(remoteHistoryDescription("Undo", history.undo())));
                redoButton.setTooltip(new javafx.scene.control.Tooltip(remoteHistoryDescription("Redo", history.redo())));
            }
            undoButton.setDisable(!remoteEditsReady() || history.undo() == null);
            redoButton.setDisable(!remoteEditsReady() || history.redo() == null);
        }
    }

    private static String remoteHistoryDescription(String operation, RemoteWorkspaceAuthority.HistoryEntry entry) {
        return entry == null ? "Nothing to " + operation.toLowerCase(java.util.Locale.ROOT)
                : operation + ": " + entry.label() + " (" + (entry.origin() == RemoteWorkspaceAuthority.Origin.HOST
                ? "Host" : "Remote") + ")";
    }

    private void updateWorkspaceLighting() {
        if (remoteWorkspaceReplica == null) {
            lightingEngine.update(state.getProject());
        } else {
            lightingEngine.updateReplica(state.getProject());
        }
    }

    private dmmt.remote.RemoteOperations.Connection remoteLibraryConnection() {
        var link = remoteOperationLink;
        return new dmmt.remote.RemoteOperations.Connection() {
            @Override public boolean connected() { return remoteOperationLink == link && link.connected(); }
            @Override public java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> query(
                    String domain, String action, com.fasterxml.jackson.databind.JsonNode payload) {
                return connected() ? link.query(domain, action, payload)
                        : java.util.concurrent.CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> command(
                    String domain, String action, com.fasterxml.jackson.databind.JsonNode payload) {
                if (!connected()) return java.util.concurrent.CompletableFuture.failedFuture(new IOException("Host is disconnected."));
                if (!"maps".equals(domain)) return link.command(domain, action, payload);
                if (remoteConnectionController != null && remoteConnectionController.workspaceFailure() != null) {
                    var failure = remoteConnectionController.workspaceFailure();
                    reportRemoteError(failure.exception());
                    return java.util.concurrent.CompletableFuture.failedFuture(failure.exception());
                }
                if (payload == null || !payload.isObject())
                    return java.util.concurrent.CompletableFuture.failedFuture(new IllegalArgumentException("Invalid remote map command."));
                if (queuedMapOperation != null || preparingRemoteMapOperation || remoteWorkspaceReplica.accepted() == null) {
                    return java.util.concurrent.CompletableFuture.failedFuture(new IOException("Wait for the current host map operation."));
                }
                var result = new java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode>();
                finishNudge();
                commitTextEdit();
                queuedMapOperation = new QueuedMapOperation(action, payload.deepCopy(),
                        remoteWorkspaceReplica.accepted().contextId(), result);
                flushReplicaCommit();
                flushRemoteMapOperation();
                return result;
            }
            @Override public java.util.concurrent.CompletableFuture<RemoteAssetStore.AssetDescriptor> upload(Path file) {
                return connected() ? link.upload(file)
                        : java.util.concurrent.CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public java.util.concurrent.CompletableFuture<Path> download(RemoteAssetStore.AssetDescriptor asset) {
                return connected() ? link.download(asset)
                        : java.util.concurrent.CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public java.util.concurrent.CompletableFuture<Path> download(RemoteAssetStore.AssetDescriptor asset, String label) {
                return connected() ? link.download(asset, label)
                        : java.util.concurrent.CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public java.util.List<dmmt.remote.RemoteSessionClient.TransferProgress> transferProgress() {
                return remoteConnectionController != null && remoteConnectionController.active()
                        ? remoteConnectionController.transferProgress() : java.util.List.of();
            }
        };
    }

    private void flushRemoteMapOperation() {
        if (queuedMapOperation == null || preparingRemoteMapOperation || !remoteEditsReady()
                || remoteWorkspaceGestureInProgress() || remoteEditLabel != null) return;
        var operation = queuedMapOperation;
        var link = remoteOperationLink;
        var accepted = remoteWorkspaceReplica.accepted();
        if (!operation.context().equals(accepted.contextId())) {
            queuedMapOperation = null;
            operation.result().completeExceptionally(new IOException("The host switched maps; the queued operation was cancelled."));
            return;
        }
        preparingRemoteMapOperation = true;
        link.query("workspace", "state", com.fasterxml.jackson.databind.node.NullNode.getInstance())
                .whenComplete((state, failure) -> {
                    if (queuedMapOperation != operation || remoteOperationLink != link) return;
                    if (failure != null) {
                        finishRemoteMapOperation(operation, null, failure);
                        return;
                    }
                    if (!operation.context().toString().equals(state.path("context").asText())
                            || accepted.revision() != state.path("revision").asLong(-1)) {
                        finishRemoteMapOperation(operation, null, new IOException("A changed the map; synchronize before repeating the operation."));
                        return;
                    }
                    var payload = (com.fasterxml.jackson.databind.node.ObjectNode) operation.payload().deepCopy();
                    var options = payload.path("options").isObject()
                            ? (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("options")
                            : dmmt.service.JsonMappers.create().createObjectNode();
                    payload.set("options", options);
                    options.put("workspaceRevision", accepted.revision());
                    boolean leaving = Set.of("new", "open", "openLevel", "import", "importMultiLevel").contains(operation.action());
                    if (leaving && !state.path("saved").asBoolean() && state.path("hasContent").asBoolean()) {
                        switch (Dialogs.askSaveChanges(primaryStage, "Save the new map on host A?",
                                "The current host map has not been saved. Save it before this operation?")) {
                            case CANCEL -> finishRemoteMapOperation(operation, null, new IOException("Host map operation cancelled."));
                            case DISCARD -> {
                                options.put("discardUnsaved", true);
                                sendRemoteMapOperation(operation, payload);
                            }
                            case SAVE -> {
                                if (remoteSaveLink == null) {
                                    finishRemoteMapOperation(operation, null, new IOException("Host saving is unavailable."));
                                } else {
                                    remoteSaveLink.saveAsync(accepted, this::chooseRemoteSaveDestination)
                                            .whenComplete((saved, saveFailure) -> {
                                                if (queuedMapOperation != operation) return;
                                                if (saveFailure != null) finishRemoteMapOperation(operation, null, saveFailure);
                                                else if (!saved) finishRemoteMapOperation(operation, null, new IOException("Host map operation cancelled."));
                                                else continueSavedMapOperation(operation, payload, accepted.history().version());
                                            });
                                }
                            }
                        }
                    } else sendRemoteMapOperation(operation, payload);
                });
    }

    private void sendRemoteMapOperation(QueuedMapOperation operation, com.fasterxml.jackson.databind.JsonNode payload) {
        if (queuedMapOperation != operation || remoteOperationLink == null) return;
        beginRemoteMapBusy(operation.action());
        remoteOperationLink.command("maps", operation.action(), payload)
                .whenComplete((value, failure) -> finishRemoteMapOperation(operation, value, failure));
    }

    private void continueSavedMapOperation(QueuedMapOperation operation, com.fasterxml.jackson.databind.node.ObjectNode payload,
                                          long expectedHistory) {
        var link = remoteOperationLink;
        if (link == null || queuedMapOperation != operation) return;
        link.query("workspace", "state", com.fasterxml.jackson.databind.node.NullNode.getInstance())
                .thenCompose(state -> {
                    if (!operation.context().toString().equals(state.path("context").asText())
                            || state.path("historyVersion").asLong(-1) != expectedHistory) {
                        return java.util.concurrent.CompletableFuture.<com.fasterxml.jackson.databind.JsonNode>failedFuture(
                                new IOException("A changed the map while saving. Your map was saved; review the host workspace before switching."));
                    }
                    ((com.fasterxml.jackson.databind.node.ObjectNode) payload.path("options"))
                            .put("workspaceRevision", state.path("revision").asLong());
                    return link.query("maps", "list", com.fasterxml.jackson.databind.node.NullNode.getInstance());
                }).whenComplete((listing, failure) -> {
                    if (queuedMapOperation != operation || remoteOperationLink != link) return;
                    if (failure != null) {
                        finishRemoteMapOperation(operation, null, failure);
                        return;
                    }
                    var handles = new HashSet<String>();
                    listing.path("nodes").forEach(node -> handles.add(node.path("id").asText()));
                    boolean missing = false;
                    for (var selected : payload.path("entries")) missing |= !handles.contains(selected.asText());
                    if (!payload.path("destination").isNull() && !payload.path("destination").isMissingNode()) {
                        missing |= !handles.contains(payload.path("destination").asText());
                    }
                    if (missing || !operation.context().toString().equals(listing.path("context").asText())) {
                        finishRemoteMapOperation(operation, null, new IOException("The host library selection changed while saving. Refresh and repeat the action."));
                    } else {
                        payload.put("revision", listing.path("revision").asLong());
                        if (Set.of("import", "importFolder", "importMultiLevel").contains(operation.action())) {
                            refreshSavedImportPreflight(operation, payload);
                        } else sendRemoteMapOperation(operation, payload);
                    }
                });
    }

    private void refreshSavedImportPreflight(QueuedMapOperation operation,
                                            com.fasterxml.jackson.databind.node.ObjectNode payload) {
        var link = remoteOperationLink;
        var mapper = dmmt.service.JsonMappers.create();
        var options = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("options");
        var checkOptions = mapper.createObjectNode();
        var names = checkOptions.putArray("names");
        options.path("sources").forEach(source -> names.add(source.path("name").asText()));
        var check = new dmmt.remote.RemoteMaps.Command(operation.context(), payload.path("revision").asLong(),
                List.of(), null, null, checkOptions);
        link.query("maps", "importPreflight", mapper.valueToTree(check)).whenComplete((reply, failure) -> {
            if (queuedMapOperation != operation || remoteOperationLink != link) return;
            if (failure != null) {
                finishRemoteMapOperation(operation, null, failure);
                return;
            }
            var approved = new HashSet<String>();
            options.path("duplicateAccepted").forEach(name -> approved.add(name.asText()));
            String behavior = reply.path("behavior").asText();
            if (!reply.path("duplicates").isArray() || !reply.path("preflight").isTextual()
                    || !Set.of("ask", "always", "never").contains(behavior)) {
                finishRemoteMapOperation(operation, null, new IOException("Invalid host import confirmation."));
                return;
            }
            for (var duplicate : reply.path("duplicates")) {
                if (behavior.equals("never") || behavior.equals("ask") && !approved.contains(duplicate.asText())) {
                    finishRemoteMapOperation(operation, null, new IOException(
                            "The host map was saved, but its library now contains additional duplicates. Repeat the import to review them."));
                    return;
                }
            }
            options.set("preflight", reply.path("preflight"));
            sendRemoteMapOperation(operation, payload);
        });
    }

    private void finishRemoteMapOperation(QueuedMapOperation operation, com.fasterxml.jackson.databind.JsonNode value, Throwable failure) {
        if (queuedMapOperation == operation) {
            queuedMapOperation = null;
            preparingRemoteMapOperation = false;
        }
        if (failure != null || !MAP_SWITCHING_ACTIONS.contains(operation.action())) endRemoteMapBusy();
        else remoteMapBusyDeadline = System.nanoTime() + 20_000_000_000L; // keep busy until the new map is shown
        if (failure != null) operation.result().completeExceptionally(failure);
        else operation.result().complete(value);
    }

    private static final Set<String> MAP_SWITCHING_ACTIONS =
            Set.of("new", "open", "openLevel", "import", "importMultiLevel");

    private dmmt.ui.RemoteBusyDialog remoteBusy() {
        if (remoteBusyDialog == null) remoteBusyDialog = new dmmt.ui.RemoteBusyDialog(primaryStage);
        return remoteBusyDialog;
    }

    private void beginRemoteMapBusy(String action) {
        endRemoteMapBusy();
        String[] text = switch (action) {
            case "open", "openLevel" -> new String[] {"Opening map", "Waiting for the host to load the map..."};
            case "new" -> new String[] {"Creating map", "Waiting for the host to create the map..."};
            case "import", "importFolder", "importMultiLevel" ->
                    new String[] {"Importing map", "The host is importing the map. Large maps can take a while..."};
            case "export" -> new String[] {"Exporting maps", "The host is exporting the selected maps..."};
            default -> new String[] {"Updating host library", "Waiting for the host..."};
        };
        remoteMapBusyEnd = remoteBusy().begin(text[0], text[1]);
        remoteMapBusyDeadline = 0;
    }

    private void endRemoteMapBusy() {
        remoteMapBusyDeadline = 0;
        if (remoteMapBusyEnd != null) {
            var end = remoteMapBusyEnd;
            remoteMapBusyEnd = null;
            end.run();
        }
    }

    /** Shows import progress for asset uploads from this client to the host. */
    private Runnable beginRemoteUploadBusy(Path file) {
        var name = file == null || file.getFileName() == null ? "file" : file.getFileName().toString();
        return remoteBusy().begin("Uploading to host", "Sending " + name + " to the host...");
    }

    private void updateRemoteBusyProgress() {
        if (remoteTransferOverlay != null) {
            remoteTransferOverlay.update(remoteConnectionController != null && remoteConnectionController.active()
                    ? remoteConnectionController.transferProgress() : java.util.List.of(),
                    sha -> remoteOperationLink == null ? null : remoteOperationLink.transferLabel(sha));
        }
        if (remoteBusyDialog == null || !remoteBusyDialog.busy()) return;
        if (remoteMapBusyDeadline != 0 && System.nanoTime() > remoteMapBusyDeadline) endRemoteMapBusy();
        long total = 0;
        long done = 0;
        if (remoteConnectionController != null && remoteConnectionController.active()) {
            for (var transfer : remoteConnectionController.transferProgress()) {
                total += transfer.totalBytes();
                done += transfer.transferredBytes();
            }
        }
        if (total > 0) {
            remoteBusyDialog.progress(done / (double) total, String.format(Locale.ROOT, "%.1f / %.1f MB",
                    done / 1_048_576.0, total / 1_048_576.0));
        } else remoteBusyDialog.progress(-1, null);
    }

    private record RemoteLibraryOutcome(MapLibraryService.Result result, LoadedProject loaded,
                                        boolean preserveHistory, boolean deleted, MultiLevelManifest manifest,
                                        List<String> tags, com.fasterxml.jackson.databind.JsonNode reply) { }

    private java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> executeRemoteMapRequest(
            dmmt.remote.RemoteMaps.Request request, RemoteAssetStore store, Path cache) {
        var completion = new java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode>();
        try {
            if (stopping || remoteWorkspaceHost == null || !remoteWorkspaceHost.ready()
                    || remoteWorkspaceGestureInProgress() || state.isIoBusy() || !pendingImageAdds.isEmpty() || imageAddTask != null) {
                throw new IOException("A is finishing a local operation. Repeat the action after synchronization.");
            }
            var state = remoteWorkspaceHost.state();
            if (!state.contextId().equals(request.context()) || request.options() == null
                    || request.options().path("workspaceRevision").asLong(-1) != state.revision()) {
                throw new IOException("A changed the workspace before this map action. Synchronize and repeat it.");
            }
            boolean leaving = Set.of("new", "open", "openLevel", "import", "importMultiLevel").contains(request.action());
            if (leaving && this.state.getProjectFile() == null && hasContent(this.state.getProject())
                    && !request.options().path("discardUnsaved").asBoolean(false)) {
                throw new IOException("Save or explicitly discard the new host map before leaving it.");
            }
            if (request.action().equals("open") || request.action().equals("openLevel")) {
                var entry = request.entries().getFirst();
                if (!entry.isMap()) throw new IOException("Choose a map, not a folder.");
                return switchToMapAsync(entry.mapFile(), request.action().equals("openLevel")
                        ? request.options().path("id").asText() : null)
                        .thenApply(ignored -> com.fasterxml.jackson.databind.node.NullNode.getInstance());
            }
            if (onlineController != null && onlineController.running()) {
                throw new IOException("Stop Online Play before changing the map library.");
            }
            var library = mapLibrary;
            var service = projectService;
            var files = new dmmt.remote.RemoteMapFiles(store, cache, library, service);
            var mapper = dmmt.service.JsonMappers.create();
            Path oldFile = this.state.getProjectFile() == null ? null : this.state.getProjectFile().toAbsolutePath().normalize();
            Path oldManifest = this.state.getMultiLevelFile() == null ? null : this.state.getMultiLevelFile().toAbsolutePath().normalize();
            var selected = new ArrayList<>(request.entries());
            if (request.destination() != null && request.destination().isMap()) selected.add(request.destination());
            boolean touches = oldFile != null && selected.stream().anyMatch(entry ->
                    oldFile.startsWith(entry.path().toAbsolutePath().normalize()));
            SaveTarget saveTarget = currentSaveTarget();
            DmProject live = this.state.getProject();
            long version = editorHistory.version();
            DmProject snapshot = saveTarget != null && (touches || leaving) ? service.copy(this.state.getProject()) : null;
            var dmViewport = imageViewport(dmBaseCanvas);
            var playerViewport = imageViewport(playerBaseCanvas);
            if (adjacentPrefetch != null && touches) {
                prefetchGeneration++;
                adjacentPrefetch.clear();
            }
            runInBackground("Applying remote map operation...", "Remote map operation failed: ", () -> {
                if (snapshot != null) saveTo(saveTarget, snapshot, library, service);
                MapLibraryService.Result result = new MapLibraryService.Result(Map.of(), null);
                LoadedProject loaded = null;
                boolean preserveHistory = false;
                boolean deleted = false;
                MultiLevelManifest manifest = null;
                List<String> tags = null;
                com.fasterxml.jackson.databind.JsonNode reply = com.fasterxml.jackson.databind.node.NullNode.getInstance();
                switch (request.action()) {
                    case "new" -> {
                        Path target = library.newMapFile(request.destination().path(), request.name());
                        var fresh = freshProject();
                        new FogService().ensureMask(fresh);
                        service.save(target, fresh);
                        loaded = prepareLoadedProject(fresh, target, null, dmViewport, playerViewport);
                        result = new MapLibraryService.Result(Map.of(), target);
                    }
                    case "import", "importFolder", "importMultiLevel" -> {
                        var options = (com.fasterxml.jackson.databind.node.ObjectNode) request.options().deepCopy();
                        options.remove(List.of("workspaceRevision", "discardUnsaved", "preflight", "duplicateAccepted", "batch"));
                        var inputs = mapper.treeToValue(options, dmmt.remote.RemoteMapFiles.Import.class);
                        var imported = files.importFiles(inputs, request.destination().path());
                        var report = mapper.createObjectNode().put("imported", imported.imported().size()).put("total", imported.total());
                        var failures = report.putArray("failures");
                        for (var failure : imported.failures()) failures.addObject()
                                .put("source", failure.source().getFileName().toString()).put("reason", failure.reason());
                        reply = report;
                        if (imported.imported().isEmpty() && !imported.failures().isEmpty()) {
                            throw new IOException("No maps were imported. " + imported.failures().getFirst().reason());
                        }
                        if (!imported.imported().isEmpty()) {
                            Path first = imported.imported().getFirst();
                            result = new MapLibraryService.Result(Map.of(), first);
                            if (!request.action().equals("importFolder") && !request.options().path("batch").asBoolean(false)
                                    && (inputs.multiLevel() || inputs.sources().size() == 1 && !MapExportService.isPackFile(
                                    Path.of(inputs.sources().getFirst().name())))) {
                                loaded = loadAnyMap(library.multiLevels(), first, null, dmViewport, playerViewport);
                            }
                        }
                    }
                    case "export" -> reply = mapper.valueToTree(files.export(request.entries()));
                    default -> {
                        Files.createDirectories(cache);
                        Path staging = Files.createTempDirectory(cache, "level-import-");
                        try {
                            result = dmmt.remote.RemoteMaps.mutate(library, request, item -> {
                                var asset = mapper.treeToValue(item.path("asset"), RemoteAssetStore.AssetDescriptor.class);
                                var input = new dmmt.remote.RemoteMapFiles.Input(item.path("sourceName").asText(), asset, null);
                                if (MapExportService.isPackFile(Path.of(input.name()))) throw new IOException("Choose a Universal VTT level.");
                                if (!store.descriptor(asset.sha256()).equals(asset)) throw new IOException("Level asset metadata does not match.");
                                Path source = staging.resolve(UUID.randomUUID() + "-" + input.name());
                                try (var output = Files.newOutputStream(source, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                                    store.transferTo(asset.sha256(), output);
                                }
                                return source;
                            });
                        } finally {
                            MapLibraryService.deleteRecursive(staging);
                        }
                    }
                }
                if (touches && loaded == null && !request.action().equals("export") && !request.action().equals("copy")) {
                    Path moved = movedLocation(result, oldFile);
                    if (moved != null) {
                        loaded = loadAnyMap(library.multiLevels(), moved, null, dmViewport, playerViewport);
                        preserveHistory = Set.of("rename", "move").contains(request.action());
                    }
                    else if (!Files.isRegularFile(oldFile)) {
                        if (oldManifest != null && Files.isRegularFile(oldManifest)) {
                            loaded = loadAnyMap(library.multiLevels(), oldManifest, null, dmViewport, playerViewport);
                        } else if (result.createdMap() != null && Files.isRegularFile(result.createdMap())) {
                            loaded = loadAnyMap(library.multiLevels(), result.createdMap(), null, dmViewport, playerViewport);
                        } else deleted = true;
                    } else {
                        if (request.action().equals("tags")) tags = library.tags().readTags(oldFile);
                        if (oldManifest != null && Files.isRegularFile(oldManifest)) manifest = library.multiLevels().loadManifest(oldManifest);
                    }
                }
                return new RemoteLibraryOutcome(result, loaded, preserveHistory, deleted, manifest, tags, reply);
            }, outcome -> {
                try {
                    if (this.state.getProject() == live && snapshot != null) {
                        adoptCopiedAssetPaths(snapshot);
                        markSaved(snapshot, version);
                    }
                    if (outcome.loaded() != null) {
                        var loaded = outcome.loaded();
                        ImagePyramidStore.shared().adopt(loaded.images());
                        if (outcome.preserveHistory() && this.state.getProject() == live) {
                            this.state.setProjectFile(loaded.file());
                            if (oldManifest != null) {
                                Path movedManifest = movedLocation(outcome.result(), oldManifest);
                                if (movedManifest != null) this.state.setMultiLevelFile(movedManifest);
                            }
                            adoptCopiedAssetPaths(loaded.project());
                            requestRemoteWorkspaceCommit();
                        } else switchProject(loaded.project(), loaded.file(), loaded.level());
                    } else if (outcome.deleted()) switchProject(freshProject(), null);
                    else if (this.state.getProject() == live) {
                        if (outcome.manifest() != null) this.state.setMultiLevelManifest(outcome.manifest());
                        if (outcome.tags() != null) {
                            this.state.getProject().getMap().setTags(new ArrayList<>(outcome.tags()));
                            savedFingerprint = fingerprintOrNull(this.state.getProject());
                            requestRemoteWorkspaceCommit();
                        }
                    }
                    if (frozenPlayerProjectFile != null) {
                        Path moved = movedLocation(outcome.result(), frozenPlayerProjectFile.toAbsolutePath().normalize());
                        if (moved != null) frozenPlayerProjectFile = moved;
                    }
                    if (remoteMapsHost != null) remoteMapsHost.invalidate();
                    if (mapBrowser != null) {
                        mapBrowser.refresh();
                        mapBrowser.invalidateThumbnails();
                        if (outcome.result().createdMap() != null) mapBrowser.select(outcome.result().createdMap());
                        mapBrowser.updateCurrentMap();
                    }
                    updateLevelSwitcher();
                    updateWindowTitle();
                    scheduleAdjacentPrefetch();
                    status("Remote map operation completed on host A.");
                    completion.complete(outcome.reply());
                } catch (RuntimeException failure) {
                    completion.completeExceptionally(failure);
                    statusFailure("Could not display the remote library result: " + failure.getMessage(), failure);
                }
            }, completion::completeExceptionally);
        } catch (IOException | RuntimeException failure) {
            completion.completeExceptionally(failure);
        }
        return completion;
    }

    RemoteWorkspaceHost beginRemoteWorkspace(RemoteAssetStore store, Path cache,
                                            java.util.concurrent.Executor workerExecutor) {
        if (!Platform.isFxApplicationThread() || remoteWorkspaceHost != null || preferences.usesHostSettings()) {
            throw new IllegalStateException("Only a standalone host can start an application-owned remote workspace.");
        }
        finishNudge();
        finishPlayerViewportDrag();
        commitTextEdit();
        if (remoteWorkspaceGestureInProgress()) {
            throw new IllegalStateException("Finish the current edit before starting remote hosting.");
        }
        lightingEngine.update(state.getProject());
        state.getProject().getViews().setPlayerFrozen(frozenPlayerProject != null);
        remoteViewStamp = remoteViewStamp();
        remoteCommitPending = false;
        remoteWorkspaceHost = new RemoteWorkspaceHost(() -> state.getProject(), () -> state.getProjectFile(),
                this::remoteProtectedTargets, this::applyRemoteWorkspaceCommit, store, cache,
                Platform::runLater, workerExecutor, this::status, () -> {
                    flushRemoteWorkspaceCommit();
                    return !remoteCommitPending && !state.isIoBusy() && !remoteModalShowing();
                }, (before, after) -> new LightingEngine().completeCommittedEdit(before, after));
        remoteWorkspaceHost.configureHistory(() -> new RemoteWorkspaceAuthority.History(editorHistory.version(),
                remoteHistoryEntry(editorHistory.peekUndo()), remoteHistoryEntry(editorHistory.peekRedo())), operation -> {
            applyingRemoteWorkspace = true;
            try {
                if (operation == RemoteWorkspaceAuthority.Operation.UNDO) {
                    editorHistory.undo();
                } else {
                    editorHistory.redo();
                }
            } finally {
                applyingRemoteWorkspace = false;
            }
        });
        remotePlayerHost = new RemotePlayerSession(() -> remoteWorkspaceHost.state().contextId(),
                this::capturePlayerOutput, this::localLaserPoint, this::receiveRemotePointer,
                request -> {
                    switch (request.action()) {
                        case WINDOW -> { if (request.enabled()) openPlayerWindow(); else closePlayerWindow(); }
                        case SCALE_TEST -> {
                            showScaleTestSquare = request.enabled();
                            if (scaleTestToggle != null) scaleTestToggle.setSelected(showScaleTestSquare);
                        }
                        case SCREEN -> {
                            preferences.putInt(PREF_PLAYER_SCREEN_INDEX, request.screenIndex());
                            refreshPlayerScreenSelector();
                        }
                    }
                    lastInputNanos = System.nanoTime();
                }, () -> !stopping && !state.isIoBusy() && !remoteModalShowing() && !draggingPlayerViewport);
        remoteWorkspaceHost.configurePlayer(remotePlayerHost);
        remoteHandoutHost = new RemoteHandoutSession(
                () -> handoutWindow == null
                        ? new HandoutWindow.Snapshot(List.of(), 0, false, false, null) : handoutWindow.snapshot(),
                snapshot -> {
                    if (snapshot.shown() && !playerOutputVisible()) {
                        throw new IllegalStateException("Open the host player window before showing handouts.");
                    }
                    ensureHandoutWindow(primaryStage);
                    handoutWindow.applySnapshot(snapshot);
                    lastInputNanos = System.nanoTime();
                }, new RemoteHandouts.Artwork(store, cache.resolve("handouts")),
                RecentHandouts.worker(), Platform::runLater, this::status);
        var existingRecents = handoutWindow == null ? null : handoutWindow.recentStore();
        Path handoutSettingsFile = preferences.getFile();
        remoteHandoutLibrary = new dmmt.remote.RemoteHandoutLibrary(
                existingRecents == null ? () -> RecentHandouts.open(handoutSettingsFile) : () -> existingRecents,
                store, cache.resolve("recent-handouts"));
        remoteHandoutHost.configureLibrary(remoteHandoutLibrary, () -> Tuning.HANDOUT_RECENT_MAX.get());
        remoteWorkspaceHost.configureHandouts(remoteHandoutHost);
        var saveHost = remoteWorkspaceHost;
        saveHost.configureOperations(new dmmt.remote.RemoteOperations(Platform::runLater));
        var tokens = new dmmt.remote.RemoteTokens(
                () -> tokenLibrary, store, cache.resolve("tokens"), workerExecutor, Platform::runLater,
                this::tokenDefinitionChanged);
        if (tokenBrowser != null) tokens.setLibraryChanged(tokenBrowser::refresh);
        saveHost.operations().register("tokens", tokens);
        var audio = new dmmt.remote.RemoteAudio(
                () -> Tuning.AUDIO_ENABLED.get() ? audioControls : null,
                store, cache.resolve("audio"), workerExecutor, Platform::runLater, this::status);
        audio.configureSettings(preferences);
        saveHost.operations().register("audio", audio);
        saveHost.operations().register("actorLights", new dmmt.remote.RemoteActorLights(
                () -> saveHost.state().contextId(), (lightId, expected, settings) -> {
                    finishNudge();
                    flushRemoteWorkspaceCommit();
                    if (stopping || state.isIoBusy() || remoteCommitPending || remoteWorkspaceGestureInProgress() || remoteModalShowing())
                        throw new IOException("The host is finishing an edit; wait and reopen the token menu.");
                    var token = equipmentLightToken(lightId);
                    if (token == null || !expected.equals(dmmt.online.Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                            state.getProject().getMap().getGrid().getPixelsPerCell())))
                        throw new IOException("The character light changed; reopen the token menu.");
                    setCharacterLight(lightId, settings, "Change character light");
                }));
        saveHost.operations().register("workspace", new dmmt.remote.RemoteOperations.Endpoint() {
            @Override public java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> query(
                    String action, com.fasterxml.jackson.databind.JsonNode payload) {
                if (!"state".equals(action)) return java.util.concurrent.CompletableFuture.failedFuture(
                        new IOException("Unknown host workspace query."));
                var state = saveHost.state();
                var value = dmmt.service.JsonMappers.create().createObjectNode();
                value.put("context", state.contextId().toString()).put("revision", state.revision())
                        .put("historyVersion", editorHistory.version())
                        .put("saved", DungeonMasterMapToolApplication.this.state.getProjectFile() != null).put("hasContent", hasContent(DungeonMasterMapToolApplication.this.state.getProject()));
                return java.util.concurrent.CompletableFuture.completedFuture(value);
            }
            @Override public java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> execute(
                    String action, com.fasterxml.jackson.databind.JsonNode payload) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IOException("Use an explicit host map operation."));
            }
        });
        remoteMapsHost = new dmmt.remote.RemoteMaps(
                () -> new dmmt.remote.RemoteMapCatalog.Source(mapLibrary, openMapFile(),
                        state.getProjectFile() == null ? "Unsaved new map" : currentSaveTarget().displayName(),
                        saveHost.state().contextId()),
                () -> new RecentMaps(preferences).snapshot(), store, workerExecutor, Platform::runLater,
                request -> executeRemoteMapRequest(request, store, cache.resolve("map-files")));
        saveHost.operations().register("maps", remoteMapsHost);
        saveHost.configureSaves(new RemoteSaves(saveHost::state,
                () -> new RemoteSaves.Target(state.getProjectFile() != null,
                        state.getProjectFile() == null ? "New map" : currentSaveTarget().displayName(),
                        mapLibrary.getRoot().toString()),
                () -> saveHost.ready() && !remoteWorkspaceGestureInProgress(),
                this::saveRemoteSnapshot, Platform::runLater));
        saveHost.configureMaps(new dmmt.remote.RemoteMapCatalog(
                () -> new dmmt.remote.RemoteMapCatalog.Source(mapLibrary, openMapFile(),
                        state.getProjectFile() == null ? "Unsaved new map" : currentSaveTarget().displayName(),
                        saveHost.state().contextId()),
                workerExecutor, Platform::runLater));
        return remoteWorkspaceHost;
    }

    private static RemoteWorkspaceAuthority.HistoryEntry remoteHistoryEntry(EditorHistory.Action action) {
        return action == null ? null : new RemoteWorkspaceAuthority.HistoryEntry(action.label(), action.origin());
    }

    void endRemoteWorkspace() {
        remoteMapsHost = null;
        remoteHandoutHost = null;
        remoteHandoutLibrary = null;
        remotePlayerHost = null;
        receiveRemotePointer(RemotePlayerSession.Pointer.empty(null));
        if (remoteWorkspaceHost != null) {
            remoteWorkspaceHost.close();
            remoteWorkspaceHost = null;
        }
        remoteCommitPending = false;
        remoteControlsPending = false;
        remoteViewStamp = null;
    }

    private void requestRemoteWorkspaceCommit() {
        if (remoteWorkspaceReplica != null) {
            requestReplicaCommit("Change workspace");
            return;
        }
        if (remoteWorkspaceHost == null || applyingRemoteWorkspace) {
            return;
        }
        remoteCommitPending = true;
        flushRemoteWorkspaceCommit();
        if (!remoteCommitPending) {
            return;
        }
        if (!remoteCommitScheduled) {
            remoteCommitScheduled = true;
            Platform.runLater(() -> {
                remoteCommitScheduled = false;
                flushRemoteWorkspaceCommit();
            });
        }
    }

    private void flushRemoteWorkspaceCommit() {
        if (remoteWorkspaceHost == null || !remoteCommitPending || applyingRemoteWorkspace
                || remoteWorkspaceGestureInProgress()) {
            return;
        }
        lightingEngine.update(state.getProject());
        remoteWorkspaceHost.committed();
        remoteCommitPending = false;
        remoteViewStamp = remoteViewStamp();
    }

    private void remoteWorkspaceFrameBoundary() {
        if (remoteWorkspaceHost == null || applyingRemoteWorkspace || remoteWorkspaceGestureInProgress()) {
            return;
        }
        if (!java.util.Objects.equals(remoteViewStamp, remoteViewStamp())) {
            remoteCommitPending = true;
        }
        flushRemoteWorkspaceCommit();
        if (remoteControlsPending) {
            remoteControlsPending = false;
            syncControlsFromProject();
        }
    }

    private RemoteViewStamp remoteViewStamp() {
        var view = state.getProject().getViews();
        var camera = view.getPlayerCamera();
        var mask = state.getProject().getFog().getMask();
        return new RemoteViewStamp(mask, mask == null ? 0 : mask.getVersion(), camera.getX(), camera.getY(),
                camera.getZoom(), view.getPlayerZoomStep(), remoteWorkspaceReplica == null
                ? frozenPlayerProject != null : view.isPlayerFrozen());
    }

    private record RemoteViewStamp(FogMask mask, long fogVersion, double x, double y, double zoom,
                                   double zoomStep, boolean frozen) {
    }

    private boolean remoteWorkspaceGestureInProgress() {
        return interactionInProgress() || draggingGroup || nudgeStartPositions != null || editingTextId != null
                || overlayStyleBefore != null
                || java.util.stream.Stream.of(ambientBrightnessSlider, lightTintSlider, brightCoreSlider,
                        weatherIntensitySlider, lightningIntervalSlider, playerZoomSlider, overlayAlphaSlider)
                .anyMatch(slider -> slider != null && slider.isValueChanging());
    }

    private boolean remoteModalShowing() {
        return javafx.stage.Window.getWindows().stream().anyMatch(window -> window.isShowing()
                && window instanceof Stage stage && stage.getModality() != javafx.stage.Modality.NONE);
    }

    private Set<String> remoteProtectedTargets() {
        Set<String> targets = new java.util.LinkedHashSet<>();
        if ((draggingToken || resizingToken || rotatingToken) && state.getSelectedTokenId() != null) {
            targets.add("tokens:" + state.getSelectedTokenId());
        }
        if ((draggingLayer || resizingLayer) && state.getSelectedLayer() != null) {
            targets.add("imageLayers:" + state.getSelectedLayer().getId());
        }
        if (draggingLight && state.getSelectedLight() != null) {
            targets.add("lights:" + state.getSelectedLight().getId());
            targets.add("fog:geometry");
        }
        if ((draggingOverlay || resizingOverlay || overlayStyleBefore != null) && state.getSelectedOverlayId() != null) {
            targets.add("overlays:" + state.getSelectedOverlayId());
            targets.add("fog:geometry");
        }
        if ((draggingText || resizingTextHandle >= 0) && state.getSelectedTextId() != null) {
            targets.add("textBoxes:" + state.getSelectedTextId());
        }
        if (editingTextId != null) {
            targets.add("textBoxes:" + editingTextId);
        }
        if (fogDragging) {
            targets.add("fog:geometry");
        }
        if (draggingPlayerViewport || (playerZoomSlider != null && playerZoomSlider.isValueChanging())) {
            targets.add("views:playerCamera");
            targets.add("views:playerZoomStep");
        }
        if (draggingGroup && groupStartPositions != null) {
            groupStartPositions.keySet().forEach(key -> addRemoteMovementTarget(targets, key));
        }
        if (nudgeStartPositions != null) {
            nudgeStartPositions.keySet().forEach(key -> addRemoteMovementTarget(targets, key));
        }
        protectRemoteSlider(targets, ambientBrightnessSlider, "lighting:ambientBrightness");
        protectRemoteSlider(targets, lightTintSlider, "lighting:lightTint");
        protectRemoteSlider(targets, brightCoreSlider, "lighting:brightCore");
        protectRemoteSlider(targets, weatherIntensitySlider, "project:weather");
        protectRemoteSlider(targets, lightningIntervalSlider, "project:weather");
        if (targets.contains("fog:geometry")) {
            targets.add("fog:enabled");
            targets.add("fog:maskResolution");
        }
        return targets;
    }

    private static void protectRemoteSlider(Set<String> targets, Slider slider, String target) {
        if (slider != null && slider.isValueChanging()) {
            targets.add(target);
        }
    }

    private static void addRemoteMovementTarget(Set<String> targets, String key) {
        String[] parts = key.split(":", 2);
        String group = switch (parts[0]) {
            case "token" -> "tokens";
            case "layer" -> "imageLayers";
            case "light" -> "lights";
            case "overlay" -> "overlays";
            case "text" -> "textBoxes";
            default -> throw new IllegalArgumentException("Unknown editor movement target.");
        };
        targets.add(group + ":" + parts[1]);
        if (group.equals("lights") || group.equals("overlays")) {
            targets.add("fog:geometry");
        }
    }

    private void applyRemoteWorkspaceCommit(RemoteWorkspaceAuthority.Commit commit) {
        applyingRemoteWorkspace = true;
        try {
            applyRemoteWorkspaceState(commit.after(), commit.targets());
            editorHistory.push(new EditorHistory.Action("Remote: " + commit.label(),
                    () -> applyRemoteWorkspaceState(commit.after(), commit.targets()),
                    () -> applyRemoteWorkspaceState(commit.before(), commit.targets()), commit.origin()));
        } finally {
            applyingRemoteWorkspace = false;
        }
    }

    private void applyRemoteWorkspaceState(DmProject state, Set<String> targets) {
        DmProject freezeSnapshot = null;
        boolean freezeChanged = targets.contains("views:playerFrozen")
                && state.getViews().isPlayerFrozen() != (frozenPlayerProject != null);
        if (freezeChanged && state.getViews().isPlayerFrozen()) {
            try {
                freezeSnapshot = projectService.copy(state);
            } catch (IOException failure) {
                throw new IllegalArgumentException("Could not prepare the frozen player output.", failure);
            }
        }
        RemoteProjectChanges.apply(this.state.getProject(), state, targets);
        if (freezeChanged) {
            if (freezeSnapshot == null) {
                setPlayerFrozen(false);
            } else {
                frozenPlayerProject = freezeSnapshot;
                frozenPlayerProjectFile = this.state.getProjectFile();
                frozenPlayerCamera = copyCamera(state.getViews().getPlayerCamera());
                playerRenderer.setWeatherFrozen(true);
                playerLightingEngine.reset();
                updatePlayerOutputStatus();
            }
        }
        if (targets.stream().anyMatch(target -> target.startsWith("fog:") || target.startsWith("fogBits:"))) {
            lightingEngine.acceptCommittedState(this.state.getProject());
        }
        roomBarrier = null;
        roomPreview = null;
        this.state.setSelectedLayer(this.state.getSelectedLayer() == null ? null : findLayerById(this.state.getSelectedLayer().getId()));
        this.state.setSelectedLight(this.state.getSelectedLight() == null ? null : findLightById(this.state.getSelectedLight().getId()));
        if (findToken(this.state.getSelectedTokenId()) == null) {
            this.state.setSelectedTokenId(null);
        }
        if (findOverlay(this.state.getSelectedOverlayId()) == null) {
            this.state.setSelectedOverlayId(null);
        }
        if (findTextBox(this.state.getSelectedTextId()) == null) {
            this.state.setSelectedTextId(null);
        }
        this.state.getGroupKeys().removeIf(key -> groupPosition(key) == null);
        renderer.invalidatePlayerLayerCaches();
        playerRenderer.invalidatePlayerLayerCaches();
        if (remoteWorkspaceGestureInProgress()) {
            remoteControlsPending = true;
        } else {
            syncControlsFromProject();
        }
        remoteViewStamp = remoteViewStamp();
    }

    /** Ends gestures that must not straddle an undo or redo step. */
    private void finishGesturesForHistory() {
        if (state.getActiveTool() == EditorTool.WALL_DRAW) {
            draftWall = null;
        }
        finishNudge();
        finishPlayerViewportDrag();
        commitTextEdit();
    }

    private void changeRemoteHistory(RemoteWorkspaceAuthority.Operation operation) {
        finishGesturesForHistory();
        if (!remoteEditsReady() || remoteWorkspaceGestureInProgress()) {
            status("Finish the current edit and wait for host confirmation before changing shared history.");
            return;
        }
        var history = remoteWorkspaceReplica.accepted().history();
        var entry = operation == RemoteWorkspaceAuthority.Operation.UNDO ? history.undo() : history.redo();
        if (entry == null) {
            status(operation == RemoteWorkspaceAuthority.Operation.UNDO ? "Nothing to undo." : "Nothing to redo.");
            return;
        }
        remoteWorkspaceReplica.history(operation);
    }

    private DmProject.ImageLayer findLayerById(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getImageLayers().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    private DmProject.LightSource findLightById(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getLighting().getLights().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    private DmProject.LightSource findAnyLightById(String id) {
        DmProject.LightSource free = findLightById(id);
        if (free != null || id == null) {
            return free;
        }
        return state.getProject().effectiveLights().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    private DmProject.LightSource pickNearestLight(double x, double y, double maxDistance) {
        DmProject.LightSource nearest = null;
        double best = maxDistance;
        for (DmProject.LightSource light : state.getProject().getLighting().getLights()) {
            double d = distance(x, y, light.getX(), light.getY());
            if (d < best) {
                best = d;
                nearest = light;
            }
        }
        return nearest;
    }

    private void applyLayerBounds(String layerId, double x, double y, double width, double height) {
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

    private void setInteractableState(String interactableId, String state) {
        for (DmProject.Interactable interactable : this.state.getProject().getInteractables()) {
            if (interactableId.equals(interactable.getId())) {
                interactable.setState(state);
                return;
            }
        }
    }

    private DmProject.ImageLayer cloneLayer(DmProject.ImageLayer source) {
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

    private static DmProject.LightSource cloneLight(DmProject.LightSource source) {
        return DmProject.LightSource.builder()
                .id(source.getId())
                .x(source.getX())
                .y(source.getY())
                .range(source.getRange())
                .color(source.getColor())
                .intensity(source.getIntensity())
                .castsShadows(source.isCastsShadows())
                .enabled(source.isEnabled())
                .revealMode(source.getRevealMode())
                .flicker(DmProject.Flicker.builder()
                        .enabled(source.getFlicker() != null && source.getFlicker().isEnabled())
                        .strength(source.getFlicker() != null ? source.getFlicker().getStrength() : Tuning.LIGHT_DEFAULT_FLICKER.get())
                        .speed(source.getFlicker() != null ? source.getFlicker().getSpeed() : Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get())
                        .build())
                .build();
    }

    private boolean same(double a, double b) {
        return Math.abs(a - b) < 0.00001;
    }

    private DmProject.CameraState getEffectivePlayerCamera() {
        if (frozenPlayerProject == null || frozenPlayerCamera == null) {
            return state.getProject().getViews().getPlayerCamera();
        }
        return frozenPlayerCamera;
    }

    private DmProject.CameraState copyCamera(DmProject.CameraState source) {
        return DmProject.CameraState.builder()
                .x(source.getX())
                .y(source.getY())
                .zoom(source.getZoom())
                .build();
    }

}
