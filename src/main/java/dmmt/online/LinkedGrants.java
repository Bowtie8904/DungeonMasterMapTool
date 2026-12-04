package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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
    /** Task Z1: the marker of an itemHolder grant's inventory row, {@code {sourceActorId, grantId}}. */
    static final String ITEM = "linkedItem";
    /** Task Z1: set on an itemHolder grant once the host created its item (host-owned, like {@link #RECIPIENTS}). */
    static final String ITEM_CREATED = "linkedItemCreated";

    private LinkedGrants() { }

    private record Grant(String holder, ObjectNode effect) {
        String key() { return holder + ":" + effect.path("id").asText(); }
        boolean item() { return "itemHolder".equals(effect.path("linked").path("to").asText()); }
    }

    /** True when the sheet holds a linked grant, a linked copy or a grant's item (a cheap check before {@link #synchronize}). */
    static boolean involved(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects"))
            if (grant(effect) || effect.path(FROM).isTextual()) return true;
        for (JsonNode item : sheet.path("inventory")) if (item.has(ITEM)) return true;
        return false;
    }

    private static boolean grant(JsonNode effect) {
        return effect.isObject() && effect.path("key").isTextual() && !effect.path("id").asText("").isBlank()
                && List.of("party", "itemHolder").contains(effect.path("linked").path("to").asText(""))
                && effect.path("linked").path("effect").isObject();
    }

    /** Task Z1: the key of the grant an item row belongs to ({@code <holder>:<grant id>}), or null for another row. */
    private static String itemKey(JsonNode item) {
        JsonNode marker = item.path(ITEM);
        if (!marker.path("sourceActorId").isTextual() || !marker.path("grantId").isTextual()) return null;
        return marker.path("sourceActorId").asText() + ":" + marker.path("grantId").asText();
    }

    /**
     * Task Z1: a grant's item rows as the host owns them: the marker, name and quantity (fields the browser's normalizer adds or
     * rewrites on load, such as {@code instanceId}, are no change of the item).
     */
    private static List<JsonNode> items(JsonNode sheet) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode item : sheet.path("inventory")) {
            if (!item.has(ITEM)) continue;
            ObjectNode owned = JsonNodeFactory.instance.objectNode();
            owned.set(ITEM, item.get(ITEM).deepCopy());
            owned.set("name", item.path("name").deepCopy());
            owned.set("qty", item.path("qty").deepCopy());
            out.add(owned);
        }
        return out;
    }

    /**
     * Task Z1 (v1 {@code WitchEffects.validateSave}): a sheet save cannot add, remove or change the item of an itemHolder grant; it
     * moves only through an inventory transfer, and the host creates and removes it.
     */
    static void validateSave(JsonNode saved, JsonNode previous) {
        if (!items(saved).equals(items(previous)))
            throw new IllegalArgumentException("A linked item can only be moved through an inventory transfer. Refresh the sheet.");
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
        Map<String, String> holders = synchronizeItems(party, previous, grants);
        party.forEach((id, sheet) -> {
            Set<String> held = new HashSet<>();
            if (sheet.path("effects") instanceof ArrayNode effects)
                for (int i = effects.size() - 1; i >= 0; i--) {
                    JsonNode effect = effects.get(i);
                    if (!effect.path(FROM).isTextual()) continue;
                    Grant grant = grants.get(effect.path(FROM).asText());
                    // Task Z1: an item's effect stays only with the item's current holder.
                    if (grant != null && (!grant.item() || id.equals(holders.get(grant.key())))) held.add(grant.key());
                    else effects.remove(i);
                }
            for (Grant grant : grants.values()) {
                // Task Z1: whoever holds the item has its effect (v1 reissued it to the holder on every change).
                if (grant.item()) {
                    if (id.equals(holders.get(grant.key())) && !held.contains(grant.key())) sheet.withArray("effects").add(copy(grant));
                    continue;
                }
                ArrayNode recipients = grant.effect().withArray(RECIPIENTS);
                if (contains(recipients, id)) continue;
                recipients.add(id);
                if (!held.contains(grant.key())) sheet.withArray("effects").add(copy(grant));
            }
        });
    }

    /**
     * Task Z1 (v1 {@code WitchEffects.synchronize}'s talisman inventory): each itemHolder grant has one item row in the party,
     * created once on the grant's holder ({@link #ITEM_CREATED}, kept from the stored grant so a stale save cannot recreate it); a
     * row whose grant is no longer held, a second row of a grant and a row whose quantity is not 1 are removed. Returns each
     * grant's item holder by grant key.
     */
    private static Map<String, String> synchronizeItems(Map<String, ObjectNode> party, Map<String, ObjectNode> previous,
                                                        Map<String, Grant> grants) {
        for (Grant grant : grants.values()) {
            if (!grant.item()) continue;
            grant.effect().remove(ITEM_CREATED);
            ObjectNode stored = previous.get(grant.holder());
            if (stored != null) for (JsonNode old : stored.path("effects"))
                if (old.path("id").equals(grant.effect().path("id")) && old.path(ITEM_CREATED).asBoolean())
                    grant.effect().put(ITEM_CREATED, true);
            if (grant.effect().path(ITEM_CREATED).asBoolean()) continue;
            JsonNode definition = grant.effect().path("linked").path("item");
            ObjectNode item = party.get(grant.holder()).withArray("inventory").addObject();
            item.put("name", definition.path("name").asText()).put("qty", 1).put("type", "gear");
            if (definition.path("image").isTextual()) item.put("image", definition.path("image").asText());
            if (definition.path("note").isTextual()) item.put("note", definition.path("note").asText());
            item.putObject(ITEM).put("sourceActorId", grant.holder()).put("grantId", grant.effect().path("id").asText());
            grant.effect().put(ITEM_CREATED, true);
            inventoryChanged(party.get(grant.holder()));
        }
        Map<String, String> holders = new LinkedHashMap<>();
        party.forEach((id, sheet) -> {
            if (!(sheet.path("inventory") instanceof ArrayNode items)) return;
            for (int i = items.size() - 1; i >= 0; i--) {
                JsonNode item = items.get(i);
                if (!item.has(ITEM)) continue;
                String key = itemKey(item);
                Grant grant = key == null ? null : grants.get(key);
                if (grant == null || !grant.item() || item.path("qty").asInt() != 1 || holders.putIfAbsent(key, id) != null) {
                    items.remove(i);
                    inventoryChanged(sheet);
                }
            }
        });
        return holders;
    }

    private static void inventoryChanged(ObjectNode sheet) {
        sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
    }

    /**
     * Task Z1: where a character's pool is stored for the source that applied an effect ({@code PassiveStatFold.sourcePool}): its key
     * whether the character still holds that source, and the pool's value (its declared initial value when nothing is stored).
     */
    interface SourcePools {
        PassiveStatFold.SourcePool locate(ObjectNode sheet, String sourceKey, String pool);
    }

    /** A {@code bindPool {actor: "source"}} binding of an effect instance a character applied. */
    record SourceBinding(String applier, String sourceKey, String pool) {
        String key() { return PassiveStatFold.sourcePoolKey(applier, pool); }
    }

    /** The source bindings of a v2 effect instance with an applier (its automation's unconditional passive {@code bindPool}s). */
    static List<SourceBinding> sourceBindings(JsonNode effect) {
        List<SourceBinding> out = new ArrayList<>();
        if (!effect.path("key").isTextual() || !effect.path("sourceActorId").isTextual() || effect.path("sourceActorId").asText().isEmpty())
            return out;
        String applier = effect.path("sourceActorId").asText();
        // Task Z5: a claimed effect (G3b2) names the inviting character's source as claim:<inviter>:<source key>; its pool is the
        // inviting character's pool of that source (Zone of Protection's claimed zone binds the caster's Protection pool).
        String sourceKey = effect.path("sourceKey").asText("");
        String claimed = OnlineSessionServer.claimSourceKey(applier, "");
        if (sourceKey.startsWith(claimed)) sourceKey = sourceKey.substring(claimed.length());
        for (JsonNode rule : effect.path("automation").path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText()) || rule.has("condition")) continue;
            for (JsonNode step : rule.path("steps"))
                if ("bindPool".equals(step.path("type").asText()) && "source".equals(step.path("actor").asText()) && step.path("pool").isTextual())
                    out.add(new SourceBinding(applier, sourceKey, step.path("pool").asText()));
        }
        return out;
    }

    /**
     * Task Z1 (v1 {@code WitchEffects.synchronize}'s talisman-token spends and {@code InvisibilityEffects.spendSelected}): every drop of
     * a holder's mirror of another character's pool since the stored sheet ({@code previous}) is a spend, applied to that character's
     * pool in {@code party} (changed in place) under the key its applying source keeps it at. A mirror that rose is not a spend (the
     * next {@link #mirrorSourcePools} writes it back). Throws {@link IllegalArgumentException} when the spend no longer fits: the
     * character's pool holds less, or the character is not in the party.
     */
    static void settleSourcePools(Map<String, ObjectNode> party, Map<String, ObjectNode> previous, SourcePools pools) {
        party.forEach((id, sheet) -> {
            ObjectNode stored = previous.get(id);
            if (stored == null || !sheet.path("resources").isObject()) return;
            List<SourceBinding> bindings = new ArrayList<>();
            for (JsonNode effect : sheet.path("effects")) bindings.addAll(sourceBindings(effect));
            for (JsonNode effect : stored.path("effects")) bindings.addAll(sourceBindings(effect));
            sheet.path("resources").fieldNames().forEachRemaining(key -> {
                if (!PassiveStatFold.isSourcePoolKey(key)) return;
                JsonNode before = stored.path("resources").get(key);
                if (before == null || !before.isNumber()) return;
                JsonNode now = sheet.path("resources").get(key);
                // The batch writes pool values as numbers (1.0); a whole, nonnegative value is required.
                if (!now.isNumber() || now.asDouble() < 0 || now.asDouble() != Math.rint(now.asDouble()))
                    throw new IllegalArgumentException("Another character's pool must be a nonnegative whole number.");
                long spend = before.asLong() - now.asLong();
                if (spend <= 0) return;
                SourceBinding binding = bindings.stream().filter(item -> item.key().equals(key)).findFirst().orElse(null);
                ObjectNode caster = binding == null ? null : party.get(binding.applier());
                if (caster == null) throw new IllegalArgumentException("The character whose pool this spends is unavailable. Refresh the sheet.");
                PassiveStatFold.SourcePool pool = pools.locate(caster, binding.sourceKey(), binding.pool());
                int held = (int) Math.floor(Math.max(0, pool.value()));
                if (!pool.held() || spend > held)
                    throw new IllegalArgumentException("That pool changed on the host. Refresh before spending.");
                caster.withObject("/resources").put(pool.key(), (int) (held - spend));
            });
        });
    }

    /**
     * Task Z1: writes every party sheet's mirrors of other characters' pools: for each v2 effect instance whose automation binds
     * its applier's pool ({@code bindPool {actor: "source"}}), the applier's pool (its declared initial value when nothing is
     * stored) while the applier still holds the source that applied the effect, vaulted or not (v1's linked pools ignored a vaulted
     * card), else 0; mirrors no effect binds any more are removed. A mirror of a character outside the party (disabled) is
     * kept as it is.
     */
    static void mirrorSourcePools(Map<String, ObjectNode> party, SourcePools pools) {
        party.forEach((id, sheet) -> {
            Map<String, Integer> needed = new LinkedHashMap<>();
            Set<String> kept = new HashSet<>();
            for (JsonNode effect : sheet.path("effects"))
                for (SourceBinding binding : sourceBindings(effect)) {
                    ObjectNode caster = party.get(binding.applier());
                    if (caster == null) { kept.add(binding.key()); continue; }
                    PassiveStatFold.SourcePool pool = pools.locate(caster, binding.sourceKey(), binding.pool());
                    needed.put(binding.key(), pool.held() ? (int) Math.floor(Math.max(0, pool.value())) : 0);
                }
            List<String> stale = new ArrayList<>();
            sheet.path("resources").fieldNames().forEachRemaining(key -> {
                if (PassiveStatFold.isSourcePoolKey(key) && !needed.containsKey(key) && !kept.contains(key)) stale.add(key);
            });
            if (needed.isEmpty() && stale.isEmpty()) return;
            ObjectNode resources = sheet.withObject("/resources");
            stale.forEach(resources::remove);
            needed.forEach((key, value) -> {
                if (!resources.path(key).isIntegralNumber() || resources.path(key).asInt() != value) resources.put(key, (int) value);
            });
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
        Set<String> keys = new LinkedHashSet<>();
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
