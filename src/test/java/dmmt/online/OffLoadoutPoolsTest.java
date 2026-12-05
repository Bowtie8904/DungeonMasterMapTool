package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A card whose pool empties off the loadout (Test Vanishing, {@link LinkedPoolScenarios}): the recipient's effect binds the
 * caster's pool, and the host ends the spell when the caster no longer holds the card in the loadout or its tokens are gone.
 */
class OffLoadoutPoolsTest {
    private static final String NAME = LinkedPoolScenarios.VANISHING.path("name").asText();
    private static final String POOL = LinkedPoolScenarios.VANISHING_POOL;
    private static final String MIRROR = "source:pc-1:" + POOL;
    private static final String COPIED_POOL = "Copycat/" + NAME + "/" + POOL;

    /**
     * The catalog card of that name, or null: the test card the caster holds (its pool declared with emptiesOffLoadout), standing
     * in for the catalog the host looks a borrowed card up in.
     */
    private static JsonNode shippedCard(String name) {
        return NAME.equals(name) ? BatchRequests.row(LinkedPoolScenarios.VANISHING, "card-1") : null;
    }

    private static LinkedGrants.SourcePools pools() {
        return (sheet, sourceKey, pool) -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of()).sourcePool(sourceKey, pool);
    }

    /** The caster pc-1 with {@code tokens} on its card and the recipient pc-2 holding the cast's effect (and its mirror). */
    private static Map<String, ObjectNode> party(int tokens) throws Exception {
        Map<String, ObjectNode> out = LinkedPoolScenarios.spendLastVanishingToken().sheets();
        out.get("pc-1").withObject("/resources").put(POOL, tokens);
        out.get("pc-2").withObject("/resources").put(MIRROR, tokens);
        assertEquals("pc-1", out.get("pc-2").path("effects").get(0).path("sourceActorId").asText());
        return out;
    }

    private static void synchronize(Map<String, ObjectNode> sheets) {
        OffLoadoutPools.synchronize(sheets, pools(), OffLoadoutPoolsTest::shippedCard);
        LinkedGrants.mirrorSourcePools(sheets, pools());
    }

    @Test
    void aHeldCardWithTokensKeepsItsRecipient() throws Exception {
        Map<String, ObjectNode> sheets = party(3);
        synchronize(sheets);
        assertEquals(3, sheets.get("pc-1").path("resources").path(POOL).asInt());
        assertEquals(1, sheets.get("pc-2").path("effects").size());
        assertEquals(3, sheets.get("pc-2").path("resources").path(MIRROR).asInt());
    }

    @Test
    void vaultingTheCardZeroesItsPoolAndEndsTheRecipientsEffect() throws Exception {
        Map<String, ObjectNode> sheets = party(3);
        ObjectNode caster = sheets.get("pc-1");
        caster.withArray("vault").add(caster.withArray("loadout").remove(0));
        synchronize(sheets);
        assertEquals(0, caster.path("resources").path(POOL).asInt());
        assertTrue(sheets.get("pc-2").path("effects").isEmpty());
        assertFalse(sheets.get("pc-2").path("resources").has(MIRROR));
    }

    @Test
    void aCardRemovedWhileItsEffectIsHeldZeroesItsPoolAndEndsTheEffect() throws Exception {
        Map<String, ObjectNode> sheets = party(2);
        sheets.get("pc-1").withArray("loadout").removeAll();
        synchronize(sheets);
        assertEquals(0, sheets.get("pc-1").path("resources").path(POOL).asInt());
        assertTrue(sheets.get("pc-2").path("effects").isEmpty());
    }

    @Test
    void anEmptyPoolEndsTheEffectAndADisabledCastersEffectIsKept() throws Exception {
        Map<String, ObjectNode> sheets = party(0);
        synchronize(sheets);
        assertTrue(sheets.get("pc-2").path("effects").isEmpty());
        Map<String, ObjectNode> withoutCaster = party(0);
        withoutCaster.remove("pc-1");
        OffLoadoutPools.synchronize(withoutCaster, pools(), OffLoadoutPoolsTest::shippedCard);
        assertEquals(1, withoutCaster.get("pc-2").path("effects").size());
    }

    @Test
    void aCopiedPoolIsZeroedOnceCopycatNoLongerBorrowsTheCard() throws Exception {
        Map<String, ObjectNode> sheets = party(3);
        sheets.get("pc-1").withObject("/resources").put(COPIED_POOL, 2);
        synchronize(sheets);
        assertEquals(0, sheets.get("pc-1").path("resources").path(COPIED_POOL).asInt());
        assertEquals(3, sheets.get("pc-1").path("resources").path(POOL).asInt());
    }

    /** The behaviour follows the resource's emptiesOffLoadout, not the card's name. */
    @Test
    void onlyAPoolDeclaredToEmptyOffTheLoadoutIsEmptied() throws Exception {
        Map<String, ObjectNode> plain = party(3);
        ObjectNode caster = plain.get("pc-1");
        ObjectNode card = (ObjectNode) caster.withArray("loadout").remove(0);
        ObjectNode declaration = (ObjectNode) card.path("automation").path("rules").get(0).path("steps").get(0);
        assertEquals("resource", declaration.path("type").asText());
        assertTrue(declaration.path("emptiesOffLoadout").asBoolean());
        declaration.remove("emptiesOffLoadout");
        caster.withArray("vault").add(card);
        OffLoadoutPools.synchronize(plain, pools(), name -> null);
        assertEquals(3, caster.path("resources").path(POOL).asInt());

        Map<String, ObjectNode> renamed = party(3);
        caster = renamed.get("pc-1");
        card = (ObjectNode) caster.withArray("loadout").remove(0);
        card.put("name", "Test Renamed Card");
        caster.withArray("vault").add(card);
        OffLoadoutPools.synchronize(renamed, pools(), name -> null);
        assertEquals(0, caster.path("resources").path(POOL).asInt());
    }
}
