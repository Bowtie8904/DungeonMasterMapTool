package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchRuleSteps.*;
import static dmmt.online.BatchSources.*;

/**
 * Batch operations that apply and remove effects, and the checks of an effect definition.
 */
final class BatchEffectOps {
    private BatchEffectOps() { }

    private static final Set<String> EFFECT_EVENTS = Set.of("rest.started", "rest.move", "rest.completed", "scene.ended",
            "session.started", "damage.before", "damage.after", "damage.dealt", "hp.marked", "action.used", "attack.made",
            "effect.applied", "effect.removed");

    /** An effect's key, or the name of an effect without one (as the browser runtime reads it). */
    static String effectKey(JsonNode effect) {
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
        // The key of the applier's effect this effect lasts with (LinkedGrants.reconcileSourceEffects).
        if (effect.has("requiresSourceEffect") && text(effect.path("requiresSourceEffect"), "required source effect", 1, 240).isBlank())
            reject(400, "The required source effect cannot be blank.", actorId);
        // The HP a rest-long effect keeps marked, already evaluated by the browser (a whole number, as in the catalog schema).
        if (effect.has("lockedHp")) {
            boundedInt(effect.path("lockedHp"), "effect locked HP", 1, 1000, actorId);
            if (!"rest".equals(effect.path("duration").asText()))
                reject(400, "Locked HP is released by the next rest; the effect must last until rest.", actorId);
        }
        validateTransformationParts(effect, actorId);
        validateGrants(effect, actorId, linkable);
        // The effect's tags (hasEffectTag), as in the catalog schema.
        if (effect.has("tags")) {
            if (!effect.path("tags").isArray() || effect.path("tags").isEmpty() || effect.path("tags").size() > 16)
                reject(400, "Effect tags must be a list of 1 to 16 tags.", actorId);
            Set<String> tags = new HashSet<>();
            for (JsonNode tag : effect.path("tags"))
                if (!tag.isTextual() || !tag.textValue().matches("[A-Za-z0-9_-]{1,64}(:[A-Za-z0-9_-]{1,64})?") || !tags.add(tag.textValue()))
                    reject(400, "Effect tags must be distinct IDs or ID:ID pairs.", actorId);
        }
        // A named effect group, an ID as in the catalog schema.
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
        validateEnds(effect, actorId);
        // The lifecycle evaluates `while`; a token condition is shown by the host (OnlineTokenConditions).
        if (effect.has("while") && !effect.path("while").isBoolean() && !effect.path("while").isObject())
            reject(400, "Effect while must be a boolean expression.", actorId);
        if (effect.has("onlineCondition")) validateTokenCondition(effect, actorId);
        if (effect.has("automation") && !effect.path("automation").isObject())
            reject(400, "Effect automation must be an object.", actorId);
    }

    /**
     * A transformation's replacement weapon, the features the effect grants and the transformation marker, as in the
     * catalog schema (the v2 transform step composes them in the browser; the host checks their shape only, like every effect).
     */
    private static void validateTransformationParts(JsonNode effect, String actorId) {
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
    }

    /** The effects this effect grants while held: a linked grant and a party grant, one level deep only. */
    private static void validateGrants(JsonNode effect, String actorId, boolean linkable) {
        // A linked grant's effect, which LinkedGrants gives the party while this effect is held (one level only).
        if (effect.has("linked")) {
            if (!linkable) reject(400, "A linked effect cannot grant another.", actorId);
            ObjectNode linked = object(effect.path("linked"), "linked grant");
            closed(linked, Set.of("to", "effect", "item"), Set.of("to", "effect"));
            String to = oneOf(linked.path("to"), "linked grant recipients", Set.of("party", "itemHolder"), actorId);
            // The item an itemHolder link's effect follows (a gear row the host creates), and only there.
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
        // A party grant's effect, which PartyGrants gives every party character while this effect is held (one level only).
        if (effect.has("partyGrant")) {
            if (!linkable) reject(400, "A linked effect cannot grant another.", actorId);
            ObjectNode grant = object(effect.path("partyGrant"), "party grant");
            closed(grant, Set.of("effect", "dismiss"), Set.of("effect", "dismiss"));
            if (text(grant.path("dismiss"), "party grant dismissal", 1, 240).isBlank())
                reject(400, "The party grant's dismissal reason cannot be blank.", actorId);
            validateEffect(object(grant.path("effect"), "granted effect"), actorId, false);
        }
    }

    /** The effect's end conditions ({@code ends}): at most 16 events with their optional condition, count, actor and option. */
    private static void validateEnds(JsonNode effect, String actorId) {
        if (!effect.has("ends")) return;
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

    /** The token condition the effect shows ({@code onlineCondition}), checked as the host's token conditions are. */
    private static void validateTokenCondition(JsonNode effect, String actorId) {
        ObjectNode condition = object(effect.path("onlineCondition"), "effect token condition");
        closed(condition, Set.of("id", "iconId"), Set.of("id"));
        String id = text(condition.path("id"), "token condition", 1, 128);
        String type = OnlineTokenConditions.builtInName(id) == null ? "custom" : id;
        String problem = OnlineTokenConditions.validationProblem(type, effect.path("name").asText());
        if (problem == null && condition.has("iconId"))
            problem = OnlineTokenConditions.iconValidationProblem(type, text(condition.path("iconId"), "token condition icon", 1, 64));
        if (problem != null) reject(400, problem, actorId);
    }

    /** Whether an operation after {@code index} applies an effect of {@code key} to {@code holder}. */
    private static boolean replacedLater(JsonNode operations, int index, String holder, String key) {
        for (int j = index + 1; j < operations.size(); j++) {
            JsonNode later = operations.get(j);
            if ("applyEffect".equals(later.path("type").asText()) && holder.equals(later.path("holder").asText())
                    && key.equals(later.path("effect").path("key").asText())) return true;
        }
        return false;
    }

    private static void rejectStackConflict(ArrayNode effects, ObjectNode added, String actorId) {
        String stacking = added.path("stacking").asText();
        // The runtime removes the holder's other effects of a grouped effect's group first (removeEffect operations,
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

    static void applyOrRemoveEffect(JsonNode op, String type, BatchOpContext c) {
        String holder = text(op.path("holder"), "effect holder", 1, 500);
        if (holder.startsWith("entity:"))
            reject(400, "Effects held by temporary entities cannot be committed.", c.actorId);
        String targetId = holder;
        ObjectNode target = targetSheet(c.sheets, targetId, c.actorId);
        if (type.equals("applyEffect")) applyEffect(op, targetId, target, c);
        else removeEffect(op, targetId, target, c);
        c.changed.add(targetId);
    }

    /** Puts the operation's effect on {@code target}, replacing the caster's effect of the same key where it stacks so. */
    private static void applyEffect(JsonNode op, String targetId, ObjectNode target, BatchOpContext c) {
        closed(op, Set.of("type", "holder", "id", "source", "effect", "params"),
                Set.of("type", "holder", "id", "source", "effect", "params"));
        String key = sourceKey(op, c.sourceMetadata, c.actorId);
        // A claim's source is the inviting character's, checked against their sheet (claimSources).
        if (c.claim == null) validateSourceOwner(c.sheets, key, c.sourceMetadata, c.actorId);
        String id = text(op.path("id"), "effect id", 1, 300);
        JsonNode definition = op.path("effect");
        validateEffect(definition, c.actorId);
        // The host creates an itemHolder grant's item, so only an action rule of the run's own source that
        // applies that grant may give it (as a help or ancestry step).
        if ("itemHolder".equals(definition.path("linked").path("to").asText())) {
            SourceAutomation.V2 runRules = c.runRules();
            if (c.claim != null || !key.equals(c.run.source())
                    || !declaresLinkedItem(runRules, c.run.rule(), definition.path("key").asText()))
                reject(403, "This rule cannot create a linked item.", c.actorId);
        }
        ArrayNode effects = array(target, "effects");
        if (effects.size() >= 1000) reject(400, "A character can hold at most 1000 effects.", c.actorId);
        if (findEffect(effects, id) >= 0) reject(409, "That effect already exists; reopen the action and try again.", c.actorId);
        ObjectNode effect = (ObjectNode) definition.deepCopy();
        effect.put("id", id);
        effect.put("until", definition.path("duration").asText());
        effect.remove("duration");
        // A batch can hold runs of several sources: each effect is named after its own source.
        String effectSource = key.equals(c.sourceKey) ? c.sourceName : c.sourceMetadata.get(key).name();
        if (effectSource.isBlank())
            reject(400, "An effect's source must be declared with a name.", c.actorId);
        effect.put("source", effectSource);
        // A claimed benefit's effect comes from the inviting character, its caster.
        effect.put("sourceActorId", c.claim == null ? c.actorId : c.claim.sourceActorId());
        effect.put("sourceKey", key);
        // The replacement weapon is generated (no attachments, not unequipped, the character's own).
        if (effect.path("weapon") instanceof ObjectNode weapon) weapon.put("generated", "effect");
        if (!op.path("params").isObject() || op.path("params").size() > 1000)
            reject(400, "Effect parameters must be an object with at most 1000 entries.", c.actorId);
        validateBoundedJson(op.path("params"), 0, c.actorId);
        effect.set("params", op.path("params").deepCopy());
        // The caster's earlier effect leaves the holder too, also where the sheet could not see it (an
        // NPC token is known by identity only), the target included.
        if ("replaceSourceEverywhere".equals(effect.path("stacking").asText()))
            removeCasterEffects(target, effect.path("key").asText(), key, effect.path("sourceActorId").asText(), c.appliedEffects);
        rejectStackConflict(effects, effect, c.actorId);
        effects.add(effect);
        c.appliedEffects.add(id);
        // The caster's effect of this key and source leaves every other character
        // the batch holds (the caller loads every active character's saved sheet that holds one); the runtime
        // replaced it on the holder only (as replaceSource), so the other characters' copies are the host's.
        if ("replaceSourceEverywhere".equals(effect.path("stacking").asText()))
            for (Map.Entry<String, ObjectNode> other : c.sheets.entrySet())
                if (!other.getKey().equals(targetId)
                        && removeCasterEffects(other.getValue(), effect.path("key").asText(), key, effect.path("sourceActorId").asText(), c.appliedEffects))
                    c.changed.add(other.getKey());
    }

    /** Removes the operation's effect from {@code target}. */
    private static void removeEffect(JsonNode op, String targetId, ObjectNode target, BatchOpContext c) {
        closed(op, Set.of("type", "holder", "id", "key", "reason"),
                Set.of("type", "holder", "id", "key", "reason"));
        String id = text(op.path("id"), "effect id", 1, 300);
        String key = text(op.path("key"), "effect key", 1, 240);
        oneOf(op.path("reason"), "effect removal reason",
                Set.of("replaced", "removed", "mode changed", "holder removed"), c.actorId);
        ArrayNode effects = array(target, "effects");
        int index = findEffect(effects, id);
        // An effect without a key is read by its name, as the browser runtime reads it (dispatch.ts).
        if (index < 0 || !key.equals(effectKey(effects.get(index))))
            reject(409, "The effect changed while this workflow was running. Reopen the action and try again.", c.actorId);
        JsonNode effect = effects.get(index);
        if (effect.path("dmManaged").asBoolean(false))
            reject(403, "Only the DM can remove this managed effect.", c.actorId);
        if (PERMANENT.equals(effect.path("until").asText()))
            reject(403, "A permanent effect can only be removed in sheet edit mode.", c.actorId);
        // Another character's effect may also go when this batch replaces it, putting an effect of the same
        // key on the same character (a unique effect of any caster is replaced by name).
        if (!c.actorId.equals(targetId) && !c.actorId.equals(effect.path("sourceActorId").asText())
                && !replacedLater(c.operations, c.index, targetId, key))
            reject(403, "You can remove only effects created by this character from another character.", c.actorId);
        effects.remove(index);
    }
}
