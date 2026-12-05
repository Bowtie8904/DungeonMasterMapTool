package dmmt.app;

import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.TokenGeometry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.scene.Cursor;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;

/**
 * Select & move: a click toggles doors and windows or selects what is under it, a drag moves the player viewport,
 * group, token, light, text box, effect or image layer, Alt + wheel changes the selected lights' radius and the wheel
 * over the selected token rotates it. What is picked first follows what is drawn on top.
 */
final class SelectToolHandler extends EditorToolHandler {
    SelectToolHandler(DungeonMasterMapToolApplication app) {
        super(app, EditorTool.SELECT, "Select: click a door/window icon to open or close it; drag lights, layers and the "
                + "player viewport. Right-click an element for options.", () -> Cursor.DEFAULT);
    }

    @Override
    public void onPress(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        // The viewport grab bar sits on top of everything else, like a window title bar.
        if (app.playerViewport.isOnPlayerViewportResetButton(world.x(), world.y())) {
            app.playerViewport.resetPlayerZoom();
            return;
        }
        if (app.playerViewport.isOnPlayerViewportTitleBar(world.x(), world.y())) {
            app.playerViewport.beginViewportDrag(event.getSceneX(), event.getSceneY(), world.x(), world.y());
            return;
        }
        if (app.wallEditing.toggleInteractableAt(world.x(), world.y())) {
            return;
        }
        if (app.groupSelection.pressGroupSelection(world.x(), world.y(), camera.getZoom(), event.isControlDown())) {
            return;
        }
        if (pressToken(event, world, camera)) {
            return;
        }
        app.state.setSelectedTokenId(null);
        if (app.lightEditing.pressLight(world.x(), world.y(), camera.getZoom())) {
            return;
        }
        if (app.textEditing.pressTextWithSelectTool(world.x(), world.y(), camera.getZoom(), event.getClickCount())) {
            return;
        }
        app.state.setSelectedTextId(null);
        if (app.overlayEditing.pressOverlayWithSelectTool(world.x(), world.y(), camera.getZoom())) {
            return;
        }
        app.state.setSelectedOverlayId(null);
        app.imageLayers.pressLayer(world.x(), world.y(), camera.getZoom());
    }

    /**
     * Selects the token under the cursor (or the selected token's resize or rotation handle) and starts dragging it. A
     * double click opens an adversary's stat block or a player character's sheet instead.
     */
    private boolean pressToken(MouseEvent event, CanvasMapRenderer.WorldPoint world, DmProject.CameraState camera) {
        TokenEditing tokens = app.tokenEditing;
        DmProject.TokenInstance tokenHandle = tokens.findToken(app.state.getSelectedTokenId());
        boolean handle = tokens.onTokenHandle(tokenHandle, world.x(), world.y(), camera.getZoom());
        boolean rotationHandle = tokens.onTokenRotationHandle(tokenHandle, world.x(), world.y(), camera.getZoom());
        DmProject.TokenInstance token = handle || rotationHandle ? tokenHandle : tokens.pickToken(world.x(), world.y());
        if (token == null) {
            return false;
        }
        if (!handle && !rotationHandle && event.getClickCount() == 2 && openTokenSheet(token)) {
            event.consume();
            return true;
        }
        app.groupSelection.clearSingleSelection();
        app.state.setSelectedTokenId(token.getId());
        tokens.beginTokenDrag(token, world.x(), world.y(), handle, rotationHandle);
        return true;
    }

    /** Opens the stat block of an adversary or the sheet of a player's character; false for other tokens. */
    private boolean openTokenSheet(DmProject.TokenInstance token) {
        if (app.tokenEditing.isAdversary(token)) {
            app.groupSelection.clearSingleSelection();
            app.state.setSelectedTokenId(token.getId());
            app.tokenEditing.openAdversaryStatblock(token.getId());
            return true;
        }
        if (token.getActorId() == null) {
            return false;
        }
        var campaign = app.onlineController == null ? null : app.onlineController.campaign();
        if (campaign == null || !campaign.getId().equals(token.getCampaignId())) {
            return false;
        }
        var actor = campaign.actor(token.getActorId());
        if (actor == null || campaign.player(actor.getOwnerId()) == null) {
            return false;
        }
        app.groupSelection.clearSingleSelection();
        app.state.setSelectedTokenId(token.getId());
        app.onlinePlay.openCharacterSheet(campaign, actor);
        return true;
    }

    @Override
    public void onDrag(MouseEvent event, CanvasMapRenderer.WorldPoint world) {
        GroupSelection group = app.groupSelection;
        if (group.marqueeActive) {
            group.marqueeCurrentX = world.x();
            group.marqueeCurrentY = world.y();
            return;
        }
        if (group.draggingGroup) {
            group.dragGroup(world.x(), world.y(), event.isShiftDown());
            return;
        }
        if (app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken) {
            app.tokenEditing.dragToken(world.x(), world.y(), event.isShiftDown());
            return;
        }
        if (app.textEditing.dragText(world.x(), world.y())) {
            return;
        }
        if (app.overlayEditing.dragOverlay(world.x(), world.y())) {
            return;
        }
        if (app.lightEditing.dragLight(world.x(), world.y())) {
            return;
        }
        app.imageLayers.dragLayer(world.x(), world.y());
    }

    @Override
    public boolean onReleaseBeforePan(MouseEvent event) {
        if (app.groupSelection.marqueeActive) {
            app.groupSelection.marqueeActive = false;
            app.groupSelection.selectInMarquee();
            return true;
        }
        if (app.groupSelection.draggingGroup) {
            app.groupSelection.finishGroupDrag();
            return true;
        }
        return false;
    }

    @Override
    public boolean onRelease(MouseEvent event) {
        if (app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken) {
            app.tokenEditing.finishTokenDrag();
            return true;
        }
        if (app.textEditing.finishTextDrag() || app.overlayEditing.finishOverlayDrag()) {
            return true;
        }
        app.lightEditing.recordLightDrag();
        app.imageLayers.recordLayerDrag();
        return false;
    }

    /** Alt + wheel changes the radius of every selected light by one tile and shows the new radius. */
    @Override
    public void onAltScroll(ScrollEvent event) {
        if (app.canvas.interactionInProgress() || app.groupSelection.draggingGroup || app.groupSelection.marqueeActive) {
            return;
        }
        List<String> ids = app.lightEditing.selectedLightIds();
        if (ids.isEmpty()) {
            return;
        }
        double cell = app.state.getProject().getMap().getGrid().getPixelsPerCell();
        List<DmProject.LightSource> before = new ArrayList<>();
        List<DmProject.LightSource> after = new ArrayList<>();
        double minRadius = Double.POSITIVE_INFINITY;
        double maxRadius = Double.NEGATIVE_INFINITY;
        for (String id : ids) {
            DmProject.LightSource light = app.lightEditing.findLightById(id);
            double radius = Math.max(cell, light.getRange() + Math.copySign(cell, event.getDeltaY()));
            minRadius = Math.min(minRadius, radius);
            maxRadius = Math.max(maxRadius, radius);
            if (!EditorMath.same(radius, light.getRange())) {
                before.add(LightEditing.cloneLight(light));
                DmProject.LightSource changed = LightEditing.cloneLight(light);
                changed.setRange(radius);
                after.add(changed);
            }
        }
        if (!after.isEmpty()) {
            app.editorHistory.executeWithFog("Change light range",
                    () -> after.forEach(app.lightEditing::applyLightState),
                    () -> before.forEach(app.lightEditing::applyLightState));
            app.status("Change light range.");
        }
        app.canvas.updateHover(event.getX(), event.getY());
        String label = ids.size() == 1
                ? String.format(Locale.ROOT, "Light radius: %.1f tiles", minRadius / cell)
                : String.format(Locale.ROOT, "Light radii: %.1f-%.1f tiles (%d lights)",
                        minRadius / cell, maxRadius / cell, ids.size());
        app.indicators.showSizeLabel(label, event.getX(), event.getY());
        app.renderDm();
    }

    /** The wheel over the selected token rotates it, unless Shift is held, a group is selected or a pointer tool runs. */
    @Override
    public boolean onScroll(ScrollEvent event, CanvasMapRenderer.WorldPoint point) {
        DmProject.TokenInstance selectedToken = app.tokenEditing.findToken(app.state.getSelectedTokenId());
        if (event.isShiftDown() || !app.state.getGroupKeys().isEmpty() || app.pointer.pingArmed
                || app.playerWindow.laserActive || app.pointer.laserToolActive || selectedToken == null
                || !TokenGeometry.contains(app.state.getProject(), selectedToken, point.x(), point.y())) {
            return false;
        }
        event.consume();
        if (event.getDeltaY() != 0 && !app.canvas.interactionInProgress() && !app.groupSelection.draggingGroup
                && !app.groupSelection.marqueeActive) {
            app.tokenEditing.changeToken(selectedToken.getId(), "Rotate token",
                    token -> token.setRotationDeg(TokenGeometry.normalizeDegrees(
                            token.getRotationDeg() + event.getDeltaY() / 4.0)));
            app.renderDm();
        }
        return true;
    }
}
