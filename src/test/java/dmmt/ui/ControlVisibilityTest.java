package dmmt.ui;

import dmmt.fx.Icons;
import dmmt.testkit.Fx;
import dmmt.service.AppSettings;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ControlVisibilityTest {
    @TempDir
    Path dir;

    @BeforeAll
    static void startJavaFx() throws Exception {
        Fx.start();
    }

    @Test
    void hidesReadoutsEmptyRowsAndRedundantSeparatorsAndRestoresThem() throws Exception {
        Fx.run(() -> {
            ControlVisibility visibility = new ControlVisibility();
            Button torch = new Button();
            Button remove = new Button();
            Button flicker = new Button();
            Region firstSeparator = Icons.separator();
            Region secondSeparator = Icons.separator();
            HBox row = new HBox(torch, firstSeparator, remove, secondSeparator, flicker);
            visibility.registerRow("lighting", row, "torch", null, "remove", null, "flicker");
            Slider slider = new Slider(0, 1, 0.4);
            Label readout = new Label("40%");
            HBox opacity = new HBox(slider, readout);
            visibility.registerRow("effects", opacity, "opacity", "opacity");
            VBox nested = new VBox(row, opacity);
            visibility.registerContainer(nested);

            visibility.apply(Set.of("lighting.remove", "effects.opacity"));
            assertFalse(remove.isManaged());
            assertTrue(firstSeparator.isManaged());
            assertFalse(secondSeparator.isManaged());
            assertFalse(slider.isVisible());
            assertFalse(readout.isManaged());
            assertFalse(opacity.isManaged());
            assertEquals(0.4, slider.getValue());
            visibility.apply(Set.of("lighting.torch", "lighting.remove", "lighting.flicker", "effects.opacity"));
            assertFalse(row.isManaged());
            assertFalse(nested.isManaged());
            visibility.apply(Set.of());
            assertTrue(row.isManaged());
            assertTrue(nested.isManaged());
            assertTrue(firstSeparator.isManaged());
            assertTrue(secondSeparator.isManaged());
            assertTrue(readout.isManaged());
        });
    }

    @Test
    void settingsExposeEveryControlAndCheckboxChangesApplyImmediately() throws Exception {
        Fx.run(() -> {
            AppSettings settings = new AppSettings(dir.resolve("window.ini"));
            int[] calls = {0};
            SettingsWindow.show(null, settings, () -> calls[0]++);
            try {
                Field open = SettingsWindow.class.getDeclaredField("open");
                open.setAccessible(true);
                Stage stage = (Stage) open.get(null);
                List<CheckBox> boxes = descendants(stage.getScene().getRoot()).stream()
                        .filter(CheckBox.class::isInstance).map(CheckBox.class::cast).toList();
                // Expand the Lighting controls group to access its checkboxes.
                Label lighting = descendants(stage.getScene().getRoot()).stream()
                        .filter(Label.class::isInstance).map(Label.class::cast)
                        .filter(l -> l.getText().startsWith("Lighting controls")).findFirst().orElseThrow();
                lighting.getParent().getOnMouseClicked().handle(null);
                CheckBox candle = descendants(stage.getScene().getRoot()).stream()
                        .filter(CheckBox.class::isInstance).map(CheckBox.class::cast)
                        .filter(b -> b.getText().equals("Show Default candle light")).findFirst().orElseThrow();
                assertTrue(candle.isSelected());
                candle.fire();
                assertEquals(Set.of("lighting.candle"), settings.hiddenControls());
                assertEquals(1, calls[0]);
                candle.fire();
                assertTrue(settings.hiddenControls().isEmpty());
                assertEquals(AppSettings.SIDEBAR_SECTIONS.size() + AppSettings.SIDEBAR_CONTROLS.size(), boxes.size());
                stage.close();
            } finally {
                Field open = SettingsWindow.class.getDeclaredField("open");
                open.setAccessible(true);
                Stage stage = (Stage) open.get(null);
                if (stage != null) {
                    stage.close();
                }
            }
        });
    }

    private static List<Node> descendants(Node node) {
        java.util.ArrayList<Node> result = new java.util.ArrayList<>();
        result.add(node);
        if (node instanceof Parent parent) {
            parent.getChildrenUnmodifiable().forEach(child -> result.addAll(descendants(child)));
        }
        return result;
    }

}
