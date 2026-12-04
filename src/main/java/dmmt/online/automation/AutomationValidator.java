package dmmt.online.automation;

import dmmt.service.JsonMappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.TextTemplates;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.ValueType.*;

/**
 * Semantic v2 validation after the structural schema check: declarations, scopes and named outputs, expression
 * typing, trigger/step context rules, template and handler signatures, template cycles and execution bounds.
 * A port of the {@code Validator} class in web/src/automation-v2/validate.ts; it stops at the first finding, with the
 * same JSON Pointer, code and message as TypeScript.
 */
final class AutomationValidator {
    static final int MAX_EXPANDED_STEPS = 10000;
    static final int MAX_WORKFLOW_DEPTH = 32;
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final List<String> DECLARATIONS = List.of("resource", "bindPool", "counter", "state");
    /** Host-read marker steps (task G3f). */
    private static final List<String> HOST_MARKERS = List.of("tokenLight", "tokenMovement");
    private static final Set<String> UNSPENDABLE_TRACKS = Set.of("scars", "permanentHp");
    /** Tracks that hold an amount rather than marks (Hope and gold): gained, cleared or set, never marked. */
    private static final Set<String> CURRENT_TRACKS = Set.of("hope", "gold");
    private static final Set<String> PASSIVE_ONLY = Set.of("resource", "bindPool", "counter", "state", "modify", "experienceRefund",
            "damageRules", "weaponProfile", "generatedWeapon", "weaponRestriction", "reloading", "attach", "restConfig", "deathMove", "tokenLight", "tokenMovement",
            "counterMax", "entityPool", "form", "formWaiver", "companion", "companionTraining", "helpDie", "helpExperiences", "helpEvasion",
            "unarmoredBase", "creation", "ignoreWeaponBurden");
    /** Task J2: the context message of a misplaced companion declaration. */
    static final String COMPANION_CONTEXT = "companion and companionTraining must be directly in an unconditional passive rule";
    /** Task L2c: the unarmored base the stat derivation reads from an active loadout card without running the rule. */
    static final String UNARMORED_CONTEXT = "unarmoredBase must be directly in an unconditional passive rule of a domain card, not of an effect";
    /** Task RD5: the creation wizard, the build and the hands check read these declarations from a source without running the rule. */
    static final String CREATION_CONTEXT = "creation and ignoreWeaponBurden must be directly in an unconditional passive rule of a class, subclass, ancestry, community or transformation, not of an effect";
    private static final Set<String> CREATION_CATEGORIES = Set.of("classes", "ancestries", "communities", "transformations");
    /** Task L2c: the damage resolution applies the damage.after rules of the character's active loadout cards. */
    static final String DAMAGE_AFTER_CONTEXT = "A damage.after rule runs only from a domain card, not from an effect";
    /** Task Z4: the Armor clears of the equipped armor's character run its armor.cleared rules (literal track changes only). */
    static final String ARMOR_CLEARED_CONTEXT = "An armor.cleared rule runs only from armor, not from an effect";
    static final String ARMOR_CLEARED_STEPS = "An armor.cleared rule makes only literal changes of the holder's HP, Stress or Hope (an Armor change would clear Armor again)";
    /** Task K1: the context messages of a misplaced Help an Ally marker and help step. */
    static final String HELP_MARKER_CONTEXT = "helpExperiences and helpEvasion must be directly in an unconditional passive rule";
    static final String HELP_ALLY_CONTEXT = "helpAlly must be directly in an action rule, at most once";
    /** Task K1: the advantage die sizes of a helper's die. */
    private static final Set<Integer> HELP_DICE = Set.of(4, 6, 8, 10, 12, 20, 100);
    /** Task J1: the context messages of a misplaced form declaration and transformation. */
    static final String FORM_CONTEXT = "form and formWaiver must be directly in an unconditional passive rule";
    static final String TRANSFORM_CONTEXT = "transform requires an action rule";
    /** The context message of a misplaced counter maximum (task G3h). */
    static final String COUNTER_MAX_CONTEXT = "counterMax must be directly in an unconditional passive rule";
    /** Task RD4: a death-move declaration ({@code kind}), read by the code-owned death resolution, and a death-move action ({@code move}). */
    static final String DEATH_MOVE_CONTEXT = "A death-move declaration (kind) must be directly in an unconditional passive rule";
    static final String DEATH_MOVE_ACTION_CONTEXT = "A death-move action (move) must be directly in an action rule";
    static final String LIFE_WARD_CONTEXT = "A lifeWard death move is declared by an effect, every other death-move kind by a source";
    /** Task Z1: an itemHolder link names the item its effect follows, and only it does. */
    static final String LINKED_ITEM_CONTEXT = "A link to the item holder names its item (item), and only such a link does";
    static final String DEATH_MOVE_SHAPE = "deathMove needs a kind (a death-move declaration) or a move (a death-move action)";
    static final String DEATH_MOVE_FIELDS = "A death-move action (move) has no kind, moves, bonus, counter or texts";
    /** Task J0: the context messages of a misplaced entity pool declaration and summon step. */
    static final String ENTITY_POOL_CONTEXT = "entityPool must be directly in an unconditional passive rule";
    static final String SUMMON_CONTEXT = "summonEntities requires an action rule";
    static final String SUMMON_REQUESTED_ROLL = "summonEntities cannot run in a rule that requests a roll";
    static final String BORROW_CONTEXT = "borrowCard must be directly in an action rule";
    /** Task I6: the core-owned ancestry replacement runs from an action rule (a sheet action or a downtime move). */
    static final String REPLACE_ANCESTRY_CONTEXT = "replaceAncestry requires an action rule";
    /** Task Z2: a use refresh (v1 {@code refreshUses}) runs from an action rule or a rest choice (run by the rest dialog). */
    static final String REFRESH_USES_CONTEXT = "refreshUses requires an action rule or a rest choice";
    /** Task Z5: a use restore (v1 Invigoration) runs from an action rule or an after-roll rule. */
    static final String RESTORE_USE_CONTEXT = "restoreUse requires an action rule or an after-roll rule";
    /** Task Z2: a rest report reroll is offered on the report's dice and rerolls only there. */
    static final String REROLL_REST_DIE_CONTEXT = "rerollRestDie must be directly in a rest.reported rule";
    /** The context message of an effect.expired rule step the effect lifecycle cannot apply itself (task G3h). */
    static final String EXPIRY_CONTEXT = "An effect.expired rule is an effect lifecycle consequence: only change steps with a literal amount on hp, "
            + "stress, hope, armor or a resource of the source, and report steps without values";

    /** Task G3h ({@code isExpiryConsequence} in validate.ts): a step the effect lifecycle applies when an effect expires. */
    public static boolean isExpiryConsequence(JsonNode step) {
        String type = step.path("type").asText("");
        if ("report".equals(type)) return !step.has("values");
        if (!"change".equals(type) || step.has("target") || step.has("as")) return false;
        JsonNode amount = step.get("amount");
        if (amount == null || !amount.isNumber() && !(amount.isTextual() && "all".equals(amount.textValue()))) return false;
        JsonNode ref = step.path("resource");
        if (ref.path("track").isTextual()) return List.of("hp", "stress", "hope", "armor").contains(ref.path("track").textValue());
        return ref.path("resource").isTextual();
    }

    /** The context message of a misplaced roll reward bonus (task F4). */
    private static final String ROLL_REWARD_CONTEXT = "rollReward requires an automatic after-roll rule for the roller (audience self, "
            + "no claims, section or presentation) whose steps are all rollReward";
    /** The context message of a misplaced alternative roll reward (task I8, {@code INSTEAD_REWARD_CONTEXT} in validate.ts). */
    private static final String INSTEAD_REWARD_CONTEXT = "rollReward instead requires an optional after-roll rule for the roller (audience self, "
            + "not repeatable) with one top-level rollReward instead step without amounts and at least one other step";
    /** Task K8 ({@code REPLACE_EVERYWHERE_CONTEXT} in validate.ts). */
    private static final String REPLACE_EVERYWHERE_CONTEXT = "replaceSourceEverywhere stacking requires an applyEffect step of an action, roll or claim rule";
    private static final Set<String> TRAITS = Set.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge");
    private static final Set<String> PASSIVE_STEPS = union(PASSIVE_ONLY, Set.of("grant", "let", "branch", "forEach", "call"));
    /** Steps a claim rule may run (task G3b2): only the claimant's own tracks and effects change. */
    public static final Set<String> CLAIM_STEPS = Set.of("spend", "change", "applyEffect", "removeEffect", "report", "roll", "let",
            "branch", "forEach", "call", "require", "requestAmount", "choose");
    /** The inviting character's tracks a claim rule may change (task G3c). */
    public static final Set<String> CLAIM_SOURCE_TRACKS = Set.of("hp", "stress", "armor", "hope");
    private static final Set<String> BEFORE_ROLL_DICE = Set.of("advantage", "disadvantage", "ignoreDisadvantage",
            "advantageDie", "disadvantageDie", "replaceDie", "helperDie");
    private static final Set<String> AFTER_ROLL_DICE = Set.of("bonus", "swap", "reroll", "repeat");
    private static final String INLINE_CONTEXT = "Inline controls must precede other steps of a before-roll or damage.before rule";
    private static final Set<String> DAMAGE_AMOUNT = Set.of("reduce", "thresholds", "severity", "hp", "armorSlots",
            "armorSeverity", "saveArmor", "markedHp", "armorCost", "markStress");
    private static final List<String> TEXT_FIELDS = TextTemplates.FIELDS;
    private static final List<String> TEXT_PLACEHOLDERS = TextTemplates.NAMES;
    private static final Pattern REFUND_DICE = Pattern.compile("^([0-9]*)[dD]([0-9]+)([+-][0-9]+)?$");

    private record Located(JsonNode value, String path) { }

    private record Size(long count, int depth) { }

    private record Binding(String pool, String access) { }

    private static final class Declarations {
        /** Local resource IDs: declared resources and pool bindings. */
        final Set<String> resources = new java.util.LinkedHashSet<>();
        /** Pool bindings by local ID. */
        final Map<String, Binding> bindings = new LinkedHashMap<>();
        /** Pools this source shares through its own resources. */
        final Set<String> pools = new java.util.LinkedHashSet<>();
        final Set<String> counters = new java.util.LinkedHashSet<>();
        final Map<String, ValueType> states = new LinkedHashMap<>();
        final Map<String, Set<String>> entities = new LinkedHashMap<>();
        final Set<String> modes = new java.util.LinkedHashSet<>();
    }

    /** {@code inventory} is null inside templates, where it is unknown. */
    /** {@code rules} are the source's rules, for references to another rule of the same source; null inside templates. */
    private record Context(Map<String, ValueType> scope, Declarations declared, JsonNode trigger, Boolean inventory, Set<String> stats,
                           List<JsonNode> rules) {
        Context withScope(Map<String, ValueType> scope) {
            return new Context(scope, declared, trigger, inventory, stats, rules);
        }

        Context with(String name, ValueType type) {
            Map<String, ValueType> next = new LinkedHashMap<>(scope);
            next.put(name, type);
            return withScope(next);
        }

        Context fork() {
            Map<String, ValueType> next = new LinkedHashMap<>();
            scope.forEach((key, value) -> next.put(key, ValueType.copy(value)));
            return withScope(next);
        }
    }

    private final String category;
    /** Task L2c: the depth of effect automation being validated (an effect's damage.after rules and unarmored base never run). */
    private int effectDepth;
    private final Map<String, Located> templates = new LinkedHashMap<>();
    private final List<String> own = new ArrayList<>();
    private final Map<String, Size> sizes = new HashMap<>();
    private final Set<String> templateContexts = new HashSet<>();
    private final JsonNode handlers;
    private final Map<String, List<String>> catalogs;
    /** Task L3: the typed saved bindings of the effect instance being validated ({@code Options.params}). */
    private final Map<String, ValueType> params = new LinkedHashMap<>();
    private final SchemaShape shapes = SchemaShape.shared();

    AutomationValidator(String category, JsonNode ownTemplates, CatalogSources.Options options) {
        this.category = category;
        this.handlers = options.handlers();
        this.catalogs = options.catalogs();
        options.params().forEach((name, type) -> params.put(name,
                "number".equals(type) ? NUMBER : "boolean".equals(type) ? BOOLEAN : STRING));
        int i = 0;
        for (JsonNode template : options.templates()) {
            String id = template.get("id").textValue();
            if (templates.containsKey(id)) throw reject("/options/templates/" + i + "/id", "duplicate", "Duplicate template \"" + id + "\"");
            templates.put(id, new Located(template, "/options/templates/" + i));
            i++;
        }
        i = 0;
        if (ownTemplates != null) for (JsonNode template : ownTemplates) {
            String path = "/templates/" + i++;
            String id = template.get("id").textValue();
            if (templates.containsKey(id)) throw reject(path + "/id", "duplicate", "Duplicate template \"" + id + "\"");
            templates.put(id, new Located(template, path));
            own.add(id);
        }
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> result = new HashSet<>(a);
        result.addAll(b);
        return Set.copyOf(result);
    }

    // ---- scopes ----

    /** Task RD1: the marked HP, Stress and Armor Slots and the Hope as the rest started. */
    private static ObjectType restStart() {
        return object("hp", NUMBER, "stress", NUMBER, "armor", NUMBER, "hope", NUMBER);
    }

    static final List<String> REST_EVENTS = List.of("rest.started", "rest.move", "rest.completed", "rest.ended");
    static final String REST_CONFIG_CONTEXT = "restConfig must be directly in a passive rule, a rest choice (an optional rule on a rest event) or a downtime action rule";

    /** Task RD1: a rest choice or a downtime action rule, the rules that may declare `restConfig` outside a passive rule. */
    static boolean restRule(JsonNode trigger) {
        if (trigger == null) return false;
        String triggerType = type(trigger);
        return "event".equals(triggerType) && REST_EVENTS.contains(text(trigger, "event"))
                || "action".equals(triggerType) && ("downtime".equals(text(trigger, "timing")) || "rest".equals(text(trigger, "timing")));
    }

    /** Task RD1: the restConfig fields each rule kind may declare (see validate.ts `restConfig`). */
    private void restConfig(JsonNode step, String path, Context context, boolean topLevel) {
        JsonNode trigger = context.trigger();
        String triggerType = trigger == null ? null : type(trigger);
        if (!topLevel || trigger == null || !"passive".equals(triggerType) && !restRule(trigger)) throw reject(path, "context", REST_CONFIG_CONTEXT);
        List<String> allowed = "passive".equals(triggerType) ? List.of("extraMoves", "longMovesInShort")
                : "event".equals(triggerType) ? ("rest.started".equals(text(trigger, "event")) ? List.of("rest", "extraMoves", "reroll", "cast")
                        : "rest.move".equals(text(trigger, "event")) ? List.of("rest", "move", "bonus") : List.of("rest"))
                : List.of("rest", "additional", "afterRefresh", "table", "craft", "forage");
        java.util.Iterator<String> fields = step.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!"type".equals(field) && !allowed.contains(field))
                throw reject(path + "/" + field, "context", "A " + ("passive".equals(triggerType) ? "passive rule"
                        : "event".equals(triggerType) ? text(trigger, "event") + " rule" : "downtime action") + " cannot declare restConfig " + field);
        }
        if (present(step, "bonus") && !present(step, "move")) throw reject(path + "/bonus", "value", "A rest move bonus requires the move it applies to");
        int kinds = (present(step, "table") ? 1 : 0) + (present(step, "craft") ? 1 : 0) + (present(step, "forage") ? 1 : 0);
        if (kinds > 1) throw reject(path, "value", "A downtime move has at most one of table, craft and forage");
        // Task Z2: the action rule of the same source the rest dialog runs (and commits) before the rest, while the choice is on.
        if (present(step, "cast") && context.rules() != null) {
            String id = text(step, "cast");
            JsonNode target = context.rules().stream().filter(candidate -> id.equals(text(candidate, "id"))).findFirst().orElse(null);
            if (target == null) throw reject(path + "/cast", "reference", "Unknown rule \"" + id + "\"");
            JsonNode targetTrigger = target.path("trigger");
            if (!"action".equals(type(targetTrigger)) || targetTrigger.has("timing") && !"action".equals(text(targetTrigger, "timing")))
                throw reject(path + "/cast", "reference", "Rule \"" + id + "\" must be an action rule with action timing");
        }
        if (present(step, "table")) {
            dice(step.path("table").get("dice"), path + "/table/dice", context);
            if (present(step.path("table"), "repeat")) dice(step.path("table").get("repeat"), path + "/table/repeat", context);
        }
    }

    private static ObjectType damageScope() {
        return object("amount", NUMBER, "severity", NUMBER, "markedHp", NUMBER, "type", STRING);
    }

    static ValueType eventScope(String event) {
        return switch (event) {
            // Task RD1: every rest event also reads the character as the rest started (`event.rest.start`).
            case "rest.started", "rest.completed", "rest.ended" -> object("rest", object("kind", STRING, "start", restStart()));
            case "rest.move" -> object("rest", object("kind", STRING, "move", STRING, "ally", BOOLEAN, "start", restStart()));
            // Task Z2: a die of a posted rest report (its position on the report, dice text and value).
            case "rest.reported" -> object("rest", object("kind", STRING, "die", object("index", NUMBER, "expression", STRING, "value", NUMBER)));
            // Task L3: a mitigation's consequences also read the HP the damage would have marked without the option.
            case "damage.before" -> object("damage", object("amount", NUMBER, "severity", NUMBER, "markedHp", NUMBER, "type", STRING,
                    "markedHpWithout", NUMBER));
            // Task L2c: after the damage, also the Armor Slots the damage and its costs marked (v1 noArmorMarked).
            case "damage.after" -> object("damage", object("amount", NUMBER, "severity", NUMBER, "markedHp", NUMBER, "type", STRING,
                    "armorMarked", NUMBER));
            case "damage.dealt" -> object("damage", object("amount", NUMBER, "type", STRING));
            // Task G3a: damage application versus any other saved sheet change, with the Stress that change marked.
            case "hp.marked" -> object("marked", object("count", NUMBER, "damage", BOOLEAN, "stress", NUMBER));
            case "action.used" -> object("action", object("source", STRING));
            case "attack.made" -> object("roll", ROLL);
            case "effect.applied", "effect.removed" -> object("effect", object("key", STRING, "kind", STRING));
            // Task G3h: why the effect expired: "duration" (a rest, scene or session ended it) or "lifecycle" (an end or while).
            case "effect.expired" -> object("effect", object("key", STRING, "kind", STRING, "cause", STRING));
            // Task J0: entities a summonEntities step added to one of the source's entity pools.
            case "entities.summoned" -> object("entities", object("resource", STRING, "count", NUMBER));
            // Task Z4: the Armor Slots an Armor clear asked for and the ones it cleared.
            case "armor.cleared" -> object("armor", object("requested", NUMBER, "cleared", NUMBER));
            default -> null;
        };
    }

    private static Map<String, ValueType> scopeFor(Declarations declared, Map<String, ValueType> parameters, JsonNode trigger) {
        Map<String, ValueType> scope = new LinkedHashMap<>();
        scope.put("actor", ACTOR);
        scope.put("source", object("id", STRING, "name", STRING, "category", STRING));
        scope.put("gm", object("fear", NUMBER));
        ObjectType resources = new ObjectType();
        declared.resources.forEach(id -> resources.fields().put(id, NUMBER));
        scope.put("resources", resources);
        ObjectType state = new ObjectType();
        state.fields().putAll(declared.states);
        scope.put("state", state);
        ObjectType entities = new ObjectType();
        declared.entities.keySet().forEach(kind -> entities.fields().put(kind, new ArrayType(ENTITY, 1000)));
        scope.put("entities", entities);
        ObjectType modes = new ObjectType();
        declared.modes.forEach(group -> modes.fields().put(group, STRING));
        scope.put("modes", modes);
        scope.put("character", object("class", STRING, "subclass", STRING, "ancestries", new ArrayType(STRING, 2), "community", STRING,
                "ancestry", STRING, "ancestryFeature", new OptionalType(STRING)));
        ObjectType params = new ObjectType();
        parameters.forEach((key, value) -> params.fields().put(key, ValueType.copy(value)));
        scope.put("params", params);
        scope.put("results", new ObjectType());
        scope.put("locals", new ObjectType());
        if (trigger != null && "roll".equals(type(trigger)))
            scope.put("event", object("roll", "before".equals(text(trigger, "phase")) ? Expressions.rollContext() : ROLL));
        // Task G3c: a claim rule reads the inviting character as event.claim.source.
        if (trigger != null && "claim".equals(type(trigger))) scope.put("event", object("claim", object("source", ACTOR)));
        if (trigger != null && "event".equals(type(trigger))) {
            ValueType event = eventScope(text(trigger, "event"));
            if (event != null) scope.put("event", event);
        }
        return scope;
    }

    // ---- JSON access ----

    private static String type(JsonNode node) {
        return text(node, "type");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    private static boolean present(JsonNode node, String field) {
        return Js.has(node, field);
    }

    private static List<JsonNode> list(JsonNode node, String field) {
        List<JsonNode> items = new ArrayList<>();
        JsonNode value = node == null ? null : node.get(field);
        if (value != null && value.isArray()) value.forEach(items::add);
        return items;
    }

    private static List<List<JsonNode>> nested(JsonNode step) {
        return switch (String.valueOf(type(step))) {
            case "branch" -> List.of(list(step, "then"), list(step, "else"));
            case "forEach" -> List.of(list(step, "steps"));
            case "table" -> list(step, "outcomes").stream().map(outcome -> list(outcome, "steps")).toList();
            default -> List.of();
        };
    }

    private static void walk(List<JsonNode> steps, java.util.function.Consumer<JsonNode> visit) {
        for (JsonNode step : steps) {
            visit.accept(step);
            nested(step).forEach(children -> walk(children, visit));
        }
    }

    private static void checkType(ValueType type, String path, boolean definitions, boolean inOptional) {
        switch (type) {
            case DefinitionType ignored -> {
                if (!definitions) throw reject(path, "type", "Effect and rule definitions are only available to registered handlers");
            }
            case OptionalType optional -> {
                if (inOptional) throw reject(path, "type", "Optional types cannot be nested");
                checkType(optional.inner(), path + "/optional", definitions, true);
            }
            case ArrayType array -> checkType(array.element(), path + "/array", definitions, false);
            case ObjectType object -> object.fields().forEach((key, child) ->
                    checkType(child, Js.pointer(path + "/object", key), definitions, false));
            default -> { }
        }
    }

    static void checkType(ValueType type, String path, boolean definitions) {
        checkType(type, path, definitions, false);
    }

    private static String definitionKind(ValueType type) {
        ValueType inner = type instanceof OptionalType optional ? optional.inner() : type;
        return inner instanceof DefinitionType definition ? definition.kind() : null;
    }

    private static boolean userInvoked(JsonNode trigger) {
        String type = type(trigger);
        String activation = text(trigger, "activation");
        return "action".equals(type) || "claim".equals(type)
                || "roll".equals(type) && !"automatic".equals(activation)
                || "event".equals(type) && present(trigger, "activation") && !"automatic".equals(activation);
    }

    // ---- entry points ----

    void validateTemplates() {
        for (String id : own) templateSize(id, templates.get(id).path() + "/id", List.of());
        for (String id : own) {
            Located template = templates.get(id);
            String path = template.path();
            JsonNode value = template.value();
            Map<String, ValueType> parameters = ValueType.parameters(value.get("parameters"));
            parameters.forEach((name, type) -> checkType(type, Js.pointer(path + "/parameters", name), false));
            JsonNode returns = value.get("returns");
            if (returns != null) checkType(ValueType.parse(returns.get("type")), path + "/returns/type", false);
            Declarations declared = new Declarations();
            Context context = new Context(scopeFor(new Declarations(), parameters, null), declared, null, null, null, null);
            steps(list(value, "steps"), path + "/steps", context, false);
            if (returns != null) value(returns.get("value"), path + "/returns/value", context, ValueType.parse(returns.get("type")));
        }
    }

    void validateEntries(JsonNode entries) {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            JsonNode entry = entries.get(i);
            String id = entry.get("id").textValue();
            if (ids.contains(id)) throw reject("/entries/" + i + "/id", "duplicate", "Duplicate entry ID \"" + id + "\"");
            ids.add(id);
            source(entry, "/entries/" + i);
        }
    }

    /** Validates one explicit v2 automation source at {@code path}, as {@code source()} does inside a catalog. */
    void validateSource(JsonNode automation, String path) {
        automation(automation, path, "items".equals(category) || "consumables".equals(category), Map.of(), null);
    }

    private void source(JsonNode source, String path) {
        if (Js.truthy(source.get("automation"))) automation(source.get("automation"), path + "/automation",
                "items".equals(category) || "consumables".equals(category), params, null);
        for (String key : List.of("features", "spells")) {
            List<JsonNode> children = list(source, key);
            for (int i = 0; i < children.size(); i++) source(children.get(i), path + "/" + key + "/" + i);
        }
    }

    private Declarations automation(JsonNode automation, String path, boolean inventory, Map<String, ValueType> parameters, String singleRulePath) {
        Declarations declared = new Declarations();
        Set<String> ids = new HashSet<>();
        List<JsonNode> rules = list(automation, "rules");
        boolean generatedWeapon = false;
        // Task J2: at most one companion and one companionTraining declaration per source.
        Set<String> companionSteps = new HashSet<>();
        // Task J0: entity pools by resource (resource, path), checked against the declarations once every rule was read.
        List<String[]> entityPools = new ArrayList<>();
        // Task J1: the forms this source declares, as "<group>/<name>".
        Set<String> forms = new HashSet<>();
        // Task RD4: a source declares at most one death move.
        boolean deathMoveDeclared = false;
        for (int i = 0; i < rules.size(); i++) {
            JsonNode rule = rules.get(i);
            // Task F4: a generated weapon is source configuration the sheet reads without running the rule.
            List<JsonNode> ruleSteps = list(rule, "steps");
            for (int j = 0; j < ruleSteps.size(); j++) {
                if (!"generatedWeapon".equals(type(ruleSteps.get(j)))) continue;
                String at = (singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j;
                if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                    throw reject(at, "context", "A generated weapon requires an unconditional passive rule");
                if (generatedWeapon) throw reject(at, "duplicate", "A source grants at most one generated weapon");
                generatedWeapon = true;
            }
            String id = text(rule, "id");
            if (ids.contains(id)) throw reject(path + "/rules/" + i + "/id", "duplicate", "Duplicate rule \"" + id + "\"");
            // Task N2: state field edits run as a one-step rule with this ID (surfaces.ts stateFieldEdit).
            if (id.equals("state-field"))
                throw reject(path + "/rules/" + i + "/id", "reserved", "The rule ID \"state-field\" is reserved for state field edits");
            ids.add(id);
            List<JsonNode> steps = list(rule, "steps");
            for (int j = 0; j < steps.size(); j++) {
                JsonNode step = steps.get(j);
                String kind = type(step);
                if (HOST_MARKERS.contains(kind) && present(rule, "condition"))
                    throw reject((singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j, "context",
                            "Token light and movement markers require an unconditional passive rule");
                if ("counterMax".equals(kind) && present(rule, "condition"))
                    throw reject((singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j, "context", COUNTER_MAX_CONTEXT);
                if ("companion".equals(kind) || "companionTraining".equals(kind) || "unarmoredBase".equals(kind)
                        || "creation".equals(kind) || "ignoreWeaponBurden".equals(kind)) {
                    String at = (singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j;
                    if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                        throw reject(at, "context", "unarmoredBase".equals(kind) ? UNARMORED_CONTEXT
                                : "creation".equals(kind) || "ignoreWeaponBurden".equals(kind) ? CREATION_CONTEXT : COMPANION_CONTEXT);
                    if (!companionSteps.add(kind)) throw reject(at, "duplicate", "A source declares at most one " + kind + " step");
                }
                if (("helpExperiences".equals(kind) || "helpEvasion".equals(kind)) && present(rule, "condition"))
                    throw reject((singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j, "context", HELP_MARKER_CONTEXT);
                if ("helpAlly".equals(kind) && (!"action".equals(type(rule.get("trigger")))
                        || steps.stream().filter(item -> "helpAlly".equals(type(item))).count() > 1))
                    throw reject((singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j, "context", HELP_ALLY_CONTEXT);
                if ("helpEvasion".equals(kind)) {
                    // The host spends a use of this counter when it gives the Evasion, so its maximum must be a number it can read.
                    String at = (singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j + "/counter";
                    String counterId = text(step, "counter");
                    JsonNode counter = null;
                    for (JsonNode other : rules) for (JsonNode candidate : list(other, "steps"))
                        if (counter == null && "counter".equals(type(candidate)) && counterId.equals(text(candidate, "id"))) counter = candidate;
                    if (counter == null) throw reject(at, "reference", "Undeclared counter \"" + counterId + "\"");
                    if (!counter.path("max").isNumber()) throw reject(at, "value", "The counter of helpEvasion needs a literal maximum");
                }
                if ("deathMove".equals(kind)) {
                    // Task RD4: a death-move action opens the core dialog; a declaration is read by the code-owned death resolution.
                    String at = (singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j;
                    JsonNode trigger = rule.get("trigger");
                    if (present(step, "move")) {
                        if (present(step, "kind") || present(step, "moves") || present(step, "bonus") || present(step, "counter")
                                || present(step, "texts"))
                            throw reject(at, "value", DEATH_MOVE_FIELDS);
                        if (!"action".equals(type(trigger)) || !"action".equals(trigger.path("timing").asText("action")))
                            throw reject(at, "context", DEATH_MOVE_ACTION_CONTEXT);
                    } else {
                        if (!present(step, "kind")) throw reject(at, "value", DEATH_MOVE_SHAPE);
                        if (!"passive".equals(type(trigger)) || present(rule, "condition")) throw reject(at, "context", DEATH_MOVE_CONTEXT);
                        String deathKind = text(step, "kind");
                        if ("lifeWard".equals(deathKind) != (effectDepth > 0)) throw reject(at, "context", LIFE_WARD_CONTEXT);
                        if (deathMoveDeclared) throw reject(at, "duplicate", "A source declares at most one death move");
                        deathMoveDeclared = true;
                        if (present(step, "counter")) {
                            if (List.of("hopeBonus", "undying", "lifeWard").contains(deathKind))
                                throw reject(at + "/counter", "value", "A " + deathKind + " death move spends no use; remove counter");
                            String counterId = text(step, "counter");
                            JsonNode counter = null;
                            for (JsonNode other : rules) for (JsonNode candidate : list(other, "steps"))
                                if (counter == null && "counter".equals(type(candidate)) && counterId.equals(text(candidate, "id"))) counter = candidate;
                            if (counter == null) throw reject(at + "/counter", "reference", "Undeclared counter \"" + counterId + "\"");
                            if (!counter.path("max").isNumber()) throw reject(at + "/counter", "value", "The counter of a death move needs a literal maximum");
                        }
                    }
                }
                if ("entityPool".equals(kind)) {
                    String at = (singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j;
                    if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                        throw reject(at, "context", ENTITY_POOL_CONTEXT);
                    String resource = text(step, "resource");
                    if (entityPools.stream().anyMatch(pool -> pool[0].equals(resource)))
                        throw reject(at + "/resource", "duplicate", "Resource \"" + resource + "\" already counts entities of this source");
                    entityPools.add(new String[]{resource, at + "/resource"});
                }
                if ("form".equals(kind) || "formWaiver".equals(kind)) {
                    String at = (singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j;
                    if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                        throw reject(at, "context", FORM_CONTEXT);
                    // Task J1: a form is found by its name within its family, so a source declares each name once.
                    if ("form".equals(kind) && !forms.add(text(step, "group") + "/" + text(step, "name")))
                        throw reject(at + "/name", "duplicate", "Form \"" + text(step, "name") + "\" of \"" + text(step, "group")
                                + "\" is already declared by this source");
                }
                if (!DECLARATIONS.contains(kind)) continue;
                String declarationPath = (singleRulePath != null ? singleRulePath : path + "/rules/" + i) + "/steps/" + j;
                if (!"passive".equals(type(rule.get("trigger"))) || present(rule, "condition"))
                    throw reject(declarationPath, "declaration", "Resources, counters and state require an unconditional passive rule");
                String declarationId = text(step, "id");
                boolean local = kind.equals("resource") || kind.equals("bindPool");
                boolean duplicate = switch (kind) {
                    case "resource", "bindPool" -> declared.resources.contains(declarationId);
                    case "counter" -> declared.counters.contains(declarationId);
                    default -> declared.states.containsKey(declarationId);
                };
                if (duplicate) throw reject(declarationPath + "/id", "duplicate", "Duplicate " + (local ? "resource" : kind) + " \"" + declarationId + "\"");
                String pool = text(step, "pool");
                boolean bound = pool != null && declared.bindings.values().stream().anyMatch(binding -> binding.pool().equals(pool));
                if (kind.equals("resource") && pool != null) {
                    if (declared.pools.contains(pool)) throw reject(declarationPath + "/pool", "duplicate", "Duplicate pool \"" + pool + "\"");
                    if (bound) throw reject(declarationPath + "/pool", "reference", "This source shares pool \"" + pool + "\"; it cannot also bind it");
                    declared.pools.add(pool);
                }
                if (kind.equals("bindPool")) {
                    if (declared.pools.contains(pool))
                        throw reject(declarationPath + "/pool", "reference", "This source shares pool \"" + pool + "\"; it cannot also bind it");
                    if (bound) throw reject(declarationPath + "/pool", "duplicate", "Pool \"" + pool + "\" is already bound");
                    declared.bindings.put(declarationId, new Binding(pool, text(step, "access")));
                }
                switch (kind) {
                    case "resource", "bindPool" -> declared.resources.add(declarationId);
                    case "counter" -> declared.counters.add(declarationId);
                    // An optional state (task N2) reads as an optional value.
                    default -> declared.states.put(declarationId, Js.truthy(step.get("optional"))
                            ? new ValueType.OptionalType(ValueType.parse(step.get("valueType"))) : ValueType.parse(step.get("valueType")));
                }
            }
            walk(steps, step -> {
                if ("createEntity".equals(type(step))) {
                    Set<String> stats = declared.entities.computeIfAbsent(text(step, "kind"), k -> new java.util.LinkedHashSet<>());
                    step.get("stats").fieldNames().forEachRemaining(stats::add);
                } else if ("setMode".equals(type(step))) {
                    declared.modes.add(text(step, "group"));
                }
            });
        }
        // Task J0: an entity pool counts entities in a resource the source can change (its own, or a write binding).
        for (String[] pool : entityPools) {
            if (!declared.resources.contains(pool[0])) throw reject(pool[1], "reference", "Undeclared resource \"" + pool[0] + "\"");
            Binding binding = declared.bindings.get(pool[0]);
            if (binding != null && "read".equals(binding.access()))
                throw reject(pool[1], "reference", "The pool binding \"" + pool[0] + "\" is read-only; entities need a resource the source can change");
        }
        texts(automation.get("texts"), path + "/texts");
        // Task N2: an editable state field names a declared number state (optional or not), once.
        Set<String> fields = new HashSet<>();
        // Task RD3: the counter the card's Spellcast roll spends is declared by the source.
        JsonNode spellcastCounter = automation.path("presentation").get("spellcastCounter");
        if (spellcastCounter != null && spellcastCounter.isTextual() && !declared.counters.contains(spellcastCounter.textValue()))
            throw reject(path + "/presentation/spellcastCounter", "reference", "Undeclared counter \"" + spellcastCounter.textValue() + "\"");
        JsonNode stateFields = automation.path("presentation").path("stateFields");
        for (int i = 0; i < stateFields.size(); i++) {
            String at = path + "/presentation/stateFields/" + i + "/state";
            String state = text(stateFields.get(i), "state");
            ValueType type = declared.states.get(state);
            if (type == null) throw reject(at, "reference", "Undeclared state \"" + state + "\"");
            boolean optional = type instanceof ValueType.OptionalType;
            ValueType inner = type instanceof ValueType.OptionalType o ? o.inner() : type;
            // Task I3: an enum state is a choice field; `once` needs an optional state.
            if (!NUMBER.equals(inner) && !(inner instanceof ValueType.EnumType))
                throw reject(at, "state", "State field \"" + state + "\" must be a number or enum state");
            if (stateFields.get(i).has("once") && !optional)
                throw reject(path + "/presentation/stateFields/" + i + "/once", "state",
                        "State field \"" + state + "\" can only be set once when its state is optional");
            if (!fields.add(state)) throw reject(at, "duplicate", "Duplicate state field \"" + state + "\"");
        }
        Set<String> stats = new HashSet<>();
        declared.entities.values().forEach(stats::addAll);
        for (int i = 0; i < rules.size(); i++) {
            JsonNode rule = rules.get(i);
            String rulePath = singleRulePath != null ? singleRulePath : path + "/rules/" + i;
            measure(list(rule, "steps"), rulePath + "/steps", List.of());
            Context context = new Context(scopeFor(declared, parameters, rule.get("trigger")), declared, rule.get("trigger"), inventory, stats, rules);
            rule(rule, rulePath, context);
        }
        return declared;
    }

    static final String NESTED_OPTION_TABLE = "A roll option folds its steps before its first table step into the roll and rolls the table after the send, "
            + "so that table must be a top-level step of the rule, not nested in another step";

    /** Task J0: the paths of the summonEntities steps of `steps` (nested ones too), and whether any step requests a roll. */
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

    /** In a before-roll rule, the first table step must be top level: no table may sit inside a step before it. */
    private static void optionTableAtTopLevel(JsonNode rule, String path) {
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
        List<String[]> fields = switch (String.valueOf(type(step))) {
            case "branch" -> List.of(new String[]{"then"}, new String[]{"else"});
            case "forEach" -> List.<String[]>of(new String[]{"steps"});
            default -> List.of();
        };
        for (String[] field : fields) {
            List<JsonNode> children = list(step, field[0]);
            for (int k = 0; k < children.size(); k++) {
                String child = at + "/" + field[0] + "/" + k;
                if ("table".equals(type(children.get(k)))) return child;
                String deeper = nestedTable(children.get(k), child);
                if (deeper != null) return deeper;
            }
        }
        return null;
    }

    private void rule(JsonNode rule, String path, Context context) {
        JsonNode trigger = rule.get("trigger");
        String triggerType = type(trigger);
        JsonNode presentation = rule.get("presentation");
        if (userInvoked(trigger) && !Js.truthy(rule.get("label")))
            throw reject(path + "/label", "label", "User-invoked rules require a label");
        if ("roll".equals(triggerType)) {
            String phase = text(trigger, "phase");
            String activation = text(trigger, "activation");
            if (present(trigger, "defaultOn") && (!"before".equals(phase) || !"optional".equals(activation)))
                throw reject(path + "/trigger/defaultOn", "trigger", "defaultOn is only valid for optional before-roll choices");
            if ("required".equals(activation) && !"before".equals(phase))
                throw reject(path + "/trigger/activation", "trigger", "Required selection only applies before a roll");
            if (present(trigger, "section") && !"after".equals(phase))
                throw reject(path + "/trigger/section", "trigger", "Chat sections only apply after a roll");
            for (String field : List.of("repeatable", "group"))
                if (present(trigger, field) && !"after".equals(phase))
                    throw reject(path + "/trigger/" + field, "trigger", "Roll claims only apply after a roll");
            if (present(trigger, "groupScope") && !present(trigger, "group"))
                throw reject(path + "/trigger/groupScope", "trigger", "groupScope requires a claim group");
        }
        if ("event".equals(triggerType)) {
            String event = text(trigger, "event");
            boolean activation = present(trigger, "activation");
            boolean defaultOn = present(trigger, "defaultOn");
            if ((activation || defaultOn) && !"damage.before".equals(event) && !"rest.reported".equals(event) && !REST_EVENTS.contains(event))
                throw reject(path + "/trigger/" + (activation ? "activation" : "defaultOn"), "trigger",
                        "Activation only applies to damage.before and rest choices");
            // Task Z2: a rest report's die is rerolled by a button of the report.
            if ("rest.reported".equals(event) && (!"optional".equals(text(trigger, "activation")) || defaultOn))
                throw reject(path + "/trigger/activation", "trigger", "A rest.reported rule is optional, without defaultOn");
            if ("damage.after".equals(event) && (!"domain-cards".equals(category) || effectDepth > 0))
                throw reject(path + "/trigger/event", "context", DAMAGE_AFTER_CONTEXT);
            // Task RD1: the rest dialog offers a rest choice as a switch, so it is optional (or automatic: always on).
            if (REST_EVENTS.contains(event) && "required".equals(text(trigger, "activation")))
                throw reject(path + "/trigger/activation", "trigger", "A rest choice is optional or automatic");
            if (defaultOn && !"optional".equals(text(trigger, "activation")))
                throw reject(path + "/trigger/defaultOn", "trigger", "defaultOn is only valid for optional choices");
        }
        // Task RD1: the rest reads one restConfig of a rest choice or downtime action rule.
        if (restRule(trigger)) {
            List<JsonNode> steps = list(rule, "steps");
            boolean seen = false;
            for (int j = 0; j < steps.size(); j++) {
                if (!"restConfig".equals(type(steps.get(j)))) continue;
                if (seen) throw reject(path + "/steps/" + j, "duplicate", "A rest choice or downtime action declares one restConfig");
                seen = true;
            }
        }
        if ("watch".equals(triggerType)) {
            value(trigger.get("condition"), path + "/trigger/condition", context, BOOLEAN);
            // Task K9: the condition both sheet states must meet for the edge to count.
            if (trigger.has("given")) value(trigger.get("given"), path + "/trigger/given", context, BOOLEAN);
        }
        // Task G3h: the effect lifecycle applies an effect.expired rule's steps itself, browser and host alike.
        if ("event".equals(triggerType) && "effect.expired".equals(text(trigger, "event"))) {
            List<JsonNode> steps = list(rule, "steps");
            for (int j = 0; j < steps.size(); j++)
                if (!isExpiryConsequence(steps.get(j))) throw reject(path + "/steps/" + j, "context", EXPIRY_CONTEXT);
        }
        // Task Z4: every Armor clear applies the equipped armor's armor.cleared rules itself (browser, runtime and host alike).
        if ("event".equals(triggerType) && "armor.cleared".equals(text(trigger, "event"))) {
            if (!"armor".equals(category) || effectDepth > 0) throw reject(path + "/trigger/event", "context", ARMOR_CLEARED_CONTEXT);
            List<JsonNode> steps = list(rule, "steps");
            for (int j = 0; j < steps.size(); j++)
                if (!SourceAutomation.isLiteralTrackChange(steps.get(j)) || "armor".equals(steps.get(j).path("resource").path("track").asText()))
                    throw reject(path + "/steps/" + j, "context", ARMOR_CLEARED_STEPS);
        }
        // An after-roll rule reports too (task G2c: one whose own roll is its record does not).
        if (present(presentation, "noReport")
                && (!presentation.get("noReport").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE)
                    || !"action".equals(triggerType) && !("roll".equals(triggerType) && "after".equals(text(trigger, "phase")))))
            throw reject(path + "/presentation/noReport", "presentation", "noReport must be true and only applies to action and after-roll rules");
        // Task Z5: an after-roll rule may report only its own lines too (Zone of Protection's activation).
        if (present(presentation, "explicitReport")
                && (!presentation.get("explicitReport").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE)
                    || !"action".equals(triggerType) && !("roll".equals(triggerType) && "after".equals(text(trigger, "phase")))))
            throw reject(path + "/presentation/explicitReport", "presentation", "explicitReport must be true and only applies to action and after-roll rules");
        if (present(presentation, "confirm") && !userInvoked(trigger))
            throw reject(path + "/presentation/confirm", "presentation", "Confirmation text only applies to user-invoked rules");
        boolean option = false;
        // Task L2c: a damage.before rule (a mitigation option) may carry optionId only: the option that keeps its effect (unlessOption).
        boolean damageOption = "event".equals(triggerType) && "damage.before".equals(text(trigger, "event"));
        for (String field : List.of("selectionGroup", "optionValue", "optionDice", "mergeRollModifier", "optionId", "optionOwnUses"))
            option |= present(presentation, field) && !("optionId".equals(field) && damageOption);
        if (option && (!"roll".equals(triggerType) || !"before".equals(text(trigger, "phase"))))
            throw reject(path + "/presentation/selectionGroup", "presentation", "Selection groups apply only to before-roll options");
        if (presentation != null && Js.truthy(presentation.get("optionOwnUses")) && !Js.truthy(presentation.get("optionId")))
            throw reject(path + "/presentation/optionOwnUses", "presentation", "Option-specific uses require an option ID");
        if (present(presentation, "optionValue"))
            value(presentation.get("optionValue"), path + "/presentation/optionValue", context, NUMBER);
        if (present(presentation, "optionDice")) dice(presentation.get("optionDice"), path + "/presentation/optionDice", context);
        texts(rule.get("texts"), path + "/texts");
        if (present(rule, "followUp")) followUp(rule, path, context);
        if (present(rule, "invite")) invite(rule, path, context);
        if ("claim".equals(triggerType) && present(trigger, "opens")) opens(rule, trigger.get("opens"), path);
        if (present(rule, "condition")) value(rule.get("condition"), path + "/condition", context, BOOLEAN);
        // Task F4: roll reward bonuses fold into the roll's one reward claim, so their rule is never run as a trigger.
        List<JsonNode> ruleSteps = list(rule, "steps");
        for (int j = 0; j < ruleSteps.size(); j++)
            if ("rollReward".equals(type(ruleSteps.get(j)))) {
                // Task I8: an alternative reward (instead) has its own rule shape.
                if (SourceAutomation.isInstead(ruleSteps.get(j))) {
                    if (!SourceAutomation.isInsteadRewardRule(rule)) throw reject(path + "/steps/" + j, "context", INSTEAD_REWARD_CONTEXT);
                } else if (!SourceAutomation.isRollRewardRule(rule)) throw reject(path + "/steps/" + j, "context", ROLL_REWARD_CONTEXT);
                break;
            }
        optionTableAtTopLevel(rule, path);
        // Task J0: a summon commits as runs of several sources, which a requested roll's paid prefix cannot split.
        List<String> summons = new ArrayList<>();
        boolean[] requests = {false};
        summonPaths(list(rule, "steps"), path + "/steps", summons, requests);
        if (!summons.isEmpty() && requests[0]) throw reject(summons.getFirst(), "context", SUMMON_REQUESTED_ROLL);
        steps(list(rule, "steps"), path + "/steps", context, true);
        // Task K9: an expression-valued claim limit is evaluated when the run completes, so it reads the run's results.
        if (rule.path("invite").path("maxClaims").isObject())
            value(rule.get("invite").get("maxClaims"), path + "/invite/maxClaims", context, NUMBER);
        // Task TX2b: every player-visible text of the rule is explicit (checked last, so a rule's other problems are named first).
        String missing = missingRuleTexts(rule).stream().findFirst().orElse(null);
        if (missing != null)
            throw reject("label".equals(missing) ? path + "/label" : path + "/texts/" + missing, "texts", missingTextMessage(missing));
    }

    private static final Set<String> ROLL_REQUEST_STEPS = Set.of("requestRoll", "requestChatRoll", "requestDamage", "repostRoll");
    private static final Set<String> APPLIED_STEPS = Set.of("rollModifier", "outgoingDamage");

    /**
     * Task TX2b ({@code requiredRuleTexts} in validate.ts): the texts a rule must set, by what the app shows of it. {@code label} or a
     * {@code texts} field name, in the order validate.ts reports them.
     */
    public static List<String> requiredRuleTexts(JsonNode rule) {
        JsonNode trigger = rule.get("trigger");
        String triggerType = type(trigger);
        if ("passive".equals(triggerType) || SourceAutomation.isRollRewardRule(rule)) return List.of();
        if (SourceAutomation.isPassiveRollModifier(rule)) return List.of("applied");
        List<String> stepTypes = new ArrayList<>();
        boolean[] repeats = {false};
        boolean[] outgoing = {false, false};
        walk(list(rule, "steps"), step -> {
            stepTypes.add(type(step));
            if ("outgoingDamage".equals(type(step))) {
                if (Js.numberEquals(step.get("multiplier"), 2)) outgoing[0] = true;
                if (step.path("combo").isBoolean() && step.path("combo").asBoolean()) outgoing[1] = true;
            }
            // A Duality repeat posts the roll again, titled like a requested roll.
            if ("dualityDice".equals(type(step)) && "repeat".equals(text(step, "operation"))) repeats[0] = true;
        });
        boolean rolls = repeats[0] || stepTypes.stream().anyMatch(ROLL_REQUEST_STEPS::contains);
        boolean reports = !Js.truthy(rule.path("presentation").get("noReport"));
        List<String> out = new ArrayList<>(List.of("label"));
        switch (String.valueOf(triggerType)) {
            case "action" -> {
                if (restRule(trigger)) out.add("button");
                else {
                    String visibility = text(trigger, "visibility");
                    if (!"chat".equals(visibility) && !Js.truthy(rule.path("presentation").get("hidden"))) out.add("button");
                    if ("chat".equals(visibility) || "both".equals(visibility) || "allyDamage".equals(text(trigger, "offer"))) out.add("chatButton");
                    if (reports) out.add("reportTitle");
                }
                if (rolls) out.add("roll");
            }
            case "roll" -> {
                if ("before".equals(text(trigger, "phase"))) {
                    out.add("name");
                    out.add("option");
                    if (stepTypes.stream().anyMatch(APPLIED_STEPS::contains)) out.add("applied");
                    // Task TX3b: the doubling entry's and the Combo Dice's breakdown labels.
                    if (outgoing[0]) out.add("doubled");
                    if (outgoing[1]) out.add("combo");
                } else {
                    out.add("chatButton");
                    if (reports) out.add("reportTitle");
                }
                if (rolls) out.add("roll");
            }
            case "claim" -> {
                out.add("chatButton");
                out.add("reportTitle");
            }
            case "event" -> {
                String event = text(trigger, "event");
                if ("damage.before".equals(event)) {
                    out.add("name");
                    out.add("option");
                } else if (REST_EVENTS.contains(event)) out.add("button");
                else if ("rest.reported".equals(event)) out.add("reportTitle");
            }
            case "watch" -> out.add("reportTitle");
            default -> { }
        }
        return out;
    }

    /** The required texts ({@link #requiredRuleTexts}) a rule does not set (blank counts as missing). */
    public static List<String> missingRuleTexts(JsonNode rule) {
        return requiredRuleTexts(rule).stream().filter(field -> {
            JsonNode value = "label".equals(field) ? rule.get("label") : rule.path("texts").get(field);
            return value == null || !value.isTextual() || Js.trim(value.asText()).isEmpty();
        }).toList();
    }

    /** Task TX2b: the message of a rule's missing required text (identical in validate.ts). */
    static String missingTextMessage(String field) {
        return "label".equals(field) ? "This rule requires a label: every player-visible text is set explicitly"
                : "This rule requires texts." + field + ": every player-visible text is set explicitly";
    }

    /**
     * A chat follow-up (task G2e): a rule that posts a chat report (an action or an after-roll rule, with a report) names another
     * action rule of the same source that is offered in the chat (visibility "chat" or "both").
     */
    private static void followUp(JsonNode rule, String path, Context context) {
        String at = path + "/followUp";
        JsonNode trigger = rule.get("trigger");
        if (!"action".equals(type(trigger)) && !("roll".equals(type(trigger)) && "after".equals(text(trigger, "phase"))))
            throw reject(at, "context", "A chat follow-up belongs to the chat report of an action or an after-roll rule");
        if (Js.truthy(rule.path("presentation").get("noReport")))
            throw reject(at, "context", "A rule without a report has no chat report to carry its follow-up");
        String id = text(rule, "followUp");
        JsonNode target = (context.rules() == null ? List.<JsonNode>of() : context.rules()).stream().filter(candidate -> id.equals(text(candidate, "id"))).findFirst().orElse(null);
        if (target == null) throw reject(at, "reference", "Unknown rule \"" + id + "\"");
        if (id.equals(text(rule, "id"))) throw reject(at, "reference", "A rule cannot be its own follow-up");
        JsonNode targetTrigger = target.get("trigger");
        String visibility = present(targetTrigger, "visibility") ? text(targetTrigger, "visibility") : "sheet";
        if (!"action".equals(type(targetTrigger)) || "sheet".equals(visibility))
            throw reject(at, "reference", "Rule \"" + id + "\" must be an action rule offered in the chat (visibility \"chat\" or \"both\")");
    }

    /**
     * Chat claims (task G3b2): a rule that posts a chat report (an action or an after-roll rule, with a report) invites claim rules
     * of the same source, which other characters claim from that report.
     */
    private static void invite(JsonNode rule, String path, Context context) {
        String at = path + "/invite";
        JsonNode trigger = rule.get("trigger");
        if (!"action".equals(type(trigger)) && !("roll".equals(type(trigger)) && "after".equals(text(trigger, "phase"))))
            throw reject(at, "context", "An invitation belongs to the chat report of an action or an after-roll rule");
        if (Js.truthy(rule.path("presentation").get("noReport")))
            throw reject(at, "context", "A rule without a report has no chat report to carry its invitation");
        List<JsonNode> ids = list(rule.get("invite"), "rules");
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i).textValue();
            JsonNode target = (context.rules() == null ? List.<JsonNode>of() : context.rules()).stream()
                    .filter(candidate -> id.equals(text(candidate, "id"))).findFirst().orElse(null);
            if (target == null) throw reject(at + "/rules/" + i, "reference", "Unknown rule \"" + id + "\"");
            if (!"claim".equals(type(target.get("trigger"))))
                throw reject(at + "/rules/" + i, "reference", "Rule \"" + id + "\" must be a claim rule");
        }
    }

    /**
     * The action a claim opens (task G3x, {@code trigger.opens}): an action rule, offered on the sheet, of a feature the claim rule's
     * own applyEffect grants. Mirrors {@code opens} in validate.ts.
     */
    private static void opens(JsonNode rule, JsonNode opens, String path) {
        String at = path + "/trigger/opens";
        JsonNode[] applied = new JsonNode[1];
        String effectKey = text(opens, "effect");
        walk(list(rule, "steps"), step -> {
            if (applied[0] == null && "applyEffect".equals(type(step)) && effectKey.equals(text(step.path("effect"), "key")))
                applied[0] = step.get("effect");
        });
        if (applied[0] == null) throw reject(at + "/effect", "reference", "The claim applies no effect \"" + effectKey + "\"");
        int index = opens.path("feature").asInt();
        JsonNode feature = applied[0].path("features").get(index);
        if (feature == null) throw reject(at + "/feature", "reference", "Effect \"" + effectKey + "\" has no feature " + index);
        String ruleId = text(opens, "rule");
        JsonNode target = null;
        for (JsonNode candidate : feature.path("automation").path("rules"))
            if (ruleId.equals(text(candidate, "id"))) { target = candidate; break; }
        if (target == null || !"action".equals(type(target.get("trigger"))) || "chat".equals(text(target.get("trigger"), "visibility")))
            throw reject(at + "/rule", "reference", "Rule \"" + ruleId + "\" must be an action rule of the feature that is offered on the sheet");
    }

    /** Mirrors {@code validateTexts} in web/src/daggerheart/texts.ts; the first problem is reported. */
    private static void texts(JsonNode texts, String path) {
        if (texts == null) return;
        if (!texts.isObject()) throw reject(path, "text", path + ": texts must be an object");
        for (String field : Js.keys(texts)) {
            if (!TEXT_FIELDS.contains(field)) throw reject(path, "text", path + ": unknown texts field \"" + field + "\"");
            JsonNode value = texts.get(field);
            List<String> templates = new ArrayList<>();
            boolean report = field.equals("report");
            boolean valid = report ? value.isArray() : value.isTextual();
            if (report && valid) for (JsonNode line : value) valid &= line.isTextual();
            if (!valid) throw reject(path, "text", path + ": texts." + field + " must be " + (report ? "an array of strings" : "a string"));
            if (report) value.forEach(line -> templates.add(line.textValue()));
            else templates.add(value.textValue());
            for (String template : templates)
                for (String name : TextTemplates.placeholders(template))
                    if (!TEXT_PLACEHOLDERS.contains(name) || name.equals("effects") && !report)
                        throw reject(path, "text", path + ": texts." + field + " uses unknown placeholder {" + name + "}");
        }
    }

    // ---- values ----

    private ValueType literal(String value, ValueType expected, String path) {
        if (expected instanceof EnumType enumeration) {
            if (!enumeration.values().contains(value)) throw reject(path, "enum", "Expected one of " + quoteAll(enumeration.values()));
            return expected;
        }
        if (expected instanceof CatalogType catalog) {
            List<String> ids = catalogs == null ? null : catalogs.get(catalog.category());
            if (ids != null && !ids.contains(value)) throw reject(path, "catalog", "Unknown " + catalog.category() + " ID \"" + value + "\"");
            return expected;
        }
        return STRING;
    }

    private ValueType definition(JsonNode value, String kind, String path, Context context) {
        if (!shapes.valid(kind, value)) throw new CatalogValidationException(shapes.diagnostics(kind, value, path));
        if (kind.equals("effect")) effect(value, path, context);
        else {
            ObjectNode automation = MAPPER.createObjectNode();
            automation.putArray("rules").add(value);
            automation(automation, path, false, Map.of(), path);
        }
        return new DefinitionType(kind);
    }

    /**
     * Explicit text substitutions ({@code report.values}, and task I5's {@code requestChatRoll.values} and
     * {@code startCountdown.values}): scalar values or bounded arrays of scalars, one for every placeholder of {@code text}.
     */
    private void substitutions(JsonNode values, String text, String textPath, String at, Context context) {
        substitutions(values, text, textPath, at, context, List.of());
    }

    private void substitutions(JsonNode values, String text, String textPath, String at, Context context, List<String> builtin) {
        for (String key : Js.keys(values)) {
            ValueType valueType = value(values.get(key), Js.pointer(at + "/values", key), context, null);
            // A bounded array of scalars is listed as its items joined by ", " (task F2: the faces of a roll).
            ValueType item = valueType instanceof ValueType.ArrayType array ? array.element() : valueType;
            if (!(item instanceof Scalar scalar) || !List.of("number", "string", "boolean").contains(scalar.name()))
                throw reject(Js.pointer(at + "/values", key), "type", "Report substitutions must be scalar values or arrays of scalar values");
        }
        for (String name : TextTemplates.placeholders(text))
            if (!values.has(name) && !builtin.contains(name)) throw reject(textPath, "text", "Missing report value \"{" + name + "}\"");
    }

    /**
     * Task J1 ({@code form} in validate.ts): a form declaration. Its features are nested sources (each validated as its own automation)
     * whose {@code ends} are end conditions of the composed effect.
     */
    private void form(JsonNode step, String path, Context context) {
        List<JsonNode> features = list(step, "features");
        for (int i = 0; i < features.size(); i++) {
            JsonNode feature = features.get(i);
            String at = path + "/features/" + i;
            if (Js.truthy(feature.get("automation"))) automation(feature.get("automation"), at + "/automation", false, Map.of(), null);
            List<JsonNode> ends = list(feature, "ends");
            for (int j = 0; j < ends.size(); j++) {
                JsonNode end = ends.get(j);
                // The composed effect has no options of its own, and only its holder's events end it.
                if (present(end, "unlessOption"))
                    throw reject(at + "/ends/" + j + "/unlessOption", "context", "A form feature end cannot keep the effect by an option");
                if (present(end, "actor") && !"holder".equals(text(end, "actor")))
                    throw reject(at + "/ends/" + j + "/actor", "context", "A form feature end runs on the holder");
                if (!present(end, "when")) continue;
                ObjectNode trigger = MAPPER.createObjectNode().put("type", "event").put("event", text(end, "event"));
                Context scoped = new Context(scopeFor(new Declarations(), Map.of(), trigger), context.declared(), trigger,
                        context.inventory(), context.stats(), context.rules());
                value(end.get("when"), at + "/ends/" + j + "/when", scoped, BOOLEAN);
            }
        }
    }

    private void effect(JsonNode effect, String path, Context context) {
        // Task I5: only sheet edit mode removes a permanent effect, so nothing else may end it.
        if ("permanent".equals(text(effect, "duration")) && (effect.has("ends") || effect.has("while")))
            throw reject(path + "/" + (effect.has("ends") ? "ends" : "while"), "effect",
                    "A permanent effect ends only in sheet edit mode; remove its ends and while");
        // Task J5: HP an effect locks is released by the next rest, so the effect lasts until then.
        if (present(effect, "lockedHp")) {
            if (!"rest".equals(text(effect, "duration")))
                throw reject(path + "/lockedHp", "effect", "Locked HP is released by the next rest; give the effect duration \"rest\"");
            value(effect.get("lockedHp"), path + "/lockedHp", context, NUMBER);
        }
        Map<String, ValueType> bindings = new LinkedHashMap<>();
        JsonNode values = effect.get("bindings");
        if (values != null) for (String key : Js.keys(values))
            bindings.put(key, value(values.get(key), Js.pointer(path + "/bindings", key), context, null));
        List<JsonNode> ends = list(effect, "ends");
        for (int i = 0; i < ends.size(); i++) {
            JsonNode end = ends.get(i);
            // Task G3a: the option that keeps the effect is one of the effect's own before-roll rules; task L2c: on the damage events
            // of its holder (damage.after, hp.marked) also one of its own damage.before rules (a mitigation option applied with the damage).
            String unless = text(end, "unlessOption");
            boolean damageEnd = "damage.after".equals(text(end, "event")) || "hp.marked".equals(text(end, "event"));
            if (unless != null && list(effect.path("automation"), "rules").stream().noneMatch(rule ->
                    ("roll".equals(type(rule.get("trigger"))) && "before".equals(text(rule.get("trigger"), "phase"))
                            || damageEnd && "event".equals(type(rule.get("trigger"))) && "damage.before".equals(text(rule.get("trigger"), "event")))
                            && unless.equals(text(rule.path("presentation"), "optionId"))))
                throw reject(path + "/ends/" + i + "/unlessOption", "reference", "The effect has no before-roll option \"" + unless + "\"");
            // Task K2: the only event of the applying actor is its host damage notification (damage.after of a Severe or worse
            // hit), which carries the severity alone and no roll.
            boolean sourceEnd = "source".equals(text(end, "actor"));
            if (sourceEnd && !"damage.after".equals(text(end, "event")))
                throw reject(path + "/ends/" + i + "/event", "context", "An end on the applying actor (actor \"source\") runs only on its damage.after");
            if (sourceEnd && unless != null)
                throw reject(path + "/ends/" + i + "/unlessOption", "context", "The damage.after of the applying actor has no roll to select an option");
            if (!present(end, "when")) continue;
            ObjectNode trigger = MAPPER.createObjectNode().put("type", "event").put("event", text(end, "event"));
            Map<String, ValueType> scope = scopeFor(new Declarations(), bindings, trigger);
            if (sourceEnd) scope.put("event", object("damage", object("severity", NUMBER)));
            Context scoped = new Context(scope, context.declared(), trigger,
                    context.inventory(), context.stats(), context.rules());
            value(end.get("when"), path + "/ends/" + i + "/when", scoped, BOOLEAN);
        }
        JsonNode condition = effect.get("onlineCondition");
        if (condition != null) {
            String id = text(condition, "id");
            String[] builtIn = switch (id) {
                case "hidden" -> new String[] {"Hidden", "cond_invisible"};
                case "restrained" -> new String[] {"Restrained", "cond_restrained"};
                case "vulnerable" -> new String[] {"Vulnerable", "cond_concentrating"};
                default -> null;
            };
            if (builtIn != null && !builtIn[0].equals(text(effect, "name")))
                throw reject(path + "/name", "effect", "An effect showing the \"" + id + "\" token condition must be named \"" + builtIn[0] + "\"");
            if (builtIn != null && present(condition, "iconId") && !builtIn[1].equals(text(condition, "iconId")))
                throw reject(path + "/onlineCondition/iconId", "effect", "The \"" + id + "\" token condition uses the icon \"" + builtIn[1] + "\"");
        }
        Declarations declared;
        effectDepth++;
        try {
            declared = Js.truthy(effect.get("automation"))
                    ? automation(effect.get("automation"), path + "/automation", false, bindings, null) : new Declarations();
        } finally {
            effectDepth--;
        }
        // Task J1: each feature the effect grants is a nested source with its own automation.
        List<JsonNode> features = list(effect, "features");
        for (int i = 0; i < features.size(); i++)
            if (Js.truthy(features.get(i).get("automation")))
                automation(features.get(i).get("automation"), path + "/features/" + i + "/automation", false, Map.of(), null);
        if (present(effect, "while"))
            value(effect.get("while"), path + "/while", new Context(scopeFor(declared, bindings, null), declared, null,
                    context.inventory(), context.stats(), context.rules()), BOOLEAN);
        // Task I7: an effect with bindings fills {name} placeholders of its text from them when it is applied.
        // Task Z3: so do its name and the labels and descriptions of its own automation's rules (validate.ts).
        if (values != null) {
            List<String[]> templates = new ArrayList<>();
            templates.add(new String[] {path + "/text", text(effect, "text")});
            templates.add(new String[] {path + "/name", text(effect, "name")});
            List<JsonNode> rules = list(effect.path("automation"), "rules");
            for (int i = 0; i < rules.size(); i++) {
                templates.add(new String[] {path + "/automation/rules/" + i + "/label", text(rules.get(i), "label")});
                templates.add(new String[] {path + "/automation/rules/" + i + "/description", text(rules.get(i), "description")});
            }
            for (String[] template : templates) {
                if (template[1] == null) continue;
                for (String name : TextTemplates.placeholders(template[1])) {
                    if (!bindings.containsKey(name)) throw reject(template[0], "text", "Missing effect binding \"{" + name + "}\"");
                    if (!(bindings.get(name) instanceof Scalar scalar) || !List.of("number", "string", "boolean").contains(scalar.name()))
                        throw reject(Js.pointer(path + "/bindings", name), "type", "Effect text substitutions must be scalar values");
                }
            }
        }
        // Task K2: the host gives the linked effect as it is stored (no bindings are evaluated for a recipient), and only one level.
        if (Js.truthy(effect.get("linked"))) {
            // Task Z1: the item an itemHolder link gives its effect through, and only there.
            boolean item = present(effect.get("linked"), "item");
            if ("itemHolder".equals(text(effect.get("linked"), "to")) != item)
                throw reject(path + "/linked/" + (item ? "item" : "to"), "context", LINKED_ITEM_CONTEXT);
            JsonNode linked = effect.get("linked").get("effect");
            if (present(linked, "linked"))
                throw reject(path + "/linked/effect/linked", "context", "A linked effect cannot grant another");
            if (present(linked, "partyGrant"))
                throw reject(path + "/linked/effect/partyGrant", "context", "A linked effect cannot grant another");
            if (present(linked, "bindings"))
                throw reject(path + "/linked/effect/bindings", "context", "The host gives a linked effect without evaluating bindings");
            if (present(linked, "lockedHp") && linked.get("lockedHp").isObject())
                throw reject(path + "/linked/effect/lockedHp", "context", "The host gives a linked effect without evaluating an expression");
            effect(linked, path + "/linked/effect", context);
        }
        // Task TX3c: the host gives a party grant's effect as it is stored (no bindings or expressions), one level only.
        if (Js.truthy(effect.get("partyGrant"))) {
            JsonNode granted = effect.get("partyGrant").get("effect");
            for (String field : List.of("linked", "partyGrant"))
                if (Js.truthy(granted.get(field)))
                    throw reject(path + "/partyGrant/effect/" + field, "context", PARTY_GRANT_NESTED);
            if (present(granted, "bindings"))
                throw reject(path + "/partyGrant/effect/bindings", "context", "The host gives a granted effect without evaluating bindings");
            if (present(granted, "lockedHp") && granted.get("lockedHp").isObject())
                throw reject(path + "/partyGrant/effect/lockedHp", "context", "The host gives a granted effect without evaluating an expression");
            effect(granted, path + "/partyGrant/effect", context);
        }
    }

    /** Task TX3c: a party grant's effect cannot grant another (identical in validate.ts). */
    static final String PARTY_GRANT_NESTED = "A granted effect cannot grant another";

    private ValueType value(JsonNode value, String path, Context context, ValueType expected) {
        ValueType target = expected instanceof OptionalType optional ? optional.inner() : expected;
        if (target instanceof DefinitionType definition) return definition(value, definition.kind(), path, context);
        ValueType actual;
        if (value.isNumber()) actual = NUMBER;
        else if (value.isBoolean()) actual = BOOLEAN;
        else if (value.isTextual()) actual = literal(value.textValue(), target, path);
        else if (value.isArray()) {
            ValueType itemType = target instanceof ArrayType array ? array.element() : null;
            List<ValueType> types = new ArrayList<>();
            for (int i = 0; i < value.size(); i++) types.add(value(value.get(i), Js.pointer(path, i), context, itemType));
            ValueType element = !types.isEmpty() ? types.getFirst() : itemType != null ? itemType : NUMBER;
            for (ValueType type : types) {
                if (isAssignable(element, type)) element = type;
                else if (!isAssignable(type, element)) throw reject(path, "type", "Collections must contain one consistent type");
            }
            actual = new ArrayType(element, value.size());
        } else if (value.isObject() && value.has("expr")) {
            if (!value.get("expr").isTextual()) throw reject(path + "/expr", "expression", "Expected an expression string");
            try {
                actual = Expressions.type(Expressions.parse(value.get("expr").textValue()), context.scope(),
                        new Expressions.Env(context.stats(), catalogs));
            } catch (Expressions.ExpressionException e) {
                throw reject(path + "/expr", "expression", e.getMessage());
            }
        } else {
            Map<String, ValueType> fields = target instanceof ObjectType object ? object.fields() : Map.of();
            ObjectType object = new ObjectType();
            for (String key : Js.keys(value))
                object.fields().put(key, value(value.get(key), Js.pointer(path, key), context, fields.get(key)));
            actual = object;
        }
        if (expected != null && !isAssignable(actual, expected))
            throw reject(path, "type", "Expected " + name(expected) + ", got " + name(actual));
        return actual;
    }

    /** A resource reference of a step that writes it ({@code spend}/{@code change}). */
    private void resource(JsonNode ref, String path, Context context) {
        if (ref.has("expr")) value(ref, path, context, RESOURCE);
        else if (ref.has("resource") && !context.declared().resources.contains(text(ref, "resource")))
            throw reject(path + "/resource", "reference", "Undeclared source resource \"" + text(ref, "resource")
                    + "\"; cross-source resources require an explicit binding");
        else if (ref.has("resource") && context.declared().bindings.containsKey(text(ref, "resource"))
                && "read".equals(context.declared().bindings.get(text(ref, "resource")).access()))
            throw reject(path + "/resource", "resource", "Pool binding \"" + text(ref, "resource")
                    + "\" is read-only; bind it with access \"write\" to spend or change it");
    }

    private void dice(JsonNode dice, String path, Context context) {
        value(dice.get("count"), path + "/count", context, NUMBER);
        value(dice.get("sides"), path + "/sides", context, NUMBER);
        if (present(dice, "bonus")) value(dice.get("bonus"), path + "/bonus", context, NUMBER);
    }

    private static void binding(String name, ValueType type, String path, Context context, String root) {
        if (!(context.scope().get(root) instanceof ObjectType values)) throw reject(path, "scope", "Invalid " + root + " scope");
        if (values.fields().containsKey(name)) throw reject(path, "duplicate", "Binding \"" + root + "." + name + "\" already exists");
        values.fields().put(name, type);
    }

    private void arguments(JsonNode args, Map<String, ValueType> parameters, String path, Context context) {
        parameters.forEach((key, type) -> {
            if (!args.has(key) && !(type instanceof OptionalType)) throw reject(Js.pointer(path, key), "argument", "Missing argument \"" + key + "\"");
        });
        for (String key : Js.keys(args)) {
            if (!parameters.containsKey(key)) throw reject(Js.pointer(path, key), "argument", "Unknown argument \"" + key + "\"");
            value(args.get(key), Js.pointer(path, key), context, parameters.get(key));
        }
    }

    /** Selection bounds; an expression-valued maximum must declare the largest value it can take. */
    private double bounds(JsonNode step, String path, Context context, Double limit, String message) {
        value(step.get("min"), path + "/min", context, NUMBER);
        value(step.get("max"), path + "/max", context, NUMBER);
        double bound;
        boolean literalMax = step.get("max").isNumber();
        if (literalMax) {
            if (present(step, "maxLimit")) throw reject(path + "/maxLimit", "bounds", "maxLimit only applies to an expression-valued maximum");
            bound = step.get("max").doubleValue();
        } else {
            if (!present(step, "maxLimit")) throw reject(path + "/maxLimit", "bounds", "An expression-valued maximum requires maxLimit");
            bound = step.get("maxLimit").doubleValue();
        }
        if (step.get("min").isNumber() && step.get("min").doubleValue() > bound) throw reject(path + "/max", "bounds", message);
        if (limit != null && bound > limit) throw reject(path + "/" + (literalMax ? "max" : "maxLimit"), "bounds", message);
        return bound;
    }

    // ---- steps ----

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

    private static void allowed(JsonNode step, JsonNode trigger, String path, Boolean inventory) {
        String type = type(step);
        if ("consumeItem".equals(type) && Boolean.FALSE.equals(inventory))
            throw reject(path, "context", "consumeItem requires an inventory source, not a feature or effect");
        if (trigger == null) return;
        String triggerType = type(trigger);
        String phase = text(trigger, "phase");
        if ("claim".equals(triggerType)) {
            // Task G3b2: the claimant runs the rule, so it may change only the claimant's own tracks and effects.
            if (!CLAIM_STEPS.contains(type)) throw reject(path, "context", type + " cannot run in a claim rule");
            if (("spend".equals(type) || "change".equals(type)) && !step.path("resource").has("track"))
                throw reject(path + "/resource", "context", "A claim rule changes only the claimant's core tracks");
            // Task G3c: a change of a core track may name the inviting character (event.claim.source) as its target.
            if ("change".equals(type) && present(step, "target") && !claimSourceTarget(step)) {
                if (!claimSourceExpression(step.get("target")))
                    throw reject(path + "/target", "context", "A claim rule changes only the claimant or the inviting character");
                throw reject(path + "/resource", "context", "A claim rule marks hp, stress or armor and gains hope of the inviting character only");
            }
            if (("applyEffect".equals(type) || "removeEffect".equals(type)) && present(step, "target"))
                throw reject(path + "/target", "context", "A claim rule changes only the claimant");
        }
        boolean passive = "passive".equals(triggerType);
        // Task RD1: a rest choice and a downtime action declare how they change the rest with `restConfig` too.
        // Task RD4: a death-move action (`move`) is a step of an action rule.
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

    private void templateContext(String id, JsonNode trigger, String path, Boolean inventory) {
        String key = id + ":" + (trigger == null ? "template" : type(trigger)) + ":"
                + (trigger != null && "roll".equals(type(trigger)) ? text(trigger, "phase") : "") + ":"
                + (trigger != null && "event".equals(type(trigger)) ? text(trigger, "event") : "") + ":"
                + (inventory == null ? "undefined" : inventory);
        if (!templateContexts.add(key)) return;
        Located template = templates.get(id);
        if (template != null) visitTemplate(list(template.value(), "steps"), trigger, path, inventory);
    }

    private void visitTemplate(List<JsonNode> steps, JsonNode trigger, String path, Boolean inventory) {
        for (JsonNode step : steps) {
            allowed(step, trigger, path, inventory);
            if (trigger != null && "roll".equals(type(trigger)) && "after".equals(text(trigger, "phase"))
                    && (List.of("rollOutcome", "rollModifier").contains(type(step))
                        || "dualityDice".equals(type(step)) && !"repeat".equals(text(step, "operation"))))
                throw reject(path, "context", type(step) + " changes the roll in chat, which the host applies only from a rule's own steps, not from a template");
            if (trigger != null && "roll".equals(type(trigger)) && "after".equals(text(trigger, "phase")) && "repostRoll".equals(type(step)))
                throw reject(path, "context", "repostRoll posts the roll in chat again, which the host does only from a rule's own steps, not from a template");
            if (trigger != null && "roll".equals(type(trigger)) && "after".equals(text(trigger, "phase")) && "editDice".equals(type(step))
                    && java.util.regex.Pattern.compile("\\bparams\\b").matcher(step.path("roll").path("expr").asText("")).find())
                throw reject(path, "context", "editDice of a roll passed into a template can change the roll in chat, which the host applies only from a rule's own steps");
            if ("call".equals(type(step))) templateContext(text(step, "template"), trigger, path, inventory);
            nested(step).forEach(children -> visitTemplate(children, trigger, path, inventory));
        }
    }

    private static boolean inlineControl(JsonNode step) {
        String type = type(step);
        return ("requestAmount".equals(type) || "choose".equals(type)) && Js.truthy(step.get("inline"));
    }

    private static boolean inlineMisplaced(List<JsonNode> steps, int i, boolean topLevel, JsonNode trigger) {
        // Task L2b: the incoming-damage dialog renders the inline controls of a damage.before rule.
        boolean rollBefore = "roll".equals(type(trigger)) && "before".equals(text(trigger, "phase"));
        boolean damageBefore = "event".equals(type(trigger)) && "damage.before".equals(text(trigger, "event"));
        if (!topLevel || !(rollBefore || damageBefore)) return true;
        for (int j = 0; j < i; j++) if (!inlineControl(steps.get(j))) return true;
        return false;
    }

    private void steps(List<JsonNode> steps, String path, Context context, boolean topLevel) {
        for (int i = 0; i < steps.size(); i++) {
            JsonNode step = steps.get(i);
            String at = Js.pointer(path, i);
            allowed(step, context.trigger(), at, context.inventory());
            ValueType output = null;
            String type = type(step);
            switch (type) {
                case "resource", "bindPool", "counter", "state" -> {
                    if (!topLevel || context.trigger() == null)
                        throw reject(at, "declaration", "Declare resources, counters and state directly in an unconditional passive rule, not a workflow or template");
                    if (type.equals("bindPool") && present(step, "display")) value(step.get("display"), at + "/display", context, NUMBER);
                    if (type.equals("resource")) {
                        value(step.get("initial"), at + "/initial", context.with("resources", new ObjectType()), NUMBER);
                        if (present(step, "max")) value(step.get("max"), at + "/max", context, NUMBER);
                        if (step.get("initial").isNumber() && Js.isNumber(step.get("max"))
                                && step.get("initial").doubleValue() > step.get("max").doubleValue())
                            throw reject(at + "/initial", "bounds", "Initial value exceeds the resource maximum");
                        if (present(step.get("reset"), "to")) value(step.get("reset").get("to"), at + "/reset/to", context, NUMBER);
                        if (present(step, "loss")) value(step.get("loss"), at + "/loss", context, NUMBER);
                        if (present(step, "display")) value(step.get("display"), at + "/display", context, NUMBER);
                        if (present(step, "groupMax")) {
                            if (!present(step, "group")) throw reject(at + "/groupMax", "resource", "groupMax requires group");
                            value(step.get("groupMax"), at + "/groupMax", context, NUMBER);
                        }
                        if (present(step, "while")) {
                            // Task G3a: the lifecycle zeroes the shared pool, the only place a while-bound resource is stored.
                            if (!present(step, "pool")) throw reject(at + "/while", "resource", "A resource with a while condition must share a pool");
                            value(step.get("while"), at + "/while", context, BOOLEAN);
                        }
                    } else if (type.equals("counter")) {
                        value(step.get("max"), at + "/max", context, NUMBER);
                    } else if (type.equals("state")) {
                        if (present(step, "initial"))
                            value(step.get("initial"), at + "/initial", context.with("state", new ObjectType()), ValueType.parse(step.get("valueType")));
                        if (present(step, "max")) {
                            if (!"number".equals(text(step, "valueType")))
                                throw reject(at + "/max", "state", "Only a number state can have a maximum");
                            value(step.get("max"), at + "/max", context, NUMBER);
                            if (step.get("max").isNumber() && step.get("max").doubleValue() < 0)
                                throw reject(at + "/max", "bounds", "The state maximum cannot be negative");
                        }
                    }
                }
                case "setState" -> {
                    ValueType declared = context.declared().states.get(text(step, "state"));
                    if (declared == null) throw reject(at + "/state", "reference", "Undeclared state \"" + text(step, "state") + "\"");
                    // Task N2: only an optional state can be cleared; a set stores a value of the state's own type.
                    if (present(step, "clear")) {
                        if (!(declared instanceof ValueType.OptionalType))
                            throw reject(at + "/clear", "state", "Only an optional state can be cleared; \"" + text(step, "state") + "\" is not optional");
                    } else value(step.get("value"), at + "/value", context,
                            declared instanceof ValueType.OptionalType optional ? optional.inner() : declared);
                }
                case "changeFear" -> value(step.get("amount"), at + "/amount", context, NUMBER);
                case "modify" -> value(step.get("value"), at + "/value", context, NUMBER);
                case "grant" -> {
                    value(step.get("amount"), at + "/amount", context, NUMBER);
                    // Task I5: a permanent HP or Stress slot grant records its reversal on a permanent effect of the run.
                    if (present(step, "record")) {
                        if (!"permanent".equals(text(step, "lifetime")))
                            throw reject(at + "/record", "context", "Only a permanent grant has a reversal record");
                        if (!"hp".equals(text(step, "stat")) && !"stress".equals(text(step, "stat")))
                            throw reject(at + "/stat", "value", "A recorded permanent grant adds HP or Stress slots");
                        value(step.get("record"), at + "/record", context, EFFECT);
                    }
                }
                case "startCountdown" -> {
                    // Task I5: a GM countdown the host starts; its name is formatted like a report.
                    value(step.get("start"), at + "/start", context, NUMBER);
                    substitutions(step.has("values") ? step.get("values") : MAPPER.createObjectNode(), text(step, "name"),
                            at + "/name", at, context);
                }
                case "spend", "change" -> {
                    JsonNode resource = step.get("resource");
                    resource(resource, at + "/resource", context);
                    String operation = text(step, "operation");
                    boolean change = type.equals("change");
                    if (!change && resource.has("track") && UNSPENDABLE_TRACKS.contains(text(resource, "track")))
                        throw reject(at + "/resource/track", "resource", "Scars and permanently marked HP cannot pay a cost");
                    if (change && resource.has("track") && "permanentHp".equals(text(resource, "track")) && !"mark".equals(operation))
                        throw reject(at + "/operation", "resource", "Permanently marked HP can only be marked");
                    if (change && resource.has("track") && ("gain".equals(operation) && !CURRENT_TRACKS.contains(text(resource, "track"))
                            || "mark".equals(operation) && CURRENT_TRACKS.contains(text(resource, "track"))))
                        throw reject(at + "/operation", "resource", "Gain Hope; mark HP, Stress or Armor. Use clear or set explicitly for other changes");
                    if (!change && present(step, "preview")) {
                        if (!topLevel || !"roll".equals(type(context.trigger())) || !"before".equals(text(context.trigger(), "phase")))
                            throw reject(at + "/preview", "preview", "spend.preview is only honored on top-level spends of a before-roll option rule "
                                    + "(it changes the roll row cost text)");
                        value(step.get("preview"), at + "/preview", context, NUMBER);
                    }
                    JsonNode amount = step.get("amount");
                    if (!(amount.isTextual() && amount.textValue().equals("all"))) value(amount, at + "/amount", context, NUMBER);
                    else if (change && !"clear".equals(operation) && !"mark".equals(operation))
                        throw reject(at + "/amount", "amount", "\"all\" is only defined for clear or mark");
                    if (change && Js.truthy(step.get("target"))) {
                        value(step.get("target"), at + "/target", context, ACTOR);
                        if (!resource.has("track"))
                            throw reject(at + "/resource", "resource", "Cross-actor changes require an explicit core track, not a source-local resource");
                    }
                    if (change) output = NUMBER;
                }
                case "use" -> {
                    if (!context.declared().counters.contains(text(step, "counter")))
                        throw reject(at + "/counter", "reference", "Undeclared counter \"" + text(step, "counter") + "\"");
                }
                case "consumeItem" -> value(step.get("amount"), at + "/amount", context, NUMBER);
                case "roll" -> { dice(step.get("dice"), at + "/dice", context); output = ROLL; }
                case "chatRoll" -> { dice(step.get("dice"), at + "/dice", context); output = NUMBER; }
                case "requestChatRoll" -> {
                    if ("roll".equals(type(context.trigger())) && "before".equals(text(context.trigger(), "phase")))
                        throw reject(at, "context", "requestChatRoll cannot run in a before-roll rule");
                    value(step.get("count"), at + "/count", context, NUMBER);
                    if (Js.truthy(step.get("base"))) value(step.get("base").get("value"), at + "/base/value", context, NUMBER);
                    if (present(step, "sides") && !wholeIn(step.get("sides"), 2, 1000))
                        throw reject(at + "/sides", "bounds", "sides must be a whole number from 2 to 1000");
                    if (present(step, "keep") && (!present(step, "sides") || !wholeIn(step.get("keep"), 1, 1000)))
                        throw reject(at + "/keep", "bounds", "keep requires sides and must be a whole number from 1 to 1000");
                    if (present(step, "minimumCount") && !wholeIn(step.get("minimumCount"), 0, 1000))
                        throw reject(at + "/minimumCount", "bounds", "minimumCount must be a whole number from 0 to 1000");
                    if (present(step, "damage") && !"magic".equals(step.get("damage").textValue()) && !"physical".equals(step.get("damage").textValue()))
                        throw reject(at + "/damage", "value", "damage must be magic or physical");
                    if (present(step, "bonus")) value(step.get("bonus"), at + "/bonus", context, NUMBER);
                    if (present(step, "spent") && (!step.get("spent").isTextual() || Js.trim(step.get("spent").textValue()).isEmpty()))
                        throw reject(at + "/spent", "value", "spent must be a nonblank label");
                    if (present(step, "spentOne") && !present(step, "spent"))
                        throw reject(at + "/spentOne", "value", "spentOne requires spent");
                    boolean pool = present(step, "spent") || present(step, "damage");
                    if (pool && !present(step, "sides"))
                        throw reject(at + "/sides", "value", "A spent or damage roll requires sides");
                    if (pool && (present(step, "keep") || present(step, "base")))
                        throw reject(at + "/" + (present(step, "keep") ? "keep" : "base"), "value", "A spent or damage roll cannot keep dice or add a base");
                    if (!pool && present(step, "bonus"))
                        throw reject(at + "/bonus", "value", "bonus requires spent or damage");
                    if (present(step, "bonus") && step.get("bonus").isNumber() && step.get("bonus").doubleValue() < 0)
                        throw reject(at + "/bonus", "bounds", "bonus cannot be negative");
                    // Task I5: a host-posted roll is rolled and posted by the host with an action's commit.
                    boolean host = Js.truthy(step.get("host"));
                    if (host) {
                        if (!"action".equals(type(context.trigger())))
                            throw reject(at + "/host", "context", "A host-posted chat roll runs only in an action rule");
                        for (String field : List.of("spent", "base", "keep", "minimumCount", "action"))
                            if (present(step, field))
                                throw reject(at + "/" + field, "value", "A host-posted chat roll takes only a label, dice, a bonus, a damage type and a consequence");
                        if (!present(step, "sides")) throw reject(at + "/sides", "value", "A host-posted chat roll requires sides");
                    }
                    // Task I5: values fill the consequence's other placeholders when the step runs; {result} is the host's roll total
                    // (and, for a host-posted roll, {fear} the GM's Fear after the commit).
                    if (present(step, "values") && step.get("values").has("result"))
                        throw reject(Js.pointer(at + "/values", "result"), "value", "The consequence placeholder {result} is the roll total; it cannot be a value");
                    if (host && present(step, "values") && step.get("values").has("fear"))
                        throw reject(Js.pointer(at + "/values", "fear"), "value", "The consequence placeholder {fear} is the GM's Fear after the commit; it cannot be a value");
                    if (present(step, "values") && !present(step, "consequence"))
                        throw reject(at + "/values", "value", "values fill the placeholders of a consequence");
                    if (present(step, "consequence")) {
                        String own = step.get("consequence").textValue().replace("{result}", "");
                        if (host) own = own.replace("{fear}", "");
                        if (!present(step, "values") && own.matches("(?s).*[{}].*"))
                            throw reject(at + "/consequence", "value", host
                                    ? "A host-posted consequence can only contain the {result} and {fear} placeholders"
                                    : "A consequence can only contain the {result} placeholder");
                        if (present(step, "values")) substitutions(step.get("values"), own, at + "/consequence", at, context);
                    }
                }
                case "require" -> {
                    value(step.get("when"), at + "/when", context, BOOLEAN);
                    if (!step.get("unavailable").isTextual() || Js.trim(step.get("unavailable").textValue()).isEmpty())
                        throw reject(at + "/unavailable", "value", "unavailable must be a nonblank message");
                }
                case "requestDamage" -> {
                    if ("roll".equals(type(context.trigger())) && "before".equals(text(context.trigger(), "phase")))
                        throw reject(at, "context", "requestDamage cannot run in a before-roll rule");
                    if (present(step, "critical")) value(step.get("critical"), at + "/critical", context, BOOLEAN);
                    // The weapon form (task G2c) rolls the damage of the weapon of the roll an after-roll rule reacts to.
                    if (present(step, "weapon")) {
                        if (!"roll".equals(type(context.trigger())) || !"after".equals(text(context.trigger(), "phase")))
                            throw reject(at + "/weapon", "context", "The weapon of the event roll is only known in an after-roll rule");
                        for (String field : List.of("dice", "damageType", "fixed", "extraDice", "spellcastCount", "spell"))
                            if (present(step, field))
                                throw reject(at + "/" + field, "value", "The weapon's own damage replaces " + field + "; remove it");
                        break;
                    }
                    if (present(step, "halfProficiency")) throw reject(at + "/halfProficiency", "value", "halfProficiency requires weapon");
                    if (!present(step, "dice")) throw reject(at + "/dice", "value", "requestDamage requires dice or weapon");
                    JsonNode damageDice = step.get("dice");
                    JsonNode damageCount = damageDice.get("count");
                    if (Js.isNumber(damageCount) && !wholeIn(damageCount, 0, 1000))
                        throw reject(at + "/dice", "bounds", "requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000");
                    if (!Js.isNumber(damageCount)) value(damageCount, at + "/dice/count", context, NUMBER);
                    if (!wholeIn(damageDice.get("sides"), 2, 1000)
                            || present(damageDice, "bonus") && !wholeIn(damageDice.get("bonus"), -1000, 1000))
                        throw reject(at + "/dice", "bounds", "requestDamage dice must be literal whole numbers: 0-1000 dice, 2-1000 sides and a bonus within 1000");
                }
                case "table" -> {
                    dice(step.get("dice"), at + "/dice", context);
                    List<double[]> ranges = new ArrayList<>();
                    List<JsonNode> outcomes = list(step, "outcomes");
                    for (int j = 0; j < outcomes.size(); j++) {
                        JsonNode outcome = outcomes.get(j);
                        double min = outcome.get("min").doubleValue();
                        double max = present(outcome, "max") && !outcome.get("max").isNull() ? outcome.get("max").doubleValue() : min;
                        if (max < min) throw reject(at + "/outcomes/" + j + "/max", "bounds", "Outcome maximum must be at least its minimum");
                        for (double[] range : ranges)
                            if (min <= range[1] && max >= range[0])
                                throw reject(at + "/outcomes/" + j + "/min", "bounds", "Table outcome ranges must not overlap");
                        ranges.add(new double[]{min, max});
                        steps(list(outcome, "steps"), at + "/outcomes/" + j + "/steps", context.fork(), false);
                    }
                    output = NUMBER;
                }
                case "requestRoll" -> {
                    if (context.trigger() != null && !"action".equals(type(context.trigger())))
                        throw reject(at, "context", "requestRoll can only run in an action rule");
                    if (step.has("trait") && step.get("trait").isObject()) value(step.get("trait"), at + "/trait", context, STRING);
                    if (present(step, "difficulty")) value(step.get("difficulty"), at + "/difficulty", context, NUMBER);
                    // Task Z4: the numbers the posted roll carries for after-roll rules (rollRecord).
                    if (step.path("record").isObject())
                        for (var fields = step.get("record").fields(); fields.hasNext();) {
                            var field = fields.next();
                            value(field.getValue(), Js.pointer(at + "/record", field.getKey()), context, NUMBER);
                        }
                    if (present(step, "weaponEffect") && !present(step, "weapon"))
                        throw reject(at + "/weaponEffect", "value", "weaponEffect requires weapon");
                    if (present(step, "weapon")) {
                        // The weapon is the damage of another action rule of the same source (task G2c), or (task G2e, weaponEffect)
                        // of an action rule of the effect a top-level applyEffect step of this rule applies; a template has no source rules.
                        if (context.rules() == null)
                            throw reject(at + "/weapon", "context", "A requested roll in a template cannot name a weapon rule of its source");
                        String id = text(step, "weapon");
                        List<JsonNode> rules = context.rules();
                        if (present(step, "weaponEffect")) {
                            String key = text(step, "weaponEffect");
                            JsonNode applied = null;
                            for (JsonNode owner : context.rules()) {
                                boolean holds = false;
                                for (JsonNode sibling : list(owner, "steps")) holds |= sibling == step;
                                if (!holds) continue;
                                for (JsonNode sibling : list(owner, "steps"))
                                    if ("applyEffect".equals(type(sibling)) && sibling.path("effect").isObject()
                                            && key.equals(text(sibling.get("effect"), "key"))) applied = sibling.get("effect");
                            }
                            if (applied == null)
                                throw reject(at + "/weaponEffect", "reference", "No top-level applyEffect step of this rule applies the effect \"" + key + "\"");
                            rules = applied.path("automation").isObject() ? list(applied.get("automation"), "rules") : List.of();
                        }
                        JsonNode target = rules.stream().filter(rule -> id.equals(text(rule, "id"))).findFirst().orElse(null);
                        if (target == null) throw reject(at + "/weapon", "reference", "Unknown rule \"" + id + "\"");
                        boolean damage = false;
                        for (JsonNode candidate : list(target, "steps"))
                            if ("requestDamage".equals(type(candidate)) && present(candidate, "dice")
                                    && Js.isNumber(candidate.get("dice").get("count"))) damage = true;
                        if (!"action".equals(type(target.get("trigger"))) || !damage)
                            throw reject(at + "/weapon", "reference", "Rule \"" + id + "\" must be an action rule with a top-level requestDamage of literal dice");
                    }
                    output = ROLL;
                }
                case "requestAmount" -> {
                    boolean inline = Js.truthy(step.get("inline"));
                    if (inline && inlineMisplaced(steps, i, topLevel, context.trigger()))
                        throw reject(at + "/inline", "presentation", INLINE_CONTEXT);
                    if (!inline && (present(step, "costSuffix") || present(step, "bonusSuffix") || present(step, "default")
                            || present(step, "initialFrom")))
                        throw reject(at, "presentation", "Amount preview and default settings require an inline control");
                    if (present(step, "submit") && (!step.get("submit").isTextual() || Js.trim(step.get("submit").textValue()).isEmpty()))
                        throw reject(at + "/submit", "value", "submit must be a nonblank label");
                    bounds(step, at, context, null, "Require min <= max");
                    output = NUMBER;
                }
                case "experienceCost" -> {
                    boolean misplaced = !topLevel || !"roll".equals(type(context.trigger())) || !"before".equals(text(context.trigger(), "phase"));
                    for (int j = 0; j < i; j++) misplaced |= "experienceCost".equals(type(steps.get(j)));
                    if (misplaced) throw reject(at, "context", "One Experience cost replacement is allowed directly in a before-roll rule");
                }
                case "outgoingDamage" -> {
                    boolean misplaced = !topLevel || !"roll".equals(type(context.trigger())) || !"before".equals(text(context.trigger(), "phase"));
                    for (int j = 0; j < i; j++) misplaced |= "outgoingDamage".equals(type(steps.get(j)));
                    if (misplaced) throw reject(at, "context", "One outgoingDamage step is allowed directly in a before-roll rule");
                    if (present(step, "proficiency") && !wholeIn(step.get("proficiency"), 1, 100))
                        throw reject(at + "/proficiency", "bounds", "proficiency must be a whole number from 1 to 100");
                    if (present(step, "damageDie") && !wholeIn(step.get("damageDie"), 2, 1000))
                        throw reject(at + "/damageDie", "bounds", "damageDie must be a whole number from 2 to 1000");
                    if (present(step, "multiplier") && !Js.numberEquals(step.get("multiplier"), 2))
                        throw reject(at + "/multiplier", "value", "multiplier must be 2");
                    if (present(step, "magic") && !step.get("magic").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE))
                        throw reject(at + "/magic", "value", "magic must be true when present");
                    if (present(step, "maximizeDie") && !step.get("maximizeDie").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE))
                        throw reject(at + "/maximizeDie", "value", "maximizeDie must be true when present");
                    if (present(step, "combo") && !step.get("combo").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE))
                        throw reject(at + "/combo", "value", "combo must be true when present");
                    if (present(step, "matchingDice") && !step.get("matchingDice").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE))
                        throw reject(at + "/matchingDice", "value", "matchingDice must be true when present");
                    if (present(step, "linkedDamage")) value(step.get("linkedDamage"), at + "/linkedDamage", context, NUMBER);
                    if (present(step, "rerollBelow")) value(step.get("rerollBelow"), at + "/rerollBelow", context, NUMBER);
                    if (present(step, "critical") && (!step.get("critical").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE)
                            || !present(step, "proficiency")))
                        throw reject(at + "/critical", "value", "critical must be true and requires proficiency");
                    boolean any = false;
                    for (String field : List.of("proficiency", "damageDie", "multiplier", "magic", "maximizeDie", "combo", "matchingDice", "linkedDamage",
                            "minimumProficiency", "rerollBelow")) any |= present(step, field);
                    if (!any) throw reject(at, "value", "outgoingDamage requires at least one setting");
                }
                case "experienceRefund" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger())))
                        throw reject(at, "context", "An Experience refund must be directly in a passive rule");
                    JsonNode dice = step.get("dice");
                    dice(dice, at + "/dice", context);
                    Matcher match = REFUND_DICE.matcher(Js.trim(step.get("diceText").textValue()));
                    boolean matches = match.find();
                    if (!matches || !dice.get("count").isNumber() || !dice.get("sides").isNumber()
                            || present(dice, "bonus") && !dice.get("bonus").isNumber()
                            || (match.group(1).isEmpty() ? 1 : Double.parseDouble(match.group(1))) != dice.get("count").doubleValue()
                            || Double.parseDouble(match.group(2)) != dice.get("sides").doubleValue()
                            || (match.group(3) == null ? 0 : Double.parseDouble(match.group(3)))
                                != (present(dice, "bonus") ? dice.get("bonus").doubleValue() : 0))
                        throw reject(at + "/diceText", "value", "Experience refund dice and label must describe the same literal pool");
                }
                case "rollDifficulty" -> value(step.get("value"), at + "/value", context, NUMBER);
                case "rollTrait" -> value(step.get("trait"), at + "/trait", context, STRING);
                case "dualityDice" -> {
                    String operation = text(step, "operation");
                    // After a roll, an extra die has the size of the posted Duality die it competes with (task G2e).
                    boolean afterRoll = context.trigger() != null && "roll".equals(type(context.trigger()))
                            && "after".equals(text(context.trigger(), "phase"));
                    needs(step, at, operation, "size", List.of("advantageDie", "disadvantageDie", "replaceDie", "helperDie").contains(operation)
                            || "extraDie".equals(operation) && !afterRoll);
                    // Task K1: a helper's advantage die is an advantage die size, which the host pools with the roll's own.
                    // As validate.ts: a number equal to one of the sizes (JSON 6.0 is the number 6 there).
                    if ("helperDie".equals(operation) && !(step.path("size").isNumber() && step.path("size").doubleValue() == Math.rint(step.path("size").doubleValue())
                            && HELP_DICE.contains((int) step.path("size").doubleValue())))
                        throw reject(at + "/size", "value", "A helper die is a d4, d6, d8, d10, d12, d20 or d100");
                    needs(step, at, operation, "value", "bonus".equals(operation));
                    needs(step, at, operation, "die", List.of("replaceDie", "extraDie", "bonus", "reroll", "repeat").contains(operation));
                    if ("duality".equals(text(step, "die")) && !"reroll".equals(operation) && !"repeat".equals(operation))
                        throw reject(at + "/die", "value", operation + " requires the Hope or Fear die");
                    if ("repeat".equals(operation) && "fear".equals(text(step, "die")))
                        throw reject(at + "/die", "value", "repeat posts a new Hope die or the whole Duality roll again");
                    for (String field : List.of("withAdvantage", "withDisadvantage"))
                        if (present(step, field) && (!"repeat".equals(operation) || !"duality".equals(text(step, "die"))))
                            throw reject(at + "/" + field, "value", field + " only applies to a repeat of the whole Duality roll");
                    if (Js.truthy(step.get("withAdvantage")) && Js.truthy(step.get("withDisadvantage")))
                        throw reject(at + "/withDisadvantage", "value", "A repeat cannot add both an advantage and a disadvantage die");
                    if (present(step, "value")) value(step.get("value"), at + "/value", context, NUMBER);
                }
                case "damageRoll" -> { dice(step.get("dice"), at + "/dice", context); output = ROLL; }
                case "damageRules" -> {
                    boolean any = false;
                    for (String field : List.of("extraDice", "dropLowest", "maximumOnes", "proficiencyOnly", "onesAs", "onesBonus", "explode", "typeChoice"))
                        any |= present(step, field);
                    if (!any) throw reject(at, "value", "damageRules requires at least one rule");
                    if (present(step, "extraDice")) value(step.get("extraDice"), at + "/extraDice", context, NUMBER);
                    if (present(step, "dropLowest")) value(step.get("dropLowest"), at + "/dropLowest", context, NUMBER);
                }
                case "adjustDamage" -> {
                    String operation = text(step, "operation");
                    boolean amount = present(step, "amount");
                    if (DAMAGE_AMOUNT.contains(operation) != amount)
                        throw reject(at + "/amount", "value", DAMAGE_AMOUNT.contains(operation)
                                ? operation + " requires amount" : operation + " does not accept amount");
                    if (amount) value(step.get("amount"), at + "/amount", context, NUMBER);
                    // Task L1: an Armor Slot cost names what it charges; no other adjustment has a resource.
                    boolean armorCost = "armorCost".equals(operation);
                    if (armorCost != present(step, "resource"))
                        throw reject(at + "/resource", "value", armorCost ? "armorCost requires resource"
                                : operation + " does not accept resource");
                    if (armorCost) {
                        JsonNode resource = step.get("resource");
                        resource(resource, at + "/resource", context);
                        if (resource.has("track") && UNSPENDABLE_TRACKS.contains(text(resource, "track")))
                            throw reject(at + "/resource/track", "resource", "Scars and permanently marked HP cannot pay a cost");
                    }
                }
                case "damageGate" -> {
                    String gate = text(step, "gate");
                    if ("severity".equals(gate) != present(step, "severity"))
                        throw reject(at + "/severity", "value", "severity".equals(gate) ? "The severity gate requires severity"
                                : gate + " does not accept severity");
                    if ("minMarkedHp".equals(gate) != present(step, "amount"))
                        throw reject(at + "/amount", "value", "minMarkedHp".equals(gate) ? "minMarkedHp requires amount"
                                : gate + " does not accept amount");
                }
                case "damageDice" -> {
                    // Task L2a: each counts every hit, so it needs the success face that makes a die a hit.
                    if (present(step, "each") && !present(step, "success"))
                        throw reject(at + "/each", "value", "each requires success");
                    dice(step.get("dice"), at + "/dice", context);
                    output = ROLL;
                }
                case "weaponProfile" -> dice(step.get("damage"), at + "/damage", context);
                case "generatedWeapon" -> {
                    if (!topLevel) throw reject(at, "context", "A generated weapon requires an unconditional passive rule");
                    JsonNode trait = step.get("trait");
                    if (trait != null && trait.isObject()) {
                        String state = text(trait, "state");
                        ValueType stateType = context.declared().states.get(state);
                        if (stateType == null) throw reject(at + "/trait/state", "reference", "Undeclared state \"" + state + "\"");
                        if (!ValueType.STRING.equals(stateType) && !(stateType instanceof ValueType.EnumType values && TRAITS.containsAll(values.values())))
                            throw reject(at + "/trait/state", "state", "The trait state \"" + state + "\" must be a string state or an enum of trait names");
                    }
                    if (present(step, "steps")) steps(list(step, "steps"), at + "/steps", context, false);
                }
                case "rollReward" -> {
                    if (!topLevel && SourceAutomation.isInstead(step)) throw reject(at, "context", INSTEAD_REWARD_CONTEXT);
                    if (!topLevel) throw reject(at, "context", ROLL_REWARD_CONTEXT);
                }
                case "weaponRestriction" -> {
                    if (present(step, "min") && present(step, "max") && step.get("min").doubleValue() > step.get("max").doubleValue())
                        throw reject(at + "/max", "bounds", "Trait maximum must be at least the minimum");
                }
                case "reloading" -> dice(step.get("dice"), at + "/dice", context);
                case "restConfig" -> restConfig(step, at, context, topLevel);
                case "deathMove" -> {
                    if (!topLevel) throw reject(at, "context", present(step, "move") ? DEATH_MOVE_ACTION_CONTEXT : DEATH_MOVE_CONTEXT);
                }
                case "tokenLight", "tokenMovement" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger())))
                        throw reject(at, "context", "Token light and movement markers must be directly in a passive rule");
                }
                case "counterMax" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger()))) throw reject(at, "context", COUNTER_MAX_CONTEXT);
                }
                case "entityPool" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger()))) throw reject(at, "context", ENTITY_POOL_CONTEXT);
                }
                case "companion" -> {
                    // Task J2: the companion's rules; each option's automation is its own source while the option is trained.
                    if (!topLevel || !"passive".equals(type(context.trigger()))) throw reject(at, "context", COMPANION_CONTEXT);
                    Set<String> optionIds = new HashSet<>();
                    List<JsonNode> options = list(step, "options");
                    for (int k = 0; k < options.size(); k++) {
                        JsonNode option = options.get(k);
                        String optionPath = at + "/options/" + k;
                        if (!optionIds.add(text(option, "id")))
                            throw reject(optionPath + "/id", "duplicate", "Duplicate companion option \"" + text(option, "id") + "\"");
                        if (present(option, "stat") != present(option, "value"))
                            throw reject(optionPath + "/" + (present(option, "stat") ? "stat" : "value"), "value",
                                    "A companion option stat and its value go together");
                        if (present(option, "automation")) automation(option.get("automation"), optionPath + "/automation", false, Map.of(), null);
                    }
                }
                case "companionTraining" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger()))) throw reject(at, "context", COMPANION_CONTEXT);
                }
                case "unarmoredBase" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger())) || !"domain-cards".equals(category) || effectDepth > 0)
                        throw reject(at, "context", UNARMORED_CONTEXT);
                    for (String tier : Js.keys(step.get("thresholdsByTier"))) {
                        JsonNode pair = step.get("thresholdsByTier").get(tier);
                        if (pair.get(0).doubleValue() > pair.get(1).doubleValue())
                            throw reject(Js.pointer(at + "/thresholdsByTier", tier), "bounds", "The Major threshold cannot exceed the Severe threshold");
                    }
                }
                case "creation", "ignoreWeaponBurden" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger())) || !CREATION_CATEGORIES.contains(category) || effectDepth > 0)
                        throw reject(at, "context", CREATION_CONTEXT);
                }
                case "companionIntercept" -> {
                    for (int k = 0; k < i; k++)
                        if ("companionIntercept".equals(type(steps.get(k))))
                            throw reject(at, "duplicate", "A rule declares at most one companionIntercept step");
                }
                // Task K1: Help an Ally, as validate.ts.
                case "helpAlly" -> {
                    if (!topLevel || !"action".equals(type(context.trigger()))) throw reject(at, "context", HELP_ALLY_CONTEXT);
                }
                case "helpExperiences", "helpEvasion" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger()))) throw reject(at, "context", HELP_MARKER_CONTEXT);
                }
                case "helpDie" -> { }
                case "form" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger()))) throw reject(at, "context", FORM_CONTEXT);
                    form(step, at, context);
                }
                case "formWaiver" -> {
                    if (!topLevel || !"passive".equals(type(context.trigger()))) throw reject(at, "context", FORM_CONTEXT);
                }
                case "transform" -> {
                    // Task J1: a catalog form is always named (v1 assumeBeastform); evolution raises a trait of a form the player picks.
                    if (present(step, "catalog") && !present(step, "form"))
                        throw reject(at + "/catalog", "value", "A catalog transformation names its form");
                    if (present(step, "evolution") && present(step, "form"))
                        throw reject(at + "/evolution", "value", "Evolution raises a trait of a form the player picks; remove form or evolution");
                }
                case "summonEntities" -> value(step.get("count"), at + "/count", context, NUMBER);
                case "borrowCard" -> {
                    // Task J3: a top-level step of an action rule; the chosen card is {name, level, from}.
                    if (!topLevel) throw reject(at, "context", BORROW_CONTEXT);
                    output = object("name", STRING, "level", NUMBER, "from", STRING);
                }
                case "attach" -> {
                    if (!Js.truthy(step.get("trait")) && !Js.truthy(step.get("feature")) && !Js.truthy(step.get("automation")))
                        throw reject(at, "value", "attach requires a trait, feature or automation");
                    if (Js.truthy(step.get("automation"))) automation(step.get("automation"), at + "/automation", false, Map.of(), null);
                }
                case "rollModifier" -> {
                    if (present(step, "value")) value(step.get("value"), at + "/value", context, NUMBER);
                    if (Js.truthy(step.get("dice"))) dice(step.get("dice"), at + "/dice", context);
                    // Task I4b: dice of a pool are marked on the roll the rule's options build, so only before a roll and only with dice.
                    if (present(step, "diceResource") && (context.trigger() == null || !"roll".equals(type(context.trigger()))
                            || !"before".equals(text(context.trigger(), "phase")) || !Js.truthy(step.get("dice"))))
                        throw reject(at + "/diceResource", "context", "diceResource marks the dice a before-roll rule adds to the roll");
                    // Task M3b: subtracted dice (a penalty die) are part of the roll a before-roll rule builds, never added to a roll in chat.
                    if (Js.truthy(step.path("dice").get("subtract")) && (context.trigger() == null
                            || !"roll".equals(type(context.trigger())) || !"before".equals(text(context.trigger(), "phase"))))
                        throw reject(at + "/dice/subtract", "context", "Only a before-roll rule subtracts dice from the roll");
                }
                case "selectDice" -> {
                    // Task I4b: a dice picker over the dice of a roll, binding the chosen die indexes.
                    value(step.get("roll"), at + "/roll", context, ROLL);
                    if (present(step, "where")) value(step.get("where"), at + "/where", context.with("die", Expressions.rollDie()), BOOLEAN);
                    output = new ArrayType(NUMBER, bounds(step, at, context, 1000.0, "Dice maximum must be at least the minimum"));
                }
                case "editDice" -> {
                    value(step.get("roll"), at + "/roll", context, ROLL);
                    Context withDie = context.with("die", Expressions.rollDie());
                    value(step.get("where"), at + "/where", withDie, BOOLEAN);
                    if ("set".equals(text(step, "operation"))) {
                        if (!present(step, "value")) throw reject(at + "/value", "value", "Setting a die requires a value");
                        value(step.get("value"), at + "/value", withDie, NUMBER);
                    } else if (present(step, "value")) throw reject(at + "/value", "value", "Only set accepts an explicit die value");
                    output = ROLL;
                }
                case "repostRoll" -> {
                    // Task H1: the dice of the posted roll the player may remove; the rule's own steps only (see visitTemplate).
                    value(step.get("where"), at + "/where", context.with("die", Expressions.rollDie()), BOOLEAN);
                    if (present(step, "consequence") && step.get("consequence").textValue().replace("{result}", "").matches("(?s).*[{}].*"))
                        throw reject(at + "/consequence", "value", "A consequence can only contain the {result} placeholder");
                    output = NUMBER;
                }
                case "choose" -> output = choose(step, steps, i, at, context, topLevel);
                case "selectTargets" -> {
                    double bound = bounds(step, at, context, null, "Target maximum must be at least the minimum");
                    if (present(step, "filter")) value(step.get("filter"), at + "/filter", context.with("candidate", ACTOR), BOOLEAN);
                    output = new ArrayType(ACTOR, bound);
                }
                case "selectEntities" -> {
                    if (!context.declared().entities.containsKey(text(step, "kind")))
                        throw reject(at + "/kind", "reference", "No createEntity step of this source creates \"" + text(step, "kind") + "\" entities");
                    double bound = bounds(step, at, context, null, "Entity maximum must be at least the minimum");
                    if (present(step, "filter")) value(step.get("filter"), at + "/filter", context.with("candidate", ENTITY), BOOLEAN);
                    output = new ArrayType(ENTITY, bound);
                }
                case "let" -> output = value(step.get("value"), at + "/value", context, null);
                case "branch" -> {
                    value(step.get("condition"), at + "/condition", context, BOOLEAN);
                    steps(list(step, "then"), at + "/then", context.fork(), false);
                    steps(list(step, "else"), at + "/else", context.fork(), false);
                }
                case "forEach" -> {
                    ValueType collection = value(step.get("collection"), at + "/collection", context, null);
                    if (!(collection instanceof ArrayType array)) throw reject(at + "/collection", "type", "Iteration requires a bounded collection");
                    boolean collect = present(step, "collect");
                    if (collect != present(step, "as")) throw reject(at + "/" + (collect ? "as" : "collect"), "collect", "collect and as must be used together");
                    Context child = context.fork();
                    binding(text(step, "item"), array.element(), at + "/item", child, "locals");
                    // Task Z3: the item's zero-based position.
                    if (present(step, "index")) binding(text(step, "index"), NUMBER, at + "/index", child, "locals");
                    steps(list(step, "steps"), at + "/steps", child, false);
                    if (collect) output = new ArrayType(value(step.get("collect"), at + "/collect", child, null), step.get("maxIterations").doubleValue());
                }
                case "call" -> {
                    Located template = templates.get(text(step, "template"));
                    if (template == null) throw reject(at + "/template", "reference", "Unknown template \"" + text(step, "template") + "\"");
                    arguments(step.get("args"), ValueType.parameters(template.value().get("parameters")), at + "/args", context);
                    templateContext(text(step, "template"), context.trigger(), at + "/template", context.inventory());
                    JsonNode returns = template.value().get("returns");
                    output = returns == null ? null : ValueType.parse(returns.get("type"));
                }
                case "handler" -> {
                    String handler = text(step, "handler");
                    if (!handlers.has(handler))
                        throw reject(at + "/handler", "handler", "No registered handler \"" + handler + "\"; a catalog cannot supply executable code");
                    JsonNode signature = handlers.get(handler);
                    arguments(step.get("args"), ValueType.parameters(signature.get("parameters")), at + "/args", context);
                    output = signature.has("output") ? ValueType.parse(signature.get("output")) : null;
                }
                case "applyEffect", "setMode" -> {
                    if (type.equals("applyEffect") && Js.truthy(step.get("target"))) {
                        ValueType target = value(step.get("target"), at + "/target", context, null);
                        if (!isAssignable(target, ACTOR) && !isAssignable(target, ENTITY))
                            throw reject(at + "/target", "type", "Expected actor or entity, got " + name(target));
                    }
                    // Task K8: the batch of the acting character's run replaces the effect on every character (validate.ts).
                    if ("replaceSourceEverywhere".equals(step.get("effect").path("stacking").asText(null)) && (!type.equals("applyEffect")
                            || context.trigger() != null && !Set.of("action", "roll", "claim").contains(text(context.trigger(), "type"))))
                        throw reject(at + "/effect/stacking", "context", REPLACE_EVERYWHERE_CONTEXT);
                    effect(step.get("effect"), at + "/effect", context);
                    if (type.equals("applyEffect")) output = EFFECT;
                }
                case "removeEffect" -> {
                    if (Js.truthy(step.get("target"))) value(step.get("target"), at + "/target", context, ACTOR);
                }
                case "createEntity" -> {
                    for (String key : Js.keys(step.get("stats")))
                        value(step.get("stats").get(key), Js.pointer(at + "/stats", key), context, NUMBER);
                    output = ENTITY;
                }
                case "updateEntity" -> {
                    value(step.get("entity"), at + "/entity", context, ENTITY);
                    for (String key : Js.keys(step.get("stats"))) {
                        if (context.stats() != null && !context.stats().contains(key))
                            throw reject(Js.pointer(at + "/stats", key), "reference", "No createEntity step of this source declares the stat \"" + key + "\"");
                        value(step.get("stats").get(key), Js.pointer(at + "/stats", key), context, NUMBER);
                    }
                }
                case "removeEntity" -> value(step.get("entity"), at + "/entity", context, ENTITY);
                case "clearMode" -> {
                    if (!context.declared().modes.contains(text(step, "group")))
                        throw reject(at + "/group", "reference", "No setMode step of this source uses the mode group \"" + text(step, "group") + "\"");
                }
                // Task L2b: {source} is the name of the rule's source unless the step gives a value of that name.
                case "report" -> substitutions(step.has("values") ? step.get("values") : MAPPER.createObjectNode(),
                        text(step, "text"), at + "/text", at, context, List.of("source"));
                // Task J4: a card move binds the card that went to the vault.
                case "moveCard" -> output = ValueType.object("name", STRING, "level", NUMBER, "domain", STRING);
                // Task I6: the ancestry (possibly a mixed "A / B") and the one feature of it the character keeps.
                case "replaceAncestry" -> {
                    value(step.get("ancestry"), at + "/ancestry", context, STRING);
                    value(step.get("feature"), at + "/feature", context, STRING);
                }
                default -> { }
            }
            if (Js.truthy(step.get("as"))) {
                if (output == null) throw reject(at + "/as", "output", "This operation does not return a value");
                binding(text(step, "as"), output, at + "/as", context, "results");
            }
            // Task TX3b: the step's player-visible texts are explicit (checked last, so its other problems are named first).
            String missing = missingStepTexts(step).stream().findFirst().orElse(null);
            if (missing != null) throw reject(at + "/" + missing.replace('.', '/'), "texts", missingStepTextMessage(missing));
        }
    }

    private static final List<String> DAMAGE_RULE_FIELDS =
            List.of("extraDice", "dropLowest", "maximumOnes", "proficiencyOnly", "onesAs", "onesBonus", "explode");

    /**
     * Task TX3b ({@code requiredStepTexts} in validate.ts): a step's player-visible texts that must be set explicitly: the
     * {@code unavailable} reason of a non-inline {@code requestAmount}, a {@code repostRoll}, a {@code requestChatRoll} with a
     * {@code minimumCount} and a {@code summonEntities}; the breakdown {@code label} of a {@code damageRules} step with damage dice
     * rules; the {@code label} of a {@code bindPool} the sheet shows ({@code display}) or names in costs ({@code actor: "source"}).
     */
    public static List<String> requiredStepTexts(JsonNode step) {
        return switch (String.valueOf(type(step))) {
            case "requestAmount" -> Js.truthy(step.get("inline")) ? List.of() : List.of("unavailable");
            case "repostRoll", "summonEntities" -> List.of("unavailable");
            case "requestChatRoll" -> present(step, "minimumCount") ? List.of("unavailable") : List.of();
            case "damageRules" -> DAMAGE_RULE_FIELDS.stream().anyMatch(field -> present(step, field)) ? List.of("label") : List.of();
            case "bindPool" -> present(step, "display") || "source".equals(text(step, "actor")) ? List.of("label") : List.of();
            // Task TX3c: a death-move declaration's texts by its kind (DEATH_MOVE_TEXTS), in its texts object.
            case "deathMove" -> !present(step, "move") && step.path("kind").isTextual() && DEATH_MOVE_TEXTS.containsKey(step.path("kind").asText())
                    ? DEATH_MOVE_TEXTS.get(step.path("kind").asText()).stream().map(field -> "texts." + field).toList() : List.of();
            // Task TX3c: the companion's attack row and command texts.
            case "companion" -> COMPANION_TEXTS.stream().map(field -> "texts." + field).toList();
            case "companionIntercept" -> List.of("confirm");
            default -> List.of();
        };
    }

    /**
     * Task TX3c ({@code DEATH_MOVE_TEXTS} in schema.ts): the texts a death-move declaration shows, by kind: a move's option title,
     * dialog description, chat result and blocked reason; Spectral Form's effect and ended line; the Cathartoid Egg's narrative;
     * Unbreakable's d6 contribution label; a bonus's dialog field (the Mask's confirm box and refusal); Blessed's refusals; Won't Stay
     * Dead's recovery texts; a Life Ward's lines.
     */
    public static final Map<String, List<String>> DEATH_MOVE_TEXTS = Map.of(
            "hopeBonus", List.of(),
            "hopeSpend", List.of("field", "wrongMove", "notEnough"),
            "mask", List.of("field", "confirm", "confirmMissing", "blocked"),
            "undying", List.of("title", "confirm", "description", "result", "resultLast", "applied", "unavailable"),
            "spectral", List.of("title", "description", "result", "blocked", "effectName", "effectText", "ended"),
            "egg", List.of("title", "description", "narrative", "result", "blocked"),
            "battleHardened", List.of("title", "description", "result"),
            "lifeWard", List.of("consumed", "consumedNone", "restEnded"),
            "unbreakable", List.of("title", "description", "result", "contribution", "blocked"));

    /**
     * Task TX3c ({@code COMPANION_TEXTS} in schema.ts): a companion declaration's texts: its attack row's feature name and text
     * and the command text a companion roll's source shows.
     */
    public static final List<String> COMPANION_TEXTS = List.of("weaponFeature", "weaponText", "command");

    /** Task TX3c: a step's value of a required text field ({@link #requiredStepTexts}), read from its texts object for {@code texts.<field>}. */
    public static JsonNode stepTextValue(JsonNode step, String field) {
        return field.startsWith("texts.") ? step.path("texts").get(field.substring("texts.".length())) : step.get(field);
    }

    /** Task TX3b: the required step texts ({@link #requiredStepTexts}) a step does not set (blank counts as missing). */
    public static List<String> missingStepTexts(JsonNode step) {
        return requiredStepTexts(step).stream().filter(field -> {
            JsonNode value = stepTextValue(step, field);
            return value == null || !value.isTextual() || Js.trim(value.asText()).isEmpty();
        }).toList();
    }

    /** Task TX3b: the message of a step's missing required text (identical in validate.ts). */
    static String missingStepTextMessage(String field) {
        return "This step requires " + field + ": every player-visible text is set explicitly";
    }

    /** {@code Number.isInteger(value) && min <= value <= max}. */
    private static boolean wholeIn(JsonNode value, double min, double max) {
        return Js.isInteger(value) && value.doubleValue() >= min && value.doubleValue() <= max;
    }

    private static void needs(JsonNode step, String at, String operation, String field, boolean required) {
        if (required && !present(step, field)) throw reject(at + "/" + field, "value", operation + " requires " + field);
        if (!required && present(step, field)) throw reject(at + "/" + field, "value", operation + " does not accept " + field);
    }

    private ValueType choose(JsonNode step, List<JsonNode> steps, int i, String at, Context context, boolean topLevel) {
        JsonNode inline = step.get("inline");
        JsonNode options = step.get("options");
        boolean hasOptions = Js.truthy(options);
        if (Js.truthy(inline) && inlineMisplaced(steps, i, topLevel, context.trigger()))
            throw reject(at + "/inline", "presentation", INLINE_CONTEXT);
        if (Js.truthy(inline)) {
            boolean conditional = false;
            if (hasOptions) for (JsonNode option : options) conditional |= present(option, "condition");
            if (!hasOptions || !Js.numberEquals(step.get("min"), 1) || !Js.numberEquals(step.get("max"), 1) || conditional)
                throw reject(at + "/inline", "presentation", "An inline choice needs unconditional explicit options and exactly one selection");
        }
        if (inline != null && inline.isObject() && inline.has("default")) {
            JsonNode fallback = inline.get("default");
            if (fallback.isObject() || fallback.isArray() || fallback.isNull()) value(fallback, at + "/inline/default", context, STRING);
            else {
                boolean known = false;
                if (hasOptions) for (JsonNode option : options) known |= Js.deepEqual(option.path("id"), fallback) && option.has("id");
                if (!known) throw reject(at + "/inline/default", "choice", "The default must be an available option ID");
            }
        }
        double limit;
        if (hasOptions) {
            limit = options.size();
            Set<String> ids = new HashSet<>();
            for (int j = 0; j < options.size(); j++) {
                JsonNode option = options.get(j);
                String id = text(option, "id");
                if (ids.contains(id)) throw reject(at + "/options/" + j + "/id", "duplicate", "Duplicate choice \"" + id + "\"");
                ids.add(id);
                if (present(option, "condition")) value(option.get("condition"), at + "/options/" + j + "/condition", context, BOOLEAN);
                if (present(option, "detail")) {
                    if (!Js.truthy(inline)) throw reject(at + "/options/" + j + "/detail", "presentation", "Choice details require an inline control");
                    value(option.get("detail"), at + "/options/" + j + "/detail", context, NUMBER);
                }
            }
            if (Js.truthy(step.get("optionsFrom"))) throw reject(at + "/optionsFrom", "choice", "Use either options or optionsFrom, not both");
        } else {
            JsonNode from = step.get("optionsFrom");
            if (!Js.truthy(from)) throw reject(at, "choice", "A choice requires options or optionsFrom");
            ValueType collection = value(from.get("collection"), at + "/optionsFrom/collection", context, null);
            if (!(collection instanceof ArrayType array))
                throw reject(at + "/optionsFrom/collection", "type", "Data-driven options require a bounded collection");
            limit = array.maxItems();
            Context child = context.fork();
            binding(text(from, "item"), array.element(), at + "/optionsFrom/item", child, "locals");
            value(from.get("id"), at + "/optionsFrom/id", child, STRING);
            value(from.get("label"), at + "/optionsFrom/label", child, STRING);
            if (present(from, "condition")) value(from.get("condition"), at + "/optionsFrom/condition", child, BOOLEAN);
        }
        return new ArrayType(STRING, bounds(step, at, context, limit, "Require min <= max <= number of distinct options"));
    }

    // ---- bounds ----

    private Size templateSize(String id, String path, List<String> stack) {
        if (stack.contains(id)) {
            List<String> cycle = new ArrayList<>(stack);
            cycle.add(id);
            throw reject(path, "cycle", "Template cycle: " + String.join(" -> ", cycle));
        }
        Size cached = sizes.get(id);
        if (cached != null) return cached;
        Located template = templates.get(id);
        if (template == null) throw reject(path, "reference", "Unknown template \"" + id + "\"");
        if (stack.size() >= MAX_WORKFLOW_DEPTH) throw reject(path, "limit", "Template depth exceeds " + MAX_WORKFLOW_DEPTH);
        List<String> next = new ArrayList<>(stack);
        next.add(id);
        Size size = measure(list(template.value(), "steps"), template.path() + "/steps", next);
        sizes.put(id, size);
        return size;
    }

    /** An effect's own automation and the automation of each feature it grants (task J1). */
    private Size effectSize(JsonNode effect, String path, List<String> stack) {
        Size own = automationSize(effect.get("automation"), path + "/automation", stack);
        Size features = featuresSize(effect.get("features"), path + "/features", stack);
        return new Size(own.count() + features.count(), Math.max(own.depth(), features.depth()));
    }

    private Size featuresSize(JsonNode features, String path, List<String> stack) {
        Size size = new Size(0, 0);
        if (features == null || !features.isArray()) return size;
        for (int i = 0; i < features.size(); i++) {
            Size next = automationSize(features.get(i).get("automation"), path + "/" + i + "/automation", stack);
            size = new Size(size.count() + next.count(), Math.max(size.depth(), next.depth()));
        }
        return size;
    }

    private Size automationSize(JsonNode automation, String path, List<String> stack) {
        Size size = new Size(0, 0);
        List<JsonNode> rules = list(automation, "rules");
        for (int j = 0; j < rules.size(); j++) {
            Size next = measure(list(rules.get(j), "steps"), path + "/rules/" + j + "/steps", stack);
            size = new Size(size.count() + next.count(), Math.max(size.depth(), next.depth()));
        }
        return size;
    }

    private static Size exclusive(List<Size> alternatives) {
        long count = 0;
        int depth = 0;
        for (Size size : alternatives) {
            count = Math.max(count, size.count());
            depth = Math.max(depth, size.depth());
        }
        return new Size(count, depth);
    }

    private Size measure(List<JsonNode> steps, String path, List<String> stack) {
        long count = 0;
        int depth = 1;
        for (int i = 0; i < steps.size(); i++) {
            JsonNode step = steps.get(i);
            String at = Js.pointer(path, i);
            Size size = new Size(0, 0);
            switch (String.valueOf(type(step))) {
                case "call" -> size = templateSize(text(step, "template"), at + "/template", stack);
                case "branch" -> size = exclusive(List.of(measure(list(step, "then"), at + "/then", stack),
                        measure(list(step, "else"), at + "/else", stack)));
                case "table" -> {
                    List<Size> outcomes = new ArrayList<>();
                    List<JsonNode> items = list(step, "outcomes");
                    for (int j = 0; j < items.size(); j++) outcomes.add(measure(list(items.get(j), "steps"), at + "/outcomes/" + j + "/steps", stack));
                    size = exclusive(outcomes);
                }
                case "forEach" -> {
                    Size body = measure(list(step, "steps"), at + "/steps", stack);
                    size = new Size(body.count() * step.get("maxIterations").longValue(), body.depth());
                }
                case "applyEffect", "setMode" -> size = effectSize(step.get("effect"), at + "/effect", stack);
                case "form" -> size = featuresSize(step.get("features"), at + "/features", stack);
                case "attach" -> size = automationSize(step.get("automation"), at + "/automation", stack);
                case "handler" -> {
                    if (handlers.has(text(step, "handler"))) {
                        Map<String, ValueType> parameters = ValueType.parameters(handlers.get(text(step, "handler")).get("parameters"));
                        for (Map.Entry<String, ValueType> parameter : parameters.entrySet()) {
                            String kind = definitionKind(parameter.getValue());
                            JsonNode argument = step.get("args").get(parameter.getKey());
                            if (kind == null || argument == null || !shapes.valid(kind, argument)) continue;
                            String argumentPath = Js.pointer(at + "/args", parameter.getKey());
                            Size part = kind.equals("effect") ? automationSize(argument.get("automation"), argumentPath, stack)
                                    : measure(list(argument, "steps"), argumentPath + "/steps", stack);
                            size = new Size(size.count() + part.count(), Math.max(size.depth(), part.depth()));
                        }
                    }
                }
                default -> { }
            }
            count += 1 + size.count();
            depth = Math.max(depth, 1 + size.depth());
            if (count > MAX_EXPANDED_STEPS) throw reject(at, "limit", "Expanded workflow exceeds " + MAX_EXPANDED_STEPS + " steps");
            if (depth > MAX_WORKFLOW_DEPTH) throw reject(at, "limit", "Workflow depth exceeds " + MAX_WORKFLOW_DEPTH);
        }
        return new Size(count, depth);
    }
}
