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
 * P3: the host's stat totals ({@link CharacterSheetRules}) on the sheets of the shared fixture host-stat-parity.json (generated
 * by web/src/daggerheart/p3-host-stat-parity.test.ts): every case's sheet is v2 (task M2 retired the browser's v1 engine), and
 * the host gives the browser's totals and problem rows exactly.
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

    @TestFactory
    Stream<DynamicTest> hostTotalsMatchTheBrowser() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode item : fixture().get("cases")) {
            tests.add(DynamicTest.dynamicTest(item.get("name").textValue(), () -> {
                JsonNode expected = item.get("expect");
                JsonNode actual = outcome(item);
                assertTrue(Js.deepEqual(expected, actual), () -> "expected " + expected + "\n but got " + actual);
            }));
        }
        assertTrue(tests.size() >= 25);
        return tests.stream();
    }

    /**
     * The v1 fold fix's Proficiency floor: base 1 with a -2 modifier is derivedStat's 1 (the pre-R2 host gave 0), while
     * Deathrun keeps deathrunProficiency's floor of 0.
     */
    @Test
    void proficiencyFloorIsTheBrowsersOneExceptForDeathrun() throws IOException {
        ObjectNode sheet = (ObjectNode) JSON.readTree("""
                {"name":"Low","level":1,"proficiency":{"on":1},"traits":[],"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                 "hope":{"on":2,"slots":6},"armorTrack":{"on":0,"slots":0},
                 "features":[{"name":"Burden","instanceId":"f1","automation":{"rules":[{"id":"burden","trigger":{"type":"passive"},
                   "steps":[{"type":"modify","stat":"proficiency","value":-2}]}]}}]}""");
        assertEquals(1, CharacterSheetRules.proficiencyTotal(sheet, 0, Set.of()));
        assertEquals(0, CharacterSheetRules.deathrunProficiency(sheet, 0, Set.of()));
    }

    /**
     * The checked totals fail exactly where the shown totals have a problem row, naming it: a v2 source that cannot be evaluated.
     */
    @Test
    void checkedTotalsFailVisiblyWhenASourceCannotBeEvaluated() throws IOException {
        int failing = 0;
        for (JsonNode item : fixture().get("cases")) {
            JsonNode problems = outcome(item).get("problems");
            if (!problems.isEmpty()) failing++;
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
        assertTrue(failing > 0, "the fixture's problem cases fail visibly");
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

}
