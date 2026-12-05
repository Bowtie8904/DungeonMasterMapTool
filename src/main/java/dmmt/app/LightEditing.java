package dmmt.app;

import dmmt.app.editor.EditorHistory;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.model.Tuning;
import dmmt.ui.Dialogs;
import dmmt.fx.Icons;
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
import javafx.stage.Window;
import dmmt.lighting.LightingEngine;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import dmmt.online.Campaign;
import javafx.scene.shape.Rectangle;

/**
 * Editing light sources: placing preset lights, the light context menu and properties, enabling, revealing and
 * removing selected lights, and character (equipment) lights shared with online play.
 * <p>Runs on the JavaFX application thread; edits are recorded through the editor history.
 */
final class LightEditing {
    private final EditorState state;
    private final EditorHistory history;
    private final MapContextMenu contextMenu;
    private final StatusReporter reporter;
    private final LightingEngine lightingEngine;
    private final Host host;
    boolean draggingLight;
    private double dragOffsetX;
    private double dragOffsetY;
    private double startLightX;
    private double startLightY;
    /** Fog before a light drag, so undo also restores what the light revealed on its way. */
    private FogMask.Snapshot lightDragFogBefore;

    /** What light editing needs from the rest of the editor. */
    interface Host {
        /** The DM window, owner of error dialogs. */
        Window owner();

        /** See {@link CharacterLights#setCharacterLight}. */
        void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label) throws IOException;

        /** Drops group selection entries whose elements no longer exist. */
        void pruneGroup();

        /** Registers a DM controls button that acts on the selected lights, so it is enabled only while some are. */
        void addLightSelectionButton(Button button);
    }

    LightEditing(EditingContext context, LightingEngine lightingEngine, Host host) {
        this.state = context.state();
        this.history = context.history();
        this.contextMenu = context.contextMenu();
        this.reporter = context.reporter();
        this.lightingEngine = lightingEngine;
        this.host = host;
    }

    void showLightContextMenu(DmProject.LightSource light, double screenX, double screenY) {
        ContextMenu menu = new ContextMenu();
        menu.getItems().addAll(lightMenuItems(light, true));
        contextMenu.show(menu, screenX, screenY);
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
        if (isTokenLight(id)) {
            CheckMenuItem ownerOnly = new CheckMenuItem("Only the owner sees it");
            ownerOnly.setSelected(light.isOwnerOnly());
            ownerOnly.setOnAction(e -> updateLight(id, "Toggle owner-only light", l -> l.setOwnerOnly(ownerOnly.isSelected())));
            items.add(ownerOnly);
        }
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
        double cell = state.getProject().getMap().getGrid().getPixelsPerCell();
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
                host.setCharacterLight(id, Campaign.ActorLightSettings.from(after,
                        state.getProject().getMap().getGrid().getPixelsPerCell()), label);
            } catch (IOException | IllegalArgumentException ex) {
                Dialogs.error(host.owner(), "Could not change character light", ex.getMessage());
            }
            return;
        }
        history.executeWithFog(label, () -> applyLightState(after), () -> applyLightState(before));
        reporter.status(label + ".");
    }

    /** Whether the light is attached to a token (manually or by equipment); only those have an owner. */
    private boolean isTokenLight(String lightId) {
        return state.getProject() != null && state.getProject().getTokens().stream()
                .anyMatch(token -> token.getLight() != null && lightId.equals(token.getLight().getId())
                        || token.getEquipmentLight() != null && lightId.equals(token.getEquipmentLight().getId()));
    }

    DmProject.TokenInstance equipmentLightToken(String lightId) {
        return state.getProject() == null ? null : state.getProject().getTokens().stream()
                .filter(token -> token.getActorId() != null && token.getCampaignId() != null
                        && token.getEquipmentLight() != null && lightId.equals(token.getEquipmentLight().getId()))
                .findFirst().orElse(null);
    }

    void applyLightState(DmProject.LightSource snapshot) {
        DmProject.LightSource light = findAnyLightById(snapshot.getId());
        if (light == null) {
            return;
        }
        if (light.getRevealMode() != snapshot.getRevealMode()) {
            lightingEngine.invalidatePersistentReveal(light.getId());
        }
        DmProject.LightSource copy = cloneLight(snapshot);
        light.setX(copy.getX());
        light.setY(copy.getY());
        light.setRange(copy.getRange());
        light.setColor(copy.getColor());
        light.setIntensity(copy.getIntensity());
        light.setCastsShadows(copy.isCastsShadows());
        light.setEnabled(copy.isEnabled());
        light.setRevealMode(copy.getRevealMode());
        light.setOwnerOnly(copy.isOwnerOnly());
        light.setFlicker(copy.getFlicker());
    }

    List<String> selectedLightIds() {
        host.pruneGroup();
        List<String> ids = new ArrayList<>();
        for (String key : state.getGroupKeys()) {
            if (key.startsWith("light:")) {
                ids.add(GroupSelection.keyId(key));
            }
        }
        if (ids.isEmpty() && state.getSelectedLight() != null && findLightById(state.getSelectedLight().getId()) != null) {
            ids.add(state.getSelectedLight().getId());
        }
        return ids;
    }

    Button lightRevealButton(Ikon icon, String name, DmProject.RevealMode mode, String effect) {
        Button button = Icons.button(icon, "Set the selected lights to \"" + name + "\": " + effect
                + " (select lights first by clicking one or dragging a box around them)", () -> setSelectedLightsReveal(mode));
        button.setDisable(true);
        host.addLightSelectionButton(button);
        return button;
    }

    Button lightPowerButton(Ikon icon, String text, boolean on) {
        Button button = Icons.button(icon, text + " (select lights first by clicking one or dragging a box around them)",
                () -> setSelectedLightsEnabled(on));
        button.setDisable(true);
        host.addLightSelectionButton(button);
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
        history.executeWithFog(on ? "Turn lights on" : "Turn lights off",
                () -> after.forEach(this::applyLightState),
                () -> before.forEach(this::applyLightState));
        reporter.status("Turned " + after.size() + (after.size() == 1 ? " light " : " lights ") + (on ? "on." : "off."));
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
        history.executeWithFog("Change light reveal mode",
                () -> after.forEach(this::applyLightState),
                () -> before.forEach(this::applyLightState));
        reporter.status("Changed the fog reveal of " + after.size() + (after.size() == 1 ? " light." : " lights."));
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
        history.execute(
                "Remove lights",
                () -> {
                    state.getProject().getLighting().getLights().removeIf(l -> ids.contains(l.getId()));
                    state.getGroupKeys().removeIf(key -> key.startsWith("light:"));
                    state.setSelectedLight(null);
                },
                () -> {
                    for (DmProject.LightSource backup : backups) {
                        if (findLightById(backup.getId()) == null) {
                            state.getProject().getLighting().getLights().add(cloneLight(backup));
                        }
                    }
                }
        );
        reporter.status("Removed " + ids.size() + " lights.");
    }

    void removeLight(String id) {
        DmProject.LightSource light = findLightById(id);
        if (light == null) {
            return;
        }
        DmProject.LightSource backup = cloneLight(light);
        history.execute(
                "Remove light",
                () -> {
                    state.getProject().getLighting().getLights().removeIf(l -> l.getId().equals(id));
                    if (state.getSelectedLight() != null && id.equals(state.getSelectedLight().getId())) {
                        state.setSelectedLight(null);
                    }
                },
                () -> {
                    if (findLightById(id) == null) {
                        state.getProject().getLighting().getLights().add(cloneLight(backup));
                    }
                }
        );
        reporter.status("Removed light.");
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
                .range(state.getProject().getMap().getGrid().getPixelsPerCell() * preset.rangeTiles())
                .color(preset.color())
                .flicker(DmProject.Flicker.builder().enabled(preset.flicker())
                        .strength(preset.flickerStrength()).speed(preset.flickerSpeed()).build())
                .build();
    }

    void addLightAt(double x, double y, LightPreset preset) {
        DmProject.LightSource light = presetLight("light-" + UUID.randomUUID(), x, y, preset);
        history.executeWithFog(
                "Add light",
                () -> {
                    if (findLightById(light.getId()) == null) {
                        state.getProject().getLighting().getLights().add(cloneLight(light));
                    }
                    state.setSelectedLight(findLightById(light.getId()));
                    state.setSelectedLayer(null);
                },
                () -> state.getProject().getLighting().getLights().removeIf(l -> l.getId().equals(light.getId()))
        );
    }

    DmProject.LightSource findLightById(String id) {
        if (id == null) {
            return null;
        }
        return state.getProject().getLighting().getLights().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    DmProject.LightSource findAnyLightById(String id) {
        DmProject.LightSource free = findLightById(id);
        if (free != null || id == null) {
            return free;
        }
        return state.getProject().effectiveLights().stream().filter(l -> id.equals(l.getId())).findFirst().orElse(null);
    }

    DmProject.LightSource pickNearestLight(double x, double y, double maxDistance) {
        DmProject.LightSource nearest = null;
        double best = maxDistance;
        for (DmProject.LightSource light : state.getProject().getLighting().getLights()) {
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
                .ownerOnly(source.isOwnerOnly())
                .flicker(DmProject.Flicker.builder()
                        .enabled(source.getFlicker() != null && source.getFlicker().isEnabled())
                        .strength(source.getFlicker() != null ? source.getFlicker().getStrength() : Tuning.LIGHT_DEFAULT_FLICKER.get())
                        .speed(source.getFlicker() != null ? source.getFlicker().getSpeed() : Tuning.LIGHT_DEFAULT_FLICKER_SPEED.get())
                        .build())
                .build();
    }

    /** Select tool press: selects the light under the cursor and starts dragging it; false when there is none. */
    boolean pressLight(double worldX, double worldY, double zoom) {
        state.setSelectedLight(pickNearestLight(worldX, worldY, Tuning.LIGHT_PICK_RADIUS.get() / Math.max(0.01, zoom)));
        DmProject.LightSource light = state.getSelectedLight();
        if (light == null) {
            return false;
        }
        draggingLight = true;
        dragOffsetX = worldX - light.getX();
        dragOffsetY = worldY - light.getY();
        startLightX = light.getX();
        startLightY = light.getY();
        lightDragFogBefore = history.snapshotFog();
        state.setSelectedLayer(null);
        state.setSelectedOverlayId(null);
        state.setSelectedTextId(null);
        return true;
    }

    /** Moves the selected light while it is dragged; false when no light drag runs. */
    boolean dragLight(double worldX, double worldY) {
        if (state.getSelectedLight() == null || !draggingLight) {
            return false;
        }
        state.getSelectedLight().setX(worldX - dragOffsetX);
        state.getSelectedLight().setY(worldY - dragOffsetY);
        return true;
    }

    /** Records a finished light drag, with the fog it revealed, as one history step. */
    void recordLightDrag() {
        DmProject.LightSource selected = state.getSelectedLight();
        if (!draggingLight || selected == null) {
            return;
        }
        if (!EditorMath.same(startLightX, selected.getX()) || !EditorMath.same(startLightY, selected.getY())) {
            String lightId = selected.getId();
            double beforeX = startLightX;
            double beforeY = startLightY;
            double afterX = selected.getX();
            double afterY = selected.getY();
            history.recordWithFog("Move light", lightDragFogBefore,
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
