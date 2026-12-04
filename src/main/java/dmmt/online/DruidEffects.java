package dmmt.online;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Druid transformation state the host keeps. The Elemental Aura: Earth grant is data (the aura effect's
 * {@code partyGrant}, given by {@link PartyGrants}); nothing here finds an effect by its name.
 */
final class DruidEffects {
    private DruidEffects() {}

    /**
     * A transformation form ({@code Effect.transformation}) ends at the last Hit Point, as the browser's
     * {@code syncEffectDependencies}.
     */
    static void normalize(ObjectNode sheet) {
        if (!(sheet.path("effects") instanceof ArrayNode effects)) return;
        if (SheetTrack.HP.slots(sheet) <= 0 || SheetTrack.HP.marked(sheet) < SheetTrack.HP.slots(sheet)) return;
        for (int i = effects.size() - 1; i >= 0; i--)
            if (effects.get(i).path("transformation").isObject()) effects.remove(i);
    }
}
