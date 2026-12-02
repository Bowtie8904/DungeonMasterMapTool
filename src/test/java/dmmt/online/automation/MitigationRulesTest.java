package dmmt.online.automation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Task L1: the host reads a v2 damage.before rule as the v1 mitigation option it was converted from. */
class MitigationRulesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static SourceAutomation.V2 automation(String json) throws Exception {
        return SourceAutomation.of(MAPPER.readTree(json)).v2("armor", "Example");
    }

    @Test
    void readsGatesCostsAndArmorCostsInTheV1Shape() throws Exception {
        SourceAutomation.V2 v2 = automation("""
                {"rules":[
                  {"id":"limits","trigger":{"type":"passive"},"steps":[{"type":"counter","id":"mitigation-ward","max":1,"per":"scene"},
                    {"type":"bindPool","id":"focus","pool":"focus-pool","access":"write"}]},
                  {"id":"mitigation-ward","label":"Ward","trigger":{"type":"event","event":"damage.before","activation":"optional"},
                   "steps":[{"type":"use","counter":"mitigation-ward"},
                     {"type":"require","when":{"expr":"event.damage.type == \\"magic\\""},"unavailable":"Magic damage only"},
                     {"type":"spend","resource":{"track":"stress"},"amount":{"expr":"event.damage.markedHp"}},
                     {"type":"spend","resource":{"resource":"focus"},"amount":1},
                     {"type":"damageGate","gate":"armorMarked"},{"type":"damageGate","gate":"markingHp"},
                     {"type":"damageGate","gate":"avoidsAll"},{"type":"damageGate","gate":"noArmorSlot"},
                     {"type":"adjustDamage","operation":"armorCost","resource":{"track":"hope"},"amount":2}]},
                  {"id":"mitigation-plate","label":"Plate","trigger":{"type":"event","event":"damage.before"},
                   "steps":[{"type":"adjustDamage","operation":"armorSeverity","amount":1}]}]}""");
        assertEquals(MAPPER.readTree("""
                {"id":"mitigation-ward","label":"Ward","when":{"armor":true,"markingHp":true,"avoidsAll":true},"insteadOfArmor":true,
                 "cost":{"stress":"@hp","focus-pool":1},"armorCost":{"hope":2}}"""), MitigationRules.legacyOption(v2, "mitigation-ward"));
        assertEquals(MAPPER.readTree("{\"id\":\"mitigation-plate\",\"label\":\"Plate\",\"passive\":true}"),
                MitigationRules.legacyOption(v2, "mitigation-plate"));
        assertNull(MitigationRules.legacyOption(v2, "limits"));
    }

    @Test
    void refusesACostTheHostCannotApply() throws Exception {
        SourceAutomation.V2 v2 = automation("""
                {"rules":[{"id":"mitigation-a","label":"A","trigger":{"type":"event","event":"damage.before"},
                  "steps":[{"type":"spend","resource":{"track":"hope"},"amount":{"expr":"actor.level"}}]}]}""");
        assertEquals("This mitigation uses a value the host cannot apply.",
                assertThrows(IllegalArgumentException.class, () -> MitigationRules.legacyOption(v2, "mitigation-a")).getMessage());
    }
}
