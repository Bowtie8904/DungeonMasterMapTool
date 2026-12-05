package dmmt.app;

import dmmt.model.DmProject;
import dmmt.online.Campaign;
import dmmt.ui.OnlinePlayPanel;
import dmmt.ui.TokenBrowser;
import java.io.File;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;

/**
 * Drag and drop onto the DM map: campaign actors and library tokens become tokens where they are dropped, image files
 * become image layers. Runs on the JavaFX application thread.
 */
final class MapDropTarget {
    private final DungeonMasterMapToolApplication app;

    MapDropTarget(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /** Accepts library tokens, campaign actors and image files dragged over the map. */
    void onDragOver(DragEvent event) {
        Dragboard board = event.getDragboard();
        if (board.hasContent(TokenBrowser.TOKEN)
                || board.hasContent(OnlinePlayPanel.ACTOR) && app.state.getProject() != null
                || board.hasFiles() && board.getFiles().stream().anyMatch(app.library::isImageFile)) {
            event.acceptTransferModes(TransferMode.COPY);
        }
        event.consume();
    }

    /** Places a dropped campaign actor or library token, or adds dropped image files as image layers. */
    void onDragDropped(DragEvent event) {
        Dragboard board = event.getDragboard();
        boolean success = false;
        if (board.hasContent(OnlinePlayPanel.ACTOR) && app.onlinePanel != null && app.state.getProject() != null) {
            Campaign campaign = app.onlinePanel.selectedCampaign();
            Campaign.Actor actor = app.onlinePanel.actorForDrop((String) board.getContent(OnlinePlayPanel.ACTOR));
            if (campaign != null && actor != null) {
                var world = app.renderer.screenToWorld(event.getX(), event.getY(), app.mapView.dmCanvas.getWidth(),
                        app.mapView.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera());
                app.tokenEditing.placeCampaignActor(campaign, actor, world.x(), world.y());
                success = true;
            }
        } else if (board.hasContent(TokenBrowser.TOKEN)) {
            DmProject.TokenDefinition definition = app.tokenBrowser.resolveDefinition((String) board.getContent(TokenBrowser.TOKEN));
            if (definition != null) {
                var world = app.renderer.screenToWorld(event.getX(), event.getY(), app.mapView.dmCanvas.getWidth(),
                        app.mapView.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera());
                app.tokenEditing.addToken(definition, world.x(), world.y());
                success = true;
            } else {
                app.status("The token no longer exists in the library.");
            }
        } else if (board.hasFiles()) {
            for (File file : board.getFiles()) {
                if (app.library.isImageFile(file)) {
                    app.imageImport.addImageLayerFromFile(file.toPath());
                    success = true;
                }
            }
        }
        event.setDropCompleted(success);
        event.consume();
    }
}
