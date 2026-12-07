package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code borrowCard} batch operation. The batch checks its shape and its source and hands the borrowing to the caller
 * (which holds the campaign and the catalog); the host cases are in {@code OnlineServerFeaturesTest}.
 */
class AutomationBatchBorrowCardTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path FIXTURE = Path.of("src/test/resources/daggerheart/automation-v2/card-borrowing-batch.json");

    private static ObjectNode request() throws Exception {
        String text = Files.readString(FIXTURE).replace("ACTOR", "pc-1").replace("LENDER", "lender").replace("ROW", "c1");
        return (ObjectNode) TestBatches.labeled(MAPPER.readTree(text)).path("request");
    }

    private static Map<String, ObjectNode> sheets() throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree("""
                {"hope":{"on":6,"slots":6},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},"effects":[],"resources":{},"usage":{},
                 "vault":[],"loadout":[{"name":"Test Borrowing Card","instanceId":"c1","automation":{"rules":[
                  {"id":"limits","trigger":{"type":"passive"},"steps":[{"type":"counter","id":"source","max":1,"per":"longRest"}]}]}}]}
                """);
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        out.put("pc-1", sheet);
        return out;
    }

    private static AutomationBatch.Rejection rejected(ObjectNode request) throws Exception {
        return assertThrows(AutomationBatch.Rejection.class, () -> AutomationBatch.apply(request, "pc-1", sheets(), 0));
    }

    @Test
    void theOperationIsHandedToTheCallerAndTheBatchOwnOperationsApply() throws Exception {
        Map<String, ObjectNode> sheets = sheets();
        AutomationBatch.Result result = AutomationBatch.apply(request(), "pc-1", sheets, 0);
        assertEquals(java.util.List.of(new AutomationBatch.Borrowing("c1", "lender", "Test Lent Card", 3, 8)), result.borrowings());
        assertEquals(4, sheets.get("pc-1").path("hope").path("on").asInt());
        assertEquals(1, sheets.get("pc-1").path("automationState").path("sources").path("c1").path("counters").path("source").path("used").asInt());
        // Nothing is borrowed by the batch itself: the caller installs the card from its own sheets and catalog.
        assertTrue(!sheets.get("pc-1").path("loadout").get(0).has("borrowedCard"));
    }

    @Test
    void theOperationIsClosedBoundedAndSingle() throws Exception {
        ObjectNode extra = request();
        ((ObjectNode) extra.path("operations").get(0)).put("cost", 1);
        assertEquals(400, rejected(extra).status());
        for (String field : new String[]{"actor", "card", "level", "maxLevel"}) {
            ObjectNode missing = request();
            ((ObjectNode) missing.path("operations").get(0)).remove(field);
            assertEquals(400, rejected(missing).status(), field);
        }
        ObjectNode above = request();
        ((ObjectNode) above.path("operations").get(0)).put("level", 9);
        assertEquals(400, rejected(above).status());
        ObjectNode maximum = request();
        ((ObjectNode) maximum.path("operations").get(0)).put("maxLevel", 13);
        assertEquals(400, rejected(maximum).status());
        ObjectNode fractional = request();
        ((ObjectNode) fractional.path("operations").get(0)).put("level", 2.5);
        assertEquals(400, rejected(fractional).status());
        ObjectNode twice = request();
        JsonNode second = twice.path("operations").get(0).deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) twice.path("operations")).insert(1, second);
        assertEquals(400, rejected(twice).status());
    }

    @Test
    void aSourceMissingFromTheSnapshotOrNotACardCannotBorrow() throws Exception {
        ObjectNode unknown = request();
        ((ObjectNode) unknown.path("operations").get(0)).put("source", "c2");
        assertEquals(400, rejected(unknown).status());
        // A feature source (its row is not a loadout card) is refused.
        ObjectNode feature = request();
        ObjectNode snapshot = (ObjectNode) feature.path("sources").path("c1");
        snapshot.put("kind", "feature");
        assertEquals(400, rejected(feature).status());
    }
}
