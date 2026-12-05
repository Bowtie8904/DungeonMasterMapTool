package dmmt.app;

import dmmt.remote.RemoteAssetStore;
import dmmt.ui.Dialogs;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.remote.RemoteMaps;
import dmmt.remote.RemoteOperations;
import dmmt.remote.RemoteSessionClient;
import dmmt.service.JsonMappers;
import dmmt.ui.RemoteBusyDialog;
import dmmt.ui.RemoteTransferOverlay;
import java.util.concurrent.CompletableFuture;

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
    RemoteBusyDialog remoteBusyDialog;
    RemoteTransferOverlay remoteTransferOverlay;
    Runnable remoteMapBusyEnd;
    long remoteMapBusyDeadline;
    static final Set<String> MAP_SWITCHING_ACTIONS =
            Set.of("new", "open", "openLevel", "import", "importMultiLevel");

    RemoteMapOperations(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    record QueuedMapOperation(String action, JsonNode payload,
                                      UUID context, CompletableFuture<JsonNode> result) { }

    RemoteOperations.Connection remoteLibraryConnection() {
        var link = app.replicaLinks.operations;
        return new RemoteOperations.Connection() {
            @Override public boolean connected() { return app.replicaLinks.operations == link && link.connected(); }
            @Override public CompletableFuture<JsonNode> query(
                    String domain, String action, JsonNode payload) {
                return connected() ? link.query(domain, action, payload)
                        : CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public CompletableFuture<JsonNode> command(
                    String domain, String action, JsonNode payload) {
                if (!connected()) return CompletableFuture.failedFuture(new IOException("Host is disconnected."));
                if (!"maps".equals(domain)) return link.command(domain, action, payload);
                if (app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.workspaceFailure() != null) {
                    var failure = app.remoteSession.remoteConnectionController.workspaceFailure();
                    app.remoteSession.reportRemoteError(failure.exception());
                    return CompletableFuture.failedFuture(failure.exception());
                }
                if (payload == null || !payload.isObject())
                    return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid remote map command."));
                if (queuedMapOperation != null || preparingRemoteMapOperation || app.remoteWorkspace.remoteWorkspaceReplica.accepted() == null) {
                    return CompletableFuture.failedFuture(new IOException("Wait for the current host map operation."));
                }
                var result = new CompletableFuture<JsonNode>();
                app.groupSelection.finishNudge();
                app.textEditing.commitTextEdit();
                queuedMapOperation = new QueuedMapOperation(action, payload.deepCopy(),
                        app.remoteWorkspace.remoteWorkspaceReplica.accepted().contextId(), result);
                app.remoteWorkspace.flushReplicaCommit();
                flushRemoteMapOperation();
                return result;
            }
            @Override public CompletableFuture<RemoteAssetStore.AssetDescriptor> upload(Path file) {
                return connected() ? link.upload(file)
                        : CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public CompletableFuture<Path> download(RemoteAssetStore.AssetDescriptor asset) {
                return connected() ? link.download(asset)
                        : CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public CompletableFuture<Path> download(RemoteAssetStore.AssetDescriptor asset, String label) {
                return connected() ? link.download(asset, label)
                        : CompletableFuture.failedFuture(new IOException("Remote workspace changed."));
            }
            @Override public List<RemoteSessionClient.TransferProgress> transferProgress() {
                return app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.active()
                        ? app.remoteSession.remoteConnectionController.transferProgress() : List.of();
            }
        };
    }

    void flushRemoteMapOperation() {
        if (queuedMapOperation == null || preparingRemoteMapOperation || !app.remoteWorkspace.remoteEditsReady()
                || app.remoteGuard.gestureInProgress() || app.remoteWorkspace.remoteEditLabel != null) return;
        var operation = queuedMapOperation;
        var link = app.replicaLinks.operations;
        var accepted = app.remoteWorkspace.remoteWorkspaceReplica.accepted();
        if (!operation.context().equals(accepted.contextId())) {
            queuedMapOperation = null;
            operation.result().completeExceptionally(new IOException("The host switched maps; the queued operation was cancelled."));
            return;
        }
        preparingRemoteMapOperation = true;
        link.query("workspace", "state", NullNode.getInstance())
                .whenComplete((state, failure) -> {
                    if (queuedMapOperation != operation || app.replicaLinks.operations != link) return;
                    if (failure != null) {
                        finishRemoteMapOperation(operation, null, failure);
                        return;
                    }
                    if (!operation.context().toString().equals(state.path("context").asText())
                            || accepted.revision() != state.path("revision").asLong(-1)) {
                        finishRemoteMapOperation(operation, null, new IOException("A changed the map; synchronize before repeating the operation."));
                        return;
                    }
                    var payload = (ObjectNode) operation.payload().deepCopy();
                    var options = payload.path("options").isObject()
                            ? (ObjectNode) payload.path("options")
                            : JsonMappers.create().createObjectNode();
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
                                if (app.remoteSave.link == null) {
                                    finishRemoteMapOperation(operation, null, new IOException("Host saving is unavailable."));
                                } else {
                                    app.remoteSave.link.saveAsync(accepted, app.remoteSave::chooseDestination)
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

    void sendRemoteMapOperation(QueuedMapOperation operation, JsonNode payload) {
        if (queuedMapOperation != operation || app.replicaLinks.operations == null) return;
        beginRemoteMapBusy(operation.action());
        app.replicaLinks.operations.command("maps", operation.action(), payload)
                .whenComplete((value, failure) -> finishRemoteMapOperation(operation, value, failure));
    }

    void continueSavedMapOperation(QueuedMapOperation operation, ObjectNode payload,
                                          long expectedHistory) {
        var link = app.replicaLinks.operations;
        if (link == null || queuedMapOperation != operation) return;
        link.query("workspace", "state", NullNode.getInstance())
                .thenCompose(state -> {
                    if (!operation.context().toString().equals(state.path("context").asText())
                            || state.path("historyVersion").asLong(-1) != expectedHistory) {
                        return CompletableFuture.<JsonNode>failedFuture(
                                new IOException("A changed the map while saving. Your map was saved; review the host workspace before switching."));
                    }
                    ((ObjectNode) payload.path("options"))
                            .put("workspaceRevision", state.path("revision").asLong());
                    return link.query("maps", "list", NullNode.getInstance());
                }).whenComplete((listing, failure) -> {
                    if (queuedMapOperation != operation || app.replicaLinks.operations != link) return;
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
                                            ObjectNode payload) {
        var link = app.replicaLinks.operations;
        var mapper = JsonMappers.create();
        var options = (ObjectNode) payload.path("options");
        var checkOptions = mapper.createObjectNode();
        var names = checkOptions.putArray("names");
        options.path("sources").forEach(source -> names.add(source.path("name").asText()));
        var check = new RemoteMaps.Command(operation.context(), payload.path("revision").asLong(),
                List.of(), null, null, checkOptions);
        link.query("maps", "importPreflight", mapper.valueToTree(check)).whenComplete((reply, failure) -> {
            if (queuedMapOperation != operation || app.replicaLinks.operations != link) return;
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

    void finishRemoteMapOperation(QueuedMapOperation operation, JsonNode value, Throwable failure) {
        if (queuedMapOperation == operation) {
            queuedMapOperation = null;
            preparingRemoteMapOperation = false;
        }
        if (failure != null || !MAP_SWITCHING_ACTIONS.contains(operation.action())) endRemoteMapBusy();
        else remoteMapBusyDeadline = System.nanoTime() + 20_000_000_000L; // keep busy until the new map is shown
        if (failure != null) operation.result().completeExceptionally(failure);
        else operation.result().complete(value);
    }

    RemoteBusyDialog remoteBusy() {
        if (remoteBusyDialog == null) remoteBusyDialog = new RemoteBusyDialog(app.primaryStage);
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

    /** The client's workspace closed: fails the queued map operation and closes the busy dialog and transfer overlay. */
    void endRemote() {
        if (queuedMapOperation != null) queuedMapOperation.result().completeExceptionally(
                new IOException("Remote workspace closed before the map operation was confirmed."));
        queuedMapOperation = null;
        preparingRemoteMapOperation = false;
        remoteLevelStamp = null;
        endRemoteMapBusy();
        if (remoteBusyDialog != null) remoteBusyDialog.close();
        if (remoteTransferOverlay != null) remoteTransferOverlay.update(null);
    }

    /** Shows import progress for asset uploads from this client to the host. */
    Runnable beginRemoteUploadBusy(Path file) {
        var name = file == null || file.getFileName() == null ? "file" : file.getFileName().toString();
        return remoteBusy().begin("Uploading to host", "Sending " + name + " to the host...");
    }

    void updateRemoteBusyProgress() {
        if (remoteTransferOverlay != null) {
            remoteTransferOverlay.update(app.remoteSession.remoteConnectionController != null && app.remoteSession.remoteConnectionController.active()
                    ? app.remoteSession.remoteConnectionController.transferProgress() : List.of(),
                    sha -> app.replicaLinks.operations == null ? null : app.replicaLinks.operations.transferLabel(sha));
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

    /** Runs a map library request of a remote client on this host; see {@link RemoteMapRequest}. */
    CompletableFuture<JsonNode> executeRemoteMapRequest(
            RemoteMaps.Request request, RemoteAssetStore store, Path cache) {
        return new RemoteMapRequest(app, request, store, cache).execute();
    }
}
