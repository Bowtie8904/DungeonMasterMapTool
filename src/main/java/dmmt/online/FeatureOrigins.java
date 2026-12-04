package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Task TX4: where a class or heritage feature row comes from, as data ({@code origin}: {@code kind}, {@code name}, {@code stage},
 * {@code slot}, {@code subclass}; mirrors web/src/daggerheart/feature-origin.ts). The row's shown {@code source} text is never read to
 * decide anything: {@link #fillLegacy} reads it only for rows stored before task TX4, when a stored sheet is hydrated or saved.
 */
final class FeatureOrigins {
    private static final String STAGES = "foundation|specialization|mastery";
    private static final Pattern MULTICLASS_CLASS = Pattern.compile("^Multiclass (.+?) - class feature$");
    private static final Pattern MULTICLASS_SUBCLASS = Pattern.compile("^Multiclass (.+?) - (.+) (" + STAGES + ")$");
    private static final Pattern TESTING_MULTICLASS = Pattern.compile("^Multiclass (.+) (" + STAGES + ") - (.+)$");
    private static final Pattern SUBCLASS = Pattern.compile("^Subclass (" + STAGES + ") - (.+)$");
    private static final Pattern ANCESTRY = Pattern.compile("^Ancestry - (.+?)(?: \\((first|second)\\))?$");
    private static final Pattern NAMED = Pattern.compile("^(Class feature|Community|Transformation|Creation) - (.+)$");
    private static final Map<String, String> NAMED_KINDS = Map.of("Class feature", "class", "Community", "community",
            "Transformation", "transformation", "Creation", "creation");

    private FeatureOrigins() { }

    static ObjectNode origin(String kind) {
        return JsonNodeFactory.instance.objectNode().put("kind", kind);
    }

    /** The row's origin, or null (a hand-written row). */
    static JsonNode of(JsonNode row) {
        JsonNode origin = row == null ? null : row.get("origin");
        return origin != null && origin.isObject() ? origin : null;
    }

    static String kind(JsonNode row) {
        JsonNode origin = of(row);
        return origin == null ? "" : origin.path("kind").asText();
    }

    /** Legacy read (stored sheets from before task TX4 only): the origin a row's source text named in the wording of the time. */
    static ObjectNode legacy(String source) {
        if (source == null) return null;
        if (source.equals("Hope feature")) return origin("hope");
        Matcher match = MULTICLASS_CLASS.matcher(source);
        if (match.matches()) return origin("multiclass").put("name", match.group(1));
        match = MULTICLASS_SUBCLASS.matcher(source);
        if (match.matches()) return origin("multiclass").put("name", match.group(1)).put("subclass", match.group(2)).put("stage", match.group(3));
        match = TESTING_MULTICLASS.matcher(source);
        if (match.matches()) return origin("multiclass").put("name", match.group(1)).put("subclass", match.group(3)).put("stage", match.group(2));
        match = SUBCLASS.matcher(source);
        if (match.matches()) return origin("subclass").put("name", match.group(2)).put("stage", match.group(1));
        match = ANCESTRY.matcher(source);
        if (match.matches()) {
            ObjectNode origin = origin("ancestry").put("name", match.group(1));
            return match.group(2) == null ? origin : origin.put("slot", match.group(2));
        }
        match = NAMED.matcher(source);
        if (match.matches()) return origin(NAMED_KINDS.get(match.group(1))).put("name", match.group(2));
        return null;
    }

    /** Legacy read: the class and heritage rows of a stored sheet without an origin get the one their source text named. */
    static void fillLegacy(JsonNode sheet) {
        for (String list : new String[] {"features", "heritage"})
            for (JsonNode row : sheet.path(list))
                if (row instanceof ObjectNode object && !object.has("origin")) {
                    ObjectNode origin = legacy(object.path("source").isTextual() ? object.path("source").asText() : null);
                    if (origin != null) object.set("origin", origin);
                }
    }

    /**
     * The shown source text of a row from its origin, in the wording rules.ts writes; null for an origin it does not word (a Hope
     * feature keeps its text). Used when a catalog rename changes the row's entry name.
     */
    static String sourceText(JsonNode origin) {
        String name = origin.path("name").asText();
        return switch (origin.path("kind").asText()) {
            case "class" -> "Class feature - " + name;
            case "subclass" -> "Subclass " + origin.path("stage").asText() + " - " + name;
            case "ancestry" -> "Ancestry - " + name + (origin.has("slot") ? " (" + origin.path("slot").asText() + ")" : "");
            case "community" -> "Community - " + name;
            case "transformation" -> "Transformation - " + name;
            case "creation" -> "Creation - " + name;
            case "multiclass" -> origin.has("subclass")
                    ? "Multiclass " + name + " - " + origin.path("subclass").asText() + " " + origin.path("stage").asText()
                    : "Multiclass " + name + " - class feature";
            default -> null;
        };
    }
}
