package dmmt.online;

import dmmt.log.Log;
import dmmt.log.Timings;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * The automation batch endpoint: applies a browser-built batch of automation operations to the sheets it touches in one
 * transaction, at most once per batch ID, plus the Copycat and Splendor candidate lookups the batches need.
 *
 * <p>Locking: {@link #appliedAutomationBatches} is guarded by the shared lock, which the handlers hold for the whole batch.
 */
final class AutomationBatchEndpoint extends SessionService {
    // Guarded by the shared lock (handleAutomationBatch).
    private final Set<String> appliedAutomationBatches = Collections.newSetFromMap(new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) { return size() > APPLIED_BATCH_MEMORY; }
    });

    /** Most request IDs of applied automation batches the server remembers (per campaign and character), oldest dropped first. */
    static final int APPLIED_BATCH_MEMORY = 1000;

    AutomationBatchEndpoint(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/copycat/{id}", ctx -> sheets().withSheetOperation(ctx, this::handleCopycatCandidates));
        app.get("/api/splendor/{id}", ctx -> sheets().withSheetOperation(ctx, this::handleSplendorCandidates));
        app.post("/api/automation/batch", ctx -> sheets().withSheetOperation(ctx, this::handleAutomationBatch));
    }

    void handleCopycatCandidates(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            try {
                Campaign.Actor borrower = sheets().ownedActor(playerId, ctx.pathParam("id"));
                if (borrower.isDisabled()) throw new IllegalArgumentException("This actor is disabled.");
                ObjectNode own = sheets().storedSheet(borrower.getId());
                JsonNode copycat = CopycatCards.activeBorrower(own);
                if (copycat == null)
                    throw new IllegalArgumentException(TextCatalog.sharedText("copycat.notInLoadout"));
                int maxLevel = CopycatCards.borrowStep(copycat).path("maxLevel").asInt();
                Map<String, ObjectNode> unique = new TreeMap<>();
                for (Campaign.Actor actor : campaign().getActors()) {
                    if (actor.isDisabled() || actor.getId().equals(borrower.getId())) continue;
                    for (JsonNode loaded : sheets().storedSheet(actor.getId()).path("loadout")) {
                        String name = loaded.path("name").asText();
                        JsonNode catalog = sheets().catalogDomainCard(name);
                        if (catalog == null || CopycatCards.borrows(catalog) || catalog.path("level").asInt() < 1
                                || catalog.path("level").asInt() > maxLevel) continue;
                        ObjectNode candidate = MAPPER.createObjectNode().put("actorId", actor.getId()).put("actorName", actor.getName());
                        ObjectNode card = CopycatCards.prepare(catalog, own);
                        // Candidates display ordinary rules; the embedded rules are namespaced only on activation.
                        card.set("automation", catalog.path("automation"));
                        if (catalog.has("spells")) card.set("spells", catalog.path("spells"));
                        candidate.set("card", card);
                        unique.putIfAbsent(name, candidate);
                    }
                }
                ArrayNode cards = MAPPER.createArrayNode();
                unique.values().stream().sorted(Comparator.comparingInt(card -> card.path("card").path("level").asInt()))
                        .forEach(cards::add);
                ObjectNode response = MAPPER.createObjectNode();
                response.set("cards", cards);
                ctx.header("Cache-Control", "no-store");
                json(ctx, 200, response);
            } catch (IllegalArgumentException e) { json(ctx, 400, errorBody(e.getMessage())); }
            catch (IOException e) { json(ctx, 500, errorBody("Could not load Copycat candidates.")); }
        }
    }

    /**
     * Gives {@code copycat} (a Copycat card row of {@code sheet}) a copy of the catalog card {@code catalog} lent by
     * {@code source}, after ending the card it borrowed before (effects, pools, uses and a v2 card's saved state), for the v2
     * {@code borrowCard} operation.
     */
    private void installBorrowedCard(ObjectNode sheet, ObjectNode copycat, Campaign.Actor source, JsonNode catalog) {
        CopycatCards.clear(sheet, copycat);
        ObjectNode embedded = CopycatCards.prepare(catalog, sheet);
        ObjectNode borrowed = copycat.putObject("borrowedCard").put("sourceActorId", source.getId()).put("sourceActorName", source.getName());
        borrowed.set("card", embedded);
        List<JsonNode> copiedSources = new ArrayList<>();
        copiedSources.add(embedded);
        embedded.path("spells").forEach(copiedSources::add);
        // A v2 copied card's pools need no seeding: the fold reads an absent `Copycat/<card>/<pool>` value as the declaring
        // resource's initial value (PassiveStatFold.poolValue). A copied card with leftover version-1 automation fails visibly.
        for (JsonNode copiedSource : copiedSources)
            SourceAutomation.of(copiedSource.path("automation")).requireCurrent(copiedSource.path("name").asText(""));
        sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
    }

    /**
     * A v2 batch's {@code borrowCard} operation. The card row is the acting character's own Copycat (the key names its
     * instance ID); the lender and the card are checked against the host's own sheets and catalog, and the
     * level the browser charged for must be the catalog's. The batch's own operations pay for it and spend its use.
     */
    private void applyBorrowing(Campaign.Actor borrower, ObjectNode sheet, AutomationBatch.Borrowing borrowing) throws IOException {
        String actorId = borrower.getId();
        ObjectNode copycat = null;
        for (JsonNode node : sheet.path("loadout"))
            if (node instanceof ObjectNode card && CopycatCards.borrows(card)
                    && borrowing.source().equals(card.path("instanceId").asText())) copycat = card;
        if (copycat == null) throw new AutomationBatch.Rejection(400, TextCatalog.sharedText("copycat.notInLoadout"), actorId);
        Campaign.Actor source = campaign().actor(borrowing.actor());
        JsonNode catalog = sheets().catalogDomainCard(borrowing.card());
        if (source == null || source.isDisabled() || source.getId().equals(actorId) || catalog != null && CopycatCards.borrows(catalog))
            throw new AutomationBatch.Rejection(400, TextCatalog.sharedText("copycat.chooseOther"), actorId);
        if (CopycatCards.activeCard(sheets().storedSheet(source.getId()), borrowing.card()) == null)
            throw new AutomationBatch.Rejection(409, "The source has vaulted or removed that card. Choose again.", actorId);
        if (catalog == null) throw new AutomationBatch.Rejection(400, "The copied card is no longer in the domain catalog.", actorId);
        int level = catalog.path("level").asInt();
        if (level < 1 || level > borrowing.maxLevel() || level != borrowing.level())
            throw new AutomationBatch.Rejection(409, "That card's level changed. Choose again.", actorId);
        installBorrowedCard(sheet, copycat, source, catalog);
    }

    /**
     * A v2 batch's {@code replaceAncestry} operation, applied with the served ancestry catalog as the browser's
     * {@code replaceAncestry} applies it; rows it adds get instance IDs as a hydration assigns them.
     */
    private void applyAncestryChange(String actorId, ObjectNode sheet, AutomationBatch.AncestryChange change) throws IOException {
        JsonNode document = host.compendiumDirectory() == null ? null : sheets().catalogs().document("ancestries");
        if (document == null || !document.path("entries").isArray())
            throw new AutomationBatch.Rejection(409, "The ancestry catalog is not available on the host.", actorId);
        try {
            AncestryReplacement.apply(sheet, document.path("entries"), change.ancestry(), change.feature());
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(400, e.getMessage(), actorId);
        }
        SheetStore.assignMissingInstanceIds(sheet);
    }

    void handleSplendorCandidates(Context ctx) {
        synchronized (lock) {
            String player = players().requirePlayer(ctx);
            if (player == null) return;
            try {
                Campaign.Actor caster = sheets().ownedActor(player, ctx.pathParam("id"));
                if (caster.isDisabled()) throw new IllegalArgumentException("This character is disabled.");
                ObjectNode response = MAPPER.createObjectNode();
                ArrayNode allies = response.putArray("allies"), features = response.putArray("features");
                for (Campaign.Actor actor : campaign().getActors()) {
                    if (actor.isDisabled() || !sheets().hasPlayerSheet(actor)) continue;
                    ObjectNode sheet = sheets().storedSheet(actor.getId());
                    if (!actor.getId().equals(caster.getId()))
                        allies.addObject().put("actorId", actor.getId()).put("actorName", actor.getName())
                                .put("hp", DeathMoves.recoverableHp(sheet));
                    // A v2 source keeps its uses in its saved automation state, listed by its counters
                    // (entries of the legacy `usage` map are not listed).
                    for (String key : SplendorActions.v2CounterKeys(sheet)) {
                        ObjectNode feature = splendorLimitedFeature(sheet, key);
                        if (feature != null) {
                            feature.put("actorId", actor.getId()).put("actorName", actor.getName());
                            features.add(feature);
                        }
                    }
                }
                ctx.header("Cache-Control", "no-store");
                json(ctx, 200, response);
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read Splendor choices."));
            }
        }
    }

    /** A v2 counter's spent use as Splendor and Invigoration list it ({@link SplendorActions#v2LimitedFeature}), or null. */
    ObjectNode splendorLimitedFeature(ObjectNode sheet, String key) {
        return key.startsWith(SplendorActions.V2_COUNTER) ? SplendorActions.v2LimitedFeature(sheet, key) : null;
    }

    void handleAutomationBatch(Context ctx) {
        automationBatch(ctx, null);
    }

    /**
     * An automation batch. A batch that rolls host dice (a posted roll's rerolled or added dice, a host chat roll) throws them
     * first and is applied again, re-checked, with their faces ({@code thrown}) once they stopped; the response, the changed
     * roll card and the batch's messages wait for it.
     */
    private void automationBatch(Context ctx, Random thrown) {
        long waited = Timings.start();
        synchronized (lock) {
            Timings.record("batch: lock wait", waited);
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            if (ctx.bodyAsBytes().length > AutomationBatch.MAX_BATCH_BYTES) {
                LOG.warn("Refused an automation batch of {} bytes from {}: too large", ctx.bodyAsBytes().length,
                        ActingPerson.name());
                json(ctx, 413, errorBody("Automation batch is too large; split the workflow into a smaller action."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject())
                    throw new AutomationBatch.Rejection(400, "Automation batch must be a JSON object.", null);
                Campaign c = campaign();
                if (c == null) throw new AutomationBatch.Rejection(400, "No online session is running.", null);
                String actorId = request.path("actorId").asText("");
                Campaign.Actor sourceActor = batchActor(playerId, actorId);
                // A request ID is applied at most once: a client resending a batch whose answer it lost gets success, and nothing
                // is applied or posted again.
                AutomationBatch.checkVersion(request, actorId);
                String requestId = AutomationBatch.requestId(request, actorId);
                String appliedKey = requestId == null ? null : c.getId() + "\n" + actorId + "\n" + requestId;
                if (appliedKey != null && appliedAutomationBatches.contains(appliedKey)) {
                    LOG.debug("Automation batch {} for {} was already applied; answered again", Log.clean(requestId),
                            players().actorName(actorId));
                    sheetApi().actionResponse(ctx, playerId, sourceActor);
                    return;
                }

                // A claim of another character's chat benefit, checked and recorded on the report. It is
                // checked first, so a disabled or sheetless inviting character is refused with the claim's own message, not as a missing target.
                FeatureClaims.ClaimContext claim = request.has("claim") ? claims().claimContext(request, sourceActor) : null;
                BatchRun run = new BatchRun(playerId, request, c, actorId, sourceActor, claim);
                if (thrown == null) {
                    long dry = Timings.start();
                    List<Integer> sides = batchDice(run);
                    Timings.record("batch: dry run", dry);
                    if (!sides.isEmpty()) {
                        diceThrows().throwForRequest(ctx, playerId, sides, null, faces -> automationBatch(ctx, faces));
                        return;
                    }
                    // Rolls no dice: the dry run was the run.
                    run.random = dice().diceRandom;
                    finishBatch(ctx, run, appliedKey);
                } else {
                    run.random = thrown;
                    applyBatch(ctx, run, appliedKey);
                }
                LOG.info("{} used '{}' for {} ({} operations, status {})", ActingPerson.name(),
                        Log.clean(request.path("source").path("name").asText("?")), sourceActor.getName(),
                        request.path("operations").size(), ctx.statusCode());
            } catch (AutomationBatch.Rejection e) {
                if (e.status() == 409) {
                    LOG.info("Automation of {} for {} hit a sheet conflict: {}", ActingPerson.name(),
                            players().actorName(e.actorId()), e.getMessage());
                } else {
                    LOG.warn("Refused an automation batch of {} ({}): {}", ActingPerson.name(), e.status(), e.getMessage());
                }
                rejectBatch(ctx, e);
            } catch (JsonProcessingException e) {
                LOG.warn("Refused an automation batch of {}: invalid JSON ({})", ActingPerson.name(), e.getOriginalMessage());
                json(ctx, 400, errorBody("Invalid automation batch JSON."));
            } catch (IllegalArgumentException e) {
                LOG.warn("Refused an automation batch of {}: {}", ActingPerson.name(), e.getMessage());
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                LOG.error("Could not save the automation batch of {}", ActingPerson.name(), e);
                json(ctx, 500, errorBody("Could not save the automation batch."));
            }
        }
    }

    /** One automation batch while it is applied: the request, its acting character and the sheets it changes. */
    private static final class BatchRun {
        final String playerId;
        final JsonNode request;
        final Campaign c;
        final String actorId;
        final Campaign.Actor sourceActor;
        final FeatureClaims.ClaimContext claim;
        /** The sheets the batch changes, by actor ID, starting with the acting character's. */
        final Map<String, ObjectNode> changedSheets = new LinkedHashMap<>();
        /** The acting character's sheet, and its copy from before the batch. */
        ObjectNode acting;
        ObjectNode actingBefore;
        AutomationBatch.Result batch;
        /** The rest report whose die the batch rerolled, if any, and the lines its rerolls report. */
        ObjectNode rerolledReport;
        final List<String> rerollLines = new ArrayList<>();
        /** The source of a message without a roll source of its own. */
        ObjectNode defaultSource;
        /** The host dice the batch rolls: the thrown faces, the host's, or a dry run's recorder. */
        Random random;

        BatchRun(String playerId, JsonNode request, Campaign c, String actorId, Campaign.Actor sourceActor,
                 FeatureClaims.ClaimContext claim) {
            this.playerId = playerId;
            this.request = request;
            this.c = c;
            this.actorId = actorId;
            this.sourceActor = sourceActor;
            this.claim = claim;
        }
    }

    /** The batch's acting character, which the player must own and which must be enabled. */
    private Campaign.Actor batchActor(String playerId, String actorId) throws IOException {
        Campaign.Actor sourceActor;
        try {
            sourceActor = sheets().ownedActor(playerId, actorId);
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(403, e.getMessage(), actorId);
        }
        if (sourceActor.isDisabled())
            throw new AutomationBatch.Rejection(403, "This character is disabled.", actorId);
        return sourceActor;
    }

    /**
     * The host dice a batch rolls, in the order it rolls them, found by running its operations on the loaded sheets with a
     * recorder (nothing is saved or sent; a refusal answers before any die is thrown). Without dice the run is complete as far.
     */
    private List<Integer> batchDice(BatchRun run) throws IOException {
        loadBatchSheets(run);
        try {
            return PhysicalDice.sides(dry -> {
                run.random = dry;
                try {
                    runOperations(run);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                for (AutomationBatch.HostRoll hostRoll : run.batch.hostRolls())
                    DiceRoller.roll(FeatureSteps.hostRollExpression(hostRoll), config.maxDice(), dry);
            });
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /** Applies a batch whose request was accepted, saves it in one store transaction and announces it. */
    private void applyBatch(Context ctx, BatchRun run, String appliedKey) throws IOException {
        long t = Timings.start();
        loadBatchSheets(run);
        Timings.record("batch: load sheets", t);
        t = Timings.start();
        runOperations(run);
        Timings.record("batch: operations", t);
        finishBatch(ctx, run, appliedKey);
    }

    /** Finishes a batch whose operations ran: its rest rerolls, claim and help, then saves and announces it. */
    private void finishBatch(Context ctx, BatchRun run, String appliedKey) throws IOException {
        long t = Timings.start();
        rerollRestDice(run);
        checkClaim(run);
        List<ObjectNode> helpMessages = giveBatchHelp(run);
        List<String> deathReports = finishBatchSheets(run);
        Timings.record("batch: finish sheets", t);
        t = Timings.start();
        List<ObjectNode> messages = batchMessages(run, deathReports);
        // The Help an Ally announcement follows the batch's messages (a help rule posts no report of its own).
        messages.addAll(helpMessages);
        List<ObjectNode> reposted = repostedRolls(run);
        Timings.record("batch: messages", t);
        t = Timings.start();
        saveBatch(run, messages, reposted);
        Timings.record("batch: save", t);
        publishBatch(ctx, run, appliedKey, messages, reposted);
    }

    /** Collects the sheets the batch changes: the acting character's, its targets' and those that hold a replaced effect. */
    private void loadBatchSheets(BatchRun run) throws IOException {
        run.changedSheets.put(run.actorId, sheets().storedSheet(run.actorId));
        for (String targetId : automationBatchTargetIds(run.request)) {
            if (targetId.equals(run.actorId)) continue;
            Campaign.Actor target = run.c.actor(targetId);
            if (target == null || target.isDisabled())
                throw new AutomationBatch.Rejection(403, "Choose an active character as the workflow target.", run.actorId);
            String stored = store.loadSheet(run.c.getId(), targetId);
            // An actor without a saved sheet (an NPC token, a selectTargets "anyActor" target) can receive effects, which
            // start its sheet (storedSheet); nothing else can change it.
            if (stored == null && effectsOnly(run.request, targetId)) {
                run.changedSheets.put(targetId, MAPPER.createObjectNode());
                continue;
            }
            if (stored == null)
                throw new AutomationBatch.Rejection(403, "The target character has no saved sheet and cannot be changed.", run.actorId);
            run.changedSheets.put(targetId, sheets().hydrateSheet(targetId, stored));
        }
        // An effect the caster holds on one character at a time (stacking replaceSourceEverywhere)
        // leaves every active character's saved sheet: the sheets that hold one join the batch,
        // which removes it there (AutomationBatch.removeCasterEffects).
        List<String[]> everywhere = replacedEverywhere(run.request);
        if (!everywhere.isEmpty())
            for (Campaign.Actor other : run.c.getActors()) {
                if (other.isDisabled() || run.changedSheets.containsKey(other.getId())) continue;
                String stored = store.loadSheet(run.c.getId(), other.getId());
                if (stored == null) continue;
                ObjectNode sheet = sheets().hydrateSheet(other.getId(), stored);
                ObjectNode probe = sheet.deepCopy();
                boolean holds = false;
                String caster = run.claim == null ? run.actorId : run.claim.claim().sourceActorId();
                for (String[] replaced : everywhere) holds |= AutomationBatch.removeCasterEffects(probe, replaced[0], replaced[1], caster);
                if (holds) run.changedSheets.put(other.getId(), sheet);
            }
    }

    /**
     * Applies the batch's operations to its sheets with the rules of its sources, then installs the cards it borrows and the
     * ancestry it replaces.
     */
    private void runOperations(BatchRun run) throws IOException {
        JsonNode request = run.request;
        // The workflow source's v2 rules, and another declared source's (the other runs of a batch): an after-roll rule's
        // run must name its roll, which it claims and whose audience and scope it is checked against.
        ObjectNode acting = run.changedSheets.get(run.actorId);
        run.acting = acting;
        String workflowKey = request.path("source").path("key").asText("");
        SourceAutomation.V2 rules = batchSourceRules(acting, workflowKey, request.path("source").path("name").asText(""));
        Function<String, SourceAutomation.V2> others =
                key -> batchSourceRules(acting, key, request.path("sources").path(key).path("name").asText(""));
        Map<String, Optional<SourceAutomation.V2>> read = new HashMap<>();
        Function<String, SourceAutomation.V2> rulesOfSource = key -> key.equals(workflowKey) ? rules
                : read.computeIfAbsent(key, k -> Optional.ofNullable(others.apply(k))).orElse(null);
        AutomationBatch.PostedRoll posted = null;
        if (request.has("roll")) {
            ObjectNode roll = dice().findSessionRoll(request.path("roll"));
            dice().requireVisibleRoll(run.sourceActor, roll);
            // Audience otherPlayer compares the poster with the acting character's owner.
            boolean otherPlayer = run.sourceActor.getOwnerId() == null || !run.sourceActor.getOwnerId().equals(roll.path("fromId").asText(""));
            posted = new AutomationBatch.PostedRoll(roll.deepCopy(), rules, config.maxDice(), run.random, others,
                    roll.path("actorId").asText(""), dice().rollIdentity(roll), otherPlayer);
        }
        // The sheet before the batch: a claim that leaves it unchanged is refused, and an invitation names its source as the
        // batch found it (a consumable's last use removes its row).
        run.actingBefore = acting.deepCopy();
        FeatureClaims.ClaimContext claim = run.claim;
        // An unstored spell of a domain card is accepted only when the catalog indexes it, as batchSourceRules reads it.
        AutomationBatch.Result batch = AutomationBatch.apply(request, run.actorId, run.changedSheets, run.c.getFear(), posted,
                CharacterSheetRules.disabledActors(run.c),
                (card, spell) -> sheets().catalogAutomation("card:" + card + "/" + spell, spell, null) != null,
                claim == null ? rulesOfSource : null, claim == null ? null : claim.claim());
        run.batch = batch;
        // The cards the batch borrows are installed from the host's own sheets and catalog, in the same transaction.
        for (AutomationBatch.Borrowing borrowing : batch.borrowings()) applyBorrowing(run.sourceActor, acting, borrowing);
        // The ancestry the batch replaces, from the host's own ancestry catalog, in the same transaction.
        for (AutomationBatch.AncestryChange change : batch.ancestries()) applyAncestryChange(run.actorId, acting, change);
        // The items the batch gains, from the host's own consumable and item catalogs, in the same transaction.
        for (AutomationBatch.GainedItem gained : batch.gainedItems()) applyGainedItem(run.actorId, acting, gained);
    }

    private void applyGainedItem(String actorId, ObjectNode sheet, AutomationBatch.GainedItem gained) throws IOException {
        for (String category : List.of("consumables", "items")) {
            JsonNode document = host.compendiumDirectory() == null ? null : sheets().catalogs().document(category);
            if (document == null) continue;
            for (JsonNode entry : document.path("entries")) {
                if (!gained.item().equals(entry.path("name").asText())) continue;
                try {
                    CompendiumEntries.add(sheet, category, entry);
                } catch (IllegalArgumentException e) {
                    throw new AutomationBatch.Rejection(400, e.getMessage(), actorId);
                }
                sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
                SheetStore.assignMissingInstanceIds(sheet);
                return;
            }
        }
        throw new AutomationBatch.Rejection(409, "The item " + gained.item() + " is not in the host's catalog.", actorId);
    }

    /**
     * The rest report dice the batch rerolled, applied to the stored report and the resting character's track in the
     * batch's transaction; their report lines follow the run's report.
     */
    private void rerollRestDice(BatchRun run) throws IOException {
        for (AutomationBatch.RestReroll reroll : run.batch.restRerolls()) rerollRestDie(run, reroll);
    }

    private void rerollRestDie(BatchRun run, AutomationBatch.RestReroll reroll) throws IOException {
        String actorId = run.actorId;
        ObjectNode report;
        Campaign.Actor recipient;
        try {
            report = rest().restReport(reroll.messageId(), reroll.messageTs());
            recipient = rest().restRecipient(report);
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(400, e.getMessage(), actorId);
        }
        ObjectNode die;
        try {
            die = RestService.restDie(report, reroll.die());
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(409, e.getMessage(), actorId);
        }
        if (die.path("value").asInt() != reroll.previous() || !die.path("expression").asText().equals(reroll.expression()))
            throw new AutomationBatch.Rejection(409, "That downtime die changed. Reopen the report and try again.", actorId);
        ObjectNode recipientSheet = null;
        if (die.has("resource")) {
            recipientSheet = run.changedSheets.get(recipient.getId());
            if (recipientSheet == null) {
                recipientSheet = sheets().storedSheet(recipient.getId());
                run.changedSheets.put(recipient.getId(), recipientSheet);
            }
        }
        String feature = run.request.path("sources").path(reroll.source()).path("name").asText("Feature");
        try {
            run.rerollLines.addAll(RestService.applyRestDieReroll(report, die, reroll.rolled(), recipient, recipientSheet, feature,
                    run.sourceActor.getName()));
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(409, e.getMessage(), actorId);
        }
        run.rerolledReport = report;
    }

    /** Refuses a claim that changes nothing, and ties a claimed effect to the inviting character's effect instance. */
    private void checkClaim(BatchRun run) throws IOException {
        FeatureClaims.ClaimContext claim = run.claim;
        // A claim that changes nothing on the claimant's sheet is refused.
        if (claim != null && run.acting.equals(run.actingBefore))
            throw new AutomationBatch.Rejection(409, "No benefit available: already at maximum Hope or nothing to clear.", run.actorId);
        // A claimed effect that requires the inviting character's effect is tied to the instance the invitation recorded,
        // which the character must still hold ("That circle has ended").
        if (claim != null) {
            String inviterId = claim.claim().sourceActorId();
            try {
                LinkedGrants.claimSourceEffects(run.acting, run.actingBefore, claim.message().path("actionBenefits"),
                        run.changedSheets.containsKey(inviterId) ? run.changedSheets.get(inviterId) : sheets().storedSheet(inviterId));
            } catch (IllegalArgumentException e) {
                throw new AutomationBatch.Rejection(409, e.getMessage(), run.actorId);
            }
        }
    }

    /**
     * The help of the batch's help rules, given in the batch's transaction (the ally's help effect, the helper's Evasion and
     * the Help an Ally announcement); the batch posts the announcements instead of a report.
     */
    private List<ObjectNode> giveBatchHelp(BatchRun run) throws IOException {
        List<ObjectNode> helpMessages = new ArrayList<>();
        for (AutomationBatch.Help help : run.batch.helps()) {
            Campaign.Actor ally = run.c.actor(help.ally());
            if (ally == null || ally.isDisabled() || !sheets().hasPlayerSheet(ally))
                throw new AutomationBatch.Rejection(403, "Choose an active ally with a saved player character sheet.", run.actorId);
            String feature = run.request.path("sources").path(help.source()).path("name").asText("");
            helpMessages.add(features().giveHelp(run.sourceActor, run.acting, ally, run.changedSheets.get(help.ally()),
                    feature.isBlank() ? null : feature, help.die(), help.spellcastOnly(), help.hopeSpent()));
        }
        return helpMessages;
    }

    /** Settles the death changes and derived values of every changed sheet; returns the death move report lines. */
    private List<String> finishBatchSheets(BatchRun run) throws IOException {
        List<String> deathReports = commits().normalizeDeathChanges(run.changedSheets);
        for (ObjectNode sheet : run.changedSheets.values()) {
            dice().reconcileCapacity(sheet);
            DeathMoves.sync(sheet);
            sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
            if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
                throw new IllegalArgumentException("The character sheet is too large.");
        }
        return deathReports;
    }

    /** The chat messages that report the batch; the first one records the batch's roll operations. */
    private List<ObjectNode> batchMessages(BatchRun run, List<String> deathReports) throws IOException {
        JsonNode request = run.request;
        String sourceName = request.path("source").path("name").asText("Automation");
        // AutomationBatch.apply checked the required label.
        String label = request.path("label").asText();
        Campaign.Player player = run.c.player(run.playerId);
        String sender = player == null ? run.sourceActor.getName() : player.getName();
        run.defaultSource = MAPPER.createObjectNode().put("name", sourceName).put("text", "")
                .put("source", request.path("source").path("key").asText(""));
        List<ObjectNode> messages = new ArrayList<>();
        if (run.batch.messages() == null) {
            // Without client reports: one message titled by the label, with the report and roll lines.
            List<String> reportLines = new ArrayList<>(run.batch.reports());
            reportLines.addAll(run.rerollLines);
            reportLines.addAll(deathReports);
            if (reportLines.isEmpty()) reportLines.add("Workflow completed.");
            messages.add(chat().actionMessage(run.playerId, sender, run.actorId, label, run.sourceActor.getName(), reportLines,
                    run.defaultSource));
        } else {
            addReportMessages(run, sender, label, deathReports, messages);
        }
        if (!messages.isEmpty()) {
            var rollOperations = messages.getFirst().putArray("automationRolls");
            for (JsonNode operation : request.path("operations")) {
                if (Set.of("roll", "chatRoll", "damageRoll", "table", "editDice", "requestRoll")
                        .contains(operation.path("type").asText()) && operation.has("roll"))
                    rollOperations.add(operation.deepCopy());
            }
        }
        return messages;
    }

    /**
     * The messages of the client's reports, which are the record; an empty list posts nothing unless a death move needs
     * reporting. The host's lines about the posted roll it changed (new faces and totals the client cannot know) follow the
     * report of the run that made them: the sheet sends one report per run, in run order. Lines of runs without a report of
     * their own follow the last report.
     */
    private void addReportMessages(BatchRun run, String sender, String label, List<String> deathReports, List<ObjectNode> messages)
            throws IOException {
        AutomationBatch.Result batch = run.batch;
        List<AutomationBatch.Message> reports = batch.messages();
        List<List<String>> postedLines = batch.postedReports();
        for (int i = 0; i < reports.size(); i++) {
            AutomationBatch.Message report = reports.get(i);
            List<String> lines = new ArrayList<>(report.lines());
            if (run.claim != null && !batch.inviterGains().isEmpty()) correctInviterLines(run, lines);
            if (i < postedLines.size()) lines.addAll(postedLines.get(i));
            if (i == reports.size() - 1) for (int j = reports.size(); j < postedLines.size(); j++) lines.addAll(postedLines.get(j));
            if (i == reports.size() - 1) lines.addAll(run.rerollLines);
            ObjectNode message = chat().actionMessage(run.playerId, sender, run.actorId, report.title(), run.sourceActor.getName(), lines,
                    report.rollSource() == null ? run.defaultSource : report.rollSource());
            // A v2 chat follow-up, resolved by the batch through the source's
            // v2 automation, is attached as the message's actionFollowUp with the v2 source key and rule its button runs.
            if (report.followUp() != null) message.set("actionFollowUp", report.followUp().deepCopy());
            // The claims the run's rule invites, resolved by the batch through the source's v2 automation,
            // attached as the message's actionBenefits with the v2 source and rule each option runs.
            if (report.invite() != null) claims().attachInvite(message, run.sourceActor, run.actingBefore, report.invite(), run.acting);
            messages.add(message);
        }
        // Without a client report (an empty list), the host's posted-roll lines and death results still get the default message.
        List<String> unreported = new ArrayList<>();
        if (reports.isEmpty()) postedLines.forEach(unreported::addAll);
        if (reports.isEmpty()) unreported.addAll(run.rerollLines);
        unreported.addAll(deathReports);
        if (!unreported.isEmpty()) messages.add(chat().actionMessage(run.playerId, sender, run.actorId, label,
                run.sourceActor.getName(), unreported, run.defaultSource));
    }

    /** States the Hope the inviting character's live sheet really gained in a claim's report, where its snapshot differed. */
    private void correctInviterLines(BatchRun run, List<String> lines) {
        Campaign.Actor inviter = run.c.actor(run.claim.claim().sourceActorId());
        // The line is rebuilt from the change (TextTemplates mirrors the browser's wording), not edited.
        for (AutomationBatch.InviterGain gain : run.batch.inviterGains()) {
            if (inviter == null || !"gain".equals(gain.operation())) continue;
            String reported = TextTemplates.trackGainLine(inviter.getName(), gain.track(), gain.reported());
            String applied = TextTemplates.trackGainLine(inviter.getName(), gain.track(), gain.applied());
            lines.replaceAll(line -> line.equals(reported) ? applied : line);
        }
        // A claim rule's own report step that states the gain (Share the Burden: "...; Caster gained 1 Hope.")
        // is restated from its template and values with the applied amount (AutomationBatch.LineCorrection).
        for (AutomationBatch.LineCorrection correction : run.batch.lineCorrections())
            lines.replaceAll(line -> line.equals(correction.reported()) ? correction.applied() : line);
    }

    /**
     * Rolls the batch posts again without some of their dice (repostRoll), which follow its messages in the same store
     * transaction (the batch is the request that makes them visible, so no host round trip precedes them), then the chat
     * rolls the host rolls itself (requestChatRoll {host: true}), posted with the batch so a rejected batch posts no roll;
     * their card line reads the Fear the batch left ({fear}) and the total ({result}). Both are session rolls that after-roll
     * rules can name.
     */
    private List<ObjectNode> repostedRolls(BatchRun run) {
        List<ObjectNode> reposted = new ArrayList<>();
        for (ObjectNode copy : run.batch.reposted()) {
            copy.put("id", chat().nextChatId()).put("type", "roll").put("ts", System.currentTimeMillis());
            reposted.add(copy);
        }
        for (AutomationBatch.HostRoll hostRoll : run.batch.hostRolls())
            reposted.add(steps().hostRollMessage(run.sourceActor, run.acting, hostRoll, run.defaultSource, run.batch.fear(), run.random));
        return reposted;
    }

    /** Saves the changed sheets, the batch's messages and rolls, and its Fear and countdowns in one store transaction. */
    private void saveBatch(BatchRun run, List<ObjectNode> messages, List<ObjectNode> reposted) throws IOException {
        Campaign c = run.c;
        AutomationBatch.Result batch = run.batch;
        Map<String, ObjectNode> changedSheets = run.changedSheets;
        List<ObjectNode> persisted = new ArrayList<>(messages);
        persisted.addAll(reposted);
        // A claim's report message, with the claim recorded, is saved in the same transaction as the sheets.
        ObjectNode replacement = batch.postedRoll() != null ? batch.postedRoll() : run.claim == null ? run.rerolledReport : run.claim.message();
        if (!batch.countdowns().isEmpty()) {
            // Countdowns the batch starts join the session's in the same transaction.
            List<Campaign.Countdown> countdowns = new ArrayList<>(c.getCountdowns());
            for (AutomationBatch.NewCountdown started : batch.countdowns())
                countdowns.add(new Campaign.Countdown(UUID.randomUUID().toString(), started.name(), started.start(), started.start()));
            store.saveSheetsResultsAndCountdowns(c.getId(), changedSheets, replacement, List.copyOf(persisted), batch.fear(), countdowns);
            c.setFear(batch.fear());
            c.setCountdowns(countdowns);
            maps().patchAllMaps(next -> {
                next.put("fear", batch.fear());
                next.set("countdowns", MAPPER.valueToTree(countdowns));
            });
            host.campaignChanged(c);
        } else if (batch.fearChanged()) {
            store.saveFearReward(c.getId(), changedSheets, replacement, List.copyOf(persisted), batch.fear());
            c.setFear(batch.fear());
            maps().patchAllMaps(next -> next.put("fear", batch.fear()));
            host.campaignChanged(c);
        } else {
            store.saveSheetsAndResults(c.getId(), changedSheets, replacement, List.copyOf(persisted));
        }
    }

    /** Announces a saved batch: the changed rolls and reports, the sheets' feature state, and its messages and rolls. */
    private void publishBatch(Context ctx, BatchRun run, String appliedKey, List<ObjectNode> messages, List<ObjectNode> reposted)
            throws IOException {
        AutomationBatch.Result batch = run.batch;
        FeatureClaims.ClaimContext claim = run.claim;
        for (ObjectNode roll : reposted) dice().sessionRolls.add(DiceService.rollKey(roll.path("id").asLong(), roll.path("ts").asLong()));
        if (batch.postedRoll() != null) dice().broadcastRollUpdate(batch.postedRoll());
        if (run.rerolledReport != null) chat().broadcastChatUpdate(run.rerolledReport);
        if (claim != null) {
            if ("roll".equals(claim.message().path("type").asText())) dice().broadcastRollUpdate(claim.message());
            else chat().broadcastChatUpdate(claim.message());
        }
        long t = Timings.start();
        batch.stockChanged().forEach(commits()::stockChanged);
        for (var entry : run.changedSheets.entrySet()) {
            Campaign.Actor actor = run.c.actor(entry.getKey());
            if (actor != null) commits().sendFeatureState(actor, entry.getValue());
        }
        Timings.record("batch: announce sheets", t);
        if (appliedKey != null) appliedAutomationBatches.add(appliedKey);
        t = Timings.start();
        for (ObjectNode message : messages) chat().deliver(message, null, false);
        // A whispered roll's copy goes to the same recipients.
        for (ObjectNode roll : reposted) chat().deliver(roll, roll.path("toId").asText(""), false);
        Timings.record("batch: deliver messages", t);
        t = Timings.start();
        sheetApi().actionResponse(ctx, run.playerId, run.sourceActor);
        Timings.record("batch: sheet response", t);
    }

    /** Answers a refused batch; a conflict includes the affected character's latest sheet and version. */
    private void rejectBatch(Context ctx, AutomationBatch.Rejection e) {
        ObjectNode body = errorBody(e.getMessage());
        if (e.status() == 409 && e.actorId() != null && campaign() != null) {
            Campaign.Actor actor = campaign().actor(e.actorId());
            if (actor != null) {
                try {
                    String stored = store.loadSheet(campaign().getId(), actor.getId());
                    ObjectNode latest = stored == null ? MAPPER.createObjectNode() : sheets().hydrateSheet(actor.getId(), stored);
                    SheetService.setSheetName(latest, actor.getName());
                    body.set("sheet", latest);
                    body.put("version", SheetService.sheetVersion(stored, actor));
                } catch (IOException io) {
                    LOG.warn("Could not include the latest sheet in an automation conflict", io);
                }
            }
        }
        json(ctx, e.status(), body);
    }

    /**
     * The validated v2 automation of a batch's workflow source, read with the action-scope copy rule of the host automation
     * accessor (the catalog copy when the catalog indexes the source, else the stored copy), or null when the source is
     * not v2 or not a top-level row, effect or spell of the sheet.
     */
    SourceAutomation.V2 batchSourceRules(ObjectNode sheet, String key, String name) {
        if (key.startsWith("effect:")) {
            // A feature an effect grants is the nested source "effect:<id>/feature:<index>"; its after-roll
            // rules claim a roll, and its claim rules and invitations are read, like any other v2 source's.
            int nested = key.indexOf("/feature:");
            String id = key.substring("effect:".length(), nested < 0 ? key.length() : nested);
            for (JsonNode effect : sheet.path("effects"))
                if (id.equals(effect.path("id").asText())) {
                    JsonNode row = effect;
                    if (nested >= 0) {
                        try { row = effect.path("features").get(Integer.parseInt(key.substring(nested + "/feature:".length()))); }
                        catch (NumberFormatException e) { row = null; }
                        if (row == null) return null;
                    }
                    SourceAutomation stored = SourceAutomation.of(row.path("automation"));
                    return stored.isV2() ? stored.v2("classes", row.path("name").asText(name), SourceAutomation.paramTypes(effect)) : null;
                }
            return null;
        }
        String root = key.split("/", 2)[0];
        String spell = key.startsWith(root + "/spell:") ? key.substring((root + "/spell:").length()) : null;
        if (!key.equals(root) && spell == null) return null;
        Map<String, String> prefixes = Map.of("features", "feat:", "heritage", "feat:", "loadout", "card:", "vault", "card:",
                "activeWeapons", "weapon:", "carriedWeapons", "weapon:", "activeArmor", "armor:", "carriedArmor", "armor:", "inventory", "item:");
        Map<String, String> categories = Map.of("feat:", "classes", "card:", "domain-cards", "weapon:", "weapons", "armor:", "armor", "item:", "items");
        for (var field : prefixes.entrySet()) {
            JsonNode value = sheet.path(field.getKey());
            for (JsonNode row : value.isArray() ? value : value.isObject() ? MAPPER.createArrayNode().add(value) : MAPPER.createArrayNode()) {
                if (!root.equals(row.path("instanceId").asText(null))) continue;
                String prefix = field.getValue();
                JsonNode linked = row.path("catalog").path("category");
                String category = linked.isTextual() && Set.of("ancestries", "armor", "classes", "communities", "consumables",
                        "domain-cards", "items", "transformations", "weapons").contains(linked.asText()) ? linked.asText() : categories.get(prefix);
                if ("heritage".equals(field.getKey()) && !linked.isTextual()) category = "ancestries";
                JsonNode stored = row.path("automation");
                String rowName = row.path("name").asText();
                String legacy = prefix + rowName;
                String sourceName = rowName;
                if (spell != null) {
                    stored = MAPPER.missingNode();
                    for (JsonNode candidate : row.path("spells"))
                        if (spell.equals(candidate.path("name").asText())) stored = candidate.path("automation");
                    legacy = "card:" + rowName + "/" + spell;
                    sourceName = spell;
                    category = "domain-cards";
                }
                SourceAutomation resolved = SourceAutomation.resolve(sheets().catalogAutomation(legacy, sourceName, null), stored);
                return resolved.isV2() ? resolved.v2(category, sourceName) : null;
            }
        }
        return null;
    }

    /** Whether every operation of the batch that names {@code actorId} applies or removes one of its effects. */
    private static boolean effectsOnly(JsonNode request, String actorId) {
        for (JsonNode operation : request.path("operations")) {
            String type = operation.path("type").asText();
            boolean effect = "applyEffect".equals(type) || "removeEffect".equals(type);
            if (!effect && operation.toString().contains("\"" + actorId + "\"")) return false;
        }
        return true;
    }

    /** The {key, source} of each effect a batch applies with stacking replaceSourceEverywhere. */
    private static List<String[]> replacedEverywhere(JsonNode request) {
        List<String[]> out = new ArrayList<>();
        for (JsonNode operation : request.path("operations"))
            if ("applyEffect".equals(operation.path("type").asText())
                    && "replaceSourceEverywhere".equals(operation.path("effect").path("stacking").asText()))
                out.add(new String[] {operation.path("effect").path("key").asText(), operation.path("source").asText()});
        return out;
    }

    Set<String> automationBatchTargetIds(JsonNode request) {
        Set<String> ids = new LinkedHashSet<>();
        JsonNode operations = request.path("operations");
        if (!operations.isArray()) return ids;
        for (JsonNode operation : operations) {
            // The ally a help rule helps.
            if ("helpAlly".equals(operation.path("type").asText()) && operation.path("ally").isTextual())
                ids.add(operation.path("ally").asText());
            if ("spend".equals(operation.path("type").asText()) || "change".equals(operation.path("type").asText())) {
                JsonNode ref = operation.path("resource").path("resource");
                if (ref.path("actor").isTextual()) ids.add(ref.path("actor").asText());
            } else if ("applyEffect".equals(operation.path("type").asText())
                    || "removeEffect".equals(operation.path("type").asText())
                    // The character whose spent use a rule restores.
                    || "restoreUse".equals(operation.path("type").asText())) {
                String holder = operation.path("holder").asText("");
                if (!holder.isBlank() && !holder.startsWith("entity:")) ids.add(holder);
            }
        }
        return ids;
    }
}
