package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.DmProject;
import dmmt.model.Tuning;
import dmmt.remote.RemoteProjectDocument;
import dmmt.service.JsonMappers;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ActorEquipmentLightsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void aLinkedCatalogWeaponGrantsItsCatalogLight() throws Exception {
        // A weapon linked to an item (the test catalogs' Test Linked Lantern) holds a v2 tokenLight rule; the weapon row the item
        // adds takes it and lights the token with the step's settings. One linked weapon stands for every light-granting weapon.
        var items = TestCatalogs.read("items");
        var weapons = TestCatalogs.read("weapons");
        var step = TestCatalogs.entry("weapons", "test-linked-lantern").path("automation").path("rules").get(0).path("steps").get(0);
        var sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Test Linked Lantern","type":"gear","qty":1}],"activeWeapons":[],"carriedWeapons":[]}
                """);
        CatalogSheets.refresh(sheet, List.of(items, weapons));
        var weapon = (ObjectNode) sheet.path("carriedWeapons").get(0);
        assertTrue(weapon.path("automation").has("rules"));
        sheet.withArray("activeWeapons").add(weapon.deepCopy());
        sheet.withArray("carriedWeapons").removeAll();
        var token = DmProject.TokenInstance.builder().id("hero").x(10).y(20).build();
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        var light = token.getEquipmentLight();
        assertEquals(50 * step.path("rangeTiles").asDouble(), light.getRange());
        assertEquals(step.path("color").asText(), light.getColor());
        assertEquals(step.path("brightness").asDouble(), light.getIntensity());
        assertEquals(step.path("castsShadows").asBoolean(), light.isCastsShadows());
        assertEquals(DmProject.RevealMode.valueOf(step.path("revealMode").asText()), light.getRevealMode());
        assertEquals(step.path("flicker").asDouble(), light.getFlicker().getStrength());
        assertEquals(step.path("flickerSpeed").asDouble(), light.getFlicker().getSpeed());
    }

    @Test
    void equippedTorchesGrantPresetLightFollowMovementAndPreserveManualLight() throws Exception {
        var sheet = MAPPER.readTree("""
                {"activeWeapons":[{"name":"Torch","instanceId":"w1","automation":{"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[{"type":"tokenLight","preset":"torch"}]}]}}]}
                """);
        var manual = DmProject.LightSource.builder().id("manual").color("#FFFFFF").build();
        var token = DmProject.TokenInstance.builder().id("hero").x(10).y(20).light(manual).build();
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        assertFalse(ActorEquipmentLights.synchronize(token, sheet, 50));
        assertSame(manual, token.getLight());
        assertEquals(50 * Tuning.lightPreset("torch").rangeTiles().get(), token.getEquipmentLight().getRange());
        assertEquals(Tuning.lightPreset("torch").color().get(), token.getEquipmentLight().getColor());
        token.setX(70); token.setY(90);
        assertEquals(70, token.getEquipmentLight().getX());
        assertEquals(90, token.getEquipmentLight().getY());
        var second = DmProject.TokenInstance.builder().id("another-token").build();
        ActorEquipmentLights.synchronize(second, sheet, 50);
        assertNotEquals(token.getEquipmentLight().getId(), second.getEquipmentLight().getId());
        assertTrue(ActorEquipmentLights.synchronize(token, MAPPER.readTree("{\"activeWeapons\":[]}"), 50));
        assertNull(token.getEquipmentLight());
        assertSame(manual, token.getLight());
    }

    @Test
    void partialSettingsKeepPresetDefaultsAndRejectInvalidValuesWithoutChangingTheToken() throws Exception {
        var sheet = (ObjectNode) MAPPER.readTree("""
                {"activeWeapons":[{"name":"Torch","instanceId":"w1","automation":{"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[{"type":"tokenLight","preset":"torch","rangeTiles":9}]}]}}]}
                """);
        var token = DmProject.TokenInstance.builder().id("hero").build();
        ActorEquipmentLights.synchronize(token, sheet, 40);
        var light = token.getEquipmentLight();
        assertEquals(360, light.getRange());
        assertEquals(Tuning.lightPreset("torch").color().get(), light.getColor());
        assertEquals(Tuning.lightPreset("torch").flicker().get(), light.getFlicker().getStrength());
        // The settings are fields of the v2 tokenLight step (an invalid weapon grants no light, see below); the
        // settings check itself still rejects every invalid value.
        for (String invalid : List.of("null", "[]", "{\"rangeTiles\":\"9\"}", "{\"rangeTiles\":0}",
                "{\"rangeTiles\":1001}", "{\"brightness\":1.1}", "{\"flicker\":-1}", "{\"flickerSpeed\":0}",
                "{\"color\":\"orange\"}", "{\"castsShadows\":1}", "{\"revealMode\":\"sometimes\"}", "{\"radius\":9}"))
            assertThrows(IllegalArgumentException.class, () -> ActorEquipmentLights.validateSettings(MAPPER.readTree(invalid)), invalid);
        for (String valid : List.of("{}", "{\"rangeTiles\":0.5,\"brightness\":0,\"flicker\":0,\"flickerSpeed\":0.05}",
                "{\"rangeTiles\":1000,\"brightness\":1,\"flicker\":1,\"flickerSpeed\":20}",
                "{\"revealMode\":\"PERSISTENT\"}"))
            assertDoesNotThrow(() -> ActorEquipmentLights.validateSettings(MAPPER.readTree(valid)), valid);
    }

    @Test
    void equipmentLightsJoinEffectiveLightsAndSurviveMapAndRemoteSnapshots() throws Exception {
        var project = DmProject.builder().build();
        project.getTokenDefinitions().put("hero-art", DmProject.TokenDefinition.builder().id("hero-art").build());
        var token = DmProject.TokenInstance.builder().id("hero").definitionId("hero-art").x(30).y(40).build();
        ActorEquipmentLights.synchronize(token, MAPPER.readTree("""
                {"activeWeapons":[{"name":"Torch","instanceId":"w1","automation":{"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[
                  {"type":"tokenLight","preset":"torch","rangeTiles":8,"color":"#112233","brightness":0.5,"flicker":0,"castsShadows":false,
                   "revealMode":"NONE"}]}]}}]}
                """), 50);
        project.getTokens().add(token);
        assertEquals(1, project.effectiveLights().size());
        var mapper = JsonMappers.create();
        var restored = mapper.readValue(mapper.writeValueAsString(project), DmProject.class);
        assertEquals(project.effectiveLights(), restored.effectiveLights());
        var remote = RemoteProjectDocument.capture(project).materialize(project.getViews().getDmCamera());
        assertEquals(project.effectiveLights(), remote.effectiveLights());
        assertTrue(ActorEquipmentLights.synchronize(token, null, 50));
        assertTrue(project.effectiveLights().isEmpty());
    }

    @Test
    void ownerOnlyComesFromTheStepAndOnlyAnOverrideThatSetsItChangesIt() throws Exception {
        var sheet = MAPPER.readTree("""
                {"activeWeapons":[{"name":"Hidden Torch","instanceId":"w1","automation":{"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[{"type":"tokenLight","preset":"torch","ownerOnly":true}]}]}}]}
                """);
        var token = DmProject.TokenInstance.builder().id("hero").build();
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        assertTrue(token.getEquipmentLight().isOwnerOnly());
        assertEquals(Boolean.TRUE, Campaign.ActorLightSettings.from(token.getEquipmentLight(), 50).ownerOnly());

        // An override saved before the field existed (ownerOnly null) keeps the weapon's value; an explicit one replaces it.
        var legacy = MAPPER.readValue("""
                {"rangeTiles":3,"color":"#FFFFFF","brightness":1,"enabled":true,"castsShadows":true,"revealMode":"WHILE_LIT","flicker":0,"flickerSpeed":1}
                """, Campaign.ActorLightSettings.class);
        assertNull(legacy.ownerOnly());
        ActorEquipmentLights.synchronize(token, sheet, 50, legacy);
        assertTrue(token.getEquipmentLight().isOwnerOnly());
        ActorEquipmentLights.synchronize(token, sheet, 50, new Campaign.ActorLightSettings(3, "#FFFFFF", 1, true, true,
                DmProject.RevealMode.WHILE_LIT, 0, 1, false));
        assertFalse(token.getEquipmentLight().isOwnerOnly());

        assertThrows(IllegalArgumentException.class,
                () -> ActorEquipmentLights.validateSettings(MAPPER.readTree("{\"ownerOnly\":\"yes\"}")));
    }

    @Test
    void characterOverridesFollowEveryRepresentationAndRequireEquippedLightGrantingEquipment() throws Exception {
        var settings = new Campaign.ActorLightSettings(12.5, "#A8C8FF", 0.4, false, false,
                DmProject.RevealMode.NONE, 0, 1.4);
        var sheet = MAPPER.readTree("""
                {"activeWeapons":[{"name":"Torch","instanceId":"w1","automation":{"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[{"type":"tokenLight","preset":"torch","rangeTiles":6}]}]}}]}
                """);
        var manual = DmProject.LightSource.builder().id("manual").build();
        var first = DmProject.TokenInstance.builder().id("first").x(10).y(20).light(manual).build();
        var second = DmProject.TokenInstance.builder().id("second").build();
        ActorEquipmentLights.synchronize(first, sheet, 50, settings);
        ActorEquipmentLights.synchronize(second, sheet, 100, settings);
        assertEquals(625, first.getEquipmentLight().getRange());
        assertEquals(1250, second.getEquipmentLight().getRange());
        assertEquals(settings, Campaign.ActorLightSettings.from(first.getEquipmentLight(), 50));
        assertEquals(settings, Campaign.ActorLightSettings.from(second.getEquipmentLight(), 100));
        first.setX(70);
        assertEquals(70, first.getEquipmentLight().getX());
        assertSame(manual, first.getLight());
        assertFalse(ActorEquipmentLights.synchronize(first, sheet, 50, settings));
        ActorEquipmentLights.synchronize(first, MAPPER.readTree("{\"activeWeapons\":[]}"), 50, settings);
        assertNull(first.getEquipmentLight());
        ActorEquipmentLights.synchronize(first, sheet, 50, settings);
        assertEquals(settings, Campaign.ActorLightSettings.from(first.getEquipmentLight(), 50));
        ActorEquipmentLights.synchronize(first, sheet, 50, null);
        assertEquals(300, first.getEquipmentLight().getRange());
        assertTrue(first.getEquipmentLight().isEnabled());
        assertSame(manual, first.getLight());
    }

    private static com.fasterxml.jackson.databind.JsonNode tokenFixture() throws Exception {
        try (var in = ActorEquipmentLightsTest.class.getResourceAsStream("/daggerheart/automation-v2/token-light-and-movement.json")) {
            return MAPPER.readTree(in);
        }
    }

    private static DmProject.LightSource light(com.fasterxml.jackson.databind.JsonNode automation) throws Exception {
        var sheet = MAPPER.createObjectNode();
        sheet.putArray("activeWeapons").addObject().put("name", "Torch").set("automation", automation);
        var token = DmProject.TokenInstance.builder().id("hero").x(10).y(20).build();
        ActorEquipmentLights.synchronize(token, sheet, 50);
        return token.getEquipmentLight();
    }

    @Test
    void weaponLightRulesGiveTheirLightAndLegacyWeaponsNone() throws Exception {
        // The host does not read a leftover version-1 weapon's light keys; the weapons with a tokenLight rule give their light.
        for (var item : tokenFixture().path("lights")) {
            assertNull(light(item.path("v1")), item.path("name").asText());
            assertNotNull(light(item.path("v2")), item.path("name").asText());
        }
        var every = light(tokenFixture().path("lights").get(1).path("v2"));
        assertEquals(300, every.getRange());
        assertEquals("#FFB35C", every.getColor());
        assertFalse(every.isCastsShadows());
        assertEquals(DmProject.RevealMode.PERSISTENT, every.getRevealMode());
        assertEquals(0.22, every.getFlicker().getStrength());
        assertEquals(1.4, every.getFlicker().getSpeed());
        assertTrue(light(tokenFixture().path("lights").get(2).path("v2")).getFlicker().isEnabled() == false);
    }

    @Test
    void theFirstLightGrantingActiveWeaponWinsAcrossVersionsAndPlainWeaponsAreSkipped() throws Exception {
        var v1 = tokenFixture().path("lights").get(0).path("v1");
        var v2 = tokenFixture().path("lights").get(2).path("v2");
        var token = DmProject.TokenInstance.builder().id("hero").x(1).y(2).build();
        var sheet = MAPPER.createObjectNode();
        var weapons = sheet.putArray("activeWeapons");
        weapons.addObject().put("name", "Sword");
        weapons.addObject().put("name", "Plain").putObject("automation");
        weapons.addObject().put("name", "Wand").set("automation", MAPPER.readTree(
                "{\"rules\":[{\"id\":\"use\",\"label\":\"Use\",\"trigger\":{\"type\":\"action\"},\"steps\":[{\"type\":\"report\",\"text\":\"Used.\"}]}]}"));
        weapons.addObject().put("name", "Lantern").set("automation", v2);
        weapons.addObject().put("name", "Torch").set("automation", v1);
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        assertEquals(450, token.getEquipmentLight().getRange(), "the weapon with the light rule is first and wins");
        ((ObjectNode) weapons.get(3)).set("automation", v1.deepCopy());
        ((ObjectNode) weapons.get(4)).set("automation", v2.deepCopy());
        ActorEquipmentLights.synchronize(token, sheet, 50);
        assertEquals(450, token.getEquipmentLight().getRange(), "a legacy weapon grants no light, so the later weapon with the rule wins");
    }

    @Test
    void anInvalidWeaponRuleNeverStopsPublishingAndGrantsNoLight() throws Exception {
        var withLight = MAPPER.readTree("""
                {"rules":[{"id":"light","trigger":{"type":"passive"},"steps":[{"type":"tokenLight","preset":"torch","rangeTiles":2000}]}]}
                """);
        var conditional = MAPPER.readTree("""
                {"rules":[{"id":"light","trigger":{"type":"passive"},"condition":{"expr":"true"},"steps":[{"type":"tokenLight","preset":"torch"}]}]}
                """);
        var withoutLight = MAPPER.readTree("""
                {"rules":[{"id":"x","trigger":{"type":"passive"},"steps":[{"type":"modify","stat":"bogus","value":1}]}]}
                """);
        for (var invalid : List.of(withLight, conditional, withoutLight)) assertNull(light(invalid));
        // A later valid weapon still lights the token past invalid ones.
        var sheet = MAPPER.createObjectNode();
        var weapons = sheet.putArray("activeWeapons");
        weapons.addObject().put("name", "Bad").set("automation", withoutLight);
        weapons.addObject().put("name", "BadLight").set("automation", withLight);
        weapons.addObject().put("name", "Torch").set("automation", tokenFixture().path("lights").get(0).path("v2"));
        var token = DmProject.TokenInstance.builder().id("hero").x(1).y(2).build();
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        assertNotNull(token.getEquipmentLight());
    }
}
