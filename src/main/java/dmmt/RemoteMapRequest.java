package dmmt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteMapFiles;
import dmmt.remote.RemoteMaps;
import dmmt.render.ImagePyramidStore;
import dmmt.service.BatchImportService;
import dmmt.service.FogService;
import dmmt.service.JsonMappers;
import dmmt.service.MapExportService;
import dmmt.service.MapLibraryService;
import dmmt.service.ProjectService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * One map library request from a remote client to the host: open, create, import, export or change library entries.
 * The open map is saved first when the request leaves it or touches its files; afterwards the host follows its open
 * map to where it moved, or opens what the request created.
 * <p>Created and finished on the JavaFX application thread; the library work runs through the background runner.
 */
final class RemoteMapRequest {
    private static final Set<String> LEAVING_ACTIONS = Set.of("new", "open", "openLevel", "import", "importMultiLevel");
    private final DungeonMasterMapToolApplication app;
    private final RemoteMaps.Request request;
    private final RemoteAssetStore store;
    private final Path cache;
    private final CompletableFuture<JsonNode> completion = new CompletableFuture<>();
    private MapLibraryService library;
    private ProjectService service;
    private ObjectMapper mapper;
    private Path oldFile;
    private Path oldManifest;
    private boolean touches;
    private DmProject live;
    private DmProject snapshot;
    private ImagePyramidStore.Viewport dmViewport;
    private ImagePyramidStore.Viewport playerViewport;

    /** What the background part produced, shown on the JavaFX application thread. */
    record Outcome(MapLibraryService.Result result, MapSessionController.LoadedProject loaded,
                   boolean preserveHistory, boolean deleted, MultiLevelManifest manifest,
                   List<String> tags, JsonNode reply) {
    }

    RemoteMapRequest(DungeonMasterMapToolApplication app, RemoteMaps.Request request, RemoteAssetStore store, Path cache) {
        this.app = app;
        this.request = request;
        this.store = store;
        this.cache = cache;
    }

    /** Checks that the host is idle and on the client's workspace revision, then runs the request. */
    CompletableFuture<JsonNode> execute() {
        try {
            boolean leaving = checkRequest();
            if (request.action().equals("open") || request.action().equals("openLevel")) {
                var entry = request.entries().getFirst();
                if (!entry.isMap()) throw new IOException("Choose a map, not a folder.");
                return app.mapSession.switchToMapAsync(entry.mapFile(), request.action().equals("openLevel")
                        ? request.options().path("id").asText() : null)
                        .thenApply(ignored -> NullNode.getInstance());
            }
            if (app.onlineController != null && app.onlineController.running()) {
                throw new IOException("Stop Online Play before changing the map library.");
            }
            start(leaving);
        } catch (IOException | RuntimeException failure) {
            completion.completeExceptionally(failure);
        }
        return completion;
    }

    /** Fails while the host is busy or on another revision; returns whether the request leaves the open map. */
    private boolean checkRequest() throws IOException {
        var remote = app.remoteWorkspace;
        if (app.stopping || remote.remoteWorkspaceHost == null || !remote.remoteWorkspaceHost.ready()
                || remote.remoteWorkspaceGestureInProgress() || app.state.isIoBusy() || !app.imageImport.pendingImageAdds.isEmpty() || app.imageImport.imageAddTask != null) {
            throw new IOException("A is finishing a local operation. Repeat the action after synchronization.");
        }
        var state = remote.remoteWorkspaceHost.state();
        if (!state.contextId().equals(request.context()) || request.options() == null
                || request.options().path("workspaceRevision").asLong(-1) != state.revision()) {
            throw new IOException("A changed the workspace before this map action. Synchronize and repeat it.");
        }
        boolean leaving = LEAVING_ACTIONS.contains(request.action());
        if (leaving && app.state.getProjectFile() == null && app.mapSession.hasContent(app.state.getProject())
                && !request.options().path("discardUnsaved").asBoolean(false)) {
            throw new IOException("Save or explicitly discard the new host map before leaving it.");
        }
        return leaving;
    }

    private void start(boolean leaving) throws IOException {
        library = app.mapLibrary;
        service = app.projectService;
        var files = new RemoteMapFiles(store, cache, library, service);
        mapper = JsonMappers.create();
        oldFile = app.state.getProjectFile() == null ? null : app.state.getProjectFile().toAbsolutePath().normalize();
        oldManifest = app.state.getMultiLevelFile() == null ? null : app.state.getMultiLevelFile().toAbsolutePath().normalize();
        var selected = new ArrayList<>(request.entries());
        if (request.destination() != null && request.destination().isMap()) selected.add(request.destination());
        touches = oldFile != null && selected.stream().anyMatch(entry ->
                oldFile.startsWith(entry.path().toAbsolutePath().normalize()));
        MapSessionController.SaveTarget saveTarget = app.mapSession.currentSaveTarget();
        live = app.state.getProject();
        long version = app.editorHistory.version();
        snapshot = saveTarget != null && (touches || leaving) ? service.copy(app.state.getProject()) : null;
        dmViewport = MapSessionController.imageViewport(app.mapView.dmBaseCanvas);
        playerViewport = MapSessionController.imageViewport(app.playerWindow.playerBaseCanvas);
        if (app.mapSession.adjacentPrefetch != null && touches) {
            app.mapSession.prefetchGeneration++;
            app.mapSession.adjacentPrefetch.clear();
        }
        app.background.run("Applying remote map operation...", "Remote map operation failed: ", () -> {
            if (snapshot != null) app.mapSession.saveTo(saveTarget, snapshot, library, service);
            return applyInBackground(files);
        }, outcome -> show(outcome, version), completion::completeExceptionally);
    }

    private Outcome applyInBackground(RemoteMapFiles files) throws IOException {
        MapLibraryService.Result result = new MapLibraryService.Result(Map.of(), null);
        MapSessionController.LoadedProject loaded = null;
        JsonNode reply = NullNode.getInstance();
        switch (request.action()) {
            case "new" -> {
                Path target = library.newMapFile(request.destination().path(), request.name());
                var fresh = app.mapSession.freshProject();
                new FogService().ensureMask(fresh);
                service.save(target, fresh);
                loaded = app.mapSession.prepareLoadedProject(fresh, target, null, dmViewport, playerViewport);
                result = new MapLibraryService.Result(Map.of(), target);
            }
            case "import", "importFolder", "importMultiLevel" -> {
                var options = (ObjectNode) request.options().deepCopy();
                options.remove(List.of("workspaceRevision", "discardUnsaved", "preflight", "duplicateAccepted", "batch"));
                var inputs = mapper.treeToValue(options, RemoteMapFiles.Import.class);
                var imported = files.importFiles(inputs, request.destination().path());
                reply = importReport(imported);
                if (imported.imported().isEmpty() && !imported.failures().isEmpty()) {
                    throw new IOException("No maps were imported. " + imported.failures().getFirst().reason());
                }
                if (!imported.imported().isEmpty()) {
                    Path first = imported.imported().getFirst();
                    result = new MapLibraryService.Result(Map.of(), first);
                    if (!request.action().equals("importFolder") && !request.options().path("batch").asBoolean(false)
                            && (inputs.multiLevel() || inputs.sources().size() == 1 && !MapExportService.isPackFile(
                            Path.of(inputs.sources().getFirst().name())))) {
                        loaded = app.multiLevel.loadAnyMap(library.multiLevels(), first, null, dmViewport, playerViewport);
                    }
                }
            }
            case "export" -> reply = mapper.valueToTree(files.export(request.entries()));
            default -> result = mutateLibrary();
        }
        return followOpenMap(result, loaded, reply);
    }

    private JsonNode importReport(BatchImportService.Result imported) {
        var report = mapper.createObjectNode().put("imported", imported.imported().size()).put("total", imported.total());
        var failures = report.putArray("failures");
        for (var failure : imported.failures()) failures.addObject()
                .put("source", failure.source().getFileName().toString()).put("reason", failure.reason());
        return report;
    }

    /** Renames, moves, copies, deletes or tags entries; uploaded Universal VTT levels are staged in the cache. */
    private MapLibraryService.Result mutateLibrary() throws IOException {
        Files.createDirectories(cache);
        Path staging = Files.createTempDirectory(cache, "level-import-");
        try {
            return RemoteMaps.mutate(library, request, item -> {
                var asset = mapper.treeToValue(item.path("asset"), RemoteAssetStore.AssetDescriptor.class);
                var input = new RemoteMapFiles.Input(item.path("sourceName").asText(), asset, null);
                if (MapExportService.isPackFile(Path.of(input.name()))) throw new IOException("Choose a Universal VTT level.");
                if (!store.descriptor(asset.sha256()).equals(asset)) throw new IOException("Level asset metadata does not match.");
                Path source = staging.resolve(UUID.randomUUID() + "-" + input.name());
                try (var output = Files.newOutputStream(source, StandardOpenOption.CREATE_NEW)) {
                    store.transferTo(asset.sha256(), output);
                }
                return source;
            });
        } finally {
            MapLibraryService.deleteRecursive(staging);
        }
    }

    /**
     * When the request touched the open map: loads it from where it moved (keeping history for a rename or move), or
     * its level, or what was created; marks it deleted when it is gone, else reads its tags and manifest again.
     */
    private Outcome followOpenMap(MapLibraryService.Result result, MapSessionController.LoadedProject loaded, JsonNode reply)
            throws IOException {
        boolean preserveHistory = false;
        boolean deleted = false;
        MultiLevelManifest manifest = null;
        List<String> tags = null;
        if (touches && loaded == null && !request.action().equals("export") && !request.action().equals("copy")) {
            Path moved = MapSessionController.movedLocation(result, oldFile);
            if (moved != null) {
                loaded = app.multiLevel.loadAnyMap(library.multiLevels(), moved, null, dmViewport, playerViewport);
                preserveHistory = Set.of("rename", "move").contains(request.action());
            }
            else if (!Files.isRegularFile(oldFile)) {
                if (oldManifest != null && Files.isRegularFile(oldManifest)) {
                    loaded = app.multiLevel.loadAnyMap(library.multiLevels(), oldManifest, null, dmViewport, playerViewport);
                } else if (result.createdMap() != null && Files.isRegularFile(result.createdMap())) {
                    loaded = app.multiLevel.loadAnyMap(library.multiLevels(), result.createdMap(), null, dmViewport, playerViewport);
                } else deleted = true;
            } else {
                if (request.action().equals("tags")) tags = library.tags().readTags(oldFile);
                if (oldManifest != null && Files.isRegularFile(oldManifest)) manifest = library.multiLevels().loadManifest(oldManifest);
            }
        }
        return new Outcome(result, loaded, preserveHistory, deleted, manifest, tags, reply);
    }

    private void show(Outcome outcome, long version) {
        try {
            if (app.state.getProject() == live && snapshot != null) {
                app.mapSession.adoptCopiedAssetPaths(snapshot);
                app.mapSession.markSaved(snapshot, version);
            }
            showOpenMap(outcome);
            if (app.playerWindow.frozenPlayerProjectFile != null) {
                Path moved = MapSessionController.movedLocation(outcome.result(), app.playerWindow.frozenPlayerProjectFile.toAbsolutePath().normalize());
                if (moved != null) app.playerWindow.frozenPlayerProjectFile = moved;
            }
            if (app.remoteMapsHost != null) app.remoteMapsHost.invalidate();
            if (app.mapBrowser != null) {
                app.mapBrowser.refresh();
                app.mapBrowser.invalidateThumbnails();
                if (outcome.result().createdMap() != null) app.mapBrowser.select(outcome.result().createdMap());
                app.mapBrowser.updateCurrentMap();
            }
            app.multiLevel.updateLevelSwitcher();
            app.mapSession.updateWindowTitle();
            app.mapSession.scheduleAdjacentPrefetch();
            app.status("Remote map operation completed on host A.");
            completion.complete(outcome.reply());
        } catch (RuntimeException failure) {
            completion.completeExceptionally(failure);
            app.statusFailure("Could not display the remote library result: " + failure.getMessage(), failure);
        }
    }

    /** Opens what was loaded, keeps the open map where it moved, or applies its new tags and manifest. */
    private void showOpenMap(Outcome outcome) {
        if (outcome.loaded() != null) {
            var loaded = outcome.loaded();
            ImagePyramidStore.shared().adopt(loaded.images());
            if (outcome.preserveHistory() && app.state.getProject() == live) {
                app.state.setProjectFile(loaded.file());
                if (oldManifest != null) {
                    Path movedManifest = MapSessionController.movedLocation(outcome.result(), oldManifest);
                    if (movedManifest != null) app.state.setMultiLevelFile(movedManifest);
                }
                app.mapSession.adoptCopiedAssetPaths(loaded.project());
                app.remoteWorkspace.requestRemoteWorkspaceCommit();
            } else app.switchProject(loaded.project(), loaded.file(), loaded.level());
        } else if (outcome.deleted()) app.switchProject(app.mapSession.freshProject(), null);
        else if (app.state.getProject() == live) {
            if (outcome.manifest() != null) app.state.setMultiLevelManifest(outcome.manifest());
            if (outcome.tags() != null) {
                app.state.getProject().getMap().setTags(new ArrayList<>(outcome.tags()));
                app.mapSession.savedFingerprint = app.mapSession.fingerprintOrNull(app.state.getProject());
                app.remoteWorkspace.requestRemoteWorkspaceCommit();
            }
        }
    }
}
