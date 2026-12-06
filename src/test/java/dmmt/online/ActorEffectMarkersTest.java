package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The token markers of stored effects: tokenAppearance (size) and tokenLight. */
class ActorEffectMarkersTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** A stored effect instance whose one passive rule holds {@code steps}. */
    private static ObjectNode effect(String name, String steps) throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"id":"%s","key":"%s","name":"%s","kind":"buff","until":"longRest","source":"Test",
                 "automation":{"rules":[{"id":"marker","trigger":{"type":"passive"},"steps":%s}]}}
                """.formatted(name, name, name, steps));
    }

    private static ObjectNode sheet(JsonNode... effects) {
        var sheet = MAPPER.createObjectNode();
        var list = sheet.putArray("effects");
        for (JsonNode effect : effects) list.add(effect);
        return sheet;
    }

    @Test
    void sizeMultipliersOfEffectsMultiplyAndStayInBounds() throws Exception {
        var grow = effect("Grow", "[{\"type\":\"tokenAppearance\",\"sizeMultiplier\":2}]");
        var shrink = effect("Shrink", "[{\"type\":\"tokenAppearance\",\"sizeMultiplier\":0.5}]");
        var huge = effect("Huge", "[{\"type\":\"tokenAppearance\",\"sizeMultiplier\":4}]");
        assertEquals(1, ActorEffectMarkers.sizeMultiplier(null));
        assertEquals(1, ActorEffectMarkers.sizeMultiplier(sheet()));
        assertEquals(2, ActorEffectMarkers.sizeMultiplier(sheet(grow)));
        assertEquals(1, ActorEffectMarkers.sizeMultiplier(sheet(grow, shrink)));
        assertEquals(ActorEffectMarkers.MAX_SIZE_MULTIPLIER, ActorEffectMarkers.sizeMultiplier(sheet(grow, huge)));
    }

    @Test
    void theTokenKeepsItsOwnSizeAndDrawsTheScaledOne() throws Exception {
        var token = DmProject.TokenInstance.builder().id("hero").sizeTiles(1.5).build();
        assertEquals(1.5, token.effectiveSizeTiles());
        assertTrue(ActorEffectMarkers.synchronizeSize(token, sheet(effect("Grow", "[{\"type\":\"tokenAppearance\",\"sizeMultiplier\":2}]"))));
        assertFalse(ActorEffectMarkers.synchronizeSize(token, sheet(effect("Grow", "[{\"type\":\"tokenAppearance\",\"sizeMultiplier\":2}]"))));
        assertEquals(1.5, token.getSizeTiles());
        assertEquals(3, token.effectiveSizeTiles());
        assertTrue(ActorEffectMarkers.synchronizeSize(token, sheet()));
        assertNull(token.getSizeMultiplier());
        assertEquals(1.5, token.effectiveSizeTiles());
    }

    @Test
    void anInvalidMarkerIsIgnored() throws Exception {
        var conditional = (ObjectNode) MAPPER.readTree("""
                {"id":"x","key":"X","name":"X","kind":"buff","until":"longRest","source":"Test",
                 "automation":{"rules":[{"id":"marker","trigger":{"type":"passive"},"condition":{"expr":"true"},
                   "steps":[{"type":"tokenAppearance","sizeMultiplier":2}]}]}}
                """);
        var outOfRange = effect("Big", "[{\"type\":\"tokenAppearance\",\"sizeMultiplier\":10}]");
        assertEquals(1, ActorEffectMarkers.sizeMultiplier(sheet(conditional, outOfRange)));
    }

    @Test
    void anEffectLightLightsTheTokenAndTheFarthestLightWins() throws Exception {
        var glow = effect("Glow", "[{\"type\":\"tokenLight\",\"preset\":\"torch\",\"rangeTiles\":12,\"color\":\"#4FA8FF\"}]");
        var token = DmProject.TokenInstance.builder().id("hero").build();
        assertTrue(ActorEquipmentLights.synchronize(token, sheet(glow), 50));
        assertEquals(600, token.getEquipmentLight().getRange());
        assertEquals("#4FA8FF", token.getEquipmentLight().getColor());

        var withTorch = sheet(glow);
        withTorch.putArray("activeWeapons").addObject().put("name", "Torch").set("automation", MAPPER.readTree(
                "{\"rules\":[{\"id\":\"light\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"tokenLight\",\"preset\":\"torch\",\"rangeTiles\":4}]}]}"));
        ActorEquipmentLights.synchronize(token, withTorch, 50);
        assertEquals(600, token.getEquipmentLight().getRange(), "the effect light reaches farther than the torch");
        ((ObjectNode) withTorch.path("effects").get(0).path("automation").path("rules").get(0).path("steps").get(0)).put("rangeTiles", 2);
        ActorEquipmentLights.synchronize(token, withTorch, 50);
        assertEquals(200, token.getEquipmentLight().getRange(), "now the torch reaches farther");
        // An effect light without a range has the preset's.
        ActorEquipmentLights.synchronize(token, sheet(effect("Plain", "[{\"type\":\"tokenLight\",\"preset\":\"torch\"}]")), 50);
        assertEquals(50 * Tuning.lightPreset("torch").rangeTiles().get(), token.getEquipmentLight().getRange());
        assertTrue(ActorEquipmentLights.synchronize(token, sheet(), 50));
        assertNull(token.getEquipmentLight());
    }

    @Test
    void publishedTokensCarryTheScaledSize(@TempDir Path temp) throws Exception {
        var campaign = new Campaign();
        campaign.setName("c");
        campaign.getPlayers().add(Campaign.Player.builder().id("p1").name("Ann").build());
        campaign.getActors().add(Campaign.Actor.builder().id("a1").name("Hero").ownerId("p1").build());
        var project = new DmProject();
        var token = DmProject.TokenInstance.builder().id("t").definitionId("d").sizeTiles(1).playerVisible(true)
                .actorId("a1").campaignId(campaign.getId()).build();
        project.getTokens().add(token);
        var sheet = sheet(effect("Small", "[{\"type\":\"tokenAppearance\",\"sizeMultiplier\":0.5}]"));
        ActorEffectMarkers.synchronizeSize(token, sheet);
        var builder = new OnlineStateBuilder(file -> null);
        var context = new OnlineStateBuilder.Context("m", "level", "", null, 0, false, false);
        var assets = new AssetRegistry(temp.resolve("cache"), 2048, null);
        var published = builder.build(project, context, campaign, assets, List.of(), Map.of("a1", sheet)).path("tokens").get(0);
        assertEquals(0.5, published.path("sizeTiles").asDouble());
    }
}
