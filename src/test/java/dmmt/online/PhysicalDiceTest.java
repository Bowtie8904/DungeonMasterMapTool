package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which rolls the tray throws, their dice roles, and resolving a thrown roll with the faces the tray showed. */
class PhysicalDiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_DICE = 50;

    private static ObjectNode roll(String expression) {
        return MAPPER.createObjectNode().put("type", "roll").put("expression", expression);
    }

    @Test
    void aDualityRollThrowsTheHopeAndFearDiceFirst() {
        PhysicalDice.Plan plan = PhysicalDice.playerPlan(roll("2d12+1d6+3").put("kind", "duality"), MAX_DICE);
        assertNotNull(plan);
        assertEquals(List.of(12, 12, 6), plan.sides());
        assertEquals(List.of("hope", "fear", "other"), plan.roles());
        assertEquals(List.of("other", "other"), PhysicalDice.playerPlan(roll("2d12+3"), MAX_DICE).roles());
        assertEquals(List.of("other", "other", "other"), PhysicalDice.dmPlan("/roll 2d8+1d20", MAX_DICE).roles());
    }

    @Test
    void onlyTrayDiceUpToTwentyAreThrown() {
        for (String expression : List.of("1d2", "1d4", "1d6", "1d8", "1d10", "1d12", "1d20", "20d6", "2d20kh1+3", "1d8-1d4"))
            assertNotNull(PhysicalDice.dmPlan(expression, MAX_DICE), expression);
        for (String expression : List.of("1d3", "1d6+1d3", "21d6", "7", "nonsense", "11d100", "1d100+19d6"))
            assertNull(PhysicalDice.dmPlan(expression, MAX_DICE), expression);
        assertNull(PhysicalDice.playerPlan(roll("10d6+11d6"), MAX_DICE));
        assertEquals(List.of(100), PhysicalDice.playerPlan(roll("1d100"), MAX_DICE).sides());
        assertNotNull(PhysicalDice.dmPlan("1d100+18d6", MAX_DICE), "a d100 takes two of the tray's dice");
        // A dice preset's plan carries each die's side texts; a list per die that does not match the dice is ignored.
        PhysicalDice.Plan labelled = PhysicalDice.dmPlan("1d2+1d4", MAX_DICE).withFaces(java.util.Arrays.asList(List.of("yes", "no"), null));
        assertEquals(List.of("yes", "no"), labelled.facesOf(0));
        assertNull(labelled.facesOf(1));
        assertNull(PhysicalDice.dmPlan("1d2", MAX_DICE).withFaces(List.of(List.of("a", "b", "c"))).facesOf(0));
        assertNull(PhysicalDice.dmPlan("1d2", MAX_DICE).withFaces(List.of(List.of("a", "b"), List.of("c", "d"))).faces());
    }

    @Test
    void aD100IsThrownAsATensAndAUnitsD10ReadTogether() {
        PhysicalDice.Plan plan = PhysicalDice.dmPlan("1d6+1d100", MAX_DICE).withFaces(java.util.Arrays.asList(List.of("a", "b", "c", "d", "e", "f"), null));
        PhysicalDice.Tray tray = PhysicalDice.onTray(plan);
        assertEquals(List.of(6, 10, 10), tray.plan().sides());
        assertEquals(List.of(0, 1, 1), tray.origin());
        assertEquals(List.of("a", "b", "c", "d", "e", "f"), tray.plan().facesOf(0));
        assertEquals(PhysicalDice.TENS_FACES, tray.plan().facesOf(1));
        assertEquals(PhysicalDice.UNITS_FACES, tray.plan().facesOf(2));
        // Tens face 4 prints 40, units face 7 prints 7; tens 00 with units 0 is 100; 00 and 5 is 5; 90 and 0 is 90.
        assertEquals(List.of(3, 47), tray.faces(List.of(3, 4, 7), plan.sides()));
        assertEquals(List.of(3, 100), tray.faces(List.of(3, 10, 10), plan.sides()));
        assertEquals(List.of(3, 5), tray.faces(List.of(3, 10, 5), plan.sides()));
        assertEquals(List.of(3, 90), tray.faces(List.of(3, 9, 10), plan.sides()));
        assertNull(tray.faces(null, plan.sides()));
        // Every pair of faces gives each result 1..100 exactly once.
        java.util.Set<Integer> results = new java.util.HashSet<>();
        for (int t = 1; t <= 10; t++) for (int u = 1; u <= 10; u++) results.add(tray.faces(List.of(1, t, u), plan.sides()).get(1));
        assertEquals(100, results.size());
        assertTrue(results.stream().allMatch(r -> r >= 1 && r <= 100));
    }

    @Test
    void rollsThatCanRollMoreDiceDependingOnTheirFacesHaveNoSinglePlan() {
        ObjectNode reroll = roll("2d6").put("source", "damage");
        reroll.putObject("damageRules").put("rerollBelow", 3);
        assertNull(PhysicalDice.playerPlan(reroll, MAX_DICE));
        for (String rule : List.of("explode", "onesBonus")) {
            ObjectNode request = roll("2d6").put("source", "damage");
            if ("explode".equals(rule)) request.putObject("damageRules").putObject("weaponRules").put("explode", "once");
            else request.putObject("damageRules").putObject("weaponRules").put("onesBonus", 6);
            assertNull(PhysicalDice.playerPlan(request, MAX_DICE), rule);
        }
        ObjectNode combo = roll("2d6").put("source", "damage");
        combo.putObject("damageRules").put("comboDie", 6);
        assertNull(PhysicalDice.playerPlan(combo, MAX_DICE));
        // Maximum ones changes faces but rolls no extra die.
        ObjectNode maximumOnes = roll("2d6").put("source", "damage");
        maximumOnes.putObject("damageRules").put("maximumOnes", true);
        assertEquals(List.of(6, 6), PhysicalDice.playerPlan(maximumOnes, MAX_DICE).sides());
    }

    private static ObjectNode comboRoll() {
        ObjectNode combo = roll("2d6").put("source", "damage");
        combo.putObject("damageRules").put("comboDie", 6);
        ArrayNode parts = combo.putArray("contributions");
        parts.addObject().put("label", "Weapon").put("expression", "2d6");
        parts.addObject().put("label", "Combo Strike").put("expression", "0").put("combo", "Combo Dice");
        return combo;
    }

    @Test
    void comboDiceAreThrownWithTheDamageDiceAndThenOneByOne() {
        ObjectNode combo = comboRoll();
        assertTrue(PhysicalDice.conditional(combo));
        // The first two Combo Dice are always rolled: they join the damage dice.
        PhysicalDice.Stage first = PhysicalDice.stage(combo, MAX_DICE, List.of(), List.of());
        assertNull(first.resolved());
        assertEquals(List.of(6, 6, 6, 6), first.next());
        PhysicalDice.Stage second = PhysicalDice.stage(combo, MAX_DICE, first.next(), List.of(3, 4, 2, 5));
        assertEquals(List.of(6), second.next(), "the second die did not fall below the first: another Combo Die");
        PhysicalDice.Stage last = PhysicalDice.stage(combo, MAX_DICE, List.of(6, 6, 6, 6, 6), List.of(3, 4, 2, 5, 1));
        assertNotNull(last.resolved());
        assertEquals(List.of(3, 4, 2, 5, 1), last.resolved().result().rolls());
        assertEquals(15, last.resolved().result().total());
        assertEquals(List.of(2, 5, 1), last.resolved().breakdown().get(last.resolved().comboEntry()).rolls());

        PhysicalDice.Stage done = PhysicalDice.stage(combo, MAX_DICE, first.next(), List.of(3, 4, 5, 2));
        assertEquals(14, done.resolved().result().total(), "a lower second die ends the Combo Dice at once");
        assertThrows(IllegalStateException.class, () -> PhysicalDice.stage(combo, MAX_DICE, List.of(6, 6, 8), List.of(1, 1, 1)));
        assertThrows(IllegalStateException.class, () -> PhysicalDice.stage(combo, MAX_DICE, List.of(6, 6, 6, 6, 6, 6),
                List.of(3, 4, 5, 2, 1, 1)), "more faces than the roll rolls");
    }

    @Test
    void rerollsExplodingDiceAndBonusDiceForOnesAreThrownAfterTheDiceTheyRead() {
        ObjectNode reroll = roll("2d6").put("source", "damage");
        reroll.putObject("damageRules").put("rerollBelow", 3);
        assertEquals(List.of(6, 6), PhysicalDice.stage(reroll, MAX_DICE, List.of(), List.of()).next());
        assertEquals(List.of(6), PhysicalDice.stage(reroll, MAX_DICE, List.of(6, 6), List.of(1, 5)).next());
        assertEquals(List.of(4, 5), PhysicalDice.stage(reroll, MAX_DICE, List.of(6, 6, 6), List.of(1, 5, 4)).resolved().result().rolls());
        assertEquals(11, PhysicalDice.stage(reroll, MAX_DICE, List.of(6, 6), List.of(6, 5)).resolved().result().total());

        ObjectNode explode = roll("2d6").put("source", "damage");
        explode.putObject("damageRules").putObject("weaponRules").put("explode", "repeat");
        assertEquals(List.of(6, 6), PhysicalDice.stage(explode, MAX_DICE, List.of(), List.of()).next());
        assertEquals(List.of(6, 6), PhysicalDice.stage(explode, MAX_DICE, List.of(6, 6), List.of(6, 6)).next());
        assertEquals(List.of(6), PhysicalDice.stage(explode, MAX_DICE, List.of(6, 6, 6, 6), List.of(6, 6, 6, 2)).next());
        assertEquals(23, PhysicalDice.stage(explode, MAX_DICE, List.of(6, 6, 6, 6, 6), List.of(6, 6, 6, 2, 3))
                .resolved().result().total());

        ObjectNode onesBonus = roll("2d6").put("source", "damage");
        onesBonus.putObject("damageRules").putObject("weaponRules").put("onesBonus", 8);
        assertEquals(List.of(8, 8), PhysicalDice.stage(onesBonus, MAX_DICE, List.of(6, 6), List.of(1, 1)).next());
        assertEquals(17, PhysicalDice.stage(onesBonus, MAX_DICE, List.of(6, 6, 8, 8), List.of(1, 1, 7, 8)).resolved().result().total());
    }

    @Test
    void theReportedFacesResolveTheRoll() {
        ObjectNode request = roll("2d12+1d6+3").put("kind", "duality");
        PhysicalDice.Plan plan = PhysicalDice.playerPlan(request, MAX_DICE);
        RollResolver.ResolvedDice resolved = new RollResolver(MAX_DICE, new PhysicalDice.FixedFaces(plan.sides(), List.of(11, 4, 5)))
                .resolve(request);
        assertEquals(List.of(11, 4, 5), resolved.result().rolls());
        assertEquals(23, resolved.result().total());

        ObjectNode damage = roll("2d8+1d6+2").put("source", "damage");
        ArrayNode parts = damage.putArray("contributions");
        parts.addObject().put("label", "Weapon").put("expression", "2d8+2");
        parts.addObject().put("label", "Bonus").put("expression", "1d6");
        PhysicalDice.Plan damagePlan = PhysicalDice.playerPlan(damage, MAX_DICE);
        RollResolver.ResolvedDice split = new RollResolver(MAX_DICE, new PhysicalDice.FixedFaces(damagePlan.sides(), List.of(8, 3, 6)))
                .resolve(damage);
        assertEquals(19, split.result().total());
        assertEquals(13, split.breakdown().get(0).total());
        assertEquals(List.of(6), split.breakdown().get(1).rolls());

        DiceRoller.Result dm = DiceRoller.roll("2d20kh1+3", MAX_DICE, new PhysicalDice.FixedFaces(List.of(20, 20), List.of(4, 17)));
        assertEquals(20, dm.total());
    }

    @Test
    void facesThatDoNotFitTheRollFail() {
        PhysicalDice.FixedFaces faces = new PhysicalDice.FixedFaces(List.of(12, 12), List.of(3, 4));
        assertThrows(IllegalStateException.class, () -> DiceRoller.roll("1d20", MAX_DICE, faces));
        PhysicalDice.FixedFaces tooFew = new PhysicalDice.FixedFaces(List.of(6), List.of(3));
        assertThrows(IllegalStateException.class, () -> DiceRoller.roll("2d6", MAX_DICE, tooFew));
    }
}
