package dmmt.app;

import dmmt.fx.Icons;
import dmmt.render.PerformanceMode;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ProgressBar;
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
    private final DungeonMasterMapToolApplication app;
    /** Shows the current activity; package-private for tests. */
    Label statusLabel;
    private Tooltip statusTooltip;
    /** Progress of a long library operation (map pack export, batch import); hidden otherwise. */
    final ProgressBar progressBar = new ProgressBar();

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
        app.sidebarToggle.setSelected(app.prefs.get(AppPreferences.SIDEBAR_VISIBLE));
        app.sidebarToggle.selectedProperty().addListener((obs, was, visible) -> {
            root.setLeft(visible ? app.leftColumn : null);
            app.prefs.set(AppPreferences.SIDEBAR_VISIBLE, visible);
        });
        if (!app.sidebarToggle.isSelected()) {
            root.setLeft(null);
        }
        ToggleButton performanceToggle = createPerformanceToggle();
        ToggleButton diagnosticsToggle = app.diagnostics.createToggle();
        app.playerControls.outputLabel = new Label();
        app.playerControls.outputLabel.setMinWidth(Region.USE_PREF_SIZE);
        app.playerControls.outputLabel.getStyleClass().add("player-output-status");
        app.playerWindow.updatePlayerOutputStatus();
        Label activityHeading = new Label("Activity");
        activityHeading.getStyleClass().add("status-heading");
        Button settingsButton = Icons.button(MaterialDesignC.COG_OUTLINE, "Settings", app.controls::openSettings);
        app.extraApiControls.put("ui.library", app.sidebarToggle);
        app.extraApiControls.put("ui.performance", performanceToggle);
        app.extraApiControls.put("ui.diagnostics", diagnosticsToggle);
        app.extraApiControls.put("ui.settings", settingsButton);
        progressBar.getStyleClass().add("status-progress");
        progressBar.setFocusTraversable(false);
        showProgress(Double.NaN);
        HBox statusBar = new HBox(app.sidebarToggle, performanceToggle, diagnosticsToggle, settingsButton, activityHeading,
                statusLabel, progressBar, app.playerControls.outputLabel);
        HBox.setHgrow(statusLabel, Priority.ALWAYS);
        return statusBar;
    }

    private ToggleButton createPerformanceToggle() {
        ToggleButton performanceToggle = Icons.toggle(MaterialDesignS.SPEEDOMETER,
                "Performance mode — temporarily lowers shadow quality, map image detail and soft edges, freezes animations and flicker, "
                        + "and limits FPS. Your settings and maps are not changed.");
        performanceToggle.setSelected(app.prefs.get(AppPreferences.PERFORMANCE_MODE));
        PerformanceMode.setEnabled(performanceToggle.isSelected());
        performanceToggle.selectedProperty().addListener((obs, was, on) -> {
            PerformanceMode.setEnabled(on);
            app.prefs.set(AppPreferences.PERFORMANCE_MODE, on);
            app.status(on ? "Performance mode on." : "Performance mode off.");
        });
        return performanceToggle;
    }

    /**
     * Shows {@code fraction} (0..1) in the progress bar next to the activity text; a negative value shows an
     * indeterminate bar and NaN hides it.
     */
    void showProgress(double fraction) {
        boolean visible = !Double.isNaN(fraction);
        progressBar.setVisible(visible);
        progressBar.setManaged(visible);
        progressBar.setProgress(!visible ? 0 : fraction < 0 ? ProgressBar.INDETERMINATE_PROGRESS : Math.min(1.0, fraction));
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
