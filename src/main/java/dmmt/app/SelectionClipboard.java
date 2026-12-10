package dmmt.app;

import javafx.application.Platform;
import java.io.IOException;
import dmmt.render.TokenArt;
import dmmt.log.Log;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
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
    private static final Log LOG = Log.of(SelectionClipboard.class);
    private final EditorState state;
    private final EditorHistory history;
    private final MapPointer pointer;
    private final StatusReporter reporter;
    private final GroupSelection groupSelection;
    private final TokenEditing tokenEditing;
    private final LightEditing lightEditing;
    private final TextEditing textEditing;
    private final OverlayEditing overlayEditing;

    CopiedItems copiedItems;

    SelectionClipboard(EditingContext context, GroupSelection groupSelection, TokenEditing tokenEditing,
                       LightEditing lightEditing, TextEditing textEditing, OverlayEditing overlayEditing) {
        this.state = context.state();
        this.history = context.history();
        this.pointer = context.pointer();
        this.reporter = context.reporter();
        this.groupSelection = groupSelection;
        this.tokenEditing = tokenEditing;
        this.lightEditing = lightEditing;
        this.textEditing = textEditing;
        this.overlayEditing = overlayEditing;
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

    /** Keeps the copied copy of an edited token definition in line, so pasting uses the edited look. */
    void definitionChanged(DmProject.TokenDefinition definition) {
        if (copiedItems != null && copiedItems.definitions.containsKey(definition.getId())) {
            copiedItems.definitions.put(definition.getId(), TokenLibraryService.copy(definition));
        }
    }

    /** Keys of the copyable items (lights, text boxes, effect shapes) in the current selection. */
    List<String> copyableKeys() {
        groupSelection.pruneGroup();
        List<String> keys = new ArrayList<>(state.getGroupKeys());
        if (keys.isEmpty()) {
            if (tokenEditing.findToken(state.getSelectedTokenId()) != null) {
                keys.add(GroupSelection.groupKey("token", state.getSelectedTokenId()));
            }
            if (state.getSelectedLight() != null && lightEditing.findLightById(state.getSelectedLight().getId()) != null) {
                keys.add(GroupSelection.groupKey("light", state.getSelectedLight().getId()));
            }
            if (textEditing.findTextBox(state.getSelectedTextId()) != null) {
                keys.add(GroupSelection.groupKey("text", state.getSelectedTextId()));
            }
            if (overlayEditing.findOverlay(state.getSelectedOverlayId()) != null) {
                keys.add(GroupSelection.groupKey("overlay", state.getSelectedOverlayId()));
            }
        }
        keys.removeIf(key -> key.startsWith("layer:"));
        return keys;
    }

    boolean copySelection() {
        List<String> keys = copyableKeys();
        if (keys.isEmpty()) {
            reporter.status("Select tokens, lights, effects or text boxes first, then copy them with Ctrl+C.");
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
                DmProject.TokenInstance token = tokenEditing.findToken(id);
                DmProject.TokenInstance copy = TokenEditing.cloneToken(token);
                if (tokenEditing.isAdversary(token)) {
                    copy.setPlayerVisible(false);
                    copy.setConditions(new ArrayList<>());
                    copy.setAdversaryState(new DaggerheartAdversary.CombatState(0, 0, 0, false));
                    copy.setMarkerColor(null);
                }
                content.tokens.add(copy);
                content.definitions.put(token.getDefinitionId(),
                        TokenLibraryService.copy(state.getProject().getTokenDefinitions().get(token.getDefinitionId())));
            } else if (key.startsWith("light:")) {
                content.lights.add(LightEditing.cloneLight(lightEditing.findLightById(id)));
            } else if (key.startsWith("text:")) {
                content.texts.add(textEditing.cloneText(textEditing.findTextBox(id)));
            } else {
                content.overlays.add(overlayEditing.cloneOverlay(overlayEditing.findOverlay(id)));
            }
            double[] bounds = groupSelection.groupBounds(key);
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
        reporter.status("Copied " + keys.size() + (keys.size() == 1 ? " item" : " items")
                + ". Paste with Ctrl+V, also on another map.");
        return true;
    }

    /** Pastes the copied items centered on the cursor as one undo step. */
    boolean pasteSelection() {
        String systemText = Clipboard.getSystemClipboard().getString();
        if (systemText != null && systemText.contains(DaggerheartAdversaryClipboard.FORMAT)) {
            pasteAdversary(systemText);
            return true;
        }
        CopiedItems content = copiedItems;
        if (content == null || content.isEmpty()) {
            return false;
        }
        textEditing.commitTextEdit();
        if (!content.texts.isEmpty() && !state.getProject().isTextLayerVisible()) {
            textEditing.setTextLayerVisible(true);
        }
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double targetDx = (pointer.hoverInsideCanvas ? pointer.hoverWorldX : camera.getX()) - content.centerX;
        double targetDy = (pointer.hoverInsideCanvas ? pointer.hoverWorldY : camera.getY()) - content.centerY;
        double dx = content.tokens.isEmpty() ? targetDx : tokenEditing.snapToken(targetDx, false);
        double dy = content.tokens.isEmpty() ? targetDy : tokenEditing.snapToken(targetDy, false);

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
            DmProject.OverlayShape copy = overlayEditing.cloneOverlay(source);
            copy.setId("overlay-" + UUID.randomUUID());
            overlayEditing.translateOverlay(copy, dx, dy);
            overlays.add(copy);
        }
        List<DmProject.TextBox> texts = new ArrayList<>();
        for (DmProject.TextBox source : content.texts) {
            DmProject.TextBox copy = textEditing.cloneText(source);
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
                if (definition.getAdversary() == null) state.getProject().getTokenDefinitions().putIfAbsent(id,
                        TokenLibraryService.copy(definition));
            });
            adversaryDefinitions.forEach((id, definition) -> state.getProject().getTokenDefinitions().put(id,
                    TokenLibraryService.copy(definition)));
            tokens.forEach(token -> tokenEditing.applyTokenState(token.getId(), token));
            for (DmProject.LightSource light : lights) {
                if (lightEditing.findLightById(light.getId()) == null) {
                    state.getProject().getLighting().getLights().add(LightEditing.cloneLight(light));
                }
            }
            overlays.forEach(shape -> overlayEditing.applyOverlayState(shape.getId(), shape));
            texts.forEach(box -> textEditing.applyTextState(box.getId(), box));
        };
        Runnable undo = () -> {
            tokens.forEach(token -> tokenEditing.applyTokenState(token.getId(), null));
            lights.forEach(light -> state.getProject().getLighting().getLights()
                    .removeIf(l -> light.getId().equals(l.getId())));
            overlays.forEach(shape -> overlayEditing.applyOverlayState(shape.getId(), null));
            texts.forEach(box -> textEditing.applyTextState(box.getId(), null));
            groupSelection.pruneGroup();
        };
        history.executeWithFog("Paste", redo, undo);

        int pasted = selectPasted(tokens, lights, overlays, texts);
        reporter.status("Pasted " + pasted + (pasted == 1 ? " item." : " items."));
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
                copy.setMarkerColor(null);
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
        groupSelection.clearGroup();
        groupSelection.clearSingleSelection();
        List<String> pasted = new ArrayList<>();
        tokens.forEach(t -> pasted.add(GroupSelection.groupKey("token", t.getId())));
        lights.forEach(l -> pasted.add(GroupSelection.groupKey("light", l.getId())));
        overlays.forEach(o -> pasted.add(GroupSelection.groupKey("overlay", o.getId())));
        texts.forEach(t -> pasted.add(GroupSelection.groupKey("text", t.getId())));
        if (pasted.size() == 1) {
            if (!tokens.isEmpty()) {
                state.setSelectedTokenId(tokens.get(0).getId());
            } else if (!lights.isEmpty()) {
                state.setSelectedLight(lightEditing.findLightById(lights.get(0).getId()));
            } else if (!overlays.isEmpty()) {
                state.setSelectedOverlayId(overlays.get(0).getId());
            } else {
                state.setSelectedTextId(texts.get(0).getId());
                textEditing.syncTextControls(textEditing.findTextBox(state.getSelectedTextId()));
            }
        } else {
            state.getGroupKeys().addAll(pasted);
        }
        return pasted.size();
    }

    /** Pastes an adversary exported by the browser as a hidden token at the cursor, as one undo step. */
    private void pasteAdversary(String json) {
        final DaggerheartAdversaryClipboard.Import imported;
        try {
            imported = new DaggerheartAdversaryClipboard().parse(json);
        } catch (IllegalArgumentException exception) {
            reporter.status("Could not paste adversary: " + exception.getMessage());
            return;
        }
        textEditing.commitTextEdit();
        DmProject.CameraState camera = state.getProject().getViews().getDmCamera();
        double x = tokenEditing.snapToken(pointer.hoverInsideCanvas ? pointer.hoverWorldX : camera.getX(), false);
        double y = tokenEditing.snapToken(pointer.hoverInsideCanvas ? pointer.hoverWorldY : camera.getY(), false);
        String definitionId = "adversary:" + UUID.randomUUID();
        DmProject.TokenDefinition definition = imported.tokenDefinition();
        definition.setId(definitionId);
        DmProject.TokenInstance token = DmProject.TokenInstance.builder()
                .id(UUID.randomUUID().toString())
                .definitionId(definitionId)
                .x(x)
                .y(y)
                .sizeTiles(1)
                .playerVisible(false)
                .adversaryState(new DaggerheartAdversary.CombatState(0, 0, 0, false))
                .conditions(new ArrayList<>())
                .build();
        history.execute("Paste adversary", () -> {
            state.getProject().getTokenDefinitions().put(definitionId, TokenLibraryService.copy(definition));
            tokenEditing.applyTokenState(token.getId(), token);
        }, () -> {
            tokenEditing.applyTokenState(token.getId(), null);
            state.getProject().getTokenDefinitions().remove(definitionId);
            tokenEditing.parkedAdversaryDefinitions.remove(definitionId);
        });
        state.setSelectedTokenId(token.getId());
        groupSelection.clearGroup();
        reporter.status("Pasted " + imported.adversary().getName() + ".");
        if (imported.imageUrl() != null && !imported.imageUrl().isBlank()) {
            Thread.startVirtualThread(() -> {
                final String image;
                try {
                    image = DaggerheartAdversaryClipboard.downloadLocalImage(imported.imageUrl());
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    LOG.warn("Adversary artwork import was interrupted", exception);
                    return;
                } catch (IOException | IllegalArgumentException exception) {
                    LOG.warn("Could not import adversary token artwork", exception);
                    Platform.runLater(() -> {
                        if (tokenEditing.findToken(token.getId()) != null) reporter.status("Could not load adversary artwork; see the application log.");
                    });
                    return;
                }
                Platform.runLater(() -> {
                    DmProject.TokenInstance current = tokenEditing.findToken(token.getId());
                    DmProject.TokenDefinition currentDefinition = current == null ? null
                            : state.getProject().getTokenDefinitions().get(current.getDefinitionId());
                    if (currentDefinition == null || !definitionId.equals(currentDefinition.getId())) return;
                    try {
                        TokenArt.applySource(currentDefinition, TokenArt.decode(image), image);
                    } catch (IOException | IllegalArgumentException exception) {
                        LOG.warn("Could not prepare adversary token artwork", exception);
                        reporter.status("Could not load adversary artwork; see the application log.");
                        return;
                    }
                    tokenEditing.tokenDefinitionChanged(currentDefinition);
                });
            });
        }
    }
}
