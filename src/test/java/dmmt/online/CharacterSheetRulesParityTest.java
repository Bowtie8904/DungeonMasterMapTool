package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.HostActor;
import dmmt.online.automation.Js;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3: the host's stat totals ({@link CharacterSheetRules}) against the browser's for the shared fixture
 * host-stat-parity.json (generated and asserted by web/src/daggerheart/p3-host-stat-parity.test.ts). A case's
 * {@code host} block replaces {@code expect} only where the host differs on purpose: v1 sources whose host rules P3
 * leaves unchanged ({@code hostV1Divergence}) or expressions outside the host subset ({@code hostOnly}).
 *
 * <p>Run with {@code -Dp3.hostOut=<file>} to write the host outcome of every such case for review.
 */
class CharacterSheetRulesParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<List<String>> GROUPS = new ArrayList<>();

    static {
        for (String trait : HostActor.TRAITS) GROUPS.add(List.of("trait." + trait, "traits"));
        GROUPS.add(List.of("proficiency"));
        GROUPS.add(List.of("loadoutMax"));
    }

    static JsonNode fixture() throws IOException {
        try (InputStream in = CharacterSheetRulesParityTest.class.getResourceAsStream("/daggerheart/automation-v2/host-stat-parity.json")) {
            assertNotNull(in, "host-stat-parity.json is missing");
            return JSON.readTree(in);
        }
    }

    private static Set<String> disabled(JsonNode item) {
        Set<String> out = new LinkedHashSet<>();
        item.path("disabledActors").forEach(id -> out.add(id.textValue()));
        return out;
    }

    /** The host's outcome in the fixture's shape. */
    static ObjectNode outcome(JsonNode item) {
        JsonNode sheet = item.get("sheet");
        int fear = item.get("fear").intValue();
        Set<String> disabled = disabled(item);
        CharacterSheetRules.HostTotals totals = CharacterSheetRules.hostTotals(sheet, fear, disabled);
        ObjectNode out = JSON.createObjectNode();
        ObjectNode traits = out.putObject("traits");
        totals.traits().forEach(traits::put);
        out.put("spellcast", totals.spellcast());
        out.put("proficiency", totals.proficiency());
        out.put("loadoutMax", totals.loadoutCapacity());
        ObjectNode problems = out.putObject("problems");
        for (List<String> group : GROUPS) {
            List<PassiveStatFold.Contribution> rows = CharacterSheetRules.statProblems(sheet, fear, disabled, group);
            if (rows.isEmpty()) continue;
            ArrayNode list = problems.putArray(String.join(",", group.stream().sorted().toList()));
            for (PassiveStatFold.Contribution row : rows) list.addObject().put("label", row.label()).put("problem", row.problem());
        }
        // Task R2: the browser's Evasion, Armor Score and thresholds, computed on the host (BrowserStatRules).
        BrowserStatRules browser = CharacterSheetRules.browserRules(sheet, fear, disabled);
        out.putObject("derived").put("evasion", browser.evasion()).put("armorScore", browser.armorScore())
                .put("majorThreshold", browser.majorThreshold()).put("severeThreshold", browser.severeThreshold());
        return out;
    }

    /** The host outcome a case expects: its {@code host} block where present, with the browser's derived values. */
    static JsonNode expected(JsonNode item) {
        if (!item.has("host")) return item.get("expect");
        ObjectNode host = item.get("host").deepCopy();
        host.set("derived", item.get("expect").get("derived"));
        return host;
    }

    private static boolean hostDiffers(JsonNode item) {
        return item.has("hostV1Divergence") || item.has("hostOnly");
    }

    @TestFactory
    Stream<DynamicTest> hostTotalsMatchTheBrowser() throws IOException {
        JsonNode fixture = fixture();
        String out = System.getProperty("p3.hostOut");
        if (out != null && !out.isBlank()) {
            ObjectNode dump = JSON.createObjectNode();
            for (JsonNode item : fixture.get("cases")) if (hostDiffers(item)) dump.set(item.get("name").textValue(), outcome(item));
            Files.writeString(Path.of(out), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(dump));
        }
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode item : fixture.get("cases")) {
            tests.add(DynamicTest.dynamicTest(item.get("name").textValue(), () -> {
                assertEquals(hostDiffers(item), item.has("host"), "a case has a host block exactly when it names why the host differs");
                if (item.has("host")) assertFalse(Js.deepEqual(item.get("host"), item.get("expect")), "a host block must differ from expect");
                JsonNode expected = expected(item);
                JsonNode actual = outcome(item);
                assertTrue(Js.deepEqual(expected, actual), () -> "expected " + expected + "\n but got " + actual);
            }));
        }
        assertTrue(tests.size() >= 30);
        return tests.stream();
    }

    @Test
    void everyHostDivergenceIsLimitedToTheV1SourcesOrTheSubset() throws IOException {
        int matched = 0;
        for (JsonNode item : fixture().get("cases")) {
            if (!item.has("v2")) continue;
            // Converting the sources whose v1 host rules differ makes the host match the browser exactly.
            if (!item.has("hostV1Divergence")) matched++;
        }
        // all-v2 and "host-divergent sources as v2" in each of the four scenarios, plus the host-safe split where it is safe.
        assertTrue(matched >= 8, "mixed and all-v2 cases must match the browser on the host");
    }

    @Test
    void v1OnlyTotalsAreUnchangedFromBeforeP3() throws IOException {
        int compared = 0;
        for (JsonNode item : fixture().get("cases")) {
            if (!item.has("v2") || item.get("v2").size() > 0) continue;
            ObjectNode sheet = (ObjectNode) item.get("sheet");
            int fear = item.get("fear").intValue();
            Set<String> disabled = disabled(item);
            for (String trait : HostActor.TRAITS)
                assertEquals(LegacyCharacterSheetRules.traitTotal(sheet, trait, fear), CharacterSheetRules.traitTotal(sheet, trait, fear, disabled));
            assertEquals(LegacyCharacterSheetRules.spellcastTotal(sheet, fear), CharacterSheetRules.spellcastTotal(sheet, fear, disabled));
            assertEquals(LegacyCharacterSheetRules.proficiencyTotal(sheet, fear), CharacterSheetRules.proficiencyTotal(sheet, fear, disabled));
            ObjectNode crowded = sheet.deepCopy();
            for (int i = 0; i < 12; i++) {
                ObjectNode previous = JSON.createObjectNode();
                assertEquals(LegacyCharacterSheetRules.problem(crowded, previous, false, fear),
                        CharacterSheetRules.problem(crowded, previous, false, fear, disabled), item.get("name") + " with " + crowded.path("loadout").size() + " cards");
                crowded.withArray("loadout").addObject().put("name", "Extra " + i).put("domain", "Blade");
            }
            compared++;
        }
        assertEquals(4, compared);
    }

    @Test
    void checkedTotalsFailVisiblyWhenAV2SourceCannotBeEvaluated() throws IOException {
        for (JsonNode item : fixture().get("cases")) {
            JsonNode problems = (item.has("host") ? item.get("host") : item.get("expect")).get("problems");
            JsonNode sheet = item.get("sheet");
            int fear = item.get("fear").intValue();
            Set<String> disabled = disabled(item);
            CharacterSheetRules.HostTotals totals = CharacterSheetRules.hostTotals(sheet, fear, disabled);
            if (problems.has("proficiency")) {
                IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                        () -> CharacterSheetRules.proficiencyTotal(sheet, fear, disabled));
                assertTrue(error.getMessage().contains(problems.get("proficiency").get(0).get("problem").textValue()), error.getMessage());
            } else {
                assertEquals(totals.proficiency(), CharacterSheetRules.proficiencyTotal(sheet, fear, disabled));
            }
            for (String trait : HostActor.TRAITS) {
                if (problems.has("trait." + trait + ",traits"))
                    assertThrows(IllegalArgumentException.class, () -> CharacterSheetRules.traitTotal(sheet, trait, fear, disabled));
                else assertEquals(totals.traits().get(trait), CharacterSheetRules.traitTotal(sheet, trait, fear, disabled));
            }
            if (problems.has("loadoutMax")) {
                assertThrows(IllegalArgumentException.class, () -> CharacterSheetRules.loadoutCapacity(sheet, fear, disabled));
            } else {
                assertEquals(totals.loadoutCapacity(), CharacterSheetRules.loadoutCapacity(sheet, fear, disabled));
            }
        }
    }

    @Test
    void saveCheckNamesCapacityBonusesThatCannotBeEvaluated() throws IOException {
        JsonNode item = null;
        for (JsonNode candidate : fixture().get("cases"))
            if (candidate.get("name").textValue().equals("problem: v2 source without an instance ID")) item = candidate;
        assertNotNull(item);
        ObjectNode sheet = item.get("sheet").deepCopy();
        assertEquals(null, CharacterSheetRules.problem(sheet, JSON.createObjectNode(), false, 0, Set.of()));
        for (int i = 0; i < 6; i++) sheet.withArray("loadout").addObject().put("name", "Card " + i).put("domain", "Blade");
        String problem = CharacterSheetRules.problem(sheet, JSON.createObjectNode(), false, 0, Set.of());
        assertNotNull(problem);
        assertTrue(problem.contains("Fresh: This v2 source has no instance ID yet"), problem);
    }

    @Test
    void sessionDisabledActorsComeFromTheCampaign() {
        Campaign campaign = new Campaign();
        Campaign.Actor on = new Campaign.Actor();
        on.setId("on");
        Campaign.Actor off = new Campaign.Actor();
        off.setId("off");
        off.setDisabled(true);
        campaign.getActors().addAll(List.of(on, off));
        assertEquals(Set.of("off"), CharacterSheetRules.disabledActors(campaign));
    }

    @Test
    void effectFeaturesAndBorrowedCardsFromDisabledActorsDoNotCountOnTheHost() throws IOException {
        JsonNode item = null;
        for (JsonNode candidate : fixture().get("cases"))
            if (candidate.get("name").textValue().startsWith("disabled actor:")) item = candidate;
        assertNotNull(item);
        JsonNode sheet = item.get("sheet");
        assertEquals(Set.of("ally"), disabled(item));
        // Gift (from the disabled ally) is skipped; Own Gift (from an enabled actor) counts.
        assertEquals(2, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of("ally")));
        assertEquals(2, CharacterSheetRules.traitTotal(sheet, "Knowledge", 0, Set.of("ally")));
        // With nobody disabled both effect features and the borrowed card count.
        assertEquals(5, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()));
        assertEquals(6, CharacterSheetRules.traitTotal(sheet, "Knowledge", 0, Set.of()));
    }
}
