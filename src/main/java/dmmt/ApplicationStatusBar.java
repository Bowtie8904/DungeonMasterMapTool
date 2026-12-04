package dmmt;

import dmmt.render.PerformanceMode;
import dmmt.ui.Icons;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;

/**
 * The status bar of the DM window: library sidebar, performance mode, diagnostics and settings buttons, the current
 * activity text and the player output state. Runs on the JavaFX application thread.
 */
final class ApplicationStatusBar {
    private static final String PREF_SIDEBAR_VISIBLE = "ui.sidebarVisible";
    private static final String PREF_PERFORMANCE_MODE = "ui.performanceMode";
    private final DungeonMasterMapToolApplication app;
    /** Shows the current activity; package-private for tests. */
    Label statusLabel;
    private Tooltip statusTooltip;

    ApplicationStatusBar(DungeonMasterMapToolApplication app) {
        this.app = app;
    }

    /**
     * Builds the bar. The sidebar toggle shows or hides the left column of {@code root}; its buttons are registered as
     * local API controls.
     */
    HBox create(BorderPane root) {
        statusLabel = new Label("Ready");
        statusLabel.setMinWidth(0);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        statusLabel.getStyleClass().add("status-message");
        statusTooltip = Icons.tooltip("Current application activity");
        statusLabel.setTooltip(statusTooltip);
        app.sidebarToggle = Icons.toggle(MaterialDesignD.DOCK_LEFT, "Show / hide the map and token libraries");
        app.sidebarToggle.setSelected(app.preferences.getBoolean(PREF_SIDEBAR_VISIBLE, true));
        app.sidebarToggle.selectedProperty().addListener((obs, was, visible) -> {
            root.setLeft(visible ? app.leftColumn : null);
            app.preferences.putBoolean(PREF_SIDEBAR_VISIBLE, visible);
        });
        if (!app.sidebarToggle.isSelected()) {
            root.setLeft(null);
        }
        ToggleButton performanceToggle = createPerformanceToggle();
        ToggleButton diagnosticsToggle = app.diagnostics.createToggle();
        app.playerOutputLabel = new Label();
        app.playerOutputLabel.setMinWidth(Region.USE_PREF_SIZE);
        app.playerOutputLabel.getStyleClass().add("player-output-status");
        app.playerWindow.updatePlayerOutputStatus();
        Label activityHeading = new Label("Activity");
        activityHeading.getStyleClass().add("status-heading");
        Button settingsButton = Icons.button(MaterialDesignC.COG_OUTLINE, "Settings", app.controls::openSettings);
        app.extraApiControls.put("ui.library", app.sidebarToggle);
        app.extraApiControls.put("ui.performance", performanceToggle);
        app.extraApiControls.put("ui.diagnostics", diagnosticsToggle);
        app.extraApiControls.put("ui.settings", settingsButton);
        HBox statusBar = new HBox(app.sidebarToggle, performanceToggle, diagnosticsToggle, settingsButton, activityHeading,
                statusLabel, app.playerOutputLabel);
        HBox.setHgrow(statusLabel, Priority.ALWAYS);
        return statusBar;
    }

    private ToggleButton createPerformanceToggle() {
        ToggleButton performanceToggle = Icons.toggle(MaterialDesignS.SPEEDOMETER,
                "Performance mode — temporarily lowers shadow quality, map image detail and soft edges, freezes animations and flicker, "
                        + "and limits FPS. Your settings and maps are not changed.");
        performanceToggle.setSelected(app.preferences.getBoolean(PREF_PERFORMANCE_MODE, false));
        PerformanceMode.setEnabled(performanceToggle.isSelected());
        performanceToggle.selectedProperty().addListener((obs, was, on) -> {
            PerformanceMode.setEnabled(on);
            app.preferences.putBoolean(PREF_PERFORMANCE_MODE, on);
            app.status(on ? "Performance mode on." : "Performance mode off.");
        });
        return performanceToggle;
    }

    /** Shows the text as the current activity, once the bar exists. */
    void show(String text) {
        if (statusLabel != null) {
            statusLabel.setText(text);
            if (statusTooltip != null) {
                statusTooltip.setText("Current activity: " + text);
            }
            statusLabel.setAccessibleText("Current activity: " + text);
        }
    }
}
