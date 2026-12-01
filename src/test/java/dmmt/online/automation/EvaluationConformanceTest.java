package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the shared cases in {@code evaluation-conformance.json} against {@link HostEvaluator}; the TypeScript
 * evaluation-conformance.test.ts runs the same file against evaluate.ts. Java must produce each case's {@code host}
 * outcome when present (expressions outside the host subset), otherwise its {@code expect} outcome.
 */
class EvaluationConformanceTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Object TYPESCRIPT_ONLY = new Object();

    private static JsonNode fixture() throws IOException {
        return CatalogSourcesConformanceTest.resource("evaluation-conformance.json");
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(item -> out.add(item.textValue()));
        return out;
    }

    /** Fixture JSON to a runtime value (see the fixture's description for the tags). */
    static Object decode(JsonNode json) {
        if (json.isArray()) {
            List<Object> items = new ArrayList<>();
            json.forEach(item -> items.add(decode(item)));
            return Collections.unmodifiableList(items);
        }
        if (!json.isObject()) return HostValues.fromJson(json);
        if (json.path("$absent").asBoolean(false)) return HostValues.Opt.ABSENT;
        if (json.has("$present")) return HostValues.Opt.of(decode(json.get("$present")));
        if (json.path("$number").asText("").equals("-0")) return -0.0;
        if (json.has("$repeat")) {
            Object item = decode(json.get("$repeat").get(0));
            return Collections.nCopies(json.get("$repeat").get(1).intValue(), item);
        }
        if (json.has("$entity")) return TYPESCRIPT_ONLY;
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String key : Js.keys(json)) fields.put(key, decode(json.get(key)));
        return HostValues.record(fields);
    }

    /** A runtime value as tagged fixture JSON. */
    static JsonNode encode(Object value) {
        if (value instanceof Double number && number == 0 && Double.doubleToRawLongBits(number) != 0)
            return JSON.objectNode().put("$number", "-0");
        if (value instanceof List<?> list) {
            ArrayNode out = JSON.arrayNode();
            list.forEach(item -> out.add(encode(item)));
            return out;
        }
        if (value instanceof HostValues.Opt opt)
            return opt.present() ? JSON.objectNode().set("$present", encode(opt.value())) : JSON.objectNode().put("$absent", true);
        if (value instanceof HostValues.Fields fields) {
            ObjectNode out = JSON.objectNode();
            for (String key : fields.keys()) out.set(key, encode(fields.get(key)));
            return out;
        }
        return HostValues.toJson(value);
    }

    private static HostActor.Stats stats(JsonNode json) {
        return new HostActor.Stats() {
            @Override public double proficiency() { return json.get("proficiency").doubleValue(); }
            @Override public double spellcast() { return json.get("spellcast").doubleValue(); }
            @Override public double evasion() { return json.get("evasion").doubleValue(); }
            @Override public double armorScore() { return json.get("armorScore").doubleValue(); }
            @Override public double majorThreshold() { return json.get("majorThreshold").doubleValue(); }
            @Override public double severeThreshold() { return json.get("severeThreshold").doubleValue(); }
            @Override public double trait(String name) { return json.get("traits").get(name).doubleValue(); }
        };
    }

    static JsonNode outcome(JsonNode fixture, JsonNode item) {
        JsonNode defaults = fixture.get("defaults");
        JsonNode sheet = fixture.get("sheets").get(item.path("sheet").asText(defaults.get("sheet").textValue()));
        JsonNode stats = fixture.get("stats").get(item.path("stats").asText(defaults.get("stats").textValue()));
        Map<String, Object> roots = new LinkedHashMap<>();
        for (JsonNode source : List.of(defaults.get("roots"), item.path("roots")))
            for (String key : Js.keys(source.isObject() ? source : JSON.objectNode())) roots.put(key, decode(source.get(key)));
        Set<String> disabled = new HashSet<>(strings(item.path("disabledActors")));
        try {
            HostEnv env = HostEnv.forSheet(sheet, defaults.get("actor").textValue(), stats(stats), disabled, roots);
            Object value = item.has("expr") ? HostEvaluator.evaluate(item.get("expr").textValue(), env)
                    : HostEvaluator.evaluateValue(item.get("value"), env);
            return JSON.objectNode().set("value", encode(value));
        } catch (EvaluationException e) {
            ObjectNode error = JSON.objectNode().put("code", e.code()).put("message", e.getMessage());
            return JSON.objectNode().set("error", error);
        }
    }

    @Test
    void subsetListsMatchTheFixture() throws IOException {
        JsonNode subset = fixture().get("subset");
        assertEquals(HostSubset.FUNCTIONS, strings(subset.get("functions")));
        assertEquals(HostSubset.EXCLUDED_FUNCTIONS, strings(subset.get("excludedFunctions")));
        assertEquals(HostSubset.OPERATORS, strings(subset.get("operators")));
        assertEquals(HostSubset.ROOTS, strings(subset.get("roots")));
        assertEquals(HostSubset.EXCLUDED_ROOTS, strings(subset.get("excludedRoots")));
    }

    @TestFactory
    Stream<DynamicTest> sharedCases() throws IOException {
        JsonNode fixture = fixture();
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode item : fixture.get("cases")) {
            JsonNode expected = item.has("host") ? item.get("host") : item.get("expect");
            tests.add(DynamicTest.dynamicTest(item.get("name").textValue(), () -> {
                JsonNode actual = outcome(fixture, item);
                assertTrue(Js.deepEqual(expected, actual), () -> "expected " + expected + " but got " + actual);
            }));
        }
        assertTrue(tests.size() > 200);
        return tests.stream();
    }

    @Test
    void numericResultsReadByHostCallersAreChecked() {
        assertEquals(3.0, HostEvaluator.number(3.0, "amount"));
        EvaluationException error = assertThrows(EvaluationException.class, () -> HostEvaluator.number(true, "amount"));
        assertEquals("amount: expected a finite number, got boolean true", error.getMessage());
        error = assertThrows(EvaluationException.class, () -> HostEvaluator.bool(HostValues.Opt.ABSENT, "condition"));
        assertEquals("type", error.code());
        assertEquals("condition: expected a boolean, got absent optional", error.getMessage());
        assertEquals(new Diagnostic("/rules/0/condition", "type", "condition: expected a boolean, got absent optional"),
                error.diagnostic("/rules/0/condition"));
    }

    @Test
    void malformedSheetsFailVisibly() {
        ObjectNode sheet = (ObjectNode) new ObjectMapper().valueToTree(Map.of("name", "X", "level", 2));
        EvaluationException error = assertThrows(EvaluationException.class,
                () -> HostActor.fromSheet(sheet, "self", null));
        assertEquals("value", error.code());
        assertEquals("Sheet field proficiency.on must be a number", error.getMessage());
        ObjectNode broken = JSON.objectNode();
        broken.putArray("loadout").addObject().put("name", "No Domain");
        error = assertThrows(EvaluationException.class, () -> SheetQueries.fromSheet(broken, Set.of()).loadoutCount("Arcana"));
        assertEquals("Sheet field domain card domain must be a string", error.getMessage());
    }
}
