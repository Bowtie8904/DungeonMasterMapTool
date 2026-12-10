package dmmt.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ApplyDamageSelectionTest {
    @Test
    void theRequestCarriesTheTokensSelectedOnTheMap() throws Exception {
        String request = "{\"id\":1,\"ts\":1000,\"roller\":\"Kael\",\"damage\":14,\"type\":\"physical\"}";
        var parsed = new ObjectMapper().readTree(OnlinePlayController.withSelectedTokens(request, List.of("t1", "t2")));
        assertEquals("[\"t1\",\"t2\"]", parsed.path("selected").toString());
        assertEquals(14, parsed.path("damage").asInt());
        assertEquals("[]", new ObjectMapper().readTree(OnlinePlayController.withSelectedTokens(request, List.of())).path("selected").toString());
        assertEquals("not json", OnlinePlayController.withSelectedTokens("not json", List.of("t1")));
    }
}
