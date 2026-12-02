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
