package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The campaign's effect presets file: reading, checking, keeping broken entries and writing. */
class EffectPresetsTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode definition(String name) {
        ObjectNode definition = mapper.createObjectNode().put("name", name).put("kind", "buff").put("until", "scene");
        definition.putArray("parts").addObject().put("type", "stat").put("target", "evasion").put("value", 1);
        return definition;
    }

    @Test
    void aMissingFileHasNoPresets(@TempDir Path dir) {
        EffectPresets.Loaded loaded = EffectPresets.read(dir.resolve(EffectPresets.FILE));
        assertTrue(loaded.presets().isEmpty());
        assertNull(loaded.problem());
    }

    @Test
    void aBrokenEntryIsListedWithItsProblemAndTheOthersLoad() {
        String text = """
                {"presets": [
                  {"id": "ward", "name": "Ward", "kind": "buff", "until": "scene",
                   "parts": [{"type": "stat", "target": "evasion", "value": 1}]},
                  {"name": "Bad Dice", "kind": "debuff", "parts": [{"type": "roll", "target": "attack", "value": 0, "dice": "1d999"}]}
                ]}""";
        EffectPresets.Loaded loaded = EffectPresets.parse(text);
        assertNull(loaded.problem());
        assertEquals(2, loaded.presets().size());
        assertTrue(loaded.presets().get(0).valid());
        assertEquals("ward", loaded.presets().get(0).id());
        EffectPresets.Preset broken = loaded.presets().get(1);
        assertFalse(broken.valid());
        assertNotNull(broken.problem());
        assertEquals("bad-dice", broken.id());
        assertEquals("debuff", broken.kind());
    }

    @Test
    void unreadableJsonOrAMissingListIsAFileProblem() {
        assertNotNull(EffectPresets.parse("{not json").problem());
        assertNotNull(EffectPresets.parse("{\"list\": []}").problem());
    }

    @Test
    void idsUsedTwiceAreMadeUnique() {
        String entry = "{\"id\": \"same\", \"name\": \"Same\", \"kind\": \"buff\", \"parts\": [{\"type\": \"narrative\", \"text\": \"x\"}]}";
        EffectPresets.Loaded loaded = EffectPresets.parse("{\"presets\": [" + entry + "," + entry + "]}");
        assertEquals(List.of("same", "same-2"), loaded.presets().stream().map(EffectPresets.Preset::id).toList());
    }

    @Test
    void aNewPresetGetsAnIdFromItsNameAndAnInvalidOneThrows() {
        EffectPresets.Preset first = EffectPresets.create(null, definition("Stone Skin!"), List.of());
        assertEquals("stone-skin", first.id());
        EffectPresets.Preset second = EffectPresets.create(null, definition("Stone skin"), List.of(first));
        assertEquals("stone-skin-2", second.id());
        EffectPresets.Preset edited = EffectPresets.create("stone-skin", definition("Stone Skin"), List.of(first, second));
        assertEquals("stone-skin", edited.id());
        ObjectNode invalid = definition("Nothing");
        invalid.putArray("parts");
        assertThrows(IllegalArgumentException.class, () -> EffectPresets.create(null, invalid, List.of()));
    }

    @Test
    void writingKeepsBrokenEntriesAsTheyWereRead(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("campaign").resolve(EffectPresets.FILE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"presets\": [{\"id\": \"odd\", \"name\": \"Odd\", \"kind\": \"buff\", \"until\": \"forever\", \"parts\": []}]}");
        EffectPresets.Loaded loaded = EffectPresets.read(file);
        List<EffectPresets.Preset> list = new java.util.ArrayList<>(loaded.presets());
        list.add(EffectPresets.create(null, definition("Ward"), list));
        EffectPresets.write(file, list);

        EffectPresets.Loaded again = EffectPresets.read(file);
        assertEquals(2, again.presets().size());
        assertEquals("forever", again.presets().get(0).entry().path("until").asText());
        assertFalse(again.presets().get(0).valid());
        assertTrue(again.presets().get(1).valid());
        assertEquals(1, mapper.readTree(file.toFile()).path("version").asInt());
        assertFalse(again.presets().get(1).definition().has("id"));
        assertNotNull(DmCustomEffects.create(again.presets().get(1).definition()));
    }
}
