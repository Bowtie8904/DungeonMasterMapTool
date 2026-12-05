package dmmt.app;

import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Spinner;
import javafx.scene.control.ToggleButton;

/**
 * The controls of the Text section that show and change the selected text box. The section builder creates them;
 * {@link TextEditing} and {@link ControlsPanel} keep them in line with the selection. Each field is null until the
 * controls panel is built.
 */
final class TextControls {
    Spinner<Integer> sizeSpinner;
    ColorPicker colorPicker;
    ColorPicker backgroundPicker;
    ColorPicker borderPicker;
    ToggleButton layerToggle;
    ToggleButton playerToggle;
    ToggleButton autoSizeToggle;
    Button deleteButton;
}
