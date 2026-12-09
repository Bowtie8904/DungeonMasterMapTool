package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.RuleTexts;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One-use assistance; helper dice share a highest-result pool with the acting character's advantage. */
final class HelpAllyRules {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    static final Set<Integer> DICE = Set.of(4, 6, 8, 10, 12, 20, 100);
    /** The ally's help option of a v2 help effect, and the source of every help effect (v1's names). */
    static final String HELP_OPTION = "help";
    // The help source's name is the shared help.source text.

    private HelpAllyRules() {
    }

    /** A helper's Experience the ally may add for 1 Hope (v1 {@code helpAllyExperience}). */
    record Experience(String name, int mod) { }

    /**
     * ({@code helpAllyEffect} in convert-v1.ts, which builds the same JSON): the v2 help effect the host gives an ally. One
     * optional before-roll rule, on by default, on the ally's next action roll (a Spellcast action roll when {@code spellcastOnly};
     * never a reaction or damage roll): a {@code dualityDice helperDie} of {@code die} and the removal of the effect, committed with the
     * roll's options after the roll was sent. The helper's Experiences become an inline choice that costs the ally 1 Hope.
     */
    static ObjectNode v2Effect(String id, String helperId, String helperName, int die, boolean spellcastOnly, List<Experience> experiences) {
        die(MAPPER.valueToTree(die));
        // The help effect's texts are shared texts (help.*), as helpAllyEffect in convert-v1.ts writes them.
        String source = TextCatalog.sharedText("help.source");
        ObjectNode effect = MAPPER.createObjectNode().put("id", id).put("key", id).put("name", TextCatalog.sharedText("help.effect.name", Map.of("actor", helperName)))
                .put("kind", "buff").put("stacking", "stack").put("until", "manual").put("source", source)
                .put("sourceActorId", helperId);
        effect.putObject("params");
        effect.put("text", TextCatalog.sharedText("help.effect.text", Map.of("die", die)));
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject().put("id", HELP_OPTION).put("label", source)
                .put("description", TextCatalog.sharedText("help.effect.description", Map.of("die", die)));
        rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", spellcastOnly ? "spellcast" : "action")
                .put("activation", "optional").put("defaultOn", true);
        rule.putObject("condition").put("expr", "!contains(event.roll.tags, \"reaction\") && !contains(event.roll.tags, \"damage\")");
        rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", HELP_OPTION);
        ArrayNode steps = rule.putArray("steps");
        if (!experiences.isEmpty()) {
            String prompt = TextCatalog.sharedText("help.experience.prompt");
            ObjectNode choose = steps.addObject().put("type", "choose").put("prompt", prompt).put("min", 1).put("max", 1)
                    .put("as", "experience");
            ArrayNode options = choose.putArray("options");
            options.addObject().put("id", "none").put("label", TextCatalog.sharedText("help.experience.none"));
            for (int i = 0; i < experiences.size(); i++) {
                Experience experience = experiences.get(i);
                options.addObject().put("id", "experience-" + i).put("label", TextCatalog.sharedText("help.experience.option", Map.of("name", experience.name(),
                        "amount", experience.mod() < 0 ? String.valueOf(experience.mod()) : "+" + experience.mod())));
            }
            choose.putObject("inline").put("default", "none").put("ariaLabel", prompt);
        }
        steps.addObject().put("type", "dualityDice").put("operation", "helperDie").put("size", die);
        if (!experiences.isEmpty()) {
            ObjectNode spend = steps.addObject().put("type", "spend");
            spend.putObject("resource").put("track", "hope");
            spend.putObject("amount").put("expr", "contains(results.experience, \"none\") ? 0 : 1");
            for (int i = 0; i < experiences.size(); i++) {
                ObjectNode branch = steps.addObject().put("type", "branch");
                branch.putObject("condition").put("expr", "contains(results.experience, \"experience-" + i + "\")");
                branch.putArray("then").addObject().put("type", "rollModifier").put("value", experiences.get(i).mod());
            }
        }
        steps.addObject().put("type", "removeEffect").put("key", id);
        // The row shows the effect's name and "Help an Ally"; a chosen Experience's modifier is labelled by both
        // (convert-v1.ts helpAllyEffect writes the same texts).
        RuleTexts.fillEffect(effect);
        return effect;
    }

    /**
     * The helper's Experiences from their sheet ({@code name} text and whole {@code mod}); others are skipped.
     */
    static List<Experience> experiences(JsonNode list) {
        List<Experience> out = new ArrayList<>();
        for (JsonNode experience : list)
            if (experience.path("name").isTextual() && experience.path("mod").isInt())
                out.add(new Experience(experience.path("name").asText(), experience.path("mod").asInt()));
        return out;
    }

    /**
     * The help record of a roll sent through the ordinary roll path with v2 help (the roll request {@code request} and its
     * {@code advantagePool}): the help effects' source keys and the contributions of their dice and options, in the shape of the
     * roll's {@code helpAlly} record. The caller sets it on the posted roll and keeps only the highest of the roll's single
     * advantage dice, its own "Advantage" die and the named helper dice ({@link #refreshPool}). Every label must name a contribution of
     * the roll, which must be a Duality action roll. Throws {@link IllegalArgumentException} for an invalid pool.
     */
    static ObjectNode pool(JsonNode request) {
        JsonNode pool = request.path("advantagePool");
        if (!pool.isObject() || !pool.path("labels").isArray() || !pool.path("sourceKeys").isArray()
                || pool.size() != 2 || pool.path("labels").isEmpty() || pool.path("labels").size() > 32
                || pool.path("sourceKeys").isEmpty() || pool.path("sourceKeys").size() > 16)
            throw new IllegalArgumentException("Invalid Help an Ally dice.");
        List<String> tags = List.of(request.path("source").asText("").split(","));
        if (!"duality".equals(request.path("kind").asText()) || !tags.contains("action") || tags.contains("reaction") || tags.contains("damage"))
            throw new IllegalArgumentException("Help an Ally applies only to an action roll, never a reaction or damage roll.");
        Set<String> contributions = new HashSet<>();
        for (JsonNode part : request.path("contributions")) contributions.add(part.path("label").asText("").strip());
        ObjectNode help = MAPPER.createObjectNode().put("highest", 0).put("helpers", pool.path("sourceKeys").size());
        ArrayNode keys = help.putArray("sourceKeys");
        for (JsonNode key : pool.path("sourceKeys")) {
            if (!key.isTextual() || !key.asText().startsWith("effect:") || key.asText().length() > 300)
                throw new IllegalArgumentException("Invalid Help an Ally dice.");
            keys.add(key.asText());
        }
        ArrayNode labels = help.putArray("labels");
        for (JsonNode label : pool.path("labels")) {
            if (!label.isTextual() || label.asText().isBlank() || label.asText().length() > 120 || !contributions.contains(label.asText()))
                throw new IllegalArgumentException("Invalid Help an Ally dice.");
            labels.add(label.asText());
        }
        return help;
    }

    /**
     * The helpers of a roll's help dice, by the index of the die in the roll's rolling order (contributions roll in their
     * order, as {@link DiceRoller#breakdown} reads them): each help die is a {@code 1dN} contribution labelled by the name of
     * a help effect the request's {@code advantagePool} names on the roller's {@code sheet}, whose {@code sourceActorId} is
     * its helper. Empty when the request has no help dice or its contributions cannot be read.
     */
    static Map<Integer, String> helperDice(JsonNode request, JsonNode sheet, int maxDice) {
        Map<String, String> helperByLabel = new HashMap<>();
        Set<String> keys = new HashSet<>();
        for (JsonNode key : request.path("advantagePool").path("sourceKeys")) keys.add(key.asText(""));
        for (JsonNode effect : sheet == null ? MAPPER.createArrayNode() : sheet.path("effects")) {
            String helper = effect.path("sourceActorId").asText("");
            String name = effect.path("name").asText("");
            if (!helper.isEmpty() && !name.isEmpty() && keys.contains("effect:" + effect.path("id").asText("")))
                helperByLabel.putIfAbsent(name.length() > 120 ? name.substring(0, 120) : name, helper);
        }
        Map<Integer, String> helpers = new HashMap<>();
        if (helperByLabel.isEmpty()) return helpers;
        int index = 0;
        try {
            for (JsonNode part : request.path("contributions")) {
                String expression = part.path("expression").asText("");
                int dice = DiceRoller.diceCount(expression, maxDice);
                String helper = helperByLabel.get(part.path("label").asText(""));
                if (helper != null && dice == 1 && expression.strip().toLowerCase(java.util.Locale.ROOT).matches("1d\\d+"))
                    helpers.put(index, helper);
                index += dice;
            }
        } catch (IllegalArgumentException e) {
            return Map.of();
        }
        return helpers;
    }

    static int die(JsonNode value) {
        if (!value.isInt() || !DICE.contains(value.asInt()))
            throw new IllegalArgumentException("Choose a Help advantage die: d4, d6, d8, d10, d12, d20 or d100.");
        return value.asInt();
    }

    static void refreshPool(ObjectNode roll) {
        if (!roll.has("helpAlly")) return;
        Set<String> labels = new HashSet<>();
        // The roll's own advantage die is labelled by the shared roll.breakdown.advantage text the browser writes.
        labels.add(TextCatalog.sharedText("roll.breakdown.advantage"));
        for (JsonNode label : roll.path("helpAlly").path("labels")) labels.add(label.asText());
        List<ObjectNode> pool = new ArrayList<>();
        ObjectNode winner = null;
        int highest = 0, previous = 0;
        for (JsonNode raw : roll.path("breakdown")) {
            if (!(raw instanceof ObjectNode part) || !labels.contains(part.path("label").asText())
                    || part.path("rolls").size() != 1
                    || !part.path("expression").asText().matches("1d(?:4|6|8|10|12|20|100)")) continue;
            pool.add(part);
            previous = Math.addExact(previous, part.path("total").asInt());
            int value = part.path("rolls").get(0).asInt();
            if (value > highest) { highest = value; winner = part; }
        }
        for (ObjectNode part : pool) {
            part.put("total", part == winner ? highest : 0);
            ArrayNode dropped = part.putArray("dropped");
            if (part != winner) dropped.add(0);
        }
        roll.put("total", Math.addExact(roll.path("total").asInt(), highest - previous));
        ((ObjectNode) roll.path("helpAlly")).put("highest", highest);
    }
}
