package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The v2 Invisibility (the maintained card, its cast and recipient effect pinned in {@code z1-witch-linked.json}): the recipient's
 * effect binds the caster's pool, and the host ends the spell as v1's pass did when the caster no longer holds the card in the
 * loadout or its tokens are gone.
 */
class OffLoadoutPoolsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/z1-witch-linked.json");
    private static final Path DOMAIN_CARDS = Path.of("dmmap-daggerheart/domain-cards");
    private static final String COPIED_POOL = "Copycat/Invisibility/invisibility";

    /** The shipped domain card of that name (the maintained Invisibility declares its pool with emptiesOffLoadout), or null. */
    private static JsonNode shippedCard(String name) {
        try (var files = java.nio.file.Files.list(DOMAIN_CARDS)) {
            for (Path file : files.toList()) {
                JsonNode card = MAPPER.readTree(file.toFile());
                if (name.equals(card.path("name").asText())) return card;
            }
            return null;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static LinkedGrants.SourcePools pools() {
        return (sheet, sourceKey, pool) -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of()).sourcePool(sourceKey, pool);
    }

    /** The caster pc-1 with {@code tokens} on its card and the recipient pc-2 holding the cast's effect (and its mirror). */
    private static Map<String, ObjectNode> party(int tokens) throws Exception {
        for (JsonNode scenario : MAPPER.readTree(FIXTURE.toFile())) {
            if (!"spend the last Invisibility token".equals(scenario.path("name").asText())) continue;
            Map<String, ObjectNode> out = new LinkedHashMap<>();
            scenario.path("start").fields().forEachRemaining(entry -> out.put(entry.getKey(), (ObjectNode) entry.getValue().deepCopy()));
            out.get("pc-1").withObject("/resources").put("invisibility", tokens);
            out.get("pc-2").withObject("/resources").put("source:pc-1:invisibility", tokens);
            assertEquals("pc-1", out.get("pc-2").path("effects").get(0).path("sourceActorId").asText());
            return out;
        }
        throw new AssertionError("No Invisibility scenario");
    }

    private static void synchronize(Map<String, ObjectNode> sheets) {
        OffLoadoutPools.synchronize(sheets, pools(), OffLoadoutPoolsTest::shippedCard);
        LinkedGrants.mirrorSourcePools(sheets, pools());
    }

    @Test
    void aHeldCardWithTokensKeepsItsRecipient() throws Exception {
        Map<String, ObjectNode> sheets = party(3);
        synchronize(sheets);
        assertEquals(3, sheets.get("pc-1").path("resources").path("invisibility").asInt());
        assertEquals(1, sheets.get("pc-2").path("effects").size());
        assertEquals(3, sheets.get("pc-2").path("resources").path("source:pc-1:invisibility").asInt());
    }

    @Test
    void vaultingTheCardZeroesItsPoolAndEndsTheRecipientsEffect() throws Exception {
        Map<String, ObjectNode> sheets = party(3);
        ObjectNode caster = sheets.get("pc-1");
        caster.withArray("vault").add(caster.withArray("loadout").remove(0));
        synchronize(sheets);
        assertEquals(0, caster.path("resources").path("invisibility").asInt());
        assertTrue(sheets.get("pc-2").path("effects").isEmpty());
        assertFalse(sheets.get("pc-2").path("resources").has("source:pc-1:invisibility"));
    }

    @Test
    void aCardRemovedWhileItsEffectIsHeldZeroesItsPoolAndEndsTheEffect() throws Exception {
        Map<String, ObjectNode> sheets = party(2);
        sheets.get("pc-1").withArray("loadout").removeAll();
        synchronize(sheets);
        assertEquals(0, sheets.get("pc-1").path("resources").path("invisibility").asInt());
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
        assertEquals(3, sheets.get("pc-1").path("resources").path("invisibility").asInt());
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
        assertEquals(3, caster.path("resources").path("invisibility").asInt());

        Map<String, ObjectNode> renamed = party(3);
        caster = renamed.get("pc-1");
        card = (ObjectNode) caster.withArray("loadout").remove(0);
        card.put("name", "Vanish");
        caster.withArray("vault").add(card);
        OffLoadoutPools.synchronize(renamed, pools(), name -> null);
        assertEquals(0, caster.path("resources").path("invisibility").asInt());
    }
}
