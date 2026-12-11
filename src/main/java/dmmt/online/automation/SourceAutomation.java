package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The one accessor through which Online Play host code reads a source's automation.
 *
 * <p>Host code first chooses which copy of a source's automation it reads: a sheet-scope read (stat totals, save checks)
 * reads the copy stored on the sheet row, effect instance or borrowed card ({@link #of}); an action-scope read that looks the
 * source up in the catalog by its usage key and name prefers the catalog copy and keeps the stored copy only for a source
 * the catalog does not index ({@link #resolve}).
 *
 * <p>The host runs only v2 automation (an object with {@code rules}). Any other non-empty automation object is a leftover
 * version-1 source: it exposes nothing but the problem it reports ({@link #isLegacy}, {@link #legacyProblem}) and is never
 * interpreted or converted. v2 sources expose their automation only after it has been validated against the schema for the
 * source's catalog category ({@link #validate}, {@link #v2}), as rules, declarations and helpers: rules by trigger type,
 * top-level steps of a type, declared resources, counters, state and mode groups, and expression evaluation through
 * {@link HostEvaluator} in a {@link HostEnv} built with the session's disabled-actor set.
 */
public final class SourceAutomation {
    /** Which automation model a source uses. {@code NONE}: the source has no automation object. */
    public enum Version { NONE, V1, V2 }

    /** Which copy the view was read from. */
    public enum Origin {
        /** The copy stored on the sheet (row, effect instance or borrowed card). */
        STORED,
        /** The catalog's copy, found by the source's name. */
        CATALOG
    }

    private final JsonNode automation;
    private final Version version;
    private final Origin origin;

    private SourceAutomation(JsonNode automation, Origin origin) {
        this.automation = automation;
        this.origin = origin;
        this.version = automation == null || !automation.isObject() ? Version.NONE
                : CatalogSources.isV2(automation) ? Version.V2 : Version.V1;
    }

    /** The stored copy as it is: a row's or effect instance's {@code automation} (null or a missing node when it has none). */
    public static SourceAutomation of(JsonNode stored) {
        return new SourceAutomation(stored == null || stored.isMissingNode() ? null : stored, Origin.STORED);
    }

    /**
     * The copy an action-scope host read uses: the catalog copy when the catalog indexes the source's name (whatever its
     * version, so a stale copy stored on the sheet never wins over the catalog's), else the stored
     * copy. {@code catalogCopy} is the catalog lookup's result, or null when the catalog has no source of that name;
     * how an unreadable catalog is handled is the caller's decision, since this method only sees the lookup's result.
     * On the host pass {@code catalogAutomation(key, name, null)}: a non-null fallback there would make the stored
     * copy look like the catalog's ({@link #origin()} {@code CATALOG}).
     */
    public static SourceAutomation resolve(JsonNode catalogCopy, JsonNode stored) {
        if (catalogCopy != null && !catalogCopy.isMissingNode() && !catalogCopy.isNull())
            return new SourceAutomation(catalogCopy, Origin.CATALOG);
        return of(stored);
    }

    public Version version() { return version; }

    public Origin origin() { return origin; }

    public boolean isV1() { return version == Version.V1; }

    public boolean isV2() { return version == Version.V2; }

    /**
     * Whether this is a leftover version-1 source that says anything (an object without {@code rules} and with at least one
     * field). Such a source fails visibly ({@link #legacyProblem}); it is never interpreted or skipped silently. An empty object
     * carries no automation.
     */
    public boolean isLegacy() {
        return version == Version.V1 && !automation.isEmpty();
    }

    /** The problem a leftover version-1 source reports: the host never converts it, so its automation must be rewritten. */
    public static String legacyProblem(String name) {
        return (name == null || name.isBlank() ? "A source" : name) + " still uses version-1 automation, which this host no longer runs."
                + " Rewrite its automation as automation v2 (edit its catalog entry, or remove and re-add it on the sheet).";
    }

    /** Throws {@link IllegalArgumentException} with {@link #legacyProblem} when this is a leftover version-1 source ({@link #isLegacy}). */
    public SourceAutomation requireCurrent(String name) {
        if (isLegacy()) throw new IllegalArgumentException(legacyProblem(name));
        return this;
    }

    /** The raw automation object of either version, or null for {@code NONE}; for identity keys and diagnostics only. */
    public JsonNode raw() {
        return automation;
    }

    /** A v2 source's schema validation: the validated view, or the problem that keeps it from running. */
    public record Validation(V2 automation, String problem) {
        public boolean valid() { return problem == null; }
    }

    /**
     * Validates a v2 source as a single entry of a {@code category} catalog ({@code validationProblem} in dispatch.ts).
     * The problem lists up to five diagnostics as {@code <path in the automation>: <message>}.
     */
    public Validation validate(String category, String name) {
        return validate(category, name, Map.of());
    }

    /**
     * Validates a held effect instance's v2 automation with its saved bindings typed as {@code params}
     * ({@code validationProblem} in dispatch.ts with {@code ValidationOptions.params}); see {@link #paramTypes}.
     */
    public Validation validate(String category, String name, Map<String, String> params) {
        if (version != Version.V2) throw new IllegalStateException("Not a v2 automation source (" + version + ")");
        // The result depends only on these inputs, so equal sources share one check: a sheet read or save would otherwise
        // re-validate every source on the sheet, under the session lock.
        String key = category + '\u0000' + name + '\u0000' + params + '\u0000' + automation;
        String known;
        synchronized (VALIDATIONS) {
            known = VALIDATIONS.get(key);
        }
        if (known != null) return known.isEmpty() ? new Validation(new V2(automation), null) : new Validation(null, known);
        Validation checked = check(category, name, params);
        synchronized (VALIDATIONS) {
            VALIDATIONS.put(key, checked.valid() ? "" : checked.problem());
        }
        return checked;
    }

    /** Most validation results {@link #validate} keeps (the least recently used goes first). */
    static final int VALIDATION_CACHE_SIZE = 4096;

    // Validation key (category, name, params and the automation's JSON) to its problem, or "" when valid. Guarded by itself.
    private static final Map<String, String> VALIDATIONS = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > VALIDATION_CACHE_SIZE;
        }
    };

    private Validation check(String category, String name, Map<String, String> params) {
        ObjectNode catalog = JsonNodeFactory.instance.objectNode();
        catalog.put("format", "dmmap-daggerheart").put("version", 2).put("category", category);
        ObjectNode entry = catalog.putArray("entries").addObject();
        entry.put("id", "source").put("name", name == null || name.isEmpty() ? "source" : name).set("automation", automation);
        try {
            CatalogSources.validate(catalog, params.isEmpty() ? CatalogSources.Options.NONE
                    : new CatalogSources.Options(null, List.of(), null, params));
        } catch (CatalogValidationException e) {
            List<Diagnostic> diagnostics = e.diagnostics();
            List<String> parts = new ArrayList<>();
            for (Diagnostic diagnostic : diagnostics.subList(0, Math.min(5, diagnostics.size()))) {
                String path = diagnostic.path().replaceFirst("^/entries/0/automation", "");
                parts.add((path.isEmpty() ? "/" : path) + ": " + diagnostic.message());
            }
            return new Validation(null, String.join("; ", parts)
                    + (diagnostics.size() > 5 ? " (and " + (diagnostics.size() - 5) + " more)" : ""));
        }
        return new Validation(new V2(automation), null);
    }

    /**
     * The scalar types of an effect instance's saved bindings ({@code params}: finite numbers, booleans and strings;
     * anything else is ignored, as {@code effectParams} in dispatch.ts), by name. Empty for null or an instance without them.
     */
    public static Map<String, String> paramTypes(JsonNode effect) {
        Map<String, String> types = new LinkedHashMap<>();
        JsonNode saved = effect == null ? null : effect.get("params");
        if (saved == null || !saved.isObject()) return types;
        for (var field : saved.properties()) {
            JsonNode value = field.getValue();
            if (value.isNumber() && Double.isFinite(value.doubleValue())) types.put(field.getKey(), "number");
            else if (value.isBoolean()) types.put(field.getKey(), "boolean");
            else if (value.isTextual()) types.put(field.getKey(), "string");
        }
        return types;
    }

    /** The validated v2 view; throws with the source's name and the validation problem when it is invalid. */
    public V2 v2(String category, String name) {
        return v2(category, name, Map.of());
    }

    /** {@link #v2(String, String)} for a held effect instance with typed saved bindings ({@link #paramTypes}). */
    public V2 v2(String category, String name, Map<String, String> params) {
        Validation validation = validate(category, name, params);
        if (!validation.valid())
            throw new IllegalArgumentException("The v2 automation of " + name + " is invalid: " + validation.problem());
        return validation.automation();
    }

    /**
     * Mirrors {@code isRollRewardRule} in validate.ts: an automatic after-roll rule for the roller's own roll, with no claims,
     * or presentation, whose steps are all {@code rollReward}. Its amounts are added to the roll's one reward claim;
     * it never runs as a trigger. {@code label}, {@code description} and {@code texts} are display data and never
     * change the classification.
     */
    public static boolean isRollRewardRule(JsonNode rule) {
        JsonNode trigger = rule.path("trigger");
        if (!"roll".equals(trigger.path("type").asText(null)) || !"after".equals(trigger.path("phase").asText(null))
                || !"automatic".equals(trigger.path("activation").asText(null))) return false;
        if (trigger.has("audience") && !"self".equals(trigger.path("audience").asText(null))) return false;
        for (String field : List.of("repeatable", "group", "groupScope")) if (trigger.has(field)) return false;
        if (rule.has("presentation")) return false;
        JsonNode steps = rule.path("steps");
        if (!steps.isArray() || steps.isEmpty()) return false;
        for (JsonNode step : steps) if (!"rollReward".equals(step.path("type").asText(null)) || isInstead(step)) return false;
        return true;
    }

    /**
     * Whether a rule is a passive roll modifier ({@code isPassiveRollModifier} in validate.ts): an automatic before-roll rule without
     * {@code presentation} whose steps are all {@code rollModifier}. The sheet folds it into the roll's bonus instead of listing it as
     * an option row; its breakdown line is its {@code texts.applied}.
     */
    public static boolean isPassiveRollModifier(JsonNode rule) {
        JsonNode trigger = rule.path("trigger");
        if (!"roll".equals(trigger.path("type").asText(null)) || !"before".equals(trigger.path("phase").asText(null))
                || !"automatic".equals(trigger.path("activation").asText(null)) || rule.has("presentation")) return false;
        JsonNode steps = rule.path("steps");
        if (!steps.isArray() || steps.isEmpty()) return false;
        for (JsonNode step : steps) if (!"rollModifier".equals(step.path("type").asText(null))) return false;
        return true;
    }

    /** Whether a step is a {@code rollReward} marked {@code instead: true}. */
    public static boolean isInstead(JsonNode step) {
        return step.path("instead").isBoolean() && step.path("instead").booleanValue();
    }

    /**
     * Mirrors {@code isInsteadRewardRule} in validate.ts: an alternative roll reward: an optional after-roll rule for the roller's
     * own roll (audience self, not repeatable) with exactly one top-level {@code rollReward {instead: true}} step without amounts and
     * at least one other step. Running it closes the roll's one reward claim in the run's transaction.
     */
    public static boolean isInsteadRewardRule(JsonNode rule) {
        JsonNode trigger = rule.path("trigger");
        if (!"roll".equals(trigger.path("type").asText(null)) || !"after".equals(trigger.path("phase").asText(null))
                || !"optional".equals(trigger.path("activation").asText(null))) return false;
        if (trigger.has("audience") && !"self".equals(trigger.path("audience").asText(null))) return false;
        if (trigger.has("repeatable")) return false;
        JsonNode steps = rule.path("steps");
        if (!steps.isArray() || steps.size() < 2) return false;
        int rewards = 0;
        for (JsonNode step : steps) {
            if (!"rollReward".equals(step.path("type").asText(null))) continue;
            rewards++;
            if (!isInstead(step) || step.has("hope") || step.has("stress")) return false;
        }
        return rewards == 1;
    }

    /**
     * Mirrors {@code isHostWatch} in lifecycle.ts: a watch rule the host applies itself, from
     * {@code HostEffectLifecycle.afterChange}: every step is an {@code applyEffect} without {@code target} or effect
     * {@code bindings}, or a {@code removeEffect} of a key without {@code target} (not {@code self}). The browser runs
     * every other watch rule.
     */
    public static boolean isHostWatch(JsonNode rule) {
        if (!"watch".equals(rule.path("trigger").path("type").asText(null))) return false;
        JsonNode steps = rule.path("steps");
        if (!steps.isArray() || steps.isEmpty()) return false;
        for (JsonNode step : steps) {
            String type = step.path("type").asText("");
            if (step.has("target")) return false;
            if ("applyEffect".equals(type)) {
                if (!step.path("effect").isObject() || step.path("effect").has("bindings") || step.path("effect").path("lockedHp").isObject()) return false;
            } else if ("removeEffect".equals(type)) {
                // An effect ending itself is run by the browser (the host's watch removes effects of a key).
                if (step.has("self")) return false;
            } else if (!isLiteralTrackChange(step)) return false;
        }
        return true;
    }

    /**
     * Mirrors {@code isLiteralTrackChange} in lifecycle.ts: a {@code change} a host-applied watch rule may make: a core track of
     * the holder ({@code hp}, {@code stress} or {@code armor} marks: mark, clear, set; Hope: gain, clear, set) by a literal whole
     * amount, without {@code target} or {@code as}.
     */
    public static boolean isLiteralTrackChange(JsonNode step) {
        if (!"change".equals(step.path("type").asText(null)) || step.has("target") || step.has("as")) return false;
        JsonNode amount = step.get("amount");
        if (amount == null || !amount.isNumber() || amount.doubleValue() < 0 || amount.doubleValue() != Math.rint(amount.doubleValue())
                || amount.doubleValue() > Integer.MAX_VALUE) return false;
        String track = step.path("resource").path("track").asText(null);
        String operation = step.path("operation").asText("");
        if ("hope".equals(track)) return Set.of("gain", "clear", "set").contains(operation);
        return Set.of("hp", "stress", "armor").contains(track) && Set.of("mark", "clear", "set").contains(operation);
    }

    /** One rule of a v2 source, with its JSON Pointer inside the automation ({@code /rules/<index>}). */
    public record Rule(int index, JsonNode node) {
        public String path() { return "/rules/" + index; }

        public String id() { return node.path("id").asText(); }

        public String triggerType() { return node.path("trigger").path("type").asText(null); }

        /** The rule's condition, or null when it has none (it always applies). */
        public JsonNode condition() { return node.get("condition"); }

        public JsonNode steps() { return node.get("steps"); }
    }

    /** One step with its JSON Pointer inside the automation. */
    public record Step(String path, JsonNode node) {
        public String type() { return node.path("type").asText(""); }
    }

    /** A declaration step ({@code resource}, {@code bindPool}, {@code counter}, {@code state}) by ID. */
    public record Declaration(String id, Step step) {
        /** The pool a {@code resource} step shares or a {@code bindPool} step binds, or null. */
        public String pool() { return step.node().path("pool").isTextual() ? step.node().path("pool").textValue() : null; }
    }

    /**
     * Declared slots: top-level {@code resource}/{@code counter}/{@code state} steps of unconditional passive rules,
     * in rule and step order, and the mode groups any rule sets with {@code setMode} at any depth. {@code bindings} are
     * the pool bindings ({@code bindPool}), which are local resource IDs without a slot of their own.
     */
    public record Declarations(List<Declaration> resources, List<Declaration> bindings, List<Declaration> counters,
                               List<Declaration> states, Set<String> modeGroups) { }

    /** A validated v2 source. Obtain it through {@link SourceAutomation#v2} or {@link SourceAutomation#validate}. */
    public static final class V2 {
        private final JsonNode automation;
        private List<Rule> rules;
        private Declarations declarations;

        private V2(JsonNode automation) {
            this.automation = automation;
        }

        /** The validated automation object, for identity keys; read it through the methods below. */
        public JsonNode raw() { return automation; }

        public List<Rule> rules() {
            if (rules == null) {
                List<Rule> out = new ArrayList<>();
                JsonNode nodes = automation.get("rules");
                for (int i = 0; i < nodes.size(); i++) out.add(new Rule(i, nodes.get(i)));
                rules = List.copyOf(out);
            }
            return rules;
        }

        /** The rules with this trigger type ({@code passive}, {@code action}, {@code roll}...), in source order. */
        public List<Rule> rules(String triggerType) {
            List<Rule> out = new ArrayList<>();
            for (Rule rule : rules()) if (Objects.equals(triggerType, rule.triggerType())) out.add(rule);
            return out;
        }

        /** The top-level steps of this type in the rules with this trigger type, in source order. */
        public List<Step> steps(String triggerType, String stepType) {
            List<Step> out = new ArrayList<>();
            for (Rule rule : rules(triggerType)) {
                JsonNode steps = rule.steps();
                for (int i = 0; i < steps.size(); i++)
                    if (stepType.equals(steps.get(i).path("type").asText(null)))
                        out.add(new Step(rule.path() + "/steps/" + i, steps.get(i)));
            }
            return out;
        }

        public Declarations declarations() {
            if (declarations != null) return declarations;
            List<Declaration> resources = new ArrayList<>();
            List<Declaration> bindings = new ArrayList<>();
            List<Declaration> counters = new ArrayList<>();
            List<Declaration> states = new ArrayList<>();
            Set<String> modes = new LinkedHashSet<>();
            for (Rule rule : rules()) {
                if ("passive".equals(rule.triggerType()) && rule.condition() == null) {
                    JsonNode steps = rule.node().path("steps");
                    for (int j = 0; j < steps.size(); j++) {
                        JsonNode step = steps.get(j);
                        Declaration declaration = new Declaration(step.path("id").asText(),
                                new Step(rule.path() + "/steps/" + j, step));
                        switch (step.path("type").asText("")) {
                            case "resource" -> resources.add(declaration);
                            case "bindPool" -> bindings.add(declaration);
                            case "counter" -> counters.add(declaration);
                            case "state" -> states.add(declaration);
                            default -> { }
                        }
                    }
                }
                modeGroups(rule.node().path("steps"), modes);
            }
            declarations = new Declarations(List.copyOf(resources), List.copyOf(bindings), List.copyOf(counters), List.copyOf(states),
                    Collections.unmodifiableSet(modes));
            return declarations;
        }

        /** The declared resources ({@link #declarations()}), in declaration order. */
        public List<Declaration> resources() { return declarations().resources(); }

        /**
         * Mirrors {@code counterMaxima} in runtime.ts: the highest {@code max} of the {@code counterMax} steps directly in this
         * source's unconditional passive rules that name the usage key {@code source} and the counter {@code counter}, or 0.
         */
        public int counterMaximum(String source, String counter) {
            int max = 0;
            for (Rule rule : rules("passive")) {
                if (rule.condition() != null) continue;
                for (JsonNode step : rule.steps())
                    if ("counterMax".equals(step.path("type").asText(null)) && source.equals(step.path("source").asText(null))
                            && counter.equals(step.path("counter").asText(null)))
                        max = Math.max(max, step.path("max").asInt(0));
            }
            return max;
        }

        private static void modeGroups(JsonNode steps, Set<String> modes) {
            if (!steps.isArray()) return;
            for (JsonNode step : steps) {
                if ("setMode".equals(step.path("type").asText(null))) modes.add(step.path("group").asText());
                for (JsonNode nested : nestedSteps(step)) if (nested != null) modeGroups(nested, modes);
            }
        }
    }

    /**
     * The nested step lists of a {@code branch} ({@code then}, then {@code else} or an empty list), {@code forEach}
     * ({@code steps}) or {@code table} (each outcome's {@code steps} or an empty list); none for other steps. An entry
     * is null where a malformed step lacks the list.
     */
    public static List<JsonNode> nestedSteps(JsonNode step) {
        List<JsonNode> out = new ArrayList<>();
        switch (step.path("type").asText("")) {
            case "branch" -> {
                out.add(step.get("then"));
                out.add(step.has("else") ? step.get("else") : JsonNodeFactory.instance.arrayNode());
            }
            case "forEach" -> out.add(step.get("steps"));
            case "table" -> {
                for (JsonNode outcome : step.path("outcomes"))
                    out.add(outcome.has("steps") ? outcome.get("steps") : JsonNodeFactory.instance.arrayNode());
            }
            default -> { }
        }
        return out;
    }

    // ---- evaluation ----

    /**
     * A sheet environment for evaluating a v2 source's expressions on the host ({@link HostEnv#forSheet}).
     * {@code disabledActors} is the session's disabled actor IDs (on the host, {@code CharacterSheetRules
     * .disabledActors(campaign)}); it is required, because an empty set would count automation from disabled actors.
     * {@code roots} supplies the other roots the expression may read ({@code source}, {@code gm}, {@code params}...).
     */
    public static HostEnv environment(JsonNode sheet, String actorId, HostActor.Stats stats, Set<String> disabledActors,
                                      Map<String, ?> roots) {
        return HostEnv.forSheet(sheet, actorId, stats, disabledActors, roots);
    }

    /**
     * Evaluates a step value or condition ({@code {expr}} or a literal) in the host subset. Failures, including
     * expressions outside the subset ({@code unsupported}), throw {@link EvaluationException}; report them with the
     * step's path rather than substituting a value.
     */
    public static Object evaluate(JsonNode value, HostEnv env) {
        return HostEvaluator.evaluateValue(value, env);
    }

    /** Whether a rule applies: true without a condition, else its condition, which must be a boolean. */
    public static boolean applies(Rule rule, HostEnv env) {
        JsonNode condition = rule.condition();
        return condition == null || HostEvaluator.bool(evaluate(condition, env), "Value");
    }
}
