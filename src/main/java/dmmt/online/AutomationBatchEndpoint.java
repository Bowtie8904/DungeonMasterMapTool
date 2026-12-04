package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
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
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;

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

    AutomationBatchEndpoint(SessionContext session) {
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
                if (CopycatCards.activeCard(own, "Copycat") == null)
                    throw new IllegalArgumentException("Copycat must be in your active loadout.");
                Map<String, ObjectNode> unique = new TreeMap<>();
                for (Campaign.Actor actor : campaign().getActors()) {
                    if (actor.isDisabled() || actor.getId().equals(borrower.getId())) continue;
                    for (JsonNode loaded : sheets().storedSheet(actor.getId()).path("loadout")) {
                        String name = loaded.path("name").asText();
                        JsonNode catalog = sheets().catalogDomainCard(name);
                        if (catalog == null || "Copycat".equals(name) || catalog.path("level").asInt() < 1 || catalog.path("level").asInt() > 8) continue;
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
            if (node instanceof ObjectNode card && "Copycat".equals(card.path("name").asText())
                    && borrowing.source().equals(card.path("instanceId").asText())) copycat = card;
        if (copycat == null) throw new AutomationBatch.Rejection(400, "Copycat must be in your active loadout.", actorId);
        Campaign.Actor source = campaign().actor(borrowing.actor());
        if (source == null || source.isDisabled() || source.getId().equals(actorId) || "Copycat".equals(borrowing.card()))
            throw new AutomationBatch.Rejection(400, "Choose a domain card from another actor's active loadout.", actorId);
        if (CopycatCards.activeCard(sheets().storedSheet(source.getId()), borrowing.card()) == null)
            throw new AutomationBatch.Rejection(409, "The source has vaulted or removed that card. Choose again.", actorId);
        JsonNode catalog = sheets().catalogDomainCard(borrowing.card());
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
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            if (ctx.bodyAsBytes().length > AutomationBatch.MAX_BATCH_BYTES) {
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
                Campaign.Actor sourceActor;
                try {
                    sourceActor = sheets().ownedActor(playerId, actorId);
                } catch (IllegalArgumentException e) {
                    throw new AutomationBatch.Rejection(403, e.getMessage(), actorId);
                }
                if (sourceActor.isDisabled())
                    throw new AutomationBatch.Rejection(403, "This character is disabled.", actorId);
                // A request ID is applied at most once: a client resending a batch whose answer it lost gets success, and nothing
                // is applied or posted again.
                AutomationBatch.checkVersion(request, actorId);
                String requestId = AutomationBatch.requestId(request, actorId);
                String appliedKey = requestId == null ? null : c.getId() + "\n" + actorId + "\n" + requestId;
                if (appliedKey != null && appliedAutomationBatches.contains(appliedKey)) {
                    sheetApi().actionResponse(ctx, playerId, sourceActor);
                    return;
                }

                // A claim of another character's chat benefit, checked and recorded on the report. It is
                // checked first, so a disabled or sheetless inviting character is refused with the claim's own message, not as a missing target.
                FeatureClaims.ClaimContext claim = request.has("claim") ? claims().claimContext(request, sourceActor) : null;
                Map<String, ObjectNode> changedSheets = new LinkedHashMap<>();
                changedSheets.put(actorId, sheets().storedSheet(actorId));
                for (String targetId : automationBatchTargetIds(request)) {
                    if (targetId.equals(actorId)) continue;
                    Campaign.Actor target = c.actor(targetId);
                    if (target == null || target.isDisabled())
                        throw new AutomationBatch.Rejection(403, "Choose an active character as the workflow target.", actorId);
                    String stored = store.loadSheet(c.getId(), targetId);
                    // An actor without a saved sheet (an NPC token, a selectTargets "anyActor" target) can receive effects, which
                    // start its sheet (storedSheet); nothing else can change it.
                    if (stored == null && effectsOnly(request, targetId)) {
                        changedSheets.put(targetId, MAPPER.createObjectNode());
                        continue;
                    }
                    if (stored == null)
                        throw new AutomationBatch.Rejection(403, "The target character has no saved sheet and cannot be changed.", actorId);
                    changedSheets.put(targetId, sheets().hydrateSheet(targetId, stored));
                }
                // An effect the caster holds on one character at a time (stacking replaceSourceEverywhere)
                // leaves every active character's saved sheet: the sheets that hold one join the batch,
                // which removes it there (AutomationBatch.removeCasterEffects).
                List<String[]> everywhere = replacedEverywhere(request);
                if (!everywhere.isEmpty())
                    for (Campaign.Actor other : c.getActors()) {
                        if (other.isDisabled() || changedSheets.containsKey(other.getId())) continue;
                        String stored = store.loadSheet(c.getId(), other.getId());
                        if (stored == null) continue;
                        ObjectNode sheet = sheets().hydrateSheet(other.getId(), stored);
                        ObjectNode probe = sheet.deepCopy();
                        boolean holds = false;
                        String caster = claim == null ? actorId : claim.claim().sourceActorId();
                        for (String[] replaced : everywhere) holds |= AutomationBatch.removeCasterEffects(probe, replaced[0], replaced[1], caster);
                        if (holds) changedSheets.put(other.getId(), sheet);
                    }

                // The workflow source's v2 rules, and another declared source's (the other runs of a batch, F1): an after-roll rule's
                // run must name its roll, which it claims and whose audience and scope it is checked against.
                ObjectNode acting = changedSheets.get(actorId);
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
                    dice().requireVisibleRoll(sourceActor, roll);
                    // Audience otherPlayer compares the poster with the acting character's owner.
                    boolean otherPlayer = sourceActor.getOwnerId() == null || !sourceActor.getOwnerId().equals(roll.path("fromId").asText(""));
                    posted = new AutomationBatch.PostedRoll(roll.deepCopy(), rules, config.maxDice(), dice().diceRandom, others,
                            roll.path("actorId").asText(""), dice().rollIdentity(roll), otherPlayer);
                }
                // The sheet before the batch: a claim that leaves it unchanged is refused, and an invitation names its source as the
                // batch found it (a consumable's last use removes its row, G3d).
                ObjectNode actingBefore = acting.deepCopy();
                // An unstored spell of a domain card is accepted only when the catalog indexes it, as batchSourceRules reads it.
                AutomationBatch.Result batch = AutomationBatch.apply(request, actorId, changedSheets, c.getFear(), posted,
                        CharacterSheetRules.disabledActors(c),
                        (card, spell) -> sheets().catalogAutomation("card:" + card + "/" + spell, spell, null) != null,
                        claim == null ? rulesOfSource : null, claim == null ? null : claim.claim());
                // The cards the batch borrows are installed from the host's own sheets and catalog, in the same transaction.
                for (AutomationBatch.Borrowing borrowing : batch.borrowings()) applyBorrowing(sourceActor, acting, borrowing);
                // The ancestry the batch replaces, from the host's own ancestry catalog, in the same transaction.
                for (AutomationBatch.AncestryChange change : batch.ancestries()) applyAncestryChange(actorId, acting, change);
                // The rest report die the batch rerolled, applied to the stored report and the resting
                // character's track in the batch's transaction; its report lines follow the run's report.
                ObjectNode rerolledReport = null;
                List<String> rerollLines = new ArrayList<>();
                for (AutomationBatch.RestReroll reroll : batch.restRerolls()) {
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
                        recipientSheet = changedSheets.get(recipient.getId());
                        if (recipientSheet == null) {
                            recipientSheet = sheets().storedSheet(recipient.getId());
                            changedSheets.put(recipient.getId(), recipientSheet);
                        }
                    }
                    String feature = request.path("sources").path(reroll.source()).path("name").asText("Feature");
                    try {
                        rerollLines.addAll(RestService.applyRestDieReroll(report, die, reroll.rolled(), recipient, recipientSheet, feature, sourceActor.getName()));
                    } catch (IllegalArgumentException e) {
                        throw new AutomationBatch.Rejection(409, e.getMessage(), actorId);
                    }
                    rerolledReport = report;
                }
                // A claim that changes nothing on the claimant's sheet is refused.
                if (claim != null && acting.equals(actingBefore))
                    throw new AutomationBatch.Rejection(409, "No benefit available: already at maximum Hope or nothing to clear.", actorId);
                // A claimed effect that requires the inviting character's effect is tied to the instance the invitation recorded,
                // which the character must still hold ("That circle has ended").
                if (claim != null) {
                    String inviterId = claim.claim().sourceActorId();
                    try {
                        LinkedGrants.claimSourceEffects(acting, actingBefore, claim.message().path("actionBenefits"),
                                changedSheets.containsKey(inviterId) ? changedSheets.get(inviterId) : sheets().storedSheet(inviterId));
                    } catch (IllegalArgumentException e) {
                        throw new AutomationBatch.Rejection(409, e.getMessage(), actorId);
                    }
                }
                // The help of a help rule, given in the batch's transaction (the ally's help effect, the helper's Evasion and the
                // Help an Ally announcement); the batch posts the announcement instead of a report.
                List<ObjectNode> helpMessages = new ArrayList<>();
                for (AutomationBatch.Help help : batch.helps()) {
                    Campaign.Actor ally = c.actor(help.ally());
                    if (ally == null || ally.isDisabled() || !sheets().hasPlayerSheet(ally))
                        throw new AutomationBatch.Rejection(403, "Choose an active ally with a saved player character sheet.", actorId);
                    String feature = request.path("sources").path(help.source()).path("name").asText("");
                    helpMessages.add(features().giveHelp(sourceActor, acting, ally, changedSheets.get(help.ally()), feature.isBlank() ? null : feature,
                            help.die(), help.spellcastOnly(), help.hopeSpent()));
                }
                List<String> deathReports = commits().normalizeDeathChanges(changedSheets);
                for (ObjectNode sheet : changedSheets.values()) {
                    dice().reconcileCapacity(sheet);
                    DeathMoves.sync(sheet);
                    sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
                    if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
                        throw new IllegalArgumentException("The character sheet is too large.");
                }
                String sourceName = request.path("source").path("name").asText("Automation");
                // AutomationBatch.apply checked the required label.
                String label = request.path("label").asText();
                Campaign.Player player = c.player(playerId);
                String sender = player == null ? sourceActor.getName() : player.getName();
                ObjectNode defaultSource = MAPPER.createObjectNode().put("name", sourceName).put("text", "")
                        .put("source", request.path("source").path("key").asText(""));
                List<ObjectNode> messages = new ArrayList<>();
                if (batch.messages() == null) {
                    // Without client reports: one message titled by the label, with the report and roll lines.
                    List<String> reportLines = new ArrayList<>(batch.reports());
                    reportLines.addAll(rerollLines);
                    reportLines.addAll(deathReports);
                    if (reportLines.isEmpty()) reportLines.add("Workflow completed.");
                    messages.add(chat().actionMessage(playerId, sender, actorId, label, sourceActor.getName(), reportLines, defaultSource));
                } else {
                    // The client's reports are the record; an empty list posts nothing unless a death move needs reporting.
                    // The host's lines about the posted roll it changed (new faces and totals the client cannot know) follow the
                    // report of the run that made them: the sheet sends one report per run, in run order. Lines of runs without
                    // a report of their own follow the last report.
                    List<AutomationBatch.Message> reports = batch.messages();
                    List<List<String>> postedLines = batch.postedReports();
                    for (int i = 0; i < reports.size(); i++) {
                        AutomationBatch.Message report = reports.get(i);
                        List<String> lines = new ArrayList<>(report.lines());
                        // The Hope the inviting character's live sheet really gained, where its report snapshot differed.
                        if (claim != null && !batch.inviterGains().isEmpty()) {
                            Campaign.Actor inviter = c.actor(claim.claim().sourceActorId());
                            // The line is rebuilt from the change (TextTemplates mirrors the browser's wording), not edited.
                            for (AutomationBatch.InviterGain gain : batch.inviterGains()) {
                                if (inviter == null || !"gain".equals(gain.operation())) continue;
                                String reported = TextTemplates.trackGainLine(inviter.getName(), gain.track(), gain.reported());
                                String applied = TextTemplates.trackGainLine(inviter.getName(), gain.track(), gain.applied());
                                lines.replaceAll(line -> line.equals(reported) ? applied : line);
                            }
                            // A claim rule's own report step that states the gain (Share the Burden: "...; Caster gained 1 Hope.")
                            // is restated from its template and values with the applied amount (AutomationBatch.LineCorrection).
                            for (AutomationBatch.LineCorrection correction : batch.lineCorrections())
                                lines.replaceAll(line -> line.equals(correction.reported()) ? correction.applied() : line);
                        }
                        if (i < postedLines.size()) lines.addAll(postedLines.get(i));
                        if (i == reports.size() - 1) for (int j = reports.size(); j < postedLines.size(); j++) lines.addAll(postedLines.get(j));
                        if (i == reports.size() - 1) lines.addAll(rerollLines);
                        ObjectNode message = chat().actionMessage(playerId, sender, actorId, report.title(), sourceActor.getName(), lines,
                                report.rollSource() == null ? defaultSource : report.rollSource());
                        // A v2 chat follow-up, resolved by the batch through the source's
                        // v2 automation, is attached as the message's actionFollowUp with the v2 source key and rule its button runs.
                        if (report.followUp() != null) message.set("actionFollowUp", report.followUp().deepCopy());
                        // The claims the run's rule invites, resolved by the batch through the source's v2 automation,
                        // attached as the message's actionBenefits with the v2 source and rule each option runs.
                        if (report.invite() != null) claims().attachInvite(message, sourceActor, actingBefore, report.invite(), acting);
                        messages.add(message);
                    }
                    // Without a client report (an empty list), the host's posted-roll lines and death results still get the default message.
                    List<String> unreported = new ArrayList<>();
                    if (reports.isEmpty()) postedLines.forEach(unreported::addAll);
                    if (reports.isEmpty()) unreported.addAll(rerollLines);
                    unreported.addAll(deathReports);
                    if (!unreported.isEmpty()) messages.add(chat().actionMessage(playerId, sender, actorId, label,
                            sourceActor.getName(), unreported, defaultSource));
                }
                if (!messages.isEmpty()) {
                    var rollOperations = messages.getFirst().putArray("automationRolls");
                    for (JsonNode operation : request.path("operations")) {
                        if (Set.of("roll", "chatRoll", "damageRoll", "table", "editDice", "requestRoll")
                                .contains(operation.path("type").asText()) && operation.has("roll"))
                            rollOperations.add(operation.deepCopy());
                    }
                }

                // The Help an Ally announcement follows the batch's messages (a help rule posts no report of its own).
                messages.addAll(helpMessages);
                // Rolls the batch posts again without some of their dice (repostRoll) follow its messages, in the same
                // store transaction; the batch is the request that makes them visible, so no host round trip precedes them.
                List<ObjectNode> reposted = new ArrayList<>();
                for (ObjectNode copy : batch.reposted()) {
                    copy.put("id", chat().nextChatId()).put("type", "roll").put("ts", System.currentTimeMillis());
                    reposted.add(copy);
                }
                // Chat rolls the host rolls itself (requestChatRoll {host: true}) are posted with the batch, in its transaction, so a
                // rejected batch posts no roll; their card line reads the Fear the batch left ({fear}) and the total ({result}). Like
                // reposted rolls they are session rolls that after-roll rules can name.
                for (AutomationBatch.HostRoll hostRoll : batch.hostRolls())
                    reposted.add(steps().hostRollMessage(sourceActor, acting, hostRoll, defaultSource, batch.fear()));
                List<ObjectNode> persisted = new ArrayList<>(messages);
                persisted.addAll(reposted);
                // A claim's report message, with the claim recorded, is saved in the same transaction as the sheets.
                ObjectNode replacement = batch.postedRoll() != null ? batch.postedRoll() : claim == null ? rerolledReport : claim.message();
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
                for (ObjectNode roll : reposted) dice().sessionRolls.add(DiceService.rollKey(roll.path("id").asLong(), roll.path("ts").asLong()));
                if (batch.postedRoll() != null) dice().broadcastRollUpdate(batch.postedRoll());
                if (rerolledReport != null) chat().broadcastChatUpdate(rerolledReport);
                if (claim != null) {
                    if ("roll".equals(claim.message().path("type").asText())) dice().broadcastRollUpdate(claim.message());
                    else chat().broadcastChatUpdate(claim.message());
                }
                batch.stockChanged().forEach(commits()::stockChanged);
                for (var entry : changedSheets.entrySet()) {
                    Campaign.Actor actor = c.actor(entry.getKey());
                    if (actor != null) commits().sendFeatureState(actor, entry.getValue());
                }
                if (appliedKey != null) appliedAutomationBatches.add(appliedKey);
                for (ObjectNode message : messages) chat().deliver(message, null, false);
                // A whispered roll's copy goes to the same recipients.
                for (ObjectNode roll : reposted) chat().deliver(roll, roll.path("toId").asText(""), false);
                sheetApi().actionResponse(ctx, playerId, sourceActor);
            } catch (AutomationBatch.Rejection e) {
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
                            LOG.log(Level.WARNING, "Could not include the latest sheet in an automation conflict", io);
                        }
                    }
                }
                json(ctx, e.status(), body);
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid automation batch JSON."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not save the automation batch."));
            }
        }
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
