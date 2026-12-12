package dmmt.app;

import dmmt.model.DmProject;
import dmmt.service.AppSettings;
import dmmt.testkit.Fx;
import dmmt.ui.ControlSection;
import dmmt.ui.ControlVisibility;
import javafx.scene.Node;
import javafx.scene.control.Slider;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlsPanelVisibilityTest {
    @TempDir
    Path dir;

    @BeforeAll
    static void startJavaFx() throws Exception {
        Fx.start();
    }

    @Test
    void actualPanelRegistersEveryControlAndAppliesChoicesWithoutChangingValues() throws Exception {
        Fx.run(() -> {
            String oldProperty = System.getProperty(AppSettings.SYSTEM_PROPERTY);
            System.setProperty(AppSettings.SYSTEM_PROPERTY, dir.resolve("panel.ini").toString());
            try {
                new AppSettings(dir.resolve("panel.ini")).setHiddenControls(Set.of("lighting.candle", "player.diagonal"));
                DungeonMasterMapToolApplication app = new DungeonMasterMapToolApplication();
                DmProject project = DmProject.builder().build();
                app.state.setProject(project);
                app.controls.createControlsPanel(new Stage());
                ControlVisibility visibility = app.dmControlVisibility;
                Set<String> expected = AppSettings.SIDEBAR_CONTROLS.stream()
                        .filter(control -> !Set.of("tokens", "encounter", "session", "online").contains(control.sectionId()))
                        .map(AppSettings.SidebarControl::id).collect(Collectors.toCollection(HashSet::new));
                expected.addAll(Set.of("online.measure.distance", "online.measure.radius", "online.measure.cone",
                        "online.measure.rect", "online.measure.hint", "online.measure.color"));
                assertEquals(expected, visibility.registeredIds());
                AppSettings settings = app.preferences;
                Node diagonal = app.playerControls.screenInchesSpinner;
                Node tile = app.playerControls.tileInchesSpinner;
                Slider zoom = app.playerControls.playerZoomSlider;
                assertFalse(diagonal.isManaged());
                assertTrue(tile.isManaged());
                double before = zoom.getValue();
                Object activeTool = app.state.getActiveTool();
                String projectBefore = project.toString();
                settings.setHiddenControls(Set.of("player.diagonal", "player.zoom", "lighting.candle",
                        "fog.brushSize", "effects.brushSize"));
                app.controls.applySectionVisibility();
                assertFalse(diagonal.isManaged());
                assertFalse(diagonal.getParent().isManaged());
                assertTrue(tile.isManaged());
                assertTrue(tile.getParent().isManaged());
                assertFalse(zoom.getParent().isManaged());
                assertEquals(before, zoom.getValue());
                assertSame(activeTool, app.state.getActiveTool());
                assertEquals(projectBefore, project.toString());
                for (String id : expected) {
                    settings.setHiddenControls(Set.of(id));
                    app.controls.applySectionVisibility();
                    visibility.registeredNodes().forEach((controlId, nodes) -> {
                        for (Node node : nodes) {
                            assertEquals(!id.equals(controlId), node.isManaged(), controlId);
                            assertEquals(node.isManaged(), node.isVisible());
                        }
                    });
                }
                settings.setHiddenControls(expected);
                app.controls.applySectionVisibility();
                for (ControlSection section : app.controls.dmSections.values()) {
                    if ("chat".equals(section.id()) || "files".equals(section.id())) continue;
                    VBox body = (VBox) section.getChildren().get(1);
                    assertTrue(body.getChildren().stream().noneMatch(Node::isManaged));
                }
                settings.setHiddenControls(Set.of());
                app.controls.applySectionVisibility();
                assertTrue(diagonal.isManaged());
                assertTrue(zoom.getParent().isManaged());
                ControlSection lighting = app.controls.dmSections.get("lighting");
                lighting.railButton().setSelected(true);
                settings.setHiddenControls(Set.of("lighting.candle"));
                settings.setHiddenSections(Set.of("lighting"));
                app.controls.applySectionVisibility();
                assertFalse(lighting.railButton().isManaged());
                assertFalse(lighting.railButton().isVisible());
                assertFalse(lighting.railButton().isSelected());
                settings.setHiddenSections(Set.of());
                app.controls.applySectionVisibility();
                assertTrue(lighting.railButton().isManaged());
                assertFalse(lighting.railButton().isSelected());
                assertEquals(Set.of("lighting.candle"), settings.hiddenControls());
            } finally {
                if (oldProperty == null) {
                    System.clearProperty(AppSettings.SYSTEM_PROPERTY);
                } else {
                    System.setProperty(AppSettings.SYSTEM_PROPERTY, oldProperty);
                }
            }
        });
    }
}
