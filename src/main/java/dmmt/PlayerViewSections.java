package dmmt;

import dmmt.remote.RemotePlayerSession;
import dmmt.render.WeatherType;
import dmmt.service.Tuning;
import dmmt.ui.ControlSection;
import dmmt.ui.Icons;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.kordamp.ikonli.materialdesign2.MaterialDesignG;
import org.kordamp.ikonli.materialdesign2.MaterialDesignH;
import org.kordamp.ikonli.materialdesign2.MaterialDesignI;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;
import dmmt.log.Log;

/**
 * The DM controls sections for the player view and the weather. Controls that other parts of the editor read stay
 * fields of {@link ControlsPanel}.
 */
final class PlayerViewSections {
    private static final Log LOG = Log.of(ControlsPanel.class);
    private final DungeonMasterMapToolApplication app;
    private final ControlsPanel panel;

    PlayerViewSections(DungeonMasterMapToolApplication app, ControlsPanel panel) {
        this.app = app;
        this.panel = panel;
    }

    /** Player window, freeze, scale test, handouts, grid, screen and its calibration, and the player zoom. */
    ControlSection playerSection(Stage stage) {
        HBox playerRow = playerRow(stage);
        HBox playerGridRow = playerGridRow();
        HBox screenRow = screenRow();
        VBox scaleGrid = scaleGrid();
        HBox playerZoomRow = playerZoomRow();
        app.dmControlVisibility.registerRow("player", playerRow, "window", "freeze", "scaleTest", "handout");
        app.dmControlVisibility.registerRow("player", playerGridRow, "grid", "gridOpacity", "gridOpacity");
        app.dmControlVisibility.register("player.screen", screenRow);
        app.dmControlVisibility.register("player.zoom", playerZoomRow);
        return new ControlSection("Player view", MaterialDesignP.PROJECTOR, "player",
                playerRow, playerGridRow, screenRow, scaleGrid, playerZoomRow);
    }

    private HBox playerRow(Stage stage) {
        panel.playerWindowToggle = Icons.toggle(MaterialDesignP.PROJECTOR,
                "Player window on / off (borderless fullscreen on the selected screen)");
        panel.playerWindowToggle.setOnAction(e -> {
            if (panel.playerWindowToggle.isSelected()) {
                app.playerWindow.openPlayerWindow();
            } else {
                app.playerWindow.closePlayerWindow();
            }
        });
        panel.freezePlayerButton = Icons.toggle(MaterialDesignS.SNOWFLAKE,
                "Freeze — players keep seeing the current view while you prepare or switch maps");
        panel.freezePlayerButton.setOnAction(e -> {
            app.playerWindow.setPlayerFrozen(panel.freezePlayerButton.isSelected());
            app.status(panel.freezePlayerButton.isSelected()
                    ? "Player view frozen. DM viewport can still be moved."
                    : "Player view unfrozen.");
        });
        ToggleButton scaleTest = Icons.toggle(MaterialDesignR.RULER_SQUARE,
                "Show a 1-inch test square on the player screen to check the scale");
        panel.scaleTestToggle = scaleTest;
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
        panel.playerGridToggle = Icons.toggle(MaterialDesignG.GRID,
                "Show grid over the player map (does not remove grid lines baked into the image)");
        panel.playerGridToggle.setSelected(app.showPlayerGrid);
        panel.playerGridToggle.setOnAction(e -> {
            app.showPlayerGrid = panel.playerGridToggle.isSelected();
            app.preferences.putBoolean(DungeonMasterMapToolApplication.PREF_PLAYER_SHOW_GRID, app.showPlayerGrid);
            app.status(app.showPlayerGrid ? "Player grid shown." : "Player grid hidden.");
        });
        HBox playerRow = panel.row(panel.playerWindowToggle, panel.freezePlayerButton, scaleTest, handoutButton);
        return playerRow;
    }

    private HBox playerGridRow() {
        panel.gridOpacitySlider = new Slider(Tuning.GRID_OPACITY.min(), Tuning.GRID_OPACITY.max(), Tuning.GRID_OPACITY.get());
        panel.gridOpacitySlider.setMajorTickUnit(0.01);
        panel.gridOpacitySlider.setMinorTickCount(0);
        panel.gridOpacitySlider.setSnapToTicks(true);
        panel.gridOpacitySlider.setBlockIncrement(0.01);
        panel.gridOpacitySlider.setPrefWidth(90);
        HBox.setHgrow(panel.gridOpacitySlider, Priority.ALWAYS);
        Icons.tooltip(panel.gridOpacitySlider, "Grid opacity (0-100%, shared with the DM background grid)");
        Label gridOpacityValue = new Label(Math.round(panel.gridOpacitySlider.getValue() * 100) + "%");
        gridOpacityValue.getStyleClass().add("value-label");
        panel.gridOpacitySlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            gridOpacityValue.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (!panel.controlsSync.active) {
                app.preferences.applyEdit(Tuning.GRID_OPACITY.key(), String.valueOf(newValue.doubleValue()));
            }
        });
        HBox playerGridRow = panel.row(panel.playerGridToggle, panel.gridOpacitySlider, gridOpacityValue);
        return playerGridRow;
    }

    private HBox screenRow() {
        app.playerScreenSelector = new ComboBox<>();
        app.playerScreenSelector.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(app.playerScreenSelector, Priority.ALWAYS);
        Icons.tooltip(app.playerScreenSelector, "Screen used for the player window");
        app.playerWindow.refreshPlayerScreenSelector();
        app.playerScreenSelector.setOnAction(e -> {
            if (panel.controlsSync.active) return;
            app.playerWindow.rememberSelectedPlayerScreenIndex();
            if (panel.screenInchesSpinner != null) {
                panel.controlsSync.active = true;
                try {
                    panel.screenInchesSpinner.getValueFactory().setValue(app.playerWindow.loadScreenDiagonal());
                } finally {
                    panel.controlsSync.active = false;
                }
            }
        });
        HBox screenRow = panel.row(Icons.icon(MaterialDesignM.MONITOR_SHARE), app.playerScreenSelector);
        return screenRow;
    }

    /** Screen diagonal and tile size, which set the player scale of one inch per tile. */
    private VBox scaleGrid() {
        panel.screenInchesSpinner = panel.createDoubleSpinner(PlayerWindowController.diagonalMin(), PlayerWindowController.diagonalMax(), app.playerWindow.loadScreenDiagonal(), 0.5, 84);
        Icons.tooltip(panel.screenInchesSpinner, "Diagonal of the player screen in inches (used for the 1-inch grid)");
        panel.screenInchesSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!panel.controlsSync.active && newValue != null) {
                app.preferences.putDouble(DungeonMasterMapToolApplication.PREF_SCREEN_DIAGONAL_PREFIX + app.playerWindow.selectedScreenIndex(), newValue);
                LOG.info("Player screen diagonal set to {} in", newValue);
            }
        });
        panel.tileInchesSpinner = panel.createDoubleSpinner(Math.min(Tuning.PLAYER_TILE_INCHES_MIN.get(), Tuning.PLAYER_TILE_INCHES_MAX.get()),
                Math.max(Tuning.PLAYER_TILE_INCHES_MIN.get(), Tuning.PLAYER_TILE_INCHES_MAX.get()),
                app.preferences.getDouble(DungeonMasterMapToolApplication.PREF_TILE_INCHES, 1.0), 0.05, 84);
        Icons.tooltip(panel.tileInchesSpinner, "Size of one map tile on the player screen in inches");
        panel.tileInchesSpinner.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (!panel.controlsSync.active && newValue != null) {
                app.preferences.putDouble(DungeonMasterMapToolApplication.PREF_TILE_INCHES, newValue);
                LOG.info("Player tile size set to {} in", newValue);
            }
        });
        HBox diagonalRow = panel.calibrationRow("Screen diagonal (in)", panel.screenInchesSpinner);
        HBox tileSizeRow = panel.calibrationRow("Tile size (in)", panel.tileInchesSpinner);
        VBox scaleGrid = new VBox(4, diagonalRow, tileSizeRow);
        app.dmControlVisibility.registerRow("player", diagonalRow, "diagonal", "diagonal");
        app.dmControlVisibility.registerRow("player", tileSizeRow, "tileSize", "tileSize");
        app.dmControlVisibility.registerContainer(scaleGrid);
        return scaleGrid;
    }

    private HBox playerZoomRow() {
        panel.playerZoomSlider = new Slider(Tuning.PLAYER_ZOOM_MIN_STEP.get(), Tuning.PLAYER_ZOOM_MAX_STEP.get(), 0);
        panel.playerZoomSlider.setMajorTickUnit(0.05);
        panel.playerZoomSlider.setMinorTickCount(0);
        panel.playerZoomSlider.setSnapToTicks(true);
        panel.playerZoomSlider.setBlockIncrement(0.05);
        panel.playerZoomSlider.setPrefWidth(90);
        HBox.setHgrow(panel.playerZoomSlider, Priority.ALWAYS);
        Icons.tooltip(panel.playerZoomSlider, "Player view zoom for this map (saved with the map). 0 = calibrated tile size; "
                + "lower zooms out, higher zooms in. Double-click to reset (also via the Reset button in the player view box on the map).");
        panel.playerZoomValue = new Label(ControlsPanel.formatPlayerZoom(0));
        panel.playerZoomValue.getStyleClass().add("value-label");
        panel.playerZoomSlider.valueProperty().addListener((obs, oldValue, newValue) -> {
            panel.playerZoomValue.setText(ControlsPanel.formatPlayerZoom(newValue.doubleValue()));
            if (!panel.controlsSync.active) {
                app.state.getProject().getViews().setPlayerZoomStep(newValue.doubleValue());
                if (!panel.playerZoomSlider.isValueChanging()) LOG.info("Player view zoom step set to {}", ControlsPanel.formatPlayerZoom(newValue.doubleValue()));
            }
        });
        panel.playerZoomSlider.valueChangingProperty().addListener((obs, was, changing) -> {
            if (!changing && !panel.controlsSync.active) LOG.info("Player view zoom step set to {}", ControlsPanel.formatPlayerZoom(panel.playerZoomSlider.getValue()));
        });
        panel.playerZoomSlider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                panel.playerZoomSlider.setValue(0);
            }
        });
        HBox playerZoomRow = panel.row(Icons.icon(MaterialDesignM.MAGNIFY), panel.playerZoomSlider, panel.playerZoomValue);
        HBox.setHgrow(playerZoomRow, Priority.ALWAYS);
        return playerZoomRow;
    }

    /** Weather type and intensity, weather indoors and the lightning interval. */
    ControlSection weatherSection() {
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
        HBox weatherIndoorsRow = panel.row(app.atmosphere.weatherIndoorsToggle, new Label("Weather indoors"));
        HBox lightningIntervalRow = app.atmosphere.lightningIntervalRow();
        app.dmControlVisibility.registerRow("weather", weatherRow, "type", "intensity", "intensity");
        app.dmControlVisibility.register("weather.indoors", weatherIndoorsRow);
        app.dmControlVisibility.registerRow("weather", lightningIntervalRow,
                "lightningInterval", "lightningInterval", "lightningInterval");
        return new ControlSection("Weather", MaterialDesignW.WEATHER_PARTLY_RAINY, "weather",
                weatherRow, weatherIndoorsRow, lightningIntervalRow);
    }
}
