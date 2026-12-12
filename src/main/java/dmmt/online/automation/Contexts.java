package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.StepTree.list;
import static dmmt.online.automation.StepTree.present;
import static dmmt.online.automation.StepTree.text;
import static dmmt.online.automation.StepTree.type;

/**
 * Where a step may stand: the placement rules of {@link #allowed}, their messages (identical in the browser), and the rule
 * classes they depend on. Mirrors web/src/automation/validate/contexts.ts and {@code Validator.allowed}.
 */
final class Contexts {
    private Contexts() { }

    static final List<String> DECLARATIONS = List.of("resource", "bindPool", "counter", "state");
    /** Host-read marker steps. */
    static final List<String> HOST_MARKERS = List.of("tokenLight", "tokenMovement", "tokenAppearance");
    static final Set<String> UNSPENDABLE_TRACKS = Set.of("scars", "permanentHp");
    /** Tracks that hold an amount rather than marks (Hope and gold): gained, cleared or set, never marked. */
    static final Set<String> CURRENT_TRACKS = Set.of("hope", "gold");
    static final Set<String> PASSIVE_ONLY = Set.of("resource", "bindPool", "counter", "state", "modify", "experienceRefund",
            "damageRules", "weaponProfile", "generatedWeapon", "weaponRestriction", "reloading", "attach", "restConfig", "deathMove", "tokenLight", "tokenMovement",
            "tokenAppearance", "counterMax", "entityPool", "form", "formWaiver", "companion", "companionTraining", "helpDie", "helpExperiences", "helpEvasion",
            "tagTeamBonus", "tagTeamWay", "unarmoredBase", "creation", "ignoreWeaponBurden");
    static final Set<String> PASSIVE_STEPS = union(PASSIVE_ONLY, Set.of("grant", "let", "branch", "forEach", "call"));
    /** Steps a claim rule may run: only the claimant's own tracks and effects change. */
    static final Set<String> CLAIM_STEPS = Set.of("spend", "change", "applyEffect", "removeEffect", "report", "roll", "let",
            "branch", "forEach", "call", "require", "requestAmount", "choose");
    /** The inviting character's tracks a claim rule may change. */
    static final Set<String> CLAIM_SOURCE_TRACKS = Set.of("hp", "stress", "armor", "hope");
    static final Set<String> BEFORE_ROLL_DICE = Set.of("advantage", "disadvantage", "ignoreDisadvantage",
            "advantageDie", "disadvantageDie", "replaceDie", "helperDie");
    static final Set<String> AFTER_ROLL_DICE = Set.of("bonus", "swap", "reroll", "repeat");
    static final Set<String> DAMAGE_AMOUNT = Set.of("reduce", "thresholds", "severity", "hp", "armorSlots",
            "armorSeverity", "saveArmor", "markedHp", "armorCost", "markStress");
    static final Set<String> CREATION_CATEGORIES = Set.of("classes", "ancestries", "communities", "transformations");
    static final List<String> REST_EVENTS = List.of("rest.started", "rest.move", "rest.completed", "rest.ended");

    /** A misplaced companion declaration. */
    static final String COMPANION_CONTEXT = "companion and companionTraining must be directly in an unconditional passive rule";
    /** The unarmored base the stat derivation reads from an active loadout card without running the rule. */
    static final String UNARMORED_CONTEXT = "unarmoredBase must be directly in an unconditional passive rule of a domain card, not of an effect";
    /** The creation wizard, the build and the hands check read these declarations from a source without running the rule. */
    static final String CREATION_CONTEXT = "creation and ignoreWeaponBurden must be directly in an unconditional passive rule of a class, subclass, ancestry, community or transformation, not of an effect";
    /** The damage resolution applies the damage.after rules of the character's active loadout cards. */
    static final String DAMAGE_AFTER_CONTEXT = "A damage.after rule runs only from a domain card, not from an effect";
    /** The Armor clears of the equipped armor's character run its armor.cleared rules (literal track changes only). */
    static final String ARMOR_CLEARED_CONTEXT = "An armor.cleared rule runs only from armor, not from an effect";
    static final String ARMOR_CLEARED_STEPS = "An armor.cleared rule makes only literal changes of the holder's HP, Stress or Hope (an Armor change would clear Armor again)";
    static final String HELP_MARKER_CONTEXT = "helpExperiences and helpEvasion must be directly in an unconditional passive rule";
    static final String TAG_TEAM_CONTEXT = "tagTeamBonus and tagTeamWay must be directly in an unconditional passive rule";
    static final String HELP_ALLY_CONTEXT = "helpAlly must be directly in an action rule, at most once";
    static final String FORM_CONTEXT = "form and formWaiver must be directly in an unconditional passive rule";
    static final String TRANSFORM_CONTEXT = "transform requires an action rule";
    static final String COUNTER_MAX_CONTEXT = "counterMax must be directly in an unconditional passive rule";
    /** A death-move declaration ({@code kind}), read by the code-owned death resolution, and a death-move action ({@code move}). */
    static final String DEATH_MOVE_CONTEXT = "A death-move declaration (kind) must be directly in an unconditional passive rule";
    static final String DEATH_MOVE_ACTION_CONTEXT = "A death-move action (move) must be directly in an action rule";
    static final String LIFE_WARD_CONTEXT = "A lifeWard death move is declared by an effect, every other death-move kind by a source";
    /** An itemHolder link names the item its effect follows, and only it does. */
    static final String LINKED_ITEM_CONTEXT = "A link to the item holder names its item (item), and only such a link does";
    static final String DEATH_MOVE_SHAPE = "deathMove needs a kind (a death-move declaration) or a move (a death-move action)";
    static final String DEATH_MOVE_FIELDS = "A death-move action (move) has no kind, moves, bonus, counter or texts";
    static final String ENTITY_POOL_CONTEXT = "entityPool must be directly in an unconditional passive rule";
    static final String SUMMON_CONTEXT = "summonEntities requires an action rule";
    static final String SUMMON_REQUESTED_ROLL = "summonEntities cannot run in a rule that requests a roll";
    static final String BORROW_CONTEXT = "borrowCard must be directly in an action rule";
    /** The core-owned ancestry replacement runs from an action rule (a sheet action or a downtime move). */
    static final String REPLACE_ANCESTRY_CONTEXT = "replaceAncestry requires an action rule";
    /** The host adds a gained item to the inventory from its catalog when an action rule's run commits. */
    static final String GAIN_ITEM_CONTEXT = "gainItem requires an action rule";
    /** A use refresh runs from an action rule or a rest choice (run by the rest dialog). */
    static final String REFRESH_USES_CONTEXT = "refreshUses requires an action rule or a rest choice";
    /** A use restore runs from an action rule or an after-roll rule. */
    static final String RESTORE_USE_CONTEXT = "restoreUse requires an action rule or an after-roll rule";
    /** A rest report reroll is offered on the report's dice and rerolls only there. */
    static final String REROLL_REST_DIE_CONTEXT = "rerollRestDie must be directly in a rest.reported rule";
    /** An effect.expired rule step the effect lifecycle cannot apply itself. */
    static final String EXPIRY_CONTEXT = "An effect.expired rule is an effect lifecycle consequence: only change steps with a literal amount on hp, "
            + "stress, hope, armor or a resource of the source, and report steps without values";
    /** A chat button style on a rule that is never offered as a chat card button. */
    static final String CHAT_BUTTON_CONTEXT = "chatButton only applies to rules offered as a chat card button: after-roll, action, claim "
            + "and rest.reported rules";
    /** A sheet button style or menu on a rule that is never offered as a sheet button. */
    static final String SHEET_BUTTON_CONTEXT = "sheetButton and menu only apply to sheet actions: action rules with action timing that are not chat-only";
    /** A sheet button style on a rule in a menu. */
    static final String MENU_BUTTON_CONTEXT = "A rule in a menu has no button of its own: the menu's style styles its button";
    /** A misplaced roll reward bonus. */
    static final String ROLL_REWARD_CONTEXT = "rollReward requires an automatic after-roll rule for the roller (audience self, "
            + "no claims or presentation) whose steps are all rollReward";
    /** A misplaced alternative roll reward. */
    static final String INSTEAD_REWARD_CONTEXT = "rollReward instead requires an optional after-roll rule for the roller (audience self, "
            + "not repeatable) with one top-level rollReward instead step without amounts and at least one other step";
    static final String REPLACE_EVERYWHERE_CONTEXT = "replaceSourceEverywhere stacking requires an applyEffect step of an action, roll or claim rule";
    /** A party grant's effect cannot grant another. */
    static final String PARTY_GRANT_NESTED = "A granted effect cannot grant another";
    static final String INLINE_CONTEXT = "Inline controls must precede other steps of a before-roll or damage.before rule";
    static final String REST_CONFIG_CONTEXT = "restConfig must be directly in a passive rule, a rest choice (an optional rule on a rest event) or a downtime action rule";
    static final String NESTED_OPTION_TABLE = "A roll option folds its steps before its first table step into the roll and rolls the table after the send, "
            + "so that table must be a top-level step of the rule, not nested in another step";

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> result = new HashSet<>(a);
        result.addAll(b);
        return Set.copyOf(result);
    }

    /** A step the effect lifecycle applies when an effect expires. */
    static boolean isExpiryConsequence(JsonNode step) {
        String type = step.path("type").asText("");
        if ("report".equals(type)) return !step.has("values");
        if (!"change".equals(type) || step.has("target") || step.has("as")) return false;
        JsonNode amount = step.get("amount");
        if (amount == null || !amount.isNumber() && !(amount.isTextual() && "all".equals(amount.textValue()))) return false;
        JsonNode ref = step.path("resource");
        if (ref.path("track").isTextual()) return List.of("hp", "stress", "hope", "armor").contains(ref.path("track").textValue());
        return ref.path("resource").isTextual();
    }

    /** A rest choice or a downtime action rule, the rules that may declare `restConfig` outside a passive rule. */
    static boolean restRule(JsonNode trigger) {
        if (trigger == null) return false;
        String triggerType = type(trigger);
        return "event".equals(triggerType) && REST_EVENTS.contains(text(trigger, "event"))
                || "action".equals(triggerType) && ("downtime".equals(text(trigger, "timing")) || "rest".equals(text(trigger, "timing")));
    }

    /**
     * Mirrors {@code chatButtonRule} in contexts.ts: a rule that may be offered as a chat card button, the rules that may declare
     * {@code presentation.chatButton}: an after-roll rule, an action rule, a claim rule and a {@code rest.reported} reroll rule.
     */
    static boolean chatButtonRule(JsonNode trigger) {
        if (trigger == null) return false;
        String triggerType = type(trigger);
        return "roll".equals(triggerType) && "after".equals(text(trigger, "phase"))
                || "action".equals(triggerType) || "claim".equals(triggerType)
                || "event".equals(triggerType) && "rest.reported".equals(text(trigger, "event"));
    }

    /**
     * Mirrors {@code sheetButtonRule} in contexts.ts: a rule offered as a sheet button, the rules that may declare
     * {@code presentation.sheetButton} and {@code presentation.menu}: an action rule with action timing that is not chat-only.
     */
    static boolean sheetButtonRule(JsonNode trigger) {
        return trigger != null && "action".equals(type(trigger)) && !"chat".equals(text(trigger, "visibility"))
                && (!trigger.has("timing") || "action".equals(text(trigger, "timing")));
    }

    static boolean userInvoked(JsonNode trigger) {
        String type = type(trigger);
        String activation = text(trigger, "activation");
        return "action".equals(type) || "claim".equals(type)
                || "roll".equals(type) && !"automatic".equals(activation)
                || "event".equals(type) && present(trigger, "activation") && !"automatic".equals(activation);
    }

    private static boolean claimSourceExpression(JsonNode target) {
        return target != null && target.isObject() && "event.claim.source".equals(target.path("expr").asText(null));
    }

    private static boolean claimSourceTarget(JsonNode step) {
        JsonNode resource = step.path("resource");
        String operation = step.path("operation").asText("");
        return claimSourceExpression(step.get("target")) && resource.has("track")
                && CLAIM_SOURCE_TRACKS.contains(resource.path("track").asText())
                && ("mark".equals(operation) || "gain".equals(operation));
    }

    private static boolean inlineControl(JsonNode step) {
        String type = type(step);
        return ("requestAmount".equals(type) || "choose".equals(type)) && Js.truthy(step.get("inline"));
    }

    /** Whether an inline control does not stand among the leading inline controls of a before-roll or damage.before rule. */
    static boolean inlineMisplaced(Scope.StepPlace place, JsonNode trigger) {
        // The incoming-damage dialog renders the inline controls of a damage.before rule.
        boolean rollBefore = "roll".equals(type(trigger)) && "before".equals(text(trigger, "phase"));
        boolean damageBefore = "event".equals(type(trigger)) && "damage.before".equals(text(trigger, "event"));
        if (!place.topLevel() || !(rollBefore || damageBefore)) return true;
        for (int j = 0; j < place.index(); j++) if (!inlineControl(place.siblings().get(j))) return true;
        return false;
    }

    /** The placement rules of a step by its rule's trigger, and of {@code consumeItem} by its source. */
    static void allowed(JsonNode step, JsonNode trigger, String path, Boolean inventory) {
        String type = type(step);
        if ("consumeItem".equals(type) && Boolean.FALSE.equals(inventory))
            throw reject(path, "context", "consumeItem requires an inventory or weapon source, not a feature or effect");
        if (trigger == null) return;
        String triggerType = type(trigger);
        String phase = text(trigger, "phase");
        if ("claim".equals(triggerType)) claimAllowed(step, type, path);
        boolean passive = "passive".equals(triggerType);
        // A rest choice and a downtime action declare how they change the rest with `restConfig` too.
        // A death-move action (`move`) is a step of an action rule.
        if (PASSIVE_ONLY.contains(type) && !passive && !("restConfig".equals(type) && restRule(trigger))
                && !("deathMove".equals(type) && present(step, "move")))
            throw reject(path, "context", type + " requires a passive rule");
        if ("grant".equals(type) && "source".equals(text(step, "lifetime")) != passive)
            throw reject(path + "/lifetime", "context", "Source-lifetime grants require a passive rule; permanent grants require an event or action");
        if (passive && !PASSIVE_STEPS.contains(type)) throw reject(path, "context", type + " cannot run in a passive rule");
        if ("rollModifier".equals(type) && !"roll".equals(triggerType))
            throw reject(path, "context", "rollModifier requires a roll trigger");
        if ("rollOutcome".equals(type) && (!"roll".equals(triggerType) || !"after".equals(phase)))
            throw reject(path, "context", "rollOutcome requires an after-roll trigger");
        if ("repostRoll".equals(type) && (!"roll".equals(triggerType) || !"after".equals(phase)))
            throw reject(path, "context", "repostRoll requires an after-roll trigger");
        if ("summonEntities".equals(type) && !"action".equals(triggerType)) throw reject(path, "context", SUMMON_CONTEXT);
        if ("borrowCard".equals(type) && !"action".equals(triggerType)) throw reject(path, "context", BORROW_CONTEXT);
        if ("replaceAncestry".equals(type) && !"action".equals(triggerType)) throw reject(path, "context", REPLACE_ANCESTRY_CONTEXT);
        if ("gainItem".equals(type) && !"action".equals(triggerType)) throw reject(path, "context", GAIN_ITEM_CONTEXT);
        if ("refreshUses".equals(type) && !"action".equals(triggerType) && !restRule(trigger)) throw reject(path, "context", REFRESH_USES_CONTEXT);
        if ("restoreUse".equals(type) && !"action".equals(triggerType) && !("roll".equals(triggerType) && "after".equals(phase)))
            throw reject(path, "context", RESTORE_USE_CONTEXT);
        if ("rerollRestDie".equals(type) && (!"event".equals(triggerType) || !"rest.reported".equals(text(trigger, "event"))))
            throw reject(path, "context", REROLL_REST_DIE_CONTEXT);
        if ("helpAlly".equals(type) && !"action".equals(triggerType)) throw reject(path, "context", HELP_ALLY_CONTEXT);
        if ("transform".equals(type) && !"action".equals(triggerType)) throw reject(path, "context", TRANSFORM_CONTEXT);
        if ("rollDifficulty".equals(type) && (!"roll".equals(triggerType) || !"before".equals(phase)))
            throw reject(path, "context", "rollDifficulty requires a before-roll trigger");
        if ("rollTrait".equals(type) && (!"roll".equals(triggerType) || !"before".equals(phase)))
            throw reject(path, "context", "rollTrait requires a before-roll trigger");
        if ("dualityDice".equals(type)) {
            String operation = text(step, "operation");
            if (!"roll".equals(triggerType)) throw reject(path, "context", "dualityDice requires a roll trigger");
            if (BEFORE_ROLL_DICE.contains(operation) && !"before".equals(phase))
                throw reject(path + "/operation", "context", operation + " requires a before-roll trigger");
            if (AFTER_ROLL_DICE.contains(operation) && !"after".equals(phase))
                throw reject(path + "/operation", "context", operation + " requires an after-roll trigger");
        }
        if (("adjustDamage".equals(type) || "damageGate".equals(type) || "damageDice".equals(type) || "companionIntercept".equals(type))
                && (!"event".equals(triggerType) || !"damage.before".equals(text(trigger, "event"))))
            throw reject(path, "context", type + " requires the damage.before event");
    }

    /** The claimant runs a claim rule, so it may change only the claimant's own tracks and effects. */
    private static void claimAllowed(JsonNode step, String type, String path) {
        if (!CLAIM_STEPS.contains(type)) throw reject(path, "context", type + " cannot run in a claim rule");
        if (("spend".equals(type) || "change".equals(type)) && !step.path("resource").has("track"))
            throw reject(path + "/resource", "context", "A claim rule changes only the claimant's core tracks");
        // A change of a core track may name the inviting character (event.claim.source) as its target.
        if ("change".equals(type) && present(step, "target") && !claimSourceTarget(step)) {
            if (!claimSourceExpression(step.get("target")))
                throw reject(path + "/target", "context", "A claim rule changes only the claimant or the inviting character");
            throw reject(path + "/resource", "context", "A claim rule marks hp, stress or armor and gains hope of the inviting character only");
        }
        if (("applyEffect".equals(type) || "removeEffect".equals(type)) && present(step, "target"))
            throw reject(path + "/target", "context", "A claim rule changes only the claimant");
    }

    /** In a before-roll rule, the first table step must be top level: no table may sit inside a step before it. */
    static void optionTableAtTopLevel(JsonNode rule, String path) {
        JsonNode trigger = rule.get("trigger");
        if (!"roll".equals(type(trigger)) || !"before".equals(text(trigger, "phase"))) return;
        List<JsonNode> steps = list(rule, "steps");
        for (int j = 0; j < steps.size() && !"table".equals(type(steps.get(j))); j++) {
            String nested = nestedTable(steps.get(j), path + "/steps/" + j);
            if (nested != null) throw reject(nested, "context", NESTED_OPTION_TABLE);
        }
    }

    /** Path of the first table step nested in `step` (its branches or loop body), or null. */
    private static String nestedTable(JsonNode step, String at) {
        List<String> fields = switch (String.valueOf(type(step))) {
            case "branch" -> List.of("then", "else");
            case "forEach" -> List.of("steps");
            default -> List.of();
        };
        for (String field : fields) {
            List<JsonNode> children = list(step, field);
            for (int k = 0; k < children.size(); k++) {
                String child = at + "/" + field + "/" + k;
                if ("table".equals(type(children.get(k)))) return child;
                String deeper = nestedTable(children.get(k), child);
                if (deeper != null) return deeper;
            }
        }
        return null;
    }

    /**
     * A summon commits as runs of several sources, which a requested roll's paid prefix cannot split: a rule with a
     * summonEntities step (nested ones too) requests no roll.
     */
    static void summonWithoutRequestedRoll(JsonNode rule, String path) {
        List<String> summons = new ArrayList<>();
        boolean[] requests = {false};
        summonPaths(list(rule, "steps"), path + "/steps", summons, requests);
        if (!summons.isEmpty() && requests[0]) throw reject(summons.getFirst(), "context", SUMMON_REQUESTED_ROLL);
    }

    /** The paths of the summonEntities steps of `steps` (nested ones too), and whether any step requests a roll. */
    private static void summonPaths(List<JsonNode> steps, String at, List<String> summons, boolean[] requests) {
        for (int j = 0; j < steps.size(); j++) {
            JsonNode step = steps.get(j);
            String type = String.valueOf(type(step));
            if ("summonEntities".equals(type)) summons.add(at + "/" + j);
            if ("requestRoll".equals(type)) requests[0] = true;
            switch (type) {
                case "branch" -> {
                    summonPaths(list(step, "then"), at + "/" + j + "/then", summons, requests);
                    summonPaths(list(step, "else"), at + "/" + j + "/else", summons, requests);
                }
                case "forEach" -> summonPaths(list(step, "steps"), at + "/" + j + "/steps", summons, requests);
                case "table" -> {
                    List<JsonNode> outcomes = list(step, "outcomes");
                    for (int k = 0; k < outcomes.size(); k++)
                        summonPaths(list(outcomes.get(k), "steps"), at + "/" + j + "/outcomes/" + k + "/steps", summons, requests);
                }
                default -> { }
            }
        }
    }
}
