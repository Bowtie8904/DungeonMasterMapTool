package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InvisibilityEffectsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ObjectNode caster(int tokens) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("loadout").addObject().put("name", "Invisibility");
        sheet.putObject("resources").put("invisibility", tokens);
        sheet.putArray("effects");
        return sheet;
    }

    private ObjectNode recipient(String source, String id) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putArray("loadout");
        sheet.putObject("resources").put("invisibility", 99);
        ObjectNode effect = sheet.putArray("effects").addObject().put("id", id).put("name", "Invisibility")
                .put("linkedTokenResource", "invisibility").put("sourceActorId", source)
                .put("sourceKey", "card:Invisibility");
        effect.putArray("rollOptions").addObject().put("id", "spend-token").put("roll", "action");
        return sheet;
    }

    private ObjectNode roll(String source) {
        return MAPPER.createObjectNode().put("kind", "duality").put("source", source);
    }

    @Test
    void castResetsRatherThanAddsAndVaultingOrZeroTokensCleansEveryRecipient() {
        ObjectNode first = caster(8), second = caster(2);
        ObjectNode recipient = recipient("first", "first-effect");
        recipient.withArray("effects").add(recipient("second", "second-effect").path("effects").get(0));
        Map<String, ObjectNode> sheets = Map.of("first", first, "second", second, "offline", recipient);
        InvisibilityEffects.prepareCast(first, 3);
        assertEquals(3, first.path("resources").path("invisibility").asInt());
        first.putArray("loadout");
        InvisibilityEffects.synchronize(sheets);
        assertEquals(0, first.path("resources").path("invisibility").asInt());
        assertEquals(1, recipient.path("effects").size());
        assertEquals("second", recipient.path("effects").get(0).path("sourceActorId").asText());
        InvisibilityEffects.prepareCast(second, -2);
        InvisibilityEffects.synchronize(sheets);
        assertTrue(recipient.path("effects").isEmpty());
    }

    @Test
    void savesCannotForgeRecipientsOrChangeAHostOwnedTokenLink() {
        ObjectNode previous = recipient("caster", "effect");
        InvisibilityEffects.validateSave(previous.deepCopy(), previous);
        ObjectNode changed = previous.deepCopy();
        ((ObjectNode) changed.path("effects").get(0)).put("sourceActorId", "another-caster");
        assertThrows(IllegalArgumentException.class, () -> InvisibilityEffects.validateSave(changed, previous));
        ObjectNode empty = previous.deepCopy();
        empty.putArray("effects");
        InvisibilityEffects.validateSave(empty, previous);
        assertThrows(IllegalArgumentException.class, () -> InvisibilityEffects.validateSave(previous, empty));
    }
}
