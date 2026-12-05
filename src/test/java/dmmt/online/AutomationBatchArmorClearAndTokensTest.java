package dmmt.online;

import dmmt.online.text.TextTemplates;
import dmmt.online.text.TextCatalog;
import dmmt.testkit.Json;
import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batches the browser runtime builds for an armor with an armor.cleared rule (Test Overflow Armor), an ally-damage reaction's
 * damage rule (Test Ally Damage Reaction Card) and a cast that spends tokens (Test Cast Token Card) apply on the host and leave
 * the sheet as each scenario expects: an action's Armor clear gains the armor's Hope (on every Armor clear), the reaction's
 * damage rule marks its Stress, and the cast spends its tokens with the roll that records them ({@code v2record:tokens:<n>}).
 * The host's own Armor clears read the armor's armor.cleared rule through {@link ArmorFeatureRules#armorClearedSteps}.
 */
class AutomationBatchArmorClearAndTokensTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode ARMOR = TestCatalogs.entry("armor", "test-overflow-armor");
    private static final JsonNode REACTION = TestCatalogs.entry("domain-cards", "test-ally-damage-reaction-card");
    private static final JsonNode CAST = TestCatalogs.entry("domain-cards", "test-cast-token-card");
    private static final String POOL = "test-cast-tokens";

    /** One batch: the sheet before it, the request and the sheet values it leaves ({@code hope}, {@code armor}, ...). */
    private record Scenario(String name, ObjectNode start, ObjectNode request, ObjectNode expected) {
    }

    private static ObjectNode sheet(JsonNode start) {
        return Sheets.heroWithAllFields(start);
    }

    private static Map<String, ObjectNode> sheets(ObjectNode sheet) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    /** A sheet with the given tracks (Hope, Armor and Stress marked, with their slots). */
    private static ObjectNode start(int level, int stress, int hope, int armor, int armorSlots) {
        return Sheets.blank().level(level).track("hp", 2, 6, 12).track("stress", stress, 6, 12).track("hope", hope, 6, 6)
                .track("armorTrack", armor, armorSlots, 12).build();
    }

    /** A test feature whose action clears {@code amount} Armor, and the overflow armor worn. */
    private static ObjectNode armorStart(int hope, int armor, int armorSlots, int amount) {
        ObjectNode start = start(9, 4, hope, armor, armorSlots);
        start.withArray("features").add(Json.obj("""
                {'source':'Test','name':'Mend','text':'','instanceId':'feat-4','automation':{'rules':[{'id':'action-mend','label':'Mend',
                 'trigger':{'type':'action','timing':'action','visibility':'sheet'},
                 'steps':[{'type':'change','operation':'clear','resource':{'track':'armor'},'amount':%d}],
                 'texts':{'button':'Mend','reportTitle':'{source} - Mend'}}]}}""".formatted(amount)));
        ObjectNode worn = start.putObject("activeArmor").put("name", ARMOR.path("name").asText()).put("tier", ARMOR.path("tier").asInt());
        ARMOR.path("armor").properties().forEach(field -> worn.set(field.getKey(), field.getValue()));
        worn.set("feature", ARMOR.path("feature").deepCopy());
        worn.set("automation", ARMOR.path("automation").deepCopy());
        worn.put("instanceId", "armor-3");
        return start;
    }

    /** A loadout row of a test card entry. */
    private static ObjectNode card(JsonNode entry) {
        return Json.obj().put("name", entry.path("name").asText()).put("level", entry.path("level").asInt())
                .put("domain", entry.path("domain").asText()).put("type", entry.path("cardType").asText())
                .put("recall", entry.path("recall").asInt()).put("text", "").put("instanceId", "card-1")
                .set("automation", entry.path("automation").deepCopy());
    }

    private static ObjectNode request(String key, String name, String kind, String rule) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "pc-1").put("label", name).put("rule", rule);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        return request;
    }

    private static ObjectNode change(ObjectNode request, String type, String track) {
        ObjectNode op = request.withArray("operations").addObject().put("type", type);
        op.putObject("resource").putObject("resource").put("actor", "pc-1").put("track", track);
        return op;
    }

    private static List<Scenario> scenarios() {
        List<Scenario> out = new ArrayList<>();
        // An over-clear: 4 requested, 3 marked, so the armor's rule gains 1 Hope and reports it under the armor's source.
        ObjectNode over = request("feat-4", "Mend", "feature", "action-mend");
        ((ObjectNode) over.path("sources")).putObject("armor-3").putNull("expected").put("kind", "armor").put("name", ARMOR.path("name").asText());
        change(over, "change", "armor").put("operation", "clear").put("requested", 4).put("amount", 3).put("before", 3).put("after", 0);
        change(over, "change", "hope").put("operation", "gain").put("requested", 1).put("amount", 1).put("before", 3).put("after", 4);
        over.withArray("operations").addObject().put("type", "report").put("source", "armor-3")
                .put("text", gainedHope(ARMOR.path("feature").path("name").asText(), 1));
        out.add(new Scenario("over-clear gains Hope", armorStart(3, 3, 5, 4), over, Json.obj("{'hope':4,'armor':0}")));
        // An exact clear gains nothing.
        ObjectNode exact = request("feat-4", "Mend", "feature", "action-mend");
        change(exact, "change", "armor").put("operation", "clear").put("requested", 0).put("amount", 0).put("before", 1).put("after", 1);
        out.add(new Scenario("exact clear gains nothing", armorStart(6, 1, 1, 0), exact, Json.obj("{'hope':6,'armor':1}")));
        // The reaction's damage rule marks a Stress.
        ObjectNode reactionStart = start(3, 0, 4, 1, 3);
        reactionStart.withArray("loadout").add(card(REACTION));
        ObjectNode damage = request("card-1", REACTION.path("name").asText(), "card", "trigger-damage");
        change(damage, "spend", "stress").put("amount", 1).put("before", 0).put("after", 1);
        out.add(new Scenario("reaction damage marks a Stress", reactionStart, damage, Json.obj("{'stress':1}")));
        // The cast spends 2 of 3 tokens with the roll that records them.
        out.add(new Scenario("the cast spends its tokens", castStart(), cast(), Json.obj("{'pool':'" + POOL + "','value':1}")));
        return out;
    }

    private static ObjectNode castStart() {
        ObjectNode start = start(3, 1, 4, 1, 3);
        start.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 2);
        start.set("traits", Json.array("""
                [{'name':'Agility','mod':2,'marked':false,'spellcast':false},{'name':'Strength','mod':-1,'marked':false,'spellcast':false},
                 {'name':'Finesse','mod':1,'marked':true,'spellcast':false},{'name':'Instinct','mod':3,'marked':true,'spellcast':true},
                 {'name':'Presence','mod':0,'marked':false,'spellcast':false},{'name':'Knowledge','mod':0,'marked':false,'spellcast':false}]"""));
        start.withArray("loadout").add(card(CAST));
        start.putObject("resources").put(POOL, 3);
        return start;
    }

    private static ObjectNode cast() {
        String name = CAST.path("name").asText();
        ObjectNode cast = request("card-1", name, "card", "action-cast");
        ObjectNode spend = cast.withArray("operations").addObject().put("type", "spend").put("amount", 2).put("before", 3).put("after", 1);
        spend.putObject("resource").putObject("resource").put("actor", "pc-1").put("pool", POOL);
        ObjectNode roll = Json.obj("""
                {'kind':'action','weapon':false,'magic':false,'weaponName':'','weaponRange':'','ownWeapon':false,'damageSource':'',
                 'spellCard':'','spellDomain':'','attackOutcome':'','total':16,'hasDuality':true,'hope':9,'fear':4,'critical':false,
                 'outcome':'hope','successKnown':true,'success':true,'difficulty':12,
                 'dice':[{'face':9,'sides':12,'kept':true,'source':'Hope die','pool':'hope'},
                         {'face':4,'sides':12,'kept':true,'source':'Fear die','pool':'fear'}],'faces':[9,4]}""");
        ArrayNode tags = roll.putArray("tags");
        for (String tag : List.of("action", "featureAction:card:" + name + ":cast", "trait:Instinct", "spellcast", "card:" + name, "v2record:tokens:2"))
            tags.add(tag);
        cast.withArray("operations").addObject().put("type", "requestRoll").putObject("roll").set("roll", roll);
        return cast;
    }

    @Test
    void batchesLeaveTheSheetAsExpected() throws Exception {
        List<Scenario> scenarios = scenarios();
        assertEquals(4, scenarios.size());
        for (Scenario scenario : scenarios) {
            String name = scenario.name();
            ObjectNode sheet = sheet(scenario.start());
            AutomationBatch.apply(scenario.request(), "pc-1", sheets(sheet), 0);
            JsonNode expected = scenario.expected();
            if (expected.has("hope")) assertEquals(expected.path("hope").asInt(), sheet.path("hope").path("on").asInt(), name + ": Hope");
            if (expected.has("armor")) assertEquals(expected.path("armor").asInt(), sheet.path("armorTrack").path("on").asInt(), name + ": Armor");
            if (expected.has("stress")) assertEquals(expected.path("stress").asInt(), sheet.path("stress").path("on").asInt(), name + ": Stress");
            // The token cast spends the card's pool.
            if (expected.has("pool"))
                assertEquals(expected.path("value").asInt(), sheet.path("resources").path(expected.path("pool").asText()).asInt(), name + ": pool");
        }
        // The over-clear batch carries the Hope gain and the armor's report line (a report of the armor's source).
        JsonNode over = scenarios.get(0).request().path("operations");
        assertTrue(over.toString().contains("\"track\":\"hope\""), over.toString());
        String armorKey = scenarios.get(0).start().path("activeArmor").path("instanceId").asText();
        boolean reported = false;
        for (JsonNode operation : over)
            reported |= "report".equals(operation.path("type").asText()) && armorKey.equals(operation.path("source").asText());
        assertTrue(reported, over.toString());
    }

    @Test
    void aStaleHopeValueRefusesTheWholeBatch() throws Exception {
        // The server applies a batch to copies of the stored sheets and saves nothing when it is refused (AutomationBatchTest).
        Scenario scenario = scenarios().get(0);
        ObjectNode sheet = sheet(scenario.start());
        sheet.withObject("/hope").put("on", sheet.path("hope").path("on").asInt() == 0 ? 1 : 0);
        AutomationBatch.Rejection rejection = assertThrows(AutomationBatch.Rejection.class,
                () -> AutomationBatch.apply(scenario.request(), "pc-1", sheets(sheet), 0));
        assertTrue(rejection.getMessage().contains("changed"), rejection.getMessage());
    }

    /**
     * A workflow clearing ANOTHER character's Armor (a target action) runs that character's armor.cleared rule on the host, in the
     * same batch: the browser stages only the acting character's (it holds no other character's sources). The target's armor rule
     * applies on every Armor clear, whoever clears it.
     */
    @Test
    void aTargetAlliesArmorClearRunsTheAlliesArmorRuleOnTheHost() throws Exception {
        Scenario scenario = scenarios().get(0);
        ObjectNode request = scenario.request().deepCopy();
        ArrayNode operations = MAPPER.createArrayNode();
        ObjectNode clear = null;
        for (JsonNode op : request.path("operations"))
            if ("change".equals(op.path("type").asText()) && "armor".equals(op.path("resource").path("resource").path("track").asText()))
                clear = (ObjectNode) op.deepCopy();
        assertTrue(clear != null);
        ((ObjectNode) clear.path("resource").path("resource")).put("actor", "pc-2");
        operations.add(clear);
        request.set("operations", operations);
        request.remove("reports");
        for (boolean over : new boolean[] {true, false}) {
            ObjectNode actor = sheet(scenario.start());
            ObjectNode ally = sheet(scenario.start()).put("name", "Ally");
            ally.withObject("/hope").put("on", 2);
            int before = clear.path("before").asInt();
            int requested = clear.path("requested").asInt();
            // An exact clear (nothing beyond the marked slots) gains nothing.
            if (!over) {
                clear.put("requested", before);
                ally.withObject("/armorTrack").put("on", before);
            }
            Map<String, ObjectNode> sheets = new LinkedHashMap<>();
            sheets.put("pc-1", actor);
            sheets.put("pc-2", ally);
            AutomationBatch.Result result = AutomationBatch.apply(request, "pc-1", sheets, 0);
            assertEquals(0, ally.path("armorTrack").path("on").asInt());
            assertEquals(over && requested > before ? 3 : 2, ally.path("hope").path("on").asInt(), "over " + over);
            assertEquals(scenario.start().path("hope").path("on").asInt(), actor.path("hope").path("on").asInt());
            String label = scenario.start().path("activeArmor").path("feature").path("name").asText();
            assertEquals(over ? List.of(TextCatalog.sharedText("report.otherActor", Map.of("actor", "Ally", "line", gainedHope(label, 1)))) : List.of(),
                    result.reports());
        }
    }

    /** An armor rule's "gained Hope" report line, in the shared report.literal.gain format of the texts in use. */
    private static String gainedHope(String label, int amount) {
        return TextCatalog.sharedText("report.literal.gain", Map.of("label", label, "amount", amount, "resource", TextTemplates.trackNoun("hope", amount)));
    }

    @Test
    void theHostsArmorClearsReadTheArmorsOverflowRule() throws Exception {
        // A test armor whose armor.cleared rule gains 1 Hope when a clear asks for more than it clears.
        JsonNode reservoir = ARMOR;
        assertTrue(reservoir.path("automation").has("rules"));
        for (int hope = 0; hope <= 6; hope++)
            for (int requested = 0; requested <= 3; requested++)
                for (int cleared = 0; cleared <= requested; cleared++) {
                    ObjectNode sheet = MAPPER.createObjectNode();
                    sheet.putObject("hope").put("on", hope).put("slots", 6);
                    sheet.putObject("armorTrack").put("on", 0).put("slots", 4);
                    ObjectNode armor = sheet.putObject("activeArmor").put("name", reservoir.path("name").asText()).put("instanceId", "armor-1");
                    armor.set("feature", reservoir.path("feature"));
                    armor.set("automation", reservoir.path("automation").deepCopy());
                    List<String> lines = new ArrayList<>();
                    for (JsonNode step : ArmorFeatureRules.armorClearedSteps(sheet, requested, cleared, 0, Set.of()))
                        lines.add(ArmorFeatureRules.applyLiteralTrackChange(sheet, step, ArmorFeatureRules.reportLabel(sheet)));
                    // 1 Hope when the clear asked for more than it cleared, reported under the armor feature's name.
                    int gained = requested > cleared ? Math.min(1, 6 - hope) : 0;
                    assertEquals(hope + gained, sheet.path("hope").path("on").asInt(), hope + "/" + requested + "/" + cleared);
                    assertEquals(requested > cleared ? List.of(gainedHope(reservoir.path("feature").path("name").asText(), gained)) : List.of(), lines);
                }
    }
}
