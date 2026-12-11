package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.dice.DiceTable;
import dmmt.online.dice.DieDesign;
import dmmt.online.protocol.ServerMessage;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server message set shared with the browser. {@code src/test/resources/protocol/server-messages.json} holds one sample
 * of each {@link ServerMessage} record, written by this test's {@link #samples()}; {@code web/src/protocol-contract.test.ts}
 * checks that its types are exactly the browser's {@code ServerMessage} and {@code DmServerMessage} types. After an intended
 * protocol change, rewrite the fixture with {@code -Dprotocol.update=true} and review the diff.
 */
class ServerMessageContractTest {
    private static final Path FIXTURE = Path.of("src/test/resources/protocol/server-messages.json");
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    /** One sample of each server message, in the order of {@link ServerMessage}'s records. */
    static List<ServerMessage> samples() {
        ObjectNode sheetCopy = NODES.objectNode().put("id", "hero").put("name", "Aria").put("level", 1);
        ObjectNode state = NODES.objectNode().put("mapId", "m1").put("levelId", "l1");
        ArrayNode ops = NODES.arrayNode();
        ops.addObject().put("op", "set").put("path", "paused").put("value", true);
        ObjectNode chatEntry = NODES.objectNode().put("id", 7).put("type", "chat").put("ts", 1000).put("fromId", "p1")
                .put("from", "Aria").put("text", "Hello table");
        ArrayNode actionSummary = NODES.arrayNode();
        actionSummary.addObject().put("playerId", "p1").put("name", "Aria").putArray("actions").addObject()
                .put("label", "Help").put("disabled", false).put("detail", "");
        ObjectNode audio = NODES.objectNode().put("serverTime", 1000).put("panic", false).put("effectsPaused", false);
        audio.putNull("music");
        audio.putArray("effects");
        audio.put("enabled", true);
        ArrayNode damageTargets = NODES.arrayNode();
        ObjectNode target = damageTargets.addObject().put("tokenId", "t2").put("name", "Skeleton Warrior");
        target.putObject("color").put("key", "red").put("name", "Red").put("hex", "#e6194b");
        target.put("markedHp", 2).put("maxHp", 6).put("markedStress", 0).put("maxStress", 3).put("dead", false).put("hidden", false)
                .put("thresholds", "7/13");
        target.putArray("features").addObject().put("name", "Only Bones").put("classification", "Passive")
                .put("description", "The Warrior is resistant to physical damage.");
        target.put("distance", 1.0).put("range", "Melee");
        ArrayNode applied = NODES.arrayNode();
        ObjectNode hit = applied.addObject().put("entry", "e1").put("tokenId", "t2").put("name", "Skeleton Warrior");
        hit.putObject("color").put("key", "red").put("name", "Red").put("hex", "#e6194b");
        hit.put("hp", 3).put("adjust", 1).put("stress", 1).put("stressHp", false).put("defeated", false).put("label", "Major · 2 HP");
        return List.of(
                new ServerMessage.CatalogChanged(),
                new ServerMessage.SheetChanged("hero", "\"version\""),
                new ServerMessage.CardStock("hero"),
                new ServerMessage.PartyInventory(4),
                new ServerMessage.Hello(1, "p1", "Rowan", "#80d8ff", 1000, "Friday game", "Campaign", false, "s1", "c1", true, true),
                new ServerMessage.LinkedActors(true, List.of(sheetCopy), List.of("gone")),
                new ServerMessage.Roster("#ffcc00", List.of(new OnlineSessionServer.RosterEntry("p1", "Rowan", 1, 25, "Aria", "#80d8ff", "she/her"))),
                new ServerMessage.Measurements("m1/l1", List.of(new OnlineMeasurement("ms1", "p1", "distance", 0, 0, 70, 0))),
                new ServerMessage.Snapshot(3, state),
                new ServerMessage.Delta(4, ops),
                new ServerMessage.TokenMoved("m1/l1", "t1", 70, 140.5),
                new ServerMessage.Ack("cmd1", 4),
                new ServerMessage.Reject("cmd2", "Blocked", new ServerMessage.Reject.Token("t1", 70, 140)),
                new ServerMessage.ClockSync(NODES.numberNode(1), NODES.numberNode(999), 1000),
                new ServerMessage.Ping(5),
                new ServerMessage.Pause(true),
                new ServerMessage.Chat(7, 1000, "p1", "Aria", "/a/portrait.img", "dm", "Gamemaster", "Hello table"),
                new ServerMessage.ChatDeleted(7, 1000),
                new ServerMessage.ChatCleared(),
                new ServerMessage.ChatUpdate(chatEntry),
                new ServerMessage.Handouts(List.of("Maps"), List.of(new ServerMessage.Handouts.File("h1", "Cave", "Maps", "png", 2048))),
                new ServerMessage.HandoutShow("h1", "Cave"),
                new ServerMessage.Roll(8, 1000, "dm", "DM", null, null, null, true, "1d20", List.of(0), 0,
                        new ServerMessage.Roll.SecretReal("1d20+2", List.of(14), 16)),
                new ServerMessage.DiceThrow("t1", 3, 205_000, "p1", "Aria", List.of(new ServerMessage.DiceThrow.Die(12, "hope",
                        new DieDesign("#d9a93a", "#3a2606", "gloss"), true, new DiceTable.DieStart(new double[]{0.5, 4, 5.9},
                        new double[]{0, 0, 0, 1}, new double[]{1.5, 2, -24}, new double[]{3, -12.5, 20})))),
                new ServerMessage.DiceTableState(true),
                new ServerMessage.DicePresets(2, NODES.arrayNode().add(dmmt.online.DicePresets.coin().toJson().put("ownerName", "Gamemaster")), null),
                new ServerMessage.DiceStream(true),
                new ServerMessage.ThrowResult("r1", List.of(4, 11)),
                new ServerMessage.RollUpdate(8, 1000, NODES.textNode("hope"), NODES.arrayNode().add("p1:v2:source:rule"), null,
                        null, null, NODES.numberNode(16), NODES.textNode("1d20+2"), NODES.arrayNode().add(14), null, null, null,
                        NODES.arrayNode().add(NODES.objectNode().put("name", "Luckbender")
                                .set("costs", NODES.arrayNode().add(NODES.objectNode().put("kind", "hope").put("amount", 3))))),
                new ServerMessage.Audio(audio),
                new ServerMessage.Kicked("Session ended"),
                new ServerMessage.Error("Message too large"),
                new ServerMessage.DmChatHello(1, 1000, "s1", "Friday game", "c1", "Campaign", "#ffcc00", 200),
                new ServerMessage.DmHistory(List.of(chatEntry)),
                new ServerMessage.DmResult(NODES.textNode("r1"), "dmChat", false, "Enter a message first."),
                new ServerMessage.ChatActions(7, 1000, actionSummary),
                new ServerMessage.DmDamageTargets(NODES.textNode("r2"), damageTargets, true),
                new ServerMessage.DmDamage(7, 1000, applied));
    }

    @Test
    void everyMessageRecordHasOneSample() {
        Set<Class<?>> records = new LinkedHashSet<>(Arrays.asList(ServerMessage.class.getPermittedSubclasses()));
        List<Class<?>> sampled = samples().stream().<Class<?>>map(Object::getClass).toList();
        assertEquals(records.size(), sampled.size(), "one sample per record");
        assertEquals(records, new LinkedHashSet<>(sampled));
        Set<String> types = new LinkedHashSet<>();
        for (ServerMessage sample : samples()) assertTrue(types.add(sample.type()), "duplicate type " + sample.type());
    }

    @Test
    void samplesSerializeAsTheSharedFixture() throws Exception {
        ArrayNode written = SessionService.MAPPER.createArrayNode();
        List<String> actual = new ArrayList<>();
        for (ServerMessage sample : samples()) {
            String json = SessionService.messageJson(sample);
            actual.add(json);
            written.add(SessionService.MAPPER.readTree(json));
            assertEquals(sample.type(), written.get(written.size() - 1).path("type").asText(), "type field of " + sample);
        }
        if (Boolean.getBoolean("protocol.update")) {
            Files.createDirectories(FIXTURE.getParent());
            Files.writeString(FIXTURE, SessionService.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(written) + "\n",
                    StandardCharsets.UTF_8);
        }
        JsonNode fixture = SessionService.MAPPER.readTree(Files.readString(FIXTURE, StandardCharsets.UTF_8));
        List<String> expected = new ArrayList<>();
        fixture.forEach(sample -> expected.add(sample.toString()));
        assertEquals(expected, actual, "fixture differs; rewrite it with -Dprotocol.update=true and review the diff");
    }
}
