package dmmt.ui;

import dmmt.fx.Icons;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;

/** Small icon with a number, used for armor and hope in the party list. */
final class PartyCounter extends HBox {
    final Label value = new Label();
    final Tooltip tooltip = Icons.tooltip("");
    final String name;

    PartyCounter(org.kordamp.ikonli.Ikon ikon, String name, String styleClass) {
        super(2);
        this.name = name;
        getStyleClass().addAll("party-counter", styleClass);
        setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(Icons.icon(ikon, 12, "party-counter-icon"), value);
        Tooltip.install(this, tooltip);
    }

    void set(int number) {
        value.setText(String.valueOf(number));
        tooltip.setText(name + ": " + number);
    }
}
