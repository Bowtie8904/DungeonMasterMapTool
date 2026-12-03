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
        if (json.has("$entity")) return new HostValues.EntityHandle("src", json.get("$entity").textValue());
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
            String actor = defaults.get("actor").textValue();
            HostEnv sheetEnv = HostEnv.forSheet(sheet, actor, stats(stats), disabled, roots);
            // As the TypeScript harness: every entity is an Imp with 3 HP, and resource(id) is a local resource of `src`.
            HostEnv env = new HostEnv() {
                @Override public HostActor actor() { return sheetEnv.actor(); }
                @Override public Object root(String name) { return sheetEnv.root(name); }
                @Override public SheetQueries queries() { return sheetEnv.queries(); }
                @Override public Object resource(String id) { return HostValues.ResourceHandle.local(actor, "src", id); }
                @Override public HostValues.Fields entity(HostValues.EntityHandle ref) {
                    return HostValues.record(Map.of("id", ref.id(), "kind", "imp", "name", "Imp", "stats", Map.of("hp", 3)));
                }
            };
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

    /** Task M3: shared cases whose expectation reads a v1 source, which the host no longer does. */
    private static final Set<String> V1_ONLY_CASES = Set.of("hasPool of a v1 resource definition");

    @TestFactory
    Stream<DynamicTest> sharedCases() throws IOException {
        JsonNode fixture = fixture();
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode item : fixture.get("cases")) {
            // Task M3: the host no longer reads v1 resource definitions, so a v1-only pool is no pool there; the browser keeps the
            // shared expectation until its v1 engine is retired (task M2).
            JsonNode expected = V1_ONLY_CASES.contains(item.get("name").textValue()) ? JSON.objectNode().put("value", false)
                    : item.has("host") ? item.get("host") : item.get("expect");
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

    private static HostEnv rootsOnly(Map<String, ?> roots) {
        return HostEnv.of(null, SheetQueries.fromSheet(JSON.objectNode(), Set.of()), roots);
    }

    @Test
    void callerRootsAreNormalized() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("bonus", 2);
        params.put("big", 3L);
        params.put("nested", Map.of("count", (short) 4));
        HostEnv env = rootsOnly(Map.of("params", params, "xs", List.of(1, 2, (byte) 3), "flag", true,
                "json", new ObjectMapper().valueToTree(Map.of("n", 5))));
        assertEquals(3.0, HostEvaluator.evaluate("params.bonus + 1", env));
        assertEquals(7.0, HostEvaluator.evaluate("params.big + params.nested.count", env));
        assertEquals(6.0, HostEvaluator.evaluate("sum(xs)", env));
        assertEquals(true, HostEvaluator.evaluate("contains(xs, 3) && flag", env));
        assertEquals(5.0, HostEvaluator.evaluate("json.n", env));
        assertEquals(HostValues.Opt.of(2.0), HostEvaluator.evaluate("at(xs, 1)", env));
    }

    @Test
    void unsupportedRootTypesFailWhenTheEnvironmentIsBuilt() {
        EvaluationException error = assertThrows(EvaluationException.class, () -> rootsOnly(Map.of("params", Map.of("bonus", 1.5f))));
        assertEquals("value", error.code());
        assertEquals("params.bonus: java.lang.Float is not a host runtime value", error.getMessage());
        error = assertThrows(EvaluationException.class, () -> rootsOnly(Map.of("xs", List.of(1, new java.math.BigDecimal("2")))));
        assertEquals("xs[1]: java.math.BigDecimal is not a host runtime value", error.getMessage());
        error = assertThrows(EvaluationException.class, () -> rootsOnly(Map.of("p", Map.of(1, 2))));
        assertEquals("p: record keys must be strings", error.getMessage());
    }

    @Test
    void customEnvironmentsAreNormalizedWhenRead() {
        HostEnv custom = new HostEnv() {
            @Override public HostActor actor() { return null; }
            @Override public Object root(String name) {
                return switch (name) {
                    case "n" -> 2;
                    case "bad" -> new Object();
                    case "lazy" -> HostValues.lazy(Map.of("x", () -> 4));
                    default -> null;
                };
            }
            @Override public SheetQueries queries() { return null; }
        };
        assertEquals(3.0, HostEvaluator.evaluate("n + 1", custom));
        assertEquals(5.0, HostEvaluator.evaluate("lazy.x + 1", custom));
        EvaluationException error = assertThrows(EvaluationException.class, () -> HostEvaluator.evaluate("bad == 1", custom));
        assertEquals("bad: java.lang.Object is not a host runtime value", error.getMessage());
    }

    @Test
    void disabledActorsAreRequired() {
        assertThrows(NullPointerException.class, () -> SheetQueries.fromSheet(JSON.objectNode(), null));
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
