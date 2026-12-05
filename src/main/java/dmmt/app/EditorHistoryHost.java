package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.remote.RemoteWorkspaceAuthority;

/** Connects the editor history to the remote workspace, the gestures it must end and the status bar. */
final class EditorHistoryHost implements EditorHistory.Host {
    private final DungeonMasterMapToolApplication app;

    EditorHistoryHost(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    @Override
    public boolean remoteReplica() {
        return app.remoteWorkspace.remoteWorkspaceReplica != null;
    }

    @Override
    public boolean remoteEditsReady() {
        return app.remoteWorkspace.remoteEditsReady();
    }

    @Override
    public void requestReplicaCommit(String label) {
        app.remoteWorkspace.requestReplicaCommit(label);
    }

    @Override
    public void changeRemoteHistory(RemoteWorkspaceAuthority.Operation operation) {
        app.remoteWorkspace.changeRemoteHistory(operation);
    }

    @Override
    public void finishGestures() {
        app.finishGesturesForHistory();
    }

    @Override
    public void finishNudge() {
        app.groupSelection.finishNudge();
    }

    @Override
    public void status(String text) {
        app.status(text);
    }

    @Override
    public boolean wallLayerVisible() {
        return app.renderer.isWallLayerVisible();
    }

    @Override
    public boolean applyingRemoteWorkspace() {
        return app.remoteHosting.applyingRemoteWorkspace;
    }

    @Override
    public void requestRemoteWorkspaceCommit() {
        app.remoteWorkspace.requestRemoteWorkspaceCommit();
    }

    @Override
    public void updateWorkspaceLighting() {
        app.updateWorkspaceLighting();
    }
}
