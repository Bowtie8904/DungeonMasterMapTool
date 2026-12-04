package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates and replays the host-supported subset of a staged automation workflow.
 * The caller supplies deep copies of the acting and target sheets; no host state is mutated here.
 */
final class AutomationBatch {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** A shared pool key: a pool ID, optionally after a Copycat borrowed card's {@code Copycat/<card>/} prefix. */
    /** A pool ID, a Copycat borrowed card's prefixed pool ID, or (task Z1) a mirror {@code source:<actor>:<pool>} of another character's pool. */
    private static final java.util.regex.Pattern POOL_KEY = java.util.regex.Pattern.compile(
            "(?:Copycat/[^/]{1,240}/)?[A-Za-z0-9_-]{1,128}|source:[A-Za-z0-9_-]{1,200}:[A-Za-z0-9_-]{1,128}");
    static final int MAX_OPERATIONS = 1000;
    static final int MAX_BATCH_BYTES = 512 * 1024;
    private static final Set<String> SOURCE_KINDS = Set.of("feature", "heritage", "card", "spell", "borrowed",
            "weapon", "armor", "item", "training", "effect", "effectFeature");
    private static final Set<String> RESET_PERIODS = Set.of("rest", "shortRest", "longRest", "scene", "session");
    private static final Set<String> EFFECT_EVENTS = Set.of("rest.started", "rest.move", "rest.completed", "scene.ended",
            "session.started", "damage.before", "damage.after", "damage.dealt", "hp.marked", "action.used", "attack.made",
            "effect.applied", "effect.removed");
    private static final Set<String> OPERATIONS = Set.of("spend", "change", "changeFear", "use", "consumeItem",
            "setState", "applyEffect", "removeEffect", "createEntity", "updateEntity", "removeEntity", "setMode",
            "clearMode", "report", "roll", "chatRoll", "damageRoll", "table", "editDice", "requestRoll",
            "rollModifier", "rollOutcome", "dualityDice", "rollReward", "repostRoll", "grant", "startCountdown", "hostRoll", "borrowCard", "moveCard", "replaceAncestry", "refreshUses", "rerollRestDie", "restoreUse", "helpAlly");
    /** Task I5: the effect lifetime that only sheet edit mode ends (it reverses the effect's {@code permanentGrants}). */
    static final String PERMANENT = "permanent";
    /** Task I5: the most slots one recorded permanent grant adds, and the most a track holds after it. */
    static final int MAX_PERMANENT_GRANT = 100;
    static final int MAX_TRACK_SLOTS = 1000;

    static final class Rejection extends RuntimeException {
        private final int status;
        private final String actorId;

        Rejection(int status, String message, String actorId) {
            super(message == null || message.isBlank() ? "Automation batch was rejected." : message);
            this.status = status;
            this.actorId = actorId;
        }

        int status() { return status; }
        String actorId() { return actorId; }
    }

    /**
     * {@code reposted}: new roll messages of {@code repostRoll} operations (task H1), without id and time, which the caller posts
     * after the batch's own messages in the same store transaction.
     * {@code countdowns}: the GM countdowns the batch starts (task I5 {@code startCountdown}), in order; the caller adds them to
     * the session with new IDs in the batch's store transaction. {@code hostRolls}: the chat rolls the host rolls and posts with
     * the batch (task I5 {@code hostRoll}).
     */
    record Result(int fear, boolean fearChanged, Set<String> changedActors, Set<String> stockChanged,
                  List<String> reports, ObjectNode postedRoll, List<Message> messages, List<List<String>> postedReports,
                  List<InviterGain> inviterGains, List<ObjectNode> reposted, List<NewCountdown> countdowns, List<HostRoll> hostRolls,
                  List<Borrowing> borrowings, List<Help> helps, List<AncestryChange> ancestries, List<RestReroll> restRerolls,
                  List<LineCorrection> lineCorrections) {
        Result(int fear, boolean fearChanged, Set<String> changedActors, Set<String> stockChanged, List<String> reports) {
            this(fear, fearChanged, changedActors, stockChanged, reports, null, null, List.of(List.of()), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    /**
     * Task Z2 ({@code rerollRestDie}, v1 {@code restReroll}): the die {@code die} of the rest report {@code message} rerolled by the
     * sheet to {@code rolled}, which showed {@code previous}. The caller checks the stored report (its die not rerolled yet and still
     * showing {@code previous}, else 409) and applies the higher value to it and to the resting character's track in the batch's
     * transaction.
     */
    record RestReroll(String source, long messageId, long messageTs, int die, String expression, int previous, int rolled) { }

    /**
     * Task I6 ({@code replaceAncestry}): the acting character's ancestry becomes {@code ancestry}, keeping only its feature
     * {@code feature}. The batch checks that the ancestry and kept feature the run read are still the saved sheet's; the caller,
     * which holds the served ancestry catalog, replaces the heritage rows in the batch's transaction ({@code AncestryReplacement}).
     */
    record AncestryChange(String source, String ancestry, String feature) { }

    /**
     * Task K1: the help a batch gives (the {@code helpAlly} operation of a help rule): the rule's source, the ally, the rule's own
     * die and Spellcast restriction, and the Hope the rule's run spent before it. The caller gives the ally the help effect (the die
     * raised by the helper's help declarations), the helper's Evasion and the Help an Ally announcement in the batch's transaction.
     */
    record Help(String source, String ally, int die, boolean spellcastOnly, int hopeSpent) { }

    /**
     * Task I5: a chat roll the host rolls and posts with the batch ({@code requestChatRoll {host: true}}): {@code count} dice of
     * {@code sides} plus {@code bonus}, a damage roll when {@code damage} is set, labelled {@code label}, with the card line
     * {@code consequence} ({@code {result}} becomes the total, {@code {fear}} the GM's Fear after the batch), from {@code source}.
     */
    record HostRoll(String source, String label, int count, int sides, int bonus, String damage, String consequence) { }

    /**
     * Task J3 (`borrowCard`): the acting character's card row {@code source} borrows the card {@code card} (printed level
     * {@code level}, at most {@code maxLevel}) of the character {@code actor}. The caller, which holds the campaign and the catalog,
     * checks the lender and the card against its own data and installs the copy in the batch's store transaction.
     */
    record Borrowing(String source, String actor, String card, int level, int maxLevel) { }

    /** Task I5: a countdown a batch starts at {@code start}, named {@code name} (1-100 characters without control characters). */
    record NewCountdown(String name, int start) { }
    /** A client-supplied action report; {@code rollSource} is null or a validated {name, text, source} object. */
    /**
     * Task G3c: a change of the inviting character's Hope or gold whose applied amount differs from the amount the claimant's report
     * line names (the live sheet capped it). Task TX2a: the host rebuilds that report line from these fields (TextTemplates), it does
     * not edit the shown text.
     */
    record InviterGain(String track, String operation, int reported, int applied, int index) {
        InviterGain at(int operation) { return new InviterGain(track, this.operation, reported, applied, operation); }
    }

    /**
     * Task TX4: a claimant's report line {@code reported} that states a change of the inviting character's track the live sheet applied
     * differently, and the line {@code applied} restated from the report step's template and values with the applied amount (the
     * report operation's {@code template}, {@code values} and {@code changes}), never by editing the shown text.
     */
    record LineCorrection(String reported, String applied) { }

    record Message(String title, List<String> lines, ObjectNode rollSource, ObjectNode followUp, Invite invite) {
        Message(String title, List<String> lines, ObjectNode rollSource) { this(title, lines, rollSource, null, null); }
        Message(String title, List<String> lines, ObjectNode rollSource, ObjectNode followUp) { this(title, lines, rollSource, followUp, null); }
    }

    /**
     * A report's invitation (task G3b2), resolved against the batch's runs: the inviting run's source key and name, its rule's
     * {@code invite} and the claim rules it names (read through the source's v2 automation, P4). The caller attaches them to the
     * report's chat message as v1's {@code actionBenefits}.
     */
    record Invite(String source, String name, String rule, JsonNode invite, List<JsonNode> claims) { }

    /**
     * A claim batch (task G3b2): the acting character claims a benefit of another character's chat report. {@code sourceActorId}
     * is the inviting character; {@code rules}, {@code kind} and {@code name} are the claim rules the host stored with the report
     * (validated v2 automation) and their source's kind and name, which the batch's workflow source must declare. The batch may
     * change the claimant's own tracks and effects and, beside them, hp, stress, armor and hope of the inviting character
     * (task G3c); effects it applies come from the inviting character.
     */
    record Claim(String sourceActorId, dmmt.online.automation.SourceAutomation.V2 rules, String kind, String name) { }
    /** The inviting character tracks a claim {@code change} may mark or gain (task G3c); the validator checks the same set. */
    private static final Set<String> CLAIM_SOURCE_TRACKS = Set.of("hp", "stress", "armor", "hope");
    private static final Set<String> CLAIM_OPERATIONS = Set.of("spend", "change", "applyEffect", "removeEffect", "report", "roll");
    static final int MAX_MESSAGES = 20;
    static final int MAX_MESSAGE_LINES = 100;

    /**
     * The roll already in chat that a batch names (its {@code roll} reference), resolved by the caller: {@code roll} is a
     * copy of the stored roll message, which this class edits and on which it records per-roll claims (G2b); {@code rules} is
     * the validated v2 automation of the workflow source, or null when that source is not v2 (which rejects every posted-roll
     * change and claim); {@code others} reads another declared source's v2 automation (F1); {@code rollerId} is the rolling
     * character and {@code identity} the roll's host-derived identity (`RollIdentity`), which audiences and scopes are checked
     * against.
     */
    record PostedRoll(ObjectNode roll, dmmt.online.automation.SourceAutomation.V2 rules, int maxDice, java.util.Random random,
                      java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> others,
                      Map<String, java.util.Optional<dmmt.online.automation.SourceAutomation.V2>> read, String rollerId, JsonNode identity,
                      boolean otherPlayer) {
        /**
         * {@code otherPlayer} (task K8, audience {@code otherPlayer}): the roll's poster ({@code fromId}) is not the acting character's
         * owner, as the caller decides from the campaign; false where the caller does not know.
         */
        PostedRoll(ObjectNode roll, dmmt.online.automation.SourceAutomation.V2 rules, int maxDice, java.util.Random random,
                   java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> others,
                   Map<String, java.util.Optional<dmmt.online.automation.SourceAutomation.V2>> read, String rollerId, JsonNode identity) {
            this(roll, rules, maxDice, random, others, read, rollerId, identity, false);
        }

        PostedRoll(ObjectNode roll, dmmt.online.automation.SourceAutomation.V2 rules, int maxDice, java.util.Random random,
                   java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> others, String rollerId, JsonNode identity,
                   boolean otherPlayer) {
            this(roll, rules, maxDice, random, others, new java.util.HashMap<>(), rollerId, identity, otherPlayer);
        }

        PostedRoll(ObjectNode roll, dmmt.online.automation.SourceAutomation.V2 rules, int maxDice, java.util.Random random) {
            this(roll, rules, maxDice, random, key -> null);
        }

        PostedRoll(ObjectNode roll, dmmt.online.automation.SourceAutomation.V2 rules, int maxDice, java.util.Random random,
                   java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> others) {
            this(roll, rules, maxDice, random, others, roll.path("actorId").asText(""),
                    RollIdentity.derive(MAPPER.createObjectNode(), roll, Set.of()));
        }

        PostedRoll(ObjectNode roll, dmmt.online.automation.SourceAutomation.V2 rules, int maxDice, java.util.Random random,
                   String rollerId, JsonNode identity) {
            this(roll, rules, maxDice, random, key -> null, rollerId, identity);
        }

        PostedRoll(ObjectNode roll, dmmt.online.automation.SourceAutomation.V2 rules, int maxDice, java.util.Random random,
                   java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> others, String rollerId, JsonNode identity) {
            this(roll, rules, maxDice, random, others, new java.util.HashMap<>(), rollerId, identity);
        }

        /**
         * The validated v2 automation of a run's source: the workflow source's, or another declared source's, read once per
         * batch (its step nodes are what the batch counts step usage by).
         */
        dmmt.online.automation.SourceAutomation.V2 rulesOf(String source, String workflowSource) {
            if (source.equals(workflowSource)) return rules;
            return read.computeIfAbsent(source, key -> java.util.Optional.ofNullable(others.apply(key))).orElse(null);
        }
    }

    /**
     * One rule run of a batch (`runs`): its source, rule, label and number of consecutive operations. A batch without
     * `runs` is one run of the workflow source and rule.
     */
    record Run(String source, String rule, String label, int operations) { }
    static final int MAX_RUNS = 100;

    private static List<Run> runs(JsonNode request, int operations, String workflowSource, String workflowRule, String label,
                                  Map<String, SourceMeta> metadata, String actorId) {
        if (!request.has("runs")) return List.of(new Run(workflowSource, workflowRule, label, operations));
        JsonNode value = request.path("runs");
        if (!value.isArray() || value.isEmpty() || value.size() > MAX_RUNS)
            reject(400, "Automation batch runs must be a list of 1 to " + MAX_RUNS + " entries.", actorId);
        List<Run> out = new ArrayList<>();
        int total = 0;
        for (JsonNode item : value) {
            ObjectNode node = object(item, "run");
            closed(node, Set.of("source", "rule", "operations", "label"), Set.of("source", "rule", "operations"));
            String source = text(node.path("source"), "run source", 1, 300);
            if (!metadata.containsKey(source)) reject(400, "A run names a source missing from the batch snapshot.", actorId);
            String rule = localId(node.path("rule"), "run rule ID", actorId);
            int count = boundedInt(node.path("operations"), "run operations", 0, MAX_OPERATIONS, actorId);
            String runLabel = node.has("label") ? text(node.path("label"), "run label", 1, 240) : label;
            total += count;
            out.add(new Run(source, rule, runLabel, count));
        }
        if (total != operations) reject(400, "The batch runs must cover its operations exactly.", actorId);
        if (!out.getFirst().source().equals(workflowSource) || !out.getFirst().rule().equals(workflowRule))
            reject(400, "The first run must be the workflow source and rule.", actorId);
        return List.copyOf(out);
    }
    private record SourceMeta(String kind, String name) { }

    private AutomationBatch() { }

    /** {@link #apply(JsonNode, String, Map, int, PostedRoll, Set)} without a posted roll, for a session without disabled actors. */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear) {
        return apply(request, actorId, sheets, fear, null, Set.of());
    }

    /** Whether the catalog indexes the spell of a domain card by their names ({@code card:<card>/<spell>}). */
    interface CatalogSpells { boolean indexes(String card, String spell); }

    /**
     * @param posted         the roll already in chat that the batch changes, or null
     * @param disabledActors the session's disabled actor IDs ({@link CharacterSheetRules#disabledActors}), which decide
     *                       whether a Copycat borrowed card is active when shared pool writes are checked (task N2)
     */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors) {
        return apply(request, actorId, sheets, fear, posted, disabledActors, (card, spell) -> false);
    }

    /** {@link #apply(JsonNode, String, Map, int, PostedRoll, Set)} for a session without disabled actors. */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted) {
        return apply(request, actorId, sheets, fear, posted, Set.of());
    }

    /** @param catalogSpells whether the catalog indexes an unstored domain-card spell a source declaration names (F1) */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors, CatalogSpells catalogSpells) {
        return apply(request, actorId, sheets, fear, posted, disabledActors, catalogSpells, null);
    }

    /**
     * @param rulesOfSource the validated v2 automation of a declared source by its key (null when it is not a v2 source the
     *                      host resolves), used when the batch names no roll: a run of an after-roll rule must name the roll in
     *                      chat it reacts to, so the host records and checks its per-roll claims, audience and scope (G2b).
     *                      Null skips that check (unit tests without sources).
     */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors, CatalogSpells catalogSpells,
                        java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> rulesOfSource) {
        return apply(request, actorId, sheets, fear, posted, disabledActors, catalogSpells, rulesOfSource, null);
    }

    /** @param claim a claim batch's inviting character and source (task G3b2), or null for an ordinary batch */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors, CatalogSpells catalogSpells,
                        java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> rulesOfSource, Claim claim) {
        // Task TX2b: the label (the rule's, shown as the report title when the client sends no reports) is required, never defaulted.
        closed(request, Set.of("version", "actorId", "source", "rule", "sources", "operations", "label", "roll", "reports", "requestId", "runs", "claim"),
                Set.of("version", "actorId", "source", "rule", "sources", "operations", "label"));
        if (request.has("claim") != (claim != null))
            reject(400, request.has("claim") ? "This host cannot resolve that claim." : "A claim needs its claimed benefit.", actorId);
        checkVersion(request, actorId);
        requestId(request, actorId);
        List<Message> messages = request.has("reports") ? messages(request.path("reports"), actorId) : null;
        if (!text(request.path("actorId"), "actorId", 1, 200).equals(actorId))
            reject(400, "Automation batch actor does not match the authorized character.", actorId);
        ObjectNode sourceInfo = object(request.path("source"), "source");
        closed(sourceInfo, Set.of("key", "name"), Set.of("key", "name"));
        String sourceKey = text(sourceInfo.path("key"), "source.key", 1, 300);
        String sourceName = text(sourceInfo.path("name"), "source.name", 1, 1024);
        String ruleId = localId(request.path("rule"), "rule ID", actorId);
        String label = text(request.path("label"), "label", 1, 240);
        if (sheets.isEmpty() || !sheets.containsKey(actorId))
            reject(400, "The acting character sheet is unavailable.", actorId);
        ObjectNode actingSheet = sheets.get(actorId);
        Map<String, ObjectNode> originals = new LinkedHashMap<>();
        sheets.forEach((id, sheet) -> originals.put(id, sheet.deepCopy()));
        Map<String, SourceMeta> sourceMetadata = claim == null
                ? validateSources(request.path("sources"), actingSheet, sourceKey, actorId, catalogSpells)
                : claimSources(request.path("sources"), claim, sourceKey, ruleId, actorId);
        JsonNode operations = request.path("operations");
        if (!operations.isArray()) reject(400, "Automation batch operations must be an array.", actorId);
        if (operations.size() > MAX_OPERATIONS)
            reject(413, "Automation batch contains more than " + MAX_OPERATIONS + " operations.", actorId);
        if (claim != null) checkClaimOperations(request, operations, actorId, claim.sourceActorId());
        if (request.has("roll")) checkRollReference(request, posted, actorId);
        List<Run> runs = runs(request, operations.size(), sourceKey, ruleId, label, sourceMetadata, actorId);
        if (messages != null) {
            final PostedRoll roll = posted;
            java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> reader = claim != null ? key -> null
                    : roll != null ? key -> roll.rulesOf(key, sourceKey) : rulesOfSource;
            messages = resolveFollowUps(messages, runs, sourceKey, sourceName, sourceMetadata, reader, actorId);
            messages = resolveInvites(messages, runs, sourceKey, sourceName, sourceMetadata, reader, actorId);
        }
        // G2b: every run of an after-roll rule claims the roll in chat, all in its one featureUses list, so two runs that share a
        // claim or claim group reject the batch; a batch whose runs include one must name the roll.
        for (Run run : runs) {
            dmmt.online.automation.SourceAutomation.V2 runRules = posted != null ? posted.rulesOf(run.source(), sourceKey)
                    : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
            if (!isAfterRollRule(runRules, run.rule())) continue;
            if (posted == null || !request.has("roll"))
                reject(400, "An after-roll rule must name the roll in chat it reacts to.", actorId);
            claimRoll(posted, runRules, run.source(), run.rule(), actorId);
        }

        Set<String> changed = new java.util.LinkedHashSet<>();
        // Task K8: effects this batch applied; a replaceSourceEverywhere sweep removes only effects held before the batch, so one
        // batch can apply the caster's effect to several characters (v1 swept once before applying to every target).
        Set<String> appliedEffects = new java.util.HashSet<>();
        Set<String> stockChanged = new java.util.LinkedHashSet<>();
        // Inventory rows a consumeItem emptied: like v1's useConsumableUnit they leave the sheet once the whole batch applied.
        List<Object[]> emptied = new ArrayList<>();
        List<String> reports = new ArrayList<>();
        List<List<String>> postedReports = new ArrayList<>();
        // Task G3c: {staged, applied} Hope of a claim's gain for the inviting character, when its live sheet capped it differently.
        List<InviterGain> inviterGains = new ArrayList<>();
        List<LineCorrection> lineCorrections = new ArrayList<>();
        // Task H1: rolls the batch posts again without some of their dice (repostRoll).
        List<ObjectNode> reposted = new ArrayList<>();
        for (int r = 0; r < runs.size(); r++) postedReports.add(new ArrayList<>());
        Map<String, Double> sourceResources = new LinkedHashMap<>();
        // Step usage per (source, rule) across the whole batch: a rule repeated in several runs shares its allowances.
        Map<String, Map<JsonNode, Integer>> stepUsesByRule = new java.util.HashMap<>();
        int nextFear = fear;
        List<NewCountdown> countdowns = new ArrayList<>();
        List<HostRoll> hostRolls = new ArrayList<>();
        List<Borrowing> borrowings = new ArrayList<>();
        List<Help> helps = new ArrayList<>();
        List<AncestryChange> ancestries = new ArrayList<>();
        List<RestReroll> restRerolls = new ArrayList<>();
        int runIndex = 0;
        int runStart = 0;
        int runEnd = runs.getFirst().operations();
        for (int i = 0; i < operations.size(); i++) {
            JsonNode op = operations.get(i);
            // Each run's posted-roll changes are authorized by its own source and rule, with its own step allowances.
            while (i >= runEnd) {
                runStart = runEnd;
                runEnd += runs.get(++runIndex).operations();
            }
            Run run = runs.get(runIndex);
            Map<JsonNode, Integer> stepUses = stepUsesByRule.computeIfAbsent(run.source() + "\n" + run.rule(),
                    key -> new java.util.IdentityHashMap<>());
            List<String> runPosted = postedReports.get(runIndex);
            if (!op.isObject()) reject(400, "Operation " + i + " must be an object.", actorId);
            String type = text(op.path("type"), "operations/" + i + "/type", 1, 80);
            if (!OPERATIONS.contains(type))
                reject(400, "Automation operation \"" + type + "\" is not supported by this host.", actorId);
            switch (type) {
                case "spend", "change" -> {
                    // Pool and state writes are checked from the running source of the operation's own run (F1 multi-run batches).
                    int gainsBefore = inviterGains.size();
                    validateResourceOp(op, type, sheets, sourceMetadata, sourceResources, changed, actorId, nextFear, disabledActors, run.source(),
                            claim == null ? null : claim.sourceActorId(), inviterGains);
                    for (int g = gainsBefore; g < inviterGains.size(); g++) inviterGains.set(g, inviterGains.get(g).at(i));
                    if (claim == null) reports.addAll(targetArmorCleared(op, type, sheets, actorId, nextFear, disabledActors));
                }
                case "changeFear" -> {
                    closed(op, Set.of("type", "operation", "requested", "before", "after"),
                            Set.of("type", "operation", "requested", "before", "after"));
                    // Task I5: the GM's Fear is shared state other players change all the time, so a gain or clear applies to the
                    // live pool, as v1's host did (it gave Fear up to the maximum and refused to remove more Fear than the pool
                    // holds), instead of requiring the pool the browser read. `before` and `after` are the browser's view only.
                    int before = boundedInt(op.path("before"), "Fear before", 0, Campaign.MAX_FEAR, actorId);
                    int amount = boundedInt(op.path("requested"), "Fear amount", 0, 1000000, actorId);
                    String action = oneOf(op.path("operation"), "operation", Set.of("gain", "clear", "set"), actorId);
                    if (action.equals("set") && amount > Campaign.MAX_FEAR)
                        reject(400, "Fear cannot exceed " + Campaign.MAX_FEAR + ".", actorId);
                    if (action.equals("clear") && amount > nextFear)
                        reject(409, "The GM has only " + nextFear + " Fear now. Reopen the action and try again.", actorId);
                    int expected = action.equals("set") ? amount
                            : action.equals("gain") ? Math.min(Campaign.MAX_FEAR, before + amount) : Math.max(0, before - amount);
                    // The browser's own result must still follow from the pool it read.
                    checkAfter(op.path("after"), expected, "Fear", actorId);
                    nextFear = action.equals("set") ? amount
                            : action.equals("gain") ? Math.min(Campaign.MAX_FEAR, nextFear + amount) : nextFear - amount;
                }
                case "use" -> {
                    closed(op, Set.of("type", "source", "counter", "used", "max", "per"),
                            Set.of("type", "source", "counter", "used", "max", "per"));
                    String key = sourceKey(op, sourceMetadata, actorId);
                    String counter = localId(op.path("counter"), "counter", actorId);
                    int used = boundedInt(op.path("used"), "counter used", 1, 1000000, actorId);
                    int max = boundedInt(op.path("max"), "counter maximum", 0, 1000000, actorId);
                    String per = oneOf(op.path("per"), "counter reset", RESET_PERIODS, actorId);
                    ObjectNode sheet = sheetForSource(sheets, key, actorId);
                    ObjectNode record = sourceRecord(sheet, key, sourceMetadata, actorId);
                    ObjectNode counters = map(record, "counters", actorId);
                    JsonNode previous = counters.get(counter);
                    int prior = previous == null ? 0 : boundedInt(previous.path("used"), "saved counter use", 0, 1000000, actorId);
                    if (used != prior + 1 || used > max)
                        reject(409, "The source counter changed or is exhausted. Reopen the action and try again.", actorId);
                    putBounded(counters, counter, MAPPER.createObjectNode().put("used", used).put("per", per), actorId, "counter");
                    changed.add(ownerActor(sheets, sheet));
                }
                case "consumeItem" -> {
                    closed(op, Set.of("type", "source", "amount", "before", "after"),
                            Set.of("type", "source", "amount", "before", "after"));
                    String key = sourceKey(op, sourceMetadata, actorId);
                    int amount = boundedInt(op.path("amount"), "item amount", 1, 1000000, actorId);
                    int before = boundedInt(op.path("before"), "item quantity", 0, 1000000, actorId);
                    int after = boundedInt(op.path("after"), "item quantity", 0, 1000000, actorId);
                    ObjectNode sheet = sheetForSource(sheets, key, actorId);
                    ObjectNode row = findRow(sheet, key);
                    if (row == null || !key.equals(row.path("instanceId").asText()))
                        reject(400, "The item source is no longer on the character sheet.", actorId);
                    int actual = boundedInt(row.path("qty"), "saved item quantity", 0, 1000000, actorId);
                    if (actual != before) reject(409, "The item quantity changed. Reopen the action and try again.", actorId);
                    if (after != before - amount) reject(400, "Item consumption result is invalid.", actorId);
                    row.put("qty", after);
                    if (after == 0) emptied.add(new Object[] {sheet, row});
                    sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
                    changed.add(ownerActor(sheets, sheet));
                    stockChanged.add(ownerActor(sheets, sheet));
                }
                case "setState" -> {
                    boolean clear = op.has("clear");
                    // Task N2: {clear: true} removes the value of an optional state instead of setting one.
                    if (clear) closed(op, Set.of("type", "source", "state", "clear"), Set.of("type", "source", "state", "clear"));
                    else closed(op, Set.of("type", "source", "state", "value"), Set.of("type", "source", "state", "value"));
                    String key = sourceKey(op, sourceMetadata, actorId);
                    String id = localId(op.path("state"), "state", actorId);
                    ObjectNode sheet = sheetForSource(sheets, key, actorId);
                    ObjectNode record = sourceRecord(sheet, key, sourceMetadata, actorId);
                    ObjectNode states = map(record, "state", actorId);
                    if (clear && (!op.path("clear").isBoolean() || !op.path("clear").booleanValue()))
                        reject(400, "A state clear must be {\"clear\": true}.", actorId);
                    // Task N2: only the workflow's own runnable v2 source writes its declared state, with the declared type;
                    // clear only an optional state.
                    try {
                        CharacterSheetRules.stateWrite(sheet, nextFear, disabledActors, key, run.source(), id, clear, op.path("value"));
                    } catch (IllegalArgumentException e) {
                        throw new Rejection(400, e.getMessage(), actorId);
                    }
                    if (clear) {
                        states.remove(id);
                        changed.add(ownerActor(sheets, sheet));
                        continue;
                    }
                    validateStateValue(op.path("value"), "state value", actorId);
                    if (!states.has(id) && states.size() >= 1000) reject(400, "A source holds at most 1000 state entries.", actorId);
                    putBounded(states, id, op.path("value").deepCopy(), actorId, "state");
                    changed.add(ownerActor(sheets, sheet));
                }
                case "applyEffect", "removeEffect" -> {
                    String holder = text(op.path("holder"), "effect holder", 1, 500);
                    if (holder.startsWith("entity:"))
                        reject(400, "Effects held by temporary entities cannot be committed.", actorId);
                    String targetId = holder;
                    ObjectNode target = targetSheet(sheets, targetId, actorId);
                    if (type.equals("applyEffect")) {
                        closed(op, Set.of("type", "holder", "id", "source", "effect", "params"),
                                Set.of("type", "holder", "id", "source", "effect", "params"));
                        String key = sourceKey(op, sourceMetadata, actorId);
                        // A claim's source is the inviting character's, checked against their sheet (claimSources).
                        if (claim == null) validateSourceOwner(sheets, key, sourceMetadata, actorId);
                        String id = text(op.path("id"), "effect id", 1, 300);
                        JsonNode definition = op.path("effect");
                        validateEffect(definition, actorId);
                        // Task Z1: the host creates an itemHolder grant's item, so only an action rule of the run's own source that
                        // applies that grant may give it (as a help or ancestry step).
                        if ("itemHolder".equals(definition.path("linked").path("to").asText())) {
                            dmmt.online.automation.SourceAutomation.V2 runRules = posted != null ? posted.rulesOf(run.source(), sourceKey)
                                    : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
                            if (claim != null || !key.equals(run.source())
                                    || !declaresLinkedItem(runRules, run.rule(), definition.path("key").asText()))
                                reject(403, "This rule cannot create a linked item.", actorId);
                        }
                        ArrayNode effects = array(target, "effects");
                        if (effects.size() >= 1000) reject(400, "A character can hold at most 1000 effects.", actorId);
                        if (findEffect(effects, id) >= 0) reject(409, "That effect already exists; reopen the action and try again.", actorId);
                        ObjectNode effect = (ObjectNode) definition.deepCopy();
                        effect.put("id", id);
                        effect.put("until", definition.path("duration").asText());
                        effect.remove("duration");
                        // A batch can hold runs of several sources: each effect is named after its own source.
                        String effectSource = key.equals(sourceKey) ? sourceName : sourceMetadata.get(key).name();
                        if (effectSource.isBlank())
                            reject(400, "An effect's source must be declared with a name.", actorId);
                        effect.put("source", effectSource);
                        // A claimed benefit's effect comes from the inviting character, as v1's claim names its caster.
                        effect.put("sourceActorId", claim == null ? actorId : claim.sourceActorId());
                        effect.put("sourceKey", key);
                        // Task J1: the replacement weapon is generated (no attachments, not unequipped, the character's own).
                        if (effect.path("weapon") instanceof ObjectNode weapon) weapon.put("generated", "effect");
                        if (!op.path("params").isObject() || op.path("params").size() > 1000)
                            reject(400, "Effect parameters must be an object with at most 1000 entries.", actorId);
                        validateBoundedJson(op.path("params"), 0, actorId);
                        effect.set("params", op.path("params").deepCopy());
                        // Task K8: the caster's earlier effect leaves the holder too, also where the sheet could not see it (an
                        // NPC token is known by identity only), as v1's sweep included the target.
                        if ("replaceSourceEverywhere".equals(effect.path("stacking").asText()))
                            removeCasterEffects(target, effect.path("key").asText(), key, effect.path("sourceActorId").asText(), appliedEffects);
                        rejectStackConflict(effects, effect, actorId);
                        effects.add(effect);
                        appliedEffects.add(id);
                        // Task K8 (v1 exclusiveSource): the caster's effect of this key and source leaves every other character
                        // the batch holds (the caller loads every active character's saved sheet that holds one); the runtime
                        // replaced it on the holder only (as replaceSource), so the other characters' copies are the host's.
                        if ("replaceSourceEverywhere".equals(effect.path("stacking").asText()))
                            for (Map.Entry<String, ObjectNode> other : sheets.entrySet())
                                if (!other.getKey().equals(targetId)
                                        && removeCasterEffects(other.getValue(), effect.path("key").asText(), key, effect.path("sourceActorId").asText(), appliedEffects))
                                    changed.add(other.getKey());
                    } else {
                        closed(op, Set.of("type", "holder", "id", "key", "reason"),
                                Set.of("type", "holder", "id", "key", "reason"));
                        String id = text(op.path("id"), "effect id", 1, 300);
                        String key = text(op.path("key"), "effect key", 1, 240);
                        oneOf(op.path("reason"), "effect removal reason",
                                Set.of("replaced", "removed", "mode changed", "holder removed"), actorId);
                        ArrayNode effects = array(target, "effects");
                        int index = findEffect(effects, id);
                        // A v1 effect has no key: the browser runtime reads it by its name (dispatch.ts), so the host does too.
                        if (index < 0 || !key.equals(effectKey(effects.get(index))))
                            reject(409, "The effect changed while this workflow was running. Reopen the action and try again.", actorId);
                        JsonNode effect = effects.get(index);
                        if (effect.path("dmManaged").asBoolean(false))
                            reject(403, "Only the DM can remove this managed effect.", actorId);
                        if (PERMANENT.equals(effect.path("until").asText()))
                            reject(403, "A permanent effect can only be removed in sheet edit mode.", actorId);
                        // Task K8: another character's effect may also go when this batch replaces it, putting an effect of the same
                        // key on the same character (v1's host replaced a unique effect of any caster by name).
                        if (!actorId.equals(targetId) && !actorId.equals(effect.path("sourceActorId").asText())
                                && !replacedLater(operations, i, targetId, key))
                            reject(403, "You can remove only effects created by this character from another character.", actorId);
                        effects.remove(index);
                    }
                    changed.add(targetId);
                }
                case "createEntity", "updateEntity", "removeEntity", "setMode", "clearMode" -> {
                    applyEntityOp(op, type, sheets, sourceMetadata, changed, actorId);
                }
                case "grant" -> {
                    if (claim != null) reject(400, "A claim cannot grant permanent slots.", actorId);
                    applyPermanentGrant(op, sheets, sourceMetadata, actorId);
                    changed.add(actorId);
                }
                case "moveCard" -> {
                    if (claim != null) reject(400, "A claim cannot move cards.", actorId);
                    applyCardMove(op, sheets, sourceMetadata, actorId);
                    changed.add(actorId);
                }
                case "replaceAncestry" -> {
                    // Task I6: checked here against the saved sheet; the caller replaces the rows from its ancestry catalog.
                    if (claim != null) reject(400, "A claim cannot replace the ancestry.", actorId);
                    closed(op, Set.of("type", "source", "ancestry", "feature", "from"), Set.of("type", "source", "ancestry", "feature", "from"));
                    String key = sourceKey(op, sourceMetadata, actorId);
                    // Only an action rule of the run's own source that declares the step may replace the ancestry (as a help step's):
                    // the host's save check keeps free ancestry changes to testing characters (CharacterSheetRules).
                    if (!key.equals(run.source())) reject(400, "An ancestry replacement must come from the source of its rule.", actorId);
                    dmmt.online.automation.SourceAutomation.V2 runRules = posted != null ? posted.rulesOf(run.source(), sourceKey)
                            : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
                    if (!declaresStep(runRules, run.rule(), "replaceAncestry"))
                        reject(403, "This rule cannot replace the ancestry.", actorId);
                    String ancestry = text(op.path("ancestry"), "ancestry", 1, 500);
                    String feature = text(op.path("feature"), "ancestry feature", 1, 240);
                    ObjectNode from = object(op.path("from"), "from");
                    closed(from, Set.of("ancestry", "feature"), Set.of("ancestry"));
                    if (!ancestries.isEmpty()) reject(400, "A batch replaces the ancestry once.", actorId);
                    ObjectNode sheet = sheets.get(actorId);
                    JsonNode kept = sheet.get("ancestryFeature");
                    boolean keptNone = kept == null || kept.isNull();
                    if (!text(from.path("ancestry"), "previous ancestry", 0, 500).equals(sheet.path("ancestry").asText(""))
                            || from.has("feature") == keptNone || from.has("feature") && !from.get("feature").equals(kept))
                        reject(409, "The character's ancestry changed while this workflow was running. Reopen the action and try again.", actorId);
                    ancestries.add(new AncestryChange(key, ancestry, feature));
                    changed.add(actorId);
                }
                case "refreshUses" -> {
                    // Task Z2 (v1 refreshUses): the acting character's spent uses of a short (or also a long) rest's periods are
                    // cleared on every other source: the v1 usage map and every saved counter, legacy mirrors included.
                    if (claim != null) reject(400, "A claim cannot refresh uses.", actorId);
                    closed(op, Set.of("type", "source", "through", "refreshed"), Set.of("type", "source", "through", "refreshed"));
                    String key = sourceKey(op, sourceMetadata, actorId);
                    if (!key.equals(run.source())) reject(400, "A use refresh must come from the source of its rule.", actorId);
                    String through = oneOf(op.path("through"), "refresh period", Set.of("short", "long"), actorId);
                    boundedInt(op.path("refreshed"), "refreshed uses", 0, 1000000, actorId);
                    dmmt.online.automation.SourceAutomation.V2 runRules = posted != null ? posted.rulesOf(run.source(), sourceKey)
                            : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
                    if (!declaresStep(runRules, run.rule(), "refreshUses", "through", through))
                        reject(403, "This rule cannot refresh uses.", actorId);
                    Set<String> periods = "long".equals(through) ? Set.of("shortRest", "rest", "longRest") : Set.of("shortRest", "rest");
                    ObjectNode sheet = sheets.get(actorId);
                    // The running source keeps its own use, as v1 skips the acting key and the browser its legacy key.
                    String own = legacyUsageKey(sourceMetadata.get(key));
                    if (sheet.get("usage") instanceof ObjectNode usage)
                        for (String id : dmmt.online.automation.Js.keys(usage))
                            if (periods.contains(usage.path(id).path("per").asText()) && !id.equals(own)) usage.remove(id);
                    dmmt.online.automation.SavedAutomationState.resetCounters(sheet, periods, key);
                    changed.add(actorId);
                }
                case "restoreUse" -> {
                    // Task Z5 (v1 Invigoration's restore): one spent limited use (a v1 usage entry or a v2 counter of a rest, scene
                    // or session period) of the acting character or of another character loaded into the batch is restored, only from
                    // a rule of the run's source that declares the step, and only while the live sheet still shows the uses listed.
                    if (claim != null) reject(400, "A claim cannot restore uses.", actorId);
                    closed(op, Set.of("type", "source", "holder", "key", "used", "name", "actorName"),
                            Set.of("type", "source", "holder", "key", "used", "name"));
                    String key = sourceKey(op, sourceMetadata, actorId);
                    if (!key.equals(run.source())) reject(400, "A use restore must come from the source of its rule.", actorId);
                    dmmt.online.automation.SourceAutomation.V2 runRules = posted != null ? posted.rulesOf(run.source(), sourceKey)
                            : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
                    if (!declaresAnyStep(runRules, run.rule(), "restoreUse")) reject(403, "This rule cannot restore uses.", actorId);
                    String holder = text(op.path("holder"), "use holder", 1, 300);
                    ObjectNode target = targetSheet(sheets, holder, actorId);
                    String use = text(op.path("key"), "limited use", 1, 1000);
                    int used = boundedInt(op.path("used"), "spent uses", 1, 1000000, actorId);
                    text(op.path("name"), "limited use name", 0, 1000);
                    if (op.has("actorName")) text(op.path("actorName"), "character name", 0, 1000);
                    // A DM-managed effect's uses are never listed, so a restore of one is refused.
                    if (SplendorActions.dmManagedUse(target, use)) reject(403, "That limited feature use cannot be restored.", actorId);
                    if (SplendorActions.spentUses(target, use) != used)
                        reject(409, "That limited feature use changed while this workflow was running. Reopen it and try again.", actorId);
                    try {
                        SplendorActions.restore(target, use);
                    } catch (IllegalArgumentException e) {
                        reject(409, e.getMessage(), actorId);
                    }
                    changed.add(holder);
                }
                case "rerollRestDie" -> {
                    // Task Z2 (v1 restReroll): checked against the stored rest report and applied by the caller.
                    if (claim != null || posted != null) reject(400, "A rest die reroll is a batch of its own.", actorId);
                    closed(op, Set.of("type", "source", "message", "die", "expression", "previous", "rolled", "kept"),
                            Set.of("type", "source", "message", "die", "expression", "previous", "rolled", "kept"));
                    String key = sourceKey(op, sourceMetadata, actorId);
                    if (!key.equals(run.source())) reject(400, "A rest die reroll must come from the source of its rule.", actorId);
                    if (rulesOfSource == null || !declaresEventStep(rulesOfSource.apply(run.source()), run.rule(), "rest.reported", "rerollRestDie"))
                        reject(403, "This rule cannot reroll a rest die.", actorId);
                    ObjectNode message = object(op.path("message"), "rest report");
                    closed(message, Set.of("id", "ts"), Set.of("id", "ts"));
                    if (!message.path("id").canConvertToLong() || !message.path("ts").canConvertToLong())
                        reject(400, "Invalid rest report reference.", actorId);
                    int die = boundedInt(op.path("die"), "rest die", 0, 1000, actorId);
                    String expression = text(op.path("expression"), "rest die expression", 1, 40);
                    int previous = boundedInt(op.path("previous"), "rest die value", -1000, 1000000, actorId);
                    int rolled = boundedInt(op.path("rolled"), "rerolled rest die", -1000, 1000000, actorId);
                    if (boundedInt(op.path("kept"), "kept rest die", -1000, 1000000, actorId) != Math.max(previous, rolled))
                        reject(400, "A rest die reroll keeps the higher result.", actorId);
                    if (!restRerolls.isEmpty()) reject(400, "A batch rerolls one rest die.", actorId);
                    restRerolls.add(new RestReroll(key, message.path("id").asLong(), message.path("ts").asLong(), die, expression, previous, rolled));
                }
                case "startCountdown" -> {
                    // Task I5: a GM countdown of the session, added by the caller with a new ID in the batch's transaction.
                    if (claim != null) reject(400, "A claim cannot start a countdown.", actorId);
                    closed(op, Set.of("type", "source", "name", "start"), Set.of("type", "source", "name", "start"));
                    sourceKey(op, sourceMetadata, actorId);
                    String name = text(op.path("name"), "countdown name", 1, 1000).replaceAll("\\p{Cntrl}", " ").strip();
                    if (name.isEmpty()) reject(400, "A countdown needs a name.", actorId);
                    // As v1's Mass Disguise, a long name is clipped to the countdown's 100 characters.
                    int start = boundedInt(op.path("start"), "countdown start", 1, 100, actorId);
                    countdowns.add(new NewCountdown(name.substring(0, Math.min(100, name.length())).strip(), start));
                }
                case "borrowCard" -> {
                    // Task J3: the caller installs the card; here only the operation's shape and its source are checked.
                    if (claim != null) reject(400, "A claim cannot borrow a card.", actorId);
                    closed(op, Set.of("type", "source", "actor", "card", "level", "maxLevel"),
                            Set.of("type", "source", "actor", "card", "level", "maxLevel"));
                    String source = sourceKey(op, sourceMetadata, actorId);
                    if (!"card".equals(sourceMetadata.get(source).kind()))
                        reject(400, "Only a domain card can borrow another card.", actorId);
                    String lender = text(op.path("actor"), "lending character", 1, 200);
                    String card = text(op.path("card"), "borrowed card", 1, 240);
                    int maxLevel = boundedInt(op.path("maxLevel"), "borrowed card maximum level", 1, 12, actorId);
                    int level = boundedInt(op.path("level"), "borrowed card level", 1, maxLevel, actorId);
                    if (borrowings.size() >= 1) reject(400, "A batch borrows at most one card.", actorId);
                    borrowings.add(new Borrowing(source, lender, card, level, maxLevel));
                }
                case "hostRoll" -> {
                    // Task I5: a chat roll the host rolls and posts in the batch's transaction, after its Fear and costs applied.
                    if (claim != null) reject(400, "A claim cannot post a host roll.", actorId);
                    closed(op, Set.of("type", "source", "label", "count", "sides", "bonus", "damage", "consequence"),
                            Set.of("type", "source", "label", "count", "sides"));
                    String source = sourceKey(op, sourceMetadata, actorId);
                    String rollLabel = text(op.path("label"), "roll label", 1, 240);
                    int count = boundedInt(op.path("count"), "roll dice", 1, 1000, actorId);
                    int sides = boundedInt(op.path("sides"), "roll sides", 2, 1000, actorId);
                    int bonus = op.has("bonus") ? boundedInt(op.path("bonus"), "roll bonus", 0, 1000000, actorId) : 0;
                    String damage = op.has("damage") ? oneOf(op.path("damage"), "damage type", Set.of("magic", "physical"), actorId) : null;
                    String consequence = op.has("consequence") ? text(op.path("consequence"), "roll consequence", 1, 1000) : null;
                    if (hostRolls.size() >= 20) reject(400, "A batch posts at most 20 host rolls.", actorId);
                    hostRolls.add(new HostRoll(source, rollLabel, count, sides, bonus, damage, consequence));
                }
                case "helpAlly" -> helps.add(help(op, operations, runStart, i, run, sheets, sourceMetadata, posted, sourceKey,
                        rulesOfSource, claim != null, helps.isEmpty(), actorId));
                case "report" -> {
                    closed(op, Set.of("type", "source", "text", "template", "values", "changes"), Set.of("type", "source", "text"));
                    sourceKey(op, sourceMetadata, actorId);
                    String reported = text(op.path("text"), "report text", 0, 1000);
                    reports.add(reported);
                    reportCorrection(op, i, operations, reported, inviterGains, actorId).ifPresent(lineCorrections::add);
                }
                case "rollModifier", "rollOutcome", "dualityDice", "rollReward" -> {
                    int from = runPosted.size();
                    postedRoll(op, type, posted, request, run.source(), run.rule(), run.label(), sourceMetadata, stepUses, runPosted, actorId);
                    reports.addAll(runPosted.subList(from, runPosted.size()));
                }
                case "editDice" -> {
                    if (op.has("source") || "event-roll".equals(op.path("from").asText())) {
                        int from = runPosted.size();
                        postedRoll(op, type, posted, request, run.source(), run.rule(), run.label(), sourceMetadata, stepUses, runPosted, actorId);
                        reports.addAll(runPosted.subList(from, runPosted.size()));
                    }
                    else {
                        validateRollOperation(op, type, actorId);
                        String rollText = summarizeRoll(op);
                        if (!rollText.isEmpty()) reports.add(rollText);
                    }
                }
                case "repostRoll" -> reposted.add(repostRoll(op, posted, request, run, sourceMetadata, stepUses, actorId));
                case "roll", "chatRoll", "damageRoll", "table", "requestRoll" -> {
                    validateRollOperation(op, type, actorId);
                    String rollText = summarizeRoll(op);
                    if (!rollText.isEmpty()) reports.add(rollText);
                }
                default -> reject(400, "Automation operation \"" + type + "\" is not supported by this host.", actorId);
            }
        }
        for (Object[] used : emptied) {
            if (((ObjectNode) used[0]).path("inventory") instanceof com.fasterxml.jackson.databind.node.ArrayNode rows)
                for (int i = rows.size() - 1; i >= 0; i--) if (rows.get(i) == used[1] && rows.get(i).path("qty").asInt() == 0) rows.remove(i);
        }
        for (String id : changed) {
            ObjectNode sheet = sheets.get(id);
            if (sheet != null) DmEffectProtection.validate(originals.get(id), sheet, null);
        }
        if (!changed.contains(actorId)) changed.add(actorId);
        if (label.isBlank()) reject(400, "Workflow label cannot be blank.", actorId);
        return new Result(nextFear, nextFear != fear, changed, stockChanged, reports, posted == null ? null : posted.roll(), messages,
                postedReports.stream().map(List::copyOf).toList(), inviterGains, List.copyOf(reposted), List.copyOf(countdowns),
                List.copyOf(hostRolls), List.copyOf(borrowings), List.copyOf(helps), List.copyOf(ancestries), List.copyOf(restRerolls),
                List.copyOf(lineCorrections));
    }

    /**
     * Task TX4: a report operation's structured form ({@code template}, its {@code values} and {@code changes}: placeholder -> how many
     * operations back the {@code change} it states is), checked to fill to the operation's text. When a stated change is a gain of the
     * inviting character the live sheet applied differently, the line restated with the applied amount.
     */
    private static java.util.Optional<LineCorrection> reportCorrection(JsonNode op, int index, JsonNode operations, String reported,
                                                                      List<InviterGain> inviterGains, String actorId) {
        if (!op.has("template") && !op.has("values") && !op.has("changes")) return java.util.Optional.empty();
        String template = text(op.path("template"), "report template", 0, 1000);
        ObjectNode values = object(op.path("values"), "report values");
        ObjectNode changes = object(op.path("changes"), "report changes");
        if (values.size() > 100 || changes.isEmpty() || changes.size() > 100) reject(400, "Invalid report values.", actorId);
        Map<String, Object> filled = new LinkedHashMap<>();
        values.properties().forEach(entry -> filled.put(entry.getKey(), text(entry.getValue(), "report value", 0, 1000)));
        if (!TextTemplates.format(template, filled).equals(reported)) reject(400, "The report text does not match its template.", actorId);
        Map<String, Object> applied = new LinkedHashMap<>(filled);
        boolean differs = false;
        for (var entry : changes.properties()) {
            if (!filled.containsKey(entry.getKey())) reject(400, "A report change names no value of its text.", actorId);
            int back = boundedInt(entry.getValue(), "report change", 1, index, actorId);
            if (!"change".equals(operations.path(index - back).path("type").asText()))
                reject(400, "A report change must name a change operation.", actorId);
            for (InviterGain gain : inviterGains)
                if (gain.index() == index - back && "gain".equals(gain.operation())) {
                    applied.put(entry.getKey(), String.valueOf(gain.applied()));
                    differs = true;
                }
        }
        return differs ? java.util.Optional.of(new LineCorrection(reported, TextTemplates.format(template, applied))) : java.util.Optional.empty();
    }

    /**
     * Task K1: checks a {@code helpAlly} operation, which only a help rule's own step produces: its run's rule must be an action rule
     * of the run's (host-resolved v2) source with a {@code helpAlly} step of the same die and Spellcast restriction, the ally must be
     * another active character with a saved sheet (loaded into the batch), and a batch helps once. The Hope the run spent on its own
     * Hope track before the step is the help's Hope cost (the announcement and the helper's Evasion read it).
     */
    private static Help help(JsonNode op, JsonNode operations, int runStart, int index, Run run, Map<String, ObjectNode> sheets,
                             Map<String, SourceMeta> metadata, PostedRoll posted, String workflowSource,
                             java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> rulesOfSource,
                             boolean claim, boolean first, String actorId) {
        if (claim) reject(400, "A claim cannot help an ally.", actorId);
        closed(op, Set.of("type", "source", "die", "spellcastOnly", "ally"), Set.of("type", "source", "die", "ally"));
        String source = sourceKey(op, metadata, actorId);
        if (!source.equals(run.source())) reject(400, "A help must come from the source of its rule.", actorId);
        int die = boundedInt(op.path("die"), "help die", 4, 100, actorId);
        if (!HelpAllyRules.DICE.contains(die)) reject(400, "Choose a Help advantage die: d4, d6, d8, d10, d12, d20 or d100.", actorId);
        if (op.has("spellcastOnly") && !(op.path("spellcastOnly").isBoolean() && op.path("spellcastOnly").booleanValue()))
            reject(400, "A help's spellcastOnly must be true when present.", actorId);
        boolean spellcastOnly = op.has("spellcastOnly");
        String ally = text(op.path("ally"), "ally", 1, 200);
        if (ally.equals(actorId)) reject(400, "Choose an active ally with a saved player character sheet.", actorId);
        targetSheet(sheets, ally, actorId);
        if (!first) reject(400, "A batch helps one ally at a time.", actorId);
        dmmt.online.automation.SourceAutomation.V2 rules = posted != null ? posted.rulesOf(run.source(), workflowSource)
                : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
        if (rulesOfSource != null || posted != null) {
            boolean authorized = false;
            if (rules != null) for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules("action")) {
                if (!rule.id().equals(run.rule())) continue;
                for (JsonNode step : rule.steps())
                    if ("helpAlly".equals(step.path("type").asText()) && step.path("die").asInt() == die
                            && step.path("spellcastOnly").asBoolean(false) == spellcastOnly) authorized = true;
            }
            if (!authorized) reject(403, "This rule cannot help an ally that way.", actorId);
        }
        int hope = 0;
        for (int i = runStart; i < index; i++) {
            JsonNode spend = operations.get(i);
            JsonNode ref = spend.path("resource").path("resource");
            if ("spend".equals(spend.path("type").asText()) && "hope".equals(ref.path("track").asText()) && actorId.equals(ref.path("actor").asText()))
                hope += spend.path("amount").asInt();
        }
        return new Help(source, ally, die, spellcastOnly, hope);
    }

    /** Rejects a batch whose version this host does not support; checked before any other field. */
    static void checkVersion(JsonNode request, String actorId) {
        if (integer(request.path("version"), "version") != 1)
            reject(400, "Unsupported automation batch version.", actorId);
    }

    /**
     * The batch's client-generated request ID, or null when absent: 8-128 of A-Z, a-z, 0-9, '_' and '-'. The server applies an
     * ID at most once per session (see {@code OnlineSessionServer}).
     */
    static String requestId(JsonNode request, String actorId) {
        if (!request.has("requestId")) return null;
        JsonNode value = request.path("requestId");
        if (!value.isTextual() || !value.asText().matches("[A-Za-z0-9_-]{8,128}"))
            reject(400, "The automation batch request ID must be 8-128 letters, digits, '_' or '-'.", actorId);
        return value.asText();
    }

    private static List<Message> messages(JsonNode value, String actorId) {
        if (!value.isArray() || value.size() > MAX_MESSAGES)
            reject(400, "Automation batch reports must be a list of at most " + MAX_MESSAGES + " entries.", actorId);
        List<Message> out = new ArrayList<>();
        for (JsonNode report : value) {
            ObjectNode node = object(report, "report");
            closed(node, Set.of("title", "lines", "rollSource", "followUp", "invite"), Set.of("title", "lines"));
            String title = text(node.path("title"), "report title", 1, 240);
            if (title.isBlank()) reject(400, "Report title cannot be blank.", actorId);
            JsonNode lines = node.path("lines");
            if (!lines.isArray() || lines.size() > MAX_MESSAGE_LINES)
                reject(400, "A report holds at most " + MAX_MESSAGE_LINES + " lines.", actorId);
            List<String> content = new ArrayList<>();
            for (JsonNode line : lines) content.add(text(line, "report line", 0, 1000));
            ObjectNode rollSource = null;
            if (node.has("rollSource")) {
                ObjectNode source = object(node.path("rollSource"), "report roll source");
                closed(source, Set.of("name", "text", "source"), Set.of("name", "text", "source"));
                String name = text(source.path("name"), "report roll source name", 1, 240);
                if (name.isBlank()) reject(400, "Report roll source name cannot be blank.", actorId);
                rollSource = MAPPER.createObjectNode().put("name", name)
                        .put("text", text(source.path("text"), "report roll source text", 0, 16_000))
                        .put("source", text(source.path("source"), "report roll source key", 0, 240));
            }
            ObjectNode followUp = null;
            if (node.has("followUp")) {
                // Task G2e: {rule}, resolved against the batch's runs and their sources' v2 rules by resolveFollowUps.
                ObjectNode requested = object(node.path("followUp"), "report follow-up");
                closed(requested, Set.of("rule", "source"), Set.of("rule", "source"));
                followUp = MAPPER.createObjectNode().put("rule", localId(requested.path("rule"), "follow-up rule", actorId))
                        .put("source", text(requested.path("source"), "follow-up source", 1, 300));
            }
            Invite invite = null;
            if (node.has("invite")) {
                // Task G3b2: {rule, source}, resolved against the batch's runs and their sources' v2 rules by resolveInvites.
                ObjectNode requested = object(node.path("invite"), "report invitation");
                closed(requested, Set.of("rule", "source", "maxClaims"), Set.of("rule", "source"));
                // Task K9: the run's value of an expression-valued invite.maxClaims (0 offers no claim); resolveInvites takes it
                // only for such a rule.
                ObjectNode limit = null;
                if (requested.has("maxClaims")) {
                    JsonNode claimLimit = requested.get("maxClaims");
                    if (!claimLimit.isIntegralNumber() || claimLimit.asLong() < 0 || claimLimit.asLong() > 100)
                        reject(400, "The invitation's claim limit must be a whole number from 0 to 100.", actorId);
                    limit = MAPPER.createObjectNode().put("maxClaims", claimLimit.asInt());
                }
                invite = new Invite(text(requested.path("source"), "invitation source", 1, 300), null,
                        localId(requested.path("rule"), "invitation rule", actorId), limit, null);
            }
            out.add(new Message(title, List.copyOf(content), rollSource, followUp, invite));
        }
        return List.copyOf(out);
    }

    /**
     * A report's chat follow-up (task G2e, v1 followUpAction and chatDamage): {@code {rule, source}} names the run that produced the
     * report by its source; a run of the batch from that source whose rule (read through its source's v2 automation, P4) declares
     * {@code followUp} equal to the requested rule, which must be a chat-visible action rule of the same source. Two instances
     * whose rules declare the same follow-up therefore each get their own source. The resolved follow-up is v1's {@code actionFollowUp} shape {name, id, label} plus the v2 source key
     * and rule ID; the client's button runs that rule.
     */
    private static List<Message> resolveFollowUps(List<Message> messages, List<Run> runs, String workflowSource, String workflowName,
                                                  Map<String, SourceMeta> metadata,
                                                  java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> rulesOf,
                                                  String actorId) {
        if (messages.stream().noneMatch(message -> message.followUp() != null)) return messages;
        List<Message> out = new ArrayList<>();
        for (Message message : messages) {
            if (message.followUp() == null) { out.add(message); continue; }
            String id = message.followUp().path("rule").asText();
            String source = message.followUp().path("source").asText();
            ObjectNode resolved = null;
            for (Run run : runs) {
                if (!run.source().equals(source)) continue;
                dmmt.online.automation.SourceAutomation.V2 rules = rulesOf == null ? null : rulesOf.apply(run.source());
                if (rules == null) continue;
                JsonNode declaring = null, target = null;
                for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules()) {
                    if (rule.id().equals(run.rule())) declaring = rule.node();
                    if (rule.id().equals(id)) target = rule.node();
                }
                if (declaring == null || target == null || !id.equals(declaring.path("followUp").asText(null))) continue;
                JsonNode trigger = target.path("trigger");
                String visibility = trigger.path("visibility").asText("sheet");
                if (!"action".equals(trigger.path("type").asText()) || "sheet".equals(visibility)) continue;
                String name = run.source().equals(workflowSource) ? workflowName : metadata.get(run.source()).name();
                resolved = MAPPER.createObjectNode().put("name", name).put("id", id)
                        .put("label", target.path("label").asText(id)).put("source", run.source()).put("rule", id);
                break;
            }
            if (resolved == null) reject(400, "The report's follow-up is not a chat action of a rule this batch ran.", actorId);
            out.add(new Message(message.title(), message.lines(), message.rollSource(), resolved, message.invite()));
        }
        return List.copyOf(out);
    }

    /**
     * A report's invitation (task G3b2): {@code {rule, source}} names the run that produced the report; that run's rule (read through
     * its source's v2 automation, P4) must declare {@code invite}, whose claim rules of the same source are resolved here.
     */
    private static List<Message> resolveInvites(List<Message> messages, List<Run> runs, String workflowSource, String workflowName,
                                                Map<String, SourceMeta> metadata,
                                                java.util.function.Function<String, dmmt.online.automation.SourceAutomation.V2> rulesOf,
                                                String actorId) {
        if (messages.stream().noneMatch(message -> message.invite() != null)) return messages;
        List<Message> out = new ArrayList<>();
        for (Message message : messages) {
            if (message.invite() == null) { out.add(message); continue; }
            String source = message.invite().source();
            String id = message.invite().rule();
            Invite resolved = null;
            for (Run run : runs) {
                if (!run.source().equals(source) || !run.rule().equals(id)) continue;
                dmmt.online.automation.SourceAutomation.V2 rules = rulesOf == null ? null : rulesOf.apply(run.source());
                if (rules == null) continue;
                JsonNode declaring = null;
                Map<String, JsonNode> byId = new LinkedHashMap<>();
                for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules()) {
                    byId.put(rule.id(), rule.node());
                    if (rule.id().equals(id)) declaring = rule.node();
                }
                if (declaring == null || !declaring.path("invite").isObject()) continue;
                List<JsonNode> claims = new ArrayList<>();
                for (JsonNode claim : declaring.path("invite").path("rules")) {
                    JsonNode target = byId.get(claim.asText());
                    if (target == null || !"claim".equals(target.path("trigger").path("type").asText())) {
                        claims = null;
                        break;
                    }
                    claims.add(target);
                }
                if (claims == null) continue;
                String name = run.source().equals(workflowSource) ? workflowName : metadata.get(run.source()).name();
                JsonNode spec = declaring.path("invite");
                // Task K9: an expression-valued claim limit is the run's value, which the report carries (the host trusts it, as it
                // trusts the run's other staged values); a literal limit is the rule's own.
                JsonNode requested = message.invite().invite();
                if (spec.path("maxClaims").isObject()) {
                    if (requested == null || !requested.has("maxClaims"))
                        reject(400, "The invitation's claim limit is missing.", actorId);
                    spec = ((ObjectNode) spec.deepCopy()).put("maxClaims", requested.path("maxClaims").asInt());
                } else if (requested != null && requested.has("maxClaims"))
                    reject(400, "The invitation's rule has a fixed claim limit.", actorId);
                resolved = new Invite(run.source(), name, id, spec, List.copyOf(claims));
                break;
            }
            if (resolved == null) reject(400, "The report's invitation is not a rule this batch ran.", actorId);
            out.add(new Message(message.title(), message.lines(), message.rollSource(), message.followUp(), resolved));
        }
        return List.copyOf(out);
    }

    /**
     * The source declaration of a claim batch (task G3b2): exactly the workflow source, the inviting character's source as the
     * report stored it (kind and name). The claimant holds no state of it, so its expected record is null and nothing of it is
     * written.
     */
    private static Map<String, SourceMeta> claimSources(JsonNode sources, Claim claim, String workflowSource, String ruleId, String actorId) {
        if (!sources.isObject() || sources.size() != 1 || !sources.has(workflowSource))
            reject(400, "A claim declares only the source of the claimed benefit.", actorId);
        ObjectNode declaration = object(sources.path(workflowSource), "source declaration");
        closed(declaration, Set.of("expected", "kind", "name"), Set.of("expected", "kind", "name"));
        String kind = oneOf(declaration.path("kind"), "source kind", SOURCE_KINDS, actorId);
        String name = text(declaration.path("name"), "source name", 1, 1024);
        if (!declaration.path("expected").isNull()) reject(400, "A claim does not change the state of the claimed benefit's source.", actorId);
        if (!kind.equals(claim.kind()) || !name.equals(claim.name()))
            reject(400, "The declared source does not match the claimed benefit's source.", actorId);
        boolean found = false;
        for (dmmt.online.automation.SourceAutomation.Rule rule : claim.rules().rules())
            if (rule.id().equals(ruleId) && "claim".equals(rule.triggerType())) found = true;
        if (!found) reject(403, "That benefit is not a claim of its source.", actorId);
        Map<String, SourceMeta> metadata = new LinkedHashMap<>();
        metadata.put(workflowSource, new SourceMeta(kind, name));
        return metadata;
    }

    /**
     * A claim batch (task G3b2) runs one claim rule for the claimant: it changes only the claimant's own core tracks and effects
     * (the operations a claim rule's steps produce), names no roll in chat and has no other runs.
     */
    private static void checkClaimOperations(JsonNode request, JsonNode operations, String actorId, String sourceActorId) {
        if (request.has("roll") || request.has("runs")) reject(400, "A claim runs only the claimed benefit.", actorId);
        for (JsonNode op : operations) {
            String type = op.path("type").asText("");
            if (!CLAIM_OPERATIONS.contains(type)) reject(400, "A claim cannot run \"" + type + "\".", actorId);
            if (type.equals("spend") || type.equals("change")) {
                JsonNode ref = op.path("resource").path("resource");
                boolean own = ref.has("track") && actorId.equals(ref.path("actor").asText());
                // Task G3c: a claim's change may also mark or gain a track of the character that posted the report.
                String operation = op.path("operation").asText("");
                boolean inviter = type.equals("change") && ref.has("track") && !actorId.equals(sourceActorId)
                        && sourceActorId.equals(ref.path("actor").asText()) && CLAIM_SOURCE_TRACKS.contains(ref.path("track").asText())
                        && (operation.equals("mark") || operation.equals("gain"));
                if (!own && !inviter)
                    reject(403, "A claim changes only the claimant's own tracks, and marks hp, stress or armor and gains hope of the inviting character.", actorId);
            }
            if ((type.equals("applyEffect") || type.equals("removeEffect")) && !actorId.equals(op.path("holder").asText()))
                reject(403, "A claim changes only the claimant's own effects.", actorId);
        }
    }

    private static Map<String, SourceMeta> validateSources(JsonNode sources, ObjectNode acting, String workflowSource, String actorId,
                                                           CatalogSpells catalogSpells) {
        if (!sources.isObject()) reject(400, "Automation batch sources must be an object.", actorId);
        JsonNode savedState = acting.path("automationState");
        if (savedState.isObject() && savedState.path("version").asInt(-1) != 1)
            reject(400, "The saved automation state uses an unsupported version. Update the character sheet before retrying.", actorId);
        if (savedState.isObject() && savedState.has("sources") && !savedState.path("sources").isObject())
            reject(400, "The saved automation source map is invalid.", actorId);
        JsonNode savedSources = savedState.path("sources");
        Iterator<Map.Entry<String, JsonNode>> fields = sources.fields();
        Map<String, SourceMeta> metadata = new LinkedHashMap<>();
        int count = 0;
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (++count > 1000) reject(413, "Automation batch touches more than 1000 sources.", actorId);
            String key = entry.getKey();
            if (key.isBlank() || key.length() > 300) reject(400, "Invalid source key.", actorId);
            ObjectNode declaration = object(entry.getValue(), "source declaration");
            closed(declaration, Set.of("expected", "kind", "name"), Set.of("expected", "kind", "name"));
            String kind = oneOf(declaration.path("kind"), "source kind", SOURCE_KINDS, actorId);
            String name = text(declaration.path("name"), "source name", 0, 1024);
            validateSourceOwnerForDeclaration(acting, key, kind, name, actorId, true, catalogSpells);
            metadata.put(key, new SourceMeta(kind, name));
            JsonNode expected = declaration.path("expected");
            JsonNode current = savedSources.path(key);
            if (expected.isNull() ? !current.isMissingNode() : !expected.equals(current))
                reject(409, "The automation source \"" + name + "\" changed while this workflow was running. Reopen the action and try again.", actorId);
            if (key.equals(workflowSource) && name.isBlank())
                reject(400, "The workflow source name cannot be blank.", actorId);
        }
        if (!metadata.containsKey(workflowSource))
            reject(400, "The workflow source is missing from the source snapshot.", actorId);
        return metadata;
    }


    /**
     * Checks that a source key names a row of the sheet, of the declared kind and name. `nestedNames` also compares the name of
     * a nested source (a spell, a borrowed card, an effect feature) with the sheet: declarations do; writes, which only know
     * the root row's name, rely on that declaration and check the owner and kind only.
     */
    private static void validateSourceOwnerForDeclaration(ObjectNode sheet, String key, String kind, String name, String actorId,
                                                          boolean nestedNames, CatalogSpells catalogSpells) {
        String root = key.split("/", 2)[0];
        if (key.startsWith("effect:")) {
            String id = key.substring("effect:".length()).split("/", 2)[0];
            boolean present = false;
            for (JsonNode effect : sheet.path("effects"))
                if (id.equals(effect.path("id").asText())) {
                    present = true;
                    if (key.equals("effect:" + id) && !name.equals(effect.path("name").asText()))
                        reject(400, "The declared source name does not match the character sheet.", actorId);
                    // An effect-granted feature is named by the sheet, never by the client.
                    var feature = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote("effect:" + id) + "/feature:([0-9]{1,3})").matcher(key);
                    if (nestedNames && feature.matches()) {
                        JsonNode row = effect.path("features").path(Integer.parseInt(feature.group(1)));
                        if (!row.isObject()) reject(400, "The automation effect feature is no longer on the character sheet.", actorId);
                        if (!name.equals(row.path("name").asText()))
                            reject(400, "The declared source name does not match the character sheet.", actorId);
                    }
                    break;
                }
            if (!present) reject(400, "The automation effect source is no longer on the character sheet.", actorId);
            if (!Set.of("effect", "effectFeature").contains(kind))
                reject(400, "The declared source kind does not match the character sheet.", actorId);
            return;
        }
        ObjectNode row = findRow(sheet, root);
        if (row == null)
            reject(400, "The automation source is not owned by the acting character.", actorId);
        if (key.equals(root)) {
            String expectedKind = rowKind(sheet, root);
            if (!kind.equals(expectedKind) || !name.equals(row.path("name").asText()))
                reject(400, "The declared source does not match the character sheet.", actorId);
        } else if (key.contains("/spell:") && !kind.equals("spell")
                || key.endsWith("/borrowed") && !kind.equals("borrowed")
                || key.contains("/training:") && !kind.equals("training")
                || key.contains("/feature:") && !kind.equals("effectFeature"))
            reject(400, "The declared source kind does not match the character sheet.", actorId);
        if (!key.equals(root) && !key.matches(java.util.regex.Pattern.quote(root)
                + "(?:/spell:[^/]{1,240}|/borrowed|/training:[A-Za-z0-9_-]{1,128}|/feature:[0-9]{1,3})+"))
            reject(400, "Invalid nested automation source key.", actorId);
        if (nestedNames && !key.equals(root)) {
            // A nested source (a spell, a borrowed card) is named by the sheet row it reaches, never by the client.
            JsonNode owner = row;
            String nested = key.substring(root.length());
            var segments = java.util.regex.Pattern.compile("/(spell:[^/]{1,240}|borrowed|training:[A-Za-z0-9_-]{1,128}|feature:[0-9]{1,3})")
                    .matcher(nested);
            while (owner != null && segments.find()) {
                String segment = segments.group(1);
                if (segment.equals("borrowed")) owner = owner.path("borrowedCard").path("card");
                else if (segment.startsWith("spell:")) {
                    // A stored card may lack its spells (a legacy unlinked card gets them from the catalog on load). Exactly as
                    // the host reads such a spell's rules (batchSourceRules), an unstored spell is accepted only directly under
                    // a domain card row, by the name in its key, when the catalog indexes that card's spell.
                    String spell = segment.substring("spell:".length());
                    JsonNode found = null;
                    for (JsonNode candidate : owner.path("spells")) if (spell.equals(candidate.path("name").asText())) found = candidate;
                    if (found == null) {
                        boolean direct = segments.start() == 0 && segments.end() == nested.length() && "card".equals(rowKind(sheet, root));
                        if (!direct || !catalogSpells.indexes(row.path("name").asText(), spell))
                            reject(400, "The automation spell source is no longer on the character sheet.", actorId);
                        if (!name.equals(spell)) reject(400, "The declared source name does not match the character sheet.", actorId);
                        return;
                    }
                    owner = found;
                } else owner = null; // Companion training and other nested forms are named by rules outside the row.
                if (owner != null && !owner.isObject())
                    reject(400, "The automation source is no longer on the character sheet.", actorId);
            }
            if (owner != null && !name.equals(owner.path("name").asText()))
                reject(400, "The declared source name does not match the character sheet.", actorId);
        }
    }

    /** The source kind a batch declares for the source {@code key} of {@code sheet} (as `sourceInstances` names it), or "". */
    static String sourceKind(ObjectNode sheet, String key) {
        return key.startsWith("effect:") ? (key.contains("/feature:") ? "effectFeature" : "effect")
                : key.contains("/spell:") ? "spell" : key.endsWith("/borrowed") ? "borrowed"
                : key.contains("/training:") ? "training" : key.contains("/feature:") ? "effectFeature" : rowKind(sheet, key.split("/", 2)[0]);
    }

    private static String rowKind(ObjectNode sheet, String id) {
        for (String field : List.of("features", "heritage", "loadout", "vault", "activeWeapons", "carriedWeapons",
                "activeArmor", "carriedArmor", "inventory")) {
            JsonNode rows = sheet.path(field);
            if (rows.isArray()) for (JsonNode row : rows)
                if (id.equals(row.path("instanceId").asText())) return switch (field) {
                    case "features" -> "feature";
                    case "heritage" -> "heritage";
                    case "loadout", "vault" -> "card";
                    case "activeWeapons", "carriedWeapons" -> "weapon";
                    case "activeArmor", "carriedArmor" -> "armor";
                    default -> "item";
                };
            if (field.equals("activeArmor") && rows.isObject() && id.equals(rows.path("instanceId").asText()))
                return "armor";
        }
        return "";
    }

    private static void validateSourceOwner(Map<String, ObjectNode> sheets, String key,
                                            Map<String, SourceMeta> metadata, String actorId) {
        if (!metadata.containsKey(key)) reject(400, "The operation references a source missing from the batch snapshot.", actorId);
        sheetForSource(sheets, key, actorId);
    }

    private static void validateResourceOp(JsonNode op, String type, Map<String, ObjectNode> sheets,
                                           Map<String, SourceMeta> metadata, Map<String, Double> sourceResources,
                                           Set<String> changed, String actorId, int fear, Set<String> disabledActors,
                                           String workflowSource, String claimSource, List<InviterGain> inviterGains) {
        if (type.equals("spend"))
            closed(op, Set.of("type", "resource", "amount", "before", "after"),
                    Set.of("type", "resource", "amount", "before", "after"));
        else
            closed(op, Set.of("type", "resource", "operation", "requested", "amount", "before", "after"),
                    Set.of("type", "resource", "operation", "requested", "amount", "before", "after"));
        JsonNode ref = object(op.path("resource"), "resource").path("resource");
        if (!ref.isObject()) reject(400, "Invalid resource reference.", actorId);
        String targetActor = text(ref.path("actor"), "resource actor", 1, 200);
        ObjectNode sheet = targetSheet(sheets, targetActor, actorId);
        String target;
        boolean track;
        boolean pool = false;
        if (ref.has("track")) {
            closed(ref, Set.of("actor", "track"), Set.of("actor", "track"));
            target = oneOf(ref.path("track"), "track", Set.of("hp", "stress", "hope", "armor", "scars", "permanentHp", "gold",
                    "companionStress"), actorId);
            track = true;
        } else if (ref.has("pool")) {
            // A shared pool (task N1): the character-level value in the sheet's resources map, keyed by pool ID or by
            // a Copycat borrowed card's prefixed pool ID.
            closed(ref, Set.of("actor", "pool"), Set.of("actor", "pool"));
            target = text(ref.path("pool"), "pool", 1, 300);
            if (!POOL_KEY.matcher(target).matches() || Set.of("__proto__", "prototype", "constructor").contains(target))
                reject(400, "Invalid shared pool key.", actorId);
            if (!targetActor.equals(actorId)) reject(400, "A workflow can only change the acting character's shared pools.", actorId);
            track = false;
            pool = true;
        } else {
            closed(ref, Set.of("actor", "source", "resource"), Set.of("actor", "source", "resource"));
            String key = text(ref.path("source"), "resource source", 1, 300);
            validateSourceOwner(sheets, key, metadata, actorId);
            target = localId(ref.path("resource"), "resource", actorId);
            track = false;
        }
        double before = finiteNumber(op.path("before"), "resource before", actorId);
        finiteNumber(op.path("after"), "resource after", actorId);
        double amount = finiteNumber(op.path(type.equals("spend") ? "amount" : "requested"), "resource amount", actorId);
        if (amount < 0 || amount > 1_000_000) reject(400, "Resource amount must be from 0 to 1000000.", actorId);
        String resourceKey = targetActor + ":" + (track ? "track:" : pool ? "pool:" : "source:") + target
                + (track || pool ? "" : ":" + ref.path("source").asText());
        double current;
        double maximum;
        boolean corePool = track && (target.equals("scars") || target.equals("permanentHp"));
        if (corePool) {
            // Ownerless core pools (task N1): scars count against the Hope total, permanent HP against the HP slots.
            JsonNode value = sheet.path(target);
            current = value.isMissingNode() || value.isNull() ? 0 : finiteNumber(value, target + " value", actorId);
            maximum = target.equals("scars") ? DeathMoves.hopeTotal(sheet)
                    : finiteNumber(sheet.path("hp").path("slots"), "hp maximum", actorId);
            if (type.equals("spend")) reject(400, "Scars and permanently marked HP cannot pay a cost.", actorId);
            if (target.equals("permanentHp") && !"mark".equals(op.path("operation").asText()))
                reject(400, "Permanently marked HP can only be marked.", actorId);
        } else if (track && target.equals("companionStress")) {
            // Task J2: the companion's Stress (the sheet's companion.stress), while a source declares a companion and it exists.
            JsonNode stress = sheet.path("companion").path("stress");
            if (dmmt.online.automation.CompanionDeclarations.rules(sheet) == null || !stress.isObject())
                reject(400, "This character has no companion.", actorId);
            current = finiteNumber(stress.path("on"), "companion Stress value", actorId);
            maximum = finiteNumber(stress.path("slots"), "companion Stress maximum", actorId);
        } else if (track && target.equals("gold")) {
            // Gold (task N2): the character's coins, an amount without a maximum (absent or null is 0).
            JsonNode value = sheet.path("gold");
            current = value.isMissingNode() || value.isNull() ? 0 : finiteNumber(value, "gold value", actorId);
            maximum = Double.POSITIVE_INFINITY;
        } else if (track) {
            String field = target.equals("armor") ? "armorTrack" : target;
            JsonNode value = sheet.path(field);
            current = finiteNumber(value.path("on"), field + " value", actorId);
            maximum = finiteNumber(value.path("slots"), field + " maximum", actorId);
        } else if (pool) {
            // Task N2: only a pool this character's runnable v2 sources declare or bind with write access, defined by an
            // active source, can change. Its value is the saved number, else the definition's initial value (an unusable
            // saved value rejects), and its capacity is the definition's maximum within its group's groupMax room. The
            // check reads the sheet as this batch has changed it so far.
            dmmt.online.automation.PassiveStatFold.PoolWrite write;
            try {
                write = CharacterSheetRules.poolWrite(sheet, fear, disabledActors, target, workflowSource);
            } catch (IllegalArgumentException e) {
                throw new Rejection(400, e.getMessage(), actorId);
            }
            current = sourceResources.getOrDefault(resourceKey, write.current());
            if (Math.abs(current) > 1_000_000) reject(400, "Shared pool values must be within +/-1000000.", actorId);
            maximum = write.capacity() == null ? Double.POSITIVE_INFINITY : write.capacity();
        } else {
            ObjectNode sourceSheet = sheetForSource(sheets, ref.path("source").asText(), actorId);
            JsonNode saved = sourceSheet.path("automationState").path("sources").path(ref.path("source").asText())
                    .path("resources").path(target);
            current = sourceResources.getOrDefault(resourceKey,
                    saved.isNumber() ? finiteNumber(saved, "saved resource value", actorId) : before);
            if (Math.abs(current) > 1_000_000) reject(400, "Source resource values must be within +/-1000000.", actorId);
            maximum = Double.POSITIVE_INFINITY;
        }
        // Task G3c: a claim's change of the inviting character is applied to its live sheet (the claimant staged it from the
        // invitation's snapshot, which later changes of the character leave behind), as v1's claim reads the caster's current sheet.
        boolean foreign = claimSource != null && !targetActor.equals(actorId) && targetActor.equals(claimSource);
        if (!foreign && Double.compare(current, before) != 0)
            reject(409, "The resource changed while this workflow was running. Reopen the action and try again.", actorId);
        boolean amountTrack = track && (target.equals("hope") || target.equals("gold"));
        double next;
        if (type.equals("spend")) {
            if (amountTrack || !track) {
                if (amount > current) reject(409, "There is not enough of this resource to pay the cost.", actorId);
                next = current - amount;
            } else {
                if (amount > maximum - current) reject(409, "There is not enough unmarked " + target + " to pay this cost.", actorId);
                next = current + amount;
            }
        } else {
            String operation = oneOf(op.path("operation"), "resource operation", Set.of("gain", "clear", "mark", "set"), actorId);
            if (operation.equals("gain") && track && !amountTrack
                    || operation.equals("mark") && amountTrack)
                reject(400, "That operation is not valid for this resource.", actorId);
            // As the browser runtime: marking a track (HP, Stress, Armor, scars, permanent HP) raises its marks; marking a
            // source resource subtracts from it. (Hope and gold cannot be marked, see above.)
            boolean lowers = operation.equals("clear") || operation.equals("mark") && !track;
            if (operation.equals("set")) {
                if (amount > maximum) reject(400, "The resource value exceeds its maximum.", actorId);
                next = amount;
            } else if (operation.equals("gain") && !track && maximum != Double.POSITIVE_INFINITY) {
                // As v1 and the browser runtime: a gain sets min(capacity, before + n), lowering a value above the capacity.
                next = Math.min(maximum, current + amount);
            } else {
                // A mark that does not fit the inviting character's track is refused, not capped: the claimant has paid for all of it.
                if (foreign && !lowers && !amountTrack && amount > Math.max(0, maximum - current))
                    reject(409, "The inviting character has only " + (long) Math.max(0, maximum - current) + " free " + target
                            + " to mark. Reopen the claim and try again.", actorId);
                // Clearing HP stops at the healing floor (permanently marked HP and locked HP), as v1 and the browser runtime do.
                double floor = track && target.equals("hp") && operation.equals("clear") ? Math.min(current, DeathMoves.hpHealingFloor(sheet)) : 0;
                next = lowers ? current - Math.min(amount, current - floor)
                        : current + Math.min(amount, Math.max(0, maximum - current));
            }
        }
        if (track) {
            if (!isWhole(before) || !isWhole(next) || next < 0 || next > maximum)
                reject(400, "Track values must be whole numbers within the track bounds.", actorId);
            if (target.equals("hp") && next < DeathMoves.hpHealingFloor(sheet))
                reject(400, "This action cannot clear HP below the character's locked HP.", actorId);
            if (!foreign) checkAfter(op.path("after"), next, "resource", actorId);
            else if (amountTrack && (int) (next - current) != (int) op.path("amount").asDouble())
                inviterGains.add(new InviterGain(target, type.equals("spend") ? "spend" : op.path("operation").asText(), (int) op.path("amount").asDouble(), (int) (next - current), -1));
            if (target.equals("gold")) {
                if (next > 1_000_000_000) reject(400, "Gold must be at most 1000000000 coins.", actorId);
                sheet.put("gold", (long) next);
            } else if (target.equals("scars")) {
                sheet.put("scars", (int) next);
            } else if (target.equals("companionStress")) {
                // As v1's syncCompanion: a companion whose last Stress slot is marked becomes unavailable until the next long rest.
                ObjectNode companion = (ObjectNode) sheet.get("companion");
                ((ObjectNode) companion.get("stress")).put("on", (int) next);
                if (next >= companion.path("stress").path("slots").asDouble()) companion.put("unavailable", true);
            } else if (target.equals("permanentHp")) {
                // Permanently marking HP also marks that many HP, never beyond the HP slots.
                sheet.put("permanentHp", (int) next);
                if (sheet.path("hp") instanceof ObjectNode hp)
                    hp.put("on", (int) Math.min(hp.path("slots").asInt(), hp.path("on").asInt() + Math.max(0, next - current)));
            } else {
                ObjectNode trackNode = (ObjectNode) sheet.path(target.equals("armor") ? "armorTrack" : target);
                trackNode.put("on", (int) next);
            }
            // The death-state follow-up of v1's syncDeathState: scars cross out Hope slots, the HP floor holds, and
            // unconscious/spectral effects end (setting spectralBlocked) when the HP they need is gone.
            if (target.equals("hp") || target.equals("scars") || target.equals("permanentHp")) DeathMoves.sync(sheet);
            changed.add(targetActor);
        } else if (pool) {
            checkAfter(op.path("after"), next, "resource", actorId);
            // Task N2: pool values are whole numbers from 0 to the pool's capacity, as the runtime stages them.
            if (!isWhole(before) || !isWhole(amount) || !isWhole(next) || next < 0 || next > maximum && next > current)
                reject(400, "Shared pool values must be whole numbers within the pool's maximum and group room.", actorId);
            sourceResources.put(resourceKey, next);
            ObjectNode resources = sheet.path("resources") instanceof ObjectNode existing ? existing : sheet.putObject("resources");
            if (!resources.has(target) && resources.size() >= 5000) reject(400, "The character holds too many resources.", actorId);
            resources.put(target, next);
            changed.add(targetActor);
        } else {
            checkAfter(op.path("after"), next, "resource", actorId);
            sourceResources.put(resourceKey, next);
            String source = ref.path("source").asText();
            ObjectNode sourceSheet = sheetForSource(sheets, source, actorId);
            ObjectNode record = sourceRecord(sourceSheet, source, metadata, actorId);
            ObjectNode resources = map(record, "resources", actorId);
            putBounded(resources, target, MAPPER.getNodeFactory().numberNode(next), actorId, "resource");
            changed.add(ownerActor(sheets, sourceSheet));
        }
    }

    private static void applyEntityOp(JsonNode op, String type, Map<String, ObjectNode> sheets,
                                     Map<String, SourceMeta> metadata, Set<String> changed, String actorId) {
        switch (type) {
            case "createEntity" -> {
                closed(op, Set.of("type", "source", "id", "kind", "name", "stats"),
                        Set.of("type", "source", "id", "kind", "name", "stats"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                String id = localId(op.path("id"), "entity id", actorId);
                String kind = localId(op.path("kind"), "entity kind", actorId);
                String name = text(op.path("name"), "entity name", 1, 240);
                ObjectNode stats = stats(op.path("stats"), actorId);
                ArrayNode entities = array(record, "entities");
                if (entities.size() >= 1000 || findEntity(entities, id) >= 0)
                    reject(400, "The entity collection is full or the entity ID already exists.", actorId);
                ObjectNode entity = MAPPER.createObjectNode().put("id", id).put("kind", kind).put("name", name);
                entity.set("stats", stats);
                entities.add(entity);
                changed.add(actorId);
            }
            case "updateEntity" -> {
                closed(op, Set.of("type", "source", "id", "operation", "stats"),
                        Set.of("type", "source", "id", "operation", "stats"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                String id = localId(op.path("id"), "entity id", actorId);
                ArrayNode entities = array(record, "entities");
                int index = findEntity(entities, id);
                if (index < 0) reject(409, "The entity was removed while this workflow was running.", actorId);
                // The runtime stages the entity's complete post-update stats, so each value is bounds-checked here.
                ObjectNode result = stats(op.path("stats"), actorId);
                ObjectNode entity = (ObjectNode) entities.get(index);
                String operation = oneOf(op.path("operation"), "entity operation", Set.of("set", "add"), actorId);
                JsonNode existing = entity.path("stats");
                if (!existing.isMissingNode() && !existing.isObject())
                    reject(400, "The saved entity stats are invalid.", actorId);
                existing.fieldNames().forEachRemaining(name -> {
                    if (!result.has(name))
                        reject(409, "The entity's stats changed while this workflow was running. Reopen the action and try again.", actorId);
                });
                if (operation.equals("add") && result.size() != existing.size())
                    reject(400, "Cannot add to an undeclared entity stat.", actorId);
                entity.set("stats", result);
                changed.add(actorId);
            }
            case "removeEntity" -> {
                closed(op, Set.of("type", "source", "id"), Set.of("type", "source", "id"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                ArrayNode entities = array(record, "entities");
                int index = findEntity(entities, localId(op.path("id"), "entity id", actorId));
                if (index < 0) reject(409, "The entity was removed while this workflow was running.", actorId);
                entities.remove(index);
                changed.add(actorId);
            }
            case "setMode" -> {
                closed(op, Set.of("type", "source", "group", "mode", "effect"),
                        Set.of("type", "source", "group", "mode", "effect"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                String group = localId(op.path("group"), "mode group", actorId);
                ObjectNode modes = map(record, "modes", actorId);
                ObjectNode mode = MAPPER.createObjectNode().put("mode", localId(op.path("mode"), "mode", actorId));
                String effectId = text(op.path("effect"), "mode effect", 1, 300);
                if (findEffect(array(sheets.get(actorId), "effects"), effectId) < 0)
                    reject(400, "The mode references an effect that was not applied by this batch.", actorId);
                mode.put("effect", effectId);
                putBounded(modes, group, mode, actorId, "mode");
                changed.add(actorId);
            }
            case "clearMode" -> {
                closed(op, Set.of("type", "source", "group"), Set.of("type", "source", "group"));
                String key = sourceKey(op, metadata, actorId);
                ObjectNode record = sourceRecord(sheetForSource(sheets, key, actorId), key, metadata, actorId);
                map(record, "modes", actorId).remove(localId(op.path("group"), "mode group", actorId));
                changed.add(actorId);
            }
            default -> reject(400, "Unsupported entity operation.", actorId);
        }
    }

    private static boolean isPostedChange(JsonNode op) {
        String type = op.path("type").asText();
        return Set.of("rollModifier", "rollOutcome", "dualityDice", "rollReward").contains(type)
                || "editDice".equals(type) && (op.has("source") || "event-roll".equals(op.path("from").asText()));
    }

    private static boolean postedChanges(JsonNode operations) {
        for (JsonNode op : operations) if (isPostedChange(op)) return true;
        return false;
    }

    /**
     * Applies one change of the posted roll the batch names. The host rolls any new faces itself; the client only chose the
     * change. The workflow rule must be an after-roll rule of the workflow source whose steps include this kind of change
     * (read through the source's v2 automation), and the change must come from that source.
     */
    private static void postedRoll(JsonNode op, String type, PostedRoll posted, JsonNode request, String workflowSource,
                                   String ruleId, String label, Map<String, SourceMeta> metadata, Map<JsonNode, Integer> stepUses,
                                   List<String> reports, String actorId) {
        if (!request.has("roll") || posted == null)
            reject(400, "Changes to a roll in chat must name that roll.", actorId);
        ObjectNode roll = posted.roll();
        String key = sourceKey(op, metadata, actorId);
        if (!key.equals(workflowSource)) reject(400, "Only the run's own source can change its roll.", actorId);
        authorizingStep(op, type, posted, key, request.path("source").path("key").asText(""), ruleId, stepUses, actorId);
        int before = roll.path("rolls").size();
        try {
        switch (type) {
            case "rollModifier" -> {
                closed(op, Set.of("type", "source", "value", "dice"), Set.of("type", "source"));
                if (!op.has("value") && !op.has("dice")) reject(400, "A roll modifier needs a value or dice.", actorId);
                if (op.has("dice")) {
                    ObjectNode dice = object(op.path("dice"), "dice");
                    closed(dice, Set.of("count", "sides", "bonus"), Set.of("count", "sides"));
                    int count = boundedInt(dice.path("count"), "dice count", 0, posted.maxDice(), actorId);
                    int sides = boundedInt(dice.path("sides"), "dice sides", 2, 1000, actorId);
                    int bonus = dice.has("bonus") ? boundedInt(dice.path("bonus"), "dice bonus", -1000, 1000, actorId) : 0;
                    String expression = count == 0 ? String.valueOf(bonus)
                            : count + "d" + sides + (bonus > 0 ? "+" + bonus : bonus < 0 ? String.valueOf(bonus) : "");
                    if (count > 0 || bonus != 0) PostedRollEdits.addDice(roll, expression, label, posted.maxDice(), posted.random(), reports);
                }
                if (op.has("value")) {
                    int value = boundedInt(op.path("value"), "roll modifier", -1000, 1000, actorId);
                    if (value != 0) PostedRollEdits.addDice(roll, String.valueOf(value), label, posted.maxDice(), posted.random(), reports);
                }
            }
            case "rollReward" -> {
                // Task I8: an alternative reward closes the roll's one reward claim in this batch's transaction, under the checks of the
                // standard claim (OnlineSessionServer.handleRollReward): the roller's own successful duality roll with Hope, not critical.
                closed(op, Set.of("type", "source", "instead"), Set.of("type", "source", "instead"));
                if (!op.path("instead").isBoolean() || !op.path("instead").booleanValue())
                    reject(400, "A roll reward in a batch must be an alternative reward.", actorId);
                claimInstead(roll, actorId);
            }
            case "rollOutcome" -> {
                closed(op, Set.of("type", "source", "outcome"), Set.of("type", "source", "outcome"));
                PostedRollEdits.setOutcome(roll, oneOf(op.path("outcome"), "outcome", Set.of("hope", "fear"), actorId), reports);
            }
            case "dualityDice" -> {
                closed(op, Set.of("type", "source", "operation", "die", "value"), Set.of("type", "source", "operation"));
                switch (oneOf(op.path("operation"), "Duality dice change", Set.of("swap", "bonus", "reroll", "extraDie", "repeat"), actorId)) {
                    case "swap" -> {
                        if (op.has("die") || op.has("value")) reject(400, "A swap takes no die or value.", actorId);
                        PostedRollEdits.swapDuality(roll, reports);
                    }
                    case "bonus" -> {
                        String die = oneOf(op.path("die"), "Duality die", Set.of("hope", "fear"), actorId);
                        PostedRollEdits.dualityDieBonus(roll, die, boundedInt(op.path("value"), "Duality die bonus", 1, 100, actorId), label, reports);
                    }
                    case "reroll" -> {
                        if (op.has("value")) reject(400, "A reroll takes no value.", actorId);
                        String die = oneOf(op.path("die"), "Duality die", Set.of("hope", "fear", "duality"), actorId);
                        for (String each : die.equals("duality") ? List.of("hope", "fear") : List.of(die))
                            PostedRollEdits.rerollDualityDie(roll, each, label, posted.maxDice(), posted.random(), reports);
                    }
                    case "extraDie" -> {
                        // Task G2e (v1 extraHopeDie): the host rolls an extra Hope or Fear die and keeps the higher one.
                        if (op.has("value")) reject(400, "An extra die takes no value.", actorId);
                        String die = oneOf(op.path("die"), "Duality die", Set.of("hope", "fear"), actorId);
                        PostedRollEdits.extraDualityDie(roll, die, label, posted.maxDice(), posted.random(), reports);
                    }
                    default -> reject(400, "The roll owner posts a repeated roll itself; it is not a change of the roll in chat.", actorId);
                }
            }
            case "editDice" -> {
                closed(op, Set.of("type", "source", "from", "operation", "dice", "values", "anyPool"), Set.of("type", "source", "from", "operation", "dice"));
                if (!"event-roll".equals(op.path("from").asText())) reject(400, "Only the roll that triggered the rule can be edited in chat.", actorId);
                // Task I4b: an edit whose step allows any die (anyPool, v1's luck charm) may change Combo Strike and subtracted dice too;
                // the authorizing step matched it, so the rule declares it.
                if (op.has("anyPool") && !op.path("anyPool").equals(com.fasterxml.jackson.databind.node.BooleanNode.TRUE))
                    reject(400, "anyPool must be true when present.", actorId);
                boolean anyPool = op.path("anyPool").asBoolean(false);
                String edit = oneOf(op.path("operation"), "dice edit", Set.of("reroll", "double", "set"), actorId);
                if (!op.path("dice").isArray() || op.path("dice").isEmpty() || op.path("dice").size() > posted.maxDice())
                    reject(400, "Select dice of the roll in chat.", actorId);
                List<Integer> dice = new ArrayList<>();
                for (JsonNode index : op.path("dice")) dice.add(boundedInt(index, "die index", 0, before - 1, actorId));
                if (PostedRollEdits.isDuality(roll) && (dice.contains(0) || dice.contains(1)))
                    reject(400, "Edit the Hope and Fear dice with a Duality dice change.", actorId);
                List<Integer> values = new ArrayList<>();
                if (edit.equals("set")) {
                    if (!op.path("values").isArray() || op.path("values").size() != dice.size())
                        reject(400, "Give one value for each selected die.", actorId);
                    for (JsonNode value : op.path("values")) values.add(boundedInt(value, "die value", 1, 1000, actorId));
                } else if (op.has("values")) reject(400, "Only set takes die values.", actorId);
                if (edit.equals("double") && dice.size() != 1) reject(400, "Double exactly one die of the roll in chat.", actorId);
                int previous = roll.path("total").asInt();
                int delta = PostedRollEdits.editDice(roll, dice, edit, values, label, anyPool, posted.maxDice(), posted.random(),
                        reports, detail -> anyPool || !PostedRollEdits.isComboEntry(roll, detail));
                // A damage roll doubled by a feature records the doubling as its own entry; the edit is doubled into it, as in v1.
                delta = PostedRollEdits.doubleIntoDoublingEntry(roll, delta);
                roll.put("total", Math.addExact(previous, delta));
                // Help Ally keeps only the highest of its advantage dice and stores which ones it dropped (as v1 does after an edit).
                HelpAllyRules.refreshPool(roll);
                reports.add(TextCatalog.sharedText("report.rollTotal", Map.of("before", previous, "after", roll.path("total").asInt())));
            }
            default -> throw new IllegalStateException(type);
        }
        } catch (ArithmeticException e) {
            reject(400, "The changed roll is out of range.", actorId);
        }
        if (roll.toString().length() > MAX_BATCH_BYTES) reject(400, "The changed roll is too large.", actorId);
    }

    /**
     * Task I8: marks the posted roll's one reward claim used by an alternative reward, under the standard claim's checks (the same
     * messages as {@code OnlineSessionServer.handleRollReward}): a duality roll that supports claims and was not claimed yet, not a
     * reaction roll, with valid Hope and Fear dice, that came out with Hope and not critical (the standard claim's Stress clearing
     * of a critical has no alternative). The roller is the acting character: an alternative reward is a {@code self} rule.
     */
    private static void claimInstead(ObjectNode roll, String actorId) {
        if (!"duality".equals(roll.path("kind").asText()) || !roll.path("rewardClaimed").isBoolean())
            reject(400, "This roll does not support reward claims.", actorId);
        if (List.of(roll.path("source").asText("").split(",")).contains("reaction"))
            reject(400, "Reaction rolls do not grant Hope or clear Stress.", actorId);
        if (roll.path("rewardClaimed").asBoolean()) reject(400, "This roll's reward was already claimed.", actorId);
        int hope = roll.path("rolls").path(0).asInt(0);
        int fear = roll.path("rolls").path(1).asInt(0);
        JsonNode originalDice = roll.path("originalDualityDice");
        int rolledHope = originalDice.isArray() ? originalDice.path(0).asInt(0) : hope;
        int rolledFear = originalDice.isArray() ? originalDice.path(1).asInt(0) : fear;
        String expression = roll.path("expression").asText();
        int hopeSides = expression.startsWith("1d20+") ? 20 : 12;
        int fearSides = expression.matches("^1d(?:12|20)\\+1d20.*") ? 20 : 12;
        if (rolledHope < 1 || rolledHope > hopeSides || rolledFear < 1 || rolledFear > fearSides)
            reject(400, "This roll has no valid Hope and Fear dice.", actorId);
        boolean withHope = "hope".equals(roll.path("outcome").asText(hope > fear ? "hope" : "fear"));
        if (hope == fear || !withHope) reject(400, "An alternative reward needs a roll with Hope that is not critical.", actorId);
        roll.put("rewardClaimed", true);
    }

    /**
     * Task H1 (multi-target dice): the roll in chat the batch names, posted again as a new roll without the dice a
     * {@code repostRoll} step of the run's after-roll rule chose ({@link RepostedRolls}). Authorized like a change of that roll: the
     * rule must have a repostRoll step with that many dice and the same literal label and consequence. The client chose the dice
     * (client-trusted, as roll operations are); the host builds the roll from its own stored copy and rolls nothing.
     */
    private static ObjectNode repostRoll(JsonNode op, PostedRoll posted, JsonNode request, Run run, Map<String, SourceMeta> metadata,
                                         Map<JsonNode, Integer> stepUses, String actorId) {
        if (!request.has("roll") || posted == null) reject(400, "A roll posted again must name the roll in chat it copies.", actorId);
        closed(op, Set.of("type", "source", "from", "dice", "label", "consequence"), Set.of("type", "source", "from", "dice"));
        String key = sourceKey(op, metadata, actorId);
        if (!key.equals(run.source())) reject(400, "Only the run's own source can post its roll again.", actorId);
        if (!"event-roll".equals(op.path("from").asText())) reject(400, "Only the roll that triggered the rule can be posted again.", actorId);
        if (!op.path("dice").isArray() || op.path("dice").isEmpty() || op.path("dice").size() > 100)
            reject(400, "Select dice of the roll in chat.", actorId);
        // Maximized dice of an option-tagged entry are addressed after the faces (task H1, RepostedRolls).
        int faces = posted.roll().path("rolls").size() + RepostedRolls.maximizedCount(posted.roll());
        if (faces == 0) reject(400, "The roll in chat has no dice to remove.", actorId);
        List<Integer> dice = new ArrayList<>();
        for (JsonNode index : op.path("dice")) dice.add(boundedInt(index, "die index", 0, faces - 1, actorId));
        String label = op.has("label") ? text(op.path("label"), "roll label", 1, 240) : null;
        String consequence = op.has("consequence") ? text(op.path("consequence"), "roll consequence", 1, 1000) : null;
        authorizingStep(op, "repostRoll", posted, key, request.path("source").path("key").asText(""), run.rule(), stepUses, actorId);
        try {
            ObjectNode copy = RepostedRolls.repost(posted.roll(), dice, label, consequence, metadata.get(key).name(), posted.maxDice());
            if (copy.toString().length() > MAX_BATCH_BYTES) reject(400, "The roll posted again is too large.", actorId);
            return copy;
        } catch (ArithmeticException e) {
            throw new Rejection(400, "The roll posted again is out of range.", actorId);
        } catch (IllegalArgumentException e) {
            throw new Rejection(400, e.getMessage(), actorId);
        }
    }

    /**
     * Checks the roll reference of a batch once, before any of its changes: the roll in chat must still show the faces and total
     * the run read. All posted-roll changes of one interaction are one batch and apply in order to that roll.
     */
    private static void checkRollReference(JsonNode request, PostedRoll posted, String actorId) {
        if (posted == null) reject(400, "Changes to a roll in chat must name that roll.", actorId);
        ObjectNode reference = object(request.path("roll"), "roll");
        closed(reference, Set.of("id", "ts", "rolls", "total"), Set.of("id", "ts", "rolls", "total"));
        if (!reference.path("rolls").equals(posted.roll().path("rolls")) || !reference.path("total").equals(posted.roll().path("total")))
            reject(409, "The roll changed in chat while this workflow was running. Use the action again on the updated roll.", actorId);
    }

    /**
     * A run's rule as an after-roll rule of the run's source ({@code rules}) that reacts to the roll in chat, as `rollMatches` in
     * runtime.ts selects it: its `on` matches the roll's tags, its `audience` the acting and rolling characters, and its
     * `scope` the weapon identity the host derived for the roll (`RollIdentity`). Conditions stay with the client, under
     * the roll trust boundary.
     */
    private static dmmt.online.automation.SourceAutomation.Rule afterRollRule(dmmt.online.automation.SourceAutomation.V2 rules,
                                                                              PostedRoll posted, String ruleId, String actorId) {
        if (rules == null) reject(403, "Only an automation v2 rule can use a roll in chat this way.", actorId);
        dmmt.online.automation.SourceAutomation.Rule rule = null;
        for (dmmt.online.automation.SourceAutomation.Rule candidate : rules.rules())
            if (candidate.id().equals(ruleId)) rule = candidate;
        JsonNode trigger = rule == null ? MAPPER.missingNode() : rule.node().path("trigger");
        if (rule == null || !"roll".equals(trigger.path("type").asText()) || !"after".equals(trigger.path("phase").asText()))
            reject(403, "This rule does not react to a roll in chat.", actorId);
        String audience = trigger.path("audience").asText("self");
        if ("self".equals(audience) && !actorId.equals(posted.rollerId()))
            reject(403, "This feature only applies to your own character's roll.", actorId);
        if ("ally".equals(audience) && actorId.equals(posted.rollerId()))
            reject(403, "This feature only applies to another character's roll.", actorId);
        // Task K8: v1 otherPlayerOnly ("This feature only applies to another player's roll.").
        if ("otherPlayer".equals(audience) && (actorId.equals(posted.rollerId()) || !posted.otherPlayer()))
            reject(403, "This feature only applies to another player's roll.", actorId);
        if (!rollOn(trigger.path("on").asText(""), posted.roll()))
            reject(403, "This rule does not react to this kind of roll.", actorId);
        return rule;
    }

    /** Whether {@code ruleId} is an after-roll roll trigger of {@code rules} (null rules: no). */
    private static boolean isAfterRollRule(dmmt.online.automation.SourceAutomation.V2 rules, String ruleId) {
        if (rules == null) return false;
        for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules())
            if (rule.id().equals(ruleId)) return "roll".equals(rule.node().path("trigger").path("type").asText())
                    && "after".equals(rule.node().path("trigger").path("phase").asText());
        return false;
    }

    /** Checks the weapon scope of a run's rule for its source. */
    private static void checkScope(PostedRoll posted, dmmt.online.automation.SourceAutomation.V2 rules, String sourceKey, String ruleId,
                                   String actorId) {
        JsonNode trigger = afterRollRule(rules, posted, ruleId, actorId).node().path("trigger");
        if (!RollIdentity.scopeMatches(trigger.path("scope").asText("any"), posted.identity(), actorId, posted.rollerId(), sourceKey))
            reject(403, "This feature does not apply to the weapon of that roll.", actorId);
    }

    /**
     * Per-roll claims of an after-roll rule (G2b), stored on the roll in chat with v1's claims (`featureUses`), so they persist
     * with the roll, reach every client in the roll update and survive reconnects: a rule applies at most once per roll by
     * each character unless its trigger is `repeatable`, and a rule in a claim `group` also claims the group (of its source,
     * or of every source of the character with `groupScope: "actor"`). A repeated or duplicate batch is rejected unchanged.
     */
    private static void claimRoll(PostedRoll posted, dmmt.online.automation.SourceAutomation.V2 rules, String sourceKey, String ruleId,
                                  String actorId) {
        checkScope(posted, rules, sourceKey, ruleId, actorId);
        JsonNode trigger = afterRollRule(rules, posted, ruleId, actorId).node().path("trigger");
        com.fasterxml.jackson.databind.node.ArrayNode uses = posted.roll().withArray("featureUses");
        List<String> claims = new ArrayList<>();
        if (!trigger.path("repeatable").asBoolean(false)) claims.add(ruleClaim(actorId, sourceKey, ruleId));
        if (trigger.path("group").isTextual())
            claims.add(groupClaim(actorId, sourceKey, trigger.path("group").asText(), trigger.path("groupScope").asText("source")));
        for (int i = 0; i < claims.size(); i++)
            for (JsonNode use : uses)
                if (claims.get(i).equals(use.asText()))
                    reject(409, i == 0 && !trigger.path("repeatable").asBoolean(false) ? "This feature was already used on that roll."
                            : "Another choice from this feature was already used on that roll.", actorId);
        if (uses.size() + claims.size() > 1000) reject(400, "That roll holds too many feature claims.", actorId);
        claims.forEach(uses::add);
    }

    /** The claim of one v2 rule on a roll: `<actor>:v2:<source>:<rule>`. */
    static String ruleClaim(String actorId, String sourceKey, String ruleId) {
        return actorId + ":v2:" + sourceKey + ":" + ruleId;
    }

    /** The claim of a v2 claim group on a roll: `<actor>:v2:<source>:group:<group>`, or `<actor>:v2:group:<group>` for the actor. */
    static String groupClaim(String actorId, String sourceKey, String group, String scope) {
        return "actor".equals(scope) ? actorId + ":v2:group:" + group : actorId + ":v2:" + sourceKey + ":group:" + group;
    }

    /** Whether a roll trigger's `on` selects the posted roll, as `rollMatches` in runtime.ts does from its tags. */
    private static boolean rollOn(String on, JsonNode roll) {
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        String kind = tags.contains("damage") ? "damage" : tags.contains("reaction") ? "reaction" : tags.contains("action") ? "action" : "plain";
        return switch (on) {
            case "any" -> true;
            case "duality" -> kind.equals("action") || kind.equals("reaction");
            case "trait" -> tags.stream().anyMatch(tag -> tag.startsWith("trait:"));
            case "action", "reaction", "damage" -> kind.equals(on);
            default -> on.startsWith("source:") ? tags.contains(on.substring("source:".length())) || tags.contains(on) : tags.contains(on);
        };
    }

    /** A literal number of the step must equal the operation's value; an expression-valued one was bounded by the caller. */
    private static boolean literal(JsonNode stepValue, JsonNode opValue) {
        return stepValue.isMissingNode() ? opValue.isMissingNode() : !stepValue.isNumber() || opValue.isNumber()
                && stepValue.asDouble() == opValue.asDouble();
    }

    /** A step of the rule and how many operations it can produce in one run (more than one only inside a `forEach`). */
    private record Allowance(JsonNode step, int max) { }

    /**
     * The steps of a rule with their operation allowance: one for a step outside any `forEach`; inside a loop, the loop's
     * `maxIterations` times the enclosing allowance, where a loop over the posted roll's dice or faces runs at most once per
     * die. Collections are expressions, which have no array literals, so no other collection size is known statically.
     */
    private static void allowances(JsonNode steps, int multiplier, int dice, List<Allowance> out) {
        if (steps == null || !steps.isArray()) return;
        for (JsonNode step : steps) {
            out.add(new Allowance(step, multiplier));
            if ("forEach".equals(step.path("type").asText())) {
                int iterations = Math.max(0, step.path("maxIterations").asInt());
                String collection = dmmt.online.automation.Js.trim(step.path("collection").path("expr").asText(""));
                if (collection.equals("event.roll.dice") || collection.equals("event.roll.faces")) iterations = Math.min(iterations, dice);
                allowances(step.get("steps"), (int) Math.min(MAX_OPERATIONS, (long) multiplier * iterations), dice, out);
            } else for (JsonNode nested : dmmt.online.automation.SourceAutomation.nestedSteps(step))
                allowances(nested, multiplier, dice, out);
        }
    }

    /**
     * The step of the workflow rule that allows this change of the roll in chat, counted against its allowance for this
     * batch; rejects when there is none left.
     */
    private static JsonNode authorizingStep(JsonNode op, String type, PostedRoll posted, String source, String workflowSource,
                                            String ruleId, Map<JsonNode, Integer> stepUses, String actorId) {
        dmmt.online.automation.SourceAutomation.Rule rule = afterRollRule(posted.rulesOf(source, workflowSource), posted, ruleId, actorId);
        List<Allowance> steps = new ArrayList<>();
        allowances(rule.steps(), 1, posted.roll().path("rolls").size(), steps);
        for (Allowance allowance : steps) {
            JsonNode step = allowance.step();
            if (!type.equals(step.path("type").asText()) || stepUses.getOrDefault(step, 0) >= allowance.max()) continue;
            boolean matches = switch (type) {
                case "dualityDice" -> step.path("operation").equals(op.path("operation"))
                        && (!step.has("die") || step.path("die").equals(op.path("die"))) && literal(step.path("value"), op.path("value"));
                case "rollOutcome" -> step.path("outcome").equals(op.path("outcome"));
                case "rollReward" -> dmmt.online.automation.SourceAutomation.isInstead(step);
                case "editDice" -> step.path("operation").equals(op.path("operation"))
                        && step.path("anyPool").asBoolean(false) == op.path("anyPool").asBoolean(false)
                        && (!"set".equals(op.path("operation").asText())
                        || !step.path("value").isNumber() || java.util.stream.StreamSupport.stream(op.path("values").spliterator(), false)
                            .allMatch(value -> value.isNumber() && value.asDouble() == step.path("value").asDouble()));
                case "rollModifier" -> literal(step.path("value"), op.path("value"))
                        && step.has("dice") == op.has("dice") && (!step.has("dice")
                            || literal(step.path("dice").path("count"), op.path("dice").path("count"))
                            && literal(step.path("dice").path("sides"), op.path("dice").path("sides"))
                            && literal(step.path("dice").path("bonus"), op.path("dice").path("bonus")));
                case "repostRoll" -> step.path("count").asInt() == op.path("dice").size()
                        && step.path("label").equals(op.path("label")) && step.path("consequence").equals(op.path("consequence"));
                default -> false;
            };
            if (matches) {
                stepUses.merge(step, 1, Integer::sum);
                return step;
            }
        }
        reject(403, "This rule cannot make that change to the roll.", actorId);
        return null;
    }

    private static void validateRollOperation(JsonNode op, String type, String actorId) {
        switch (type) {
            case "roll" -> {
                closed(op, Set.of("type", "label", "roll"), Set.of("type", "roll"));
                if (op.has("label")) text(op.path("label"), "roll label", 0, 240);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "chatRoll" -> {
                closed(op, Set.of("type", "label", "roll"), Set.of("type", "label", "roll"));
                text(op.path("label"), "roll label", 1, 240);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "damageRoll" -> {
                closed(op, Set.of("type", "damageType", "roll"), Set.of("type", "roll"));
                if (op.has("damageType")) oneOf(op.path("damageType"), "damage type", Set.of("physical", "magic"), actorId);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "table" -> {
                closed(op, Set.of("type", "roll", "outcome", "text"), Set.of("type", "roll", "outcome", "text"));
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
                boundedInt(op.path("outcome"), "table outcome", 0, 1000, actorId);
                text(op.path("text"), "table text", 0, 1000);
            }
            case "editDice" -> {
                closed(op, Set.of("type", "operation", "from", "roll"),
                        Set.of("type", "operation", "from", "roll"));
                oneOf(op.path("operation"), "dice edit", Set.of("reroll", "double", "remove", "set"), actorId);
                text(op.path("from"), "roll reference", 1, 128);
                rollData(rollWrapper(op.path("roll"), actorId), actorId);
            }
            case "requestRoll" -> {
                closed(op, Set.of("type", "roll"), Set.of("type", "roll"));
                rollData(op.path("roll").path("roll"), actorId);
            }
            default -> throw new IllegalStateException(type);
        }
    }

    private static void rollData(JsonNode roll, String actorId) {
        if (!roll.isObject()) reject(400, "Roll data must be an object.", actorId);
        closed(roll, Set.of("kind", "tags", "weapon", "magic", "weaponName", "weaponRange", "ownWeapon",
                        "damageSource", "spellCard", "spellDomain", "total", "hasDuality", "hope", "fear",
                        "critical", "outcome", "successKnown", "success", "difficulty", "dice", "faces", "attackOutcome"),
                Set.of("kind", "tags", "weapon", "magic", "weaponName", "weaponRange", "ownWeapon",
                        "damageSource", "spellCard", "spellDomain", "total", "hasDuality", "hope", "fear",
                        "critical", "outcome", "successKnown", "success", "difficulty", "dice"));
        text(roll.path("kind"), "roll kind", 0, 240);
        if (!roll.path("tags").isArray() || roll.path("tags").size() > 1000)
            reject(400, "Roll tags must contain at most 1000 entries.", actorId);
        for (JsonNode tag : roll.path("tags")) text(tag, "roll tag", 0, 240);
        for (String field : List.of("weapon", "magic", "ownWeapon", "hasDuality", "critical", "successKnown", "success"))
            if (!roll.path(field).isBoolean()) reject(400, "Roll field " + field + " must be boolean.", actorId);
        for (String field : List.of("weaponName", "weaponRange", "damageSource", "spellCard", "spellDomain", "outcome"))
            text(roll.path(field), "roll " + field, 0, 240);
        if (roll.has("attackOutcome")) {
            text(roll.path("attackOutcome"), "roll attackOutcome", 0, 240);
            if (!List.of("", "hope", "fear", "critical").contains(roll.path("attackOutcome").asText()))
                reject(400, "Roll attackOutcome must be hope, fear, critical or empty.", actorId);
            if (!roll.path("attackOutcome").asText().isEmpty() && !"damage".equals(roll.path("kind").asText()))
                reject(400, "Roll attackOutcome requires a damage roll.", actorId);
        }
        double total = finiteNumber(roll.path("total"), "roll total", actorId);
        if (Math.abs(total) > 1_000_000) reject(400, "Roll totals must be within +/-1000000.", actorId);
        for (String field : List.of("hope", "fear", "difficulty"))
            if (Math.abs(finiteNumber(roll.path(field), field, actorId)) > 1_000_000)
                reject(400, "Roll values must be within +/-1000000.", actorId);
        if (!roll.path("dice").isArray() || roll.path("dice").size() > 1000)
            reject(400, "Rolls may contain at most 1000 dice.", actorId);
        if (roll.has("faces")) {
            if (!roll.path("faces").isArray() || roll.path("faces").size() > 1000)
                reject(400, "Rolls may contain at most 1000 faces.", actorId);
            for (JsonNode face : roll.path("faces"))
                if (Math.abs(finiteNumber(face, "roll face", actorId)) > 1_000_000) reject(400, "Die faces must be within +/-1000000.", actorId);
        }
        for (JsonNode die : roll.path("dice")) {
            // option (task G2e): the option: roll tag of the roll option whose contribution rolled the die.
            // resource (task I4b): the pool whose dice the die's contribution rolled.
            closed(die, Set.of("face", "sides", "kept", "source", "pool", "option", "resource"),
                    Set.of("face", "sides", "kept", "source", "pool"));
            if (die.has("option")) text(die.path("option"), "die option", 0, 600);
            if (die.has("resource")) text(die.path("resource"), "die resource", 0, 128);
            double face = finiteNumber(die.path("face"), "die face", actorId);
            if (Math.abs(face) > 1_000_000) reject(400, "Die faces must be within +/-1000000.", actorId);
            boundedInt(die.path("sides"), "die sides", 1, 1000000, actorId);
            if (!die.path("kept").isBoolean()) reject(400, "Die kept must be boolean.", actorId);
            text(die.path("source"), "die source", 0, 1024);
            text(die.path("pool"), "die pool", 0, 240);
        }
        if (!roll.path("hasDuality").asBoolean()
                && (roll.path("hope").asInt() != 0 || roll.path("fear").asInt() != 0
                    || roll.path("critical").asBoolean() || !roll.path("outcome").asText().isEmpty()))
            reject(400, "Non-Duality rolls cannot include Hope/Fear or an outcome.", actorId);
        if (!roll.path("successKnown").asBoolean()
                && (roll.path("success").asBoolean() || roll.path("difficulty").asInt() != 0))
            reject(400, "An unknown success result cannot include success or difficulty.", actorId);
        if (!roll.path("weapon").asBoolean()
                && (!roll.path("weaponName").asText().isEmpty() || !roll.path("weaponRange").asText().isEmpty()
                    || roll.path("ownWeapon").asBoolean()))
            reject(400, "A roll without a weapon cannot include weapon details.", actorId);
        if (roll.path("spellCard").asText().isEmpty() != roll.path("spellDomain").asText().isEmpty())
            reject(400, "Spell card and domain must be supplied together.", actorId);
    }

    private static String summarizeRoll(JsonNode op) {
        JsonNode roll = op.path("roll").path("roll");
        String label = op.path("label").asText("");
        return label.isBlank() ? "" : TextCatalog.sharedText("report.chatRoll", Map.of("label", label, "result", roll.path("total").asText()));
    }

    /** An effect's key, or the name of a v1 effect, which has none (as the browser runtime reads it). */
    private static String effectKey(JsonNode effect) {
        String key = effect.path("key").asText("");
        return key.isEmpty() ? effect.path("name").asText("") : key;
    }

    private static void validateEffect(JsonNode effect, String actorId) {
        validateEffect(effect, actorId, true);
    }

    private static void validateEffect(JsonNode effect, String actorId, boolean linkable) {
        closed(effect, Set.of("key", "name", "kind", "duration", "stacking", "group", "tags", "text", "ends", "while", "onlineCondition", "automation", "linked",
                        "weapon", "features", "transformation", "requiresSourceEffect", "lockedHp", "partyGrant"),
                Set.of("key", "name", "kind", "duration", "stacking"));
        // Task K9: the key of the applier's effect this effect lasts with (LinkedGrants.reconcileSourceEffects).
        if (effect.has("requiresSourceEffect") && text(effect.path("requiresSourceEffect"), "required source effect", 1, 240).isBlank())
            reject(400, "The required source effect cannot be blank.", actorId);
        // Task J5: the HP a rest-long effect keeps marked, already evaluated by the browser (a whole number, as in the catalog schema).
        if (effect.has("lockedHp")) {
            boundedInt(effect.path("lockedHp"), "effect locked HP", 1, 1000, actorId);
            if (!"rest".equals(effect.path("duration").asText()))
                reject(400, "Locked HP is released by the next rest; the effect must last until rest.", actorId);
        }
        // Task J1: a transformation's replacement weapon, the features the effect grants and the transformation marker, as in the
        // catalog schema (the v2 transform step composes them in the browser; the host checks their shape only, like every effect).
        if (effect.has("weapon")) {
            ObjectNode weapon = object(effect.path("weapon"), "effect weapon");
            closed(weapon, Set.of("name", "trait", "damage", "damageType", "range", "slot", "hands", "tier"),
                    Set.of("name", "trait", "damage", "damageType", "range", "slot", "hands", "tier"));
            text(weapon.path("name"), "effect weapon name", 1, 240);
            oneOf(weapon.path("trait"), "effect weapon trait", Set.of("Agility", "Strength", "Finesse", "Instinct", "Presence", "Knowledge"), actorId);
            if (!text(weapon.path("damage"), "effect weapon damage", 1, 64).matches("[0-9]{0,3}d[0-9]{1,4}(\\+[0-9]{0,3}d[0-9]{1,4})*([+-][0-9]{1,4})?"))
                reject(400, "Effect weapon damage must be weapon damage dice such as d8+2.", actorId);
            oneOf(weapon.path("damageType"), "effect weapon damage type", Set.of("phys", "magic"), actorId);
            text(weapon.path("range"), "effect weapon range", 1, 240);
            oneOf(weapon.path("slot"), "effect weapon slot", Set.of("Primary", "Secondary"), actorId);
            boundedInt(weapon.path("hands"), "effect weapon hands", 1, 2, actorId);
            boundedInt(weapon.path("tier"), "effect weapon tier", 1, 4, actorId);
        }
        if (effect.has("features")) {
            if (!effect.path("features").isArray() || effect.path("features").isEmpty() || effect.path("features").size() > 32)
                reject(400, "Effect features must be a list of 1 to 32 features.", actorId);
            for (JsonNode feature : effect.path("features")) {
                ObjectNode row = object(feature, "effect feature");
                closed(row, Set.of("name", "text", "automation"), Set.of("name", "text"));
                if (text(row.path("name"), "effect feature name", 1, 240).isBlank()) reject(400, "Effect feature name cannot be blank.", actorId);
                text(row.path("text"), "effect feature text", 0, 16000);
                if (row.has("automation") && !row.path("automation").isObject())
                    reject(400, "Effect feature automation must be an object.", actorId);
            }
        }
        if (effect.has("transformation")) {
            ObjectNode transformation = object(effect.path("transformation"), "effect transformation");
            closed(transformation, Set.of("label"), Set.of("label"));
            if (text(transformation.path("label"), "transformation label", 1, 240).isBlank())
                reject(400, "Transformation label cannot be blank.", actorId);
        }
        // Task K2: a linked grant's effect, which LinkedGrants gives the party while this effect is held (one level only).
        if (effect.has("linked")) {
            if (!linkable) reject(400, "A linked effect cannot grant another.", actorId);
            ObjectNode linked = object(effect.path("linked"), "linked grant");
            closed(linked, Set.of("to", "effect", "item"), Set.of("to", "effect"));
            String to = oneOf(linked.path("to"), "linked grant recipients", Set.of("party", "itemHolder"), actorId);
            // Task Z1: the item an itemHolder link's effect follows (a gear row the host creates), and only there.
            if (linked.has("item") != "itemHolder".equals(to))
                reject(400, "A link to the item holder names its item, and only such a link does.", actorId);
            if (linked.has("item")) {
                ObjectNode item = object(linked.path("item"), "linked item");
                closed(item, Set.of("name", "note", "image"), Set.of("name"));
                if (text(item.path("name"), "linked item name", 1, 240).isBlank()) reject(400, "The linked item's name cannot be blank.", actorId);
                if (item.has("note")) text(item.path("note"), "linked item note", 1, 2000);
                if (item.has("image") && !text(item.path("image"), "linked item image", 2, 300).matches("/[A-Za-z0-9_./-]{1,299}"))
                    reject(400, "The linked item's image must be a served image path.", actorId);
            }
            validateEffect(object(linked.path("effect"), "linked effect"), actorId, false);
        }
        // Task TX3c: a party grant's effect, which PartyGrants gives every party character while this effect is held (one level only).
        if (effect.has("partyGrant")) {
            if (!linkable) reject(400, "A linked effect cannot grant another.", actorId);
            ObjectNode grant = object(effect.path("partyGrant"), "party grant");
            closed(grant, Set.of("effect", "dismiss"), Set.of("effect", "dismiss"));
            if (text(grant.path("dismiss"), "party grant dismissal", 1, 240).isBlank())
                reject(400, "The party grant's dismissal reason cannot be blank.", actorId);
            validateEffect(object(grant.path("effect"), "granted effect"), actorId, false);
        }
        // Task I7: the effect's tags (hasEffectTag), as in the catalog schema.
        if (effect.has("tags")) {
            if (!effect.path("tags").isArray() || effect.path("tags").isEmpty() || effect.path("tags").size() > 16)
                reject(400, "Effect tags must be a list of 1 to 16 tags.", actorId);
            Set<String> tags = new java.util.HashSet<>();
            for (JsonNode tag : effect.path("tags"))
                if (!tag.isTextual() || !tag.textValue().matches("[A-Za-z0-9_-]{1,64}(:[A-Za-z0-9_-]{1,64})?") || !tags.add(tag.textValue()))
                    reject(400, "Effect tags must be distinct IDs or ID:ID pairs.", actorId);
        }
        // Task I3: a named effect group (v1 EffectDef.group), an ID as in the catalog schema.
        if (effect.has("group") && !text(effect.path("group"), "effect group", 1, 128).matches("[A-Za-z0-9_-]{1,128}"))
            reject(400, "Effect group must be an ID.", actorId);
        text(effect.path("key"), "effect key", 1, 240);
        if (text(effect.path("name"), "effect name", 1, 240).isBlank())
            reject(400, "Effect name cannot be blank.", actorId);
        oneOf(effect.path("kind"), "effect kind", Set.of("buff", "debuff"), actorId);
        oneOf(effect.path("duration"), "effect duration", Set.of("manual", "rest", "shortRest", "longRest", "scene", "session", PERMANENT), actorId);
        if (PERMANENT.equals(effect.path("duration").asText()) && (effect.has("ends") || effect.has("while")))
            reject(400, "A permanent effect ends only in sheet edit mode.", actorId);
        oneOf(effect.path("stacking"), "effect stacking", Set.of("stack", "replaceSource", "replaceKey", "replaceSourceEverywhere"), actorId);
        if (effect.has("text")) text(effect.path("text"), "effect text", 0, 16000);
        if (effect.has("ends")) {
            if (!effect.path("ends").isArray() || effect.path("ends").size() > 16)
                reject(400, "Effect end conditions must contain at most 16 entries.", actorId);
            for (JsonNode end : effect.path("ends")) {
                ObjectNode condition = object(end, "effect end condition");
                closed(condition, Set.of("event", "when", "count", "actor", "unlessOption"), Set.of("event"));
                oneOf(condition.path("event"), "effect end event", EFFECT_EVENTS, actorId);
                if (condition.has("when") && !condition.path("when").isBoolean() && !condition.path("when").isObject())
                    reject(400, "Effect end condition when must be a boolean expression.", actorId);
                if (condition.has("count")) boundedInt(condition.path("count"), "effect end count", 1, 1000, actorId);
                if (condition.has("actor")) oneOf(condition.path("actor"), "effect end actor", Set.of("holder", "source"), actorId);
                if (condition.has("unlessOption")) text(condition.path("unlessOption"), "effect end option", 1, 128);
            }
        }
        // Task G3a: the lifecycle evaluates `while`; a token condition is shown by the host (OnlineTokenConditions).
        if (effect.has("while") && !effect.path("while").isBoolean() && !effect.path("while").isObject())
            reject(400, "Effect while must be a boolean expression.", actorId);
        if (effect.has("onlineCondition")) {
            ObjectNode condition = object(effect.path("onlineCondition"), "effect token condition");
            closed(condition, Set.of("id", "iconId"), Set.of("id"));
            String id = text(condition.path("id"), "token condition", 1, 128);
            String type = OnlineTokenConditions.builtInName(id) == null ? "custom" : id;
            String problem = OnlineTokenConditions.validationProblem(type, effect.path("name").asText());
            if (problem == null && condition.has("iconId"))
                problem = OnlineTokenConditions.iconValidationProblem(type, text(condition.path("iconId"), "token condition icon", 1, 64));
            if (problem != null) reject(400, problem, actorId);
        }
        if (effect.has("automation") && !effect.path("automation").isObject())
            reject(400, "Effect automation must be an object.", actorId);
    }

    private static void validateBoundedJson(JsonNode value, int depth, String actorId) {
        if (depth > 32) reject(400, "Effect parameters are nested too deeply.", actorId);
        if (value.isNumber()) {
            if (Math.abs(finiteNumber(value, "effect parameter", actorId)) > 1_000_000)
                reject(400, "Effect parameter numbers must be within +/-1000000.", actorId);
            return;
        }
        if (value.isBoolean()) return;
        if (value.isTextual()) { text(value, "effect parameter", 0, 1024); return; }
        if (value.isArray()) {
            if (value.size() > 1000) reject(400, "Effect parameter arrays may contain at most 1000 items.", actorId);
            for (JsonNode item : value) validateBoundedJson(item, depth + 1, actorId);
            return;
        }
        if (value.isObject()) {
            if (value.size() > 1000) reject(400, "Effect parameter objects may contain at most 1000 entries.", actorId);
            Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (entry.getKey().length() > 256 || entry.getKey().chars().anyMatch(Character::isISOControl))
                    reject(400, "Invalid effect parameter field.", actorId);
                validateBoundedJson(entry.getValue(), depth + 1, actorId);
            }
            return;
        }
        reject(400, "Effect parameters must contain JSON scalar, array or object values.", actorId);
    }

    private static JsonNode rollWrapper(JsonNode value, String actorId) {
        ObjectNode wrapper = object(value, "roll reference");
        closed(wrapper, Set.of("roll"), Set.of("roll"));
        return wrapper.path("roll");
    }

    /**
     * Task I5: a permanent HP or Stress slot grant (v1 Vitality). The track gains {@code amount} slots and its total rises to at
     * least the slots; the change is recorded on the named permanent effect of the acting character, which the same source
     * applied (its {@code permanentGrants}), so removing that effect in sheet edit mode reverses it. Only a recorded grant commits.
     */
    private static void applyPermanentGrant(JsonNode op, Map<String, ObjectNode> sheets, Map<String, SourceMeta> metadata, String actorId) {
        if (!PERMANENT.equals(op.path("lifetime").asText()) || !op.has("effect"))
            reject(400, "A permanent grant must record its reversal on a permanent effect.", actorId);
        closed(op, Set.of("type", "source", "stat", "lifetime", "amount", "holder", "effect"),
                Set.of("type", "source", "stat", "lifetime", "amount", "holder", "effect"));
        String key = sourceKey(op, metadata, actorId);
        String stat = oneOf(op.path("stat"), "granted track", Set.of("hp", "stress"), actorId);
        int amount = boundedInt(op.path("amount"), "granted slots", 1, MAX_PERMANENT_GRANT, actorId);
        if (!actorId.equals(text(op.path("holder"), "grant holder", 1, 500)))
            reject(403, "A permanent grant changes only the acting character.", actorId);
        ObjectNode sheet = sheets.get(actorId);
        ArrayNode effects = array(sheet, "effects");
        int index = findEffect(effects, text(op.path("effect"), "grant record", 1, 300));
        if (index < 0 || !(effects.get(index) instanceof ObjectNode effect) || !PERMANENT.equals(effect.path("until").asText())
                || !key.equals(effect.path("sourceKey").asText()))
            reject(400, "A permanent grant is recorded on a permanent effect its source applied.", actorId);
        ObjectNode record = (ObjectNode) effects.get(index);
        if (!(sheet.get(stat) instanceof ObjectNode track))
            throw new Rejection(400, "Missing character resource track.", actorId);
        int slots = boundedInt(track.path("slots"), "saved slots", 0, MAX_TRACK_SLOTS, actorId) + amount;
        if (slots > MAX_TRACK_SLOTS) reject(400, "A track holds at most " + MAX_TRACK_SLOTS + " slots.", actorId);
        int total = track.path("total").asInt(slots);
        int raised = Math.max(slots, total);
        track.put("slots", slots).put("total", raised);
        ArrayNode grants = record.withArray("permanentGrants");
        if (grants.size() >= 16) reject(400, "An effect records at most 16 permanent grants.", actorId);
        grants.addObject().put("stat", stat).put("slots", amount).put("total", raised - total);
    }

    /**
     * Task J4 ({@code moveCard}): moves a card of the acting character between its loadout and vault, or swaps the source's own
     * loadout card with a vault card. The browser names each card by position and name, which must still match the saved sheet.
     * {@code own} states that the card is the source's own row (a card source, or the row a borrowed source lives on).
     * {@code permanent} marks the vaulted card permanently vaulted; a fixed testing loadout keeps it in place, marked, and cannot swap.
     */
    private static void applyCardMove(JsonNode op, Map<String, ObjectNode> sheets, Map<String, SourceMeta> metadata, String actorId) {
        closed(op, Set.of("type", "source", "operation", "card", "at", "own", "permanent", "locked", "take", "takeAt"),
                Set.of("type", "source", "operation", "card", "at"));
        String key = sourceKey(op, metadata, actorId);
        ObjectNode sheet = sheetForSource(sheets, key, actorId);
        String operation = oneOf(op.path("operation"), "card operation", Set.of("vault", "swap"), actorId);
        String name = text(op.path("card"), "card name", 1, 240);
        ArrayNode loadout = array(sheet, "loadout");
        ArrayNode vault = array(sheet, "vault");
        int at = boundedInt(op.path("at"), "loadout position", 0, 1000, actorId);
        String changed = "The cards changed while this workflow was running. Reopen the action and try again.";
        if (at >= loadout.size() || !name.equals(loadout.get(at).path("name").asText()))
            reject(409, op.path("own").asBoolean(false) ? "This card is no longer in your active loadout." : changed, actorId);
        if (op.path("own").asBoolean(false) && !key.split("/", 2)[0].equals(loadout.get(at).path("instanceId").asText()))
            reject(400, "Only the card a source lives on can be moved as its own.", actorId);
        boolean testing = sheet.path("testingCharacter").asBoolean(false);
        if (operation.equals("swap")) {
            if (op.has("permanent")) reject(400, "A swapped card cannot be permanent.", actorId);
            if (!op.has("take") || !op.has("takeAt")) reject(400, "A swap names the vault card it takes.", actorId);
            if (testing) reject(409, "The testing loadout cannot be changed.", actorId);
            int takeAt = boundedInt(op.path("takeAt"), "vault position", 0, 1000, actorId);
            if (takeAt >= vault.size() || !text(op.path("take"), "card name", 1, 240).equals(vault.get(takeAt).path("name").asText()))
                reject(409, changed, actorId);
            if (vault.get(takeAt).path("permanentlyVaulted").asBoolean(false))
                reject(409, "A permanently vaulted card cannot return to the loadout.", actorId);
            JsonNode out = loadout.get(at);
            loadout.set(at, vault.get(takeAt));
            vault.set(takeAt, out);
        } else {
            if (op.has("take") || op.has("takeAt")) reject(400, "Only a swap takes a vault card.", actorId);
            boolean permanent = op.path("permanent").asBoolean(false);
            // Task K8: a locked card (v1 Resurrection's resurrectionVaulted) stays vaulted against any later save (preserveSave).
            boolean locked = op.path("locked").asBoolean(false);
            if (locked && !permanent) reject(400, "Only a permanently vaulted card can be locked.", actorId);
            if (permanent && testing) {
                if (!(loadout.get(at) instanceof ObjectNode card)) reject(400, "The saved loadout is invalid.", actorId);
                else {
                    card.put("permanentlyVaulted", true);
                    if (locked) card.put("vaultLocked", true);
                }
            } else {
                JsonNode moved = loadout.remove(at);
                if (permanent && moved instanceof ObjectNode flagged) flagged.put("permanentlyVaulted", true);
                if (locked && moved instanceof ObjectNode flagged) flagged.put("vaultLocked", true);
                vault.add(moved);
            }
        }
        sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
    }

    /** Task I6: whether the action rule {@code ruleId} of {@code rules} has a step of {@code type} (at any depth of its steps). */
    private static boolean declaresStep(dmmt.online.automation.SourceAutomation.V2 rules, String ruleId, String type) {
        if (rules == null) return false;
        for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules("action"))
            if (rule.id().equals(ruleId) && hasStep(rule.steps(), type)) return true;
        return false;
    }

    /** Task Z5: whether the rule {@code ruleId} (of any trigger) holds a step of {@code type}, nested steps included. */
    private static boolean declaresAnyStep(dmmt.online.automation.SourceAutomation.V2 rules, String ruleId, String type) {
        if (rules == null) return false;
        for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules())
            if (rule.id().equals(ruleId) && hasStep(rule.steps(), type)) return true;
        return false;
    }

    /** Task Z1: whether the action rule applies an effect of {@code key} whose link gives it to the holder of an item. */
    private static boolean declaresLinkedItem(dmmt.online.automation.SourceAutomation.V2 rules, String ruleId, String key) {
        if (rules == null) return false;
        for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules("action"))
            if (rule.id().equals(ruleId) && appliesLinkedItem(rule.steps(), key)) return true;
        return false;
    }

    private static boolean appliesLinkedItem(JsonNode steps, String key) {
        for (JsonNode step : steps) {
            if ("applyEffect".equals(step.path("type").asText()) && key.equals(step.path("effect").path("key").asText())
                    && "itemHolder".equals(step.path("effect").path("linked").path("to").asText())) return true;
            for (String nested : List.of("then", "else", "steps"))
                if (step.path(nested).isArray() && appliesLinkedItem(step.path(nested), key)) return true;
        }
        return false;
    }

    /** Task Z2: the v1 usage key of a declared source (its legacy key, {@code <prefix>:<name>}), or null for a kind without one. */
    private static String legacyUsageKey(SourceMeta meta) {
        if (meta == null) return null;
        String prefix = switch (meta.kind()) {
            case "feature", "heritage", "effectFeature" -> "feat:";
            case "card", "spell", "borrowed" -> "card:";
            case "item" -> "item:";
            case "weapon" -> "weapon:";
            case "armor" -> "armor:";
            default -> null;
        };
        return prefix == null ? null : prefix + meta.name();
    }

    /** Task Z2: whether the rule {@code ruleId} is a rule on {@code event} that holds a step of {@code type}. */
    private static boolean declaresEventStep(dmmt.online.automation.SourceAutomation.V2 rules, String ruleId, String event, String type) {
        if (rules == null) return false;
        for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules("event"))
            if (rule.id().equals(ruleId) && event.equals(rule.node().path("trigger").path("event").asText()) && hasStep(rule.steps(), type))
                return true;
        return false;
    }

    /** Task Z2: {@link #declaresStep(dmmt.online.automation.SourceAutomation.V2, String, String)} whose step's {@code field} is {@code value}. */
    private static boolean declaresStep(dmmt.online.automation.SourceAutomation.V2 rules, String ruleId, String type, String field, String value) {
        if (rules == null) return false;
        for (dmmt.online.automation.SourceAutomation.Rule rule : rules.rules("action"))
            if (rule.id().equals(ruleId) && hasStep(rule.steps(), type, step -> value.equals(step.path(field).asText(null)))) return true;
        return false;
    }

    private static boolean hasStep(JsonNode steps, String type) {
        return hasStep(steps, type, step -> true);
    }

    private static boolean hasStep(JsonNode steps, String type, java.util.function.Predicate<JsonNode> matches) {
        for (JsonNode step : steps) {
            if (type.equals(step.path("type").asText()) && matches.test(step)) return true;
            for (String nested : List.of("then", "else", "steps"))
                if (step.path(nested).isArray() && hasStep(step.path(nested), type, matches)) return true;
            for (JsonNode outcome : step.path("outcomes"))
                if (hasStep(outcome.path("steps"), type, matches)) return true;
        }
        return false;
    }

    /** Task K8: whether an operation after {@code index} applies an effect of {@code key} to {@code holder}. */
    private static boolean replacedLater(JsonNode operations, int index, String holder, String key) {
        for (int j = index + 1; j < operations.size(); j++) {
            JsonNode later = operations.get(j);
            if ("applyEffect".equals(later.path("type").asText()) && holder.equals(later.path("holder").asText())
                    && key.equals(later.path("effect").path("key").asText())) return true;
        }
        return false;
    }

    /**
     * Task K8: removes the effects of {@code key} that {@code caster} applied from {@code source} (stored {@code sourceKey}) from a
     * sheet, as v1's {@code removeSevereEffectsFromSource} does for an {@code exclusiveSource} effect; DM-managed and permanent effects
     * stay. Returns whether one was removed.
     */
    static boolean removeCasterEffects(ObjectNode sheet, String key, String source, String caster) {
        return removeCasterEffects(sheet, key, source, caster, Set.of());
    }

    /** As above, keeping the effects whose IDs are in {@code keep} (the ones the current batch applied). */
    static boolean removeCasterEffects(ObjectNode sheet, String key, String source, String caster, Set<String> keep) {
        if (!(sheet.get("effects") instanceof ArrayNode effects)) return false;
        boolean removed = false;
        for (int i = effects.size() - 1; i >= 0; i--) {
            JsonNode effect = effects.get(i);
            if (!key.equals(effectKey(effect)) || !source.equals(effect.path("sourceKey").asText())
                    || !caster.equals(effect.path("sourceActorId").asText()) || effect.path("dmManaged").asBoolean(false)
                    || PERMANENT.equals(effect.path("until").asText()) || keep.contains(effect.path("id").asText())) continue;
            effects.remove(i);
            removed = true;
        }
        return removed;
    }

    private static void rejectStackConflict(ArrayNode effects, ObjectNode added, String actorId) {
        String stacking = added.path("stacking").asText();
        // Task I3: the runtime removes the holder's other effects of a grouped effect's group first (removeEffect operations,
        // DM-managed ones stay), so one still held means the effect set changed since the workflow ran.
        String group = added.path("group").asText("");
        if (!group.isEmpty())
            for (JsonNode existing : effects)
                if (group.equals(existing.path("group").asText(null)) && !existing.path("dmManaged").asBoolean(false))
                    reject(409, "The active effect set changed while this workflow was running. Reopen the action and try again.", actorId);
        if (stacking.equals("stack")) return;
        for (JsonNode existing : effects) {
            boolean sameKey = added.path("key").asText().equals(effectKey(existing));
            boolean sameSource = added.path("sourceKey").asText().equals(existing.path("sourceKey").asText());
            if (sameKey && (stacking.equals("replaceKey") || (stacking.equals("replaceSource") || stacking.equals("replaceSourceEverywhere")) && sameSource)) {
                if (existing.path("dmManaged").asBoolean(false))
                    reject(403, "Only the DM can replace a managed effect.", actorId);
                if (PERMANENT.equals(existing.path("until").asText()))
                    reject(403, "A permanent effect can only be removed in sheet edit mode.", actorId);
                reject(409, "The active effect set changed while this workflow was running. Reopen the action and try again.", actorId);
            }
        }
    }

    private static ObjectNode stats(JsonNode value, String actorId) {
        ObjectNode stats = object(value, "entity stats");
        if (stats.size() > 64) reject(400, "An entity holds at most 64 stats.", actorId);
        Iterator<Map.Entry<String, JsonNode>> fields = stats.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]{0,127}") || Set.of("__proto__", "prototype", "constructor").contains(entry.getKey()))
                reject(400, "Invalid entity stat name.", actorId);
            finiteNumber(entry.getValue(), "entity stat", actorId);
            if (Math.abs(entry.getValue().asDouble()) > 1_000_000)
                reject(400, "Entity stat values must be within +/-1000000.", actorId);
        }
        return (ObjectNode) stats.deepCopy();
    }

    private static void validateStateValue(JsonNode value, String field, String actorId) {
        if (value.isNumber()) { finiteNumber(value, field, actorId); return; }
        if (value.isBoolean()) return;
        if (value.isTextual()) { text(value, field, 0, 1024); return; }
        if (!value.isArray() || value.size() > 1000) reject(400, field + " must be a scalar or an array of at most 1000 values.", actorId);
        String type = null;
        for (JsonNode item : value) {
            String next = item.isNumber() ? "number" : item.isBoolean() ? "boolean" : item.isTextual() ? "string" : "";
            if (next.isEmpty() || type != null && !type.equals(next)) reject(400, field + " array values must have one scalar type.", actorId);
            type = next;
            validateStateValue(item, field, actorId);
        }
    }

    private static ObjectNode sourceRecord(ObjectNode sheet, String key, Map<String, SourceMeta> metadata, String actorId) {
        SourceMeta meta = metadata.get(key);
        if (meta == null) reject(400, "The operation references a source missing from the batch snapshot.", actorId);
        JsonNode state = sheet.path("automationState");
        ObjectNode automationState;
        if (!state.isObject()) {
            automationState = MAPPER.createObjectNode().put("version", 1);
            automationState.putObject("sources");
            sheet.set("automationState", automationState);
        } else {
            if (state.path("version").asInt(-1) != 1)
                reject(400, "The character has no supported automation state. Save the sheet and try again.", actorId);
            automationState = (ObjectNode) state;
        }
        if (!automationState.path("sources").isObject()) automationState.set("sources", MAPPER.createObjectNode());
        ObjectNode sources = (ObjectNode) automationState.path("sources");
        JsonNode value = sources.path(key);
        if (!value.isObject()) {
            if (sources.size() >= 5000) reject(400, "The character has reached the 5000-source automation-state limit.", actorId);
            ObjectNode created = MAPPER.createObjectNode();
            created.putObject("source").put("kind", meta.kind()).put("name", meta.name());
            sources.set(key, created);
            return created;
        }
        if (value.path("legacy").asBoolean(false)) reject(400, "Legacy automation state cannot be written by a v2 workflow.", actorId);
        if (!meta.kind().equals(value.path("source").path("kind").asText())
                || !meta.name().equals(value.path("source").path("name").asText()))
            reject(400, "The automation source identity changed. Save the sheet and try again.", actorId);
        return (ObjectNode) value;
    }

    private static ObjectNode map(ObjectNode parent, String key, String actorId) {
        JsonNode value = parent.path(key);
        if (value.isObject()) return (ObjectNode) value;
        if (!value.isMissingNode()) reject(400, "The saved automation " + key + " map is invalid.", actorId);
        ObjectNode result = MAPPER.createObjectNode();
        parent.set(key, result);
        return result;
    }

    private static ArrayNode array(ObjectNode parent, String key) {
        JsonNode value = parent.path(key);
        if (value.isArray()) return (ArrayNode) value;
        if (!value.isMissingNode()) reject(400, "The saved automation " + key + " list is invalid.", null);
        ArrayNode result = MAPPER.createArrayNode();
        parent.set(key, result);
        return result;
    }

    static ObjectNode findRow(ObjectNode sheet, String id) {
        for (String field : List.of("features", "heritage", "loadout", "vault", "activeWeapons", "carriedWeapons",
                "activeArmor", "carriedArmor", "inventory")) {
            JsonNode rows = sheet.path(field);
            if (rows.isArray()) {
                for (JsonNode row : rows) {
                    if (id.equals(row.path("instanceId").asText())) return row.isObject() ? (ObjectNode) row : null;
                }
            } else if (field.equals("activeArmor") && rows.isObject() && id.equals(rows.path("instanceId").asText())) {
                return (ObjectNode) rows;
            }
        }
        return null;
    }

    private static ObjectNode sheetForSource(Map<String, ObjectNode> sheets, String key, String actorId) {
        ObjectNode sheet = sheets.get(actorId);
        if (sheet == null) reject(400, "The acting character sheet is unavailable.", actorId);
        String root = key.split("/", 2)[0];
        String kind = key.startsWith("effect:") ? (key.contains("/feature:") ? "effectFeature" : "effect")
                : key.contains("/spell:") ? "spell" : key.endsWith("/borrowed") ? "borrowed"
                : key.contains("/training:") ? "training" : key.contains("/feature:") ? "effectFeature" : rowKind(sheet, root);
        SourceMeta meta = null;
        if (key.startsWith("effect:")) {
            String effectId = key.substring("effect:".length()).split("/", 2)[0];
            for (JsonNode effect : sheet.path("effects"))
                if (effectId.equals(effect.path("id").asText())) { meta = new SourceMeta(kind, effect.path("name").asText()); break; }
        } else {
            ObjectNode row = findRow(sheet, root);
            if (row != null) meta = new SourceMeta(kind, row.path("name").asText());
        }
        validateSourceOwnerForDeclaration(sheet, key, kind, meta == null ? "" : meta.name(), actorId, false, (card, spell) -> false);
        return sheet;
    }

    /**
     * Task Z4: a workflow's {@code change clear} of ANOTHER character's Armor track (a target action) runs that character's equipped
     * armor's {@code armor.cleared} rules on the host, on its sheet in this batch (the browser stages only the acting character's,
     * {@code Execution.armorCleared} in runtime.ts, since it holds no other character's sources). The rule's condition reads the
     * requested and the cleared slots of the applied operation (checked against the live sheet by validateResourceOp); its literal
     * track changes apply in place, and their report lines (prefixed with the character's name, as v1's ally clears) join the batch's
     * reports. A condition the host cannot evaluate refuses the batch.
     */
    private static List<String> targetArmorCleared(JsonNode op, String type, Map<String, ObjectNode> sheets, String actorId, int fear,
                                                   Set<String> disabledActors) {
        JsonNode ref = op.path("resource").path("resource");
        if (!"change".equals(type) || !"clear".equals(op.path("operation").asText()) || !"armor".equals(ref.path("track").asText())) return List.of();
        String target = ref.path("actor").asText();
        if (target.equals(actorId) || !sheets.containsKey(target)) return List.of();
        ObjectNode sheet = sheets.get(target);
        int requested = (int) op.path("requested").asDouble();
        int cleared = (int) (op.path("before").asDouble() - op.path("after").asDouble());
        List<JsonNode> steps;
        try {
            steps = ArmorFeatureRules.armorClearedSteps(sheet, requested, cleared, fear, disabledActors == null ? Set.of() : disabledActors);
        } catch (IllegalArgumentException e) {
            throw new Rejection(400, e.getMessage(), actorId);
        }
        List<String> lines = new ArrayList<>();
        String label = ArmorFeatureRules.reportLabel(sheet);
        String name = sheet.path("name").asText("");
        for (JsonNode step : steps) {
            String line = ArmorFeatureRules.applyLiteralTrackChange(sheet, step, label);
            lines.add(name.isBlank() ? line : TextTemplates.otherActorLine(name, line));
        }
        return lines;
    }

    private static ObjectNode targetSheet(Map<String, ObjectNode> sheets, String actorId, String sourceActorId) {
        ObjectNode sheet = sheets.get(actorId);
        if (sheet == null) reject(403, "The target character is unavailable or not permitted for this action.", sourceActorId);
        return sheet;
    }

    private static String ownerActor(Map<String, ObjectNode> sheets, ObjectNode sheet) {
        for (var entry : sheets.entrySet()) if (entry.getValue() == sheet) return entry.getKey();
        return "";
    }

    private static void checkAfter(JsonNode after, double expected, String what, String actorId) {
        if (Double.compare(finiteNumber(after, what + " after", actorId), expected) != 0)
            reject(400, "The staged " + what + " result is inconsistent with its operation.", actorId);
    }

    private static void checkAfter(JsonNode after, int expected, String what, String actorId) {
        if (boundedInt(after, what + " after", 0, 1000000, actorId) != expected)
            reject(400, "The staged " + what + " result is inconsistent with its operation.", actorId);
    }

    private static ObjectNode object(JsonNode value, String field) {
        if (!value.isObject()) reject(400, field + " must be an object.", null);
        return (ObjectNode) value;
    }

    private static void closed(JsonNode value, Set<String> allowed, Set<String> required) {
        if (!value.isObject()) reject(400, "Request values must be objects.", null);
        value.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) reject(400, "Unsupported field \"" + field + "\" in automation batch.", null);
        });
        for (String field : required) if (!value.has(field))
            reject(400, "Automation batch is missing required field \"" + field + "\".", null);
    }

    private static String text(JsonNode value, String field, int min, int max) {
        if (!value.isTextual() || value.asText().length() < min || value.asText().length() > max)
            reject(400, field + " must be a string of " + min + "-" + max + " characters.", null);
        return value.asText();
    }

    private static int integer(JsonNode value, String field) {
        if (!value.isIntegralNumber() || !value.canConvertToInt()) reject(400, field + " must be an integer.", null);
        return value.intValue();
    }

    private static int boundedInt(JsonNode value, String field, int min, int max, String actorId) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max)
            reject(400, field + " must be a whole number from " + min + " to " + max + ".", actorId);
        return value.intValue();
    }

    private static double finiteNumber(JsonNode value, String field, String actorId) {
        if (!value.isNumber() || !Double.isFinite(value.doubleValue()))
            reject(400, field + " must be a finite number.", actorId);
        return value.doubleValue();
    }

    private static String oneOf(JsonNode value, String field, Set<String> allowed, String actorId) {
        String text = text(value, field, 1, 80);
        if (!allowed.contains(text)) reject(400, "Unsupported " + field + " \"" + text + "\".", actorId);
        return text;
    }

    private static String localId(JsonNode value, String field, String actorId) {
        String id = text(value, field, 1, 128);
        if (!id.matches("[A-Za-z0-9_-]{1,128}") || Set.of("__proto__", "prototype", "constructor").contains(id))
            reject(400, "Invalid " + field + ".", actorId);
        return id;
    }

    private static int findEffect(ArrayNode effects, String id) {
        for (int i = 0; i < effects.size(); i++) if (id.equals(effects.get(i).path("id").asText())) return i;
        return -1;
    }

    private static int findEntity(ArrayNode entities, String id) {
        for (int i = 0; i < entities.size(); i++) if (id.equals(entities.get(i).path("id").asText())) return i;
        return -1;
    }

    private static boolean isWhole(double value) { return Double.isFinite(value) && value == Math.rint(value); }

    private static String sourceKey(JsonNode op, Map<String, SourceMeta> metadata, String actorId) {
        String key = text(op.path("source"), "source key", 1, 300);
        if (!metadata.containsKey(key))
            reject(400, "The operation references a source missing from the batch snapshot.", actorId);
        return key;
    }

    private static void putBounded(ObjectNode object, String key, JsonNode value, String actorId, String label) {
        if (!object.has(key) && object.size() >= 1000)
            reject(400, "A source holds at most 1000 " + label + " entries.", actorId);
        object.set(key, value);
    }

    private static void reject(int status, String message, String actorId) {
        throw new Rejection(status, message, actorId);
    }
}
