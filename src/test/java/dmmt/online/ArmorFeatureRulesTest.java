package dmmt.online;

import dmmt.testkit.Json;
import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ArmorFeatureRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode sheet(String armor, String automation, int armorOn, int hope) {
        ObjectNode activeArmor = Json.obj().put("name", armor);
        activeArmor.set("automation", Json.json(automation));
        return Sheets.blank().track("hope", hope, 6).track("armorTrack", armorOn, 4).emptyList("effects")
                .set("activeArmor", activeArmor).build();
    }

    private static long named(JsonNode sheet, String name) {
        long n = 0;
        for (JsonNode effect : sheet.path("effects")) if (name.equals(effect.path("name").asText())) n++;
        return n;
    }

    private static final String BEACON = """
            {"armorHalfEffect":{"name":"Beacon of Despair","kind":"debuff","until":"manual","text":"x"}}""";
    private static final String BASTION = """
            {"armorFullEffect":{"name":"Last Bastion","kind":"buff","until":"scene","text":"x",
             "mitigation":[{"id":"bastion","label":"Last Bastion","passive":true,"halve":true}]}}""";
    private static final String OATH = """
            {"equipEffect":{"name":"Oathbound","kind":"buff","until":"manual","modifiers":[{"stat":"evasion","value":2}]}}""";
    private static final String REINFORCED = """
            {"armorFullHeldEffect":{"name":"Reinforced","kind":"buff","until":"manual",
             "modifiers":[{"stat":"thresholds","value":2,"armorFull":true}]}}""";

    @Test
    void rejectsNonListEffects() throws Exception {
        ObjectNode next = sheet("Beacon", BEACON, 2, 2);
        next.put("effects", "bad");
        assertThrows(IllegalArgumentException.class, () -> ArmorFeatureRules.normalize(null, next));
    }
}