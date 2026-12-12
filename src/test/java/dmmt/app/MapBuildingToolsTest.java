package dmmt.app;

import dmmt.testkit.SystemClipboardLock;
import org.junit.jupiter.api.extension.ExtendWith;

import dmmt.api.DmControlApi;
import dmmt.model.DmProject;
import dmmt.model.FogMask;
import dmmt.render.CanvasMapRenderer;
import dmmt.service.AppSettings;
import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.service.MapRotationService;
import dmmt.service.ProjectService;
import dmmt.service.RoomFillService;
import dmmt.ui.ControlVisibility;
import dmmt.ui.PlayerViewTransition;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.PickResult;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(SystemClipboardLock.class)
class MapBuildingToolsTest {
    @TempDir Path directory;

    @BeforeAll
    static void startFx() throws Exception {
        FxTestSupport.startJavaFx();
    }

    @Test
    void placingALightNamesThePlacedLightAndReturnsToSelect() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            f.app.statusBarView.statusLabel = new javafx.scene.control.Label();
            f.app.canvas.setActiveTool(dmmt.app.editor.EditorTool.LIGHT_CANDLE);
            f.click(200, 150, MouseButton.PRIMARY, false);
            assertEquals(dmmt.app.editor.EditorTool.SELECT, f.app.state.getActiveTool());
            assertEquals(1, f.project.getLighting().getLights().size());
            assertTrue(f.app.statusBarView.statusLabel.getText().startsWith("Added candle."),
                    f.app.statusBarView.statusLabel.getText());

            f.app.canvas.setActiveTool(dmmt.app.editor.EditorTool.LIGHT_ADD);
            f.click(100, 100, MouseButton.PRIMARY, false);
            assertTrue(f.app.statusBarView.statusLabel.getText().startsWith("Added torch."),
                    f.app.statusBarView.statusLabel.getText());
        });
    }

    @Test
    void characterLightsShareTokenMenusAndPersistThroughHistoryAndHiddenMenuApiEdits() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            dmmt.model.Tuning.apply(key -> "online.campaignsDirectory".equals(key)
                    ? directory.resolve("campaigns").toString() : null);
            try {
                f.app.onlinePlay.createOnlinePlay();
                var controller = (dmmt.online.OnlineSessionController) f.app.onlineController;
                var panel = (dmmt.ui.OnlinePlayPanel) f.app.onlinePanel;
                var campaign = controller.store().create("Lights");
                campaign.getActors().add(dmmt.online.Campaign.Actor.builder().id("actor").name("Actor").build());
                controller.store().save(campaign);
                set(panel, "current", campaign);
                controller.store().saveSheet(campaign.getId(), "actor", """
                        {"activeWeapons":[{"automation":{"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[{"type":"tokenLight","preset":"torch",
                        "rangeTiles":6,"color":"#FFB35C","brightness":1,"flicker":0.22,"flickerSpeed":1.4}]}]}}]}
                        """);
                var manual = DmProject.LightSource.builder().id("manual").build();
                var first = DmProject.TokenInstance.builder().id("first").definitionId("image").campaignId(campaign.getId())
                        .actorId("actor").light(manual).build();
                var second = DmProject.TokenInstance.builder().id("second").definitionId("image")
                        .campaignId(campaign.getId()).actorId("actor").build();
                f.project.getTokens().addAll(java.util.List.of(first, second));
                var players = new DmProject();
                players.getMap().getGrid().setPixelsPerCell(100);
                players.getFog().setEnabled(true);
                players.getFog().setMask(new FogMask(0, 0, 10, 30, 30));
                var playerToken = DmProject.TokenInstance.builder().id("players").definitionId("image")
                        .campaignId(campaign.getId()).actorId("actor").build();
                players.getTokens().add(playerToken);
                f.app.state.setProject(players);
                var playerMap = f.app.onlineMaps.currentOnlineMap();
                f.app.state.setProject(f.project);
                f.app.onlineMaps.onlinePlayerMaps.put(playerMap.key(), new OnlineMapCoordinator.ParkedOnlineMap(playerMap));
                controller.setActorLightSettings(campaign.getId(), "actor", null);
                var menus = (java.util.List<?>) f.app.tokenEditing.tokenLightMenuItems(first);
                var character = menus.stream().filter(javafx.scene.control.Menu.class::isInstance)
                        .map(javafx.scene.control.Menu.class::cast).filter(m -> "Character light".equals(m.getText())).findFirst().orElseThrow();
                assertTrue(menus.stream().filter(javafx.scene.control.Menu.class::isInstance)
                        .map(javafx.scene.control.Menu.class::cast).anyMatch(m -> "Light".equals(m.getText())));
                var range = character.getItems().stream().filter(javafx.scene.control.Menu.class::isInstance)
                        .map(javafx.scene.control.Menu.class::cast).filter(m -> m.getText().startsWith("Range")).findFirst().orElseThrow();
                assertEquals("Range (6 tiles)", range.getText());
                range.getItems().stream().filter(i -> "12 tiles".equals(i.getText())).findFirst().orElseThrow().fire();
                assertEquals(12, controller.store().load(campaign.getId()).actor("actor").getEquipmentLightSettings().rangeTiles());
                assertEquals(12, campaign.actor("actor").getEquipmentLightSettings().rangeTiles(),
                        "Offline panel saves must not overwrite the override with stale campaign metadata");
                double cell = f.project.getMap().getGrid().getPixelsPerCell();
                assertEquals(12 * cell, second.getEquipmentLight().getRange());
                assertEquals(1200, playerToken.getEquipmentLight().getRange());
                assertSame(manual, first.getLight());
                Path blocked = directory.resolve("campaigns").resolve(campaign.getId()).resolve("campaign.json.tmp");
                java.nio.file.Files.createDirectory(blocked);
                int undoSize = f.app.editorHistory.undoEntries().size();
                try {
                    f.app.editorHistory.undo();
                    assertEquals(undoSize, f.app.editorHistory.undoEntries().size());
                    assertEquals(12 * cell, first.getEquipmentLight().getRange());
                } finally {
                    java.nio.file.Files.delete(blocked);
                }
                f.app.editorHistory.undo();
                assertNull(campaign.actor("actor").getEquipmentLightSettings());
                assertEquals(6 * cell, second.getEquipmentLight().getRange());
                f.app.editorHistory.redo();
                assertEquals(12 * cell, second.getEquipmentLight().getRange());
                for (String option : new String[]{"Light on", "Blocked by walls"}) {
                    var check = (javafx.scene.control.CheckMenuItem) character.getItems().stream()
                            .filter(i -> option.equals(i.getText())).findFirst().orElseThrow();
                    check.setSelected(false);
                    check.fire();
                }
                for (var option : Map.of("Brightness", "Dim", "Color", "Moonlight", "Flicker", "Off",
                        "Fog reveal", "Keep revealed").entrySet()) {
                    var submenu = character.getItems().stream().filter(javafx.scene.control.Menu.class::isInstance)
                            .map(javafx.scene.control.Menu.class::cast).filter(m -> m.getText().startsWith(option.getKey()))
                            .findFirst().orElseThrow();
                    submenu.getItems().stream().filter(i -> option.getValue().equals(i.getText())).findFirst().orElseThrow().fire();
                }
                assertEquals(new dmmt.online.Campaign.ActorLightSettings(12, "#A8C8FF", 0.4, false, false,
                        DmProject.RevealMode.PERSISTENT, 0, 1.4), campaign.actor("actor").getEquipmentLightSettings());
                character.getItems().stream().filter(i -> "Reset character light".equals(i.getText())).findFirst().orElseThrow().fire();
                assertNull(campaign.actor("actor").getEquipmentLightSettings());
                assertEquals(6 * cell, first.getEquipmentLight().getRange());
                f.app.editorHistory.undo();
                assertEquals(12 * cell, first.getEquipmentLight().getRange());
                f.app.editorHistory.redo();
                assertEquals(6 * cell, first.getEquipmentLight().getRange());
                var equipmentOnly = (java.util.List<?>) f.app.tokenEditing.tokenLightMenuItems(second);
                assertTrue(equipmentOnly.stream().filter(javafx.scene.control.Menu.class::isInstance)
                        .map(javafx.scene.control.Menu.class::cast).anyMatch(m -> "Light".equals(m.getText())));
                assertTrue((boolean) f.app.tokenEditing.movesFogLight(java.util.List.of("token:second")));
                dmmt.model.Tuning.apply(key -> "online.characterLightControls".equals(key) ? "false" : null);
                var hidden = (java.util.List<?>) f.app.tokenEditing.tokenLightMenuItems(first);
                assertEquals(java.util.List.of("Light"), hidden.stream().filter(javafx.scene.control.Menu.class::isInstance)
                        .map(javafx.scene.control.Menu.class::cast).map(javafx.scene.control.Menu::getText).toList());
                var listed = (java.util.List<?>) f.app.localApi.routes.handle("/api/character-lights", Map.of());
                assertEquals(2, listed.size());
                f.app.localApi.routes.handle("/api/character-lights/first", Map.of("rangeTiles", "9.5", "enabled", "false",
                        "color", "#A8C8FF", "brightness", "0.4", "castsShadows", "false", "revealMode", "NONE",
                        "flicker", "0", "flickerSpeed", "2"));
                var state = (Map<?, ?>) f.app.localApi.routes.handle("/api/character-lights/second", Map.of());
                assertEquals(new dmmt.online.Campaign.ActorLightSettings(9.5, "#A8C8FF", 0.4, false, false,
                        DmProject.RevealMode.NONE, 0, 2), state.get("settings"));
                for (var invalid : java.util.List.of(Map.of("enabled", "0"), Map.of("rangeTiles", "NaN"),
                        Map.of("unknown", "1"), Map.of("reset", "true", "enabled", "true"))) {
                    assertThrows(dmmt.api.LocalApiServer.ApiException.class,
                            () -> f.app.localApi.routes.handle("/api/character-lights/first", invalid));
                }
                f.app.localApi.routes.handle("/api/character-lights/first", Map.of("reset", "true"));
                assertEquals(6 * cell, second.getEquipmentLight().getRange());
                assertSame(manual, first.getLight());
                f.project.getFog().setEnabled(true);
                f.app.localApi.routes.handle("/api/character-lights/first", Map.of("revealMode", "PERSISTENT"));
                var fog = f.project.getFog().getMask();
                assertFalse(fog.getRevealedEncoded().isEmpty());
                var playerFog = players.getFog().getMask();
                assertFalse(playerFog.getRevealedEncoded().isEmpty());
                fog.setRevealedEncoded("");
                playerFog.setRevealedEncoded("");
                f.app.localApi.routes.handle("/api/character-lights/first", Map.of("color", "#A8C8FF"));
                assertTrue(fog.getRevealedEncoded().isEmpty(), "Color edits must not re-clear deliberately covered fog");
                assertTrue(playerFog.getRevealedEncoded().isEmpty());
                f.app.localApi.routes.handle("/api/character-lights/first", Map.of("revealMode", "NONE"));
                f.app.localApi.routes.handle("/api/character-lights/first", Map.of("revealMode", "PERSISTENT"));
                assertFalse(fog.getRevealedEncoded().isEmpty(), "Re-enabling persistent reveal must invalidate every character light");
                f.app.editorHistory.undo();
                assertTrue(fog.getRevealedEncoded().isEmpty());
                assertTrue(playerFog.getRevealedEncoded().isEmpty(), "Undo must restore the separate player map's fog");
                f.app.editorHistory.redo();
                assertFalse(fog.getRevealedEncoded().isEmpty());
                assertFalse(playerFog.getRevealedEncoded().isEmpty());
                f.app.localApi.routes.handle("/api/character-lights/first", Map.of("reset", "true"));
                controller.campaignEdited(campaign);
                assertNull(controller.store().load(campaign.getId()).actor("actor").getEquipmentLightSettings());
            } finally {
                dmmt.model.Tuning.reset();
            }
        });
    }

    @Test
    void plainHoverDoesNotBoostEitherRenderModeButMapPreviewsAndRealInputDo() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            dmmt.render.CanvasMapRenderer.setEffectAnimationsEnabled(true);
            dmmt.render.CanvasMapRenderer.setLightFlickerEnabled(false);
            try {
                f.app.frameLoop.targetFps = 60;
                f.app.frameLoop.animationFps = 30;
                f.app.frameLoop.idleFps = 10;
                for (boolean performance : new boolean[]{false, true}) {
                    dmmt.render.PerformanceMode.setEnabled(performance);
                    f.app.lastInputNanos = 0L;
                    for (var type : java.util.List.of(MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_ENTERED,
                            MouseEvent.MOUSE_EXITED, MouseEvent.MOUSE_ENTERED_TARGET, MouseEvent.MOUSE_EXITED_TARGET)) {
                        f.app.frameLoop.recordInteractionInput(f.mouse(type, 20, 20, MouseButton.NONE, false));
                    }
                    f.move(20, 20);
                    assertEquals(0L, f.app.lastInputNanos);
                    assertEquals(performance ? 5 : 10, f.app.frameLoop.renderFps(System.nanoTime(), false, false));
                    f.project.getWeather().setType("MIST");
                    f.move(25, 20);
                    assertEquals(performance ? 10 : 30, f.app.frameLoop.renderFps(System.nanoTime(), false, false));
                    f.app.frameLoop.recordInteractionInput(f.mouse(MouseEvent.MOUSE_DRAGGED, 30, 20, MouseButton.PRIMARY, false));
                    assertEquals(performance ? 20 : 60, f.app.frameLoop.renderFps(System.nanoTime(), false, false));
                    long lastInput = f.app.lastInputNanos;
                    f.move(35, 20);
                    long afterTimeout = lastInput + dmmt.model.Tuning.RECENT_INPUT_MS.get() * 1_000_000L + 1;
                    assertEquals(performance ? 10 : 30, f.app.frameLoop.renderFps(afterTimeout, false, false),
                            "Ordinary hovering does not prolong the interaction interval");
                    f.app.lastInputNanos = 0L;
                    f.app.frameLoop.recordInteractionInput(new javafx.scene.input.KeyEvent(
                            javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.RIGHT,
                            false, false, false, false));
                    assertEquals(performance ? 20 : 60, f.app.frameLoop.renderFps(System.nanoTime(), false, false));
                    f.project.getWeather().setType("NONE");
                }
                dmmt.render.PerformanceMode.setEnabled(false);
                for (String enumName : java.util.List.of("REVEAL_BRUSH", "WALL_DRAW", "WALL_ERASE")) {
                    f.app.state.setActiveTool(dmmt.app.editor.EditorTool.valueOf(enumName));
                    f.app.lastInputNanos = 0L;
                    f.move(50, 50);
                    assertEquals(60, f.app.frameLoop.renderFps(System.nanoTime(), false, false));
                }
            } finally {
                dmmt.render.PerformanceMode.setEnabled(false);
                dmmt.render.CanvasMapRenderer.setLightFlickerEnabled(true);
            }
        });
    }

    @Test
    void dmHoverHighlightsRetainUnchangedOverlaysAndExpirePointers() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            var portal = DmProject.Interactable.builder().id("door").x1(80).y1(100).x2(120).y2(100).build();
            f.project.getInteractables().add(portal);
            f.app.lastInputNanos = 0L;
            f.move(20, 20);
            f.app.mapView.renderPointerOverlay();
            long count = (long) f.app.mapView.overlayRedraws;
            Canvas canvas = (Canvas) f.app.mapView.dmFogCanvas;
            javafx.scene.SnapshotParameters parameters = new javafx.scene.SnapshotParameters();
            parameters.setFill(javafx.scene.paint.Color.TRANSPARENT);
            int normal = canvas.snapshot(parameters, null).getPixelReader().getArgb(100, 85);
            f.move(30, 20);
            assertFalse(f.app.dmHoverPending);
            f.app.mapView.renderPointerOverlay();
            assertEquals(count, f.app.mapView.overlayRedraws);
            f.move(100, 100);
            assertTrue(f.app.dmHoverPending);
            assertEquals(0L, f.app.lastInputNanos, "Hover highlights never promote the map frame rate");
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
            assertNotEquals(normal, canvas.snapshot(parameters, null).getPixelReader().getArgb(100, 85));
            f.move(101, 100);
            assertFalse(f.app.dmHoverPending);
            f.app.mapView.renderPointerOverlay();
            assertEquals(count, f.app.mapView.overlayRedraws);
            f.canvas.getOnMouseExited().handle(f.mouse(MouseEvent.MOUSE_EXITED, 401, 100, MouseButton.NONE, false));
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
            assertEquals(normal, canvas.snapshot(parameters, null).getPixelReader().getArgb(100, 85));
            portal.setState("open");
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws, "In-place portal edits refresh retained pixels");
            f.project.getViews().getDmCamera().setX(190);
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
            f.project.getActivePings().add(DmProject.PingEvent.builder().x(150).y(150)
                    .createdAtMillis(System.currentTimeMillis()).durationMillis(10000).build());
            f.app.mapView.renderPointerOverlay();
            f.app.mapView.renderPointerOverlay();
            count += 2;
            assertEquals(count, f.app.mapView.overlayRedraws, "Live pointers still animate");
            f.project.getActivePings().getFirst().setCreatedAtMillis(0);
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws, "Expired pointers are cleared once");
            f.app.mapView.renderPointerOverlay();
            assertEquals(count, f.app.mapView.overlayRedraws);
        });
    }

    @Test
    void retainedDmSelectionsRefreshForGeometryLiveStylesAndLaserExpiry() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            var token = DmProject.TokenInstance.builder().id("hero").definitionId("hero")
                    .x(160).y(120).sizeTiles(.5).playerVisible(true).build();
            f.project.getTokens().add(token);
            f.app.state.setSelectedTokenId(token.getId());
            f.app.mapView.renderPointerOverlay();
            long count = (long) f.app.mapView.overlayRedraws;
            f.app.mapView.renderPointerOverlay();
            assertEquals(count, f.app.mapView.overlayRedraws, "Static selection handles are retained");
            token.setX(170);
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
            f.app.state.setSelectedTokenId(null);
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws, "Clearing selection removes its handles");
            @SuppressWarnings("unchecked")
            Set<String> group = (Set<String>) f.app.state.getGroupKeys();
            group.add("token:hero");
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
            token.setSizeTiles(.75);
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws, "In-place group geometry edits refresh outlines");
            f.project.getInteractables().add(DmProject.Interactable.builder().id("door")
                    .x1(80).y1(100).x2(120).y2(100).build());
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
            try {
                dmmt.model.Tuning.apply(key -> key.equals("ui.doorClosedColor") ? "#112233" : null);
                f.app.mapView.renderPointerOverlay();
                assertEquals(++count, f.app.mapView.overlayRedraws);
            } finally {
                dmmt.model.Tuning.reset();
            }
            f.app.playerWindow.addLaserPoint(200.0, 200.0);
            f.app.mapView.renderPointerOverlay();
            @SuppressWarnings("unchecked")
            java.util.List<CanvasMapRenderer.LaserPoint> trail =
                    (java.util.List<CanvasMapRenderer.LaserPoint>) f.app.playerWindow.laserTrail;
            trail.set(0, new CanvasMapRenderer.LaserPoint(200, 200, 0));
            f.app.mapView.renderPointerOverlay();
            count += 2;
            assertEquals(count, f.app.mapView.overlayRedraws);
            assertTrue(trail.isEmpty());
            f.app.mapView.renderPointerOverlay();
            assertEquals(count, f.app.mapView.overlayRedraws, "Expired trails clear once, then retain the overlay");
            Canvas replacement = new Canvas(400, 300);
            f.app.mapView.dmFogCanvas = replacement;
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
            replacement.setWidth(420);
            f.app.mapView.renderPointerOverlay();
            assertEquals(++count, f.app.mapView.overlayRedraws);
        });
    }

    @Test
    void customImageHeadersQueueInOrderAndCancellationAndInvalidImagesLeaveHistoryIntact() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Fixture> reference = new java.util.concurrent.atomic.AtomicReference<>();
        Path first = directory.resolve("first.png");
        Path second = directory.resolve("second.png");
        Path invalid = directory.resolve("invalid.png");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(120, 80,
                java.awt.image.BufferedImage.TYPE_INT_RGB), "png", first.toFile());
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(90, 60,
                java.awt.image.BufferedImage.TYPE_INT_RGB), "png", second.toFile());
        java.nio.file.Files.writeString(invalid, "not an image");
        onFx(() -> {
            Fixture f = fixture();
            reference.set(f);
            f.app.statusBarView.statusLabel = new javafx.scene.control.Label();
            f.app.imageImport.addImageLayerFromFile(first);
            f.app.imageImport.addImageLayerFromFile(second);
            f.app.imageImport.addImageLayerFromFile(invalid);
        });
        for (int i = 0; i < 3; i++) {
            dmmt.service.WorkScheduler.shared().run(dmmt.service.WorkScheduler.Kind.IMAGE, () -> null);
            onFx(() -> {});
        }
        onFx(() -> {
            Fixture f = reference.get();
            assertEquals(2, f.project.getImageLayers().size());
            assertEquals(first.toAbsolutePath().toString(), f.project.getImageLayers().getFirst().getPath());
            assertEquals(120, f.project.getImageLayers().getFirst().getWidth());
            assertEquals(80, f.project.getImageLayers().getFirst().getHeight());
            assertEquals(second.toAbsolutePath().toString(), f.project.getImageLayers().getLast().getPath());
            assertTrue(f.app.statusBarView.statusLabel.getText().contains("Could not add image"));
            f.api.execute("tools.undo", Map.of());
            assertEquals(1, f.project.getImageLayers().size());
            f.api.execute("tools.redo", Map.of());
            assertEquals(2, f.project.getImageLayers().size());
            f.app.imageImport.addImageLayerFromFile(first);
            f.app.imageImport.cancelImageAdds();
        });
        dmmt.service.WorkScheduler.shared().run(dmmt.service.WorkScheduler.Kind.IMAGE, () -> null);
        onFx(() -> assertEquals(2, reference.get().project.getImageLayers().size()));
    }

    @Test
    void failedVisibleImagePreparationKeepsCurrentAndFrozenProjects() throws Exception {
        Path asset = directory.resolve("broken.png");
        java.nio.file.Files.writeString(asset, "broken image");
        Path map = directory.resolve("broken-map").resolve("map.dmmap");
        DmProject bad = new DmProject();
        bad.getImageLayers().add(DmProject.ImageLayer.builder().path(asset.toAbsolutePath().toString())
                .width(100).height(100).build());
        new ProjectService().save(map, bad);
        java.util.concurrent.atomic.AtomicReference<Fixture> reference = new java.util.concurrent.atomic.AtomicReference<>();
        DmProject frozen = new DmProject();
        onFx(() -> {
            Fixture f = fixture();
            reference.set(f);
            f.app.playerWindow.frozenPlayerProject = frozen;
            f.app.statusBarView.statusLabel = new javafx.scene.control.Label();
            f.app.mapCenter = new javafx.scene.layout.StackPane();
            f.app.mapSession.switchToMap(map, null);
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        java.util.concurrent.atomic.AtomicBoolean busy = new java.util.concurrent.atomic.AtomicBoolean(true);
        while (busy.get() && System.nanoTime() < deadline) {
            Thread.sleep(20);
            onFx(() -> busy.set((boolean) reference.get().app.state.isIoBusy()));
        }
        onFx(() -> {
            Fixture f = reference.get();
            assertFalse(busy.get(), "Preparation must settle");
            assertSame(f.project, f.app.state.getProject());
            assertSame(frozen, f.app.playerWindow.frozenPlayerProject);
            assertTrue(f.app.statusBarView.statusLabel.getText().contains("Could not switch map"));
            assertFalse(f.app.mapSession.loadingOverlay.overlay.isVisible());
        });
    }

    @Test
    void wallClicksChainIndependentSnappedAndFreeSegmentsAndPersistWithoutPendingPreview() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            f.api.execute("building.drawWall", Map.of());
            f.click(23, 28, MouseButton.PRIMARY, false);
            assertTrue(f.project.getWalls().isEmpty());
            assertTrue(f.app.editorHistory.undoEntries().isEmpty());
            f.move(176, 131);
            assertTrue(previewPixel(f, 100, 100).getOpacity() > 0);
            String before = new ProjectService().fingerprint(f.project);
            f.move(180, 140);
            assertEquals(before, new ProjectService().fingerprint(f.project));
            f.click(176, 131, MouseButton.PRIMARY, false);
            DmProject.WallSegment first = f.project.getWalls().getFirst();
            assertEquals(DmProject.WallSegment.builder().x1(0).y1(50).x2(200).y2(150).build(), first);
            f.click(203, 152, MouseButton.PRIMARY, false);
            f.click(201, 150, MouseButton.PRIMARY, true);
            assertEquals(1, f.project.getWalls().size(), "repeated or too-short points do not advance the chain");
            f.click(267, 219, MouseButton.PRIMARY, true);
            DmProject.WallSegment second = f.project.getWalls().getLast();
            assertEquals(DmProject.WallSegment.builder().x1(200).y1(150).x2(267).y2(219).build(), second);
            f.click(310, 260, MouseButton.PRIMARY, false);
            DmProject.WallSegment third = f.project.getWalls().getLast();
            assertEquals(DmProject.WallSegment.builder().x1(267).y1(219).x2(300).y2(250).build(), third);
            assertEquals(3, f.app.editorHistory.undoEntries().size());
            assertFalse((boolean) f.app.canvas.interactionInProgress(), "auto-save can run between clicks");
            Path file = directory.resolve("wall-chain.dmmap");
            new ProjectService().save(file, f.project);
            assertEquals(f.project.getWalls(), new ProjectService().load(file).getWalls());
            f.api.execute("tools.undo", Map.of());
            assertEquals(java.util.List.of(first, second), f.project.getWalls());
            assertNull(f.app.wallEditing.draftWall);
            f.api.execute("tools.redo", Map.of());
            assertEquals(java.util.List.of(first, second, third), f.project.getWalls());
            f.click(50, 50, MouseButton.PRIMARY, false);
            assertEquals(3, f.project.getWalls().size(), "undo/redo ends the old chain");
            f.click(150, 50, MouseButton.PRIMARY, false);
            assertEquals(50, f.project.getWalls().getLast().getX1());
        });
    }

    @Test
    void wallChainIgnoresDragsAndCancelsWithoutRemovingCommittedWalls() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            f.api.execute("building.drawWall", Map.of());
            f.drag(50, 50, 150, 50, false);
            assertTrue(f.project.getWalls().isEmpty(), "release never commits a wall");
            f.click(150, 50, MouseButton.PRIMARY, false);
            assertEquals(1, f.project.getWalls().size());
            f.move(150, 150);
            assertTrue(previewPixel(f, 150, 100).getOpacity() > 0);
            f.canvas.getOnMouseExited().handle(f.mouse(MouseEvent.MOUSE_EXITED, 400, 150, MouseButton.NONE, false));
            assertEquals(0, previewPixel(f, 150, 100).getOpacity());
            assertNotNull(f.app.wallEditing.draftWall, "leaving the canvas preserves the anchor");
            f.move(150, 150);
            f.click(150, 150, MouseButton.SECONDARY, false);
            assertEquals("SELECT", f.app.state.getActiveTool().toString());
            assertNull(f.app.wallEditing.draftWall);
            assertEquals(1, f.project.getWalls().size());
            for (String tool : new String[]{"building.drawDoor", "tools.ping", "tools.select"}) {
                f.api.execute("building.drawWall", Map.of());
                f.click(50, 50, MouseButton.PRIMARY, false);
                f.api.execute(tool, Map.of());
                assertNull(f.app.wallEditing.draftWall, tool);
                assertEquals(1, f.project.getWalls().size());
                f.app.canvas.cancelActiveTool();
            }
            f.api.execute("building.drawWall", Map.of());
            f.click(50, 50, MouseButton.PRIMARY, false);
            f.app.canvas.cancelActiveTool();
            assertNull(f.app.wallEditing.draftWall);
            assertEquals(1, f.project.getWalls().size());
        });
    }

    @Test
    void wallChainCompletesRoomBoundariesAndRefreshesLightingWithIndividualHistory() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            f.project.getLighting().getLights().add(DmProject.LightSource.builder().id("persistent")
                    .x(100).y(100).range(200).revealMode(DmProject.RevealMode.PERSISTENT).build());
            f.api.execute("building.drawWall", Map.of());
            for (double[] point : new double[][]{{30, 30}, {170, 30}, {170, 170}, {30, 170}, {30, 30}}) {
                f.click(point[0], point[1], MouseButton.PRIMARY, true);
            }
            assertEquals(4, f.project.getWalls().size());
            assertFalse(((RoomFillService.Result) f.app.fogEditing.roomAt(100.0, 100.0)).leaked());
            var engine = (dmmt.lighting.LightingEngine) f.app.lightingEngine;
            FogMask mask = f.project.getFog().getMask();
            FogMask.Snapshot completed = mask.snapshot();
            f.api.execute("tools.undo", Map.of());
            assertTrue(((RoomFillService.Result) f.app.fogEditing.roomAt(100.0, 100.0)).leaked());
            engine.update(f.project);
            FogMask.Snapshot undone = mask.snapshot();
            f.api.execute("tools.redo", Map.of());
            engine.update(f.project);
            assertTrue(completed.sameBits(mask.snapshot()), "redo restores the segment's fog snapshot");
            assertFalse(((RoomFillService.Result) f.app.fogEditing.roomAt(100.0, 100.0)).leaked());
            f.api.execute("tools.undo", Map.of());
            engine.update(f.project);
            assertTrue(undone.sameBits(mask.snapshot()));
        });
    }

    @Test
    void wallPreviewTracksShiftZoomAndPanStaysDmOnlyAndClearsAcrossMaps() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            f.project.getFog().setEnabled(false);
            f.api.execute("building.drawWall", Map.of());
            f.click(50, 50, MouseButton.PRIMARY, false);
            f.move(176, 131);
            assertTrue(previewPixel(f, 200, 150).getOpacity() > 0, "snapped endpoint");
            javafx.event.Event.fireEvent(f.canvas, new javafx.scene.input.KeyEvent(
                    javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.SHIFT,
                    true, false, false, false));
            assertTrue(previewPixel(f, 176, 131).getOpacity() > 0, "Shift updates the preview without moving");
            assertEquals(0, previewPixel(f, 200, 150).getOpacity());
            javafx.event.Event.fireEvent(f.canvas, new javafx.scene.input.KeyEvent(
                    javafx.scene.input.KeyEvent.KEY_RELEASED, "", "", javafx.scene.input.KeyCode.SHIFT,
                    false, false, false, false));
            assertTrue(previewPixel(f, 200, 150).getOpacity() > 0);
            f.canvas.getOnScroll().handle(new javafx.scene.input.ScrollEvent(
                    javafx.scene.input.ScrollEvent.SCROLL, 200, 150, 200, 150,
                    false, false, false, false, false, false, 0, 40, 0, 40,
                    javafx.scene.input.ScrollEvent.HorizontalTextScrollUnits.NONE, 0,
                    javafx.scene.input.ScrollEvent.VerticalTextScrollUnits.NONE, 0, 0,
                    new PickResult(f.canvas, 200, 150)));
            assertNotNull(f.app.wallEditing.draftWall);
            f.press(200, 150, MouseButton.SECONDARY, false);
            f.canvas.getOnMouseDragged().handle(f.mouse(
                    MouseEvent.MOUSE_DRAGGED, 250, 150, MouseButton.SECONDARY, false));
            f.canvas.getOnMouseReleased().handle(f.mouse(
                    MouseEvent.MOUSE_RELEASED, 250, 150, MouseButton.SECONDARY, false));
            assertEquals("WALL_DRAW", f.app.state.getActiveTool().toString());
            assertTrue(f.project.getWalls().isEmpty());
            f.click(250, 150, MouseButton.PRIMARY, true);
            DmProject.WallSegment wall = f.project.getWalls().getFirst();
            assertEquals(50, wall.getX1());
            assertEquals(50, wall.getY1());
            assertEquals(200, wall.getX2(), 1e-9);
            assertEquals(150, wall.getY2(), 1e-9);
            Canvas player = new Canvas(400, 300);
            CanvasMapRenderer renderer = (CanvasMapRenderer) f.app.renderer;
            renderer.render(player.getGraphicsContext2D(), f.project, null, 400, 300,
                    f.project.getViews().getDmCamera(), true, null);
            javafx.scene.SnapshotParameters transparent = new javafx.scene.SnapshotParameters();
            transparent.setFill(javafx.scene.paint.Color.TRANSPARENT);
            assertEquals(0, player.snapshot(transparent, null).getPixelReader().getColor(200, 150).getOpacity());
            DmProject next = DmProject.builder().build();
            f.app.switchProject(next, null);
            assertNull(f.app.wallEditing.draftWall);
            f.click(50, 50, MouseButton.PRIMARY, false);
            assertTrue(next.getWalls().isEmpty(), "first click on the new map starts a fresh chain");
            assertEquals(1, f.project.getWalls().size());
        });
    }

    @Test
    void portalsDrawWithWallSnappingAndShiftOverrideAndUndoRedo() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            for (String tool : new String[]{"building.drawDoor", "building.drawWindow"}) {
                f.api.execute(tool, Map.of());
                assertTrue(((CanvasMapRenderer) f.app.renderer).isWallLayerVisible());
                f.drag(23, 28, 176, 131, false);
                DmProject.Interactable portal = f.project.getInteractables().getLast();
                assertEquals(tool.endsWith("Door") ? "door" : "window", portal.getType());
                assertEquals(0, portal.getX1());
                assertEquals(50, portal.getY1());
                assertEquals(200, portal.getX2());
                assertEquals(150, portal.getY2());
                assertEquals("closed", portal.getState());
                assertTrue(portal.isBlocksSightWhenClosed());
                assertTrue(f.project.getWalls().isEmpty());
                int count = f.project.getInteractables().size();
                f.api.execute("tools.undo", Map.of());
                assertEquals(count - 1, f.project.getInteractables().size());
                f.api.execute("tools.redo", Map.of());
                assertEquals(portal, f.project.getInteractables().getLast());
                f.drag(23, 28, 176, 131, true);
                portal = f.project.getInteractables().getLast();
                assertEquals(23, portal.getX1());
                assertEquals(28, portal.getY1());
                assertEquals(176, portal.getX2());
                assertEquals(131, portal.getY2());
                count = f.project.getInteractables().size();
                f.drag(10, 10, 10, 10, false);
                assertEquals(count, f.project.getInteractables().size(), "zero-length segments are discarded");
                f.app.canvas.cancelActiveTool();
                f.press((portal.getX1() + portal.getX2()) / 2,
                        (portal.getY1() + portal.getY2()) / 2, MouseButton.PRIMARY, false);
                assertEquals("open", portal.getState(), "drawn portals use ordinary click-to-toggle behavior");
                f.api.execute("tools.undo", Map.of());
                assertEquals("closed", portal.getState());
            }
        });
    }

    @Test
    void portalToolsSuggestOneTileOnHoveredWallAndSplitItUnlessShiftOrDrag() throws Exception {
        onFx(() -> {
            for (String tool : new String[]{"building.drawDoor", "building.drawWindow"}) {
                Fixture f = fixture();
                DmProject.WallSegment wall = DmProject.WallSegment.builder().x1(0).y1(100).x2(300).y2(100).build();
                DmProject.WallSegment overlap = DmProject.WallSegment.builder().x1(50).y1(100).x2(150).y2(100).build();
                DmProject.WallSegment other = DmProject.WallSegment.builder().x1(350).y1(0).x2(350).y2(250).build();
                f.project.getWalls().addAll(java.util.List.of(wall, overlap, other));
                f.api.execute(tool, Map.of());
                f.move(160, 103);
                assertTrue(previewPixel(f, 150, 100).getOpacity() > 0, "hover previews the suggested portal");
                assertEquals(0, previewPixel(f, 60, 100).getOpacity());
                f.app.fogEditing.roomHidePreview = true;
                assertEquals(0, previewPixel(f, 150, 100).getOpacity(), "Shift suppresses the suggestion");
                f.app.fogEditing.roomHidePreview = false;

                f.click(160, 103, MouseButton.PRIMARY, false);
                DmProject.Interactable portal = f.project.getInteractables().getLast();
                assertEquals(tool.endsWith("Door") ? "door" : "window", portal.getType());
                assertEquals(100, portal.getX1(), 1e-9);
                assertEquals(100, portal.getY1(), 1e-9);
                assertEquals(200, portal.getX2(), 1e-9);
                assertEquals(100, portal.getY2(), 1e-9);
                assertEquals(4, f.project.getWalls().size());
                assertSegment(f.project.getWalls().get(0), 0, 100, 100, 100);
                assertSegment(f.project.getWalls().get(1), 200, 100, 300, 100);
                assertSegment(f.project.getWalls().get(2), 50, 100, 100, 100);
                assertSame(other, f.project.getWalls().get(3));
                assertEquals(1, f.app.editorHistory.undoEntries().size(), "placement and split are one undo step");
                f.api.execute("tools.undo", Map.of());
                assertEquals(java.util.List.of(wall, overlap, other), f.project.getWalls());
                assertTrue(f.project.getInteractables().isEmpty());
                f.api.execute("tools.redo", Map.of());
                assertEquals(4, f.project.getWalls().size());
                assertEquals(portal, f.project.getInteractables().getLast());

                f.api.execute("tools.undo", Map.of());
                f.click(160, 103, MouseButton.PRIMARY, true);
                assertTrue(f.project.getInteractables().isEmpty(), "Shift click places no suggested portal");
                f.drag(100, 0, 100, 200, false);
                assertEquals(1, f.project.getInteractables().size(), "dragging still draws a free-length portal");
                assertEquals(java.util.List.of(wall, overlap, other), f.project.getWalls());

                f.project.getWalls().clear();
                f.project.getInteractables().clear();
                DmProject.WallSegment reversed = DmProject.WallSegment.builder().x1(300).y1(100).x2(0).y2(100).build();
                f.project.getWalls().add(reversed);
                f.click(290, 98, MouseButton.PRIMARY, false);
                portal = f.project.getInteractables().getLast();
                assertEquals(300, portal.getX1(), 1e-9);
                assertEquals(200, portal.getX2(), 1e-9);
                assertEquals(1, f.project.getWalls().size(), "suggestion is clamped inside the wall");
                assertSegment(f.project.getWalls().getFirst(), 200, 100, 0, 100);

                f.project.getWalls().clear();
                f.project.getInteractables().clear();
                f.project.getWalls().add(DmProject.WallSegment.builder().x1(0).y1(100).x2(100).y2(100).build());
                f.project.getWalls().add(DmProject.WallSegment.builder().x1(300).y1(100).x2(100).y2(100).build());
                f.click(110, 100, MouseButton.PRIMARY, false);
                portal = f.project.getInteractables().getLast();
                assertEquals(50, Math.min(portal.getX1(), portal.getX2()), 1e-9, "half-tile snap across a wall joint");
                assertEquals(150, Math.max(portal.getX1(), portal.getX2()), 1e-9);
                assertEquals(2, f.project.getWalls().size(), "both walls at the joint are cut");
                assertSegment(f.project.getWalls().get(0), 0, 100, 50, 100);
                assertSegment(f.project.getWalls().get(1), 300, 100, 150, 100);

                f.project.getWalls().clear();
                f.project.getInteractables().clear();
                f.project.getWalls().add(DmProject.WallSegment.builder().x1(0).y1(100).x2(60).y2(100).build());
                f.project.getWalls().add(DmProject.WallSegment.builder().x1(60).y1(100).x2(60).y2(200).build());
                f.click(30, 100, MouseButton.PRIMARY, false);
                portal = f.project.getInteractables().getLast();
                assertSegment(DmProject.WallSegment.builder().x1(portal.getX1()).y1(portal.getY1())
                        .x2(portal.getX2()).y2(portal.getY2()).build(), 0, 100, 60, 100);
                assertEquals(1, f.project.getWalls().size(), "a short wall is fully replaced by a matching portal");
                assertSegment(f.project.getWalls().getFirst(), 60, 100, 60, 200);
            }
        });
    }

    private static void assertSegment(DmProject.WallSegment wall, double x1, double y1, double x2, double y2) {
        assertEquals(x1, wall.getX1(), 1e-9);
        assertEquals(y1, wall.getY1(), 1e-9);
        assertEquals(x2, wall.getX2(), 1e-9);
        assertEquals(y2, wall.getY2(), 1e-9);
    }

    @Test
    void typeMenuPreservesEndpointsOpenStateAndSightBehaviorAndHonorsWallLayer() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            DmProject.Interactable portal = DmProject.Interactable.builder().id("p")
                    .x1(20).y1(20).x2(180).y2(120).state("open").blocksSightWhenClosed(false).build();
            f.project.getInteractables().add(portal);
            DmProject.Interactable before = new ObjectMapper().readValue(
                    new ObjectMapper().writeValueAsBytes(portal), DmProject.Interactable.class);
            f.app.wallEditing.changeInteractableType(portal, "window");
            assertEquals("window", portal.getType());
            portal.setType("door");
            assertEquals(before, portal, "only the type may change");
            portal.setType("window");
            f.api.execute("tools.undo", Map.of());
            assertEquals(before, portal);
            f.api.execute("tools.redo", Map.of());
            assertEquals("window", portal.getType());
            assertEquals("open", portal.getState());
            Stage stage = new Stage();
            stage.setScene(f.canvas.getScene());
            stage.show();
            try {
                f.press(100, 70, MouseButton.SECONDARY, false);
                ContextMenu menu = (ContextMenu) f.app.editing.contextMenu().active;
                assertNotNull(menu);
                assertEquals(java.util.List.of("Locked", "Door", "Window", "Vision past window", "Delete"),
                        menu.getItems().stream().filter(item -> !(item instanceof javafx.scene.control.SeparatorMenuItem))
                                .map(javafx.scene.control.MenuItem::getText).toList());
                javafx.scene.control.Menu sight = (javafx.scene.control.Menu) menu.getItems().stream()
                        .filter(item -> "Vision past window".equals(item.getText())).findFirst().orElseThrow();
                assertEquals(java.util.List.of("Default (3 tiles)", "0 tiles", "1 tile", "2 tiles", "3 tiles", "5 tiles",
                                "10 tiles", "Unlimited", "Custom…"),
                        sight.getItems().stream().filter(item -> !(item instanceof javafx.scene.control.SeparatorMenuItem))
                                .map(javafx.scene.control.MenuItem::getText).toList());
                sight.getItems().stream().filter(item -> "5 tiles".equals(item.getText())).findFirst().orElseThrow().fire();
                assertEquals(5.0, portal.getSightTiles());
                f.api.execute("tools.undo", Map.of());
                assertNull(portal.getSightTiles());
                menu.getItems().stream().filter(item -> "Door".equals(item.getText())).findFirst().orElseThrow().fire();
                assertEquals("door", portal.getType());
                assertEquals("open", portal.getState());
                f.api.execute("tools.undo", Map.of());
                assertEquals("window", portal.getType());
                menu.hide();
                f.app.editing.contextMenu().active = null;
                f.api.execute("building.wallLayer", Map.of());
                f.press(100, 70, MouseButton.SECONDARY, false);
                assertNull(f.app.editing.contextMenu().active);
            } finally {
                stage.close();
            }
        });
    }

    @Test
    void roomNamesUseEnclosedInteriorOrClickFallbackWithoutFogChangesAndHaveNoVisibilityOption() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            enclose(f.project);
            f.project.getFog().setEnabled(false);
            FogMask.Snapshot before = f.project.getFog().getMask().snapshot();
            f.api.execute("building.roomLabel", Map.of());
            f.press(60, 60, MouseButton.PRIMARY, false);
            DmProject.TextBox box = f.project.getTextBoxes().getFirst();
            assertTrue(box.isRoomLabel());
            assertTrue(box.isAutoSize());
            assertFalse(box.isPlayerVisible());
            assertTrue(box.getRoomLabelCenterX() > 80 && box.getRoomLabelCenterX() < 120);
            assertTrue(box.getRoomLabelCenterY() > 80 && box.getRoomLabelCenterY() < 120);
            assertTrue(before.sameBits(f.project.getFog().getMask().snapshot()));
            assertFalse(f.project.getFog().isEnabled());
            assertTrue(f.app.editorHistory.undoEntries().isEmpty(), "text creation commits when editing finishes");
            ToggleButton visibility = (ToggleButton) f.app.textControls.playerToggle;
            assertFalse(visibility.isVisible());
            assertFalse(visibility.isManaged());
            assertTrue(visibility.isDisabled());
            assertThrows(dmmt.api.LocalApiServer.ApiException.class,
                    () -> f.api.execute("text.players", Map.of()));
            f.app.controls.applySectionVisibility();
            assertFalse(visibility.isVisible());
            f.app.textEditing.commitTextEdit(); // Empty new names are discarded like ordinary text.
            assertTrue(f.project.getTextBoxes().isEmpty());
            f.project.getWalls().clear();
            f.press(55, 73, MouseButton.PRIMARY, false);
            box = f.project.getTextBoxes().getFirst();
            assertEquals(55, box.getX() + box.getWidth() / 2);
            assertEquals(73, box.getY() + box.getHeight() / 2);
            assertTrue(before.sameBits(f.project.getFog().getMask().snapshot()));
            f.app.textEditing.commitTextEdit();
        });
    }

    @Test
    void roomLabelsSurviveEditCopyPasteMovementDeleteUndoRotationAndSaveWithoutPlayerLeaks() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            DmProject.TextBox box = DmProject.TextBox.builder().id("name").x(50).y(60).width(80).height(40)
                    .roomLabel(true).playerVisible(true).autoSize(true)
                    .runs(java.util.List.of(DmProject.TextRun.builder().text("Library").build())).build();
            f.project.getTextBoxes().add(box);
            f.app.state.setSelectedTextId(box.getId());
            f.app.textEditing.syncTextControls(box);
            assertFalse(box.isPlayerVisible(), "roomLabel wins even over malformed saved playerVisible=true");
            f.app.textEditing.executeTextChange("Move room name", "name", (java.util.function.Consumer<DmProject.TextBox>) b -> b.setX(90));
            assertEquals(90, f.project.getTextBoxes().getFirst().getX());
            f.api.execute("tools.undo", Map.of());
            assertEquals(50, f.project.getTextBoxes().getFirst().getX());
            f.api.execute("tools.redo", Map.of());
            assertTrue((boolean) f.app.clipboard.copySelection());
            f.app.clipboard.pasteSelection();
            assertEquals(2, f.project.getTextBoxes().size());
            DmProject.TextBox pasted = f.project.getTextBoxes().getLast();
            assertNotEquals("name", pasted.getId());
            assertTrue(pasted.isRoomLabel());
            assertFalse(pasted.isPlayerVisible());
            f.app.textEditing.deleteSelectedText();
            assertEquals(1, f.project.getTextBoxes().size());
            f.api.execute("tools.undo", Map.of());
            assertEquals(2, f.project.getTextBoxes().size());
            assertTrue(f.project.getTextBoxes().getLast().isRoomLabel());
            ProjectService service = new ProjectService();
            DmProject frozen = service.copy(f.project);
            Path mapFile = directory.resolve("labels.dmmap");
            service.save(mapFile, f.project);
            DmProject loaded = service.load(mapFile);
            assertEquals(f.project.getTextBoxes(), loaded.getTextBoxes());
            loaded.getTextBoxes().getFirst().getRuns().getFirst().setText("Secret room");
            assertFalse(PlayerViewTransition.contentChanged(frozen, mapFile, frozen.getViews().getPlayerCamera(),
                    loaded, mapFile, loaded.getViews().getPlayerCamera()));
            assertEquals("Library", frozen.getTextBoxes().getFirst().getRuns().getFirst().getText());
            new MapRotationService().rotateClockwise(loaded);
            assertTrue(loaded.getTextBoxes().stream().allMatch(b -> b.isRoomLabel() && !b.isPlayerVisible()));
            assertFalse(new ObjectMapper().readValue(
                    "{\"roomLabel\":true,\"playerVisible\":true}", DmProject.TextBox.class).isPlayerVisible());
            assertTrue(new ObjectMapper().readValue("{}", DmProject.TextBox.class).isPlayerVisible(),
                    "legacy ordinary text stays player-visible");
        });
    }

    @Test
    void mapBuildingControlsAreIndividuallyHiddenYetApiSelectableWithSpecificArtwork() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            ControlVisibility controls = (ControlVisibility) f.app.dmControlVisibility;
            Set<String> ids = Set.of("building.drawWall", "building.drawDoor", "building.drawWindow", "building.roomLabel");
            controls.apply(ids);
            for (String id : ids) {
                assertFalse(controls.registeredNodes().get(id).getFirst().isVisible());
                Map<String, Object> result = f.api.execute(id, Map.of());
                assertEquals(true, result.get("value"));
                byte[] png = f.api.keyImage(id, null);
                assertEquals(0x89, Byte.toUnsignedInt(png[0]));
                assertEquals('P', png[1]);
            }
            controls.apply(Set.of());
            ids.forEach(id -> assertTrue(controls.registeredNodes().get(id).getFirst().isVisible()));
        });
    }

    @Test
    void concaveRoomPositionNeverLandsOnBarrierOrOutsideFill() {
        FogMask mask = new FogMask(0, 0, 10, 20, 20);
        BitSet barrier = new BitSet();
        BitSet cells = new BitSet();
        for (int y = 2; y < 16; y++) {
            for (int x = 2; x < 16; x++) {
                if (x < 5 || y > 12) cells.set(y * 20 + x);
            }
        }
        barrier.set(3 * 20 + 3);
        double[] point = RoomFillService.labelPosition(mask, barrier, new RoomFillService.Result(cells, false), 22, 22);
        int index = (int) (point[1] / 10) * 20 + (int) (point[0] / 10);
        assertTrue(cells.get(index));
        assertFalse(barrier.get(index));
        assertArrayEquals(new double[]{22, 22}, RoomFillService.labelPosition(
                mask, barrier, new RoomFillService.Result(cells, true), 22, 22));
    }

    @Test
    void labelFloodFillHonorsDoorsAndWindowsInBothStatesIncludingRotatedMaps() throws Exception {
        onFx(() -> {
            for (String type : new String[]{"door", "window"}) {
                for (String state : new String[]{"open", "closed"}) {
                    Fixture f = fixture();
                    enclose(f.project);
                    f.project.getWalls().removeLast();
                    f.project.getInteractables().add(DmProject.Interactable.builder().id("boundary")
                            .type(type).state(state).x1(30).y1(170).x2(30).y2(30).build());
                    f.api.execute("building.roomLabel", Map.of());
                    f.app.textEditing.placeRoomLabel(60.0, 60.0);
                    DmProject.TextBox label = f.project.getTextBoxes().getFirst();
                    assertTrue(label.getRoomLabelCenterX() > 80 && label.getRoomLabelCenterX() < 120);
                    assertTrue(label.getRoomLabelCenterY() > 80 && label.getRoomLabelCenterY() < 120);
                    f.app.textEditing.commitTextEdit();
                    new MapRotationService().rotateClockwise(f.project);
                    FogMask.Snapshot before = f.project.getFog().getMask().snapshot();
                    f.app.textEditing.placeRoomLabel(100.0, 100.0);
                    label = f.project.getTextBoxes().getFirst();
                    assertTrue(label.getRoomLabelCenterX() > 80 && label.getRoomLabelCenterX() < 120);
                    assertTrue(label.getRoomLabelCenterY() > 80 && label.getRoomLabelCenterY() < 120);
                    assertTrue(before.sameBits(f.project.getFog().getMask().snapshot()));
                    f.app.textEditing.commitTextEdit();
                }
            }
        });
    }

    @Test
    void committingRoomNameCreatesOneUndoableStyledTextAndNeverEditsFog() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            enclose(f.project);
            FogMask.Snapshot before = f.project.getFog().getMask().snapshot();
            f.api.execute("building.roomLabel", Map.of());
            f.press(60, 60, MouseButton.PRIMARY, false);
            dmmt.ui.TextBoxEditor editor = (dmmt.ui.TextBoxEditor) f.app.textEditing.textEditor;
            editor.node().replaceText("Library");
            editor.applyFontSize(40);
            editor.applyTextColor("#123456");
            f.app.textEditing.commitTextEdit();
            DmProject.TextBox name = f.project.getTextBoxes().getFirst();
            assertTrue(name.isRoomLabel());
            assertEquals("Library", name.getRuns().stream().map(DmProject.TextRun::getText).reduce("", String::concat));
            assertTrue(f.app.editorHistory.undoEntries().size() == 1);
            assertTrue(before.sameBits(f.project.getFog().getMask().snapshot()));
            f.api.execute("tools.undo", Map.of());
            assertTrue(f.project.getTextBoxes().isEmpty());
            f.api.execute("tools.redo", Map.of());
            assertEquals(name, f.project.getTextBoxes().getFirst());
            f.app.textEditing.beginTextEdit(f.project.getTextBoxes().getFirst(), false);
            editor.node().replaceText("Archive");
            f.app.textEditing.commitTextEdit();
            assertEquals("Archive", f.project.getTextBoxes().getFirst().getRuns().getFirst().getText());
            f.api.execute("tools.undo", Map.of());
            assertEquals(name, f.project.getTextBoxes().getFirst());
            assertTrue(before.sameBits(f.project.getFog().getMask().snapshot()));
            f.api.execute("text.add", Map.of());
            DmProject.TextBox existing = f.project.getTextBoxes().getFirst();
            f.press(existing.getX() + 1, existing.getY() + 1, MouseButton.PRIMARY, false);
            editor.node().replaceText("Library edited through Text");
            f.app.textEditing.commitTextEdit();
            assertEquals(1, f.project.getTextBoxes().size());
            assertTrue(f.project.getTextBoxes().getFirst().isRoomLabel());
            assertFalse(f.project.getTextBoxes().getFirst().isPlayerVisible());
        });
    }

    @Test
    void roomNameRendersFullyForDmWithoutEyeButNeverForPlayerEvenWithBadVisibilityFlag() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            DmProject.TextBox label = DmProject.TextBox.builder().id("label").x(50).y(50).width(100).height(60)
                    .roomLabel(true).playerVisible(true).backgroundColor("#FF0000").build();
            f.project.getTextBoxes().add(label);
            CanvasMapRenderer renderer = (CanvasMapRenderer) f.app.renderer;
            Canvas canvas = new Canvas(400, 300);
            var camera = f.project.getViews().getDmCamera();
            invoke(get(renderer, "textPass"), "drawTextBoxes", canvas.getGraphicsContext2D(), f.project, 400.0, 300.0, camera, false);
            javafx.scene.SnapshotParameters parameters = new javafx.scene.SnapshotParameters();
            parameters.setFill(javafx.scene.paint.Color.TRANSPARENT);
            var pixels = canvas.snapshot(parameters, null).getPixelReader();
            assertEquals(javafx.scene.paint.Color.RED, pixels.getColor(100, 80),
                    "DM-only room names have neither hidden-text dimming nor the center eye badge");
            canvas.getGraphicsContext2D().clearRect(0, 0, 400, 300);
            invoke(get(renderer, "textPass"), "drawTextBoxes", canvas.getGraphicsContext2D(), f.project, 400.0, 300.0, camera, true);
            assertEquals(0, canvas.snapshot(parameters, null).getPixelReader().getColor(100, 80).getOpacity());
            label.setRoomLabel(false);
            label.setPlayerVisible(false);
            invoke(get(renderer, "textPass"), "drawTextBoxes", canvas.getGraphicsContext2D(), f.project, 400.0, 300.0, camera, false);
            assertNotEquals(javafx.scene.paint.Color.RED, canvas.snapshot(parameters, null).getPixelReader().getColor(100, 80),
                    "ordinary hidden text retains its existing dimming/badge");
        });
    }

    @Test
    void thumbnailPixelsAndDimensionsIgnoreRoomLabelsAndTheirEdits() throws Exception {
        java.awt.image.BufferedImage source = new java.awt.image.BufferedImage(40, 30,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics = source.createGraphics();
        graphics.setColor(java.awt.Color.GREEN);
        graphics.fillRect(0, 0, 40, 30);
        graphics.dispose();
        Path image = directory.resolve("map.png");
        javax.imageio.ImageIO.write(source, "png", image.toFile());
        DmProject project = DmProject.builder().build();
        project.getImageLayers().add(DmProject.ImageLayer.builder().path(image.toString()).width(40).height(30).build());
        dmmt.service.ThumbnailService thumbnails = new dmmt.service.ThumbnailService();
        byte[] before = thumbnails.renderPng(project, directory.resolve("map.dmmap"));
        project.getTextBoxes().add(DmProject.TextBox.builder().id("label").roomLabel(true).playerVisible(true)
                .x(-500).y(-500).width(1000).height(1000).backgroundColor("#FF0000")
                .runs(java.util.List.of(DmProject.TextRun.builder().text("Secret").build())).build());
        assertArrayEquals(before, thumbnails.renderPng(project, directory.resolve("map.dmmap")));
        project.getTextBoxes().getFirst().getRuns().getFirst().setText("Edited secret");
        assertArrayEquals(before, thumbnails.renderPng(project, directory.resolve("map.dmmap")));
    }

    @Test
    void roomLabelHoverIsBlueWithFogOffAndShiftAndUsesSameGeometryCacheWithoutChangingProject() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            enclose(f.project);
            f.project.getFog().setEnabled(false);
            f.api.execute("building.roomLabel", Map.of());
            String before = new ProjectService().fingerprint(f.project);
            f.move(60, 60);
            javafx.scene.paint.Color blue = previewPixel(f, 100, 100);
            assertTrue(blue.getOpacity() > 0);
            assertTrue(blue.getBlue() > blue.getRed() && blue.getBlue() > blue.getGreen());
            Object cached = f.app.fogEditing.roomPreview;
            Object barrier = f.app.fogEditing.roomBarrier;
            f.move(80, 80);
            assertEquals(blue, previewPixel(f, 100, 100));
            assertSame(cached, f.app.fogEditing.roomPreview);
            assertSame(barrier, f.app.fogEditing.roomBarrier);
            javafx.event.Event.fireEvent(f.canvas, new javafx.scene.input.KeyEvent(
                    javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.SHIFT,
                    true, false, false, false));
            assertEquals(blue, previewPixel(f, 100, 100));
            assertEquals(before, new ProjectService().fingerprint(f.project));
            assertTrue(f.app.editorHistory.undoEntries().isEmpty());
            f.project.getWalls().removeFirst();
            assertEquals(blue, previewPixel(f, 100, 100), "leaking regions remain blue, never amber or red");
            assertNotSame(barrier, f.app.fogEditing.roomBarrier);
            assertNotSame(cached, f.app.fogEditing.roomPreview);
            assertTrue(((RoomFillService.Result) f.app.fogEditing.roomPreview).leaked());
        });
    }

    @Test
    void geometryPreviewsClearOnCanvasExitToolChangeEditingAndProjectSwitch() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            enclose(f.project);
            f.api.execute("building.roomLabel", Map.of());
            f.move(60, 60);
            assertTrue(previewPixel(f, 100, 100).getOpacity() > 0);
            f.canvas.getOnMouseExited().handle(f.mouse(MouseEvent.MOUSE_EXITED, 401, 60, MouseButton.NONE, false));
            assertNull(f.app.fogEditing.roomPreview);
            assertEquals(0, previewPixel(f, 100, 100).getOpacity());
            f.move(60, 60);
            previewPixel(f, 100, 100);
            f.api.execute("tools.select", Map.of());
            assertNull(f.app.fogEditing.roomPreview);
            assertEquals(0, previewPixel(f, 100, 100).getOpacity());
            f.api.execute("building.roomLabel", Map.of());
            assertEquals(0, previewPixel(f, 100, 100).getOpacity(), "rearming requires fresh hover");
            f.move(60, 60);
            f.press(60, 60, MouseButton.PRIMARY, false);
            assertNull(f.app.fogEditing.roomPreview);
            f.move(60, 60);
            assertEquals(0, previewPixel(f, 100, 100).getOpacity(), "editing suppresses hover");
            f.app.textEditing.commitTextEdit();
            f.move(60, 60);
            previewPixel(f, 100, 100);
            f.app.switchProject(DmProject.builder().build(), null);
            assertNull(f.app.fogEditing.roomPreview);
            assertNull(f.app.fogEditing.roomBarrier);
            assertEquals(0, previewPixel(f, 100, 100).getOpacity());
        });
    }

    @Test
    void erasureHighlightsExactlySharedWallOrPortalTargetAndHonorsBadgesLayerAndZoom() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            DmProject.WallSegment wall = DmProject.WallSegment.builder().x1(30).y1(80).x2(170).y2(80).build();
            DmProject.Interactable portal = DmProject.Interactable.builder().id("portal").type("window")
                    .x1(30).y1(100).x2(170).y2(100).build();
            f.project.getWalls().add(wall);
            f.project.getInteractables().add(portal);
            f.project.getLighting().getLights().add(DmProject.LightSource.builder().id("light")
                    .x(50).y(80).revealMode(DmProject.RevealMode.NONE).build());
            f.api.execute("building.eraseWall", Map.of());
            f.move(50, 80);
            assertTrue(previewPixel(f, 50, 80).getOpacity() > 0, "lights do not interfere with erasure");
            assertEquals(0, previewPixel(f, 50, 100).getOpacity());
            f.press(50, 80, MouseButton.PRIMARY, false);
            assertTrue(f.project.getWalls().isEmpty());
            assertEquals(1, f.project.getInteractables().size());
            assertEquals(0, previewPixel(f, 50, 80).getOpacity());
            f.api.execute("tools.undo", Map.of());
            assertEquals(wall, f.project.getWalls().getFirst());
            f.move(100, 87);
            assertTrue(previewPixel(f, 50, 100).getOpacity() > 0, "badge overrides nearby wall");
            assertEquals(0, previewPixel(f, 50, 80).getOpacity());
            f.press(100, 87, MouseButton.PRIMARY, false);
            assertTrue(f.project.getInteractables().isEmpty());
            assertEquals(2, f.project.getWalls().size(), "the erased window is replaced by a wall");
            f.api.execute("tools.undo", Map.of());
            assertEquals(portal, f.project.getInteractables().getFirst());
            assertEquals(1, f.project.getWalls().size());
            f.api.execute("building.wallLayer", Map.of());
            assertEquals(0, previewPixel(f, 50, 100).getOpacity());
            f.press(100, 87, MouseButton.PRIMARY, false);
            assertEquals(1, f.project.getInteractables().size());
            f.api.execute("building.wallLayer", Map.of());
            f.project.getViews().getDmCamera().setZoom(2);
            assertNull(f.app.wallEditing.pickEraseTarget(50.0, 106.0, 2.0), "line pick radius is screen-scaled");
            assertNotNull(f.app.wallEditing.pickEraseTarget(50.0, 102.0, 2.0));
            f.move(10, 10);
            assertEquals(0, previewPixel(f, 50, 100).getOpacity());
        });
    }

    @Test
    void erasingWallDoorAndWindowRefreshesPersistentRevealsAndUndoRestoresFogAndOrdering() throws Exception {
        onFx(() -> {
            for (String type : new String[]{"wall", "door", "window"}) {
                Fixture f = fixture();
                f.project.getImageLayers().add(DmProject.ImageLayer.builder().id("base").width(300).height(300).build());
                DmProject.WallSegment boundary = DmProject.WallSegment.builder()
                        .x1(150).y1(0).x2(150).y2(300).build();
                DmProject.Interactable portal = DmProject.Interactable.builder().id("boundary").type(type)
                        .x1(150).y1(0).x2(150).y2(300).build();
                if (type.equals("wall")) f.project.getWalls().add(boundary);
                else f.project.getInteractables().add(portal);
                f.project.getLighting().getLights().add(DmProject.LightSource.builder().id("persistent")
                        .x(80).y(150).range(200).revealMode(DmProject.RevealMode.PERSISTENT).build());
                dmmt.lighting.LightingEngine engine = (dmmt.lighting.LightingEngine) f.app.lightingEngine;
                engine.update(f.project);
                FogMask mask = f.project.getFog().getMask();
                int behind = (int) ((150 - mask.getOriginY()) / mask.getCellSize()) * mask.getCols()
                        + (int) ((200 - mask.getOriginX()) / mask.getCellSize());
                assertFalse(mask.isRevealedCell(behind));
                FogMask.Snapshot before = mask.snapshot();
                if (!type.equals("wall")) {
                    f.app.wallEditing.eraseWallAt(150.0, 150.0, 1.0);
                    assertFalse(mask.isRevealedCell(behind), type + " removal leaves a wall in its place");
                    assertTrue(f.project.getInteractables().isEmpty());
                    DmProject.WallSegment replacement = f.project.getWalls().getFirst();
                    assertEquals(boundary, replacement);
                    assertEquals(1, f.app.editorHistory.undoEntries().size());
                    f.api.execute("tools.undo", Map.of());
                    assertEquals(portal, f.project.getInteractables().getFirst());
                    assertTrue(f.project.getWalls().isEmpty());
                    f.api.execute("tools.redo", Map.of());
                    assertTrue(f.project.getInteractables().isEmpty());
                    assertEquals(1, f.project.getWalls().size());
                    f.app.editorHistory.clearStacks();
                    f.project.getWalls().clear();
                    f.project.getWalls().add(boundary);
                }
                f.app.wallEditing.eraseWallAt(150.0, 150.0, 1.0);
                assertTrue(mask.isRevealedCell(behind), type + " removal updates persistent lights immediately");
                FogMask.Snapshot after = mask.snapshot();
                assertEquals(1, f.app.editorHistory.undoEntries().size());
                f.api.execute("tools.undo", Map.of());
                engine.update(f.project);
                assertTrue(before.sameBits(mask.snapshot()));
                assertFalse(mask.isRevealedCell(behind));
                assertEquals(boundary, f.project.getWalls().getFirst());
                f.api.execute("tools.redo", Map.of());
                engine.update(f.project);
                assertTrue(after.sameBits(mask.snapshot()));
                Path file = directory.resolve("removed-" + type + ".dmmap");
                new ProjectService().save(file, f.project);
                DmProject loaded = new ProjectService().load(file);
                assertTrue(loaded.getWalls().isEmpty());
                assertTrue(loaded.getInteractables().isEmpty());
            }
        });
    }

    @Test
    void portalContextDeleteIsUndoablePreservesOtherObjectsAndInvalidatesRoomBoundaries() throws Exception {
        onFx(() -> {
            for (String type : new String[]{"door", "window"}) {
                Fixture f = fixture();
                enclose(f.project);
                f.project.getWalls().removeLast();
                DmProject.Interactable before = DmProject.Interactable.builder().id("before").x1(220).x2(230).build();
                DmProject.Interactable target = DmProject.Interactable.builder().id("target").type(type)
                        .x1(30).y1(170).x2(30).y2(30).state("open").build();
                DmProject.Interactable after = DmProject.Interactable.builder().id("after").x1(250).x2(260).build();
                f.project.getInteractables().addAll(java.util.List.of(before, target, after));
                assertFalse(((RoomFillService.Result) f.app.fogEditing.roomAt(60.0, 60.0)).leaked());
                Object oldBarrier = f.app.fogEditing.roomBarrier;
                Stage stage = new Stage();
                stage.setScene(f.canvas.getScene());
                stage.show();
                try {
                    f.press(30, 100, MouseButton.SECONDARY, false);
                    ContextMenu menu = (ContextMenu) f.app.editing.contextMenu().active;
                    menu.getItems().stream().filter(item -> "Delete".equals(item.getText())).findFirst().orElseThrow().fire();
                    assertEquals(java.util.List.of(before, after), f.project.getInteractables());
                    DmProject.WallSegment replacement = f.project.getWalls().getLast();
                    assertEquals(4, f.project.getWalls().size());
                    assertEquals(30, replacement.getX1());
                    assertEquals(170, replacement.getY1());
                    assertEquals(30, replacement.getX2());
                    assertEquals(30, replacement.getY2());
                    assertFalse(((RoomFillService.Result) f.app.fogEditing.roomAt(60.0, 60.0)).leaked(),
                            "the replacement wall keeps the room closed");
                    assertNotSame(oldBarrier, f.app.fogEditing.roomBarrier);
                    f.api.execute("tools.undo", Map.of());
                    assertEquals(java.util.List.of(before, target, after), f.project.getInteractables());
                    assertEquals(3, f.project.getWalls().size());
                    assertEquals("open", target.getState());
                    assertFalse(((RoomFillService.Result) f.app.fogEditing.roomAt(60.0, 60.0)).leaked());
                    f.api.execute("tools.redo", Map.of());
                    assertEquals(java.util.List.of(before, after), f.project.getInteractables());
                    assertEquals(4, f.project.getWalls().size());
                    f.app.wallEditing.eraseWallAt(30.0, 100.0, 1.0);
                    assertTrue(((RoomFillService.Result) f.app.fogEditing.roomAt(60.0, 60.0)).leaked(),
                            "erasing the replacement wall opens the room");
                } finally {
                    stage.close();
                }
            }
        });
    }

    @Test
    void hoverPreviewsNeverAppearInPlayerRenderingOrSavedProjectAndDoNotAddUndo() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            enclose(f.project);
            f.project.getFog().setEnabled(false);
            DmProject.CameraState camera = f.project.getViews().getDmCamera();
            CanvasMapRenderer renderer = (CanvasMapRenderer) f.app.renderer;
            Canvas player = new Canvas(400, 300);
            for (String tool : new String[]{"building.roomLabel", "building.eraseWall"}) {
                String fingerprint = new ProjectService().fingerprint(f.project);
                f.api.execute(tool, Map.of());
                f.move(tool.endsWith("roomLabel") ? 60 : 30, 60);
                assertTrue(previewPixel(f, tool.endsWith("roomLabel") ? 100 : 30, 60).getOpacity() > 0);
                renderer.render(player.getGraphicsContext2D(), f.project, null, 400, 300, camera, true, null);
                javafx.scene.SnapshotParameters transparent = new javafx.scene.SnapshotParameters();
                transparent.setFill(javafx.scene.paint.Color.TRANSPARENT);
                var pixels = player.snapshot(transparent, null).getPixelReader();
                assertEquals(0, pixels.getColor(100, 60).getOpacity());
                assertEquals(0, pixels.getColor(30, 60).getOpacity());
                assertEquals(fingerprint, new ProjectService().fingerprint(f.project));
                assertTrue(f.app.editorHistory.undoEntries().isEmpty());
            }
        });
    }

    @Test
    void builtInWindowAndDoorLinesAndBadgesRenderIdenticalStateColors() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            dmmt.model.Tuning.reset();
            CanvasMapRenderer renderer = (CanvasMapRenderer) f.app.renderer;
            Canvas canvas = new Canvas(400, 300);
            var camera = f.project.getViews().getDmCamera();
            DmProject.Interactable door = DmProject.Interactable.builder().id("door")
                    .x1(20).y1(50).x2(180).y2(50).build();
            DmProject.Interactable window = DmProject.Interactable.builder().id("window").type("window")
                    .x1(20).y1(100).x2(180).y2(100).build();
            for (String state : new String[]{"open", "closed"}) {
                door.setState(state);
                window.setState(state);
                var portals = java.util.List.of(door, window);
                canvas.getGraphicsContext2D().clearRect(0, 0, 400, 300);
                invoke(get(renderer, "markupPass"), "drawInteractables", canvas.getGraphicsContext2D(), portals, 400.0, 300.0, camera);
                invoke(get(renderer, "markupPass"), "drawInteractableBadges", canvas.getGraphicsContext2D(), portals,
                        400.0, 300.0, camera, null);
                javafx.scene.SnapshotParameters transparent = new javafx.scene.SnapshotParameters();
                transparent.setFill(javafx.scene.paint.Color.TRANSPARENT);
                var pixels = canvas.snapshot(transparent, null).getPixelReader();
                assertEquals(pixels.getColor(30, 50), pixels.getColor(30, 100));
                assertEquals(javafx.scene.paint.Color.web(state.equals("open") ? "#32CD32" : "#E0473C"),
                        pixels.getColor(30, 100));
                assertEquals(pixels.getColor(88, 50), pixels.getColor(88, 100));
            }
        });
    }

    @Test
    void portalLockContextToggleIsUndoableSavedAndDoesNotRestrictDm() throws Exception {
        onFx(() -> {
            for (String type : new String[]{"door", "window"}) {
                Fixture f = fixture();
                var portal = DmProject.Interactable.builder().id("portal").type(type)
                        .x1(20).y1(100).x2(180).y2(100).build();
                f.project.getInteractables().add(portal);
                Stage stage = new Stage();
                stage.setScene(f.canvas.getScene());
                stage.show();
                try {
                    f.press(100, 100, MouseButton.SECONDARY, false);
                    ContextMenu menu = (ContextMenu) f.app.editing.contextMenu().active;
                    var locked = (javafx.scene.control.CheckMenuItem) menu.getItems().stream()
                            .filter(item -> "Locked".equals(item.getText())).findFirst().orElseThrow();
                    assertFalse(locked.isSelected());
                    locked.setSelected(true);
                    locked.fire();
                    assertTrue(portal.isLocked());
                    f.api.execute("tools.undo", Map.of());
                    assertFalse(portal.isLocked());
                    f.api.execute("tools.redo", Map.of());
                    assertTrue(portal.isLocked());
                    f.app.wallEditing.toggleInteractable(portal);
                    assertEquals("open", portal.getState());
                    assertTrue(portal.isLocked());
                    f.api.execute("tools.undo", Map.of());
                    assertEquals("closed", portal.getState());
                    assertTrue(portal.isLocked());
                    Path file = directory.resolve("locked-" + type + ".dmmap");
                    new ProjectService().save(file, f.project);
                    assertTrue(new ProjectService().load(file).getInteractables().getFirst().isLocked());
                    Canvas canvas = new Canvas(400, 300);
                    CanvasMapRenderer renderer = (CanvasMapRenderer) f.app.renderer;
                    var camera = f.project.getViews().getDmCamera();
                    invoke(get(renderer, "markupPass"), "drawInteractableBadges", canvas.getGraphicsContext2D(), f.project.getInteractables(),
                            400.0, 300.0, camera, null);
                    javafx.scene.SnapshotParameters transparent = new javafx.scene.SnapshotParameters();
                    transparent.setFill(javafx.scene.paint.Color.TRANSPARENT);
                    var lockedPixel = canvas.snapshot(transparent, null).getPixelReader().getColor(112, 110);
                    portal.setLocked(false);
                    canvas.getGraphicsContext2D().clearRect(0, 0, 400, 300);
                    invoke(get(renderer, "markupPass"), "drawInteractableBadges", canvas.getGraphicsContext2D(), f.project.getInteractables(),
                            400.0, 300.0, camera, null);
                    assertNotEquals(lockedPixel, canvas.snapshot(transparent, null).getPixelReader().getColor(112, 110));
                } finally { stage.close(); }
            }
        });
    }

    @Test
    void roomStyleDefaultsAreIndependentAndTypingDeletingAndFontChangesKeepEditorCentered() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            enclose(f.project);
            DmProject.TextSettings ordinary = DmProject.TextSettings.builder().fontSize(72).textColor("#112233")
                    .backgroundColor("#AABBCC").borderColor("#445566").build();
            f.project.setLastTextSettings(ordinary);
            AppSettings preferences = (AppSettings) f.app.preferences;
            preferences.putInt("text.fontSize", 72);
            preferences.put("text.textColor", "#112233");
            f.api.execute("text.add", Map.of());
            f.api.execute("building.roomLabel", Map.of());
            f.app.textEditing.placeRoomLabel(60.0, 60.0);
            DmProject.TextBox label = f.project.getTextBoxes().getFirst();
            assertEquals("#1E1E1E99", label.getBackgroundColor());
            assertEquals("#00000000", label.getBorderColor());
            assertTrue(label.isRoomLabelAnchored());
            dmmt.ui.TextBoxEditor editor = (dmmt.ui.TextBoxEditor) f.app.textEditing.textEditor;
            assertEquals(30, editor.typingSize());
            assertEquals("#EEEEEE", editor.typingColor());
            double cx = label.getRoomLabelCenterX();
            double cy = label.getRoomLabelCenterY();
            for (String text : new String[]{"A", "A much longer room name", "A\nsecond line", "", "Library"}) {
                editor.node().replaceText(text);
                assertCentered(label, cx, cy);
                assertEquals(label.getX(), editor.node().getLayoutX(), 1e-9);
                assertEquals(label.getY(), editor.node().getLayoutY(), 1e-9);
            }
            editor.node().selectAll();
            f.app.textEditing.applyTextFontSize(40);
            assertCentered(label, cx, cy);
            assertEquals(label.getX(), editor.node().getLayoutX(), 1e-9);
            assertEquals(label.getY(), editor.node().getLayoutY(), 1e-9);
            f.app.textEditing.commitTextEdit();
            assertEquals(ordinary, f.project.getLastTextSettings());
            assertEquals(72, preferences.getInt("text.fontSize", -1));
            assertEquals("#112233", preferences.get("text.textColor", null));
            f.app.textEditing.applyTextFontSize(55);
            label = f.project.getTextBoxes().getFirst();
            assertCentered(label, cx, cy);
            f.app.textEditing.beginTextEdit(label, false);
            editor.node().replaceText("Later edited library");
            assertCentered(label, cx, cy);
            f.app.textEditing.commitTextEdit();
            f.api.execute("text.add", Map.of());
            assertEquals(72, ((javafx.scene.control.Spinner<?>) f.app.textControls.sizeSpinner).getValue());
            assertEquals(ordinary, f.project.getLastTextSettings());
        });
    }

    @Test
    void customDefaultsApplyOnlyToNewLabelsAndSettingsProvideSearchableAlphaColorsWithoutDmControls() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            AppSettings settings = (AppSettings) f.app.preferences;
            settings.applyEdit("roomLabel.fontSize", "23");
            settings.applyEdit("roomLabel.textColor", "#ABCDEF");
            settings.applyEdit("roomLabel.backgroundColor", "#01020344");
            settings.applyEdit("roomLabel.borderColor", "#05060788");
            f.app.textEditing.placeRoomLabel(60.0, 60.0);
            dmmt.ui.TextBoxEditor editor = (dmmt.ui.TextBoxEditor) f.app.textEditing.textEditor;
            assertEquals(23, editor.typingSize());
            assertEquals("#ABCDEF", editor.typingColor());
            editor.node().replaceText("Custom");
            f.app.textEditing.commitTextEdit();
            DmProject.TextBox existing = f.project.getTextBoxes().getFirst();
            assertEquals("#01020344", existing.getBackgroundColor());
            assertEquals("#05060788", existing.getBorderColor());
            settings.applyEdit("roomLabel.backgroundColor", "#AA000099");
            settings.applyEdit("roomLabel.fontSize", "19");
            assertEquals("#01020344", existing.getBackgroundColor());
            assertEquals(23, existing.getRuns().getFirst().getFontSize());
            f.app.textEditing.placeRoomLabel(200.0, 200.0);
            assertEquals(19, editor.typingSize());
            assertEquals("#AA000099", f.project.getTextBoxes().getLast().getBackgroundColor());
            f.app.textEditing.commitTextEdit();
            assertFalse(((ControlVisibility) f.app.dmControlVisibility).registeredIds().stream()
                    .anyMatch(id -> id.startsWith("roomLabel.")));
            for (int size : new int[]{1, 2000}) {
                settings.applyEdit("roomLabel.fontSize", Integer.toString(size));
                f.app.textEditing.placeRoomLabel(200.0, 200.0);
                assertEquals(size, editor.typingSize(), "dedicated defaults are not clamped to normal Text controls");
                f.app.textEditing.commitTextEdit();
            }
        });
    }

    @Test
    void singleDragDetachesOnlyWhenMovedAndUndoRestoresAnchorWhileResizeRetainsCenter() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            DmProject.TextBox box = createNamedLabel(f, 100, 100);
            f.api.execute("tools.select", Map.of());
            f.press(100, 100, MouseButton.PRIMARY, false);
            f.canvas.getOnMouseReleased().handle(f.mouse(MouseEvent.MOUSE_RELEASED, 100, 100, MouseButton.PRIMARY, false));
            assertTrue(box.isRoomLabelAnchored());
            f.drag(100, 100, 130, 120, false);
            assertFalse(box.isRoomLabelAnchored());
            double x = box.getX();
            double y = box.getY();
            f.app.textEditing.beginTextEdit(box, false);
            ((dmmt.ui.TextBoxEditor) f.app.textEditing.textEditor).node().replaceText("Detached much longer label");
            assertEquals(x, box.getX());
            assertEquals(y, box.getY());
            f.app.textEditing.commitTextEdit();
            f.api.execute("tools.undo", Map.of()); // Edit.
            f.api.execute("tools.undo", Map.of()); // Move.
            box = f.project.getTextBoxes().getFirst();
            assertTrue(box.isRoomLabelAnchored());
            assertCentered(box, 100, 100);
            f.api.execute("tools.redo", Map.of());
            assertFalse(f.project.getTextBoxes().getFirst().isRoomLabelAnchored());
            f.api.execute("tools.undo", Map.of());
            box = f.project.getTextBoxes().getFirst();
            DmProject.TextBox original = (DmProject.TextBox) f.app.textEditing.cloneText(box);
            f.app.textEditing.resizeText(box, original, 4, 190.0, 160.0);
            assertTrue(box.isRoomLabelAnchored());
            assertFalse(box.isAutoSize());
            assertCentered(box, 100, 100);
            f.app.textEditing.setTextAutoSize(true);
            assertCentered(f.project.getTextBoxes().getFirst(), 100, 100);
        });
    }

    @Test
    void groupMovesAndActualArrowNudgesCaptureDetachmentAndUndoRedoIncludingRoundTripGesture() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            DmProject.TextBox box = createNamedLabel(f, 100, 100);
            f.api.execute("tools.select", Map.of());
            @SuppressWarnings("unchecked")
            Set<String> keys = (Set<String>) f.app.state.getGroupKeys();
            keys.add("text:" + box.getId());
            f.project.getTextBoxes().add(DmProject.TextBox.builder().id("other").x(200).y(150).width(80).height(40).build());
            keys.add("text:other");
            f.app.groupSelection.pressGroupSelection(100.0, 100.0, 1.0, false);
            f.app.groupSelection.moveGroupBy(0.0, 0.0);
            assertTrue(box.isRoomLabelAnchored());
            f.app.groupSelection.moveGroupBy(20.0, 10.0);
            assertFalse(box.isRoomLabelAnchored());
            f.app.groupSelection.finishGroupDrag();
            f.api.execute("tools.undo", Map.of());
            assertTrue(box.isRoomLabelAnchored());
            assertCentered(box, 100, 100);
            assertEquals(200, f.project.getTextBoxes().getLast().getX());
            f.api.execute("tools.redo", Map.of());
            assertFalse(box.isRoomLabelAnchored());
            f.api.execute("tools.undo", Map.of());
            f.app.groupSelection.clearGroup();
            f.app.state.setSelectedTextId(box.getId());
            f.canvas.requestFocus();
            for (javafx.scene.input.KeyCode code : new javafx.scene.input.KeyCode[]{
                    javafx.scene.input.KeyCode.RIGHT, javafx.scene.input.KeyCode.LEFT}) {
                javafx.event.Event.fireEvent(f.canvas, new javafx.scene.input.KeyEvent(
                        javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false));
            }
            assertFalse(box.isRoomLabelAnchored(), "translation detaches even if gesture returns to initial position");
            assertCentered(box, 100, 100);
            f.app.groupSelection.finishNudge();
            f.api.execute("tools.undo", Map.of());
            assertTrue(box.isRoomLabelAnchored());
            f.api.execute("tools.redo", Map.of());
            assertFalse(box.isRoomLabelAnchored());
        });
    }

    @Test
    void anchorPersistsRotatesCopiesThroughHistoryAndPastesDetachedWhileLegacyLabelsKeepPlacement() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            f.project.getImageLayers().add(DmProject.ImageLayer.builder().width(300).height(200).build());
            DmProject.TextBox label = createNamedLabel(f, 80, 60);
            ProjectService service = new ProjectService();
            Path file = directory.resolve("anchored.dmmap");
            service.save(file, f.project);
            DmProject loaded = service.load(file);
            assertEquals(label, loaded.getTextBoxes().getFirst());
            new MapRotationService().rotateClockwise(loaded);
            DmProject.TextBox rotated = loaded.getTextBoxes().getFirst();
            assertCentered(rotated, 190, 30);
            assertTrue(rotated.isRoomLabelAnchored());
            rotated.getRuns().getFirst().setText("Longer rotated room name");
            ((CanvasMapRenderer) f.app.renderer).fitTextBox(rotated, 1200, 18);
            assertCentered(rotated, 190, 30);
            f.app.state.setSelectedTextId(label.getId());
            assertTrue((boolean) f.app.clipboard.copySelection());
            f.app.clipboard.pasteSelection();
            DmProject.TextBox pasted = f.project.getTextBoxes().getLast();
            assertFalse(pasted.isRoomLabelAnchored());
            assertTrue(pasted.isRoomLabel());
            assertFalse(pasted.isPlayerVisible());
            f.api.execute("tools.undo", Map.of());
            f.api.execute("tools.redo", Map.of());
            assertFalse(f.project.getTextBoxes().getLast().isRoomLabelAnchored());
            DmProject.TextBox legacy = new ObjectMapper().readValue(
                    "{\"roomLabel\":true,\"x\":42,\"y\":73,\"width\":90,\"height\":40}", DmProject.TextBox.class);
            assertFalse(legacy.isRoomLabelAnchored());
            ((CanvasMapRenderer) f.app.renderer).fitTextBox(legacy, 1200, 18);
            assertEquals(42, legacy.getX());
            assertEquals(73, legacy.getY());
            DmProject frozen = service.copy(f.project);
            label.setRoomLabelCenterX(150);
            label.recenterRoomLabel();
            assertFalse(PlayerViewTransition.contentChanged(frozen, file, frozen.getViews().getPlayerCamera(),
                    f.project, file, f.project.getViews().getPlayerCamera()));
        });
    }

    private static DmProject.TextBox createNamedLabel(Fixture f, double x, double y) throws Exception {
        f.app.textEditing.placeRoomLabel(x, y);
        ((dmmt.ui.TextBoxEditor) f.app.textEditing.textEditor).node().replaceText("Room");
        f.app.textEditing.commitTextEdit();
        return f.project.getTextBoxes().getLast();
    }

    @Test
    void multipleOutsideLabelsAnchorExactlyAtDistinctClicksEvenWhenSameLargeOutsidePreviewIsCached() throws Exception {
        onFx(() -> {
            Fixture f = fixture();
            f.project.getImageLayers().add(DmProject.ImageLayer.builder().width(3000).height(2000).build());
            new dmmt.service.FogService().ensureMask(f.project);
            enclose(f.project);
            f.project.getViews().getDmCamera().setZoom(0.1);
            f.project.getViews().getDmCamera().setX(1500);
            f.project.getViews().getDmCamera().setY(1000);
            f.api.execute("building.roomLabel", Map.of());
            FogMask.Snapshot fogBefore = f.project.getFog().getMask().snapshot();
            double[][] clicks = {{1033.25, 744.75}, {2457.5, 1356.25}};
            for (double[] click : clicks) {
                double sx = (click[0] - 1500) * 0.1 + 200;
                double sy = (click[1] - 1000) * 0.1 + 150;
                f.move(sx, sy);
                previewPixel(f, 200, 150);
                RoomFillService.Result outside = (RoomFillService.Result) f.app.fogEditing.roomPreview;
                assertTrue(outside.leaked(), "uses the exact Reveal room boundary definition");
                f.move(sx + 1, sy + 1);
                previewPixel(f, 200, 150);
                assertSame(outside, f.app.fogEditing.roomPreview);
                f.press(sx, sy, MouseButton.PRIMARY, false);
                DmProject.TextBox label = f.project.getTextBoxes().getLast();
                dmmt.ui.TextBoxEditor editor = (dmmt.ui.TextBoxEditor) f.app.textEditing.textEditor;
                for (String text : new String[]{"Outside", "Large outdoor district", "Courtyard"}) {
                    editor.node().replaceText(text);
                    assertCentered(label, click[0], click[1]);
                }
                f.app.textEditing.commitTextEdit();
            }
            assertEquals(2, f.project.getTextBoxes().size());
            assertTrue(fogBefore.sameBits(f.project.getFog().getMask().snapshot()));
            assertNotEquals(f.project.getTextBoxes().getFirst().getRoomLabelCenterX(),
                    f.project.getTextBoxes().getLast().getRoomLabelCenterX());
        });
    }

    private static void assertCentered(DmProject.TextBox box, double x, double y) {
        assertEquals(x, box.getX() + box.getWidth() / 2, 1e-9);
        assertEquals(y, box.getY() + box.getHeight() / 2, 1e-9);
        assertEquals(x, box.getRoomLabelCenterX(), 1e-9);
        assertEquals(y, box.getRoomLabelCenterY(), 1e-9);
    }

    private static javafx.scene.paint.Color previewPixel(Fixture f, int x, int y) throws Exception {
        Canvas canvas = (Canvas) f.app.mapView.dmFogCanvas;
        canvas.getGraphicsContext2D().clearRect(0, 0, 400, 300);
        f.app.canvas.drawToolPreview(canvas.getGraphicsContext2D());
        javafx.scene.SnapshotParameters transparent = new javafx.scene.SnapshotParameters();
        transparent.setFill(javafx.scene.paint.Color.TRANSPARENT);
        return canvas.snapshot(transparent, null).getPixelReader().getColor(x, y);
    }

    private Fixture fixture() throws Exception {
        String prior = System.getProperty(AppSettings.SYSTEM_PROPERTY);
        System.setProperty(AppSettings.SYSTEM_PROPERTY, directory.resolve("settings.ini").toString());
        try {
            DungeonMasterMapToolApplication app = new DungeonMasterMapToolApplication();
            DmProject project = DmProject.builder().build();
            project.getFog().setMask(new FogMask(0, 0, 10, 30, 30));
            project.getViews().getDmCamera().setX(200);
            project.getViews().getDmCamera().setY(150);
            app.state.setProject(project);
            Canvas canvas = new Canvas(400, 300);
            FxTestSupport.installMapCanvases(app, canvas, new Canvas(400, 300));
            Stage owner = new Stage();
            javafx.scene.Node panel = (javafx.scene.Node) app.controls.createControlsPanel(owner);
            owner.close();
            app.textEditing.textEditor = new dmmt.ui.TextBoxEditor();
            javafx.scene.Node editor = ((dmmt.ui.TextBoxEditor) app.textEditing.textEditor).node();
            new Scene(new Pane(canvas, panel, editor), 400, 300);
            app.textEditing.initTextEditor();
            app.canvas.installDmInteractions();
            DmControlApi api = new DmControlApi((ControlVisibility) app.dmControlVisibility);
            app.controlApi = api;
            return new Fixture(app, project, canvas, api);
        } finally {
            if (prior == null) System.clearProperty(AppSettings.SYSTEM_PROPERTY);
            else System.setProperty(AppSettings.SYSTEM_PROPERTY, prior);
        }
    }

    private static void enclose(DmProject project) {
        for (double[] edge : new double[][]{{30, 30, 170, 30}, {170, 30, 170, 170},
                {170, 170, 30, 170}, {30, 170, 30, 30}}) {
            project.getWalls().add(DmProject.WallSegment.builder()
                    .x1(edge[0]).y1(edge[1]).x2(edge[2]).y2(edge[3]).build());
        }
    }

    private record Fixture(DungeonMasterMapToolApplication app, DmProject project, Canvas canvas, DmControlApi api) {
        void move(double x, double y) {
            canvas.getOnMouseMoved().handle(mouse(MouseEvent.MOUSE_MOVED, x, y, MouseButton.NONE, false));
        }
        void press(double x, double y, MouseButton button, boolean shift) {
            canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, x, y, button, shift));
        }

        void click(double x, double y, MouseButton button, boolean shift) {
            press(x, y, button, shift);
            canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, x, y, button, shift));
        }

        void drag(double x1, double y1, double x2, double y2, boolean shift) {
            press(x1, y1, MouseButton.PRIMARY, shift);
            canvas.getOnMouseDragged().handle(mouse(MouseEvent.MOUSE_DRAGGED, x2, y2, MouseButton.PRIMARY, shift));
            canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, x2, y2, MouseButton.PRIMARY, shift));
        }

        MouseEvent mouse(javafx.event.EventType<MouseEvent> type, double x, double y, MouseButton button, boolean shift) {
            return new MouseEvent(type, x, y, x, y, button, 1, shift, false, false, false,
                    button == MouseButton.PRIMARY, false, button == MouseButton.SECONDARY,
                    false, false, true, new PickResult(canvas, x, y));
        }
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object invoke(Object target, String name, Object... arguments) throws Exception {
        Method method = java.util.Arrays.stream(target.getClass().getDeclaredMethods())
                .filter(m -> m.getName().equals(name) && m.getParameterCount() == arguments.length).findFirst().orElseThrow();
        method.setAccessible(true);
        return method.invoke(target, arguments);
    }

    private static void onFx(CheckedAction action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> { action.run(); return null; });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }

    private interface CheckedAction { void run() throws Exception; }
}
