package dmmt.online;

import dmmt.model.DmProject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MoveValidatorTest {
    @Test
    void publishesMovementPolicyUsingTheHostsSheetRules(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp)
            throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var sheet = mapper.readTree("""
                {"hp":{"on":3,"slots":6},"effects":[
                  {"spectralHp":3,"phaseMovement":true},{"blocksMovement":true}]}
                """);
        var before = sheet.deepCopy();
        Campaign campaign = campaign();
        DmProject project = new DmProject();
        project.getTokens().add(token(campaign, true));
        project.getTokens().add(DmProject.TokenInstance.builder().id("ordinary").definitionId("d").playerVisible(true).build());
        project.getTokens().add(DmProject.TokenInstance.builder().id("hidden").definitionId("d").playerVisible(false).build());
        var builder = new OnlineStateBuilder(file -> null);
        var context = new OnlineStateBuilder.Context("m", "level", "", null, 0, false, false);
        var assets = new AssetRegistry(temp.resolve("cache"), 2048, null);
        var state = builder.build(project, context, campaign, assets, List.of(), java.util.Map.of("a1", sheet));
        assertEquals(2, state.path("tokens").size());
        var actorToken = state.path("tokens").get(0);
        assertTrue(actorToken.path("phaseMovement").asBoolean());
        assertEquals(MoveValidator.movementBlockReason(sheet), actorToken.path("movementBlocked").asText());
        assertFalse(state.path("tokens").get(1).path("phaseMovement").asBoolean());
        assertFalse(state.path("tokens").get(1).has("movementBlocked"));
        assertEquals(before, sheet, "Publishing must not mutate saved sheets");

        ((com.fasterxml.jackson.databind.node.ObjectNode) sheet.path("hp")).put("on", 2);
        assertFalse(MoveValidator.phaseMovement(sheet), "Taking damage expires spectral passage");
        assertFalse(builder.build(project, context, campaign, assets, List.of(), java.util.Map.of("a1", sheet))
                .path("tokens").get(0).path("phaseMovement").asBoolean());
        ((com.fasterxml.jackson.databind.node.ObjectNode) sheet.path("hp")).put("on", 6);
        assertFalse(MoveValidator.phaseMovement(sheet), "Full HP expires spectral passage");
        assertNull(MoveValidator.movementBlockReason(null));
        assertFalse(MoveValidator.phaseMovement(null));
        assertFalse(builder.build(project, context, campaign, assets, List.of())
                .path("tokens").get(0).path("phaseMovement").asBoolean());
    }

    /** The stored form of an applied v2 effect: its definition without the duration, plus the instance fields. */
    private static com.fasterxml.jackson.databind.node.ObjectNode instance(com.fasterxml.jackson.databind.JsonNode effect) {
        var stored = effect.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) stored).remove("duration");
        ((com.fasterxml.jackson.databind.node.ObjectNode) stored).put("id", "e1").put("until", "longRest").put("source", "Test");
        return (com.fasterxml.jackson.databind.node.ObjectNode) stored;
    }

    private static String blockReason(com.fasterxml.jackson.databind.JsonNode effect) {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var sheet = mapper.createObjectNode();
        sheet.putArray("effects").add(effect);
        return MoveValidator.movementBlockReason(sheet);
    }

    @Test
    void legacyAndRuleBasedEffectsBlockMovementTheSame() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode fixture;
        try (var in = MoveValidatorTest.class.getResourceAsStream("/daggerheart/automation-v2/token-light-and-movement.json")) {
            fixture = mapper.readTree(in);
        }
        String reason = "This character cannot move while a movement-blocking effect is active.";
        var blocking = fixture.path("effects").get(0);
        assertEquals(reason, blockReason(blocking.path("v1")));
        assertEquals(reason, blockReason(instance(blocking.path("v2"))));
        var plain = fixture.path("effects").get(1);
        assertNull(blockReason(plain.path("v1")));
        assertNull(blockReason(instance(plain.path("v2"))));

        // One blocking effect among others, and an effect that blocks only through its own marker step.
        var sheet = mapper.createObjectNode();
        var effects = sheet.putArray("effects");
        effects.add(instance(plain.path("v2")));
        effects.add(mapper.createObjectNode().put("name", "Other"));
        assertNull(MoveValidator.movementBlockReason(sheet));
        effects.add(instance(blocking.path("v2")));
        assertEquals(reason, MoveValidator.movementBlockReason(sheet));
    }

    @Test
    void anInvalidOrUnmarkedEffectDoesNotBlock() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var unmarked = instance(mapper.readTree("""
                {"key":"Glow","name":"Glow","kind":"buff","automation":{"rules":[{"id":"mod","trigger":{"type":"passive"},
                 "steps":[{"type":"modify","stat":"evasion","value":1}]}]}}
                """));
        assertNull(blockReason(unmarked));
        var conditional = instance(mapper.readTree("""
                {"key":"Stone","name":"Stone","kind":"debuff","automation":{"rules":[{"id":"blocks-movement",
                 "trigger":{"type":"passive"},"condition":{"expr":"true"},"steps":[{"type":"tokenMovement","blocked":true}]}]}}
                """));
        assertNull(blockReason(conditional), "a marker the validator rejects is ignored, not honoured");
        var released = instance(mapper.readTree("""
                {"key":"Stone","name":"Stone","kind":"debuff","automation":{"rules":[{"id":"blocks-movement",
                 "trigger":{"type":"passive"},"steps":[{"type":"tokenMovement","blocked":false}]}]}}
                """));
        assertNull(blockReason(released));
    }

    @Test
    void anEffectWithAPhaseMarkerMovesThroughWalls() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var phasing = instance(mapper.readTree("""
                {"key":"Mist","name":"Mist","kind":"buff","automation":{"rules":[{"id":"token-movement",
                 "trigger":{"type":"passive"},"steps":[{"type":"tokenMovement","phase":true}]}]}}
                """));
        var sheet = mapper.createObjectNode();
        sheet.putArray("effects").add(phasing);
        assertTrue(MoveValidator.phaseMovement(sheet));
        assertNull(MoveValidator.movementBlockReason(sheet), "phasing does not block movement");
        var conditional = instance(mapper.readTree("""
                {"key":"Mist","name":"Mist","kind":"buff","automation":{"rules":[{"id":"token-movement",
                 "trigger":{"type":"passive"},"condition":{"expr":"true"},"steps":[{"type":"tokenMovement","phase":true}]}]}}
                """));
        var invalid = mapper.createObjectNode();
        invalid.putArray("effects").add(conditional);
        assertFalse(MoveValidator.phaseMovement(invalid), "a marker the validator rejects is ignored");
        assertFalse(MoveValidator.phaseMovement(mapper.readTree("{\"effects\":[]}")));

        // With the marker, a move across a wall is allowed, without it refused.
        Campaign c = campaign();
        DmProject project = new DmProject();
        project.getWalls().add(DmProject.WallSegment.builder().x1(5).y1(-10).x2(5).y2(10).build());
        DmProject.TokenInstance t = token(c, true);
        assertNotNull(MoveValidator.check(project, c, "m", "p1", t, 10, 0, false));
        assertNull(MoveValidator.check(project, c, "m", "p1", t, 10, 0, MoveValidator.phaseMovement(sheet)));
    }

    private static Campaign campaign() {
        Campaign c = new Campaign();
        c.setName("c");
        c.getPlayers().add(Campaign.Player.builder().id("p1").name("Ann").build());
        c.getPlayers().add(Campaign.Player.builder().id("p2").name("Bob").build());
        c.getActors().add(Campaign.Actor.builder().id("a1").name("Hero").ownerId("p1").build());
        return c;
    }

    private static DmProject.TokenInstance token(Campaign c, boolean visible) {
        return DmProject.TokenInstance.builder().id("t").definitionId("d").x(0).y(0).playerVisible(visible)
                .actorId("a1").campaignId(c.getId()).build();
    }

    @Test
    void ownerMayMoveOthersMayNot() {
        Campaign c = campaign();
        DmProject project = new DmProject();
        DmProject.TokenInstance t = token(c, true);
        assertNull(MoveValidator.check(project, c, "m", "p1", t, 10, 10));
        assertNotNull(MoveValidator.check(project, c, "m", "p2", t, 10, 10));
    }

    @Test
    void restrainedTokenCannotBeMovedByPlayer() {
        Campaign c = campaign();
        DmProject project = new DmProject();
        DmProject.TokenInstance t = token(c, true);
        t.setConditions(List.of(DmProject.TokenCondition.builder()
                .id("restrained").type("restrained").name("Restrained").build()));
        assertEquals("This token is Restrained", MoveValidator.check(project, c, "m", "p1", t, 10, 10));

        t.setConditions(List.of(DmProject.TokenCondition.builder()
                .id("hidden").type("hidden").name("Hidden").build()));
        assertNull(MoveValidator.check(project, c, "m", "p1", t, 10, 10));
    }

    @Test
    void disabledActorCannotBeMovedOrRotatedEvenWithExplicitControl() {
        Campaign c = campaign();
        DmProject.TokenInstance t = token(c, true);
        c.getControlledTokens().add(Campaign.TokenLink.builder().playerId("p2").mapId("m").tokenId("t").build());
        c.actor("a1").setDisabled(true);
        assertTrue(OnlineStateBuilder.controllers(t, c.actor("a1"), c, "m").isEmpty());
        assertNotNull(MoveValidator.checkControl(c, "m", "p1", t));
        assertNotNull(MoveValidator.checkControl(c, "m", "p2", t));
        c.actor("a1").setDisabled(false);
        assertNull(MoveValidator.checkControl(c, "m", "p1", t));
        assertNull(MoveValidator.checkControl(c, "m", "p2", t));
    }

    @Test
    void hiddenTokensAndWallsBlock() {
        Campaign c = campaign();
        DmProject project = new DmProject();
        assertNotNull(MoveValidator.check(project, c, "m", "p1", token(c, false), 10, 10));
        DmProject.WallSegment wall = new DmProject.WallSegment();
        wall.setX1(5);
        wall.setY1(-5);
        wall.setX2(5);
        wall.setY2(5);
        project.setWalls(List.of(wall));
        assertEquals("Blocked by a wall", MoveValidator.check(project, c, "m", "p1", token(c, true), 10, 0));
        assertNull(MoveValidator.check(project, c, "m", "p1", token(c, true), 3, 0));
    }

    @Test
    void segmentCrossing() {
        assertTrue(MoveValidator.crosses(0, 0, 10, 10, 0, 10, 10, 0));
        assertFalse(MoveValidator.crosses(0, 0, 1, 1, 5, 5, 6, 6));
    }

    @Test
    void spectralIgnoresWallsAndDoorsButNotOwnershipVisibilityPositionOrMapLimits() {
        Campaign c = campaign();
        DmProject project = new DmProject();
        DmProject.WallSegment wall = new DmProject.WallSegment();
        wall.setX1(5); wall.setY1(-5); wall.setX2(5); wall.setY2(5);
        project.setWalls(List.of(wall));
        DmProject.Interactable door = new DmProject.Interactable();
        door.setX1(6); door.setY1(-5); door.setX2(6); door.setY2(5);
        project.setInteractables(List.of(door));
        assertNull(MoveValidator.check(project, c, "m", "p1", token(c, true), 10, 0, true));
        assertNotNull(MoveValidator.check(project, c, "m", "p2", token(c, true), 10, 0, true));
        assertNotNull(MoveValidator.check(project, c, "m", "p1", token(c, false), 10, 0, true));
        assertNotNull(MoveValidator.check(project, c, "m", "p1", token(c, true), Double.NaN, 0, true));
        DmProject.ImageLayer image = new DmProject.ImageLayer();
        image.setWidth(20); image.setHeight(20); image.setVisible(true);
        project.setImageLayers(List.of(image));
        assertNull(MoveValidator.check(project, c, "m", "p1", token(c, true), 20, 20, true));
        assertEquals("Outside the map", MoveValidator.check(project, c, "m", "p1", token(c, true), 21, 20, true));
    }
}
