package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Task TX3c ({@code Effect.partyGrant}; before, {@code DruidEffects.synchronizeEarth} built the Elemental Aura: Earth grant in code
 * and found the druid's aura by effect name): while a party sheet holds an effect instance with a {@code partyGrant {effect,
 * dismiss}}, every party sheet (the holder's included) holds one copy of {@code effect} per holder and grant, which its owner
 * cannot remove ({@code partyGrantDismiss} is the reason the effects list shows); a copy whose grant is no longer held is
 * removed, and a missing copy is given again. Copies are marked {@code partyGrantFrom: "<holder id>:<grant effect key>"} and name
 * the grant effect's source and its holder ({@code source}, {@code sourceActorId}). The party map is the one
 * {@code normalizeDeathChanges} builds. Distance stays player-confirmed (the copy is an optional roll option).
 */
final class PartyGrants {
    /** The instance marker of a copy: {@code <holder id>:<grant effect key>}. */
    static final String FROM = "partyGrantFrom";
    /** The instance field the effects list shows as the reason a copy cannot be removed. */
    static final String DISMISS = "partyGrantDismiss";
    /**
     * Pre-TX3c copies the host built in code (DruidEffects.earthGrant): replaced by a data-built copy on the first synchronization
     * at which their druid's aura carries its {@code partyGrant} (hydration gives it one from the catalog, {@link #migrateStored});
     * until then they are kept as they are (still unremovable on the sheet).
     */
    private static final String LEGACY_MARKER = "earthAuraGrant";

    private static final Logger LOG = Logger.getLogger(PartyGrants.class.getName());
    /** Pre-TX3c copies already logged as kept (one log line each per run). */
    private static final Set<String> LOGGED_LEGACY = ConcurrentHashMap.newKeySet();

    private PartyGrants() {}

    private record Grant(String holder, JsonNode instance) {
        String key() { return holder + ":" + instance.path("key").asText(instance.path("name").asText("")); }
    }

    static void synchronize(Map<String, ObjectNode> party) {
        Map<String, Grant> grants = new LinkedHashMap<>();
        party.forEach((id, sheet) -> {
            for (JsonNode effect : sheet.path("effects"))
                if (effect.path("partyGrant").path("effect").isObject()) {
                    Grant grant = new Grant(id, effect);
                    grants.putIfAbsent(grant.key(), grant);
                }
        });
        for (ObjectNode sheet : party.values()) {
            if (grants.isEmpty() && !holdsCopy(sheet)) continue;
            ArrayNode effects = sheet.withArray("effects");
            Set<String> held = new HashSet<>();
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                if (effect.path(LEGACY_MARKER).asBoolean()) {
                    // A pre-TX3c copy is replaced only once its druid's aura carries the grant as data (otherwise it is kept as is).
                    String holder = effect.path("sourceActorId").asText();
                    if (grants.values().stream().anyMatch(grant -> grant.holder().equals(holder))) effects.remove(i);
                    else if (LOGGED_LEGACY.add(holder + ":" + effect.path("id").asText()))
                        LOG.info("Party grants: kept the pre-TX3c Earth aura copy " + effect.path("id").asText() + " of " + holder
                                + " until that character's aura carries its partyGrant.");
                    continue;
                }
                if (!effect.path(FROM).isTextual()) continue;
                if (grants.containsKey(effect.path(FROM).asText()) && held.add(effect.path(FROM).asText())) continue;
                effects.remove(i);
            }
            for (Grant grant : grants.values()) if (!held.contains(grant.key())) effects.add(copy(grant));
        }
    }

    private static boolean holdsCopy(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects"))
            if (effect.path(FROM).isTextual() || effect.path(LEGACY_MARKER).asBoolean()) return true;
        return false;
    }

    private static ObjectNode copy(Grant grant) {
        JsonNode definition = grant.instance().path("partyGrant").path("effect");
        ObjectNode effect = (ObjectNode) definition.deepCopy();
        effect.put("id", "party-grant-" + UUID.randomUUID());
        effect.put("until", definition.path("duration").asText("manual"));
        effect.remove("duration");
        effect.put("source", grant.instance().path("source").asText(grant.instance().path("name").asText("")));
        effect.put("sourceActorId", grant.holder());
        effect.put(FROM, grant.key());
        effect.put(DISMISS, grant.instance().path("partyGrant").path("dismiss").asText());
        return effect;
    }

    /**
     * One-time hydration of a stored effect instance applied before its definition declared {@code partyGrant} (a druid's aura
     * applied before TX3c): the grant is copied from the definition in its source's catalog copy ({@code catalogByName}, the
     * applying source's name as the death moves find theirs), matched by the effect's key. Deterministic; the stored file converges
     * on its next save.
     */
    static void migrateStored(ObjectNode sheet, Function<String, JsonNode> catalogByName) {
        for (JsonNode node : sheet.path("effects")) {
            if (!(node instanceof ObjectNode effect) || effect.has("partyGrant") || effect.has(FROM) || !effect.path("key").isTextual()
                    || !effect.path("source").isTextual()) continue;
            JsonNode definition = definition(catalogByName.apply(effect.path("source").asText()), effect.path("key").asText());
            if (definition != null) effect.set("partyGrant", definition.path("partyGrant").deepCopy());
        }
    }

    /** The first applied effect definition with {@code key} and a party grant anywhere in {@code node}, or null. */
    private static JsonNode definition(JsonNode node, String key) {
        if (node == null) return null;
        if (node.isObject() && key.equals(node.path("key").asText(null)) && node.path("partyGrant").path("effect").isObject()) return node;
        for (JsonNode child : node) {
            JsonNode found = definition(child, key);
            if (found != null) return found;
        }
        return null;
    }
}
