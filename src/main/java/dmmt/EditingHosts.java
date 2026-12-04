package dmmt;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import dmmt.ui.OnlinePlayPanel;
import dmmt.service.RoomFillService;
import java.io.IOException;
import java.util.BitSet;
import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javafx.scene.control.Button;
import javafx.scene.control.ToggleButton;
import javafx.stage.Window;

/**
 * The application's side of the editing classes' {@code Host} interfaces. Each method returns an adapter that reaches
 * the collaborator it needs only when called, so the collaborators may be created in any order.
 */
final class EditingHosts {
    private EditingHosts() {
    }

    static ImageLayerEditing.Host imageLayers(DungeonMasterMapToolApplication app) {
        return new ImageLayerEditing.Host() {
            @Override
            public void finishNudge() {
                app.groupSelection.finishNudge();
            }

            @Override
            public void updateCanvasCursor() {
                app.canvas.updateCanvasCursor();
            }

            @Override
            public ToggleButton imageLockToggle() {
                return app.controls.imageLockToggle;
            }
        };
    }

    static WallPortalEditing.Host walls(DungeonMasterMapToolApplication app) {
        return new WallPortalEditing.Host() {
            @Override
            public boolean roomHidePreview() {
                return app.fogEditing.roomHidePreview;
            }

            @Override
            public boolean editingText() {
                return app.textEditing.editingTextId != null;
            }

            @Override
            public boolean lightNear(double worldX, double worldY, double radius) {
                return app.lightEditing.pickNearestLight(worldX, worldY, radius) != null;
            }

            @Override
            public boolean measuring() {
                return app.measuring.measureMode != null;
            }

            @Override
            public boolean dragInProgress() {
                return app.lightEditing.draggingLight || app.imageLayers.draggingLayer
                        || app.overlayEditing.draggingOverlay || app.overlayEditing.resizingOverlay
                        || app.playerViewport.draggingPlayerViewport || app.imageLayers.resizingLayer;
            }

            @Override
            public ToggleButton wallLayerToggle() {
                return app.controls.wallLayerToggle;
            }

            @Override
            public void updateCanvasCursor() {
                app.canvas.updateCanvasCursor();
            }
        };
    }

    static LightEditing.Host lights(DungeonMasterMapToolApplication app) {
        return new LightEditing.Host() {
            @Override
            public Window owner() {
                return app.primaryStage;
            }

            @Override
            public void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label)
                    throws IOException {
                app.characterLights.setCharacterLight(lightId, settings, label);
            }

            @Override
            public void pruneGroup() {
                app.groupSelection.pruneGroup();
            }

            @Override
            public void addLightSelectionButton(Button button) {
                app.controls.lightRevealButtons.add(button);
            }
        };
    }

    static CharacterLights.Host characterLights(DungeonMasterMapToolApplication app) {
        return new CharacterLights.Host() {
            @Override
            public boolean remoteReplica() {
                return app.remoteWorkspace.remoteWorkspaceReplica != null;
            }

            @Override
            public boolean remoteEditsAllowed() {
                return app.remoteWorkspace.remoteEditsReady() && !app.remoteWorkspace.remoteWorkspaceGestureInProgress()
                        && app.remoteOperationLink != null;
            }

            @Override
            public UUID remoteContextId() {
                return app.remoteWorkspace.remoteWorkspaceReplica.accepted().contextId();
            }

            @Override
            public CompletableFuture<JsonNode> remoteCommand(String domain, String action, JsonNode payload) {
                return app.remoteOperationLink.command(domain, action, payload);
            }

            @Override
            public void reportRemoteError(IOException error) {
                app.remoteSession.reportRemoteError(error);
            }

            @Override
            public OnlineSessionController onlineController() {
                return app.onlineController;
            }

            @Override
            public Collection<OnlineMapCoordinator.ParkedOnlineMap> onlinePlayerMaps() {
                return app.onlineMaps.onlinePlayerMaps.values();
            }

            @Override
            public OnlineMapCoordinator.ParkedOnlineMap parkedOnlineMap(DmProject players) {
                return app.onlineMaps.parkedOnlineMap(players);
            }
        };
    }

    static TokenEditing.Host tokens(DungeonMasterMapToolApplication app) {
        return new TokenEditing.Host() {
            @Override
            public Window owner() {
                return app.primaryStage;
            }

            @Override
            public void renderDm() {
                app.renderDm();
            }

            @Override
            public void renderPlayer() {
                app.playerWindow.renderPlayer();
            }

            @Override
            public void setActiveTool(EditorTool tool) {
                app.canvas.setActiveTool(tool);
            }

            @Override
            public void clearSingleSelection() {
                app.groupSelection.clearSingleSelection();
            }

            @Override
            public void clearGroup() {
                app.groupSelection.clearGroup();
            }

            @Override
            public void clipboardDefinitionChanged(DmProject.TokenDefinition definition) {
                app.clipboard.definitionChanged(definition);
            }

            @Override
            public void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label)
                    throws IOException {
                app.characterLights.setCharacterLight(lightId, settings, label);
            }

            @Override
            public boolean remoteReplica() {
                return app.remoteWorkspace.remoteWorkspaceReplica != null;
            }

            @Override
            public void requestRemoteCommit() {
                app.remoteWorkspace.requestRemoteWorkspaceCommit();
            }

            @Override
            public OnlineSessionController onlineController() {
                return app.onlineController;
            }

            @Override
            public OnlinePlayPanel onlinePanel() {
                return app.onlinePanel;
            }

            @Override
            public boolean adversaryRollsSecret() {
                return app.onlinePlay.adversaryRollsSecret();
            }

            @Override
            public void refreshActorTokenResources(Campaign campaign) {
                app.onlinePlay.refreshActorTokenResources(campaign);
            }
        };
    }

    static GroupSelection.Host groupSelection(DungeonMasterMapToolApplication app) {
        return new GroupSelection.Host() {
            @Override
            public boolean canvasInteractionInProgress() {
                return app.canvas.interactionInProgress();
            }

            @Override
            public boolean playerLaserActive() {
                return app.playerWindow.laserActive;
            }

            @Override
            public void finishPlayerViewportDrag() {
                app.playerViewport.finishPlayerViewportDrag();
            }

            @Override
            public void updateWorkspaceLighting() {
                app.updateWorkspaceLighting();
            }

            @Override
            public boolean remoteReplica() {
                return app.remoteWorkspace.remoteWorkspaceReplica != null;
            }

            @Override
            public void inputHappened() {
                app.lastInputNanos = System.nanoTime();
            }

            @Override
            public void renderDm() {
                app.renderDm();
            }

            @Override
            public void renderPlayer() {
                app.playerWindow.renderPlayer();
            }
        };
    }

    static TextEditing.Host text(DungeonMasterMapToolApplication app) {
        return new TextEditing.Host() {
            @Override
            public RoomFillService.Result roomAt(double worldX, double worldY) {
                return app.fogEditing.roomAt(worldX, worldY);
            }

            @Override
            public BitSet roomBarrier() {
                return app.fogEditing.roomBarrier;
            }

            @Override
            public void clearRoomPreview() {
                app.fogEditing.roomPreview = null;
            }

            @Override
            public void updateSelectionControls() {
                app.controls.updateSelectionControls();
            }

            @Override
            public void setActiveTool(EditorTool tool) {
                app.canvas.setActiveTool(tool);
            }

            @Override
            public void updateCanvasCursor() {
                app.canvas.updateCanvasCursor();
            }
        };
    }
}
