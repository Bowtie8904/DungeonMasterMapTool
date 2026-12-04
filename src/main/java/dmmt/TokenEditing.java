package dmmt;

import dmmt.model.FogMask;
import dmmt.app.editor.EditorMath;
import dmmt.log.Log;
import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.service.Tuning;
import dmmt.ui.Dialogs;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import javafx.scene.layout.HBox;
import javafx.scene.paint.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import dmmt.model.DaggerheartAdversary;
import dmmt.online.Campaign;
import dmmt.online.OnlineTokenConditions;
import dmmt.render.TokenArt;
import dmmt.render.TokenGeometry;
import dmmt.service.DaggerheartAdversaryClipboard;
import dmmt.service.TokenLibraryService;
import dmmt.ui.AdversaryRollWindow;
import dmmt.ui.AdversaryStatblockWindow;
import dmmt.ui.OnlineConditionDialog;
import dmmt.ui.TokenEditor;
import java.util.Collection;
import java.util.HashMap;
import java.util.Objects;
import java.util.stream.Collectors;
import javafx.geometry.VPos;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * Editing tokens: adding, moving, resizing, rotating and removing them, adversary statblocks and tracks,
 * conditions, token lights, player moves from online play, and placing campaign actors on the map.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class TokenEditing {
    private static final Log LOG = Log.of(TokenEditing.class);
    private final DungeonMasterMapToolApplication app;
    DmProject.TokenInstance tokenDragBefore;
    boolean draggingToken;
    boolean resizingToken;
    boolean rotatingToken;
    double tokenPressX;
    double tokenPressY;
    final Map<String, AdversaryStatblockWindow> adversaryWindows = new HashMap<>();
    /** Definitions of removed adversary tokens, kept only so undo can restore them. */
    final Map<String, DmProject.TokenDefinition> parkedAdversaryDefinitions = new HashMap<>();
    EditorHistory.Action lastPlayerMove;
    String lastPlayerMoveToken;
    long lastPlayerMoveAt;

    /** Fog before a drag of a token that carries light, so undo also restores what its light revealed. */
    FogMask.Snapshot tokenDragFogBefore;

    TokenEditing(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    void tokenDefinitionChanged(DmProject.TokenDefinition definition) {
        if (app.state.getProject().getTokenDefinitions().containsKey(definition.getId())) {
            app.state.getProject().getTokenDefinitions().put(definition.getId(), TokenLibraryService.copy(definition));
            app.editorHistory.bumpVersion();
            app.remoteWorkspace.requestRemoteWorkspaceCommit();
        }
        if (app.groupSelection.copiedItems != null && app.groupSelection.copiedItems.definitions.containsKey(definition.getId())) {
            app.groupSelection.copiedItems.definitions.put(definition.getId(), TokenLibraryService.copy(definition));
        }
        app.renderDm();
        app.playerWindow.renderPlayer();
    }

    DmProject.TokenInstance findToken(String id) {
        return id == null ? null : app.state.getProject().getTokens().stream().filter(t -> id.equals(t.getId())).findFirst().orElse(null);
    }

    boolean isAdversary(DmProject.TokenInstance token) {
        DmProject.TokenDefinition definition = token == null ? null
                : app.state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        return definition != null && definition.getAdversary() != null;
    }

    void openAdversaryStatblock(String id) {
        DmProject.TokenInstance token = findToken(id);
        DmProject.TokenDefinition definition = token == null ? null
                : app.state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        if (definition == null || definition.getAdversary() == null) return;
        AdversaryStatblockWindow existing = adversaryWindows.get(id);
        if (existing != null && existing.isShowing()) {
            existing.refresh();
            existing.focus();
            return;
        }
        var window = new AdversaryStatblockWindow(app.primaryStage, () -> findToken(id),
                () -> {
                    DmProject.TokenInstance current = findToken(id);
                    return current == null ? null : app.state.getProject().getTokenDefinitions().get(current.getDefinitionId());
                },
                (label, mutation) -> changeToken(id, label, mutation),
                (label, expression, attack, experiences) -> {
                    if (app.onlineController == null || !app.onlineController.running()) {
                        app.status("Start an online session to roll into the chat.");
                        return;
                    }
                    Optional<String> roll = attack
                            ? AdversaryRollWindow.show(app.primaryStage, label, expression, experiences)
                            : Optional.of(expression);
                    roll.ifPresent(value -> {
                        // Public roll, secret when the chat's secret-roll toggle (ui.chat.secretRoll) is on.
                        String error = value == null || value.isBlank() ? "Enter dice to roll."
                                : app.onlineController.rollDice(value, null, app.onlinePlay.adversaryRollsSecret());
                        if (error != null) app.status(error);
                    });
                },
                (label, trait) -> {
                    if (app.onlineController == null || !app.onlineController.running()) {
                        app.status("Start an online session to send player reaction prompts.");
                    } else {
                        app.onlineController.sendReactionPrompt(trait);
                    }
                },
                (adversaryName, name, classification, text) -> {
                    if (app.onlineController == null || !app.onlineController.running()) {
                        app.status("Start an online session to link features in the chat.");
                        return;
                    }
                    String error = app.onlineController.shareAdversaryFeature(adversaryName, name, classification, text);
                    app.status(error != null ? error : name + " linked in chat.");
                });
        adversaryWindows.put(id, window);
    }

    static DmProject.TokenInstance cloneToken(DmProject.TokenInstance token) {
        return DmProject.TokenInstance.builder().id(token.getId()).definitionId(token.getDefinitionId())
                .x(token.getX()).y(token.getY()).sizeTiles(token.getSizeTiles())
                .rotationDeg(token.getRotationDeg())
                .playerVisible(token.isPlayerVisible()).nameVisible(token.isNameVisible())
                .actorId(token.getActorId()).campaignId(token.getCampaignId())
                .conditions(token.getConditions() == null ? new ArrayList<>()
                        : token.getConditions().stream().map(condition -> condition == null ? null
                        : new DmProject.TokenCondition(condition.getId(), condition.getType(),
                        condition.getName(), condition.getIconId()))
                        .collect(Collectors.toCollection(ArrayList::new)))
                .adversaryState(token.getAdversaryState() == null ? null
                        : new DaggerheartAdversary.CombatState(token.getAdversaryState().getMarkedHp(),
                        token.getAdversaryState().getMarkedStress(), token.getAdversaryState().getTokens(),
                        token.getAdversaryState().isDead()))
                .light(token.getLight() == null ? null : LightEditing.cloneLight(token.getLight()))
                .equipmentLight(token.getEquipmentLight() == null ? null : LightEditing.cloneLight(token.getEquipmentLight())).build();
    }

    void applyTokenState(String id, DmProject.TokenInstance state) {
        int index = -1;
        for (int i = 0; i < app.state.getProject().getTokens().size(); i++) {
            if (id.equals(app.state.getProject().getTokens().get(i).getId())) {
                index = i;
                break;
            }
        }
        if (state == null) {
            if (index >= 0) {
                String definitionId = app.state.getProject().getTokens().remove(index).getDefinitionId();
                dropUnusedAdversaryDefinition(definitionId);
            }
            if (id.equals(app.state.getSelectedTokenId())) app.state.setSelectedTokenId(null);
        } else {
            DmProject.TokenDefinition parked = parkedAdversaryDefinitions.remove(state.getDefinitionId());
            if (parked != null) app.state.getProject().getTokenDefinitions().putIfAbsent(parked.getId(), parked);
            if (index >= 0) app.state.getProject().getTokens().set(index, cloneToken(state));
            else app.state.getProject().getTokens().add(cloneToken(state));
        }
    }

    /** Adversary definitions belong to a single token, so they are dropped from the project with it. */
    void dropUnusedAdversaryDefinition(String definitionId) {
       DmProject.TokenDefinition definition = app.state.getProject().getTokenDefinitions().get(definitionId);
       if (definition == null || definition.getAdversary() == null
               || app.state.getProject().getTokens().stream().anyMatch(t -> definitionId.equals(t.getDefinitionId()))) return;
       parkedAdversaryDefinitions.put(definitionId, app.state.getProject().getTokenDefinitions().remove(definitionId));
    }

    double snapToken(double value, boolean free) {
        double step = app.state.getProject().getMap().getGrid().getPixelsPerCell() / 2;
        return free ? value : Math.round(value / step) * step;
    }

    String tokenName(DmProject.TokenInstance token) {
        DmProject.TokenDefinition definition = app.state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        return definition == null || definition.getName() == null ? token.getDefinitionId() : definition.getName();
    }

    void addToken(DmProject.TokenDefinition definition, double x, double y) {
        app.canvas.setActiveTool(EditorTool.SELECT);
        app.groupSelection.clearSingleSelection();
        DmProject.TokenDefinition placed = TokenLibraryService.copy(definition);
        if (placed.getAdversary() != null)
            placed.setId("adversary:" + UUID.randomUUID());
        app.state.getProject().getTokenDefinitions().put(placed.getId(), placed);
        DmProject.TokenInstance token = DmProject.TokenInstance.builder().id(UUID.randomUUID().toString())
                .definitionId(placed.getId()).x(snapToken(x, false)).y(snapToken(y, false))
                .sizeTiles(placed.getSizeTiles())
                .adversaryState(placed.getAdversary() == null ? null
                        : new DaggerheartAdversary.CombatState(0, 0, 0, false)).build();
        app.editorHistory.execute("Place token", () -> applyTokenState(token.getId(), token),
                () -> applyTokenState(token.getId(), null));
        app.state.setSelectedTokenId(token.getId());
        app.dmCanvas.requestFocus();
        app.status("Placed " + definition.getName() + " (hidden from players). Drag to move; Shift moves freely.");
    }

    void removeToken(String id) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null) return;
        LOG.info("Removing token '{}'", tokenName(token));
        DmProject.TokenInstance before = cloneToken(token);
        app.editorHistory.execute("Remove token", () -> applyTokenState(id, null), () -> applyTokenState(id, before));
    }

    void changeToken(String id, String label, Consumer<DmProject.TokenInstance> change) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null) return;
        DmProject.TokenInstance before = cloneToken(token), after = cloneToken(token);
        change.accept(after);
        if (!before.equals(after)) {
            LOG.info("Token '{}': {}", tokenName(token), label);
            app.editorHistory.execute(label, () -> applyTokenState(id, after), () -> applyTokenState(id, before));
        }
    }

    /** Applies a player's move tick; ticks of one drag are merged into a single undo step. */
    void applyPlayerMove(String id, double x, double y) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null) return;
        long now = System.nanoTime();
        EditorHistory.Action top = app.editorHistory.peekUndo();
        if (app.remoteWorkspace.remoteWorkspaceReplica == null && top != null && top == lastPlayerMove && id.equals(lastPlayerMoveToken)
                && now - lastPlayerMoveAt < 2_000_000_000L) {
            DmProject.TokenInstance after = cloneToken(token);
            after.setX(x);
            after.setY(y);
            applyTokenState(id, after);
            lastPlayerMove = new EditorHistory.Action(top.label(), () -> applyTokenState(id, after), top.undo());
            app.editorHistory.replaceLatest(lastPlayerMove);
            app.remoteWorkspace.requestRemoteWorkspaceCommit();
        } else {
            changeToken(id, "Move token (player)", t -> { t.setX(x); t.setY(y); });
            EditorHistory.Action pushed = app.editorHistory.peekUndo();
            lastPlayerMove = pushed != null && "Move token (player)".equals(pushed.label()) ? pushed : null;
            lastPlayerMoveToken = id;
        }
        lastPlayerMoveAt = now;
    }

    DmProject.TokenInstance pickToken(double x, double y) {
        for (int i = app.state.getProject().getTokens().size() - 1; i >= 0; i--) {
            DmProject.TokenInstance token = app.state.getProject().getTokens().get(i);
            if (TokenGeometry.contains(app.state.getProject(), token, x, y)) return token;
        }
        return null;
    }

    boolean onTokenHandle(DmProject.TokenInstance token, double x, double y, double zoom) {
        if (token == null) return false;
        double r = token.getSizeTiles() * app.state.getProject().getMap().getGrid().getPixelsPerCell() / 2;
        var point = TokenGeometry.toWorld(token, r, r);
        return EditorMath.distance(x, y, point.getX(), point.getY()) <= 10 / Math.max(.01, zoom);
    }

    boolean onTokenRotationHandle(DmProject.TokenInstance token, double x, double y, double zoom) {
        if (token == null) return false;
        double r = token.getSizeTiles() * app.state.getProject().getMap().getGrid().getPixelsPerCell() / 2;
        var point = TokenGeometry.toWorld(token, 0, -r - 24 / Math.max(.01, zoom));
        return EditorMath.distance(x, y, point.getX(), point.getY()) <= 10 / Math.max(.01, zoom);
    }

    /** True when moving these group keys can change persistent light reveals (free lights or tokens with a light). */
    boolean movesFogLight(Collection<String> keys) {
        return keys.stream().anyMatch(key -> key.startsWith("light:")
                || key.startsWith("token:") && findToken(GroupSelection.keyId(key)) != null
                && (findToken(GroupSelection.keyId(key)).getLight() != null || findToken(GroupSelection.keyId(key)).getEquipmentLight() != null));
    }

    void finishTokenDrag() {
        if (tokenDragBefore != null) {
            DmProject.TokenInstance current = findToken(tokenDragBefore.getId());
            if (current != null && !current.equals(tokenDragBefore)) {
                var before = tokenDragBefore;
                var after = cloneToken(current);
                LOG.info("Token '{}': {}", tokenName(current),
                        rotatingToken ? "rotated" : resizingToken ? "resized" : "moved");
                String label = rotatingToken ? "Rotate token" : resizingToken ? "Resize token" : "Move token";
                Runnable redo = () -> applyTokenState(after.getId(), after);
                Runnable undo = () -> applyTokenState(before.getId(), before);
                if (tokenDragFogBefore != null) {
                    app.editorHistory.recordWithFog(label, tokenDragFogBefore, redo, undo);
                } else {
                    app.editorHistory.record(label, redo, undo);
                }
            }
        }
        tokenDragBefore = null;
        tokenDragFogBefore = null;
        draggingToken = false;
        resizingToken = false;
        rotatingToken = false;
    }

    void showTokenContextMenu(DmProject.TokenInstance token, double screenX, double screenY) {
        String id = token.getId();
        CheckMenuItem visible = new CheckMenuItem("Visible to players");
        visible.setSelected(token.isPlayerVisible());
        visible.setOnAction(e -> changeToken(id, "Change token visibility", t -> t.setPlayerVisible(visible.isSelected())));
        CheckMenuItem name = new CheckMenuItem("Show name (DM only)");
        name.setSelected(token.isNameVisible());
        name.setOnAction(e -> changeToken(id, "Change token name tag", t -> t.setNameVisible(name.isSelected())));
        MenuItem size = new MenuItem("Resize...");
        size.setOnAction(e -> Dialogs.askText(app.primaryStage, "Token size", "Diameter / side length in tiles (0.5-tile steps)",
                MaterialDesignR.RESIZE, "Resize", Double.toString(token.getSizeTiles()), value -> {
                    try {
                        double number = Double.parseDouble(value);
                        return Double.isFinite(number) && number >= .5 && number * 2 == Math.rint(number * 2)
                                ? null : "Enter a positive multiple of 0.5 tiles.";
                    } catch (NumberFormatException ex) { return "Enter a number."; }
                }).ifPresent(value -> changeToken(id, "Resize token", t -> t.setSizeTiles(Double.parseDouble(value)))));
        MenuItem remove = new MenuItem("Remove token from map");
        remove.setOnAction(e -> removeToken(id));
        List<MenuItem> items = new ArrayList<>(List.of(visible, name, size));
        if (isAdversary(token)) {
            items.add(adversaryTrackMenu(token, true));
            items.add(adversaryTrackMenu(token, false));
            MenuItem edit = new MenuItem("Edit token appearance...");
            edit.setOnAction(e -> editAdversaryToken(token));
            items.add(edit);
        }
        if (app.onlinePanel != null) {
            items.add(tokenConditionsMenu(token));
        }
        if (app.onlinePanel != null && token.getActorId() == null) {
            String mapId = app.state.getMultiLevelManifest() != null ? app.state.getMultiLevelManifest().getId() : app.state.getProject().getId();
            items.add(app.onlinePanel.tokenControlMenu(mapId, token));
        }
        items.addAll(tokenLightMenuItems(token));
        items.add(new SeparatorMenuItem());
        items.add(remove);
        app.lightEditing.hideLightMenu();
        app.lightEditing.activeLightMenu = new ContextMenu(items.toArray(new MenuItem[0]));
        app.lightEditing.activeLightMenu.show(app.dmCanvas, screenX, screenY);
    }

    List<MenuItem> tokenLightMenuItems(DmProject.TokenInstance token) {
        String id = token.getId();
        var items = new ArrayList<MenuItem>();
        DmProject.LightSource attached = token.getLight();
        DmProject.LightSource equipment = token.getEquipmentLight();
        if (attached == null) {
            MenuItem addLight = new MenuItem(equipment == null ? "Add light (torch)" : "Add additional light (torch)");
            addLight.setOnAction(e -> addTokenLight(id));
            items.add(addLight);
        } else {
            Menu lightMenu = new Menu("Light");
            lightMenu.getItems().addAll(app.lightEditing.lightMenuItems(attached, false));
            items.add(lightMenu);
        }
        if (equipment != null && Tuning.ONLINE_CHARACTER_LIGHT_CONTROLS.get()) {
            Menu lightMenu = new Menu(attached == null ? "Light" : "Character light");
            lightMenu.getItems().addAll(app.lightEditing.lightMenuItems(equipment, false));
            MenuItem reset = new MenuItem("Reset character light");
            reset.setOnAction(e -> {
                try {
                    app.lightEditing.setCharacterLight(equipment.getId(), null, "Reset character light");
                } catch (IOException | IllegalArgumentException ex) {
                    Dialogs.error(app.primaryStage, "Could not reset character light", ex.getMessage());
                }
            });
            lightMenu.getItems().addAll(new SeparatorMenuItem(), reset);
            items.add(lightMenu);
        }
        return items;
    }

    /** Quick HP / Stress marking for an adversary token, so the statblock does not need to be open. */
    MenuItem adversaryTrackMenu(DmProject.TokenInstance token, boolean hp) {
        String id = token.getId();
        var adversary = app.state.getProject().getTokenDefinitions().get(token.getDefinitionId()).getAdversary();
        int max = Math.max(0, hp ? adversary.getMaxHp() : adversary.getMaxStress());
        var state = token.getAdversaryState();
        int[] marked = {state == null ? 0 : hp ? state.getMarkedHp() : state.getMarkedStress()};
        Label name = new Label(hp ? "HP" : "Stress");
        name.setMinWidth(46);
        Label value = new Label();
        value.setMinWidth(40);
        value.setAlignment(Pos.CENTER);
        Button less = new Button("-");
        Button more = new Button("+");
        Runnable update = () -> {
            value.setText(marked[0] + " / " + max);
            less.setDisable(marked[0] <= 0);
            more.setDisable(marked[0] >= max);
        };
        less.setOnAction(e -> {
            marked[0] = Math.max(0, marked[0] - 1);
            setAdversaryMarks(id, hp, marked[0]);
            update.run();
        });
        more.setOnAction(e -> {
            marked[0] = Math.min(max, marked[0] + 1);
            setAdversaryMarks(id, hp, marked[0]);
            update.run();
        });
        update.run();
        HBox row = new HBox(6, name, less, value, more);
        row.setAlignment(Pos.CENTER_LEFT);
        CustomMenuItem item = new CustomMenuItem(row, false);
        return item;
    }

    void setAdversaryMarks(String id, boolean hp, int value) {
        changeToken(id, hp ? "Change adversary HP" : "Change adversary Stress", t -> {
            var state = t.getAdversaryState() == null
                    ? new DaggerheartAdversary.CombatState(0, 0, 0, false) : t.getAdversaryState();
            if (hp) state.setMarkedHp(value);
            else state.setMarkedStress(value);
            t.setAdversaryState(state);
        });
        var window = adversaryWindows.get(id);
        if (window != null && window.isShowing()) window.refresh();
    }

    void editAdversaryToken(DmProject.TokenInstance token) {
        DmProject.TokenDefinition current = app.state.getProject().getTokenDefinitions().get(token.getDefinitionId());
        if (current == null) return;
        TokenEditor.show(app.primaryStage, current, null).ifPresent(edited -> {
            DmProject.TokenDefinition before = TokenLibraryService.copy(current);
            DmProject.TokenDefinition after = TokenLibraryService.copy(edited);
            after.setId(before.getId());
            after.setAdversary(before.getAdversary());
            String definitionId = before.getId();
            app.editorHistory.execute("Edit adversary token", () -> {
                app.state.getProject().getTokenDefinitions().put(definitionId, TokenLibraryService.copy(after));
                tokenDefinitionChanged(after);
            }, () -> {
                app.state.getProject().getTokenDefinitions().put(definitionId, TokenLibraryService.copy(before));
                tokenDefinitionChanged(before);
            });
        });
    }

    Menu tokenConditionsMenu(DmProject.TokenInstance token) {
        Menu menu = new Menu("Conditions");
        List<DmProject.TokenCondition> active = token.getConditions() == null
                ? List.of() : token.getConditions();
        for (String type : List.of("hidden", "restrained", "vulnerable")) {
            String conditionName = OnlineTokenConditions.builtInName(type);
            DmProject.TokenCondition condition = active.stream()
                    .filter(item -> type.equals(item.getType())).findFirst().orElse(null);
            CheckMenuItem item = new CheckMenuItem(conditionName);
            item.setSelected(condition != null);
            item.setOnAction(event -> setOnlineTokenCondition(token, type, conditionName,
                    condition == null ? type : condition.getId(),
                    OnlineTokenConditions.iconId(type, null), item.isSelected()));
            menu.getItems().add(item);
        }
        for (DmProject.TokenCondition condition : active) {
            if (!"custom".equals(condition.getType())) continue;
            CheckMenuItem item = new CheckMenuItem(condition.getName());
            item.setSelected(true);
            item.setOnAction(event -> setOnlineTokenCondition(token, "custom", condition.getName(),
                    condition.getId(), OnlineTokenConditions.iconId("custom", condition.getIconId()),
                    item.isSelected()));
            menu.getItems().add(item);
        }
        menu.getItems().add(new SeparatorMenuItem());
        MenuItem custom = new MenuItem("Add custom condition...");
        custom.setOnAction(event -> OnlineConditionDialog.show(app.primaryStage)
                .ifPresent(value -> setOnlineTokenCondition(token, "custom", value.name(), null,
                        value.iconId(), true)));
        menu.getItems().add(custom);
        return menu;
    }

    void setOnlineTokenCondition(DmProject.TokenInstance token, String type, String name,
                                        String conditionId, String iconId, boolean enabled) {
        if (app.onlinePanel == null) return;
        app.onlinePanel.setTokenCondition(token.getId(), type, name, conditionId, iconId, enabled)
                .whenComplete((result, error) -> Platform.runLater(() -> {
                    if (error != null) {
                        Dialogs.error(app.primaryStage, "Could not update condition",
                                Objects.requireNonNullElse(error.getMessage(), "The condition update failed."));
                    } else if (result == null || !result.ok()) {
                        Dialogs.error(app.primaryStage, "Could not update condition",
                                result == null ? "The condition update failed." : result.reason());
                    }
                }));
    }

    void addTokenLight(String id) {
        DmProject.TokenInstance token = findToken(id);
        if (token == null || token.getLight() != null) return;
        DmProject.LightSource light = app.lightEditing.presetLight(DmProject.tokenLightId(id), token.getX(), token.getY(), LightEditing.LightPreset.TORCH);
        DmProject.TokenInstance before = cloneToken(token);
        DmProject.TokenInstance after = cloneToken(token);
        after.setLight(light);
        LOG.info("Token '{}': added light", tokenName(token));
        app.editorHistory.executeWithFog("Add token light", () -> applyTokenState(id, after), () -> applyTokenState(id, before));
        app.status("Added a torch to the token. Right-click it to change the light.");
    }

    void drawTokenSelection(GraphicsContext gc) {
        DmProject.TokenInstance token = findToken(app.state.getSelectedTokenId());
        if (token == null) return;
        var camera = app.state.getProject().getViews().getDmCamera();
        double x = app.renderer.worldToScreenX(token.getX(), app.dmCanvas.getWidth(), camera);
        double y = app.renderer.worldToScreenY(token.getY(), app.dmCanvas.getHeight(), camera);
        double r = token.getSizeTiles() * app.state.getProject().getMap().getGrid().getPixelsPerCell() * camera.getZoom() / 2;
        gc.save();
        gc.translate(x, y);
        gc.rotate(token.getRotationDeg());
        gc.setStroke(Color.YELLOW);
        gc.setLineWidth(1.5);
        gc.setLineDashes(6, 4);
        gc.strokeRect(-r, -r, r * 2, r * 2);
        gc.setFill(Color.YELLOW);
        gc.fillRect(r - 4, r - 4, 8, 8);
        gc.setLineDashes();
        gc.strokeLine(0, -r, 0, -r - 16);
        gc.setFill(Color.web("#222222"));
        gc.fillOval(-9, -r - 33, 18, 18);
        gc.strokeOval(-9, -r - 33, 18, 18);
        gc.setFill(Color.YELLOW);
        gc.setFont(Font.font("System", 15));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.fillText("\u21bb", 0, -r - 24);
        gc.restore();
    }

    void pasteAdversary(String json) {
        final DaggerheartAdversaryClipboard.Import imported;
        try {
            imported = new DaggerheartAdversaryClipboard().parse(json);
        } catch (IllegalArgumentException exception) {
            app.status("Could not paste adversary: " + exception.getMessage());
            return;
        }
        app.textEditing.commitTextEdit();
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        double x = snapToken(app.canvas.hoverInsideCanvas ? app.canvas.hoverWorldX : camera.getX(), false);
        double y = snapToken(app.canvas.hoverInsideCanvas ? app.canvas.hoverWorldY : camera.getY(), false);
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
        app.editorHistory.execute("Paste adversary", () -> {
            app.state.getProject().getTokenDefinitions().put(definitionId, TokenLibraryService.copy(definition));
            applyTokenState(token.getId(), token);
        }, () -> {
            applyTokenState(token.getId(), null);
            app.state.getProject().getTokenDefinitions().remove(definitionId);
            parkedAdversaryDefinitions.remove(definitionId);
        });
        app.state.setSelectedTokenId(token.getId());
        app.groupSelection.clearGroup();
        app.status("Pasted " + imported.adversary().getName() + ".");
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
                        if (findToken(token.getId()) != null) app.status("Could not load adversary artwork; see the application log.");
                    });
                    return;
                }
                Platform.runLater(() -> {
                    DmProject.TokenInstance current = findToken(token.getId());
                    DmProject.TokenDefinition currentDefinition = current == null ? null
                            : app.state.getProject().getTokenDefinitions().get(current.getDefinitionId());
                    if (currentDefinition == null || !definitionId.equals(currentDefinition.getId())) return;
                    try {
                        TokenArt.applySource(currentDefinition, TokenArt.decode(image), image);
                    } catch (IOException | IllegalArgumentException exception) {
                        LOG.warn("Could not prepare adversary token artwork", exception);
                        app.status("Could not load adversary artwork; see the application log.");
                        return;
                    }
                    tokenDefinitionChanged(currentDefinition);
                });
            });
        }
    }

    static boolean isForeignActorToken(DmProject.TokenInstance token, Campaign campaign) {
        return token.getActorId() != null && (campaign == null || !campaign.getId().equals(token.getCampaignId()));
    }

    void placeCampaignActor(Campaign campaign, Campaign.Actor actor) {
        if (app.state.getProject() == null) return;
        var world = app.renderer.screenToWorld(app.dmCanvas.getWidth() / 2, app.dmCanvas.getHeight() / 2, app.dmCanvas.getWidth(),
                app.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera());
        placeCampaignActor(campaign, actor, world.x(), world.y());
    }

    void placeCampaignActor(Campaign campaign, Campaign.Actor actor,
                                    double worldX, double worldY) {
        if (app.state.getProject() == null || campaign == null || actor == null) return;
        refreshActorTokenResources(campaign);
        String definitionId = "actor:" + actor.getId();
        DmProject.TokenDefinition definition = DmProject.TokenDefinition.builder().id(definitionId)
                .name(actor.getName()).build();
        if (actor.getArtwork() != null) {
            definition.setImage(app.onlineController.store().artworkPath(campaign.getId(), actor.getArtwork()).toUri().toString());
        }
        if (actor.getTokenArtwork() != null) {
            definition.setSizeTiles(actor.getTokenArtwork().getSizeTiles());
            definition.setColor(actor.getTokenArtwork().getColor());
            definition.setBorder(false);
        }
        app.state.getProject().getTokenDefinitions().put(definitionId, definition);
        DmProject.TokenInstance token = DmProject.TokenInstance.builder().id(UUID.randomUUID().toString())
                .definitionId(definitionId).x(snapToken(worldX, false)).y(snapToken(worldY, false))
                .sizeTiles(definition.getSizeTiles())
                .actorId(actor.getId()).campaignId(campaign.getId()).build();
        try {
            app.onlineController.inheritActorConditions(campaign, token, app.state.getProject().getMap().getGrid().getPixelsPerCell());
        } catch (IOException | IllegalArgumentException ex) {
            app.status("Could not place actor: could not load character conditions or lights: " + ex.getMessage());
            return;
        }
        app.editorHistory.execute("Place actor", () -> applyTokenState(token.getId(), token),
                () -> applyTokenState(token.getId(), null));
        app.state.setSelectedTokenId(token.getId());
        app.status("Placed actor " + actor.getName() + " (hidden from players until revealed).");
    }

    void locateOrPlaceCampaignActor(Campaign campaign, Campaign.Actor actor) {
        if (app.state.getProject() == null || campaign == null || actor == null) return;
        DmProject.TokenInstance placed = app.state.getProject().getTokens().stream()
                .filter(token -> actor.getId().equals(token.getActorId())
                        && campaign.getId().equals(token.getCampaignId()))
                .filter(token -> token.getId().equals(app.state.getSelectedTokenId()))
                .findFirst()
                .orElseGet(() -> app.state.getProject().getTokens().stream()
                        .filter(token -> actor.getId().equals(token.getActorId())
                                && campaign.getId().equals(token.getCampaignId()))
                        .findFirst().orElse(null));
        if (placed == null) placeCampaignActor(campaign, actor);
        else focusTokenOnMap(placed.getId());
    }

    void focusTokenOnMap(String tokenId) {
        DmProject.TokenInstance token = findToken(tokenId);
        if (token == null || app.state.getProject() == null) return;
        app.groupSelection.clearSingleSelection();
        app.state.setSelectedTokenId(token.getId());
        DmProject.CameraState camera = app.state.getProject().getViews().getDmCamera();
        camera.setX(token.getX());
        camera.setY(token.getY());
        app.dmCanvas.requestFocus();
        app.renderDm();
        app.status("Located " + tokenName(token) + ".");
    }

    void refreshActorTokenResources() {
        refreshActorTokenResources(app.onlinePanel == null ? null : app.onlinePanel.selectedCampaign());
        if (app.onlinePanel != null) app.onlinePanel.actorResourcesChanged();
    }

    void refreshActorTokenResources(Campaign campaign) {
        try {
            app.onlinePlay.actorResourceCampaignId = campaign == null ? null : campaign.getId();
            app.onlinePlay.actorResourceCache = app.onlinePlay.actorResourceReader.load(campaign, app.onlineController.store());
            app.renderer.setActorResources(app.onlinePlay.actorResourceCampaignId, app.onlinePlay.actorResourceCache);
        } catch (IOException ex) {
            app.onlinePlay.actorResourceCampaignId = campaign == null ? null : campaign.getId();
            app.onlinePlay.actorResourceCache = Map.of();
            app.renderer.setActorResources(null, Map.of());
            app.status("Could not load actor token HP and Stress: " + ex.getMessage());
        }
        if (app.state.getProject() != null && app.dmForegroundCanvas != null) {
            app.renderer.renderForegroundLayer(app.dmForegroundCanvas.getGraphicsContext2D(), app.state.getProject(),
                    app.dmCanvas.getWidth(), app.dmCanvas.getHeight(), app.state.getProject().getViews().getDmCamera(), false);
        }
    }

    void removeForeignActorTokensOf(Campaign campaign) {
        if (app.state.getProject() == null) return;
        List<DmProject.TokenInstance> doomed = app.state.getProject().getTokens().stream()
                .filter(t -> isForeignActorToken(t, campaign)).map(TokenEditing::cloneToken).toList();
        if (doomed.isEmpty()) return;
        app.editorHistory.execute("Remove actor tokens of other campaigns",
                () -> doomed.forEach(t -> applyTokenState(t.getId(), null)),
                () -> doomed.forEach(t -> applyTokenState(t.getId(), t)));
        app.status("Removed " + doomed.size() + " actor token(s) of other campaigns.");
        app.renderDm();
        app.playerWindow.renderPlayer();
    }

    /** Starts moving the token, or resizing or rotating it when the press hit one of its handles. */
    void beginTokenDrag(DmProject.TokenInstance token, double worldX, double worldY, boolean handle, boolean rotationHandle) {
        tokenDragBefore = cloneToken(token);
        tokenDragFogBefore = token.getLight() == null && token.getEquipmentLight() == null ? null : app.editorHistory.snapshotFog();
        tokenPressX = worldX;
        tokenPressY = worldY;
        draggingToken = !handle && !rotationHandle;
        resizingToken = handle;
        rotatingToken = rotationHandle;
    }

    /** Moves (snapped unless {@code free}), rotates or resizes the selected token while it is dragged. */
    void dragToken(double worldX, double worldY, boolean free) {
        DmProject.TokenInstance moving = findToken(app.state.getSelectedTokenId());
        if (moving == null || tokenDragBefore == null) {
            return;
        }
        if (draggingToken) {
            moving.setX(snapToken(tokenDragBefore.getX() + worldX - tokenPressX, free));
            moving.setY(snapToken(tokenDragBefore.getY() + worldY - tokenPressY, free));
        } else if (rotatingToken) {
            double angle = Math.atan2(worldY - moving.getY(), worldX - moving.getX());
            double start = Math.atan2(tokenPressY - moving.getY(), tokenPressX - moving.getX());
            if (EditorMath.distance(worldX, worldY, moving.getX(), moving.getY()) > 0.001) {
                moving.setRotationDeg(TokenGeometry.normalizeDegrees(
                        tokenDragBefore.getRotationDeg() + Math.toDegrees(angle - start)));
            }
        } else {
            var local = TokenGeometry.toLocal(moving, worldX, worldY);
            double radius = Math.max(Math.abs(local.getX()), Math.abs(local.getY()));
            moving.setSizeTiles(Math.max(.5, Math.round(radius * 4 / app.state.getProject().getMap().getGrid().getPixelsPerCell()) / 2.0));
        }
    }
}
