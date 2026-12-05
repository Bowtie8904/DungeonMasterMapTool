package dmmt.app;

import java.util.LinkedHashSet;
import java.util.Set;
import javafx.scene.control.Slider;

/**
 * The parts of the hosted workspace that a local gesture is changing right now (dragged tokens, layers, lights,
 * effects and text, the fog brush, the player viewport, sliders in use). Remote commits must not overwrite them.
 */
final class RemoteProtectedTargets {
    private final DungeonMasterMapToolApplication app;

    RemoteProtectedTargets(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /** Target keys such as {@code tokens:id} or {@code fog:geometry} of everything a local gesture holds. */
    Set<String> current() {
        Set<String> targets = new LinkedHashSet<>();
        if ((app.tokenEditing.draggingToken || app.tokenEditing.resizingToken || app.tokenEditing.rotatingToken) && app.state.getSelectedTokenId() != null) {
            targets.add("tokens:" + app.state.getSelectedTokenId());
        }
        if ((app.imageLayers.draggingLayer || app.imageLayers.resizingLayer) && app.state.getSelectedLayer() != null) {
            targets.add("imageLayers:" + app.state.getSelectedLayer().getId());
        }
        if (app.lightEditing.draggingLight && app.state.getSelectedLight() != null) {
            targets.add("lights:" + app.state.getSelectedLight().getId());
            targets.add("fog:geometry");
        }
        if ((app.overlayEditing.draggingOverlay || app.overlayEditing.resizingOverlay || app.overlayEditing.overlayStyleBefore != null) && app.state.getSelectedOverlayId() != null) {
            targets.add("overlays:" + app.state.getSelectedOverlayId());
            targets.add("fog:geometry");
        }
        if ((app.textEditing.draggingText || app.textEditing.resizingTextHandle >= 0) && app.state.getSelectedTextId() != null) {
            targets.add("textBoxes:" + app.state.getSelectedTextId());
        }
        if (app.textEditing.editingTextId != null) {
            targets.add("textBoxes:" + app.textEditing.editingTextId);
        }
        if (app.fogEditing.fogDragging) {
            targets.add("fog:geometry");
        }
        if (app.playerViewport.draggingPlayerViewport || (app.playerControls.playerZoomSlider != null && app.playerControls.playerZoomSlider.isValueChanging())) {
            targets.add("views:playerCamera");
            targets.add("views:playerZoomStep");
        }
        if (app.groupSelection.draggingGroup && app.groupSelection.groupStartPositions != null) {
            app.groupSelection.groupStartPositions.keySet().forEach(key -> addRemoteMovementTarget(targets, key));
        }
        if (app.groupSelection.nudgeStartPositions != null) {
            app.groupSelection.nudgeStartPositions.keySet().forEach(key -> addRemoteMovementTarget(targets, key));
        }
        protectRemoteSlider(targets, app.atmosphere.ambientBrightnessSlider, "lighting:ambientBrightness");
        protectRemoteSlider(targets, app.atmosphere.lightTintSlider, "lighting:lightTint");
        protectRemoteSlider(targets, app.atmosphere.brightCoreSlider, "lighting:brightCore");
        protectRemoteSlider(targets, app.atmosphere.weatherIntensitySlider, "project:weather");
        protectRemoteSlider(targets, app.atmosphere.lightningIntervalSlider, "project:weather");
        if (targets.contains("fog:geometry")) {
            targets.add("fog:enabled");
            targets.add("fog:maskResolution");
        }
        return targets;
    }

    static void protectRemoteSlider(Set<String> targets, Slider slider, String target) {
        if (slider != null && slider.isValueChanging()) {
            targets.add(target);
        }
    }

    static void addRemoteMovementTarget(Set<String> targets, String key) {
        String[] parts = key.split(":", 2);
        String group = switch (parts[0]) {
            case "token" -> "tokens";
            case "layer" -> "imageLayers";
            case "light" -> "lights";
            case "overlay" -> "overlays";
            case "text" -> "textBoxes";
            default -> throw new IllegalArgumentException("Unknown editor movement target.");
        };
        targets.add(group + ":" + parts[1]);
        if (group.equals("lights") || group.equals("overlays")) {
            targets.add("fog:geometry");
        }
    }
}
