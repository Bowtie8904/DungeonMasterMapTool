package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The Invisibility card's token pool. The v2 card keeps its tokens in its pool {@value #RESOURCE} (a Copycat copy under
 * {@value #COPIED_RESOURCE}); the recipient's effect binds that pool ({@code bindPool {actor: "source"}}) and lasts while it holds a
 * token, and the recipient's roll spends it through its mirror ({@link LinkedGrants#settleSourcePools}). The host's mirrors count a
 * vaulted card as held, so this pass ends the spell as v1 did: the pool of a card that is no longer in the caster's loadout (vaulted,
 * or gone while a recipient still holds its effect), and a Copycat copy's pool once Copycat no longer borrows the card, are zeroed,
 * and every effect bound to an emptied pool ends with it.
 */
final class InvisibilityEffects {
    static final String SOURCE_KEY = "card:Invisibility";
    static final String RESOURCE = "invisibility";
    static final String COPIED_SOURCE_KEY = "card:Copycat/Invisibility";
    static final String COPIED_RESOURCE = "Copycat/Invisibility/invisibility";

    private InvisibilityEffects() {}

    private static boolean activeSource(JsonNode sheet, String key) {
        if (sheet == null) return false;
        if (COPIED_SOURCE_KEY.equals(key)) {
            JsonNode copycat = CopycatCards.activeCard(sheet, "Copycat");
            return copycat != null && "Invisibility".equals(copycat.path("borrowedCard").path("card").path("name").asText());
        }
        if (!SOURCE_KEY.equals(key)) return false;
        for (JsonNode card : sheet.path("loadout"))
            if ("Invisibility".equals(card.path("name").asText())) return true;
        return false;
    }

    /** Where the caster keeps the pool an effect's source binding reads: one of the Invisibility pools, or null. */
    private static String boundPool(Map<String, ObjectNode> sheets, LinkedGrants.SourceBinding binding, LinkedGrants.SourcePools pools) {
        ObjectNode caster = sheets.get(binding.applier());
        if (caster == null) return null;
        String key = pools.locate(caster, binding.sourceKey(), binding.pool()).key();
        return RESOURCE.equals(key) || COPIED_RESOURCE.equals(key) ? key : null;
    }

    static void synchronize(Map<String, ObjectNode> sheets, LinkedGrants.SourcePools pools) {
        Set<String> casters = new HashSet<>();
        sheets.values().forEach(sheet -> {
            for (JsonNode effect : sheet.path("effects"))
                for (LinkedGrants.SourceBinding binding : LinkedGrants.sourceBindings(effect))
                    if (RESOURCE.equals(boundPool(sheets, binding, pools))) casters.add(binding.applier());
        });
        sheets.forEach((id, sheet) -> {
            boolean vaulted = false;
            for (JsonNode card : sheet.path("vault"))
                if ("Invisibility".equals(card.path("name").asText())) vaulted = true;
            if (!activeSource(sheet, SOURCE_KEY) && (vaulted || casters.contains(id)) && sheet.path("resources").path(RESOURCE).asInt() > 0)
                sheet.withObject("/resources").put(RESOURCE, 0);
            if (!activeSource(sheet, COPIED_SOURCE_KEY) && sheet.path("resources").path(COPIED_RESOURCE).asInt() > 0)
                sheet.withObject("/resources").put(COPIED_RESOURCE, 0);
        });
        sheets.values().forEach(sheet -> {
            if (!(sheet.path("effects") instanceof ArrayNode effects)) return;
            for (int i = effects.size() - 1; i >= 0; i--) {
                for (LinkedGrants.SourceBinding binding : LinkedGrants.sourceBindings(effects.get(i))) {
                    String key = boundPool(sheets, binding, pools);
                    if (key != null && sheets.get(binding.applier()).path("resources").path(key).asInt() <= 0) {
                        effects.remove(i);
                        break;
                    }
                }
            }
        });
    }
}
