package dmmt.online;

import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import static dmmt.testkit.Json.array;
import static dmmt.testkit.Json.obj;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The host check of a roll's used options: shape, known cost kinds, sizes; unknown fields are dropped. */
class UsedRollOptionsTest {
    @Test
    void copiesNamesCostsAndSourcesAndDropsUnknownFields() {
        ArrayNode used = UsedRollOptions.parse(obj("""
                {"usedOptions":[
                  {"name":"Heartseeker Arrow","costs":[{"kind":"item","amount":1,"left":2,"extra":true}],"extra":1},
                  {"name":"Patron's Pact","costs":[{"kind":"resource","amount":1,"label":"Favor"},{"kind":"stress","amount":1}]},
                  {"name":"Sharpshooter","costs":[],"rollSource":{"name":"Sharpshooter","text":"+2","source":"Experience"}}]}"""));
        assertEquals(array("""
                [{"name":"Heartseeker Arrow","costs":[{"kind":"item","amount":1,"left":2}]},
                 {"name":"Patron's Pact","costs":[{"kind":"resource","amount":1,"label":"Favor"},{"kind":"stress","amount":1}]},
                 {"name":"Sharpshooter","rollSource":{"name":"Sharpshooter","text":"+2","source":"Experience"}}]"""), used);
    }

    @Test
    void anAbsentOrEmptyListIsNone() {
        assertNull(UsedRollOptions.parse(obj("{}")));
        assertNull(UsedRollOptions.parse(obj("{\"usedOptions\":null}")));
        assertNull(UsedRollOptions.parse(obj("{\"usedOptions\":[]}")));
    }

    @Test
    void rejectsMalformedOptions() {
        for (String bad : new String[]{
                "{\"usedOptions\":{}}",
                "{\"usedOptions\":[\"Trick\"]}",
                "{\"usedOptions\":[{\"name\":\"\"}]}",
                "{\"usedOptions\":[{\"name\":\"" + "x".repeat(121) + "\"}]}",
                "{\"usedOptions\":[{\"name\":\"Trick\",\"costs\":[{\"kind\":\"gold\",\"amount\":1}]}]}",
                "{\"usedOptions\":[{\"name\":\"Trick\",\"costs\":[{\"kind\":\"hope\",\"amount\":0}]}]}",
                "{\"usedOptions\":[{\"name\":\"Trick\",\"costs\":[{\"kind\":\"hope\",\"amount\":1.5}]}]}",
                "{\"usedOptions\":[{\"name\":\"Trick\",\"costs\":[{\"kind\":\"item\",\"amount\":1}]}]}",
                "{\"usedOptions\":[{\"name\":\"Trick\",\"costs\":[{\"kind\":\"resource\",\"amount\":1}]}]}",
                "{\"usedOptions\":[{\"name\":\"Trick\",\"rollSource\":{\"name\":\"Trick\"}}]}"})
            assertThrows(IllegalArgumentException.class, () -> UsedRollOptions.parse(obj(bad)), bad);
        StringBuilder many = new StringBuilder("{\"usedOptions\":[");
        for (int i = 0; i <= UsedRollOptions.MAX_OPTIONS; i++) many.append(i == 0 ? "" : ",").append("{\"name\":\"T\"}");
        assertThrows(IllegalArgumentException.class, () -> UsedRollOptions.parse(obj(many + "]}")));
    }
}
