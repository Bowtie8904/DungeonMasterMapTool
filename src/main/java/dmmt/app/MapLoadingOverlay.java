package dmmt.app;

import java.util.function.Supplier;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * The spinner with a message that covers the map while a map or level loads. It is added to the map area the first
 * time it is shown.
 * <p>Used on the JavaFX application thread only.
 */
final class MapLoadingOverlay {
    private final Supplier<StackPane> mapCenter;
    /** The overlay; null until first shown. Package-private for tests. */
    StackPane overlay;
    private Label message;

    MapLoadingOverlay(Supplier<StackPane> mapCenter) {
        this.mapCenter = mapCenter;
    }

    /** Shows the overlay with {@code text} on top of the map, or hides it. */
    void show(boolean loading, String text) {
        if (overlay == null) {
            ProgressIndicator spinner = new ProgressIndicator();
            spinner.setPrefSize(56, 56);
            message = new Label();
            message.setStyle("-fx-text-fill: white; -fx-font-size: 14px;");
            VBox box = new VBox(12, spinner, message);
            box.setAlignment(Pos.CENTER);
            overlay = new StackPane(box);
            overlay.setStyle("-fx-background-color: rgba(0, 0, 0, 0.55);");
            overlay.setVisible(false);
            mapCenter.get().getChildren().add(overlay);
        }
        if (loading) {
            message.setText(text);
        }
        overlay.setVisible(loading);
        overlay.toFront();
    }
}
