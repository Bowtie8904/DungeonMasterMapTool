package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import dmmt.model.DaggerheartAdversary;
import dmmt.model.DmProject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdversaryDamageTest {
    private static DmProject map() {
        DmProject project = DmProject.builder().build();
        project.getMap().getGrid().setPixelsPerCell(100);
        return project;
    }

    private static DmProject.TokenInstance adversary(DmProject project, String id, String name, double x, double y, String color) {
        var adversary = DaggerheartAdversary.builder().name(name).maxHp(6).maxStress(3).damageThresholds("7/13")
                .features(new ArrayList<>(List.of(DaggerheartAdversary.Feature.builder().name("Only Bones").classification("Passive")
                        .description("The Warrior is resistant to physical damage.").build())))
                .build();
        project.getTokenDefinitions().put("d-" + id, DmProject.TokenDefinition.builder().id("d-" + id).name(name).adversary(adversary).build());
        DmProject.TokenInstance token = DmProject.TokenInstance.builder().id(id).definitionId("d-" + id).x(x).y(y).markerColor(color)
                .adversaryState(new DaggerheartAdversary.CombatState(2, 0, 0, false)).build();
        project.getTokens().add(token);
        return token;
    }

    @Test
    void targetsAreTheMapsAdversariesNearestToTheRollersTokenFirst() {
        DmProject project = map();
        adversary(project, "far", "Archer", 950, 50, "blue");
        adversary(project, "near", "Warrior", 150, 50, "red");
        project.getTokenDefinitions().put("hero-def", DmProject.TokenDefinition.builder().id("hero-def").name("Hero").build());
        project.getTokens().add(DmProject.TokenInstance.builder().id("hero").definitionId("hero-def").x(50).y(50)
                .actorId("hero").campaignId("c1").build());

        JsonNode result = AdversaryDamage.targets(project, "c1", "hero");
        assertTrue(result.path("fromToken").asBoolean());
        JsonNode targets = result.path("targets");
        assertEquals(2, targets.size(), "the hero's own token is no target");
        JsonNode near = targets.get(0);
        assertEquals("near", near.path("tokenId").asText());
        assertEquals("Red", near.path("color").path("name").asText());
        assertEquals("#e6194b", near.path("color").path("hex").asText());
        assertEquals(1.0, near.path("distance").asDouble());
        assertEquals("Melee", near.path("range").asText());
        assertEquals(2, near.path("markedHp").asInt());
        assertEquals(6, near.path("maxHp").asInt());
        assertEquals(0, near.path("markedStress").asInt());
        assertEquals(3, near.path("maxStress").asInt());
        assertEquals("7/13", near.path("thresholds").asText());
        assertTrue(near.path("hidden").asBoolean());
        assertEquals("Passive", near.path("features").get(0).path("classification").asText());
        assertEquals("Far", targets.get(1).path("range").asText());
    }

    @Test
    void withoutTheRollersTokenTargetsKeepMapOrderAndHaveNoRange() {
        DmProject project = map();
        adversary(project, "a", "Archer", 950, 50, "blue");
        adversary(project, "b", "Warrior", 150, 50, null);
        JsonNode result = AdversaryDamage.targets(project, "c1", "hero");
        assertFalse(result.has("fromToken"));
        assertEquals("a", result.path("targets").get(0).path("tokenId").asText());
        assertFalse(result.path("targets").get(0).has("range"));
        assertFalse(result.path("targets").get(1).has("color"));
    }

    @Test
    void distanceCountsTilesBetweenTokenEdgesDiagonalsIncluded() {
        var small = DmProject.TokenInstance.builder().x(0).y(0).sizeTiles(1).build();
        assertEquals(1.0, AdversaryDamage.distance(small, DmProject.TokenInstance.builder().x(100).y(100).sizeTiles(1).build(), 100));
        assertEquals(1.0, AdversaryDamage.distance(small, DmProject.TokenInstance.builder().x(150).y(0).sizeTiles(2).build(), 100));
        assertEquals(5.0, AdversaryDamage.distance(small, DmProject.TokenInstance.builder().x(500).y(300).sizeTiles(1).build(), 100));
    }

    @Test
    void markingTheLastHpDefeatsAndNothingMarkedChangesNothing() {
        var defeated = AdversaryDamage.mark("t", "Skeleton", "red", 4, 6, false, 3);
        assertEquals(4, defeated.beforeHp());
        assertEquals(6, defeated.afterHp(), "capped at Max HP");
        assertTrue(defeated.afterDead());
        var hurt = AdversaryDamage.mark("t", "Skeleton", "red", 1, 6, false, 2);
        assertEquals(3, hurt.afterHp());
        assertFalse(hurt.afterDead());
        var immune = AdversaryDamage.mark("t", "Skeleton", "red", 6, 6, false, 0);
        assertFalse(immune.afterDead(), "no HP marked: no defeat");
    }

    @Test
    void stressPastTheFreeStressMarksExactlyOneHpInstead() {
        var some = AdversaryDamage.mark("t", "Skeleton", "red", 0, 6, 1, 3, false, 2, 2);
        assertEquals(3, some.afterStress());
        assertEquals(2, some.afterHp());
        assertFalse(some.stressHp());
        var past = AdversaryDamage.mark("t", "Skeleton", "red", 0, 6, 1, 3, false, 2, 5);
        assertEquals(3, past.afterStress(), "only the free Stress is marked");
        assertEquals(3, past.afterHp(), "2 HP and 1 HP for the Stress that could not be marked, however much it was");
        assertTrue(past.stressHp());
        var full = AdversaryDamage.mark("t", "Skeleton", "red", 5, 6, 3, 3, false, 0, 1);
        assertEquals(6, full.afterHp());
        assertTrue(full.afterDead(), "the HP from Stress can defeat");
        var stressOnly = AdversaryDamage.mark("t", "Skeleton", "red", 0, 6, 0, 3, false, 0, 1);
        assertEquals(0, stressOnly.afterHp());
        assertFalse(stressOnly.afterDead());
    }

    @Test
    void theLogKeepsAppliedTargetsPerCardUntilUndoneDeletedOrCleared() {
        AdversaryDamage log = new AdversaryDamage();
        var ref = new AdversaryDamage.Ref(7, 1000);
        var applied = log.record(ref, List.of(AdversaryDamage.mark("t", "Skeleton", "red", 4, 6, false, 2)),
                List.of(new AdversaryDamage.HpChange("t", 2, 0, 1)), Map.of("t", "Major · 2 HP, defeated"));
        assertEquals(1, applied.size());
        assertEquals(2, applied.getFirst().hp());
        assertTrue(applied.getFirst().defeated());
        assertEquals(1, applied.getFirst().adjust(), "2 HP where the thresholds gave 1");
        JsonNode summary = log.summary(ref);
        assertEquals("Major · 2 HP, defeated", summary.get(0).path("label").asText());
        assertEquals("Red", summary.get(0).path("color").path("name").asText());
        assertEquals(4, log.find(ref, applied.getFirst().entry()).beforeHp());
        assertEquals(List.of(), log.remove(ref, applied.getFirst().entry()));
        assertNull(log.summary(ref));
        log.record(ref, List.of(AdversaryDamage.mark("t", "Skeleton", "red", 0, 6, false, 1)), List.of(), Map.of());
        log.delete(ref);
        assertNull(log.summary(ref));
    }
}
