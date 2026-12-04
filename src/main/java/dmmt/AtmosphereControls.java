package dmmt;

import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.render.WeatherEffects;
import dmmt.render.WeatherType;
import dmmt.service.FogService;
import dmmt.service.Tuning;
import dmmt.ui.Icons;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignB;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignW;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * The DM controls for the map's atmosphere: weather and lightning, light tint, bright core, ambient brightness,
 * time of day, fog sharpness and effects, and the brush size slider. Slider changes are committed to the editor
 * history when the drag ends.
 * <p>Runs on the JavaFX application thread.
 */
final class AtmosphereControls {
    private final DungeonMasterMapToolApplication app;
    ComboBox<WeatherType> weatherBox;
    ToggleButton weatherIndoorsToggle;
    Slider weatherIntensitySlider;
    Label weatherIntensityValue;
    double weatherIntensityCommitted = WeatherEffects.defaultIntensity();
    Slider lightningIntervalSlider;
    Label lightningIntervalValue;
    double lightningIntervalCommitted = Tuning.WEATHER_LIGHTNING_INTERVAL.get();
    Slider lightTintSlider;
    Label lightTintValue;
    /** Last committed light tint of the current map; the "before" value for undo. */
    double lightTintCommitted = CanvasMapRenderer.defaultLightTint();
    Slider brightCoreSlider;
    Label brightCoreValue;
    /** Last committed bright core strength of the current map; the "before" value for undo. */
    double brightCoreCommitted = CanvasMapRenderer.defaultBrightCore();
    Slider ambientBrightnessSlider;
    Label ambientBrightnessValue;
    /** Last committed ambient brightness of the current preset; the "before" value for undo. */
    double ambientBrightnessCommitted;
    final Map<TimeOfDayPreset, ToggleButton> timeButtons = new EnumMap<>(TimeOfDayPreset.class);

    AtmosphereControls(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /**
     * Global strength of the light colour tint over lit areas. Stored in the settings file so it
     * applies to every light in every project; the renderer picks it up on the next frame.
     */
    /**
     * Strength of the light colour tint over lit areas on this map. Saved with the map (in {@code lighting.lightTint}
     * of the project file) so different maps can use different strengths; the renderer picks it up on the next frame.
     */
    HBox lightTintSlider() {
        double initial = CanvasMapRenderer.defaultLightTint();
        Slider slider = new Slider(CanvasMapRenderer.MIN_LIGHT_TINT, CanvasMapRenderer.maxLightTint(), initial);
        slider.setMajorTickUnit(0.01);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.01);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Light colour tint strength on this map (saved with the map). "
                + "Lower keeps the map's own colours, higher tints lit areas with the light colour. Double-click to reset.");
        Label value = new Label(Math.round(initial * 100) + "%");
        value.getStyleClass().add("value-label");
        lightTintSlider = slider;
        lightTintValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (app.controls.syncingControls) {
                return;
            }
            app.state.getProject().getLighting().setLightTint(CanvasMapRenderer.clampLightTint(newValue.doubleValue()));
            if (!slider.isValueChanging()) {
                commitLightTint();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !app.controls.syncingControls) {
                commitLightTint();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(CanvasMapRenderer.defaultLightTint());
                commitLightTint();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignP.PALETTE_OUTLINE);
        icon.getStyleClass().add("muted-icon");
        HBox box = app.controls.row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /**
     * Strength of each light's bright-core highlight on this map: a small additive hot-spot at each light's own
     * position that brightens the map art underneath (not a flat overlay). Saved with the map (in
     * {@code lighting.brightCore} of the project file); the renderer picks it up on the next frame.
     */
    HBox brightCoreSlider() {
        double initial = CanvasMapRenderer.defaultBrightCore();
        Slider slider = new Slider(CanvasMapRenderer.MIN_BRIGHT_CORE, CanvasMapRenderer.maxBrightCore(), initial);
        slider.setMajorTickUnit(0.01);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.01);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Bright core strength on this map (saved with the map). "
                + "0% is off; higher brightens the map art at each light's own center instead of covering it. Double-click to reset.");
        Label value = new Label(Math.round(initial * 100) + "%");
        value.getStyleClass().add("value-label");
        brightCoreSlider = slider;
        brightCoreValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (app.controls.syncingControls) {
                return;
            }
            app.state.getProject().getLighting().setBrightCore(CanvasMapRenderer.clampBrightCore(newValue.doubleValue()));
            if (!slider.isValueChanging()) {
                commitBrightCore();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !app.controls.syncingControls) {
                commitBrightCore();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(CanvasMapRenderer.defaultBrightCore());
                commitBrightCore();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignW.WHITE_BALANCE_SUNNY);
        icon.getStyleClass().add("muted-icon");
        HBox box = app.controls.row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /**
     * Ambient brightness of the current time-of-day preset for this map (saved in the project).
     * Updates live while dragging; the change is recorded as one undo step on release.
     */
    HBox ambientBrightnessSlider() {
        Slider slider = new Slider(TimeOfDayPreset.MIN_BRIGHTNESS, TimeOfDayPreset.MAX_BRIGHTNESS, 0);
        slider.setMajorTickUnit(0.05);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.05);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Ambient brightness for the current time of day on this map "
                + "(saved with the map). Raise it if e.g. Night is too dark without a light. Double-click to reset.");
        Label value = new Label(formatAmbientBrightness(0));
        value.getStyleClass().add("value-label");
        ambientBrightnessSlider = slider;
        ambientBrightnessValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(formatAmbientBrightness(newValue.doubleValue()));
            if (app.controls.syncingControls) {
                return;
            }
            app.state.getProject().getLighting().putAmbientBrightness(app.state.getProject().getLighting().getTimeOfDayPreset(), newValue.doubleValue());
            if (!slider.isValueChanging()) {
                commitAmbientBrightness();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !app.controls.syncingControls) {
                commitAmbientBrightness();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(0);
                commitAmbientBrightness();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignB.BRIGHTNESS_6);
        icon.getStyleClass().add("muted-icon");
        HBox box = app.controls.row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /** A brush size slider; all brush sliders share one value. */
    HBox brushSlider() {
        Slider slider = new Slider(Math.min(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()), Math.max(Tuning.BRUSH_MIN.get(), Tuning.BRUSH_MAX.get()), app.brushSize.get());
        slider.setMajorTickUnit(0.1);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.1);
        slider.valueProperty().bindBidirectional(app.brushSize);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Brush size in tiles — Alt + mouse wheel over the map with a fog brush, Draw or Line");
        Label value = new Label();
        value.getStyleClass().add("value-label");
        value.textProperty().bind(app.brushSize.asString("%.1f t"));
        FontIcon icon = Icons.icon(MaterialDesignB.BRUSH);
        icon.getStyleClass().add("muted-icon");
        HBox box = app.controls.row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /**
     * Global fog edge sharpness (fog cells per grid cell). Stored in the settings file so it applies
     * to every project; the fog mask is resampled when the slider is released.
     */
    HBox fogSharpnessSlider() {
        int initial = FogService.getCellsPerGrid();
        Slider slider = new Slider(FogService.minCellsPerGrid(), FogService.maxCellsPerGrid(), initial);
        slider.setMajorTickUnit(1);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(1);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Fog shadow edge sharpness (fog cells per tile, applies to all maps). "
                + "Higher is smoother but uses more memory and CPU.");
        Label value = new Label(initial + "/t");
        value.getStyleClass().add("value-label");
        Runnable apply = () -> {
            int cells = (int) Math.round(slider.getValue());
            if (cells != FogService.getCellsPerGrid()) {
                FogService.setCellsPerGrid(cells);
                app.preferences.putInt(DungeonMasterMapToolApplication.PREF_FOG_CELLS_PER_GRID, FogService.getCellsPerGrid());
                app.status("Fog sharpness: " + FogService.getCellsPerGrid() + " cells per tile.");
            }
        };
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue()) + "/t");
            if (!slider.isValueChanging()) {
                apply.run();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing) {
                apply.run();
            }
        });
        FontIcon icon = Icons.icon(MaterialDesignB.BLUR);
        icon.getStyleClass().add("muted-icon");
        HBox box = app.controls.row(icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /** Global soft fog edge width and the fade-in/out toggle; both are stored in the settings file. */
    HBox fogEffectsRow() {
        ToggleButton fade = Icons.toggle(MaterialDesignA.ANIMATION_OUTLINE,
                "Fade fog in and out when it is revealed or hidden (applies to all maps)");
        fade.setSelected(CanvasMapRenderer.isFogFadeEnabled());
        fade.setOnAction(e -> {
            CanvasMapRenderer.setFogFadeEnabled(fade.isSelected());
            app.preferences.putBoolean(DungeonMasterMapToolApplication.PREF_FOG_FADE, fade.isSelected());
            app.lastInputNanos = System.nanoTime();
        });
        Slider slider = new Slider(0, CanvasMapRenderer.maxFogSoftness(), CanvasMapRenderer.getFogSoftness());
        slider.setBlockIncrement(0.05);
        HBox.setHgrow(slider, Priority.ALWAYS);
        slider.setPrefWidth(90);
        Icons.tooltip(slider, "Soft fog edge width in tiles (0 = hard edge, applies to all maps)");
        Label value = new Label(Math.round(slider.getValue() * 100) + "%");
        value.getStyleClass().add("value-label");
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            double softness = Math.round(newValue.doubleValue() * 20) / 20.0;
            value.setText(Math.round(softness * 100) + "%");
            CanvasMapRenderer.setFogSoftness(softness);
            app.preferences.putDouble(DungeonMasterMapToolApplication.PREF_FOG_SOFTNESS, softness);
            app.lastInputNanos = System.nanoTime();
        });
        FontIcon icon = Icons.icon(MaterialDesignB.BLUR_LINEAR);
        icon.getStyleClass().add("muted-icon");
        HBox box = app.controls.row(fade, icon, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    /** Ambient weather of this map: type dropdown plus a subtle-to-stronger intensity slider, both undoable. */
    HBox weatherRow() {
        weatherBox = new ComboBox<>();
        weatherBox.getItems().addAll(WeatherType.values());
        weatherBox.setValue(WeatherType.NONE);
        weatherBox.setMaxWidth(Double.MAX_VALUE);
        Icons.tooltip(weatherBox, "Ambient weather for this map, shown to DM and players above the map and below fog and text.");
        weatherBox.setOnAction(e -> {
            if (!app.controls.syncingControls && weatherBox.getValue() != null) {
                changeWeather(weatherBox.getValue().key(), currentWeather().getIntensity());
            }
        });

        Slider slider = new Slider(WeatherEffects.MIN_INTENSITY, WeatherEffects.MAX_INTENSITY,
                WeatherEffects.defaultIntensity());
        slider.setMajorTickUnit(0.05);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        slider.setBlockIncrement(0.05);
        slider.setPrefWidth(70);
        HBox.setHgrow(slider, Priority.ALWAYS);
        Icons.tooltip(slider, "Weather intensity (rain amount for thunderstorms, not lightning frequency). Double-click to reset.");
        Label value = new Label(Math.round(slider.getValue() * 100) + "%");
        value.getStyleClass().add("value-label");
        weatherIntensitySlider = slider;
        weatherIntensityValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(Math.round(newValue.doubleValue() * 100) + "%");
            if (app.controls.syncingControls) {
                return;
            }
            app.state.getProject().getWeather().setIntensity(newValue.doubleValue());
            if (!slider.isValueChanging()) {
                commitWeatherIntensity();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !app.controls.syncingControls) {
                commitWeatherIntensity();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(WeatherEffects.defaultIntensity());
                commitWeatherIntensity();
            }
        });
        HBox box = app.controls.row(weatherBox, slider, value);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    DmProject.WeatherState currentWeather() {
        if (app.state.getProject().getWeather() == null) {
            app.state.getProject().setWeather(DmProject.WeatherState.builder().build());
        }
        return app.state.getProject().getWeather();
    }

    void syncWeatherIndoorsToggle() {
        if (weatherIndoorsToggle != null) {
            WeatherType type = WeatherType.from(currentWeather().getType());
            weatherIndoorsToggle.setSelected(type.indoors());
            weatherIndoorsToggle.setDisable(type == WeatherType.NONE);
        }
    }

    HBox lightningIntervalRow() {
        Label label = new Label("Lightning interval");
        Slider slider = new Slider(WeatherEffects.MIN_LIGHTNING_INTERVAL, WeatherEffects.MAX_LIGHTNING_INTERVAL,
                Tuning.WEATHER_LIGHTNING_INTERVAL.get());
        slider.setBlockIncrement(1);
        slider.setPrefWidth(70);
        HBox.setHgrow(slider, Priority.ALWAYS);
        Icons.tooltip(slider, "Seconds between lightning strikes, with natural variation. Lower = more frequent; independent of rain intensity. Double-click to reset.");
        Label value = new Label();
        value.getStyleClass().add("value-label");
        lightningIntervalSlider = slider;
        lightningIntervalValue = value;
        slider.valueProperty().addListener((obs, oldValue, newValue) -> {
            value.setText(String.format(java.util.Locale.ROOT, "%.1f s", newValue.doubleValue()));
            if (app.controls.syncingControls) {
                return;
            }
            currentWeather().setLightningIntervalSeconds(newValue.doubleValue());
            if (!slider.isValueChanging()) {
                commitLightningInterval();
            }
        });
        slider.valueChangingProperty().addListener((obs, wasChanging, changing) -> {
            if (!changing && !app.controls.syncingControls) {
                commitLightningInterval();
            }
        });
        slider.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                slider.setValue(Tuning.WEATHER_LIGHTNING_INTERVAL.get());
                commitLightningInterval();
            }
        });
        slider.setDisable(true);
        value.setText(String.format(java.util.Locale.ROOT, "%.1f s", slider.getValue()));
        return app.controls.row(label, slider, value);
    }

    void commitLightningInterval() {
        double before = lightningIntervalCommitted;
        double after = currentWeather().getLightningIntervalSeconds();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        lightningIntervalCommitted = after;
        app.editorHistory.record("Change lightning interval",
                () -> setLightningInterval(after), () -> setLightningInterval(before));
    }

    void setLightningInterval(double seconds) {
        currentWeather().setLightningIntervalSeconds(WeatherEffects.clampLightningInterval(seconds));
        app.controls.syncControlsFromProject();
    }

    void changeWeather(String typeKey, double intensity) {
        DmProject.WeatherState weather = currentWeather();
        String beforeType = weather.getType();
        double beforeIntensity = weather.getIntensity();
        if (WeatherType.from(beforeType) == WeatherType.from(typeKey)) {
            return;
        }
        app.editorHistory.execute(
                "Change weather",
                () -> setWeather(typeKey, intensity),
                () -> setWeather(beforeType, beforeIntensity)
        );
        app.status("Weather: " + WeatherType.from(typeKey).label());
    }

    void commitWeatherIntensity() {
        double before = weatherIntensityCommitted;
        double after = currentWeather().getIntensity();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        weatherIntensityCommitted = after;
        String typeKey = currentWeather().getType();
        app.editorHistory.record(
                "Change weather intensity",
                () -> setWeather(typeKey, after),
                () -> setWeather(typeKey, before)
        );
    }

    void setWeather(String typeKey, double intensity) {
        DmProject.WeatherState weather = currentWeather();
        weather.setType(WeatherType.from(typeKey).key());
        weather.setIntensity(WeatherEffects.clampIntensity(intensity));
        app.controls.syncControlsFromProject();
    }

    static String formatAmbientBrightness(double brightness) {
        long percent = Math.round(brightness * 100);
        return (percent > 0 ? "+" : "") + percent + "%";
    }

    void commitAmbientBrightness() {
        String presetName = app.state.getProject().getLighting().getTimeOfDayPreset();
        double before = ambientBrightnessCommitted;
        double after = app.state.getProject().getLighting().ambientBrightnessFor(presetName);
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        ambientBrightnessCommitted = after;
        TimeOfDayPreset preset = TimeOfDayPreset.from(presetName);
        app.editorHistory.record(
                "Change " + preset.label().toLowerCase(Locale.ROOT) + " brightness",
                () -> setAmbientBrightness(presetName, after),
                () -> setAmbientBrightness(presetName, before)
        );
        app.status(preset.label() + " brightness on this map: " + formatAmbientBrightness(after) + ".");
    }

    void setAmbientBrightness(String presetName, double brightness) {
        app.state.getProject().getLighting().putAmbientBrightness(presetName, brightness);
        app.controls.syncControlsFromProject();
    }

    void commitLightTint() {
        double before = lightTintCommitted;
        double after = app.state.getProject().getLighting().getLightTint();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        lightTintCommitted = after;
        app.editorHistory.record(
                "Change light tint",
                () -> setLightTint(after),
                () -> setLightTint(before)
        );
        app.status("Light tint on this map: " + Math.round(after * 100) + "%.");
    }

    void setLightTint(double value) {
        app.state.getProject().getLighting().setLightTint(CanvasMapRenderer.clampLightTint(value));
        app.controls.syncControlsFromProject();
    }

    void commitBrightCore() {
        double before = brightCoreCommitted;
        double after = app.state.getProject().getLighting().getBrightCore();
        if (Math.abs(after - before) < 1e-9) {
            return;
        }
        brightCoreCommitted = after;
        app.editorHistory.record(
                "Change bright core",
                () -> setBrightCore(after),
                () -> setBrightCore(before)
        );
        app.status("Bright core on this map: " + Math.round(after * 100) + "%.");
    }

    void setBrightCore(double value) {
        app.state.getProject().getLighting().setBrightCore(CanvasMapRenderer.clampBrightCore(value));
        app.controls.syncControlsFromProject();
    }

    static Ikon timeOfDayIcon(TimeOfDayPreset preset) {
        return switch (preset) {
            case DAY -> MaterialDesignW.WEATHER_SUNNY;
            case DAWN -> MaterialDesignW.WEATHER_SUNSET_UP;
            case DUSK -> MaterialDesignW.WEATHER_SUNSET_DOWN;
            case NIGHT -> MaterialDesignW.WEATHER_NIGHT;
        };
    }

    void changeTimeOfDay(TimeOfDayPreset preset) {
        String before = app.state.getProject().getLighting().getTimeOfDayPreset();
        String after = preset.name();
        if (after.equalsIgnoreCase(before)) {
            return;
        }
        app.editorHistory.execute(
                "Change time of day",
                () -> setTimeOfDay(after),
                () -> setTimeOfDay(before)
        );
        app.status("Time of day: " + preset.label());
    }

    void setTimeOfDay(String presetName) {
        app.state.getProject().getLighting().setTimeOfDayPreset(presetName);
        app.controls.syncControlsFromProject();
    }
}
