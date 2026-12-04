package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Card pools that empty when the card leaves the loadout: a {@code resource} declaration with {@code emptiesOffLoadout} and a
 * shared {@code pool} (Invisibility's tokens). Another character's effect binds such a pool ({@code bindPool {actor: "source"}})
 * and its roll spends it through its mirror ({@link LinkedGrants#settleSourcePools}). The host's mirrors count a vaulted card as
 * held, so this pass empties the pool of a character who no longer holds a card declaring it in the loadout (the card is
 * vaulted, or gone while another character's effect still binds the pool), and a borrowed copy's pool
 * ({@code Copycat/<card>/<pool>}) once that card is no longer borrowed. Every effect bound to an emptied pool ends with it.
 */
final class OffLoadoutPools {
    private static final String BORROWED_PREFIX = "Copycat/";

    private OffLoadoutPools() {}

    /** The shared pools a card's (or catalog entry's) unconditional passive {@code resource} declarations name. */
    private static Set<String> declaredPools(JsonNode card, boolean emptyingOnly) {
        Set<String> out = new HashSet<>();
        if (card == null) return out;
        for (JsonNode rule : card.path("automation").path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText()) || rule.has("condition")) continue;
            for (JsonNode step : rule.path("steps"))
                if ("resource".equals(step.path("type").asText()) && step.path("pool").isTextual()
                        && (!emptyingOnly || step.path("emptiesOffLoadout").asBoolean()))
                    out.add(step.path("pool").asText());
        }
        return out;
    }

    private static boolean declares(JsonNode cards, String pool) {
        for (JsonNode card : cards) if (declaredPools(card, false).contains(pool)) return true;
        return false;
    }

    /** A borrowed copy's pool key {@code Copycat/<card>/<pool>} as {card, pool}, or null. */
    private static String[] borrowedPool(String key) {
        if (!key.startsWith(BORROWED_PREFIX)) return null;
        String rest = key.substring(BORROWED_PREFIX.length());
        int slash = rest.indexOf('/');
        return slash <= 0 || slash == rest.length() - 1 || rest.indexOf('/', slash + 1) >= 0 ? null
                : new String[] {rest.substring(0, slash), rest.substring(slash + 1)};
    }

    /**
     * The pools that empty off the loadout, from every card row on the sheets (loadout, vault and borrowed cards) and from the
     * catalog cards the sheets' bound effects ({@code source}) and borrowed pools name.
     */
    private static Set<String> emptyingPools(Map<String, ObjectNode> sheets, Function<String, JsonNode> catalogCard) {
        Set<String> out = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (ObjectNode sheet : sheets.values()) {
            for (String location : List.of("loadout", "vault"))
                for (JsonNode card : sheet.path(location)) {
                    out.addAll(declaredPools(card, true));
                    out.addAll(declaredPools(card.path("borrowedCard").path("card"), true));
                    names.add(card.path("name").asText());
                }
            for (JsonNode effect : sheet.path("effects"))
                if (!LinkedGrants.sourceBindings(effect).isEmpty() && effect.path("source").isTextual()) {
                    String source = effect.path("source").asText();
                    names.add(source.startsWith(BORROWED_PREFIX) ? source.substring(BORROWED_PREFIX.length()) : source);
                }
            sheet.path("resources").fieldNames().forEachRemaining(key -> {
                String[] borrowed = borrowedPool(key);
                if (borrowed != null) names.add(borrowed[0]);
            });
        }
        for (String name : names) out.addAll(declaredPools(catalogCard.apply(name), true));
        return out;
    }

    /** The sheet key of the emptying pool an effect's source binding reads (an own or a borrowed pool), or null. */
    private static String boundPool(Map<String, ObjectNode> sheets, LinkedGrants.SourceBinding binding, LinkedGrants.SourcePools pools,
                                    Set<String> emptying) {
        ObjectNode caster = sheets.get(binding.applier());
        if (caster == null) return null;
        String key = pools.locate(caster, binding.sourceKey(), binding.pool()).key();
        String[] borrowed = borrowedPool(key);
        return emptying.contains(key) || borrowed != null && emptying.contains(borrowed[1]) ? key : null;
    }

    /**
     * Empties the pools of {@code sheets} whose card left the loadout and ends the effects bound to them. {@code catalogCard}
     * finds a domain card of the catalog by name (null when there is none).
     */
    static void synchronize(Map<String, ObjectNode> sheets, LinkedGrants.SourcePools pools, Function<String, JsonNode> catalogCard) {
        Set<String> emptying = emptyingPools(sheets, catalogCard);
        if (emptying.isEmpty()) return;
        Map<String, Set<String>> boundByCaster = new HashMap<>();
        sheets.values().forEach(sheet -> {
            for (JsonNode effect : sheet.path("effects"))
                for (LinkedGrants.SourceBinding binding : LinkedGrants.sourceBindings(effect)) {
                    String key = boundPool(sheets, binding, pools, emptying);
                    if (key != null && emptying.contains(key)) boundByCaster.computeIfAbsent(binding.applier(), id -> new HashSet<>()).add(key);
                }
        });
        sheets.forEach((id, sheet) -> {
            for (String pool : emptying) {
                boolean held = declares(sheet.path("loadout"), pool);
                boolean vaulted = declares(sheet.path("vault"), pool);
                if (!held && (vaulted || boundByCaster.getOrDefault(id, Set.of()).contains(pool)) && sheet.path("resources").path(pool).asInt() > 0)
                    sheet.withObject("/resources").put(pool, 0);
            }
            JsonNode borrowing = CopycatCards.activeBorrowing(sheet);
            String borrowedName = borrowing == null ? null : borrowing.path("borrowedCard").path("card").path("name").asText();
            List<String> keys = new ArrayList<>();
            sheet.path("resources").fieldNames().forEachRemaining(keys::add);
            for (String key : keys) {
                String[] borrowed = borrowedPool(key);
                if (borrowed != null && emptying.contains(borrowed[1]) && !borrowed[0].equals(borrowedName)
                        && sheet.path("resources").path(key).asInt() > 0)
                    sheet.withObject("/resources").put(key, 0);
            }
        });
        sheets.values().forEach(sheet -> {
            if (!(sheet.path("effects") instanceof ArrayNode effects)) return;
            for (int i = effects.size() - 1; i >= 0; i--) {
                for (LinkedGrants.SourceBinding binding : LinkedGrants.sourceBindings(effects.get(i))) {
                    String key = boundPool(sheets, binding, pools, emptying);
                    if (key != null && sheets.get(binding.applier()).path("resources").path(key).asInt() <= 0) {
                        effects.remove(i);
                        break;
                    }
                }
            }
        });
    }
}
