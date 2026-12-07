package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Catalog and compendium endpoints, the shared texts, and DM catalog edits that reach saved sheets. */
class OnlineServerCatalogTest extends OnlineServerTestBase {
    @Test
    void referencedFeaturesRemainFullOnWireAcrossPatchesAndCatalogChanges() throws Exception {
        compendiumDir = Files.createDirectories(temp.resolve("reference-catalog"));
        Path classes = compendiumDir.resolve("classes.json");
        Files.writeString(classes, """
                {"category":"classes","entries":[{"id":"bard","name":"Bard","kind":"class","features":[
                {"name":"Check","text":"Original rules","automation":{"actions":[
                {"id":"check","label":"Check","check":{"dice":"1d6","unless":0,"mark":"stress"}}]}}]}]}
                """);
        campaign.getActors().add(Campaign.Actor.builder().id("reference").name("Hero").ownerId(playerId()).build());
        ObjectNode initial = performanceSheet().put("className", "Bard");
        ((ObjectNode) initial.path("features").get(0)).put("source", "Class feature - Bard").put("text", "Original rules");
        store.saveSheet(campaign.getId(), "reference", initial.toString());
        String cookie = cookie();
        JsonNode baseline = MAPPER.readTree(sheetRead(cookie, "reference").body());
        ObjectNode patch = MAPPER.createObjectNode();
        patch.putObject("fields").put("notes", "Saved");
        patch.putArray("removed");
        var saved = patchSheet(cookie, "reference", patch, baseline.path("version").asText());
        assertEquals(200, saved.statusCode(), saved.body());
        JsonNode full = MAPPER.readTree(saved.body());
        assertEquals("Original rules", full.path("sheet").path("features").get(0).path("text").asText());
        assertFalse(store.loadSheet(campaign.getId(), "reference").contains("Original rules"));
        assertFalse(full.toString().contains("_storedFields"));
        // The first read converted classes.json to the classes folder; the entry is its own file now.
        assertFalse(Files.exists(classes));
        Path bard = compendiumDir.resolve("classes").resolve("bard.json");
        Files.writeString(bard, Files.readString(bard).replace("Original rules", "Updated rules"));
        var updated = sheetRead(cookie, "reference");
        assertEquals(200, updated.statusCode(), updated.body());
        JsonNode current = MAPPER.readTree(updated.body());
        assertEquals("Updated rules", current.path("sheet").path("features").get(0).path("text").asText());
        assertEquals("Saved", current.path("sheet").path("notes").asText());
        patch.withObject("/fields").put("notes", "Second save");
        var second = patchSheet(cookie, "reference", patch, current.path("version").asText());
        assertEquals(200, second.statusCode(), second.body());
        assertEquals(409, patchSheet(cookie, "reference", patch, current.path("version").asText()).statusCode());
        // The GM removes the learned feature from the entry (here: replaced by another one): the sheet still opens without it,
        // and the player is told once in a whisper.
        String kept = Files.readString(bard);
        Files.writeString(bard, kept.replace("\"Check\"", "\"Other\""));
        for (int read = 0; read < 2; read++) {
            var withoutFeature = sheetRead(cookie, "reference");
            assertEquals(200, withoutFeature.statusCode(), withoutFeature.body());
            JsonNode sheet = MAPPER.readTree(withoutFeature.body()).path("sheet");
            assertEquals(0, sheet.path("features").size(), sheet.toString());
            assertEquals("Second save", sheet.path("notes").asText());
        }
        assertEquals(1, store.historyTail(campaign.getId(), 10).stream()
                .filter(entry -> entry.path("text").asText().startsWith(TestCatalogs.texts().text("notice.featureRemoved",
                        java.util.Map.of("character", "Hero", "feature", "Check", "entry", "Bard")))).count());
        Files.writeString(bard, kept);
        Files.delete(bard);
        var missing = sheetRead(cookie, "reference");
        assertEquals(500, missing.statusCode());
        assertTrue(missing.body().contains("Missing catalog reference classes/bard"));
    }

    @Test
    void catalogHttpRevalidatesContentAndNeverReturnsAuthenticated304ToLoggedOutClients() throws Exception {
        dmCompendiumData();
        String cookie = cookie();
        String uri = "http://localhost:" + port + "/api/compendium/items";
        var first = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, first.statusCode(), first.body());
        String etag = first.headers().firstValue("ETag").orElseThrow();
        assertEquals("private, no-cache", first.headers().firstValue("Cache-Control").orElseThrow());
        long parses = server.catalogDiagnostics().parses();
        var same = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("If-None-Match", etag).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(304, same.statusCode(), same.body());
        assertTrue(same.body().isEmpty());
        assertEquals(parses, server.catalogDiagnostics().parses(), "Unchanged files must not be reparsed.");
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(uri)).header("If-None-Match", etag).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        Path file = compendiumDir.resolve("items").resolve("torch.json");
        var timestamp = java.nio.file.Files.getLastModifiedTime(file);
        java.nio.file.Files.writeString(file, java.nio.file.Files.readString(file).replace("Light.", "Flame."));
        java.nio.file.Files.setLastModifiedTime(file, timestamp);
        var edited = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("If-None-Match", etag).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, edited.statusCode(), edited.body());
        assertNotNull(edited.headers().firstValue("ETag").orElse(null));
        assertFalse(etag.equals(edited.headers().firstValue("ETag").orElseThrow()));
        assertTrue(edited.body().contains("Flame."));
        String indexUri = "http://localhost:" + port + "/api/compendium";
        var index = http.send(HttpRequest.newBuilder(URI.create(indexUri)).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(MAPPER.readTree(index.body()).path("categories").get(0).has("revision"));
        assertEquals(304, http.send(HttpRequest.newBuilder(URI.create(indexUri)).header("Cookie", cookie)
                .header("If-None-Match", index.headers().firstValue("ETag").orElseThrow()).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    /** The catalog folder's shared texts file is served like a catalog and required when hosting starts. */
    @Test
    void theSharedTextsFileIsServedLikeACatalogAndRequiredToHost() throws Exception {
        dmCompendiumData();
        String cookie = cookie();
        String uri = "http://localhost:" + port + "/api/texts";
        var first = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, first.statusCode(), first.body());
        assertEquals(java.nio.file.Files.readString(compendiumDir.resolve(TextCatalog.FILE)), first.body());
        assertEquals("private, no-cache", first.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(304, http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie)
                .header("If-None-Match", first.headers().firstValue("ETag").orElseThrow()).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(uri)).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        // A host phrase, as the texts read when hosting started word it.
        String phrase = TextTemplates.notEnoughTrack("hope");
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/compendium/texts"))
                .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString()).statusCode(), "texts.json is not a catalog");
        // The session keeps the texts read when hosting started; an edit mid-session (here an invalid one) changes neither
        // the route nor the host's phrases, and stops the next start.
        java.nio.file.Files.writeString(compendiumDir.resolve(TextCatalog.FILE), "{\"format\":\"dmmap-daggerheart-texts\",\"version\":1,\"texts\":{\"stray\":\"x\"}}");
        var unchanged = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, unchanged.statusCode());
        assertEquals(first.body(), unchanged.body());
        assertEquals(phrase, TextTemplates.notEnoughTrack("hope"));
        server.stop();
        TextCatalog.InvalidTexts stopped = assertThrows(TextCatalog.InvalidTexts.class, server::start);
        assertTrue(stopped.getMessage().contains("is invalid"), stopped.getMessage());
        // A folder without the file gets the classpath one (the shipped file; the test texts in tests) and hosts.
        java.nio.file.Files.delete(compendiumDir.resolve(TextCatalog.FILE));
        server.start();
        assertEquals(new String(TextCatalog.shippedBytes(), java.nio.charset.StandardCharsets.UTF_8),
                java.nio.file.Files.readString(compendiumDir.resolve(TextCatalog.FILE)));
        var copied = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Cookie", cookie()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, copied.statusCode(), copied.body());
    }

    private HttpResponse<String> dmCompendiumHttp(String action, JsonNode body, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/compendium/" + action))
                .header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void dmCatalogCopiesRequireTheHostOnlyAppendAndDirectEditsRefreshExistingSheetsWithoutResettingThem() throws Exception {
        String token = dmCompendiumData();
        server.publish(state("m1", 0), "m1/l1");
        Path file = compendiumDir.resolve("items.json");
        ObjectNode document = (ObjectNode) MAPPER.readTree(file.toFile());
        document.put("format", "dmmap-daggerheart").put("version", 1);
        java.nio.file.Files.writeString(file, document.toString());
        ObjectNode savedSheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        CompendiumEntries.add(savedSheet, "items", document.path("entries").get(0));
        savedSheet.putObject("hope").put("slots", 6).put("on", 2);
        savedSheet.putObject("usage").putObject("item:Host torch").put("used", 1).put("per", "session");
        store.saveSheet(campaign.getId(), "target", savedSheet.toString());
        String url = "http://127.0.0.1:" + port + "/api/dm/catalog/items";
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        String cookie = cookie();
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(url)).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        var read = http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, read.statusCode(), read.body());
        JsonNode loaded = MAPPER.readTree(read.body());
        assertFalse(loaded.has("editable"));
        // The read converted items.json to the items folder; each entry is its own file.
        assertFalse(java.nio.file.Files.exists(file));
        Path torchFile = compendiumDir.resolve("items").resolve("torch.json");
        String unchanged = java.nio.file.Files.readString(torchFile);
        // The old append-only PUT is gone; copies are saved as new entries.
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        var classes = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/catalog/classes"))
                .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, classes.statusCode(), classes.body());
        ObjectNode copy = MAPPER.createObjectNode().put("id", "torch-custom").put("name", "Host torch (custom)")
                .put("text", "Brighter.").put("variantOf", "torch");
        ObjectNode request = MAPPER.createObjectNode().put("name", "Host torch (custom)");
        request.set("entry", copy);
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello"); inbox.next("snapshot"); inbox.next("roster");
            var appended = http.send(HttpRequest.newBuilder(URI.create(url + "/entries")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, appended.statusCode(), appended.body());
            assertEquals("host-torch-custom", MAPPER.readTree(appended.body()).path("id").asText());
            assertEquals("catalogChanged", inbox.next("catalogChanged").path("type").asText());
            JsonNode disk = TestCatalogs.read(compendiumDir, "items");
            assertEquals(document.path("entries").get(0), disk.path("entries").get(0));
            assertEquals(unchanged, java.nio.file.Files.readString(torchFile), "the copy is a new file; the base is not rewritten");
            assertEquals(disk.path("entries").get(1), MAPPER.readTree(compendiumDir.resolve("items").resolve("host-torch-custom.json").toFile()));
            assertEquals("torch", disk.path("entries").get(1).path("variantOf").asText());
            assertEquals(409, http.send(HttpRequest.newBuilder(URI.create(url + "/entries")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString()).statusCode());

            // Saving the sheet stores its catalog ID link, so a later direct rename stays attached.
            var linkedSheet = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, linkedSheet.statusCode(), linkedSheet.body());
            var link = saveDeathSheet(cookie, "target", (ObjectNode) MAPPER.readTree(linkedSheet.body()).path("sheet"));
            assertEquals(200, link.statusCode(), link.body());
            assertEquals("torch", MAPPER.readTree(store.loadSheet(campaign.getId(), "target"))
                    .path("inventory").get(0).path("catalog").path("id").asText());

            ObjectNode entry = (ObjectNode) disk.path("entries").get(0).deepCopy();
            entry.put("name", "Renamed torch").put("text", "New rules");
            entry.set("automation", MAPPER.readTree("""
                    {"rules":[{"id":"use","label":"Use","trigger":{"type":"action"},
                      "steps":[{"type":"spend","resource":{"track":"hope"},"amount":1}],"texts":{"button":"Use","reportTitle":"Use"}}]}
                    """));
            java.nio.file.Files.writeString(torchFile, entry.toPrettyString());
            var current = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, current.statusCode(), current.body());
            JsonNode sheet = MAPPER.readTree(current.body()).path("sheet");
            assertEquals("Renamed torch", sheet.path("inventory").get(0).path("name").asText());
            assertEquals("New rules", sheet.path("inventory").get(0).path("note").asText());
            assertEquals("use", sheet.path("inventory").get(0).path("automation").path("rules").get(0).path("id").asText());
            assertEquals(1, sheet.path("usage").path("item:Renamed torch").path("used").asInt());
            assertEquals(2, sheet.path("hope").path("on").asInt());
            assertEquals("Keep me", sheet.path("notes").asText());
            var persist = saveDeathSheet(cookie, "target", (ObjectNode) sheet);
            assertEquals(200, persist.statusCode(), persist.body());
            assertEquals("Renamed torch", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("name").asText());
        } finally { ws.abort(); }
    }

    private HttpResponse<String> dmEntryHttp(String method, String path, JsonNode body, String token, String cookie) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/catalog/items/entries" + path));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (cookie != null) request.header("Cookie", cookie);
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * The hosting DM saves an entry in place (same id and file, revision-checked, validated, backed up) or as a new
     * entry under a unique name; every save broadcasts catalogChanged, and a character holding a linked copy follows the
     * overwritten entry as it follows a catalog update.
     */
    @Test
    void dmEntrySavesOverwriteInPlaceCreateNewEntriesAndLinkedCharactersFollow() throws Exception {
        String token = dmCompendiumData();
        Files.delete(compendiumDir.resolve("items.json"));
        Path items = Files.createDirectories(compendiumDir.resolve("items"));
        Files.writeString(items.resolve("_category.json"), "{\r\n \"format\": \"dmmap-daggerheart\",\r\n \"version\": 2,\r\n"
                + " \"category\": \"items\",\r\n \"label\": \"Items\",\r\n \"order\": [\r\n  \"torch\"\r\n ]\r\n}\r\n");
        String original = "{\r\n \"id\": \"torch\",\r\n \"name\": \"Host torch\",\r\n \"text\": \"Light.\"\r\n}\r\n";
        Files.writeString(items.resolve("torch.json"), original);
        server.publish(state("m1", 0), "m1/l1");
        ObjectNode savedSheet = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        CompendiumEntries.add(savedSheet, "items", MAPPER.readTree(original));
        store.saveSheet(campaign.getId(), "target", savedSheet.toString());
        String cookie = cookie();
        ObjectNode edit = (ObjectNode) MAPPER.readTree(original);
        edit.put("name", "Bright torch").put("text", "Brighter.");

        // Hosting DM only: no token and a player cookie are refused, and nothing is written.
        for (String auth : new String[] {null, cookie}) {
            assertEquals(403, dmEntryHttp("GET", "/torch", null, null, auth).statusCode());
            assertEquals(403, dmEntryHttp("PUT", "/torch", MAPPER.createObjectNode().put("revision", "x").set("entry", edit), null, auth).statusCode());
            assertEquals(403, dmEntryHttp("POST", "", MAPPER.createObjectNode().put("name", "Other").set("entry", edit), null, auth).statusCode());
        }
        assertEquals(original, Files.readString(items.resolve("torch.json")));

        // The sheet is saved once, which stores its catalog link (the linked copy).
        var linkedSheet = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, linkedSheet.statusCode(), linkedSheet.body());
        var link = saveDeathSheet(cookie, "target", (ObjectNode) MAPPER.readTree(linkedSheet.body()).path("sheet"));
        assertEquals(200, link.statusCode(), link.body());
        assertEquals("torch", MAPPER.readTree(store.loadSheet(campaign.getId(), "target")).path("inventory").get(0).path("catalog").path("id").asText());

        var read = dmEntryHttp("GET", "/torch", null, token, null);
        assertEquals(200, read.statusCode(), read.body());
        JsonNode opened = MAPPER.readTree(read.body());
        assertEquals("items/torch.json", opened.path("file").asText());
        assertEquals(CampaignStore.sha256(original.getBytes(java.nio.charset.StandardCharsets.UTF_8)), opened.path("revision").asText());
        assertEquals(MAPPER.readTree(original), opened.path("entry"));
        assertEquals(404, dmEntryHttp("GET", "/missing", null, token, null).statusCode());

        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("hello"); inbox.next("snapshot"); inbox.next("roster");
            ObjectNode save = MAPPER.createObjectNode().put("revision", opened.path("revision").asText());
            save.set("entry", edit);
            var saved = dmEntryHttp("PUT", "/torch", save, token, null);
            assertEquals(200, saved.statusCode(), saved.body());
            assertEquals("catalogChanged", inbox.next("catalogChanged").path("type").asText());
            JsonNode result = MAPPER.readTree(saved.body());
            assertEquals("torch", result.path("id").asText());
            assertEquals("items/torch.json", result.path("file").asText());
            String written = Files.readString(items.resolve("torch.json"));
            // The rename records the entry as it was (_editorOriginal), so sheets still using the old name follow it.
            assertEquals("{\r\n \"id\": \"torch\",\r\n \"name\": \"Bright torch\",\r\n \"text\": \"Brighter.\",\r\n"
                    + " \"_editorOriginal\": {\r\n  \"id\": \"torch\",\r\n  \"name\": \"Host torch\",\r\n  \"text\": \"Light.\"\r\n }\r\n}\r\n", written);
            assertEquals(CampaignStore.sha256(written.getBytes(java.nio.charset.StandardCharsets.UTF_8)), result.path("revision").asText());
            assertTrue(result.path("backup").asText().startsWith(".entry-backups/items/torch/"), saved.body());
            assertEquals(original, Files.readString(compendiumDir.resolve(result.path("backup").asText())), "the backup holds the replaced text");

            // The linked copy follows the overwritten entry on the next sheet read, as after a catalog update.
            var current = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, current.statusCode(), current.body());
            JsonNode row = MAPPER.readTree(current.body()).path("sheet").path("inventory").get(0);
            assertEquals("Bright torch", row.path("name").asText());
            assertEquals("Brighter.", row.path("note").asText());
            assertEquals("Keep me", MAPPER.readTree(current.body()).path("sheet").path("notes").asText());

            // A save that started from the old revision is refused; nothing changes.
            ObjectNode stale = save.deepCopy();
            ((ObjectNode) stale.get("entry")).put("text", "Lost update");
            var conflict = dmEntryHttp("PUT", "/torch", stale, token, null);
            assertEquals(409, conflict.statusCode(), conflict.body());
            assertTrue(MAPPER.readTree(conflict.body()).path("error").asText().contains("items/torch.json changed since you opened it"), conflict.body());
            assertEquals(written, Files.readString(items.resolve("torch.json")));

            String revision = result.path("revision").asText();
            ObjectNode renamed = MAPPER.createObjectNode().put("revision", revision);
            renamed.set("entry", edit.deepCopy().put("id", "other"));
            assertEquals(400, dmEntryHttp("PUT", "/torch", renamed, token, null).statusCode(), "Save keeps the id");
            ObjectNode broken = edit.deepCopy();
            broken.putObject("automation").putArray("rules").addObject().put("id", "r").putObject("trigger").put("type", "bogus");
            ObjectNode invalid = MAPPER.createObjectNode().put("revision", revision);
            invalid.set("entry", broken);
            var rejected = dmEntryHttp("PUT", "/torch", invalid, token, null);
            assertEquals(400, rejected.statusCode(), rejected.body());
            JsonNode diagnostics = MAPPER.readTree(rejected.body()).path("diagnostics");
            assertTrue(diagnostics.size() > 0, rejected.body());
            assertEquals("torch", diagnostics.get(0).path("entryId").asText(), rejected.body());
            assertTrue(diagnostics.get(0).path("path").asText().startsWith("/automation"), rejected.body());
            assertEquals(written, Files.readString(items.resolve("torch.json")), "an entry with errors is not saved");

            // Save as new: a required, unique name; the id comes from it and the file is appended to the order.
            ObjectNode unnamed = MAPPER.createObjectNode();
            unnamed.set("entry", edit);
            assertEquals(400, dmEntryHttp("POST", "", unnamed, token, null).statusCode());
            var duplicate = dmEntryHttp("POST", "", unnamed.deepCopy().put("name", " bright TORCH "), token, null);
            assertEquals(409, duplicate.statusCode(), duplicate.body());
            assertTrue(duplicate.body().contains("already exists in the items catalog"), duplicate.body());
            var created = dmEntryHttp("POST", "", unnamed.deepCopy().put("name", "Torch: Deluxe"), token, null);
            assertEquals(200, created.statusCode(), created.body());
            assertEquals("catalogChanged", inbox.next("catalogChanged").path("type").asText());
            assertEquals("torch-deluxe", MAPPER.readTree(created.body()).path("id").asText());
            assertEquals("items/torch-deluxe.json", MAPPER.readTree(created.body()).path("file").asText());
            JsonNode header = MAPPER.readTree(items.resolve("_category.json").toFile());
            assertEquals("[\"torch\",\"torch-deluxe\"]", header.path("order").toString());
            JsonNode copy = MAPPER.readTree(items.resolve("torch-deluxe.json").toFile());
            assertEquals("Torch: Deluxe", copy.path("name").asText());
            assertEquals(written, Files.readString(items.resolve("torch.json")), "the original is unchanged");
        } finally { ws.abort(); }
    }

    @Test
    void dmCompendiumRejectsMissingForgedAndPlayerCredentialsAndListsOfflineActors() throws Exception {
        String token = dmCompendiumData();
        assertEquals(403, dmCompendiumHttp("actors", null, null).statusCode());
        assertEquals(403, dmCompendiumHttp("actors", null, "wrong").statusCode());
        var playerRequest = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dm/compendium/actors"))
                .header("Cookie", cookie()).header("X-Forwarded-For", "127.0.0.1").build();
        assertEquals(403, http.send(playerRequest, HttpResponse.BodyHandlers.ofString()).statusCode());
        JsonNode actors = MAPPER.readTree(dmCompendiumHttp("actors", null, token).body());
        assertEquals(2, actors.size());
        assertEquals(PartyInventory.ID, actors.get(0).path("id").asText(), "the party inventory is listed first");
        assertEquals(TextCatalog.sharedText("party.title"), actors.get(0).path("name").asText());
        assertTrue(actors.get(0).path("party").asBoolean());
        assertEquals("target", actors.get(1).path("id").asText());
        assertEquals("Hero (Alice)", actors.get(1).path("name").asText());
        var index = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/compendium"))
                .header("Authorization", "Bearer " + token).build();
        assertEquals(200, http.send(index, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertFalse(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/session")).build(),
                HttpResponse.BodyHandlers.ofString()).body().contains(token));
    }

    @Test
    void dmCompendiumAddsOfflinePersistsCapsAndRejectsBadTargetsAndStaleSaves() throws Exception {
        String token = dmCompendiumData();
        ObjectNode request = MAPPER.createObjectNode().put("category", "items").put("entryId", "torch").put("actorId", "target");
        request.putObject("entry").put("name", "Forged");
        ObjectNode previous = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
        assertEquals(200, dmCompendiumHttp("add", request, token).statusCode());
        JsonNode saved = MAPPER.readTree(new CampaignStore(store.root()).loadSheet(campaign.getId(), "target"));
        assertEquals("Host torch", saved.path("inventory").get(0).path("name").asText());
        assertTrue(saved.path("inventory").get(0).has("automation"));
        assertEquals("Keep me", saved.path("notes").asText());
        assertEquals(1, saved.path("inventoryRevision").asInt());
        var staleSave = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                .header("Cookie", cookie()).PUT(HttpRequest.BodyPublishers.ofString(previous.toString())).build();
        assertEquals(409, http.send(staleSave, HttpResponse.BodyHandlers.ofString()).statusCode());
        ObjectNode capped = (ObjectNode) saved;
        ((ObjectNode) capped.path("inventory").get(0)).put("qty", 99);
        store.saveSheet(campaign.getId(), "target", capped.toString());
        assertEquals(400, dmCompendiumHttp("add", request, token).statusCode());
        assertEquals(capped, MAPPER.readTree(store.loadSheet(campaign.getId(), "target")));
        assertEquals(400, dmCompendiumHttp("add", request.put("actorId", "unowned"), token).statusCode());
        assertEquals(400, dmCompendiumHttp("add", request.put("actorId", "missing"), token).statusCode());
        assertEquals(400, dmCompendiumHttp("add", request.put("actorId", "target").put("category", "../items"), token).statusCode());
        assertEquals(400, dmCompendiumHttp("add", request.put("category", "items").put("entryId", "missing"), token).statusCode());
    }

    @Test
    void dmCompendiumAddsEquipmentToThePartyInventoryButNoDomainCards() throws Exception {
        String token = dmCompendiumData();
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        WebSocket ws = connect(cookie(), inbox);
        try {
            inbox.next("snapshot");
            ObjectNode request = MAPPER.createObjectNode().put("category", "items").put("entryId", "torch").put("actorId", PartyInventory.ID);
            var added = dmCompendiumHttp("add", request, token);
            assertEquals(200, added.statusCode(), added.body());
            assertEquals(TextCatalog.sharedText("party.title"), MAPPER.readTree(added.body()).path("target").asText());
            assertEquals(200, dmCompendiumHttp("add", request, token).statusCode());
            assertEquals(2, inbox.next("partyInventory", m -> m.path("revision").asLong() == 2, "No second party change")
                    .path("revision").asLong());
            JsonNode party = MAPPER.readTree(store.loadSheet(campaign.getId(), PartyInventory.ID));
            assertEquals("Host torch", party.path("inventory").get(0).path("name").asText());
            assertEquals(2, party.path("inventory").get(0).path("qty").asInt());
            assertEquals("gear", party.path("inventory").get(0).path("type").asText());
            assertEquals(400, dmCompendiumHttp("add", request.put("category", "domain-cards").put("entryId", "spell"), token).statusCode());
            assertEquals(2, MAPPER.readTree(store.loadSheet(campaign.getId(), PartyInventory.ID)).path("revision").asLong());
            var history = store.historyTail(campaign.getId(), 20);
            assertEquals(2, history.size(), "every add is journaled with its message");
            JsonNode line = inbox.next("chat", m -> m.has("partyEvent"), "No party message");
            assertEquals("dm", line.path("fromId").asText());
            assertEquals(TextCatalog.sharedText("party.chat.put", java.util.Map.of("quantity", 1, "item", "Host torch")), line.path("text").asText());
            assertEquals("put", line.path("partyEvent").path("direction").asText());
            assertEquals("item", line.path("partyEvent").path("category").asText());
            assertEquals(1, line.path("partyEvent").path("quantity").asInt());
            assertEquals("Host torch", line.path("partyEvent").path("item").path("name").asText());
        } finally { ws.abort(); }
    }

    @Test
    void dmCompendiumLinksPublicChatAndUpdatesLiveDomainCardsWithoutGrantingTransfers() throws Exception {
        String token = dmCompendiumData();
        server.publish(state("m1", 0), "m1/l1");
        Inbox inbox = new Inbox();
        String cookie = cookie();
        WebSocket ws = connect(cookie, inbox);
        try {
            inbox.next("snapshot");
            ObjectNode request = MAPPER.createObjectNode().put("category", "domain-cards").put("entryId", "spell").put("actorId", "target");
            assertEquals(200, dmCompendiumHttp("add", request, token).statusCode());
            JsonNode update = MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
            assertEquals(1, update.path("compendiumRevision").asInt());
            assertEquals("Host spell", update.path("vault").get(0).path("name").asText());
            assertEquals("Presence", update.path("vault").get(0).path("spellcast").asText());
            ObjectNode oldClient = (ObjectNode) MAPPER.readTree(store.loadSheet(campaign.getId(), "target"));
            oldClient.remove("compendiumRevision");
            var stale = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheet/target"))
                    .header("Cookie", cookie).PUT(HttpRequest.BodyPublishers.ofString(oldClient.toString())).build();
            assertEquals(409, http.send(stale, HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, dmCompendiumHttp("link", request, token).statusCode());
            JsonNode chat = inbox.next("chat");
            assertEquals("dm", chat.path("fromId").asText());
            assertEquals("Compendium - Domain cards", chat.path("sharedCard").path("actorName").asText());
            assertFalse(chat.path("sharedCard").has("offerQuantity"));
            assertEquals(0, chat.path("sharedCard").path("available").asInt());
            assertEquals(chat, dmMessages.getLast());
            assertTrue(new CampaignStore(store.root()).historyTail(campaign.getId(), 20).contains(chat));
        } finally { ws.abort(); }
    }

    @Test
    void compendiumRequiresLoginAndServesCategoryFiles() throws Exception {
        Path dir = temp.resolve("dh");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.writeString(dir.resolve("armor.json"),
                "{\"format\":\"dmmap-daggerheart\",\"category\":\"armor\",\"label\":\"Armor\",\"entries\":[{\"id\":\"a\"}]}");
        compendiumDir = dir;
        String base = "http://localhost:" + port + "/api/compendium";
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(base)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        String cookie = cookie();
        HttpResponse<String> index = http.send(HttpRequest.newBuilder(URI.create(base)).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, index.statusCode());
        assertTrue(index.body().contains("armor"));
        HttpResponse<String> armor = http.send(
                HttpRequest.newBuilder(URI.create(base + "/armor")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, armor.statusCode());
        assertEquals("a", MAPPER.readTree(armor.body()).path("entries").get(0).path("id").asText());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "/..%2Fx")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "/missing")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }
}
