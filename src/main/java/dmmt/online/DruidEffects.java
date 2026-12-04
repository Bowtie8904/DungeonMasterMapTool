package dmmt.online;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Druid transformation state the host keeps. Task TX3c: the Elemental Aura: Earth grant is data (the aura effect's
 * {@code partyGrant}, given by {@link PartyGrants}); nothing here finds an effect by its name any more.
 */
final class DruidEffects {
    private DruidEffects() {}

    /**
     * A transformation form (task J1, {@code Effect.transformation}) ends at the last Hit Point, as the browser's
     * {@code syncEffectDependencies}. v1's {@code beastform} and {@code requiresEffect} fields are read by no live path (task M2c).
     */
    static void normalize(ObjectNode sheet) {
        if (!(sheet.path("effects") instanceof ArrayNode effects)) return;
        if (sheet.path("hp").path("slots").asInt() <= 0 || sheet.path("hp").path("on").asInt() < sheet.path("hp").path("slots").asInt()) return;
        for (int i = effects.size() - 1; i >= 0; i--)
            if (effects.get(i).path("transformation").isObject()) effects.remove(i);
    }
}
