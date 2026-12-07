package dmmt.ui;

import dmmt.online.text.TextCatalog;
import dmmt.online.TestCatalogs;

import dmmt.testkit.Fx;
import dmmt.online.AssetRegistry;
import dmmt.online.Campaign;
import dmmt.online.CampaignStore;
import dmmt.online.OnlineSessionServer;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class CompendiumWindowTest {
    @TempDir Path temp;

    @BeforeAll
    static void startFx() throws Exception {
        Fx.start();
    }

    @Test
    void rendersActualBrowserCompendiumInsideTheAppAndDisposesWithTheSession() throws Exception {
        CampaignStore store = new CampaignStore(temp.resolve("campaigns"));
        Campaign campaign = store.create("Test");
        Campaign.Player player = Campaign.Player.builder().name("Offline player").build();
        campaign.getPlayers().add(player);
        campaign.getActors().add(Campaign.Actor.builder().id("hero").name("Hero").ownerId(player.getId()).build());
        store.saveSheet(campaign.getId(), "hero", """
                {"name":"Hero","className":"Bard","subclass":"","ancestry":"","community":"","inventory":[],"traits":[
                {"name":"Agility","mod":0},{"name":"Strength","mod":0},{"name":"Finesse","mod":0},
                {"name":"Instinct","mod":0},{"name":"Presence","mod":0},{"name":"Knowledge","mod":0}]}
                """);
        Path data = temp.resolve("data");
        Files.createDirectories(data);
        // Hosting needs the catalog folder's shared texts file: the test texts.
        Files.copy(TestCatalogs.ROOT.resolve(TextCatalog.FILE), data.resolve(TextCatalog.FILE));
        String image = bundledIcon();
        Files.writeString(data.resolve("items.json"), """
                {"format":"dmmap-daggerheart","version":1,"category":"items","label":"Items","entries":[{
                  "id":"torch","name":"Embedded torch","image":"%s","text":"Light.",
                  "features":[{"name":"Illuminating","text":"A named feature.","automation":{"actions":[%s]}}]
                }]}
                """.formatted(image, java.util.stream.IntStream.range(0, 20).mapToObj(index -> """
                {"id":"light%d","label":"Light %d","timing":"action","confirm":"Confirm the target.",
                 "cost":{"hope":1},"steps":[{"op":"clear","resource":"stress","amount":1}]}
                """.formatted(index, index)).collect(java.util.stream.Collectors.joining(","))));
        var host = new OnlineSessionServer.Host() {
            @Override public Path compendiumDirectory() { return data; }
            @Override public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId, double x, double y) {
                return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
            }
            @Override public void rosterChanged() { }
            @Override public void campaignChanged(Campaign c) { }
            @Override public void dmMessage(com.fasterxml.jackson.databind.JsonNode message) { }
        };
        var config = new OnlineSessionServer.Config(0, "Test", 4, 65536, 50, 100, 3, 60);
        var server = new OnlineSessionServer(config, campaign, store,
                new AssetRegistry(temp.resolve("cache"), 2048, store), host);
        server.start();
        CompendiumWindow window = new CompendiumWindow();
        AtomicBoolean closed = new AtomicBoolean();
        Stage[] stage = new Stage[1];
        StackPane desktop = Fx.call(() -> {
            StackPane pane = new StackPane();
            stage[0] = new Stage();
            stage[0].setScene(new Scene(pane, 1250, 900));
            stage[0].show();
            window.show(pane, server, () -> closed.set(true));
            pane.layout();
            return pane;
        });
        try {
            WebView web = Fx.call(() -> (WebView) desktop.lookup(".web-view"));
            assertNotNull(web);
            String text = "";
            for (int attempt = 0; attempt < 150; attempt++) {
                text = Fx.call(() -> String.valueOf(web.getEngine().executeScript("document.body.textContent")));
                if (text.contains("Embedded torch")) break;
                Thread.sleep(100);
            }
            assertTrue(text.contains("Embedded torch"), "Real browser bundle must load in JavaFX WebView: " + text);
            for (int attempt = 0; attempt < 100; attempt++) {
                if ("true".equals(Fx.call(() -> String.valueOf(web.getEngine().executeScript(
                        "Boolean(document.querySelector('.cmp-row img')?.naturalWidth > 0)"))))) break;
                Thread.sleep(50);
            }
            assertEquals(image, Fx.call(() -> String.valueOf(web.getEngine().executeScript(
                    "document.querySelector('.cmp-row img').getAttribute('src')"))));
            assertEquals("true", Fx.call(() -> String.valueOf(web.getEngine().executeScript(
                    "document.querySelector('.cmp-row img').naturalWidth > 0"))), "Bundled SVG must load in the embedded compendium");
            assertEquals("0", Fx.call(() -> String.valueOf(web.getEngine().executeScript("location.hash.length"))));
            assertEquals("1", Fx.call(() -> String.valueOf(web.getEngine().executeScript("document.querySelectorAll('.cmp-table').length"))));
            assertEquals("0", Fx.call(() -> String.valueOf(web.getEngine().executeScript("document.querySelectorAll('.dh-win-minimize, .dh-win-popout').length"))));
            assertReadableCatalogControls(web, ".compendium");
            assertEquals("true", Fx.call(() -> String.valueOf(web.getEngine().executeScript("""
                    document.querySelectorAll('.catalog-tabs, .catalog-editor, .catalog-nav, .catalog-save-bar').length === 0
                      && !document.body.textContent.includes('Edit JSON catalogs')
                      && typeof window.dmmtRequestCloseCatalog === 'undefined'
                      && typeof window.dmmtCanCloseCatalog === 'undefined'
                    """))), "The legacy JSON catalog editor and its close hooks must not be reachable");
            assertTrue(Fx.call(() -> String.valueOf(web.getEngine().executeScript("document.body.textContent"))).contains("Embedded torch"));
            Fx.call(() -> { web.getEngine().executeScript("document.querySelector('.cmp-add-icon').click()"); return null; });
            // The party inventory is the first candidate, so the picker always asks: choose the hero (second), then Add.
            for (int attempt = 0; attempt < 50 && !"true".equals(Fx.call(() -> String.valueOf(web.getEngine().executeScript(
                    "document.querySelectorAll('.inventory-picker .choice-person').length > 1")))); attempt++)
                Thread.sleep(100);
            Fx.call(() -> { web.getEngine().executeScript("""
                    const people = [...document.querySelectorAll('.inventory-picker .choice-person')];
                    people[1].click();
                    document.querySelector('.inventory-picker button.primary').click();
                    """); return null; });
            for (int attempt = 0; attempt < 50 && !store.loadSheet(campaign.getId(), "hero").contains("Embedded torch"); attempt++)
                Thread.sleep(100);
            assertTrue(store.loadSheet(campaign.getId(), "hero").contains("Embedded torch"), "Real embedded Add must persist for an offline owner: "
                    + Fx.call(() -> String.valueOf(web.getEngine().executeScript(
                    "[...document.querySelectorAll('.inventory-picker, .choice-person, .tool-popout-status, [role=alert]')].map(e => e.className + ':' + e.textContent).join(' | ')"))));
            Fx.call(() -> { web.getEngine().executeScript("document.querySelector('.cmp-action-buttons button:not(.cmp-add-icon)').click()"); return null; });
            for (int attempt = 0; attempt < 50 && server.dmHistory(20).isEmpty(); attempt++)
                Thread.sleep(100);
            assertEquals("dm", server.dmHistory(20).getFirst().path("fromId").asText());
            CompendiumWindow sheet = new CompendiumWindow();
            String sheetUrl = server.dmSheetUrl("hero");
            AtomicBoolean sheetClosed = new AtomicBoolean();
            Fx.call(() -> { sheet.showSheet(desktop, server, "Hero", sheetUrl, () -> {
                server.revokeDmSheet(sheetUrl);
                sheetClosed.set(true);
            }); return null; });
            WebView sheetWeb = Fx.call(() -> (WebView) desktop.lookupAll(".web-view").stream().filter(node -> node != web).findFirst().orElseThrow());
            try {
                String sheetText = "";
                for (int attempt = 0; attempt < 150; attempt++) {
                    sheetText = Fx.call(() -> String.valueOf(sheetWeb.getEngine().executeScript("document.body.textContent")));
                    if (sheetText.contains(TextCatalog.sharedText("sheet.tab.background")) && sheetText.contains("Hero")) break;
                    Thread.sleep(100);
                }
                assertTrue(sheetText.contains(TextCatalog.sharedText("sheet.tab.background")) && sheetText.contains("Hero"),
                        "Real character sheet must render in WebView without a player login: " + sheetText);
                assertTrue(server.roster().isEmpty(), "DM sheets must not connect offline owners");
                assertEquals("0", Fx.call(() -> String.valueOf(sheetWeb.getEngine().executeScript("location.hash.length"))));
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                Fx.call(() -> { sheetWeb.getEngine().executeScript("document.querySelector('[data-kind=\"hope\"] button').click()"); return null; });
                for (int attempt = 0; attempt < 100
                        && mapper.readTree(store.loadSheet(campaign.getId(), "hero")).path("hope").path("on").asInt() != 1; attempt++)
                    Thread.sleep(100);
                var saved = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(store.loadSheet(campaign.getId(), "hero"));
                assertEquals(1, saved.path("hope").path("on").asInt(), "DM resource edits must persist: "
                        + Fx.call(() -> String.valueOf(sheetWeb.getEngine().executeScript("document.body.textContent"))));
                ((com.fasterxml.jackson.databind.node.ObjectNode) saved.path("hope")).put("on", 3);
                String dmToken = java.net.URI.create(sheetUrl).getFragment();
                var response = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(
                                java.net.URI.create("http://127.0.0.1:" + server.port() + "/api/sheet/hero"))
                        .header("Authorization", "Bearer " + dmToken)
                        .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(saved.toString())).build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode(), response.body());
                String marked = "";
                for (int attempt = 0; attempt < 100; attempt++) {
                    marked = Fx.call(() -> String.valueOf(sheetWeb.getEngine().executeScript(
                            "document.querySelectorAll('[data-kind=\"hope\"] button.on').length")));
                    if ("3".equals(marked)) break;
                    Thread.sleep(100);
                }
                assertEquals("3", marked, "Saved edits from another client must appear live in the DM's WebView");
                Fx.call(() -> {
                    sheetWeb.getEngine().executeScript("document.querySelectorAll('[data-kind=\"hope\"] button')[1].click()");
                    sheet.requestClose();
                    return null;
                });
                for (int attempt = 0; attempt < 100 && !sheetClosed.get(); attempt++) Thread.sleep(100);
                assertTrue(sheetClosed.get(), "Closing must flush pending edits before disposing the WebView");
                assertEquals(2, mapper.readTree(store.loadSheet(campaign.getId(), "hero")).path("hope").path("on").asInt());
            } finally {
                Fx.call(() -> { sheet.close(); return null; });
            }
            Fx.call(() -> {
                window.show(desktop, server, () -> closed.set(true));
                assertEquals(1, desktop.lookupAll(".compendium-window").size());
                desktop.resize(500, 300);
                var frame = (javafx.scene.layout.Region) desktop.lookup(".compendium-window");
                assertTrue(frame.getLayoutX() + frame.getWidth() <= 500);
                assertTrue(frame.getLayoutY() + frame.getHeight() <= 300);
                frame.relocate(10.5, 20.25);
                desktop.resize(501, 301);
                double scale = stage[0].getOutputScaleX();
                for (double value : new double[] {frame.getLayoutX(), frame.getLayoutY(), frame.getWidth(), frame.getHeight()}) {
                    assertEquals(Math.rint(value * scale), value * scale, 1e-9, "Embedded WebView must sit on device pixels");
                }
                window.syncSession(null);
                assertTrue(closed.get());
                assertTrue(desktop.getChildren().isEmpty());
                closed.set(false);
                window.show(desktop, server, () -> closed.set(true));
                window.requestClose();
                assertTrue(closed.get(), "Without the legacy editor, closing the compendium needs no discard guard");
                assertFalse(window.isShowing());
                return null;
            });
        } finally {
            Fx.call(() -> { window.close(); stage[0].close(); return null; });
            server.stop();
        }
    }

    /** An icon the app bundles (any of web/public/item-icons), as a catalog entry names it. */
    private static String bundledIcon() throws Exception {
        Path root = Path.of("web", "public");
        try (var files = Files.walk(root.resolve("item-icons"))) {
            Path icon = files.filter(path -> path.toString().endsWith(".svg")).sorted().findFirst().orElseThrow();
            return "/" + root.relativize(icon).toString().replace('\\', '/');
        }
    }

    private static void assertReadableCatalogControls(WebView web, String selector) throws Exception {
        String problems = Fx.call(() -> String.valueOf(web.getEngine().executeScript("""
                (() => {
                  const root = document.querySelector('%s');
                  const inputs = Array.from(root.querySelectorAll('input:not([type="checkbox"]), textarea, select, option'));
                  const rgb = color => (color.match(/[\\d.]+/g) || []).slice(0, 3).map(Number);
                  const luminance = color => rgb(color).map(v => {
                    v /= 255; return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
                  }).reduce((n, v, i) => n + v * [0.2126, 0.7152, 0.0722][i], 0);
                  const failures = [];
                  for (const input of inputs) {
                    const style = getComputedStyle(input);
                    const background = style.backgroundColor;
                    const check = (color, kind) => {
                      const a = luminance(color), b = luminance(background);
                      const contrast = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
                      if (contrast < 4.5 || !Number.isFinite(contrast))
                        failures.push(input.tagName + ' ' + input.type + ' ' + kind + ': ' + color + ' on ' + background);
                    };
                    check(style.color, 'text');
                    const fill = style.getPropertyValue('-webkit-text-fill-color');
                    if (fill && fill !== 'currentcolor') check(fill, 'text fill');
                    if (input.hasAttribute('placeholder')) {
                      const placeholder = getComputedStyle(input, '::placeholder');
                      check(placeholder.color, 'placeholder');
                    }
                  }
                  return inputs.length ? failures.join('; ') : 'No controls found';
                })()
                """.formatted(selector))));
        assertEquals("", problems, "Compendium controls must have at least 4.5:1 text contrast in the actual WebView");
    }

}
