package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;

import static dmmt.testkit.Json.array;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** A roll's used options reach its card in chat (and the chat history) as checked; a malformed list refuses the roll. */
class OnlineServerUsedOptionsTest extends OnlineServerTestBase {
    @Test
    void aPostedRollCarriesItsCheckedUsedOptions() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("expression", "1d12+1d12+2").put("kind", "duality");
            input.set("usedOptions", array("""
                    [{"name":"Heartseeker Arrow","costs":[{"kind":"item","amount":1,"left":2}],
                      "rollSource":{"name":"Heartseeker Arrow","text":"Doubled Proficiency","source":"Consumable"}},
                     {"name":"Sharpshooter","costs":[{"kind":"hope","amount":1}]}]"""));
            ws.sendText(input.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            assertEquals(input.path("usedOptions"), roll.path("usedOptions"));

            input.set("usedOptions", array("[{\"name\":\"Trick\",\"costs\":[{\"kind\":\"gold\",\"amount\":1}]}]"));
            ws.sendText(input.toString(), true).join();
            assertFalse(inbox.next("error").path("message").asText().isBlank());

            input.remove("usedOptions");
            ws.sendText(input.toString(), true).join();
            assertFalse(inbox.next("roll").has("usedOptions"));
        } finally { ws.abort(); }
    }
}
