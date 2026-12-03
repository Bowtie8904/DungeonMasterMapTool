package dmmt.online;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Configurable catalog texts; mirrors web/src/daggerheart/texts.ts (double braces are literal, unknown placeholders stay). */
public final class TextTemplates {
    private static final Pattern TOKEN = Pattern.compile("\\{\\{|\\}\\}|\\{([A-Za-z_][A-Za-z0-9_]*)\\}");

    private TextTemplates() {
    }

    public static String format(String template, Map<String, ?> vars) {
        if (template == null) {
            return "";
        }
        Matcher matcher = TOKEN.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String token = matcher.group();
            String replacement;
            if (token.equals("{{")) {
                replacement = "{";
            } else if (token.equals("}}")) {
                replacement = "}";
            } else {
                Object value = vars == null ? null : vars.get(matcher.group(1));
                replacement = value == null ? token : String.valueOf(value);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    public static List<String> placeholders(String template) {
        List<String> names = new ArrayList<>();
        if (template != null) {
            Matcher matcher = TOKEN.matcher(template);
            while (matcher.find()) {
                if (matcher.group(1) != null) {
                    names.add(matcher.group(1));
                }
            }
        }
        return names;
    }

    // Task TX0: count-dependent wording; mirrors plural/countText/trackNoun/notEnoughTrackText/noUsesLeftText in texts.ts.

    /** {@code one} for exactly 1, {@code many} otherwise. */
    public static String plural(long n, String one, String many) {
        return n == 1 ? one : many;
    }

    /** "1 die" / "2 dice". */
    public static String countText(long n, String one, String many) {
        return n + " " + plural(n, one, many);
    }

    private static final Map<String, List<String>> TRACK_NOUNS = Map.of(
            "hope", List.of("Hope", "Hope"), "stress", List.of("Stress", "Stress"), "armor", List.of("Armor Slot", "Armor Slots"),
            "hp", List.of("HP", "HP"), "scars", List.of("Scar", "Scars"), "permanentHp", List.of("permanent HP", "permanent HP"),
            "gold", List.of("gold coin", "gold coins"), "companionStress", List.of("companion Stress", "companion Stress"));

    /** The noun of a core track for {@code n} ("Armor Slot" for 1, "Armor Slots" otherwise); an unknown track is its key. */
    public static String trackNoun(String track, long n) {
        List<String> nouns = TRACK_NOUNS.get(track);
        return nouns == null ? track : plural(n, nouns.get(0), nouns.get(1));
    }

    /**
     * Task TX2a: the report line of a core track gain for another character, as the browser's {@code operationLine}
     * (surfaces.ts) words it: "Mira: gained 2 Hope". The host rebuilds such a line from data instead of editing its text.
     */
    public static String trackGainLine(String actorName, String track, long amount) {
        return actorName + ": gained " + amount + " " + trackNoun(track, amount);
    }

    /**
     * Task TX2a: a damage report's Armor line as the browser's {@code damageSummary} (damage.ts) words it, without the "Used "
     * prefix: "2 Armor Slots", "2 Armor Slots (1 marked)".
     */
    public static String armorUsed(int used, int marked) {
        return used + " Armor Slot" + (used == 1 ? "" : "s") + (marked == used ? "" : " (" + marked + " marked)");
    }

    /**
     * Task TX2a: a damage report's mitigation line as {@code damageSummary} words it, without the "Used " prefix: the option label,
     * " x" and the quantity for a quantity option, and the dice faces in brackets ("Unyielding Armor [6, 2]").
     */
    public static String mitigationUsed(String label, Integer quantity, List<Integer> faces) {
        StringBuilder text = new StringBuilder(label);
        if (quantity != null) text.append(" x").append(quantity);
        if (faces != null && !faces.isEmpty()) text.append(" ").append(faces);
        return text.toString();
    }

    /** Why a core track cannot pay a cost: "Not enough Hope", "Not enough free Stress". */
    public static String notEnoughTrack(String track) {
        return "hope".equals(track) ? "Not enough Hope" : "gold".equals(track) ? "Not enough gold" : "Not enough free " + trackNoun(track, 2);
    }

    /** Player-facing reason an exhausted limited-use ability is blocked, by its counter's refresh period. */
    public static String noUsesLeft(String per) {
        return "session".equals(per) ? "No uses left this session" : "scene".equals(per) ? "No uses left this scene"
                : "longRest".equals(per) ? "No uses left until a long rest" : "No uses left until a rest";
    }

    /** Text fields and placeholders; must equal TEXT_FIELDS and TEXT_PLACEHOLDERS in web/src/daggerheart/texts.ts. */
    public static final List<String> FIELDS = List.of("button", "blocked", "chatButton", "roll", "reportTitle", "report", "name", "option", "optionNote", "applied");
    public static final List<String> NAMES = List.of("actor", "target", "source", "origin", "label", "amount", "dice", "result",
            "trait", "traitValue", "effect", "item", "qty", "uses", "usesMax", "effects");

    /** Diagnostics for every {@code texts} object in a catalog document (mirrors validateCatalogTexts in texts.ts). */
    public static List<String> diagnostics(String file, com.fasterxml.jackson.databind.JsonNode node) {
        List<String> problems = new ArrayList<>();
        collectDiagnostics(file, node, "", problems);
        return problems;
    }

    private static void collectDiagnostics(String file, com.fasterxml.jackson.databind.JsonNode node, String path, List<String> problems) {
        if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) collectDiagnostics(file, node.get(i), path + "[" + i + "]", problems);
        } else if (node.isObject()) {
            node.fields().forEachRemaining(field -> {
                String childPath = path.isEmpty() ? field.getKey() : path + "." + field.getKey();
                if (field.getKey().equals("texts")) validateTexts(file + " " + path + ".texts", field.getValue(), problems);
                else collectDiagnostics(file, field.getValue(), childPath, problems);
            });
        }
    }

    private static void validateTexts(String where, com.fasterxml.jackson.databind.JsonNode texts, List<String> problems) {
        if (!texts.isObject()) {
            problems.add(where + ": texts must be an object");
            return;
        }
        texts.fields().forEachRemaining(field -> {
            String name = field.getKey();
            com.fasterxml.jackson.databind.JsonNode value = field.getValue();
            if (!FIELDS.contains(name)) {
                problems.add(where + ": unknown texts field \"" + name + "\"");
                return;
            }
            List<String> templates = new ArrayList<>();
            boolean report = name.equals("report");
            if (report && value.isArray() && java.util.stream.StreamSupport.stream(value.spliterator(), false).allMatch(v -> v.isTextual())) {
                value.forEach(v -> templates.add(v.asText()));
            } else if (!report && value.isTextual()) {
                templates.add(value.asText());
            } else {
                problems.add(where + ": texts." + name + " must be " + (report ? "an array of strings" : "a string"));
                return;
            }
            for (String template : templates) {
                for (String placeholder : placeholders(template)) {
                    if (!NAMES.contains(placeholder) || placeholder.equals("effects") && !report) {
                        problems.add(where + ": texts." + name + " uses unknown placeholder {" + placeholder + "}");
                    }
                }
            }
        });
    }

    /**
     * Applies a configured report: "spent &lt;cost&gt;" stays first, a line equal to {@code {effects}} inserts the generated lines, empty
     * results are dropped. Without configured lines the generated lines are returned unchanged.
     */
    public static List<String> applyReport(List<String> configured, List<String> generated, Map<String, ?> vars, boolean leadingCost) {
        if (configured == null || configured.isEmpty()) {
            return generated;
        }
        // Task TX2a: the caller says whether the first generated line is the cost line; the shown text is never compared.
        boolean keepCost = leadingCost && !generated.isEmpty();
        List<String> rest = keepCost ? generated.subList(1, generated.size()) : generated;
        List<String> result = new ArrayList<>();
        if (keepCost) {
            result.add(generated.get(0));
        }
        for (String line : configured) {
            if (line.trim().equals("{effects}")) {
                result.addAll(rest);
            } else {
                String text = format(line, vars);
                if (!text.isBlank()) {
                    result.add(text);
                }
            }
        }
        return result;
    }
}
