package dmmt.online.automation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

    private static ObjectNode sheet(String saved) throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"name": "Hero", "level": 1, "hp": {"slots": 6, "on": 0}, "stress": {"slots": 6, "on": 0}, "hope": {"slots": 6, "on": 2},
                 "armorTrack": {"slots": 0, "on": 0}, "proficiency": {"on": 1}, "traits": [], "heritage": [], "loadout": [], "vault": [],
                 "inventory": [], "effects": [],
                 "features": [{"name": "Mark", "instanceId": "feat-1", "automation": {"rules": [
                   {"id": "state", "trigger": {"type": "passive"}, "steps": [{"type": "state", "id": "mark", "valueType": "number", "optional": true}]},
                   {"id": "bonus", "trigger": {"type": "passive"}, "steps": [{"type": "modify", "stat": "proficiency",
                     "value": {"expr": "present(state.mark) ? coalesce(state.mark, 0) : 5"}}]}]}}],
                 "automationState": {"version": 1, "sources": {"feat-1": {"source": {"kind": "feature", "name": "Mark"}""" + saved + "}}}}");
    }

    @Test
    void anAbsentOptionalStateIsAbsentAndASavedOneIsPresent() throws Exception {
        assertEquals(5, new PassiveStatFold(sheet(""), 0, Set.of(), STATS).total(List.of("proficiency")));
        assertEquals(2, new PassiveStatFold(sheet(", \"state\": {\"mark\": 2}"), 0, Set.of(), STATS).total(List.of("proficiency")));
    }
}
