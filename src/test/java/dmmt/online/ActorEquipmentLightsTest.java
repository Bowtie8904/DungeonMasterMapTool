package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import dmmt.model.DmProject;
import dmmt.remote.RemoteProjectDocument;
import dmmt.service.JsonMappers;
import dmmt.service.Tuning;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActorEquipmentLightsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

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
    void equipmentLightsJoinEffectiveLightsAndSurviveMapAndRemoteSnapshots() throws Exception {
        var project = DmProject.builder().build();
        project.getTokenDefinitions().put("hero-art", DmProject.TokenDefinition.builder().id("hero-art").build());
        var token = DmProject.TokenInstance.builder().id("hero").definitionId("hero-art").x(30).y(40).build();
        ActorEquipmentLights.synchronize(token, MAPPER.readTree("""
                {"activeWeapons":[{"automation":{"tokenLight":"torch"}}]}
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
}
