package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.MitigationRules;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Feature actions sent from a sheet: card option rolls, Bone and Valor damage, Help an Ally, and damage taken.
 *
 * <p>Locking: the handlers hold the shared lock for the whole action, from reading the sheets to committing them.
 */
final class FeatureService extends SessionService {

    FeatureService(SessionContext session) {
        super(session);
    }

    void handleFeature(Context ctx) {
        synchronized (lock) {
            String playerId = session.players.requirePlayer(ctx);
            if (playerId == null) return;
            int requestBytes = ctx.bodyAsBytes().length;
            if (requestBytes > (long) SheetStore.MAX_SHEET_BYTES + config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Feature request is too large."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject())
                    throw new IllegalArgumentException("Invalid feature request.");
                JsonNode transactionSheet = request.has("incomingDamage") ? request.path("incomingDamage").path("sheet")
                        : !request.has("transactionalRoll") && request.has("rest") ? request.path("rest").path("sheet") : null;
                int sheetBytes = transactionSheet != null && transactionSheet.isObject()
                        ? MAPPER.writeValueAsBytes(transactionSheet).length : 0;
                if (sheetBytes > SheetStore.MAX_SHEET_BYTES) {
                    json(ctx, 413, errorBody("Sheet is too large"));
                    return;
                }
                if (requestBytes - sheetBytes > config.maxMessageBytes()) {
                    json(ctx, 413, errorBody("Feature request is too large."));
                    return;
                }
                Campaign c = campaign();
                if (c == null) throw new IllegalArgumentException("No online session is running.");
                Campaign.Actor sourceActor = session.sheets.ownedActor(playerId, request.path("actorId").asText());
                if (sourceActor.isDisabled()) throw new IllegalArgumentException("This character is disabled.");
                boolean sheetSnapshotAction = request.has("incomingDamage") || request.has("rest");
                if (request.has("expectedSheetVersion")) {
                    JsonNode expected = request.path("expectedSheetVersion");
                    if (!sheetSnapshotAction || !expected.isTextual() || !expected.asText().matches("\"[0-9a-f]{64}\""))
                        throw new IllegalArgumentException("Invalid character sheet version.");
                    String stored = store.loadSheet(c.getId(), sourceActor.getId());
                    String actual = SheetService.sheetVersion(stored, sourceActor);
                    if (!expected.asText().equals(actual)) {
                        ObjectNode latest = stored == null ? MAPPER.createObjectNode() : session.sheets.hydrateSheet(sourceActor.getId(), stored);
                        SheetService.setSheetName(latest, sourceActor.getName());
                        ObjectNode conflict = errorBody("The character sheet changed while this action was open. The action was not applied.");
                        conflict.set("sheet", latest);
                        conflict.put("version", actual);
                        json(ctx, 409, conflict);
                        return;
                    }
                }
                if (request.has("incomingDamage")) {
                    resolveBoneValorDamage(sourceActor, request.path("incomingDamage"));
                    session.sheetApi.actionResponse(ctx, playerId, sourceActor);
                    return;
                }
                if (request.has("helpAlly")) {
                    resolveHelpAlly(sourceActor, request);
                    session.sheetApi.actionResponse(ctx, playerId, sourceActor);
                    return;
                }
                if (request.has("transactionalRoll")) {
                    resolveCardOptionRoll(sourceActor, request.path("transactionalRoll"));
                    session.sheetApi.actionResponse(ctx, playerId, sourceActor);
                    return;
                }
                if (request.has("rest")) {
                    session.rest.resolveBoneValorRest(sourceActor, request.path("rest"));
                    session.sheetApi.actionResponse(ctx, playerId, sourceActor);
                    return;
                }
                if (request.has("benefitId")) {
                    session.claims.claimActionBenefit(request, sourceActor);
                    session.sheetApi.actionResponse(ctx, playerId, sourceActor);
                    return;
                }
                String key = request.path("key").asText("").strip();
                String actionId = request.path("actionId").asText("").strip();
                if (key.length() > 160 || actionId.isEmpty() || actionId.length() > 100)
                    throw new IllegalArgumentException("Invalid feature action.");

                // A v2 source runs its actions through the automation batch (POST /api/automation/batch); a source with leftover version-1
                // form fails visibly.
                JsonNode source = session.sheets.featureSource(session.sheets.storedSheet(sourceActor.getId()), key);
                String sourceName = source.path("name").asText("");
                SourceAutomation resolved = key.startsWith("effect:") ? SourceAutomation.of(source.path("automation"))
                        : session.sheets.sourceAutomation(key, sourceName, source.path("automation"));
                if (resolved.isV2())
                    throw new IllegalArgumentException((sourceName.isEmpty() ? "This feature" : sourceName)
                            + " uses automation v2. Use its controls on the character sheet or the roll's chat card.");
                resolved.requireCurrent(sourceName);
                if (key.startsWith("effect:") && !source.has("key")) throw new IllegalArgumentException(SourceAutomation.legacyProblem(sourceName));
                throw new IllegalArgumentException("This feature action is no longer available.");
            } catch (SheetStore.FeatureIoException e) {
                json(ctx, 500, errorBody("Could not read the target character sheet."));
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid feature request."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (AutomationBatch.Rejection e) {
                // A rest's operations on other characters are checked as a batch's (a stale copy answers 409).
                json(ctx, e.status(), errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not save the feature action."));
            }
        }
    }

    /**
     * A transactional card roll naming host roll options ({@code hostOptions}) or host-paid action rolls ({@code hostAction}),
     * which the host does not run: a v2 source's options and requested rolls commit through its automation
     * batch after the roll is sent. The request is refused with the problem of the source it names.
     */
    private void resolveCardOptionRoll(Campaign.Actor actor, JsonNode request) throws IOException {
        ObjectNode sheet = session.sheets.storedSheet(actor.getId());
        List<JsonNode> named = new ArrayList<>();
        request.path("hostOptions").forEach(named::add);
        if (request.path("hostAction").isObject()) named.add(request.path("hostAction"));
        for (JsonNode option : named) {
            String key = option.path("key").asText("");
            JsonNode source = session.sheets.featureSource(sheet, key);
            String name = source.path("name").asText("");
            (key.startsWith("effect:") ? SourceAutomation.of(source.path("automation"))
                    : session.sheets.sourceAutomation(key, name, source.path("automation"))).requireCurrent(name);
            if (key.startsWith("effect:") && !source.has("key")) throw new IllegalArgumentException(SourceAutomation.legacyProblem(name));
        }
        throw new IllegalArgumentException("This roll's options are no longer run by the host. Reopen the roll from the character sheet.");
    }

    private void resolveBoneValorDamage(Campaign.Actor actor, JsonNode request) throws IOException {
        synchronized (lock) {
            ObjectNode before = session.sheets.storedSheet(actor.getId());
            if (!(request.path("sheet") instanceof ObjectNode next)) throw new IllegalArgumentException("Invalid damage result.");
            DmEffectProtection.validate(before, next, null);
            if (next.path("longRestRevision").asLong() != before.path("longRestRevision").asLong())
                throw new IllegalArgumentException("Incoming damage cannot advance a long rest.");
            SplendorActions.preserveSave(next, before);
            if (next.path("featureRevision").asLong() != before.path("featureRevision").asLong())
                throw new IllegalArgumentException("The character changed. Reopen incoming damage.");
            JsonNode result = request.path("result");
            JsonNode input = request.path("input");
            int armorUsed = result.path("armorUsed").asInt(-1), armorMarked = result.path("armorMarked").asInt(-1);
            int hp = result.path("hp").asInt(-1);
            if (!input.path("damage").isInt() || input.path("damage").asInt() < 1 || armorUsed < 0 || armorMarked < 0
                    || armorMarked > armorUsed || hp < 0 || hp > 4
                    || armorUsed > before.path("armorTrack").path("slots").asInt() - before.path("armorTrack").path("on").asInt())
                throw new IllegalArgumentException("Invalid committed damage or Armor Slots.");
            int fearGrant = 0;
            String fearSource = "Octarine Brace";
            boolean special = false;
            ObjectNode paidLimits = before.deepCopy();
            String report = request.path("report").asText();
            List<JsonNode> mitigations = new ArrayList<>();
            List<Integer> quantities = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (JsonNode selected : result.path("applied")) {
                String key = selected.path("key").asText(), id = selected.path("id").asText();
                if (!ids.add(key + "/" + id)) throw new IllegalArgumentException("Duplicate mitigation option.");
                JsonNode auto;
                // A v2 source's options are its damage.before rules, read through SourceAutomation in the wire's option shape.
                SourceAutomation v2 = null;
                String v2Category = "classes", v2Name;
                if (key.startsWith("effect:")) {
                    auto = null;
                    for (JsonNode effect : before.path("effects"))
                        if (key.equals("effect:" + effect.path("id").asText())) auto = effect;
                    if (auto == null) throw new IllegalArgumentException("The selected mitigation effect is no longer active.");
                    v2Name = auto.path("name").asText("");
                    SourceAutomation stored = SourceAutomation.of(auto.path("automation"));
                    if (stored.isV2()) v2 = stored;
                    // An effect instance's own mitigation fields are never read.
                    else throw new IllegalArgumentException(SourceAutomation.legacyProblem(v2Name));
                } else {
                    JsonNode source = session.sheets.featureSource(before, key);
                    v2Name = source.path("name").asText();
                    SourceAutomation resolved = session.sheets.sourceAutomation(key, v2Name, source.path("automation")).requireCurrent(v2Name);
                    auto = MissingNode.getInstance();
                    if (resolved.isV2()) {
                        v2 = resolved;
                        JsonNode linked = source.path("catalog").path("category");
                        v2Category = linked.isTextual() && Set.of("ancestries", "armor", "classes", "communities", "consumables",
                                "domain-cards", "items", "transformations", "weapons").contains(linked.asText()) ? linked.asText()
                                : key.startsWith("card:") ? "domain-cards" : key.startsWith("armor:") ? "armor"
                                : key.startsWith("weapon:") ? "weapons" : key.startsWith("item:") ? "items" : "classes";
                    }
                }
                JsonNode option = null;
                if (v2 != null) option = MitigationRules.legacyOption(v2.v2(v2Category, v2Name.isBlank() ? "source" : v2Name), id);
                if (option == null || key.startsWith("card:") && !activeCardKey(before, key))
                    throw new IllegalArgumentException("A selected mitigation is no longer available.");
                if (!option.path("passive").asBoolean() && !(input.path("selected") instanceof ArrayNode selectedIds
                        && DiceService.containsText(selectedIds, key + "/" + id)))
                    throw new IllegalArgumentException("The mitigation was not selected.");
                if (option.path("when").path("armor").asBoolean() && (!input.path("armor").asBoolean() || armorUsed < 1))
                    throw new IllegalArgumentException("This mitigation requires marking Armor Slots.");
                if (option.path("when").path("markingHp").asBoolean() && result.path("hpBeforeReplace").asInt(hp) < 1)
                    throw new IllegalArgumentException("This mitigation requires committed HP damage.");
                JsonNode limit = option.path("uses");
                if ("source".equals(limit.asText())) session.steps.useFeatureLimit(paidLimits, key, auto.path("uses"));
                else if (limit.isObject()) session.steps.useFeatureLimit(paidLimits, key + ":mitigation:" + id, limit);
                mitigations.add(option);
                int quantity = option.path("quantity").asBoolean() ? input.path("quantities").path(key + "/" + id).asInt(1) : 1;
                if (quantity < 1) throw new IllegalArgumentException("Invalid mitigation quantity.");
                quantities.add(quantity);
                if (option.path("when").path("avoidsAll").asBoolean() && (armorUsed < 1 || hp != 0
                        || result.path("hpBeforeReplace").asInt(hp) != 0 || result.path("negated").asBoolean()))
                    throw new IllegalArgumentException("This mitigation requires Armor Slots to reduce the damage to nothing.");
                if (option.has("giveFear")) {
                    fearGrant += option.path("giveFear").asInt();
                    fearSource = option.path("label").asText(fearSource);
                    special = true;
                }
                if (option.has("clearStress")) special = true;
                if (option.path("hiddenRoll").asBoolean()) {
                    int count = CharacterSheetRules.proficiencyTotal(before, campaign());
                    if (count < 1) throw new IllegalArgumentException("Unyielding Armor needs positive current Proficiency.");
                    DiceRoller.Result dice = DiceRoller.roll(count + "d6", config.maxDice(), session.dice.diceRandom);
                    int saved = dice.rolls().contains(6) ? 1 : 0;
                    int clientSaved = armorUsed - armorMarked;
                    int difference = clientSaved - saved;
                    next.withObject("/armorTrack").put("on", next.path("armorTrack").path("on").asInt() + difference);
                    int shownMarked = armorMarked;
                    armorMarked += difference;
                    // The option's and the Armor line of the client's report are found and rebuilt from the damage data
                    // (TextTemplates words them as damage.ts does), not matched by an entry name or a pattern of the shown text.
                    Integer shownQuantity = option.path("quantity").asBoolean() ? quantity : null;
                    String label = option.path("label").asText();
                    // The lines are texts.json templates; the option's line is found around its client-rolled faces.
                    String marker = "\u0000";
                    String optionLine = "• " + TextTemplates.damageUsed(TextTemplates.mitigationWithDice(TextTemplates.mitigationUsed(label, shownQuantity, null), marker));
                    String optionStart = optionLine.substring(0, optionLine.indexOf(marker));
                    String optionEnd = optionLine.substring(optionLine.indexOf(marker) + marker.length());
                    String armorLine = "• " + TextTemplates.damageUsed(TextTemplates.armorUsed(armorUsed, shownMarked));
                    String[] reportLines = report.split("\n", -1);
                    for (int i = 0; i < reportLines.length; i++) {
                        if (reportLines[i].startsWith(optionStart) && reportLines[i].endsWith(optionEnd)
                                && reportLines[i].length() > optionStart.length() + optionEnd.length())
                            reportLines[i] = "• " + TextTemplates.damageUsed(TextTemplates.mitigationUsed(label, shownQuantity, dice.rolls()));
                        else if (reportLines[i].equals(armorLine))
                            reportLines[i] = "• " + TextTemplates.damageUsed(TextTemplates.armorUsed(armorUsed, armorMarked));
                    }
                    report = String.join("\n", reportLines);
                    special = true;
                }
            }
            if (!special || fearGrant < 0 || fearGrant > 1) throw new IllegalArgumentException("No Bone/Valor damage benefit selected.");
            if (paidLimits.has("usage")) next.set("usage", paidLimits.path("usage"));
            for (JsonNode option : mitigations) {
                for (var fields = option.path("armorCost").fields(); fields.hasNext();) {
                    var cost = fields.next();
                    int difference = armorMarked - result.path("armorMarked").asInt();
                    if (difference == 0) continue;
                    int amount = session.steps.featureAmount(cost.getValue(), before) * difference;
                    ObjectNode track = FeatureSteps.requireTrack(next, cost.getKey());
                    track.put("on", track.path("on").asInt() + ("hope".equals(cost.getKey()) ? -amount : amount));
                }
            }
            BoneValorRules.validateDamage(before, next, hp);
            int stressCost = 0, hopeCost = 0, clearStress = 0, gainHope = 0;
            for (int i = 0; i < mitigations.size(); i++) {
                JsonNode option = mitigations.get(i);
                stressCost += session.steps.mitigationAmount(option.path("cost").path("stress"), before, hp) * quantities.get(i)
                        + session.steps.mitigationAmount(option.path("armorCost").path("stress"), before, hp) * armorMarked;
                hopeCost += session.steps.mitigationAmount(option.path("cost").path("hope"), before, hp) * quantities.get(i)
                        + session.steps.mitigationAmount(option.path("armorCost").path("hope"), before, hp) * armorMarked;
                if (hp > 0) clearStress += option.path("clearStress").asInt();
                gainHope += Math.max(0, option.path("gainHope").asInt());
                if (option.path("recoveryChoice").asBoolean()) {
                    boolean recoverStress = "stress".equals(input.path("recovery").asText())
                            || !input.has("recovery") && before.path("hope").path("on").asInt() >= before.path("hope").path("slots").asInt();
                    if (recoverStress) clearStress++;
                    else gainHope++;
                }
            }
            int freeStress = before.path("stress").path("slots").asInt() - before.path("stress").path("on").asInt() - stressCost;
            for (JsonNode option : mitigations) {
                int marked = Math.min(Math.max(0, option.path("markStress").asInt()), Math.max(0, freeStress));
                stressCost += marked;
                freeStress -= marked;
            }
            int armorBeforeRewards = before.path("armorTrack").path("on").asInt() + armorMarked;
            PassiveStatFold rewardFold = null;
            for (JsonNode card : before.path("loadout")) {
                // A v2 card's damage.after rules, whose conditions read the committed damage.
                // A loadout card with leftover version-1 automation fails visibly.
                SourceAutomation.of(card.path("automation")).requireCurrent(card.path("name").asText(""));
                if (SourceAutomation.of(card.path("automation")).isV2()) {
                    for (JsonNode rule : card.path("automation").path("rules")) {
                        if (!"event".equals(rule.path("trigger").path("type").asText())
                                || !"damage.after".equals(rule.path("trigger").path("event").asText())) continue;
                        if (rewardFold == null)
                            rewardFold = CharacterSheetRules.lifecycleFold(before, campaign().getFear(), CharacterSheetRules.disabledActors(campaign()));
                        boolean holds;
                        try {
                            holds = rewardFold.eventCondition(card.path("automation"), rule, Map.of("damage", Map.of(
                                    "amount", (double) (result.path("negated").asBoolean() ? 0 : result.path("damage").asInt()),
                                    "severity", (double) (result.path("negated").asBoolean() ? 0 : result.path("final").asInt()),
                                    "markedHp", (double) hp, "type", input.path("type").asText("physical"),
                                    // noArmorMarked is the committed Armor Slots the damage marked.
                                    "armorMarked", (double) armorMarked)));
                        } catch (RuntimeException error) {
                            throw new IllegalArgumentException("This mitigation uses a value the host cannot apply.");
                        }
                        // An inactive card, or a reward whose condition fails, gives nothing (as the browser skips it).
                        if (!holds) continue;
                        int[] reward = MitigationRules.damageReward(rule);
                        gainHope += reward[0];
                        if (reward[1] > 0) {
                            int cleared = Math.min(armorBeforeRewards, reward[1]);
                            armorBeforeRewards -= cleared;
                            gainHope += session.steps.overflowGain(before, next, reward[1], cleared);
                        }
                    }
                }
            }
            if (stressCost > before.path("stress").path("slots").asInt() - before.path("stress").path("on").asInt()
                    || hopeCost > before.path("hope").path("on").asInt())
                throw new IllegalArgumentException("Not enough Hope or unmarked Stress for the selected mitigation.");
            next.withObject("/stress").put("on", Math.max(0, before.path("stress").path("on").asInt() + stressCost - clearStress));
            next.withObject("/hope").put("on", Math.min(before.path("hope").path("slots").asInt(),
                    before.path("hope").path("on").asInt() - hopeCost + gainHope));
            Map<String, ObjectNode> changed = new LinkedHashMap<>();
            changed.put(actor.getId(), next);
            // Effect fields protectionZone, endOnSourceSevere and endOnDamage are never read.
            if (result.path("final").asInt() >= 3) {
                changed.putAll(removeSourceSevereEffects(actor, result.path("final").asInt()));
                // The damaged sheet itself is saved from `next`, so its own v2 source ends run on it too.
                HostEffectLifecycle.afterSourceDamage(next, actor.getId(), actor.getId(), result.path("final").asInt(), campaign());
            }
            changed.put(actor.getId(), next);
            if (fearGrant > 0) report += "\n" + TextCatalog.sharedText("damage.gaveFear", Map.of("source", fearSource, "amount", fearGrant));
            ObjectNode message = session.chat.chatMessage(actor.getOwnerId(), actor.getName(), null, report);
            message.put("actorId", actor.getId());
            message.put("incomingDamage", result.path("damage").asInt(input.path("damage").asInt()) > 0
                    && !result.path("negated").asBoolean());
            int fear = campaign().getFear() + fearGrant;
            session.commits.normalizeDeathChanges(changed);
            for (ObjectNode sheet : changed.values()) sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
            store.saveFearReward(campaign().getId(), changed, null, List.of(message), fear);
            campaign().setFear(fear);
            if (fearGrant > 0) session.maps.patchAllMaps(snapshot -> snapshot.put("fear", fear));
            host.campaignChanged(campaign());
            for (var entry : changed.entrySet()) session.commits.sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
            session.chat.deliver(message, null, false);
        }
    }

    private void resolveHelpAlly(Campaign.Actor actor, JsonNode request) throws IOException {
        synchronized (lock) {
            Campaign.Actor ally = campaign().actor(request.path("targetActorId").asText());
            if (ally == null || ally.isDisabled() || actor.getId().equals(ally.getId()) || !session.sheets.hasPlayerSheet(ally))
                throw new IllegalArgumentException("Choose an active ally with a saved player character sheet.");
            ObjectNode sheet = session.sheets.storedSheet(actor.getId());
            ObjectNode target = session.sheets.storedSheet(ally.getId());
            // This request is the standard Help an Ally (1 Hope, d6). A feature's help is a v2 help rule run through the
            // automation batch.
            String key = request.path("key").asText();
            if (!key.isBlank()) {
                JsonNode source = session.sheets.featureSource(sheet, key);
                String name = source.path("name").asText("");
                session.sheets.sourceAutomation(key, name, source.path("automation")).requireCurrent(name);
                throw new IllegalArgumentException(TextCatalog.sharedText("help.blocked.gone"));
            }
            session.steps.applyFeatureCost(sheet, MAPPER.createObjectNode().put("hope", 1));
            ObjectNode message = giveHelp(actor, sheet, ally, target, null, 6, false, 1);
            Map<String, ObjectNode> changed = new LinkedHashMap<>();
            changed.put(actor.getId(), sheet);
            changed.put(ally.getId(), target);
            session.commits.commitFeatureSheets(changed, message, true);
            for (var entry : changed.entrySet()) session.commits.sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
            session.chat.deliver(message, null, false);
        }
    }

    /**
     * Gives {@code ally} the help of {@code actor} and returns the Help an Ally announcement (not yet delivered): the help's own
     * {@code die} raised by the helper's help declarations, the helper's Experiences and the helper armor's Evasion. The
     * ally's help effect is a v2 effect (`HelpAllyRules.v2Effect`), for every help rule's batch, so the
     * ally's roll with it is sent first through the ordinary roll path; the helper's v2 declarations are read.
     * {@code feature} names the help's source (null for the standard help); {@code hopeCost} is the Hope it cost.
     */
    ObjectNode giveHelp(Campaign.Actor actor, ObjectNode sheet, Campaign.Actor ally, ObjectNode target, String feature, int ownDie,
                                boolean spellcastOnly, int hopeCost) throws IOException {
        int die = helpAllyDie(sheet, ownDie);
        ObjectNode effect = HelpAllyRules.v2Effect("help-" + UUID.randomUUID(), actor.getId(), actor.getName(), die,
                spellcastOnly, helpExperiences(sheet));
        target.withArray("effects").add(effect);
        List<String> report = new ArrayList<>();
        report.add(TextCatalog.sharedText("help.announce." + (spellcastOnly ? "spellcast" : "action") + (hopeCost > 0 ? "Hope" : "NoHope"),
                Map.of("actor", actor.getName(), "ally", ally.getName(), "die", die, "amount", hopeCost)));
        int grantedEvasion = helperEvasion(sheet, target, hopeCost);
        if (grantedEvasion > 0) report.add(TextCatalog.sharedText("help.helperArmor", Map.of("amount", grantedEvasion)));
        ObjectNode message = session.chat.chatMessage(actor.getOwnerId(), actor.getName(), null, String.join("\n", report));
        message.put("actorId", actor.getId());
        ObjectNode announcement = message.putObject("helpAlly").put("helper", actor.getName()).put("ally", ally.getName())
                .put("die", die).put("hopeSpent", hopeCost);
        if (feature != null) announcement.put("feature", feature);
        if (spellcastOnly) announcement.put("spellcastOnly", true);
        if (grantedEvasion > 0) announcement.put("evasion", grantedEvasion);
        return message;
    }

    /**
     * The helper's Experiences the ally may add (v2 {@code helpExperiences} marker on a loadout card), once per such card.
     */
    private List<HelpAllyRules.Experience> helpExperiences(ObjectNode sheet) {
        List<HelpAllyRules.Experience> experiences = new ArrayList<>();
        for (JsonNode card : sheet.path("loadout")) {
            String name = card.path("name").asText();
            String cardKey = "card:" + name;
            SourceAutomation automation = session.sheets.sourceAutomation(cardKey, name, card.path("automation"));
            boolean offers = automation.isV2() && automation.validate("domain-cards", name).valid()
                    && !automation.validate("domain-cards", name).automation().steps("passive", "helpExperiences").isEmpty();
            if (offers) experiences.addAll(HelpAllyRules.experiences(sheet.path("experiences")));
        }
        return experiences;
    }

    /**
     * The Evasion the helper's active armor gives both characters for this help (0 for none): v2 {@code helpEvasion}
     * marker, spending its counter while that has a use left. Only a help that cost Hope gives it. The Helper effects are added to
     * both sheets as v2 effect instances (a passive {@code modify} of Evasion until the end of the scene).
     */
    private int helperEvasion(ObjectNode sheet, ObjectNode target, int hopeCost) {
        JsonNode armor = sheet.path("activeArmor");
        if (!armor.isObject() || hopeCost <= 0) return 0;
        String armorName = armor.path("name").asText();
        SourceAutomation automation = session.sheets.sourceAutomation("armor:" + armorName, armorName, armor.path("automation"));
        int evasion = automation.isV2() ? spendHelpEvasion(sheet, armor, automation, armorName) : 0;
        if (evasion <= 0) return 0;
        for (ObjectNode recipient : List.of(sheet, target)) {
            String id = "helper-" + UUID.randomUUID();
            ObjectNode bonus = recipient.withArray("effects").addObject().put("id", id).put("key", id)
                    .put("name", TextCatalog.sharedText("help.evasion.name")).put("source", armorName).put("kind", "buff").put("stacking", "stack")
                    .put("until", "scene").put("text", TextCatalog.sharedText("help.evasion.text", Map.of("amount", evasion)));
            bonus.putObject("params");
            ObjectNode rule = bonus.putObject("automation").putArray("rules").addObject().put("id", "helper-evasion");
            rule.putObject("trigger").put("type", "passive");
            rule.putArray("steps").addObject().put("type", "modify").put("stat", "evasion").put("value", evasion);
        }
        return evasion;
    }

    /**
     * A v2 armor's {@code helpEvasion {amount, counter}}: while the counter (a literal maximum) has a use left, spends one in
     * the armor's saved automation state and returns the amount; otherwise 0.
     */
    private static int spendHelpEvasion(ObjectNode sheet, JsonNode armor, SourceAutomation automation, String armorName) {
        SourceAutomation.Validation validation = automation.validate("armor", armorName);
        String instance = armor.path("instanceId").asText("");
        if (!validation.valid() || instance.isEmpty()) return 0;
        List<SourceAutomation.Step> markers = validation.automation().steps("passive", "helpEvasion");
        if (markers.isEmpty()) return 0;
        JsonNode marker = markers.getFirst().node();
        String counter = marker.path("counter").asText();
        JsonNode declaration = null;
        for (SourceAutomation.Declaration candidate : validation.automation().declarations().counters())
            if (candidate.id().equals(counter)) declaration = candidate.step().node();
        if (declaration == null || !declaration.path("max").isNumber()) return 0;
        if (!(sheet.path("automationState") instanceof ObjectNode state)) {
            ObjectNode created = sheet.putObject("automationState").put("version", 1);
            created.putObject("sources");
            return spendHelpEvasion(sheet, armor, automation, armorName);
        }
        if (state.path("version").asInt(-1) != 1) return 0;
        if (!(state.path("sources") instanceof ObjectNode sources)) return 0;
        if (!(sources.path(instance) instanceof ObjectNode record)) {
            ObjectNode created = sources.putObject(instance);
            created.putObject("source").put("kind", "armor").put("name", armorName);
            return spendHelpEvasion(sheet, armor, automation, armorName);
        }
        if (record.path("legacy").asBoolean(false)) return 0;
        ObjectNode counters = record.path("counters") instanceof ObjectNode existing ? existing : record.putObject("counters");
        int used = counters.path(counter).path("used").asInt(0);
        if (used >= declaration.path("max").asInt()) return 0;
        counters.putObject(counter).put("used", used + 1).put("per", declaration.path("per").asText());
        return marker.path("amount").asInt();
    }

    /**
     * The help's advantage die: its own {@code sides}, raised by the {@code helpDie} declarations of the helper's active v2
     * sources whose rule condition holds. 
     */
    private int helpAllyDie(ObjectNode sheet, int ownDie) {
        int sides = ownDie;
        // The v2 declarations, evaluated like the browser's (their rule condition reads the helper's tracks).
        for (PassiveStatFold.PassiveOperation operation : CharacterSheetRules.lifecycleFold(sheet, campaign().getFear(),
                CharacterSheetRules.disabledActors(campaign())).activePassiveOperations("helpDie"))
            if (HelpAllyRules.DICE.contains(operation.operation().path("die").asInt()))
                sides = Math.max(sides, operation.operation().path("die").asInt());
        return sides;
    }

    private boolean activeCardKey(ObjectNode sheet, String key) {
        if (key.equals("card:Resurrection") && sheet.path("resurrectionVaulted").asBoolean()) return false;
        for (JsonNode card : sheet.path("loadout"))
            if (!card.path("permanentlyVaulted").asBoolean()
                    && (key.equals("card:" + card.path("name").asText()) || key.startsWith("card:" + card.path("name").asText() + "/"))) return true;
        return false;
    }

    /**
     * The critical-hit Proficiency a source adds to a manually marked critical (read through SourceAutomation): the
     * critical-only {@code outgoingDamage} Proficiency of its automatic before-roll damage rules; the weapon's range is not checked
     * here. A leftover version-1 source fails visibly.
     */
    static int criticalProficiency(SourceAutomation automation, String category, String name) {
        automation.requireCurrent(name);
        if (!automation.isV2()) return 0;
        int total = 0;
        for (SourceAutomation.Rule source : automation.v2(category, name).rules("roll")) {
            JsonNode rule = source.node();
            JsonNode trigger = rule.path("trigger");
            if (!"roll".equals(trigger.path("type").asText()) || !"before".equals(trigger.path("phase").asText())
                    || !"damage".equals(trigger.path("on").asText()) || !"automatic".equals(trigger.path("activation").asText())) continue;
            for (JsonNode step : rule.path("steps"))
                if ("outgoingDamage".equals(step.path("type").asText()) && step.path("critical").asBoolean())
                    total += step.path("proficiency").asInt();
        }
        return total;
    }

    void handleDamageTaken(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject())
                    throw new IllegalArgumentException("Invalid damage notification.");
                Campaign.Actor actor = session.sheets.ownedActor(playerId, request.path("actorId").asText());
                int severity = request.path("severity").asInt(0);
                if (severity > 4 || severity < 0)
                    throw new IllegalArgumentException("Only Severe or Massive damage ends this effect.");
                if (severity < 3) {
                    session.sheetApi.actionResponse(ctx, playerId, actor);
                    return;
                }
                Map<String, ObjectNode> changed = removeSourceSevereEffects(actor, severity);
                if (!changed.isEmpty()) {
                    for (ObjectNode sheet : changed.values())
                        sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
                    store.saveSheets(campaign().getId(), changed);
                    for (var entry : changed.entrySet()) {
                        Campaign.Actor changedActor = campaign().actor(entry.getKey());
                        if (changedActor != null) session.commits.sendFeatureState(changedActor, entry.getValue());
                    }
                }
                session.sheetApi.actionResponse(ctx, playerId, actor);
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid damage notification."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not save effects after damage."));
            }
        }
    }

    private Map<String, ObjectNode> removeSourceSevereEffects(Campaign.Actor source, int severity) throws IOException {
        Map<String, ObjectNode> changed = new LinkedHashMap<>();
        for (Campaign.Actor target : campaign().getActors()) {
            if (target.isDisabled()) continue;
            ObjectNode sheet = session.sheets.storedSheet(target.getId());
            if (!sheet.path("effects").isArray()) continue;
            // V2 effects this actor applied whose end is on the applying actor's Severe damage (endOnSourceSevere);
            // the effect fields endOnSourceSevere/endOnDamage themselves are never read.
            if (HostEffectLifecycle.afterSourceDamage(sheet, target.getId(), source.getId(), severity, campaign()))
                changed.put(target.getId(), sheet);
        }
        return changed;
    }
}
