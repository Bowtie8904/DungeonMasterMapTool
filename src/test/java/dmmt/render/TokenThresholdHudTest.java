package dmmt.render;

import dmmt.model.DaggerheartAdversary;
import dmmt.model.DmProject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TokenThresholdHudTest {

    private static TokenResources hud(String thresholds) {
        var adversary = DaggerheartAdversary.builder().maxHp(6).maxStress(3).difficulty(14)
                .damageThresholds(thresholds).build();
        var definition = DmProject.TokenDefinition.builder().id("d").adversary(adversary).build();
        return TokenDecorations.adversaryResources(definition, DmProject.TokenInstance.builder().definitionId("d").build());
    }

    @Test
    void adversaryHudCarriesMajorAndSevereThresholds() {
        var resources = hud("8/15");
        assertEquals(14, resources.armor());
        assertEquals(8, resources.majorThreshold());
        assertEquals(15, resources.severeThreshold());
        assertNull(resources.hope());
        assertTrue(resources.adversary(), "Difficulty is drawn as the target, not the Armor shield");
    }

    @Test
    void thresholdsToleratesSpacesAroundTheSlash() {
        assertArrayEquals(new int[]{10, 20}, TokenDecorations.parseThresholds(" 10 / 20 "));
    }

    @Test
    void minionsAndMissingOrMalformedThresholdsShowNoBadge() {
        for (String text : new String[]{"None", null, "", "8", "8/15/20", "a/b", "-1/5"}) {
            var resources = hud(text);
            assertNull(resources.majorThreshold(), text);
            assertNull(resources.severeThreshold(), text);
        }
    }
}
