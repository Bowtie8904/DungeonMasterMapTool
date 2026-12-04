package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * "I Am The Weapon" after the data migration: the host's Evasion of a migrated character equals the browser's, whether the sheet
 * was just written by the migration (the converted v1 buff still gives the +1) or saved by the browser with the display-only
 * generated-weapon buff (the v2 step gives it; the buff adds nothing).
 * The cases come from {@code i-am-the-weapon-host.json}, written by {@code web/src/automation-v2/i-am-the-weapon.test.ts} from a
 * copy of an affected character; that test fails when the fixture is stale.
 */
class IAmTheWeaponHostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void hostEvasionOfTheMigratedCharacterEqualsTheBrowsers() throws IOException {
        JsonNode fixture;
        try (InputStream in = IAmTheWeaponHostTest.class.getResourceAsStream("/daggerheart/automation-v2/i-am-the-weapon-host.json")) {
            fixture = MAPPER.readTree(in);
        }
        int seen = 0;
        for (JsonNode item : fixture.get("cases")) {
            String name = item.get("name").asText();
            assertEquals(item.get("evasion").asDouble(), CharacterSheetRules.browserRules(item.get("sheet"), 0, Set.of()).evasion(), name);
            seen++;
        }
        assertEquals(3, seen);
    }
}
