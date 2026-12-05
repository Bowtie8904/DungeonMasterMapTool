package dmmt.app;

import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;

/**
 * The controls of the Effects section that show and change the style of the selected effect. The section builder
 * creates them; {@link OverlayEditing} and {@link ControlsPanel} keep them in line with the selection. Each field is
 * null until the controls panel is built.
 */
final class OverlayControls {
    ColorPicker colorPicker;
    Slider alphaSlider;
    ToggleButton playerToggle;
    ComboBox<String> textureBox;
    ToggleButton borderToggle;
    ToggleButton lightToggle;
    ToggleButton aboveToggle;
    Button deleteButton;
}
