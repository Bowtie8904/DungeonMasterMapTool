package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * A brewed potion's recipe (Potioncraft Kit, docs/ONLINE_PLAY.md "Brewing potions"): how many of each ingredient kind it holds
 * and how it is delivered. Everything the potion does follows from it: each Heal clears 2 Hit Points, each Soothe 2 Stress, each
 * Empower gives +2 to the next damage roll and each Enhance +1 to the next action or reaction roll; every Bolster doubles all of
 * them again, and any number of Inverts makes them harmful (Heal becomes 2d8 direct physical damage per Heal, the rest marks or
 * penalties). The project's countdown is half the ingredients rounded up; contact or gas doubles the half before rounding. Its
 * Difficulty is 10 plus the ingredients.
 *
 * <p>The browser draws the same description from the same texts for the brew dialog's preview (web/src/daggerheart/potions.ts).
 */
record PotionRecipe(int heal, int soothe, int empower, int enhance, int bolster, int invert, String delivery) {
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = JsonMappers.MAPPER;
    /** The ingredient kinds, in the order the kit names them. */
    static final List<String> KINDS = List.of("heal", "soothe", "empower", "enhance", "bolster", "invert");
    static final List<String> DELIVERIES = List.of("ingest", "contact", "gas");
    /** The most ingredients of one potion (a Proficiency never exceeds 6). */
    static final int MAX_INGREDIENTS = 6;
    /** The longest potion name. */
    static final int MAX_NAME = 60;
    /** How many characters a thrown potion's target question may pick. */
    static final int MAX_TARGETS = 20;

    PotionRecipe {
        for (int count : new int[] {heal, soothe, empower, enhance, bolster, invert})
            if (count < 0 || count > MAX_INGREDIENTS) throw new IllegalArgumentException("Invalid potion ingredients.");
        if (!DELIVERIES.contains(delivery)) throw new IllegalArgumentException("Choose how the potion is delivered.");
    }

    /** The recipe `{counts: {heal: n, ...}, delivery}` of a brew pick or a stored project. */
    static PotionRecipe parse(JsonNode node) {
        JsonNode counts = node.path("counts");
        int[] values = new int[KINDS.size()];
        for (int i = 0; i < KINDS.size(); i++) {
            JsonNode value = counts.path(KINDS.get(i));
            if (!value.isMissingNode() && !value.canConvertToInt()) throw new IllegalArgumentException("Invalid potion ingredients.");
            values[i] = value.asInt(0);
        }
        for (var field : counts.properties())
            if (!KINDS.contains(field.getKey())) throw new IllegalArgumentException("Invalid potion ingredients.");
        return new PotionRecipe(values[0], values[1], values[2], values[3], values[4], values[5], node.path("delivery").asText(""));
    }

    int count(String kind) {
        return switch (kind) {
            case "heal" -> heal;
            case "soothe" -> soothe;
            case "empower" -> empower;
            case "enhance" -> enhance;
            case "bolster" -> bolster;
            case "invert" -> invert;
            default -> throw new IllegalArgumentException(kind);
        };
    }

    int ingredients() {
        return heal + soothe + empower + enhance + bolster + invert;
    }

    /** Half the ingredients rounded up; contact or gas doubles the half before rounding (so it equals the ingredients). */
    int countdown() {
        return "ingest".equals(delivery) ? (ingredients() + 1) / 2 : ingredients();
    }

    int difficulty() {
        return 10 + ingredients();
    }

    /** Whether it does anything: Bolster and Invert only change the other ingredients. */
    boolean hasEffect() {
        return heal + soothe + empower + enhance > 0;
    }

    boolean harmful() {
        return invert > 0;
    }

    private int multiplier() {
        return 1 << bolster;
    }

    /** Hit Points cleared, or (harmful) the d8s of direct physical damage. */
    int hitPoints() {
        return 2 * heal * multiplier();
    }

    int stress() {
        return 2 * soothe * multiplier();
    }

    int damageBonus() {
        return 2 * empower * multiplier();
    }

    int rollBonus() {
        return enhance * multiplier();
    }

    /** What the potion does, as one comparable key: two recipes with the same key make the same potion. */
    String effectsKey() {
        return String.join("|", delivery, Boolean.toString(harmful()), Integer.toString(hitPoints()), Integer.toString(stress()),
                Integer.toString(damageBonus()), Integer.toString(rollBonus()));
    }

    ObjectNode toJson() {
        ObjectNode node = MAPPER.createObjectNode();
        ObjectNode counts = node.putObject("counts");
        for (String kind : KINDS) if (count(kind) > 0) counts.put(kind, count(kind));
        return node.put("delivery", delivery);
    }

    /** The ingredients as the reports name them: "Heal ×2, Bolster". */
    String recipeText() {
        List<String> parts = new ArrayList<>();
        for (String kind : KINDS) {
            int count = count(kind);
            if (count == 0) continue;
            String name = TextCatalog.sharedText("potion.kind." + kind);
            parts.add(count == 1 ? name : TextCatalog.sharedText("potion.recipe.count", Map.of("kind", name, "count", count)));
        }
        return String.join(TextCatalog.sharedJoin("potion.recipeJoin"), parts);
    }

    String deliveryText() {
        return TextCatalog.sharedText("potion.delivery." + delivery);
    }

    /** The potion's description: what it does when drunk, applied or thrown. */
    String description() {
        String person = "ingest".equals(delivery) ? "self" : "other";
        String harm = harmful() ? ".harmful." : ".";
        List<String> clauses = new ArrayList<>();
        Map<String, Integer> amounts = new LinkedHashMap<>();
        amounts.put("heal", hitPoints());
        amounts.put("soothe", stress());
        amounts.put("empower", damageBonus());
        amounts.put("enhance", rollBonus());
        for (var entry : amounts.entrySet())
            if (entry.getValue() > 0)
                clauses.add(TextCatalog.sharedText("potion.clause." + entry.getKey() + harm + person, Map.of("amount", entry.getValue())));
        String effects = clauses.size() < 2 ? String.join("", clauses)
                : String.join(TextCatalog.sharedJoin("potion.effectsJoin"), clauses.subList(0, clauses.size() - 1))
                        + TextCatalog.sharedJoin("potion.effectsLastJoin") + clauses.getLast();
        return TextCatalog.sharedText("potion.lead." + delivery, Map.of("effects", effects));
    }

    /**
     * The inventory row of the finished potion `name`: a generated consumable carrying its own text and automation, and its
     * effects key ({@code potion}), which ties the name to its effects. Two recipes with the same effects make the same row, so
     * potions of one name always stack.
     */
    ObjectNode inventoryRow(String name) {
        ObjectNode row = MAPPER.createObjectNode().put("name", name).put("type", "consumable").put("qty", 1)
                .put("note", description()).put("generated", "potion").put("potion", effectsKey()).put("capped", true)
                .put("image", "/item-icons/lorc/bubbling-flask.svg");
        row.set("automation", automation(name));
        return row;
    }

    /**
     * The potion's automation: one action (Drink, Apply or Throw) that applies the effects to the drinker, to one touched
     * character, or (after a Finesse roll) to the characters within range, posts an inverted Heal's direct damage as a roll every
     * player can take, and uses one potion up.
     */
    ObjectNode automation(String name) {
        String action = TextCatalog.sharedText("potion.action." + delivery);
        ObjectNode rule = MAPPER.createObjectNode().put("id", "action-use").put("label", action);
        rule.putObject("trigger").put("type", "action");
        ArrayNode steps = rule.putArray("steps");
        switch (delivery) {
            case "ingest" -> effects(steps, name, null);
            case "contact" -> {
                selectTargets(steps, "potion.target.contact", 1, 1);
                forEachTarget(steps, name, 1);
            }
            default -> {
                steps.addObject().put("type", "requestRoll").put("trait", "Finesse").put("as", "throwRoll");
                selectTargets(steps, "potion.target.gas", 0, MAX_TARGETS);
                forEachTarget(steps, name, MAX_TARGETS);
            }
        }
        if (harmful() && heal > 0)
            steps.addObject().put("type", "requestChatRoll").put("label", TextCatalog.sharedText("potion.damage.label", Map.of("potion", name)))
                    .put("count", hitPoints()).put("sides", 8).put("damage", "physical").put("takeDamage", true).put("direct", true);
        steps.addObject().put("type", "consumeItem").put("amount", 1);
        rule.putObject("texts").put("button", action).put("chatButton", action).put("roll", action)
                .put("reportTitle", "{source} - " + action);
        ObjectNode automation = MAPPER.createObjectNode();
        automation.putArray("rules").add(rule);
        return automation;
    }

    private static void selectTargets(ArrayNode steps, String prompt, int min, int max) {
        steps.addObject().put("type", "selectTargets").put("prompt", TextCatalog.sharedText(prompt)).put("from", "allActors")
                .put("includeSelf", true).put("min", min).put("max", max).put("as", "targets");
    }

    private void forEachTarget(ArrayNode steps, String name, int max) {
        ObjectNode loop = steps.addObject().put("type", "forEach").put("item", "target").put("maxIterations", max);
        loop.putObject("collection").put("expr", "results.targets");
        effects(loop.putArray("steps"), name, "locals.target");
    }

    /** The steps that apply the effects to `target` (an expression; null: the potion's user). */
    private void effects(ArrayNode steps, String name, String target) {
        if (stress() > 0) change(steps, harmful() ? "mark" : "clear", "stress", stress(), target);
        if (!harmful() && hitPoints() > 0) change(steps, "clear", "hp", hitPoints(), target);
        if (damageBonus() > 0) prepared(steps, name, "damage", "damage", damageBonus(), target);
        if (rollBonus() > 0) prepared(steps, name, "roll", "duality", rollBonus(), target);
    }

    private static void change(ArrayNode steps, String operation, String track, int amount, String target) {
        ObjectNode step = steps.addObject().put("type", "change").put("operation", operation).put("amount", amount);
        step.putObject("resource").put("track", track);
        if (target != null) step.putObject("target").put("expr", target);
    }

    /**
     * A one-use modifier of the next roll `on` (`damage`, or `duality`: an action or reaction roll), as an effect whose own
     * before-roll rule adds it and removes the effect. A penalty is required, so it cannot be left out of the roll.
     */
    private void prepared(ArrayNode steps, String name, String text, String on, int amount, String target) {
        int value = harmful() ? -amount : amount;
        String signed = (value > 0 ? "+" : "−") + amount;
        String key = TextCatalog.sharedText("potion.effect." + text + ".name", Map.of("potion", name, "value", signed));
        ObjectNode step = steps.addObject().put("type", "applyEffect");
        if (target != null) step.putObject("target").put("expr", target);
        ObjectNode effect = step.putObject("effect").put("key", key).put("name", key).put("kind", harmful() ? "debuff" : "buff")
                .put("duration", "manual").put("stacking", "replaceKey")
                .put("text", TextCatalog.sharedText("potion.effect." + text + ".text", Map.of("value", signed)));
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject().put("id", "prepared").put("label", key);
        ObjectNode trigger = rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", on)
                .put("activation", harmful() ? "required" : "optional");
        if (!harmful()) trigger.put("defaultOn", true);
        rule.putObject("texts").put("name", key).put("option", key).put("applied", key);
        rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", "prepared");
        ArrayNode ruleSteps = rule.putArray("steps");
        ruleSteps.addObject().put("type", "rollModifier").put("value", value);
        ruleSteps.addObject().put("type", "removeEffect").put("self", true);
    }
}
