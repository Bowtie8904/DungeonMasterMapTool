package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** One-use assistance; helper dice share a highest-result pool with the acting character's advantage. */
final class HelpAllyRules {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final Set<Integer> DICE = Set.of(4, 6, 8, 10, 12, 20, 100);
    /** Task K1: the ally's help option of a v2 help effect, and the source of every help effect (v1's names). */
    static final String HELP_OPTION = "help";
    static final String HELP_SOURCE = "Help an Ally";

    private HelpAllyRules() {
    }

    /** A helper's Experience the ally may add for 1 Hope (v1 {@code helpAllyExperience}). */
    record Experience(String name, int mod) { }

    /**
     * Task K1 ({@code helpAllyEffect} in convert-v1.ts, which builds the same JSON): the v2 help effect the host gives an ally. One
     * optional before-roll rule, on by default, on the ally's next action roll (a Spellcast action roll when {@code spellcastOnly};
     * never a reaction or damage roll): a {@code dualityDice helperDie} of {@code die} and the removal of the effect, committed with the
     * roll's options after the roll was sent. The helper's Experiences become an inline choice that costs the ally 1 Hope.
     */
    static ObjectNode v2Effect(String id, String helperId, String helperName, int die, boolean spellcastOnly, List<Experience> experiences) {
        die(MAPPER.valueToTree(die));
        ObjectNode effect = MAPPER.createObjectNode().put("id", id).put("key", id).put("name", "Help from " + helperName)
                .put("kind", "buff").put("stacking", "stack").put("until", "manual").put("source", HELP_SOURCE)
                .put("sourceActorId", helperId);
        effect.putObject("params");
        effect.put("text", "d" + die + " advantage on your next action roll, determined by the helper's features. Only the highest advantage die counts.");
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject().put("id", HELP_OPTION).put("label", HELP_SOURCE)
                .put("description", "Fixed d" + die + " helper die, determined by the helper's features; only the highest advantage result is added. Consumed by this action.");
        rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", spellcastOnly ? "spellcast" : "action")
                .put("activation", "optional").put("defaultOn", true);
        rule.putObject("condition").put("expr", "!contains(event.roll.tags, \"reaction\") && !contains(event.roll.tags, \"damage\")");
        rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", HELP_OPTION);
        ArrayNode steps = rule.putArray("steps");
        if (!experiences.isEmpty()) {
            ObjectNode choose = steps.addObject().put("type", "choose").put("prompt", "Helper Experience").put("min", 1).put("max", 1)
                    .put("as", "experience");
            ArrayNode options = choose.putArray("options");
            options.addObject().put("id", "none").put("label", "No Experience");
            for (int i = 0; i < experiences.size(); i++) {
                Experience experience = experiences.get(i);
                options.addObject().put("id", "experience-" + i).put("label", "Tactician: " + experience.name() + " ("
                        + (experience.mod() < 0 ? String.valueOf(experience.mod()) : "+" + experience.mod()) + ")");
            }
            choose.putObject("inline").put("default", "none").put("ariaLabel", "Helper Experience");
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
        return effect;
    }

    /**
     * Task K1: the helper's Experiences from their sheet, as v1 read them ({@code name} text and whole {@code mod}); others are skipped.
     */
    static List<Experience> experiences(JsonNode list) {
        List<Experience> out = new ArrayList<>();
        for (JsonNode experience : list)
            if (experience.path("name").isTextual() && experience.path("mod").isInt())
                out.add(new Experience(experience.path("name").asText(), experience.path("mod").asInt()));
        return out;
    }

    /**
     * Task K1: the help record of a roll sent through the ordinary roll path with v2 help (the roll request {@code request} and its
     * {@code advantagePool}): the help effects' source keys and the contributions of their dice and options, as v1's transactional help
     * roll recorded them ({@code helpAlly}). The caller sets it on the posted roll and keeps only the highest of the roll's single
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

    static int die(JsonNode value) {
        if (!value.isInt() || !DICE.contains(value.asInt()))
            throw new IllegalArgumentException("Choose a Help advantage die: d4, d6, d8, d10, d12, d20 or d100.");
        return value.asInt();
    }

    static ObjectNode effect(String helperId, String helperName, JsonNode rule, JsonNode experiences) {
        int sides = die(rule.path("die"));
        ObjectNode effect = MAPPER.createObjectNode().put("id", "help-" + java.util.UUID.randomUUID())
                .put("name", "Help from " + helperName).put("kind", "buff").put("until", "manual")
                .put("source", "Help an Ally").put("sourceActorId", helperId)
                .put("text", "d" + sides + " advantage on your next action roll, determined by the helper's features. Only the highest advantage die counts.");
        ObjectNode help = effect.putObject("helpAlly").put("die", sides);
        if (rule.path("spellcastOnly").asBoolean()) help.put("spellcastOnly", true);
        String target = help.path("spellcastOnly").asBoolean() ? "spellcast" : "action";
        ArrayNode options = effect.putArray("rollOptions");
        options.addObject().put("id", "help").put("label", "Help an Ally").put("roll", target)
                .put("advantage", "advantage").put("helpAllyDie", sides).put("defaultOn", true).put("hostOwned", true)
                .put("description", "Fixed d" + sides + " helper die; only the highest advantage result is added. Consumed by this action.");
        ((ObjectNode) options.get(0)).putArray("excludeRolls").add("reaction").add("damage");
        int index = 0;
        for (JsonNode experience : experiences) {
            if (!experience.path("name").isTextual() || !experience.path("mod").isInt()) continue;
            ObjectNode option = options.addObject().put("id", "experience-" + index++)
                    .put("label", "Tactician: " + experience.path("name").asText())
                    .put("roll", target).put("value", experience.path("mod").asInt()).put("hostOwned", true)
                    .put("exclusive", "tactician-experience");
            option.putObject("cost").put("hope", 1);
            option.putArray("excludeRolls").add("reaction").add("damage");
        }
        return effect;
    }

    static void validateEffects(JsonNode before, JsonNode next) {
        Map<String, JsonNode> previous = new HashMap<>();
        for (JsonNode effect : before.path("effects"))
            if (effect.has("helpAlly")) previous.put(effect.path("id").asText(), effect);
        Set<String> ids = new HashSet<>();
        for (JsonNode effect : next.path("effects")) {
            String id = effect.path("id").asText();
            if (!effect.has("helpAlly") && !previous.containsKey(id)) continue;
            if (!ids.add(id) || !effect.equals(previous.get(id)))
                throw new IllegalArgumentException("Help buffs and their dice are determined by the host. Remove the buff with X.");
        }
    }

    static void refreshPool(ObjectNode roll) {
        if (!roll.has("helpAlly")) return;
        Set<String> labels = new HashSet<>();
        labels.add("Advantage");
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

    static boolean applyRoll(ObjectNode sheet, JsonNode input, ObjectNode roll, int maxDice, Random random) {
        Map<String, JsonNode> effects = new HashMap<>();
        for (JsonNode effect : sheet.path("effects"))
            if (effect.has("helpAlly")) effects.put("effect:" + effect.path("id").asText(), effect);
        List<JsonNode> selected = new ArrayList<>();
        Set<String> consumed = new HashSet<>();
        for (JsonNode option : input.path("hostOptions")) {
            JsonNode effect = effects.get(option.path("key").asText());
            if (effect == null) {
                if (option.has("helpAllyDie")) throw new IllegalArgumentException("This help buff is no longer active.");
                continue;
            }
            if ("help".equals(option.path("id").asText())) {
                selected.add(option);
                consumed.add(option.path("key").asText());
            }
        }
        for (JsonNode option : input.path("hostOptions")) {
            JsonNode effect = effects.get(option.path("key").asText());
            if (effect == null) continue;
            if (!consumed.contains(option.path("key").asText()))
                throw new IllegalArgumentException("Select the help advantage option to use the helper's Experience.");
        }
        if (selected.isEmpty()) {
            if (input.has("helpAdvantage")) throw new IllegalArgumentException("No Help an Ally option was selected.");
            return false;
        }
        List<String> tags = List.of(input.path("source").asText().split(","));
        if (!"duality".equals(input.path("kind").asText()) || !tags.contains("action") || tags.contains("reaction")
                || tags.contains("damage") || !input.path("helpAdvantage").isBoolean())
            throw new IllegalArgumentException("Help an Ally applies only to an action roll, never a reaction or damage roll.");
        for (JsonNode option : selected)
            if (effects.get(option.path("key").asText()).path("helpAlly").path("spellcastOnly").asBoolean()
                    && !tags.contains("spellcast"))
                throw new IllegalArgumentException("Enchanted Aid can help only a Spellcast action.");
        boolean advantage = input.path("helpAdvantage").asBoolean();
        ArrayNode breakdown = roll.withArray("breakdown");
        ObjectNode own = null;
        int ownResult = 0;
        for (JsonNode part : breakdown) {
            if ("Advantage".equals(part.path("label").asText())) {
                if (own != null || part.path("rolls").size() != 1 || !part.path("expression").asText().matches("1d(?:4|6|8|10|12|20|100)"))
                    throw new IllegalArgumentException("Roll at most one own advantage die.");
                own = (ObjectNode) part;
                ownResult = part.path("total").asInt();
            }
            if (advantage && "Disadvantage".equals(part.path("label").asText()))
                throw new IllegalArgumentException("Advantage and disadvantage must cancel before rolling.");
        }
        if (!advantage && own != null) throw new IllegalArgumentException("The advantage selection changed. Reopen the roll.");
        if (roll.path("rolls").size() + (advantage ? selected.size() : 0) > maxDice)
            throw new IllegalArgumentException("Help dice exceed the host's dice limit.");
        int highest = ownResult;
        ObjectNode winner = own;
        List<ObjectNode> pool = new ArrayList<>();
        if (own != null) pool.add(own);
        for (JsonNode option : selected) {
            JsonNode effect = effects.get(option.path("key").asText());
            int sides = die(effect.path("helpAlly").path("die"));
            ObjectNode part = breakdown.addObject().put("label", effect.path("name").asText())
                    .put("expression", "1d" + sides).put("total", 0);
            ArrayNode values = part.putArray("rolls");
            if (advantage) {
                int result = random.nextInt(sides) + 1;
                values.add(result);
                roll.withArray("rolls").add(result);
                if (result > highest) { highest = result; winner = part; }
            }
            part.putArray("notes").addObject().put("label", "Help an Ally")
                    .put("impact", advantage ? "Only the highest advantage die counts" : "Advantage cancelled or declined; help consumed");
            pool.add(part);
        }
        for (ObjectNode part : pool) {
            part.put("total", part == winner ? highest : 0);
            if (part != winner && !part.path("rolls").isEmpty()) part.putArray("dropped").add(0);
        }
        roll.put("total", Math.addExact(roll.path("total").asInt(), highest - ownResult));
        ObjectNode summary = roll.putObject("helpAlly").put("highest", highest).put("helpers", selected.size());
        ArrayNode sourceKeys = summary.putArray("sourceKeys");
        ArrayNode labels = summary.putArray("labels");
        for (String key : consumed) {
            sourceKeys.add(key);
            String name = effects.get(key).path("name").asText();
            labels.add(name);
            for (JsonNode option : effects.get(key).path("rollOptions"))
                labels.add(OnlineSessionServer.optionContributionLabel(name, option.path("label").asText()));
        }
        ArrayNode kept = MAPPER.createArrayNode();
        for (JsonNode effect : sheet.path("effects"))
            if (!consumed.contains("effect:" + effect.path("id").asText())) kept.add(effect);
        sheet.set("effects", kept);
        return true;
    }
}
