package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BoneValorRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void recoveryRejectsMultipleLongRestMovesAndForgedGrants() throws Exception {
        ObjectNode before = (ObjectNode) JSON.readTree("""
                {"className":"Guardian","shortRests":0,"hp":{"on":4,"slots":6},
                  "effects":[{"id":"grant","name":"Recovery","consumeLongRestMove":true}]}
                """);
        ObjectNode request = (ObjectNode) JSON.readTree("""
                {"kind":"short","picks":[{"move":"tend-all"},{"move":"stress-all"}]}
                """);
        assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateRest(before, before.deepCopy(), request));
        before.putArray("effects");
        request.withArray("picks").remove(1);
        assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateRest(before, before.deepCopy(), request));
    }

    /** The same downtime move may be chosen twice in one rest, including Prepare alone and with others. */
    @Test
    void theSameDowntimeMoveMayBeChosenTwice() throws Exception {
        ObjectNode before = (ObjectNode) JSON.readTree("""
                {"className":"Guardian","shortRestsInRow":0,"hp":{"on":4,"slots":6},"stress":{"on":3,"slots":6},
                 "armorTrack":{"on":0,"slots":3},"hope":{"on":2,"slots":6}}
                """);
        ObjectNode shortNext = before.deepCopy().put("shortRestsInRow", 1);
        assertDoesNotThrow(() -> BoneValorRules.validateRest(before, shortNext, JSON.readTree("""
                {"kind":"short","picks":[{"move":"stress"},{"move":"stress"}]}
                """)));
        ObjectNode prepared = shortNext.deepCopy();
        prepared.withObject("/hope").put("on", 5);
        assertDoesNotThrow(() -> BoneValorRules.validateRest(before, prepared, JSON.readTree("""
                {"kind":"short","picks":[{"move":"prepare"},{"move":"prepare-group"}]}
                """)));
        ObjectNode longNext = before.deepCopy().put("shortRestsInRow", 0);
        assertDoesNotThrow(() -> BoneValorRules.validateRest(before, longNext, JSON.readTree("""
                {"kind":"long","picks":[{"move":"tend-all"},{"move":"tend-all","ally":"other-actor"}]}
                """)));
    }

    /** A v2 source's passive restConfig longMovesInShort allows one long-rest move in a short rest, as v1's rest field. */
    @Test
    void longMovesInShortAllowsOneLongRestMove() throws Exception {
        // A v1 rest.longMovesInShort is not read; the v2 restConfig is.
        assertFalse(BoneValorRules.longMovesInShort(JSON.readTree("{\"rest\":{\"longMovesInShort\":true}}")));
        for (String automation : List.of(
                "{\"rules\":[{\"id\":\"rest-config\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"restConfig\",\"longMovesInShort\":true}]}]}")) {
            ObjectNode before = (ObjectNode) JSON.readTree("""
                    {"className":"Guardian","shortRestsInRow":0,"hp":{"on":4,"slots":6},"stress":{"on":0,"slots":6},
                     "armorTrack":{"on":0,"slots":3},"hope":{"on":2,"slots":6},"heritage":[{"name":"Efficient","automation":%s}]}
                    """.formatted(automation));
            ObjectNode next = before.deepCopy().put("shortRestsInRow", 1);
            ObjectNode request = (ObjectNode) JSON.readTree("""
                    {"kind":"short","picks":[{"move":"tend-all"}]}
                    """);
            assertDoesNotThrow(() -> BoneValorRules.validateRest(before, next, request), automation);
            request.withArray("picks").addObject().put("move", "stress-all");
            assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateRest(before, next, request), automation);
        }
        // A conditional passive rule's restConfig is not read (only an unconditional passive declaration holds for every rest).
        ObjectNode conditional = (ObjectNode) JSON.readTree("""
                {"rules":[{"id":"rest-config","trigger":{"type":"passive"},"condition":{"expr":"true"},"steps":[{"type":"restConfig","longMovesInShort":true}]}]}
                """);
        assertFalse(BoneValorRules.longMovesInShort(conditional));
    }

    /** A rest whose own v2 rules (or Overflowing armor) gain Hope is not bounded by Prepare's gain; other rests still are. */
    @Test
    void aRestRuleThatGainsHopeLiftsThePrepareBound() throws Exception {
        String gain = "{\"rules\":[{\"id\":\"rest-b\",\"label\":\"B\",\"trigger\":{\"type\":\"event\",\"event\":\"rest.completed\",\"activation\":\"optional\"},"
                + "\"steps\":[{\"type\":\"change\",\"resource\":{\"track\":\"hope\"},\"operation\":\"gain\",\"amount\":1}]}]}";
        String ally = "{\"rules\":[{\"id\":\"rest-b\",\"label\":\"B\",\"trigger\":{\"type\":\"event\",\"event\":\"rest.completed\",\"activation\":\"optional\"},"
                + "\"steps\":[{\"type\":\"change\",\"resource\":{\"track\":\"hope\"},\"operation\":\"gain\",\"amount\":1,\"target\":{\"expr\":\"locals.ally\"}}]}]}";
        // A v1 armor's overflowHope is not read, so it lifts nothing.
        String overflow = "{\"overflowHope\":1}";
        for (String[] item : new String[][] {{gain, "heritage", "true"}, {ally, "heritage", "false"}, {overflow, "armor", "false"}, {"{}", "heritage", "false"}}) {
            ObjectNode before = (ObjectNode) JSON.readTree("""
                    {"className":"Guardian","shortRestsInRow":0,"hp":{"on":4,"slots":6},"stress":{"on":0,"slots":6},
                     "armorTrack":{"on":0,"slots":3},"hope":{"on":2,"slots":6}}
                    """);
            if (item[1].equals("armor")) before.putObject("activeArmor").put("name", "Plate").set("automation", JSON.readTree(item[0]));
            else before.putArray("heritage").addObject().put("name", "Source").set("automation", JSON.readTree(item[0]));
            ObjectNode next = before.deepCopy().put("shortRestsInRow", 1);
            next.withObject("/hope").put("on", 3);
            ObjectNode request = (ObjectNode) JSON.readTree("{\"kind\":\"short\",\"picks\":[]}");
            assertEquals(Boolean.parseBoolean(item[2]), BoneValorRules.restGrantsHope(before), item[0]);
            if (Boolean.parseBoolean(item[2])) assertDoesNotThrow(() -> BoneValorRules.validateRest(before, next, request), item[0]);
            else assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateRest(before, next, request), item[0]);
        }
    }

    @Test
    void incomingDamagePreservesBondedRescueOfTheLastHitPoint() throws Exception {
        ObjectNode before = (ObjectNode) JSON.readTree("""
                {"hp":{"on":5,"slots":6},"stress":{"on":2,"slots":6},
                 "hope":{"on":3,"slots":6},"armorTrack":{"on":0,"slots":3},
                 "features":[{"name":"Companion","automation":{"rules":[{"id":"companion","trigger":{"type":"passive"},
                   "steps":[{"type":"companion","options":[{"id":"bonded","name":"Bonded","rescue":true}]}]}]}}],
                 "companion":{"training":[{"id":"bonded"}],"stress":{"on":0,"slots":3}}}
                """);
        ObjectNode next = before.deepCopy();
        next.withObject("/companion").put("bondedAttempted", true).put("unavailable", true);
        next.withObject("/companion/stress").put("on", 3);
        assertDoesNotThrow(() -> BoneValorRules.validateDamage(before, next, 1));
        next.withObject("/hp").put("on", 4);
        assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateDamage(before, next, 1));
    }

    @Test
    void sheetSavesCannotForgeDeathrunCountersButMayManuallyRemoveTheBuff() throws Exception {
        ObjectNode before = (ObjectNode) JSON.readTree("""
                {"effects":[{"id":"run","name":"Deathrun","deathrun":true,"counter":{"value":1}}]}
                """);
        ObjectNode next = before.deepCopy();
        BoneValorRules.validateSave(before, next);
        ((ObjectNode) next.path("effects").path(0).path("counter")).put("value", 0);
        assertThrows(IllegalArgumentException.class, () -> BoneValorRules.validateSave(before, next));
        next.putArray("effects");
        BoneValorRules.validateSave(before, next);
    }
}
