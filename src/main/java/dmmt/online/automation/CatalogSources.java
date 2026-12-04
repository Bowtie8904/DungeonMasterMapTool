package dmmt.online.automation;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dmmt.online.automation.CatalogValidationException.reject;

/**
 * Host-side validation of mixed v1/v2 catalog envelopes, mirroring {@code loadCatalogSources} in
 * web/src/automation-v2/catalog.ts.
 *
 * <p>Automation is discriminated per explicit source: an {@code automation} object with its own {@code rules} is v2,
 * anything else is v1. A version-1 envelope may mix both; a version-2 envelope rejects v1 sources with
 * {@code v1-source}. v2 sources are validated against the shared schema and the semantic rules of validate.ts, with
 * the same JSON Pointer paths, codes and messages.</p>
 *
 * <p>The host has no v1 converter and does not run v2 automation: v1 sources stay on the existing v1 path and are left
 * out of the v2 check, exactly as TypeScript leaves out a v1 source it cannot convert. Validation never changes the
 * document.</p>
 */
public final class CatalogSources {
    public static final int MAX_TEXT_CHARS = 8 * 1024 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> RESERVED = Set.of("__proto__", "prototype", "constructor");

    private CatalogSources() { }

    /** Optional validation inputs, as {@code ValidationOptions} in schema.ts. */
    /**
     * {@code params} (task L3, {@code ValidationOptions.params}): the scalar types ({@code number}, {@code string},
     * {@code boolean}) of a held effect instance's saved bindings, which every source automation of the catalog reads as
     * {@code params}.
     */
    public record Options(JsonNode handlers, List<JsonNode> templates, Map<String, List<String>> catalogs, Map<String, String> params) {
        public static final Options NONE = new Options(null, List.of(), null);

        public Options {
            handlers = handlers == null ? JsonNodeFactory.instance.objectNode() : handlers;
            templates = templates == null ? List.of() : List.copyOf(templates);
            catalogs = catalogs == null ? null : Map.copyOf(catalogs);
            params = params == null ? Map.of() : Map.copyOf(params);
            for (String type : params.values())
                if (!List.of("number", "string", "boolean").contains(type)) throw new IllegalArgumentException("Unknown parameter type " + type);
        }

        public Options(JsonNode handlers, List<JsonNode> templates, Map<String, List<String>> catalogs) {
            this(handlers, templates, catalogs, null);
        }
    }

    /** One explicit automation source: its JSON Pointer, {@code v1} or {@code v2}, and its owning entry/name. */
    public record Source(String path, String kind, String entryId, String name) { }

    /** Whether an explicit automation value is a v2 source: an object that owns {@code rules}. */
    public static boolean isV2(JsonNode automation) {
        return automation != null && automation.isObject() && automation.has("rules");
    }

    /** Parses catalog text like {@code parseCatalogJson}: size, syntax, duplicate keys (after unescaping) and nesting. */
    public static JsonNode parse(String text) {
        if (text.length() > MAX_TEXT_CHARS) throw reject("", "limit", "Catalog text exceeds 8 Mi characters");
        JsonNode value;
        try {
            value = MAPPER.readTree(text);
        } catch (JsonProcessingException e) {
            throw reject("", "json", "Invalid JSON: " + e.getOriginalMessage());
        }
        if (value == null || value.isMissingNode()) throw reject("", "json", "Invalid JSON: Unexpected end of JSON input");
        try {
            try (JsonParser parser = MAPPER.getFactory().createParser(text)) {
                parser.nextToken();
                scan(parser, "", 0);
            }
            assertJson(value);
            return value;
        } catch (CatalogValidationException e) {
            throw new CatalogValidationException(e.diagnostics(), value);
        } catch (IOException e) {
            throw reject("", "json", "Invalid JSON: " + e.getMessage());
        }
    }

    private static void scan(JsonParser parser, String path, int depth) throws IOException {
        if (depth > 64) throw reject(path, "limit", "JSON nesting exceeds 64");
        JsonToken token = parser.currentToken();
        if (token == JsonToken.START_OBJECT) {
            Set<String> keys = new HashSet<>();
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                long offset = parser.currentTokenLocation().getCharOffset();
                String key = parser.currentName();
                String at = Js.pointer(path, key);
                if (!keys.add(key)) throw reject(at, "duplicate-key", "Duplicate JSON key \"" + key + "\" at character " + (offset + 1));
                parser.nextToken();
                scan(parser, at, depth + 1);
            }
        } else if (token == JsonToken.START_ARRAY) {
            int index = 0;
            while (parser.nextToken() != JsonToken.END_ARRAY) scan(parser, Js.pointer(path, index++), depth + 1);
        }
    }

    /** {@code assertJson}: at most 100000 values, nesting up to 64, finite numbers and no reserved field names. */
    public static void assertJson(JsonNode value) {
        assertJson(value, "", 0);
    }

    /** {@link #assertJson(JsonNode)} for a subtree at {@code path}, nested {@code depth} levels below the document root. */
    static void assertJson(JsonNode value, String path, int depth) {
        new Object() {
            int nodes;

            void visit(JsonNode node, String path, int depth) {
                if (++nodes > 100000) throw reject(path, "limit", "JSON exceeds 100000 values");
                if (depth > 64) throw reject(path, "limit", "JSON nesting exceeds 64");
                if (node.isNumber()) {
                    if (!Double.isFinite(node.doubleValue())) throw reject(path, "number", "Numbers must be finite");
                } else if (node.isArray()) {
                    for (int i = 0; i < node.size(); i++) visit(node.get(i), Js.pointer(path, i), depth + 1);
                } else if (node.isObject()) {
                    for (String key : Js.keys(node)) {
                        if (RESERVED.contains(key)) throw reject(Js.pointer(path, key), "reserved", "Reserved field name \"" + key + "\"");
                        visit(node.get(key), Js.pointer(path, key), depth + 1);
                    }
                }
            }
        }.visit(value, path, depth);
    }

    public static List<Source> validate(String text, Options options) {
        return validate(parse(text), options);
    }

    /**
     * Validates a parsed catalog envelope and returns its explicit automation sources in document order. Throws
     * {@link CatalogValidationException} with entry-attributed diagnostics for an invalid envelope or v2 source.
     */
    public static List<Source> validate(JsonNode value, Options options) {
        try {
            assertJson(value);
            if (!value.isObject()) throw reject("", "catalog", "Expected a catalog object");
            JsonNode version = value.get("version");
            boolean v1 = Js.numberEquals(version, 1);
            if (!v1 && !Js.numberEquals(version, 2))
                throw reject("/version", "version", "Supported catalog versions are 1 and 2; received "
                        + (version == null ? "missing" : Js.stringify(version)));
            if (v1 && value.has("templates"))
                throw reject("/templates", "v1-ambiguous", "v1 templates metadata conflicts with the v2 template namespace");
            ObjectNode result = ((ObjectNode) value).deepCopy();
            result.put("version", 2);
            List<Source> sources = new ArrayList<>();
            JsonNode entries = result.get("entries");
            if (entries != null && entries.isArray()) {
                for (int i = 0; i < entries.size(); i++) visit(entries.get(i), "/entries/" + i, true, v1, sources);
            }
            validateCatalog(result, options);
            return List.copyOf(sources);
        } catch (CatalogValidationException e) {
            throw new CatalogValidationException(e.diagnostics(), value);
        }
    }

    /** Malformed containers are skipped here; the structural check that follows reports them with their pointer. */
    private static void visit(JsonNode source, String path, boolean entry, boolean v1, List<Source> sources) {
        if (!source.isObject()) return;
        JsonNode automation = source.get("automation");
        if (automation != null) {
            String entryId = entry && source.path("id").isTextual() ? source.get("id").textValue() : null;
            String name = source.path("name").isTextual() ? source.get("name").textValue() : null;
            if (isV2(automation)) {
                sources.add(new Source(path + "/automation", "v2", entryId, name));
            } else {
                if (!v1) throw reject(path + "/automation", "v1-source", "Version-2 catalogs cannot contain a version-1 automation source; "
                        + "migrate this source or keep the catalog envelope at version 1");
                sources.add(new Source(path + "/automation", "v1", entryId, name));
                ((ObjectNode) source).remove("automation");
            }
        }
        for (String key : List.of("features", "spells")) {
            JsonNode children = source.get(key);
            if (children != null && children.isArray())
                for (int i = 0; i < children.size(); i++) visit(children.get(i), path + "/" + key + "/" + i, false, v1, sources);
        }
    }

    private record Located(String path, JsonNode automation, int depth) { }

    private static void collect(JsonNode source, String path, int depth, List<Located> found) {
        if (!source.isObject()) return;
        if (isV2(source.get("automation"))) found.add(new Located(path + "/automation", source.get("automation"), depth + 1));
        for (String key : List.of("features", "spells")) {
            JsonNode children = source.get(key);
            if (children != null && children.isArray())
                for (int i = 0; i < children.size(); i++) collect(children.get(i), path + "/" + key + "/" + i, depth + 2, found);
        }
    }

    /** JSON Pointers of the explicit v2 automation sources, in document order. */
    public static List<String> v2SourcePaths(JsonNode catalog) {
        List<Located> found = new ArrayList<>();
        JsonNode entries = catalog.get("entries");
        if (entries != null && entries.isArray())
            for (int i = 0; i < entries.size(); i++) collect(entries.get(i), "/entries/" + i, 2, found);
        return found.stream().map(Located::path).toList();
    }

    /**
     * Host validation of a version-1 envelope that keeps the v1 parts on the existing host checks: only the explicit
     * v2 sources are validated, with the TypeScript paths, codes and messages (shape errors of all v2 sources first,
     * in document order and capped at 25, then semantic checks). Envelope metadata, v1 sources and the rest of each
     * entry are not checked here.
     *
     * <p>Known difference from TypeScript: {@code loadCatalogSources} rejects any {@code templates} field in a
     * version-1 envelope ({@code v1-ambiguous}). The host keeps version-1 envelopes lenient and does not apply that
     * check; such a field is opaque metadata here, and v2 sources in a version-1 envelope see no templates.</p>
     */
    public static void validateV2Sources(JsonNode catalog, String category, Options options) {
        try {
            List<Located> found = new ArrayList<>();
            JsonNode entries = catalog.get("entries");
            if (entries != null && entries.isArray())
                for (int i = 0; i < entries.size(); i++) collect(entries.get(i), "/entries/" + i, 2, found);
            if (found.isEmpty()) return;
            for (Located source : found) assertJson(source.automation(), source.path(), source.depth());
            SchemaShape shapes = SchemaShape.shared();
            List<Diagnostic> shape = new ArrayList<>();
            boolean valid = true;
            for (Located source : found) {
                valid &= shapes.valid("automation", source.automation());
                shape.addAll(shapes.diagnostics("automation", source.automation(), source.path()));
            }
            if (!valid) throw new CatalogValidationException(shape.subList(0, Math.min(25, shape.size())));
            checkHandlers(options.handlers(), shapes);
            AutomationValidator validator = new AutomationValidator(category, null, options);
            for (Located source : found) validator.validateSource(source.automation(), source.path());
        } catch (CatalogValidationException e) {
            throw new CatalogValidationException(e.diagnostics(), catalog);
        }
    }

    /**
     * Duplicate keys (after unescaping) and nesting beyond 64 in catalog text, reported only for paths that
     * {@code inScope} accepts; the scan continues past findings outside the scope. Syntax errors are left to the
     * caller's parser.
     */
    public static void checkText(String text, java.util.function.Predicate<String> inScope) {
        try (JsonParser parser = MAPPER.getFactory().createParser(text)) {
            if (parser.nextToken() == null) return;
            scanScoped(parser, "", 0, inScope);
        } catch (CatalogValidationException e) {
            throw e;
        } catch (IOException e) {
            // Malformed text is reported by the caller's own parser with its position.
        }
    }

    private static void scanScoped(JsonParser parser, String path, int depth, java.util.function.Predicate<String> inScope) throws IOException {
        if (depth > 64 && inScope.test(path)) throw reject(path, "limit", "JSON nesting exceeds 64");
        JsonToken token = parser.currentToken();
        if (token == JsonToken.START_OBJECT) {
            Set<String> keys = new HashSet<>();
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                long offset = parser.currentTokenLocation().getCharOffset();
                String key = parser.currentName();
                String at = Js.pointer(path, key);
                if (!keys.add(key) && inScope.test(at))
                    throw reject(at, "duplicate-key", "Duplicate JSON key \"" + key + "\" at character " + (offset + 1));
                parser.nextToken();
                scanScoped(parser, at, depth + 1, inScope);
            }
        } else if (token == JsonToken.START_ARRAY) {
            int index = 0;
            while (parser.nextToken() != JsonToken.END_ARRAY) scanScoped(parser, Js.pointer(path, index++), depth + 1, inScope);
        }
    }

    /** {@code validateCatalog}: a version-2 document whose explicit sources are all v2. */
    static void validateCatalog(JsonNode value, Options options) {
        assertJson(value);
        SchemaShape shapes = SchemaShape.shared();
        List<Diagnostic> shape = shapes.diagnostics(null, value, "");
        if (!shape.isEmpty() || !shapes.validRoot(value)) throw new CatalogValidationException(shape);
        checkHandlers(options.handlers(), shapes);
        for (int i = 0; i < options.templates().size(); i++) {
            JsonNode template = options.templates().get(i);
            if (!shapes.valid("template", template))
                throw new CatalogValidationException(shapes.diagnostics("template", template, "/options/templates/" + i));
        }
        AutomationValidator validator = new AutomationValidator(value.get("category").textValue(), value.get("templates"), options);
        validator.validateTemplates();
        validator.validateEntries(value.get("entries"));
    }

    private static void checkHandlers(JsonNode handlers, SchemaShape shapes) {
        assertJson(handlers);
        for (String key : Js.keys(handlers)) {
            JsonNode signature = handlers.get(key);
            String path = Js.pointer("/handlers", key);
            if (!shapes.valid("signature", signature)) throw new CatalogValidationException(shapes.diagnostics("signature", signature, path));
            ValueType.parameters(signature.get("parameters")).forEach((name, type) ->
                    AutomationValidator.checkType(type, Js.pointer(path + "/parameters", name), true));
            if (signature.has("output")) AutomationValidator.checkType(ValueType.parse(signature.get("output")), path + "/output", false);
        }
    }
}
