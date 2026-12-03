package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

final class WarriorAutomation {
    private WarriorAutomation() {}

    /**
     * The label of the breakdown note naming the pool a contribution's dice belong to ({@code DICE_RESOURCE_NOTE} in surfaces.ts).
     * Task TX2a: a machine marker (protocol), not a configurable text.
     */
    static final String DICE_RESOURCE_NOTE = "Dice resource";

    static boolean resourceDice(JsonNode detail, String resource) {
        for (JsonNode note : detail.path("notes"))
            if (DICE_RESOURCE_NOTE.equals(note.path("label").asText()) && resource.equals(note.path("impact").asText())) return true;
        return false;
    }

    static boolean hasOnes(JsonNode roll, String resource) {
        for (JsonNode detail : roll.path("breakdown"))
            if (resourceDice(detail, resource))
                for (JsonNode die : detail.path("rolls")) if (die.asInt() == 1) return true;
        return false;
    }

}
 