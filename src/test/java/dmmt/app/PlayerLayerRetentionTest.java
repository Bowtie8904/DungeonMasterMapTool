package dmmt.app;

import dmmt.lighting.LightingEngine;
import dmmt.model.DmProject;
import dmmt.render.CanvasMapRenderer;
import dmmt.ui.HandoutWindow;
import dmmt.ui.PlayerViewTransition;
import javafx.application.Platform;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.WritableImage;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PlayerLayerRetentionTest {
    @BeforeAll
    static void startFx() throws Exception {
        FxTestSupport.startJavaFx();
    }

    @Test
    void playerPointersExpireAndHandoutsAndFrozenRendererRestoreLayers() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            DungeonMasterMapToolApplication app = new DungeonMasterMapToolApplication();
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("DAY");
            project.getFog().setEnabled(false);
            project.getViews().getPlayerCamera().setX(64);
            project.getViews().getPlayerCamera().setY(48);
            project.getOverlays().add(DmProject.OverlayShape.builder().id("flat").type("circle")
                    .x(64).y(48).radius(20).build());
            project.getTokenDefinitions().put("hero", DmProject.TokenDefinition.builder().id("hero").name("Hero").build());
            project.getTokens().add(DmProject.TokenInstance.builder().id("instance").definitionId("hero")
                    .x(64).y(48).playerVisible(true).build());
            app.state.setProject(project);
            ((LightingEngine) app.lightingEngine).update(project);
            Stage stage = new Stage();
            StackPane root = new StackPane();
            PlayerWindowController window = app.playerWindow;
            window.playerBaseCanvas = addLayer(root);
            window.playerFloorEffectsCanvas = addLayer(root);
            window.playerTokenCanvas = addLayer(root);
            window.playerBrightCoreCanvas = addLayer(root);
            window.playerAmbientCanvas = addLayer(root);
            window.playerCanvas = addLayer(root);
            window.playerLightningCanvas = addLayer(root);
            window.playerWeatherCanvas = addLayer(root);
            window.playerForegroundCanvas = addLayer(root);
            window.playerFogMaskCanvas = addLayer(root);
            window.playerFogCanvas = addLayer(root);
            PlayerViewTransition transition = new PlayerViewTransition(root);
            app.playerWindow.playerTransition = transition;
            app.playerWindow.playerStage = stage;
            HandoutWindow handout = new HandoutWindow(stage, List.of(),
                    () -> true, () -> {}, () -> {});
            try {
                @SuppressWarnings("unchecked")
                List<Image> images = (List<Image>) get(handout, "images");
                images.add(new WritableImage(20, 20));
                invoke(handout, "afterImagesChanged", new Class<?>[]{});
                Canvas effects = (Canvas) app.playerWindow.playerCanvas;
                Canvas pointers = (Canvas) app.playerWindow.playerFogCanvas;
                render(app);
                assertTrue(effects.isVisible());
                assertTrue(((Canvas)app.playerWindow.playerTokenCanvas).isVisible());
                assertFalse(pointers.isVisible());
                project.getActivePings().add(DmProject.PingEvent.builder().x(64).y(48)
                        .createdAtMillis(System.currentTimeMillis()).durationMillis(10000).build());
                render(app);
                assertTrue(pointers.isVisible());
                project.getActivePings().getFirst().setCreatedAtMillis(0);
                render(app);
                assertTrue(project.getActivePings().isEmpty());
                assertFalse(pointers.isVisible());
                SnapshotParameters parameters = new SnapshotParameters();
                parameters.setFill(Color.TRANSPARENT);
                assertEquals(0, pointers.snapshot(parameters, null).getPixelReader().getArgb(64, 48));

                app.playerWindow.addLaserPoint(64.0, 48.0);
                render(app);
                assertTrue(pointers.isVisible());
                DmProject frozen = new dmmt.service.ProjectService().copy(project);
                frozen.getTokens().getFirst().setPlayerVisible(false);
                app.playerWindow.frozenPlayerProject = frozen;
                ((LightingEngine) app.playerWindow.playerLightingEngine).update(frozen);
                render(app);
                assertFalse(pointers.isVisible(), "Frozen output does not show the live laser");
                assertFalse(((Canvas) app.playerWindow.playerTokenCanvas).isVisible(), "Frozen token visibility is independent");
                assertTrue(effects.isVisible(), "Switching renderer repopulates effects");
                app.playerWindow.frozenPlayerProject = null;
                render(app);
                assertTrue(pointers.isVisible());
                assertTrue(((Canvas) app.playerWindow.playerTokenCanvas).isVisible(), "Unfreezing restores live token artwork");
                @SuppressWarnings("unchecked")
                List<CanvasMapRenderer.LaserPoint> trail = (List<CanvasMapRenderer.LaserPoint>) app.playerWindow.laserTrail;
                trail.set(0, new CanvasMapRenderer.LaserPoint(64, 48, 0));
                app.playerWindow.pruneLaserTrail();
                render(app);
                assertFalse(pointers.isVisible());
                app.playerWindow.showScaleTestSquare = true;
                render(app);
                assertTrue(pointers.isVisible());
                app.playerWindow.showScaleTestSquare = false;

                app.handoutWindow = handout;
                ((ToggleButton) get(handout, "showToggle")).fire();
                render(app);
                assertFalse(((Canvas) app.playerWindow.playerBaseCanvas).isVisible());
                assertFalse(((Canvas) app.playerWindow.playerTokenCanvas).isVisible());
                assertFalse(pointers.isVisible());
                assertTrue(effects.isVisible(), "The handout uses the effects canvas");
                ((ToggleButton) get(handout, "showToggle")).fire();
                render(app);
                assertTrue(((Canvas) app.playerWindow.playerBaseCanvas).isVisible());
                assertTrue(((Canvas) app.playerWindow.playerTokenCanvas).isVisible());
                assertTrue(effects.isVisible());
                assertFalse(pointers.isVisible());
                assertFalse(((Canvas) app.playerWindow.playerWeatherCanvas).isVisible());
                return null;
            } finally {
                handout.close();
                transition.cancel();
                stage.close();
            }
        });
        Platform.runLater(task);
        task.get(20, TimeUnit.SECONDS);
    }

    private static void render(DungeonMasterMapToolApplication app) throws Exception {
        app.playerWindow.renderPlayer();
    }

    private static Canvas addLayer(StackPane root) {
        Canvas canvas = new Canvas(128, 96);
        root.getChildren().add(canvas);
        return canvas;
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... values) throws Exception {
        var method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, values);
    }

    private static Object get(Object target, String name) throws Exception {
        return field(target, name).get(target);
    }

    private static Field field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
