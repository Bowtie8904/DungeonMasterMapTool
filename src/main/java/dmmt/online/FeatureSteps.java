package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Rules;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * The building blocks of feature actions: costs, limits and steps applied to a sheet, amounts and tracks, configured
 * report texts, feature roll messages, and roll rewards.
 *
 * <p>Locking: no state of its own; callers hold the shared lock.
 */
final class FeatureSteps extends SessionService {

    FeatureSteps(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.post("/api/roll-reward", ctx -> sheets().withSheetOperation(ctx, this::handleRollReward));
    }

    void handleRollReward(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Roll reward request is too large."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject() || !request.path("roll").isObject())
                    throw new IllegalArgumentException("Invalid roll reward request.");
                // Recover any interrupted reward transaction before looking up its claim marker.
                Campaign.Actor actor = sheets().ownedActor(playerId, request.path("actorId").asText());
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                ObjectNode roll = dice().findHistoryRoll(request.path("roll"));
                if (!playerId.equals(roll.path("fromId").asText()) || !actor.getId().equals(roll.path("actorId").asText()))
                    throw new IllegalArgumentException("Only the original roller can claim this character's reward.");
                if (!"duality".equals(roll.path("kind").asText()) || !roll.path("rewardClaimed").isBoolean())
                    throw new IllegalArgumentException("This roll does not support reward claims.");
                // A Tag Team roll's Hope is claimed on its team (TagTeamService).
                if (TagTeamRules.isTagTeamRoll(roll)) throw new IllegalArgumentException(TextCatalog.sharedText("tagTeam.error.reward"));
                if (List.of(roll.path("source").asText("").split(",")).contains("reaction"))
                    throw new IllegalArgumentException("Reaction rolls do not grant Hope or clear Stress.");
                if (roll.path("rewardClaimed").asBoolean())
                    throw new IllegalArgumentException("This roll's reward was already claimed.");
                int hope = roll.path("rolls").path(0).asInt(0);
                int fear = roll.path("rolls").path(1).asInt(0);
                JsonNode originalDice = roll.path("originalDualityDice");
                int rolledHope = originalDice.isArray() ? originalDice.path(0).asInt(0) : hope;
                int rolledFear = originalDice.isArray() ? originalDice.path(1).asInt(0) : fear;
                String expression = roll.path("expression").asText();
                int hopeSides = expression.startsWith("1d20+") ? 20 : 12;
                int fearSides = expression.matches("^1d(?:12|20)\\+1d20.*") ? 20 : 12;
                if (rolledHope < 1 || rolledHope > hopeSides || rolledFear < 1 || rolledFear > fearSides)
                    throw new IllegalArgumentException("This roll has no valid Hope and Fear dice.");
                boolean critical = hope == fear;
                boolean withHope = "hope".equals(roll.path("outcome").asText(hope > fear ? "hope" : "fear"));
                if (!critical && !withHope)
                    throw new IllegalArgumentException("Only Hope or critical results have a reward.");
                // A v2 source's alternative reward is an
                // optional after-roll rule with rollReward {instead: true}, committed by its automation batch.
                if (request.has("reward"))
                    throw new IllegalArgumentException("This roll reward is no longer available. Use the roll card's buttons again.");
                // V2 roll reward bonuses the client found applicable join this one claim; amounts come from the host's copy
                // 
                int[] bonus = rollRewardBonuses(sheet, request.path("bonuses"));
                int gained = gainTrack(sheet, "hope", 1 + bonus[0]);
                int cleared = 0;
                if (critical) {
                    ObjectNode stress = requireTrack(sheet, "stress");
                    cleared = Math.min(1 + bonus[1], Math.max(0, stress.path("on").asInt()));
                    stress.put("on", stress.path("on").asInt() - cleared);
                }
                if (gained <= 0 && cleared == 0)
                    throw new IllegalArgumentException("Already at maximum Hope with no available reward");
                roll.put("rewardClaimed", true);
                sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
                if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
                    throw new IllegalArgumentException("The character sheet is too large.");
                store.saveSheetsAndRoll(campaign().getId(), Map.of(actor.getId(), sheet), roll);
                commits().sendFeatureState(actor, sheet);
                dice().broadcastRollUpdate(roll);
                sheetApi().actionResponse(ctx, playerId, actor);
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid roll reward request."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not save the roll reward. Reload before retrying."));
            }
        }
    }

    /**
     * The Hope and Stress of the v2 roll reward bonus rules a claim names ({@code [{source, rule}]}, the roller's own v2
     * sources by instance key). The client decides which apply (their trigger and condition read the roll), as for posted-roll
     * changes; the host reads each rule through SourceAutomation and takes its literal amounts. A named rule that is not a roll
     * reward bonus of a v2 source of the sheet, or a repeated name, rejects the claim.
     */
    int[] rollRewardBonuses(ObjectNode sheet, JsonNode bonuses) {
        int[] total = new int[2];
        if (bonuses.isMissingNode() || bonuses.isNull()) return total;
        if (!bonuses.isArray() || bonuses.size() > 64) throw new IllegalArgumentException("Invalid roll reward bonuses.");
        Set<String> seen = new HashSet<>();
        for (JsonNode named : bonuses) {
            String key = named.path("source").asText("");
            String id = named.path("rule").asText("");
            if (key.isEmpty() || id.isEmpty() || !seen.add(key + "\u0000" + id)) throw new IllegalArgumentException("Invalid roll reward bonuses.");
            SourceAutomation.V2 source = key.startsWith("effect:") ? null : batches().batchSourceRules(sheet, key, "");
            JsonNode rule = null;
            if (source != null) for (SourceAutomation.Rule candidate : source.rules())
                if (id.equals(candidate.node().path("id").asText())) rule = candidate.node();
            if (rule == null || !SourceAutomation.isRollRewardRule(rule))
                throw new IllegalArgumentException("A roll reward bonus is no longer available. Reload before claiming.");
            for (JsonNode step : rule.path("steps")) {
                total[0] += step.path("hope").asInt(0);
                total[1] += step.path("stress").asInt(0);
            }
        }
        return total;
    }

    void applyFeatureCost(ObjectNode sheet, JsonNode costs) {
        if (!costs.isObject()) return;
        var fields = costs.fields();
        while (fields.hasNext()) {
            var cost = fields.next();
            int amount = featureAmount(cost.getValue(), sheet);
            if (amount < 0) throw new IllegalArgumentException("Invalid feature cost.");
            String resource = cost.getKey();
            if (isTrack(resource)) {
                ObjectNode track = requireTrack(sheet, resource);
                int on = track.path("on").asInt();
                if ("hope".equals(resource) ? on < amount : on + amount > track.path("slots").asInt())
                    throw new IllegalArgumentException(TextTemplates.notEnoughTrack(resource));
                track.put("on", "hope".equals(resource) ? on - amount : on + amount);
            } else {
                ObjectNode resources = sheet.withObject("/resources");
                if (resources.path(resource).asInt(-1) < amount)
                    throw new IllegalArgumentException("Not enough " + resource);
                resources.put(resource, resources.path(resource).asInt() - amount);
            }
        }
    }

    void useFeatureLimit(ObjectNode sheet, String key, JsonNode uses) {
        if (!uses.isObject()) return;
        int max = uses.path("max").asInt(0);
        if (max <= 0) return;
        ObjectNode counters = sheet.withObject("/usage");
        ObjectNode counter = counters.with(key);
        int used = counter.path("used").asInt(0);
        if (used >= max) throw new IllegalArgumentException(TextTemplates.noUsesLeft(uses.path("per").asText("session")));
        counter.put("used", used + 1);
        counter.put("per", uses.path("per").asText("session"));
    }

    void applyFeatureSteps(ObjectNode sheet, JsonNode steps, String label, Campaign.Actor sourceActor,
                                   String sourceKey, List<String> report) {
        for (JsonNode step : steps) {
            String operation = step.path("op").asText("");
            String resource = step.path("resource").asText("");
            if ("inventory".equals(operation)) {
                try { rest().addForagedItem(sheet, sourceActor.getId(), step.path("itemId").asText(), report); }
                catch (IOException e) { throw new SheetStore.FeatureIoException(e); }
                continue;
            }
            if (("gain".equals(operation) || "mark".equals(operation) || "clear".equals(operation)) && isTrack(resource)) {
                ObjectNode track = requireTrack(sheet, resource);
                int before = track.path("on").asInt();
                int amount = Math.max(step.path("minimumAmount").asInt(), featureAmount(step.path("amount"), sheet));
                if ("all".equals(step.path("amount").asText())) amount = before;
                if ("clear".equals(operation)) track.put("on", Math.max("hp".equals(resource) ? DeathMoves.hpHealingFloor(sheet) : 0,
                        before - Math.max(0, amount)));
                else track.put("on", Math.min(track.path("slots").asInt(), before + Math.max(0, amount)));
                int changed = Math.abs(before - track.path("on").asInt());
                if ("clear".equals(operation) && "armor".equals(resource)) armorOverflowHope(sheet, amount, changed, "", report);
                if ("clear".equals(operation) && "hp".equals(resource)) {
                    report.add(hpRecoveryReport(changed, step.path("amount"), amount));
                }
                else if (changed > 0) report.add(("clear".equals(operation) ? "Cleared " : "gain".equals(operation) ? "Gained " : "Marked ")
                        + changed + " " + ("hp".equals(resource) ? "HP" : "stress".equals(resource) ? "Stress" : resource) + ".");
                else if ("gain".equals(operation) && amount > 0)
                    report.add("Gained no " + resource + " (already at maximum).");
            } else if (List.of("gain", "clear", "mark").contains(operation) && !resource.isBlank()) {
                JsonNode definition = findResourceDefinition(sheet, resource);
                if (definition == null) throw new IllegalArgumentException("Resource unavailable: " + resource);
                ObjectNode resources = sheet.withObject("/resources");
                int before = resources.path(resource).asInt(0);
                int max = definition.has("max") ? featureAmount(definition.get("max"), sheet) : Integer.MAX_VALUE;
                int amount = "all".equals(step.path("amount").asText()) ? before
                        : Math.max(step.path("minimumAmount").asInt(), featureAmount(step.path("amount"), sheet));
                if (amount < 0) throw new IllegalArgumentException("Invalid resource amount.");
                int after = "gain".equals(operation) ? (int) Math.min(max, (long) before + amount) : Math.max(0, before - amount);
                resources.put(resource, after);
                report.add(("gain".equals(operation) ? "Gained " : "Spent ") + Math.abs(after - before) + " " + definition.path("label").asText(resource) + ".");
            } else if ("effect".equals(operation) && step.path("effect").isObject()) {
                ObjectNode effect = (ObjectNode) step.path("effect").deepCopy();
                String name = effect.path("name").asText();
                if (name.isBlank()) continue;
                removeEffects(sheet, name, effect.path("unique").asBoolean() ? null : sourceActor.getId(),
                        effect.path("unique").asBoolean() ? null : sourceKey);
                if (effect.path("die").isObject()) {
                    ObjectNode caster;
                    try { caster = sheets().storedSheet(sourceActor.getId()); }
                    catch (IOException e) { throw new SheetStore.FeatureIoException(e); }
                    String dice = effect.path("die").path("dice").asText();
                    int level = caster.path("level").asInt(1);
                    int best = 0;
                    var levels = effect.path("die").path("diceByLevel").fields();
                    while (levels.hasNext()) {
                        var entry = levels.next();
                        int threshold = Integer.parseInt(entry.getKey());
                        if (threshold <= level && threshold > best) { best = threshold; dice = entry.getValue().asText(); }
                    }
                    var upgrades = effect.path("die").path("diceByFeature").fields();
                    while (upgrades.hasNext()) {
                        var upgrade = upgrades.next();
                        for (JsonNode feature : caster.path("features"))
                            if (upgrade.getKey().equals(feature.path("name").asText())) dice = upgrade.getValue().asText();
                    }
                    resolveEffectDie(effect, dice);
                }
                effect.put("id", "f" + UUID.randomUUID());
                effect.put("source", label);
                effect.put("sourceActorId", sourceActor.getId());
                effect.put("sourceKey", sourceKey);
                sheet.withArray("effects").add(effect);
                report.add("Gained " + name + "." + (effect.path("text").asText().isBlank() ? "" : " " + effect.path("text").asText()));
            }

        }
    }

    private void resolveEffectDie(JsonNode node, String dice) {
        if (node instanceof ObjectNode object) {
            List<String> replacements = new ArrayList<>();
            object.fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual() && "@die".equals(entry.getValue().asText())) replacements.add(entry.getKey());
                else resolveEffectDie(entry.getValue(), dice);
            });
            replacements.forEach(key -> object.put(key, dice));
        } else if (node.isArray()) node.forEach(child -> resolveEffectDie(child, dice));
    }

    private static boolean isTrack(String resource) {
        return List.of("hope", "stress", "hp", "armor").contains(resource);
    }

    private static JsonNode findResourceDefinition(JsonNode node, String id) {
        if (node.isObject()) {
            for (JsonNode resource : node.path("resources"))
                if (id.equals(resource.path("id").asText())) return resource;
        }
        if (node.isContainerNode()) {
            for (JsonNode child : node) {
                JsonNode found = findResourceDefinition(child, id);
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * The Overflowing Hope of a damage reward's Armor clear (pooled with the damage's other Hope gains): the Hope gains of a
     * v2 armor's armor.cleared rules (read on {@code before}); their other literal track changes apply to {@code next}. An
     * armor's {@code overflowHope} field is never read.
     */
    int overflowGain(JsonNode before, ObjectNode next, int requested, int cleared) {
        if (!SourceAutomation.of(before.path("activeArmor").path("automation")).isV2()) return 0;
        int gain = 0;
        for (JsonNode step : ArmorFeatureRules.armorClearedSteps(before, requested, cleared, campaign().getFear(),
                CharacterSheetRules.disabledActors(campaign()))) {
            if ("hope".equals(step.path("resource").path("track").asText()) && "gain".equals(step.path("operation").asText()))
                gain += step.path("amount").asInt();
            else ArmorFeatureRules.applyLiteralTrackChange(next, step, "");
        }
        return gain;
    }

    /**
     * Overflowing: a v2 armor's armor.cleared rules (the converted overflowHope) apply their literal track changes on an
     * Armor clear. An armor's {@code overflowHope} field is never read.
     */
    void armorOverflowHope(ObjectNode sheet, int requested, int cleared, String prefix, List<String> report) {
        if (!SourceAutomation.of(sheet.path("activeArmor").path("automation")).isV2()) return;
        String label = ArmorFeatureRules.reportLabel(sheet);
        for (JsonNode step : ArmorFeatureRules.armorClearedSteps(sheet, requested, cleared, campaign().getFear(),
                CharacterSheetRules.disabledActors(campaign())))
            report.add(prefix + ArmorFeatureRules.applyLiteralTrackChange(sheet, step, label));
    }

    static ObjectNode requireTrack(ObjectNode sheet, String resource) {
        String field = "armor".equals(resource) ? "armorTrack" : resource;
        JsonNode value = sheet.path(field);
        if (!(value instanceof ObjectNode track)) throw new IllegalArgumentException("Resource unavailable: " + resource);
        return track;
    }

    static String hpRecoveryReport(int changed, JsonNode amountSpec, int amount) {
        String expression = amountSpec.asText().strip();
        boolean fixed = amountSpec.isNumber() || expression.matches("[+-]?\\d+");
        return "Cleared " + changed + " HP" + (fixed ? "" : " (" + expression + " = " + amount + ")") + ".";
    }

    int featureAmount(JsonNode amount, ObjectNode sheet) {
        if (amount.isIntegralNumber() && amount.canConvertToInt()) return amount.asInt();
        if (amount.isTextual()) {
            String text = amount.asText().strip();
            if ("all".equals(text)) return 0;
            if (text.matches("\\d*d\\d+(?:[+-]\\d+)?"))
                return DiceRoller.roll(text, config.maxDice(), dice().diceRandom).total();
            if ("@level".equals(text)) return Math.max(1, sheet.path("level").asInt(1));
            if ("@fear".equals(text)) return campaign().getFear();
            if ("@proficiency".equals(text)) return Math.max(0, sheet.path("proficiency").path("on").asInt());
            if ("@total_proficiency".equals(text)) return CharacterSheetRules.proficiencyTotal(sheet, campaign());
            if (text.startsWith("@total_")) {
                String name = text.substring("@total_".length());
                name = name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
                return CharacterSheetRules.traitTotal(sheet, name, campaign());
            }
            if ("@spellcast".equals(text)) {
                return CharacterSheetRules.spellcastTotal(sheet, campaign());
            }
            if ("@tier".equals(text)) {
                int level = Math.max(1, sheet.path("level").asInt(1));
                return Rules.tier(level);
            }
            try { return Integer.parseInt(text); }
            catch (NumberFormatException notANumber) { /* refused below */ }
        }
        throw new IllegalArgumentException("This feature uses a value the host cannot apply.");
    }

    int mitigationAmount(JsonNode amount, ObjectNode sheet, int hp) {
        return amount.isMissingNode() ? 0 : "@hp".equals(amount.asText()) ? hp : featureAmount(amount, sheet);
    }

    private int gainTrack(ObjectNode sheet, String resource, int amount) {
        ObjectNode track = requireTrack(sheet, resource);
        int before = track.path("on").asInt();
        track.put("on", Math.min(track.path("slots").asInt(), before + amount));
        return track.path("on").asInt() - before;
    }

    private boolean removeEffects(ObjectNode sheet, String name, String sourceActorId, String sourceKey) {
        JsonNode effects = sheet.path("effects");
        if (!effects.isArray()) return false;
        ArrayNode kept = MAPPER.createArrayNode();
        boolean removed = false;
        for (JsonNode effect : effects) {
            boolean match = !effect.path("dmManaged").asBoolean()
                    && (name == null || name.equals(effect.path("name").asText()))
                    && (sourceActorId == null || sourceActorId.equals(effect.path("sourceActorId").asText()))
                    && (sourceKey == null || sourceKey.equals(effect.path("sourceKey").asText()));
            if (match) removed = true;
            else kept.add(effect);
        }
        if (removed) sheet.set("effects", kept);
        return removed;
    }

    static Map<String, Object> textVars(Campaign.Actor actor, JsonNode source, String label) {
        Map<String, Object> vars = new HashMap<>();
        vars.put("actor", actor.getName());
        vars.put("source", source.path("name").asText(""));
        vars.put("label", label);
        return vars;
    }

    /** Replaces the generated report lines with the optional texts.report lines; "{effects}" keeps the generated ones. */
    static void applyConfiguredReport(JsonNode definition, List<String> reportLines, String label, String reportSource, Campaign.Actor actor) {
        Map<String, Object> vars = new HashMap<>();
        vars.put("actor", actor.getName());
        vars.put("source", reportSource);
        vars.put("label", label);
        List<String> applied = configuredLines(definition, reportLines, vars);
        if (applied == reportLines) return;
        reportLines.clear();
        reportLines.addAll(applied);
    }

    /** Lines from definition.texts.report applied to the generated ones; the same list when nothing is configured. */
    static List<String> configuredLines(JsonNode definition, List<String> generated, Map<String, Object> vars) {
        JsonNode configured = definition == null ? null : definition.path("texts").path("report");
        if (configured == null || !configured.isArray() || configured.isEmpty()) return generated;
        List<String> templates = new ArrayList<>();
        configured.forEach(line -> templates.add(line.asText("")));
        return TextTemplates.applyReport(templates, new ArrayList<>(generated), vars, false);
    }

    /** definition.texts.reportTitle formatted (required, never defaulted). */
    static String configuredTitle(JsonNode definition, Map<String, Object> vars) {
        String template = definition == null ? "" : definition.path("texts").path("reportTitle").asText("");
        String title = template.isBlank() ? "" : TextTemplates.format(template, vars).strip();
        if (title.isEmpty()) throw new IllegalArgumentException("This benefit has no report title.");
        return title;
    }

    ObjectNode actionReportMessage(Campaign.Actor actor, JsonNode source, String title, List<String> lines, ObjectNode roll) {
        String text = ChatReportMarkers.actionReport(title, actor.getName(), lines);
        String toId = roll == null ? null : roll.path("toId").asText(null);
        ObjectNode message = chat().chatMessage(actor.getOwnerId(), campaign().player(actor.getOwnerId()).getName(), toId, ChatService.clip(text));
        message.set("rollSource", featureSourceDescription(source));
        return message;
    }

    private ObjectNode featureSourceDescription(JsonNode source) {
        ObjectNode description = MAPPER.createObjectNode();
        for (String field : new String[]{"name", "text", "source"}) {
            String value = source.path(field).asText("source".equals(field) ? "Feature" : "");
            int limit = "text".equals(field) ? 16_000 : 240;
            description.put(field, value.substring(0, Math.min(value.length(), limit)));
        }
        return description;
    }

    /**
     * The roll card of a host-posted chat roll of an automation batch, as a special card's feature roll is posted
     * ({@code featureRollMessage}, tagged {@code damage} for a damage roll, the consequence under the source's name).
     */
    ObjectNode hostRollMessage(Campaign.Actor actor, ObjectNode sheet, AutomationBatch.HostRoll roll, ObjectNode fallbackSource, int fear,
                               Random random) {
        ObjectNode row = AutomationBatch.findRow(sheet, roll.source().split("/", 2)[0]);
        JsonNode source = row != null ? row : fallbackSource;
        DiceRoller.Result result = DiceRoller.roll(hostRollExpression(roll), config.maxDice(), random);
        ObjectNode message = featureRollMessage(actor, source, roll.label(), result);
        List<String> tags = new ArrayList<>();
        if (roll.damage() != null) tags.add("magic".equals(roll.damage()) ? "damage,magicdamage" : "damage");
        if (!tags.isEmpty()) message.put("source", String.join(",", tags));
        if (roll.consequence() != null)
            message.putObject("featureRoll").put("name", source.path("name").asText()).put("result", result.total())
                    .put("consequence", TextTemplates.format(roll.consequence(), Map.of("result", result.total(), "fear", fear)));
        return message;
    }

    /** The dice expression of a host-posted chat roll of an automation batch. */
    static String hostRollExpression(AutomationBatch.HostRoll roll) {
        return roll.count() + "d" + roll.sides() + (roll.bonus() > 0 ? "+" + roll.bonus() : "");
    }

    /**
     * The roll message of a special card's feature roll, built as a tree rather than from {@link
     * dmmt.online.protocol.ServerMessage.Roll}: its fields come in another order ({@code expression}, {@code total},
     * {@code label}, {@code kind} and {@code actorId} come before {@code fromArtwork} and {@code rolls}), and the chat
     * history and the golden transcripts keep that order, so building it from the record would change the message.
     */
    ObjectNode featureRollMessage(Campaign.Actor actor, JsonNode source, String label, DiceRoller.Result result) {
        String sourceName = source.path("name").asText();
        ObjectNode out = MAPPER.createObjectNode().put("id", chat().nextChatId()).put("type", "roll")
                .put("ts", System.currentTimeMillis()).put("fromId", actor.getOwnerId())
                .put("from", chat().chatName(actor.getOwnerId(), campaign().player(actor.getOwnerId()).getName())).put("expression", result.expression())
                .put("total", result.total()).put("label", label).put("kind", "dice").put("actorId", actor.getId());
        chat().putChatArtwork(out, actor.getOwnerId());
        ArrayNode rolls = out.putArray("rolls");
        result.rolls().forEach(rolls::add);
        out.set("rollSource", featureSourceDescription(source));
        ArrayNode breakdown = out.putArray("breakdown");
        ObjectNode detail = breakdown.addObject().put("label", sourceName).put("expression", result.expression()).put("total", result.total());
        detail.set("rollSource", featureSourceDescription(source));
        detail.set("rolls", rolls.deepCopy());
        return out;
    }
}
