package dmmt.app;

import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.ToggleButton;

/**
 * The controls that show the state of the player output: the player window, freeze, scale test and grid toggles, the
 * grid opacity, the player screen choice, the screen diagonal and tile size that calibrate the player scale, and the
 * player zoom from the Player view section, and the player output label in the status bar.
 * {@link PlayerViewSections} and {@link ApplicationStatusBar} create them; {@link PlayerWindowController} keeps them in
 * line with the player output. Each field is null until its part of the window is built.
 */
final class PlayerViewControls {
    ToggleButton windowToggle;
    ToggleButton freezeToggle;
    ToggleButton scaleTestToggle;
    ToggleButton gridToggle;
    Slider gridOpacitySlider;
    ComboBox<String> screenSelector;
    /** The player screen's diagonal in inches. */
    Spinner<Double> screenInchesSpinner;
    /** The size of one map tile on the player screen in inches. */
    Spinner<Double> tileInchesSpinner;
    /** The open map's player zoom step; 0 is the calibrated tile size. */
    Slider playerZoomSlider;
    Label outputLabel;
}
