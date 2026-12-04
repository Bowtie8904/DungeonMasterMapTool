package dmmt;

import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorHistory;
import dmmt.app.BackgroundRunner;
import dmmt.api.LocalApiServer;
import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.remote.RemoteSaves;
import dmmt.remote.RemoteSaveLink;
import dmmt.service.FogService;
import dmmt.service.MapLibraryService;
import dmmt.service.MultiLevelService;
import dmmt.service.ProjectService;
import dmmt.ui.Dialogs;
import dmmt.ui.MapBrowser;
import dmmt.ui.MapLocationDialog;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import dmmt.render.ImagePyramidStore;
import dmmt.service.AdjacentLevelPrefetch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import dmmt.ui.RemoteDirectoryWindow;
import java.util.HashMap;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.ProgressIndicator;

/**
 * The open map's session: new, open, save (local and remote), autosave, unsaved-change tracking, switching maps
 * and levels, adding image layers and prefetching adjacent levels.
 * <p>Runs on the JavaFX application thread; file work goes through {@code runInBackground}, which sets
 * {@code EditorState#isIoBusy()} while it runs.
 */
final class MapSessionController {
    private final EditorState state;
    private final EditorHistory history;
    private final BackgroundRunner background;
    private final ProjectService projectService;
    private final StatusReporter reporter;
    private final SessionContext.Workspace workspace;
    private final RemoteHostSaving remoteSave;
    private final PlayerWindowController playerWindow;
    private final DmMapView mapView;
    private final TextEditing textEditing;
    private final GroupSelection groupSelection;
    private final ImageLayerEditing imageLayers;
    private final Host host;
    /** Covers the map while a map loads; created on first use. */
    StackPane loadingOverlay;
    AdjacentLevelPrefetch<ImagePyramidStore.PreparedImages> adjacentPrefetch;
    long prefetchGeneration;
    String savedFingerprint;
    /** What the map session needs from the rest of the application. */
    interface Host {
        /** A local API request is running, so problems go to the caller instead of dialogs. */
        boolean apiActionRunning();

        /** The application is closing. */
        boolean stopping();

        /** Sends the DM Link client's pending map edits to the host. */
        void requestRemoteCommit();

        /** Tells DM Link clients that the map catalog changed. */
        void invalidateRemoteMaps();

        /** The text the status bar shows now. */
        String statusText();

        /** Updates the character lights of actor tokens on a newly loaded map from Online Play. */
        void refreshEquipmentLights(DmProject loaded) throws IOException;

        void updateLevelSwitcher();

        /** Drops the cached level thumbnails. */
        void clearLevelPreviews();

        /** See {@link OnlineMapCoordinator#prepareOnlineMapSwitch}. */
        void prepareOnlineMapSwitch(DmProject next, Path file, LevelContext level) throws IOException;

        /** Forgets the parked players' map that holds {@code project}, after a failed switch. */
        void forgetParkedOnlineMap(DmProject project);

        /** See {@link OnlineMapCoordinator#reportOnlineMapFailure}. */
        void reportOnlineMapFailure(String header, Throwable failure);

        /** The map area, which holds the loading overlay. */
        StackPane mapCenter();
    }

    MapSessionController(SessionContext context, RemoteHostSaving remoteSave, PlayerWindowController playerWindow,
                         DmMapView mapView, TextEditing textEditing, GroupSelection groupSelection,
                         ImageLayerEditing imageLayers, Host host) {
        this.state = context.state();
        this.history = context.history();
        this.background = context.background();
        this.projectService = context.projectService();
        this.reporter = context.reporter();
        this.workspace = context.workspace();
        this.remoteSave = remoteSave;
        this.playerWindow = playerWindow;
        this.mapView = mapView;
        this.textEditing = textEditing;
        this.groupSelection = groupSelection;
        this.imageLayers = imageLayers;
        this.host = host;
    }

    DmProject freshProject() {
        DmProject fresh = DmProject.builder().build();
        fresh.getMap().setSourceType("custom");
        return fresh;
    }

    boolean hasContent(DmProject candidate) {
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
    void leaveCurrentMap(Runnable next) {
        if (state.getProjectFile() != null) {
            saveCurrentThen(next);
            return;
        }
        if (!hasContent(state.getProject())) {
            next.run();
            return;
        }
        switch (Dialogs.askSaveChanges(workspace.stage(), "Save the new map first?",
                "This map has not been saved yet. Save it to your map library before leaving it?")) {
            case SAVE -> saveNewMap(next);
            case DISCARD -> next.run();
            case CANCEL -> {
            }
        }
    }

    void handleNewMap() {
        if (workspace.remoteReplica()) {
            workspace.mapBrowser().remoteNewMap();
            return;
        }
        leaveCurrentMap(() -> {
            workspace.switchProject(freshProject(), null);
            reporter.status("New empty map. Drop images onto it to build it, then save with Ctrl+S.");
        });
    }

    void handleNewMapIn(Path folder) {
        if (workspace.remoteReplica()) {
            workspace.mapBrowser().remoteNewMap();
            return;
        }
        String folderName = folder.equals(workspace.mapLibrary().getRoot()) ? "Library" : folder.getFileName().toString();
        Optional<String> name = Dialogs.askText(workspace.stage(), "New map", "Create an empty map in \"" + folderName + "\"",
                MaterialDesignM.MAP_PLUS, "Create", "New map", text -> {
                    try {
                        workspace.mapLibrary().newMapFile(folder, text);
                        return null;
                    } catch (IOException ex) {
                        return ex.getMessage();
                    }
                });
        if (name.isEmpty()) {
            return;
        }
        leaveCurrentMap(() -> background.run("Creating map...", "Could not create the map: ", () -> {
            Path file = workspace.mapLibrary().newMapFile(folder, name.get());
            DmProject fresh = freshProject();
            new FogService().ensureMask(fresh);
            projectService.save(file, fresh);
            return new LoadedProject(fresh, file);
        }, loaded -> {
            workspace.switchProject(loaded.project(), loaded.file());
            workspace.mapBrowser().refresh();
            workspace.mapBrowser().select(loaded.file());
            reporter.status("Created " + MapBrowser.displayName(loaded.file()) + ". Drop images onto it to build the map.");
        }));
    }

    void openMapFromLibrary(Path file) {
        Path open = openMapFile();
        if (open != null && file.toAbsolutePath().normalize().equals(open.toAbsolutePath().normalize())) {
            reporter.status("That map is already open.");
            return;
        }
        if (host.apiActionRunning()) {
            textEditing.commitTextEdit();
            if (state.getProjectFile() == null && hasContent(state.getProject())) {
                throw new LocalApiServer.ApiException(409, "Save the new map before switching via the API.");
            }
        }
        if (state.getProjectFile() == null && hasContent(state.getProject())) {
            switch (Dialogs.askSaveChanges(workspace.stage(), "Save the new map first?",
                    "This map has not been saved yet. Save it to your map library before opening another one?")) {
                case SAVE -> saveNewMap(() -> switchToMap(file));
                case DISCARD -> switchToMap(file);
                case CANCEL -> {
                }
            }
            return;
        }
        switchToMap(file);
        if (host.apiActionRunning() && !state.isIoBusy()) {
            throw new LocalApiServer.ApiException(500, "Map switch could not be started; see the DM status bar.");
        }
    }

    void handleSave() {
        groupSelection.finishNudge();
        if (workspace.remoteReplica()) {
            textEditing.commitTextEdit();
            remoteSave.save();
            return;
        }
        if (state.getProjectFile() == null) {
            saveNewMap(null);
        } else {
            saveCurrentThen(null);
        }
    }

    CompletableFuture<String> saveRemoteSnapshot(RemoteSaves.Request request) {
        var completion = new CompletableFuture<String>();
        if (state.isIoBusy() || host.stopping() || workspace.remoteReplica()) {
            return CompletableFuture.failedFuture(new IOException("The host cannot start a save now."));
        }
        SaveTarget existing = currentSaveTarget();
        DmProject savedProject = state.getProject();
        long version = history.version();
        DmProject snapshot;
        try {
            snapshot = projectService.copy(state.getProject());
        } catch (IOException failure) {
            reporter.statusFailure("Save failed: " + failure.getMessage(), failure);
            return CompletableFuture.failedFuture(failure);
        }
        var library = workspace.mapLibrary();
        var service = projectService;
        var originalLayerPaths = new HashMap<String, String>();
        for (var layer : snapshot.getImageLayers()) originalLayerPaths.put(layer.getId(), layer.getPath());
        String originalMapPath = snapshot.getMap() == null ? null : snapshot.getMap().getImagePath();
        background.run("Saving remote request on host...", "Save failed: ", () -> {
            SaveTarget destination = existing;
            if (destination == null) {
                Path folder = Path.of(request.folder());
                if (!folder.isAbsolute() || !Files.isDirectory(folder)) {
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
                        var live = imageLayers.findLayerById(layer.getId());
                        if (live != null && Objects.equals(live.getPath(), originalLayerPaths.get(layer.getId()))) {
                            live.setPath(layer.getPath());
                        }
                    }
                    if (state.getProject().getMap() != null && snapshot.getMap() != null
                            && Objects.equals(state.getProject().getMap().getImagePath(), originalMapPath)) {
                        state.getProject().getMap().setImagePath(snapshot.getMap().getImagePath());
                    }
                    host.requestRemoteCommit();
                    markSaved(snapshot, version);
                    updateWindowTitle();
                }
                if (workspace.mapBrowser() != null) {
                    if (existing == null) {
                        workspace.mapBrowser().refresh();
                        workspace.mapBrowser().select(saved.file());
                    } else {
                        workspace.mapBrowser().invalidateThumbnails();
                    }
                }
                String message = "Saved " + saved.displayName() + " on host A."
                        + (state.getProject() == savedProject && history.version() != version ? " Newer edits remain unsaved." : "");
                reporter.status(message);
                completion.complete(message);
            } catch (RuntimeException failure) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,
                        "Map persisted but host save reconciliation failed.", failure);
                reporter.status("Map persisted, but host reconciliation failed; inspect the saved map before retrying.");
                completion.completeExceptionally(failure);
            }
        }, completion::completeExceptionally);
        return completion;
    }

    void saveCurrentThen(Runnable next) {
        SaveTarget target = currentSaveTarget();
        DmProject savedProject = state.getProject();
        DmProject snapshot;
        long version = history.version();
        try {
            snapshot = projectService.copy(state.getProject());
        } catch (IOException ex) {
            reporter.statusFailure("Save failed: " + ex.getMessage(), ex);
            return;
        }
        background.run("Saving...", "Save failed: ", () -> {
            saveTo(target, snapshot);
            return target;
        }, saved -> {
            if (state.getProject() == savedProject) {
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
            }
            workspace.mapBrowser().invalidateThumbnails();
            reporter.status("Saved " + saved.displayName() + ".");
            if (next != null) {
                next.run();
            }
        });
    }

    /** Where the open map is saved: a plain map file, or a level of a multilevel map. */
    record SaveTarget(Path file, Path manifest, String levelId) {
        String displayName() {
            return MapBrowser.displayName(manifest != null ? manifest : file);
        }
    }

    SaveTarget currentSaveTarget() {
        return state.getProjectFile() == null ? null : new SaveTarget(state.getProjectFile(), state.getMultiLevelFile(), state.getCurrentLevelId());
    }

    /** Blocking save (background thread); a level also stores the shared settings of its multilevel map. */
    void saveTo(SaveTarget target, DmProject snapshot) throws IOException {
        saveTo(target, snapshot, workspace.mapLibrary(), projectService);
    }

    static void saveTo(SaveTarget target, DmProject snapshot,
                               MapLibraryService library, ProjectService service) throws IOException {
        if (target.manifest() != null) {
            library.multiLevels().saveLevel(target.manifest(), target.levelId(), snapshot);
        } else {
            service.save(target.file(), snapshot);
        }
    }

    /** The open map as the library knows it: the multilevel map's manifest, else the map file. */
    Path openMapFile() {
        return state.getMultiLevelFile() != null ? state.getMultiLevelFile() : state.getProjectFile();
    }

    MultiLevelManifest.Level currentLevel() {
        return state.getMultiLevelManifest() == null ? null : state.getMultiLevelManifest().findLevel(state.getCurrentLevelId());
    }

    String fingerprintOrNull(DmProject candidate) {
        try {
            return projectService.fingerprint(candidate);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    /** Records the just-saved state; edits made while the save ran keep the map dirty. */
    void markSaved(DmProject snapshot, long versionAtSnapshot) {
        host.invalidateRemoteMaps();
        savedFingerprint = fingerprintOrNull(history.version() == versionAtSnapshot ? state.getProject() : snapshot);
    }

    boolean hasUnsavedChanges() {
        if (state.getProjectFile() == null || state.getProject() == null) {
            return false;
        }
        String current = fingerprintOrNull(state.getProject());
        return current != null && !current.equals(savedFingerprint);
    }

    /** Saving a new map asks for a name and a folder inside the map library. */
    void saveNewMap(Runnable next) {
        Optional<MapLocationDialog.Selection> selection = MapLocationDialog.show(workspace.stage(), workspace.mapLibrary(), "Save map",
                MaterialDesignC.CONTENT_SAVE_OUTLINE, "Save", "New map", workspace.mapBrowser().selectedFolder());
        if (selection.isEmpty()) {
            return;
        }
        Path target;
        DmProject snapshot;
        try {
            target = workspace.mapLibrary().newMapFile(selection.get().folder(), selection.get().name());
            snapshot = projectService.copy(state.getProject());
        } catch (IOException ex) {
            Dialogs.error(workspace.stage(), "Could not save the map", ex.getMessage());
            return;
        }
        DmProject savedProject = state.getProject();
        long version = history.version();
        background.run("Saving...", "Save failed: ", () -> {
            projectService.save(target, snapshot);
            return target;
        }, saved -> {
            if (state.getProject() == savedProject) {
                state.setProjectFile(saved);
                adoptCopiedAssetPaths(snapshot);
                markSaved(snapshot, version);
                updateWindowTitle();
            }
            workspace.mapBrowser().refresh();
            workspace.mapBrowser().select(saved);
            reporter.status("Saved " + MapBrowser.displayName(saved) + " to the map library.");
            if (next != null) {
                next.run();
            }
        });
    }

    record LibraryOutcome(MapLibraryService.Result result, Path openMapMovedTo, DmProject reloadedOpenMap,
                                  Path manifestMovedTo) {
    }

    /**
     * Runs a map library operation (move, rename, copy, delete, ...). If it touches the open map, the map is saved
     * first and its file reference is updated afterwards.
     */
    void runLibraryOperation(String busyMessage, Path affectedPath, MapBrowser.LibraryOperation operation,
                                     Consumer<MapLibraryService.Result> onDone) {
        if (workspace.onlineRunning()) {
            reporter.status("Stop Online Play before changing the map library.");
            return;
        }
        Path openFile = state.getProjectFile() == null ? null : state.getProjectFile().toAbsolutePath().normalize();
        Path openManifest = state.getMultiLevelFile() == null ? null : state.getMultiLevelFile().toAbsolutePath().normalize();
        SaveTarget saveTarget = currentSaveTarget();
        boolean touchesOpenMap = openFile != null && affectedPath != null
                && openFile.startsWith(affectedPath.toAbsolutePath().normalize());
        DmProject savedProject = state.getProject();
        long version = history.version();
        DmProject snapshot = null;
        if (touchesOpenMap) {
            try {
                snapshot = projectService.copy(state.getProject());
            } catch (IOException ex) {
                reporter.statusFailure("Could not save the open map: " + ex.getMessage(), ex);
                return;
            }
        }
        DmProject toSave = snapshot;
        if (touchesOpenMap && adjacentPrefetch != null) {
            prefetchGeneration++;
            adjacentPrefetch.clear();
        }
        background.run(busyMessage, "Library operation failed: ", () -> {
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
                    workspace.switchProject(freshProject(), null);
                    reporter.status("The open map was deleted.");
                }
            }
            if (playerWindow.frozenPlayerProjectFile != null) {
                Path frozenMoved = movedLocation(outcome.result(), playerWindow.frozenPlayerProjectFile.toAbsolutePath().normalize());
                if (frozenMoved != null) {
                    playerWindow.frozenPlayerProjectFile = frozenMoved;
                }
            }
            onDone.accept(outcome.result());
            host.invalidateRemoteMaps();
            workspace.mapBrowser().updateCurrentMap();
            updateWindowTitle();
            if (touchesOpenMap) {
                scheduleAdjacentPrefetch();
            }
            if (host.statusText().equals(busyMessage)) {
                reporter.status("Done.");
            }
        }, ex -> {
            Dialogs.error(workspace.stage(), "That did not work", ex.getMessage());
            workspace.mapBrowser().refresh();
            if (touchesOpenMap) {
                scheduleAdjacentPrefetch();
            }
        });
    }

    static Path movedLocation(MapLibraryService.Result result, Path file) {
        for (Map.Entry<Path, Path> entry : result.movedMaps().entrySet()) {
            if (entry.getKey().toAbsolutePath().normalize().equals(file)) {
                return entry.getValue();
            }
        }
        return null;
    }

    void updateWindowTitle() {
        if (workspace.stage() != null) {
            String name;
            if (state.getProjectFile() == null) {
                name = "Unsaved new map";
            } else if (state.getMultiLevelFile() != null) {
                MultiLevelManifest.Level level = currentLevel();
                name = MapBrowser.displayName(state.getMultiLevelFile()) + (level == null ? "" : " — " + level.getName());
            } else {
                name = MapBrowser.displayName(state.getProjectFile());
            }
            workspace.stage().setTitle("Dungeon Master Map Tool — " + name);
        }
    }

    /** After a save the snapshot points at the copies inside the project folder; the live project should too. */
    void adoptCopiedAssetPaths(DmProject saved) {
        if (saved == null) {
            return;
        }
        for (DmProject.ImageLayer savedLayer : saved.getImageLayers()) {
            DmProject.ImageLayer live = imageLayers.findLayerById(savedLayer.getId());
            if (live != null) {
                live.setPath(savedLayer.getPath());
            }
        }
        if (saved.getMap() != null && saved.getMap().getImagePath() != null) {
            state.getProject().getMap().setImagePath(saved.getMap().getImagePath());
        }
        host.requestRemoteCommit();
    }

    record LoadedProject(DmProject project, Path file, LevelContext level,
                                 ImagePyramidStore.PreparedImages images) {
        LoadedProject(DmProject project, Path file) {
            this(project, file, null, null);
        }

        LoadedProject(DmProject project, Path file, LevelContext level) {
            this(project, file, level, null);
        }
    }

    LoadedProject prepareLoadedProject(DmProject loaded, Path file, LevelContext level,
                                               ImagePyramidStore.Viewport dm, ImagePyramidStore.Viewport player)
            throws IOException {
        host.refreshEquipmentLights(loaded);
        centerUnsetCameras(loaded);
        ImagePyramidStore.PreparedImages images = ImagePyramidStore.shared().prepareProject(
                loaded, file, dm, player, false, () -> false);
        return new LoadedProject(loaded, file, level, images);
    }

    /** The multilevel map a loaded level belongs to. */
    record LevelContext(Path manifestFile, MultiLevelManifest manifest, String levelId) {
        static LevelContext of(Path manifestFile, MultiLevelService.LoadedLevel loaded) {
            return new LevelContext(manifestFile.toAbsolutePath().normalize(), loaded.manifest(), loaded.level().getId());
        }
    }

    void switchToMap(Path file) {
        switchToMap(file, null);
    }

    /**
     * Saves the open map and opens {@code file}. For a multilevel map {@code levelId} picks the level ({@code null}:
     * the level opened last, else the lowest one).
     */
    void switchToMap(Path file, String levelId) {
        switchToMapAsync(file, levelId);
    }

    CompletableFuture<Void> switchToMapAsync(Path file, String levelId) {
        var completion = new CompletableFuture<Void>();
        if (workspace.remoteReplica()) {
            return CompletableFuture.failedFuture(new IOException("Use the host map browser to switch remote maps."));
        }
        Path target = file.toAbsolutePath().normalize();
        boolean multiLevel = MultiLevelService.isMultiLevelFile(target);
        if (alreadyOpen(target, multiLevel, levelId)) {
            return CompletableFuture.completedFuture(null);
        }
        SaveTarget current = currentSaveTarget();
        DmProject snapshot;
        try {
            snapshot = current == null ? null : projectService.copy(state.getProject());
        } catch (IOException ex) {
            reporter.statusFailure("Could not switch map: " + ex.getMessage(), ex);
            return CompletableFuture.failedFuture(ex);
        }
        if (state.isIoBusy()) {
            reporter.status("Still working on the previous file operation.");
            host.updateLevelSwitcher();
            return CompletableFuture.failedFuture(new IOException("The host is finishing another file operation."));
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
        host.clearLevelPreviews();
        ImagePyramidStore.Viewport dmViewport = imageViewport(mapView.dmBaseCanvas);
        ImagePyramidStore.Viewport playerViewport = imageViewport(playerWindow.playerBaseCanvas);
        String loadingName = wanted != null ? wanted.getName() : MapBrowser.displayName(file);
        setMapLoading(true, "Loading " + loadingName + "...");
        background.run(sameMultiLevel ? "Switching level..." : "Loading map...", "Could not switch map: ", () -> {
            if (snapshot != null) {
                saveTo(current, snapshot);
            }
            return loadForSwitch(file, target, levelId, multiLevel, prefetched, dmViewport, playerViewport);
        }, loaded -> showSwitchedMap(loaded, file, multiLevel, sameMultiLevel, completion), ex -> {
            setMapLoading(false, null);
            host.updateLevelSwitcher();
            scheduleAdjacentPrefetch();
            completion.completeExceptionally(ex);
        });
        return completion;
    }

    /** True, with a status message, when the map or the level asked for is the open one. */
    private boolean alreadyOpen(Path target, boolean multiLevel, String levelId) {
        if (multiLevel) {
            if (state.getMultiLevelFile() != null && target.equals(state.getMultiLevelFile().toAbsolutePath().normalize())
                    && (levelId == null || levelId.equals(state.getCurrentLevelId()))) {
                reporter.status("That level is already open.");
                return true;
            }
        } else if (state.getProjectFile() != null && target.equals(state.getProjectFile().toAbsolutePath().normalize())) {
            reporter.status("That map is already open.");
            return true;
        }
        return false;
    }

    /**
     * Background part of a switch: loads the map or level and prepares its images, reusing images prefetched for an
     * adjacent level when they still match.
     */
    private LoadedProject loadForSwitch(Path file, Path target, String levelId, boolean multiLevel,
                                        ImagePyramidStore.PreparedImages prefetched,
                                        ImagePyramidStore.Viewport dmViewport, ImagePyramidStore.Viewport playerViewport)
            throws IOException {
        if (multiLevel) {
            MultiLevelService.LoadedLevel loaded = workspace.mapLibrary().multiLevels().loadLevelForPreparation(target, levelId);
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
    }

    /** Opens the loaded map once online players are settled; a failure keeps the previous map. */
    private void showSwitchedMap(LoadedProject loaded, Path file, boolean multiLevel, boolean sameMultiLevel,
                                 CompletableFuture<Void> completion) {
        try {
            host.prepareOnlineMapSwitch(loaded.project(), loaded.file(), loaded.level());
            if (loaded.level() != null) {
                LevelContext context = loaded.level();
                var level = context.manifest().findLevel(context.levelId());
                workspace.mapLibrary().multiLevels().activateLevel(context.manifestFile(),
                        new MultiLevelService.LoadedLevel(context.manifest(), level, loaded.file(), loaded.project()));
            }
            ImagePyramidStore.shared().adopt(loaded.images());
            workspace.switchProject(loaded.project(), loaded.file(), loaded.level());
            String frozenNote = playerWindow.frozenPlayerProject != null
                    ? ". Player view is still frozen on the previous " + (sameMultiLevel ? "level." : "map.") : ".";
            if (sameMultiLevel) {
                MultiLevelManifest.Level level = currentLevel();
                reporter.status("Switched to " + (level == null ? "level" : level.getName()) + frozenNote);
            } else {
                reporter.status("Switched to " + MapBrowser.displayName(file) + frozenNote);
            }
            if (multiLevel) {
                workspace.mapBrowser().invalidateThumbnails();
            }
            completion.complete(null);
        } catch (IOException | RuntimeException failure) {
            host.forgetParkedOnlineMap(state.getProject());
            completion.completeExceptionally(failure);
            host.reportOnlineMapFailure("Could not display the map", failure);
        } finally {
            setMapLoading(false, null);
        }
    }

    static ImagePyramidStore.Viewport imageViewport(Canvas canvas) {
        if (canvas == null) {
            return null;
        }
        var window = canvas.getScene() == null ? null : canvas.getScene().getWindow();
        double scale = window == null ? 1 : Math.max(window.getOutputScaleX(), window.getOutputScaleY());
        return new ImagePyramidStore.Viewport(canvas.getWidth(), canvas.getHeight(), Math.max(1, scale));
    }

    void scheduleAdjacentPrefetch() {
        long generation = ++prefetchGeneration;
        if (adjacentPrefetch != null) {
            adjacentPrefetch.close();
            adjacentPrefetch = null;
        }
        if (host.stopping() || state.getMultiLevelFile() == null || state.getMultiLevelManifest() == null) {
            return;
        }
        Path manifestFile = state.getMultiLevelFile();
        List<MultiLevelManifest.Level> levels = List.copyOf(state.getMultiLevelManifest().getLevels());
        DmProject expectedProject = state.getProject();
        ImagePyramidStore.Viewport dm = imageViewport(mapView.dmBaseCanvas);
        ImagePyramidStore.Viewport player = imageViewport(playerWindow.playerBaseCanvas);
        adjacentPrefetch = new AdjacentLevelPrefetch<>((file, cancelled) -> {
            String id = levels.stream().filter(level -> MultiLevelService.levelFile(manifestFile, level).equals(file))
                    .map(MultiLevelManifest.Level::getId).findFirst().orElseThrow();
            DmProject floor = workspace.mapLibrary().multiLevels().loadLevelForPreparation(manifestFile, id).project();
            centerUnsetCameras(floor);
            return ImagePyramidStore.shared().prepareProject(floor, file, dm, player, true, cancelled);
        }, (file, failure) -> Platform.runLater(() -> {
            if (generation == prefetchGeneration && state.getProject() == expectedProject) {
                reporter.statusFailure("Could not prepare adjacent level " + MapBrowser.displayName(file) + ": " + failure.getMessage(), failure);
            }
        }));
        adjacentPrefetch.update(AdjacentLevelPrefetch.adjacentFiles(state.getMultiLevelFile(), state.getMultiLevelManifest(), state.getCurrentLevelId()));
    }

    /** Cameras still at the origin have never been positioned, so start them at the middle of the map. */
    void centerUnsetCameras(DmProject target) {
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

    /** Shows or hides a spinner over the DM canvas while a map is being switched. */
    void setMapLoading(boolean loading, String message) {
        if (loadingOverlay == null) {
            ProgressIndicator spinner = new ProgressIndicator();
            spinner.setPrefSize(56, 56);
            Label label = new Label();
            label.setStyle("-fx-text-fill: white; -fx-font-size: 14px;");
            VBox box = new VBox(12, spinner, label);
            box.setAlignment(Pos.CENTER);
            loadingOverlay = new StackPane(box);
            loadingOverlay.setStyle("-fx-background-color: rgba(0, 0, 0, 0.55);");
            loadingOverlay.setVisible(false);
            loadingOverlay.setUserData(label);
            host.mapCenter().getChildren().add(loadingOverlay);
        }
        if (loading) {
            ((Label) loadingOverlay.getUserData()).setText(message);
        }
        loadingOverlay.setVisible(loading);
        loadingOverlay.toFront();
    }
}
