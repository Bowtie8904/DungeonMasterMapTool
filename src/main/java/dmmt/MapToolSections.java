package dmmt;

import dmmt.app.AppPreferences;
import dmmt.app.editor.EditorTool;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.ui.ControlSection;
import dmmt.ui.Icons;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignI;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignU;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;

/**
 * The DM controls sections for map tools: Tools, Fog of war, Lighting and Map building. Controls that other parts of
 * the editor read stay fields of {@link ControlsPanel}.
 */
final class MapToolSections {
    private final DungeonMasterMapToolApplication app;
    private final ControlsPanel panel;

    MapToolSections(DungeonMasterMapToolApplication app, ControlsPanel panel) {
        this.app = app;
        this.panel = panel;
    }

    /** Select, ping and laser, undo and redo. */
    ControlSection toolsSection() {
        app.toolToggles.pingToggle = Icons.toggle(MaterialDesignC.CROSSHAIRS_GPS, "Ping (P) — click the map to flash a marker for the players");
        app.toolToggles.pingToggle.setOnAction(e -> app.canvas.setPingArmed(app.toolToggles.pingToggle.isSelected()));
        app.toolToggles.laserToggle = Icons.toggle(MaterialDesignL.LASER_POINTER,
                "Laser pointer (L) — shows a laser dot to the players that follows your cursor until you leave the tool. "
                        + "Holding the middle mouse button does the same briefly with any tool. No other interaction while it is active");
        app.toolToggles.laserToggle.setOnAction(e -> app.canvas.setLaserToolActive(app.toolToggles.laserToggle.isSelected()));
        app.toolToggles.wallLayerToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Show / hide the wall layer (wall lines, doors and windows) in the DM view — lights stay visible");
        app.toolToggles.wallLayerToggle.setSelected(app.renderer.isWallLayerVisible());
        app.toolToggles.wallLayerToggle.setOnAction(e -> app.wallEditing.setWallLayerVisible(app.toolToggles.wallLayerToggle.isSelected()));
        Region toolSpacer = new Region();
        HBox.setHgrow(toolSpacer, Priority.ALWAYS);
        app.historyControls.undoButton = Icons.button(MaterialDesignU.UNDO, "Undo (Ctrl+Z)", app.editorHistory::undo);
        app.historyControls.redoButton = Icons.button(MaterialDesignR.REDO, "Redo (Ctrl+Y)", app.editorHistory::redo);
        HBox toolsRow = panel.row(panel.toolButtons.get(EditorTool.SELECT), app.toolToggles.pingToggle, app.toolToggles.laserToggle, toolSpacer,
                app.historyControls.undoButton, app.historyControls.redoButton);
        app.dmControlVisibility.registerRow("tools", toolsRow, "select", "ping", "laser", null, "undo", "redo");
        return new ControlSection("Tools", MaterialDesignC.CURSOR_DEFAULT, "tools", toolsRow);
    }

    /** Fog on and off, the reveal and hide tools, filling, brush size, sharpness and fog effects. */
    ControlSection fogSection() {
        panel.fogToggleButton = Icons.toggle(MaterialDesignW.WEATHER_FOG,
                "Fog of war on / off — revealed areas are remembered while fog is off");
        panel.fogToggleButton.setOnAction(e -> {
            if (panel.controlsSync.active) {
                return;
            }
            boolean enabled = panel.fogToggleButton.isSelected();
            app.editorHistory.executeWithFog(
                    enabled ? "Enable fog" : "Disable fog",
                    () -> app.fogEditing.setFogEnabled(enabled),
                    () -> app.fogEditing.setFogEnabled(!enabled)
            );
            app.status(enabled ? "Fog enabled." : "Fog disabled (reveals are kept).");
        });
        HBox fogToolsRow = panel.row(panel.fogToggleButton, Icons.separator(),
                panel.toolButtons.get(EditorTool.REVEAL_BRUSH), panel.toolButtons.get(EditorTool.HIDE_BRUSH),
                panel.toolButtons.get(EditorTool.REVEAL_RECT), panel.toolButtons.get(EditorTool.HIDE_RECT));
        HBox fogFillRow = panel.row(
                Icons.button(MaterialDesignE.EYE_OUTLINE, "Reveal the whole map", () -> app.fogEditing.fillFog(true)),
                Icons.button(MaterialDesignE.EYE_OFF_OUTLINE, "Cover the whole map with fog", () -> app.fogEditing.fillFog(false)),
                panel.toolButtons.get(EditorTool.REVEAL_ROOM),
                Icons.separator(),
                app.atmosphere.brushSlider());
        HBox fogSharpnessRow = app.atmosphere.fogSharpnessSlider();
        HBox fogEffectsRow = app.atmosphere.fogEffectsRow();
        app.dmControlVisibility.registerRow("fog", fogToolsRow, "enabled", null, "revealBrush", "hideBrush", "revealRect", "hideRect");
        app.dmControlVisibility.registerRow("fog", fogFillRow, "revealAll", "hideAll", "revealRoom", null, "brushSize");
        app.dmControlVisibility.register("fog.sharpness", fogSharpnessRow);
        app.dmControlVisibility.registerRow("fog", fogEffectsRow, "fade", "softness", "softness", "softness");
        return new ControlSection("Fog of war", MaterialDesignW.WEATHER_FOG, "fog", fogToolsRow, fogFillRow, fogSharpnessRow, fogEffectsRow);
    }

    /** Light tools, removal and fog reveal of selected lights, flicker, time of day and the global light sliders. */
    ControlSection lightingSection() {
        HBox timeSegment = timeOfDaySegment();
        panel.removeLightButton = Icons.button(MaterialDesignL.LIGHTBULB_OFF_OUTLINE,
                "Remove the selected lights (Del) — select lights first by clicking one or dragging a box around them",
                app.lightEditing::removeSelectedLights);
        panel.removeLightButton.setDisable(true);
        panel.lightFlickerToggle = Icons.toggle(MaterialDesignP.PLAY_CIRCLE_OUTLINE,
                "Light flicker for all maps. Off = no light flickers; on = every light flickers according to its own flicker setting. "
                        + "Independent of the effect animations toggle; always off in performance mode");
        panel.lightFlickerToggle.setSelected(app.prefs.get(AppPreferences.LIGHT_FLICKER));
        CanvasMapRenderer.setLightFlickerEnabled(panel.lightFlickerToggle.isSelected());
        panel.lightFlickerToggle.setOnAction(e -> {
            boolean on = panel.lightFlickerToggle.isSelected();
            CanvasMapRenderer.setLightFlickerEnabled(on);
            app.prefs.set(AppPreferences.LIGHT_FLICKER, on);
            app.status(on ? "Light flicker on." : "Light flicker off.");
            app.renderDm();
            app.playerWindow.renderPlayer();
        });
        Label revealLabel = new Label("Fog reveal");
        revealLabel.getStyleClass().add("muted");
        HBox revealRow = panel.row(revealLabel,
                app.lightEditing.lightRevealButton(MaterialDesignM.MAP_CHECK_OUTLINE, "Keep revealed", DmProject.RevealMode.PERSISTENT,
                        "the fog they uncover stays revealed"),
                app.lightEditing.lightRevealButton(MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE, "Only while lit", DmProject.RevealMode.WHILE_LIT,
                        "they reveal the fog only while they are on and lighting it"),
                app.lightEditing.lightRevealButton(MaterialDesignM.MAP_MARKER_OFF_OUTLINE, "Don't reveal", DmProject.RevealMode.NONE,
                        "they do not reveal any fog"));
        HBox lightRow = panel.row(
                panel.toolButtons.get(EditorTool.LIGHT_ADD),
                panel.toolButtons.get(EditorTool.LIGHT_CANDLE),
                panel.toolButtons.get(EditorTool.LIGHT_CAMPFIRE),
                panel.toolButtons.get(EditorTool.LIGHT_MAGIC),
                Icons.separator(),
                panel.removeLightButton,
                Icons.separator(),
                panel.lightFlickerToggle);
        HBox timeRow = panel.row(timeSegment, Icons.separator(),
                app.lightEditing.lightPowerButton(MaterialDesignL.LIGHTBULB_ON_OUTLINE, "Turn on the selected lights", true),
                app.lightEditing.lightPowerButton(MaterialDesignL.LIGHTBULB_OUTLINE, "Turn off the selected lights", false));
        Label lightHint = new Label("Right-click a light for range, color, flicker and on/off.");
        lightHint.getStyleClass().add("muted");
        lightHint.setWrapText(true);
        // Without a fixed pref width the label reports its single-line height, so the panel sizes
        // itself too short once the text wraps and shows a needless scrollbar.
        lightHint.setPrefWidth(220);
        lightHint.setMinHeight(Region.USE_PREF_SIZE);
        HBox lightTintRow = app.atmosphere.lightTintSlider();
        HBox brightCoreRow = app.atmosphere.brightCoreSlider();
        HBox ambientBrightnessRow = app.atmosphere.ambientBrightnessSlider();
        app.dmControlVisibility.registerRow("lighting", lightRow, "torch", "candle", "campfire", "magic", null, "remove", null, "flicker");
        app.dmControlVisibility.registerRow("lighting", revealRow, null, "revealPersistent", "revealWhileLit", "revealNone");
        app.dmControlVisibility.registerRow("lighting", timeSegment, "day", "dawn", "dusk", "night");
        app.dmControlVisibility.registerRow("lighting", timeRow, "", null, "on", "off");
        app.dmControlVisibility.register("lighting.ambient", ambientBrightnessRow);
        app.dmControlVisibility.register("lighting.tint", lightTintRow);
        app.dmControlVisibility.register("lighting.brightCore", brightCoreRow);
        app.dmControlVisibility.register("lighting.hint", lightHint);
        return new ControlSection("Lighting", MaterialDesignL.LIGHTBULB_OUTLINE, "lighting", lightRow, revealRow, timeRow, ambientBrightnessRow, lightTintRow, brightCoreRow, lightHint);
    }

    /** One toggle per time of day preset; exactly one stays selected. */
    private HBox timeOfDaySegment() {
        HBox timeSegment = new HBox();
        timeSegment.getStyleClass().add("segmented");
        ToggleGroup timeGroup = new ToggleGroup();
        for (TimeOfDayPreset preset : TimeOfDayPreset.values()) {
            ToggleButton button = Icons.toggle(AtmosphereControls.timeOfDayIcon(preset), "Time of day: " + preset.label());
            button.setToggleGroup(timeGroup);
            button.setOnAction(e -> {
                if (panel.controlsSync.active) {
                    return;
                }
                if (!button.isSelected()) {
                    button.setSelected(true);
                    return;
                }
                app.atmosphere.changeTimeOfDay(preset);
            });
            app.atmosphere.timeButtons.put(preset, button);
            timeSegment.getChildren().add(button);
        }
        return timeSegment;
    }

    /** Wall, door, window and room label tools, the wall layer, image layer lock, snapping and adding image layers. */
    ControlSection buildingSection(Stage stage) {
        ToggleButton snapLayers = Icons.toggle(MaterialDesignM.MAGNET,
                "Snap image layers to half-tile steps while moving / resizing");
        snapLayers.setOnAction(e -> {
            app.imageLayers.snapLayersToGrid = snapLayers.isSelected();
            app.status(app.imageLayers.snapLayersToGrid ? "Image layers snap to half-tile steps while moving/resizing." : "Layer snapping off.");
        });
        app.toolToggles.imageLockToggle = Icons.toggle(MaterialDesignL.LOCK_OUTLINE,
                "Lock / unlock the image layer — while locked, map images can't be selected, moved, resized or deleted "
                        + "(lights, doors and all other tools still work)");
        app.toolToggles.imageLockToggle.setOnAction(e -> {
            if (!panel.controlsSync.active) {
                app.imageLayers.setImageLayerLocked(app.toolToggles.imageLockToggle.isSelected());
            }
        });
        app.imageLayers.updateImageLockToggle();
        HBox portalRow = panel.row(panel.toolButtons.get(EditorTool.DOOR_DRAW), panel.toolButtons.get(EditorTool.WINDOW_DRAW),
                panel.toolButtons.get(EditorTool.ROOM_LABEL));
        HBox buildRow = panel.row(panel.toolButtons.get(EditorTool.WALL_DRAW), panel.toolButtons.get(EditorTool.WALL_ERASE), app.toolToggles.wallLayerToggle,
                Icons.separator(), app.toolToggles.imageLockToggle, snapLayers,
                Icons.button(MaterialDesignI.IMAGE_PLUS,
                        "Add an image layer (or drag image files onto the map). Move it with Select, resize at the corner.",
                        () -> app.imageImport.chooseImageLayers(stage)));
        app.dmControlVisibility.registerRow("building", buildRow, "drawWall", "eraseWall", "wallLayer", null, "lock", "snap", "addImage");
        app.dmControlVisibility.registerRow("building", portalRow, "drawDoor", "drawWindow", "roomLabel");
        return new ControlSection("Map building", MaterialDesignW.WALL, "building", buildRow, portalRow);
    }
}
