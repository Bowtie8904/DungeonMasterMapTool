package dmmt.online;

import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * G3c: a claim batch may also mark hp, stress or armor and gain hope of the inviting character (Share the Burden). The claimant
 * stages those changes from the invitation's snapshot, so the host applies them to the inviting character's live sheet: a stale
 * {@code before} does not conflict, a mark that no longer fits is refused, and Hope is capped by its track.
 */
class AutomationBatchG3cTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode json(String text) {
        try { return (ObjectNode) MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static final String RULES = """
            [{"id":"use","label":"Share","trigger":{"type":"action"},"invite":{"rules":["move"]},"steps":[]},
             {"id":"move","label":"Transfer","trigger":{"type":"claim"},"steps":[
               {"type":"change","operation":"clear","resource":{"track":"stress"},"amount":1},
               {"type":"change","operation":"mark","resource":{"track":"stress"},"amount":1,"target":{"expr":"event.claim.source"}},
               {"type":"change","operation":"gain","resource":{"track":"hope"},"amount":1,"target":{"expr":"event.claim.source"}}]}]""";

    private static SourceAutomation.V2 rules() {
        return SourceAutomation.of(TestTexts.filled(json("{\"rules\":" + RULES + "}"), "Share")).v2("domain-cards", "Share");
    }

    private static ObjectNode sheet(int stress, int hope) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("stress").put("on", stress).put("slots", 6);
        sheet.putObject("hope").put("on", hope).put("slots", 6);
        sheet.putObject("hp").put("on", 0).put("slots", 6);
        sheet.putObject("armorTrack").put("on", 0).put("slots", 6);
        sheet.putArray("effects");
        return sheet;
    }

    private static Map<String, ObjectNode> sheets(int casterStress, int casterHope) {
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        sheets.put("ally", sheet(3, 2));
        sheets.put("caster", sheet(casterStress, casterHope));
        return sheets;
    }

    private static String change(String actor, String track, String operation, int amount, int before, int after) {
        return "{\"type\":\"change\",\"resource\":{\"resource\":{\"actor\":\"" + actor + "\",\"track\":\"" + track + "\"}},\"operation\":\""
                + operation + "\",\"requested\":" + amount + ",\"amount\":" + amount + ",\"before\":" + before + ",\"after\":" + after + "}";
    }

    private static ObjectNode claim(String... operations) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "ally").put("rule", "move").put("label", "Transfer");
        request.putObject("source").put("key", "c1").put("name", "Share");
        request.putObject("sources").putObject("c1").putNull("expected").put("kind", "card").put("name", "Share");
        for (String op : operations) request.withArray("operations").add(json(op));
        request.putObject("claim").put("benefit", "move").putObject("message").put("id", 1).put("ts", 2);
        return request;
    }

    private static void apply(ObjectNode request, Map<String, ObjectNode> sheets) {
        AutomationBatch.apply(request, "ally", sheets, 0, null, Set.of(), (card, spell) -> false, null,
                new AutomationBatch.Claim("caster", rules(), "card", "Share"));
    }

    private static final String[] TRANSFER = {change("ally", "stress", "clear", 2, 3, 1), change("caster", "stress", "mark", 2, 4, 6),
            change("caster", "hope", "gain", 2, 1, 3)};

    @Test
    void aClaimMarksAndRewardsTheInvitingCharactersLiveSheet() {
        Map<String, ObjectNode> sheets = sheets(4, 1);
        apply(claim(TRANSFER), sheets);
        assertEquals(1, sheets.get("ally").path("stress").path("on").asInt());
        assertEquals(6, sheets.get("caster").path("stress").path("on").asInt());
        assertEquals(3, sheets.get("caster").path("hope").path("on").asInt());
    }

    @Test
    void theClaimantStagedItFromTheInvitationSoAStaleSnapshotStillAppliesToTheLiveSheet() {
        // The caster marked 1 Stress and spent 1 Hope since the report: the live values decide, as v1's claim reads the caster's sheet.
        Map<String, ObjectNode> sheets = sheets(3, 0);
        apply(claim(TRANSFER), sheets);
        assertEquals(5, sheets.get("caster").path("stress").path("on").asInt());
        assertEquals(2, sheets.get("caster").path("hope").path("on").asInt());
    }

    @Test
    void hopeIsCappedByItsTrackAndAMarkThatNoLongerFitsIsRefused() {
        Map<String, ObjectNode> capped = sheets(4, 5);
        apply(claim(TRANSFER), capped);
        assertEquals(6, capped.get("caster").path("hope").path("on").asInt());
        // v1 refuses an amount above the caster's free Stress slots; the claimant has paid for all of it, so nothing is capped.
        Map<String, ObjectNode> full = sheets(5, 1);
        AutomationBatch.Rejection refused = assertThrows(AutomationBatch.Rejection.class, () -> apply(claim(TRANSFER), full));
        assertEquals(409, refused.status());
    }

    @Test
    void onlyMarksAndGainsOfTheInvitingCharactersCoreTracksAreAuthorized() {
        for (String op : new String[]{
                change("caster", "stress", "clear", 1, 4, 3),
                change("caster", "hope", "set", 1, 1, 1),
                change("caster", "scars", "mark", 1, 0, 1),
                change("caster", "gold", "gain", 1, 0, 1),
                change("third", "stress", "mark", 1, 0, 1),
                "{\"type\":\"spend\",\"resource\":{\"resource\":{\"actor\":\"caster\",\"track\":\"hope\"}},\"amount\":1,\"before\":1,\"after\":0}",
                "{\"type\":\"change\",\"resource\":{\"resource\":{\"actor\":\"caster\",\"pool\":\"favor\"}},\"operation\":\"gain\",\"requested\":1,\"amount\":1,\"before\":0,\"after\":1}"}) {
            Map<String, ObjectNode> sheets = sheets(4, 1);
            sheets.put("third", sheet(0, 0));
            assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> apply(claim(op), sheets), op).status(), op);
        }
        // Only the character that posted the report is the inviting one: a claim naming another character's tracks is refused.
        Map<String, ObjectNode> other = sheets(4, 1);
        assertEquals(403, assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(claim(TRANSFER), "ally", other, 0, null,
                Set.of(), (card, spell) -> false, null, new AutomationBatch.Claim("third", rules(), "card", "Share"))).status());
        assertEquals(4, other.get("caster").path("stress").path("on").asInt());
    }
}
