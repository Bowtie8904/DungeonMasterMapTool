package dmmt.online;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Task TX4: a rerolled rest die restates its report line from the die's structured line (template and values), so the wording of
 * the line does not matter; the dice of reports stored before (no structured line) are still edited as before.
 */
class RestDieRerollTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Campaign.Actor ALLY = Campaign.Actor.builder().id("target").name("Ally").build();

    private static ObjectNode sheet(int hpMarked) {
        ObjectNode sheet = MAPPER.createObjectNode();
        sheet.putObject("hp").put("on", hpMarked).put("slots", 6).put("total", 6);
        return sheet;
    }

    private static ObjectNode report(String line) {
        return MAPPER.createObjectNode().put("type", "chat").put("text", "SHORT REST\nAlly\n• " + line);
    }

    private static ObjectNode die(String template, String roll, String cleared) {
        ObjectNode die = MAPPER.createObjectNode().put("line", 0).put("expression", "1d4+1").put("value", 2)
                .put("resource", "hp").put("recovery", 4).put("cleared", 2);
        if (template != null) {
            ObjectNode values = die.putObject("text").put("template", template).putObject("values").put("roll", roll);
            if (cleared != null) values.put("cleared", cleared);
        }
        return die;
    }

    @Test
    void aRewordedLineIsRestatedFromItsTemplate() {
        for (String template : new String[] {"Tend to Wounds on self: clears {cleared} HP (1d4+1 = {roll})",
                "Wunden versorgt: {cleared} TP geheilt, Wurf {roll} {{1W4+1}}"}) {
            ObjectNode die = die(template, "2", "2");
            String shown = OnlineSessionServer.restDieLine(OnlineSessionServer.restDieText(die.get("text")));
            ObjectNode message = report(shown);
            ObjectNode sheet = sheet(4);
            OnlineSessionServer.applyRestDieReroll(message, die, 4, ALLY, sheet, "Oasis", "Dune");
            String expected = template.replace("{cleared}", "4").replace("{roll}", "2/4, kept 4").replace("{{", "{").replace("}}", "}");
            assertEquals("SHORT REST\nAlly\n• " + expected + " (Oasis: Dune)", message.path("text").asText());
            assertEquals(2, sheet.path("hp").path("on").asInt());
            assertEquals("4", die.path("text").path("values").path("cleared").asText());
        }
    }

    @Test
    void anAllyLineAddsTheImprovementToItsClearedValue() {
        ObjectNode die = die("Bandaging: {cleared} for the ally [{roll}]", "2", "3");
        die.remove(java.util.List.of("resource", "recovery", "cleared"));
        ObjectNode message = report("Bandaging: 3 for the ally [2]");
        OnlineSessionServer.applyRestDieReroll(message, die, 5, ALLY, null, "Oasis", "Dune");
        assertEquals("SHORT REST\nAlly\n• Bandaging: 6 for the ally [2/5, kept 5] (Oasis: Dune)", message.path("text").asText());
    }

    @Test
    void aStructuredLineThatIsNotShownIsRefused() {
        ObjectNode die = die("Tend to Wounds on self: clears {cleared} HP (1d4+1 = {roll})", "2", "2");
        ObjectNode message = report("Something else entirely");
        assertThrows(IllegalArgumentException.class, () -> OnlineSessionServer.applyRestDieReroll(message, die, 4, ALLY, sheet(4), "Oasis", "Dune"));
        assertNull(OnlineSessionServer.restDieText(MAPPER.createObjectNode().put("template", "x {roll}")));
        assertNull(OnlineSessionServer.restDieText(MAPPER.createObjectNode().put("template", "x").set("values",
                MAPPER.createObjectNode().put("roll", "2").put("cleared", "lots"))));
    }

    @Test
    void aStoredReportWithoutStructuredLinesIsStillEdited() {
        ObjectNode message = report("Tend to Wounds on self: clears 2 HP (1d4+1 = 2)");
        ObjectNode sheet = sheet(4);
        OnlineSessionServer.applyRestDieReroll(message, die(null, null, null), 4, ALLY, sheet, "Oasis", "Dune");
        assertEquals("SHORT REST\nAlly\n• Tend to Wounds on self: clears 4 HP (1d4+1 = 2/4, kept 4) (Oasis: Dune)", message.path("text").asText());
        assertEquals(2, sheet.path("hp").path("on").asInt());
    }
}
