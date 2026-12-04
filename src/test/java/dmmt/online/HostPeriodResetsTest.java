package dmmt.online;

import dmmt.testkit.Sheets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The {@code session.started} / {@code scene.ended} producer ({@link PassiveStatFold#runHostEvent}) and the
 * period resets of v2 resources ({@link PassiveStatFold#periodResets}), over the v2 sheet of the shared period-reset fixture
 * ({@code period-resets.json}: the live Slayer foundation, Know the Tide, Strategic Approach and Inspirational Words).
 */
class HostPeriodResetsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode FIXTURE;

    static {
        try (InputStream in = HostPeriodResetsTest.class.getResourceAsStream("/daggerheart/automation-v2/period-resets.json")) {
            FIXTURE = MAPPER.readTree(in);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode sheet() {
        return Sheets.copy(FIXTURE.path("v2"));
    }

    private static PassiveStatFold fold(ObjectNode sheet) {
        return CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    }

    @Test
    void sessionStartedConvertsTheSlayerDiceIntoHopeCappedByTheSlotsBeforeAnyReset() {
        ObjectNode sheet = sheet();
        int dice = sheet.path("resources").path("slayer-dice").asInt();
        int hope = sheet.path("hope").path("on").asInt();
        int slots = sheet.path("hope").path("slots").asInt();
        assertTrue(dice > 0 && hope + dice > slots, "the fixture caps the gain");
        var run = fold(sheet).runHostEvent(sheet, "session.started");
        assertEquals(java.util.List.of(), run.problems());
        assertEquals(slots, sheet.path("hope").path("on").asInt());
        String gain = TextCatalog.sharedText("report.gain", Map.of("amount", slots - hope, "resource", TextTemplates.trackNoun("hope", slots - hope)));
        assertEquals(java.util.List.of(TextCatalog.sharedText("report.sourceLine", Map.of("source", "Slayer", "line", gain))), run.lines());
        // The event only reads the pool; the reset clears it afterwards.
        assertEquals(dice, sheet.path("resources").path("slayer-dice").asInt());
        // A scene end produces no session event.
        ObjectNode other = sheet();
        var scene = fold(other).runHostEvent(other, "scene.ended");
        assertEquals(java.util.List.of(), scene.lines());
        assertEquals(hope, other.path("hope").path("on").asInt());
    }

    @Test
    void aNewSessionResetsSessionResourcesAndARestResetsOnlyItsOwnPeriods() {
        ObjectNode sheet = sheet();
        var session = fold(sheet).periodResets(Set.of("scene", "session"));
        assertEquals(java.util.List.of(), session.problems());
        assertEquals(0.0, session.pools().get("tide"));
        assertEquals(0.0, session.pools().get("slayer-dice"));
        assertFalse(session.pools().containsKey("strategic"), "a long-rest resource is not reset by a session");
        assertFalse(session.pools().containsKey("twilight"));
        var scene = fold(sheet).periodResets(Set.of("scene"));
        assertTrue(scene.pools().isEmpty(), "a scene end resets no scene resource of the fixture");
        var longRest = fold(sheet).periodResets(Set.of("rest", "shortRest", "longRest", "scene"));
        assertFalse(longRest.pools().containsKey("tide"));
        assertFalse(longRest.pools().containsKey("slayer-dice"));
        // max(minimumReset 1, the Knowledge total) and the Presence total, as v1's resetValue.
        assertTrue(longRest.pools().get("strategic") >= 1.0);
        assertTrue(longRest.pools().containsKey("inspiration"));
    }

    @Test
    void aSessionRuleTheHostCannotRunIsRefusedVisiblyAndChangesNothing() {
        ObjectNode sheet = sheet();
        ObjectNode rule = null;
        for (JsonNode feature : sheet.path("features"))
            for (JsonNode candidate : feature.path("automation").path("rules"))
                if ("session-hope-slayer-dice".equals(candidate.path("id").asText())) rule = (ObjectNode) candidate;
        assertNotNull(rule);
        ArrayNode steps = rule.putArray("steps");
        steps.addObject().put("type", "changeFear").put("operation", "gain").put("amount", 1);
        int hope = sheet.path("hope").path("on").asInt();
        var run = fold(sheet).runHostEvent(sheet, "session.started");
        assertEquals(java.util.List.of(), run.lines());
        assertEquals(1, run.problems().size());
        assertTrue(run.problems().get(0).contains("session.started rule \"session-hope-slayer-dice\" cannot run on the host"), run.problems().get(0));
        assertEquals(hope, sheet.path("hope").path("on").asInt());
        // A rule that is invalid for its source (a feature cannot consume an item) is reported too, not skipped.
        steps.removeAll();
        steps.addObject().put("type", "consumeItem").put("amount", 1);
        var invalid = fold(sheet).runHostEvent(sheet, "session.started");
        assertEquals(1, invalid.problems().size());
        assertTrue(invalid.problems().get(0).contains("session.started rules cannot run on the host"), invalid.problems().get(0));
        assertEquals(hope, sheet.path("hope").path("on").asInt());
    }

    /** Two pools of one group (groupMax 5) with A = 5 and B = 0, both reset to 2 at a new session: each reaches 2, as the browser's sync leaves them. */
    @Test
    void groupRoomIsClampedOnceOverTheResetValuesNotAgainstTheOldOnes() throws Exception {
        ObjectNode sheet = sheet();
        ObjectNode feature = (ObjectNode) MAPPER.readTree(("{'name':'Pair','text':'','source':'Test','instanceId':'feat-99','automation':{'rules':[{'id':'resources','trigger':{'type':'passive'},'steps':["
                + "{'type':'resource','id':'a','label':'A','initial':0,'max':5,'pool':'ga','group':'G','groupMax':5,'reset':{'per':'session','to':2}},"
                + "{'type':'resource','id':'b','label':'B','initial':0,'max':5,'pool':'gb','group':'G','groupMax':5,'reset':{'per':'session','to':2}}]}]}}").replace('\'', '"'));
        ((ArrayNode) sheet.get("features")).add(feature);
        ObjectNode resources = (ObjectNode) sheet.get("resources");
        resources.put("ga", 5).put("gb", 0);
        var resets = fold(sheet).periodResets(Set.of("scene", "session"));
        assertEquals(java.util.List.of(), resets.problems());
        assertEquals(2.0, resets.pools().get("ga"));
        assertEquals(2.0, resets.pools().get("gb"));
        // Nothing changes at a rest, and a second reset of the same values returns no local resource (nothing to save).
        assertFalse(fold(sheet).periodResets(Set.of("rest", "shortRest", "longRest", "scene")).pools().containsKey("ga"));
        assertTrue(resets.resources().isEmpty());
    }
}
