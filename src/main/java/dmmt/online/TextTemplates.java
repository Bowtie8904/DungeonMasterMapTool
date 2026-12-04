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

    /** The core tracks with a noun in texts.json ({@code track.<id>}, plural); mirrors {@code TRACKS} in texts.ts. */
    private static final List<String> TRACKS = List.of("hope", "stress", "armor", "hp", "scars", "permanentHp", "gold", "companionStress");

    /**
     * The noun of a core track for {@code n} (texts.json {@code track.<id>}: "Armor Slot" for 1, "Armor Slots" otherwise); an unknown
     * track is its key.
     */
    public static String trackNoun(String track, long n) {
        return TRACKS.contains(track) ? TextCatalog.sharedPlural("track." + track, n, Map.of()) : track;
    }

    /** "2 Armor Slots", "1 Hope" (texts.json {@code cost.part}); mirrors {@code trackCountText} in texts.ts. */
    public static String trackCountText(String track, long n) {
        return TextCatalog.sharedText("cost.part", Map.of("amount", n, "resource", trackNoun(track, n)));
    }

    /** Task TX2c: a report line about another character ("Mira: gained 2 Hope"; texts.json {@code report.otherActor}). */
    public static String otherActorLine(String actorName, String line) {
        return TextCatalog.sharedText("report.otherActor", Map.of("actor", actorName, "line", line));
    }

    /**
     * Task TX2a: the report line of a core track gain for another character, as the browser's {@code operationLine}
     * (surfaces.ts) words it: "Mira: gained 2 Hope". The host rebuilds such a line from data instead of editing its text.
     */
    public static String trackGainLine(String actorName, String track, long amount) {
        return otherActorLine(actorName, TextCatalog.sharedText("report.gain", Map.of("amount", amount, "resource", trackNoun(track, amount))));
    }

    /**
     * Task TX2a: a damage report's Armor line as the browser's {@code armorUsedText} (damage.ts) words it, without the "Used "
     * part: "2 Armor Slots", "2 Armor Slots (1 marked)".
     */
    public static String armorUsed(int used, int marked) {
        String armor = trackCountText("armor", used);
        return marked == used ? armor : TextCatalog.sharedText("damage.armorMarked", Map.of("armor", armor, "marked", marked));
    }

    /**
     * Task TX2a: a damage report's mitigation line as {@code mitigationUsedText} (damage.ts) words it, without the "Used " part: the
     * option label, " x" and the quantity for a quantity option, and the dice faces in brackets ("Unyielding Armor [6, 2]").
     * {@code dice} replaces the joined faces when given (the host matches the client's line around them).
     */
    public static String mitigationUsed(String label, Integer quantity, List<Integer> faces) {
        String named = quantity == null ? label : TextCatalog.sharedText("damage.mitigationQuantity", Map.of("label", label, "qty", quantity));
        if (faces == null || faces.isEmpty()) return named;
        List<String> shown = faces.stream().map(String::valueOf).toList();
        return mitigationWithDice(named, String.join(TextCatalog.sharedJoin("damage.facesJoin"), shown));
    }

    /** {@link #mitigationUsed}'s dice part around already joined {@code dice} (texts.json {@code damage.mitigationFaces}). */
    public static String mitigationWithDice(String named, String dice) {
        return TextCatalog.sharedText("damage.mitigationFaces", Map.of("label", named, "dice", dice));
    }

    /** A damage report line "Used ..." (texts.json {@code damage.used}). */
    public static String damageUsed(String text) {
        return TextCatalog.sharedText("damage.used", Map.of("text", text));
    }

    /** Why a core track cannot pay a cost: "Not enough Hope", "Not enough free Stress"; mirrors {@code notEnoughTrackText}. */
    public static String notEnoughTrack(String track) {
        return "hope".equals(track) ? TextCatalog.sharedText("blocked.notEnoughHope") : "gold".equals(track) ? TextCatalog.sharedText("blocked.notEnoughGold")
                : TextCatalog.sharedText("blocked.notEnoughFree", Map.of("resource", trackNoun(track, 2)));
    }

    /** Player-facing reason an exhausted limited-use ability is blocked, by its counter's refresh period ({@code blocked.noUses.*}). */
    public static String noUsesLeft(String per) {
        return TextCatalog.sharedText("blocked.noUses." + ("session".equals(per) || "scene".equals(per) || "longRest".equals(per) ? per : "rest"));
    }

    /** Text fields and placeholders; must equal TEXT_FIELDS and TEXT_PLACEHOLDERS in web/src/daggerheart/texts.ts. */
    public static final List<String> FIELDS = List.of("button", "blocked", "chatButton", "roll", "reportTitle", "report", "name", "option", "optionNote", "applied",
            "doubled", "combo");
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
                // Task TX3c: a step's own texts (a death move's, the companion's) are not rule texts; the validators check them.
                if (field.getKey().equals("texts") && !List.of("deathMove", "companion").contains(node.path("type").asText())) validateTexts(file + " " + path + ".texts", field.getValue(), problems);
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
