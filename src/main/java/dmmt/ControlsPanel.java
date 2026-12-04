package dmmt;

import dmmt.app.editor.EditorMath;
import dmmt.log.Log;
import dmmt.app.editor.EditorTool;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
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
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleGroup;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignT;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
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
        createToolButtons();
        MapToolSections mapTools = new MapToolSections(app, this);
        EffectTextSections effectText = new EffectTextSections(app, this);
        PlayerViewSections playerView = new PlayerViewSections(app, this);
        ControlSection tools = mapTools.toolsSection();
        ControlSection fog = mapTools.fogSection();
        ControlSection lighting = mapTools.lightingSection();
        ControlSection effects = effectText.effectsSection();
        ControlSection text = effectText.textSection();
        ControlSection building = mapTools.buildingSection(stage);
        ControlSection player = playerView.playerSection(stage);
        ControlSection weather = playerView.weatherSection();
        if (Tuning.AUDIO_ENABLED.get()) {
            app.audioControls = new AudioControls(app.preferences, () -> app.primaryStage);
            app.audioControls.setApiControlsChangedHandler(this::registerAudioApiControls);
        }
        createChatSection();
        createRailToggles();
        app.handoutsPanel = new HandoutsPanel(() -> app.mapCenter, app::status);
        filesSection = new ControlSection("Handouts", MaterialDesignF.FOLDER_IMAGE, "files", app.handoutsPanel);
        List<ControlSection> sectionList = List.of(
                app.chatSection,
                measureSection(),
                filesSection,
                tools, fog, lighting, weather, effects, text, building, player,
                new ControlSection("Performance", MaterialDesignS.SPEEDOMETER, "performance",
                        frameRateGrid()));
        HBox panel = createRailPanel(sectionList);
        app.canvas.setActiveTool(EditorTool.SELECT);
        syncControlsFromProject();
        return panel;
    }

    /** The chat section with a pop-out action and an unread dot on its rail icon. */
    private void createChatSection() {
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
    }

    /** Rail buttons without a section: the compendium window and the custom effects dialog. */
    private void createRailToggles() {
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
    }

    /** The shared online measurement shapes and their color. */
    private ControlSection measureSection() {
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
        return new ControlSection("Measure", MaterialDesignR.RULER, "measure",
                measureRow, measureColorPicker, measureHint);
    }

    /**
     * The rail of section icons and the flyout that shows one section at a time; its icon on the rail opens and closes
     * it. Also registers the API controls that open a section and the settings.
     */
    private HBox createRailPanel(List<ControlSection> sectionList) {
        VBox flyout = new VBox();
        flyout.getStyleClass().add("dm-flyout");
        flyout.setPrefWidth(268);
        flyout.setMaxWidth(268);
        flyout.setVisible(false);
        flyout.setManaged(false);
        boolean[] chatShown = {false};
        ScrollPane scroll = flyoutScroll(flyout, chatShown);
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
        railGroup.selectedToggleProperty().addListener((observable, oldToggle, newToggle) ->
                showSection(newToggle, flyout, scroll, chatShown));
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
        return panel;
    }

    /** Scrolls the flyout; with the chat open it fills the map height above the fear overlay. */
    private ScrollPane flyoutScroll(VBox flyout, boolean[] chatShown) {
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
        return scroll;
    }

    private void showSection(Toggle newToggle, VBox flyout, ScrollPane scroll, boolean[] chatShown) {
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
    }

    /** One toggle per editor tool in a shared group; deselecting a tool returns to Select. */
    private void createToolButtons() {
        ToggleGroup toolGroup = new ToggleGroup();
        for (EditorTool tool : EditorTool.values()) {
            ToggleButton button = Icons.toggle(tool.icon(), tool.label() + " — " + tool.description());
            button.setToggleGroup(toolGroup);
            button.setOnAction(e -> app.canvas.setActiveTool(button.isSelected() ? tool : EditorTool.SELECT));
            toolButtons.put(tool, button);
        }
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
        HBox targetRow = calibrationRow("Target FPS", fpsSpinner(DungeonMasterMapToolApplication.PREF_FPS_TARGET, app.frameLoop.targetFps, Math.min(10, Tuning.MAX_FPS.get()), Tuning.MAX_FPS.get(),
                "Frame rate while you interact with the map (mouse, keyboard, laser). Applies to DM and player view.",
                value -> app.frameLoop.targetFps = value));
        HBox animationRow = calibrationRow("Animation FPS", fpsSpinner(DungeonMasterMapToolApplication.PREF_FPS_ANIMATION, app.frameLoop.animationFps, 1, Tuning.MAX_FPS.get(),
                "Frame rate of effect textures and light flicker. Flicker never updates faster than this, even while you interact (never above the target FPS).",
                value -> {
                    app.frameLoop.animationFps = value;
                    CanvasMapRenderer.setAnimationFps(value);
                }));
        HBox idleRow = calibrationRow("Idle FPS", fpsSpinner(DungeonMasterMapToolApplication.PREF_FPS_IDLE, app.frameLoop.idleFps, 1, Math.min(60, Tuning.MAX_FPS.get()),
                "Frame rate when nothing moves and there was no input for a moment. Lower saves CPU.",
                value -> app.frameLoop.idleFps = value));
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
            app.localApi.applySettings();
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
