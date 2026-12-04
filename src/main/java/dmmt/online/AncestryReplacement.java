package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SavedAutomationState;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Task I6: the core-owned ancestry replacement of a v2 {@code replaceAncestry} batch operation, on the host. It mirrors the
 * browser's {@code replaceAncestry} (rules.ts), which v1's Shapeshifter and the v2 rest run: the heritage rows of the ancestry
 * ({@code source} "Ancestry - ...") become the kept feature of the new ancestry (keeping a row's instance ID by name), the effects
 * of the features the character loses end, the HP, Stress and Evasion creation grants of the old rows are reversed and those of
 * the new ones applied, and {@code ancestry}, {@code ancestryFeature} and a testing build follow.
 */
final class AncestryReplacement {
    private static final String SOURCE = "Ancestry - ";
    private static final Pattern HOPE_COST = Pattern.compile("(?i)spend (\\d+) hope");

    private AncestryReplacement() { }

    /** The ancestry features a character may keep: every feature of one ancestry, A's first and B's second of a mixed "A / B". */
    static List<ObjectNode> featureChoices(JsonNode entries, String ancestry) {
        String[] names = ancestry.split(Pattern.quote(" / "), -1);
        List<ObjectNode> out = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            JsonNode entry = entry(entries, names[i]);
            if (entry == null) continue;
            int j = 0;
            for (JsonNode feature : entry.path("features")) {
                if (names.length == 1 || i == j)
                    out.add(row(SOURCE + names[i] + " (" + (j == 0 ? "first" : "second") + ")",
                            FeatureOrigins.origin("ancestry").put("name", names[i]).put("slot", j == 0 ? "first" : "second"), feature));
                j++;
            }
        }
        return out;
    }

    /**
     * Replaces the sheet's ancestry with {@code ancestry} keeping only {@code feature}, from the served ancestry {@code entries}.
     *
     * @throws IllegalArgumentException when the catalog does not offer that feature of that ancestry (v1's message)
     */
    static void apply(ObjectNode sheet, JsonNode entries, String ancestry, String feature) {
        // Task TX4: the ancestry's rows are found by their origins (rows stored before get theirs from their source text).
        FeatureOrigins.fillLegacy(sheet);
        List<ObjectNode> choices = featureChoices(entries, ancestry);
        List<ObjectNode> next = new ArrayList<>();
        for (ObjectNode choice : choices) if (feature.equals(choice.path("name").asText())) next.add(choice);
        if (next.isEmpty()) throw new IllegalArgumentException("Choose a valid ancestry and feature.");
        ArrayNode heritage = sheet.withArray("heritage");
        List<JsonNode> old = new ArrayList<>();
        List<JsonNode> kept = new ArrayList<>();
        for (JsonNode row : heritage) ("ancestry".equals(FeatureOrigins.kind(row)) ? old : kept).add(row);
        carryInstanceIds(old, next);
        Set<String> nextNames = new HashSet<>();
        for (ObjectNode row : next) nextNames.add(row.path("name").asText());
        List<String> removed = new ArrayList<>();
        for (JsonNode row : old) if (!nextNames.contains(row.path("name").asText())) removed.add(row.path("name").asText());
        if (sheet.get("effects") instanceof ArrayNode effects)
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode source = effects.get(i).get("source");
                if (source == null || !source.isTextual()) continue;
                for (String name : removed)
                    if (source.asText().equals(name) || source.asText().startsWith(name + " - ")) { effects.remove(i); break; }
            }
        for (String stat : List.of("hp", "stress", "evasion")) {
            double delta = grant(next, stat) - grant(old, stat);
            if (stat.equals("evasion")) put(sheet, "evasion", sheet.path("evasion").asDouble(0) + delta);
            else if (sheet.get(stat) instanceof ObjectNode track) {
                double slots = Math.max(1, Math.min(track.path("total").asDouble(), track.path("slots").asDouble() + delta));
                put(track, "slots", slots);
                put(track, "on", Math.min(track.path("on").asDouble(), slots));
            }
        }
        heritage.removeAll();
        kept.forEach(heritage::add);
        next.forEach(heritage::add);
        sheet.put("ancestry", ancestry);
        sheet.put("ancestryFeature", feature);
        if (sheet.get("testingBuild") instanceof ObjectNode build) {
            String[] parts = ancestry.split(Pattern.quote(" / "), -1);
            build.put("ancestry", parts[0]);
            if (parts.length > 1) build.put("ancestry2", parts[1]);
            else build.remove("ancestry2");
            build.put("ancestryFeature", feature);
        }
    }

    private static JsonNode entry(JsonNode entries, String name) {
        for (JsonNode entry : entries) if (name.equals(entry.path("name").asText())) return entry;
        return null;
    }

    /** {@code toFeature} of rules.ts: a heritage row of a catalog feature. */
    private static ObjectNode row(String source, ObjectNode origin, JsonNode feature) {
        ObjectNode row = JsonNodeFactory.instance.objectNode();
        row.put("source", source);
        row.set("origin", origin);
        row.set("name", feature.path("name").deepCopy());
        row.set("text", feature.path("text").deepCopy());
        if ("hope".equals(feature.path("type").asText())) {
            Matcher cost = HOPE_COST.matcher(feature.path("text").asText(""));
            row.put("hope", true);
            row.put("cost", cost.find() ? Integer.parseInt(cost.group(1)) : 3);
        }
        if (feature.has("automation")) row.set("automation", feature.get("automation").deepCopy());
        return row;
    }

    /** {@code carryInstanceIds} of automation-state.ts. */
    private static void carryInstanceIds(List<JsonNode> previous, List<ObjectNode> next) {
        Set<String> taken = new HashSet<>();
        for (ObjectNode row : next) if (SavedAutomationState.isInstanceId(row.get("instanceId"))) taken.add(row.get("instanceId").asText());
        for (ObjectNode row : next) {
            if (SavedAutomationState.isInstanceId(row.get("instanceId"))) continue;
            for (JsonNode old : previous) {
                JsonNode id = old.get("instanceId");
                if (!old.path("name").equals(row.path("name")) || !SavedAutomationState.isInstanceId(id) || taken.contains(id.asText())) continue;
                row.set("instanceId", id.deepCopy());
                taken.add(id.asText());
                break;
            }
        }
    }

    /** The creation grants of the rows ({@link #grant(JsonNode, String)}). */
    private static double grant(List<? extends JsonNode> rows, String stat) {
        double sum = 0;
        for (JsonNode row : rows) sum += grant(row.path("automation"), stat);
        return sum;
    }

    /**
     * The creation grant {@code stat} of a source, as task RD5's {@code creationGrant} (creation-declarations.ts) reads it: the first v2
     * {@code creation} declaration of an unconditional passive rule (task M3: v1 {@code automation.creation} is no longer read).
     */
    static double grant(JsonNode automation, String stat) {
        for (JsonNode rule : automation.path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText()) || rule.has("condition")) continue;
            for (JsonNode step : rule.path("steps"))
                if ("creation".equals(step.path("type").asText())) return step.path(stat).asDouble(0);
        }
        return 0;
    }

    /** A number as the browser's JSON writes it: whole numbers without a fraction. */
    private static void put(ObjectNode object, String field, double value) {
        if (value == Math.rint(value) && Math.abs(value) <= Integer.MAX_VALUE) object.put(field, (int) value);
        else if (value == Math.rint(value) && Math.abs(value) < 9.007199254740992E15) object.put(field, (long) value);
        else object.put(field, value);
    }
}
