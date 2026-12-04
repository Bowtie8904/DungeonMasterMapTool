package dmmt.online.automation;

import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static dmmt.testkit.Json.array;
import static dmmt.testkit.Json.obj;

/** Task N2: the host reads an optional (clearable) number state as an optional value, as runtime.ts does. */
class OptionalStateTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final HostActor.Stats STATS = new HostActor.Stats() {
        @Override public double proficiency() { return 1; }
        @Override public double spellcast() { return 0; }
        @Override public double evasion() { return 10; }
        @Override public double armorScore() { return 0; }
        @Override public double majorThreshold() { return 0; }
        @Override public double severeThreshold() { return 0; }
        @Override public double trait(String name) { return 0; }
    };

    private static ObjectNode sheet(String saved) {
        ObjectNode sheet = Sheets.character().name("Hero").build();
        sheet.set("features", array("""
                [{"name": "Mark", "instanceId": "feat-1", "automation": {"rules": [
                   {"id": "state", "trigger": {"type": "passive"}, "steps": [{"type": "state", "id": "mark", "valueType": "number", "optional": true}]},
                   {"id": "bonus", "trigger": {"type": "passive"}, "steps": [{"type": "modify", "stat": "proficiency",
                     "value": {"expr": "present(state.mark) ? coalesce(state.mark, 0) : 5"}}]}]}}]"""));
        sheet.set("automationState", obj("{\"version\": 1, \"sources\": {\"feat-1\": {\"source\": {\"kind\": \"feature\", \"name\": \"Mark\"}"
                + saved + "}}}"));
        return sheet;
    }

    @Test
    void anAbsentOptionalStateIsAbsentAndASavedOneIsPresent() throws Exception {
        assertEquals(5, new PassiveStatFold(sheet(""), 0, Set.of(), STATS).total(List.of("proficiency")));
        assertEquals(2, new PassiveStatFold(sheet(", \"state\": {\"mark\": 2}"), 0, Set.of(), STATS).total(List.of("proficiency")));
    }
}
