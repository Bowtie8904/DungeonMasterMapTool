package dmmt.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.Objects;

/**
 * The "On this map" page of the party panel: one row per adversary on the current map with its HP, which selects and
 * centres the adversary's token.
 */
final class MapAdversaryPage {
    private final OnlinePlayPanel.Actions actions;
    private final VBox rows = new VBox(2);
    private final ScrollPane scroll = new ScrollPane(rows);
    private final Label empty = new Label("No adversaries on this map.");
    final VBox page = new VBox(4);

    MapAdversaryPage(OnlinePlayPanel.Actions actions) {
        this.actions = actions;
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(0);
        scroll.prefViewportHeightProperty().bind(rows.heightProperty());
        scroll.getStyleClass().add("party-map-adversary-scroll");
        rows.getStyleClass().add("party-map-adversaries");
        VBox.setVgrow(scroll, Priority.ALWAYS);
        empty.getStyleClass().addAll("online-hint", "party-empty");
        empty.managedProperty().bind(empty.visibleProperty());
        page.getChildren().addAll(empty, scroll);
        page.setMinHeight(0);
    }

    /** Replaces the rows with one locate button per adversary. */
    void setAdversaries(List<OnlinePlayPanel.MapAdversary> adversaries) {
        rows.getChildren().clear();
        for (OnlinePlayPanel.MapAdversary adversary : adversaries) {
            Label name = new Label(Objects.requireNonNullElse(adversary.name(), "Adversary"));
            name.getStyleClass().add("party-map-adversary-name");
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);
            Label hp = new Label(adversary.dead() ? "DEFEATED"
                    : adversary.markedHp() + "/" + adversary.maxHp() + " HP");
            hp.getStyleClass().add("party-map-adversary-hp");
            if (adversary.dead()) hp.getStyleClass().add("defeated");
            HBox row = new HBox(6, name, hp);
            var marker = dmmt.model.AdversaryMarkerColors.of(adversary.markerColor());
            if (marker != null) {
                // The token's DM-only marker color, as on the map.
                var swatch = new javafx.scene.shape.Circle(5, javafx.scene.paint.Color.web(marker.hex()));
                swatch.setStroke(javafx.scene.paint.Color.web("#0b0d10"));
                swatch.setStrokeWidth(1.5);
                row.getChildren().addFirst(swatch);
            }
            row.setAlignment(Pos.CENTER_LEFT);
            Button locate = new Button();
            locate.setGraphic(row);
            locate.setMaxWidth(Double.MAX_VALUE);
            locate.getStyleClass().add("party-map-adversary-row");
            locate.setAccessibleText("Locate " + name.getText()
                    + (marker == null ? "" : " (" + marker.name() + ")"));
            locate.setTooltip(new Tooltip("Select and center " + name.getText() + " on the map"));
            locate.setOnAction(e -> actions.locateToken(adversary.tokenId()));
            rows.getChildren().add(locate);
        }
    }

    /** Shows the rows when there are adversaries, else the empty hint. */
    void showRows(boolean any) {
        empty.setVisible(!any);
        scroll.setVisible(any);
        scroll.setManaged(any);
    }

    Button button(int index) {
        return (Button) rows.getChildren().get(index);
    }
}
