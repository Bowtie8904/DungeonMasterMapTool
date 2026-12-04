package dmmt;

import dmmt.app.editor.EditorMath;
import dmmt.log.Log;
import dmmt.app.editor.EditorTool;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.remote.RemotePlayerSession;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.OverlayTextures;
import dmmt.render.WeatherType;
import dmmt.service.Tuning;
import dmmt.ui.AudioControls;
import dmmt.ui.ControlSection;
import dmmt.ui.Icons;
import dmmt.ui.SettingsWindow;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignG;
import org.kordamp.ikonli.materialdesign2.MaterialDesignI;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;
import org.kordamp.ikonli.materialdesign2.MaterialDesignU;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import dmmt.online.Campaign;
import dmmt.ui.DmChatView;
import dmmt.ui.DmEffectsDialog;
import dmmt.ui.HandoutsPanel;
import dmmt.ui.PartyDock;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntConsumer;
import javafx.beans.binding.Bindings;
import javafx.scene.Node;
import javafx.scene.shape.Circle;
import javafx.util.StringConverter;
import org.kordamp.ikonli.materialdesign2.MaterialDesignH;
import org.kordamp.ikonli.materialdesign2.MaterialDesignO;

/**
 * The DM controls panel: its sections, rows and controls, keeping the controls in sync with the open map and the
 * selection, section visibility and the settings dialog.
 * <p>Runs on the JavaFX application thread. Controls that change the map record their edits through the editor
 * history.
 */
final class ControlsPanel {
    private static final Log LOG = Log.of(ControlsPanel.class);
    private final DungeonMasterMapToolApplication app;
    Button undoButton;
    Button redoButton;
    ToggleButton sessionToggle;
    ToggleButton onlineToggle;
    ToggleButton scaleTestToggle;
    ToggleButton pingToggle;
    ToggleButton laserToggle;
    ToggleButton wallLayerToggle;
    ToggleButton imageLockToggle;
    ToggleButton playerWindowToggle;
    ToggleButton playerGridToggle;
    Slider gridOpacitySlider;
    Spinner<Double> screenInchesSpinner;
    Spinner<Double> tileInchesSpinner;
    ComboBox<String> overlayTextureBox;
    ToggleButton overlayBorderToggle;
    ToggleButton overlayAboveToggle;
    ToggleButton overlayLightToggle;
    ToggleGroup measureGroup;
    ColorPicker measureColorPicker;
    ColorPicker overlayColorPicker;
    Slider overlayAlphaSlider;
    ToggleButton overlayPlayerToggle;
    Spinner<Integer> textSizeSpinner;
    ColorPicker textColorPicker;
    ColorPicker textBackgroundPicker;
    ColorPicker textBorderPicker;
    ToggleButton textLayerToggle;
    ToggleButton effectAnimationsToggle;
    ToggleButton lightFlickerToggle;
    ToggleButton textPlayerToggle;
    ToggleButton textAutoSizeToggle;
    Button removeLightButton;
    final List<Button> lightRevealButtons = new ArrayList<>();
    Button deleteTextButton;
    Button deleteEffectButton;
    ToggleButton fogToggleButton;
    Slider playerZoomSlider;
    Label playerZoomValue;
    ToggleButton freezePlayerButton;
    final Map<EditorTool, ToggleButton> toolButtons = new EnumMap<>(EditorTool.class);
    final Map<String, ControlSection> dmSections = new LinkedHashMap<>();
    ToggleButton compendiumButton;
    ToggleButton customEffectsButton;
    ControlSection filesSection;
    boolean syncingControls;
    Label onlinePausedHint;

    ControlsPanel(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    Region createControlsPanel(Stage stage) {
        app.brushSize.set(EditorMath.clamp(app.brushSize.get(), Math.min(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()),
                Math.max(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get())));
        ToggleGroup toolGroup = new ToggleGroup();
        for (EditorTool tool : EditorTool.values()) {
            ToggleButton button = Icons.toggle(tool.icon(), tool.label() + " — " + tool.description());
            button.setToggleGroup(toolGroup);
            button.setOnAction(e -> app.canvas.setActiveTool(button.isSelected() ? tool : EditorTool.SELECT));
            toolButtons.put(tool, button);
        }

        // Tools
        pingToggle = Icons.toggle(MaterialDesignC.CROSSHAIRS_GPS, "Ping (P) — click the map to flash a marker for the players");
        pingToggle.setOnAction(e -> app.canvas.setPingArmed(pingToggle.isSelected()));
        laserToggle = Icons.toggle(MaterialDesignL.LASER_POINTER,
                "Laser pointer (L) — shows a laser dot to the players that follows your cursor until you leave the tool. "
                        + "Holding the middle mouse button does the same briefly with any tool. No other interaction while it is active");
        laserToggle.setOnAction(e -> app.canvas.setLaserToolActive(laserToggle.isSelected()));
        wallLayerToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Show / hide the wall layer (wall lines, doors and windows) in the DM view — lights stay visible");
        wallLayerToggle.setSelected(app.renderer.isWallLayerVisible());
        wallLayerToggle.setOnAction(e -> app.wallEditing.setWallLayerVisible(wallLayerToggle.isSelected()));
        Region toolSpacer = new Region();
        HBox.setHgrow(toolSpacer, Priority.ALWAYS);
        undoButton = Icons.button(MaterialDesignU.UNDO, "Undo (Ctrl+Z)", app.editorHistory::undo);
        redoButton = Icons.button(MaterialDesignR.REDO, "Redo (Ctrl+Y)", app.editorHistory::redo);
        HBox toolsRow = row(toolButtons.get(EditorTool.SELECT), pingToggle, laserToggle, toolSpacer,
                undoButton, redoButton);

        // Fog of war
        fogToggleButton = Icons.toggle(MaterialDesignW.WEATHER_FOG,
                "Fog of war on / off — revealed areas are remembered while fog is off");
        fogToggleButton.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            boolean enabled = fogToggleButton.isSelected();
            app.editorHistory.executeWithFog(
                    enabled ? "Enable fog" : "Disable fog",
                    () -> app.fogEditing.setFogEnabled(enabled),
                    () -> app.fogEditing.setFogEnabled(!enabled)
            );
            app.status(enabled ? "Fog enabled." : "Fog disabled (reveals are kept).");
        });
        HBox fogToolsRow = row(fogToggleButton, Icons.separator(),
                toolButtons.get(EditorTool.REVEAL_BRUSH), toolButtons.get(EditorTool.HIDE_BRUSH),
                toolButtons.get(EditorTool.REVEAL_RECT), toolButtons.get(EditorTool.HIDE_RECT));
        HBox fogFillRow = row(
                Icons.button(MaterialDesignE.EYE_OUTLINE, "Reveal the whole map", () -> app.fogEditing.fillFog(true)),
                Icons.button(MaterialDesignE.EYE_OFF_OUTLINE, "Cover the whole map with fog", () -> app.fogEditing.fillFog(false)),
                toolButtons.get(EditorTool.REVEAL_ROOM),
                Icons.separator(),
                app.atmosphere.brushSlider());
        HBox fogSharpnessRow = app.atmosphere.fogSharpnessSlider();
        HBox fogEffectsRow = app.atmosphere.fogEffectsRow();

        // Lighting
        HBox timeSegment = new HBox();
        timeSegment.getStyleClass().add("segmented");
        ToggleGroup timeGroup = new ToggleGroup();
        for (TimeOfDayPreset preset : TimeOfDayPreset.values()) {
            ToggleButton button = Icons.toggle(AtmosphereControls.timeOfDayIcon(preset), "Time of day: " + preset.label());
            button.setToggleGroup(timeGroup);
            button.setOnAction(e -> {
                if (syncingControls) {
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
        removeLightButton = Icons.button(MaterialDesignL.LIGHTBULB_OFF_OUTLINE,
                "Remove the selected lights (Del) — select lights first by clicking one or dragging a box around them",
                app.lightEditing::removeSelectedLights);
        removeLightButton.setDisable(true);
        lightFlickerToggle = Icons.toggle(MaterialDesignP.PLAY_CIRCLE_OUTLINE,
                "Light flicker for all maps. Off = no light flickers; on = every light flickers according to its own flicker setting. "
                        + "Independent of the effect animations toggle; always off in performance mode");
        lightFlickerToggle.setSelected(app.preferences.getBoolean(DungeonMasterMapToolApplication.PREF_LIGHT_FLICKER, true));
        CanvasMapRenderer.setLightFlickerEnabled(lightFlickerToggle.isSelected());
        lightFlickerToggle.setOnAction(e -> {
            boolean on = lightFlickerToggle.isSelected();
            CanvasMapRenderer.setLightFlickerEnabled(on);
            app.preferences.putBoolean(DungeonMasterMapToolApplication.PREF_LIGHT_FLICKER, on);
            app.status(on ? "Light flicker on." : "Light flicker off.");
            app.renderDm();
            app.playerWindow.renderPlayer();
        });
        Label revealLabel = new Label("Fog reveal");
        revealLabel.getStyleClass().add("muted");
        HBox revealRow = row(revealLabel,
                app.lightEditing.lightRevealButton(MaterialDesignM.MAP_CHECK_OUTLINE, "Keep revealed", DmProject.RevealMode.PERSISTENT,
                        "the fog they uncover stays revealed"),
                app.lightEditing.lightRevealButton(MaterialDesignM.MAP_MARKER_RADIUS_OUTLINE, "Only while lit", DmProject.RevealMode.WHILE_LIT,
                        "they reveal the fog only while they are on and lighting it"),
                app.lightEditing.lightRevealButton(MaterialDesignM.MAP_MARKER_OFF_OUTLINE, "Don't reveal", DmProject.RevealMode.NONE,
                        "they do not reveal any fog"));
        HBox lightRow = row(
                toolButtons.get(EditorTool.LIGHT_ADD),
                toolButtons.get(EditorTool.LIGHT_CANDLE),
                toolButtons.get(EditorTool.LIGHT_CAMPFIRE),
                toolButtons.get(EditorTool.LIGHT_MAGIC),
                Icons.separator(),
                removeLightButton,
                Icons.separator(),
                lightFlickerToggle);
        HBox timeRow = row(timeSegment, Icons.separator(),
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

        // Effects
        overlayColorPicker = new ColorPicker(Color.web(app.overlayEditing.overlayColor));
        Icons.tooltip(overlayColorPicker, "Effect color (also changes the selected effect)");
        overlayColorPicker.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            app.overlayEditing.overlayColor = OverlayEditing.toHex(overlayColorPicker.getValue());
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect color", selected.getId(), s -> s.setColor(app.overlayEditing.overlayColor));
            }
        });
        overlayAlphaSlider = new Slider(0.1, 1.0, app.overlayEditing.overlayAlpha);
        Icons.tooltip(overlayAlphaSlider, "Effect opacity");
        HBox.setHgrow(overlayAlphaSlider, Priority.ALWAYS);
        overlayAlphaSlider.setPrefWidth(80);
        overlayAlphaSlider.setOnMousePressed(e -> app.overlayEditing.overlayStyleBefore = app.overlayEditing.cloneOverlayOrNull(app.overlayEditing.findOverlay(app.state.getSelectedOverlayId())));
        overlayAlphaSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (syncingControls) {
                return;
            }
            app.overlayEditing.overlayAlpha = newValue.doubleValue();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                selected.setAlpha(app.overlayEditing.overlayAlpha);
            }
        });
        overlayAlphaSlider.setOnMouseReleased(e -> {
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null && app.overlayEditing.overlayStyleBefore != null && app.overlayEditing.overlayStyleBefore.getId().equals(selected.getId())
                    && !EditorMath.same(app.overlayEditing.overlayStyleBefore.getAlpha(), selected.getAlpha())) {
                app.overlayEditing.recordOverlayChange("Change effect opacity", selected.getId(), app.overlayEditing.overlayStyleBefore, app.overlayEditing.cloneOverlay(selected));
            }
            app.overlayEditing.overlayStyleBefore = null;
        });
        overlayPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see this effect — turn off for DM-only markings");
        overlayPlayerToggle.setSelected(app.overlayEditing.overlayPlayerVisible);
        overlayPlayerToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            app.overlayEditing.overlayPlayerVisible = overlayPlayerToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect visibility", selected.getId(), s -> s.setPlayerVisible(app.overlayEditing.overlayPlayerVisible));
            }
        });
        deleteEffectButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected effect (Del)",
                app.overlayEditing::deleteSelectedOverlay);
        Button clearEffects = Icons.button(MaterialDesignD.DELETE_SWEEP_OUTLINE, "Remove all effects", app.overlayEditing::clearOverlays);
        clearEffects.getStyleClass().add("danger");
        Region effectSpacer = new Region();
        HBox.setHgrow(effectSpacer, Priority.ALWAYS);
        HBox effectToolsRow = row(toolButtons.get(EditorTool.AOE_CIRCLE), toolButtons.get(EditorTool.AOE_RECT),
                toolButtons.get(EditorTool.AOE_BRUSH), toolButtons.get(EditorTool.AOE_PEN), toolButtons.get(EditorTool.AOE_LINE), effectSpacer, deleteEffectButton, clearEffects);
        HBox effectStyleRow = row(overlayColorPicker, overlayAlphaSlider, overlayPlayerToggle);
        overlayTextureBox = new ComboBox<>();
        overlayTextureBox.getItems().addAll(OverlayTextures.KINDS);
        overlayTextureBox.setValue(app.overlayEditing.overlayTexture);
        overlayTextureBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(String kind) {
                return kind == null ? "" : OverlayTextures.label(kind);
            }

            @Override
            public String fromString(String text) {
                return OverlayTextures.NONE;
            }
        });
        Icons.tooltip(overlayTextureBox, "Effect texture (also changes the selected effect). Picking one loads its default color and opacity (smoke grey, fire red, water blue, ...); adjust both afterwards.");
        overlayTextureBox.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(overlayTextureBox, Priority.ALWAYS);
        overlayTextureBox.setOnAction(e -> {
            if (syncingControls || overlayTextureBox.getValue() == null) {
                return;
            }
            app.overlayEditing.overlayTexture = overlayTextureBox.getValue();
            String textureColor = OverlayTextures.defaultColor(app.overlayEditing.overlayTexture);
            double textureAlpha = OverlayTextures.defaultAlpha(app.overlayEditing.overlayTexture);
            boolean textureLight = OverlayTextures.defaultEmitsLight(app.overlayEditing.overlayTexture);
            boolean textureAbove = OverlayTextures.defaultAboveTokens(app.overlayEditing.overlayTexture);
            syncingControls = true;
            try {
                app.overlayEditing.overlayEmitsLight = textureLight;
                overlayLightToggle.setSelected(textureLight);
                app.overlayEditing.overlayAboveTokens = textureAbove;
                overlayAboveToggle.setSelected(textureAbove);
                if (textureColor != null) {
                    app.overlayEditing.overlayColor = textureColor;
                    overlayColorPicker.setValue(Color.web(textureColor));
                }
                if (textureAlpha > 0) {
                    app.overlayEditing.overlayAlpha = textureAlpha;
                    overlayAlphaSlider.setValue(textureAlpha);
                }
            } finally {
                syncingControls = false;
            }
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect texture", selected.getId(), s -> {
                    s.setTexture(app.overlayEditing.overlayTexture);
                    s.setEmitsLight(textureLight);
                    s.setAboveTokens(textureAbove);
                    if (textureColor != null) {
                        s.setColor(textureColor);
                    }
                    if (textureAlpha > 0) {
                        s.setAlpha(textureAlpha);
                    }
                });
            }
        });
        overlayBorderToggle = Icons.toggle(MaterialDesignS.SQUARE_OUTLINE,
                "Border around textured effects (off by default) — also changes the selected effect");
        overlayBorderToggle.setSelected(app.overlayEditing.overlayBorder);
        overlayBorderToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            app.overlayEditing.overlayBorder = overlayBorderToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect border", selected.getId(), s -> s.setBorder(app.overlayEditing.overlayBorder));
            }
        });
        overlayLightToggle = Icons.toggle(MaterialDesignL.LIGHTBULB_ON_OUTLINE,
                "Effect emits light in its color (visible when the map is dark) — also changes the selected effect. Works for every texture; picking a texture applies its default from the settings file");
        overlayLightToggle.setSelected(app.overlayEditing.overlayEmitsLight);
        overlayLightToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            app.overlayEditing.overlayEmitsLight = overlayLightToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect light", selected.getId(), s -> s.setEmitsLight(app.overlayEditing.overlayEmitsLight));
            }
        });
        overlayAboveToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Effect is drawn above tokens and is not affected by light (smoke, gas, fire); off = on the floor, below tokens, lit and darkened with the map — also changes the selected effect. Picking a texture applies its default");
        overlayAboveToggle.setSelected(app.overlayEditing.overlayAboveTokens);
        overlayAboveToggle.setOnAction(e -> {
            if (syncingControls) {
                return;
            }
            app.overlayEditing.overlayAboveTokens = overlayAboveToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect layer", selected.getId(), s -> s.setAboveTokens(app.overlayEditing.overlayAboveTokens));
            }
        });
        effectAnimationsToggle = Icons.toggle(MaterialDesignP.PLAY_CIRCLE_OUTLINE,
                "Animate effect textures and weather on all maps (light flicker has its own toggle in the Lighting section; turn off to improve performance)");
        effectAnimationsToggle.setSelected(app.preferences.getBoolean(DungeonMasterMapToolApplication.PREF_EFFECT_ANIMATIONS, true));
        CanvasMapRenderer.setEffectAnimationsEnabled(effectAnimationsToggle.isSelected());
        effectAnimationsToggle.setOnAction(e -> {
            boolean on = effectAnimationsToggle.isSelected();
            CanvasMapRenderer.setEffectAnimationsEnabled(on);
            app.preferences.putBoolean(DungeonMasterMapToolApplication.PREF_EFFECT_ANIMATIONS, on);
            app.status(on ? "Effect animations on." : "Effect animations off.");
            app.renderDm();
            app.playerWindow.renderPlayer();
        });
        HBox effectTextureRow = row(overlayTextureBox, overlayBorderToggle, overlayLightToggle, overlayAboveToggle, effectAnimationsToggle);
        HBox effectBrushRow = row(app.atmosphere.brushSlider());

        // Text
        textLayerToggle = Icons.toggle(MaterialDesignE.EYE_OUTLINE,
                "Show / hide all text boxes (DM and player view) — text is drawn below the fog");
        textLayerToggle.setSelected(true);
        textLayerToggle.setOnAction(e -> {
            if (!syncingControls) {
                app.textEditing.setTextLayerVisible(textLayerToggle.isSelected());
            }
        });
        deleteTextButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected text box (Del)", app.textEditing::deleteSelectedText);
        Region textSpacer = new Region();
        HBox.setHgrow(textSpacer, Priority.ALWAYS);
        textAutoSizeToggle = Icons.toggle(MaterialDesignA.ARROW_EXPAND_ALL,
                "Auto-size: the selected text box grows and shrinks to fit its text");
        textAutoSizeToggle.setOnAction(e -> {
            if (!syncingControls) {
                app.textEditing.setTextAutoSize(textAutoSizeToggle.isSelected());
            }
        });
        Button rotateTextLeft = Icons.button(MaterialDesignR.ROTATE_LEFT,
                "Rotate all text boxes 90° counter-clockwise on the player view only (the DM view is not affected)",
                () -> app.textEditing.rotateTexts(-1));
        Button rotateTextRight = Icons.button(MaterialDesignR.ROTATE_RIGHT,
                "Rotate all text boxes 90° clockwise on the player view only (the DM view is not affected)",
                () -> app.textEditing.rotateTexts(1));
        textPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see the selected text box - turn off for DM-only notes");
        textPlayerToggle.setSelected(true);
        textPlayerToggle.setOnAction(e -> {
            if (!syncingControls && app.textEditing.findTextBox(app.state.getSelectedTextId()) != null && !app.textEditing.findTextBox(app.state.getSelectedTextId()).isRoomLabel()) {
                boolean value = textPlayerToggle.isSelected();
                app.textEditing.executeTextChange(value ? "Show text box to players" : "Hide text box from players", app.state.getSelectedTextId(),
                        b -> b.setPlayerVisible(value));
            }
        });
        HBox textToolsRow = row(toolButtons.get(EditorTool.TEXT), textLayerToggle, textAutoSizeToggle, textPlayerToggle, textSpacer, deleteTextButton);

        textSizeSpinner = new Spinner<>();
        textSizeSpinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(TextEditing.textMinFont(), TextEditing.textMaxFont(),
                Math.max(TextEditing.textMinFont(), Math.min(TextEditing.textMaxFont(), DmProject.DEFAULT_TEXT_SIZE)), 2));
        textSizeSpinner.setEditable(true);
        textSizeSpinner.setPrefWidth(84);
        Icons.tooltip(textSizeSpinner, "Font size — applies to the selected text while typing, or to new text; "
                + "with a text box selected it changes all of its text");
        textSizeSpinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    int typed = (int) Math.round(Double.parseDouble(textSizeSpinner.getEditor().getText().replace(',', '.')));
                    textSizeSpinner.getValueFactory().setValue(TextEditing.clampFontSize(typed));
                } catch (NumberFormatException ex) {
                    textSizeSpinner.getEditor().setText(String.valueOf(textSizeSpinner.getValue()));
                }
            }
        });
        textSizeSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!syncingControls && newValue != null) {
                app.textEditing.applyTextFontSize(newValue);
            }
        });
        textColorPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_COLOR));
        Icons.tooltip(textColorPicker, "Text color — applies to the selected text while typing, or to new text");
        textColorPicker.setOnAction(e -> {
            if (!syncingControls) {
                app.textEditing.applyTextColor(OverlayEditing.toHex(textColorPicker.getValue()));
            }
        });
        textBackgroundPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_BACKGROUND));
        Icons.tooltip(textBackgroundPicker, "Text box background color (light gray by default)");
        textBackgroundPicker.setOnAction(e -> {
            if (!syncingControls) {
                app.textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(TextEditing.toRgba(textBackgroundPicker.getValue())));
            }
        });
        textBorderPicker = new ColorPicker(Color.TRANSPARENT);
        Icons.tooltip(textBorderPicker, "Text box border color (transparent by default)");
        textBorderPicker.setOnAction(e -> {
            if (!syncingControls) {
                app.textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(TextEditing.toRgba(textBorderPicker.getValue())));
            }
        });
        Button noFill = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No background", () -> {
            textBackgroundPicker.setValue(Color.TRANSPARENT);
            app.textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(DmProject.TRANSPARENT));
        });
        Button noBorder = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No border", () -> {
            textBorderPicker.setValue(Color.TRANSPARENT);
            app.textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(DmProject.TRANSPARENT));
        });
        HBox textSizeRow = row(Icons.icon(MaterialDesignF.FORMAT_SIZE), textSizeSpinner,
                Icons.icon(MaterialDesignF.FORMAT_COLOR_TEXT), textColorPicker, rotateTextLeft, rotateTextRight);
        HBox textBoxColorRow = row(Icons.icon(MaterialDesignF.FORMAT_COLOR_FILL), textBackgroundPicker, noFill,
                Icons.icon(MaterialDesignB.BORDER_COLOR), textBorderPicker, noBorder);

        // Map building
        ToggleButton snapLayers = Icons.toggle(MaterialDesignM.MAGNET,
                "Snap image layers to half-tile steps while moving / resizing");
        snapLayers.setOnAction(e -> {
            app.imageLayers.snapLayersToGrid = snapLayers.isSelected();
            app.status(app.imageLayers.snapLayersToGrid ? "Image layers snap to half-tile steps while moving/resizing." : "Layer snapping off.");
        });
        imageLockToggle = Icons.toggle(MaterialDesignL.LOCK_OUTLINE,
                "Lock / unlock the image layer — while locked, map images can't be selected, moved, resized or deleted "
                        + "(lights, doors and all other tools still work)");
        imageLockToggle.setOnAction(e -> {
            if (!syncingControls) {
                app.imageLayers.setImageLayerLocked(imageLockToggle.isSelected());
            }
        });
        app.imageLayers.updateImageLockToggle();
        HBox portalRow = row(toolButtons.get(EditorTool.DOOR_DRAW), toolButtons.get(EditorTool.WINDOW_DRAW),
                toolButtons.get(EditorTool.ROOM_LABEL));
        HBox buildRow = row(toolButtons.get(EditorTool.WALL_DRAW), toolButtons.get(EditorTool.WALL_ERASE), wallLayerToggle,
                Icons.separator(), imageLockToggle, snapLayers,
                Icons.button(MaterialDesignI.IMAGE_PLUS,
                        "Add an image layer (or drag image files onto the map). Move it with Select, resize at the corner.",
                        () -> app.mapSession.chooseImageLayers(stage)));

        // Player view
        playerWindowToggle = Icons.toggle(MaterialDesignP.PROJECTOR,
                "Player window on / off (borderless fullscreen on the selected screen)");
        playerWindowToggle.setOnAction(e -> {
            if (playerWindowToggle.isSelected()) {
                app.playerWindow.openPlayerWindow();
            } else {
                app.playerWindow.closePlayerWindow();
            }
        });
        freezePlayerButton = Icons.toggle(MaterialDesignS.SNOWFLAKE,
                "Freeze — players keep seeing the current view while you prepare or switch maps");
        freezePlayerButton.setOnAction(e -> {
            app.playerWindow.setPlayerFrozen(freezePlayerButton.isSelected());
            app.status(freezePlayerButton.isSelected()
                    ? "Player view frozen. DM viewport can still be moved."
                    : "Player view unfrozen.");
        });
        ToggleButton scaleTest = Icons.toggle(MaterialDesignR.RULER_SQUARE,
                "Show a 1-inch test square on the player screen to check the scale");
        scaleTestToggle = scaleTest;
        scaleTest.setOnAction(e -> {
            if (app.remoteWorkspace.remoteWorkspaceReplica != null) {
                app.playerWindow.controlRemotePlayer(RemotePlayerSession.Action.SCALE_TEST, scaleTest.isSelected(), 0);
                return;
            }
            app.showScaleTestSquare = scaleTest.isSelected();
            if (app.remotePlayerHost != null) app.remotePlayerHost.outputChanged();
            app.status(app.showScaleTestSquare
                    ? "A 1-inch square is shown on the player screen. If it does not measure 1 inch, correct the screen size."
                    : "Test square hidden.");
        });
        Button handoutButton = Icons.button(MaterialDesignI.IMAGE_FRAME,
                "Handout — paste images from the clipboard and show them to the players", () -> app.openHandoutWindow(stage));
        playerGridToggle = Icons.toggle(MaterialDesignG.GRID,
                "Show grid over the player map (does not remove grid lines baked into the image)");
        playerGridToggle.setSelected(app.showPlayerGrid);
        playerGridToggle.setOnAction(e -> {
            app.showPlayerGrid = playerGridToggle.isSelected();
            app.preferences.putBoolean(DungeonMasterMapToolApplication.PREF_PLAYER_SHOW_GRID, app.showPlayerGrid);
            app.status(app.showPlayerGrid ? "Player grid shown." : "Player grid hidden.");
        });
        HBox playerRow = row(playerWindowToggle, freezePlayerButton, scaleTest, handoutButton);
        gridOpacitySlider = new Slider(Tuning.GRID_OPACITY.min(), Tuning.GRID_OPACITY.max(), Tuning.GRID_OPACITY.get());
        gridOpacitySlider.setMajorTickUnit(0.01);
        gridOpacitySlider.setMinorTickCount(0);
        gridOpacitySlider.setSnapToTicks(true);
        gridOpacitySlider.setBlockIncrement(0.01);
        gridOpacitySlider.setPrefWidth(90);
        HBox.setHgrow(gridOpacitySlider, Priority.ALWAYS);
        Icons.tooltip(gridOpacitySlider, "Grid opacity (0-100%, shared with the DM background grid)");
        Label gridOpacityValue = new Label(Math.round(gridOpacitySlider.getValue() * 100) + "%");
        gridOpacityValue.getStyleClass().add("value-label");
        gridOpacitySlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            gridOpacityValue.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (!syncingControls) {
                app.preferences.applyEdit(Tuning.GRID_OPACITY.key(), String.valueOf(newValue.doubleValue()));
            }
        });
        HBox playerGridRow = row(playerGridToggle, gridOpacitySlider, gridOpacityValue);

        app.playerScreenSelector = new ComboBox<>();
        app.playerScreenSelector.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(app.playerScreenSelector, Priority.ALWAYS);
        Icons.tooltip(app.playerScreenSelector, "Screen used for the player window");
        app.playerWindow.refreshPlayerScreenSelector();
        app.playerScreenSelector.setOnAction(e -> {
            if (syncingControls) return;
            app.playerWindow.rememberSelectedPlayerScreenIndex();
            if (screenInchesSpinner != null) {
                syncingControls = true;
                try {
                    screenInchesSpinner.getValueFactory().setValue(app.playerWindow.loadScreenDiagonal());
                } finally {
                    syncingControls = false;
                }
            }
        });
        HBox screenRow = row(Icons.icon(MaterialDesignM.MONITOR_SHARE), app.playerScreenSelector);

        screenInchesSpinner = createDoubleSpinner(PlayerWindowController.diagonalMin(), PlayerWindowController.diagonalMax(), app.playerWindow.loadScreenDiagonal(), 0.5, 84);
        Icons.tooltip(screenInchesSpinner, "Diagonal of the player screen in inches (used for the 1-inch grid)");
        screenInchesSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!syncingControls && newValue != null) {
                app.preferences.putDouble(DungeonMasterMapToolApplication.PREF_SCREEN_DIAGONAL_PREFIX + app.playerWindow.selectedScreenIndex(), newValue);
                LOG.info("Player screen diagonal set to {} in", newValue);
            }
        });
        tileInchesSpinner = createDoubleSpinner(Math.min(Tuning.PLAYER_TILE_INCHES_MIN.get(), Tuning.PLAYER_TILE_INCHES_MAX.get()),
                Math.max(Tuning.PLAYER_TILE_INCHES_MIN.get(), Tuning.PLAYER_TILE_INCHES_MAX.get()),
                app.preferences.getDouble(DungeonMasterMapToolApplication.PREF_TILE_INCHES, 1.0), 0.05, 84);
        Icons.tooltip(tileInchesSpinner, "Size of one map tile on the player screen in inches");
        tileInchesSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!syncingControls && newValue != null) {
                app.preferences.putDouble(DungeonMasterMapToolApplication.PREF_TILE_INCHES, newValue);
                LOG.info("Player tile size set to {} in", newValue);
            }
        });
        HBox diagonalRow = calibrationRow("Screen diagonal (in)", screenInchesSpinner);
        HBox tileSizeRow = calibrationRow("Tile size (in)", tileInchesSpinner);
        VBox scaleGrid = new VBox(4, diagonalRow, tileSizeRow);
        app.dmControlVisibility.registerRow("player", diagonalRow, "diagonal", "diagonal");
        app.dmControlVisibility.registerRow("player", tileSizeRow, "tileSize", "tileSize");
        app.dmControlVisibility.registerContainer(scaleGrid);

        playerZoomSlider = new Slider(Tuning.PLAYER_ZOOM_MIN_STEP.get(), Tuning.PLAYER_ZOOM_MAX_STEP.get(), 0);
        playerZoomSlider.setMajorTickUnit(0.05);
        playerZoomSlider.setMinorTickCount(0);
        playerZoomSlider.setSnapToTicks(true);
        playerZoomSlider.setBlockIncrement(0.05);
        playerZoomSlider.setPrefWidth(90);
        HBox.setHgrow(playerZoomSlider, Priority.ALWAYS);
        Icons.tooltip(playerZoomSlider, "Player view zoom for this map (saved with the map). 0 = calibrated tile size; "
                + "lower zooms out, higher zooms in. Double-click to reset (also via the Reset button in the player view box on the map).");
        playerZoomValue = new Label(formatPlayerZoom(0));
        playerZoomValue.getStyleClass().add("value-label");
        playerZoomSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            playerZoomValue.setText(formatPlayerZoom(newValue.doubleValue()));
            if (!syncingControls) {
                app.state.getProject().getViews().setPlayerZoomStep(newValue.doubleValue());
                if (!playerZoomSlider.isValueChanging()) LOG.info("Player view zoom step set to {}", formatPlayerZoom(newValue.doubleValue()));
            }
        });
        playerZoomSlider.valueChangingProperty().addListener((obs, was, changing) -> {
            if (!changing && !syncingControls) LOG.info("Player view zoom step set to {}", formatPlayerZoom(playerZoomSlider.getValue()));
        });
        playerZoomSlider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                playerZoomSlider.setValue(0);
            }
        });
        HBox playerZoomRow = row(Icons.icon(MaterialDesignM.MAGNIFY), playerZoomSlider, playerZoomValue);
        HBox.setHgrow(playerZoomRow, Priority.ALWAYS);

        HBox weatherRow = app.atmosphere.weatherRow();
        app.atmosphere.weatherIndoorsToggle = Icons.toggle(MaterialDesignH.HOME_OUTLINE,
                "Weather indoors - allow the selected weather inside enclosed rooms; saved globally for this weather type.");
        app.atmosphere.weatherIndoorsToggle.setOnAction(e -> {
            WeatherType type = WeatherType.from(app.atmosphere.currentWeather().getType());
            if (type != WeatherType.NONE) {
                LOG.info("Weather indoors for {} set to {}", type.label(), app.atmosphere.weatherIndoorsToggle.isSelected());
                app.preferences.applyEdit(Tuning.weather(type.key()).indoors().key(),
                        String.valueOf(app.atmosphere.weatherIndoorsToggle.isSelected()));
            }
            app.atmosphere.syncWeatherIndoorsToggle();
        });
        HBox weatherIndoorsRow = row(app.atmosphere.weatherIndoorsToggle, new Label("Weather indoors"));
        HBox lightningIntervalRow = app.atmosphere.lightningIntervalRow();

        app.dmControlVisibility.registerRow("tools", toolsRow, "select", "ping", "laser", null, "undo", "redo");
        app.dmControlVisibility.registerRow("fog", fogToolsRow, "enabled", null, "revealBrush", "hideBrush", "revealRect", "hideRect");
        app.dmControlVisibility.registerRow("fog", fogFillRow, "revealAll", "hideAll", "revealRoom", null, "brushSize");
        app.dmControlVisibility.register("fog.sharpness", fogSharpnessRow);
        app.dmControlVisibility.registerRow("fog", fogEffectsRow, "fade", "softness", "softness", "softness");
        app.dmControlVisibility.registerRow("lighting", lightRow, "torch", "candle", "campfire", "magic", null, "remove", null, "flicker");
        app.dmControlVisibility.registerRow("lighting", revealRow, null, "revealPersistent", "revealWhileLit", "revealNone");
        app.dmControlVisibility.registerRow("lighting", timeSegment, "day", "dawn", "dusk", "night");
        app.dmControlVisibility.registerRow("lighting", timeRow, "", null, "on", "off");
        app.dmControlVisibility.register("lighting.ambient", ambientBrightnessRow);
        app.dmControlVisibility.register("lighting.tint", lightTintRow);
        app.dmControlVisibility.register("lighting.brightCore", brightCoreRow);
        app.dmControlVisibility.register("lighting.hint", lightHint);
        app.dmControlVisibility.registerRow("weather", weatherRow, "type", "intensity", "intensity");
        app.dmControlVisibility.register("weather.indoors", weatherIndoorsRow);
        app.dmControlVisibility.registerRow("weather", lightningIntervalRow,
                "lightningInterval", "lightningInterval", "lightningInterval");
        app.dmControlVisibility.registerRow("effects", effectToolsRow, "circle", "rectangle", "brush", "pen", "line", null, "delete", "clear");
        app.dmControlVisibility.registerRow("effects", effectStyleRow, "color", "opacity", "players");
        app.dmControlVisibility.registerRow("effects", effectTextureRow, "texture", "border", "light", "layer", "animations");
        app.dmControlVisibility.register("effects.brushSize", effectBrushRow);
        app.dmControlVisibility.registerRow("text", textToolsRow, "add", "layer", "autoSize", "players", null, "delete");
        app.dmControlVisibility.registerRow("text", textSizeRow, "size", "size", "color", "color", "rotateLeft", "rotateRight");
        app.dmControlVisibility.registerRow("text", textBoxColorRow, "background", "background", "noBackground", "border", "border", "noBorder");
        app.dmControlVisibility.registerRow("building", buildRow, "drawWall", "eraseWall", "wallLayer", null, "lock", "snap", "addImage");
        app.dmControlVisibility.registerRow("building", portalRow, "drawDoor", "drawWindow", "roomLabel");
        app.dmControlVisibility.registerRow("player", playerRow, "window", "freeze", "scaleTest", "handout");
        app.dmControlVisibility.registerRow("player", playerGridRow, "grid", "gridOpacity", "gridOpacity");
        app.dmControlVisibility.register("player.screen", screenRow);
        app.dmControlVisibility.register("player.zoom", playerZoomRow);

        if (Tuning.AUDIO_ENABLED.get()) {
            app.audioControls = new AudioControls(app.preferences, () -> app.primaryStage);
            app.audioControls.setApiControlsChangedHandler(this::registerAudioApiControls);
        }

        app.chatView = new DmChatView(app.preferences.getBoolean("ui.chat.secretRoll", false),
                secret -> app.preferences.putBoolean("ui.chat.secretRoll", secret));
        app.chatSection = new ControlSection("Chat", MaterialDesignC.CHAT_OUTLINE, "chat", app.chatView);
        app.chatSection.addHeaderAction(Icons.button(MaterialDesignO.OPEN_IN_NEW,
                "Pop the chat out into its own window", app.onlinePlay::popOutChat));
        var chatIcon = Icons.icon(MaterialDesignC.CHAT_OUTLINE);
        var unreadDot = new Circle(4);
        unreadDot.getStyleClass().add("rail-unread-dot");
        unreadDot.setMouseTransparent(true);
        unreadDot.visibleProperty().bind(app.chatView.unreadProperty());
        StackPane chatGraphic = new StackPane(chatIcon, unreadDot);
        StackPane.setAlignment(unreadDot, Pos.TOP_RIGHT);
        app.chatSection.railButton().setGraphic(chatGraphic);
        compendiumButton = Icons.toggle(MaterialDesignB.BOOK_OPEN_VARIANT, "Compendium");
        compendiumButton.getStyleClass().add("rail-toggle");
        compendiumButton.setOnAction(event -> {
            if (!compendiumButton.isSelected()) {
                app.compendiumWindow.requestClose();
                compendiumButton.setSelected(app.compendiumWindow.isShowing());
            } else if (app.onlineController != null && app.onlineController.running()) {
                app.compendiumWindow.show(app.mapCenter, app.onlineController.server(), () -> compendiumButton.setSelected(false));
            } else {
                compendiumButton.setSelected(false);
                app.status("Start hosting a campaign before opening the compendium.");
            }
        });
        customEffectsButton = Icons.toggle(MaterialDesignA.AUTO_FIX,
                "Custom effects: give buffs and debuffs to player characters");
        customEffectsButton.getStyleClass().add("rail-toggle");
        customEffectsButton.setOnAction(event -> {
            customEffectsButton.setSelected(false);
            if (app.onlineController != null && app.onlineController.running()) {
                DmEffectsDialog.show(app.primaryStage, app.onlineController.campaign(), app.onlineController.server());
            } else {
                app.status("Start hosting a campaign before applying custom effects.");
            }
        });
        app.handoutsPanel = new HandoutsPanel(() -> app.mapCenter, app::status);
        filesSection = new ControlSection("Handouts", MaterialDesignF.FOLDER_IMAGE, "files", app.handoutsPanel);

        measureGroup = new ToggleGroup();
        measureColorPicker = new ColorPicker(Color.web(Campaign.DEFAULT_DM_COLOR));
        Icons.tooltip(measureColorPicker, "Color for new measurements");
        HBox measureRow = row();
        for (var spec : List.of(
                new Object[]{"distance", MaterialDesignR.RULER, "Distance: drag from a start point to an end point"},
                new Object[]{"radius", MaterialDesignC.CIRCLE_OUTLINE, "Radius: drag from the centre outward"},
                new Object[]{"cone", MaterialDesignT.TRIANGLE_OUTLINE, "Cone: drag from the tip outward (60 degrees)"},
                new Object[]{"rect", MaterialDesignR.RECTANGLE_OUTLINE, "Rectangle: drag corner to corner"})) {
            String kind = (String) spec[0];
            ToggleButton button = Icons.toggle((Ikon) spec[1], (String) spec[2]);
            button.setUserData(kind);
            button.setToggleGroup(measureGroup);
            button.setOnAction(e -> app.measuring.setMeasureMode(button.isSelected() ? kind : null));
            measureRow.getChildren().add(button);
        }
        Label measureHint = new Label("Drag on the map to measure in tiles and Daggerheart ranges (Melee 1, Very Close 3, "
                + "Close 6, Far 12, Very Far beyond). Shapes are shared with players and stay until you click their x. "
                + "Esc leaves the tool.");
        measureHint.getStyleClass().add("muted");
        measureHint.setWrapText(true);
        measureHint.setPrefWidth(220);
        measureHint.setMinHeight(Region.USE_PREF_SIZE);
        app.dmControlVisibility.registerRow("online.measure", measureRow, "distance", "radius", "cone", "rect");
        app.dmControlVisibility.register("online.measure.hint", measureHint);
        app.dmControlVisibility.register("online.measure.color", measureColorPicker);
        ControlSection measureSection = new ControlSection("Measure", MaterialDesignR.RULER, "measure",
                measureRow, measureColorPicker, measureHint);

        List<ControlSection> sectionList = List.of(
                app.chatSection,
                measureSection,
                filesSection,
                new ControlSection("Tools", MaterialDesignC.CURSOR_DEFAULT, "tools", toolsRow),
                new ControlSection("Fog of war", MaterialDesignW.WEATHER_FOG, "fog", fogToolsRow, fogFillRow, fogSharpnessRow, fogEffectsRow),
                new ControlSection("Lighting", MaterialDesignL.LIGHTBULB_OUTLINE, "lighting", lightRow, revealRow, timeRow, ambientBrightnessRow, lightTintRow, brightCoreRow, lightHint),
                new ControlSection("Weather", MaterialDesignW.WEATHER_PARTLY_RAINY, "weather",
                        weatherRow, weatherIndoorsRow, lightningIntervalRow),
                new ControlSection("Effects", MaterialDesignF.FORMAT_PAINT, "effects",
                        effectToolsRow, effectStyleRow, effectTextureRow, effectBrushRow),
                new ControlSection("Text", MaterialDesignT.TEXT_BOX_OUTLINE, "text",
                        textToolsRow, textSizeRow, textBoxColorRow),
                new ControlSection("Map building", MaterialDesignW.WALL, "building", buildRow, portalRow),
                new ControlSection("Player view", MaterialDesignP.PROJECTOR, "player",
                        playerRow, playerGridRow, screenRow, scaleGrid, playerZoomRow),
                new ControlSection("Performance", MaterialDesignS.SPEEDOMETER, "performance",
                        frameRateGrid()));

        // The flyout shows one section at a time; its icon on the rail opens and closes it.
        VBox flyout = new VBox();
        flyout.getStyleClass().add("dm-flyout");
        flyout.setPrefWidth(268);
        flyout.setMaxWidth(268);
        flyout.setVisible(false);
        flyout.setManaged(false);
        boolean[] chatShown = {false};
        ScrollPane scroll = new ScrollPane(flyout) {
            @Override
            protected double computePrefHeight(double width) {
                var in = getInsets();
                if (chatShown[0] && app.mapCenter != null) {
                    double reserved = app.fearOverlay == null ? 14 : app.fearOverlay.reservedHeight();
                    return Math.max(260, app.mapCenter.getHeight() - 10 - reserved);
                }
                double inner = width < 0 ? getPrefWidth() - in.getLeft() - in.getRight() : width - in.getLeft() - in.getRight();
                return Math.ceil(flyout.prefHeight(Math.max(0, inner)) + in.getTop() + in.getBottom()) + 2;
            }
        };
        app.flyoutRelayout = scroll::requestLayout;
        if (app.mapCenter != null) app.mapCenter.heightProperty().addListener((o, a, b) -> scroll.requestLayout());
        scroll.getStyleClass().add("dm-flyout-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setMinHeight(0);
        scroll.setPrefWidth(268);
        scroll.setMaxWidth(268);
        scroll.setMaxHeight(Region.USE_PREF_SIZE);
        scroll.setVisible(false);
        scroll.setManaged(false);

        ToggleGroup railGroup = new ToggleGroup();
        VBox rail = new VBox(4);
        rail.getStyleClass().add("dm-rail");
        rail.setMaxHeight(Region.USE_PREF_SIZE);
        for (ControlSection section : sectionList) {
            dmSections.put(section.id(), section);
            section.railButton().setToggleGroup(railGroup);
            rail.getChildren().add(section.railButton());
            if (section.id().equals("measure")) rail.getChildren().add(compendiumButton);
            if (section.id().equals("files")) rail.getChildren().add(customEffectsButton);
        }
        railGroup.selectedToggleProperty().addListener((observable, oldToggle, newToggle) -> {
            flyout.getChildren().clear();
            if (newToggle != null) {
                flyout.getChildren().add(dmSections.get((String) newToggle.getUserData()));
            }
            boolean open = newToggle != null;
            boolean chatOpen = open && "chat".equals(newToggle.getUserData());
            double width = chatOpen || open && "files".equals(newToggle.getUserData()) ? 320 : 268;
            flyout.setPrefWidth(width);
            flyout.setMaxWidth(width);
            scroll.setPrefWidth(width);
            scroll.setMaxWidth(width);
            chatShown[0] = chatOpen;
            scroll.setFitToHeight(chatOpen);
            if (chatOpen) {
                VBox.setVgrow(dmSections.get("chat"), Priority.ALWAYS);
            }
            scroll.requestLayout();
            // The page stays loaded while the flyout is closed; it only learns whether it is on screen.
            if (app.onlinePlay.chatStage == null) app.chatView.setShown(chatOpen);
            scroll.setVisible(open);
            scroll.setManaged(open);
            flyout.setVisible(open);
            flyout.setManaged(open);
        });
        applySectionVisibility();

        // Not shown in the rail: the status bar cog opens the settings, but both stay reachable through the local API.
        Button settingsButton = Icons.button(MaterialDesignC.COG_OUTLINE, "Settings: all options that are not part of the DM controls, "
                + "and which tabs and individual controls are shown", this::openSettings);
        Button toggleOverlay = Icons.button(MaterialDesignT.TUNE_VARIANT, "Close the open DM controls section, or open the first one", null);
        toggleOverlay.setOnAction(e -> {
            if (railGroup.getSelectedToggle() != null) {
                railGroup.selectToggle(null);
                return;
            }
            sectionList.stream().map(ControlSection::railButton).filter(ToggleButton::isManaged).findFirst()
                    .ifPresent(button -> railGroup.selectToggle(button));
        });
        app.extraApiControls.put("ui.controls", toggleOverlay);
        app.extraApiControls.put("ui.panelSettings", settingsButton);

        HBox panel = new HBox(6, scroll, rail);
        panel.setAlignment(Pos.TOP_RIGHT);
        panel.setFillHeight(false);
        panel.setMaxWidth(Region.USE_PREF_SIZE);
        panel.setMaxHeight(Region.USE_PREF_SIZE);
        panel.setPickOnBounds(false);
        app.canvas.setActiveTool(EditorTool.SELECT);
        syncControlsFromProject();
        return panel;
    }

    HBox row(Node... nodes) {
        HBox row = new HBox(nodes);
        row.getStyleClass().add("control-row");
        return row;
    }

    HBox calibrationRow(String title, Node control) {
        Label label = mutedLabel(title);
        label.setMinWidth(136);
        HBox box = new HBox(8, label, control);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    Label mutedLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("muted");
        return label;
    }

    VBox frameRateGrid() {
        HBox targetRow = calibrationRow("Target FPS", fpsSpinner(DungeonMasterMapToolApplication.PREF_FPS_TARGET, app.targetFps, Math.min(10, Tuning.MAX_FPS.get()), Tuning.MAX_FPS.get(),
                "Frame rate while you interact with the map (mouse, keyboard, laser). Applies to DM and player view.",
                value -> app.targetFps = value));
        HBox animationRow = calibrationRow("Animation FPS", fpsSpinner(DungeonMasterMapToolApplication.PREF_FPS_ANIMATION, app.animationFps, 1, Tuning.MAX_FPS.get(),
                "Frame rate of effect textures and light flicker. Flicker never updates faster than this, even while you interact (never above the target FPS).",
                value -> {
                    app.animationFps = value;
                    CanvasMapRenderer.setAnimationFps(value);
                }));
        HBox idleRow = calibrationRow("Idle FPS", fpsSpinner(DungeonMasterMapToolApplication.PREF_FPS_IDLE, app.idleFps, 1, Math.min(60, Tuning.MAX_FPS.get()),
                "Frame rate when nothing moves and there was no input for a moment. Lower saves CPU.",
                value -> app.idleFps = value));
        VBox grid = new VBox(4, targetRow, animationRow, idleRow);
        app.dmControlVisibility.registerRow("performance", targetRow, "target", "target");
        app.dmControlVisibility.registerRow("performance", animationRow, "animation", "animation");
        app.dmControlVisibility.registerRow("performance", idleRow, "idle", "idle");
        app.dmControlVisibility.registerContainer(grid);
        return grid;
    }

    Spinner<Integer> fpsSpinner(String key, int initial, int min, int max, String tooltip,
                                        IntConsumer apply) {
        Spinner<Integer> spinner = new Spinner<>();
        spinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(min, max,
                Math.max(min, Math.min(max, initial)), 5));
        spinner.setEditable(true);
        spinner.setPrefWidth(84);
        Icons.tooltip(spinner, tooltip);
        spinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    int typed = (int) Math.round(Double.parseDouble(spinner.getEditor().getText().replace(',', '.')));
                    spinner.getValueFactory().setValue(Math.max(min, Math.min(max, typed)));
                } catch (NumberFormatException ex) {
                    spinner.getEditor().setText(String.valueOf(spinner.getValue()));
                }
            }
        });
        spinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (newValue != null) {
                apply.accept(newValue);
                app.preferences.putInt(key, newValue);
            }
        });
        return spinner;
    }

    Spinner<Double> createDoubleSpinner(double min, double max, double initial, double step, double width) {
        Spinner<Double> spinner = new Spinner<>();
        spinner.setValueFactory(new SpinnerValueFactory.DoubleSpinnerValueFactory(min, max, Math.max(min, Math.min(max, initial)), step));
        spinner.setEditable(true);
        spinner.setPrefWidth(width);
        // Commit typed text when focus leaves the editor.
        spinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    double typed = Double.parseDouble(spinner.getEditor().getText().replace(',', '.'));
                    spinner.getValueFactory().setValue(Math.max(min, Math.min(max, typed)));
                } catch (NumberFormatException ex) {
                    spinner.getEditor().setText(String.valueOf(spinner.getValue()));
                }
            }
        });
        return spinner;
    }

    /** Shows or hides the tabs of the DM controls according to the {@code ui.sections.hidden} setting. */
    void applySectionVisibility() {
        app.dmControlVisibility.apply(app.preferences.hiddenControls());
        app.onlinePlay.updateCountdownOverlay();
        updateSelectionControls();
        Set<String> hidden = app.preferences.hiddenSections();
        if (app.library.tokenBrowserToggle != null) {
            boolean visible = !hidden.contains("tokens") && !app.preferences.hiddenControls().contains("tokens.browser");
            app.library.tokenBrowserToggle.setVisible(visible);
            app.library.tokenBrowserToggle.setManaged(visible);
            if (!visible) app.library.mapBrowserToggle.setSelected(true);
        }
        if (sessionToggle != null) {
            boolean active = app.remoteSession.remoteSessionActive();
            boolean visible = active || !hidden.contains("session") && !app.preferences.hiddenControls().contains("session.browser");
            sessionToggle.setVisible(visible);
            sessionToggle.setManaged(visible);
            if (!visible && sessionToggle.isSelected()) app.library.mapBrowserToggle.setSelected(true);
        }
        if (onlineToggle != null) {
            boolean visible = app.onlineController != null && app.onlineController.running()
                    || !hidden.contains("online") && !app.preferences.hiddenControls().contains("online.browser");
            onlineToggle.setVisible(visible);
            onlineToggle.setManaged(visible);
            if (!visible && onlineToggle.isSelected()) app.library.mapBrowserToggle.setSelected(true);
        }
        updateOnlineSidebarVisibility();
        dmSections.forEach((id, section) -> {
            boolean hostingNow = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
            boolean show = "chat".equals(id)
                    ? hostingNow && !app.preferences.hiddenControls().contains("online.chat")
                    : "measure".equals(id)
                    ? hostingNow && !app.preferences.hiddenControls().contains("online.measure")
                    : "files".equals(id)
                    ? hostingNow && !app.preferences.hiddenControls().contains("online.files")
                    : !hidden.contains(id);
            section.railButton().setVisible(show);
            section.railButton().setManaged(show);
            if (!show) {
                section.railButton().setSelected(false);
                if ("measure".equals(id) && (app.measuring.measureMode != null || app.measuring.measureDraft != null)) {
                    app.measuring.cancelMeasureDraft();
                    app.measuring.setMeasureMode(null);
                }
            }
        });
        app.onlinePlay.syncDmChat();
        if (compendiumButton != null) {
            boolean hosting = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
            boolean visible = hosting && !app.preferences.hiddenControls().contains("online.compendium");
            compendiumButton.setVisible(visible);
            compendiumButton.setManaged(visible);
            app.compendiumWindow.syncSession(hosting ? app.onlineController.server() : null);
            for (var sheet : new ArrayList<>(app.onlinePlay.characterSheets.values()))
                sheet.syncSession(hosting ? app.onlineController.server() : null);
        }
        if (customEffectsButton != null) {
            boolean visible = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null
                    && !app.preferences.hiddenControls().contains("online.customEffects");
            customEffectsButton.setVisible(visible);
            customEffectsButton.setManaged(visible);
        }
        if (app.handoutsPanel != null) {
            boolean hosting = app.onlineController != null && app.onlineController.running() && app.onlineController.campaign() != null;
            app.handoutsPanel.bind(hosting ? app.onlineController.server() : null);
        }
    }

    /**
     * Floats the party strip at the left edge of the map, below the DM overlays, and moves the level switcher and the
     * connected-players overlay right so the strip (or the open panel) never covers them.
     */
    void placePartyDock(PartyDock dock) {
        if (app.mapCenter == null) return;
        StackPane.setAlignment(dock, Pos.TOP_LEFT);
        StackPane.setMargin(dock, new Insets(10));
        app.mapCenter.getChildren().add(dock);
        Runnable fit = () -> {
            double bottom = app.connectedPlayersOverlay != null && app.connectedPlayersOverlay.isVisible()
                    && dock.openProperty().get() ? app.connectedPlayersOverlay.getHeight() + 24 + 8 : 0;
            dock.setMaxHeight(Math.max(120, app.mapCenter.getHeight() - 20 - bottom));
        };
        app.mapCenter.heightProperty().addListener((obs, was, now) -> fit.run());
        dock.openProperty().addListener((obs, was, now) -> fit.run());
        if (app.connectedPlayersOverlay != null) {
            app.connectedPlayersOverlay.heightProperty().addListener((obs, was, now) -> fit.run());
            app.connectedPlayersOverlay.visibleProperty().addListener((obs, was, now) -> fit.run());
            app.connectedPlayersOverlay.translateXProperty().bind(Bindings.when(dock.visibleProperty())
                    .then(dock.stripWidthProperty().add(4)).otherwise(0));
        }
        if (app.multiLevel.levelSwitcher != null) {
            app.multiLevel.levelSwitcher.translateXProperty().bind(Bindings.when(dock.visibleProperty())
                    .then(dock.widthProperty().add(8)).otherwise(0));
        }
        fit.run();
    }

    void updateOnlineSidebarVisibility() {
        if (app.onlinePanel == null || app.onlineController == null || app.leftColumn == null) return;
        Set<String> hiddenSections = app.preferences.hiddenSections();
        Set<String> hiddenControls = app.preferences.hiddenControls();
        boolean available = app.onlineController.running()
                || !hiddenSections.contains("online") && !hiddenControls.contains("online.browser");
        PartyDock dock = app.onlinePanel.partyDock();
        boolean showParty = available && !hiddenControls.contains("online.party")
                && (app.onlinePanel.selectedCampaign() != null || dock.hasMapAdversaries());
        dock.setVisible(showParty);
        dock.setManaged(showParty);
    }

    void syncControlsFromProject() {
        syncingControls = true;
        try {
            if (fogToggleButton != null) {
                fogToggleButton.setSelected(app.state.getProject().getFog().isEnabled());
            }
            TimeOfDayPreset preset = TimeOfDayPreset.from(app.state.getProject().getLighting().getTimeOfDayPreset());
            app.atmosphere.timeButtons.forEach((key, button) -> button.setSelected(key == preset));
            if (app.atmosphere.ambientBrightnessSlider != null) {
                double brightness = app.state.getProject().getLighting().ambientBrightnessFor(preset.name());
                app.atmosphere.ambientBrightnessCommitted = brightness;
                app.atmosphere.ambientBrightnessSlider.setValue(brightness);
                app.atmosphere.ambientBrightnessValue.setText(AtmosphereControls.formatAmbientBrightness(brightness));
                // Day has no ambient darkness, so there is nothing to adjust.
                app.atmosphere.ambientBrightnessSlider.setDisable(preset.darkness() <= 0);
            }
            if (playerZoomSlider != null) {
                playerZoomSlider.setValue(app.state.getProject().getViews().getPlayerZoomStep());
            }
            if (freezePlayerButton != null) {
                freezePlayerButton.setSelected(app.remoteWorkspace.remoteWorkspaceReplica == null
                        ? app.playerWindow.frozenPlayerProject != null : app.state.getProject().getViews().isPlayerFrozen());
            }
            app.imageLayers.updateImageLockToggle();
            if (app.atmosphere.weatherBox != null) {
                DmProject.WeatherState weather = app.atmosphere.currentWeather();
                app.atmosphere.weatherBox.setValue(WeatherType.from(weather.getType()));
                app.atmosphere.weatherIntensityCommitted = weather.getIntensity();
                app.atmosphere.weatherIntensitySlider.setValue(weather.getIntensity());
                app.atmosphere.weatherIntensityValue.setText(Math.round(weather.getIntensity() * 100) + "%");
                app.atmosphere.weatherIntensitySlider.setDisable(WeatherType.from(weather.getType()) == WeatherType.NONE);
                app.atmosphere.lightningIntervalCommitted = weather.getLightningIntervalSeconds();
                app.atmosphere.lightningIntervalSlider.setValue(weather.getLightningIntervalSeconds());
                app.atmosphere.lightningIntervalValue.setText(String.format(Locale.ROOT, "%.1f s", weather.getLightningIntervalSeconds()));
                app.atmosphere.lightningIntervalSlider.setDisable(WeatherType.from(weather.getType()) != WeatherType.THUNDERSTORM);
                app.atmosphere.syncWeatherIndoorsToggle();
            }
            if (app.atmosphere.lightTintSlider != null) {
                double tint = CanvasMapRenderer.clampLightTint(app.state.getProject().getLighting().getLightTint());
                app.atmosphere.lightTintCommitted = tint;
                app.atmosphere.lightTintSlider.setValue(tint);
                app.atmosphere.lightTintValue.setText(Math.round(tint * 100) + "%");
            }
            if (app.atmosphere.brightCoreSlider != null) {
                double core = CanvasMapRenderer.clampBrightCore(app.state.getProject().getLighting().getBrightCore());
                app.atmosphere.brightCoreCommitted = core;
                app.atmosphere.brightCoreSlider.setValue(core);
                app.atmosphere.brightCoreValue.setText(Math.round(core * 100) + "%");
            }
            if (textLayerToggle != null) {
                textLayerToggle.setSelected(app.state.getProject().isTextLayerVisible());
            }
        } finally {
            syncingControls = false;
        }
    }

    /** The texture, border and light controls do not apply to pen lines; light also needs a light-emitting texture. */
    /** Enables buttons that act on a selection only while such an element is selected. */
    void updateSelectionControls() {
        if (removeLightButton == null || textPlayerToggle == null) {
            return;
        }
        boolean lightsSelected = !app.lightEditing.selectedLightIds().isEmpty();
        removeLightButton.setDisable(!lightsSelected);
        lightRevealButtons.forEach(button -> button.setDisable(!lightsSelected));
        deleteEffectButton.setDisable(app.overlayEditing.findOverlay(app.state.getSelectedOverlayId()) == null);
        DmProject.TextBox text = app.textEditing.findTextBox(app.state.getSelectedTextId());
        deleteTextButton.setDisable(text == null);
        textAutoSizeToggle.setDisable(text == null);
        boolean roomLabel = text != null && text.isRoomLabel();
        textPlayerToggle.setDisable(text == null || roomLabel);
        boolean showPlayerControl = !roomLabel && !app.preferences.hiddenControls().contains("text.players");
        textPlayerToggle.setVisible(showPlayerControl);
        textPlayerToggle.setManaged(showPlayerControl);
        if (text == null && (textPlayerToggle.isSelected() || textAutoSizeToggle.isSelected())) {
            syncingControls = true;
            try {
                textPlayerToggle.setSelected(false);
                textAutoSizeToggle.setSelected(false);
            } finally {
                syncingControls = false;
            }
        }
    }

    void openSettings() {
        LOG.info("Opening the settings window");
        SettingsWindow.show(app.primaryStage, app.preferences, () -> {
            LOG.info("Settings applied from the settings window");
            applySectionVisibility();
            app.playerWindow.applyPlayerGridSetting();
            app.atmosphere.syncWeatherIndoorsToggle();
            applyApiUrlOptionVisibility();
            app.applyLocalApiSettings();
            app.synchronizeAudioControls();
        }, query -> app.remoteSession.remoteConnectionController == null
                ? CompletableFuture.failedFuture(
                        new IOException("No connected host is available for folder browsing."))
                : app.remoteSession.remoteConnectionController.directories(query));
    }

    void applyApiUrlOptionVisibility() {
        boolean visible = Tuning.API_SHOW_URL_OPTIONS.get();
        if (app.controlApi != null) {
            app.controlApi.setUrlOptionsVisible(visible);
        }
        if (app.mapBrowser != null) {
            app.mapBrowser.setApiUrlOptionsVisible(visible);
        }
    }

    /**
     * Registers the audio endpoints of the status bar group and the overlay, including one toggle per music
     * category and per sound effect; called again whenever the library changed.
     */
    void registerAudioApiControls() {
        if (app.controlApi == null) return;
        if (app.audioControls == null || !Tuning.AUDIO_ENABLED.get()) {
            app.controlApi.replaceGroup("audio", Map.of());
            return;
        }
        app.controlApi.replaceGroup("audio", app.audioControls.apiControls());
    }

    static String formatPlayerZoom(double step) {
        return Math.round(Math.pow(2, step) * 100) + "%";
    }
}
