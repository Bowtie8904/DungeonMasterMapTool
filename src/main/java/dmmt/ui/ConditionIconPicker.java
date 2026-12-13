package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.model.TokenConditionIcons;
import javafx.geometry.Insets;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.TilePane;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;

/**
 * The tiles of the icons a custom token condition can use ({@link TokenConditionIcons#customIconIds()}), one selectable at a
 * time. The custom condition dialog and the Effects window's preset editor share it; the editor adds a "No icon" tile first.
 */
final class ConditionIconPicker extends TilePane {
    private final ToggleGroup group = new ToggleGroup();
    private final ToggleButton none;

    /** A picker; with {@code allowNone} its first tile means no icon. */
    ConditionIconPicker(boolean allowNone) {
        super(6, 6);
        setPrefColumns(7);
        setPadding(new Insets(2));
        if (allowNone) {
            none = tile(null);
            none.setGraphic(Icons.icon(MaterialDesignC.CANCEL, 20, "muted-icon"));
            Icons.tooltip(none, "No icon on the token");
        } else {
            none = null;
        }
        for (String iconId : TokenConditionIcons.customIconIds()) {
            ToggleButton choice = tile(iconId);
            ImageView imageView = new ImageView(new Image(ConditionIconPicker.class
                    .getResource("/condition-icons/" + iconId + "_round.png").toExternalForm(), 28, 28, true, true));
            imageView.setFitWidth(28);
            imageView.setFitHeight(28);
            imageView.setPreserveRatio(true);
            choice.setGraphic(imageView);
        }
        select(allowNone ? null : TokenConditionIcons.DEFAULT_CUSTOM_ICON_ID);
        // Clicking the selected tile keeps it selected.
        group.selectedToggleProperty().addListener((o, previous, now) -> {
            if (now == null && previous != null) previous.setSelected(true);
        });
    }

    private ToggleButton tile(String iconId) {
        ToggleButton choice = new ToggleButton();
        choice.getStyleClass().add("condition-icon-choice");
        choice.setUserData(iconId);
        choice.setAccessibleText(iconId == null ? "No icon" : iconId);
        choice.setToggleGroup(group);
        choice.setPrefSize(36, 36);
        getChildren().add(choice);
        return choice;
    }

    /** The selected icon id, or null for no icon. */
    String selected() {
        return group.getSelectedToggle() == null ? null : (String) group.getSelectedToggle().getUserData();
    }

    /** Selects {@code iconId}; null or an unknown icon selects "No icon" (or the default icon without that tile). */
    void select(String iconId) {
        for (var node : getChildren())
            if (node instanceof ToggleButton choice && iconId != null && iconId.equals(choice.getUserData())) {
                choice.setSelected(true);
                return;
            }
        if (none != null) {
            none.setSelected(true);
            return;
        }
        for (var node : getChildren())
            if (node instanceof ToggleButton choice && TokenConditionIcons.DEFAULT_CUSTOM_ICON_ID.equals(choice.getUserData()))
                choice.setSelected(true);
    }

    /** Runs {@code action} when the selection changes. */
    void onChange(Runnable action) {
        group.selectedToggleProperty().addListener((o, a, b) -> action.run());
    }
}
