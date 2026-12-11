package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Character sheets over HTTP: reads, full and patch saves, versions, renames, DM sheets and imports. */
class OnlineServerSheetsTest extends OnlineServerTestBase {
    @Test
    void torchInventoryMigratesAndVersionedDeletesSynchronizeBothSurfaces() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("torch-hero").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = performanceSheet();
        initial.putArray("inventory").addObject().put("name", "Test Linked Lantern").put("type", "gear").put("qty", 3);
        initial.putArray("activeWeapons");
        initial.putArray("carriedWeapons");
        store.saveSheet(campaign.getId(), "torch-hero", initial.toString());
        String cookie = cookie();
        JsonNode loaded = MAPPER.readTree(sheetRead(cookie, "torch-hero").body());
        assertEquals(3, loaded.path("sheet").path("carriedWeapons").size());
        ObjectNode patch = MAPPER.createObjectNode();
        ArrayNode weapons = loaded.path("sheet").withArray("carriedWeapons").deepCopy();
        weapons.remove(0);
        patch.putArray("removed");
        patch.putObject("fields").set("carriedWeapons", weapons);
        var saved = patchSheet(cookie, "torch-hero", patch, loaded.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "torch-hero"));
        assertEquals(2, stored.path("inventory").get(0).path("qty").asInt());
        assertEquals(2, stored.path("carriedWeapons").size());
        loaded = MAPPER.readTree(sheetRead(cookie, "torch-hero").body());
        patch = MAPPER.createObjectNode();
        patch.putArray("removed");
        patch.putObject("fields").putArray("inventory");
        saved = patchSheet(cookie, "torch-hero", patch, loaded.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "torch-hero"));
        assertTrue(stored.path("inventory").isEmpty());
        assertTrue(stored.path("carriedWeapons").isEmpty());
    }

    @Test
    void demiplaneImportRequiresAnOwnedEnabledUncreatedActorAndRejectsArbitraryUrls() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("new").name("New").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Other").ownerId("someone-else").build());
        String cookie = cookie();
        assertEquals(401, demiplaneRequest(null, "new", "{\"url\":\"https://localhost/\"}").statusCode());
        assertEquals(403, demiplaneRequest(cookie, "other", "{\"url\":\"https://localhost/\"}").statusCode());
        assertEquals(403, demiplaneRequest(cookie, "missing", "{\"url\":\"https://localhost/\"}").statusCode());
        campaign.actor("new").setDisabled(true);
        assertEquals(403, demiplaneRequest(cookie, "new", "{\"url\":\"https://localhost/\"}").statusCode());
        campaign.actor("new").setDisabled(false);
        store.saveSheet(campaign.getId(), "new", "{\"className\":\"Bard\",\"mancer\":{\"done\":true}}");
        assertEquals(409, demiplaneRequest(cookie, "new", "{\"url\":\"https://localhost/\"}").statusCode());
        store.saveSheet(campaign.getId(), "new", "{\"className\":\"\",\"mancer\":{\"done\":false}}");
        HttpResponse<String> rejected = demiplaneRequest(cookie, "new", "{\"url\":\"https://localhost/\"}");
        assertEquals(400, rejected.statusCode(), rejected.body());
        assertTrue(rejected.body().contains("app.demiplane.com"));
        assertEquals("no-store", rejected.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(400, demiplaneRequest(cookie, "new", "{}").statusCode());
        assertEquals(400, demiplaneRequest(cookie, "new", "{").statusCode());
        assertEquals(413, demiplaneRequest(cookie, "new", "{\"url\":\"" + "x".repeat(4096) + "\"}").statusCode());
        assertFalse(MAPPER.readTree(store.loadSheet(campaign.getId(), "new")).path("mancer").path("done").asBoolean());
        String grant = URI.create(server.dmSheetUrl("new")).getFragment();
        for (String id : List.of("new", "other")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/sheet/" + id + "/demiplane"))
                    .header("Authorization", "Bearer " + grant).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"url\":\"https://localhost/\"}"));
            assertEquals(id.equals("new") ? 400 : 403,
                    http.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    @Test
    void demiplaneRecreatedSheetsPersistThroughNormalVersionChecksAndRenameTheActor() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("new").name("New actor").ownerId(playerId()).build());
        store.save(campaign);
        String cookie = cookie();
        String version = MAPPER.readTree(sheetRead(cookie, "new").body()).path("version").asText();
        ObjectNode imported = (ObjectNode) MAPPER.readTree("""
                {"name":"Imported hero","className":"Bard","subclass":"Wordsmith","ancestry":"Elf","community":"Slyborne",
                 "level":3,"mancer":{"done":true},"features":[],"heritage":[],"effects":[],"usage":{},
                 "loadout":[],"vault":[],"activeWeapons":[],"carriedWeapons":[],"carriedArmor":[],"inventory":[],
                 "hp":{"slots":8,"total":12,"on":2},"stress":{"slots":6,"total":12,"on":1},
                 "hope":{"slots":6,"total":6,"on":3},"armorTrack":{"slots":0,"total":12,"on":0},
                 "levelUps":[{"level":2,"advancements":[{"type":"traits","traits":["Presence","Instinct"]},
                  {"type":"card","card":"Book of Sitil"}],"card":"Book of Ava","experience":"Traveler"},
                  {"level":3,"advancements":[{"type":"hp"},{"type":"hp"}],"card":"Book of Norai"}]}
                """);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/new"))
                .header("Cookie", cookie).header("Content-Type", "application/json").header("If-Match", version);
        HttpResponse<String> saved = http.send(request.PUT(HttpRequest.BodyPublishers.ofString(imported.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("Imported hero", campaign.actor("new").getName());
        JsonNode reopened = MAPPER.readTree(sheetRead(cookie, "new").body()).path("sheet");
        assertTrue(reopened.path("mancer").path("done").asBoolean());
        assertEquals(3, reopened.path("level").asInt());
        assertEquals(2, reopened.path("levelUps").size());
        assertEquals(8, reopened.path("hp").path("slots").asInt());
        assertEquals(409, http.send(request.PUT(HttpRequest.BodyPublishers.ofString(imported.toString())).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals("Imported hero", MAPPER.readTree(store.loadSheet(campaign.getId(), "new")).path("name").asText());
    }

    private HttpResponse<String> demiplaneRequest(String cookie, String actorId, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/" + actorId + "/demiplane"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) request.header("Cookie", cookie);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sheetReadsSkipThePartyPassWhileNoSheetCatalogOrActorChanged() throws Exception {
        // Hosting settles the party in the background as it starts; this test changes the party afterwards.
        server.awaitStartupWork();
        campaign.getActors().add(Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "performance", performanceSheet().toString());
        String cookie = cookie();
        assertEquals(200, sheetRead(cookie, "performance").statusCode());
        assertEquals(1, server.sheetDiagnostics().normalizations(), "The first read settles the party.");
        assertEquals(200, sheetRead(cookie, "performance").statusCode());
        assertEquals(0, server.sheetDiagnostics().normalizations(), "Nothing changed: the read skips the party pass.");

        ObjectNode edited = performanceSheet();
        edited.put("notes", "Edited in the file");
        store.saveSheet(campaign.getId(), "performance", edited.toString());
        assertEquals("Edited in the file", MAPPER.readTree(sheetRead(cookie, "performance").body()).path("sheet").path("notes").asText());
        assertEquals(1, server.sheetDiagnostics().normalizations(), "A changed sheet file settles the party again.");
        sheetRead(cookie, "performance");
        assertEquals(0, server.sheetDiagnostics().normalizations());

        campaign.getActors().add(Campaign.Actor.builder().id("second").name("Second").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "second", performanceSheet().toString());
        sheetRead(cookie, "performance");
        assertEquals(1, server.sheetDiagnostics().normalizations(), "A new party member settles the party again.");
    }

    @Test
    void thePartyPassHydratesOnlySheetsWhoseFileOrCatalogsChanged() throws Exception {
        server.awaitStartupWork();
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("second").name("Second").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "performance", performanceSheet().toString());
        store.saveSheet(campaign.getId(), "second", performanceSheet().toString());
        String cookie = cookie();
        sheetRead(cookie, "performance");

        ObjectNode edited = performanceSheet();
        edited.put("notes", "Edited in the file");
        store.saveSheet(campaign.getId(), "performance", edited.toString());
        assertEquals(200, sheetRead(cookie, "performance").statusCode());
        assertEquals(1, server.sheetDiagnostics().normalizations());
        assertEquals(1, server.sheetDiagnostics().keptSheetHits(), "The unchanged party member is not hydrated again.");

        Path catalogFile;
        try (var files = Files.walk(catalogs)) {
            catalogFile = files.filter(file -> file.toString().endsWith(".json") && Files.isRegularFile(file)).findFirst().orElseThrow();
        }
        Files.writeString(catalogFile, Files.readString(catalogFile) + "\n");
        edited.put("notes", "Edited again");
        store.saveSheet(campaign.getId(), "performance", edited.toString());
        assertEquals(200, sheetRead(cookie, "performance").statusCode());
        assertEquals(1, server.sheetDiagnostics().normalizations());
        assertEquals(0, server.sheetDiagnostics().keptSheetHits(), "A changed catalog file hydrates every sheet again.");
    }

    @Test
    void compactSheetSavesRequireCurrentVersionAndRetainAllNormalValidation() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), "performance", performanceSheet().toString());
        String cookie = cookie();
        JsonNode baseline = MAPPER.readTree(sheetRead(cookie, "performance").body());
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("notes", "Compact edit");
        patch.putArray("removed").add("usage");
        assertEquals(428, patchSheet(cookie, "performance", patch, null).statusCode());
        assertEquals(400, patchSheet(cookie, "performance", patch, "invalid").statusCode());
        var saved = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode current = MAPPER.readTree(saved.body());
        assertEquals("Compact edit", current.path("sheet").path("notes").asText());
        assertEquals(baseline.path("sheet").path("features"), current.path("sheet").path("features"));
        assertFalse(current.path("sheet").has("usage"));
        assertEquals(1, server.sheetDiagnostics().normalizations(), "Saving must not normalize again to construct its response.");
        assertTrue(server.sheetDiagnostics().hydrationCacheHits() > 0);
        var stale = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(409, stale.statusCode());
        assertEquals(current.path("version"), MAPPER.readTree(stale.body()).path("version"));
        ObjectNode invalid = patch.deepCopy();
        invalid.withObject("/fields").put("featureRevision", 999);
        assertEquals(409, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        invalid = patch.deepCopy();
        invalid.withObject("/fields").put("name", "");
        assertEquals(400, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        invalid = patch.deepCopy();
        invalid.withObject("/fields").put("__proto__", "bad");
        assertEquals(400, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        invalid = patch.deepCopy();
        invalid.withArray("removed").add("notes");
        assertEquals(400, patchSheet(cookie, "performance", invalid, current.path("version").asText()).statusCode());
        assertEquals(current.path("version"), MAPPER.readTree(sheetRead(cookie, "performance").body()).path("version"));
    }

    @Test
    void compactSavesBoundReconstructedSizeAndDetectIndependentSameRevisionWrites() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = performanceSheet().put("largeNotes", "a".repeat(SheetStore.MAX_SHEET_BYTES / 2 + 24_000));
        store.saveSheet(campaign.getId(), "performance", initial.toString());
        String cookie = cookie();
        JsonNode baseline = MAPPER.readTree(sheetRead(cookie, "performance").body());
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("otherNotes", "b".repeat(SheetStore.MAX_SHEET_BYTES / 2 + 24_000));
        patch.putArray("removed");
        var oversized = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(413, oversized.statusCode(), oversized.body());
        assertEquals(baseline.path("version"), MAPPER.readTree(sheetRead(cookie, "performance").body()).path("version"));
        ObjectNode independent = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "performance"));
        independent.withObject("/stress").put("on", 2);
        java.nio.file.Files.writeString(store.root().resolve(campaign.getId()).resolve("sheets").resolve("performance.json"),
                independent.toString());
        patch.withObject("/fields").removeAll().put("notes", "Stale edit");
        var stale = patchSheet(cookie, "performance", patch, baseline.path("version").asText());
        assertEquals(409, stale.statusCode(), stale.body());
        JsonNode fresh = MAPPER.readTree(stale.body());
        assertEquals(2, fresh.path("sheet").path("stress").path("on").asInt());
        assertEquals(baseline.path("sheet").path("featureRevision"), fresh.path("sheet").path("featureRevision"));
        assertEquals("Keep me", fresh.path("sheet").path("notes").asText());
    }

    @Test
    void sheetChangesReachTheOwnersSheetSyncAndOnlyTheMatchingDmScope() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("performance").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        campaign.getActors().add(Campaign.Actor.builder().id("other-performance").name("Other").ownerId(playerId()).build());
        store.saveSheet(campaign.getId(), actor.getId(), performanceSheet().toString());
        store.saveSheet(campaign.getId(), "other-performance", performanceSheet().toString());
        String cookie = cookie();
        Inbox full = new Inbox(), scopedDm = new Inbox();
        WebSocket fullWs = http.newWebSocketBuilder().header("Cookie", cookie)
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), full).join();
        String grant = URI.create(server.dmSheetUrl("other-performance")).getFragment();
        WebSocket dmWs = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?dm-sheet=" + grant), scopedDm).join();
        try {
            full.next("hello"); scopedDm.next("hello");
            // The notifications a committed sheet action sends.
            SheetCommits commits = server.session().commits;
            commits.sendFeatureState(actor, (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())));
            commits.inventoryChanged(actor, (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId())));
            server.dmChat("sheet-performance-barrier", null);
            List<String> fullTypes = sheetMessagesBeforeBarrier(full);
            List<String> scopedTypes = sheetMessagesBeforeBarrier(scopedDm);
            assertTrue(fullTypes.contains("sheetChanged"));
            assertTrue(fullTypes.contains("cardStock"));
            assertFalse(scopedTypes.contains("sheetChanged"));
        } finally {
            fullWs.abort(); dmWs.abort();
        }
    }

    private List<String> sheetMessagesBeforeBarrier(Inbox inbox) throws Exception {
        List<String> types = new ArrayList<>();
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            JsonNode message = inbox.messages.poll(200, TimeUnit.MILLISECONDS);
            if (message == null) continue;
            if ("sheet-performance-barrier".equals(message.path("text").asText())) return types;
            types.add(message.path("type").asText());
        }
        throw new AssertionError("No sheet synchronization barrier");
    }

    @Test
    void vitalityMigrationAndEditRemovalAreVersionedAndCannotBeUndoneByStaleSaves() throws Exception {
        var actor = Campaign.Actor.builder().id("vitality-hero").name("Hero").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        ObjectNode initial = witchHostSheet();
        initial.putArray("features");
        initial.putArray("loadout");
        initial.putArray("vault").addObject().put("name", "Vitality");
        initial.putArray("vitalityBenefits").add("hp").add("thresholds");
        initial.withObject("/hp").put("slots", 7).put("total", 12).put("on", 7);
        store.saveSheet(campaign.getId(), actor.getId(), initial.toString());
        String cookie = cookie();
        URI uri = URI.create("http://localhost:" + port + "/api/sheet/" + actor.getId());
        var loaded = http.send(HttpRequest.newBuilder(uri).header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        JsonNode data = MAPPER.readTree(loaded.body());
        ObjectNode sheet = (ObjectNode) data.path("sheet");
        assertEquals(7, sheet.path("hp").path("slots").asInt());
        assertTrue(sheet.path("effects").get(0).path("vitality").asBoolean());
        ObjectNode stale = sheet.deepCopy();
        sheet.putArray("effects");
        var save = HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json");
        assertEquals(400, http.send(save.header("If-Match", data.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        sheet.withObject("/hp").put("slots", 6);
        sheet.put("vitalityEffectRemoved", true);
        sheet.putObject("vitalityRemoval").put("effectId", "vitality-permanent").put("editMode", true);
        var unversioned = HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json");
        assertEquals(400, http.send(unversioned.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        var removed = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, removed.statusCode(), removed.body());
        JsonNode result = MAPPER.readTree(removed.body());
        assertTrue(result.path("sheet").path("vitalityEffectRemoved").asBoolean());
        assertFalse(result.path("sheet").has("vitalityRemoval"));
        assertEquals(6, result.path("sheet").path("hp").path("slots").asInt());
        assertEquals(6, result.path("sheet").path("hp").path("on").asInt());
        assertTrue(result.path("sheet").path("effects").isEmpty());
        var oldSave = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(409, oldSave.statusCode());
        var unversionedStale = http.send(unversioned.PUT(HttpRequest.BodyPublishers.ofString(stale.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(400, unversionedStale.statusCode());
        JsonNode persisted = MAPPER.readTree(store.loadSheet(campaign.getId(), actor.getId()));
        assertTrue(persisted.path("vitalityEffectRemoved").asBoolean());
        assertEquals(6, persisted.path("hp").path("slots").asInt());
        assertTrue(persisted.path("effects").isEmpty());
        assertEquals(1, persisted.path("vault").size());
    }

    @Test
    void versionedStressSavesReturnAutomaticVulnerabilityAndPreserveOutsideSources() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("stress-hero").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = MAPPER.createObjectNode();
        initial.putObject("stress").put("slots", 6).put("on", 5);
        initial.putArray("effects");
        store.saveSheet(campaign.getId(), "stress-hero", initial.toString());
        String cookie = cookie();
        String uri = "http://localhost:" + port + "/api/sheet/stress-hero";
        var loaded = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        var data = MAPPER.readTree(loaded.body());
        var sheet = (ObjectNode) data.path("sheet");
        sheet.withObject("/stress").put("on", 6);
        var full = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("Content-Type", "application/json").header("If-Match", data.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, full.statusCode(), full.body());
        var result = MAPPER.readTree(full.body());
        assertTrue(result.path("sheet").path("effects").get(0).path("appliedByFullStress").asBoolean());
        sheet = (ObjectNode) result.path("sheet");
        sheet.withArray("effects").addObject().put("id", "outside").put("name", "Vulnerable").put("kind", "debuff");
        sheet.withObject("/stress").put("on", 5);
        var cleared = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("Content-Type", "application/json").header("If-Match", result.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, cleared.statusCode(), cleared.body());
        var effects = MAPPER.readTree(cleared.body()).path("sheet").path("effects");
        assertEquals(1, effects.size());
        assertEquals("outside", effects.get(0).path("id").asText());
        var stale = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("Content-Type", "application/json").header("If-Match", data.path("version").asText())
                .PUT(HttpRequest.BodyPublishers.ofString(initial.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(409, stale.statusCode());
    }

    private HttpResponse<String> preferencesHttp(String cookie, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/preferences"));
        if (cookie != null) request.header("Cookie", cookie);
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body == null) request.GET();
        else request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void domainCardPreferencesAreAuthenticatedValidatedAndPersistedPerAccount() throws Exception {
        assertEquals(401, preferencesHttp(null, null, null).statusCode());
        assertEquals(401, preferencesHttp(null, null, "{\"domainCardView\":\"list\"}").statusCode());
        String cookie = cookie();
        var initial = preferencesHttp(cookie, null, null);
        assertEquals(200, initial.statusCode());
        assertEquals("card", MAPPER.readTree(initial.body()).path("domainCardView").asText());
        assertFalse(MAPPER.readTree(initial.body()).has("passwordHash"));
        Campaign.Player bob = Campaign.Player.builder().name("Bob").build();
        campaign.getPlayers().add(bob);
        for (String body : List.of("{}", "null", "{", "{\"domainCardView\":1}", "{\"domainCardView\":\"grid\"}"))
            assertEquals(400, preferencesHttp(cookie, null, body).statusCode(), body);
        var saved = preferencesHttp(cookie, null, "{\"domainCardView\":\"list\",\"playerId\":\"" + bob.getId() + "\"}");
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("list", campaign.player(playerId()).getDomainCardView());
        assertEquals("card", bob.getDomainCardView());
        assertEquals("card", campaign.getDmDomainCardView());
        assertEquals("list", store.load(campaign.getId()).player(playerId()).getDomainCardView());
        assertEquals("list", MAPPER.readTree(preferencesHttp(cookie, null, null).body()).path("domainCardView").asText());
        assertEquals("card", MAPPER.readValue("{\"name\":\"Legacy\"}", Campaign.Player.class).getDomainCardView());
    }

    @Test
    void domainCardPreferencesKeepDmAndPlayerChoicesSeparateAndRejectExpiredGrants() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("preference-sheet").name("Sheet").ownerId(playerId()).build());
        String token = URI.create(server.dmSheetUrl("preference-sheet")).getFragment();
        var saved = preferencesHttp(null, token, "{\"domainCardView\":\"list\"}");
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("dm:" + campaign.getId(), MAPPER.readTree(saved.body()).path("userId").asText());
        assertEquals("list", store.load(campaign.getId()).getDmDomainCardView());
        assertEquals("card", campaign.player(playerId()).getDomainCardView());
        assertEquals(403, preferencesHttp(null, "invalid", null).statusCode());
    }

    @Test
    void domainCardPreferenceSaveFailureRestoresThePreviousChoice() throws Exception {
        String cookie = cookie();
        Path file = store.root().resolve(campaign.getId()).resolve("campaign.json");
        java.nio.file.Files.delete(file);
        java.nio.file.Files.createDirectory(file);
        java.nio.file.Files.writeString(file.resolve("block"), "block replacement");
        var saved = preferencesHttp(cookie, null, "{\"domainCardView\":\"list\"}");
        assertEquals(500, saved.statusCode(), saved.body());
        assertEquals("card", campaign.player(playerId()).getDomainCardView());
        assertTrue(MAPPER.readTree(saved.body()).path("error").asText().contains("Could not save"));
    }

    /**
     * A replaceAncestry run (Test Shape Change's Test Change Form, modelled on Shapeshifter's Change Shape) commits through the
     * automation batch: the host replaces the ancestry from its served catalog (the test catalogs), and the replaced ancestry
     * survives a hydrate-then-save of the sheet. A plain save that changes the ancestry is refused for a character that is not a testing
     * character.
     */
    @Test
    void shapeshifterAncestryReplacementCommitsThroughTheBatchAndSurvivesHydrateThenSave() throws Exception {
        compendiumDir = catalogs;
        campaign.getActors().add(Campaign.Actor.builder().id("shifter").name("Shifter").ownerId(playerId()).build());
        JsonNode scenario = ancestryReplacement("shifter");
        store.saveSheet(campaign.getId(), "shifter", scenario.path("start").toString());
        String cookie = cookie();
        var committed = automationBatchHttp(cookie, (ObjectNode) scenario.path("request").deepCopy());
        assertEquals(200, committed.statusCode(), committed.body());
        JsonNode stored = MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter"));
        JsonNode expected = scenario.path("expected");
        for (String field : List.of("ancestry", "ancestryFeature", "hp", "stress", "evasion"))
            assertEquals(expected.path(field), stored.path(field), field);
        List<String> rows = new ArrayList<>();
        for (JsonNode row : stored.path("heritage")) rows.add(row.path("source").asText() + ": " + row.path("name").asText());
        List<String> expectedRows = new ArrayList<>();
        for (JsonNode row : expected.path("heritage")) expectedRows.add(row.path("source").asText() + ": " + row.path("name").asText());
        assertEquals(expectedRows, rows);
        // A stale replay (the ancestry the run read is gone) changes nothing.
        var stale = automationBatchHttp(cookie, (ObjectNode) scenario.path("request").deepCopy());
        assertEquals(409, stale.statusCode(), stale.body());

        // Hydrate, then save the sheet unchanged: the replaced ancestry and its rows are kept.
        URI uri = URI.create("http://localhost:" + port + "/api/sheet/shifter");
        JsonNode loaded = MAPPER.readTree(sheetRead(cookie, "shifter").body());
        ObjectNode sheet = (ObjectNode) loaded.path("sheet").deepCopy();
        assertEquals(scenario.path("expected").path("ancestry").asText(), sheet.path("ancestry").asText());
        var save = HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json")
                .header("If-Match", loaded.path("version").asText());
        var saved = http.send(save.PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode resaved = MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter"));
        for (String field : List.of("ancestry", "ancestryFeature", "hp", "stress", "evasion"))
            assertEquals(expected.path(field), resaved.path(field), "after a hydrate-then-save: " + field);
        rows.clear();
        for (JsonNode row : resaved.path("heritage")) rows.add(row.path("source").asText() + ": " + row.path("name").asText());
        assertEquals(expectedRows, rows);

        // A plain save that changes the ancestry is refused for a character that is not a testing one.
        loaded = MAPPER.readTree(sheetRead(cookie, "shifter").body());
        ObjectNode changed = ((ObjectNode) loaded.path("sheet").deepCopy()).put("ancestry", "Test Ancestry");
        var refused = http.send(HttpRequest.newBuilder(uri).header("Cookie", cookie).header("Content-Type", "application/json")
                .header("If-Match", loaded.path("version").asText()).PUT(HttpRequest.BodyPublishers.ofString(changed.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("Free class and heritage changes require a DM-marked testing character."), refused.body());

        // A rest whose downtime move changed the ancestry is committed through the rest request (rest-view.ts restChangesAncestry),
        // which refuses it visibly for this character and changes nothing.
        ObjectNode before = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter"));
        ObjectNode request = MAPPER.createObjectNode().put("actorId", "shifter");
        ObjectNode rest = request.putObject("rest").put("kind", "long").put("report", "Long rest.");
        rest.set("sheet", before.deepCopy().put("shortRestsInRow", 0).put("ancestry", "Test Ancestry"));
        rest.putArray("picks");
        var restRefused = featureHttp(cookie, request);
        assertEquals(400, restRefused.statusCode(), restRefused.body());
        assertTrue(restRefused.body().contains("Free class and heritage changes require a DM-marked testing character."), restRefused.body());
        assertEquals(before, MAPPER.readTree(store.loadSheet(campaign.getId(), "shifter")));
    }

    /** A heritage row of a test catalog feature, as the sheet holds it. */
    private static ObjectNode heritageRow(String category, String id, String feature, String source, ObjectNode origin, String instanceId) {
        for (JsonNode candidate : TestCatalogs.entry(category, id).path("features"))
            if (feature.equals(candidate.path("name").asText())) {
                ObjectNode row = MAPPER.createObjectNode().put("source", source);
                row.set("origin", origin);
                row.setAll((ObjectNode) candidate.deepCopy());
                if (instanceId != null) row.put("instanceId", instanceId);
                return row;
            }
        throw new AssertionError(id + " " + feature);
    }

    /**
     * A character of Test Ancestry (its Test Sturdy Frame: +1 HP slot) holding Test Shape Change's Test Change Form, the batch
     * that replaces the ancestry with Test Hardy Ancestry keeping Test Hardy Grit (+1 Stress slot), and the sheet it leaves.
     */
    private static JsonNode ancestryReplacement(String actor) throws Exception {
        ObjectNode start = (ObjectNode) MAPPER.readTree("""
                {"mancer":{"done":false},"levelUps":[],"name":"Shifter","className":"Test Class","subclass":"","domains":[],
                 "ancestry":"Test Ancestry","ancestryFeature":"Test Sturdy Frame","transformation":"Test Shape Change","community":"",
                 "level":1,"evasion":10,"effects":[],"usage":{},"resources":{},"armorTrack":{"slots":0,"total":12,"on":0},
                 "hp":{"slots":7,"total":12,"on":2},"stress":{"slots":6,"total":12,"on":1},"hope":{"slots":6,"total":6,"on":2},
                 "proficiency":{"slots":6,"total":6,"on":1},"traits":[],"experiences":[],"features":[],"activeWeapons":[],
                 "carriedWeapons":[],"carriedArmor":[],"gold":0,"inventory":[],"loadout":[],"vault":[],"notes":"","nextInstanceId":3}""");
        ObjectNode ancestry = MAPPER.createObjectNode().put("kind", "ancestry").put("name", "Test Ancestry").put("slot", "first");
        ObjectNode form = MAPPER.createObjectNode().put("kind", "transformation").put("name", "Test Shape Change");
        start.putArray("heritage")
                .add(heritageRow("ancestries", "test-ancestry", "Test Sturdy Frame", "Ancestry - Test Ancestry (first)", ancestry, "heritage-1"))
                .add(heritageRow("transformations", "test-shape-change", "Test Change Form", "Transformation - Test Shape Change", form, "heritage-2"));
        ObjectNode request = (ObjectNode) MAPPER.readTree("""
                {"version":1,"actorId":"%s","source":{"key":"heritage-2","name":"Test Change Form"},"rule":"action-change-ancestry",
                 "label":"Test Change Form","sources":{"heritage-2":{"expected":null,"kind":"heritage","name":"Test Change Form"}},
                 "operations":[{"type":"replaceAncestry","source":"heritage-2","ancestry":"Test Hardy Ancestry","feature":"Test Hardy Grit",
                   "from":{"ancestry":"Test Ancestry","feature":"Test Sturdy Frame"}},
                  {"type":"report","source":"heritage-2","text":"Test changed form: Test Hardy Ancestry - Test Hardy Grit"}]}""".formatted(actor));
        ObjectNode expected = (ObjectNode) MAPPER.readTree("""
                {"ancestry":"Test Hardy Ancestry","ancestryFeature":"Test Hardy Grit","evasion":10,
                 "hp":{"slots":6,"total":12,"on":2},"stress":{"slots":7,"total":12,"on":1}}""");
        ObjectNode hardy = MAPPER.createObjectNode().put("kind", "ancestry").put("name", "Test Hardy Ancestry").put("slot", "first");
        expected.putArray("heritage")
                .add(heritageRow("transformations", "test-shape-change", "Test Change Form", "Transformation - Test Shape Change", form, null))
                .add(heritageRow("ancestries", "test-hardy-ancestry", "Test Hardy Grit", "Ancestry - Test Hardy Ancestry (first)", hardy, null));
        ObjectNode scenario = MAPPER.createObjectNode();
        scenario.set("start", start);
        scenario.set("request", request);
        scenario.set("expected", expected);
        return scenario;
    }

    private HttpResponse<String> dmSheetHttp(String actorId, String token, JsonNode body, String version) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/sheet/" + actorId))
                .header("Authorization", "Bearer " + token);
        if (version != null) request.header("If-Match", version);
        if (body != null) request.header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void actorAndSheetRenamesStayInSyncAndChangeFutureChat() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("hero").name("Actor").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        store.save(campaign);
        store.saveSheet(campaign.getId(), actor.getId(),
                "{\"name\":\"Old sheet\",\"description\":{\"Name\":\"Old sheet\"},\"notes\":\"Keep\"}");
        String cookie = cookie();
        String token = URI.create(server.dmSheetUrl(actor.getId())).getFragment();
        Inbox inbox = new Inbox();
        WebSocket socket = connect(cookie, inbox);
        try {
            inbox.next("hello");
            socket.sendText("{\"type\":\"chat\",\"text\":\"before\"}", true).join();
            assertEquals("Actor", inbox.next("chat").path("from").asText());
            JsonNode initial = MAPPER.readTree(dmSheetHttp("hero", token, null, null).body());
            assertEquals("Actor", initial.path("sheet").path("name").asText());
            assertEquals("Actor", initial.path("sheet").path("description").path("Name").asText());
            ObjectNode edit = initial.path("sheet").deepCopy();
            edit.put("name", "Player name");
            var response = saveDeathSheet(cookie, "hero", edit);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("Player name", store.load(campaign.getId()).actor("hero").getName());
            assertEquals("Player name", MAPPER.readTree(store.loadSheet(campaign.getId(), "hero"))
                    .path("description").path("Name").asText());
            socket.sendText("{\"type\":\"chat\",\"text\":\"after\"}", true).join();
            assertEquals("Player name", inbox.next("chat").path("from").asText());
            JsonNode playerSaved = MAPPER.readTree(response.body());
            server.renameActor("hero", "DM name");
            assertEquals("DM name", actor.getName());
            assertEquals("DM name", store.load(campaign.getId()).actor("hero").getName());
            JsonNode renamed = MAPPER.readTree(dmSheetHttp("hero", token, null, null).body());
            assertEquals("DM name", renamed.path("sheet").path("name").asText());
            assertEquals("DM name", renamed.path("sheet").path("description").path("Name").asText());
            assertEquals("Keep", renamed.path("sheet").path("notes").asText());
            assertEquals(409, dmSheetHttp("hero", token, edit, playerSaved.path("version").asText()).statusCode());
            socket.sendText("{\"type\":\"chat\",\"text\":\"DM renamed\"}", true).join();
            assertEquals("DM name", inbox.next("chat").path("from").asText());
            assertEquals("Actor", store.historyTail(campaign.getId(), 50).stream()
                    .filter(item -> "before".equals(item.path("text").asText())).findFirst().orElseThrow().path("from").asText());
            ObjectNode dmEdit = renamed.path("sheet").deepCopy();
            dmEdit.put("name", "Sheet DM name");
            dmEdit.put("longRestRevision", 1);
            assertEquals(200, dmSheetHttp("hero", token, dmEdit, renamed.path("version").asText()).statusCode());
            assertEquals("Sheet DM name", store.load(campaign.getId()).actor("hero").getName());
            assertEquals("Sheet DM name", MAPPER.readTree(store.loadSheet(campaign.getId(), "hero")).path("name").asText());
        } finally {
            socket.abort();
        }
    }

    @Test
    void renamingActorWithoutSavedSheetInvalidatesStaleSheetEdits() throws Exception {
        Campaign.Actor actor = Campaign.Actor.builder().id("new-hero").name("Before").ownerId(playerId()).build();
        campaign.getActors().add(actor);
        store.save(campaign);
        String token = URI.create(server.dmSheetUrl(actor.getId())).getFragment();
        JsonNode before = MAPPER.readTree(dmSheetHttp(actor.getId(), token, null, null).body());
        assertTrue(before.path("sheet").isNull());
        server.renameActor(actor.getId(), "After");
        assertEquals(Optional.empty(), changedActorSheets.get(actor.getId()));
        JsonNode after = MAPPER.readTree(dmSheetHttp(actor.getId(), token, null, null).body());
        assertTrue(after.path("sheet").isNull());
        assertEquals("After", after.path("name").asText());
        assertFalse(before.path("version").asText().equals(after.path("version").asText()));
        ObjectNode stale = MAPPER.createObjectNode().put("name", "Before");
        assertEquals(409, dmSheetHttp(actor.getId(), token, stale, before.path("version").asText()).statusCode());
        assertNull(store.loadSheet(campaign.getId(), actor.getId()));
    }

    @Test
    void disabledActorIsReadableButRejectsPlayerEditsAndRollsWhileDmCanEdit() throws Exception {
        dmCompendiumData();
        Campaign.Actor actor = campaign.actor("target");
        actor.setDisabled(true);
        store.save(campaign);
        assertTrue(store.load(campaign.getId()).actor("target").isDisabled());
        String cookie = cookie();
        String url = "http://localhost:" + port + "/api/sheet/target";
        var read = http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode(), read.body());
        JsonNode response = MAPPER.readTree(read.body());
        assertTrue(response.path("disabled").asBoolean());
        ObjectNode edited = response.path("sheet").deepCopy();
        edited.put("notes", "Player edit");
        var save = http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(edited.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, save.statusCode());
        assertEquals(403, featureHttp(cookie, MAPPER.createObjectNode().put("actorId", "target")
                .put("key", "feat:Example").put("actionId", "use")).statusCode());
        String dmToken = URI.create(server.dmSheetUrl("target")).getFragment();
        edited.put("notes", "DM edit");
        assertEquals(200, dmSheetHttp("target", dmToken, edited, null).statusCode());
        assertEquals("DM edit", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("notes").asText());
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello");
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"target\",\"expression\":\"1d6\"}", true).join();
            assertTrue(inbox.next("error").path("message").asText().contains("disabled"));
            actor.setDisabled(false);
            ws.sendText("{\"type\":\"roll\",\"actorId\":\"target\",\"expression\":\"1d6\"}", true).join();
            assertEquals("target", inbox.next("roll").path("actorId").asText());
        } finally { ws.abort(); }
        edited.put("notes", "Player edit after enabling");
        assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(edited.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void dmSheetsAreActorScopedRevocableAndSynchronizeOfflineOwnerEdits() throws Exception {
        dmCompendiumData();
        String url = server.dmSheetUrl("target");
        String token = URI.create(url).getFragment();
        assertEquals(403, dmSheetHttp("target", "wrong", null, null).statusCode());
        assertEquals(403, dmSheetHttp("unowned", token, null, null).statusCode());
        assertThrows(IllegalArgumentException.class, () -> server.dmSheetUrl("unowned"));
        Inbox dm = new Inbox();
        WebSocket socket = http.newWebSocketBuilder().buildAsync(
                URI.create("ws://127.0.0.1:" + port + "/ws?dm-sheet=" + token), dm).join();
        try {
            dm.next("hello");
            assertTrue(server.roster().isEmpty(), "Opening an offline owner's sheet must not connect that player");
            JsonNode initial = MAPPER.readTree(dmSheetHttp("target", token, null, null).body());
            ObjectNode edited = initial.path("sheet").deepCopy();
            edited.put("notes", "DM edit");
            var saved = dmSheetHttp("target", token, edited, initial.path("version").asText());
            assertEquals(200, saved.statusCode(), saved.body());
            assertEquals("target", dm.next("sheetChanged").path("actorId").asText());
            String version = MAPPER.readTree(saved.body()).path("version").asText();
            assertFalse(version.equals(initial.path("version").asText()));
            var stale = dmSheetHttp("target", token, edited.put("notes", "Stale"), initial.path("version").asText());
            assertEquals(409, stale.statusCode());
            assertEquals("DM edit", MAPPER.readTree(stale.body()).path("sheet").path("notes").asText());
            assertEquals("DM edit", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("notes").asText());
            edited.put("notes", "Player edit");
            var playerSave = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie()).header("If-Match", version)
                    .PUT(HttpRequest.BodyPublishers.ofString(edited.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, playerSave.statusCode(), playerSave.body());
            assertEquals("target", dm.next("sheetChanged").path("actorId").asText());
            assertEquals("Player edit", MAPPER.readTree(dmSheetHttp("target", token, null, null).body()).path("sheet").path("notes").asText());
            socket.sendText("{\"type\":\"roll\",\"actorId\":\"unowned\",\"expression\":\"1d6\"}", true).join();
            assertTrue(dm.next("error").path("message").asText().contains("own character"));
            server.revokeDmSheet(url);
            assertEquals(403, dmSheetHttp("target", token, null, null).statusCode());
        } finally { socket.abort(); }
        String restartedToken = URI.create(server.dmSheetUrl("target")).getFragment();
        server.stop();
        server.start();
        assertEquals(403, dmSheetHttp("target", restartedToken, null, null).statusCode());
    }

    @Test
    void testingCharactersAreDmMarkedAndUsableOnlyByTheirAssignedOwner() throws Exception {
        Campaign.Actor tester = Campaign.Actor.builder().id("tester").name("Testing hero")
                .testingCharacter(true).ownerId(playerId()).build();
        campaign.getActors().add(tester);
        campaign.getActors().add(Campaign.Actor.builder().id("normal").name("Normal").ownerId(playerId()).build());
        String cookie = cookie();
        String base = "http://localhost:" + port + "/api/sheet/";
        var read = http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(MAPPER.readTree(read.body()).path("testingCharacter").asBoolean());
        ObjectNode sheet = MAPPER.createObjectNode().put("testingCharacter", true).put("className", "Warrior");
        sheet.putObject("testingBuild").put("className", "Warrior");
        for (int i = 0; i < 30; i++) sheet.withArray("loadout").addObject().put("name", "Card " + i);
        var save = http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, save.statusCode(), save.body());
        assertEquals(30, MAPPER.readTree(store.loadSheet(campaign.getId(), "tester")).path("loadout").size());
        var forged = http.send(HttpRequest.newBuilder(URI.create(base + "normal")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, forged.statusCode());
        sheet.put("testingCharacter", false);
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "normal")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        sheet.remove("testingBuild");
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "normal")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        tester.setOwnerId("another-player");
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "tester")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertTrue(tester.isTestingCharacter());
    }

    @Test
    void sheetsAreStoredPerActorForTheirOwnerOnly() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("mine").name("Mara").ownerId(playerId()).build());
        campaign.getActors().add(Campaign.Actor.builder().id("other").name("Orc").ownerId("someone-else").build());
        String cookie = cookie();
        String base = "http://localhost:" + port + "/api/sheet/";
        JsonNode first = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        assertTrue(first.path("sheet").isNull());
        HttpResponse<String> put = http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("{\"name\":\"Mara\",\"level\":2}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, put.statusCode());
        JsonNode again = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        assertEquals(2, again.path("sheet").path("level").asInt());
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "other")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(400, http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("[1]")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(413, http.send(HttpRequest.newBuilder(URI.create(base + "mine")).header("Cookie", cookie)
                .PUT(HttpRequest.BodyPublishers.ofString("{\"x\":\"" + "a".repeat(SheetStore.MAX_SHEET_BYTES) + "\"}"))
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void savingPlayerResourcesNotifiesTheDmAfterPersistence() throws Exception {
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(playerId()).build());
        String sheet = "{\"name\":\"Hero\",\"hp\":{\"slots\":6,\"on\":2},\"stress\":{\"slots\":6,\"on\":3}}";
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/hero"))
                .header("Cookie", cookie()).PUT(HttpRequest.BodyPublishers.ofString(sheet)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode notifiedSheet = MAPPER.readTree(changedActorSheets.get("hero").orElseThrow());
        assertEquals(2, notifiedSheet.path("hp").path("on").asInt());
        assertEquals(3, notifiedSheet.path("stress").path("on").asInt());
        assertEquals(new ActorTokenResources(2, 6, 3, 6, null, null), ActorTokenResources.load(campaign, store).get("hero"));
    }
}
