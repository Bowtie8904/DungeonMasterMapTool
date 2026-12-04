package dmmt;

import dmmt.model.DmProject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import dmmt.model.DaggerheartAdversary;
import dmmt.service.DaggerheartAdversaryClipboard;
import dmmt.service.TokenLibraryService;
import javafx.scene.input.Clipboard;

/**
 * Copy and paste of selected tokens, lights, effects and text boxes, also between maps. Pasting places the items
 * around the cursor as one undo step; adversary clipboard text from the browser pastes an adversary token.
 * <p>Runs on the JavaFX application thread.
 */
final class SelectionClipboard {
    private final DungeonMasterMapToolApplication app;

    CopiedItems copiedItems;

    SelectionClipboard(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /** Copied items in the coordinates of the map they came from; survives map switches. */
    static final class CopiedItems {
        final List<DmProject.TokenInstance> tokens = new ArrayList<>();
        final Map<String, DmProject.TokenDefinition> definitions = new LinkedHashMap<>();
        final List<DmProject.LightSource> lights = new ArrayList<>();
        final List<DmProject.OverlayShape> overlays = new ArrayList<>();
        final List<DmProject.TextBox> texts = new ArrayList<>();
        double centerX;
        double centerY;

        boolean isEmpty() {
            return tokens.isEmpty() && lights.isEmpty() && overlays.isEmpty() && texts.isEmpty();
        }
    }

    /** Keys of the copyable items (lights, text boxes, effect shapes) in the current selection. */
    List<String> copyableKeys() {
        app.groupSelection.pruneGroup();
        List<String> keys = new ArrayList<>(app.state.getGroupKeys());
        if (keys.isEmpty()) {
            if (app.tokenEditing.findToken(app.state.getSelectedTokenId()) != null) {
                keys.add(GroupSelection.groupKey("token", app.state.getSelectedTokenId()));
            }
            if (app.state.getSelectedLight() != null && app.lightEditing.findLightById(app.state.getSelectedLight().getId()) != null) {
                keys.add(GroupSelection.groupKey("light", app.state.getSelectedLight().getId()));
            }
            if (app.textEditing.findTextBox(app.state.getSelectedTextId()) != null) {
                keys.add(GroupSelection.groupKey("text", app.state.getSelectedTextId()));
            }
            if (app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()) != null) {
                keys.add(GroupSelection.groupKey("overlay", app.state.getSelectedOverlayId()));
            }
        }
        keys.removeIf(key -> key.startsWith("layer:"));
        return keys;
    }

    boolean copySelection() {
        List<String> keys = copyableKeys();
        if (keys.isEmpty()) {
            app.status("Select tokens, lights, effects or text boxes first, then copy them with Ctrl+C.");
            return false;
        }
        CopiedItems content = new CopiedItems();
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (String key : keys) {
            String id = GroupSelection.keyId(key);
            if (key.startsWith("token:")) {
                DmProject.TokenInstance token = app.tokenEditing.findToken(id);
                DmProject.TokenInstance copy = TokenEditing.cloneToken(token);
                if (app.tokenEditing.isAdversary(token)) {
                    copy.setPlayerVisible(false);
                    copy.setConditions(new ArrayList<>());
                    copy.setAdversaryState(new DaggerheartAdversary.CombatState(0, 0, 0, false));
                }
                content.tokens.add(copy);
                content.definitions.put(token.getDefinitionId(),
                        TokenLibraryService.copy(app.state.getProject().getTokenDefinitions().get(token.getDefinitionId())));
            } else if (key.startsWith("light:")) {
                content.lights.add(LightEditing.cloneLight(app.lightEditing.findLightById(id)));
            } else if (key.startsWith("text:")) {
                content.texts.add(app.textEditing.cloneText(app.textEditing.findTextBox(id)));
            } else {
                content.overlays.add(app.overlayEditing.cloneOverlay(app.overlayEditing.findOverlay(id)));
            }
            double[] bounds = app.groupSelection.groupBounds(key);
            if (bounds != null) {
                minX = Math.min(minX, bounds[0]);
                minY = Math.min(minY, bounds[1]);
                maxX = Math.max(maxX, bounds[2]);
                maxY = Math.max(maxY, bounds[3]);
            }
        }
        content.centerX = (minX + maxX) / 2.0;
        content.centerY = (minY + maxY) / 2.0;
        copiedItems = content;
        // A leftover adversary export on the system clipboard would otherwise win over the copied tokens when pasting.
        Clipboard.getSystemClipboard().clear();
        app.status("Copied " + keys.size() + (keys.size() == 1 ? " item" : " items")
                + ". Paste with Ctrl+V, also on another map.");
        return true;
    }

    /** Pastes the copied items centered on the cursor as one undo step. */
    boolean pasteSelection() {
        String systemText = Clipboard.getSystemClipboard().getString();
        if (systemText != null && systemText.contains(DaggerheartAdversaryClipboard.FORMAT)) {
            app.tokenEditing.pasteAdversary(systemText);
            return true;
        }
        CopiedItems content = copiedItems;
        if (content == null || content.isEmpty()) {
            return false;
        }
        app.textEditing.commitTextEdit();
        if (!content.texts.isEmpty() && !app.state.getProject().isTextLayerVisible()) {
            app.textEditing.setTextLayerVisible(true);
        }
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        double targetDx = (app.canvas.hoverInsideCanvas ? app.canvas.hoverWorldX : camera.getX()) - content.centerX;
        double targetDy = (app.canvas.hoverInsideCanvas ? app.canvas.hoverWorldY : camera.getY()) - content.centerY;
        double dx = content.tokens.isEmpty() ? targetDx : app.tokenEditing.snapToken(targetDx, false);
        double dy = content.tokens.isEmpty() ? targetDy : app.tokenEditing.snapToken(targetDy, false);

        List<DmProject.LightSource> lights = new ArrayList<>();
        for (DmProject.LightSource source : content.lights) {
            DmProject.LightSource copy = LightEditing.cloneLight(source);
            copy.setId("light-" + UUID.randomUUID());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            lights.add(copy);
        }
        List<DmProject.OverlayShape> overlays = new ArrayList<>();
        for (DmProject.OverlayShape source : content.overlays) {
            DmProject.OverlayShape copy = app.overlayEditing.cloneOverlay(source);
            copy.setId("overlay-" + UUID.randomUUID());
            app.overlayEditing.translateOverlay(copy, dx, dy);
            overlays.add(copy);
        }
        List<DmProject.TextBox> texts = new ArrayList<>();
        for (DmProject.TextBox source : content.texts) {
            DmProject.TextBox copy = app.textEditing.cloneText(source);
            copy.setRoomLabelAnchored(false);
            copy.setId("text-" + UUID.randomUUID());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            texts.add(copy);
        }

        Map<String, DmProject.TokenDefinition> adversaryDefinitions = new LinkedHashMap<>();
        List<DmProject.TokenInstance> tokens = copyTokens(content, dx, dy, adversaryDefinitions);

        Runnable redo = () -> {
            content.definitions.forEach((id, definition) -> {
                if (definition.getAdversary() == null) app.state.getProject().getTokenDefinitions().putIfAbsent(id,
                        TokenLibraryService.copy(definition));
            });
            adversaryDefinitions.forEach((id, definition) -> app.state.getProject().getTokenDefinitions().put(id,
                    TokenLibraryService.copy(definition)));
            tokens.forEach(token -> app.tokenEditing.applyTokenState(token.getId(), token));
            for (DmProject.LightSource light : lights) {
                if (app.lightEditing.findLightById(light.getId()) == null) {
                    app.state.getProject().getLighting().getLights().add(LightEditing.cloneLight(light));
                }
            }
            overlays.forEach(shape -> app.overlayEditing.applyOverlayState(shape.getId(), shape));
            texts.forEach(box -> app.textEditing.applyTextState(box.getId(), box));
        };
        Runnable undo = () -> {
            tokens.forEach(token -> app.tokenEditing.applyTokenState(token.getId(), null));
            lights.forEach(light -> app.state.getProject().getLighting().getLights()
                    .removeIf(l -> light.getId().equals(l.getId())));
            overlays.forEach(shape -> app.overlayEditing.applyOverlayState(shape.getId(), null));
            texts.forEach(box -> app.textEditing.applyTextState(box.getId(), null));
            app.groupSelection.pruneGroup();
        };
        app.editorHistory.executeWithFog("Paste", redo, undo);

        int pasted = selectPasted(tokens, lights, overlays, texts);
        app.status("Pasted " + pasted + (pasted == 1 ? " item." : " items."));
        return true;
    }

    /**
     * Copies of the copied tokens moved by {@code dx, dy}. Adversary tokens get their own copy of their definition,
     * collected in {@code adversaryDefinitions}, and start hidden, unhurt and without conditions.
     */
    private List<DmProject.TokenInstance> copyTokens(CopiedItems content, double dx, double dy,
                                                     Map<String, DmProject.TokenDefinition> adversaryDefinitions) {
        List<DmProject.TokenInstance> tokens = new ArrayList<>();
        for (DmProject.TokenInstance source : content.tokens) {
            var copy = TokenEditing.cloneToken(source);
            copy.setId(UUID.randomUUID().toString());
            DmProject.TokenDefinition sourceDefinition = content.definitions.get(source.getDefinitionId());
            if (sourceDefinition != null && sourceDefinition.getAdversary() != null) {
                // Each adversary token owns its definition; the copy keeps the original's color, shape and artwork.
                DmProject.TokenDefinition own = TokenLibraryService.copy(sourceDefinition);
                own.setId("adversary:" + UUID.randomUUID());
                adversaryDefinitions.put(own.getId(), own);
                copy.setDefinitionId(own.getId());
                copy.setPlayerVisible(false);
                copy.setConditions(new ArrayList<>());
                copy.setAdversaryState(new DaggerheartAdversary.CombatState(0, 0, 0, false));
            }
            if (copy.getLight() != null) {
                copy.getLight().setId(DmProject.tokenLightId(copy.getId()));
            }
            if (copy.getEquipmentLight() != null) copy.getEquipmentLight().setId("equipment-torch-" + copy.getId());
            copy.setX(copy.getX() + dx);
            copy.setY(copy.getY() + dy);
            tokens.add(copy);
        }
        return tokens;
    }

    /** Selects what was pasted: the single item, or all of them as a group; returns how many items were pasted. */
    private int selectPasted(List<DmProject.TokenInstance> tokens, List<DmProject.LightSource> lights,
                             List<DmProject.OverlayShape> overlays, List<DmProject.TextBox> texts) {
        app.groupSelection.clearGroup();
        app.groupSelection.clearSingleSelection();
        List<String> pasted = new ArrayList<>();
        tokens.forEach(t -> pasted.add(GroupSelection.groupKey("token", t.getId())));
        lights.forEach(l -> pasted.add(GroupSelection.groupKey("light", l.getId())));
        overlays.forEach(o -> pasted.add(GroupSelection.groupKey("overlay", o.getId())));
        texts.forEach(t -> pasted.add(GroupSelection.groupKey("text", t.getId())));
        if (pasted.size() == 1) {
            if (!tokens.isEmpty()) {
                app.state.setSelectedTokenId(tokens.get(0).getId());
            } else if (!lights.isEmpty()) {
                app.state.setSelectedLight(app.lightEditing.findLightById(lights.get(0).getId()));
            } else if (!overlays.isEmpty()) {
                app.state.setSelectedOverlayId(overlays.get(0).getId());
            } else {
                app.state.setSelectedTextId(texts.get(0).getId());
                app.textEditing.syncTextControls(app.textEditing.findTextBox(app.state.getSelectedTextId()));
            }
        } else {
            app.state.getGroupKeys().addAll(pasted);
        }
        return pasted.size();
    }
}
