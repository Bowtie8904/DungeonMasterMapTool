package dmmt;

import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorTool;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.OverlayTextures;
import dmmt.ui.ControlSection;
import dmmt.ui.Icons;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.util.StringConverter;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignE;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;

/**
 * The DM controls sections for effects and text boxes. Controls that other parts of the editor read stay fields of
 * {@link ControlsPanel}.
 */
final class EffectTextSections {
    private final DungeonMasterMapToolApplication app;
    private final ControlsPanel panel;

    EffectTextSections(DungeonMasterMapToolApplication app, ControlsPanel panel) {
        this.app = app;
        this.panel = panel;
    }

    /** The effect tools, their color, opacity, visibility, texture, border, light and layer, and the brush size. */
    ControlSection effectsSection() {
        createEffectStyleControls();
        panel.deleteEffectButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected effect (Del)",
                app.overlayEditing::deleteSelectedOverlay);
        Button clearEffects = Icons.button(MaterialDesignD.DELETE_SWEEP_OUTLINE, "Remove all effects", app.overlayEditing::clearOverlays);
        clearEffects.getStyleClass().add("danger");
        Region effectSpacer = new Region();
        HBox.setHgrow(effectSpacer, Priority.ALWAYS);
        HBox effectToolsRow = panel.row(panel.toolButtons.get(EditorTool.AOE_CIRCLE), panel.toolButtons.get(EditorTool.AOE_RECT),
                panel.toolButtons.get(EditorTool.AOE_BRUSH), panel.toolButtons.get(EditorTool.AOE_PEN), panel.toolButtons.get(EditorTool.AOE_LINE), effectSpacer, panel.deleteEffectButton, clearEffects);
        HBox effectStyleRow = panel.row(panel.overlayColorPicker, panel.overlayAlphaSlider, panel.overlayPlayerToggle);
        createEffectTextureBox();
        createEffectToggles();
        HBox effectTextureRow = panel.row(panel.overlayTextureBox, panel.overlayBorderToggle, panel.overlayLightToggle, panel.overlayAboveToggle, panel.effectAnimationsToggle);
        HBox effectBrushRow = panel.row(app.atmosphere.brushSlider());
        app.dmControlVisibility.registerRow("effects", effectToolsRow, "circle", "rectangle", "brush", "pen", "line", null, "delete", "clear");
        app.dmControlVisibility.registerRow("effects", effectStyleRow, "color", "opacity", "players");
        app.dmControlVisibility.registerRow("effects", effectTextureRow, "texture", "border", "light", "layer", "animations");
        app.dmControlVisibility.register("effects.brushSize", effectBrushRow);
        return new ControlSection("Effects", MaterialDesignF.FORMAT_PAINT, "effects",
                effectToolsRow, effectStyleRow, effectTextureRow, effectBrushRow);
    }

    /** Color, opacity and player visibility for new effects and the selected one. */
    private void createEffectStyleControls() {
        panel.overlayColorPicker = new ColorPicker(Color.web(app.overlayEditing.overlayColor));
        Icons.tooltip(panel.overlayColorPicker, "Effect color (also changes the selected effect)");
        panel.overlayColorPicker.setOnAction(e -> {
            if (panel.syncingControls) {
                return;
            }
            app.overlayEditing.overlayColor = OverlayEditing.toHex(panel.overlayColorPicker.getValue());
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect color", selected.getId(), s -> s.setColor(app.overlayEditing.overlayColor));
            }
        });
        panel.overlayAlphaSlider = new Slider(0.1, 1.0, app.overlayEditing.overlayAlpha);
        Icons.tooltip(panel.overlayAlphaSlider, "Effect opacity");
        HBox.setHgrow(panel.overlayAlphaSlider, Priority.ALWAYS);
        panel.overlayAlphaSlider.setPrefWidth(80);
        panel.overlayAlphaSlider.setOnMousePressed(e -> app.overlayEditing.overlayStyleBefore = app.overlayEditing.cloneOverlayOrNull(app.overlayEditing.findOverlay(app.state.getSelectedOverlayId())));
        panel.overlayAlphaSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (panel.syncingControls) {
                return;
            }
            app.overlayEditing.overlayAlpha = newValue.doubleValue();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                selected.setAlpha(app.overlayEditing.overlayAlpha);
            }
        });
        panel.overlayAlphaSlider.setOnMouseReleased(e -> {
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null && app.overlayEditing.overlayStyleBefore != null && app.overlayEditing.overlayStyleBefore.getId().equals(selected.getId())
                    && !EditorMath.same(app.overlayEditing.overlayStyleBefore.getAlpha(), selected.getAlpha())) {
                app.overlayEditing.recordOverlayChange("Change effect opacity", selected.getId(), app.overlayEditing.overlayStyleBefore, app.overlayEditing.cloneOverlay(selected));
            }
            app.overlayEditing.overlayStyleBefore = null;
        });
        panel.overlayPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see this effect — turn off for DM-only markings");
        panel.overlayPlayerToggle.setSelected(app.overlayEditing.overlayPlayerVisible);
        panel.overlayPlayerToggle.setOnAction(e -> {
            if (panel.syncingControls) {
                return;
            }
            app.overlayEditing.overlayPlayerVisible = panel.overlayPlayerToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect visibility", selected.getId(), s -> s.setPlayerVisible(app.overlayEditing.overlayPlayerVisible));
            }
        });
    }

    /** The texture picker; a texture brings its default color, opacity, light and layer. */
    private void createEffectTextureBox() {
        panel.overlayTextureBox = new ComboBox<>();
        panel.overlayTextureBox.getItems().addAll(OverlayTextures.KINDS);
        panel.overlayTextureBox.setValue(app.overlayEditing.overlayTexture);
        panel.overlayTextureBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(String kind) {
                return kind == null ? "" : OverlayTextures.label(kind);
            }

            @Override
            public String fromString(String text) {
                return OverlayTextures.NONE;
            }
        });
        Icons.tooltip(panel.overlayTextureBox, "Effect texture (also changes the selected effect). Picking one loads its default color and opacity (smoke grey, fire red, water blue, ...); adjust both afterwards.");
        panel.overlayTextureBox.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(panel.overlayTextureBox, Priority.ALWAYS);
        panel.overlayTextureBox.setOnAction(e -> {
            if (panel.syncingControls || panel.overlayTextureBox.getValue() == null) {
                return;
            }
            app.overlayEditing.overlayTexture = panel.overlayTextureBox.getValue();
            String textureColor = OverlayTextures.defaultColor(app.overlayEditing.overlayTexture);
            double textureAlpha = OverlayTextures.defaultAlpha(app.overlayEditing.overlayTexture);
            boolean textureLight = OverlayTextures.defaultEmitsLight(app.overlayEditing.overlayTexture);
            boolean textureAbove = OverlayTextures.defaultAboveTokens(app.overlayEditing.overlayTexture);
            panel.syncingControls = true;
            try {
                app.overlayEditing.overlayEmitsLight = textureLight;
                panel.overlayLightToggle.setSelected(textureLight);
                app.overlayEditing.overlayAboveTokens = textureAbove;
                panel.overlayAboveToggle.setSelected(textureAbove);
                if (textureColor != null) {
                    app.overlayEditing.overlayColor = textureColor;
                    panel.overlayColorPicker.setValue(Color.web(textureColor));
                }
                if (textureAlpha > 0) {
                    app.overlayEditing.overlayAlpha = textureAlpha;
                    panel.overlayAlphaSlider.setValue(textureAlpha);
                }
            } finally {
                panel.syncingControls = false;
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
    }

    /** Border, light and layer of effects, and the global effect animation toggle. */
    private void createEffectToggles() {
        panel.overlayBorderToggle = Icons.toggle(MaterialDesignS.SQUARE_OUTLINE,
                "Border around textured effects (off by default) — also changes the selected effect");
        panel.overlayBorderToggle.setSelected(app.overlayEditing.overlayBorder);
        panel.overlayBorderToggle.setOnAction(e -> {
            if (panel.syncingControls) {
                return;
            }
            app.overlayEditing.overlayBorder = panel.overlayBorderToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect border", selected.getId(), s -> s.setBorder(app.overlayEditing.overlayBorder));
            }
        });
        panel.overlayLightToggle = Icons.toggle(MaterialDesignL.LIGHTBULB_ON_OUTLINE,
                "Effect emits light in its color (visible when the map is dark) — also changes the selected effect. Works for every texture; picking a texture applies its default from the settings file");
        panel.overlayLightToggle.setSelected(app.overlayEditing.overlayEmitsLight);
        panel.overlayLightToggle.setOnAction(e -> {
            if (panel.syncingControls) {
                return;
            }
            app.overlayEditing.overlayEmitsLight = panel.overlayLightToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect light", selected.getId(), s -> s.setEmitsLight(app.overlayEditing.overlayEmitsLight));
            }
        });
        panel.overlayAboveToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Effect is drawn above tokens and is not affected by light (smoke, gas, fire); off = on the floor, below tokens, lit and darkened with the map — also changes the selected effect. Picking a texture applies its default");
        panel.overlayAboveToggle.setSelected(app.overlayEditing.overlayAboveTokens);
        panel.overlayAboveToggle.setOnAction(e -> {
            if (panel.syncingControls) {
                return;
            }
            app.overlayEditing.overlayAboveTokens = panel.overlayAboveToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect layer", selected.getId(), s -> s.setAboveTokens(app.overlayEditing.overlayAboveTokens));
            }
        });
        panel.effectAnimationsToggle = Icons.toggle(MaterialDesignP.PLAY_CIRCLE_OUTLINE,
                "Animate effect textures and weather on all maps (light flicker has its own toggle in the Lighting section; turn off to improve performance)");
        panel.effectAnimationsToggle.setSelected(app.preferences.getBoolean(DungeonMasterMapToolApplication.PREF_EFFECT_ANIMATIONS, true));
        CanvasMapRenderer.setEffectAnimationsEnabled(panel.effectAnimationsToggle.isSelected());
        panel.effectAnimationsToggle.setOnAction(e -> {
            boolean on = panel.effectAnimationsToggle.isSelected();
            CanvasMapRenderer.setEffectAnimationsEnabled(on);
            app.preferences.putBoolean(DungeonMasterMapToolApplication.PREF_EFFECT_ANIMATIONS, on);
            app.status(on ? "Effect animations on." : "Effect animations off.");
            app.renderDm();
            app.playerWindow.renderPlayer();
        });
    }

    /** The text tool, text layer, auto-size, player visibility, font, colors and player-view rotation. */
    ControlSection textSection() {
        HBox textToolsRow = textToolsRow();
        HBox textSizeRow = textSizeRow();
        HBox textBoxColorRow = textBoxColorRow();
        app.dmControlVisibility.registerRow("text", textToolsRow, "add", "layer", "autoSize", "players", null, "delete");
        app.dmControlVisibility.registerRow("text", textSizeRow, "size", "size", "color", "color", "rotateLeft", "rotateRight");
        app.dmControlVisibility.registerRow("text", textBoxColorRow, "background", "background", "noBackground", "border", "border", "noBorder");
        return new ControlSection("Text", MaterialDesignT.TEXT_BOX_OUTLINE, "text",
                textToolsRow, textSizeRow, textBoxColorRow);
    }

    private HBox textToolsRow() {
        panel.textLayerToggle = Icons.toggle(MaterialDesignE.EYE_OUTLINE,
                "Show / hide all text boxes (DM and player view) — text is drawn below the fog");
        panel.textLayerToggle.setSelected(true);
        panel.textLayerToggle.setOnAction(e -> {
            if (!panel.syncingControls) {
                app.textEditing.setTextLayerVisible(panel.textLayerToggle.isSelected());
            }
        });
        panel.deleteTextButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected text box (Del)", app.textEditing::deleteSelectedText);
        Region textSpacer = new Region();
        HBox.setHgrow(textSpacer, Priority.ALWAYS);
        panel.textAutoSizeToggle = Icons.toggle(MaterialDesignA.ARROW_EXPAND_ALL,
                "Auto-size: the selected text box grows and shrinks to fit its text");
        panel.textAutoSizeToggle.setOnAction(e -> {
            if (!panel.syncingControls) {
                app.textEditing.setTextAutoSize(panel.textAutoSizeToggle.isSelected());
            }
        });
        panel.textPlayerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see the selected text box - turn off for DM-only notes");
        panel.textPlayerToggle.setSelected(true);
        panel.textPlayerToggle.setOnAction(e -> {
            if (!panel.syncingControls && app.textEditing.findTextBox(app.state.getSelectedTextId()) != null && !app.textEditing.findTextBox(app.state.getSelectedTextId()).isRoomLabel()) {
                boolean value = panel.textPlayerToggle.isSelected();
                app.textEditing.executeTextChange(value ? "Show text box to players" : "Hide text box from players", app.state.getSelectedTextId(),
                        b -> b.setPlayerVisible(value));
            }
        });
        HBox textToolsRow = panel.row(panel.toolButtons.get(EditorTool.TEXT), panel.textLayerToggle, panel.textAutoSizeToggle, panel.textPlayerToggle, textSpacer, panel.deleteTextButton);
        return textToolsRow;
    }

    private HBox textSizeRow() {
        panel.textSizeSpinner = new Spinner<>();
        panel.textSizeSpinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(TextEditing.textMinFont(), TextEditing.textMaxFont(),
                Math.max(TextEditing.textMinFont(), Math.min(TextEditing.textMaxFont(), DmProject.DEFAULT_TEXT_SIZE)), 2));
        panel.textSizeSpinner.setEditable(true);
        panel.textSizeSpinner.setPrefWidth(84);
        Icons.tooltip(panel.textSizeSpinner, "Font size — applies to the selected text while typing, or to new text; "
                + "with a text box selected it changes all of its text");
        panel.textSizeSpinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    int typed = (int) Math.round(Double.parseDouble(panel.textSizeSpinner.getEditor().getText().replace(',', '.')));
                    panel.textSizeSpinner.getValueFactory().setValue(TextEditing.clampFontSize(typed));
                } catch (NumberFormatException ex) {
                    panel.textSizeSpinner.getEditor().setText(String.valueOf(panel.textSizeSpinner.getValue()));
                }
            }
        });
        panel.textSizeSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!panel.syncingControls && newValue != null) {
                app.textEditing.applyTextFontSize(newValue);
            }
        });
        panel.textColorPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_COLOR));
        Icons.tooltip(panel.textColorPicker, "Text color — applies to the selected text while typing, or to new text");
        panel.textColorPicker.setOnAction(e -> {
            if (!panel.syncingControls) {
                app.textEditing.applyTextColor(OverlayEditing.toHex(panel.textColorPicker.getValue()));
            }
        });
        Button rotateTextLeft = Icons.button(MaterialDesignR.ROTATE_LEFT,
                "Rotate all text boxes 90° counter-clockwise on the player view only (the DM view is not affected)",
                () -> app.textEditing.rotateTexts(-1));
        Button rotateTextRight = Icons.button(MaterialDesignR.ROTATE_RIGHT,
                "Rotate all text boxes 90° clockwise on the player view only (the DM view is not affected)",
                () -> app.textEditing.rotateTexts(1));
        HBox textSizeRow = panel.row(Icons.icon(MaterialDesignF.FORMAT_SIZE), panel.textSizeSpinner,
                Icons.icon(MaterialDesignF.FORMAT_COLOR_TEXT), panel.textColorPicker, rotateTextLeft, rotateTextRight);
        return textSizeRow;
    }

    private HBox textBoxColorRow() {
        panel.textBackgroundPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_BACKGROUND));
        Icons.tooltip(panel.textBackgroundPicker, "Text box background color (light gray by default)");
        panel.textBackgroundPicker.setOnAction(e -> {
            if (!panel.syncingControls) {
                app.textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(TextEditing.toRgba(panel.textBackgroundPicker.getValue())));
            }
        });
        panel.textBorderPicker = new ColorPicker(Color.TRANSPARENT);
        Icons.tooltip(panel.textBorderPicker, "Text box border color (transparent by default)");
        panel.textBorderPicker.setOnAction(e -> {
            if (!panel.syncingControls) {
                app.textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(TextEditing.toRgba(panel.textBorderPicker.getValue())));
            }
        });
        Button noFill = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No background", () -> {
            panel.textBackgroundPicker.setValue(Color.TRANSPARENT);
            app.textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(DmProject.TRANSPARENT));
        });
        Button noBorder = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No border", () -> {
            panel.textBorderPicker.setValue(Color.TRANSPARENT);
            app.textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(DmProject.TRANSPARENT));
        });
        HBox textBoxColorRow = panel.row(Icons.icon(MaterialDesignF.FORMAT_COLOR_FILL), panel.textBackgroundPicker, noFill,
                Icons.icon(MaterialDesignB.BORDER_COLOR), panel.textBorderPicker, noBorder);
        return textBoxColorRow;
    }
}
