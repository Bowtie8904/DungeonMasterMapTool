package dmmt.app.editor;

import dmmt.lighting.LightingEngine;
import dmmt.log.Log;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.remote.RemoteWorkspaceAuthority;
import dmmt.render.HistoryFeedback;
import dmmt.service.Tuning;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

/**
 * Undo and redo of DM editor edits.
 *
 * <p>Every edit is recorded as an {@link Action}: a label plus a redo and an undo closure. The closures capture the
 * state they restore, so they must not hold on to objects that a later edit mutates in place. While the editor mirrors
 * a remote workspace, edits are not stacked here; they are committed to the remote host instead ({@link Host}).
 *
 * <p>{@link #version()} changes with every recorded, undone or redone edit; saving compares it to detect edits made
 * while a save ran. All methods run on the JavaFX application thread.
 */
public final class EditorHistory {
    private static final Log LOG = Log.of(EditorHistory.class);

    /** One undoable edit. {@code origin} tells remote clients who made it. */
    public record Action(String label, Runnable redo, Runnable undo, RemoteWorkspaceAuthority.Origin origin) {
        public Action(String label, Runnable redo, Runnable undo) {
            this(label, redo, undo, RemoteWorkspaceAuthority.Origin.HOST);
        }
    }

    /** What the history needs from the editor around it. */
    public interface Host {
        /** True while this editor is a replica of a remote workspace: edits go to the remote host. */
        boolean remoteReplica();

        /** True when the remote replica accepts edits right now. */
        boolean remoteEditsReady();

        /** Sends the replica's pending edit to the remote host. */
        void requestReplicaCommit(String label);

        /** Asks the remote host to undo or redo its shared history. */
        void changeRemoteHistory(RemoteWorkspaceAuthority.Operation operation);

        /** Ends gestures that must not straddle an undo or redo step: wall chains, nudges, viewport drags, text edits. */
        void finishGestures();

        /** Commits an arrow-key nudge in progress so it becomes its own history step. */
        void finishNudge();

        void status(String text);

        boolean wallLayerVisible();

        /** True while a remote client's undo or redo is applied; failures then propagate to the remote caller. */
        boolean applyingRemoteWorkspace();

        /** Publishes the changed workspace to connected remote clients. */
        void requestRemoteWorkspaceCommit();

        /** Recomputes lights that reveal fog after an edit. */
        void updateWorkspaceLighting();
    }

    private final Supplier<DmProject> project;
    private final LightingEngine lightingEngine;
    private final Host host;
    private final Deque<Action> undoStack = new ArrayDeque<>();
    private final Deque<Action> redoStack = new ArrayDeque<>();
    private final HistoryFeedback feedback = new HistoryFeedback();
    private long version;

    public EditorHistory(Supplier<DmProject> project, LightingEngine lightingEngine, Host host) {
        this.project = project;
        this.lightingEngine = lightingEngine;
        this.host = host;
    }

    /** Runs an edit and records it, unless a paused remote replica rejects edits. */
    public void execute(String label, Runnable doAction, Runnable undoAction) {
        host.finishNudge();
        if (host.remoteReplica() && !host.remoteEditsReady()) {
            host.status("Remote editing is paused; this action was not applied.");
            return;
        }
        doAction.run();
        push(new Action(label, doAction, undoAction));
    }

    /**
     * Runs an action that may cause persistent lights to reveal fog, and records fog snapshots so undo and redo
     * restore the exact fog state.
     */
    public void executeWithFog(String label, Runnable doAction, Runnable undoAction) {
        host.finishNudge();
        if (host.remoteReplica() && !host.remoteEditsReady()) {
            host.status("Remote editing is paused; this action was not applied.");
            return;
        }
        FogMask.Snapshot before = snapshotFog();
        doAction.run();
        recordWithFog(label, before, doAction, undoAction);
    }

    /** Records an edit that has already been applied. */
    public void record(String label, Runnable redo, Runnable undo) {
        push(new Action(label, redo, undo));
    }

    /** Records an already applied edit together with the fog state from before it and the fog state now. */
    public void recordWithFog(String label, FogMask.Snapshot before, Runnable redo, Runnable undo) {
        host.updateWorkspaceLighting();
        FogMask.Snapshot after = snapshotFog();
        push(new Action(
                label,
                () -> {
                    redo.run();
                    restoreFog(after);
                },
                () -> {
                    undo.run();
                    restoreFog(before);
                }
        ));
    }

    public void push(Action action) {
        LOG.info("Edit: {}", action.label());
        if (host.remoteReplica()) {
            host.requestReplicaCommit(action.label());
            return;
        }
        version++;
        undoStack.push(action);
        redoStack.clear();
        while (undoStack.size() > Tuning.HISTORY_MAX_STEPS.get()) {
            undoStack.removeLast();
        }
        host.requestRemoteWorkspaceCommit();
    }

    public void undo() {
        if (host.remoteReplica()) {
            host.changeRemoteHistory(RemoteWorkspaceAuthority.Operation.UNDO);
            return;
        }
        host.finishGestures();
        feedback.clear();
        if (undoStack.isEmpty()) {
            host.status("Nothing to undo.");
            return;
        }
        Action action = undoStack.peek();
        HistoryFeedback.Snapshot before = HistoryFeedback.capture(project.get(), host.wallLayerVisible());
        try {
            action.undo().run();
        } catch (UncheckedIOException ex) {
            LOG.error("Could not undo character light change", ex);
            if (host.applyingRemoteWorkspace()) throw ex;
            host.status("Could not undo " + action.label() + ": " + ex.getCause().getMessage());
            return;
        }
        undoStack.pop();
        version++;
        feedback.show(before, HistoryFeedback.capture(project.get(), host.wallLayerVisible()), System.nanoTime());
        redoStack.push(action);
        host.requestRemoteWorkspaceCommit();
        host.status("Undid: " + action.label());
    }

    public void redo() {
        if (host.remoteReplica()) {
            host.changeRemoteHistory(RemoteWorkspaceAuthority.Operation.REDO);
            return;
        }
        host.finishGestures();
        feedback.clear();
        if (redoStack.isEmpty()) {
            host.status("Nothing to redo.");
            return;
        }
        Action action = redoStack.peek();
        HistoryFeedback.Snapshot before = HistoryFeedback.capture(project.get(), host.wallLayerVisible());
        try {
            action.redo().run();
        } catch (UncheckedIOException ex) {
            LOG.error("Could not redo character light change", ex);
            if (host.applyingRemoteWorkspace()) throw ex;
            host.status("Could not redo " + action.label() + ": " + ex.getCause().getMessage());
            return;
        }
        redoStack.pop();
        version++;
        feedback.show(before, HistoryFeedback.capture(project.get(), host.wallLayerVisible()), System.nanoTime());
        undoStack.push(action);
        host.requestRemoteWorkspaceCommit();
        host.status("Redid: " + action.label());
    }

    /** The fog mask of the open map, or {@code null} when the map has none. */
    public FogMask.Snapshot snapshotFog() {
        FogMask mask = project.get().getFog().getMask();
        return mask == null ? null : mask.snapshot();
    }

    public void restoreFog(FogMask.Snapshot snapshot) {
        DmProject current = project.get();
        FogMask mask = current.getFog().getMask();
        if (mask != null && snapshot != null) {
            mask.restore(snapshot);
        }
        lightingEngine.markPersistentRevealsApplied(current);
    }

    /** The brief on-map highlight of what an undo or redo changed. */
    public HistoryFeedback feedback() {
        return feedback;
    }

    /** Counter of recorded, undone and redone edits; compared by saves and remote commits. */
    public long version() {
        return version;
    }

    /** Marks a change that is not an undoable edit but must count as unsaved (for example a new token definition). */
    public void bumpVersion() {
        version++;
    }

    public Action peekUndo() {
        return undoStack.peek();
    }

    public Action peekRedo() {
        return redoStack.peek();
    }

    /** Replaces the most recent undo step, for example to merge the ticks of one drag into one step. */
    public void replaceLatest(Action action) {
        undoStack.pop();
        undoStack.push(action);
        version++;
    }

    public List<Action> undoEntries() {
        return List.copyOf(undoStack);
    }

    public List<Action> redoEntries() {
        return List.copyOf(redoStack);
    }

    /** Drops both stacks without changing {@link #version()}. */
    public void clearStacks() {
        undoStack.clear();
        redoStack.clear();
    }

    /** Restores stacks and version captured by {@link #undoEntries()}, {@link #redoEntries()} and {@link #version()}. */
    public void restore(Collection<Action> undo, Collection<Action> redo, long restoredVersion) {
        undoStack.clear();
        undoStack.addAll(undo);
        redoStack.clear();
        redoStack.addAll(redo);
        version = restoredVersion;
    }
}
