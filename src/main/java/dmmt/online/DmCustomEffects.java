package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;

/** Builds the restricted effect definitions authored by the DM, never by a player. */
public final class DmCustomEffects {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> STATS = Set.of("trait.Agility", "trait.Strength", "trait.Finesse",
            "trait.Instinct", "trait.Presence", "trait.Knowledge", "traits", "proficiency", "evasion",
            "armorScore", "majorThreshold", "severeThreshold", "thresholds", "hpSlots", "stressSlots");
    private static final Set<String> ROLLS = Set.of("action", "reaction", "attack", "spellcast", "damage",
            "magicdamage", "spelldamage", "trait:Agility", "trait:Strength", "trait:Finesse",
            "trait:Instinct", "trait:Presence", "trait:Knowledge");
    private static final Set<String> DURATIONS = Set.of("manual", "scene", "rest", "shortRest", "longRest", "session");

    private DmCustomEffects() { }

    /**
     * Mirrors the browser's capacity reconciliation (engine.ts {@code reconcileCapacity}) so host-side apply, removal and expiry
     * keep slots exact: {@code v2Grants} returns the summed source-lifetime {@code grant} of {@code hp} or {@code stress} of the
     * sheet's v2 sources, effects included (the browser folds them into {@code hpSlots}/{@code stressSlots}, engine.ts V2_STATS).
     * Like the browser (task M2), a stored v1 effect's {@code modifiers} are not folded: v1 automation does not run.
     */
    public static void reconcileCapacity(ObjectNode sheet, ToIntFunction<String> v2Grants) {
        for (String kind : new String[]{"hp", "stress"}) {
            int desired = v2Grants.applyAsInt(kind);
            int applied = sheet.path("capacityApplied").path(kind).asInt(0);
            int delta = desired - applied;
            if (delta == 0 || !(sheet.get(kind) instanceof ObjectNode track)) continue;
            int slots = track.path("slots").asInt();
            int total = track.path("total").asInt(slots);
            int floor = kind.equals("hp") ? Math.max(1, Math.min(slots, sheet.path("permanentHp").asInt(0))) : 1;
            int target = Math.max(Math.min(floor, slots), Math.min(total, slots + delta));
            ObjectNode capacity = sheet.withObject("/capacityApplied");
            capacity.put("hp", capacity.path("hp").asInt(0)).put("stress", capacity.path("stress").asInt(0));
            capacity.put(kind, applied + target - slots);
            track.put("slots", target).put("on", Math.min(track.path("on").asInt(), target));
            if (capacity.path("hp").asInt() == 0 && capacity.path("stress").asInt() == 0) sheet.remove("capacityApplied");
        }
    }

    /**
     * The effect instance for a DM dialog definition (task K6): the typed v2 instance ({@link #toV2}) of the dialog's presets.
     * Invalid definitions throw; so (task M3) does a preset that needs a primitive v2 lacks ({@link #v2Blocker}), which the
     * host no longer stores as a v1 instance.
     */
    public static ObjectNode create(JsonNode definition) {
        return toV2(v1Shape(definition));
    }

    /**
     * Why a v1 DM effect instance cannot become a v2 instance, or null when it can. Mitigation presets convert since task L3 and
     * penalty dice ({@code -1d6}) as subtracted {@code rollModifier} dice since task M3b ({@link #toV2}).
     */
    public static String v2Blocker(JsonNode effect) {
        // v1 applies only the first of two damage modifiers that differ only in their damage tag (engine.ts damageModifiers);
        // v2 would apply both, so convert-v1.ts rejects the pair (damageDuplicates) and the effect stays v1.
        java.util.Map<JsonNode, String> seen = new java.util.HashMap<>();
        for (JsonNode modifier : effect.path("modifiers")) {
            String roll = modifier.path("roll").asText("");
            if (!DAMAGE_TAGS.contains(roll)) continue;
            ObjectNode rest = modifier.deepCopy();
            rest.remove("roll");
            String other = seen.putIfAbsent(rest, roll);
            if (other != null && !other.equals(roll))
                return "damage modifiers that differ only in their damage tag stay on the v1 path: v1 applies only the first of them";
        }
        return null;
    }

    /** The number state of a v2 DM effect's remaining uses (convert-v1.ts DM_USES_STATE). */
    public static final String USES_STATE = "dmUses";
    private static final Set<String> DAMAGE_TAGS = Set.of("damage", "physicaldamage", "magicdamage", "spelldamage");

    /**
     * Task K6: the v2 instance of a v1 DM effect instance built by {@link #v1Shape}, the same JSON that
     * {@code convertV1DmEffect} (convert-v1.ts) produces for it (shared fixture {@code dm-custom-effects.json}). Its own presets
     * become effect rules (stat modifiers {@code modify}, HP/Stress slots {@code grant}, roll modifiers automatic before-roll
     * {@code rollModifier} rules, options optional before-roll rules, resource actions action rules); its uses become the
     * number state {@value #USES_STATE} and {@code while: state.dmUses > 0}, spent by each option (one per roll) and action, or
     * by an automatic after-roll rule on the expiring roll. {@code dmManaged} stays on the instance as its protection marker.
     */
    static ObjectNode toV2(JsonNode v1) {
        String blocker = v2Blocker(v1);
        if (blocker != null) throw new IllegalArgumentException("This DM effect cannot use v2 automation: " + blocker + ".");
        ObjectNode effect = MAPPER.createObjectNode();
        String name = v1.path("name").asText();
        effect.put("key", name).put("name", name).put("kind", v1.path("kind").asText()).put("stacking", "stack");
        if (v1.has("text")) effect.put("text", v1.path("text").asText());
        boolean uses = v1.has("dmUsesRemaining");
        boolean onRoll = v1.has("dmConsumeOnRoll");
        ArrayNode rules = MAPPER.createArrayNode();
        if (uses) {
            ObjectNode state = passive(rules, "dm-uses").addObject().put("type", "state").put("id", USES_STATE).put("valueType", "number");
            state.put("initial", v1.path("dmUsesRemaining").asInt()).put("max", v1.path("dmUsesMax").asInt(v1.path("dmUsesRemaining").asInt()));
        }
        JsonNode modifiers = v1.path("modifiers");
        for (int i = 0; i < modifiers.size(); i++) {
            JsonNode modifier = modifiers.get(i);
            if (modifier.has("stat")) {
                String stat = modifier.path("stat").asText();
                ArrayNode steps = passive(rules, "modifiers-" + i);
                if (stat.equals("hpSlots") || stat.equals("stressSlots"))
                    steps.addObject().put("type", "grant").put("stat", stat.equals("hpSlots") ? "hp" : "stress")
                            .put("amount", modifier.path("value").asInt()).put("lifetime", "source");
                else steps.addObject().put("type", "modify").put("stat", stat).put("value", modifier.path("value").asInt());
            } else {
                ObjectNode rule = rules.addObject().put("id", "modifiers-" + i);
                rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", rollTarget(modifier.path("roll").asText()))
                        .put("activation", "automatic").put("scope", "any");
                rollModifier(rule.putArray("steps"), modifier);
            }
        }
        for (JsonNode action : v1.path("actions")) {
            ObjectNode rule = rules.addObject().put("id", "action-" + action.path("id").asText()).put("label", action.path("label").asText());
            rule.putObject("trigger").put("type", "action").put("timing", "action").put("visibility", "sheet");
            ArrayNode steps = rule.putArray("steps");
            if (uses && !onRoll) requireUse(steps);
            spend(steps, action.path("cost"));
            for (JsonNode step : action.path("steps"))
                steps.addObject().put("type", "change").put("operation", step.path("op").asText())
                        .put("amount", step.path("amount").asInt()).putObject("resource").put("track", step.path("resource").asText());
            if (uses && !onRoll) spendUse(steps);
        }
        for (JsonNode option : v1.path("rollOptions")) {
            String id = option.path("id").asText();
            ObjectNode rule = rules.addObject().put("id", "option-" + id).put("label", option.path("label").asText());
            ObjectNode trigger = rule.putObject("trigger").put("type", "roll").put("phase", "before")
                    .put("on", rollTarget(option.path("roll").asText())).put("activation", "optional").put("audience", "self").put("scope", "any");
            if (option.has("defaultOn")) trigger.put("defaultOn", option.path("defaultOn").asBoolean());
            ArrayNode steps = rule.putArray("steps");
            if (uses && !onRoll) requireUse(steps);
            rollModifier(steps, option);
            if (option.has("advantage")) steps.addObject().put("type", "dualityDice").put("operation", option.path("advantage").asText());
            spend(steps, option.path("cost"));
            if (uses && !onRoll) spendUse(steps);
            ObjectNode presentation = rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", id);
            if (option.has("exclusive")) presentation.put("selectionGroup", option.path("exclusive").asText());
        }
        // Task L3: each mitigation preset becomes the effect's own automatic damage.before rule (L2c's EffectDef.mitigation, the
        // rule convert-v1.ts's mitigation builds): the damage type as a require, then the damage rule. It spends no DM use.
        for (JsonNode option : v1.path("mitigation")) {
            ObjectNode rule = rules.addObject().put("id", "mitigation-" + option.path("id").asText());
            rule.putObject("trigger").put("type", "event").put("event", "damage.before").put("activation", "automatic");
            rule.put("label", option.path("label").asText());
            ArrayNode steps = rule.putArray("steps");
            String type = option.path("when").path("type").asText("");
            if (!type.isEmpty()) {
                ObjectNode require = steps.addObject().put("type", "require");
                require.putObject("when").put("expr", "event.damage.type == \"" + type + "\"");
                require.put("unavailable", "magic".equals(type) ? "Magic damage only" : "Physical damage only");
            }
            for (String mode : List.of("double", "halve", "reduce", "negate", "severity")) {
                if (!option.has(mode)) continue;
                ObjectNode step = steps.addObject().put("type", "adjustDamage").put("operation", mode);
                if (mode.equals("reduce") || mode.equals("severity")) step.put("amount", option.path(mode).asInt());
            }
        }
        if (onRoll) {
            String tag = v1.path("dmConsumeOnRoll").asText();
            String matches = DAMAGE_TAGS.contains(tag)
                    ? "!event.roll.hasDuality && " + tagged("damage") + ("damage".equals(tag) ? "" : " && " + tagged(tag))
                    : "event.roll.hasDuality && " + tagged(tag);
            ObjectNode rule = rules.addObject().put("id", "dm-use-on-roll")
                    .put("description", "Expires after " + tag.replace("trait:", "") + " rolls");
            rule.putObject("trigger").put("type", "roll").put("phase", "after").put("on", "any").put("activation", "automatic");
            rule.putObject("condition").put("expr", "state." + USES_STATE + " > 0 && " + matches);
            rule.putObject("presentation").put("noReport", true);
            spendUse(rule.putArray("steps"));
        }
        if (!rules.isEmpty()) effect.putObject("automation").set("rules", rules);
        if (uses) effect.putObject("while").put("expr", "state." + USES_STATE + " > 0");
        effect.put("id", v1.path("id").asText()).put("until", v1.path("until").asText("manual")).put("dmManaged", true);
        // Task TX3a: the rules' required texts, as convert-v1.ts's convertV1DmEffect writes them.
        dmmt.online.automation.RuleTexts.fillEffect(effect);
        return effect;
    }

    /** Fields {@link #v1Shape} writes on a v1 DM effect instance; a stored instance with any other field stays v1 (task Q2). */
    private static final Set<String> V1_FIELDS = Set.of("id", "name", "kind", "until", "dmManaged", "text", "dmUsesRemaining",
            "dmUsesMax", "dmConsumeOnRoll", "modifiers", "rollOptions", "mitigation", "actions");
    private static final Set<String> V1_MODIFIER = Set.of("stat", "roll", "value", "dice");
    private static final Set<String> V1_OPTION = Set.of("id", "label", "roll", "value", "hostOwned", "dice", "advantage", "cost",
            "defaultOn", "exclusive");
    private static final Set<String> V1_ACTION = Set.of("id", "label", "hostOwned", "cost", "steps");
    private static final Set<String> V1_COST = Set.of("hope", "stress");
    private static final Set<String> V1_STEP = Set.of("op", "resource", "amount");
    private static final Set<String> V1_MITIGATION = Set.of("id", "label", "passive", "when", "halve", "double", "negate", "reduce", "severity");
    /** Converted stored instances by their v1 JSON (task Q2): each distinct saved effect converts once, not on every hydration. */
    private static final int MIGRATION_CACHE_LIMIT = 256;
    private static final java.util.Map<JsonNode, ObjectNode> MIGRATED = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<JsonNode, ObjectNode> eldest) {
                    return size() > MIGRATION_CACHE_LIMIT;
                }
            });

    /**
     * Task Q2: converts, in place, every saved v1 DM effect instance of the sheet that {@link #toV2} represents exactly (see
     * {@link #storedV1Blocker}) into its v2 instance; every other effect is left unchanged. The instance keeps its {@code id},
     * so its saved state namespace ({@code effect:<id>}) and the DM's controls stay attached, and its remaining and total uses
     * become the declared {@value #USES_STATE} state's initial value and maximum. The conversion is deterministic, so running
     * it again (each hydration of a sheet saved before the conversion, or a stale browser copy of it) gives the same instance,
     * and a converted instance is never converted again. Returns the number of converted effects.
     */
    public static int migrateStored(ObjectNode sheet) {
        if (!(sheet.get("effects") instanceof ArrayNode effects)) return 0;
        int converted = 0;
        for (int i = 0; i < effects.size(); i++) {
            JsonNode effect = effects.get(i);
            if (!effect.path("dmManaged").asBoolean() || isV2(effect)) continue;
            ObjectNode v2 = MIGRATED.get(effect);
            if (v2 == null) {
                if (storedV1Blocker(effect) != null) continue;
                v2 = toV2(effect);
                MIGRATED.put(effect.deepCopy(), v2);
            }
            effects.set(i, v2.deepCopy());
            converted++;
        }
        return converted;
    }

    /**
     * Why a saved v1 DM effect instance stays v1 (task Q2), or null when {@link #toV2} represents it exactly. Besides
     * {@link #v2Blocker}, the instance must have exactly the shape {@link #v1Shape} writes (no other field anywhere, valid
     * presets, one to 100 remaining uses), as {@code convertV1DmEffect} (convert-v1.ts) requires: a field {@code toV2} does not
     * read would otherwise be dropped.
     */
    static String storedV1Blocker(JsonNode effect) {
        if (!(effect instanceof ObjectNode) || !effect.path("dmManaged").isBoolean() || !effect.path("dmManaged").asBoolean())
            return "not a DM-managed effect instance";
        if (isV2(effect)) return "already a v2 instance";
        String unknown = unknownField(effect, V1_FIELDS);
        if (unknown != null) return "field " + unknown + " has no v2 mapping";
        if (!effect.path("id").isTextual() || !effect.path("id").asText().matches("[A-Za-z0-9_:.-]{1,128}"))
            return "invalid id";
        String name = effect.path("name").asText("");
        if (!effect.path("name").isTextual() || name.isBlank() || name.length() > 100) return "invalid name";
        if (!Set.of("buff", "debuff").contains(effect.path("kind").asText()) || !effect.path("kind").isTextual()) return "invalid kind";
        if (effect.has("until") && (!effect.path("until").isTextual() || !DURATIONS.contains(effect.path("until").asText())))
            return "invalid duration";
        if (effect.has("text") && !effect.path("text").isTextual()) return "invalid text";
        boolean uses = effect.has("dmUsesRemaining");
        if (uses) {
            JsonNode remaining = effect.path("dmUsesRemaining");
            if (!remaining.isInt() || remaining.asInt() < 1 || remaining.asInt() > 100) return "remaining uses must be 1 to 100";
            JsonNode max = effect.path("dmUsesMax");
            if (effect.has("dmUsesMax") && (!max.isInt() || max.asInt() < remaining.asInt() || max.asInt() > 100))
                return "invalid total uses";
            if (effect.has("dmConsumeOnRoll") && (!effect.path("dmConsumeOnRoll").isTextual()
                    || !ROLLS.contains(effect.path("dmConsumeOnRoll").asText())))
                return "invalid use expiration trigger";
        } else if (effect.has("dmUsesMax") || effect.has("dmConsumeOnRoll")) return "use fields without remaining uses";
        String blocker = v2Blocker(effect);
        if (blocker != null) return blocker;
        for (String list : List.of("modifiers", "rollOptions", "actions", "mitigation"))
            if (effect.has(list) && !effect.path(list).isArray()) return list + " must be a list";
        for (JsonNode modifier : effect.path("modifiers")) {
            if (unknownField(modifier, V1_MODIFIER) != null || modifier.has("stat") == modifier.has("roll")) return "invalid modifier";
            if (!modifier.path("value").isInt() || modifier.has("dice") && (modifier.has("stat") || !validDice(modifier.path("dice"))))
                return "invalid modifier";
            if (modifier.has("stat") ? !STATS.contains(modifier.path("stat").asText()) : !ROLLS.contains(modifier.path("roll").asText()))
                return "invalid modifier target";
        }
        java.util.Set<String> groups = new java.util.HashSet<>();
        for (JsonNode option : effect.path("rollOptions")) {
            if (unknownField(option, V1_OPTION) != null || !option.path("id").isTextual() || !option.path("label").isTextual()
                    || !ROLLS.contains(option.path("roll").asText()) || !option.path("value").isInt()
                    || option.has("dice") && !validDice(option.path("dice"))
                    || option.has("advantage") && !Set.of("advantage", "disadvantage").contains(option.path("advantage").asText())
                    || option.has("defaultOn") && !option.path("defaultOn").isBoolean()
                    || option.has("exclusive") && !option.path("exclusive").isTextual()
                    || option.has("hostOwned") && !option.path("hostOwned").asBoolean() || !validCost(option))
                return "invalid roll option";
            groups.add(option.path("exclusive").asText(null));
        }
        // v1 spends one use per roll however many of the effect's options are selected; v2 needs them in one selection group.
        if (uses && !effect.has("dmConsumeOnRoll") && effect.path("rollOptions").size() > 1 && (groups.size() > 1 || groups.contains(null)))
            return "roll options of a use-limited effect must share one exclusive group";
        // Task L3: a mitigation preset exactly as v1Shape writes it: passive, an optional damage type and one damage rule.
        for (JsonNode option : effect.path("mitigation")) {
            if (unknownField(option, V1_MITIGATION) != null || !option.path("id").isTextual() || !option.path("label").isTextual()
                    || !option.path("passive").isBoolean() || !option.path("passive").asBoolean())
                return "invalid mitigation preset";
            if (option.has("when") && (unknownField(option.path("when"), Set.of("type")) != null
                    || !Set.of("physical", "magic").contains(option.path("when").path("type").asText())))
                return "invalid mitigation preset";
            int rules = 0;
            for (String mode : List.of("halve", "double", "negate")) if (option.has(mode)) {
                if (!option.path(mode).isBoolean() || !option.path(mode).asBoolean()) return "invalid mitigation preset";
                rules++;
            }
            for (String mode : List.of("reduce", "severity")) if (option.has(mode)) {
                JsonNode amount = option.path(mode);
                // Any integral JSON number (2 or 2.0), as convertV1DmEffect's Number.isInteger reads it.
                if (!amount.isNumber() || amount.doubleValue() != Math.rint(amount.doubleValue())
                        || amount.doubleValue() < 1 || amount.doubleValue() > 100) return "invalid mitigation preset";
                rules++;
            }
            if (rules != 1) return "invalid mitigation preset";
        }
        for (JsonNode action : effect.path("actions")) {
            if (unknownField(action, V1_ACTION) != null || !action.path("id").isTextual() || !action.path("label").isTextual()
                    || action.has("hostOwned") && !action.path("hostOwned").asBoolean() || !validCost(action)
                    || !action.path("steps").isArray())
                return "invalid resource action";
            for (JsonNode step : action.path("steps"))
                if (unknownField(step, V1_STEP) != null || !Set.of("clear", "mark", "gain").contains(step.path("op").asText())
                        || !Set.of("hp", "stress", "hope", "armor").contains(step.path("resource").asText())
                        || !step.path("amount").isInt() || step.path("amount").asInt() < 1)
                    return "invalid resource action step";
        }
        return null;
    }

    private static String unknownField(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) return "(not an object)";
        var names = node.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) return name;
        }
        return null;
    }

    private static boolean validDice(JsonNode dice) {
        return dice.isTextual() && dice.asText().matches("-?(?:[1-9]|[1-9][0-9])d(?:4|6|8|10|12|20|100)");
    }

    private static boolean validCost(JsonNode part) {
        if (!part.has("cost")) return true;
        JsonNode cost = part.path("cost");
        if (unknownField(cost, V1_COST) != null) return false;
        for (JsonNode value : cost) if (!value.isInt() || value.asInt() < 0) return false;
        return true;
    }

    private static ArrayNode passive(ArrayNode rules, String id) {
        ObjectNode rule = rules.addObject().put("id", id);
        rule.putObject("trigger").put("type", "passive");
        return rule.putArray("steps");
    }

    /** v1 roll tags as v2 roll targets: damage-type tags select the roll by that exact tag (convert-v1.ts rollTarget). */
    private static String rollTarget(String target) {
        return DAMAGE_TAGS.contains(target) && !"damage".equals(target) ? "source:" + target : target;
    }

    private static String tagged(String tag) {
        return "contains(event.roll.tags, \"" + tag + "\")";
    }

    private static void rollModifier(ArrayNode steps, JsonNode part) {
        ObjectNode step = steps.addObject().put("type", "rollModifier").put("value", part.path("value").asInt());
        String dice = part.path("dice").asText("");
        if (!dice.isEmpty()) {
            // Task M3b: a penalty die (-1d6) is subtracted from the roll, as v1's signed dice term.
            boolean subtract = dice.startsWith("-");
            String[] pieces = (subtract ? dice.substring(1) : dice).split("d");
            ObjectNode spec = step.putObject("dice").put("count", Integer.parseInt(pieces[0])).put("sides", Integer.parseInt(pieces[1]));
            if (subtract) spec.put("subtract", true);
        }
    }

    private static void spend(ArrayNode steps, JsonNode cost) {
        for (String track : List.of("hope", "stress"))
            if (cost.path(track).asInt() > 0)
                steps.addObject().put("type", "spend").put("amount", cost.path(track).asInt()).putObject("resource").put("track", track);
    }

    private static void requireUse(ArrayNode steps) {
        ObjectNode step = steps.addObject().put("type", "require");
        step.putObject("when").put("expr", "state." + USES_STATE + " > 0");
        step.put("unavailable", "This effect has no uses remaining.");
    }

    private static void spendUse(ArrayNode steps) {
        ObjectNode step = steps.addObject().put("type", "setState").put("state", USES_STATE);
        step.putObject("value").put("expr", "state." + USES_STATE + " - 1");
    }

    /**
     * True for a v2 DM effect instance (task K6): it has a {@code key}, as every v2 instance, and its automation, if any, is v2
     * (read through the P4 accessor). A v1 instance keeps its {@code EffectDef} fields on the effect object.
     */
    public static boolean isV2(JsonNode effect) {
        return effect.path("key").isTextual() || SourceAutomation.of(effect.path("automation")).isV2();
    }

    /**
     * The remaining uses of a DM effect, or null when it has no use limit (or, task M3, is a v1 instance): a v2 effect's saved
     * {@value #USES_STATE} state (its declared initial value until a use is spent), read through the P4 accessor.
     */
    public static Integer usesRemaining(JsonNode sheet, JsonNode effect) {
        if (!isV2(effect)) return null;
        SourceAutomation.Declaration declaration = declaredUses(effect);
        if (declaration == null) return null;
        JsonNode saved = sheet.path("automationState").path("sources").path("effect:" + effect.path("id").asText())
                .path("state").path(USES_STATE);
        return saved.isNumber() ? saved.asInt() : declaration.step().node().path("initial").asInt();
    }

    /** The total uses of a v2 DM effect (its state's maximum), or null when it has no use limit or is a v1 instance. */
    public static Integer usesMax(JsonNode effect) {
        if (!isV2(effect)) return null;
        SourceAutomation.Declaration declaration = declaredUses(effect);
        return declaration == null ? null : declaration.step().node().path("max").asInt();
    }

    private static SourceAutomation.Declaration declaredUses(JsonNode effect) {
        String name = effect.path("name").asText("effect");
        SourceAutomation automation = SourceAutomation.of(effect.path("automation"));
        if (!automation.isV2()) return null;
        for (SourceAutomation.Declaration state : automation.v2("classes", name.isBlank() ? "effect" : name).declarations().states())
            if (USES_STATE.equals(state.id())) return state;
        return null;
    }

    /**
     * The v1 instance shape of a DM dialog definition (every DM effect before task K6): only the intermediate {@link #create} converts
     * with {@link #toV2}, the same conversion a saved v1 instance takes on hydration ({@link #migrateStored}), so the two cannot drift.
     * Never stored since task M3; tests build saved v1 instances with it (task M2c: no longer public).
     */
    static ObjectNode v1Shape(JsonNode definition) {
        String name = definition.path("name").asText("").trim();
        String kind = definition.path("kind").asText();
        String until = definition.path("until").asText("manual");
        String text = definition.path("text").asText("").trim();
        if (name.isEmpty() || name.length() > 100 || text.length() > 2000
                || !Set.of("buff", "debuff").contains(kind) || !DURATIONS.contains(until))
            throw new IllegalArgumentException("Enter a valid name, effect type and duration.");
        JsonNode parts = definition.path("parts");
        if (!parts.isArray() || parts.isEmpty() || parts.size() > 40)
            throw new IllegalArgumentException("Add between 1 and 40 effect presets.");
        int uses = definition.has("uses") ? integer(definition, "uses", 0, 100) : 0;
        String consumeOn = definition.path("consumeOn").asText("selected");
        if (!"selected".equals(consumeOn) && !ROLLS.contains(consumeOn))
            throw new IllegalArgumentException("Choose a valid use expiration trigger.");
        if (!"selected".equals(consumeOn) && uses == 0)
            throw new IllegalArgumentException("Roll-based expiration requires a positive use limit.");
        ObjectNode effect = MAPPER.createObjectNode().put("id", "dm-" + UUID.randomUUID())
                .put("name", name).put("kind", kind).put("until", until)
                .put("dmManaged", true).put("text", text);
        if (uses > 0) effect.put("dmUsesRemaining", uses).put("dmUsesMax", uses);
        if (uses > 0 && !"selected".equals(consumeOn)) effect.put("dmConsumeOnRoll", consumeOn);
        ArrayNode modifiers = effect.putArray("modifiers");
        ArrayNode options = effect.putArray("rollOptions");
        ArrayNode mitigation = effect.putArray("mitigation");
        ArrayNode actions = effect.putArray("actions");
        int index = 0;
        for (JsonNode part : parts) {
            String type = part.path("type").asText();
            String target = part.path("target").asText();
            switch (type) {
                case "stat", "roll" -> {
                    if (!(type.equals("stat") ? STATS : ROLLS).contains(target))
                        throw new IllegalArgumentException("Choose a valid modifier target.");
                    int value = integer(part, "value", -100, 100);
                    String dice = "roll".equals(type) ? dice(part) : "";
                    if (value == 0 && dice.isEmpty())
                        throw new IllegalArgumentException("A modifier needs a nonzero value or die.");
                    ObjectNode modifier = modifiers.addObject().put(type.equals("stat") ? "stat" : "roll", target)
                            .put("value", value);
                    if (!dice.isEmpty()) modifier.put("dice", dice);
                }
                case "option" -> {
                    if (!ROLLS.contains(target)) throw new IllegalArgumentException("Choose a valid roll target.");
                    int value = integer(part, "value", -100, 100);
                    String dice = dice(part);
                    String advantage = part.path("advantage").asText("");
                    if (!Set.of("", "advantage", "disadvantage").contains(advantage))
                        throw new IllegalArgumentException("Choose a valid advantage option.");
                    if (value == 0 && dice.isEmpty() && advantage.isEmpty())
                        throw new IllegalArgumentException("A roll option needs a modifier, die or advantage.");
                    ObjectNode option = options.addObject().put("id", "part-" + index).put("label", name)
                            .put("roll", target).put("value", value).put("hostOwned", true);
                    if (!dice.isEmpty()) option.put("dice", dice);
                    if (!advantage.isEmpty()) option.put("advantage", advantage);
                    addCost(part, option);
                    if (part.path("defaultOn").asBoolean()) option.put("defaultOn", true);
                    if (uses > 0) option.put("exclusive", "dm-effect:" + effect.path("id").asText());
                }
                case "action" -> {
                    String resource = part.path("target").asText();
                    String operation = part.path("operation").asText();
                    if (!Set.of("hp", "stress", "hope", "armor").contains(resource)
                            || !Set.of("clear", "mark", "gain").contains(operation)
                            || "hope".equals(resource) && "mark".equals(operation)
                            || !"hope".equals(resource) && "gain".equals(operation))
                        throw new IllegalArgumentException("Choose a valid resource operation.");
                    int amount = integer(part, "value", 1, 100);
                    String label = part.path("label").asText("").trim();
                    if (label.isEmpty() || label.length() > 100)
                        throw new IllegalArgumentException("Enter an action label (1–100 characters).");
                    ObjectNode action = actions.addObject().put("id", "part-" + index)
                            .put("label", label).put("hostOwned", true);
                    addCost(part, action);
                    action.putArray("steps").addObject().put("op", operation).put("resource", resource).put("amount", amount);
                }
                case "narrative" -> {
                    String note = part.path("text").asText("").trim();
                    if (note.isEmpty() || note.length() > 1000)
                        throw new IllegalArgumentException("Enter a narrative effect description.");
                    effect.put("text", effect.path("text").asText().isEmpty() ? note : effect.path("text").asText() + "\n" + note);
                }
                case "mitigation" -> {
                    if (!Set.of("physical", "magic", "any").contains(target))
                        throw new IllegalArgumentException("Choose a valid damage type.");
                    String mode = part.path("mode").asText();
                    if (!Set.of("halve", "double", "negate", "reduce", "severity").contains(mode))
                        throw new IllegalArgumentException("Choose a valid damage rule.");
                    ObjectNode item = mitigation.addObject().put("id", "part-" + index).put("label", name).put("passive", true);
                    if (!target.equals("any")) item.putObject("when").put("type", target);
                    if (mode.equals("reduce") || mode.equals("severity")) item.put(mode, integer(part, "value", 1, 100));
                    else item.put(mode, true);
                }
                default -> throw new IllegalArgumentException("Unknown effect preset: " + type);
            }
            index++;
        }
        if (modifiers.isEmpty()) effect.remove("modifiers");
        if (options.isEmpty()) effect.remove("rollOptions");
        if (mitigation.isEmpty()) effect.remove("mitigation");
        if (actions.isEmpty()) effect.remove("actions");
        if (uses > 0 && "selected".equals(consumeOn) && options.isEmpty() && actions.isEmpty())
            throw new IllegalArgumentException("Use-based expiry requires a roll option or resource action.");
        return effect;
    }

    /**
     * The v2 effect instance for a DM dialog definition, with the given instance id. Every preset becomes an effect rule:
     * <ul>
     *   <li>{@code stat}: a passive {@code modify} (or, for {@code hpSlots}/{@code stressSlots}, a source-lifetime
     *       {@code grant}), rule {@code modifiers-<n>};</li>
     *   <li>{@code roll}: an automatic before-roll {@code rollModifier} rule {@code modifiers-<n>} (n counts stat and roll
     *       presets together);</li>
     *   <li>{@code action}: an action rule {@code action-part-<i>} (i is the preset's position in the definition);</li>
     *   <li>{@code option}: an optional before-roll rule {@code option-part-<i>};</li>
     *   <li>{@code mitigation}: an automatic {@code damage.before} rule {@code mitigation-part-<i>};</li>
     *   <li>{@code narrative}: a line appended to the effect text.</li>
     * </ul>
     * Rules are ordered: use state, modifiers, actions, options, mitigation, use-on-roll. A use limit becomes the number state
     * {@value #USES_STATE} and {@code while: state.dmUses > 0}; each option (one per roll, all options share one selection
     * group) and action spends a use, or, with a roll-based expiry, an automatic after-roll rule spends it on matching rolls.
     * {@code dmManaged} marks the instance as DM-protected.
     */
    static ObjectNode createWithId(JsonNode definition, String id) {
        String name = definition.path("name").asText("").trim();
        String kind = definition.path("kind").asText();
        String until = definition.path("until").asText("manual");
        String text = definition.path("text").asText("").trim();
        if (name.isEmpty() || name.length() > 100 || text.length() > 2000
                || !Set.of("buff", "debuff").contains(kind) || !DURATIONS.contains(until))
            throw new IllegalArgumentException("Enter a valid name, effect type and duration.");
        JsonNode parts = definition.path("parts");
        if (!parts.isArray() || parts.isEmpty() || parts.size() > 40)
            throw new IllegalArgumentException("Add between 1 and 40 effect presets.");
        int uses = definition.has("uses") ? integer(definition, "uses", 0, 100) : 0;
        String consumeOn = definition.path("consumeOn").asText("selected");
        if (!"selected".equals(consumeOn) && !ROLLS.contains(consumeOn))
            throw new IllegalArgumentException("Choose a valid use expiration trigger.");
        if (!"selected".equals(consumeOn) && uses == 0)
            throw new IllegalArgumentException("Roll-based expiration requires a positive use limit.");
        boolean limited = uses > 0;
        boolean onRoll = limited && !"selected".equals(consumeOn);
        boolean perUse = limited && !onRoll;

        ObjectNode effect = MAPPER.createObjectNode();
        effect.put("key", name).put("name", name).put("kind", kind).put("stacking", "stack").put("text", text);
        ArrayNode modifierRules = MAPPER.createArrayNode();
        ArrayNode actionRules = MAPPER.createArrayNode();
        ArrayNode optionRules = MAPPER.createArrayNode();
        ArrayNode mitigationRules = MAPPER.createArrayNode();
        java.util.Map<String, String> damageModifiers = new java.util.HashMap<>();
        boolean damageTagPair = false;
        int index = 0;
        for (JsonNode part : parts) {
            String type = part.path("type").asText();
            String target = part.path("target").asText();
            switch (type) {
                case "stat", "roll" -> {
                    if (!(type.equals("stat") ? STATS : ROLLS).contains(target))
                        throw new IllegalArgumentException("Choose a valid modifier target.");
                    int value = integer(part, "value", -100, 100);
                    String dice = "roll".equals(type) ? dice(part) : "";
                    if (value == 0 && dice.isEmpty())
                        throw new IllegalArgumentException("A modifier needs a nonzero value or die.");
                    String id2 = "modifiers-" + modifierRules.size();
                    if (type.equals("stat")) {
                        ArrayNode steps = passive(modifierRules, id2);
                        if (target.equals("hpSlots") || target.equals("stressSlots"))
                            steps.addObject().put("type", "grant").put("stat", target.equals("hpSlots") ? "hp" : "stress")
                                    .put("amount", value).put("lifetime", "source");
                        else steps.addObject().put("type", "modify").put("stat", target).put("value", value);
                    } else {
                        ObjectNode rule = modifierRules.addObject().put("id", id2);
                        rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", rollTarget(target))
                                .put("activation", "automatic").put("scope", "any");
                        rollModifier(rule.putArray("steps"), value, dice);
                        if (DAMAGE_TAGS.contains(target)) {
                            String other = damageModifiers.putIfAbsent(value + "|" + dice, target);
                            if (other != null && !other.equals(target)) damageTagPair = true;
                        }
                    }
                }
                case "option" -> {
                    if (!ROLLS.contains(target)) throw new IllegalArgumentException("Choose a valid roll target.");
                    int value = integer(part, "value", -100, 100);
                    String dice = dice(part);
                    String advantage = part.path("advantage").asText("");
                    if (!Set.of("", "advantage", "disadvantage").contains(advantage))
                        throw new IllegalArgumentException("Choose a valid advantage option.");
                    if (value == 0 && dice.isEmpty() && advantage.isEmpty())
                        throw new IllegalArgumentException("A roll option needs a modifier, die or advantage.");
                    int[] cost = cost(part);
                    String optionId = "part-" + index;
                    ObjectNode rule = optionRules.addObject().put("id", "option-" + optionId).put("label", name);
                    ObjectNode trigger = rule.putObject("trigger").put("type", "roll").put("phase", "before")
                            .put("on", rollTarget(target)).put("activation", "optional").put("audience", "self").put("scope", "any");
                    if (part.path("defaultOn").asBoolean()) trigger.put("defaultOn", true);
                    ArrayNode steps = rule.putArray("steps");
                    if (perUse) requireUse(steps);
                    rollModifier(steps, value, dice);
                    if (!advantage.isEmpty()) steps.addObject().put("type", "dualityDice").put("operation", advantage);
                    spend(steps, cost);
                    if (perUse) spendUse(steps);
                    ObjectNode presentation = rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", optionId);
                    if (limited) presentation.put("selectionGroup", "dm-effect:" + id);
                }
                case "action" -> {
                    String operation = part.path("operation").asText();
                    if (!Set.of("hp", "stress", "hope", "armor").contains(target)
                            || !Set.of("clear", "mark", "gain").contains(operation)
                            || "hope".equals(target) && "mark".equals(operation)
                            || !"hope".equals(target) && "gain".equals(operation))
                        throw new IllegalArgumentException("Choose a valid resource operation.");
                    int amount = integer(part, "value", 1, 100);
                    String label = part.path("label").asText("").trim();
                    if (label.isEmpty() || label.length() > 100)
                        throw new IllegalArgumentException("Enter an action label (1–100 characters).");
                    int[] cost = cost(part);
                    ObjectNode rule = actionRules.addObject().put("id", "action-part-" + index).put("label", label);
                    rule.putObject("trigger").put("type", "action").put("timing", "action").put("visibility", "sheet");
                    ArrayNode steps = rule.putArray("steps");
                    if (perUse) requireUse(steps);
                    spend(steps, cost);
                    steps.addObject().put("type", "change").put("operation", operation)
                            .put("amount", amount).putObject("resource").put("track", target);
                    if (perUse) spendUse(steps);
                }
                case "narrative" -> {
                    String note = part.path("text").asText("").trim();
                    if (note.isEmpty() || note.length() > 1000)
                        throw new IllegalArgumentException("Enter a narrative effect description.");
                    String current = effect.path("text").asText();
                    effect.put("text", current.isEmpty() ? note : current + "\n" + note);
                }
                case "mitigation" -> {
                    if (!Set.of("physical", "magic", "any").contains(target))
                        throw new IllegalArgumentException("Choose a valid damage type.");
                    String mode = part.path("mode").asText();
                    if (!Set.of("halve", "double", "negate", "reduce", "severity").contains(mode))
                        throw new IllegalArgumentException("Choose a valid damage rule.");
                    boolean amount = mode.equals("reduce") || mode.equals("severity");
                    int value = amount ? integer(part, "value", 1, 100) : 0;
                    ObjectNode rule = mitigationRules.addObject().put("id", "mitigation-part-" + index);
                    rule.putObject("trigger").put("type", "event").put("event", "damage.before").put("activation", "automatic");
                    rule.put("label", name);
                    ArrayNode steps = rule.putArray("steps");
                    if (!target.equals("any")) {
                        ObjectNode require = steps.addObject().put("type", "require");
                        require.putObject("when").put("expr", "event.damage.type == \"" + target + "\"");
                        require.put("unavailable", "magic".equals(target) ? "Magic damage only" : "Physical damage only");
                    }
                    ObjectNode step = steps.addObject().put("type", "adjustDamage").put("operation", mode);
                    if (amount) step.put("amount", value);
                }
                default -> throw new IllegalArgumentException("Unknown effect preset: " + type);
            }
            index++;
        }
        if (perUse && optionRules.isEmpty() && actionRules.isEmpty())
            throw new IllegalArgumentException("Use-based expiry requires a roll option or resource action.");
        if (damageTagPair)
            throw new IllegalArgumentException("Damage modifiers that differ only in their damage tag cannot be combined in one "
                    + "effect; use one modifier.");

        ArrayNode rules = MAPPER.createArrayNode();
        if (limited) {
            passive(rules, "dm-uses").addObject().put("type", "state").put("id", USES_STATE).put("valueType", "number")
                    .put("initial", uses).put("max", uses);
        }
        rules.addAll(modifierRules).addAll(actionRules).addAll(optionRules).addAll(mitigationRules);
        if (onRoll) {
            String matches = DAMAGE_TAGS.contains(consumeOn)
                    ? "!event.roll.hasDuality && " + tagged("damage") + ("damage".equals(consumeOn) ? "" : " && " + tagged(consumeOn))
                    : "event.roll.hasDuality && " + tagged(consumeOn);
            ObjectNode rule = rules.addObject().put("id", "dm-use-on-roll")
                    .put("description", "Expires after " + consumeOn.replace("trait:", "") + " rolls");
            rule.putObject("trigger").put("type", "roll").put("phase", "after").put("on", "any").put("activation", "automatic");
            rule.putObject("condition").put("expr", "state." + USES_STATE + " > 0 && " + matches);
            rule.putObject("presentation").put("noReport", true);
            spendUse(rule.putArray("steps"));
        }
        if (!rules.isEmpty()) effect.putObject("automation").set("rules", rules);
        if (limited) effect.putObject("while").put("expr", "state." + USES_STATE + " > 0");
        effect.put("id", id).put("until", until).put("dmManaged", true);
        dmmt.online.automation.RuleTexts.fillEffect(effect);
        return effect;
    }

    /** The hope and stress cost of an option or action preset: {hope, stress}, each 0 to 100. */
    private static int[] cost(JsonNode part) {
        int hope = part.has("hopeCost") ? integer(part, "hopeCost", 0, 100) : 0;
        int stress = part.has("stressCost") ? integer(part, "stressCost", 0, 100) : 0;
        return new int[]{hope, stress};
    }

    private static void spend(ArrayNode steps, int[] cost) {
        if (cost[0] > 0) steps.addObject().put("type", "spend").put("amount", cost[0]).putObject("resource").put("track", "hope");
        if (cost[1] > 0) steps.addObject().put("type", "spend").put("amount", cost[1]).putObject("resource").put("track", "stress");
    }

    /** A before-roll modifier step; a negative die ({@code -1d6}) is subtracted from the roll. */
    private static void rollModifier(ArrayNode steps, int value, String dice) {
        ObjectNode step = steps.addObject().put("type", "rollModifier").put("value", value);
        if (!dice.isEmpty()) {
            boolean subtract = dice.startsWith("-");
            String[] pieces = (subtract ? dice.substring(1) : dice).split("d");
            ObjectNode spec = step.putObject("dice").put("count", Integer.parseInt(pieces[0])).put("sides", Integer.parseInt(pieces[1]));
            if (subtract) spec.put("subtract", true);
        }
    }

    private static String dice(JsonNode part) {
        String dice = part.path("dice").asText("").trim();
        if (!dice.isEmpty() && !dice.matches("-?(?:[1-9]|[1-9][0-9])?d(?:4|6|8|10|12|20|100)"))
            throw new IllegalArgumentException("Enter dice such as 1d6, 2d8 or -1d6.");
        if (dice.startsWith("d")) return "1" + dice;
        if (dice.startsWith("-d")) return "-1" + dice.substring(1);
        return dice;
    }

    private static void addCost(JsonNode part, ObjectNode action) {
        int hope = part.has("hopeCost") ? integer(part, "hopeCost", 0, 100) : 0;
        int stress = part.has("stressCost") ? integer(part, "stressCost", 0, 100) : 0;
        if (hope > 0 || stress > 0) {
            ObjectNode cost = action.putObject("cost");
            if (hope > 0) cost.put("hope", hope);
            if (stress > 0) cost.put("stress", stress);
        }
    }

    private static int integer(JsonNode node, String field, int min, int max) {
        JsonNode value = node.path(field);
        if (!value.isInt() || value.asInt() < min || value.asInt() > max)
            throw new IllegalArgumentException("Enter a whole number between " + min + " and " + max + ".");
        return value.asInt();
    }
}
