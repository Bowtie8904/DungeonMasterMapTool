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
        panel.overlayControls.deleteButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected effect (Del)",
                app.overlayEditing::deleteSelectedOverlay);
        Button clearEffects = Icons.button(MaterialDesignD.DELETE_SWEEP_OUTLINE, "Remove all effects", app.overlayEditing::clearOverlays);
        clearEffects.getStyleClass().add("danger");
        Region effectSpacer = new Region();
        HBox.setHgrow(effectSpacer, Priority.ALWAYS);
        HBox effectToolsRow = panel.row(panel.toolButtons.get(EditorTool.AOE_CIRCLE), panel.toolButtons.get(EditorTool.AOE_RECT),
                panel.toolButtons.get(EditorTool.AOE_BRUSH), panel.toolButtons.get(EditorTool.AOE_PEN), panel.toolButtons.get(EditorTool.AOE_LINE), effectSpacer, panel.overlayControls.deleteButton, clearEffects);
        HBox effectStyleRow = panel.row(panel.overlayControls.colorPicker, panel.overlayControls.alphaSlider, panel.overlayControls.playerToggle);
        createEffectTextureBox();
        createEffectToggles();
        HBox effectTextureRow = panel.row(panel.overlayControls.textureBox, panel.overlayControls.borderToggle, panel.overlayControls.lightToggle, panel.overlayControls.aboveToggle, panel.effectAnimationsToggle);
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
        panel.overlayControls.colorPicker = new ColorPicker(Color.web(app.overlayEditing.overlayColor));
        Icons.tooltip(panel.overlayControls.colorPicker, "Effect color (also changes the selected effect)");
        panel.overlayControls.colorPicker.setOnAction(e -> {
            if (panel.controlsSync.active) {
                return;
            }
            app.overlayEditing.overlayColor = OverlayEditing.toHex(panel.overlayControls.colorPicker.getValue());
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect color", selected.getId(), s -> s.setColor(app.overlayEditing.overlayColor));
            }
        });
        panel.overlayControls.alphaSlider = new Slider(0.1, 1.0, app.overlayEditing.overlayAlpha);
        Icons.tooltip(panel.overlayControls.alphaSlider, "Effect opacity");
        HBox.setHgrow(panel.overlayControls.alphaSlider, Priority.ALWAYS);
        panel.overlayControls.alphaSlider.setPrefWidth(80);
        panel.overlayControls.alphaSlider.setOnMousePressed(e -> app.overlayEditing.overlayStyleBefore = app.overlayEditing.cloneOverlayOrNull(app.overlayEditing.findOverlay(app.state.getSelectedOverlayId())));
        panel.overlayControls.alphaSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (panel.controlsSync.active) {
                return;
            }
            app.overlayEditing.overlayAlpha = newValue.doubleValue();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                selected.setAlpha(app.overlayEditing.overlayAlpha);
            }
        });
        panel.overlayControls.alphaSlider.setOnMouseReleased(e -> {
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null && app.overlayEditing.overlayStyleBefore != null && app.overlayEditing.overlayStyleBefore.getId().equals(selected.getId())
                    && !EditorMath.same(app.overlayEditing.overlayStyleBefore.getAlpha(), selected.getAlpha())) {
                app.overlayEditing.recordOverlayChange("Change effect opacity", selected.getId(), app.overlayEditing.overlayStyleBefore, app.overlayEditing.cloneOverlay(selected));
            }
            app.overlayEditing.overlayStyleBefore = null;
        });
        panel.overlayControls.playerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see this effect — turn off for DM-only markings");
        panel.overlayControls.playerToggle.setSelected(app.overlayEditing.overlayPlayerVisible);
        panel.overlayControls.playerToggle.setOnAction(e -> {
            if (panel.controlsSync.active) {
                return;
            }
            app.overlayEditing.overlayPlayerVisible = panel.overlayControls.playerToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect visibility", selected.getId(), s -> s.setPlayerVisible(app.overlayEditing.overlayPlayerVisible));
            }
        });
    }

    /** The texture picker; a texture brings its default color, opacity, light and layer. */
    private void createEffectTextureBox() {
        panel.overlayControls.textureBox = new ComboBox<>();
        panel.overlayControls.textureBox.getItems().addAll(OverlayTextures.KINDS);
        panel.overlayControls.textureBox.setValue(app.overlayEditing.overlayTexture);
        panel.overlayControls.textureBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(String kind) {
                return kind == null ? "" : OverlayTextures.label(kind);
            }

            @Override
            public String fromString(String text) {
                return OverlayTextures.NONE;
            }
        });
        Icons.tooltip(panel.overlayControls.textureBox, "Effect texture (also changes the selected effect). Picking one loads its default color and opacity (smoke grey, fire red, water blue, ...); adjust both afterwards.");
        panel.overlayControls.textureBox.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(panel.overlayControls.textureBox, Priority.ALWAYS);
        panel.overlayControls.textureBox.setOnAction(e -> {
            if (panel.controlsSync.active || panel.overlayControls.textureBox.getValue() == null) {
                return;
            }
            app.overlayEditing.overlayTexture = panel.overlayControls.textureBox.getValue();
            String textureColor = OverlayTextures.defaultColor(app.overlayEditing.overlayTexture);
            double textureAlpha = OverlayTextures.defaultAlpha(app.overlayEditing.overlayTexture);
            boolean textureLight = OverlayTextures.defaultEmitsLight(app.overlayEditing.overlayTexture);
            boolean textureAbove = OverlayTextures.defaultAboveTokens(app.overlayEditing.overlayTexture);
            panel.controlsSync.active = true;
            try {
                app.overlayEditing.overlayEmitsLight = textureLight;
                panel.overlayControls.lightToggle.setSelected(textureLight);
                app.overlayEditing.overlayAboveTokens = textureAbove;
                panel.overlayControls.aboveToggle.setSelected(textureAbove);
                if (textureColor != null) {
                    app.overlayEditing.overlayColor = textureColor;
                    panel.overlayControls.colorPicker.setValue(Color.web(textureColor));
                }
                if (textureAlpha > 0) {
                    app.overlayEditing.overlayAlpha = textureAlpha;
                    panel.overlayControls.alphaSlider.setValue(textureAlpha);
                }
            } finally {
                panel.controlsSync.active = false;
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
        panel.overlayControls.borderToggle = Icons.toggle(MaterialDesignS.SQUARE_OUTLINE,
                "Border around textured effects (off by default) — also changes the selected effect");
        panel.overlayControls.borderToggle.setSelected(app.overlayEditing.overlayBorder);
        panel.overlayControls.borderToggle.setOnAction(e -> {
            if (panel.controlsSync.active) {
                return;
            }
            app.overlayEditing.overlayBorder = panel.overlayControls.borderToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect border", selected.getId(), s -> s.setBorder(app.overlayEditing.overlayBorder));
            }
        });
        panel.overlayControls.lightToggle = Icons.toggle(MaterialDesignL.LIGHTBULB_ON_OUTLINE,
                "Effect emits light in its color (visible when the map is dark) — also changes the selected effect. Works for every texture; picking a texture applies its default from the settings file");
        panel.overlayControls.lightToggle.setSelected(app.overlayEditing.overlayEmitsLight);
        panel.overlayControls.lightToggle.setOnAction(e -> {
            if (panel.controlsSync.active) {
                return;
            }
            app.overlayEditing.overlayEmitsLight = panel.overlayControls.lightToggle.isSelected();
            DmProject.OverlayShape selected = app.overlayEditing.findOverlay(app.state.getSelectedOverlayId());
            if (selected != null) {
                app.overlayEditing.executeOverlayChange("Change effect light", selected.getId(), s -> s.setEmitsLight(app.overlayEditing.overlayEmitsLight));
            }
        });
        panel.overlayControls.aboveToggle = Icons.toggle(MaterialDesignL.LAYERS_OUTLINE,
                "Effect is drawn above tokens and is not affected by light (smoke, gas, fire); off = on the floor, below tokens, lit and darkened with the map — also changes the selected effect. Picking a texture applies its default");
        panel.overlayControls.aboveToggle.setSelected(app.overlayEditing.overlayAboveTokens);
        panel.overlayControls.aboveToggle.setOnAction(e -> {
            if (panel.controlsSync.active) {
                return;
            }
            app.overlayEditing.overlayAboveTokens = panel.overlayControls.aboveToggle.isSelected();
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
        panel.textControls.layerToggle = Icons.toggle(MaterialDesignE.EYE_OUTLINE,
                "Show / hide all text boxes (DM and player view) — text is drawn below the fog");
        panel.textControls.layerToggle.setSelected(true);
        panel.textControls.layerToggle.setOnAction(e -> {
            if (!panel.controlsSync.active) {
                app.textEditing.setTextLayerVisible(panel.textControls.layerToggle.isSelected());
            }
        });
        panel.textControls.deleteButton = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete the selected text box (Del)", app.textEditing::deleteSelectedText);
        Region textSpacer = new Region();
        HBox.setHgrow(textSpacer, Priority.ALWAYS);
        panel.textControls.autoSizeToggle = Icons.toggle(MaterialDesignA.ARROW_EXPAND_ALL,
                "Auto-size: the selected text box grows and shrinks to fit its text");
        panel.textControls.autoSizeToggle.setOnAction(e -> {
            if (!panel.controlsSync.active) {
                app.textEditing.setTextAutoSize(panel.textControls.autoSizeToggle.isSelected());
            }
        });
        panel.textControls.playerToggle = Icons.toggle(MaterialDesignA.ACCOUNT_GROUP_OUTLINE,
                "Players see the selected text box - turn off for DM-only notes");
        panel.textControls.playerToggle.setSelected(true);
        panel.textControls.playerToggle.setOnAction(e -> {
            if (!panel.controlsSync.active && app.textEditing.findTextBox(app.state.getSelectedTextId()) != null && !app.textEditing.findTextBox(app.state.getSelectedTextId()).isRoomLabel()) {
                boolean value = panel.textControls.playerToggle.isSelected();
                app.textEditing.executeTextChange(value ? "Show text box to players" : "Hide text box from players", app.state.getSelectedTextId(),
                        b -> b.setPlayerVisible(value));
            }
        });
        HBox textToolsRow = panel.row(panel.toolButtons.get(EditorTool.TEXT), panel.textControls.layerToggle, panel.textControls.autoSizeToggle, panel.textControls.playerToggle, textSpacer, panel.textControls.deleteButton);
        return textToolsRow;
    }

    private HBox textSizeRow() {
        panel.textControls.sizeSpinner = new Spinner<>();
        panel.textControls.sizeSpinner.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(TextEditing.textMinFont(), TextEditing.textMaxFont(),
                Math.max(TextEditing.textMinFont(), Math.min(TextEditing.textMaxFont(), DmProject.DEFAULT_TEXT_SIZE)), 2));
        panel.textControls.sizeSpinner.setEditable(true);
        panel.textControls.sizeSpinner.setPrefWidth(84);
        Icons.tooltip(panel.textControls.sizeSpinner, "Font size — applies to the selected text while typing, or to new text; "
                + "with a text box selected it changes all of its text");
        panel.textControls.sizeSpinner.getEditor().focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                try {
                    int typed = (int) Math.round(Double.parseDouble(panel.textControls.sizeSpinner.getEditor().getText().replace(',', '.')));
                    panel.textControls.sizeSpinner.getValueFactory().setValue(TextEditing.clampFontSize(typed));
                } catch (NumberFormatException ex) {
                    panel.textControls.sizeSpinner.getEditor().setText(String.valueOf(panel.textControls.sizeSpinner.getValue()));
                }
            }
        });
        panel.textControls.sizeSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!panel.controlsSync.active && newValue != null) {
                app.textEditing.applyTextFontSize(newValue);
            }
        });
        panel.textControls.colorPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_COLOR));
        Icons.tooltip(panel.textControls.colorPicker, "Text color — applies to the selected text while typing, or to new text");
        panel.textControls.colorPicker.setOnAction(e -> {
            if (!panel.controlsSync.active) {
                app.textEditing.applyTextColor(OverlayEditing.toHex(panel.textControls.colorPicker.getValue()));
            }
        });
        Button rotateTextLeft = Icons.button(MaterialDesignR.ROTATE_LEFT,
                "Rotate all text boxes 90° counter-clockwise on the player view only (the DM view is not affected)",
                () -> app.textEditing.rotateTexts(-1));
        Button rotateTextRight = Icons.button(MaterialDesignR.ROTATE_RIGHT,
                "Rotate all text boxes 90° clockwise on the player view only (the DM view is not affected)",
                () -> app.textEditing.rotateTexts(1));
        HBox textSizeRow = panel.row(Icons.icon(MaterialDesignF.FORMAT_SIZE), panel.textControls.sizeSpinner,
                Icons.icon(MaterialDesignF.FORMAT_COLOR_TEXT), panel.textControls.colorPicker, rotateTextLeft, rotateTextRight);
        return textSizeRow;
    }

    private HBox textBoxColorRow() {
        panel.textControls.backgroundPicker = new ColorPicker(Color.web(DmProject.DEFAULT_TEXT_BACKGROUND));
        Icons.tooltip(panel.textControls.backgroundPicker, "Text box background color (light gray by default)");
        panel.textControls.backgroundPicker.setOnAction(e -> {
            if (!panel.controlsSync.active) {
                app.textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(TextEditing.toRgba(panel.textControls.backgroundPicker.getValue())));
            }
        });
        panel.textControls.borderPicker = new ColorPicker(Color.TRANSPARENT);
        Icons.tooltip(panel.textControls.borderPicker, "Text box border color (transparent by default)");
        panel.textControls.borderPicker.setOnAction(e -> {
            if (!panel.controlsSync.active) {
                app.textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(TextEditing.toRgba(panel.textControls.borderPicker.getValue())));
            }
        });
        Button noFill = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No background", () -> {
            panel.textControls.backgroundPicker.setValue(Color.TRANSPARENT);
            app.textEditing.applyTextBoxStyle("Change text background", b -> b.setBackgroundColor(DmProject.TRANSPARENT));
        });
        Button noBorder = Icons.button(MaterialDesignC.CLOSE_CIRCLE_OUTLINE, "No border", () -> {
            panel.textControls.borderPicker.setValue(Color.TRANSPARENT);
            app.textEditing.applyTextBoxStyle("Change text border", b -> b.setBorderColor(DmProject.TRANSPARENT));
        });
        HBox textBoxColorRow = panel.row(Icons.icon(MaterialDesignF.FORMAT_COLOR_FILL), panel.textControls.backgroundPicker, noFill,
                Icons.icon(MaterialDesignB.BORDER_COLOR), panel.textControls.borderPicker, noBorder);
        return textBoxColorRow;
    }
}
