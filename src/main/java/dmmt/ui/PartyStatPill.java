package dmmt.ui;

import dmmt.fx.Icons;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;

/** Value bar with a centred {@code value/max} label, drawn like the HP and Stress bars on map tokens. */
final class PartyStatPill extends StackPane {
    private static final double PILL_WIDTH = 58;

    final Region fill = new Region();
    final Label text = new Label();
    final Tooltip tooltip = Icons.tooltip("");
    final String name;

    PartyStatPill(String colorClass, String name) {
        this.name = name;
        getStyleClass().addAll("party-pill", colorClass);
        fill.getStyleClass().add("party-pill-fill");
        text.getStyleClass().add("party-pill-text");
        setMinSize(PILL_WIDTH, 14);
        setPrefSize(PILL_WIDTH, 14);
        setMaxSize(PILL_WIDTH, 14);
        StackPane.setAlignment(fill, Pos.CENTER_LEFT);
        getChildren().addAll(fill, text);
        Tooltip.install(this, tooltip);
    }

    void set(int value, int max) {
        double width = max <= 0 ? 0 : PILL_WIDTH * Math.min(1, Math.max(0, (double) value / max));
        fill.setMinWidth(width);
        fill.setPrefWidth(width);
        fill.setMaxWidth(width);
        text.setText(value + "/" + max);
        tooltip.setText(name + ": " + value + " of " + max);
    }
}
