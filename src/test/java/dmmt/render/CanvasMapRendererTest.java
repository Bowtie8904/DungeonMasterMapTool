package dmmt.render;

import dmmt.model.Tuning;
import dmmt.testkit.Fx;
import dmmt.model.DmProject;
import dmmt.lighting.LightingEngine;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.effect.BlendMode;
import javafx.scene.image.WritableImage;
import javafx.scene.SnapshotParameters;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class CanvasMapRendererTest {
    @BeforeAll
    static void startFx() throws Exception {
        Fx.start();
    }

    @AfterEach
    @BeforeEach
    void resetTuning() {
        Tuning.reset();
        OverlayTextures.applySettings(key -> null);
        PerformanceMode.setEnabled(false);
        CanvasMapRenderer.setAnimationFps(30);
        CanvasMapRenderer.setEffectAnimationsEnabled(true);
        CanvasMapRenderer.setTextQuarterTurns(0);
    }

    @Test
    void builtInLightingDefaultsApplyToNewProjects() {
        DmProject project = DmProject.builder().build();

        assertEquals(0.02, project.getLighting().getLightTint(), 1e-9);
        assertEquals(0.15, project.getLighting().getBrightCore(), 1e-9);
        assertEquals(0.02, CanvasMapRenderer.defaultLightTint(), 1e-9);
        assertEquals(0.15, CanvasMapRenderer.defaultBrightCore(), 1e-9);
        assertEquals(0.02, CanvasMapRenderer.DEFAULT_LIGHT_TINT, 1e-9);
        assertEquals(0.15, CanvasMapRenderer.DEFAULT_BRIGHT_CORE, 1e-9);
    }

    @Test
    void configuredLightingDefaultsApplyToNewProjectsAndRespectSliderMaximums() {
        Tuning.apply(key -> switch (key) {
            case "lighting.tint.default" -> "0.24";
            case "lighting.tint.max" -> "0.2";
            case "lighting.brightCore.default" -> "0.4";
            case "lighting.brightCore.max" -> "0.35";
            default -> null;
        });

        DmProject project = DmProject.builder().build();

        assertEquals(0.2, project.getLighting().getLightTint(), 1e-9);
        assertEquals(0.35, project.getLighting().getBrightCore(), 1e-9);
        assertEquals(0.2, CanvasMapRenderer.defaultLightTint(), 1e-9);
        assertEquals(0.35, CanvasMapRenderer.defaultBrightCore(), 1e-9);
    }

    @Test
    void movingActorIncrementalFogMatchesFreshRenderer() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            double oldSoftness = CanvasMapRenderer.getFogSoftness();
            boolean oldFade = CanvasMapRenderer.isFogFadeEnabled();
            try {
                CanvasMapRenderer.setFogFadeEnabled(false);
                CanvasMapRenderer.setFogSoftness(0.3);
                Tuning.apply(key -> key.equals("fog.actorSightTiles") ? "5" : null);
                var project = DmProject.builder().build();
                project.getMap().getGrid().setPixelsPerCell(100);
                project.getImageLayers().add(DmProject.ImageLayer.builder().id("map").width(2000).height(2000).build());
                project.getFog().setEnabled(true);
                var actor = DmProject.TokenInstance.builder().id("a").actorId("a").playerVisible(true)
                        .x(700).y(700).build();
                project.getTokens().add(actor);
                var engine = new LightingEngine();
                engine.update(project);
                var renderer = new CanvasMapRenderer(engine);
                var camera = DmProject.CameraState.builder().x(1200).y(700).zoom(1).build();
                Canvas canvas = new Canvas(320, 240);
                renderer.renderFogMaskLayer(canvas.getGraphicsContext2D(), project, 320, 240, camera, true);
                actor.setX(715);
                engine.update(project);
                renderer.renderFogMaskLayer(canvas.getGraphicsContext2D(), project, 320, 240, camera, true);
                var actual = transparentSnapshot(canvas).getPixelReader();
                var fresh = new CanvasMapRenderer(engine);
                Canvas expectedCanvas = new Canvas(320, 240);
                fresh.renderFogMaskLayer(expectedCanvas.getGraphicsContext2D(), project, 320, 240, camera, true);
                org.junit.jupiter.api.Assertions.assertArrayEquals(fresh.fogPass.fogTarget, renderer.fogPass.fogTarget, 1e-6f);
                var expected = transparentSnapshot(expectedCanvas).getPixelReader();
                for (int y = 0; y < 240; y++) {
                    for (int x = 0; x < 320; x++) {
                        int expectedAlpha = expected.getArgb(x, y) >>> 24;
                        int actualAlpha = actual.getArgb(x, y) >>> 24;
                        assertTrue(Math.abs(expectedAlpha - actualAlpha) <= 1,
                                x + "," + y + " expected=" + expectedAlpha + " actual=" + actualAlpha);
                    }
                }
            } finally {
                CanvasMapRenderer.setFogFadeEnabled(oldFade);
                CanvasMapRenderer.setFogSoftness(oldSoftness);
            }
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void theDmSeesATokenWithTheHiddenConditionFadedLikeATokenHiddenFromPlayers() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            var project = DmProject.builder().build();
            project.getMap().getGrid().setPixelsPerCell(64);
            var camera = DmProject.CameraState.builder().x(80).y(80).zoom(1).build();
            project.getTokenDefinitions().put("hero", DmProject.TokenDefinition.builder().id("hero").name("Hero")
                    .color("#3366cc").build());
            var token = DmProject.TokenInstance.builder().id("token").definitionId("hero")
                    .x(80).y(80).sizeTiles(1).playerVisible(true).build();
            project.getTokens().add(token);
            var renderer = new CanvasMapRenderer(new LightingEngine());
            var canvas = new Canvas(160, 160);
            var state = new CanvasMapRenderer.TokenLayerState();
            java.util.function.IntSupplier centerAlpha = () -> {
                renderer.renderTokenLayer(canvas.getGraphicsContext2D(), state, project, 160, 160, camera, false);
                return transparentSnapshot(canvas).getPixelReader().getArgb(80, 80) >>> 24;
            };
            int shown = centerAlpha.getAsInt();
            assertTrue(shown > 200, "a plain token is drawn opaque");
            token.setConditions(new java.util.ArrayList<>(java.util.List.of(DmProject.TokenCondition.builder()
                    .id("hidden").type("hidden").name("Hidden").build())));
            int hidden = centerAlpha.getAsInt();
            assertTrue(hidden < shown - 50, "a Hidden token is drawn faded for the DM");
            token.getConditions().clear();
            token.setPlayerVisible(false);
            assertEquals(hidden, centerAlpha.getAsInt(), 2, "as faded as a token hidden from the players");
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void aHiddenTokenDoesNotFadeOtherTokensInTheDmView() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            var project = DmProject.builder().build();
            project.getMap().getGrid().setPixelsPerCell(64);
            var camera = DmProject.CameraState.builder().x(160).y(80).zoom(1).build();
            project.getTokenDefinitions().put("a", DmProject.TokenDefinition.builder().id("a").name("A")
                    .color("#3366cc").border(true).build());
            project.getTokenDefinitions().put("b", DmProject.TokenDefinition.builder().id("b").name("B")
                    .color("#cc3366").border(true).build());
            var first = DmProject.TokenInstance.builder().id("1").definitionId("a")
                    .x(80).y(80).sizeTiles(1).playerVisible(false).build();
            var second = DmProject.TokenInstance.builder().id("2").definitionId("b")
                    .x(240).y(80).sizeTiles(1).playerVisible(true).build();
            project.getTokens().add(first);
            project.getTokens().add(second);
            var renderer = new CanvasMapRenderer(new LightingEngine());
            for (int pass = 0; pass < 2; pass++) {
                // Both drawing orders: JavaFX's canvas carried the faded alpha of one clipped token over to the next.
                var canvas = new Canvas(320, 160);
                renderer.renderTokenLayer(canvas.getGraphicsContext2D(), new CanvasMapRenderer.TokenLayerState(),
                        project, 320, 160, camera, false);
                var pixels = transparentSnapshot(canvas).getPixelReader();
                int hidden = pixels.getArgb(80, 80) >>> 24, shown = pixels.getArgb(240, 80) >>> 24;
                assertTrue(shown > 250, "the visible token is opaque, was " + shown);
                assertEquals(140, hidden, 6, "the hidden token is drawn at 55 %");
                java.util.Collections.reverse(project.getTokens());
            }
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void actorResourceBarsAreDmOnlyUprightAndInvalidateRetainedForeground() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            var project = DmProject.builder().build();
            project.getMap().getGrid().setPixelsPerCell(64);
            var camera = DmProject.CameraState.builder().x(80).y(80).zoom(1).build();
            project.getTokenDefinitions().put("hero", DmProject.TokenDefinition.builder().id("hero").name("Hero").build());
            var token = DmProject.TokenInstance.builder().id("token").definitionId("hero").actorId("actor")
                    .campaignId("campaign").x(80).y(60).sizeTiles(1).playerVisible(true).build();
            project.getTokens().add(token);
            var renderer = new CanvasMapRenderer(new LightingEngine());
            var foreground = new Canvas(160, 160);
            Runnable render = () -> renderer.renderForegroundLayer(foreground.getGraphicsContext2D(), project, 160, 160, camera, false);
            renderer.setActorResources("campaign", java.util.Map.of("actor", new dmmt.online.ActorTokenResources(3, 6, 1, 6, 2, 4)));
            render.run();
            var pixels = transparentSnapshot(foreground).getPixelReader();
            java.util.function.BiPredicate<Integer, String> barHasColor = (top, color) -> {
                var image = transparentSnapshot(foreground).getPixelReader();
                return java.util.stream.IntStream.range(72, 88).anyMatch(column ->
                        java.util.stream.IntStream.range(top, top + 9).anyMatch(row ->
                                image.getColor(column, row).equals(Color.web(color))));
            };
            assertTrue(barHasColor.test(70, "#ef5350"));
            assertTrue(barHasColor.test(80, "#ab7df0"));
            assertEquals(Color.web("#78909c"), pixels.getColor(53, 71), "Armor shield uses the sheet color");
            assertTrue(java.util.stream.IntStream.range(89, 112).anyMatch(column ->
                    java.util.stream.IntStream.range(68, 91).anyMatch(row ->
                            pixels.getColor(column, row).equals(Color.web("#f5b942")))),
                    "Hope star uses the sheet color");
            for (int row = 0; row < 160; row++) {
                for (int column = 0; column < 160; column++) {
                    if (column < 48 || column > 112 || row < 28 || row > 92)
                        assertEquals(0, pixels.getArgb(column, row), "Bars must not extend beyond the token footprint");
                }
            }
            render.run();
            assertEquals(1, renderer.dmForegroundRedrawCount());
            token.setRotationDeg(90);
            render.run();
            assertTrue(barHasColor.test(70, "#ef5350"));
            renderer.setActorResources("campaign", java.util.Map.of("actor", new dmmt.online.ActorTokenResources(0, 6, 6, 6, 2, 4)));
            render.run();
            assertEquals(3, renderer.dmForegroundRedrawCount());
            assertFalse(barHasColor.test(70, "#ef5350"), "Zero marked HP leaves the bar empty");
            assertTrue(barHasColor.test(80, "#ab7df0"));
            renderer.setActorResources("campaign", java.util.Map.of("actor", new dmmt.online.ActorTokenResources(6, 6, 6, 6, 2, 4)));
            render.run();
            assertTrue(barHasColor.test(70, "#ef5350"), "All marked HP fills the bar");
            renderer.setActorResources("campaign", java.util.Map.of("actor", new dmmt.online.ActorTokenResources(6, 6, 6, 6, 0, 0)));
            render.run();
            assertEquals(5, renderer.dmForegroundRedrawCount(), "Armor and Hope changes invalidate the cached decoration");
            var player = new Canvas(160, 160);
            renderer.renderForegroundLayer(player.getGraphicsContext2D(), project, 160, 160, camera, true);
            assertEquals(0, transparentSnapshot(player).getPixelReader().getArgb(66, 73));
            assertEquals(0, transparentSnapshot(player).getPixelReader().getArgb(53, 74));
            assertEquals(0, transparentSnapshot(player).getPixelReader().getArgb(103, 74));
            token.setPlayerVisible(false);
            render.run();
            assertTrue(barHasColor.test(80, "#ab7df0"));
            token.setCampaignId("foreign");
            render.run();
            assertEquals(0, transparentSnapshot(foreground).getPixelReader().getArgb(66, 83));
            token.setPlayerVisible(true);
            token.setCampaignId("campaign");
            token.setActorId(null);
            render.run();
            assertFalse(foreground.isVisible());
            token.setActorId("actor");
            camera.setZoom(.25);
            render.run();
            var small = transparentSnapshot(foreground).getPixelReader();
            assertNotEquals(0, small.getArgb(80, 78), "Small tokens retain scaled resource bars");
            for (int row = 0; row < 160; row++) {
                for (int column = 0; column < 160; column++) {
                    if (column < 72 || column > 88 || row < 67 || row > 83)
                        assertEquals(0, small.getArgb(column, row), "Zoomed-out bars stay within the token footprint");
                }
            }
            renderer.setActorResources(null, java.util.Map.of());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void dmEffectsRetainFramesAndInvalidateHiddenStylesGeometryAndView() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("DAY");
            var camera = DmProject.CameraState.builder().x(64).y(48).zoom(1).build();
            var shape = DmProject.OverlayShape.builder().id("smoke").type("circle")
                    .x(64).y(48).radius(30).texture("smoke").build();
            project.getOverlays().add(shape);
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            double[] clock = {1};
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine) {
                @Override
                protected double effectSeconds() {
                    return effectAnimationsOn() ? clock[0] : 0;
                }
            };
            Canvas effects = new Canvas(128, 96);
            Runnable render = () -> renderer.renderEffectsLayer(effects.getGraphicsContext2D(), project, 128, 96, camera, false);
            render.run();
            clock[0] += .001;
            render.run();
            assertEquals(1, renderer.dmEffectsRedrawCount(), "DM soft textures retain the existing animation cadence");
            clock[0] = 1.1;
            render.run();
            assertEquals(2, renderer.dmEffectsRedrawCount());
            CanvasMapRenderer.setEffectAnimationsEnabled(false);
            render.run();
            long count = renderer.dmEffectsRedrawCount();
            render.run();
            assertEquals(count, renderer.dmEffectsRedrawCount());
            shape.setPlayerVisible(false);
            render.run();
            assertEquals(++count, renderer.dmEffectsRedrawCount(), "Hidden styling and badge must refresh");
            Tuning.apply(key -> key.equals("effects.dmHiddenOpacity") ? "0.2" : null);
            render.run();
            assertEquals(++count, renderer.dmEffectsRedrawCount());
            shape.setRadius(20);
            render.run();
            assertEquals(++count, renderer.dmEffectsRedrawCount());
            camera.setX(66);
            render.run();
            assertEquals(++count, renderer.dmEffectsRedrawCount());
            Canvas expected = new Canvas(128, 96);
            renderer.render(expected.getGraphicsContext2D(), project, null, 128, 96, camera, false, null);
            assertSamePixels(expected, effects);

            project.getOverlays().clear();
            render.run();
            assertTrue(effects.isVisible(), "The empty DM effects canvas must keep receiving map input");
            assertEquals(0, transparentSnapshot(effects).getPixelReader().getArgb(64, 48));
            long emptyCount = renderer.dmEffectsRedrawCount();
            render.run();
            assertEquals(emptyCount, renderer.dmEffectsRedrawCount());
            project.getOverlays().add(shape);
            Canvas replacement = new Canvas(128, 96);
            renderer.renderEffectsLayer(replacement.getGraphicsContext2D(), project, 128, 96, camera, false);
            assertEquals(emptyCount + 1, renderer.dmEffectsRedrawCount());
            replacement.setWidth(160);
            renderer.renderEffectsLayer(replacement.getGraphicsContext2D(), project, 160, 96, camera, false);
            assertEquals(emptyCount + 2, renderer.dmEffectsRedrawCount());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void dmForegroundRetainsImmutableTextTokenAndPortalInputs() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("DAY");
            var camera = DmProject.CameraState.builder().x(64).y(48).zoom(1).build();
            var box = DmProject.TextBox.builder().id("text").x(10).y(10).width(100).height(60)
                    .runs(new java.util.ArrayList<>(java.util.List.of(DmProject.TextRun.builder().text("Hello").build()))).build();
            project.getTextBoxes().add(box);
            var wall = DmProject.WallSegment.builder().x1(10).y1(80).x2(110).y2(80).build();
            var portal = DmProject.Interactable.builder().id("door").x1(30).y1(80).x2(60).y2(80).build();
            project.getWalls().add(wall);
            project.getInteractables().add(portal);
            var definition = DmProject.TokenDefinition.builder().id("hero").name("Hero").build();
            project.getTokenDefinitions().put("hero", definition);
            var token = DmProject.TokenInstance.builder().id("token").definitionId("hero")
                    .x(64).y(48).sizeTiles(.25).playerVisible(false).nameVisible(true).build();
            project.getTokens().add(token);
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine);
            Canvas foreground = new Canvas(128, 96);
            Runnable render = () -> renderer.renderForegroundLayer(foreground.getGraphicsContext2D(), project, 128, 96, camera, false);
            render.run();
            render.run();
            assertEquals(1, renderer.dmForegroundRedrawCount());
            assertTrue(foreground.isVisible());

            java.util.List<Runnable> changes = java.util.List.of(
                    () -> box.getRuns().getFirst().setText("Changed"),
                    () -> box.setPlayerVisible(false),
                    () -> box.setRoomLabel(true),
                    () -> renderer.setEditingTextBoxId("text"),
                    () -> renderer.setEditingTextBoxId(null),
                    () -> wall.setX2(100),
                    () -> portal.setState("open"),
                    () -> {
                        portal.setType("window");
                        Tuning.apply(key -> key.equals("ui.windowOpenColor") ? "#FF0000" : null);
                    },
                    () -> Tuning.apply(key -> key.equals("ui.wallOpacity") ? "0.3" : null),
                    () -> definition.setName("Renamed"),
                    () -> token.setNameVisible(false),
                    () -> token.setX(70),
                    () -> token.setPlayerVisible(true),
                    () -> renderer.setWallLayerVisible(false),
                    () -> renderer.setWallLayerVisible(true),
                    () -> project.setTextLayerVisible(false),
                    () -> project.setTextLayerVisible(true),
                    () -> camera.setZoom(1.1));
            long count = 1;
            for (Runnable change : changes) {
                change.run();
                render.run();
                assertEquals(++count, renderer.dmForegroundRedrawCount());
                Canvas expected = new Canvas(128, 96);
                renderer.render(expected.getGraphicsContext2D(), project, null, 128, 96, camera, false, null);
                assertSamePixels(expected, foreground);
                render.run();
                assertEquals(count, renderer.dmForegroundRedrawCount(), "Unchanged content stays retained");
            }
            Canvas replacement = new Canvas(128, 96);
            renderer.renderForegroundLayer(replacement.getGraphicsContext2D(), project, 128, 96, camera, false);
            assertEquals(++count, renderer.dmForegroundRedrawCount());
            replacement.setWidth(160);
            renderer.renderForegroundLayer(replacement.getGraphicsContext2D(), project, 160, 96, camera, false);
            assertEquals(++count, renderer.dmForegroundRedrawCount());
            project.getTextBoxes().clear();
            project.getTokens().clear();
            project.getWalls().clear();
            project.getInteractables().clear();
            render.run();
            assertFalse(foreground.isVisible());
            assertEquals(0, transparentSnapshot(foreground).getPixelReader().getArgb(64, 48));
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void brightCoreAddsLikeBrowserLighterCompositing() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("NIGHT");
            project.getLighting().setBrightCore(0.15);
            project.getFog().setEnabled(false);
            for (String id : new String[]{"a", "b"}) {
                project.getLighting().getLights().add(DmProject.LightSource.builder().id(id)
                        .x(64).y(48).range(200).intensity(1).color("#ffffff")
                        .flicker(DmProject.Flicker.builder().enabled(false).build()).build());
            }
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine);
            var camera = DmProject.CameraState.builder().x(64).y(48).zoom(1).build();
            for (double base : new double[]{0.2, 0.6}) {
                Canvas under = new Canvas(128, 96);
                under.getGraphicsContext2D().setFill(Color.gray(base));
                under.getGraphicsContext2D().fillRect(0, 0, 128, 96);
                Canvas core = new Canvas(128, 96);
                core.setBlendMode(BlendMode.ADD);
                renderer.renderBrightCore(core.getGraphicsContext2D(), project, 128, 96, camera, true);
                StackPane stack = new StackPane(under, core);
                new Scene(stack, 128, 96);
                var pixels = stack.snapshot(null, null).getPixelReader();
                // Browser 'lighter': base + sum of colour * peak per overlapping core.
                assertEquals(base + 2 * 0.15, pixels.getColor(64, 48).getRed(), 0.02,
                        "Overlapping cores add their full strength over a " + base + " base");
                assertEquals(base, pixels.getColor(2, 2).getRed(), 0.01, "Outside the cores the map is unchanged");
            }
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void inactiveDmLayersHideAndRestoreWithoutChangingResolution() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("DAY");
            project.getFog().setEnabled(false);
            var camera = DmProject.CameraState.builder().x(64).y(48).zoom(1).build();
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine);
            Canvas ambient = new Canvas(128, 96);
            Canvas core = new Canvas(128, 96);
            Canvas fog = new Canvas(128, 96);
            Canvas weather = new Canvas(128, 96);
            Canvas flash = new Canvas(128, 96);
            Runnable render = () -> {
                renderer.renderBrightCore(core.getGraphicsContext2D(), project, 128, 96, camera, false);
                renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 96, camera, false);
                renderer.renderFogMaskLayer(fog.getGraphicsContext2D(), project, 128, 96, camera, false);
                renderer.renderWeatherLayer(weather, flash, project, 128, 96, camera, false);
            };
            render.run();
            for (Canvas layer : java.util.List.of(ambient, core, fog, weather, flash)) {
                assertFalse(layer.isVisible());
            }
            project.getLighting().setTimeOfDayPreset("NIGHT");
            project.getLighting().setBrightCore(.5);
            project.getLighting().getLights().add(DmProject.LightSource.builder().id("light")
                    .x(64).y(48).range(80).intensity(1)
                    .flicker(DmProject.Flicker.builder().enabled(false).build()).build());
            project.getWeather().setType("MIST");
            project.getFog().setEnabled(true);
            engine.update(project);
            render.run();
            for (Canvas layer : java.util.List.of(ambient, core, fog, weather)) {
                assertTrue(layer.isVisible());
                assertEquals(128, layer.getWidth());
                assertEquals(96, layer.getHeight());
            }
            render.run();
            assertTrue(core.isVisible(), "A retained active blend layer stays visible");
            project.getLighting().setBrightCore(0);
            project.getWeather().setType("NONE");
            project.getFog().setEnabled(false);
            project.getLighting().setTimeOfDayPreset("DAY");
            engine.update(project);
            render.run();
            for (Canvas layer : java.util.List.of(ambient, core, fog, weather, flash)) {
                assertFalse(layer.isVisible());
            }
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    private static WritableImage transparentSnapshot(Canvas canvas) {
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        return canvas.snapshot(parameters, null);
    }

    private static void assertSamePixels(Canvas expected, Canvas actual) {
        WritableImage reference = transparentSnapshot(expected);
        WritableImage retained = transparentSnapshot(actual);
        for (int y = 0; y < (int) reference.getHeight(); y++) {
            for (int x = 0; x < (int) reference.getWidth(); x++) {
                assertEquals(reference.getPixelReader().getArgb(x, y), retained.getPixelReader().getArgb(x, y),
                        "Pixel mismatch at " + x + "," + y);
            }
        }
    }

    @Test
    void playerEffectsAndTextRetainImmutableInputsAndRestoreReplacementCanvases() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            CanvasMapRenderer.setEffectAnimationsEnabled(false);
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("DAY");
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine);
            var camera = DmProject.CameraState.builder().x(64).y(48).zoom(1).build();
            var shape = DmProject.OverlayShape.builder().id("shape").type("brush").strokeWidth(20)
                    .points(new java.util.ArrayList<>(java.util.List.of(20.0, 40.0, 80.0, 40.0))).build();
            project.getOverlays().add(shape);
            var box = DmProject.TextBox.builder().id("text").x(10).y(10).width(100).height(70)
                    .runs(new java.util.ArrayList<>(java.util.List.of(DmProject.TextRun.builder().text("Hello").build()))).build();
            project.getTextBoxes().add(box);
            Canvas effects = new Canvas(128, 96);
            Canvas text = new Canvas(128, 96);
            Runnable render = () -> {
                renderer.renderEffectsLayer(effects.getGraphicsContext2D(), project, 128, 96, camera, true);
                renderer.renderForegroundLayer(text.getGraphicsContext2D(), project, 128, 96, camera, true);
            };
            render.run();
            assertTrue(effects.isVisible());
            assertTrue(text.isVisible());
            assertEquals(1, renderer.playerEffectsRedrawCount());
            assertEquals(1, renderer.playerTextRedrawCount());
            project.getViews().getDmCamera().setX(999);
            project.getOverlays().add(DmProject.OverlayShape.builder().id("hidden").playerVisible(false).build());
            project.getTextBoxes().add(DmProject.TextBox.builder().id("hidden").playerVisible(false).build());
            render.run();
            assertEquals(1, renderer.playerEffectsRedrawCount());
            assertEquals(1, renderer.playerTextRedrawCount());

            shape.getPoints().set(0, 30.0);
            box.getRuns().getFirst().setText("Changed");
            render.run();
            assertEquals(2, renderer.playerEffectsRedrawCount(), "In-place point edits invalidate effects");
            assertEquals(2, renderer.playerTextRedrawCount(), "In-place rich-text edits invalidate text");
            box.setBackgroundColor("#FF0000");
            render.run();
            assertEquals(3, renderer.playerTextRedrawCount());
            CanvasMapRenderer.setTextQuarterTurns(1);
            render.run();
            assertEquals(4, renderer.playerTextRedrawCount());
            camera.setX(65);
            render.run();
            assertEquals(3, renderer.playerEffectsRedrawCount());
            assertEquals(5, renderer.playerTextRedrawCount());

            renderer.invalidatePlayerLayerCaches();
            effects.setVisible(false);
            text.setVisible(false);
            render.run();
            assertTrue(effects.isVisible());
            assertTrue(text.isVisible());
            assertEquals(4, renderer.playerEffectsRedrawCount());
            assertEquals(6, renderer.playerTextRedrawCount());
            Canvas replacement = new Canvas(128, 96);
            renderer.renderEffectsLayer(replacement.getGraphicsContext2D(), project, 128, 96, camera, true);
            assertEquals(5, renderer.playerEffectsRedrawCount());
            renderer.renderForegroundLayer(replacement.getGraphicsContext2D(), project, 128, 96, camera, true);
            assertEquals(7, renderer.playerTextRedrawCount());

            shape.setPlayerVisible(false);
            box.setPlayerVisible(false);
            render.run();
            assertFalse(effects.isVisible());
            assertFalse(text.isVisible());
            long effectsCount = renderer.playerEffectsRedrawCount();
            long textCount = renderer.playerTextRedrawCount();
            render.run();
            assertEquals(effectsCount, renderer.playerEffectsRedrawCount());
            assertEquals(textCount, renderer.playerTextRedrawCount());
            shape.setPlayerVisible(true);
            box.setPlayerVisible(true);
            project.setTextLayerVisible(false);
            render.run();
            assertTrue(effects.isVisible());
            assertFalse(text.isVisible());
            project.setTextLayerVisible(true);
            render.run();
            assertTrue(text.isVisible());
            long populatedEffects = renderer.playerEffectsRedrawCount();
            long populatedText = renderer.playerTextRedrawCount();
            renderer.renderEffectsLayer(effects.getGraphicsContext2D(), null, 128, 96, camera, true);
            renderer.renderForegroundLayer(text.getGraphicsContext2D(), null, 128, 96, camera, true);
            render.run();
            assertEquals(populatedEffects + 1, renderer.playerEffectsRedrawCount());
            assertEquals(populatedText + 1, renderer.playerTextRedrawCount());
            effects.setWidth(160);
            renderer.renderEffectsLayer(effects.getGraphicsContext2D(), project, 160, 96, camera, true);
            assertEquals(populatedEffects + 2, renderer.playerEffectsRedrawCount());
            text.setWidth(160);
            renderer.renderForegroundLayer(text.getGraphicsContext2D(), project, 160, 96, camera, true);
            assertEquals(populatedText + 2, renderer.playerTextRedrawCount());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void retainedPlayerEffectsRespectTextureCadenceLiveSettingsAndLightingGlow() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("DAY");
            var camera = DmProject.CameraState.builder().x(64).y(48).zoom(1).build();
            var shape = DmProject.OverlayShape.builder().id("smoke").type("circle")
                    .x(64).y(48).radius(35).texture("smoke").build();
            project.getOverlays().add(shape);
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            double[] clock = {1};
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine) {
                @Override
                protected double effectSeconds() {
                    return effectAnimationsOn() ? clock[0] : 0;
                }
            };
            Canvas canvas = new Canvas(128, 96);
            Runnable render = () -> renderer.renderEffectsLayer(canvas.getGraphicsContext2D(), project, 128, 96, camera, true);
            render.run();
            clock[0] += 0.001;
            render.run();
            assertEquals(1, renderer.playerEffectsRedrawCount(), "Soft textures retain frames within their animation tick");
            clock[0] = 1.1;
            render.run();
            assertEquals(2, renderer.playerEffectsRedrawCount());
            shape.setTexture("water");
            shape.setAboveTokens(true);
            render.run();
            clock[0] += 0.001;
            render.run();
            assertEquals(4, renderer.playerEffectsRedrawCount(), "Hard textures keep their continuous animation");
            CanvasMapRenderer.setEffectAnimationsEnabled(false);
            render.run();
            long staticCount = renderer.playerEffectsRedrawCount();
            clock[0] += 1;
            render.run();
            assertEquals(staticCount, renderer.playerEffectsRedrawCount());
            OverlayTextures.applySettings(key -> key.equals("texture.featherCells") ? "1.3" : null);
            render.run();
            assertEquals(staticCount + 1, renderer.playerEffectsRedrawCount(), "Live texture tuning invalidates retained pixels");
            OverlayTextures.applySettings(key -> switch (key) {
                case "texture.featherCells" -> "1.3";
                case "texture.water.softEdges" -> "true";
                case "texture.water.layer1.scale" -> "2";
                default -> null;
            });
            render.run();
            assertEquals(staticCount + 2, renderer.playerEffectsRedrawCount());
            Tuning.apply(key -> key.equals("effects.softResolution") ? "0.25" : null);
            render.run();
            assertEquals(staticCount + 3, renderer.playerEffectsRedrawCount());
            project.getOverlays().clear();
            project.getLighting().setTimeOfDayPreset("NIGHT");
            project.getLighting().getLights().add(DmProject.LightSource.builder().id("light")
                    .x(64).y(48).range(80).intensity(1)
                    .flicker(DmProject.Flicker.builder().enabled(false).build()).build());
            engine.update(project);
            render.run();
            assertTrue(canvas.isVisible(), "Light glow stays visible even with no effects");
            long lightCount = renderer.playerEffectsRedrawCount();
            project.getLighting().getLights().getFirst().setColor("#FF0000");
            engine.update(project);
            render.run();
            assertEquals(lightCount + 1, renderer.playerEffectsRedrawCount());
            project.getLighting().getLights().clear();
            engine.update(project);
            render.run();
            assertFalse(canvas.isVisible());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void inactivePlayerCompositingLayersHideAndRestoreWithoutAffectingCombinedRendering() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            DmProject project = DmProject.builder().build();
            project.getLighting().setTimeOfDayPreset("DAY");
            project.getFog().setEnabled(false);
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine);
            renderer.setWeatherFrozen(true);
            var camera = DmProject.CameraState.builder().x(64).y(48).zoom(1).build();
            Canvas ambient = new Canvas(128, 96);
            Canvas bright = new Canvas(128, 96);
            Canvas fog = new Canvas(128, 96);
            Canvas weather = new Canvas(128, 96);
            Canvas flash = new Canvas(128, 96);
            renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 96, camera, true);
            renderer.renderBrightCore(bright.getGraphicsContext2D(), project, 128, 96, camera, true);
            renderer.renderFogMaskLayer(fog.getGraphicsContext2D(), project, 128, 96, camera, true);
            renderer.renderWeatherLayer(weather, flash, project, 128, 96, camera, true);
            assertFalse(ambient.isVisible());
            assertFalse(bright.isVisible());
            assertFalse(fog.isVisible());
            assertFalse(weather.isVisible());
            assertFalse(flash.isVisible());
            project.getLighting().setTimeOfDayPreset("NIGHT");
            project.getLighting().setBrightCore(1);
            project.getLighting().getLights().add(DmProject.LightSource.builder().id("light")
                    .x(64).y(48).range(30).intensity(1)
                    .flicker(DmProject.Flicker.builder().enabled(false).build()).build());
            project.getWeather().setType("rain");
            project.getWeather().setIntensity(1);
            project.getFog().setEnabled(true);
            engine.update(project);
            renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 96, camera, true);
            renderer.renderBrightCore(bright.getGraphicsContext2D(), project, 128, 96, camera, true);
            renderer.renderFogMaskLayer(fog.getGraphicsContext2D(), project, 128, 96, camera, true);
            renderer.renderWeatherLayer(weather, flash, project, 128, 96, camera, true);
            assertTrue(ambient.isVisible());
            assertTrue(bright.isVisible());
            assertTrue(fog.isVisible());
            assertTrue(weather.isVisible());
            bright.setVisible(false);
            renderer.renderBrightCore(bright.getGraphicsContext2D(), project, 128, 96, camera, true);
            assertTrue(bright.isVisible(), "A retained core restores node visibility");
            project.getLighting().getLights().clear();
            engine.update(project);
            renderer.renderBrightCore(bright.getGraphicsContext2D(), project, 128, 96, camera, true);
            assertFalse(bright.isVisible(), "No lights means no ADD surface, even at Night");

            Canvas combined = new Canvas(128, 96);
            project.getLighting().setTimeOfDayPreset("DAY");
            project.getFog().setEnabled(false);
            project.getWeather().setType("none");
            project.getOverlays().add(DmProject.OverlayShape.builder().id("flat").type("circle")
                    .x(64).y(48).radius(20).build());
            renderer.render(combined.getGraphicsContext2D(), project, null, 128, 96, camera, true, null);
            assertTrue(combined.isVisible());
            Color effectColor = combined.snapshot(null, null).getPixelReader().getColor(64, 48);
            assertTrue(effectColor.getGreen() > effectColor.getRed());
            assertTrue(effectColor.getGreen() > effectColor.getBlue());

            double[] flashTime = {0};
            CanvasMapRenderer storm = new CanvasMapRenderer(engine) {
                @Override
                protected double weatherSeconds() {
                    return flashTime[0];
                }
            };
            project.getWeather().setType("thunderstorm");
            Tuning.apply(key -> key.equals("weather.thunderstorm.particles") ? "0" : null);
            flashTime[0] = (0.25 + 0.5 * WeatherEffects.unit(0, 83))
                    * project.getWeather().getLightningIntervalSeconds();
            storm.renderWeatherLayer(weather, flash, project, 128, 96, camera, true);
            assertFalse(weather.isVisible());
            assertTrue(flash.isVisible(), "Lightning is independent of particle visibility");
            flashTime[0] = 0;
            storm.renderWeatherLayer(weather, flash, project, 128, 96, camera, true);
            assertFalse(flash.isVisible());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void frozenWeatherClockSurvivesGlobalAnimationChangesUntilUnfreeze() {
        CanvasMapRenderer renderer = new CanvasMapRenderer(new LightingEngine());
        renderer.setWeatherFrozen(true);
        double frozen = renderer.weatherSeconds();
        assertTrue(frozen > 0);
        CanvasMapRenderer.setEffectAnimationsEnabled(false);
        assertEquals(frozen, renderer.weatherSeconds());
        renderer.setWeatherFrozen(false);
        assertEquals(0, renderer.weatherSeconds());
    }

    @Test
    void mistRendersEvenCoverageAndKeepsLiveSettingsAndReducedFramesConsistent() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            double[] totals = new double[5];
            for (int t = 0; t < 24; t++) {
                var pixels = mistSnapshot(1, t * 17, false).getPixelReader();
                for (int y = 0; y < 96; y++) {
                    for (int x = 0; x < 160; x++) {
                        double brightness = pixels.getColor(x, y).getRed();
                        if (x < 24) totals[0] += brightness / (24 * 96);
                        if (x >= 136) totals[1] += brightness / (24 * 96);
                        if (y < 14) totals[2] += brightness / (160 * 14);
                        if (y >= 82) totals[3] += brightness / (160 * 14);
                        if (x >= 48 && x < 112 && y >= 29 && y < 67) {
                            totals[4] += brightness / (64 * 38);
                        }
                    }
                }
            }
            assertTrue(totals[4] / 24 > 0.4, "Full-intensity mist should form thick fog");
            for (int edge = 0; edge < 4; edge++) {
                double ratio = totals[edge] / totals[4];
                assertTrue(ratio >= 0.85 && ratio <= 1.15, "Rendered edge/centre ratio: " + ratio);
            }
            var full = mistSnapshot(1, 42, false).getPixelReader();
            var whiteBackground = mistSnapshot(1, 42, false, Color.WHITE).getPixelReader();
            var reduced = mistSnapshot(1, 42, true).getPixelReader();
            var low = mistSnapshot(0.1, 42, false).getPixelReader();
            double fullBrightness = 0;
            double lowBrightness = 0;
            double minBrightness = 1;
            double maxBrightness = 0;
            for (int y = 0; y < 96; y++) {
                for (int x = 0; x < 160; x++) {
                    assertEquals(full.getArgb(x, y), reduced.getArgb(x, y));
                    assertEquals(full.getArgb(x, y), whiteBackground.getArgb(x, y),
                            "100% mist must completely hide the underlying map at every pixel");
                    fullBrightness += full.getColor(x, y).getRed();
                    lowBrightness += low.getColor(x, y).getRed();
                    minBrightness = Math.min(minBrightness, full.getColor(x, y).getRed());
                    maxBrightness = Math.max(maxBrightness, full.getColor(x, y).getRed());
                }
            }
            assertTrue(fullBrightness > lowBrightness * 1.3);
            assertTrue(maxBrightness - minBrightness > 0.2, "Mist must retain billows, not just a flat tint");
            double defaultBrightness = 0;
            double minDefault = 1;
            double maxDefault = 0;
            var defaults = mistSnapshot(WeatherEffects.defaultIntensity(), 42, false).getPixelReader();
            for (int y = 0; y < 96; y++) {
                for (int x = 0; x < 160; x++) {
                    defaultBrightness += defaults.getColor(x, y).getRed();
                    minDefault = Math.min(minDefault, defaults.getColor(x, y).getRed());
                    maxDefault = Math.max(maxDefault, defaults.getColor(x, y).getRed());
                }
            }
            assertTrue(defaultBrightness / (160 * 96) > 0.1, "Default mist must remain visible");
            assertTrue(defaultBrightness / (160 * 96) < 0.3, "Lower default opacity should produce lighter mist");
            assertTrue(maxDefault - minDefault > 0.05, "Intermediate intensity must show textured smoke");
            var whiteDefault = mistSnapshot(WeatherEffects.defaultIntensity(), 42, false, Color.WHITE).getPixelReader();
            assertNotEquals(defaults.getArgb(80, 48), whiteDefault.getArgb(80, 48),
                    "Intermediate mist should still allow the map to show through");
            Tuning.apply(key -> key.equals("weather.mist.color") ? "#FF0000" : null);
            Color red = mistSnapshot(1, 42, false).getPixelReader().getColor(80, 48);
            assertTrue(red.getRed() > 0.05 && red.getBlue() == 0);
            Tuning.apply(key -> key.equals("weather.mist.color") ? "#0000FF" : null);
            Color blue = mistSnapshot(1, 42, false).getPixelReader().getColor(80, 48);
            assertTrue(blue.getBlue() > 0.05 && blue.getRed() == 0);
            Tuning.apply(key -> key.equals("weather.mist.opacity") ? "0" : null);
            assertEquals(Color.BLACK, mistSnapshot(1, 42, false).getPixelReader().getColor(80, 48));
            Tuning.apply(key -> key.equals("weather.mist.particles") ? "0" : null);
            assertEquals(Color.BLACK, mistSnapshot(1, 42, false).getPixelReader().getColor(80, 48));
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    private static WritableImage mistSnapshot(double intensity, double seconds, boolean reduced) {
        return mistSnapshot(intensity, seconds, reduced, Color.BLACK);
    }

    private static WritableImage mistSnapshot(double intensity, double seconds, boolean reduced, Color background) {
        Canvas canvas = new Canvas(160, 96);
        var gc = canvas.getGraphicsContext2D();
        gc.setFill(background);
        gc.fillRect(0, 0, 160, 96);
        gc.setGlobalAlpha(0.65);
        WeatherEffects.draw(gc, WeatherType.MIST, intensity, 160, 96, seconds, reduced);
        assertEquals(0.65, gc.getGlobalAlpha());
        return canvas.snapshot(null, null);
    }

    @Test
    void lightningLightsVisibleMapButLeavesFogOpaqueAndMaskUnchanged() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Tuning.apply(key -> key.equals("weather.thunderstorm.particles") ? "0" : null);
            DmProject project = DmProject.builder().build();
            project.getImageLayers().add(DmProject.ImageLayer.builder().width(128).height(128).build());
            project.getLighting().setTimeOfDayPreset("NIGHT");
            project.getWeather().setType("thunderstorm");
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            project.getFog().getMask().applyRect(0, 0, 64, 128, true);
            var maskBefore = project.getFog().getMask().copyBits();
            DmProject.CameraState camera = DmProject.CameraState.builder().x(64).y(64).zoom(1).build();
            double[] seconds = {0};
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine) {
                @Override
                protected double weatherSeconds() {
                    return seconds[0];
                }
            };
            Canvas base = new Canvas(128, 128);
            base.getGraphicsContext2D().setFill(Color.WHITE);
            base.getGraphicsContext2D().fillRect(0, 0, 128, 128);
            Canvas ambient = new Canvas(128, 128);
            ambient.setBlendMode(BlendMode.MULTIPLY);
            Canvas weather = new Canvas(128, 128);
            Canvas fog = new Canvas(128, 128);
            StackPane root = new StackPane(base, ambient, weather, fog);
            new Scene(root, 128, 128);
            root.resize(128, 128);
            root.applyCss();
            root.layout();
            renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 128, camera, true);
            renderer.render(weather.getGraphicsContext2D(), project, null, 128, 128, camera, true, null);
            renderer.renderFogLayer(fog.getGraphicsContext2D(), project, 128, 128, camera, true, null, null, null);
            Color dark = root.snapshot(null, null).getPixelReader().getColor(32, 64);
            seconds[0] = (0.25 + 0.5 * WeatherEffects.unit(0, 83))
                    * project.getWeather().getLightningIntervalSeconds();
            renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 128, camera, true);
            renderer.render(weather.getGraphicsContext2D(), project, null, 128, 128, camera, true, null);
            renderer.renderFogLayer(fog.getGraphicsContext2D(), project, 128, 128, camera, true, null, null, null);
            var lit = root.snapshot(null, null).getPixelReader();
            assertTrue(lit.getColor(32, 64).getBrightness() > dark.getBrightness() + 0.4);
            assertEquals(Color.BLACK, lit.getColor(96, 64));
            assertEquals(maskBefore, project.getFog().getMask().copyBits());
            assertTrue(engine.getLiveReveal().isEmpty());
            CanvasMapRenderer.setEffectAnimationsEnabled(false);
            assertEquals(0, new CanvasMapRenderer(engine).weatherSeconds());
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void retainedLayersAndOutdoorWeatherClippingInvalidatePerView() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Tuning.apply(key -> key.equals("weather.rain.particles") ? "10000" : null);
            DmProject project = DmProject.builder().build();
            project.getImageLayers().add(DmProject.ImageLayer.builder().width(1000).height(1000).build());
            project.getLighting().setTimeOfDayPreset("NIGHT");
            project.getWeather().setType("rain");
            project.getWeather().setIntensity(1);
            project.getWalls().addAll(java.util.List.of(
                    DmProject.WallSegment.builder().x1(200).y1(200).x2(800).y2(200).build(),
                    DmProject.WallSegment.builder().x1(800).y1(200).x2(800).y2(800).build(),
                    DmProject.WallSegment.builder().x1(800).y1(800).x2(200).y2(800).build(),
                    DmProject.WallSegment.builder().x1(200).y1(800).x2(200).y2(200).build()));
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            assertTrue(!engine.getIndoorLighting().indoorRegions().isEmpty(),
                    "The enclosed-room fixture must provide outdoor-weather clipping geometry");
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine);
            renderer.setWeatherFrozen(true);
            DmProject.CameraState insideRoom = DmProject.CameraState.builder().x(500).y(500).zoom(1).build();
            Canvas brightCore = new Canvas(128, 96);
            Canvas ambient = new Canvas(128, 96);
            Canvas fog = new Canvas(128, 96);
            Canvas weather = new Canvas(128, 96);
            Canvas lightning = new Canvas(128, 96);

            renderer.renderBrightCore(brightCore.getGraphicsContext2D(), project, 128, 96, insideRoom, true);
            renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 96, insideRoom, true);
            renderer.renderFogMaskLayer(fog.getGraphicsContext2D(), project, 128, 96, insideRoom, true);
            renderer.beginWeatherFrame();
            renderer.renderWeatherLayer(weather, lightning, project, 128, 96, insideRoom, true);
            SnapshotParameters transparentSnapshot = new SnapshotParameters();
            transparentSnapshot.setFill(Color.TRANSPARENT);
            var insidePixels = weather.snapshot(transparentSnapshot, null).getPixelReader();
            for (int y = 0; y < 96; y++) {
                for (int x = 0; x < 128; x++) {
                    assertEquals(0, insidePixels.getArgb(x, y) >>> 24,
                            "Outdoor rain must not be visible inside a fully enclosed room");
                }
            }
            assertEquals(1, renderer.brightCoreRedrawCount(true));
            assertEquals(1, renderer.ambientRedrawCount(true));
            assertEquals(1, renderer.fogRedrawCount(true));
            assertEquals(1, renderer.weatherRedrawCount(true));
            assertEquals(1, renderer.outdoorClipBuildCount(true));

            renderer.renderBrightCore(brightCore.getGraphicsContext2D(), project, 128, 96, insideRoom, true);
            renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 96, insideRoom, true);
            renderer.renderFogMaskLayer(fog.getGraphicsContext2D(), project, 128, 96, insideRoom, true);
            renderer.beginWeatherFrame();
            renderer.renderWeatherLayer(weather, lightning, project, 128, 96, insideRoom, true);
            assertEquals(1, renderer.brightCoreRedrawCount(true));
            assertEquals(1, renderer.ambientRedrawCount(true));
            assertEquals(1, renderer.fogRedrawCount(true));
            assertEquals(1, renderer.weatherRedrawCount(true));
            assertEquals(1, renderer.outdoorClipBuildCount(true));

            DmProject.CameraState outdoors = DmProject.CameraState.builder().x(100).y(100).zoom(1).build();
            renderer.renderBrightCore(brightCore.getGraphicsContext2D(), project, 128, 96, outdoors, true);
            renderer.renderAmbientLight(ambient.getGraphicsContext2D(), project, 128, 96, outdoors, true);
            renderer.renderFogMaskLayer(fog.getGraphicsContext2D(), project, 128, 96, outdoors, true);
            renderer.beginWeatherFrame();
            renderer.renderWeatherLayer(weather, lightning, project, 128, 96, outdoors, true);
            var outdoorPixels = weather.snapshot(transparentSnapshot, null).getPixelReader();
            boolean rainVisible = false;
            for (int y = 0; y < 96 && !rainVisible; y++) {
                for (int x = 0; x < 128; x++) {
                    if ((outdoorPixels.getArgb(x, y) >>> 24) != 0) {
                        rainVisible = true;
                        break;
                    }
                }
            }
            assertTrue(rainVisible, "Outdoor rain remains visible beyond enclosed rooms");
            assertEquals(2, renderer.brightCoreRedrawCount(true));
            assertEquals(2, renderer.ambientRedrawCount(true));
            assertEquals(2, renderer.fogRedrawCount(true));
            assertEquals(2, renderer.weatherRedrawCount(true));
            assertEquals(2, renderer.outdoorClipBuildCount(true));

            long clipsBeforeGeometryChange = renderer.outdoorClipBuildCount(true);
            project.getWalls().add(DmProject.WallSegment.builder().x1(900).y1(900).x2(950).y2(900).build());
            engine.update(project);
            renderer.beginWeatherFrame();
            renderer.renderWeatherLayer(weather, lightning, project, 128, 96, outdoors, true);
            assertEquals(clipsBeforeGeometryChange + 1, renderer.outdoorClipBuildCount(true));

            Tuning.apply(key -> key.equals("weather.rain.indoors") ? "true" : null);
            renderer.beginWeatherFrame();
            renderer.renderWeatherLayer(weather, lightning, project, 128, 96, outdoors, true);
            Tuning.apply(key -> key.equals("weather.rain.indoors") ? "false" : null);
            renderer.beginWeatherFrame();
            renderer.renderWeatherLayer(weather, lightning, project, 128, 96, outdoors, true);
            assertEquals(clipsBeforeGeometryChange + 2, renderer.outdoorClipBuildCount(true));

            Canvas dmWeather = new Canvas(128, 96);
            renderer.beginWeatherFrame();
            renderer.renderWeatherLayer(dmWeather, new Canvas(128, 96), project, 128, 96, outdoors, false);
            assertEquals(1, renderer.weatherRedrawCount(false), "DM and player weather caches must remain independent");
            assertEquals(1, renderer.outdoorClipBuildCount(false));

            project.getFog().getMask().applyRect(10, 10, 10, 10, true);
            renderer.renderFogMaskLayer(fog.getGraphicsContext2D(), project, 128, 96, outdoors, true);
            assertEquals(3, renderer.fogRedrawCount(true), "Fog edits invalidate the retained fog image");

            weather.setWidth(160);
            lightning.setWidth(160);
            long redraws = renderer.weatherRedrawCount(true);
            long clips = renderer.outdoorClipBuildCount(true);
            renderer.renderWeatherLayer(weather, lightning, project, 160, 96, outdoors, true);
            assertEquals(redraws + 1, renderer.weatherRedrawCount(true));
            assertEquals(clips + 1, renderer.outdoorClipBuildCount(true), "Resizing invalidates screen-space clipping");
            Tuning.apply(key -> key.equals("weather.rain.color") ? "#FF0000" : null);
            renderer.renderWeatherLayer(weather, lightning, project, 160, 96, outdoors, true);
            assertEquals(redraws + 2, renderer.weatherRedrawCount(true), "Live colors invalidate frozen weather");
            assertEquals(clips + 1, renderer.outdoorClipBuildCount(true), "Color changes reuse geometry");
            renderer.invalidatePlayerLayerCaches();
            renderer.renderWeatherLayer(weather, lightning, project, 160, 96, outdoors, true);
            assertEquals(redraws + 3, renderer.weatherRedrawCount(true), "Returning from a handout restores weather");

            Canvas replacement = new Canvas(128, 96);
            renderer.renderAmbientLight(replacement.getGraphicsContext2D(), project, 128, 96, outdoors, true);
            assertEquals(3, renderer.ambientRedrawCount(true), "A replacement canvas needs its own retained content");
            project.getWeather().setType("none");
            renderer.renderWeatherLayer(weather, lightning, project, 160, 96, outdoors, true);
            var cleared = weather.snapshot(transparentSnapshot, null).getPixelReader();
            for (int y = 0; y < 96; y++) {
                for (int x = 0; x < 160; x++) assertEquals(0, cleared.getArgb(x, y) >>> 24);
            }
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void weatherCadenceReusesClipAndFrozenFramesButRespondsToLiveChanges() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            CanvasMapRenderer.setAnimationFps(30);
            DmProject project = DmProject.builder().build();
            project.getWeather().setType("rain");
            LightingEngine engine = new LightingEngine();
            engine.update(project);
            double[] time = {10};
            CanvasMapRenderer renderer = new CanvasMapRenderer(engine) {
                @Override
                protected double weatherSeconds() {
                    return time[0];
                }
            };
            Canvas particles = new Canvas(160, 96);
            Canvas lightning = new Canvas(160, 96);
            DmProject.CameraState camera = DmProject.CameraState.builder().zoom(1).build();
            renderer.renderWeatherLayer(particles, lightning, project, 160, 96, camera, true);
            time[0] += 0.01;
            renderer.renderWeatherLayer(particles, lightning, project, 160, 96, camera, true);
            assertEquals(1, renderer.weatherRedrawCount(true), "Interaction frames reuse the same animation frame");
            time[0] += 0.05;
            renderer.renderWeatherLayer(particles, lightning, project, 160, 96, camera, true);
            assertEquals(2, renderer.weatherRedrawCount(true));
            assertEquals(1, renderer.outdoorClipBuildCount(true), "Animation does not rebuild the clip");
            renderer.renderWeatherLayer(particles, lightning, project, 160, 96, camera, true);
            assertEquals(2, renderer.weatherRedrawCount(true), "A frozen clock retains the same frame");
            project.getWeather().setIntensity(0.8);
            renderer.renderWeatherLayer(particles, lightning, project, 160, 96, camera, true);
            assertEquals(3, renderer.weatherRedrawCount(true), "Intensity updates even when the clock is frozen");
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    @Test
    void gridOpacityInvalidatesCachedBase() {
        DmProject project = DmProject.builder().build();
        DmProject.CameraState camera = DmProject.CameraState.builder().build();
        long before = BasePass.baseSignature(project, null, 800, 600, camera,
                CanvasMapRenderer.GridMode.OVERLAY);

        Tuning.apply(key -> key.equals(Tuning.GRID_OPACITY.key()) ? "0.5" : null);

        assertNotEquals(before, BasePass.baseSignature(project, null, 800, 600, camera,
                CanvasMapRenderer.GridMode.OVERLAY));
    }

    @Test
    void gridModeInvalidatesCachedBaseEvenWithoutCameraOrMapChanges() {
        DmProject project = DmProject.builder().build();
        DmProject.CameraState camera = DmProject.CameraState.builder().build();

        long hidden = BasePass.baseSignature(project, null, 800, 600, camera,
                CanvasMapRenderer.GridMode.HIDDEN);
        long overlay = BasePass.baseSignature(project, null, 800, 600, camera,
                CanvasMapRenderer.GridMode.OVERLAY);
        long background = BasePass.baseSignature(project, null, 800, 600, camera,
                CanvasMapRenderer.GridMode.BACKGROUND);

        assertNotEquals(hidden, overlay);
        assertNotEquals(background, overlay);
        assertNotEquals(background, hidden);
        assertEquals(hidden, BasePass.baseSignature(project, null, 800, 600, camera,
                CanvasMapRenderer.GridMode.HIDDEN));
    }
}
