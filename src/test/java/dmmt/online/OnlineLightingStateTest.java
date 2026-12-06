package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.lighting.TimeOfDayPreset;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.render.PerformanceMode;
import dmmt.service.FogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class OnlineLightingStateTest {
    @TempDir
    Path temp;

    @AfterEach
    void resetTuning() {
        Tuning.reset();
    }

    @Test
    void publishesConfiguredEquipmentLightValuesIncludingWallBlocking() throws Exception {
        var project = new DmProject();
        var token = DmProject.TokenInstance.builder().id("hero").build();
        ActorEquipmentLights.synchronize(token, new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                {"activeWeapons":[{"automation":{"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[{"type":"tokenLight","preset":"torch",
                  "rangeTiles":12,"brightness":0.65,"color":"#112233","flicker":0.3,"flickerSpeed":2,
                  "castsShadows":false,"revealMode":"NONE"}]}]}}]}
                """), 50);
        project.getTokens().add(token);
        var state = new OnlineStateBuilder(file -> null).build(project,
                new OnlineStateBuilder.Context("map", "level", "Map", null, 0, false, false), null,
                new AssetRegistry(temp.resolve("cache"), 2048, null), List.of());
        var light = state.path("lights").get(0);
        assertEquals("equipment-torch-hero", light.path("id").asText());
        assertEquals(600, light.path("range").asDouble());
        assertEquals(0.65, light.path("brightness").asDouble());
        assertEquals("#112233", light.path("color").asText());
        assertEquals(false, light.path("castsShadows").asBoolean());
        assertEquals("NONE", light.path("revealMode").asText());
        assertEquals(0.3, light.path("flicker").path("strength").asDouble());
        assertEquals(2, light.path("flicker").path("speed").asDouble());
    }

    @Test
    void publishesOwnerOnlyOnlyForOwnerOnlyLights() {
        var project = new DmProject();
        project.getLighting().getLights().add(DmProject.LightSource.builder().id("lamp").build());
        project.getTokens().add(DmProject.TokenInstance.builder().id("hero")
                .light(DmProject.LightSource.builder().id(DmProject.tokenLightId("hero")).ownerOnly(true).build()).build());
        var state = new OnlineStateBuilder(file -> null).build(project,
                new OnlineStateBuilder.Context("map", "level", "Map", null, 0, false, false), null,
                new AssetRegistry(temp.resolve("cache"), 2048, null), List.of());
        assertTrue(state.path("lights").get(0).path("ownerOnly").isMissingNode());
        assertTrue(state.path("lights").get(1).path("ownerOnly").asBoolean());
    }

    @Test
    void publishesConfiguredActorSightInView() {
        var builder = new OnlineStateBuilder(file -> null);
        var project = new DmProject();
        var context = new OnlineStateBuilder.Context("map", "level", "Map", null, 0, false, false);
        var assets = new AssetRegistry(temp.resolve("cache"), 2048, null);
        assertEquals(40, builder.build(project, context, null, assets, List.of()).path("view").path("actorSightTiles").asInt());
        Tuning.apply(key -> key.equals("fog.actorSightTiles") ? "12" : null);
        assertEquals(12, builder.build(project, context, null, assets, List.of()).path("view").path("actorSightTiles").asInt());
    }

    @Test
    void recoloringTexturedDrawingPublishesNewColoredPixelsAndAssetUrl() throws Exception {
        var project = new DmProject();
        var shape = DmProject.OverlayShape.builder().id("colored").type("rect").texture("fire")
                .color("#ff0000").width(50).height(50).build();
        project.getOverlays().add(shape);
        var builder = new OnlineStateBuilder(file -> null);
        var context = new OnlineStateBuilder.Context("map", "level", "Map", null, 0, false, false);
        var assets = new AssetRegistry(temp.resolve("cache"), 2048, null);
        var first = builder.build(project, context, null, assets, List.of()).path("overlays").get(0);
        String firstUrl = first.path("tile").asText();
        assertTrue(firstUrl.startsWith("/a/"));
        var firstImage = javax.imageio.ImageIO.read(assets.resolve(firstUrl.substring(3)).file().toFile());
        shape.setColor("#0000ff");
        var second = builder.build(project, context, null, assets, List.of()).path("overlays").get(0);
        String secondUrl = second.path("tile").asText();
        assertEquals("#0000ff", second.path("color").asText());
        assertNotEquals(firstUrl, secondUrl);
        var secondImage = javax.imageio.ImageIO.read(assets.resolve(secondUrl.substring(3)).file().toFile());
        int[] firstPixels = firstImage.getRGB(0, 0, firstImage.getWidth(), firstImage.getHeight(), null, 0, firstImage.getWidth());
        int[] secondPixels = secondImage.getRGB(0, 0, secondImage.getWidth(), secondImage.getHeight(), null, 0, secondImage.getWidth());
        assertTrue(java.util.stream.IntStream.range(0, firstPixels.length).anyMatch(i -> firstPixels[i] != secondPixels[i]));
        assertEquals(secondUrl, builder.build(project, context, null, assets, List.of())
                .path("overlays").get(0).path("tile").asText());
    }

    @Test
    void exportsDmTintScalingWithoutReducingPlayerAmbientDarkness() {
        DmProject project = new DmProject();
        project.getLighting().setTimeOfDayPreset("NIGHT");
        project.getLighting().setLightTint(0.08);
        OnlineStateBuilder builder = new OnlineStateBuilder(file -> null);
        OnlineStateBuilder.Context context = new OnlineStateBuilder.Context("map", "level", "Map", null, 0, false, false);
        AssetRegistry assets = new AssetRegistry(temp.resolve("cache"), 2048, null);

        var lighting = builder.build(project, context, null, assets, List.of()).path("lighting");
        assertEquals(0.08, lighting.path("lightTint").asDouble(), 1e-12);
        assertEquals(Tuning.DM_DARKNESS_FACTOR.get(), lighting.path("tintDarknessFactor").asDouble(), 1e-12);
        assertEquals(1 - TimeOfDayPreset.NIGHT.darkness(), lighting.path("ambient").asDouble(), 1e-12);
        assertEquals("NIGHT", lighting.path("timeOfDay").asText());

        project.getLighting().setTimeOfDayPreset("DAY");
        lighting = builder.build(project, context, null, assets, List.of()).path("lighting");
        assertEquals(1 - TimeOfDayPreset.DAY.darkness(), lighting.path("ambient").asDouble(), 1e-12);
        assertEquals("DAY", lighting.path("timeOfDay").asText());
        assertEquals(0.08, lighting.path("lightTint").asDouble(), 1e-12);
    }

    @Test
    void exportsDefaultDuskAndNightLightingIncludingIndoorRooms() {
        Tuning.reset();
        PerformanceMode.setEnabled(false);
        DmProject project = new DmProject();
        project.getImageLayers().add(DmProject.ImageLayer.builder().width(1000).height(1000).build());
        for (double[] wall : new double[][]{
                {200, 200, 800, 200}, {800, 200, 800, 800},
                {800, 800, 200, 800}, {200, 800, 200, 200}}) {
            project.getWalls().add(DmProject.WallSegment.builder()
                    .x1(wall[0]).y1(wall[1]).x2(wall[2]).y2(wall[3]).build());
        }
        new FogService().ensureMask(project);
        OnlineStateBuilder builder = new OnlineStateBuilder(file -> null);
        OnlineStateBuilder.Context context = new OnlineStateBuilder.Context("map", "level", "Map", null, 0, false, false);
        AssetRegistry assets = new AssetRegistry(temp.resolve("cache"), 2048, null);

        project.getLighting().setTimeOfDayPreset("DUSK");
        var dusk = builder.build(project, context, null, assets, List.of());
        assertEquals(0.3, dusk.path("lighting").path("ambient").asDouble(), 1e-12);
        assertTint(dusk.path("lighting").path("tint"), 0.5, 0.2, 0.5);
        assertTrue(dusk.path("indoor").path("lighting").asBoolean());
        assertEquals(1, dusk.path("indoor").path("nightDarkness").asDouble(), 1e-12);
        assertTint(dusk.path("indoor").path("night"), 0.01, 0.02, 0.2);

        project.getLighting().setTimeOfDayPreset("NIGHT");
        var night = builder.build(project, context, null, assets, List.of());
        assertEquals(0, night.path("lighting").path("ambient").asDouble(), 1e-12);
        assertTint(night.path("lighting").path("tint"), 0.01, 0.02, 0.2);
        assertEquals(1, night.path("indoor").path("nightDarkness").asDouble(), 1e-12);
        assertTint(night.path("indoor").path("night"), 0.01, 0.02, 0.2);

        project.getLighting().putAmbientBrightness("NIGHT", 0.25);
        night = builder.build(project, context, null, assets, List.of());
        assertEquals(0.25, night.path("lighting").path("ambient").asDouble(), 1e-12);
        assertEquals(0.75, night.path("indoor").path("nightDarkness").asDouble(), 1e-12);
    }

    private static void assertTint(JsonNode tint, double red, double green, double blue) {
        assertEquals(3, tint.size());
        assertEquals(red, tint.get(0).asDouble(), 1e-12);
        assertEquals(green, tint.get(1).asDouble(), 1e-12);
        assertEquals(blue, tint.get(2).asDouble(), 1e-12);
    }

    @Test
    void exportsAllDmTexturesAndDrawingOwnershipWithoutHiddenShapes() {
        DmProject project = new DmProject();
        project.getOverlays().add(DmProject.OverlayShape.builder().id("owned").type("rect")
                .ownerId("alice").ownerCampaignId("campaign").width(50).height(50).build());
        project.getOverlays().add(DmProject.OverlayShape.builder().id("hidden").playerVisible(false).build());
        var state = new OnlineStateBuilder(file -> null).build(project,
                new OnlineStateBuilder.Context("map", "level", "Map", null, 0, false, false), null,
                new AssetRegistry(temp.resolve("cache"), 2048, null), List.of());
        var textures = state.path("effectTextures");
        assertEquals(dmmt.render.OverlayTextures.KINDS.size(), textures.size());
        for (int i = 0; i < textures.size(); i++) {
            String kind = dmmt.render.OverlayTextures.KINDS.get(i);
            assertEquals(kind, textures.get(i).path("id").asText());
            assertEquals(dmmt.render.OverlayTextures.label(kind), textures.get(i).path("label").asText());
            assertTrue(textures.get(i).has("emits"));
        }
        assertEquals(Tuning.PEN_WIDTH_CELLS.get(), state.path("penWidthCells").asDouble());
        assertEquals(1, state.path("overlays").size());
        assertEquals("alice", state.path("overlays").get(0).path("ownerId").asText());
        assertEquals("campaign", state.path("overlays").get(0).path("ownerCampaignId").asText());
    }
}
