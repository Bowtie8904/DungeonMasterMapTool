package dmmt.ui;

import dmmt.model.TokenConditionIcons;
import dmmt.online.OnlineTokenConditions;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

import java.util.Optional;

public final class OnlineConditionDialog {
    public record Selection(String name, String iconId) { }

    private OnlineConditionDialog() {
    }

    public static Optional<Selection> show(Window owner) {
        Dialog<Selection> dialog = new Dialog<>();
        Dialogs.style(dialog, owner, "Custom condition", "Choose a name and icon",
                MaterialDesignP.PLUS, false);

        TextField name = new TextField();
        name.setPromptText("Condition name");
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);

        ConditionIconPicker choices = new ConditionIconPicker(false);

        VBox content = new VBox(8, name, choices, error);
        content.setPrefWidth(330);
        dialog.getDialogPane().setContent(content);

        ButtonType add = new ButtonType("Add", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, add);
        Button addButton = (Button) dialog.getDialogPane().lookupButton(add);
        addButton.addEventFilter(ActionEvent.ACTION, event -> {
            String problem = OnlineTokenConditions.validationProblem("custom", name.getText());
            if (problem != null) {
                error.setText(problem);
                event.consume();
            }
        });
        name.textProperty().addListener((observable, oldValue, newValue) -> error.setText(""));
        dialog.setResultConverter(buttonType -> {
            if (buttonType != add) return null;
            String selectedIconId = choices.selected();
            return new Selection(name.getText().trim(),
                    selectedIconId == null ? TokenConditionIcons.DEFAULT_CUSTOM_ICON_ID : selectedIconId);
        });
        Platform.runLater(name::requestFocus);
        return dialog.showAndWait();
    }
}
