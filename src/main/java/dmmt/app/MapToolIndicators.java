package dmmt.app;

import dmmt.app.editor.EditorMath;
import dmmt.app.editor.EditorState;
import dmmt.app.editor.EditorTool;
import javafx.scene.canvas.Canvas;
import javafx.animation.PauseTransition;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignR;

/**
 * What the DM map shows about the input itself: the chip naming the active tool, the short-lived brush and light size
 * label next to the cursor, and size labels drawn on the overlay. Runs on the JavaFX application thread.
 */
final class MapToolIndicators {
    /** The parts of the editor the indicators show. */
    interface Host {
        /** The DM map canvas, which the size label stays inside. */
        Canvas mapCanvas();

        boolean laserPointerActive();

        boolean pingArmed();

        /** True while an online measurement mode is active. */
        boolean measuring();
    }

    private final EditorState state;
    private final Host host;
    Label brushSizeLabel;
    final PauseTransition brushSizeLabelTimeout = new PauseTransition(Duration.millis(900));
    double brushLabelCursorX;
    double brushLabelCursorY;
    HBox toolChip;
    FontIcon toolChipIcon;
    Label toolChipLabel;

    MapToolIndicators(EditorState state, Host host) {
        this.state = state;
        this.host = host;
    }

    Label createBrushSizeLabel() {
        brushSizeLabel = new Label();
        brushSizeLabel.setManaged(false);
        brushSizeLabel.setMouseTransparent(true);
        brushSizeLabel.setVisible(false);
        brushSizeLabel.setStyle("-fx-background-color: rgba(0,0,0,0.75); -fx-text-fill: white; "
                + "-fx-padding: 4 8; -fx-background-radius: 4;");
        brushSizeLabelTimeout.setOnFinished(event -> brushSizeLabel.setVisible(false));
        return brushSizeLabel;
    }

    void hideBrushSizeLabel() {
        brushSizeLabelTimeout.stop();
        if (brushSizeLabel != null) {
            brushSizeLabel.setVisible(false);
        }
    }

    void showSizeLabel(String text, double x, double y) {
        brushSizeLabel.setText(text);
        brushSizeLabel.setVisible(true);
        brushLabelCursorX = x;
        brushLabelCursorY = y;
        positionBrushSizeLabel();
        brushSizeLabelTimeout.playFromStart();
    }

    void positionBrushSizeLabel() {
        if (brushSizeLabel == null || !brushSizeLabel.isVisible()) {
            return;
        }
        double width = Math.min(brushSizeLabel.prefWidth(-1), host.mapCanvas().getWidth());
        double height = Math.min(brushSizeLabel.prefHeight(width), host.mapCanvas().getHeight());
        brushSizeLabel.resize(width, height);
        brushSizeLabel.relocate(EditorMath.clamp(brushLabelCursorX + 16, 0, host.mapCanvas().getWidth() - width),
                EditorMath.clamp(brushLabelCursorY + 20, 0, host.mapCanvas().getHeight() - height));
    }

    static void drawSizeLabel(GraphicsContext gc, String text, double cx, double cy) {
        Text measure = new Text(text);
        measure.setFont(Font.font("System", FontWeight.BOLD, 16));
        double tw = measure.getLayoutBounds().getWidth();
        double th = measure.getLayoutBounds().getHeight();
        gc.setFill(Color.web("#000000", 0.65));
        gc.fillRoundRect(cx - tw / 2 - 8, cy - th / 2 - 4, tw + 16, th + 8, 8, 8);
        gc.setFont(measure.getFont());
        gc.setFill(Color.WHITE);
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.fillText(text, cx, cy);
        gc.setTextAlign(TextAlignment.LEFT);
        gc.setTextBaseline(VPos.BASELINE);
    }

    static String formatTiles(double tiles) {
        double rounded = Math.round(tiles * 10.0) / 10.0;
        return rounded == Math.floor(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
    }

    HBox createToolChip() {
        toolChipIcon = new FontIcon(MaterialDesignC.CURSOR_DEFAULT);
        toolChipLabel = new Label();
        toolChipLabel.getStyleClass().add("tool-chip-label");
        Label hint = new Label("Esc or right-click to exit");
        hint.getStyleClass().add("tool-chip-hint");
        toolChip = new HBox(toolChipIcon, toolChipLabel, hint);
        toolChip.getStyleClass().add("tool-chip");
        toolChip.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        toolChip.setMouseTransparent(true);
        toolChip.setVisible(false);
        return toolChip;
    }

    void updateToolChip() {
        if (toolChip == null) {
            return;
        }
        if (host.laserPointerActive()) {
            toolChipIcon.setIconCode(MaterialDesignL.LASER_POINTER);
            toolChipLabel.setText("Laser pointer");
            toolChip.setVisible(true);
        } else if (host.pingArmed()) {
            toolChipIcon.setIconCode(MaterialDesignC.CROSSHAIRS_GPS);
            toolChipLabel.setText("Ping — click the map");
            toolChip.setVisible(true);
        } else if (host.measuring()) {
            toolChipIcon.setIconCode(MaterialDesignR.RULER);
            toolChipLabel.setText("Measure — drag on the map");
            toolChip.setVisible(true);
        } else if (state.getActiveTool() != EditorTool.SELECT) {
            toolChipIcon.setIconCode(state.getActiveTool().icon());
            toolChipLabel.setText(state.getActiveTool().label());
            toolChip.setVisible(true);
        } else {
            toolChip.setVisible(false);
        }
    }
}
