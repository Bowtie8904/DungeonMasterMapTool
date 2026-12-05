package dmmt.app;

import dmmt.fx.Icons;
import dmmt.render.FrameProfiler;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.stage.Screen;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;

/**
 * The rendering diagnostics popup of the status bar: frame rate, frame times, heap use and the slowest render parts,
 * refreshed about once a second. Runs on the JavaFX application thread.
 */
final class RenderDiagnostics {
    private Label metricsLabel;
    private Tooltip metricsTooltip;
    private Popup diagnosticsPopup;
    private ToggleButton diagnosticsToggle;
    private final Map<String, Long> metricsSectionNanos = new HashMap<>();
    private long metricsWindowStart;
    private int metricsFrames;
    private long metricsNanosSum;
    private long metricsNanosMax;

    /** The status bar toggle that shows the popup above itself, kept on screen. */
    ToggleButton createToggle() {
        metricsLabel = new Label("Waiting for the first frames...");
        metricsLabel.setWrapText(true);
        metricsLabel.setMaxWidth(460);
        metricsLabel.getStyleClass().add("diagnostics-metrics");
        metricsTooltip = Icons.tooltip("Waiting for the first frames...");
        Tooltip.install(metricsLabel, metricsTooltip);
        Label diagnosticsTitle = new Label("Rendering diagnostics");
        diagnosticsTitle.getStyleClass().add("diagnostics-title");
        VBox diagnosticsContent = new VBox(6, diagnosticsTitle, metricsLabel);
        diagnosticsContent.getStyleClass().add("diagnostics-popup");
        diagnosticsContent.getStylesheets().add(Icons.STYLESHEET);
        diagnosticsPopup = new Popup();
        diagnosticsPopup.getContent().add(diagnosticsContent);
        diagnosticsPopup.setAutoHide(false);
        diagnosticsPopup.setHideOnEscape(false);
        diagnosticsToggle = Icons.toggle(MaterialDesignC.CHART_BOX_OUTLINE,
                "Show rendering diagnostics (FPS, frame timing and memory)");
        diagnosticsToggle.setOnAction(event -> {
            if (diagnosticsToggle.isSelected()) {
                Bounds anchor = diagnosticsToggle.localToScreen(diagnosticsToggle.getBoundsInLocal());
                if (anchor == null) {
                    diagnosticsToggle.setSelected(false);
                    return;
                }
                diagnosticsPopup.show(diagnosticsToggle, anchor.getMinX(), anchor.getMinY());
                Platform.runLater(() -> {
                    if (!diagnosticsPopup.isShowing()) {
                        return;
                    }
                    Rectangle2D screen = Screen.getScreensForRectangle(
                                    anchor.getMinX(), anchor.getMinY(), 1, 1).stream()
                            .findFirst().orElse(Screen.getPrimary()).getVisualBounds();
                    double x = Math.max(screen.getMinX(),
                            Math.min(anchor.getMinX(), screen.getMaxX() - diagnosticsPopup.getWidth()));
                    double y = Math.max(screen.getMinY(), anchor.getMinY() - diagnosticsPopup.getHeight() - 8);
                    diagnosticsPopup.setX(x);
                    diagnosticsPopup.setY(y);
                });
            } else {
                diagnosticsPopup.hide();
            }
        });
        diagnosticsPopup.setOnHidden(event -> diagnosticsToggle.setSelected(false));
        return diagnosticsToggle;
    }

    void hide() {
        if (diagnosticsPopup != null) {
            diagnosticsPopup.hide();
        }
    }

    /** Collects per-frame render times and refreshes the status bar readout about once a second. */
    void recordFrame(long frameNanos, long nowNanos, int targetFramesPerSecond) {
        if (metricsWindowStart == 0) {
            metricsWindowStart = nowNanos;
        }
        metricsFrames++;
        metricsNanosSum += frameNanos;
        metricsNanosMax = Math.max(metricsNanosMax, frameNanos);
        FrameProfiler.drain().forEach((name, nanos) -> metricsSectionNanos.merge(name, nanos, Long::sum));
        long elapsed = nowNanos - metricsWindowStart;
        if (elapsed < 1_000_000_000L) {
            return;
        }
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long allocatedMb = rt.totalMemory() / (1024 * 1024);
        double frames = metricsFrames;
        List<Map.Entry<String, Long>> sections = metricsSectionNanos.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()).toList();
        StringBuilder top = new StringBuilder();
        StringBuilder detail = new StringBuilder("Exclusive application-thread elapsed time per frame (ms; not GPU time):");
        for (int i = 0; i < sections.size(); i++) {
            Map.Entry<String, Long> entry = sections.get(i);
            String ms = String.format(Locale.ROOT, "%.1f", entry.getValue() / 1e6 / frames);
            detail.append("\n").append(entry.getKey()).append(": ").append(ms);
            if (i < 2) {
                top.append(top.length() == 0 ? "" : ", ").append(entry.getKey()).append(' ').append(ms);
            }
        }
        detail.append("\n\n'base redraw' only appears when the map image layer had to be redrawn.");
        metricsLabel.setText(String.format(Locale.ROOT, "%.0f/%d fps | %.1f ms average (max %.1f) | %d/%d MB | %s",
                metricsFrames * 1e9 / elapsed, targetFramesPerSecond,
                        metricsNanosSum / 1e6 / metricsFrames, metricsNanosMax / 1e6, usedMb, allocatedMb, top));
        metricsTooltip.setText("Frames per second (actual/limit) | average and worst frame time | heap in use/allocated | slowest parts\n"
                + "Render-part timings are exclusive application-thread elapsed time, not GPU timings.\n\n" + detail);
        metricsSectionNanos.clear();
        metricsWindowStart = nowNanos;
        metricsFrames = 0;
        metricsNanosSum = 0;
        metricsNanosMax = 0;
    }
}
