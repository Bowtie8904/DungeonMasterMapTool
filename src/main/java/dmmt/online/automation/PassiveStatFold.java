package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.TextCatalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * Host fold of v2 passive {@code modify}/{@code grant} operations into derived stat totals (task P3), at parity with
 * the browser's O1 fold: {@code namedSources}/{@code sourceStats} in engine.ts choose the active sources,
 * {@code sheetSources}/{@code passiveFoldSession} in dispatch.ts map them to runnable source instances and detect
 * cycles, and {@code collectPassiveStats} in runtime.ts evaluates the requested stats' steps. Expressions run in the
 * host subset ({@link HostEvaluator}); an expression outside it fails that source with code {@code unsupported}.
 *
 * <p>One instance is one fold session over an unchanged sheet: results are memoized per stat set, so create a new
 * instance after any sheet change. Task M3: an active source still in v1 form (and a v1 effect instance's {@code modifiers}) is not
 * read: it contributes nothing and carries the problem {@link SourceAutomation#legacyProblem}, for every stat.
 *
 * <p>A source that cannot be evaluated (a cycle, an evaluation failure, a non-integer value, no instance ID, invalid
 * automation or saved state, or a replacement weapon carried on an effect) contributes nothing and carries a problem
 * message equal to the browser's breakdown problem row.
 */
public final class PassiveStatFold {
    public static final int MAX_EXPANDED_STEPS = 10000;
    public static final int MAX_WORKFLOW_DEPTH = 32;

    /** One active v2 source's contribution to a stat set, labelled as in the browser breakdown. */
    public record Contribution(String label, double value, String problem) { }

    private record Value(double value, String problem) { }

    /** An active source in the browser's {@code namedSources} order; only v2 automations are kept. */
    private record Named(String label, JsonNode automation) { }

    /** {@code RuntimeSource}; {@code v2} is the validated automation read through {@link SourceAutomation}. */
    private record Source(String key, String kind, String id, String name, String category, SourceAutomation.V2 v2,
                          boolean inventory, Map<String, Object> params, String poolScope, int poolOrder, String applier) {
        /** Whether this source is active and so can define a shared pool. */
        boolean active() { return poolOrder >= 0; }
        JsonNode automation() { return v2.raw(); }
    }

    /**
     * Task Z1 ({@code sourcePoolKey} in runtime.ts): the key of the holder's mirror of pool {@code pool} of the character
     * {@code actor} (a {@code bindPool {actor: "source"}} binding of an effect that character applied).
     */
    public static String sourcePoolKey(String actor, String pool) {
        return "source:" + actor + ":" + pool;
    }

    /** Task Z1: whether a resources-map key is a mirror of another character's pool. */
    public static boolean isSourcePoolKey(String key) {
        return key.startsWith("source:");
    }

    /** Task Z1: the applier of an effect instance (its {@code sourceActorId}), whose pool its source bindings mirror, or null. */
    private static String applier(String kind, JsonNode effect) {
        if (!"effect".equals(kind) || effect == null) return null;
        JsonNode actor = effect.get("sourceActorId");
        return actor != null && actor.isTextual() && !actor.textValue().isEmpty() ? actor.textValue() : null;
    }

    /**
     * Task Z1 ({@code resolvePool} in runtime.ts): the key a binding of {@code from} reaches: the mirror of the applying character's
     * pool for an effect's {@code actor: "source"} binding, else the pool's key ({@link #poolKey}).
     */
    private String bindingKey(Source from, JsonNode step) {
        String pool = step.path("pool").asText();
        if ("source".equals(step.path("actor").asText(null)) && from.applier() != null) return sourcePoolKey(from.applier(), pool);
        return poolKey(from, pool);
    }

    /**
     * Task Z1: where the pool {@code pool} that the source {@code sourceKey} (an instance key) applied an effect with is stored on this
     * sheet ({@link #poolKey}, so a Copycat borrowed card's namespace applies), whether the character still holds that source as a
     * runnable v2 source (active or not, as v1's linked pools ignored a vaulted card), and the pool's value: the stored number, else
     * its defining source's declared initial value (as {@code poolValue} reads it), else 0. A source that is gone or cannot run is
     * not held and keeps the pool ID as its key.
     */
    public record SourcePool(String key, boolean held, double value) { }

    public SourcePool sourcePool(String sourceKey, String pool) {
        for (Source source : prepare().ordered) {
            if (!source.key().equals(sourceKey)) continue;
            String key = poolKey(source, pool);
            JsonNode stored = sheet.path("resources").get(key);
            if (stored != null && stored.isNumber()) return new SourcePool(key, true, stored.doubleValue());
            Definition definition = definition(key);
            double value = 0;
            if (definition != null) {
                try {
                    value = new Exec(definition.source()).initialValue(definition.id());
                } catch (Failure | EvaluationException error) {
                    value = 0;
                }
            }
            return new SourcePool(key, true, value);
        }
        return new SourcePool(pool, false, 0);
    }

    /** {@code prefix} is the legacy resource ID prefix of a Copycat borrowed card and its spells (also its pool namespace). */
    private record Instance(String key, String kind, String name, JsonNode automation, JsonNode effect, String prefix) {
        Instance(String key, String kind, String name, JsonNode automation, JsonNode effect) {
            this(key, kind, name, automation, effect, "");
        }
    }

    private static final Map<String, String> KIND_CATEGORY = Map.ofEntries(
            Map.entry("feature", "classes"), Map.entry("heritage", "ancestries"), Map.entry("card", "domain-cards"),
            Map.entry("spell", "domain-cards"), Map.entry("borrowed", "domain-cards"), Map.entry("weapon", "weapons"),
            Map.entry("armor", "armor"), Map.entry("item", "items"), Map.entry("training", "classes"),
            Map.entry("effect", "classes"), Map.entry("effectFeature", "classes"));
    private static final List<String> CATEGORIES = List.of("classes", "subclasses", "domain-cards", "ancestries",
            "communities", "weapons", "armor", "items", "consumables", "transformations", "adversaries", "environments");
    private static final List<String> ROW_FIELDS = List.of("features", "heritage", "loadout", "vault", "activeWeapons",
            "carriedWeapons", "activeArmor", "carriedArmor", "inventory");
    private static final Set<String> PASSIVE_ONLY = Set.of("resource", "bindPool", "counter", "state", "modify", "experienceRefund",
            "damageRules", "weaponProfile", "generatedWeapon", "weaponRestriction", "reloading", "attach", "restConfig", "deathMove", "tokenLight", "tokenMovement",
            "counterMax", "helpDie", "helpExperiences", "helpEvasion");
    private static final Set<String> PASSIVE_STEPS;

    static {
        Set<String> steps = new HashSet<>(PASSIVE_ONLY);
        steps.addAll(List.of("grant", "let", "branch", "forEach", "call"));
        PASSIVE_STEPS = Set.copyOf(steps);
    }

    private final JsonNode sheet;
    private final double fear;
    private final Set<String> disabledActors;
    private final HostActor.Stats stats;

    private final List<FoldFrame> stack = new ArrayList<>();
    private final Map<String, FoldResult> memo = new HashMap<>();
    private Setup setup;
    private List<Named> named;
    /** Task M3: the labels of the active sources still in v1 form, set with {@link #named}. */
    private List<String> legacy = List.of();
    private HostActor actor;
    private SheetQueries queries;
    private HostValues.Fields character;
    private final Map<JsonNode, SourceAutomation.Validation> validation = new IdentityHashMap<>();

    /**
     * @param fear           the GM's current Fear ({@code gm.fear})
     * @param disabledActors the session's disabled actor IDs, the same set the browser passes to
     *                       {@code setDisabledCopycatSources}; required
     * @param stats          the derived totals {@code actor.stats} reads, computed lazily by the caller (which folds
     *                       them through this same instance, so cycles are detected)
     */
    public PassiveStatFold(JsonNode sheet, double fear, Set<String> disabledActors, HostActor.Stats stats) {
        if (disabledActors == null) throw new NullPointerException("disabledActors is required (the session's disabled actor IDs)");
        this.sheet = sheet;
        this.fear = fear;
        this.disabledActors = Set.copyOf(disabledActors);
        this.stats = stats;
    }

    /** Sum of the active v2 sources' contributions to {@code stats} (v2 stat names), problems counting 0. */
    public double total(List<String> stats) {
        double total = 0;
        for (Contribution contribution : contributions(stats)) total += contribution.value();
        return total;
    }

    /**
     * Each active v2 source's contribution to {@code stats} in sheet order ({@code sourceStats}), then (task M3) a problem
     * contribution for each active source still in v1 form.
     */
    public List<Contribution> contributions(List<String> stats) {
        List<Named> sources = activeV2();
        List<Contribution> out = new ArrayList<>();
        if (!sources.isEmpty()) {
            List<JsonNode> automations = new ArrayList<>();
            for (Named source : sources) automations.add(source.automation());
            Map<JsonNode, Value> values = values(automations, stats);
            for (Named source : sources) {
                Value value = values.get(source.automation());
                out.add(new Contribution(source.label(), value.value(), value.problem()));
            }
        }
        for (String label : legacy) out.add(new Contribution(label, 0, SourceAutomation.legacyProblem(label)));
        return out;
    }

    /** Contributions to {@code stats} that could not be evaluated ({@code statProblems}). */
    public List<Contribution> problems(List<String> stats) {
        List<Contribution> out = new ArrayList<>();
        for (Contribution contribution : contributions(stats)) if (contribution.problem() != null) out.add(contribution);
        return out;
    }

    // ---- host pool writes (task N2) ----

    /**
     * What the host may write to a shared pool key: its current value (the stored number, else the defining source's
     * initial value) and its capacity (the definition's maximum lowered by its group's remaining {@code groupMax} room;
     * {@code null} when uncapped).
     */
    public record PoolWrite(double current, Double capacity) { }

    /**
     * Checks that {@code key} (a pool ID, or a Copycat borrowed card's {@code Copycat/<card>/<pool>}) is a pool that the
     * workflow's runnable v2 source {@code runningSource} (its instance key) shares ({@code resource {pool}}) or, while it is
     * active, binds with write access, resolved with the
     * runtime's key rules, and that an active source defines it ({@code resolvePool}/{@code poolByKey} in runtime.ts).
     * Sources that cannot run (invalid automation or saved state, unusable saved values) count for nothing.
     *
     * @throws IllegalArgumentException naming why the key cannot be written
     */
    public PoolWrite poolWrite(String key, String runningSource) {
        Setup prepared = prepare();
        boolean writable = false;
        for (Source source : prepared.ordered) {
            // Only the workflow's own source writes: through its own shared resource, or (while it is active) through a
            // write binding.
            if (!source.key().equals(runningSource)) continue;
            for (SourceAutomation.Declaration resource : source.v2().declarations().resources())
                if (resource.pool() != null && poolKey(source, resource.pool()).equals(key)) writable = true;
            if (source.active())
                for (SourceAutomation.Declaration binding : source.v2().declarations().bindings())
                    if ("write".equals(binding.step().node().path("access").asText()) && bindingKey(source, binding.step().node()).equals(key))
                        writable = true;
        }
        if (!writable)
            throw new IllegalArgumentException("The workflow's v2 source does not share the pool \"" + key
                    + "\" or bind it with write access while active.");
        // Task Z1: the holder's mirror of the applying character's pool can only fall (the host applies the drop to that pool).
        if (isSourcePoolKey(key)) {
            JsonNode stored = sheet.path("resources").get(key);
            if (stored != null && !stored.isNull() && !(stored.isNumber() && Double.isFinite(stored.doubleValue())))
                throw new IllegalArgumentException("The saved value of \"" + key + "\" is not a number.");
            double current = stored == null || stored.isNull() ? 0 : stored.doubleValue();
            return new PoolWrite(current, current);
        }
        Definition definition = definition(key);
        if (definition == null)
            throw new IllegalArgumentException("Resource unavailable: no active v2 source shares the pool \"" + pool(key) + "\".");
        try {
            JsonNode stored = sheet.path("resources").get(key);
            double current;
            if (stored == null || stored.isNull()) current = new Exec(definition.source()).initialValue(definition.id());
            else if (stored.isNumber() && Double.isFinite(stored.doubleValue())) current = stored.doubleValue();
            else throw new IllegalArgumentException("The saved value of \"" + key + "\" is not a number.");
            Exec exec = new Exec(definition.source());
            Double capacity = exec.resourceMax(definition.id());
            JsonNode step = declarationsOf(definition.source()).resources().get(definition.id()).step();
            JsonNode group = step.get("group");
            if (group != null && group.isTextual() && step.has("groupMax")) {
                // v1 resourceGroupRoom: every other member of the group in the character's one resources map, each key once
                // (a pool shared by several sources is one member; the v2 definition gives its group), by its stored value,
                // absent counting 0. Task M3: v1 resource definitions are no longer read.
                Map<String, String> groups = new LinkedHashMap<>();
                for (String other : definedKeys()) {
                    Definition member = definition(other);
                    JsonNode memberGroup = declarationsOf(member.source()).resources().get(member.id()).step().get("group");
                    groups.put(other, memberGroup != null && memberGroup.isTextual() ? memberGroup.textValue() : null);
                }
                double others = 0;
                for (Map.Entry<String, String> member : groups.entrySet()) {
                    if (member.getKey().equals(key) || !group.textValue().equals(member.getValue())) continue;
                    JsonNode value = sheet.path("resources").get(member.getKey());
                    if (value != null && value.isNumber()) others += value.doubleValue();
                }
                double room = Math.max(0, exec.groupMax(definition.id()) - others);
                capacity = capacity == null ? room : Math.min(capacity, room);
            }
            return new PoolWrite(current, capacity);
        } catch (Failure | EvaluationException error) {
            throw new IllegalArgumentException("The shared pool \"" + key + "\" cannot be evaluated: " + error.getMessage());
        }
    }

    /**
     * Checks a {@code setState} write (task N2): {@code sourceKey} must be the workflow's own source {@code runningSource}
     * (an instance key), a runnable v2 source that declares {@code state}; {@code clear} needs an optional state, and a
     * value must have the declared type ({@code adapt} as for saved state). The same running-source shape as
     * {@link #poolWrite} lets a per-run source be passed later.
     *
     * @throws IllegalArgumentException naming why the write is refused
     */
    public void stateWrite(String sourceKey, String runningSource, String state, boolean clear, JsonNode value) {
        if (!sourceKey.equals(runningSource))
            throw new IllegalArgumentException("A workflow can only change the state of its own source.");
        Source source = null;
        for (Source candidate : prepare().ordered) if (candidate.key().equals(sourceKey)) { source = candidate; break; }
        if (source == null) throw new IllegalArgumentException("The workflow source is not a runnable automation v2 source.");
        Declaration declaration = declarationsOf(source).states().get(state);
        if (declaration == null) throw new IllegalArgumentException("The workflow source declares no state \"" + state + "\".");
        if (clear) {
            if (!Js.truthy(declaration.step().get("optional")))
                throw new IllegalArgumentException("Only an optional state can be cleared; \"" + state + "\" is not optional.");
            return;
        }
        try {
            adapt(HostValues.fromJson(value), declaration.step().get("valueType"), "State \"" + state + "\"");
        } catch (EvaluationException | IllegalArgumentException error) {
            throw new IllegalArgumentException("Invalid value for state \"" + state + "\": " + error.getMessage());
        }
    }

    /**
     * Task G3a: evaluates an effect lifecycle condition (an effect's {@code while} or an end condition's {@code when}) in
     * the scope of the effect's v2 source {@code sourceKey} ({@code effect:<id>}): its declared and bound resources, state,
     * {@code params}, {@code gm}, {@code character} and the sheet's actor, plus {@code event} for an end condition. An effect
     * without automation is evaluated with its {@code params} alone. Throws {@link EvaluationException} (or
     * {@link IllegalArgumentException} for a source that cannot run) instead of returning a value.
     */
    public boolean lifecycleCondition(String sourceKey, JsonNode effect, JsonNode condition, Map<String, Object> event) {
        Source source = null;
        for (Source candidate : prepare().ordered) if (candidate.key().equals(sourceKey)) source = candidate;
        if (source == null) {
            String problem = prepare().problems.get(sourceKey);
            if (problem != null) throw new IllegalArgumentException(problem);
            String name = effect.path("name").asText("");
            ObjectNode empty = JsonNodeFactory.instance.objectNode();
            empty.putArray("rules");
            source = new Source(sourceKey, "effect", name, name, "classes", SourceAutomation.of(empty).v2("classes", name.isBlank() ? "effect" : name),
                    false, effectParams(effect), "", -1, applier("effect", effect));
        }
        Exec exec = new Exec(source);
        exec.event = event;
        try {
            return exec.lifecycle(exec.frame(), condition, "");
        } catch (Failure failure) {
            throw new EvaluationException(failure.code, failure.detail);
        }
    }

    /**
     * Task G3a: the sheet keys of the shared pools whose declaring resource's {@code while} is false, for every active v2
     * source, in source order. A condition that cannot be evaluated adds {@code "<source name>: <problem>"} to
     * {@code problems} and leaves its pool alone.
     */
    public List<String> idlePools(List<String> problems) {
        List<String> keys = new ArrayList<>();
        for (Source source : prepare().ordered) {
            if (!source.active()) continue;
            for (SourceAutomation.Declaration resource : source.v2().declarations().resources()) {
                JsonNode condition = resource.step().node().get("while");
                if (condition == null || resource.pool() == null) continue;
                Exec exec = new Exec(source);
                try {
                    if (!exec.lifecycle(exec.frame(), condition, resource.step().path() + "/while")) {
                        String key = poolKey(source, resource.pool());
                        if (!keys.contains(key)) keys.add(key);
                    }
                } catch (Failure failure) {
                    problems.add(source.name() + ": resource \"" + resource.id() + "\" while condition: " + failure.detail);
                }
            }
        }
        return keys;
    }

    // ---- passive operations other than stats (task R2) ----

    /**
     * One passive operation of a step type other than a stat ({@code damageRules}, {@code weaponProfile}, {@code reloading}),
     * as {@code collectPassive} in runtime.ts emits it: the step's fields with every value evaluated in the source's scope
     * ({@code type} kept). {@code source} is the source instance key and {@code path} the step's JSON Pointer.
     */
    public record PassiveOperation(String source, String name, String kind, String path, ObjectNode operation) { }

    /**
     * Task R2: the passive operations of {@code stepType} of the runnable v2 sources that {@code sources} accepts (by instance
     * key and kind), in sheet and rule order, as {@code collectPassive} runs every passive rule: a rule whose condition is false
     * emits nothing, steps inside {@code branch}, {@code forEach} and {@code let} run as in the stat fold, and a rule that
     * fails (an evaluation error, a step that cannot run passively) emits nothing, as the browser drops it.
     */
    public List<PassiveOperation> passiveOperations(String stepType, java.util.function.BiPredicate<String, String> sources) {
        return passiveOperations(stepType, sources, false);
    }

    /**
     * Task K1: {@link #passiveOperations(String, java.util.function.BiPredicate)} of the active sources only (a vaulted card, a
     * carried weapon or an item without quantity declares nothing), as the browser reads the declarations of active sources.
     */
    public List<PassiveOperation> activePassiveOperations(String stepType) {
        return passiveOperations(stepType, (key, kind) -> true, true);
    }

    private List<PassiveOperation> passiveOperations(String stepType, java.util.function.BiPredicate<String, String> sources, boolean activeOnly) {
        List<PassiveOperation> out = new ArrayList<>();
        for (Source source : prepare().ordered) {
            if (activeOnly && !source.active()) continue;
            if (!sources.test(source.key(), source.kind())) continue;
            for (SourceAutomation.Rule rule : source.v2().rules("passive")) {
                Exec exec = new Exec(source);
                exec.collecting = stepType;
                try {
                    Frame frame = exec.frame();
                    JsonNode condition = rule.condition();
                    if (condition != null && !exec.bool(frame, condition, rule.path() + "/condition")) continue;
                    exec.steps(frame, rule.steps(), rule.path() + "/steps", Set.of());
                } catch (Failure | EvaluationException failed) {
                    continue;
                }
                for (Map.Entry<String, ObjectNode> operation : exec.collected)
                    out.add(new PassiveOperation(source.key(), source.name(), source.kind(), operation.getKey(), operation.getValue()));
            }
        }
        return out;
    }

    /**
     * Task G3h ({@code hasPool} in dispatch.ts, {@code groupMembers} in runtime.ts): every key of the character's resources map that
     * an active source defines, a v1 resource definition ({@code resourceDefinitions} in engine.ts) or an active runnable v2
     * source's shared pool.
     */
    public Set<String> poolKeys() {
        return new LinkedHashSet<>(definedKeys());
    }

    /** Task G3h: throws {@link IllegalArgumentException} with the reason unless {@code sourceKey} is a runnable v2 source here. */
    public void requireRunnable(String sourceKey) {
        for (Source candidate : prepare().ordered) if (candidate.key().equals(sourceKey)) return;
        String problem = prepare().problems.get(sourceKey);
        throw new IllegalArgumentException(problem != null ? problem : "The source " + sourceKey + " is not a runnable v2 source.");
    }

    /**
     * Task G3h: the sheet key ({@code resources} map) of the shared pool that the runnable v2 source {@code sourceKey} declares
     * ({@code resource {pool}}) or binds ({@code bindPool}) under the local resource ID {@code id} ({@code resolvePool} in
     * runtime.ts). Throws {@link IllegalArgumentException} when it is neither.
     */
    public String consequencePool(String sourceKey, String id) {
        requireRunnable(sourceKey);
        for (Source source : prepare().ordered) {
            if (!source.key().equals(sourceKey)) continue;
            for (SourceAutomation.Declaration resource : source.v2().declarations().resources())
                if (resource.id().equals(id) && resource.pool() != null) return poolKey(source, resource.pool());
            for (SourceAutomation.Declaration binding : source.v2().declarations().bindings())
                if (binding.id().equals(id)) return bindingKey(source, binding.step().node());
        }
        throw new IllegalArgumentException("\"" + id + "\" is not a shared pool of the effect");
    }

    /**
     * Task G3h: a host-applied watch rule ({@link SourceAutomation#isHostWatch}) of a runnable v2 source of this sheet. {@link #id}
     * identifies the rule across two states of the sheet (the source's instance key and the rule ID).
     */
    public record Watch(String sourceKey, String sourceName, SourceAutomation.Rule rule) {
        public String id() { return sourceKey + "#" + rule.id(); }
    }

    /** Task G3h: the host-applied watch rules of every runnable v2 source (active or not), in sheet and rule order. */
    public List<Watch> hostWatches() {
        List<Watch> out = new ArrayList<>();
        for (Source source : prepare().ordered)
            for (SourceAutomation.Rule rule : source.v2().rules("watch"))
                if (SourceAutomation.isHostWatch(rule.node())) out.add(new Watch(source.key(), source.name(), rule));
        return out;
    }

    /**
     * Task R2: throws {@link IllegalArgumentException} with the browser's problem text when the v2 automation object
     * {@code automation} (from this fold's sheet) is not a runnable source: no instance ID yet, invalid automation or saved
     * state, or a replacement weapon carried on an effect.
     */
    public void requireRunnable(JsonNode automation, String name) {
        if (prepare().byAutomation.containsKey(automation)) return;
        throw new IllegalArgumentException((name == null || name.isBlank() ? "A v2 source" : name) + ": " + unrunnable(automation));
    }

    /**
     * Task L2c ({@code ruleCondition} in runtime.ts): false for an inactive source, else the condition of {@code rule} (true when it has none) of the v2 automation
     * object {@code automation} of this fold's sheet, evaluated in its source's scope with {@code event} (a damage.after rule of a
     * loadout card). Throws {@link EvaluationException} (or {@link IllegalArgumentException} when the source cannot run here).
     */
    public boolean eventCondition(JsonNode automation, JsonNode rule, Map<String, Object> event) {
        Source source = prepare().byAutomation.get(automation);
        if (source == null) throw new IllegalArgumentException("This automation v2 source cannot run on this sheet.");
        // An inactive source applies no rule, as the browser's applyV2DamageRules skips it.
        if (!source.active()) return false;
        JsonNode condition = rule.get("condition");
        if (condition == null) return true;
        Exec exec = new Exec(source);
        exec.event = event;
        try {
            return exec.lifecycle(exec.frame(), condition, "");
        } catch (Failure failure) {
            throw new EvaluationException(failure.code, failure.detail);
        }
    }

    /** The runnable source instance key of the v2 automation object {@code automation} of this fold's sheet, or null. */
    public String sourceKey(JsonNode automation) {
        Source source = prepare().byAutomation.get(automation);
        return source == null ? null : source.key();
    }

    /**
     * Task G3h ({@code ruleCondition} in runtime.ts): a watch rule's trigger condition ({@code trigger} true) or its rule condition
     * (true when it has none), evaluated in its source's scope without event data. Throws {@link EvaluationException} (or
     * {@link IllegalArgumentException} when the source cannot run here) instead of returning a value.
     */
    public boolean watchCondition(Watch watch, boolean trigger) {
        JsonNode condition = trigger ? watch.rule().node().path("trigger").get("condition") : watch.rule().condition();
        return watchExpression(watch, condition, trigger ? "/trigger/condition" : "/condition");
    }

    /** Task K9: the watch trigger's {@code given} on this sheet state (true when the trigger has none). */
    public boolean watchGiven(Watch watch) {
        return watchExpression(watch, watch.rule().node().path("trigger").get("given"), "/trigger/given");
    }

    private boolean watchExpression(Watch watch, JsonNode condition, String at) {
        if (condition == null) return true;
        Source source = null;
        for (Source candidate : prepare().ordered) if (candidate.key().equals(watch.sourceKey())) source = candidate;
        if (source == null) throw new IllegalArgumentException("The source " + watch.sourceName() + " cannot run on this sheet.");
        Exec exec = new Exec(source);
        try {
            return exec.lifecycle(exec.frame(), condition, watch.rule().path() + at);
        } catch (Failure failure) {
            throw new EvaluationException(failure.code, failure.detail);
        }
    }

    /**
     * Task RD3: the new values of declared resources after a period reset ({@code periodResourceResets} in runtime.ts without
     * the long-rest loss): shared pools by key in the sheet's {@code resources} map (clamped to their maximum and group room as
     * the browser's resource sync does), local resources by source key. Every resource whose {@code reset.per} is in
     * {@code periods} is set to its {@code reset.to}, else its initial value, at least 0; a pool is reset once per key by its
     * defining active source (else the last source sharing it), a local resource of every source. A value that cannot be
     * evaluated is left unchanged and reported in {@code problems}.
     */
    public record PeriodResets(Map<String, Double> pools, Map<String, Map<String, Double>> resources, Map<String, List<String>> sources,
                               List<String> problems) { }

    public PeriodResets periodResets(Set<String> periods) {
        Map<String, Double> pools = new LinkedHashMap<>();
        Map<String, Map<String, Double>> locals = new LinkedHashMap<>();
        Map<String, List<String>> infos = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Map<String, Definition> byKey = new LinkedHashMap<>();
        for (Source source : prepare().ordered)
            for (SourceAutomation.Declaration resource : source.v2().declarations().resources()) {
                if (resource.pool() == null) continue;
                String key = poolKey(source, resource.pool());
                Definition active = definition(key);
                byKey.put(key, active != null ? active : new Definition(source, resource.id()));
            }
        for (Source source : prepare().ordered)
            for (SourceAutomation.Declaration resource : source.v2().declarations().resources()) {
                if (resource.pool() != null) continue;
                JsonNode reset = resource.step().node().get("reset");
                if (reset == null || !periods.contains(reset.path("per").asText())) continue;
                try {
                    Exec exec = new Exec(source);
                    double value = exec.resetTarget(resource.id());
                    Double max = exec.resourceMax(resource.id());
                    if (max != null) value = Math.min(value, max);
                    // Only a value that changes is returned, so an unchanged sheet is not saved and pushed again.
                    if (value == exec.resourceValue(resource.id())) continue;
                    locals.computeIfAbsent(source.key(), k -> new LinkedHashMap<>()).put(resource.id(), value);
                    infos.put(source.key(), List.of(source.kind(), source.name().length() > SavedAutomationState.MAX_STATE_STRING
                            ? source.name().substring(0, SavedAutomationState.MAX_STATE_STRING) : source.name()));
                } catch (Failure | EvaluationException error) {
                    problems.add(source.name() + ": resource \"" + resource.id() + "\" reset: " + error.getMessage());
                }
            }
        for (Map.Entry<String, Definition> entry : byKey.entrySet()) {
            Definition definition = entry.getValue();
            JsonNode reset = declarationsOf(definition.source()).resources().get(definition.id()).step().get("reset");
            if (reset == null || !periods.contains(reset.path("per").asText())) continue;
            try {
                Exec exec = new Exec(definition.source());
                double value = exec.resetTarget(definition.id());
                // Each pool is clamped to its own maximum here; the group room is applied once below, over every reset value, as the
                // browser's resource sync does after a reset.
                Double max = exec.resourceMax(definition.id());
                pools.put(entry.getKey(), max == null ? value : Math.min(value, max));
            } catch (Failure | EvaluationException error) {
                problems.add(definition.source().name() + ": resource \"" + definition.id() + "\" reset: " + error.getMessage());
            }
        }
        if (!pools.isEmpty()) clampGroupRoom(pools, problems);
        return new PeriodResets(pools, locals, infos, problems);
    }

    /**
     * {@code sharedPoolInitials} (runtime.ts): in v1's resource order, each pool of a group that declares a {@code groupMax} keeps at most
     * the room the group has left under it, counting the members before it by their value (the new one for a reset pool, else the
     * stored or initial one). A member whose value changes is added to {@code pools}.
     */
    private void clampGroupRoom(Map<String, Double> pools, List<String> problems) {
        record Member(String key, Definition definition, double value, double groupMax, String group) { }
        List<Member> members = new ArrayList<>();
        for (String key : definedKeys()) {
            Definition definition = definition(key);
            if (definition == null) continue;
            JsonNode step = declarationsOf(definition.source()).resources().get(definition.id()).step();
            JsonNode group = step.get("group");
            if (group == null || !group.isTextual() || !step.has("groupMax")) continue;
            try {
                Exec exec = new Exec(definition.source());
                double value;
                if (pools.containsKey(key)) value = pools.get(key);
                else {
                    JsonNode stored = sheet.path("resources").get(key);
                    value = stored != null && stored.isNumber() ? Math.max(0, stored.doubleValue()) : exec.initialValue(definition.id());
                    Double max = exec.resourceMax(definition.id());
                    if (max != null) value = Math.min(value, max);
                }
                members.add(new Member(key, definition, value, exec.groupMax(definition.id()), group.textValue()));
            } catch (Failure | EvaluationException error) {
                problems.add(definition.source().name() + ": resource \"" + definition.id() + "\" group: " + error.getMessage());
            }
        }
        members.sort((a, b) -> Integer.compare(a.definition().source().poolOrder(), b.definition().source().poolOrder()));
        Map<String, Double> used = new HashMap<>();
        for (Member member : members) {
            double before = used.getOrDefault(member.group(), 0.0);
            double value = Math.max(0, Math.min(member.value(), member.groupMax() - before));
            used.put(member.group(), before + value);
            if (value != member.value() || pools.containsKey(member.key())) pools.put(member.key(), value);
        }
    }

    /** Task RD3: the lines a host-produced event rule printed, and why a rule could not run (those it skipped). */
    public record EventRun(List<String> lines, List<String> problems) { }

    /**
     * Task RD3, the host producer of {@code session.started} and {@code scene.ended}: every automatic rule of an active runnable
     * v2 source on that event whose condition holds runs its steps on {@code sheet} (this fold's own sheet), in source and rule
     * order. A {@code change} of a core track or a shared pool (amounts evaluated in the source's scope; a pool clamped to its
     * capacity) and a {@code report} are supported; any other step fails its rule visibly (a problem). The change lines are v1's
     * rest wording ("gained 2 Hope"); callers run the event before they reset resources, since a rule reads the values the reset
     * would clear.
     */
    public EventRun runHostEvent(ObjectNode sheet, String event) {
        List<String> lines = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        // A source that cannot run (invalid automation or saved state) and holds a rule on this event is reported, not skipped.
        for (Map.Entry<JsonNode, String> instance : prepare().instances.entrySet()) {
            String problem = prepare().problems.get(instance.getValue());
            if (problem == null || !holdsEventRule(instance.getKey(), event)) continue;
            problems.add(instance.getValue() + ": " + event + " rules cannot run on the host: " + problem);
        }
        for (Source source : prepare().ordered) {
            if (!source.active()) continue;
            for (SourceAutomation.Rule rule : source.v2().rules("event")) {
                if (!event.equals(rule.node().path("trigger").path("event").asText(null))) continue;
                Exec exec = new Exec(source);
                Frame frame = exec.frame();
                try {
                    if (rule.condition() != null && !exec.bool(frame, rule.condition(), rule.path() + "/condition")) continue;
                    JsonNode steps = rule.steps();
                    for (int i = 0; i < steps.size(); i++) hostEventStep(sheet, source, exec, frame, steps.get(i), rule.path() + "/steps/" + i, lines);
                } catch (Failure | EvaluationException | IllegalArgumentException error) {
                    problems.add(source.name() + ": " + event + " rule \"" + rule.id() + "\" cannot run on the host: " + error.getMessage());
                }
            }
        }
        return new EventRun(lines, problems);
    }

    private static boolean holdsEventRule(JsonNode automation, String event) {
        for (JsonNode rule : automation.path("rules"))
            if ("event".equals(rule.path("trigger").path("type").asText(null)) && event.equals(rule.path("trigger").path("event").asText(null))) return true;
        return false;
    }

    private static final Map<String, String> EVENT_TRACKS =Map.of("hp", "hp", "stress", "stress", "armor", "armorTrack", "hope", "hope");

    private void hostEventStep(ObjectNode sheet, Source source, Exec exec, Frame frame, JsonNode step, String path, List<String> lines) {
        String type = step.path("type").asText();
        if ("report".equals(type)) {
            // Task TX2c: the step's values fill its text through the shared formatter (TextTemplates.format), not ad-hoc replaces.
            JsonNode values = step.get("values");
            Map<String, Object> filled = new LinkedHashMap<>();
            if (values != null && values.isObject())
                for (String key : Js.keys(values)) {
                    Object value = exec.value(frame, values.get(key), path + "/values/" + key);
                    filled.put(key, value instanceof Double number ? HostValues.numberText(number) : String.valueOf(value));
                }
            lines.add(sourceLine(source, dmmt.online.TextTemplates.format(step.path("text").asText(), filled)));
            return;
        }
        if (!"change".equals(type)) throw new IllegalArgumentException(type + " cannot run when the host produces an event");
        JsonNode resource = step.path("resource");
        String operation = step.path("operation").asText();
        JsonNode amountNode = step.get("amount");
        boolean all = amountNode != null && amountNode.isTextual() && "all".equals(amountNode.textValue());
        String track = resource.path("track").asText(null);
        if (track != null) {
            if (!EVENT_TRACKS.containsKey(track)) throw new IllegalArgumentException("the track " + track + " cannot be changed by the host");
            ObjectNode values = sheet.withObject("/" + EVENT_TRACKS.get(track));
            int slots = values.path("slots").asInt(), on = values.path("on").asInt();
            int amount = all ? slots : (int) Math.max(0, Math.floor(exec.number(frame, amountNode, path + "/amount")));
            boolean raise = "hope".equals(track) ? "gain".equals(operation) : "mark".equals(operation);
            int next = "set".equals(operation) ? Math.max(0, Math.min(slots, amount)) : raise ? Math.min(slots, on + amount) : Math.max(0, on - amount);
            values.put("on", next);
            int delta = Math.abs(next - on);
            // Task TX0: the track nouns of the browser's report lines ("1 Armor Slot", "2 Armor Slots"). Task TX2c: the browser's
            // report line templates (texts.json report.*), prefixed with the source (report.sourceLine).
            String name = dmmt.online.TextTemplates.trackNoun(track, "set".equals(operation) ? 2 : delta);
            String line;
            if ("set".equals(operation)) line = TextCatalog.sharedText("report.set", Map.of("resource", name, "amount", next));
            else if (delta == 0) line = null; // nothing changed: no line
            else line = TextCatalog.sharedText(raise ? "hope".equals(track) ? "report.gain" : "report.mark" : "report.clear",
                    Map.of("amount", delta, "resource", name));
            if (line != null) lines.add(sourceLine(source, line));
            return;
        }
        String id = resource.path("resource").asText(null);
        if (id == null) throw new IllegalArgumentException("only a core track or a shared pool can be changed by the host");
        Declaration binding = frame.declared.bindings().get(id);
        Declaration declaration = declarationsOf(source).resources().get(id);
        String pool = binding != null ? binding.step().path("pool").asText(null) : declaration == null ? null : declaration.step().path("pool").asText(null);
        if (pool == null) throw new IllegalArgumentException("\"" + id + "\" is not a shared pool; the host cannot change a local resource");
        String key = poolKey(source, pool);
        PoolWrite write = poolWrite(key, source.key());
        double amount = all ? write.current() : exec.number(frame, amountNode, path + "/amount");
        double next = "set".equals(operation) ? Math.max(0, amount) : "gain".equals(operation) ? write.current() + amount : Math.max(0, write.current() - amount);
        if (write.capacity() != null) next = Math.min(next, write.capacity());
        if (next == Math.rint(next) && Math.abs(next) < Integer.MAX_VALUE) sheet.withObject("/resources").put(key, (int) next);
        else sheet.withObject("/resources").put(key, next);
        String label = declaration != null ? declaration.step().path("label").asText(id) : id;
        // Task TX2c (browser wording, docs/explicit-texts/tx0-changes.md): the browser's report line of a pool change.
        // A change that leaves the pool as it was keeps the host's old line ("Slayer Dice 3 to 3"), not "spent 0 ...".
        String line = "set".equals(operation) ? TextCatalog.sharedText("report.set", Map.of("resource", label, "amount", HostValues.numberText(next)))
                : next == write.current() ? TextCatalog.sharedText("report.poolUnchanged", Map.of("label", label, "amount", HostValues.numberText(next)))
                : TextCatalog.sharedText("gain".equals(operation) ? "report.gain" : "report.spend",
                        Map.of("amount", HostValues.numberText(Math.abs(next - write.current())), "resource", label));
        lines.add(sourceLine(source, line));
    }

    /** Task TX2c: a host event line names its source (texts.json {@code report.sourceLine}). */
    private static String sourceLine(Source source, String line) {
        return TextCatalog.sharedText("report.sourceLine", Map.of("source", source.name(), "line", line));
    }

    /**
     * Task G3h ({@code counterOverride} in runtime.ts, its v2 part): the highest {@code counterMax} the sheet's active runnable v2
     * sources set for the counter {@code counter} of the source whose usage key is {@code legacyKey}, or 0. The host's v1
     * {@code effectiveFeatureUses} reads it for a v1 source's uses ({@code counter} {@code source}).
     */
    public int counterOverride(String legacyKey, String counter) {
        int max = 0;
        for (Source source : prepare().ordered)
            if (source.active()) max = Math.max(max, source.v2().counterMaximum(legacyKey, counter));
        return max;
    }

    private record Definition(Source source, String id) { }

    private static String pool(String key) {
        return key.substring(key.lastIndexOf('/') + 1);
    }

    /** {@code resolvePool}'s key: the borrowed-card prefix when {@code from}'s card family shares the pool, else the pool ID. */
    private String poolKey(Source from, String pool) {
        String scope = from.poolScope();
        if (scope.isEmpty()) return pool;
        if (Exec.sharedId(from, pool) != null) return scope + pool;
        for (Source candidate : prepare().ordered)
            if (candidate.poolScope().equals(scope) && Exec.sharedId(candidate, pool) != null) return scope + pool;
        return pool;
    }

    /** {@code poolDefinitionByKey}: the last active source in v1's resource order that shares the pool under {@code key}. */
    private Definition definition(String key) {
        String pool = pool(key);
        Definition out = null;
        int rank = Integer.MIN_VALUE;
        for (Source candidate : prepare().ordered) {
            if (!candidate.active() || !(candidate.poolScope() + pool).equals(key)) continue;
            String shared = Exec.sharedId(candidate, pool);
            if (shared != null && candidate.poolOrder() >= rank) { out = new Definition(candidate, shared); rank = candidate.poolOrder(); }
        }
        return out;
    }

    /** Every pool key an active source defines. */
    private Set<String> definedKeys() {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (Source source : prepare().ordered) {
            if (!source.active()) continue;
            for (SourceAutomation.Declaration resource : source.v2().declarations().resources())
                if (resource.pool() != null) out.add(source.poolScope() + resource.pool());
        }
        return out;
    }

    // ---- source walk (engine.ts namedSources) ----

    static boolean isV2(JsonNode automation) {
        return SourceAutomation.of(automation).isV2();
    }

    private List<Named> activeV2() {
        if (named != null) return named;
        List<Named> out = new ArrayList<>();
        List<String> legacyOut = new ArrayList<>();
        JsonNode armor = sheet.get("activeArmor");
        if (Js.truthy(armor)) add(out, legacyOut, name(armor), armor.get("automation"));
        for (JsonNode weapon : activeWeapons()) {
            JsonNode feature = weapon.get("feature");
            String label = Js.truthy(feature) ? name(weapon) + " - " + name(feature) : name(weapon);
            add(out, legacyOut, label, weapon.get("automation"));
        }
        for (JsonNode feature : activeFeatures()) add(out, legacyOut, name(feature), feature.get("automation"));
        for (JsonNode feature : sheet.path("heritage")) add(out, legacyOut, name(feature), feature.get("automation"));
        for (JsonNode card : sheet.path("loadout")) {
            add(out, legacyOut, name(card), card.get("automation"));
            JsonNode borrowed = card.get("borrowedCard");
            if ("Copycat".equals(card.path("name").asText(null)) && Js.truthy(borrowed) && copiedCardAvailable(borrowed)) {
                JsonNode copied = borrowed.get("card");
                if (copied != null && copied.isObject()) add(out, legacyOut, name(copied), copied.get("automation"));
            }
        }
        for (JsonNode item : sheet.path("inventory")) {
            if (hasQuantity(item)) add(out, legacyOut, name(item), item.get("automation"));
        }
        for (JsonNode effect : sheet.path("effects")) {
            add(out, legacyOut, name(effect), effect.get("automation"));
            // A v1 effect instance (no key) kept its definition's modifiers on the effect itself.
            if (!effect.has("key") && !effect.has("automation") && effect.path("modifiers").isArray() && !effect.path("modifiers").isEmpty())
                legacyOut.add(name(effect));
        }
        legacy = List.copyOf(legacyOut);
        named = List.copyOf(out);
        return named;
    }

    private static void add(List<Named> out, List<String> legacy, String label, JsonNode automation) {
        SourceAutomation view = SourceAutomation.of(automation);
        if (view.isV2()) out.add(new Named(label, automation));
        else if (view.isLegacy()) legacy.add(label);
    }

    private static String name(JsonNode row) {
        JsonNode name = row.get("name");
        return name == null || name.isNull() ? "undefined" : name.isTextual() ? name.textValue() : Js.stringify(name);
    }

    private boolean copiedCardAvailable(JsonNode borrowed) {
        JsonNode source = borrowed.get("sourceActorId");
        return !(source != null && source.isTextual() && disabledActors.contains(source.textValue()));
    }

    private boolean actorAutomationAvailable(JsonNode source) {
        return !Js.truthy(source) || !(source.isTextual() && disabledActors.contains(source.textValue()));
    }

    /** {@code activeWeapons(c)}: the first effect replacement weapon, otherwise the active weapons. */
    private List<JsonNode> activeWeapons() {
        for (JsonNode effect : sheet.path("effects"))
            if (Js.truthy(effect.get("weapon"))) return List.of(effect.get("weapon"));
        List<JsonNode> weapons = new ArrayList<>();
        sheet.path("activeWeapons").forEach(weapons::add);
        return weapons;
    }

    /** {@code activeFeatures(c)}: features, trained companion options, then features of effects from enabled actors. */
    private List<JsonNode> activeFeatures() {
        List<JsonNode> features = new ArrayList<>();
        sheet.path("features").forEach(features::add);
        features.addAll(companionFeatures());
        for (JsonNode effect : sheet.path("effects"))
            if (actorAutomationAvailable(effect.get("sourceActorId"))) features.addAll(flatMapped(effect.get("features")));
        return features;
    }

    /**
     * {@code flatMap(e => e.features ?? [])} (task R2, carried P3 malformed-data item): an array contributes its elements, an
     * absent or null value nothing, and any other value (a malformed object) is itself one element, as JavaScript's
     * {@code flatMap} flattens only arrays. (Iterating a Jackson object node would yield its field values instead.)
     */
    public static List<JsonNode> flatMapped(JsonNode value) {
        List<JsonNode> out = new ArrayList<>();
        if (value == null || value.isMissingNode() || value.isNull()) return out;
        if (value.isArray()) value.forEach(out::add);
        else out.add(value);
        return out;
    }

    /** {@code item.qty > 0} with JavaScript's coercion (task R2): a numeric string counts by its number, as in the browser. */
    static boolean hasQuantity(JsonNode item) {
        return Js.toNumber(item.get("qty")) > 0;
    }

    private List<JsonNode> companionFeatures() {
        // Task J2: the companion rules of the first feature declaring them, v1 or v2.
        JsonNode rules = CompanionDeclarations.rules(sheet);
        List<JsonNode> out = new ArrayList<>();
        if (rules == null) return out;
        JsonNode companion = sheet.get("companion");
        if (!Js.truthy(companion)) return out;
        for (JsonNode option : rules.path("options")) {
            for (JsonNode training : companion.path("training")) {
                if (strictEquals(training.get("id"), option.get("id"))) { out.add(option); break; }
            }
        }
        return out;
    }

    private static boolean strictEquals(JsonNode a, JsonNode b) {
        if (a == null || b == null) return a == b;
        if (a.isNumber() && b.isNumber()) return a.doubleValue() == b.doubleValue();
        if (a.isContainerNode() || b.isContainerNode() || a.getNodeType() != b.getNodeType()) return false;
        return a.equals(b);
    }

    // ---- runnable sources (dispatch.ts sheetSources, automation-state.ts sourceInstances) ----

    private static final class Setup {
        final Map<JsonNode, Source> byAutomation = new IdentityHashMap<>();
        /** The runnable sources in sheet order ({@code sheetSources().sources}), which pool bindings resolve against. */
        final List<Source> ordered = new ArrayList<>();
        final Map<String, String> problems = new LinkedHashMap<>();
        final Map<JsonNode, String> instances = new IdentityHashMap<>();
        JsonNode savedSources;
    }

    private Setup prepare() {
        if (setup != null) return setup;
        Setup out = new Setup();
        Map<String, JsonNode> rows = new HashMap<>();
        for (String field : ROW_FIELDS) {
            for (JsonNode row : rowsOf(field)) {
                JsonNode id = row.get("instanceId");
                if (id != null && id.isTextual()) rows.put(id.textValue(), row);
            }
        }
        JsonNode saved = sheet.get("automationState");
        boolean stateProblem = saved != null && !SavedAutomationState.valid(saved);
        Map<JsonNode, Integer> active = activeAutomations();
        out.savedSources = stateProblem || saved == null ? JsonNodeFactory.instance.objectNode() : saved.get("sources");
        for (Instance instance : sourceInstances()) {
            if (instance.automation() != null && !out.instances.containsKey(instance.automation()))
                out.instances.put(instance.automation(), instance.key());
            if (!isV2(instance.automation())) continue;
            JsonNode row = rows.get(instance.key());
            String category = categoryOf(instance, row);
            if (stateProblem) {
                out.problems.putIfAbsent(instance.key(), "Saved automation state is invalid or from a newer version, so v2 sources cannot run");
                continue;
            }
            SourceAutomation.Validation checked = validation(instance.automation(), category, instance.name(),
                    SourceAutomation.paramTypes(instance.effect()));
            if (!checked.valid()) {
                out.problems.putIfAbsent(instance.key(), "Invalid v2 automation: " + checked.problem());
                continue;
            }
            String unmigrated = migrationProblem(instance, checked.automation(), out.savedSources);
            if (unmigrated != null) {
                out.problems.putIfAbsent(instance.key(), unmigrated);
                continue;
            }
            JsonNode catalogId = row == null ? null : row.path("catalog").get("id");
            String id = catalogId != null && catalogId.isTextual() && !catalogId.textValue().isEmpty() ? catalogId.textValue() : instance.name();
            Source source = new Source(instance.key(), instance.kind(), id, instance.name(), category,
                    checked.automation(), category.equals("items") || category.equals("consumables"), effectParams(instance.effect()),
                    instance.prefix(), active.getOrDefault(instance.automation(), -1), applier(instance.kind(), instance.effect()));
            out.ordered.add(source);
            out.byAutomation.putIfAbsent(instance.automation(), source);
        }
        setup = out;
        return out;
    }

    /**
     * {@code automationMigrationProblems} (automation-state.ts): the first declared resource, local ones first and then
     * shared ones, whose value in the sheet's {@code resources} map (by its ID, or by its shared pool, after the
     * borrowed-card prefix) is present but neither a number nor null. A local resource whose own record holds the value
     * is skipped; a shared pool always lives in the map.
     */
    private String migrationProblem(Instance instance, SourceAutomation.V2 v2, JsonNode savedSources) {
        JsonNode legacyResources = sheet.get("resources");
        if (legacyResources == null || !legacyResources.isObject()) return null;
        JsonNode record = savedSources.get(instance.key());
        boolean generic = record != null && record.isObject() && !Js.truthy(record.get("legacy")) && record.path("resources").isObject();
        List<SourceAutomation.Declaration> ordered = new ArrayList<>();
        for (SourceAutomation.Declaration resource : v2.declarations().resources()) if (resource.pool() == null) ordered.add(resource);
        for (SourceAutomation.Declaration resource : v2.declarations().resources()) if (resource.pool() != null) ordered.add(resource);
        for (SourceAutomation.Declaration resource : ordered) {
            if (resource.pool() == null && generic && record.get("resources").has(resource.id())) continue;
            String key = instance.prefix() + (resource.pool() != null ? resource.pool() : resource.id());
            JsonNode value = legacyResources.get(key);
            if (value == null || value.isNull() || value.isNumber()) continue;
            String text = Js.stringify(value);
            if (text.length() > 40) text = text.substring(0, 40) + "...";
            return "The saved value of \"" + key + "\" (" + text + ") is not a number, so its resource \"" + resource.id()
                    + "\" cannot use it. The saved value is kept unchanged; repair or remove it in the saved character, then reload the sheet.";
        }
        return null;
    }

    /**
     * {@code activeAutomations} (dispatch.ts): the automation objects of the active sources with their position in v1's
     * {@code resourceDefinitions} order (armor, weapons, features, heritage, loadout cards and an available borrowed card,
     * items with quantity, then the borrowed card and its spells again, then effects); a source listed twice takes its last
     * position. Spells of owned cards are not active.
     */
    private Map<JsonNode, Integer> activeAutomations() {
        List<JsonNode> ordered = new ArrayList<>();
        JsonNode armor = sheet.get("activeArmor");
        if (Js.truthy(armor)) ordered.add(armor.get("automation"));
        for (JsonNode weapon : activeWeapons()) ordered.add(weapon.get("automation"));
        for (JsonNode feature : activeFeatures()) ordered.add(feature.get("automation"));
        for (JsonNode feature : sheet.path("heritage")) ordered.add(feature.get("automation"));
        List<JsonNode> copied = new ArrayList<>();
        for (JsonNode card : sheet.path("loadout")) {
            ordered.add(card.get("automation"));
            JsonNode borrowed = card.get("borrowedCard");
            if ("Copycat".equals(card.path("name").asText(null)) && Js.truthy(borrowed) && copiedCardAvailable(borrowed)) {
                JsonNode card2 = borrowed.get("card");
                if (card2 != null && card2.isObject()) {
                    ordered.add(card2.get("automation"));
                    copied.add(card2.get("automation"));
                    for (JsonNode spell : card2.path("spells")) copied.add(spell.get("automation"));
                }
            }
        }
        for (JsonNode item : sheet.path("inventory")) if (hasQuantity(item)) ordered.add(item.get("automation"));
        ordered.addAll(copied);
        for (JsonNode effect : sheet.path("effects")) ordered.add(effect.get("automation"));
        Map<JsonNode, Integer> out = new IdentityHashMap<>();
        for (int i = 0; i < ordered.size(); i++) if (ordered.get(i) != null) out.put(ordered.get(i), i);
        return out;
    }

    private List<JsonNode> rowsOf(String field) {
        JsonNode value = sheet.get(field);
        List<JsonNode> out = new ArrayList<>();
        if (field.equals("activeArmor")) {
            if (value != null && value.isObject()) out.add(value);
        } else if (value != null && value.isArray()) {
            for (JsonNode row : value) if (row.isObject()) out.add(row);
        }
        return out;
    }

    private static String categoryOf(Instance instance, JsonNode row) {
        JsonNode linked = row == null ? null : row.path("catalog").get("category");
        return linked != null && linked.isTextual() && CATEGORIES.contains(linked.textValue()) ? linked.textValue()
                : KIND_CATEGORY.get(instance.kind());
    }

    /**
     * {@code validationProblem} through {@link SourceAutomation#validate}, cached per automation object (an effect instance's
     * automation, validated with its typed saved bindings, belongs to that instance alone).
     */
    private SourceAutomation.Validation validation(JsonNode automation, String category, String name, Map<String, String> params) {
        return validation.computeIfAbsent(automation, ignored -> SourceAutomation.of(automation).validate(category, name, params));
    }

    /** {@code effectParams}: plain scalars of a v2 effect instance's saved {@code params}. */
    private static Map<String, Object> effectParams(JsonNode effect) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (effect == null) return params;
        JsonNode saved = effect.get("params");
        if (saved == null || !saved.isObject()) return params;
        for (String key : Js.keys(saved)) {
            JsonNode value = saved.get(key);
            if (value.isNumber() && Double.isFinite(value.doubleValue())) params.put(key, value.doubleValue());
            else if (value.isBoolean()) params.put(key, value.booleanValue());
            else if (value.isTextual()) params.put(key, value.textValue());
        }
        return params;
    }

    /** {@code sourceInstances}: source instance keys in sheet order; rows without a valid instance ID are skipped. */
    private List<Instance> sourceInstances() {
        List<Instance> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        java.util.function.Consumer<Instance> push = instance -> {
            if (instance.key().isEmpty() || instance.key().length() > SavedAutomationState.MAX_SOURCE_KEY || !keys.add(instance.key())) return;
            out.add(instance);
        };
        for (String[] pair : new String[][] {{"features", "feature"}, {"heritage", "heritage"}})
            for (JsonNode row : instanceRows(pair[0]))
                push.accept(new Instance(row.get("instanceId").textValue(), pair[1], nameOf(row), row.get("automation"), null));
        List<JsonNode> cards = new ArrayList<>(instanceRows("loadout"));
        cards.addAll(instanceRows("vault"));
        for (JsonNode card : cards) {
            String key = card.get("instanceId").textValue();
            push.accept(new Instance(key, "card", nameOf(card), card.get("automation"), null));
            spells(card, key, "", push);
            JsonNode borrowed = card.get("borrowedCard");
            JsonNode copied = borrowed != null && borrowed.isObject() ? borrowed.get("card") : null;
            if (copied != null && copied.isObject()) {
                String prefix = "Copycat/" + nameOf(copied) + "/";
                push.accept(new Instance(key + "/borrowed", "borrowed", nameOf(copied), copied.get("automation"), null, prefix));
                spells(copied, key + "/borrowed", prefix, push);
            }
        }
        for (Object[] group : new Object[][] {{List.of("activeWeapons", "carriedWeapons"), "weapon"},
                {List.of("activeArmor", "carriedArmor"), "armor"}, {List.of("inventory"), "item"}}) {
            @SuppressWarnings("unchecked") List<String> fields = (List<String>) group[0];
            for (String field : fields)
                for (JsonNode row : instanceRows(field))
                    push.accept(new Instance(row.get("instanceId").textValue(), (String) group[1], nameOf(row), row.get("automation"), null));
        }
        // Task J2: a v1 or v2 companion declaration (CompanionDeclarations) of the first feature row with an instance ID.
        JsonNode owner = null;
        for (JsonNode feature : instanceRows("features")) {
            JsonNode automation = feature.get("automation");
            if (automation != null && automation.isObject() && Js.truthy(CompanionDeclarations.of(automation))) { owner = feature; break; }
        }
        JsonNode rules = owner == null ? null : CompanionDeclarations.of(owner.get("automation"));
        if (rules != null && !rules.isObject()) rules = null;
        Set<String> trained = new HashSet<>();
        JsonNode companion = sheet.get("companion");
        if (companion != null && companion.isObject() && companion.path("training").isArray()) {
            for (JsonNode training : companion.get("training")) {
                if (rules == null || !training.isObject() || !training.path("id").isTextual() || !trained.add(training.get("id").textValue())) continue;
                JsonNode option = null;
                for (JsonNode candidate : rules.path("options"))
                    if (candidate.isObject() && strictEquals(candidate.get("id"), training.get("id"))) { option = candidate; break; }
                if (option != null) push.accept(new Instance(owner.get("instanceId").textValue() + "/training:" + training.get("id").textValue(),
                        "training", nameOf(option), option.get("automation"), null));
            }
        }
        for (JsonNode effect : sheet.path("effects")) {
            if (!effect.isObject() || !effect.path("id").isTextual() || effect.get("id").textValue().isEmpty()) continue;
            String key = "effect:" + effect.get("id").textValue();
            if (keys.contains(key)) continue;
            push.accept(new Instance(key, "effect", nameOf(effect), effect.get("automation"), effect));
            JsonNode features = effect.get("features");
            if (features != null && features.isArray())
                for (int i = 0; i < features.size(); i++)
                    if (features.get(i).isObject())
                        push.accept(new Instance(key + "/feature:" + i, "effectFeature", nameOf(features.get(i)), features.get(i).get("automation"), null));
        }
        return out;
    }

    private List<JsonNode> instanceRows(String field) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode row : rowsOf(field)) if (SavedAutomationState.isInstanceId(row.get("instanceId"))) out.add(row);
        return out;
    }

    private static void spells(JsonNode owner, String key, String prefix, java.util.function.Consumer<Instance> push) {
        JsonNode spells = owner.get("spells");
        if (spells == null || !spells.isArray()) return;
        for (JsonNode spell : spells)
            if (spell.isObject())
                push.accept(new Instance(key + "/spell:" + nameOf(spell), "spell", nameOf(spell), spell.get("automation"), null, prefix));
    }

    private static String nameOf(JsonNode row) {
        JsonNode name = row.get("name");
        return name != null && name.isTextual() ? name.textValue() : "";
    }

    private String unrunnable(JsonNode automation) {
        for (JsonNode effect : sheet.path("effects")) {
            JsonNode weapon = effect.get("weapon");
            if (weapon != null && weapon.get("automation") == automation)
                return "A replacement weapon granted by an effect has no source instance, so its v2 passive modifiers cannot apply";
        }
        Setup prepared = prepare();
        String instance = prepared.instances.get(automation);
        String problem = instance == null ? null : prepared.problems.get(instance);
        return problem != null ? problem
                : "This v2 source has no instance ID yet; sync the sheet automation state before its passive modifiers apply";
    }

    // ---- fold session (dispatch.ts passiveFoldSession) ----

    /** A derived value that depends on its own total; propagates to the fold that started the cycle. */
    private static final class CycleError extends RuntimeException {
        final String root;
        final List<String> path;

        CycleError(String root, List<String> path) {
            super("A v2 passive modifier depends on its own total: " + String.join(" -> ", path));
            this.root = root;
            this.path = List.copyOf(path);
        }
    }

    private record FoldFrame(String key, Set<String> taint) { }

    private record FoldResult(Map<JsonNode, Value> values, Set<String> taint) { }

    private void consume(String key, Set<String> taint) {
        for (int at = 0; at < stack.size(); at++) {
            if (taint.contains(stack.get(at).key())) {
                List<String> path = new ArrayList<>();
                for (FoldFrame frame : stack.subList(at, stack.size())) path.add(frame.key());
                path.add(key);
                path.add(stack.get(at).key());
                throw new CycleError(stack.get(at).key(), path);
            }
        }
        if (!stack.isEmpty()) stack.get(stack.size() - 1).taint().addAll(taint);
    }

    private Map<JsonNode, Value> values(List<JsonNode> automations, List<String> statNames) {
        String key = String.join(",", new TreeSet<>(statNames));
        FoldResult cached = memo.get(key);
        if (cached != null && automations.stream().allMatch(cached.values()::containsKey)) {
            consume(key, cached.taint());
            return cached.values();
        }
        for (int running = 0; running < stack.size(); running++) {
            if (stack.get(running).key().equals(key)) {
                List<String> path = new ArrayList<>();
                for (FoldFrame frame : stack.subList(running, stack.size())) path.add(frame.key());
                path.add(key);
                throw new CycleError(key, path);
            }
        }
        FoldFrame frame = new FoldFrame(key, new LinkedHashSet<>());
        stack.add(frame);
        try {
            Map<JsonNode, Value> values = new IdentityHashMap<>();
            for (JsonNode automation : automations) {
                if (values.containsKey(automation)) continue;
                Source source = prepare().byAutomation.get(automation);
                values.put(automation, source != null ? fold(source, new LinkedHashSet<>(statNames), key, frame)
                        : new Value(0, unrunnable(automation)));
            }
            memo.put(key, new FoldResult(values, frame.taint()));
            return values;
        } finally {
            stack.remove(stack.size() - 1);
            if (!stack.isEmpty()) stack.get(stack.size() - 1).taint().addAll(frame.taint());
        }
    }

    private Value fold(Source source, Set<String> wanted, String key, FoldFrame frame) {
        Collected result;
        try {
            result = collect(source, wanted);
        } catch (CycleError error) {
            if (!error.root.equals(key)) throw error;
            frame.taint().addAll(error.path);
            return new Value(0, error.getMessage());
        }
        if (!result.diagnostics.isEmpty()) {
            Failure first = result.diagnostics.get(0);
            return new Value(0, "Passive modifier at " + (first.path.isEmpty() ? "/" : first.path) + " could not be evaluated: "
                    + first.detail + (result.diagnostics.size() > 1 ? " (and " + (result.diagnostics.size() - 1) + " more)" : ""));
        }
        double value = 0;
        for (Operation operation : result.operations) {
            // v1 modifiers only produce whole numbers (fractions need an explicit divisor and rounding); keep that.
            if (!safeInteger(operation.amount))
                return new Value(0, "Passive " + operation.type + " of " + operation.stat + " must be a whole number, got "
                        + HostValues.numberText(operation.amount) + "; round it explicitly with floor() or ceil()");
            value += operation.amount;
        }
        return new Value(value, null);
    }

    private static boolean safeInteger(double value) {
        return Double.isFinite(value) && value == Math.rint(value) && Math.abs(value) <= 9007199254740991d;
    }

    // ---- passive stat steps (runtime.ts collectPassiveStats) ----

    private record Operation(String type, String stat, double amount) { }

    /** {@code RuntimeFailure} as a diagnostic: path, code and message. */
    private static final class Failure extends RuntimeException {
        final String path;
        final String code;
        final String detail;

        Failure(String path, String code, String detail) {
            super(path + ": " + detail);
            this.path = path;
            this.code = code;
            this.detail = detail;
        }
    }

    private static final class Collected {
        final List<Operation> operations = new ArrayList<>();
        final List<Failure> diagnostics = new ArrayList<>();
    }

    private Collected collect(Source source, Set<String> wanted) {
        Collected out = new Collected();
        for (SourceAutomation.Rule rule : source.v2().rules("passive")) {
            if (!touchesStats(rule.steps(), wanted)) continue;
            String path = rule.path();
            try {
                Exec exec = new Exec(source);
                Frame frame = exec.frame();
                JsonNode condition = rule.condition();
                if (condition != null && !exec.bool(frame, condition, path + "/condition")) continue;
                exec.steps(frame, rule.steps(), path + "/steps", wanted);
                out.operations.addAll(exec.operations);
            } catch (Failure failure) {
                out.diagnostics.add(failure);
            } catch (EvaluationException error) {
                out.diagnostics.add(new Failure("", error.code(), error.getMessage()));
            }
        }
        return out;
    }

    /**
     * {@code activeGeneratedWeapon} in data.ts (task F4): the name of the sheet's source-granted weapon (marked {@code generated:
     * "brawler"}, a value kept from before F4) while it is the only active weapon, else null.
     */
    static String activeGeneratedWeapon(JsonNode sheet) {
        JsonNode weapons = sheet.path("activeWeapons");
        if (weapons.size() != 1 || !"brawler".equals(weapons.get(0).path("generated").asText(null))) return null;
        return weapons.get(0).path("name").asText(null);
    }

    /** {@code touchesStats}; the host has no templates, so a {@code call} always counts (and fails as unknown). */
    private static boolean touchesStats(JsonNode steps, Set<String> wanted) {
        if (steps == null || !steps.isArray()) return false;
        for (JsonNode step : steps) {
            if (!step.isObject()) continue;
            String type = step.path("type").asText("");
            if ((type.equals("modify") || type.equals("grant")) && wanted.contains(step.path("stat").asText(null))) return true;
            if (type.equals("call")) return true;
            if (type.equals("generatedWeapon") && touchesStats(step.get("steps"), wanted)) return true;
            for (JsonNode nested : SourceAutomation.nestedSteps(step)) if (touchesStats(nested, wanted)) return true;
        }
        return false;
    }

    private record Declaration(JsonNode step, String path) { }

    /** {@code bindings} are the source's pool bindings by local resource ID (task N1). */
    private record Declared(Map<String, Declaration> resources, Map<String, Declaration> bindings, Map<String, Declaration> states,
                            Set<String> modes) { }

    private final Map<JsonNode, Declared> declared = new IdentityHashMap<>();

    /** {@code declarationsOf}: the source's declared resources and state by ID, and its mode groups. */
    private Declared declarationsOf(Source source) {
        Declared cached = declared.get(source.automation());
        if (cached != null) return cached;
        SourceAutomation.Declarations declarations = source.v2().declarations();
        Declared out = new Declared(new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>(), declarations.modeGroups());
        for (SourceAutomation.Declaration resource : declarations.resources())
            out.resources().put(resource.id(), new Declaration(resource.step().node(), resource.step().path()));
        for (SourceAutomation.Declaration binding : declarations.bindings())
            out.bindings().put(binding.id(), new Declaration(binding.step().node(), binding.step().path()));
        for (SourceAutomation.Declaration state : declarations.states())
            out.states().put(state.id(), new Declaration(state.step().node(), state.step().path()));
        declared.put(source.automation(), out);
        return out;
    }

    private static final class Frame {
        final Declared declared;
        final Map<String, Object> results;
        final Map<String, Object> locals;
        final int depth;

        Frame(Declared declared, Map<String, Object> results, Map<String, Object> locals, int depth) {
            this.declared = declared;
            this.results = results;
            this.locals = locals;
            this.depth = depth;
        }

        Frame child() {
            return new Frame(declared, new LinkedHashMap<>(results), new LinkedHashMap<>(locals), depth + 1);
        }
    }

    /** One rule's synchronous passive execution ({@code Execution} with {@code copy: false}). */
    private final class Exec {
        final Source source;
        final List<Operation> operations = new ArrayList<>();
        /** Task R2: a passive step type other than a stat to collect ({@link #passiveOperations}), by step path; else null. */
        String collecting;
        final List<Map.Entry<String, ObjectNode>> collected = new ArrayList<>();
        private int executed;
        /** Resources being computed, shared with the Execs of pool owners this one reads (TypeScript's one {@code computing} set). */
        private final Set<String> computing;

        Exec(Source source) {
            this(source, new HashSet<>());
        }

        private Exec(Source source, Set<String> computing) {
            this.source = source;
            this.computing = computing;
        }

        Frame frame() {
            return new Frame(declarationsOf(source), new LinkedHashMap<>(), new LinkedHashMap<>(), 1);
        }

        Failure fail(String path, String code, String message) {
            return new Failure(path, code, message);
        }

        <T> T at(String path, Supplier<T> work) {
            try {
                return work.get();
            } catch (EvaluationException error) {
                throw fail(path, error.code(), error.getMessage());
            }
        }

        Object value(Frame frame, JsonNode value, String path) {
            return at(path, () -> HostEvaluator.evaluateValue(value, env(frame)));
        }

        double number(Frame frame, JsonNode value, String path) {
            return at(path, () -> HostEvaluator.number(HostEvaluator.evaluateValue(value, env(frame)), "Value"));
        }

        boolean bool(Frame frame, JsonNode value, String path) {
            return at(path, () -> HostEvaluator.bool(HostEvaluator.evaluateValue(value, env(frame)), "Value"));
        }

        /** The lifecycle event's data ({@code event} root) while a lifecycle condition is evaluated (task G3a). */
        Map<String, Object> event;

        boolean lifecycle(Frame frame, JsonNode value, String path) {
            return at(path, () -> HostEvaluator.evaluateLifecycleCondition(value, env(frame)));
        }

        void charge(String path) {
            if (++executed > MAX_EXPANDED_STEPS) throw fail(path, "limit", "Workflow executed more than " + MAX_EXPANDED_STEPS + " steps");
        }

        void steps(Frame frame, JsonNode steps, String path, Set<String> wanted) {
            if (frame.depth > MAX_WORKFLOW_DEPTH) throw fail(path, "limit", "Workflow depth exceeds " + MAX_WORKFLOW_DEPTH);
            if (steps == null || !steps.isArray()) throw fail(path, "value", "Expected an ordered list of steps");
            for (int i = 0; i < steps.size(); i++) {
                String at = path + "/" + i;
                JsonNode step = steps.get(i);
                charge(at);
                if (!step.isObject() || !step.path("type").isTextual()) throw fail(at, "value", "Expected a step object with a type");
                String problem = contextProblem(step);
                if (problem != null) throw fail(at, "context", problem);
                bind(frame, step, at, step(frame, step, at, wanted));
            }
        }

        private String contextProblem(JsonNode step) {
            String type = step.get("type").textValue();
            if (type.equals("consumeItem") && !source.inventory()) return "consumeItem requires an inventory source, not a feature or effect";
            if (!PASSIVE_STEPS.contains(type)) return type + " cannot run in a passive rule";
            if (type.equals("grant") && !"source".equals(step.path("lifetime").asText(null)))
                return "Source-lifetime grants require a passive rule; permanent grants require an event or action";
            return null;
        }

        private void bind(Frame frame, JsonNode step, String path, Object output) {
            if (!step.has("as")) return;
            String name = step.get("as").asText();
            if (output == null) throw fail(path + "/as", "output", step.get("type").textValue() + " does not return a value");
            if (frame.results.containsKey(name)) throw fail(path + "/as", "duplicate", "Binding \"results." + name + "\" already exists");
            frame.results.put(name, output);
        }

        private Object step(Frame frame, JsonNode step, String path, Set<String> wanted) {
            String type = step.get("type").textValue();
            if (type.equals(collecting)) {
                ObjectNode operation = JsonNodeFactory.instance.objectNode();
                for (String field : Js.keys(step))
                    operation.set(field, field.equals("type") ? step.get(field)
                            : HostValues.toJson(value(frame, step.get(field), path + "/" + field)));
                collected.add(Map.entry(path, operation));
                return null;
            }
            switch (type) {
                case "resource", "bindPool", "counter", "state" -> {
                    if (frame.depth != 1) throw fail(path, "declaration", "Declarations belong directly in an unconditional passive rule");
                    return null;
                }
                case "modify" -> {
                    if (wanted.contains(step.path("stat").asText(null)))
                        operations.add(new Operation("modify", step.get("stat").textValue(), number(frame, step.get("value"), path + "/value")));
                    return null;
                }
                case "grant" -> {
                    if (wanted.contains(step.path("stat").asText(null)))
                        operations.add(new Operation("grant", step.get("stat").textValue(), number(frame, step.get("amount"), path + "/amount")));
                    return null;
                }
                case "let" -> {
                    return value(frame, step.get("value"), path + "/value");
                }
                case "branch" -> {
                    boolean condition = bool(frame, step.get("condition"), path + "/condition");
                    if (condition) steps(frame.child(), step.get("then"), path + "/then", wanted);
                    else if (step.has("else")) steps(frame.child(), step.get("else"), path + "/else", wanted);
                    return null;
                }
                case "forEach" -> {
                    return forEach(frame, step, path, wanted);
                }
                case "call" -> throw fail(path + "/template", "reference", "Unknown template \"" + step.path("template").asText() + "\"");
                // Task F4: a generated weapon's own modifiers apply while it is the character's active weapon.
                case "generatedWeapon" -> {
                    if (step.path("name").asText("").equals(activeGeneratedWeapon(sheet))) {
                        JsonNode nested = step.path("steps");
                        for (int i = 0; i < nested.size(); i++) {
                            JsonNode modify = nested.get(i);
                            String at = path + "/steps/" + i;
                            if (!"modify".equals(modify.path("type").asText(null)))
                                throw fail(at, "context", "A generated weapon applies only modify steps");
                            if (wanted.contains(modify.path("stat").asText(null)))
                                operations.add(new Operation("modify", modify.get("stat").textValue(), number(frame, modify.get("value"), at + "/value")));
                        }
                    }
                    return null;
                }
                default -> {
                    if (PASSIVE_ONLY.contains(type)) return null;
                    throw fail(path, "context", type + " cannot run in a passive rule");
                }
            }
        }

        private Object forEach(Frame frame, JsonNode step, String path, Set<String> wanted) {
            Object items = value(frame, step.get("collection"), path + "/collection");
            if (!(items instanceof List<?> list))
                throw fail(path + "/collection", "type", "Expected a collection, got " + HostValues.describe(items));
            JsonNode max = step.get("maxIterations");
            if (max == null || !Js.isInteger(max) || max.doubleValue() < 1 || max.doubleValue() > HostEvaluator.MAX_RUNTIME_ITEMS)
                throw fail(path + "/maxIterations", "limit", "maxIterations must be 1-" + HostEvaluator.MAX_RUNTIME_ITEMS);
            if (list.size() > max.doubleValue())
                throw fail(path + "/collection", "limit", "The collection has " + list.size() + " items, more than maxIterations "
                        + HostValues.numberText(max.doubleValue()));
            String item = step.path("item").asText();
            if (frame.locals.containsKey(item)) throw fail(path + "/item", "duplicate", "\"locals." + item + "\" already exists");
            // Task Z3: the item's zero-based position (runtime.ts).
            String index = step.has("index") ? step.path("index").asText() : null;
            if (index != null && (index.equals(item) || frame.locals.containsKey(index)))
                throw fail(path + "/index", "duplicate", "\"locals." + index + "\" already exists");
            if (step.has("collect") != step.has("as")) throw fail(path, "collect", "collect and as must be used together");
            List<Object> collected = new ArrayList<>();
            int position = 0;
            for (Object entry : list) {
                Frame body = frame.child();
                body.locals.put(item, entry);
                if (index != null) body.locals.put(index, (double) position);
                position++;
                steps(body, step.get("steps"), path + "/steps", wanted);
                if (step.has("collect")) collected.add(value(body, step.get("collect"), path + "/collect"));
            }
            return step.has("collect") ? Collections.unmodifiableList(collected) : null;
        }

        // ---- environment ----

        HostEnv env(Frame frame) {
            return new HostEnv() {
                @Override public HostActor actor() { return hostActor(); }
                @Override public Object root(String name) { return Exec.this.root(frame, name); }
                @Override public SheetQueries queries() { return sheetQueries(); }
                @Override public Object resource(String id) { return Exec.this.resource(frame, id); }
                @Override public HostValues.Fields entity(HostValues.EntityHandle ref) { return savedEntity(ref); }
            };
        }

        /**
         * {@code resource(id)} of the runtime env (task R2): a pool binding's or a sharing resource's pool handle, else the
         * source-local resource; an undeclared ID fails as in runtime.ts.
         */
        private Object resource(Frame frame, String id) {
            String actor = hostActor().id();
            Declaration binding = frame.declared.bindings().get(id);
            if (binding != null) return HostValues.ResourceHandle.pool(actor, bindingKey(source, binding.step()));
            Declaration declaration = declarationsOf(source).resources().get(id);
            if (declaration == null)
                throw new EvaluationException("reference", "Undeclared source resource \"" + id + "\"; pass a resource handle explicitly");
            JsonNode pool = declaration.step().get("pool");
            if (pool != null && pool.isTextual()) return HostValues.ResourceHandle.pool(actor, poolKey(source, pool.textValue()));
            return HostValues.ResourceHandle.local(actor, source.key(), id);
        }

        private Object root(Frame frame, String name) {
            JsonNode saved = prepare().savedSources.path(source.key());
            switch (name) {
                case "source" -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("id", source.id());
                    out.put("name", source.name());
                    out.put("category", source.category());
                    return HostValues.record(out);
                }
                case "gm" -> {
                    return HostValues.record(Map.of("fear", fear));
                }
                case "character" -> {
                    return characterRoot();
                }
                case "params" -> {
                    return HostValues.record(source.params());
                }
                case "event" -> {
                    return event == null ? null : HostValues.normalize(event, "event");
                }
                case "results" -> {
                    return HostValues.record(frame.results);
                }
                case "locals" -> {
                    return HostValues.record(frame.locals);
                }
                case "resources" -> {
                    Map<String, Supplier<Object>> getters = new LinkedHashMap<>();
                    for (String id : frame.declared.resources().keySet()) getters.put(id, () -> resourceValue(id));
                    for (Map.Entry<String, Declaration> binding : frame.declared.bindings().entrySet())
                        getters.put(binding.getKey(), () -> boundValue(binding.getValue().step()));
                    return HostValues.lazy(getters);
                }
                case "state" -> {
                    Map<String, Supplier<Object>> getters = new LinkedHashMap<>();
                    for (String id : frame.declared.states().keySet()) getters.put(id, () -> stateValue(id));
                    return HostValues.lazy(getters);
                }
                case "entities" -> {
                    // Task R2: the source's saved entities of each kind it creates, as entity handles (runtime.ts root).
                    Map<String, Object> out = new LinkedHashMap<>();
                    for (String kind : entityKinds(source)) {
                        List<Object> handles = new ArrayList<>();
                        for (JsonNode entity : saved.path("entities"))
                            if (kind.equals(entity.path("kind").asText(null)))
                                handles.add(new HostValues.EntityHandle(source.key(), entity.path("id").asText()));
                        out.put(kind, Collections.unmodifiableList(handles));
                    }
                    return HostValues.record(out);
                }
                case "modes" -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    for (String group : frame.declared.modes()) {
                        JsonNode mode = saved.path("modes").path(group).get("mode");
                        out.put(group, mode != null && mode.isTextual() ? mode.textValue() : "");
                    }
                    return HostValues.record(out);
                }
                default -> {
                    return null;
                }
            }
        }

        /**
         * {@code resolvePool} and {@code poolValue} (runtime.ts): the value of {@code pool} seen from this source, stored in the
         * sheet's {@code resources} map under the borrowed-card prefix when this source's borrowed card (or its spells)
         * shares the pool, else under the pool ID. An absent or null value is the defining source's initial value; the
         * last active source sharing the pool under that key defines it.
         */
        /**
         * The value a pool binding reads: task Z1's mirror of the applying character's pool (an absent mirror holds 0), else
         * {@link #poolValue}.
         */
        private double boundValue(JsonNode step) {
            String key = bindingKey(source, step);
            if (!isSourcePoolKey(key)) return poolValue(step.path("pool").asText());
            JsonNode stored = sheet.path("resources").get(key);
            return stored != null && stored.isNumber() ? stored.doubleValue() : 0;
        }

        private double poolValue(String pool) {
            String scope = source.poolScope();
            boolean family = false;
            if (!scope.isEmpty())
                for (Source candidate : prepare().ordered)
                    if (candidate.poolScope().equals(scope) && sharedId(candidate, pool) != null) { family = true; break; }
            if (!family && !scope.isEmpty() && sharedId(source, pool) != null) family = true;
            String key = family ? scope + pool : pool;
            JsonNode stored = sheet.path("resources").get(key);
            if (stored != null && stored.isNumber()) return stored.doubleValue();
            // The last active source sharing the pool in v1's resource order defines it.
            Source definition = null;
            String id = null;
            for (Source candidate : prepare().ordered) {
                if (!candidate.active() || !(candidate.poolScope() + pool).equals(key)) continue;
                String shared = sharedId(candidate, pool);
                if (shared != null && (definition == null || candidate.poolOrder() >= definition.poolOrder())) { definition = candidate; id = shared; }
            }
            if (definition == null)
                throw new EvaluationException("reference", "Resource unavailable: no active v2 source shares the pool \"" + pool + "\"");
            return new Exec(definition, computing).initialValue(id);
        }

        private static String sharedId(Source source, String pool) {
            for (SourceAutomation.Declaration resource : source.v2().declarations().resources())
                if (pool.equals(resource.pool())) return resource.id();
            return null;
        }

        private <T> T guarded(String key, String path, Supplier<T> work) {
            if (!computing.add(key)) throw fail(path, "cycle", "Resource \"" + key + "\" depends on itself");
            try {
                return work.get();
            } finally {
                computing.remove(key);
            }
        }

        private Double resourceMax(String id) {
            Declaration declaration = declarationsOf(source).resources().get(id);
            JsonNode max = declaration.step().get("max");
            if (max == null) return null;
            Frame frame = frame();
            String path = declaration.path() + "/max";
            return guarded(source.key() + "/" + id + "/max", path, () -> {
                double value = number(frame, max, path);
                if (value < 0) throw fail(path, "range", "Resource \"" + id + "\" has a negative maximum " + HostValues.numberText(value));
                return value;
            });
        }

        /** The evaluated {@code groupMax} of a declared resource ({@code groupMax} in runtime.ts). */
        private double groupMax(String id) {
            Declaration declaration = declarationsOf(source).resources().get(id);
            Frame frame = frame();
            String path = declaration.path() + "/groupMax";
            return guarded(source.key() + "/" + id + "/groupMax", path, () -> number(frame, declaration.step().get("groupMax"), path));
        }

        private double resourceValue(String id) {
            Declaration declaration = declarationsOf(source).resources().get(id);
            JsonNode pool = declaration.step().get("pool");
            if (pool != null && pool.isTextual()) return poolValue(pool.textValue());
            JsonNode stored = prepare().savedSources.path(source.key()).path("resources").get(id);
            if (stored != null) return stored.doubleValue();
            return initialValue(id);
        }

        /** {@code unclampedInitial}: a declared resource's initial value, at least 0, not clamped to its maximum (v1's rest reset). */
        private double unclampedInitial(String id) {
            Declaration declaration = declarationsOf(source).resources().get(id);
            Declared all = declarationsOf(source);
            Frame frame = new Frame(new Declared(Map.of(), all.bindings(), all.states(), all.modes()), new LinkedHashMap<>(), new LinkedHashMap<>(), 1);
            String path = declaration.path() + "/initial";
            return guarded(source.key() + "/" + id, path, () -> Math.max(0, number(frame, declaration.step().get("initial"), path)));
        }

        /** Task RD3: the value a period reset gives a declared resource, {@code max(0, reset.to)} else its unclamped initial value. */
        private double resetTarget(String id) {
            Declaration declaration = declarationsOf(source).resources().get(id);
            JsonNode to = declaration.step().path("reset").get("to");
            if (to == null) return unclampedInitial(id);
            Frame frame = frame();
            String path = declaration.path() + "/reset/to";
            return guarded(source.key() + "/" + id + "/reset/to", path, () -> Math.max(0, number(frame, to, path)));
        }

        /** {@code initialValue}: a declared resource's initial value, clamped to its maximum. */
        private double initialValue(String id) {
            Declaration declaration = declarationsOf(source).resources().get(id);
            Declared all = declarationsOf(source);
            Frame frame = new Frame(new Declared(Map.of(), all.bindings(), all.states(), all.modes()), new LinkedHashMap<>(), new LinkedHashMap<>(), 1);
            String path = declaration.path() + "/initial";
            return guarded(source.key() + "/" + id, path, () -> {
                double initial = Math.max(0, number(frame, declaration.step().get("initial"), path));
                Double max = resourceMax(id);
                return max == null ? initial : Math.min(initial, max);
            });
        }

        private Object stateValue(String id) {
            Declaration declaration = declarationsOf(source).states().get(id);
            JsonNode stored = prepare().savedSources.path(source.key()).path("state").get(id);
            JsonNode type = declaration.step().get("valueType");
            // An optional state (task N2) reads as an optional value: absent while it holds none and declares no initial value.
            boolean optional = Js.truthy(declaration.step().get("optional"));
            if (stored != null) {
                Object value = adapt(HostValues.fromJson(stored), type, "Saved state \"" + id + "\"");
                return optional ? HostValues.Opt.of(value) : value;
            }
            if (!declaration.step().has("initial")) return HostValues.Opt.ABSENT;
            Declared all = declarationsOf(source);
            Frame frame = new Frame(new Declared(all.resources(), all.bindings(), Map.of(), all.modes()), new LinkedHashMap<>(), new LinkedHashMap<>(), 1);
            String path = declaration.path() + "/initial";
            Object initial = at(path, () -> adapt(HostEvaluator.evaluateValue(declaration.step().get("initial"), env(frame)), type, "Value"));
            return optional ? HostValues.Opt.of(initial) : initial;
        }
    }

    /** {@code adapt} for the storable state types: scalars, enums and arrays of them. */
    static Object adapt(Object value, JsonNode type, String where) {
        if (type != null && type.isTextual()) {
            switch (type.textValue()) {
                case "number" -> { return HostEvaluator.number(value, where); }
                case "boolean" -> { return HostEvaluator.bool(value, where); }
                case "string" -> {
                    if (value instanceof String) return value;
                    throw new EvaluationException("type", where + ": expected a string, got " + HostValues.describe(value));
                }
                default -> { }
            }
        } else if (type != null && type.isObject()) {
            if (type.has("enum")) {
                if (value instanceof String text) for (JsonNode option : type.get("enum")) if (text.equals(option.asText(null))) return value;
                throw new EvaluationException("type", where + ": expected one of " + Js.stringify(type.get("enum")) + ", got " + HostValues.describe(value));
            }
            if (type.has("array")) {
                if (!(value instanceof List<?> list)) throw new EvaluationException("type", where + ": expected an array, got " + HostValues.describe(value));
                double max = type.path("maxItems").asDouble();
                if (list.size() > max)
                    throw new EvaluationException("type", where + ": expected at most " + HostValues.numberText(max) + " items, got " + HostValues.describe(value));
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < list.size(); i++) out.add(adapt(list.get(i), type.get("array"), where + "[" + i + "]"));
                return Collections.unmodifiableList(out);
            }
        }
        throw new EvaluationException("unsupported", where + ": the host does not read values of type " + (type == null ? "undefined" : Js.stringify(type)));
    }

    /** The entity kinds a source creates ({@code createEntity} at any depth; {@code declarationsOf} in runtime.ts). */
    private static Set<String> entityKinds(Source source) {
        Set<String> kinds = new LinkedHashSet<>();
        for (SourceAutomation.Rule rule : source.v2().rules()) entityKinds(rule.steps(), kinds);
        return kinds;
    }

    private static void entityKinds(JsonNode steps, Set<String> kinds) {
        if (steps == null || !steps.isArray()) return;
        for (JsonNode step : steps) {
            if ("createEntity".equals(step.path("type").asText(null)) && step.path("kind").isTextual()) kinds.add(step.get("kind").textValue());
            for (JsonNode nested : SourceAutomation.nestedSteps(step)) entityKinds(nested, kinds);
        }
    }

    /** An entity's saved record ({@code entity(ref)} in runtime.ts): its ID, kind, name and stats; a missing one fails. */
    private HostValues.Fields savedEntity(HostValues.EntityHandle ref) {
        for (JsonNode entity : prepare().savedSources.path(ref.source()).path("entities")) {
            if (!ref.id().equals(entity.path("id").asText(null))) continue;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", entity.path("id").asText());
            out.put("kind", entity.path("kind").asText(""));
            out.put("name", entity.path("name").asText(""));
            Map<String, Object> stats = new LinkedHashMap<>();
            JsonNode saved = entity.path("stats");
            if (saved.isObject()) for (String key : Js.keys(saved))
                if (saved.get(key).isNumber()) stats.put(key, saved.get(key).doubleValue());
            out.put("stats", stats);
            return HostValues.record(out);
        }
        throw new EvaluationException("reference", "Entity \"" + ref.id() + "\" no longer exists");
    }

    private HostActor hostActor() {
        if (actor == null) actor = HostActor.fromSheet(sheet, "self", stats);
        return actor;
    }

    private SheetQueries sheetQueries() {
        if (queries == null) queries = SheetQueries.fromSheet(sheet, disabledActors);
        return queries;
    }

    private HostValues.Fields characterRoot() {
        if (character == null) character = SheetQueries.characterOf(sheet);
        return character;
    }
}
