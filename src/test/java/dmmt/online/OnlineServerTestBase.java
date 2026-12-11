package dmmt.online;

import dmmt.online.text.TextCatalog;
import dmmt.testkit.OnlineServerHarness;
import dmmt.testkit.WsInbox;
import dmmt.online.automation.TestTexts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fixture of the online server tests: a campaign with the player Alice (password "secret"), a started server whose
 * host records what the server asks of it, and helpers for the routes the tests call.
 */
abstract class OnlineServerTestBase {
    static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path temp;
    CampaignStore store;
    Campaign campaign;
    OnlineServerHarness harness;
    OnlineSessionServer server;
    int port;
    final HttpClient http = HttpClient.newHttpClient();
    final List<String> moves = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile CompletableFuture<OnlineSessionServer.MoveResult> pendingMove;
    final List<String> drawings = new java.util.concurrent.CopyOnWriteArrayList<>();
    final List<JsonNode> dmMessages = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** What the host handed to {@code Host#diceTray}. */
    final List<JsonNode> diceTray = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** What the host answers to {@code Host#dmDiceReady}: the DM app simulates the dice itself. */
    volatile boolean dmDiceReady;
    volatile boolean drawingSupported;
    final List<String> mapPings = new java.util.concurrent.CopyOnWriteArrayList<>();
    final List<String> portals = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile OnlineSessionServer.MoveResult portalResult = OnlineSessionServer.MoveResult.accepted();
    final List<Double> rotations = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile Path compendiumDir;

    /** The community of the test catalogs the sheets of the tests start from (its heritage feature). */
    static final String COMMUNITY = "Test Community";

    /** The catalog folder the tests read and serve: a copy of the test catalogs (with the test texts). */
    Path catalogs;
    String guardedCookie;
    volatile OnlineSessionServer.MoveResult drawingResult = OnlineSessionServer.MoveResult.accepted();
    final Map<String, Optional<String>> changedActorSheets = new java.util.concurrent.ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        catalogs = TestCatalogs.copyAll(temp.resolve("test-catalogs"));
        store = new CampaignStore(temp.resolve("campaigns"));
        campaign = store.create("Test");
        Campaign.Player alice = Campaign.Player.builder().name("Alice")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build();
        campaign.getPlayers().add(alice);
        store.save(campaign);
        // A fixed port, so tests that stop and start the server reach it at the same address.
        harness = new OnlineServerHarness(temp, store, campaign, OnlineServerHarness.freePort(), 4, "localhost",
                new OnlineSessionServer.Host() {
                    @Override
                    public Path compendiumDirectory() {
                        // A catalog folder a test hosts without texts gets the classpath texts, which are the test texts in
                        // tests (pom.xml testResources).
                        return compendiumDir;
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> mapPing(String playerId, String mapId,
                                                                                     String levelId, double x, double y) {
                        assertEquals(OnlineServerTestBase.this.playerId(), playerId);
                        assertEquals("m1", mapId);
                        assertEquals("l1", levelId);
                        mapPings.add(playerId);
                        ObjectNode next = state(mapId, 5);
                        next.putArray("pings").addObject().put("x", x).put("y", y)
                                .put("startMs", System.currentTimeMillis()).put("durationMs", 2000);
                        server.publish(next, "m1/l1");
                        return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> togglePortal(String playerId, String id,
                                                                                          String mapId, String levelId) {
                        assertEquals(OnlineServerTestBase.this.playerId(), playerId);
                        assertEquals("door", id);
                        assertEquals("m1", mapId);
                        assertEquals("l1", levelId);
                        portals.add(id);
                        return CompletableFuture.completedFuture(portalResult);
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> rotateToken(String playerId, String tokenId,
                                                                                          String mapId, String levelId, double rotationDeg) {
                        assertEquals(OnlineServerTestBase.this.playerId(), playerId);
                        assertEquals("t1", tokenId);
                        assertEquals("m1", mapId);
                        assertEquals("l1", levelId);
                        rotations.add(rotationDeg);
                        return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> editDrawing(String playerId, JsonNode command) {
                        if (!drawingSupported) return OnlineSessionServer.Host.super.editDrawing(playerId, command);
                        drawings.add(playerId + ":" + command.path("id").asText());
                        return CompletableFuture.completedFuture(drawingResult);
                    }

                    @Override
                    public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId,
                                                                                         double x, double y) {
                        moves.add(playerId + ":" + tokenId);
                        CompletableFuture<OnlineSessionServer.MoveResult> pending = pendingMove;
                        return pending != null ? pending : CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
                    }

                    @Override
                    public void rosterChanged() {
                    }

                    @Override
                    public void campaignChanged(Campaign c) {
                    }

                    @Override
                    public void actorSheetChanged(String actorId) {
                        try {
                            changedActorSheets.put(actorId, Optional.ofNullable(store.loadSheet(campaign.getId(), actorId)));
                        } catch (java.io.IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }

                    @Override
                    public void dmMessage(JsonNode message) {
                        dmMessages.add(message.deepCopy());
                    }

                    @Override
                    public void diceTray(JsonNode message) {
                        diceTray.add(message.deepCopy());
                    }

                    @Override
                    public boolean dmDiceReady() {
                        return dmDiceReady;
                    }
                });
        server = harness.server();
        port = harness.port();
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    String playerId() {
        return campaign.getPlayers().get(0).getId();
    }

    HttpResponse<String> login(String password) throws Exception {
        return harness.login(playerId(), password);
    }

    String cookie() throws Exception {
        return harness.cookie(playerId());
    }

    JsonNode availablePlayers() throws Exception {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/session")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        return MAPPER.readTree(response.body()).path("players");
    }

    void awaitConnections(int count) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (server.roster().stream().mapToInt(OnlineSessionServer.RosterEntry::connections).sum() != count
                && System.nanoTime() < end) {
            Thread.sleep(10);
        }
        assertEquals(count, server.roster().stream().mapToInt(OnlineSessionServer.RosterEntry::connections).sum());
    }

    /** A player's socket messages, with a wait for a claimable action message. */
    static final class Inbox extends WsInbox {
        JsonNode nextBenefit() throws Exception {
            return next("chat", node -> node.has("actionBenefits"), "No claimable action message");
        }
    }

    WebSocket connect(String cookie, Inbox inbox) {
        return harness.connect(cookie, inbox);
    }

    ObjectNode splendorActor(String id, String... cards) throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id(id).name(id).ownerId(playerId()).build());
        ObjectNode sheet = sageArcanaSheet(cards);
        sheet.withObject("/hp").put("on", 3);
        sheet.withObject("/stress").put("on", 0);
        sheet.withObject("/hope").put("on", 6);
        store.saveSheet(campaign.getId(), id, sheet.toString());
        return sheet;
    }

    ObjectNode splendorRequest(String actor, String card, String action, JsonNode roll) {
        ObjectNode request = MAPPER.createObjectNode().put("actorId", actor).put("key", "card:" + card).put("actionId", action);
        if (roll != null) request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        return request;
    }

    JsonNode splendorRoll(WebSocket ws, Inbox inbox, String actor, String card, String expression) throws Exception {
        ObjectNode input = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", actor)
                .put("expression", expression).put("source", "action,spellcast,card:" + card).put("difficulty", 16);
        ws.sendText(input.toString(), true).join();
        return inbox.next("roll");
    }

    /** A v2 batch of the live (v2) card {@code card}, whose loadout row the test names {@code instance}. */
    ObjectNode k8Batch(String actor, String instance, String name, String kind, String rule, JsonNode roll) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actor).put("rule", rule).put("label", name);
        request.putObject("source").put("key", instance).put("name", name);
        request.putObject("sources").putObject(instance).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        if (roll != null) {
            ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
            reference.set("rolls", roll.path("rolls").deepCopy());
            reference.set("total", roll.path("total").deepCopy());
        }
        return request;
    }

    /** The live sheet of {@code id} with its first loadout card named {@code instance}. */
    ObjectNode k8Card(String id, String instance) throws Exception {
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), id));
        ObjectNode card = (ObjectNode) sheet.path("loadout").path(0);
        assertTrue(card.path("automation").has("rules"), card.path("name").asText() + " ships as v2");
        card.put("instanceId", instance);
        store.saveSheet(campaign.getId(), id, sheet.toString());
        return sheet;
    }

    /** The applyEffect step of a live v2 source's action rule (inside its target loop), as the runtime sends it. */
    static ObjectNode k8Effect(JsonNode automation, String rule) {
        for (JsonNode candidate : automation.path("rules"))
            if (rule.equals(candidate.path("id").asText()))
                for (JsonNode step : candidate.path("steps"))
                    if ("forEach".equals(step.path("type").asText()))
                        for (JsonNode inner : step.path("steps"))
                            if ("applyEffect".equals(inner.path("type").asText())) return (ObjectNode) inner.path("effect").deepCopy();
        throw new AssertionError("No effect in " + rule);
    }

    ObjectNode performanceSheet() throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"name":"Hero","featureRevision":0,"notes":"Keep me","usage":{},"resources":{},
                 "hope":{"on":3,"slots":6},"hp":{"on":0,"slots":6},"stress":{"on":0,"slots":6},
                 "effects":[],"features":[{"name":"Check","automation":{"actions":[
                   {"id":"check","label":"Check","check":{"dice":"1d6","unless":0,"mark":"stress"}}]}}]}
                """);
    }

    HttpResponse<String> sheetRead(String cookie, String actorId) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actorId))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> patchSheet(String cookie, String actorId, JsonNode patch, String version) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actorId))
                .header("Cookie", cookie).header("Content-Type", "application/json").header("X-DMMT-Sheet-Patch", "1");
        if (version != null) request.header("If-Match", version);
        return http.send(request.PUT(HttpRequest.BodyPublishers.ofString(patch.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    ObjectNode bloodSheet(String... ids) throws Exception {
        compendiumDir = catalogs;
        ObjectNode sheet = witchHostSheet();
        sheet.putArray("features");
        var cards = sheet.putArray("loadout");
        for (JsonNode card : TestCatalogs.read(compendiumDir, "domain-cards").path("entries"))
            if (List.of(ids).contains(card.path("id").asText())) cards.add(card.deepCopy());
        return sheet;
    }

    ObjectNode communitySheet(String name) throws Exception {
        compendiumDir = catalogs;
        JsonNode entry = java.util.stream.StreamSupport.stream(
                TestCatalogs.read(compendiumDir, "communities").path("entries").spliterator(), false)
                .filter(item -> name.equals(item.path("name").asText())).findFirst().orElseThrow();
        ObjectNode sheet = MAPPER.createObjectNode().put("level", 3);
        sheet.set("heritage", entry.path("features").deepCopy());
        for (JsonNode feature : sheet.path("heritage")) ((ObjectNode) feature).put("source", "Community - " + name);
        sheet.putObject("usage");
        sheet.putObject("resources");
        sheet.putObject("hope").put("on", 5).put("slots", 6);
        sheet.putObject("hp").put("on", 4).put("slots", 6);
        sheet.putObject("stress").put("on", 3).put("slots", 6);
        sheet.putObject("armorTrack").put("on", 3).put("slots", 6);
        return sheet;
    }

    /** Physical dice: the page simulates throws; returns once the host handled that. */
    void diceReady(WebSocket ws, Inbox inbox) throws Exception {
        ws.sendText("{\"type\":\"diceReady\",\"ready\":true}", true).join();
        ws.sendText("{\"type\":\"clockSync\",\"id\":4242,\"clientSent\":1}", true).join();
        inbox.next("clockSync", node -> node.path("id").asInt() == 4242, "No clock sync");
    }

    /** A page's report of the faces a thrown {@code diceThrow} stopped on. */
    static String diceResult(JsonNode thrown, int... faces) {
        ObjectNode result = MAPPER.createObjectNode().put("type", "diceResult").put("throwId", thrown.path("throwId").asText())
                .put("settledTick", thrown.path("startTick").asLong() + 300);
        for (int face : faces) result.withArray("values").add(face);
        return result.toString();
    }

    /** A POST that may wait for thrown dice: its response arrives once they stopped. */
    java.util.concurrent.CompletableFuture<HttpResponse<String>> postAsync(String cookie, String path, ObjectNode body) {
        return http.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> featureHttp(String cookie, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/feature"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A batch without its label (the browser always sends one) is labelled by its source. */
    HttpResponse<String> automationBatchHttp(String cookie, ObjectNode body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/automation/batch"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(TestBatches.labeled(body).toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    ObjectNode sageArcanaSheet(String... names) throws Exception {
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.putArray("traits").addObject().put("name", "Instinct").put("mod", 3).put("spellcast", true);
        sheet.withArray("traits").addObject().put("name", "Agility").put("mod", 2);
        sheet.putArray("loadout");
        sheet.putArray("vault");
        for (String name : names)
            for (JsonNode card : TestCatalogs.read(compendiumDir, "domain-cards").path("entries"))
                if (name.equals(card.path("name").asText())) sheet.withArray("loadout").add(card.deepCopy());
        assertEquals(names.length, sheet.path("loadout").size());
        return sheet;
    }

    ObjectNode witchHostSheet() throws Exception {
        return (ObjectNode) MAPPER.readTree("""
                {"className":"Witch","hope":{"on":6,"slots":6},"hp":{"on":0,"slots":6},
                 "stress":{"on":0,"slots":6},"traits":[{"name":"Presence","mod":3,"spellcast":true}],
                 "effects":[],"inventory":[],"resources":{},"usage":{},
                 "features":[{"name":"Enchanted Talisman","automation":{
                   "uses":{"max":1,"per":"rest"},
                   "resources":[{"id":"enchanted-talisman","initial":0,"resetOn":"rest","whileEffect":"Enchanted Talisman source"}],
                   "actions":[{"id":"use","label":"Enchanted Talisman","witchAction":"talisman"}]}},
                  {"name":"Walk Between Worlds","automation":{
                   "uses":{"max":1,"per":"rest"},
                   "resources":[{"id":"walk-between-worlds","label":"Walk Between Worlds","initial":0,"whileEffect":"Walk Between Worlds"}],
                   "rollTriggers":[{"id":"enter","label":"Walk Between Worlds","on":"feat:Walk Between Worlds",
                     "when":"success","difficulty":13,"cost":{"stress":1},
                     "steps":[{"op":"clear","resource":"walk-between-worlds","amount":"all"},
                       {"op":"gain","resource":"walk-between-worlds","amount":"@spellcast"},
                       {"op":"effect","effect":{"name":"Walk Between Worlds","kind":"buff","until":"scene","tokenResource":"walk-between-worlds"}}]}]}}]}
                """);
    }

    // The Witch party grants (linked grants, the end on marked HP) are host rules of their v2 sources; they are
    // checked by LinkedGrantsTest, WitchItemsAndLinkedPoolsTest and HostEffectLifecycleTest.

    /**
     * A sheet of {@link #COMMUNITY} with the features of the test class entries {@code entryIds} (a class or its subclass stages), each
     * marked with its source as the Character Mancer marks it.
     */
    ObjectNode classFeatureSheet(String... entryIds) throws Exception {
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (String id : entryIds) {
            JsonNode entry = TestCatalogs.entry("classes", id);
            sheet.put("level", Math.max(sheet.path("level").asInt(), 5));
            for (JsonNode feature : entry.path("features")) {
                ObjectNode learned = feature.deepCopy();
                learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - " + entry.path("name").asText()
                        : "Subclass " + entry.path("stage").asText() + " - " + entry.path("name").asText());
                features.add(learned);
            }
        }
        return sheet;
    }

    // ---- The live v2 counterparts of the six tests pinned to v1 (Tide, Teleport, Fane, Homet, Runic Lock, Slayer) ----

    /** A posted duality roll of the actor with the given source tags whose dice satisfy {@code wanted} (hope, fear or equal), tried up to 80 times. */
    JsonNode rd3Roll(WebSocket ws, Inbox inbox, String actorId, String source, String wanted) throws Exception {
        for (int i = 0; i < 80; i++) {
            ws.sendText("{\"type\":\"roll\",\"kind\":\"duality\",\"expression\":\"2d12+2\",\"source\":\"" + source + "\",\"actorId\":\""
                    + actorId + "\",\"contributions\":[{\"label\":\"Hope\",\"expression\":\"1d12\"},{\"label\":\"Fear\",\"expression\":\"1d12\"},"
                    + "{\"label\":\"Modifier\",\"expression\":\"2\"}]}", true).join();
            JsonNode candidate = inbox.next("roll");
            int hope = candidate.path("rolls").path(0).asInt(), fear = candidate.path("rolls").path(1).asInt();
            if ("any".equals(wanted) || "hope".equals(wanted) && hope > fear || "fear".equals(wanted) && fear > hope || "equal".equals(wanted) && hope == fear)
                return candidate;
        }
        throw new AssertionError("No " + wanted + " roll in 80 tries.");
    }

    ObjectNode rd3Batch(String actorId, String rule, String key, String kind, String name, JsonNode roll) {
        ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId).put("rule", rule).put("label", name);
        request.putObject("source").put("key", key).put("name", name);
        request.putObject("sources").putObject(key).putNull("expected").put("kind", kind).put("name", name);
        request.putArray("operations");
        ObjectNode reference = request.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        reference.set("rolls", roll.path("rolls").deepCopy());
        if (roll.has("total")) reference.set("total", roll.path("total").deepCopy());
        return request;
    }

    void rd3Pool(ObjectNode request, String key, String actorId, String pool, int before, int amount) {
        ObjectNode change = request.withArray("operations").addObject().put("type", "change");
        change.putObject("resource").putObject("resource").put("actor", actorId).put("pool", pool);
        change.put("operation", "gain").put("requested", amount).put("amount", amount).put("before", before).put("after", before + amount);
    }

    void rd3SetInstance(ObjectNode sheet, String list, String name, String instanceId) {
        for (JsonNode row : sheet.path(list)) if (name.equals(row.path("name").asText())) ((ObjectNode) row).put("instanceId", instanceId);
    }

    ObjectNode claimsCard(String name, String instanceId, JsonNode automation) {
        ObjectNode card = MAPPER.createObjectNode().put("name", name).put("domain", "Valor").put("level", 1).put("type", "Ability")
                .put("instanceId", instanceId);
        // The card's rules get their required texts, named by the card.
        card.set("automation", TestTexts.filled(automation, name));
        return card;
    }

    JsonNode savedRoll(JsonNode roll) throws Exception {
        return store.historyTail(campaign.getId(), 50).stream().filter(entry -> entry.path("id").asLong() == roll.path("id").asLong()
                && entry.path("ts").asLong() == roll.path("ts").asLong()).findFirst().orElseThrow();
    }

    JsonNode postDualityRoll(WebSocket ws, Inbox inbox, String actorId, JsonNode spec) throws Exception {
        String expression = spec.path("expression").asText();
        int modifier = expression.contains("+") ? Integer.parseInt(expression.substring(expression.indexOf('+') + 1)) : 0;
        for (int i = 0; i < 40; i++) {
            ObjectNode request = MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("expression", expression)
                    .put("source", spec.path("source").asText()).put("actorId", actorId);
            if (spec.has("difficulty")) request.put("difficulty", spec.path("difficulty").asInt());
            var contributions = request.putArray("contributions");
            contributions.addObject().put("label", "Hope").put("expression", "1d12");
            contributions.addObject().put("label", "Fear").put("expression", "1d12");
            if (modifier != 0) contributions.addObject().put("label", "Modifier").put("expression", String.valueOf(modifier));
            ws.sendText(request.toString(), true).join();
            JsonNode roll = inbox.next("roll");
            int hope = roll.path("rolls").path(0).asInt(), fear = roll.path("rolls").path(1).asInt();
            boolean ok = switch (spec.path("need").asText()) {
                case "failed" -> hope != fear;
                case "hope" -> hope > fear;
                default -> true;
            };
            if (ok) return roll;
        }
        throw new AssertionError("No roll met " + spec);
    }

    String allyCookie(String id) throws Exception {
        campaign.getPlayers().add(Campaign.Player.builder().id(id).name("Ally")
                .passwordHash(PasswordHasher.hash("secret", 64, 1, 1)).build());
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"" + id + "\",\"password\":\"secret\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    }

    // ---- chat claims over the real host path ----

    static ObjectNode claimSheet(int hope, int stress, int hp) {
        ObjectNode sheet = MAPPER.createObjectNode().put("level", 1);
        sheet.putObject("hope").put("on", hope).put("slots", 6);
        sheet.putObject("hp").put("on", hp).put("slots", 6);
        sheet.putObject("stress").put("on", stress).put("slots", 6);
        sheet.putObject("armorTrack").put("on", 0).put("slots", 6);
        sheet.putObject("usage");
        sheet.putObject("resources");
        for (String field : List.of("effects", "features", "heritage", "loadout", "vault", "inventory")) sheet.putArray(field);
        return sheet;
    }

    /** The inviting run's report: the host attaches the rule's claims to it. */
    static ObjectNode inviting(ObjectNode request, String title, String key, String rule) {
        ObjectNode report = request.withArray("reports").addObject().put("title", title);
        report.putArray("lines");
        report.putObject("invite").put("rule", rule).put("source", key);
        return request;
    }

    JsonNode savedSheet(String id) throws Exception {
        return MAPPER.readTree(store.loadSheet(campaign.getId(), id));
    }

    static boolean containsText(JsonNode values, String text) {
        for (JsonNode value : values) if (text.equals(value.asText())) return true;
        return false;
    }

    static long seedWhere(java.util.function.Predicate<java.util.Random> test) {
        long seed = 0;
        while (!test.test(new java.util.Random(seed))) seed++;
        return seed;
    }

    void diceSeed(long seed) {
        server.session().dice.diceRandom.setSeed(seed);
    }

    ObjectNode transformationSheet(String name) throws Exception {
        ObjectNode sheet = communitySheet(COMMUNITY);
        JsonNode entry = java.util.stream.StreamSupport.stream(
                TestCatalogs.read(compendiumDir, "transformations").path("entries").spliterator(), false)
                .filter(item -> name.equals(item.path("name").asText())).findFirst().orElseThrow();
        sheet.put("transformation", name);
        sheet.set("heritage", entry.path("features").deepCopy());
        for (JsonNode feature : sheet.path("heritage")) ((ObjectNode) feature).put("source", "Transformation - " + name);
        sheet.putArray("effects");
        return sheet;
    }

    JsonNode deathEntry(String file, String name) throws Exception {
        for (JsonNode entry : TestCatalogs.read(compendiumDir, file).path("entries"))
            if (name.equals(entry.path("name").asText())) return entry.deepCopy();
        throw new AssertionError("Missing catalog entry " + name);
    }

    HttpResponse<String> saveDeathSheet(String cookie, String actor, ObjectNode sheet) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actor))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    String dmCompendiumData() throws Exception {
        compendiumDir = temp.resolve("dm-compendium");
        java.nio.file.Files.createDirectories(compendiumDir);
        // Hosting (re)starts only with the catalog folder's shared texts file.
        java.nio.file.Files.copy(TestCatalogs.ROOT.resolve(TextCatalog.FILE), compendiumDir.resolve(TextCatalog.FILE));
        java.nio.file.Files.writeString(compendiumDir.resolve("items.json"), """
                {"category":"items","label":"Items","entries":[{"id":"torch","name":"Host torch","text":"Light.","automation":{"rules":[]}}]}
                """);
        java.nio.file.Files.writeString(compendiumDir.resolve("domain-cards.json"), """
                {"category":"domain-cards","label":"Domain cards","entries":[{"id":"spell","name":"Host spell","domain":"Grace","level":1,"cardType":"Spell","text":"Spell.","recall":2}]}
                """);
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Hero").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("unowned").name("NPC").build());
        store.saveSheet(campaign.getId(), "target", """
                {"className":"Bard","inventory":[],"carriedArmor":[],"carriedWeapons":[],"loadout":[],"vault":[],
                "traits":[{"name":"Presence","spellcast":true}],"notes":"Keep me"}
                """);
        return URI.create(server.dmCompendiumUrl()).getFragment();
    }

    HttpResponse<String> rewardHttp(String cookie, String actorId, JsonNode roll) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> rewardHttp(String cookie, String actorId, JsonNode roll, String source, String rule) throws Exception {
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        body.putObject("roll").put("id", roll.path("id").asLong()).put("ts", roll.path("ts").asLong());
        body.putArray("bonuses").addObject().put("source", source).put("rule", rule);
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/roll-reward"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    ObjectNode weaponSheet(String... weaponIds) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("gunner").name("Gunner").ownerId(playerId()).build());
        ObjectNode sheet = communitySheet(COMMUNITY);
        var weapons = sheet.putArray("activeWeapons");
        for (JsonNode entry : TestCatalogs.read(compendiumDir, "weapons").path("entries"))
            if (List.of(weaponIds).contains(entry.path("id").asText()))
                weapons.addObject().put("name", entry.path("name").asText())
                        .put("slot", "secondary".equals(entry.path("weapon").path("slot").asText()) ? "Secondary" : "Primary")
                        .put("range", entry.path("weapon").path("range").asText())
                        .set("automation", entry.path("automation").deepCopy());
        sheet.putArray("effects");
        store.saveSheet(campaign.getId(), "gunner", sheet.toString());
        return sheet;
    }

    static long seedFor(java.util.function.Predicate<java.util.Random> matches) {
        long seed = 0;
        while (!matches.test(new java.util.Random(seed))) seed++;
        return seed;
    }

    ObjectNode rewardRoll(long id, int hope, int fear) throws Exception {
        ObjectNode roll = MAPPER.createObjectNode().put("type", "roll").put("id", id).put("ts", 1234)
                .put("fromId", playerId()).put("actorId", "reward-actor").put("kind", "duality")
                .put("rewardClaimed", false);
        roll.putArray("rolls").add(hope).add(fear);
        store.appendHistoryChecked(campaign.getId(), roll);
        return roll;
    }

    void rewardSheet(int hope, int stress) throws Exception {
        ObjectNode sheet = MAPPER.createObjectNode().put("featureRevision", 0);
        sheet.putObject("hope").put("on", hope).put("slots", 6);
        sheet.putObject("stress").put("on", stress).put("slots", 6);
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
    }

    ObjectNode state(String mapId, double tokenX) {
        ObjectNode state = MAPPER.createObjectNode();
        state.put("mapId", mapId).put("levelId", "l1");
        state.putArray("walls");
        state.putArray("tokens").addObject().put("id", "t1").put("x", tokenX).put("y", 0);
        return state;
    }

    String playerCookie(Campaign.Player player) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.createObjectNode()
                                .put("playerId", player.getId()).put("password", "secret").toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    }
}
