package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task H1: a roll in chat posted again without some of its dice ({@link RepostedRolls}, the v2 {@code repostRoll} step), compared
 * with v1's Deathrun continuation. {@link V1} is the v1 host's {@code BoneValorRules.continueDeathrun} and {@code keptWeaponDice}
 * kept here verbatim as the parity reference (the live copy still runs v1 sources until task M).
 */
class RepostedRollsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode json(String text) {
        try { return (ObjectNode) JSON.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** The cases of v1's BoneValorRulesTest, with v1's results, on the first roll a v2 run reposts. */
    @Test
    void matchesTheV1DeathrunContinuationCases() {
        ObjectNode smite = json("""
                {"expression":"(3d8+2+1d6)*2","total":44,"rolls":[3,4,8,5],"source":"damage","label":"Sword damage",
                 "breakdown":[{"label":"Weapon","expression":"3d8","total":15,"rolls":[3,4,8]},
                   {"label":"Weapon","expression":"2","total":2,"rolls":[]},
                   {"label":"Bonus","expression":"1d6","total":5,"rolls":[5]},
                   {"label":"Smite","expression":"22","total":22,"rolls":[]}]}""");
        ObjectNode continued = RepostedRolls.repost(smite, List.of(2), null, null, "Deathrun", 100);
        assertEquals(28, continued.path("total").asInt());
        assertEquals(7, continued.path("breakdown").path(0).path("total").asInt());
        assertEquals(14, continued.path("breakdown").path(3).path("total").asInt());
        assertEquals("[3,4,5]", continued.path("rolls").toString());
        assertEquals("Sword damage", continued.path("label").asText());

        ObjectNode plain = json("""
                {"id":3,"ts":30,"expression":"3d8 + 2 + 1d6","total":22,"rolls":[3,4,8,5],"featureUses":["a:v2:x:y"],
                 "breakdown":[{"label":"Weapon","expression":"3d8","total":15,"rolls":[3,4,8]},
                   {"label":"Weapon","expression":"2","total":2,"rolls":[]},
                   {"label":"Bonus","expression":"1d6","total":5,"rolls":[5]}]}""");
        ObjectNode second = RepostedRolls.repost(plain, List.of(2), "Deathrun damage", "Removed {result}", "Deathrun", 100);
        assertEquals(14, second.path("total").asInt());
        assertEquals("2d8 + 2 + 1d6", second.path("expression").asText());
        assertEquals("[3,4,5]", second.path("rolls").toString());
        assertEquals("Deathrun damage", second.path("label").asText());
        assertEquals("Removed 14", second.path("featureRoll").path("consequence").asText());
        assertEquals("Deathrun", second.path("featureRoll").path("name").asText());
        for (String field : List.of("id", "ts", "featureUses")) assertFalse(second.has(field), field);
        // v1 then removed the original die 1 (the 4), which is now the second face.
        assertEquals(10, RepostedRolls.repost(second, List.of(1), null, null, "Deathrun", 100).path("total").asInt());
        assertEquals(22, plain.path("total").asInt());

        ObjectNode dropped = json("""
                {"expression":"4d8kh3 + 5","total":24,"rolls":[1,4,8,7],
                 "breakdown":[{"label":"Weapon","expression":"4d8kh3","total":19,"rolls":[1,4,8,7]},
                   {"label":"Weapon","expression":"5","total":5,"rolls":[]}]}""");
        ObjectNode kept = RepostedRolls.repost(dropped, List.of(2), null, null, "Deathrun", 100);
        assertEquals(16, kept.path("total").asInt());
        assertEquals("2d8 + 5", kept.path("expression").asText());
        assertEquals("[4,7]", kept.path("rolls").toString());
        assertEquals(11, kept.path("breakdown").path(0).path("total").asInt());
        // v1 never removes an originally dropped die.
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(dropped, List.of(0), null, null, "Deathrun", 100));

        ObjectNode mixed = json("""
                {"expression":"3d8+3d6+2","total":28,"rolls":[1,4,8,2,5,6],
                 "breakdown":[{"label":"Weapon","expression":"3d8+3d6","total":26,"rolls":[1,4,8,2,5,6]},
                   {"label":"Bonus","expression":"2","total":2,"rolls":[]}]}""");
        ObjectNode next = RepostedRolls.repost(mixed, List.of(4), null, null, "Deathrun", 100);
        assertEquals(23, next.path("total").asInt());
        assertEquals("3d8+2d6+2", next.path("expression").asText());
        assertEquals("[1,4,8,2,6]", next.path("rolls").toString());
        for (int i = 0; i < 3; i++) next = RepostedRolls.repost(next, List.of(0), null, null, "Deathrun", 100);
        assertEquals("2d6+2", next.path("expression").asText());
        assertEquals(10, next.path("total").asInt());
    }

    /**
     * v1 inserted a die a feature maximized (Versatile Fighter) into the run as a removable die; the option-tagged entry lists it in
     * {@code maximized}, addressed after the faces. v1's BoneValorRulesTest cases, with v1's results.
     */
    @Test
    void removesAMaximizedDieAsV1Did() {
        ObjectNode mixed = json("""
                {"expression":"3d8kh2+2d6kh1+6","total":26,"rolls":[1,7,8,2,5],
                 "breakdown":[{"label":"Weapon","expression":"3d8kh2+2d6kh1+6","total":26,"rolls":[1,7,8,2,5],"option":"option:effect:r:damage","maximized":[6]}]}""");
        ObjectNode next = RepostedRolls.repost(mixed, List.of(5), null, null, "Deathrun", 100);
        assertEquals(20, next.path("total").asInt());
        assertEquals("2d8+1d6", next.path("expression").asText());
        assertEquals("[7,8,5]", next.path("rolls").toString());
        assertFalse(next.path("breakdown").path(0).has("maximized"));
        assertEquals(1, RepostedRolls.maximizedCount(mixed));
        // Removing a rolled die keeps the maximized one, which stays removable.
        ObjectNode rolled = RepostedRolls.repost(mixed, List.of(4), null, null, "Deathrun", 100);
        assertEquals("2d8+6", rolled.path("expression").asText());
        assertEquals(21, rolled.path("total").asInt());
        assertEquals("[6]", rolled.path("breakdown").path(0).path("maximized").toString());
        assertEquals(15, RepostedRolls.repost(rolled, List.of(2), null, null, "Deathrun", 100).path("total").asInt());

        ObjectNode doubled = json("""
                {"expression":"(2d8+8+2)*2","total":34,"rolls":[3,4],
                 "breakdown":[{"label":"Weapon","expression":"(2d8+8)*2","total":30,"rolls":[3,4],"option":"option:effect:r:damage","maximized":[8]},
                   {"label":"Weapon","expression":"(2)*2","total":4,"rolls":[]}]}""");
        assertEquals(18, RepostedRolls.repost(doubled, List.of(2), null, null, "Deathrun", 100).path("total").asInt());
        // An entry without an option tag has no maximized dice to address.
        ObjectNode untagged = json("""
                {"expression":"1d8+8","total":13,"rolls":[5],"breakdown":[{"label":"Weapon","expression":"1d8+8","total":13,"rolls":[5],"maximized":[8]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(untagged, List.of(1), null, null, "Run", 100));
    }

    @Test
    void rejectsDiceThatCannotBeRemoved() {
        ObjectNode duality = json("""
                {"kind":"duality","expression":"1d12+1d12+1d6","total":15,"rolls":[5,4,6],
                 "breakdown":[{"label":"Hope die","expression":"1d12","total":5,"rolls":[5]},{"label":"Fear die","expression":"1d12","total":4,"rolls":[4]},
                   {"label":"Bonus","expression":"1d6","total":6,"rolls":[6]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(duality, List.of(2), null, null, "Run", 100));
        ObjectNode combo = json("""
                {"expression":"2d8+2d4","total":14,"rolls":[3,5,2,4],
                 "breakdown":[{"label":"Weapon","expression":"2d8","total":8,"rolls":[3,5]},{"label":"Combo Strike d4","expression":"2d4","total":6,"rolls":[2,4]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(combo, List.of(2), null, null, "Run", 100));
        ObjectNode subtracted = json("""
                {"expression":"2d8-1d6","total":5,"rolls":[3,5,3],
                 "breakdown":[{"label":"Weapon","expression":"2d8-1d6","total":5,"rolls":[3,5,3]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(subtracted, List.of(2), null, null, "Run", 100));
        ObjectNode added = RepostedRolls.repost(subtracted, List.of(1), null, null, "Run", 100);
        assertEquals(0, added.path("total").asInt());
        assertEquals("1d8-1d6", added.path("expression").asText());
        ObjectNode single = json("""
                {"expression":"1d8+2","total":7,"rolls":[5],"breakdown":[{"label":"Weapon","expression":"1d8","total":5,"rolls":[5]},
                   {"label":"Bonus","expression":"2","total":2,"rolls":[]}]}""");
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(single, List.of(0), null, null, "Run", 100));
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(subtracted, List.of(1, 1), null, null, "Run", 100));
        assertThrows(IllegalArgumentException.class, () -> RepostedRolls.repost(subtracted, List.of(3), null, null, "Run", 100));
    }

    /**
     * Randomized v1 parity: every Deathrun run (plain, kept-highest and mixed weapon pools, a doubled roll and a Smite-doubled
     * one) gives the same total after every removed die, removing the same die in v1 (by its index in the first roll) and in
     * v2 (by its position in the latest roll).
     */
    @Test
    void randomRunsMatchV1Totals() {
        Random random = new Random(20261202);
        int compared = 0;
        for (int run = 0; run < 400; run++) {
            String mode = List.of("plain", "doubled", "smite").get(random.nextInt(3));
            Set<Integer> used = new HashSet<>();
            List<String> terms = new ArrayList<>();
            List<Integer> faces = new ArrayList<>();
            int termCount = 1 + random.nextInt(2);
            for (int t = 0; t < termCount; t++) {
                int sides = List.of(10, 12, 20).get(random.nextInt(3));
                int count = 1 + random.nextInt(4);
                int keep = count > 1 && random.nextBoolean() ? 1 + random.nextInt(count - 1) : count;
                terms.add(count + "d" + sides + (keep < count ? "kh" + keep : ""));
                for (int i = 0; i < count; i++) {
                    int face;
                    do face = 1 + random.nextInt(sides); while (!used.add(face));
                    faces.add(face);
                }
            }
            String weapon = String.join("+", terms);
            int weaponTotal = DiceRoller.totalFor(weapon, faces, 100);
            int bonus = random.nextInt(4), extra = 1 + random.nextInt(6);
            ObjectNode roll = JSON.createObjectNode().put("source", "damage").put("label", "Damage");
            ArrayNode rolls = roll.putArray("rolls");
            faces.forEach(rolls::add);
            rolls.add(extra);
            ArrayNode breakdown = roll.putArray("breakdown");
            boolean doubled = mode.equals("doubled");
            String wrap = doubled ? "(%s)*2" : "%s";
            int factor = doubled ? 2 : 1;
            ObjectNode base = breakdown.addObject().put("label", "Weapon").put("expression", wrap.formatted(weapon)).put("total", weaponTotal * factor);
            faces.forEach(base.putArray("rolls")::add);
            if (bonus > 0) breakdown.addObject().put("label", "Bonus").put("expression", wrap.formatted(String.valueOf(bonus)))
                    .put("total", bonus * factor).putArray("rolls");
            breakdown.addObject().put("label", "Extra").put("expression", wrap.formatted("1d6")).put("total", extra * factor).putArray("rolls").add(extra);
            int sum = weaponTotal + bonus + extra;
            String body = weapon + (bonus > 0 ? "+" + bonus : "") + "+1d6";
            if (mode.equals("smite")) breakdown.addObject().put("label", "Smite").put("expression", String.valueOf(sum)).put("total", sum).putArray("rolls");
            roll.put("expression", mode.equals("plain") ? body : "(" + body + ")*2").put("total", mode.equals("plain") ? sum : sum * 2);

            ObjectNode v1Run = JSON.createObjectNode();
            v1Run.set("deathrunRoll", roll.deepCopy());
            ArrayNode remaining = v1Run.putArray("deathrunRemaining");
            V1.keptWeaponDice(base).forEach(remaining::add);
            ObjectNode v2 = roll;
            while (remaining.size() > 1) {
                int index = remaining.get(random.nextInt(remaining.size())).asInt();
                int face = faces.get(index);
                ObjectNode v1Next = V1.continueDeathrun(v1Run, JSON.getNodeFactory().numberNode(index));
                int position = -1;
                JsonNode current = v2.path("breakdown").path(0).path("rolls");
                for (int i = 0; i < current.size(); i++) if (current.get(i).asInt() == face) position = i;
                assertTrue(position >= 0, "the removed die is still in the reposted roll");
                v2 = RepostedRolls.repost(v2, List.of(position), null, null, "Deathrun", 100);
                assertEquals(v1Next.path("total").asInt(), v2.path("total").asInt(), mode + " " + roll);
                assertEquals(v1Next.path("breakdown").path(0).path("total").asInt(), v2.path("breakdown").path(0).path("total").asInt());
                assertEquals(v1Next.path("expression").asText(), v2.path("expression").asText(), mode + " " + roll);
                assertEquals(v1Next.path("breakdown").path(0).path("expression").asText(), v2.path("breakdown").path(0).path("expression").asText());
                assertEquals(v1Next.path("rolls"), v2.path("rolls"));
                assertEquals(v1Next.path("breakdown").path(0).path("rolls"), v2.path("breakdown").path(0).path("rolls"));
                compared++;
            }
        }
        assertTrue(compared > 400, "compared " + compared + " removals");
    }

    @Test
    void aBatchPostsTheRollAgainOnlyForItsAuthorizingStep() {
        ObjectNode posted = json("""
                {"id":8,"ts":80,"type":"roll","kind":"dice","actorId":"hero","fromId":"p1","expression":"3d8+2","label":"Sword damage",
                 "rolls":[6,2,7],"total":17,"source":"damage,option:feat:Trick:run","toId":"dm",
                 "breakdown":[{"label":"Sword damage","expression":"3d8","rolls":[6,2,7],"total":15,"option":"option:feat:Trick:run"},
                              {"label":"Bonus","expression":"2","rolls":[],"total":2}]}""");
        String rule = """
                {"rules":[{"id":"r","label":"Continue","trigger":{"type":"roll","phase":"after","on":"damage","activation":"optional"},
                  "steps":[{"type":"repostRoll","where":{"expr":"die.kept"},"count":1,"prompt":"Remove a die","label":"Next target",
                    "consequence":"Reused for the next target: {result}.","as":"left"}]}]}""";
        SourceAutomation.V2 rules = SourceAutomation.of(TestTexts.filled(json(rule), "Trick")).v2("classes", "Trick");
        ObjectNode request = JSON.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "r").put("label", "Continue");
        request.putObject("source").put("key", "f1").put("name", "Trick");
        request.putObject("sources").putObject("f1").putNull("expected").put("kind", "feature").put("name", "Trick");
        ObjectNode op = request.putArray("operations").addObject().put("type", "repostRoll").put("source", "f1").put("from", "event-roll")
                .put("label", "Next target").put("consequence", "Reused for the next target: {result}.");
        op.putArray("dice").add(1);
        ObjectNode reference = request.putObject("roll").put("id", 8).put("ts", 80);
        reference.set("rolls", posted.path("rolls").deepCopy());
        reference.put("total", 17);
        java.util.function.Function<ObjectNode, AutomationBatch.Result> apply = batch -> {
            Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
            ObjectNode sheet = JSON.createObjectNode();
            sheet.putArray("features").addObject().put("instanceId", "f1").put("name", "Trick");
            sheets.put("hero", sheet);
            return AutomationBatch.apply(batch, "hero", sheets, 0, new AutomationBatch.PostedRoll(posted.deepCopy(), rules, 100, new Random(1)), Set.of());
        };
        AutomationBatch.Result result = apply.apply(request);
        assertEquals(1, result.reposted().size());
        ObjectNode copy = result.reposted().getFirst();
        assertEquals(15, copy.path("total").asInt());
        assertEquals("2d8+2", copy.path("expression").asText());
        assertEquals("[6,7]", copy.path("rolls").toString());
        assertEquals("Next target", copy.path("label").asText());
        assertEquals("Reused for the next target: 15.", copy.path("featureRoll").path("consequence").asText());
        assertEquals("damage,option:feat:Trick:run", copy.path("source").asText());
        assertEquals("dm", copy.path("toId").asText());
        assertEquals("option:feat:Trick:run", copy.path("breakdown").path(0).path("option").asText());
        // The roll in chat is unchanged apart from the rule's claim.
        assertEquals(17, result.postedRoll().path("total").asInt());
        assertEquals("[\"hero:v2:f1:r\"]", result.postedRoll().path("featureUses").toString());

        ObjectNode twoDice = request.deepCopy();
        ((ArrayNode) twoDice.path("operations").get(0).path("dice")).add(0);
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(twoDice)).status());
        ObjectNode relabelled = request.deepCopy();
        ((ObjectNode) relabelled.path("operations").get(0)).put("label", "Other");
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(relabelled)).status());
        ObjectNode unnamed = request.deepCopy();
        unnamed.remove("roll");
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(unnamed)).status());
        ObjectNode outOfRange = request.deepCopy();
        ((ArrayNode) outOfRange.path("operations").get(0).path("dice")).set(0, JSON.getNodeFactory().numberNode(9));
        assertEquals(400, assertThrows(AutomationBatch.Rejection.class, () -> apply.apply(outOfRange)).status());
    }

    /** v1's host continuation, verbatim from {@code BoneValorRules} (the parity reference). */
    private static final class V1 {
        static ObjectNode continueDeathrun(ObjectNode run, JsonNode removedIndex) {
            if (!removedIndex.isInt() || !(run.path("deathrunRoll") instanceof ObjectNode original)
                    || !(run.path("deathrunRemaining") instanceof ArrayNode remaining))
                throw new IllegalArgumentException("Choose a remaining Deathrun weapon die to remove.");
            int remove = removedIndex.asInt(), position = -1;
            for (int i = 0; i < remaining.size(); i++) if (remaining.get(i).asInt() == remove) position = i;
            if (position < 0 || remaining.size() <= 1)
                throw new IllegalArgumentException("That die was already removed or Deathrun has no more targets.");
            remaining.remove(position);
            Set<Integer> kept = new HashSet<>();
            remaining.forEach(index -> kept.add(index.asInt()));
            ObjectNode result = original.deepCopy();
            JsonNode base = original.path("breakdown").path(0);
            int multiplier = base.path("expression").asText().matches("^\\(.*\\)\\*2$") ? 2 : 1;
            Set<Integer> initial = new HashSet<>(keptWeaponDice(base));
            ArrayNode faces = result.putArray("rolls"), baseFaces = ((ObjectNode) result.path("breakdown").path(0)).putArray("rolls");
            int lost = 0;
            for (int i = 0; i < original.path("rolls").size(); i++) {
                JsonNode face = original.path("rolls").path(i);
                if (i >= base.path("rolls").size() || kept.contains(i)) {
                    faces.add(face);
                    if (i < base.path("rolls").size()) baseFaces.add(face);
                } else if (initial.contains(i)) lost += face.asInt() * multiplier;
            }
            result.put("total", original.path("total").asInt() - lost);
            ObjectNode detail = (ObjectNode) result.path("breakdown").path(0);
            detail.put("total", base.path("total").asInt() - lost);
            String originalBase = base.path("expression").asText();
            String updatedBase = remainingExpression(originalBase, kept);
            detail.put("expression", updatedBase);
            String originalExpression = original.path("expression").asText();
            String search = originalBase.replaceFirst("^\\((.*)\\)\\*2$", "$1");
            String replacement = updatedBase.replaceFirst("^\\((.*)\\)\\*2$", "$1");
            int baseStart = originalExpression.indexOf(search);
            if (baseStart < 0) throw new IllegalArgumentException("Deathrun damage no longer matches its weapon dice.");
            result.put("expression", originalExpression.substring(0, baseStart) + replacement
                    + originalExpression.substring(baseStart + search.length()));
            for (JsonNode part : result.path("breakdown")) {
                if (!List.of("Smite", "Invoke Torment", "First Strike").contains(part.path("label").asText()) || !part.path("rolls").isEmpty()) continue;
                ObjectNode smite = (ObjectNode) part;
                int bonus = smite.path("total").asInt() - lost;
                smite.put("total", bonus).put("expression", String.valueOf(bonus));
                result.put("total", result.path("total").asInt() - lost);
            }
            return result;
        }

        private static String remainingExpression(String expression, Set<Integer> kept) {
            var pools = Pattern.compile("(\\d+)d(\\d+)(?:kh(\\d+))?", Pattern.CASE_INSENSITIVE).matcher(expression);
            List<String> parts = new ArrayList<>();
            int offset = 0;
            while (pools.find()) {
                int rolled = Integer.parseInt(pools.group(1)), count = 0;
                for (int i = offset; i < offset + rolled; i++) if (kept.contains(i)) count++;
                if (count > 0) parts.add(count + "d" + pools.group(2));
                offset += rolled;
            }
            if (parts.isEmpty()) throw new IllegalArgumentException("Deathrun has no remaining weapon dice.");
            String result = String.join("+", parts);
            return expression.matches("^\\(.*\\)\\*2$") ? "(" + result + ")*2" : result;
        }

        static List<Integer> keptWeaponDice(JsonNode base) {
            List<Integer> indices = new ArrayList<>();
            var pools = Pattern.compile("(\\d+)d(\\d+)(?:kh(\\d+))?", Pattern.CASE_INSENSITIVE).matcher(base.path("expression").asText());
            int offset = 0;
            while (pools.find()) {
                int rolled = Integer.parseInt(pools.group(1));
                int count = pools.group(3) == null ? rolled : Integer.parseInt(pools.group(3));
                List<Integer> current = new ArrayList<>();
                for (int i = offset; i < offset + rolled; i++) current.add(i);
                current.sort(java.util.Comparator.<Integer>comparingInt(i -> base.path("rolls").path(i).asInt()).reversed()
                        .thenComparing(java.util.Comparator.reverseOrder()));
                indices.addAll(current.subList(0, Math.min(count, current.size())));
                offset += rolled;
            }
            indices.sort(Integer::compareTo);
            return indices;
        }
    }
}
