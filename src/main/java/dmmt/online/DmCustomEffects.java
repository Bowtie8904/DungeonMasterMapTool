package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.TokenConditionIcons;
import dmmt.online.automation.RuleTexts;
import dmmt.online.automation.SourceAutomation;
import dmmt.service.JsonMappers;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;

/** Builds the restricted effect definitions authored by the DM, never by a player. */
public final class DmCustomEffects {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final Set<String> STATS = Set.of("trait.Agility", "trait.Strength", "trait.Finesse",
            "trait.Instinct", "trait.Presence", "trait.Knowledge", "traits", "proficiency", "evasion",
            "armorScore", "majorThreshold", "severeThreshold", "thresholds", "hpSlots", "stressSlots");
    private static final Set<String> ROLLS = Set.of("action", "reaction", "attack", "spellcast", "damage",
            "magicdamage", "spelldamage", "trait:Agility", "trait:Strength", "trait:Finesse",
            "trait:Instinct", "trait:Presence", "trait:Knowledge");
    /** The Hope or Fear die sizes a roll option may set (12 is the normal die). */
    private static final Set<Integer> DUALITY_DICE = Set.of(12, 20);
    /** The advantage or disadvantage die sizes a roll option may set (6 is the normal die). */
    private static final Set<Integer> ADVANTAGE_DICE = Set.of(4, 6, 8, 10, 12, 20, 100);
    private static final Set<String> DURATIONS = Set.of("manual", "scene", "rest", "shortRest", "longRest", "session");

    private DmCustomEffects() { }

    /**
     * Mirrors the browser's capacity reconciliation (engine.ts {@code reconcileCapacity}) so host-side apply, removal and expiry
     * keep slots exact: {@code v2Grants} returns the summed source-lifetime {@code grant} of {@code hp} or {@code stress} of the
     * sheet's v2 sources, effects included (the browser folds them into {@code hpSlots}/{@code stressSlots}, engine.ts V2_STATS).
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

    /** The effect instance for a DM dialog definition, with a new random instance id; invalid definitions throw. */
    public static ObjectNode create(JsonNode definition) {
        return create(definition, "dm-" + UUID.randomUUID());
    }

    /** The number state of a v2 DM effect's remaining uses. */
    public static final String USES_STATE = "dmUses";
    private static final Set<String> DAMAGE_TAGS = Set.of("damage", "physicaldamage", "magicdamage", "spelldamage");

    /**
     * The v2 effect instance for a DM dialog definition, with the given instance id. Every preset becomes an effect rule:
     * <ul>
     *   <li>{@code stat}: a passive {@code modify} (or, for {@code hpSlots}/{@code stressSlots}, a source-lifetime
     *       {@code grant}), rule {@code modifiers-<n>};</li>
     *   <li>{@code roll}: an automatic before-roll {@code rollModifier} rule {@code modifiers-<n>} (n counts stat and roll
     *       presets together);</li>
     *   <li>{@code action}: an action rule {@code action-part-<i>} (i is the preset's position in the definition);</li>
     *   <li>{@code option}: an optional before-roll rule {@code option-part-<i>} (with the DM's description as its
     *       {@code description}, the roll dialog's line under the option); {@code hopeDie}/{@code fearDie} (12 or 20) and
     *       {@code advantageDie}/{@code disadvantageDie} (4 to 100) become {@code dualityDice} steps when they differ from
     *       the normal die;</li>
     *   <li>{@code mitigation}: an automatic {@code damage.before} rule {@code mitigation-part-<i>};</li>
     *   <li>{@code narrative}: a line appended to the effect text (none when the DM wrote a description).</li>
     * </ul>
     * A description ({@code text}) is the DM's own wording of the rules: the effect's text is the description alone, without
     * narrative lines (the sheet still shows the modifier badges).
     * Rules are ordered: use state, modifiers, actions, options, mitigation, use-on-roll. A use limit becomes the number state
     * {@value #USES_STATE} and {@code while: state.dmUses > 0}; each option (one per roll, all options share one selection
     * group) and action spends a use, or, with a roll-based expiry, an automatic after-roll rule spends it on matching rolls.
     * {@code dmManaged} marks the instance as DM-protected. An {@code iconId} (one of the custom token condition icons) links the
     * effect to a custom token condition ({@code onlineCondition}, id = the instance id), so the icon shows on the character's
     * tokens until the effect ends.
     */
    static ObjectNode create(JsonNode definition, String id) {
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
        String iconId = definition.path("iconId").asText("").trim();
        if (!iconId.isEmpty() && !TokenConditionIcons.isCustom(iconId))
            throw new IllegalArgumentException("Choose an available token icon.");
        if (!iconId.isEmpty() && OnlineTokenConditions.validationProblem("custom", name) != null)
            throw new IllegalArgumentException("An effect with a token icon needs a name of at most 80 characters.");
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
        boolean described = !text.isEmpty();
        Presets presets = new Presets(effect, name, id, limited, perUse, described);
        int index = 0;
        for (JsonNode part : parts) {
            presets.add(part, index);
            index++;
        }
        if (perUse && presets.optionRules.isEmpty() && presets.actionRules.isEmpty())
            throw new IllegalArgumentException("Use-based expiry requires a roll option or resource action.");
        if (presets.damageTagPair)
            throw new IllegalArgumentException("Damage modifiers that differ only in their damage tag cannot be combined in one "
                    + "effect; use one modifier.");

        ArrayNode rules = MAPPER.createArrayNode();
        if (limited) {
            passive(rules, "dm-uses").addObject().put("type", "state").put("id", USES_STATE).put("valueType", "number")
                    .put("initial", uses).put("max", uses);
        }
        rules.addAll(presets.modifierRules).addAll(presets.actionRules).addAll(presets.optionRules)
                .addAll(presets.mitigationRules);
        if (onRoll) addUseOnRoll(rules, consumeOn);
        if (!rules.isEmpty()) effect.putObject("automation").set("rules", rules);
        if (limited) effect.putObject("while").put("expr", "state." + USES_STATE + " > 0");
        effect.put("id", id).put("until", until).put("dmManaged", true);
        // Like a custom token condition: the linked condition shows the icon on the character's tokens while the effect lasts.
        if (!iconId.isEmpty()) effect.putObject("onlineCondition").put("id", id).put("iconId", iconId);
        RuleTexts.fillEffect(effect);
        return effect;
    }

    /** The automatic after-roll rule that spends a use on every roll matching {@code consumeOn}. */
    private static void addUseOnRoll(ArrayNode rules, String consumeOn) {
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

    /**
     * Collects the rules of a definition's presets, by kind, in preset order; a narrative preset extends the effect text
     * instead.
     */
    private static final class Presets {
        private final ObjectNode effect;
        private final String name;
        private final String id;
        private final boolean limited;
        private final boolean perUse;
        private final boolean described;
        final ArrayNode modifierRules = MAPPER.createArrayNode();
        final ArrayNode actionRules = MAPPER.createArrayNode();
        final ArrayNode optionRules = MAPPER.createArrayNode();
        final ArrayNode mitigationRules = MAPPER.createArrayNode();
        private final Map<String, String> damageModifiers = new HashMap<>();
        /** Whether two damage roll modifiers differ only in their damage tag. */
        boolean damageTagPair = false;

        Presets(ObjectNode effect, String name, String id, boolean limited, boolean perUse, boolean described) {
            this.effect = effect;
            this.name = name;
            this.id = id;
            this.limited = limited;
            this.perUse = perUse;
            this.described = described;
        }

        /** Adds the preset at position {@code index} of the definition; an invalid preset throws. */
        void add(JsonNode part, int index) {
            String type = part.path("type").asText();
            String target = part.path("target").asText();
            switch (type) {
                case "stat", "roll" -> addModifier(type, target, part);
                case "option" -> addOption(target, part, index);
                case "action" -> addAction(target, part, index);
                case "narrative" -> addNarrative(part);
                case "mitigation" -> addMitigation(target, part, index);
                default -> throw new IllegalArgumentException("Unknown effect preset: " + type);
            }
        }

        private void addModifier(String type, String target, JsonNode part) {
            if (!(type.equals("stat") ? STATS : ROLLS).contains(target))
                throw new IllegalArgumentException("Choose a valid modifier target.");
            int value = integer(part, "value", -100, 100);
            String dice = "roll".equals(type) ? dice(part) : "";
            if (value == 0 && dice.isEmpty())
                throw new IllegalArgumentException("A modifier needs a nonzero value or die.");
            String ruleId = "modifiers-" + modifierRules.size();
            if (type.equals("stat")) {
                ArrayNode steps = passive(modifierRules, ruleId);
                if (target.equals("hpSlots") || target.equals("stressSlots"))
                    steps.addObject().put("type", "grant").put("stat", target.equals("hpSlots") ? "hp" : "stress")
                            .put("amount", value).put("lifetime", "source");
                else steps.addObject().put("type", "modify").put("stat", target).put("value", value);
            } else {
                ObjectNode rule = modifierRules.addObject().put("id", ruleId);
                rule.putObject("trigger").put("type", "roll").put("phase", "before").put("on", rollTarget(target))
                        .put("activation", "automatic").put("scope", "any");
                rollModifier(rule.putArray("steps"), value, dice);
                if (DAMAGE_TAGS.contains(target)) {
                    String other = damageModifiers.putIfAbsent(value + "|" + dice, target);
                    if (other != null && !other.equals(target)) damageTagPair = true;
                }
            }
        }

        private void addOption(String target, JsonNode part, int index) {
            if (!ROLLS.contains(target)) throw new IllegalArgumentException("Choose a valid roll target.");
            int value = integer(part, "value", -100, 100);
            String dice = dice(part);
            String advantage = part.path("advantage").asText("");
            if (!Set.of("", "advantage", "disadvantage").contains(advantage))
                throw new IllegalArgumentException("Choose a valid advantage option.");
            int hopeDie = dieSize(part, "hopeDie", DUALITY_DICE, 12);
            int fearDie = dieSize(part, "fearDie", DUALITY_DICE, 12);
            int advantageDie = dieSize(part, "advantageDie", ADVANTAGE_DICE, 6);
            int disadvantageDie = dieSize(part, "disadvantageDie", ADVANTAGE_DICE, 6);
            boolean changesDice = hopeDie != 12 || fearDie != 12 || advantageDie != 6 || disadvantageDie != 6;
            if (changesDice && DAMAGE_TAGS.contains(target))
                throw new IllegalArgumentException("Hope, Fear and advantage dice only change action, attack, reaction, "
                        + "spellcast and trait rolls, not damage rolls.");
            if (value == 0 && dice.isEmpty() && advantage.isEmpty() && !changesDice)
                throw new IllegalArgumentException("A roll option needs a modifier, die, advantage or dice change.");
            int[] cost = cost(part);
            String optionId = "part-" + index;
            ObjectNode rule = optionRules.addObject().put("id", "option-" + optionId).put("label", name);
            // The roll dialog shows a rule's description under the option: the DM's description of the effect.
            if (described) rule.put("description", effect.path("text").asText());
            ObjectNode trigger = rule.putObject("trigger").put("type", "roll").put("phase", "before")
                    .put("on", rollTarget(target)).put("activation", "optional").put("audience", "self").put("scope", "any");
            if (part.path("defaultOn").asBoolean()) trigger.put("defaultOn", true);
            ArrayNode steps = rule.putArray("steps");
            if (perUse) requireUse(steps);
            rollModifier(steps, value, dice);
            if (!advantage.isEmpty()) steps.addObject().put("type", "dualityDice").put("operation", advantage);
            if (hopeDie != 12) steps.addObject().put("type", "dualityDice").put("operation", "replaceDie").put("die", "hope").put("size", hopeDie);
            if (fearDie != 12) steps.addObject().put("type", "dualityDice").put("operation", "replaceDie").put("die", "fear").put("size", fearDie);
            if (advantageDie != 6) steps.addObject().put("type", "dualityDice").put("operation", "advantageDie").put("size", advantageDie);
            if (disadvantageDie != 6)
                steps.addObject().put("type", "dualityDice").put("operation", "disadvantageDie").put("size", disadvantageDie);
            spend(steps, cost);
            if (perUse) spendUse(steps);
            ObjectNode presentation = rule.putObject("presentation").put("mergeRollModifier", true).put("optionId", optionId);
            if (limited) presentation.put("selectionGroup", "dm-effect:" + id);
        }

        private void addAction(String target, JsonNode part, int index) {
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

        private void addNarrative(JsonNode part) {
            String note = part.path("text").asText("").trim();
            if (note.isEmpty() || note.length() > 1000)
                throw new IllegalArgumentException("Enter a narrative effect description.");
            if (described) return;
            String current = effect.path("text").asText();
            effect.put("text", current.isEmpty() ? note : current + "\n" + note);
        }

        private void addMitigation(String target, JsonNode part, int index) {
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

    private static ArrayNode passive(ArrayNode rules, String id) {
        ObjectNode rule = rules.addObject().put("id", id);
        rule.putObject("trigger").put("type", "passive");
        return rule.putArray("steps");
    }

    /** Roll tags as v2 roll targets: a damage-type tag other than {@code damage} selects the roll by that exact tag. */
    private static String rollTarget(String target) {
        return DAMAGE_TAGS.contains(target) && !"damage".equals(target) ? "source:" + target : target;
    }

    private static String tagged(String tag) {
        return "contains(event.roll.tags, \"" + tag + "\")";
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
     * True for a v2 effect instance: it has a {@code key}, as every v2 instance, or v2 automation. The host refuses to roll an
     * option of a DM effect that is neither (a leftover version-1 instance).
     */
    public static boolean isV2(JsonNode effect) {
        return effect.path("key").isTextual() || SourceAutomation.of(effect.path("automation")).isV2();
    }

    /**
     * The remaining uses of a DM effect, or null when it declares no use limit: its saved {@value #USES_STATE} state (its
     * declared initial value until a use is spent).
     */
    public static Integer usesRemaining(JsonNode sheet, JsonNode effect) {
        SourceAutomation.Declaration declaration = declaredUses(effect);
        if (declaration == null) return null;
        JsonNode saved = sheet.path("automationState").path("sources").path("effect:" + effect.path("id").asText())
                .path("state").path(USES_STATE);
        return saved.isNumber() ? saved.asInt() : declaration.step().node().path("initial").asInt();
    }

    /** The total uses of a DM effect (its use state's maximum), or null when it declares no use limit. */
    public static Integer usesMax(JsonNode effect) {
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

    private static String dice(JsonNode part) {
        String dice = part.path("dice").asText("").trim();
        if (!dice.isEmpty() && !dice.matches("-?(?:[1-9]|[1-9][0-9])?d(?:4|6|8|10|12|20|100)"))
            throw new IllegalArgumentException("Enter dice such as 1d6, 2d8 or -1d6.");
        if (dice.startsWith("d")) return "1" + dice;
        if (dice.startsWith("-d")) return "-1" + dice.substring(1);
        return dice;
    }

    /** A die size field of an option preset ({@code fallback} when absent); a size outside {@code sizes} throws. */
    private static int dieSize(JsonNode part, String field, Set<Integer> sizes, int fallback) {
        if (!part.has(field)) return fallback;
        JsonNode value = part.path(field);
        if (!value.isInt() || !sizes.contains(value.asInt()))
            throw new IllegalArgumentException("Choose a valid die size.");
        return value.asInt();
    }

    private static int integer(JsonNode node, String field, int min, int max) {
        JsonNode value = node.path(field);
        if (!value.isInt() || value.asInt() < min || value.asInt() > max)
            throw new IllegalArgumentException("Enter a whole number between " + min + " and " + max + ".");
        return value.asInt();
    }
}
