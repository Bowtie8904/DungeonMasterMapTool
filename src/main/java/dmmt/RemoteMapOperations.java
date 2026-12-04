package dmmt;

import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.remote.RemoteAssetStore;
import dmmt.service.FogService;
import dmmt.service.MapExportService;
import dmmt.service.MapLibraryService;
import dmmt.ui.Dialogs;
import dmmt.render.ImagePyramidStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Map library operations of a remote workspace client: the operation queue, sending operations to the host and
 * applying their results, and the busy and transfer indicators while they run.
 * <p>Runs on the JavaFX application thread; transfers run on the remote session worker.
 */
final class RemoteMapOperations {
    private final DungeonMasterMapToolApplication app;
    QueuedMapOperation queuedMapOperation;
    boolean preparingRemoteMapOperation;
    String remoteLevelStamp;
    dmmt.ui.RemoteBusyDialog remoteBusyDialog;
    dmmt.ui.RemoteTransferOverlay remoteTransferOverlay;
    Runnable remoteMapBusyEnd;
    long remoteMapBusyDeadline;
    static final Set<String> MAP_SWITCHING_ACTIONS =
            Set.of("new", "open", "openLevel", "import", "importMultiLevel");

    RemoteMapOperations(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    record QueuedMapOperation(String action, com.fasterxml.jackson.databind.JsonNode payload,
                                      UUID context, java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> result) { }

    dmmt.remote.RemoteOperations.Connection remoteLibraryConnection() {
        var link = app.remoteOperationLink;
        return new dmmt.remote.RemoteOperations.Connection() {
            @Override public boolean connected() { return app.remoteOperationLink == link && link.connected(); }
            @Override public java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> query(
                    String domain, String action, com.fasterxml.jackson.databind.JsonNode payload) {
                return connected() ? link.query(domain, action, payload)
                        : java.util.concurrent.CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> command(
                    String domain, String action, com.fasterxml.jackson.databind.JsonNode payload) {
                if (!connected()) return java.util.concurrent.CompletableFuture.failedFuture(new IOException("Host is disconnected."));
                if (!"maps".equals(domain)) return link.command(domain, action, payload);
                if (app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.workspaceFailure() != null) {
                    var failure = app.remoteSession.remoteConnectionController.workspaceFailure();
                    app.remoteSession.reportRemoteError(failure.exception());
                    return java.util.concurrent.CompletableFuture.failedFuture(failure.exception());
                }
                if (payload == null || !payload.isObject())
                    return java.util.concurrent.CompletableFuture.failedFuture(new IllegalArgumentException("Invalid remote map command."));
                if (queuedMapOperation != null || preparingRemoteMapOperation || app.remoteWorkspace.remoteWorkspaceReplica.accepted() == null) {
                    return java.util.concurrent.CompletableFuture.failedFuture(new IOException("Wait for the current host map operation."));
                }
                var result = new java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode>();
                app.groupSelection.finishNudge();
                app.textEditing.commitTextEdit();
                queuedMapOperation = new QueuedMapOperation(action, payload.deepCopy(),
                        app.remoteWorkspace.remoteWorkspaceReplica.accepted().contextId(), result);
                app.remoteWorkspace.flushReplicaCommit();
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
                return app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.active()
                        ? app.remoteSession.remoteConnectionController.transferProgress() : java.util.List.of();
            }
        };
    }

    void flushRemoteMapOperation() {
        if (queuedMapOperation == null || preparingRemoteMapOperation || !app.remoteWorkspace.remoteEditsReady()
                || app.remoteWorkspace.remoteWorkspaceGestureInProgress() || app.remoteWorkspace.remoteEditLabel != null) return;
        var operation = queuedMapOperation;
        var link = app.remoteOperationLink;
        var accepted = app.remoteWorkspace.remoteWorkspaceReplica.accepted();
        if (!operation.context().equals(accepted.contextId())) {
            queuedMapOperation = null;
            operation.result().completeExceptionally(new IOException("The host switched maps; the queued operation was cancelled."));
            return;
        }
        preparingRemoteMapOperation = true;
        link.query("workspace", "state", com.fasterxml.jackson.databind.node.NullNode.getInstance())
                .whenComplete((state, failure) -> {
                    if (queuedMapOperation != operation || app.remoteOperationLink != link) return;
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
                        switch (Dialogs.askSaveChanges(app.primaryStage, "Save the new map on host A?",
                                "The current host map has not been saved. Save it before this operation?")) {
                            case CANCEL -> finishRemoteMapOperation(operation, null, new IOException("Host map operation cancelled."));
                            case DISCARD -> {
                                options.put("discardUnsaved", true);
                                sendRemoteMapOperation(operation, payload);
                            }
                            case SAVE -> {
                                if (app.remoteSaveLink == null) {
                                    finishRemoteMapOperation(operation, null, new IOException("Host saving is unavailable."));
                                } else {
                                    app.remoteSaveLink.saveAsync(accepted, app.mapSession::chooseRemoteSaveDestination)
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

    void sendRemoteMapOperation(QueuedMapOperation operation, com.fasterxml.jackson.databind.JsonNode payload) {
        if (queuedMapOperation != operation || app.remoteOperationLink == null) return;
        beginRemoteMapBusy(operation.action());
        app.remoteOperationLink.command("maps", operation.action(), payload)
                .whenComplete((value, failure) -> finishRemoteMapOperation(operation, value, failure));
    }

    void continueSavedMapOperation(QueuedMapOperation operation, com.fasterxml.jackson.databind.node.ObjectNode payload,
                                          long expectedHistory) {
        var link = app.remoteOperationLink;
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
                    if (queuedMapOperation != operation || app.remoteOperationLink != link) return;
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

    void refreshSavedImportPreflight(QueuedMapOperation operation,
                                            com.fasterxml.jackson.databind.node.ObjectNode payload) {
        var link = app.remoteOperationLink;
        var mapper = dmmt.service.JsonMappers.create();
        var options = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("options");
        var checkOptions = mapper.createObjectNode();
        var names = checkOptions.putArray("names");
        options.path("sources").forEach(source -> names.add(source.path("name").asText()));
        var check = new dmmt.remote.RemoteMaps.Command(operation.context(), payload.path("revision").asLong(),
                List.of(), null, null, checkOptions);
        link.query("maps", "importPreflight", mapper.valueToTree(check)).whenComplete((reply, failure) -> {
            if (queuedMapOperation != operation || app.remoteOperationLink != link) return;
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

    void finishRemoteMapOperation(QueuedMapOperation operation, com.fasterxml.jackson.databind.JsonNode value, Throwable failure) {
        if (queuedMapOperation == operation) {
            queuedMapOperation = null;
            preparingRemoteMapOperation = false;
        }
        if (failure != null || !MAP_SWITCHING_ACTIONS.contains(operation.action())) endRemoteMapBusy();
        else remoteMapBusyDeadline = System.nanoTime() + 20_000_000_000L; // keep busy until the new map is shown
        if (failure != null) operation.result().completeExceptionally(failure);
        else operation.result().complete(value);
    }

    dmmt.ui.RemoteBusyDialog remoteBusy() {
        if (remoteBusyDialog == null) remoteBusyDialog = new dmmt.ui.RemoteBusyDialog(app.primaryStage);
        return remoteBusyDialog;
    }

    void beginRemoteMapBusy(String action) {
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

    void endRemoteMapBusy() {
        remoteMapBusyDeadline = 0;
        if (remoteMapBusyEnd != null) {
            var end = remoteMapBusyEnd;
            remoteMapBusyEnd = null;
            end.run();
        }
    }

    /** Shows import progress for asset uploads from this client to the host. */
    Runnable beginRemoteUploadBusy(Path file) {
        var name = file == null || file.getFileName() == null ? "file" : file.getFileName().toString();
        return remoteBusy().begin("Uploading to host", "Sending " + name + " to the host...");
    }

    void updateRemoteBusyProgress() {
        if (remoteTransferOverlay != null) {
            remoteTransferOverlay.update(app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.active()
                    ? app.remoteSession.remoteConnectionController.transferProgress() : java.util.List.of(),
                    sha -> app.remoteOperationLink == null ? null : app.remoteOperationLink.transferLabel(sha));
        }
        if (remoteBusyDialog == null || !remoteBusyDialog.busy()) return;
        if (remoteMapBusyDeadline != 0 && System.nanoTime() > remoteMapBusyDeadline) endRemoteMapBusy();
        long total = 0;
        long done = 0;
        if (app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.active()) {
            for (var transfer : app.remoteSession.remoteConnectionController.transferProgress()) {
                total += transfer.totalBytes();
                done += transfer.transferredBytes();
            }
        }
        if (total > 0) {
            remoteBusyDialog.progress(done / (double) total, String.format(Locale.ROOT, "%.1f / %.1f MB",
                    done / 1_048_576.0, total / 1_048_576.0));
        } else remoteBusyDialog.progress(-1, null);
    }

    record RemoteLibraryOutcome(MapLibraryService.Result result, MapSessionController.LoadedProject loaded,
                                        boolean preserveHistory, boolean deleted, MultiLevelManifest manifest,
                                        List<String> tags, com.fasterxml.jackson.databind.JsonNode reply) { }

    java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode> executeRemoteMapRequest(
            dmmt.remote.RemoteMaps.Request request, RemoteAssetStore store, Path cache) {
        var completion = new java.util.concurrent.CompletableFuture<com.fasterxml.jackson.databind.JsonNode>();
        try {
            if (app.stopping || app.remoteWorkspace.remoteWorkspaceHost == null || !app.remoteWorkspace.remoteWorkspaceHost.ready()
                    || app.remoteWorkspace.remoteWorkspaceGestureInProgress() || app.state.isIoBusy() || !app.mapSession.pendingImageAdds.isEmpty() || app.mapSession.imageAddTask != null) {
                throw new IOException("A is finishing a local operation. Repeat the action after synchronization.");
            }
            var state = app.remoteWorkspace.remoteWorkspaceHost.state();
            if (!state.contextId().equals(request.context()) || request.options() == null
                    || request.options().path("workspaceRevision").asLong(-1) != state.revision()) {
                throw new IOException("A changed the workspace before this map action. Synchronize and repeat it.");
            }
            boolean leaving = Set.of("new", "open", "openLevel", "import", "importMultiLevel").contains(request.action());
            if (leaving && app.state.getProjectFile() == null && app.mapSession.hasContent(app.state.getProject())
                    && !request.options().path("discardUnsaved").asBoolean(false)) {
                throw new IOException("Save or explicitly discard the new host map before leaving it.");
            }
            if (request.action().equals("open") || request.action().equals("openLevel")) {
                var entry = request.entries().getFirst();
                if (!entry.isMap()) throw new IOException("Choose a map, not a folder.");
                return app.mapSession.switchToMapAsync(entry.mapFile(), request.action().equals("openLevel")
                        ? request.options().path("id").asText() : null)
                        .thenApply(ignored -> com.fasterxml.jackson.databind.node.NullNode.getInstance());
            }
            if (app.onlineController != null && app.onlineController.running()) {
                throw new IOException("Stop Online Play before changing the map library.");
            }
            var library = app.mapLibrary;
            var service = app.projectService;
            var files = new dmmt.remote.RemoteMapFiles(store, cache, library, service);
            var mapper = dmmt.service.JsonMappers.create();
            Path oldFile = app.state.getProjectFile() == null ? null : app.state.getProjectFile().toAbsolutePath().normalize();
            Path oldManifest = app.state.getMultiLevelFile() == null ? null : app.state.getMultiLevelFile().toAbsolutePath().normalize();
            var selected = new ArrayList<>(request.entries());
            if (request.destination() != null && request.destination().isMap()) selected.add(request.destination());
            boolean touches = oldFile != null && selected.stream().anyMatch(entry ->
                    oldFile.startsWith(entry.path().toAbsolutePath().normalize()));
            MapSessionController.SaveTarget saveTarget = app.mapSession.currentSaveTarget();
            DmProject live = app.state.getProject();
            long version = app.editorHistory.version();
            DmProject snapshot = saveTarget != null && (touches || leaving) ? service.copy(app.state.getProject()) : null;
            var dmViewport = MapSessionController.imageViewport(app.dmBaseCanvas);
            var playerViewport = MapSessionController.imageViewport(app.playerWindow.playerBaseCanvas);
            if (app.mapSession.adjacentPrefetch != null && touches) {
                app.mapSession.prefetchGeneration++;
                app.mapSession.adjacentPrefetch.clear();
            }
            app.runInBackground("Applying remote map operation...", "Remote map operation failed: ", () -> {
                if (snapshot != null) app.mapSession.saveTo(saveTarget, snapshot, library, service);
                MapLibraryService.Result result = new MapLibraryService.Result(Map.of(), null);
                MapSessionController.LoadedProject loaded = null;
                boolean preserveHistory = false;
                boolean deleted = false;
                MultiLevelManifest manifest = null;
                List<String> tags = null;
                com.fasterxml.jackson.databind.JsonNode reply = com.fasterxml.jackson.databind.node.NullNode.getInstance();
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
                                loaded = app.multiLevel.loadAnyMap(library.multiLevels(), first, null, dmViewport, playerViewport);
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
                return new RemoteLibraryOutcome(result, loaded, preserveHistory, deleted, manifest, tags, reply);
            }, outcome -> {
                try {
                    if (app.state.getProject() == live && snapshot != null) {
                        app.mapSession.adoptCopiedAssetPaths(snapshot);
                        app.mapSession.markSaved(snapshot, version);
                    }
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
            }, completion::completeExceptionally);
        } catch (IOException | RuntimeException failure) {
            completion.completeExceptionally(failure);
        }
        return completion;
    }
}
