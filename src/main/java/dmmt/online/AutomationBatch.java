package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextTemplates;
import dmmt.service.JsonMappers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchEffectOps.*;
import static dmmt.online.BatchPostedRollOps.*;
import static dmmt.online.BatchSources.*;

/**
 * Validates and replays the host-supported subset of a staged automation workflow.
 * The caller supplies deep copies of the acting and target sheets; no host state is mutated here.
 */
final class AutomationBatch {
    static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    static final int MAX_OPERATIONS = 1000;
    static final int MAX_BATCH_BYTES = 512 * 1024;
    /** The effect lifetime that only sheet edit mode ends (it reverses the effect's {@code permanentGrants}). */
    static final String PERMANENT = "permanent";
    /** The most slots one recorded permanent grant adds, and the most a track holds after it. */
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
     * {@code reposted}: new roll messages of {@code repostRoll} operations, without id and time, which the caller posts
     * after the batch's own messages in the same store transaction.
     * {@code countdowns}: the GM countdowns the batch starts ({@code startCountdown}), in order; the caller adds them to
     * the session with new IDs in the batch's store transaction. {@code hostRolls}: the chat rolls the host rolls and posts with
     * the batch ({@code hostRoll}).
     */
    record Result(int fear, boolean fearChanged, Set<String> changedActors, Set<String> stockChanged,
                  List<String> reports, ObjectNode postedRoll, List<Message> messages, List<List<String>> postedReports,
                  List<InviterGain> inviterGains, List<ObjectNode> reposted, List<NewCountdown> countdowns, List<HostRoll> hostRolls,
                  List<Borrowing> borrowings, List<Help> helps, List<AncestryChange> ancestries, List<RestReroll> restRerolls,
                  List<LineCorrection> lineCorrections, List<GainedItem> gainedItems) {
        Result(int fear, boolean fearChanged, Set<String> changedActors, Set<String> stockChanged, List<String> reports) {
            this(fear, fearChanged, changedActors, stockChanged, reports, null, null, List.of(List.of()), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    /**
     * The die {@code die} of the rest report {@code message} rerolled by the
     * sheet to {@code rolled}, which showed {@code previous}. The caller checks the stored report (its die not rerolled yet and still
     * showing {@code previous}, else 409) and applies the higher value to it and to the resting character's track in the batch's
     * transaction.
     */
    record RestReroll(String source, long messageId, long messageTs, int die, String expression, int previous, int rolled) { }

    /**
     * The acting character's ancestry becomes {@code ancestry}, keeping only its feature
     * {@code feature}. The batch checks that the ancestry and kept feature the run read are still the saved sheet's; the caller,
     * which holds the served ancestry catalog, replaces the heritage rows in the batch's transaction ({@code AncestryReplacement}).
     */
    record AncestryChange(String source, String ancestry, String feature) { }

    /**
     * One unit of the consumable or item catalog entry named {@code item} for the acting character's inventory
     * ({@code gainItem}); the caller, which holds the served catalogs, adds it within the carry cap in the batch's transaction.
     */
    record GainedItem(String source, String item) { }

    /**
     * The help a batch gives (the {@code helpAlly} operation of a help rule): the rule's source, the ally, the rule's own
     * die and Spellcast restriction, and the Hope the rule's run spent before it. The caller gives the ally the help effect (the die
     * raised by the helper's help declarations), the helper's Evasion and the Help an Ally announcement in the batch's transaction.
     */
    record Help(String source, String ally, int die, boolean spellcastOnly, int hopeSpent) { }

    /**
     * A chat roll the host rolls and posts with the batch ({@code requestChatRoll {host: true}}): {@code count} dice of
     * {@code sides} plus {@code bonus}, a damage roll when {@code damage} is set, labelled {@code label}, with the card line
     * {@code consequence} ({@code {result}} becomes the total, {@code {fear}} the GM's Fear after the batch), from {@code source}.
     */
    record HostRoll(String source, String label, int count, int sides, int bonus, String damage, String consequence) { }

    /**
     * The acting character's card row {@code source} borrows the card {@code card} (printed level
     * {@code level}, at most {@code maxLevel}) of the character {@code actor}. The caller, which holds the campaign and the catalog,
     * checks the lender and the card against its own data and installs the copy in the batch's store transaction.
     */
    record Borrowing(String source, String actor, String card, int level, int maxLevel) { }

    /** A countdown a batch starts at {@code start}, named {@code name} (1-100 characters without control characters). */
    record NewCountdown(String name, int start) { }
    /**
     * A change of the inviting character's Hope or gold whose applied amount differs from the amount the claimant's report
     * line names (the live sheet capped it). The host rebuilds that report line from these fields (TextTemplates), it does
     * not edit the shown text.
     */
    record InviterGain(String track, String operation, int reported, int applied, int index) {
        InviterGain at(int operation) { return new InviterGain(track, this.operation, reported, applied, operation); }
    }

    /**
     * A claimant's report line {@code reported} that states a change of the inviting character's track the live sheet applied
     * differently, and the line {@code applied} restated from the report step's template and values with the applied amount (the
     * report operation's {@code template}, {@code values} and {@code changes}), never by editing the shown text.
     */
    record LineCorrection(String reported, String applied) { }

    record Message(String title, List<String> lines, ObjectNode rollSource, ObjectNode followUp, Invite invite) {
        Message(String title, List<String> lines, ObjectNode rollSource) { this(title, lines, rollSource, null, null); }
        Message(String title, List<String> lines, ObjectNode rollSource, ObjectNode followUp) { this(title, lines, rollSource, followUp, null); }
    }

    /**
     * A report's invitation, resolved against the batch's runs: the inviting run's source key and name, its rule's
     * {@code invite} and the claim rules it names (read through the source's v2 automation). The caller attaches them to the
     * report's chat message as its {@code actionBenefits}.
     */
    record Invite(String source, String name, String rule, JsonNode invite, List<JsonNode> claims) { }

    /**
     * A claim batch: the acting character claims a benefit of another character's chat report. {@code sourceActorId}
     * is the inviting character; {@code rules}, {@code kind} and {@code name} are the claim rules the host stored with the report
     * (validated v2 automation) and their source's kind and name, which the batch's workflow source must declare. The batch may
     * change the claimant's own tracks and effects and, beside them, hp, stress, armor and hope of the inviting character
     *; effects it applies come from the inviting character.
     */
    record Claim(String sourceActorId, SourceAutomation.V2 rules, String kind, String name) { }
    static final int MAX_MESSAGES = 20;
    static final int MAX_MESSAGE_LINES = 100;

    /**
     * The roll already in chat that a batch names (its {@code roll} reference), resolved by the caller: {@code roll} is a
     * copy of the stored roll message, which this class edits and on which it records per-roll claims; {@code rules} is
     * the validated v2 automation of the workflow source, or null when that source is not v2 (which rejects every posted-roll
     * change and claim); {@code others} reads another declared source's v2 automation; {@code rollerId} is the rolling
     * character and {@code identity} the roll's host-derived identity (`RollIdentity`), which audiences and scopes are checked
     * against.
     */
    record PostedRoll(ObjectNode roll, SourceAutomation.V2 rules, int maxDice, Random random,
                      Function<String, SourceAutomation.V2> others,
                      Map<String, Optional<SourceAutomation.V2>> read, String rollerId, JsonNode identity,
                      boolean otherPlayer) {
        /**
         * {@code otherPlayer} (audience {@code otherPlayer}): the roll's poster ({@code fromId}) is not the acting character's
         * owner, as the caller decides from the campaign; false where the caller does not know.
         */
        PostedRoll(ObjectNode roll, SourceAutomation.V2 rules, int maxDice, Random random,
                   Function<String, SourceAutomation.V2> others,
                   Map<String, Optional<SourceAutomation.V2>> read, String rollerId, JsonNode identity) {
            this(roll, rules, maxDice, random, others, read, rollerId, identity, false);
        }

        PostedRoll(ObjectNode roll, SourceAutomation.V2 rules, int maxDice, Random random,
                   Function<String, SourceAutomation.V2> others, String rollerId, JsonNode identity,
                   boolean otherPlayer) {
            this(roll, rules, maxDice, random, others, new HashMap<>(), rollerId, identity, otherPlayer);
        }

        PostedRoll(ObjectNode roll, SourceAutomation.V2 rules, int maxDice, Random random) {
            this(roll, rules, maxDice, random, key -> null);
        }

        PostedRoll(ObjectNode roll, SourceAutomation.V2 rules, int maxDice, Random random,
                   Function<String, SourceAutomation.V2> others) {
            this(roll, rules, maxDice, random, others, roll.path("actorId").asText(""),
                    RollIdentity.derive(MAPPER.createObjectNode(), roll, Set.of()));
        }

        PostedRoll(ObjectNode roll, SourceAutomation.V2 rules, int maxDice, Random random,
                   String rollerId, JsonNode identity) {
            this(roll, rules, maxDice, random, key -> null, rollerId, identity);
        }

        PostedRoll(ObjectNode roll, SourceAutomation.V2 rules, int maxDice, Random random,
                   Function<String, SourceAutomation.V2> others, String rollerId, JsonNode identity) {
            this(roll, rules, maxDice, random, others, new HashMap<>(), rollerId, identity);
        }

        /**
         * The validated v2 automation of a run's source: the workflow source's, or another declared source's, read once per
         * batch (its step nodes are what the batch counts step usage by).
         */
        SourceAutomation.V2 rulesOf(String source, String workflowSource) {
            if (source.equals(workflowSource)) return rules;
            return read.computeIfAbsent(source, key -> Optional.ofNullable(others.apply(key))).orElse(null);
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
    record SourceMeta(String kind, String name) { }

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
     *                       whether a Copycat borrowed card is active when shared pool writes are checked
     */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors) {
        return apply(request, actorId, sheets, fear, posted, disabledActors, (card, spell) -> false);
    }

    /** {@link #apply(JsonNode, String, Map, int, PostedRoll, Set)} for a session without disabled actors. */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted) {
        return apply(request, actorId, sheets, fear, posted, Set.of());
    }

    /** @param catalogSpells whether the catalog indexes an unstored domain-card spell a source declaration names */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors, CatalogSpells catalogSpells) {
        return apply(request, actorId, sheets, fear, posted, disabledActors, catalogSpells, null);
    }

    /**
     * @param rulesOfSource the validated v2 automation of a declared source by its key (null when it is not a v2 source the
     *                      host resolves), used when the batch names no roll: a run of an after-roll rule must name the roll in
     *                      chat it reacts to, so the host records and checks its per-roll claims, audience and scope.
     *                      Null skips that check (unit tests without sources).
     */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors, CatalogSpells catalogSpells,
                        Function<String, SourceAutomation.V2> rulesOfSource) {
        return apply(request, actorId, sheets, fear, posted, disabledActors, catalogSpells, rulesOfSource, null);
    }

    /** @param claim a claim batch's inviting character and source, or null for an ordinary batch */
    static Result apply(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                        Set<String> disabledActors, CatalogSpells catalogSpells,
                        Function<String, SourceAutomation.V2> rulesOfSource, Claim claim) {
        // The label (the rule's, shown as the report title when the client sends no reports) is required, never defaulted.
        closed(request, Set.of("version", "actorId", "source", "rule", "sources", "operations", "label", "roll", "reports", "requestId", "runs", "claim",
                        "usedOptions"),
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
            Function<String, SourceAutomation.V2> reader = claim != null ? key -> null
                    : roll != null ? key -> roll.rulesOf(key, sourceKey) : rulesOfSource;
            messages = resolveFollowUps(messages, runs, sourceKey, sourceName, sourceMetadata, reader, actorId);
            messages = resolveInvites(messages, runs, sourceKey, sourceName, sourceMetadata, reader, actorId);
        }
        // Every run of an after-roll rule claims the roll in chat, all in its one featureUses list, so two runs that share a
        // claim or claim group reject the batch; a batch whose runs include one must name the roll.
        for (Run run : runs) {
            SourceAutomation.V2 runRules = posted != null ? posted.rulesOf(run.source(), sourceKey)
                    : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
            if (!isAfterRollRule(runRules, run.rule())) continue;
            if (posted == null || !request.has("roll"))
                reject(400, "An after-roll rule must name the roll in chat it reacts to.", actorId);
            claimRoll(posted, runRules, run.source(), run.rule(), actorId);
        }
        // After-roll options used on the roll in chat join its card's list of used options.
        if (request.has("usedOptions")) appendUsedOptions(request, posted, actorId);

        BatchOpContext c = new BatchOpContext(request, actorId, sheets, fear, posted, disabledActors, rulesOfSource, claim,
                sourceKey, sourceName, sourceMetadata, operations);
        List<List<String>> postedReports = replay(c, runs);
        for (Object[] used : c.emptied) {
            if (((ObjectNode) used[0]).path("inventory") instanceof ArrayNode rows)
                for (int i = rows.size() - 1; i >= 0; i--) if (rows.get(i) == used[1] && rows.get(i).path("qty").asInt() == 0) rows.remove(i);
            // A consumed weapon (one unit, no saved quantity) leaves its weapon list.
            for (String field : List.of("activeWeapons", "carriedWeapons"))
                if (((ObjectNode) used[0]).path(field) instanceof ArrayNode rows)
                    for (int i = rows.size() - 1; i >= 0; i--) if (rows.get(i) == used[1]) rows.remove(i);
        }
        for (String id : c.changed) {
            ObjectNode sheet = sheets.get(id);
            if (sheet != null) DmEffectProtection.validate(originals.get(id), sheet, null);
        }
        if (!c.changed.contains(actorId)) c.changed.add(actorId);
        if (label.isBlank()) reject(400, "Workflow label cannot be blank.", actorId);
        return new Result(c.fear, c.fear != fear, c.changed, c.stockChanged, c.reports, posted == null ? null : posted.roll(), messages,
                postedReports.stream().map(List::copyOf).toList(), c.inviterGains, List.copyOf(c.reposted), List.copyOf(c.countdowns),
                List.copyOf(c.hostRolls), List.copyOf(c.borrowings), List.copyOf(c.helps), List.copyOf(c.ancestries),
                List.copyOf(c.restRerolls), List.copyOf(c.lineCorrections), List.copyOf(c.gainedItems));
    }

    /** Appends a batch's checked {@code usedOptions} to its roll in chat ({@link UsedRollOptions}). */
    private static void appendUsedOptions(JsonNode request, PostedRoll posted, String actorId) {
        if (posted == null || !request.has("roll")) reject(400, "Used roll options need the roll in chat they were used on.", actorId);
        ArrayNode added = null;
        try {
            added = UsedRollOptions.parse(request);
        } catch (IllegalArgumentException e) {
            reject(400, e.getMessage(), actorId);
        }
        if (added == null) return;
        ArrayNode list = posted.roll().withArray("usedOptions");
        if (list.size() + added.size() > UsedRollOptions.MAX_OPTIONS) reject(400, "That roll lists too many used options.", actorId);
        list.addAll(added);
    }

    /**
     * Applies every operation of the batch through its {@link BatchOpHandler}, in order, and returns the posted-roll report
     * lines of each run.
     */
    private static List<List<String>> replay(BatchOpContext c, List<Run> runs) {
        JsonNode operations = c.operations;
        String actorId = c.actorId;
        List<List<String>> postedReports = new ArrayList<>();
        for (int r = 0; r < runs.size(); r++) postedReports.add(new ArrayList<>());
        // Step usage per (source, rule) across the whole batch: a rule repeated in several runs shares its allowances.
        Map<String, Map<JsonNode, Integer>> stepUsesByRule = new HashMap<>();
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
            c.index = i;
            c.run = run;
            c.runStart = runStart;
            c.stepUses = stepUsesByRule.computeIfAbsent(run.source() + "\n" + run.rule(), key -> new IdentityHashMap<>());
            c.runPosted = postedReports.get(runIndex);
            if (!op.isObject()) reject(400, "Operation " + i + " must be an object.", actorId);
            String type = text(op.path("type"), "operations/" + i + "/type", 1, 80);
            BatchOpHandler handler = BatchOpHandler.HANDLERS.get(type);
            if (handler == null)
                reject(400, "Automation operation \"" + type + "\" is not supported by this host.", actorId);
            handler.apply(op, type, c);
        }
        return postedReports;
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
                // {rule}, resolved against the batch's runs and their sources' v2 rules by resolveFollowUps.
                ObjectNode requested = object(node.path("followUp"), "report follow-up");
                closed(requested, Set.of("rule", "source"), Set.of("rule", "source"));
                followUp = MAPPER.createObjectNode().put("rule", localId(requested.path("rule"), "follow-up rule", actorId))
                        .put("source", text(requested.path("source"), "follow-up source", 1, 300));
            }
            Invite invite = null;
            if (node.has("invite")) {
                // {rule, source}, resolved against the batch's runs and their sources' v2 rules by resolveInvites.
                ObjectNode requested = object(node.path("invite"), "report invitation");
                closed(requested, Set.of("rule", "source", "maxClaims"), Set.of("rule", "source"));
                // The run's value of an expression-valued invite.maxClaims (0 offers no claim); resolveInvites takes it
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
     * A report's chat follow-up : {@code {rule, source}} names the run that produced the
     * report by its source; a run of the batch from that source whose rule (read through its source's v2 automation) declares
     * {@code followUp} equal to the requested rule, which must be a chat-visible action rule of the same source. Two instances
     * whose rules declare the same follow-up therefore each get their own source. The resolved follow-up is the {@code actionFollowUp} wire shape {name, id, label} plus the v2 source key
     * and rule ID; the client's button runs that rule.
     */
    private static List<Message> resolveFollowUps(List<Message> messages, List<Run> runs, String workflowSource, String workflowName,
                                                  Map<String, SourceMeta> metadata,
                                                  Function<String, SourceAutomation.V2> rulesOf,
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
                SourceAutomation.V2 rules = rulesOf == null ? null : rulesOf.apply(run.source());
                if (rules == null) continue;
                JsonNode declaring = null, target = null;
                for (SourceAutomation.Rule rule : rules.rules()) {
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
     * A report's invitation: {@code {rule, source}} names the run that produced the report; that run's rule (read through
     * its source's v2 automation) must declare {@code invite}, whose claim rules of the same source are resolved here.
     */
    private static List<Message> resolveInvites(List<Message> messages, List<Run> runs, String workflowSource, String workflowName,
                                                Map<String, SourceMeta> metadata,
                                                Function<String, SourceAutomation.V2> rulesOf,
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
                SourceAutomation.V2 rules = rulesOf == null ? null : rulesOf.apply(run.source());
                if (rules == null) continue;
                JsonNode declaring = null;
                Map<String, JsonNode> byId = new LinkedHashMap<>();
                for (SourceAutomation.Rule rule : rules.rules()) {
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
                // An expression-valued claim limit is the run's value, which the report carries (the host trusts it, as it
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

    /** The source kind a batch declares for the source {@code key} of {@code sheet} (as `sourceInstances` names it), or "". */
    static String sourceKind(ObjectNode sheet, String key) {
        return key.startsWith("effect:") ? (key.contains("/feature:") ? "effectFeature" : "effect")
                : key.contains("/spell:") ? "spell" : key.endsWith("/borrowed") ? "borrowed"
                : key.contains("/training:") ? "training" : key.contains("/feature:") ? "effectFeature" : rowKind(sheet, key.split("/", 2)[0]);
    }

    static String rowKind(ObjectNode sheet, String id) {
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

    /**
     * Removes the effects of {@code key} that {@code caster} applied from {@code source} (stored {@code sourceKey}) from a
     * sheet; DM-managed and permanent effects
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

}
