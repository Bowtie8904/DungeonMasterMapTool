package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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

    /**
     * The removed effects (as they were), the pool keys set to 0, conditions that could not be evaluated, and (task G3h) the report
     * lines of the ended effects' {@code effect.expired} consequences.
     */
    public record Result(List<JsonNode> ended, List<String> zeroed, List<String> problems, List<String> reports) {
        public Result(List<JsonNode> ended, List<String> zeroed, List<String> problems) {
            this(ended, zeroed, problems, List.of());
        }

        public boolean changed() { return !ended.isEmpty() || !zeroed.isEmpty(); }
    }

    private static final Map<String, String> TRACK_FIELDS = Map.of("hp", "hp", "stress", "stress", "armor", "armorTrack", "hope", "hope");

    /**
     * Task G3h ({@code expire} in lifecycle.ts): the consequences of an expiring v2 effect. Each {@code effect.expired} rule of its
     * own automation whose condition holds (in the effect's scope, with {@code event.effect {key, kind, cause}}) applies its steps
     * to the sheet: a {@code change} of hp, stress or armor marks ({@code mark}, {@code clear}, {@code set}, capped by the slots),
     * of Hope ({@code gain}, {@code clear}, {@code set}), or of a shared pool the effect declares or binds ({@code set},
     * {@code gain}, {@code clear}, {@code mark}; never below 0), and a {@code report} adds its text to {@code reports}.
     */
    private static void expire(ObjectNode sheet, JsonNode effect, String cause, PassiveStatFold fold, List<String> problems, List<String> reports) {
        JsonNode rules = effect.path("automation").path("rules");
        if (!rules.isArray()) return;
        String sourceKey = "effect:" + effect.path("id").asText();
        String name = effect.path("name").asText();
        for (JsonNode rule : rules) {
            if (!"event".equals(rule.path("trigger").path("type").asText()) || !"effect.expired".equals(rule.path("trigger").path("event").asText()))
                continue;
            Map<String, Object> data = Map.of("effect", Map.of("key", effectKey(effect), "kind", effect.path("kind").asText(""), "cause", cause));
            try {
                fold.requireRunnable(sourceKey);
                if (rule.has("condition") && !fold.lifecycleCondition(sourceKey, effect, rule.get("condition"), data)) continue;
                // Pools resolve first, so a rule that cannot apply changes nothing.
                Map<JsonNode, String> pools = new IdentityHashMap<>();
                for (JsonNode step : rule.path("steps"))
                    if (step.path("resource").path("resource").isTextual())
                        pools.put(step, fold.consequencePool(sourceKey, step.path("resource").path("resource").asText()));
                for (JsonNode step : rule.path("steps")) {
                    if ("report".equals(step.path("type").asText())) {
                        reports.add(step.path("text").asText().replace("{{", "{").replace("}}", "}"));
                        continue;
                    }
                    JsonNode amountNode = step.path("amount");
                    String operation = step.path("operation").asText();
                    String track = step.path("resource").path("track").asText(null);
                    if (track != null && TRACK_FIELDS.containsKey(track)) {
                        changeTrack(sheet, step);
                        continue;
                    }
                    String key = pools.get(step);
                    if (key == null) continue;
                    JsonNode stored = sheet.path("resources").get(key);
                    double current = stored != null && stored.isNumber() ? stored.doubleValue() : 0;
                    double amount = amountNode.isNumber() ? amountNode.doubleValue() : current;
                    double next = "set".equals(operation) ? Math.max(0, amount) : "gain".equals(operation) ? current + amount : Math.max(0, current - amount);
                    if (next == Math.rint(next) && Math.abs(next) < Integer.MAX_VALUE) sheet.withObject("/resources").put(key, (int) next);
                    else sheet.withObject("/resources").put(key, next);
                }
            } catch (EvaluationException | IllegalArgumentException e) {
                problems.add(name + ": expiry rule \"" + rule.path("id").asText() + "\": " + e.getMessage());
            }
        }
    }

    /**
     * A literal core track {@code change} of an expiry consequence or (task K9) a host-applied watch rule: {@code hp},
     * {@code stress} or {@code armor} marks ({@code mark}, {@code clear}, {@code set}) or Hope ({@code gain}, {@code clear},
     * {@code set}), capped by the track's slots and never below 0; {@code "all"} is the track's slots.
     */
    private static void changeTrack(ObjectNode sheet, JsonNode step) {
        String track = step.path("resource").path("track").asText(null);
        if (track == null || !TRACK_FIELDS.containsKey(track)) return;
        String operation = step.path("operation").asText();
        ObjectNode values = sheet.withObject("/" + TRACK_FIELDS.get(track));
        int slots = values.path("slots").asInt(), on = values.path("on").asInt();
        int amount = step.path("amount").isNumber() ? step.path("amount").asInt() : slots;
        boolean raise = "hope".equals(track) ? "gain".equals(operation) : "mark".equals(operation);
        values.put("on", "set".equals(operation) ? Math.max(0, Math.min(slots, amount))
                : raise ? Math.min(slots, on + amount) : Math.max(0, on - amount));
    }

    /**
     * A v2 effect instance (it has a {@code key}; v1 instances do not). A DM-managed one is included (task K6): its {@code ends}
     * and {@code while} are the DM's own (a v2 DM effect ends when its last use is spent, as v1's host consumed it), and only
     * player rules are kept from removing it. The browser's lifecycle leaves DM-managed effects to the host, since a player's
     * save cannot remove one. (G3h's watch rules still never remove a DM-managed effect: those are player rules.)
     */
    private static boolean lifecycleEffect(JsonNode effect) {
        return effect.isObject() && effect.path("key").isTextual();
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
        return end(sheet, event, folds, null);
    }

    /**
     * Task K2: the end conditions on the applying actor ({@code actor: "source"}) for one event of {@code sourceActorId}: every
     * v2 effect of the sheet whose {@code sourceActorId} is that actor counts it as {@link #end} counts a holder event. The
     * holder may be the applying actor itself. The producer is the applying actor's host damage notification
     * ({@code damage.after}, whose data carries {@code damage.severity} only).
     */
    public static Result endFromSource(ObjectNode sheet, String sourceActorId, Event event, Function<ObjectNode, PassiveStatFold> folds) {
        return end(sheet, event, folds, sourceActorId);
    }

    private static Result end(ObjectNode sheet, Event event, Function<ObjectNode, PassiveStatFold> folds, String sourceActorId) {
        String actor = sourceActorId == null ? "holder" : "source";
        List<JsonNode> ended = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        List<String> reports = new ArrayList<>();
        if (!(sheet.get("effects") instanceof ArrayNode effects)) return new Result(ended, List.of(), problems);
        PassiveStatFold fold = null;
        for (int i = 0; i < effects.size(); i++) {
            JsonNode effect = effects.get(i);
            if (!lifecycleEffect(effect) || !effect.path("ends").isArray()) continue;
            if (sourceActorId != null && !sourceActorId.equals(effect.path("sourceActorId").asText(null))) continue;
            boolean ends = false;
            boolean counted = false;
            ObjectNode progress = effect.path("endProgress").isObject() ? ((ObjectNode) effect.get("endProgress")).deepCopy()
                    : sheet.objectNode();
            JsonNode list = effect.get("ends");
            for (int index = 0; index < list.size() && !ends; index++) {
                JsonNode end = list.get(index);
                if (!event.name().equals(end.path("event").asText()) || !actor.equals(end.path("actor").asText("holder"))) continue;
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
                if (fold == null) fold = folds.apply(sheet);
                expire(sheet, effect, "lifecycle", fold, problems, reports);
                ended.add(effect);
                effects.remove(i--);
            } else if (counted) ((ObjectNode) effect).set("endProgress", progress);
        }
        return new Result(ended, List.of(), problems, reports);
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
        List<String> reports = new ArrayList<>();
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
                for (int index : ending) expire(sheet, effects.get(index), "lifecycle", fold, problems, reports);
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
        return new Result(ended, zeroed, problems, reports);
    }

    /**
     * Task G3h, the host's watch rule producer ({@code watchTransitions} in runtime.ts): every host-applied watch rule
     * ({@link SourceAutomation#isHostWatch}) whose trigger condition crossed its edge between {@code previous} (the stored sheet
     * before the change; null for a new sheet) and {@code sheet} runs, in sheet and rule order (sources of the changed sheet, then
     * sources only {@code previous} held): when its rule condition holds, its literal steps change {@code sheet} in place. A
     * source absent from a state reads its watch condition as false there; a rule condition is read on the current sheet, or on
     * {@code previous} for a source that left the sheet. {@code applyEffect} stores the effect as a G1 batch stores it
     * ({@code AutomationBatch.apply}: the definition without {@code duration}, plus {@code id}, {@code until}, {@code source},
     * {@code sourceActorId}, {@code sourceKey} and empty {@code params}), after removing what its {@code stacking} replaces;
     * {@code removeEffect} removes every effect of the holder with that key (a v1 effect by its name) that is not DM-managed, as
     * the runtime does ({@code fromSource}: only those this source applied). {@code previous} is read with the current
     * definitions of the sources both states hold ({@link #withCurrentDefinitions}). Returns the removed effects as {@code ended}; conditions that could not be evaluated keep their rule from
     * running and are returned as problems.
     *
     * @param folds builds the stat fold of a sheet state (the conditions read its actor, sources and effects)
     */
    public static Result watch(ObjectNode sheet, JsonNode previous, String actorId, Function<ObjectNode, PassiveStatFold> folds) {
        List<JsonNode> removed = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        PassiveStatFold now = folds.apply(sheet);
        // Only the watched state crosses an edge: the previous sheet is read with the current definitions of the sources both
        // states hold, so a catalog refresh that switches a source between v1 and v2 (or changes its rules) is no edge.
        PassiveStatFold before = previous instanceof ObjectNode old ? folds.apply(withCurrentDefinitions(old, sheet)) : null;
        Map<String, PassiveStatFold.Watch> current = new LinkedHashMap<>();
        for (PassiveStatFold.Watch watch : now.hostWatches()) current.putIfAbsent(watch.id(), watch);
        Map<String, PassiveStatFold.Watch> earlier = new LinkedHashMap<>();
        if (before != null) for (PassiveStatFold.Watch watch : before.hostWatches()) earlier.putIfAbsent(watch.id(), watch);
        List<String> ids = new ArrayList<>(current.keySet());
        for (String id : earlier.keySet()) if (!ids.contains(id)) ids.add(id);
        List<PassiveStatFold.Watch> fired = new ArrayList<>();
        for (String id : ids) {
            PassiveStatFold.Watch watch = current.containsKey(id) ? current.get(id) : earlier.get(id);
            boolean was;
            boolean is;
            try {
                was = earlier.containsKey(id) && before.watchCondition(earlier.get(id), true);
                is = current.containsKey(id) && now.watchCondition(current.get(id), true);
            } catch (EvaluationException | IllegalArgumentException e) {
                problems.add(watch.sourceName() + ": watch rule \"" + watch.rule().id() + "\": " + e.getMessage());
                continue;
            }
            boolean enter = "enter".equals(watch.rule().node().path("trigger").path("edge").asText());
            if (!(enter ? !was && is : was && !is)) continue;
            // Task K9: the trigger's given must hold on both states (a source absent from one fails it).
            if (watch.rule().node().path("trigger").has("given")) {
                try {
                    if (!earlier.containsKey(id) || !current.containsKey(id)
                            || !before.watchGiven(earlier.get(id)) || !now.watchGiven(current.get(id))) continue;
                } catch (EvaluationException | IllegalArgumentException e) {
                    problems.add(watch.sourceName() + ": watch rule \"" + watch.rule().id() + "\": " + e.getMessage());
                    continue;
                }
            }
            fired.add(watch);
        }
        for (PassiveStatFold.Watch watch : fired) {
            boolean present = current.containsKey(watch.id());
            PassiveStatFold scope = present ? folds.apply(sheet) : before;
            try {
                if (!scope.watchCondition(present ? watch : earlier.get(watch.id()), false)) continue;
            } catch (EvaluationException | IllegalArgumentException e) {
                problems.add(watch.sourceName() + ": watch rule \"" + watch.rule().id() + "\": " + e.getMessage());
                continue;
            }
            for (JsonNode step : watch.rule().steps()) {
                if ("applyEffect".equals(step.path("type").asText())) applyEffect(sheet, step.get("effect"), watch, actorId, removed);
                else if ("change".equals(step.path("type").asText())) changeTrack(sheet, step);
                else removeEffects(sheet, step.path("key").asText(), step.path("fromSource").asBoolean(false) ? watch.sourceKey() : null, removed);
            }
        }
        return new Result(removed, List.of(), problems);
    }

    private static final List<String> ROW_FIELDS = List.of("features", "heritage", "loadout", "vault", "activeWeapons",
            "carriedWeapons", "activeArmor", "carriedArmor", "inventory");

    /**
     * Task G3h ({@code withCurrentDefinitions} in lifecycle.ts): a copy of {@code previous} whose rows (by {@code instanceId}) and
     * effects (by {@code id}) that {@code current} also holds carry the current automation, so a watch condition compares the
     * two sheet states under one definition. Rows and effects only {@code previous} holds keep their own automation.
     */
    public static ObjectNode withCurrentDefinitions(ObjectNode previous, ObjectNode current) {
        Map<String, JsonNode> rows = new HashMap<>();
        for (String field : ROW_FIELDS)
            for (JsonNode row : rowsOf(current, field))
                if (row.path("instanceId").isTextual()) rows.put(row.get("instanceId").textValue(), row.get("automation"));
        Map<String, JsonNode> effects = new HashMap<>();
        for (JsonNode effect : current.path("effects"))
            if (effect.path("id").isTextual()) effects.put(effect.get("id").textValue(), effect.get("automation"));
        ObjectNode copy = previous.deepCopy();
        // Task K5: a row the stored sheet holds without an instanceId (only the browser assigns them) is the same source as the
        // current row with an ID of the same catalog ID (or name): it takes that ID and definition, so its state is read rather
        // than lost and the first save after an upgrade does not read the source as absent before (every enter would fire).
        Set<String> previousIds = new HashSet<>();
        for (String field : ROW_FIELDS)
            for (JsonNode row : rowsOf(copy, field))
                if (row.path("instanceId").isTextual()) previousIds.add(row.get("instanceId").textValue());
        Map<String, ArrayDeque<JsonNode>> unmatched = new HashMap<>();
        for (String field : ROW_FIELDS)
            for (JsonNode row : rowsOf(current, field))
                if (row.path("instanceId").isTextual() && !previousIds.contains(row.get("instanceId").textValue()))
                    unmatched.computeIfAbsent(identity(row), k -> new ArrayDeque<>()).add(row);
        for (String field : ROW_FIELDS)
            for (JsonNode row : rowsOf(copy, field)) {
                if (!(row instanceof ObjectNode object)) continue;
                if (row.path("instanceId").isTextual()) {
                    if (rows.containsKey(row.get("instanceId").textValue())) replaceAutomation(object, rows.get(row.get("instanceId").textValue()));
                    continue;
                }
                ArrayDeque<JsonNode> candidates = unmatched.get(identity(row));
                JsonNode match = candidates == null ? null : candidates.poll();
                if (match == null) continue;
                object.set("instanceId", match.get("instanceId"));
                replaceAutomation(object, match.get("automation"));
            }
        for (JsonNode effect : copy.path("effects"))
            if (effect instanceof ObjectNode object && effect.path("id").isTextual() && effects.containsKey(effect.get("id").textValue()))
                replaceAutomation(object, effects.get(effect.get("id").textValue()));
        return copy;
    }

    private static String identity(JsonNode row) {
        JsonNode id = row.path("catalog").path("id");
        return id.isTextual() ? id.textValue() : row.path("name").asText("");
    }

    private static List<JsonNode> rowsOf(JsonNode sheet, String field) {
        JsonNode value = sheet.get(field);
        List<JsonNode> out = new ArrayList<>();
        if (value == null) return out;
        if ("activeArmor".equals(field)) { if (value.isObject()) out.add(value); }
        else for (JsonNode row : value) if (row.isObject()) out.add(row);
        return out;
    }

    private static void replaceAutomation(ObjectNode row, JsonNode automation) {
        if (automation == null) row.remove("automation");
        else row.set("automation", automation);
    }

    /** The key a runtime reads an effect by: its {@code key}, or the name of a v1 effect, which has none. */
    private static String effectKey(JsonNode effect) {
        String key = effect.path("key").asText("");
        return key.isEmpty() ? effect.path("name").asText("") : key;
    }

    /** Removes the holder's effects of {@code key} that are not DM-managed (and of {@code sourceKey}, when given). */
    private static void removeEffects(ObjectNode sheet, String key, String sourceKey, List<JsonNode> removed) {
        if (!(sheet.get("effects") instanceof ArrayNode effects)) return;
        for (int i = effects.size() - 1; i >= 0; i--) {
            JsonNode effect = effects.get(i);
            // Task I5: a permanent effect, like a DM-managed one, is removed only outside rules (sheet edit mode).
            if (!effect.isObject() || effect.path("dmManaged").asBoolean(false) || "permanent".equals(effect.path("until").asText())
                    || !key.equals(effectKey(effect))) continue;
            if (sourceKey != null && !sourceKey.equals(effect.path("sourceKey").asText(null))) continue;
            removed.add(0, effects.remove(i));
        }
    }

    /** Task I3: removes the holder's effects of the named {@code group} (v1 or v2) that are not DM-managed, as v1's addEffect. */
    public static void removeGroup(ObjectNode sheet, String group, List<JsonNode> removed) {
        if (!(sheet.get("effects") instanceof ArrayNode effects)) return;
        for (int i = effects.size() - 1; i >= 0; i--) {
            JsonNode effect = effects.get(i);
            if (!effect.isObject() || effect.path("dmManaged").asBoolean(false) || !group.equals(effect.path("group").asText(null))) continue;
            removed.add(0, effects.remove(i));
        }
    }

    private static void applyEffect(ObjectNode sheet, JsonNode definition, PassiveStatFold.Watch watch, String actorId, List<JsonNode> removed) {
        String key = definition.path("key").asText();
        if (definition.path("group").isTextual()) removeGroup(sheet, definition.path("group").asText(), removed);
        switch (definition.path("stacking").asText()) {
            case "replaceKey" -> removeEffects(sheet, key, null, removed);
            case "replaceSource" -> removeEffects(sheet, key, watch.sourceKey(), removed);
            default -> { }
        }
        ObjectNode effect = definition.deepCopy();
        effect.put("id", "watch-" + UUID.randomUUID());
        effect.put("until", definition.path("duration").asText());
        effect.remove("duration");
        effect.put("source", watch.sourceName());
        effect.put("sourceActorId", actorId);
        effect.put("sourceKey", watch.sourceKey());
        effect.putObject("params");
        sheet.withArray("effects").add(effect);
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
