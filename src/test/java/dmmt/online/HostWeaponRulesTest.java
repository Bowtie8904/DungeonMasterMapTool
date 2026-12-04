package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.SourceAutomation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task R2: the host reads of a weapon's converted fields ({@code alternateProfiles}, {@code reloading}, {@code damage},
 * the roll options' {@code damageDie}) through the P4 accessor give the same result for a v1 source and its converted v2
 * form (the shapes {@code convert-v1.ts} writes).
 */
class HostWeaponRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode json(String text) {
        try {
            return (ObjectNode) JSON.readTree(text);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final String V1 = """
            {"damage":{"extraDice":1,"dropLowest":1,"maximumOnes":true},
             "alternateProfiles":[{"label":"Thrown","trait":"Finesse","range":"Close","damage":"d6+1"}],
             "reloading":{"dice":"1d6","fail":1},
             "rollOptions":[{"id":"big","label":"Big","roll":"attack","damageDie":12}]}""";

    private static final String V2 = """
            {"rules":[
             {"id":"damage-rules","trigger":{"type":"passive"},"steps":[{"type":"damageRules","extraDice":1,"dropLowest":1,"maximumOnes":true,"label":"Weapon rules"}]},
             {"id":"alternate-profile-1","trigger":{"type":"passive"},"steps":[
               {"type":"weaponProfile","label":"Thrown","trait":"Finesse","range":"Close","damage":{"count":1,"sides":6,"bonus":1}}]},
             {"id":"reloading","trigger":{"type":"passive"},"steps":[{"type":"reloading","dice":{"count":1,"sides":6},"fail":1}]},
             {"id":"option-big","label":"Big","trigger":{"type":"roll","phase":"before","on":"attack","activation":"optional"},
              "steps":[{"type":"outgoingDamage","damageDie":12}],"texts":{"name":"Crossbow","option":"Big","applied":"Crossbow - Big"}}]}""";

    private static ObjectNode sheet(String automation, boolean instance) {
        return json("""
                {"name":"Ari","level":1,"proficiency":{"on":2},"traits":[],"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                 "hope":{"on":2,"slots":6},"armorTrack":{"on":0,"slots":0},
                 "activeWeapons":[{"name":"Crossbow",%s"catalog":{"category":"weapons","id":"crossbow"},"automation":%s}]}"""
                .formatted(instance ? "\"instanceId\":\"w1\"," : "", automation));
    }

    private static PassiveStatFold fold(JsonNode sheet) {
        return CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    }

    @Test
    void convertedV2WeaponsReadTheirRulesAndV1WeaponsFailVisibly() {
        for (String automation : List.of(V2)) {
            ObjectNode sheet = sheet(automation, true);
            JsonNode weapon = sheet.path("activeWeapons").get(0);
            SourceAutomation resolved = SourceAutomation.of(weapon.get("automation"));
            List<HostWeaponRules.Profile> profiles = HostWeaponRules.profiles(resolved, weapon, fold(sheet));
            assertEquals(1, profiles.size(), automation);
            assertEquals("Thrown", profiles.get(0).label());
            assertEquals("Close", profiles.get(0).range());
            assertEquals("1d6+1", profiles.get(0).damage());
            assertEquals(new HostWeaponRules.Reloading("1d6", 1), HostWeaponRules.reloading(resolved, weapon, fold(sheet)));
            assertEquals(List.of("12"), HostWeaponRules.declaredDamageDice(resolved, "Crossbow"));
        }
        ObjectNode v2 = sheet(V2, true);
        assertEquals(List.of(new HostWeaponRules.Pool(1, 1, true, false)),
                HostWeaponRules.v2DamagePools(v2.path("activeWeapons").get(0), fold(v2)));
        // Another weapon's damage rules are not part of this weapon's pool (passiveDamagePools filters weapon sources).
        assertEquals(List.of(), HostWeaponRules.v2DamagePools(json("{\"name\":\"Other\",\"instanceId\":\"w2\"}"), fold(v2)));
        // Task M3: a v1 weapon's fields are no longer read; it fails visibly and adds no v2 pool.
        ObjectNode v1 = sheet(V1, true);
        JsonNode v1Weapon = v1.path("activeWeapons").get(0);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> HostWeaponRules.profiles(SourceAutomation.of(v1Weapon.get("automation")), v1Weapon, fold(v1)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> HostWeaponRules.reloading(SourceAutomation.of(v1Weapon.get("automation")), v1Weapon, fold(v1)));
        assertEquals(List.of(), HostWeaponRules.v2DamagePools(v1Weapon, fold(v1)));
    }

    @Test
    void conditionsAndExpressionsOfV2WeaponStepsEvaluateOnTheHost() {
        ObjectNode sheet = sheet("""
                {"rules":[
                 {"id":"reloading","trigger":{"type":"passive"},"condition":{"expr":"gm.fear > 2"},
                  "steps":[{"type":"reloading","dice":{"count":1,"sides":{"expr":"4 + 2"}},"fail":2}]},
                 {"id":"pool","trigger":{"type":"passive"},"steps":[
                   {"type":"branch","condition":{"expr":"actor.level >= 1"},"then":[{"type":"damageRules","extraDice":{"expr":"actor.level + 1"},"label":"Weapon rules"}]}]}]}""", true);
        JsonNode weapon = sheet.path("activeWeapons").get(0);
        SourceAutomation resolved = SourceAutomation.of(weapon.get("automation"));
        assertNull(HostWeaponRules.reloading(resolved, weapon, CharacterSheetRules.lifecycleFold(sheet, 0, Set.of())));
        assertEquals(new HostWeaponRules.Reloading("1d6", 2),
                HostWeaponRules.reloading(resolved, weapon, CharacterSheetRules.lifecycleFold(sheet, 3, Set.of())));
        assertEquals(List.of(new HostWeaponRules.Pool(2, 0, false, false)),
                HostWeaponRules.v2DamagePools(weapon, CharacterSheetRules.lifecycleFold(sheet, 0, Set.of())));
    }

    @Test
    void aV2WeaponThatCannotRunContributesNothingAsInTheBrowser() {
        // No instance ID yet: no reload check and no profiles, so the attack proceeds (collectPassive drops the source).
        ObjectNode sheet = sheet(V2, false);
        JsonNode weapon = sheet.path("activeWeapons").get(0);
        assertNull(HostWeaponRules.reloading(SourceAutomation.of(weapon.get("automation")), weapon, fold(sheet)));
        assertEquals(List.of(), HostWeaponRules.profiles(SourceAutomation.of(weapon.get("automation")), weapon, fold(sheet)));
        // A catalog v2 copy beside a stale stored v1 copy reads neither copy's rule.
        ObjectNode stale = sheet(V1, true);
        JsonNode staleWeapon = stale.path("activeWeapons").get(0);
        assertNull(HostWeaponRules.reloading(SourceAutomation.resolve(json(V2), staleWeapon.get("automation")), staleWeapon, fold(stale)));
        // An invalid v2 weapon is dropped too.
        ObjectNode invalid = sheet("{\"rules\":[{\"id\":\"r\",\"trigger\":{\"type\":\"passive\"},\"steps\":[{\"type\":\"reloading\",\"dice\":\"1d6\",\"fail\":1}]}]}", true);
        JsonNode invalidWeapon = invalid.path("activeWeapons").get(0);
        assertNull(HostWeaponRules.reloading(SourceAutomation.of(invalidWeapon.get("automation")), invalidWeapon, fold(invalid)));
    }
}
