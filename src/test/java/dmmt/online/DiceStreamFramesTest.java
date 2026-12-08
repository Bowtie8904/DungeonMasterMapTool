package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shape check of streamed dice frames ({@code diceFrames}) before the host hands them to the DM app. */
class DiceStreamFramesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static boolean valid(String die) throws Exception {
        return DiceThrowService.validFrames(MAPPER.readTree("{\"type\":\"diceFrames\",\"frames\":[{\"t\":8,\"d\":[" + die + "],\"i\":[]}]}"));
    }

    @Test
    void acceptsADieWithOrWithoutItsDualityGlowCode() throws Exception {
        assertTrue(valid("[\"t:0\",1,2,3,0,0,0,1,1]"));
        for (int glow = 1; glow <= 3; glow++) assertTrue(valid("[\"t:0\",1,2,3,0,0,0,1,1," + glow + "]"), "glow " + glow);
        for (String bad : new String[]{"0", "4", "1.5", "\"gold\""})
            assertFalse(valid("[\"t:0\",1,2,3,0,0,0,1,1," + bad + "]"), "glow " + bad);
        assertFalse(valid("[\"t:0\",1,2,3,0,0,0,1,1,1,1]"), "eleven entries");
    }
}
