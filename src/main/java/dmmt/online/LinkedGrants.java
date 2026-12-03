package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Task K2, the host's linked grants ({@code Effect.linked}): while a party sheet holds a v2 effect instance whose
 * {@code linked} is {@code {to: "party", effect}}, every party sheet (the holder's included) is given a copy of
 * {@code effect} once. The copy is stored as a G1 batch stores an effect ({@code AutomationBatch.apply}: the definition
 * without {@code duration}, plus {@code id}, {@code until}, {@code source}, {@code sourceActorId}, {@code sourceKey} and
 * empty {@code params}) with {@code linkedFrom} naming the grant ({@code <holder id>:<grant instance id>}); the grant records
 * its recipients in {@code linkedRecipients}, so a recipient that removed its copy is not given it again. A copy whose grant
 * is no longer held is removed. This is v1's {@code WitchEffects.synchronize} for the party-wide kinds (circle, moonbeam),
 * with the effect read from the grant instance instead of code. The party map is the host-linked actor data of the
 * campaign: every saved player sheet that is not disabled, as {@code normalizeDeathChanges} builds it. See
 * docs/AUTOMATION_V2_SCHEMA.md, "Linked grants and source ends (K2)".
 */
final class LinkedGrants {
    static final String FROM = "linkedFrom";
    static final String RECIPIENTS = "linkedRecipients";

    private LinkedGrants() { }

    private record Grant(String holder, ObjectNode effect) {
        String key() { return holder + ":" + effect.path("id").asText(); }
    }

    /** True when the sheet holds a linked grant or a linked copy (a cheap check before {@link #synchronize}). */
    static boolean involved(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects"))
            if (grant(effect) || effect.path(FROM).isTextual()) return true;
        return false;
    }

    private static boolean grant(JsonNode effect) {
        return effect.isObject() && effect.path("key").isTextual() && !effect.path("id").asText("").isBlank()
                && "party".equals(effect.path("linked").path("to").asText(null)) && effect.path("linked").path("effect").isObject();
    }

    /**
     * Reconciles the linked copies of {@code party} (changed in place) with the grants it holds. {@code previous} holds the
     * stored sheets before the change: a grant keeps the recipients its stored copy recorded, whatever a saved sheet says.
     */
    static void synchronize(Map<String, ObjectNode> party, Map<String, ObjectNode> previous) {
        boolean any = false;
        for (ObjectNode sheet : party.values()) if (involved(sheet)) any = true;
        if (!any) return;
        Map<String, Grant> grants = new LinkedHashMap<>();
        party.forEach((id, sheet) -> {
            for (JsonNode effect : sheet.path("effects")) {
                if (!grant(effect)) continue;
                ObjectNode marker = (ObjectNode) effect;
                restoreRecipients(marker, previous.get(id));
                Grant grant = new Grant(id, marker);
                grants.putIfAbsent(grant.key(), grant);
            }
        });
        party.forEach((id, sheet) -> {
            Set<String> held = new HashSet<>();
            if (sheet.path("effects") instanceof ArrayNode effects)
                for (int i = effects.size() - 1; i >= 0; i--) {
                    JsonNode effect = effects.get(i);
                    if (!effect.path(FROM).isTextual()) continue;
                    if (grants.containsKey(effect.path(FROM).asText())) held.add(effect.path(FROM).asText());
                    else effects.remove(i);
                }
            for (Grant grant : grants.values()) {
                ArrayNode recipients = grant.effect().withArray(RECIPIENTS);
                if (contains(recipients, id)) continue;
                recipients.add(id);
                if (!held.contains(grant.key())) sheet.withArray("effects").add(copy(grant));
            }
        });
    }

    /** The grant's recipients are the host's: those its stored copy recorded, plus any the saved copy carries. */
    private static void restoreRecipients(ObjectNode marker, ObjectNode previous) {
        if (marker.has(RECIPIENTS) && !marker.path(RECIPIENTS).isArray()) marker.remove(RECIPIENTS);
        if (previous == null) return;
        for (JsonNode old : previous.path("effects")) {
            if (!old.path("id").equals(marker.path("id")) || !old.path(RECIPIENTS).isArray()) continue;
            ArrayNode recipients = marker.withArray(RECIPIENTS);
            for (JsonNode recipient : old.path(RECIPIENTS))
                if (recipient.isTextual() && !contains(recipients, recipient.asText())) recipients.add(recipient.asText());
        }
    }

    private static boolean contains(ArrayNode values, String id) {
        for (JsonNode value : values) if (id.equals(value.asText(null))) return true;
        return false;
    }

    /** Task K9: the instance field naming the applier's effect a {@code requiresSourceEffect} instance lasts with. */
    static final String SOURCE_EFFECT_ID = "sourceEffectId";
    /** Task K9: the invitation's record of the inviting character's current effect of each required key. */
    static final String SOURCE_EFFECTS = "sourceEffects";

    /** The key a runtime reads an effect by: its {@code key}, or the name of a v1 effect, which has none. */
    private static String effectKey(JsonNode effect) {
        String key = effect.path("key").asText("");
        return key.isEmpty() ? effect.path("name").asText("") : key;
    }

    /** The ID of the last effect of {@code key} the sheet holds (v1 attachActionBenefits kept the last match), or null. */
    private static String currentEffect(JsonNode sheet, String key) {
        String found = null;
        for (JsonNode effect : sheet.path("effects"))
            if (effect.isObject() && key.equals(effectKey(effect)) && !effect.path("id").asText("").isBlank()) found = effect.path("id").asText();
        return found;
    }

    /** The keys the effects of {@code node} (a list of claim rules) name in {@code requiresSourceEffect}. */
    private static void requiredKeys(JsonNode node, Set<String> keys, int depth) {
        if (depth > 64 || !node.isContainerNode()) return;
        if (node.isObject() && node.path("requiresSourceEffect").isTextual() && node.path("key").isTextual())
            keys.add(node.path("requiresSourceEffect").asText());
        for (JsonNode child : node) requiredKeys(child, keys, depth + 1);
    }

    /**
     * Task K9 (v1 {@code attachActionBenefits}'s {@code activationId}): records on a report's {@code actionBenefits} the inviting
     * character's current instance of each effect key the offered claim rules' effects require ({@code requiresSourceEffect}), from
     * {@code inviter}, the character's sheet after the inviting batch. As v1, an invitation whose required effect the character no
     * longer holds fails the batch ("The source effect is no longer active.").
     */
    static void recordSourceEffects(ObjectNode claims, JsonNode inviter) {
        Set<String> keys = new java.util.LinkedHashSet<>();
        requiredKeys(claims.path("sources"), keys, 0);
        if (keys.isEmpty()) return;
        ObjectNode recorded = claims.putObject(SOURCE_EFFECTS);
        for (String key : keys) {
            String id = currentEffect(inviter, key);
            if (id == null) throw new IllegalArgumentException("The source effect is no longer active.");
            recorded.put(key, id);
        }
    }

    /**
     * Task K9: a claim batch's effects that require an effect of the inviting character are tied to the instance the invitation
     * recorded ({@code sourceEffectId}); a claim whose recorded instance the inviting character ({@code inviter}, its live sheet) no
     * longer holds is refused with v1's message. Only the effects the claim added ({@code before} is the claimant's sheet before the
     * batch) are stamped.
     */
    static void claimSourceEffects(ObjectNode claimant, JsonNode before, JsonNode claims, JsonNode inviter) {
        Set<String> existing = new HashSet<>();
        for (JsonNode effect : before.path("effects")) existing.add(effect.path("id").asText(""));
        for (JsonNode effect : claimant.path("effects")) {
            if (!(effect instanceof ObjectNode added) || existing.contains(added.path("id").asText(""))
                    || !added.path("requiresSourceEffect").isTextual()) continue;
            String key = added.path("requiresSourceEffect").asText();
            String id = claims.path(SOURCE_EFFECTS).path(key).asText("");
            boolean held = false;
            for (JsonNode marker : inviter.path("effects"))
                if (!id.isEmpty() && id.equals(marker.path("id").asText()) && key.equals(effectKey(marker))) held = true;
            if (!held) throw new IllegalArgumentException("That circle has ended. Use the invitation from the current cast.");
            added.put(SOURCE_EFFECT_ID, id);
        }
    }

    /**
     * Task K9 (v1's {@code requiresSourceEffect} pass of {@code normalizeDeathChanges}): removes every v2 effect of {@code party}
     * (changed in place) with {@code requiresSourceEffect} whose applying character ({@code sourceActorId}) no longer holds the
     * required effect: the instance {@code sourceEffectId} names, or (an effect applied without a recorded instance) any effect of
     * that key. An effect whose applier is disabled is kept, as v1 kept it; an applier without a party sheet holds nothing.
     */
    static void reconcileSourceEffects(Map<String, ObjectNode> party, Set<String> disabled) {
        for (ObjectNode sheet : party.values()) {
            if (!(sheet.path("effects") instanceof ArrayNode effects)) continue;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                if (!effect.path("key").isTextual() || !effect.path("requiresSourceEffect").isTextual()) continue;
                String applier = effect.path("sourceActorId").asText("");
                if (disabled.contains(applier)) continue;
                String key = effect.path("requiresSourceEffect").asText();
                String id = effect.path(SOURCE_EFFECT_ID).asText("");
                boolean held = false;
                ObjectNode caster = party.get(applier);
                if (caster != null) for (JsonNode marker : caster.path("effects"))
                    if (key.equals(effectKey(marker)) && (id.isEmpty() || id.equals(marker.path("id").asText()))) held = true;
                if (!held) effects.remove(i);
            }
        }
    }

    private static ObjectNode copy(Grant grant) {
        JsonNode definition = grant.effect().path("linked").path("effect");
        ObjectNode effect = (ObjectNode) definition.deepCopy();
        effect.remove("linked");
        effect.put("id", "linked-" + grant.key());
        effect.put("until", definition.path("duration").asText("manual"));
        effect.remove("duration");
        effect.put("source", grant.effect().path("source").asText(grant.effect().path("name").asText("")));
        effect.put("sourceActorId", grant.holder());
        effect.put("sourceKey", grant.effect().path("sourceKey").asText(""));
        effect.putObject("params");
        effect.put(FROM, grant.key());
        return effect;
    }
}
