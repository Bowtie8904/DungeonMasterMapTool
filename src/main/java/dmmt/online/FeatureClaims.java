package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

/**
 * Claims on another character's feature: invitations attached to rolls, the options a claimant may take, and action
 * benefits claimed from a roll.
 *
 * <p>Locking: no state of its own; callers hold the shared lock.
 */
final class FeatureClaims extends SessionService {

    FeatureClaims(SessionContext session) {
        super(session);
    }

    /**
     * The benefits the character's features add to the reports of the source tagged {@code key} (the claim rules of a v2
     * feature whose trigger is invited by that tag), as chat options. {@code except} skips that source instance. An
     * {@code actionBenefits} field of a source is never read.
     */
    private ArrayNode invitedClaims(ObjectNode sheet, String key, String except) {
        ArrayNode benefits = MAPPER.createArrayNode();
        for (JsonNode feature : sheet.path("features")) {
            String name = feature.path("name").asText();
            SourceAutomation resolved = SourceAutomation.resolve(session.sheets.catalogAutomation("feat:" + name, name, null), feature.path("automation"));
            if (resolved.isV2()) {
                String instance = feature.path("instanceId").asText("");
                if (instance.isEmpty() || instance.equals(except)) continue;
                // An invalid v2 feature offers nothing here rather than failing every other action of the character; the sheet
                // reports the problem on the feature's row.
                SourceAutomation.Validation validation = resolved.validate(featureCategory(feature), name);
                if (!validation.valid()) {
                    LOG.warning("Ignoring the chat claims of invalid v2 feature " + name + ": " + validation.problem());
                    continue;
                }
                SourceAutomation.V2 rules = validation.automation();
                List<JsonNode> claims = new ArrayList<>();
                for (SourceAutomation.Rule rule : rules.rules("claim"))
                    if (key.equals(rule.node().path("trigger").path("invitedBy").asText(null))) claims.add(rule.node());
                benefits.addAll(claimOptions(instance, name, AutomationBatch.sourceKind((ObjectNode) sheet, instance),
                        featureCategory(feature), claims));
            }
        }
        return benefits;
    }

    static String featureCategory(JsonNode feature) {
        JsonNode linked = feature.path("catalog").path("category");
        return linked.isTextual() && Set.of("ancestries", "classes", "communities", "transformations").contains(linked.asText())
                ? linked.asText() : "classes";
    }

    /**
     * Chat options of v2 claim rules in the ChatBenefit wire shape ({id, label, texts, exclusiveClaim, sourceOnly,
     * steps: []}) plus the source instance key and rule; each carries its source ({name, kind, category, automation: {rules}} with
     * the offered claim rules) under "$source", which attachActionBenefits moves into the claims' sources.
     */
    private static ArrayNode claimOptions(String source, String name, String kind, String category, List<JsonNode> claims) {
        ArrayNode options = MAPPER.createArrayNode();
        if (claims.isEmpty()) return options;
        ObjectNode meta = MAPPER.createObjectNode().put("name", name).put("kind", kind).put("category", category);
        ArrayNode rules = meta.putObject("automation").putArray("rules");
        claims.forEach(rule -> rules.add(rule.deepCopy()));
        for (JsonNode rule : claims) {
            ObjectNode option = options.addObject().put("id", rule.path("id").asText()).put("label", rule.path("label").asText());
            if (rule.path("texts").isObject()) option.set("texts", rule.path("texts").deepCopy());
            if (rule.path("trigger").path("exclusive").asBoolean()) option.put("exclusiveClaim", true);
            if (rule.path("trigger").path("sourceOnly").asBoolean()) option.put("sourceOnly", true);
            option.putArray("steps");
            option.put("source", source).put("rule", rule.path("id").asText());
            option.set("$source", meta);
        }
        return options;
    }

    /**
     * Attaches a batch report's invitation to its chat message as its actionBenefits: the inviting rule's claim rules,
     * then the claim rules other features of the character offer on reports of that source, with the
     * invitation's allowSourceOwner, maxClaims and excludeSourceActor, and the eligibility rules of attachActionBenefits.
     */
    void attachInvite(ObjectNode message, Campaign.Actor actor, ObjectNode sheet, AutomationBatch.Invite invite,
                              ObjectNode current) throws IOException {
        JsonNode spec = invite.invite();
        ArrayNode options = claimOptions(invite.source(), invite.name(), AutomationBatch.sourceKind(sheet, invite.source()),
                sourceCategory(sheet, invite.source()), invite.claims());
        String tag = legacySourceKey(sheet, invite.source());
        if (tag != null) options.addAll(invitedClaims(sheet, tag, invite.source()));
        if (options.isEmpty()) return;
        ObjectNode action = MAPPER.createObjectNode();
        if (spec.path("allowSourceOwner").asBoolean()) action.put("allowSourceOwner", true);
        if (spec.has("maxClaims")) action.put("chatBenefitLimit", spec.path("maxClaims").asInt());
        if (spec.path("excludeSourceActor").asBoolean()) action.put("excludeSourceActor", true);
        attachActionBenefits(message, actor, sheet, action, options);
        // A claim rule reads the inviting character's tracks as the report's posted them (event.claim.source); the host
        // applies a claim's change of the character to its live sheet.
        if (message.path("actionBenefits") instanceof ObjectNode claims) {
            // The inviting character's current instance of each effect the claim rules require.
            try {
                LinkedGrants.recordSourceEffects(claims, current);
            } catch (IllegalArgumentException e) {
                throw new AutomationBatch.Rejection(409, e.getMessage(), actor.getId());
            }
            ObjectNode tracks = MAPPER.createObjectNode();
            for (String track : List.of("hp", "stress", "armorTrack", "hope")) {
                JsonNode value = current.path(track);
                String name = "armorTrack".equals(track) ? "armor" : track;
                if ("hope".equals(track)) tracks.putObject(name).put("current", value.path("on").asInt()).put("max", value.path("slots").asInt());
                else tracks.putObject(name).put("marked", value.path("on").asInt()).put("max", value.path("slots").asInt());
            }
            claims.putObject("sourceActor").put("id", actor.getId()).put("name", actor.getName()).set("tracks", tracks);
        }
        session.dice.sessionRolls.add(DiceService.rollKey(message.path("id").asLong(), message.path("ts").asLong()));
    }

    /** The legacy usage key of a top-level sheet row or spell (`feat:`, `card:`, `weapon:`, `armor:`, `item:`), or null. */
    private static String legacySourceKey(ObjectNode sheet, String key) {
        String root = key.split("/", 2)[0];
        Map<String, String> prefixes = Map.of("features", "feat:", "heritage", "feat:", "loadout", "card:", "vault", "card:",
                "activeWeapons", "weapon:", "carriedWeapons", "weapon:", "activeArmor", "armor:", "carriedArmor", "armor:", "inventory", "item:");
        for (var field : prefixes.entrySet()) {
            JsonNode value = sheet.path(field.getKey());
            for (JsonNode row : value.isArray() ? value : value.isObject() ? MAPPER.createArrayNode().add(value) : MAPPER.createArrayNode()) {
                if (!root.equals(row.path("instanceId").asText(null))) continue;
                String name = field.getValue() + row.path("name").asText();
                if (key.equals(root)) return name;
                return key.startsWith(root + "/spell:") ? name + "/" + key.substring((root + "/spell:").length()) : null;
            }
        }
        return null;
    }

    /** The catalog category of a batch source of the sheet, as batchSourceRules reads it. */
    private static String sourceCategory(ObjectNode sheet, String key) {
        if (key.startsWith("effect:")) return "classes";
        if (key.contains("/spell:")) return "domain-cards";
        return switch (AutomationBatch.sourceKind(sheet, key)) {
            case "feature" -> "classes";
            case "heritage" -> "ancestries";
            case "card" -> "domain-cards";
            case "weapon" -> "weapons";
            case "armor" -> "armor";
            case "item" -> "items";
            default -> "classes";
        };
    }

    /** The key of an inviting character's source in a report's claims and in a claim batch. */
    static String claimSourceKey(String actorId, String sourceKey) {
        return "claim:" + actorId + ":" + sourceKey;
    }

    /** A claim batch's message, claim and inviting character. */
    record ClaimContext(ObjectNode message, AutomationBatch.Claim claim) { }

    /**
     * Checks a claim batch in this order and with these messages: the
     * report is from this session and offers benefits, the claimant is eligible, its player has not claimed one yet, the claims
     * left (maxClaims), the source character (excludeSourceActor), the option, sourceOnly and an exclusive claim. The option must
     * be a v2 claim rule, the batch must run it, and its source is read from the inviting character's sheet through SourceAutomation. Returns
     * a copy of the message with the claim recorded, for the batch to save in its transaction.
     */
    ClaimContext claimContext(JsonNode request, Campaign.Actor actor) throws IOException {
        JsonNode value = request.path("claim");
        if (!value.isObject() || !value.path("message").isObject() || !value.path("benefit").isTextual())
            throw new AutomationBatch.Rejection(400, "A claim names its report and benefit.", actor.getId());
        JsonNode ref = value.path("message");
        long id = ref.path("id").asLong(-1), ts = ref.path("ts").asLong(-1);
        try {
            if (!session.dice.sessionRolls.contains(DiceService.rollKey(id, ts)))
                throw new IllegalArgumentException("That performance is not from this hosting session.");
            JsonNode history = store.historyEntry(campaign().getId(), id, ts);
            ObjectNode message = history instanceof ObjectNode object
                    && List.of("chat", "roll").contains(history.path("type").asText()) ? object.deepCopy() : null;
            if (message == null || !message.path("actionBenefits").isObject())
                throw new IllegalArgumentException("That message has no claimable benefit.");
            ObjectNode claims = (ObjectNode) message.path("actionBenefits");
            if (!DiceService.containsText(claims.withArray("actorIds"), actor.getId())
                    || !claims.path("allowSourceOwner").asBoolean() && actor.getOwnerId().equals(message.path("fromId").asText()))
                throw new IllegalArgumentException("Choose an eligible ally who received this performance.");
            if (DiceService.containsText(claims.withArray("claimedBy"), actor.getOwnerId()))
                throw new IllegalArgumentException("You already claimed a benefit from this performance.");
            if (claims.has("maxClaims") && claims.path("claimedBy").size() >= claims.path("maxClaims").asInt())
                throw new IllegalArgumentException("All conjured steeds from this cast are already claimed.");
            if (claims.path("excludeSourceActor").asBoolean() && actor.getId().equals(message.path("actorId").asText()))
                throw new IllegalArgumentException("The caster already has a conjured steed.");
            JsonNode benefit = null;
            for (JsonNode option : claims.path("options"))
                if (option.path("id").asText().equals(value.path("benefit").asText())) { benefit = option; break; }
            if (benefit == null) throw new IllegalArgumentException("That benefit is not available.");
            if (benefit.path("sourceOnly").asBoolean() && !actor.getId().equals(message.path("actorId").asText()))
                throw new IllegalArgumentException("Only the original caster can recover this payment.");
            if (benefit.path("exclusiveClaim").asBoolean() && !claims.withArray("claimedBy").isEmpty())
                throw new IllegalArgumentException("Another ally has already accepted this action.");
            if (!benefit.path("source").isTextual() || !benefit.path("rule").isTextual())
                throw new IllegalArgumentException("Claim this benefit with its own chat button.");
            String source = benefit.path("source").asText();
            if (!source.equals(request.path("source").path("key").asText()) || !benefit.path("rule").asText().equals(request.path("rule").asText()))
                throw new IllegalArgumentException("The claim does not run the claimed benefit.");
            Campaign.Actor caster = campaign().actor(message.path("actorId").asText());
            if (caster == null || caster.isDisabled() || store.loadSheet(campaign().getId(), caster.getId()) == null)
                throw new IllegalArgumentException("The source actor is disabled or no longer available.");
            // A rule that changes the inviting character cannot be claimed by that character (Share the Burden).
            if (caster.getId().equals(actor.getId()) && StreamSupport.stream(
                    claims.path("sources").path(source).path("automation").path("rules").spliterator(), false)
                    .anyMatch(rule -> rule.path("id").asText().equals(request.path("rule").asText()) && changesInvitingCharacter(rule)))
                throw new IllegalArgumentException("Choose another willing creature to transfer Stress.");
            // The claim is authorized against the claim rules the host stored with
            // the report (not the caster's sheet, whose source may be used up or gone by now).
            JsonNode stored = claims.path("sources").path(source);
            SourceAutomation automation = SourceAutomation.of(stored.path("automation"));
            if (!stored.isObject() || !automation.isV2()) throw new IllegalArgumentException("That benefit is not available.");
            SourceAutomation.Validation rules = automation.validate(stored.path("category").asText("classes"), stored.path("name").asText());
            if (!rules.valid()) throw new IllegalArgumentException("That benefit is not available.");
            claims.withArray("claimedBy").add(actor.getOwnerId());
            return new ClaimContext(message, new AutomationBatch.Claim(caster.getId(), rules.automation(),
                    stored.path("kind").asText(), stored.path("name").asText()));
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(409, e.getMessage(), actor.getId());
        }
    }

    /** Whether any step in the automation names the inviting character as its target. */
    private static boolean changesInvitingCharacter(JsonNode node) {
        if ("event.claim.source".equals(node.path("target").path("expr").asText())) return true;
        for (JsonNode child : node) if (changesInvitingCharacter(child)) return true;
        return false;
    }

    void attachActionBenefits(ObjectNode message, Campaign.Actor source, ObjectNode sheet,
                                      JsonNode action, ArrayNode benefits) throws IOException {
        benefits = benefits.deepCopy();
        // The claim rules of v2 options travel once per source with the report, which is what a claim of them is
        // authorized against. A source is keyed by the inviting character and its instance key (claimSourceKey), since instance
        // keys are per sheet: two characters' sources never share a key, nor one with the claimant's own sources.
        ObjectNode v2Sources = MAPPER.createObjectNode();
        for (JsonNode benefit : benefits)
            if (benefit instanceof ObjectNode option && option.has("$source")) {
                String key = claimSourceKey(source.getId(), option.path("source").asText());
                option.put("source", key);
                v2Sources.set(key, option.remove("$source"));
            }
        // The options are v2 claim rules (claimOptions, empty steps) or the host's own plain options (Forager's choice);
        // no catalog source offers benefit steps outside its claim rules.
        boolean self = false;
        for (JsonNode benefit : benefits) self |= benefit.path("sourceOnly").asBoolean();
        ObjectNode claims = message.putObject("actionBenefits").put("sessionId", session.channels.sessionId);
        if (action.has("chatBenefitLimit")) claims.put("maxClaims", action.path("chatBenefitLimit").asInt());
        if (action.path("excludeSourceActor").asBoolean()) claims.put("excludeSourceActor", true);
        if (self || action.path("allowSourceOwner").asBoolean()) claims.put("allowSourceOwner", true);
        claims.set("options", benefits);
        if (!v2Sources.isEmpty()) claims.set("sources", v2Sources);
        claims.putArray("claimedBy");
        ArrayNode eligible = claims.putArray("actorIds");
        for (Campaign.Actor actor : campaign().getActors()) {
            if (actor.isDisabled() || !session.sheets.hasPlayerSheet(actor)) continue;
            boolean sourceActor = actor.getId().equals(source.getId());
            if (sourceActor && (self || action.path("allowSourceOwner").asBoolean()) || !sourceActor && (action.path("allowSourceOwner").asBoolean()
                    || !actor.getOwnerId().equals(source.getOwnerId()))) eligible.add(actor.getId());
        }
    }

    void claimActionBenefit(JsonNode request, Campaign.Actor actor) throws IOException {
        ObjectNode sheet = session.sheets.storedSheet(actor.getId());
        JsonNode ref = request.path("roll");
        if (!session.dice.sessionRolls.contains(DiceService.rollKey(ref.path("id").asLong(-1), ref.path("ts").asLong(-1))))
            throw new IllegalArgumentException("That performance is not from this hosting session.");
        JsonNode history = store.historyEntry(campaign().getId(), ref.path("id").asLong(-1), ref.path("ts").asLong(-1));
        ObjectNode message = history instanceof ObjectNode object
                && List.of("chat", "roll").contains(history.path("type").asText()) ? object : null;
        if (message == null || !message.path("actionBenefits").isObject())
            throw new IllegalArgumentException("That message has no claimable benefit.");
        ObjectNode claims = (ObjectNode) message.path("actionBenefits");
        if (!DiceService.containsText(claims.withArray("actorIds"), actor.getId())
                || !claims.path("allowSourceOwner").asBoolean() && actor.getOwnerId().equals(message.path("fromId").asText()))
            throw new IllegalArgumentException("Choose an eligible ally who received this performance.");
        if (DiceService.containsText(claims.withArray("claimedBy"), actor.getOwnerId()))
            throw new IllegalArgumentException("You already claimed a benefit from this performance.");
        if (claims.has("maxClaims") && claims.path("claimedBy").size() >= claims.path("maxClaims").asInt())
            throw new IllegalArgumentException("All conjured steeds from this cast are already claimed.");
        if (claims.path("excludeSourceActor").asBoolean() && actor.getId().equals(message.path("actorId").asText()))
            throw new IllegalArgumentException("The caster already has a conjured steed.");
        JsonNode benefit = null;
        for (JsonNode option : claims.path("options"))
            if (option.path("id").asText().equals(request.path("benefitId").asText())) { benefit = option; break; }
        if (benefit == null) throw new IllegalArgumentException("That benefit is not available.");
        if (benefit.path("sourceOnly").asBoolean() && !actor.getId().equals(message.path("actorId").asText()))
            throw new IllegalArgumentException("Only the original caster can recover this payment.");
        if (benefit.path("exclusiveClaim").asBoolean() && !claims.withArray("claimedBy").isEmpty())
            throw new IllegalArgumentException("Another ally has already accepted this action.");
        // A v2 claim rule runs on the claimant's sheet and commits as a claim batch.
        if (benefit.has("rule")) throw new IllegalArgumentException("Claim this benefit with its automation v2 button. Reload the page if it is missing.");
        ObjectNode before = sheet.deepCopy();
        List<String> lines = new ArrayList<>();
        Map<String, ObjectNode> changed = new LinkedHashMap<>();
        changed.put(actor.getId(), sheet);
        Campaign.Actor caster = campaign().actor(message.path("actorId").asText());
        if (caster == null || caster.isDisabled())
            throw new IllegalArgumentException("The source actor is disabled or no longer available.");
        // Only the host's own plain options reach here (Forager's choice of consumable: an inventory step, no cost, no
        // effect); catalog benefits (costs, requiresSourceEffect effects, transferStress) are v2 claim rules.
        benefit = benefit.deepCopy();
        session.steps.applyFeatureSteps(sheet, benefit.path("steps"), benefit.path("label").asText(), caster, "", lines);
        if (sheet.equals(before)) throw new IllegalArgumentException("No benefit available: already at maximum Hope or nothing to clear.");
        if (benefit.path("report").has("text")) lines.add(benefit.path("report").path("text").asText());
        claims.withArray("claimedBy").add(actor.getOwnerId());
        ObjectNode source = MAPPER.createObjectNode().put("name", benefit.path("label").asText());
        String benefitLabel = benefit.path("label").asText();
        FeatureSteps.applyConfiguredReport(benefit, lines, benefitLabel, benefitLabel, actor);
        ObjectNode report = session.steps.actionReportMessage(actor, source, FeatureSteps.configuredTitle(benefit, FeatureSteps.textVars(actor, source, benefitLabel)), lines, null);
        List<String> deathReports = session.commits.normalizeDeathChanges(changed);
        if (!deathReports.isEmpty()) report.put("text", report.path("text").asText() + "\n" + String.join("\n", deathReports));
        session.commits.persistFeatureSheets(changed, message, false, report);
        for (var entry : changed.entrySet()) session.commits.sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
        if ("roll".equals(message.path("type").asText())) session.dice.broadcastRollUpdate(message);
        else session.chat.broadcastChatUpdate(message);
        session.chat.deliver(report, null, false);
    }
}
