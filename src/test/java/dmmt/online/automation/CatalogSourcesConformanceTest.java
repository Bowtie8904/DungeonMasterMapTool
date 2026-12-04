package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the shared cases in {@code validation-conformance.json}; validation-conformance.test.ts runs the same file
 * against the TypeScript loader, so both must report identical sources or diagnostics.
 */
class CatalogSourcesConformanceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DIRECTORY = "/daggerheart/automation-v2/";

    static JsonNode resource(String name) throws IOException {
        try (InputStream in = CatalogSourcesConformanceTest.class.getResourceAsStream(DIRECTORY + name)) {
            assertNotNull(in, name);
            return MAPPER.readTree(in);
        }
    }

    private static CatalogSources.Options options(JsonNode options) throws IOException {
        if (options == null) return CatalogSources.Options.NONE;
        JsonNode handlers = options.get("handlers");
        if (handlers != null && handlers.isTextual()) handlers = resource(handlers.textValue());
        List<JsonNode> templates = new ArrayList<>();
        options.path("templates").forEach(templates::add);
        Map<String, List<String>> catalogs = null;
        if (options.has("catalogs")) {
            catalogs = new LinkedHashMap<>();
            for (var field : options.get("catalogs").properties()) {
                List<String> ids = new ArrayList<>();
                field.getValue().forEach(id -> ids.add(id.textValue()));
                catalogs.put(field.getKey(), ids);
            }
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (var field : options.path("params").properties()) params.put(field.getKey(), field.getValue().textValue());
        return new CatalogSources.Options(handlers, templates, catalogs, params);
    }

    /** {@code text}, or {@code textParts} as [text, count] pairs concatenated as repeated text. */
    private static String text(JsonNode input) {
        if (input.has("text")) return input.get("text").textValue();
        StringBuilder text = new StringBuilder();
        for (JsonNode part : input.get("textParts")) text.append(part.get(0).textValue().repeat(part.get(1).intValue()));
        return text.toString();
    }

    static JsonNode outcome(JsonNode item) throws IOException {
        JsonNode input = item.get("input");
        CatalogSources.Options options = options(item.get("options"));
        ObjectNode result = MAPPER.createObjectNode();
        try {
            List<CatalogSources.Source> sources = input.has("text") || input.has("textParts")
                    ? CatalogSources.validate(text(input), options)
                    : CatalogSources.validate(input.has("file") ? resource(input.get("file").textValue()) : input.get("catalog"), options);
            ArrayNode list = result.putArray("sources");
            for (CatalogSources.Source source : sources) {
                ObjectNode node = list.addObject().put("path", source.path()).put("kind", source.kind());
                if (source.entryId() != null) node.put("entryId", source.entryId());
                if (source.name() != null) node.put("name", source.name());
            }
        } catch (CatalogValidationException e) {
            ArrayNode list = result.putArray("diagnostics");
            for (Diagnostic diagnostic : e.diagnostics()) {
                ObjectNode node = list.addObject().put("path", diagnostic.path()).put("code", diagnostic.code());
                if (!diagnostic.code().equals("json")) node.put("message", diagnostic.message());
                if (diagnostic.category() != null && !diagnostic.category().isEmpty()) node.put("category", diagnostic.category());
                if (diagnostic.entryId() != null && !diagnostic.entryId().isEmpty()) node.put("entryId", diagnostic.entryId());
                if (diagnostic.entryName() != null && !diagnostic.entryName().isEmpty()) node.put("entryName", diagnostic.entryName());
            }
        }
        return result;
    }

    @Test
    void casesAreUniquelyNamedAndCoverBothOutcomes() throws IOException {
        JsonNode cases = resource("validation-conformance.json").get("cases");
        Set<String> names = new HashSet<>();
        boolean valid = false;
        boolean invalid = false;
        for (JsonNode item : cases) {
            assertTrue(names.add(item.get("name").textValue()), item.get("name").textValue());
            valid |= item.get("expect").has("sources");
            invalid |= item.get("expect").has("diagnostics");
        }
        assertTrue(valid && invalid);
    }

    @TestFactory
    Stream<DynamicTest> sharedCasesMatchTheTypeScriptValidator() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode item : resource("validation-conformance.json").get("cases"))
            tests.add(DynamicTest.dynamicTest(item.get("name").textValue(),
                    () -> assertEquals(item.get("expect"), outcome(item), item.get("name").textValue())));
        return tests.stream();
    }
}
