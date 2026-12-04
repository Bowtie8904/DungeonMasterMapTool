package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Test helper (task TX2b): the host batch requires its {@code label} (the rule's, which the browser's commit request always carries,
 * buildRequestBatch). Fixtures written from the browser runtime's bare batches (buildBatch without a label) get the label the host
 * used to default to, the source's name, so they keep testing what they test.
 */
final class TestBatches {
    private TestBatches() {
    }

    /** {@code fixture} (changed in place) with every batch request in it labelled by its source's name when it has no label. */
    static JsonNode labeled(JsonNode fixture) {
        if (fixture instanceof ObjectNode object && object.path("version").isInt() && object.path("operations").isArray()
                && object.has("actorId") && !object.has("label") && object.path("source").path("name").isTextual())
            object.put("label", object.path("source").path("name").asText());
        if (fixture != null && fixture.isContainerNode()) for (JsonNode child : fixture) labeled(child);
        return fixture;
    }
}
