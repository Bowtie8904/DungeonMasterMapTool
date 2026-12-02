package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The host's effect lifecycle (task G3a), mirroring {@code lifecycle.ts}: it runs the end conditions ({@code ends}) and
 * {@code while} conditions of the v2 effects a saved sheet holds, and zeroes the shared pools of resources whose
 * {@code while} is false. Conditions are evaluated through {@link PassiveStatFold#lifecycleCondition}, in the effect's own
 * source scope. Callers produce the events and save the changed sheet in the same store transaction as the change that
 * produced them; see docs/AUTOMATION_V2_SCHEMA.md, "Effect lifecycle (G3a)".
 */
public final class EffectLifecycle {
    private EffectLifecycle() { }

    private static final int MAX_SETTLE_ROUNDS = 100;

    /**
     * One lifecycle event of the sheet's character: an end event name ({@code damage.after}, {@code hp.marked},
     * {@code damage.dealt}, {@code action.used}, {@code attack.made}...), its documented event data, and the source tags of
     * the roll that produced it (empty when no roll did). A tag {@code option:effect:<effect id>:<option>} (or
     * {@code option:effect:<effect id>:roll:<option>:<option>}) keeps an effect whose end names {@code <option>} in
     * {@code unlessOption}.
     */
    public record Event(String name, Map<String, Object> data, List<String> rollTags) {
        public Event {
            data = Map.copyOf(data);
            rollTags = List.copyOf(rollTags);
        }
    }

    /** The removed effects (as they were), the pool keys set to 0, and conditions that could not be evaluated. */
    public record Result(List<JsonNode> ended, List<String> zeroed, List<String> problems) {
        public boolean changed() { return !ended.isEmpty() || !zeroed.isEmpty(); }
    }

    /** A v2 effect instance (it has a {@code key}; v1 instances do not) that is not DM-managed. */
    private static boolean lifecycleEffect(JsonNode effect) {
        return effect.isObject() && effect.path("key").isTextual() && !effect.path("dmManaged").asBoolean(false);
    }

    private static boolean preserved(JsonNode effect, String option, List<String> tags) {
        String prefix = "option:effect:" + effect.path("id").asText() + ":";
        return tags.contains(prefix + option) || tags.contains(prefix + "roll:" + option + ":" + option);
    }

    /**
     * {@code endEffects}: every v2 effect with a holder end condition on the event whose {@code when} holds and whose
     * {@code unlessOption} the roll did not select counts the event; on its {@code count}-th counted event (default 1) the
     * effect is removed, else the count is kept in {@code endProgress}. Changes {@code sheet} in place.
     *
     * @param folds builds the stat fold of the sheet as it is now (the conditions read its actor, resources and effects)
     */
    public static Result end(ObjectNode sheet, String actorId, Event event, Function<ObjectNode, PassiveStatFold> folds) {
        List<JsonNode> ended = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        if (!(sheet.get("effects") instanceof ArrayNode effects)) return new Result(ended, List.of(), problems);
        PassiveStatFold fold = null;
        for (int i = 0; i < effects.size(); i++) {
            JsonNode effect = effects.get(i);
            if (!lifecycleEffect(effect) || !effect.path("ends").isArray()) continue;
            boolean ends = false;
            boolean counted = false;
            ObjectNode progress = effect.path("endProgress").isObject() ? ((ObjectNode) effect.get("endProgress")).deepCopy()
                    : sheet.objectNode();
            JsonNode list = effect.get("ends");
            for (int index = 0; index < list.size() && !ends; index++) {
                JsonNode end = list.get(index);
                if (!event.name().equals(end.path("event").asText()) || !"holder".equals(end.path("actor").asText("holder"))) continue;
                if (end.path("unlessOption").isTextual() && preserved(effect, end.get("unlessOption").textValue(), event.rollTags())) continue;
                boolean holds;
                if (!end.has("when")) holds = true;
                else {
                    if (fold == null) fold = folds.apply(sheet);
                    try {
                        holds = fold.lifecycleCondition("effect:" + effect.path("id").asText(), effect, end.get("when"), event.data());
                    } catch (EvaluationException | IllegalArgumentException e) {
                        problems.add(effect.path("name").asText() + ": end condition " + (index + 1) + ": " + e.getMessage());
                        continue;
                    }
                }
                if (!holds) continue;
                int count = progress.path(String.valueOf(index)).asInt(0) + 1;
                if (count >= end.path("count").asInt(1)) ends = true;
                else {
                    progress.put(String.valueOf(index), count);
                    counted = true;
                }
            }
            if (ends) {
                ended.add(effect);
                effects.remove(i--);
            } else if (counted) ((ObjectNode) effect).set("endProgress", progress);
        }
        return new Result(ended, List.of(), problems);
    }

    /**
     * {@code settleEffects}: removes every v2 effect whose {@code while} is false, repeated until none ends (an ended effect
     * can end one that requires it), then zeroes every shared pool whose declaring resource's {@code while} is false.
     * Changes {@code sheet} in place.
     */
    public static Result settle(ObjectNode sheet, String actorId, Function<ObjectNode, PassiveStatFold> folds) {
        List<JsonNode> ended = new ArrayList<>();
        List<String> zeroed = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        boolean candidates = false;
        if (sheet.get("effects") instanceof ArrayNode effects)
            for (JsonNode effect : effects) if (lifecycleEffect(effect) && effect.has("while")) candidates = true;
        if (candidates) {
            for (int round = 0; round < MAX_SETTLE_ROUNDS; round++) {
                ArrayNode effects = (ArrayNode) sheet.get("effects");
                PassiveStatFold fold = folds.apply(sheet);
                List<Integer> ending = new ArrayList<>();
                for (int i = 0; i < effects.size(); i++) {
                    JsonNode effect = effects.get(i);
                    if (!lifecycleEffect(effect) || !effect.has("while")) continue;
                    try {
                        if (!fold.lifecycleCondition("effect:" + effect.path("id").asText(), effect, effect.get("while"), null))
                            ending.add(i);
                    } catch (EvaluationException | IllegalArgumentException e) {
                        if (round == 0) problems.add(effect.path("name").asText() + ": while condition: " + e.getMessage());
                    }
                }
                if (ending.isEmpty()) break;
                List<JsonNode> removed = new ArrayList<>();
                for (int j = ending.size() - 1; j >= 0; j--) removed.add(0, effects.remove((int) ending.get(j)));
                ended.addAll(removed);
            }
        }
        for (String key : folds.apply(sheet).idlePools(problems)) {
            JsonNode current = sheet.path("resources").get(key);
            if (current != null && current.isNumber() && current.doubleValue() == 0) continue;
            sheet.withObject("/resources").put(key, 0);
            zeroed.add(key);
        }
        return new Result(ended, zeroed, problems);
    }

    /** The {@code attack.made} / {@code action.used} / {@code damage.dealt} events of a posted roll of the holder. */
    public static List<Event> rollEvents(JsonNode roll) {
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        List<Event> events = new ArrayList<>();
        Map<String, Object> rollData = new LinkedHashMap<>();
        rollData.put("kind", tags.contains("damage") ? "damage" : tags.contains("reaction") ? "reaction" : tags.contains("action") ? "action" : "plain");
        rollData.put("tags", tags);
        rollData.put("total", roll.path("total").asDouble(0));
        if (tags.contains("attack")) events.add(new Event("attack.made", Map.of("roll", rollData), tags));
        if (tags.contains("action")) events.add(new Event("action.used", Map.of("action", Map.of("source", roll.path("label").asText(""))), tags));
        if (tags.contains("damage")) {
            Map<String, Object> damage = new LinkedHashMap<>();
            damage.put("amount", roll.path("total").asDouble(0));
            damage.put("type", tags.contains("magicdamage") || tags.contains("spelldamage") ? "magic" : "physical");
            events.add(new Event("damage.dealt", Map.of("damage", damage), tags));
        }
        return events;
    }
}
