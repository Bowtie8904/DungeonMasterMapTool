package dmmt;

import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.service.Tuning;
import dmmt.ui.Dialogs;
import dmmt.ui.Icons;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleGroup;
import org.kordamp.ikonli.Ikon;
import javafx.scene.paint.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import dmmt.online.Campaign;
import dmmt.service.JsonMappers;
import java.io.UncheckedIOException;
import javafx.scene.shape.Rectangle;

/**
 * Editing light sources: placing preset lights, the light context menu and properties, enabling, revealing and
 * removing selected lights, and character (equipment) lights shared with online play.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class LightEditing {
    private final DungeonMasterMapToolApplication app;
    ContextMenu activeLightMenu;
    boolean draggingLight;
    private double dragOffsetX;
    private double dragOffsetY;
    private double startLightX;
    private double startLightY;
    /** Fog before a light drag, so undo also restores what the light revealed on its way. */
    private FogMask.Snapshot lightDragFogBefore;

    LightEditing(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    void showLightContextMenu(DmProject.LightSource light, double screenX, double screenY) {
        ContextMenu menu = new ContextMenu();
        menu.getItems().addAll(lightMenuItems(light, true));
        hideLightMenu();
        activeLightMenu = menu;
        menu.setOnHidden(e -> {
            if (activeLightMenu == menu) {
                activeLightMenu = null;
            }
        });
        menu.show(app.dmCanvas, screenX, screenY);
    }

    /** The shared light options; token lights omit removal because they are switched off instead. */
    List<MenuItem> lightMenuItems(DmProject.LightSource light, boolean withRemove) {
        String id = light.getId();

        CheckMenuItem power = new CheckMenuItem("Light on");
        power.setSelected(light.isEnabled());
        power.setOnAction(e -> updateLight(id, power.isSelected() ? "Turn light on" : "Turn light off", l -> l.setEnabled(power.isSelected())));

        Menu revealMenu = revealMenu(light, id);
        Menu rangeMenu = rangeMenu(light, id);
        Menu flickerMenu = flickerMenu(light, id);
        Menu colorMenu = colorMenu(light, id);
        Menu brightnessMenu = brightnessMenu(light, id);

        CheckMenuItem shadows = new CheckMenuItem("Blocked by walls");
        shadows.setSelected(light.isCastsShadows());
        shadows.setOnAction(e -> updateLight(id, "Toggle light wall blocking", l -> l.setCastsShadows(shadows.isSelected())));

        List<MenuItem> items = new ArrayList<>(List.of(power, new SeparatorMenuItem(), revealMenu, rangeMenu, brightnessMenu, flickerMenu, colorMenu, shadows));
        if (withRemove) {
            MenuItem remove = new MenuItem("Remove light");
            remove.setOnAction(e -> removeLight(id));
            items.add(new SeparatorMenuItem());
            items.add(remove);
        }
        return items;
    }

    /** Fog reveal mode of the light. */
    private Menu revealMenu(DmProject.LightSource light, String id) {
        Menu revealMenu = new Menu("Fog reveal");
        ToggleGroup revealGroup = new ToggleGroup();
        Object[][] revealOptions = {
                {"Keep revealed", DmProject.RevealMode.PERSISTENT},
                {"Only while lit", DmProject.RevealMode.WHILE_LIT},
                {"Don't reveal", DmProject.RevealMode.NONE}
        };
        DmProject.RevealMode currentMode = light.getRevealMode() == null ? DmProject.RevealMode.WHILE_LIT : light.getRevealMode();
        for (Object[] option : revealOptions) {
            DmProject.RevealMode mode = (DmProject.RevealMode) option[1];
            RadioMenuItem item = new RadioMenuItem((String) option[0]);
            item.setToggleGroup(revealGroup);
            item.setSelected(mode == currentMode);
            item.setOnAction(e -> updateLight(id, "Change light reveal mode", l -> l.setRevealMode(mode)));
            revealMenu.getItems().add(item);
        }
        return revealMenu;
    }

    /** Range presets in tiles. */
    private Menu rangeMenu(DmProject.LightSource light, String id) {
        double cell = app.state.getProject().getMap().getGrid().getPixelsPerCell();
        Menu rangeMenu = new Menu("Range (" + lightValue(light.getRange() / cell) + " tiles)");
        ToggleGroup rangeGroup = new ToggleGroup();
        for (double tiles : Tuning.lightMenuRanges()) {
            RadioMenuItem item = new RadioMenuItem((tiles == Math.floor(tiles) ? String.valueOf((int) tiles) : String.valueOf(tiles)) + " tiles");
            item.setToggleGroup(rangeGroup);
            item.setSelected(Math.abs(light.getRange() - tiles * cell) < 0.5);
            item.setOnAction(e -> updateLight(id, "Change light range", l -> l.setRange(tiles * cell)));
            rangeMenu.getItems().add(item);
        }
        return rangeMenu;
    }

    /** Flicker presets; the first preset without strength turns flicker off. */
    private Menu flickerMenu(DmProject.LightSource light, String id) {
        var currentFlicker = light.getFlicker();
        Menu flickerMenu = new Menu(currentFlicker == null || !currentFlicker.isEnabled() ? "Flicker (off)"
                : "Flicker (" + lightValue(currentFlicker.getStrength()) + ", speed " + lightValue(currentFlicker.getSpeed()) + ")");
        ToggleGroup flickerGroup = new ToggleGroup();
        for (Tuning.Choice<double[]> preset : Tuning.lightMenuFlicker()) {
            String name = preset.name();
            double strength = preset.value()[0];
            double speed = preset.value()[1];
            boolean off = strength <= 0;
            DmProject.Flicker current = light.getFlicker();
            boolean selected = off
                    ? current == null || !current.isEnabled()
                    : current != null && current.isEnabled() && EditorMath.same(current.getStrength(), strength) && EditorMath.same(current.getSpeed(), speed);
            RadioMenuItem item = new RadioMenuItem(name);
            item.setToggleGroup(flickerGroup);
            item.setSelected(selected);
            item.setOnAction(e -> updateLight(id, "Change light flicker", l -> {
                DmProject.Flicker flicker = l.getFlicker() == null ? DmProject.Flicker.builder().build() : l.getFlicker();
                flicker.setEnabled(!off);
                if (!off) {
                    flicker.setStrength(strength);
                    flicker.setSpeed(speed);
                }
                l.setFlicker(flicker);
            }));
            flickerMenu.getItems().add(item);
        }
        return flickerMenu;
    }

    /** Color presets with a swatch. */
    private Menu colorMenu(DmProject.LightSource light, String id) {
        Menu colorMenu = new Menu("Color (" + light.getColor() + ")");
        ToggleGroup colorGroup = new ToggleGroup();
        for (Tuning.Choice<String> option : Tuning.lightMenuColors()) {
            String color = option.value();
            RadioMenuItem item = new RadioMenuItem(option.name());
            item.setToggleGroup(colorGroup);
            item.setSelected(color.equalsIgnoreCase(light.getColor()));
            Rectangle swatch = new Rectangle(12, 12, Color.web(color));
            item.setGraphic(swatch);
            item.setOnAction(e -> updateLight(id, "Change light color", l -> l.setColor(color)));
            colorMenu.getItems().add(item);
        }
        return colorMenu;
    }

    /** Brightness presets. */
    private Menu brightnessMenu(DmProject.LightSource light, String id) {
        Menu brightnessMenu = new Menu("Brightness (" + lightValue(light.getIntensity() * 100) + "%)");
        ToggleGroup brightnessGroup = new ToggleGroup();
        for (Tuning.Choice<Double> option : Tuning.lightMenuBrightness()) {
            double value = option.value();
            RadioMenuItem item = new RadioMenuItem(option.name());
            item.setToggleGroup(brightnessGroup);
            item.setSelected(Math.abs(light.getIntensity() - value) < 0.05);
            item.setOnAction(e -> updateLight(id, "Change light brightness", l -> l.setIntensity(value)));
            brightnessMenu.getItems().add(item);
        }
        return brightnessMenu;
    }

    static String lightValue(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }

    void hideLightMenu() {
        if (activeLightMenu != null) {
            activeLightMenu.hide();
            activeLightMenu = null;
        }
    }

    void updateLight(String id, String label, Consumer<DmProject.LightSource> mutator) {
        DmProject.LightSource light = findAnyLightById(id);
        if (light == null) {
            return;
        }
        DmProject.LightSource before = cloneLight(light);
        DmProject.LightSource after = cloneLight(light);
        mutator.accept(after);
        if (equipmentLightToken(id) != null) {
            try {
                setCharacterLight(id, Campaign.ActorLightSettings.from(after,
                        app.state.getProject().getMap().getGrid().getPixelsPerCell()), label);
            } catch (IOException | IllegalArgumentException ex) {
                Dialogs.error(app.primaryStage, "Could not change character light", ex.getMessage());
            }
            return;
        }
        app.editorHistory.executeWithFog(label, () -> applyLightState(after), () -> applyLightState(before));
        app.status(label + ".");
    }

    DmProject.TokenInstance equipmentLightToken(String lightId) {
        return app.state.getProject() == null ? null : app.state.getProject().getTokens().stream()
                .filter(token -> token.getActorId() != null && token.getCampaignId() != null
                        && token.getEquipmentLight() != null && lightId.equals(token.getEquipmentLight().getId()))
                .findFirst().orElse(null);
    }

    void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label) throws IOException {
        var token = equipmentLightToken(lightId);
        if (token == null) throw new IllegalArgumentException("This token no longer has an equipped character light.");
        if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
            if (!app.remoteWorkspace.remoteEditsReady() || app.remoteWorkspace.remoteWorkspaceGestureInProgress() || app.remoteOperationLink == null)
                throw new IOException("Wait for host confirmation and finish the current edit before changing character lights.");
            var mapper = JsonMappers.create();
            var payload = mapper.createObjectNode().put("context", app.remoteWorkspace.remoteWorkspaceReplica.accepted().contextId().toString())
                    .put("lightId", lightId);
            payload.set("before", mapper.valueToTree(Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                    app.state.getProject().getMap().getGrid().getPixelsPerCell())));
            payload.set("after", mapper.valueToTree(settings));
            app.remoteOperationLink.command("actorLights", "update", payload).whenComplete((reply, failure) -> Platform.runLater(() -> {
                if (failure != null) app.remoteSession.reportRemoteError(new IOException("Could not change character light.", failure));
                else app.status(label + ".");
            }));
            return;
        }
        if (app.onlineController == null) throw new IllegalArgumentException("Open Online Play before editing character lights.");
        String campaignId = token.getCampaignId(), actorId = token.getActorId();
        var previous = app.onlineController.actorLightSettings(campaignId, actorId);
        List<DmProject> players = new ArrayList<>();
        List<FogMask.Snapshot> playerBefore = new ArrayList<>();
        for (OnlineMapCoordinator.ParkedOnlineMap entry : app.onlineMaps.onlinePlayerMaps.values()) {
            DmProject parked = entry.map.project();
            if (parked == app.state.getProject() || parked.getFog().getMask() == null) continue;
            players.add(parked);
            playerBefore.add(parked.getFog().getMask().snapshot());
        }
        List<FogMask.Snapshot> playerAfter = new ArrayList<>();
        try {
            app.editorHistory.executeWithFog(label, () -> {
                applyCharacterLight(campaignId, actorId, settings);
                if (playerAfter.isEmpty()) {
                    for (DmProject parked : players) playerAfter.add(parked.getFog().getMask().snapshot());
                } else {
                    for (int i = 0; i < players.size(); i++) restoreCharacterLightPlayerFog(players.get(i), playerAfter.get(i));
                }
            }, () -> {
                applyCharacterLight(campaignId, actorId, previous);
                for (int i = 0; i < players.size(); i++) restoreCharacterLightPlayerFog(players.get(i), playerBefore.get(i));
            });
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
        app.status(label + ". Applies to every token for this character.");
    }

    void restoreCharacterLightPlayerFog(DmProject players, FogMask.Snapshot snapshot) {
        players.getFog().getMask().restore(snapshot);
        OnlineMapCoordinator.ParkedOnlineMap parked = app.onlineMaps.parkedOnlineMap(players);
        if (parked != null) parked.lighting.markPersistentRevealsApplied(players);
    }

    void applyCharacterLight(String campaignId, String actorId, Campaign.ActorLightSettings settings) {
        try {
            app.onlineController.setActorLightSettings(campaignId, actorId, settings);
        } catch (IOException | IllegalArgumentException ex) {
            throw new UncheckedIOException(ex instanceof IOException io ? io : new IOException(ex.getMessage(), ex));
        }
    }

    void applyLightState(DmProject.LightSource state) {
        DmProject.LightSource light = findAnyLightById(state.getId());
        if (light == null) {
            return;
        }
        if (light.getRevealMode() != state.getRevealMode()) {
            app.lightingEngine.invalidatePersistentReveal(light.getId());
        }
        DmProject.LightSource copy = cloneLight(state);
        light.setX(copy.getX());
        light.setY(copy.getY());
        light.setRange(copy.getRange());
        light.setColor(copy.getColor());
        light.setIntensity(copy.getIntensity());
        light.setCastsShadows(copy.isCastsShadows());
        light.setEnabled(copy.isEnabled());
        light.setRevealMode(copy.getRevealMode());
        light.setFlicker(copy.getFlicker());
    }

    List<String> selectedLightIds() {
        app.groupSelection.pruneGroup();
        List<String> ids = new ArrayList<>();
        for (String key : app.state.getGroupKeys()) {
            if (key.startsWith("light:")) {
                ids.add(GroupSelection.keyId(key));
            }
        }
        if (ids.isEmpty() && app.state.getSelectedLight() != null && findLightById(app.state.getSelectedLight().getId()) != null) {
            ids.add(app.state.getSelectedLight().getId());
        }
        return ids;
    }

    Button lightRevealButton(Ikon icon, String name, DmProject.RevealMode mode, String effect) {
        Button button = Icons.button(icon, "Set the selected lights to \"" + name + "\": " + effect
                + " (select lights first by clicking one or dragging a box around them)", () -> setSelectedLightsReveal(mode));
        button.setDisable(true);
        app.controls.lightRevealButtons.add(button);
        return button;
    }

    Button lightPowerButton(Ikon icon, String text, boolean on) {
        Button button = Icons.button(icon, text + " (select lights first by clicking one or dragging a box around them)",
                () -> setSelectedLightsEnabled(on));
        button.setDisable(true);
        app.controls.lightRevealButtons.add(button);
        return button;
    }

    void setSelectedLightsEnabled(boolean on) {
        List<DmProject.LightSource> before = new ArrayList<>();
        List<DmProject.LightSource> after = new ArrayList<>();
        for (String id : selectedLightIds()) {
            DmProject.LightSource light = findLightById(id);
            if (light != null && light.isEnabled() != on) {
                before.add(cloneLight(light));
                DmProject.LightSource changed = cloneLight(light);
                changed.setEnabled(on);
                after.add(changed);
            }
        }
        if (after.isEmpty()) {
            return;
        }
        app.editorHistory.executeWithFog(on ? "Turn lights on" : "Turn lights off",
                () -> after.forEach(this::applyLightState),
                () -> before.forEach(this::applyLightState));
        app.status("Turned " + after.size() + (after.size() == 1 ? " light " : " lights ") + (on ? "on." : "off."));
    }

    void setSelectedLightsReveal(DmProject.RevealMode mode) {
        List<DmProject.LightSource> before = new ArrayList<>();
        List<DmProject.LightSource> after = new ArrayList<>();
        for (String id : selectedLightIds()) {
            DmProject.LightSource light = findLightById(id);
            DmProject.RevealMode current = light == null || light.getRevealMode() == null
                    ? DmProject.RevealMode.WHILE_LIT : light.getRevealMode();
            if (light != null && current != mode) {
                before.add(cloneLight(light));
                DmProject.LightSource changed = cloneLight(light);
                changed.setRevealMode(mode);
                after.add(changed);
            }
        }
        if (after.isEmpty()) {
            return;
        }
        app.editorHistory.executeWithFog("Change light reveal mode",
                () -> after.forEach(this::applyLightState),
                () -> before.forEach(this::applyLightState));
        app.status("Changed the fog reveal of " + after.size() + (after.size() == 1 ? " light." : " lights."));
    }

    void removeSelectedLights() {
        List<String> ids = selectedLightIds();
        if (ids.isEmpty()) {
            return;
        }
        if (ids.size() == 1) {
            removeLight(ids.get(0));
            return;
        }
        List<DmProject.LightSource> backups = new ArrayList<>();
        for (String id : ids) {
            backups.add(cloneLight(findLightById(id)));
        }
        app.editorHistory.execute(
                "Remove lights",
                () -> {
                    app.state.getProject().getLighting().getLights().removeIf(l -> ids.contains(l.getId()));
                    app.state.getGroupKeys().removeIf(key -> key.startsWith("light:"));
                    app.state.setSelectedLight(null);
                },
                () -> {
                    for (DmProject.LightSource backup : backups) {
                        if (findLightById(backup.getId()) == null) {
                            app.state.getProject().getLighting().getLights().add(cloneLight(backup));
                        }
                    }
                }
        );
        app.status("Removed " + ids.size() + " lights.");
    }

    void removeLight(String id) {
        DmProject.LightSource light = findLightById(id);
        if (light == null) {
            return;
        }
        DmProject.LightSource backup = cloneLight(light);
        app.editorHistory.execute(
                "Remove light",
                () -> {
                    app.state.getProject().getLighting().getLights().removeIf(l -> l.getId().equals(id));
                    if (app.state.getSelectedLight() != null && id.equals(app.state.getSelectedLight().getId())) {
                        app.state.setSelectedLight(null);
                    }
                },
                () -> {
                    if (findLightById(id) == null) {
                        app.state.getProject().getLighting().getLights().add(cloneLight(backup));
                    }
                }
        );
        app.status("Removed light.");
    }

    /** Light placed by a light tool; the values come from the {@code lightPreset.<id>.*} settings. */
    record LightPreset(String id) {
        static final LightPreset TORCH = new LightPreset("torch");
        static final LightPreset CANDLE = new LightPreset("candle");
        static final LightPreset CAMPFIRE = new LightPreset("campfire");
        static final LightPreset MAGIC = new LightPreset("magic");

        private Tuning.LightPresetSettings settings() {
            return Tuning.lightPreset(id);
        }

        double rangeTiles() {
            return settings().rangeTiles().get();
        }

        String color() {
            return settings().color().get();
        }

        boolean flicker() {
            return settings().flicker().get() > 0;
        }

        double flickerStrength() {
            return flicker() ? settings().flicker().get() : Tuning.LIGHT_DEFAULT_FLICKER.get();
        }

        double flickerSpeed() {
            double speed = settings().flickerSpeed().get();
            return flicker() && speed > 0 ? speed : Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get();
        }

        static LightPreset forTool(EditorTool tool) {
            return switch (tool) {
                case LIGHT_CANDLE -> CANDLE;
                case LIGHT_CAMPFIRE -> CAMPFIRE;
                case LIGHT_MAGIC -> MAGIC;
                default -> TORCH;
            };
        }
    }

    DmProject.LightSource presetLight(String id, double x, double y, LightPreset preset) {
        return DmProject.LightSource.builder()
                .id(id)
                .x(x)
                .y(y)
                .range(app.state.getProject().getMap().getGrid().getPixelsPerCell() * preset.rangeTiles())
                .color(preset.color())
                .flicker(DmProject.Flicker.builder().enabled(preset.flicker())
                        .strength(preset.flickerStrength()).speed(preset.flickerSpeed()).build())
                .build();
    }

    void addLightAt(double x, double y, LightPreset preset) {
        DmProject.LightSource light = presetLight("light-" + UUID.randomUUID(), x, y, preset);
        app.editorHistory.executeWithFog(
                "Add light",
                () -> {
                    if (findLightById(light.getId()) == null) {
                        app.state.getProject().getLighting().getLights().add(cloneLight(light));
                    }
                    app.state.setSelectedLight(findLightById(light.getId()));
                    app.state.setSelectedLayer(null);
                },
                () -> app.state.getProject().getLighting().getLights().removeIf(l -> l.getId().equals(light.getId()))
        );
    }

    DmProject.LightSource findLightById(String id) {
        if (id == null) {
            return null;
        }
        return app.state.getProject().getLighting().getLights().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    DmProject.LightSource findAnyLightById(String id) {
        DmProject.LightSource free = findLightById(id);
        if (free != null || id == null) {
            return free;
        }
        return app.state.getProject().effectiveLights().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    DmProject.LightSource pickNearestLight(double x, double y, double maxDistance) {
        DmProject.LightSource nearest = null;
        double best = maxDistance;
        for (DmProject.LightSource light : app.state.getProject().getLighting().getLights()) {
            double d = EditorMath.distance(x, y, light.getX(), light.getY());
            if (d < best) {
                best = d;
                nearest = light;
            }
        }
        return nearest;
    }

    static DmProject.LightSource cloneLight(DmProject.LightSource source) {
        return DmProject.LightSource.builder()
                .id(source.getId())
                .x(source.getX())
                .y(source.getY())
                .range(source.getRange())
                .color(source.getColor())
                .intensity(source.getIntensity())
                .castsShadows(source.isCastsShadows())
                .enabled(source.isEnabled())
                .revealMode(source.getRevealMode())
                .flicker(DmProject.Flicker.builder()
                        .enabled(source.getFlicker() != null && source.getFlicker().isEnabled())
                        .strength(source.getFlicker() != null ? source.getFlicker().getStrength() : Tuning.LIGHT_DEFAULT_FLICKER.get())
                        .speed(source.getFlicker() != null ? source.getFlicker().getSpeed() : Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get())
                        .build())
                .build();
    }

    /** Select tool press: selects the light under the cursor and starts dragging it; false when there is none. */
    boolean pressLight(double worldX, double worldY, double zoom) {
        app.state.setSelectedLight(pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, zoom)));
        DmProject.LightSource light = app.state.getSelectedLight();
        if (light == null) {
            return false;
        }
        draggingLight = true;
        dragOffsetX = worldX - light.getX();
        dragOffsetY = worldY - light.getY();
        startLightX = light.getX();
        startLightY = light.getY();
        lightDragFogBefore = app.editorHistory.snapshotFog();
        app.state.setSelectedLayer(null);
        app.state.setSelectedOverlayId(null);
        app.state.setSelectedTextId(null);
        return true;
    }

    /** Moves the selected light while it is dragged; false when no light drag runs. */
    boolean dragLight(double worldX, double worldY) {
        if (app.state.getSelectedLight() == null || !draggingLight) {
            return false;
        }
        app.state.getSelectedLight().setX(worldX - dragOffsetX);
        app.state.getSelectedLight().setY(worldY - dragOffsetY);
        return true;
    }

    /** Records a finished light drag, with the fog it revealed, as one history step. */
    void recordLightDrag() {
        DmProject.LightSource selected = app.state.getSelectedLight();
        if (!draggingLight || selected == null) {
            return;
        }
        if (!EditorMath.same(startLightX, selected.getX()) || !EditorMath.same(startLightY, selected.getY())) {
            String lightId = selected.getId();
            double beforeX = startLightX;
            double beforeY = startLightY;
            double afterX = selected.getX();
            double afterY = selected.getY();
            app.editorHistory.recordWithFog("Move light", lightDragFogBefore,
                    () -> moveLight(lightId, afterX, afterY), () -> moveLight(lightId, beforeX, beforeY));
        }
        lightDragFogBefore = null;
    }

    private void moveLight(String lightId, double x, double y) {
        DmProject.LightSource light = findLightById(lightId);
        if (light != null) {
            light.setX(x);
            light.setY(y);
        }
    }
}
