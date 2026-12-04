package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.testkit.GoldenJson;
import dmmt.testkit.Json;
import dmmt.testkit.Sheets;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;


/**
 * The exact messages the server sends for representative requests, compared with checked-in transcripts under
 * {@code src/test/resources/golden/online-server}. A transcript lists, in order, each HTTP response (status and body), the
 * socket messages a player received up to the one the step waits for, and the messages the DM's host received. Values that
 * differ between runs (generated IDs, clock times, version tokens, dice) are replaced by placeholders ({@link GoldenJson});
 * equal values share a placeholder. Socket pings and clock syncs are left out because their timing is not part of a reply.
 * After an intended protocol change, rewrite the transcripts with {@code -Dgolden.update=true} and review the diff.
 */
class OnlineServerGoldenMessagesTest extends OnlineServerTestBase {
    private static final Path GOLDEN = Path.of("src/test/resources/golden/online-server");
    private static final Set<String> UNTIMED = Set.of("ping", "clockSync");
    private static final GoldenJson.Keys KEYS = new GoldenJson.Keys(
            Set.of("ts", "at", "time", "serverTime", "startMs", "sentAt", "createdAt", "updatedAt", "expiresAt", "lastSeen",
                    "latencyMs", "now", "since"),
            Set.of("id", "playerId", "sessionId", "version", "token", "cmdId", "rollId", "messageId", "clientId", "actorVersion"),
            Set.of("roll", "deathResult"),
            Set.of("rolls", "total", "hope", "fear", "face", "results", "outcome", "critical", "success", "adjustedHope", "bonus",
                    "budget", "result"));

    private final GoldenJson golden = new GoldenJson(KEYS);
    private final ArrayNode transcript = MAPPER.createArrayNode();
    private int playerSeen;
    private int dmSeen;
    private int barriers;

    @Test
    void login() throws Exception {
        server.publish(state("m1", 0), "m1/l1");
        recordHttp("players before login", http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/session"))
                .build(), HttpResponse.BodyHandlers.ofString()));
        HttpResponse<String> login = login("secret");
        recordHttp("login", login);
        String cookie = login.headers().firstValue("Set-Cookie").orElseThrow();
        transcript.addObject().put("step", "session cookie attributes")
                .put("attributes", cookie.substring(cookie.indexOf(';')).replaceAll("Max-Age=\\d+", "Max-Age=<n>"));
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie.substring(0, cookie.indexOf(';')), inbox);
        try {
            recordPlayer("connect", inbox, "roster");
            recordHttp("players after login", http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/session"))
                    .build(), HttpResponse.BodyHandlers.ofString()));
            recordHttp("wrong password", login("wrong"));
        } finally {
            ws.abort();
        }
        verify("login");
    }

    @Test
    void chat() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Aria").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "hero", Sheets.blank().name("Aria").build().toString());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            skipPlayer(inbox, "roster");
            ws.sendText("{\"type\":\"chat\",\"text\":\"Hello table\"}", true).join();
            recordSocket("public chat", ws, inbox);
            ws.sendText("{\"type\":\"chat\",\"text\":\"Just for you\",\"toId\":\"dm\"}", true).join();
            recordSocket("whisper to the DM", ws, inbox);
            ws.sendText("{\"type\":\"chat\",\"text\":\"\"}", true).join();
            ws.sendText("{\"type\":\"chat\",\"text\":\"After an empty one\"}", true).join();
            recordSocket("empty chat then chat", ws, inbox);
        } finally {
            ws.abort();
        }
        verify("chat");
    }

    @Test
    void roll() throws Exception {
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            skipPlayer(inbox, "roster");
            ws.sendText("{\"type\":\"roll\",\"expression\":\"2d6+1\"}", true).join();
            recordSocket("plain roll", ws, inbox);
            ws.sendText("""
                    {"type":"roll","expression":"2d12-1d6+3+1d4","kind":"duality","label":"Agility","difficulty":12,"contributions":[
                      {"label":"Hope die","expression":"1d12"},{"label":"Fear die","expression":"1d12"},
                      {"label":"Disadvantage","expression":"-1d6"},{"label":"Agility","expression":"2"},
                      {"label":"Potion","expression":"1+1d4","notes":[{"label":"Potion bonus die","impact":"+1d4"}]}]}
                    """, true).join();
            recordSocket("duality roll with a breakdown", ws, inbox);
            ws.sendText("{\"type\":\"roll\",\"expression\":\"2d12+2\",\"contributions\":[{\"label\":\"False\",\"expression\":\"2d12+99\"}]}",
                    true).join();
            recordSocket("breakdown that does not add up", ws, inbox);
        } finally {
            ws.abort();
        }
        verify("roll");
    }

    @Test
    void sheetSaveAndPatch() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Aria").ownerId(playerId()).build());
        String cookie = cookie();
        ObjectNode sheet = Sheets.blank().name("Aria").level(2).track("hp", 1, 6).track("stress", 2, 6).track("hope", 3, 6)
                .emptyList("effects").put("notes", "Keep me").build();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            skipPlayer(inbox, "roster");
            recordHttp("full save", http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/hero"))
                    .header("Cookie", cookie).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()));
            recordSocket("full save", ws, inbox);
            HttpResponse<String> read = sheetRead(cookie, "hero");
            recordHttp("read", read);
            String version = MAPPER.readTree(read.body()).path("version").asText();
            ObjectNode patch = MAPPER.createObjectNode();
            patch.putArray("removed").add("notes");
            patch.putObject("fields").set("hope", Json.obj("{'on':4,'slots':6}"));
            recordHttp("patch", patchSheet(cookie, "hero", patch, version));
            recordSocket("patch", ws, inbox);
            recordHttp("stale patch", patchSheet(cookie, "hero", patch, version));
            recordHttp("read after patch", sheetRead(cookie, "hero"));
            transcript.addObject().put("step", "host notified of sheet changes")
                    .set("actors", MAPPER.valueToTree(changedActorSheets.keySet().stream().sorted().toList()));
        } finally {
            ws.abort();
        }
        verify("sheet-save-and-patch");
    }

    @Test
    void featureRest() throws Exception {
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        campaign.getActors().add(Campaign.Actor.builder().id("rester").name("Bram").ownerId(playerId()).build());
        ObjectNode sheet = Sheets.blank().name("Bram").level(1).track("hope", 2, 6).track("hp", 4, 6).track("stress", 3, 6)
                .track("armorTrack", 0, 3).emptyList("effects").put("shortRestsInRow", 0).build();
        store.saveSheet(campaign.getId(), "rester", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            skipPlayer(inbox, "roster");
            ObjectNode next = sheet.deepCopy().put("shortRestsInRow", 1);
            next.withObject("/stress").put("on", 1);
            ObjectNode body = MAPPER.createObjectNode().put("actorId", "rester");
            ObjectNode rest = body.putObject("rest").put("kind", "short").put("report", "Bram takes a short rest.");
            rest.set("sheet", next);
            rest.putArray("picks").addObject().put("move", "stress");
            recordHttp("short rest", featureHttp(cookie, body));
            recordSocket("short rest", ws, inbox);
            recordHttp("unknown feature", featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "rester")
                    .put("key", "card:Nothing").put("actionId", "use")));
        } finally {
            ws.abort();
        }
        verify("feature-rest");
    }

    @Test
    void automationBatch() throws Exception {
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        campaign.getActors().add(Campaign.Actor.builder().id("batch-hero").name("Hero").ownerId(playerId()).build());
        ObjectNode sheet = Sheets.blank().name("Hero").level(1).track("hope", 5, 6).track("hp", 0, 6).track("stress", 0, 6)
                .emptyList("effects").build();
        sheet.putArray("features").addObject().put("instanceId", "feature-1").put("name", "Rally").set("automation", Json.obj(
                "{'rules': [{'id': 'state', 'trigger': {'type': 'passive'}, 'steps': [{'type': 'state', 'id': 'usedToday',"
                        + " 'valueType': 'boolean', 'initial': false}]}]}"));
        sheet.putObject("automationState").put("version", 1).putObject("sources")
                .putObject("feature-1").putObject("source").put("kind", "feature").put("name", "Rally");
        store.saveSheet(campaign.getId(), "batch-hero", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            skipPlayer(inbox, "roster");
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "batch-hero").put("rule", "rally");
            request.putObject("source").put("key", "feature-1").put("name", "Rally");
            ObjectNode source = request.putObject("sources").putObject("feature-1");
            source.set("expected", MAPPER.readTree(store.loadSheet(campaign.getId(), "batch-hero"))
                    .path("automationState").path("sources").path("feature-1"));
            source.put("kind", "feature").put("name", "Rally");
            ArrayNode operations = request.putArray("operations");
            ObjectNode change = operations.addObject().put("type", "change");
            change.putObject("resource").putObject("resource").put("actor", "batch-hero").put("track", "hope");
            change.put("operation", "clear").put("requested", 1).put("amount", 1).put("before", 5).put("after", 4);
            operations.addObject().put("type", "changeFear").put("operation", "gain").put("requested", 1).put("before", 0).put("after", 1);
            operations.addObject().put("type", "setState").put("source", "feature-1").put("state", "usedToday").put("value", true);
            request.putArray("reports").addObject().put("title", "Rally").putArray("lines").add("gained 1 Fear");
            recordHttp("batch", automationBatchHttp(cookie, request));
            recordSocket("batch", ws, inbox);
            recordHttp("repeated batch with a stale expectation", automationBatchHttp(cookie, request));
        } finally {
            ws.abort();
        }
        verify("automation-batch");
    }

    @Test
    void deathMove() throws Exception {
        compendiumDir = Files.createDirectories(temp.resolve("no-catalog"));
        campaign.getActors().add(Campaign.Actor.builder().id("dying").name("Aria").ownerId(playerId()).build());
        ObjectNode sheet = Sheets.blank().name("Aria").level(3).track("hp", 6, 6).track("stress", 2, 6).track("hope", 2, 6)
                .emptyList("effects").build();
        store.saveSheet(campaign.getId(), "dying", sheet.toString());
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            skipPlayer(inbox, "roster");
            recordHttp("options", http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/death-move/dying"))
                    .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString()));
            recordHttp("blaze of glory", deathMove(cookie, "blaze"));
            recordSocket("blaze of glory", ws, inbox);
            recordHttp("unknown move", deathMove(cookie, "nap"));
        } finally {
            ws.abort();
        }
        verify("death-move");
    }

    private HttpResponse<String> deathMove(String cookie, String move) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/death-move"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.createObjectNode().put("actorId", "dying").put("move", move).toString()))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private void recordHttp(String step, HttpResponse<String> response) {
        ObjectNode entry = transcript.addObject().put("step", step).put("status", response.statusCode());
        String type = response.headers().firstValue("Content-Type").orElse("");
        entry.put("contentType", type.replaceAll(";.*", ""));
        try {
            entry.set("body", golden.normalize(MAPPER.readTree(response.body())));
        } catch (Exception notJson) {
            entry.put("body", response.body());
        }
    }

    /**
     * Records, in order, the messages the player and the DM's host received since the last step. The step ends with a
     * barrier: a public chat sent after the step's request, so every message the request caused arrives before it. The
     * barrier itself is not recorded.
     */
    private void recordSocket(String step, WebSocket ws, Inbox inbox) throws Exception {
        String barrier = "barrier " + (++barriers);
        ws.sendText(MAPPER.createObjectNode().put("type", "chat").put("text", barrier).toString(), true).join();
        ObjectNode entry = transcript.addObject().put("step", step);
        List<JsonNode> player = upTo(inbox.all, playerSeen, barrier);
        playerSeen += player.size();
        ArrayNode list = entry.putArray("player");
        for (JsonNode message : player.subList(0, player.size() - 1))
            if (!UNTIMED.contains(message.path("type").asText())) list.add(golden.normalize(message));
        List<JsonNode> dm = upTo(dmMessages, dmSeen, barrier);
        dmSeen += dm.size();
        list = entry.putArray("dm");
        for (JsonNode message : dm.subList(0, dm.size() - 1)) list.add(golden.normalize(message));
    }

    /** Records the player's messages after the last recorded one, up to and including the next {@code type} message. */
    private void recordPlayer(String step, Inbox inbox, String type) throws Exception {
        List<JsonNode> messages = upTo(inbox.all, playerSeen, type);
        playerSeen += messages.size();
        ArrayNode list = transcript.addObject().put("step", step).putArray("player");
        for (JsonNode message : messages)
            if (!UNTIMED.contains(message.path("type").asText())) list.add(golden.normalize(message));
    }

    /** Drops the player's messages up to and including the next {@code type} message. */
    private void skipPlayer(Inbox inbox, String type) throws Exception {
        playerSeen += upTo(inbox.all, playerSeen, type).size();
    }

    /** The messages from {@code from} up to the next one of {@code type}, or the chat whose text is {@code type}. */
    private static List<JsonNode> upTo(List<JsonNode> received, int from, String type) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < end) {
            for (int i = from; i < received.size(); i++) {
                JsonNode message = received.get(i);
                if (type.equals(message.path("type").asText())
                        || "chat".equals(message.path("type").asText()) && type.equals(message.path("text").asText()))
                    return List.copyOf(received.subList(from, i + 1));
            }
            Thread.sleep(10);
        }
        throw new AssertionError("No " + type + " message after " + received.subList(from, received.size()));
    }

    private void verify(String name) throws Exception {
        GoldenJson.assertMatches(GOLDEN.resolve(name + ".json"), transcript);
    }
}
