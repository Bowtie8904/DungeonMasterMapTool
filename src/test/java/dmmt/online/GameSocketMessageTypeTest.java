package dmmt.online;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GameSocketMessageTypeTest {
    @Test
    void namesTheTypeAndACommandsKind() {
        assertEquals("roll", GameSocket.messageType("{\"type\":\"roll\",\"expression\":\"2d12\"}"));
        assertEquals("command moveToken", GameSocket.messageType("{\"type\":\"command\",\"cmdId\":\"a-1\",\"kind\":\"moveToken\"}"));
    }

    @Test
    void marksAMissingOrOverlongFieldWithAQuestionMark() {
        assertEquals("?", GameSocket.messageType("{\"id\":3}"));
        assertEquals("?", GameSocket.messageType("{\"type\":\"" + "x".repeat(40) + "\"}"));
        assertEquals("command ?", GameSocket.messageType("{\"type\":\"command\"}"));
    }
}
