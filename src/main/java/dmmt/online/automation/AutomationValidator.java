package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Scope.Context;
import dmmt.online.automation.Scope.Declarations;
import dmmt.online.automation.Scope.StepPlace;
import dmmt.online.text.TextTemplates;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static dmmt.online.automation.CatalogValidationException.reject;
import static dmmt.online.automation.Contexts.*;
import static dmmt.online.automation.StepTree.*;
import static dmmt.online.automation.ValueType.*;

/**
 * Semantic v2 validation after the structural schema check: declarations, scopes and named outputs, expression typing,
 * trigger/step context rules, template and handler signatures, template cycles and execution bounds. A port of the
 * {@code Validator} in web/src/automation/validate/ (validator.ts and index.ts); it stops at the first finding, with the
 * same JSON Pointer, code and message as the browser.
 */
final class AutomationValidator implements Checker {
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    /** Steps a claim rule may run: only the claimant's own tracks and effects change. */
    public static final Set<String> CLAIM_STEPS = Contexts.CLAIM_STEPS;
    /** The inviting character's tracks a claim rule may change. */
    public static final Set<String> CLAIM_SOURCE_TRACKS = Contexts.CLAIM_SOURCE_TRACKS;
    /** The texts a death-move declaration shows, by kind. */
    public static final Map<String, List<String>> DEATH_MOVE_TEXTS = RequiredTexts.DEATH_MOVE_TEXTS;
    /** A companion declaration's texts. */
    public static final List<String> COMPANION_TEXTS = RequiredTexts.COMPANION_TEXTS;
    private static final Pattern PARAMS = Pattern.compile("\\bparams\\b");

    private final String category;
    private int effectDepth;
    private final Map<String, Located> templates = new LinkedHashMap<>();
    private final List<String> own = new ArrayList<>();
    private final Map<String, Size> sizes = new HashMap<>();
    private final Set<String> templateContexts = new HashSet<>();
    private final JsonNode handlers;
    private final Map<String, List<String>> catalogs;
    /** The typed saved bindings of the effect instance being validated ({@code Options.params}). */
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

    // ---- public API ----

    /** A step the effect lifecycle applies when an effect expires. */
    public static boolean isExpiryConsequence(JsonNode step) {
        return Contexts.isExpiryConsequence(step);
    }

    /** The texts a rule must set: {@code label} or a {@code texts} field name, in the order the browser reports them. */
    public static List<String> requiredRuleTexts(JsonNode rule) {
        return RequiredTexts.requiredRuleTexts(rule);
    }

    /** The required texts ({@link #requiredRuleTexts}) a rule does not set (blank counts as missing). */
    public static List<String> missingRuleTexts(JsonNode rule) {
        return RequiredTexts.missingRuleTexts(rule);
    }

    /** A step's player-visible texts that must be set explicitly. */
    public static List<String> requiredStepTexts(JsonNode step) {
        return RequiredTexts.requiredStepTexts(step);
    }

    /** A step's value of a required text field ({@link #requiredStepTexts}). */
    public static JsonNode stepTextValue(JsonNode step, String field) {
        return RequiredTexts.stepTextValue(step, field);
    }

    /** The required step texts ({@link #requiredStepTexts}) a step does not set (blank counts as missing). */
    public static List<String> missingStepTexts(JsonNode step) {
        return RequiredTexts.missingStepTexts(step);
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

    /** Checks a declared parameter or output type; {@code definitions} allows effect and rule definitions. */
    static void checkType(ValueType type, String path, boolean definitions) {
        checkType(type, path, definitions, false);
    }

    // ---- Checker ----

    @Override
    public String category() {
        return category;
    }

    @Override
    public Map<String, Located> templates() {
        return templates;
    }

    @Override
    public Map<String, Size> sizes() {
        return sizes;
    }

    @Override
    public JsonNode handlers() {
        return handlers;
    }

    @Override
    public SchemaShape shapes() {
        return shapes;
    }

    @Override
    public int effectDepth() {
        return effectDepth;
    }

    @Override
    public <T> T inEffect(Supplier<T> check) {
        effectDepth++;
        try {
            return check.get();
        } finally {
            effectDepth--;
        }
    }

    // ---- entry points ----

    void validateTemplates() {
        for (String id : own) Size.template(this, id, templates.get(id).path() + "/id", List.of());
        for (String id : own) {
            Located template = templates.get(id);
            String path = template.path();
            JsonNode value = template.value();
            Map<String, ValueType> parameters = ValueType.parameters(value.get("parameters"));
            parameters.forEach((name, type) -> checkType(type, Js.pointer(path + "/parameters", name), false));
            JsonNode returns = value.get("returns");
            if (returns != null) checkType(ValueType.parse(returns.get("type")), path + "/returns/type", false);
            Declarations declared = new Declarations();
            Context context = new Context(Scope.scopeFor(new Declarations(), parameters, null), declared, null, null, null, null);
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
        automation(automation, path, "items".equals(category) || "consumables".equals(category) || "weapons".equals(category), Map.of(), null);
    }

    private void source(JsonNode source, String path) {
        if (Js.truthy(source.get("automation"))) automation(source.get("automation"), path + "/automation",
                "items".equals(category) || "consumables".equals(category) || "weapons".equals(category), params, null);
        for (String key : List.of("features", "spells")) {
            List<JsonNode> children = list(source, key);
            for (int i = 0; i < children.size(); i++) source(children.get(i), path + "/" + key + "/" + i);
        }
    }

    @Override
    public Declarations automation(JsonNode automation, String path, boolean inventory, Map<String, ValueType> parameters, String singleRulePath) {
        Declarations declared = SourceDeclarations.declare(this, automation, path, singleRulePath);
        texts(automation.get("texts"), path + "/texts");
        SourceDeclarations.presentationChecks(automation, path, declared, singleRulePath);
        Set<String> stats = new HashSet<>();
        declared.entities.values().forEach(stats::addAll);
        List<JsonNode> rules = list(automation, "rules");
        for (int i = 0; i < rules.size(); i++) {
            JsonNode rule = rules.get(i);
            String rulePath = singleRulePath != null ? singleRulePath : path + "/rules/" + i;
            Size.measure(this, list(rule, "steps"), rulePath + "/steps", List.of());
            Context context = new Context(Scope.scopeFor(declared, parameters, rule.get("trigger")), declared, rule.get("trigger"), inventory, stats, rules);
            rule(rule, rulePath, context);
        }
        return declared;
    }

    // ---- rules ----

    /** The rule's trigger as its kind allows it, and the steps a lifecycle event rule may have. */
    private void triggerChecks(JsonNode rule, String path, Context context) {
        JsonNode trigger = rule.get("trigger");
        String triggerType = type(trigger);
        if ("roll".equals(triggerType)) {
            String phase = text(trigger, "phase");
            String activation = text(trigger, "activation");
            if (present(trigger, "defaultOn") && (!"before".equals(phase) || !"optional".equals(activation)))
                throw reject(path + "/trigger/defaultOn", "trigger", "defaultOn is only valid for optional before-roll choices");
            if ("required".equals(activation) && !"before".equals(phase))
                throw reject(path + "/trigger/activation", "trigger", "Required selection only applies before a roll");
            for (String field : List.of("repeatable", "group"))
                if (present(trigger, field) && !"after".equals(phase))
                    throw reject(path + "/trigger/" + field, "trigger", "Roll claims only apply after a roll");
            if (present(trigger, "groupScope") && !present(trigger, "group"))
                throw reject(path + "/trigger/groupScope", "trigger", "groupScope requires a claim group");
        }
        if ("event".equals(triggerType)) eventTriggerChecks(trigger, path);
        // The rest reads one restConfig of a rest choice or downtime action rule.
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
            // The condition both sheet states must meet for the edge to count.
            if (trigger.has("given")) value(trigger.get("given"), path + "/trigger/given", context, BOOLEAN);
        }
        // The effect lifecycle applies an effect.expired rule's steps itself, browser and host alike.
        if ("event".equals(triggerType) && "effect.expired".equals(text(trigger, "event"))) {
            List<JsonNode> steps = list(rule, "steps");
            for (int j = 0; j < steps.size(); j++)
                if (!isExpiryConsequence(steps.get(j))) throw reject(path + "/steps/" + j, "context", EXPIRY_CONTEXT);
        }
        // Every Armor clear applies the equipped armor's armor.cleared rules itself (browser, runtime and host alike).
        if ("event".equals(triggerType) && "armor.cleared".equals(text(trigger, "event"))) {
            if (!"armor".equals(category) || effectDepth > 0) throw reject(path + "/trigger/event", "context", ARMOR_CLEARED_CONTEXT);
            List<JsonNode> steps = list(rule, "steps");
            for (int j = 0; j < steps.size(); j++)
                if (!SourceAutomation.isLiteralTrackChange(steps.get(j)) || "armor".equals(steps.get(j).path("resource").path("track").asText()))
                    throw reject(path + "/steps/" + j, "context", ARMOR_CLEARED_STEPS);
        }
    }

    private void eventTriggerChecks(JsonNode trigger, String path) {
        String event = text(trigger, "event");
        boolean activation = present(trigger, "activation");
        boolean defaultOn = present(trigger, "defaultOn");
        if ((activation || defaultOn) && !"damage.before".equals(event) && !"rest.reported".equals(event) && !REST_EVENTS.contains(event))
            throw reject(path + "/trigger/" + (activation ? "activation" : "defaultOn"), "trigger",
                    "Activation only applies to damage.before and rest choices");
        // A rest report's die is rerolled by a button of the report.
        if ("rest.reported".equals(event) && (!"optional".equals(text(trigger, "activation")) || defaultOn))
            throw reject(path + "/trigger/activation", "trigger", "A rest.reported rule is optional, without defaultOn");
        if ("damage.after".equals(event) && (!"domain-cards".equals(category) || effectDepth > 0))
            throw reject(path + "/trigger/event", "context", DAMAGE_AFTER_CONTEXT);
        // The rest dialog offers a rest choice as a switch, so it is optional (or automatic: always on).
        if (REST_EVENTS.contains(event) && "required".equals(text(trigger, "activation")))
            throw reject(path + "/trigger/activation", "trigger", "A rest choice is optional or automatic");
        if (defaultOn && !"optional".equals(text(trigger, "activation")))
            throw reject(path + "/trigger/defaultOn", "trigger", "defaultOn is only valid for optional choices");
    }

    /** The rule's presentation fields as its trigger allows them. */
    private void presentationChecks(JsonNode rule, String path, Context context) {
        JsonNode trigger = rule.get("trigger");
        String triggerType = type(trigger);
        JsonNode presentation = rule.get("presentation");
        boolean reportingRule = "action".equals(triggerType) || "roll".equals(triggerType) && "after".equals(text(trigger, "phase"));
        // An after-roll rule reports too (one whose own roll is its record does not).
        if (present(presentation, "noReport") && (!presentation.get("noReport").equals(BooleanNode.TRUE) || !reportingRule))
            throw reject(path + "/presentation/noReport", "presentation", "noReport must be true and only applies to action and after-roll rules");
        // An after-roll rule may report only its own lines too.
        if (present(presentation, "explicitReport") && (!presentation.get("explicitReport").equals(BooleanNode.TRUE) || !reportingRule))
            throw reject(path + "/presentation/explicitReport", "presentation", "explicitReport must be true and only applies to action and after-roll rules");
        if (present(presentation, "confirm") && !userInvoked(trigger))
            throw reject(path + "/presentation/confirm", "presentation", "Confirmation text only applies to user-invoked rules");
        if (present(presentation, "chatButton") && !Contexts.chatButtonRule(trigger))
            throw reject(path + "/presentation/chatButton", "presentation", Contexts.CHAT_BUTTON_CONTEXT);
        for (String field : List.of("sheetButton", "menu"))
            if (present(presentation, field) && !Contexts.sheetButtonRule(trigger))
                throw reject(path + "/presentation/" + field, "presentation", Contexts.SHEET_BUTTON_CONTEXT);
        if (present(presentation, "sheetButton") && present(presentation, "menu"))
            throw reject(path + "/presentation/sheetButton", "presentation", Contexts.MENU_BUTTON_CONTEXT);
        boolean option = false;
        // A damage.before rule (a mitigation option) may carry optionId only: the option that keeps its effect (unlessOption).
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
    }

    private void rule(JsonNode rule, String path, Context context) {
        JsonNode trigger = rule.get("trigger");
        if (userInvoked(trigger) && !Js.truthy(rule.get("label")))
            throw reject(path + "/label", "label", "User-invoked rules require a label");
        triggerChecks(rule, path, context);
        presentationChecks(rule, path, context);
        texts(rule.get("texts"), path + "/texts");
        if (present(rule, "followUp")) followUp(rule, path, context);
        if (present(rule, "invite")) invite(rule, path, context);
        if ("claim".equals(type(trigger)) && present(trigger, "opens")) opens(rule, trigger.get("opens"), path);
        if (present(rule, "condition")) value(rule.get("condition"), path + "/condition", context, BOOLEAN);
        // Roll reward bonuses fold into the roll's one reward claim, so their rule is never run as a trigger.
        List<JsonNode> ruleSteps = list(rule, "steps");
        for (int j = 0; j < ruleSteps.size(); j++)
            if ("rollReward".equals(type(ruleSteps.get(j)))) {
                // An alternative reward (instead) has its own rule shape.
                if (SourceAutomation.isInstead(ruleSteps.get(j))) {
                    if (!SourceAutomation.isInsteadRewardRule(rule)) throw reject(path + "/steps/" + j, "context", INSTEAD_REWARD_CONTEXT);
                } else if (!SourceAutomation.isRollRewardRule(rule)) throw reject(path + "/steps/" + j, "context", ROLL_REWARD_CONTEXT);
                break;
            }
        optionTableAtTopLevel(rule, path);
        summonWithoutRequestedRoll(rule, path);
        steps(list(rule, "steps"), path + "/steps", context, true);
        // An expression-valued claim limit is evaluated when the run completes, so it reads the run's results.
        if (rule.path("invite").path("maxClaims").isObject())
            value(rule.get("invite").get("maxClaims"), path + "/invite/maxClaims", context, NUMBER);
        // Every player-visible text of the rule is explicit (checked last, so a rule's other problems are named first).
        String missing = RequiredTexts.missingRuleTexts(rule).stream().findFirst().orElse(null);
        if (missing != null)
            throw reject("label".equals(missing) ? path + "/label" : path + "/texts/" + missing, "texts", RequiredTexts.missingTextMessage(missing));
    }

    private static JsonNode ruleById(Context context, String id) {
        return (context.rules() == null ? List.<JsonNode>of() : context.rules()).stream()
                .filter(candidate -> id.equals(text(candidate, "id"))).findFirst().orElse(null);
    }

    /**
     * A chat follow-up: a rule that posts a chat report (an action or an after-roll rule, with a report) names another action
     * rule of the same source that is offered in the chat (visibility "chat" or "both").
     */
    private static void followUp(JsonNode rule, String path, Context context) {
        String at = path + "/followUp";
        JsonNode trigger = rule.get("trigger");
        if (!"action".equals(type(trigger)) && !("roll".equals(type(trigger)) && "after".equals(text(trigger, "phase"))))
            throw reject(at, "context", "A chat follow-up belongs to the chat report of an action or an after-roll rule");
        if (Js.truthy(rule.path("presentation").get("noReport")))
            throw reject(at, "context", "A rule without a report has no chat report to carry its follow-up");
        String id = text(rule, "followUp");
        JsonNode target = ruleById(context, id);
        if (target == null) throw reject(at, "reference", "Unknown rule \"" + id + "\"");
        if (id.equals(text(rule, "id"))) throw reject(at, "reference", "A rule cannot be its own follow-up");
        JsonNode targetTrigger = target.get("trigger");
        String visibility = present(targetTrigger, "visibility") ? text(targetTrigger, "visibility") : "sheet";
        if (!"action".equals(type(targetTrigger)) || "sheet".equals(visibility))
            throw reject(at, "reference", "Rule \"" + id + "\" must be an action rule offered in the chat (visibility \"chat\" or \"both\")");
    }

    /**
     * Chat claims: a rule that posts a chat report (an action or an after-roll rule, with a report) invites claim rules of the
     * same source, which other characters claim from that report.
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
            JsonNode target = ruleById(context, id);
            if (target == null) throw reject(at + "/rules/" + i, "reference", "Unknown rule \"" + id + "\"");
            if (!"claim".equals(type(target.get("trigger"))))
                throw reject(at + "/rules/" + i, "reference", "Rule \"" + id + "\" must be a claim rule");
        }
    }

    /**
     * The action a claim opens ({@code trigger.opens}): an action rule, offered on the sheet, of a feature the claim rule's own
     * applyEffect grants.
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
            if (!TextTemplates.FIELDS.contains(field)) throw reject(path, "text", path + ": unknown texts field \"" + field + "\"");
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
                    if (!TextTemplates.NAMES.contains(name) || name.equals("effects") && !report)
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
        if (kind.equals("effect")) EffectSteps.effect(this, value, path, context);
        else {
            ObjectNode automation = MAPPER.createObjectNode();
            automation.putArray("rules").add(value);
            automation(automation, path, false, Map.of(), path);
        }
        return new DefinitionType(kind);
    }

    @Override
    public void substitutions(JsonNode values, String text, String textPath, String at, Context context, List<String> builtin) {
        for (String key : Js.keys(values)) {
            ValueType valueType = value(values.get(key), Js.pointer(at + "/values", key), context, null);
            // A bounded array of scalars is listed as its items joined by ", " (the faces of a roll).
            ValueType item = valueType instanceof ArrayType array ? array.element() : valueType;
            if (!(item instanceof Scalar scalar) || !List.of("number", "string", "boolean").contains(scalar.name()))
                throw reject(Js.pointer(at + "/values", key), "type", "Report substitutions must be scalar values or arrays of scalar values");
        }
        for (String name : TextTemplates.placeholders(text))
            if (!values.has(name) && !builtin.contains(name)) throw reject(textPath, "text", "Missing report value \"{" + name + "}\"");
    }

    @Override
    public ValueType value(JsonNode value, String path, Context context, ValueType expected) {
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

    @Override
    public void resource(JsonNode ref, String path, Context context) {
        if (ref.has("expr")) value(ref, path, context, RESOURCE);
        else if (ref.has("resource") && !context.declared().resources.contains(text(ref, "resource")))
            throw reject(path + "/resource", "reference", "Undeclared source resource \"" + text(ref, "resource")
                    + "\"; cross-source resources require an explicit binding");
        else if (ref.has("resource") && context.declared().bindings.containsKey(text(ref, "resource"))
                && "read".equals(context.declared().bindings.get(text(ref, "resource")).access()))
            throw reject(path + "/resource", "resource", "Pool binding \"" + text(ref, "resource")
                    + "\" is read-only; bind it with access \"write\" to spend or change it");
    }

    @Override
    public void dice(JsonNode dice, String path, Context context) {
        value(dice.get("count"), path + "/count", context, NUMBER);
        value(dice.get("sides"), path + "/sides", context, NUMBER);
        if (present(dice, "bonus")) value(dice.get("bonus"), path + "/bonus", context, NUMBER);
    }

    @Override
    public void arguments(JsonNode args, Map<String, ValueType> parameters, String path, Context context) {
        parameters.forEach((key, type) -> {
            if (!args.has(key) && !(type instanceof OptionalType)) throw reject(Js.pointer(path, key), "argument", "Missing argument \"" + key + "\"");
        });
        for (String key : Js.keys(args)) {
            if (!parameters.containsKey(key)) throw reject(Js.pointer(path, key), "argument", "Unknown argument \"" + key + "\"");
            value(args.get(key), Js.pointer(path, key), context, parameters.get(key));
        }
    }

    @Override
    public double bounds(JsonNode step, String path, Context context, Double limit, String message) {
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

    @Override
    public void templateContext(String id, JsonNode trigger, String path, Boolean inventory) {
        String key = id + ":" + (trigger == null ? "template" : type(trigger)) + ":"
                + (trigger != null && "roll".equals(type(trigger)) ? text(trigger, "phase") : "") + ":"
                + (trigger != null && "event".equals(type(trigger)) ? text(trigger, "event") : "") + ":"
                + (inventory == null ? "undefined" : inventory);
        if (!templateContexts.add(key)) return;
        Located template = templates.get(id);
        if (template != null) visitTemplate(list(template.value(), "steps"), trigger, path, inventory);
    }

    private void visitTemplate(List<JsonNode> steps, JsonNode trigger, String path, Boolean inventory) {
        boolean afterRoll = trigger != null && "roll".equals(type(trigger)) && "after".equals(text(trigger, "phase"));
        for (JsonNode step : steps) {
            allowed(step, trigger, path, inventory);
            if (afterRoll && (List.of("rollOutcome", "rollModifier").contains(type(step))
                        || "dualityDice".equals(type(step)) && !"repeat".equals(text(step, "operation"))))
                throw reject(path, "context", type(step) + " changes the roll in chat, which the host applies only from a rule's own steps, not from a template");
            if (afterRoll && "repostRoll".equals(type(step)))
                throw reject(path, "context", "repostRoll posts the roll in chat again, which the host does only from a rule's own steps, not from a template");
            if (afterRoll && "editDice".equals(type(step)) && PARAMS.matcher(step.path("roll").path("expr").asText("")).find())
                throw reject(path, "context", "editDice of a roll passed into a template can change the roll in chat, which the host applies only from a rule's own steps");
            if ("call".equals(type(step))) templateContext(text(step, "template"), trigger, path, inventory);
            nested(step).forEach(children -> visitTemplate(children, trigger, path, inventory));
        }
    }

    /** Checks each step where it stands, through its check in {@link StepChecks}, then its {@code as} binding and required texts. */
    @Override
    public void steps(List<JsonNode> steps, String path, Context context, boolean topLevel) {
        for (int i = 0; i < steps.size(); i++) {
            JsonNode step = steps.get(i);
            String at = Js.pointer(path, i);
            allowed(step, context.trigger(), at, context.inventory());
            ValueType output = StepChecks.of(type(step)).check(this, step, at, context, new StepPlace(topLevel, steps, i));
            if (Js.truthy(step.get("as"))) {
                if (output == null) throw reject(at + "/as", "output", "This operation does not return a value");
                Scope.bind(text(step, "as"), output, at + "/as", context, "results");
            }
            // The step's player-visible texts are explicit (checked last, so its other problems are named first).
            String missing = RequiredTexts.missingStepTexts(step).stream().findFirst().orElse(null);
            if (missing != null) throw reject(at + "/" + missing.replace('.', '/'), "texts", RequiredTexts.missingStepTextMessage(missing));
        }
    }
}
