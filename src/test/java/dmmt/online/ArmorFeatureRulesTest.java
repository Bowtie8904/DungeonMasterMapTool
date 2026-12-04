package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ArmorFeatureRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode sheet(String armor, String automation, int armorOn, int hope) throws Exception {
        return (ObjectNode) JSON.readTree("""
                {"hope":{"on":%d,"slots":6},"armorTrack":{"on":%d,"slots":4},"effects":[],
                 "activeArmor":{"name":"%s","automation":%s}}
                """.formatted(hope, armorOn, armor, automation));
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