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
    volatile boolean drawingSupported;
    final List<String> mapPings = new java.util.concurrent.CopyOnWriteArrayList<>();
    final List<String> portals = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile OnlineSessionServer.MoveResult portalResult = OnlineSessionServer.MoveResult.accepted();
    final List<Double> rotations = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile Path compendiumDir;
    /** Set by a test of the shipped-texts fallback: a hosted folder without texts then gets the shipped file, as in production. */
    volatile boolean shippedTextsFallback;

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
                        Path folder = compendiumDir;
                        // A catalog folder a test hosts without texts gets the test texts, never the shipped file (which hosting
                        // would copy in), unless the test checks that fallback itself.
                        if (folder != null && !shippedTextsFallback && java.nio.file.Files.isDirectory(folder)
                                && !java.nio.file.Files.exists(folder.resolve(TextCatalog.FILE))) {
                            try {
                                java.nio.file.Files.copy(TestCatalogs.ROOT.resolve(TextCatalog.FILE), folder.resolve(TextCatalog.FILE));
                            } catch (java.io.IOException e) {
                                throw new java.io.UncheckedIOException(e);
                            }
                        }
                        return folder;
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

    JsonNode rewardDamage(String actorId, Path folder, String riseId, String effectOptionId) throws Exception {
        return rewardDamage(actorId, folder, riseId, effectOptionId, 3);
    }

    JsonNode rewardDamage(String actorId, Path folder, String riseId, String effectOptionId, int valorCards) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Touched").ownerId(playerId()).build());
        ObjectNode before = witchHostSheet();
        before.putArray("features");
        var cards = before.putArray("loadout");
        for (JsonNode card : TestCatalogs.read(folder, "domain-cards").path("entries"))
            if (List.of("test-rise-card", "blood-touched", "valor-touched").contains(card.path("id").asText()))
                cards.add(((ObjectNode) card.deepCopy()).put("instanceId", "card-" + card.path("id").asText()));
        for (int i = 1; i <= 3; i++) cards.addObject().put("name", "Blood card " + i).put("domain", "Blood");
        for (int i = 1; i <= valorCards; i++) cards.addObject().put("name", "Valor card " + i).put("domain", "Valor");
        // Reservoir Plate's Overflowing as the folder holds it (v1 overflowHope, or the live v2 armor.cleared rule).
        ObjectNode armor = before.putObject("activeArmor").put("name", "Reservoir Plate").put("score", 3).put("instanceId", "armor-reservoir");
        for (JsonNode entry : TestCatalogs.read(folder, "armor").path("entries"))
            if ("reservoir-plate".equals(entry.path("id").asText())) {
                armor.set("feature", entry.path("feature").deepCopy());
                armor.set("automation", entry.path("automation").deepCopy());
            }
        assertTrue(armor.has("automation"));
        before.putObject("armorTrack").put("on", 0).put("slots", 3);
        before.withObject("/stress").put("on", 3);
        before.withObject("/hope").put("on", 2).put("slots", 6);
        // The held Soulweave Cloak effect (its passive physical resistance), as the item's action applies it in each version.
        JsonNode cloak = null;
        for (JsonNode item : TestCatalogs.read(folder, "items").path("entries"))
            if ("soulweave-cloak".equals(item.path("id").asText())) cloak = item.path("automation");
        assertNotNull(cloak);
        ObjectNode effect = null;
        java.util.ArrayDeque<JsonNode> queue = new java.util.ArrayDeque<>(List.of(cloak));
        while (!queue.isEmpty()) {
            JsonNode node = queue.poll();
            if (node.isObject() && "Incorporeal (Soulweave Cloak)".equals(node.path("name").asText()) && node.has("kind")) effect = node.deepCopy();
            node.forEach(queue::add);
        }
        assertNotNull(effect);
        if (effect.has("duration")) effect.set("until", effect.remove("duration"));
        effect.put("id", "cloak").put("source", "Soulweave Cloak");
        before.withArray("effects").add(effect);
        store.saveSheet(campaign.getId(), actorId, before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", 2);
        damage.set("sheet", next);
        damage.putObject("input").put("damage", 20).put("type", "physical").putArray("selected");
        ObjectNode result = damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 2)
                .put("hpBeforeReplace", 2).put("final", 2).put("damage", 10);
        var applied = result.putArray("applied");
        applied.addObject().put("key", "card:Test Rise Card").put("id", riseId);
        applied.addObject().put("key", "effect:cloak").put("id", effectOptionId);
        if (guardedCookie == null) guardedCookie = cookie();
        var response = featureHttp(guardedCookie, body);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
    }

    JsonNode l2bDamage(String actorId, String automation, String prefix) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Guarded").ownerId(playerId()).build());
        ObjectNode before = bloodSheet();
        before.putObject("armorTrack").put("on", 0).put("slots", 6);
        before.withObject("/stress").put("on", 3);
        before.withObject("/hope").put("on", 4);
        before.withArray("features").addObject().put("name", "Guard").set("automation", MAPPER.readTree(automation));
        store.saveSheet(campaign.getId(), actorId, before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", 2);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 20).put("type", "physical").put("recovery", "stress");
        input.putArray("selected").add("feat:Guard/" + prefix + "paid");
        input.putObject("quantities").put("feat:Guard/" + prefix + "paid", 2);
        ObjectNode result = damage.putObject("result").put("armorUsed", 0).put("armorMarked", 0).put("hp", 2)
                .put("hpBeforeReplace", 2).put("final", 2);
        var applied = result.putArray("applied");
        for (String id : List.of("paid", "rec", "clr")) applied.addObject().put("key", "feat:Guard").put("id", prefix + id);
        if (guardedCookie == null) guardedCookie = cookie();
        var response = featureHttp(guardedCookie, body);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
    }

    JsonNode guardedDamage(String actorId, String automation, String paid, String plate) throws Exception {
        var response = guardedDamageResponse(actorId, automation, true, paid, plate);
        assertEquals(200, response.statusCode(), response.body());
        return MAPPER.readTree(store.loadSheet(campaign.getId(), actorId));
    }

    java.net.http.HttpResponse<String> guardedDamageResponse(String actorId, String automation, boolean armor, String paid,
                                                                      String plate) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id(actorId).name("Guarded").ownerId(playerId()).build());
        ObjectNode before = bloodSheet("test-rise-card");
        before.putObject("armorTrack").put("on", 0).put("slots", 6);
        before.withObject("/stress").put("on", 1);
        before.withObject("/hope").put("on", 6);
        // An actor ID ending in "-armor" holds the source as its equipped armor (key armor:Guard, category inferred from the key).
        boolean armorSlot = actorId.endsWith("-armor");
        if (armorSlot) before.putObject("activeArmor").put("name", "Guard").put("score", 3).put("major", 5).put("severe", 11)
                .put("tier", 1).set("automation", MAPPER.readTree(automation));
        else before.withArray("features").addObject().put("name", "Guard").set("automation", MAPPER.readTree(automation));
        String key = armorSlot ? "armor:Guard" : "feat:Guard";
        store.saveSheet(campaign.getId(), actorId, before.toString());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
        ObjectNode damage = body.putObject("incomingDamage").put("report", "Damage taken.");
        ObjectNode next = before.deepCopy();
        next.withObject("/hp").put("on", 2);
        next.withObject("/armorTrack").put("on", armor ? 1 : 0);
        damage.set("sheet", next);
        ObjectNode input = damage.putObject("input").put("damage", 20).put("type", "physical").put("armor", armor);
        input.putArray("selected").add(key + "/" + paid);
        ObjectNode result = damage.putObject("result").put("armorUsed", armor ? 1 : 0).put("armorMarked", armor ? 1 : 0)
                .put("hp", 2).put("hpBeforeReplace", 2).put("final", 2);
        var applied = result.putArray("applied");
        applied.addObject().put("key", "card:Test Rise Card").put("id", "mitigation-rise");
        applied.addObject().put("key", key).put("id", paid);
        applied.addObject().put("key", key).put("id", plate);
        if (guardedCookie == null) guardedCookie = cookie();
        return featureHttp(guardedCookie, body);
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

    ObjectNode warriorSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.put("className", "Warrior").put("subclass", "Call of the " + subclass).put("level", 5);
        sheet.putObject("proficiency").put("on", 3).put("slots", 6);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : TestCatalogs.read(compendiumDir, "classes").path("entries"))
            if ("warrior".equals(entry.path("id").asText()) || entry.path("id").asText().startsWith("warrior-call-of-the-" + subclass.toLowerCase(java.util.Locale.ROOT))) {
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Warrior"
                            : "Subclass " + entry.path("stage").asText() + " - Call of the " + subclass);
                    features.add(learned);
                }
            }
        return sheet;
    }

    ObjectNode bardSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.put("className", "Bard").put("subclass", subclass).put("level", 5);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : TestCatalogs.read(compendiumDir, "classes").path("entries")) {
            if ("bard".equals(entry.path("id").asText()) || entry.path("id").asText().startsWith("bard-" + subclass.toLowerCase(java.util.Locale.ROOT))) {
                for (JsonNode feature : entry.path("features")) {
                    ObjectNode learned = feature.deepCopy();
                    learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Bard"
                            : "Subclass " + entry.path("stage").asText() + " - " + subclass);
                    features.add(learned);
                }
            }
        }
        return sheet;
    }

    void guardianBuff(ObjectNode sheet, String featureName) {
        for (JsonNode feature : sheet.path("features")) {
            if (!featureName.equals(feature.path("name").asText())) continue;
            ObjectNode effect = feature.path("automation").path("actions").path(0).path("steps").path(0).path("effect").deepCopy();
            effect.put("id", "guardian-buff");
            sheet.withArray("effects").add(effect);
        }
    }

    ObjectNode seraphSheet(String subclass) throws Exception {
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.put("className", "Seraph").put("subclass", subclass).put("level", 8);
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        String prefix = "seraph-" + subclass.toLowerCase(java.util.Locale.ROOT).replace(' ', '-') + "-";
        for (JsonNode entry : TestCatalogs.read(compendiumDir, "classes").path("entries")) {
            if (!"seraph".equals(entry.path("id").asText()) && !entry.path("id").asText().startsWith(prefix)) continue;
            for (JsonNode feature : entry.path("features")) {
                ObjectNode learned = feature.deepCopy();
                learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Seraph"
                        : "Subclass " + entry.path("stage").asText() + " - " + subclass);
                features.add(learned);
            }
        }
        return sheet;
    }

    ObjectNode sorcererSheet() throws Exception {
        ObjectNode sheet = communitySheet(COMMUNITY);
        sheet.put("className", "Sorcerer").put("subclass", "Primal Origin");
        sheet.putArray("effects");
        var features = sheet.putArray("features");
        for (JsonNode entry : TestCatalogs.read(compendiumDir, "classes").path("entries")) {
            if (!"sorcerer".equals(entry.path("id").asText()) && !entry.path("id").asText().startsWith("sorcerer-primal-origin-")) continue;
            for (JsonNode feature : entry.path("features")) {
                ObjectNode learned = feature.deepCopy();
                learned.put("source", "class".equals(entry.path("kind").asText()) ? "Class feature - Sorcerer"
                        : "Subclass " + entry.path("stage").asText() + " - Primal Origin");
                features.add(learned);
            }
        }
        sheet.putArray("activeWeapons").addObject().put("name", "Wand").put("damageType", "magic");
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

    // ---- v2 chat claims over the real host path, against v1's claim path ----
    // The claim batches are the ones the claimant's sheet sends for the converted claim rules (g3b2-claims.json, produced and
    // checked by web/src/daggerheart/g3b2-claims.test.ts); only the report's message identity and the claimant are filled in.

    JsonNode g3b2Fixture() throws Exception {
        return MAPPER.readTree(getClass().getResourceAsStream("/daggerheart/automation-v2/g3b2-claims.json"));
    }

    JsonNode g3b2Converted(String id) throws Exception {
        for (JsonNode entry : g3b2Fixture().path("converted")) if (id.equals(entry.path("id").asText())) return entry.path("automation");
        throw new AssertionError(id);
    }

    JsonNode g3b2Claim(String name) throws Exception {
        for (JsonNode item : g3b2Fixture().path("claims")) if (name.equals(item.path("name").asText())) return item;
        throw new AssertionError(name);
    }

    /** The fixture's claim batch of case {@code name} for the report {@code message}, sent by {@code claimant}. */
    ObjectNode fixtureClaim(String name, JsonNode message, String claimant) throws Exception {
        String text = g3b2Claim(name).path("batch").toString();
        if (!"ally".equals(claimant)) text = text.replace("\"ally\"", "\"" + claimant + "\"");
        ObjectNode batch = (ObjectNode) MAPPER.readTree(text);
        batch.remove("requestId");
        ((ObjectNode) batch.path("claim").path("message")).put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
        return batch;
    }

    /** The claimant sheet of fixture case {@code name}: the tracks (and effects) its claim batch was produced from. */
    String fixtureClaimant(String name) throws Exception {
        JsonNode item = g3b2Claim(name);
        JsonNode values = item.path("claimant");
        ObjectNode sheet = claimSheet(values.path("hope").asInt(), values.path("stress").asInt(), values.path("hp").asInt());
        if (item.has("effects")) sheet.set("effects", item.path("effects").deepCopy());
        return sheet.toString();
    }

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

    String closeKnitReport(ObjectNode texts) throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("source").name("Giver").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("target").name("Ally").ownerId(playerId()).build());
        ObjectNode source = communitySheet("Hearthborne");
        ObjectNode target = source.deepCopy();
        ((ObjectNode) target.path("hope")).put("on", 1);
        store.saveSheet(campaign.getId(), "source", source.toString());
        store.saveSheet(campaign.getId(), "target", target.toString());
        if (texts != null) {
            ObjectNode catalog = (ObjectNode) TestCatalogs.read(catalogs, "communities.json");
            for (JsonNode community : catalog.path("entries"))
                for (JsonNode feature : community.path("features"))
                    if ("Close-Knit".equals(feature.path("name").asText()))
                        ((ObjectNode) feature.path("automation").path("actions").get(0)).set("texts", texts);
            compendiumDir = temp.resolve("texts-compendium");
            java.nio.file.Files.createDirectories(compendiumDir);
            java.nio.file.Files.writeString(compendiumDir.resolve("communities.json"), catalog.toString());
        }
        String cookie = cookie();
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            ObjectNode request = MAPPER.createObjectNode().put("actorId", "source").put("key", "feat:Close-Knit")
                    .put("actionId", "use").put("targetActorId", "target").put("amount", 3);
            var result = featureHttp(cookie, request);
            assertEquals(200, result.statusCode(), result.body());
            return inbox.next("chat").path("text").asText();
        } finally { ws.abort(); }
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

    ObjectNode companionRewardSheet() throws Exception {
        compendiumDir = catalogs;
        rewardSheet(1, 3);
        ObjectNode sheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "reward-actor"));
        var features = sheet.putArray("features");
        for (JsonNode entry : TestCatalogs.read(compendiumDir, "classes").path("entries"))
            if ("ranger-beastbound-foundation".equals(entry.path("id").asText()))
                for (JsonNode feature : entry.path("features")) features.add(feature.deepCopy());
        features.addObject().put("name", "Pummeljoy");
        ObjectNode companion = sheet.putObject("companion").put("name", "Ash").put("attack", "Bite").put("range", "Melee");
        companion.putObject("stress").put("on", 0).put("slots", 3);
        sheet.putArray("effects");
        sheet.putObject("usage");
        store.saveSheet(campaign.getId(), "reward-actor", sheet.toString());
        return sheet;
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

    JsonNode catalogAutomation(String file, String id) throws Exception {
        for (JsonNode entry : TestCatalogs.read(catalogs, file).path("entries"))
            if (id.equals(entry.path("id").asText())) return entry.path("automation");
        throw new AssertionError(id);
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
