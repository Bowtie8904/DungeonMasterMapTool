package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.DmProject;
import dmmt.remote.RemoteProjectDocument;
import dmmt.service.JsonMappers;
import dmmt.service.Tuning;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ActorEquipmentLightsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void theLiveV2TorchGrantsTheSameCatalogLight() throws Exception {
        // Since R3 the maintained Torch weapon is a v2 tokenLight rule; a new torch row takes it and lights the token as before.
        var items = (ObjectNode) MAPPER.readTree(Path.of("dmmap-daggerheart", "items.json").toFile());
        var weapons = (ObjectNode) MAPPER.readTree(Path.of("dmmap-daggerheart", "weapons.json").toFile());
        var sheet = (ObjectNode) MAPPER.readTree("""
                {"inventory":[{"name":"Torch","type":"gear","qty":1}],"activeWeapons":[],"carriedWeapons":[]}
                """);
        CatalogSheets.refresh(sheet, List.of(items, weapons));
        var weapon = (ObjectNode) sheet.path("carriedWeapons").get(0);
        assertTrue(weapon.path("automation").has("rules"));
        sheet.withArray("activeWeapons").add(weapon.deepCopy());
        sheet.withArray("carriedWeapons").removeAll();
        var token = DmProject.TokenInstance.builder().id("hero").x(10).y(20).build();
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        var light = token.getEquipmentLight();
        assertEquals(300, light.getRange());
        assertEquals("#FFB35C", light.getColor());
        assertEquals(1, light.getIntensity());
        assertTrue(light.isCastsShadows());
        assertEquals(DmProject.RevealMode.WHILE_LIT, light.getRevealMode());
        assertEquals(0.22, light.getFlicker().getStrength());
        assertEquals(1.4, light.getFlicker().getSpeed());
    }

    @Test
    void equippedTorchesGrantPresetLightFollowMovementAndPreserveManualLight() throws Exception {
        var sheet = MAPPER.readTree("""
                {"activeWeapons":[{"automation":{"tokenLight":"torch"}}]}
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
    void catalogLightSettingsRepairLegacyTorchesAndRefreshExistingEquippedLights() throws Exception {
        // The v1 Torch (R3 rewrote the maintained one as v2; PairedEquipmentTest covers the v2 light rule).
        var items = V1Catalogs.catalog("items.json");
        var weapons = V1Catalogs.catalog("weapons.json");
        var files = List.of(items, weapons);
        var sheet = (ObjectNode) MAPPER.readTree("""
                {"activeWeapons":[{"name":"Torch","automation":{"tokenLight":"torch"}}],
                 "carriedWeapons":[],"inventory":[]}
                """);
        CatalogSheets.refresh(sheet, files);
        var token = DmProject.TokenInstance.builder().id("hero").x(10).y(20).build();
        ActorEquipmentLights.synchronize(token, sheet, 50);
        var original = token.getEquipmentLight();
        assertEquals(300, original.getRange());
        assertEquals("#FFB35C", original.getColor());
        assertEquals(1, original.getIntensity());
        assertTrue(original.isCastsShadows());
        assertEquals(DmProject.RevealMode.WHILE_LIT, original.getRevealMode());
        assertTrue(original.getFlicker().isEnabled());
        assertEquals(0.22, original.getFlicker().getStrength());
        assertEquals(1.4, original.getFlicker().getSpeed());

        var settings = (ObjectNode) weapons.path("entries").get(0).path("automation").path("tokenLightSettings");
        settings.put("rangeTiles", 12.5).put("color", "#CFE4FF").put("brightness", 0.65)
                .put("flicker", 0).put("flickerSpeed", 2.6).put("castsShadows", false).put("revealMode", "NONE");
        CatalogSheets.refresh(sheet, files);
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        var changed = token.getEquipmentLight();
        assertEquals(original.getId(), changed.getId());
        assertEquals(625, changed.getRange());
        assertEquals("#CFE4FF", changed.getColor());
        assertEquals(0.65, changed.getIntensity());
        assertFalse(changed.isCastsShadows());
        assertEquals(DmProject.RevealMode.NONE, changed.getRevealMode());
        assertFalse(changed.getFlicker().isEnabled());
        assertEquals(0, changed.getFlicker().getStrength());
        assertEquals(2.6, changed.getFlicker().getSpeed());
        assertFalse(ActorEquipmentLights.synchronize(token, sheet, 50));
    }

    @Test
    void partialSettingsKeepPresetDefaultsAndRejectInvalidValuesWithoutChangingTheToken() throws Exception {
        var sheet = (ObjectNode) MAPPER.readTree("""
                {"activeWeapons":[{"automation":{"tokenLight":"torch","tokenLightSettings":{"rangeTiles":9}}}]}
                """);
        var token = DmProject.TokenInstance.builder().id("hero").build();
        ActorEquipmentLights.synchronize(token, sheet, 40);
        var light = token.getEquipmentLight();
        assertEquals(360, light.getRange());
        assertEquals(Tuning.lightPreset("torch").color().get(), light.getColor());
        assertEquals(Tuning.lightPreset("torch").flicker().get(), light.getFlicker().getStrength());
        var automation = (ObjectNode) sheet.path("activeWeapons").get(0).path("automation");
        for (String invalid : List.of("null", "[]", "{\"rangeTiles\":\"9\"}", "{\"rangeTiles\":0}",
                "{\"rangeTiles\":1001}", "{\"brightness\":1.1}", "{\"flicker\":-1}", "{\"flickerSpeed\":0}",
                "{\"color\":\"orange\"}", "{\"castsShadows\":1}", "{\"revealMode\":\"sometimes\"}", "{\"radius\":9}")) {
            automation.set("tokenLightSettings", MAPPER.readTree(invalid));
            assertThrows(IllegalArgumentException.class, () -> ActorEquipmentLights.synchronize(token, sheet, 40), invalid);
            assertSame(light, token.getEquipmentLight());
        }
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
                {"activeWeapons":[{"automation":{"tokenLight":"torch","tokenLightSettings":{
                  "rangeTiles":8,"color":"#112233","brightness":0.5,"flicker":0,"castsShadows":false,"revealMode":"NONE"}}}]}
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
    void characterOverridesFollowEveryRepresentationAndRequireEquippedLightGrantingEquipment() throws Exception {
        var settings = new Campaign.ActorLightSettings(12.5, "#A8C8FF", 0.4, false, false,
                DmProject.RevealMode.NONE, 0, 1.4);
        var sheet = MAPPER.readTree("""
                {"activeWeapons":[{"automation":{"tokenLight":"torch","tokenLightSettings":{"rangeTiles":6}}}]}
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

    private static com.fasterxml.jackson.databind.JsonNode g3fFixture() throws Exception {
        try (var in = ActorEquipmentLightsTest.class.getResourceAsStream("/daggerheart/automation-v2/g3f-token-parity.json")) {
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
    void v1AndConvertedV2WeaponsGiveTheSameLight() throws Exception {
        for (var item : g3fFixture().path("lights")) {
            var expected = light(item.path("v1"));
            assertNotNull(expected, item.path("name").asText());
            assertEquals(expected, light(item.path("v2")), item.path("name").asText());
        }
        var every = light(g3fFixture().path("lights").get(1).path("v2"));
        assertEquals(300, every.getRange());
        assertEquals("#FFB35C", every.getColor());
        assertFalse(every.isCastsShadows());
        assertEquals(DmProject.RevealMode.PERSISTENT, every.getRevealMode());
        assertEquals(0.22, every.getFlicker().getStrength());
        assertEquals(1.4, every.getFlicker().getSpeed());
        assertTrue(light(g3fFixture().path("lights").get(2).path("v2")).getFlicker().isEnabled() == false);
    }

    @Test
    void theFirstLightGrantingActiveWeaponWinsAcrossVersionsAndPlainWeaponsAreSkipped() throws Exception {
        var v1 = g3fFixture().path("lights").get(0).path("v1");
        var v2 = g3fFixture().path("lights").get(2).path("v2");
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
        assertEquals(450, token.getEquipmentLight().getRange(), "the v2 weapon is first and wins");
        ((ObjectNode) weapons.get(3)).set("automation", v1.deepCopy());
        ((ObjectNode) weapons.get(4)).set("automation", v2.deepCopy());
        ActorEquipmentLights.synchronize(token, sheet, 50);
        assertEquals(50 * Tuning.lightPreset("torch").rangeTiles().get(), token.getEquipmentLight().getRange(),
                "the v1 weapon is first and wins");
    }

    @Test
    void anInvalidV2WeaponNeverStopsPublishingAndGrantsNoLight() throws Exception {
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
        weapons.addObject().put("name", "Torch").set("automation", g3fFixture().path("lights").get(0).path("v1"));
        var token = DmProject.TokenInstance.builder().id("hero").x(1).y(2).build();
        assertTrue(ActorEquipmentLights.synchronize(token, sheet, 50));
        assertNotNull(token.getEquipmentLight());
    }
}
