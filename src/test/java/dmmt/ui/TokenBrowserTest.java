package dmmt.ui;

import dmmt.testkit.SystemClipboardLock;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import dmmt.fx.Icons;
import dmmt.testkit.Fx;
import dmmt.api.DmControlApi;
import dmmt.model.DmProject.TokenDefinition;
import dmmt.render.TokenArt;
import dmmt.remote.RemoteOperations;
import dmmt.remote.RemoteAssetStore;
import dmmt.remote.RemoteTokens;
import dmmt.service.TokenLibraryService;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(SystemClipboardLock.class)
class TokenBrowserTest
{
    @TempDir Path temp;

    @BeforeAll
    static void startFx() throws Exception
    {
        Fx.start();
    }

    private static TokenBrowser encounter(TokenLibraryService service, java.util.function.Consumer<TokenDefinition> changed)
    {
        return new TokenBrowser(service, changed, TokenBrowser.Mode.ENCOUNTER, new TokenBrowser.Hooks() { });
    }

    @Test
    void sectionSelectorUsesFullWidthAndHighlightsTheActiveChoice() throws Exception
    {
        Fx.run(() -> {
            var tokens = new TokenBrowser(new TokenLibraryService(temp), ignored -> {});
            new Scene(tokens);
            assertNull(tokens.lookup(".token-section-switch"), "The Tokens tab only shows images");
            assertTrue(tokens.controls().keySet().stream().allMatch(id -> id.startsWith("tokens.")));
            var browser = encounter(new TokenLibraryService(temp), ignored -> {});
            var scene = new Scene(browser);
            scene.getStylesheets().add(Icons.STYLESHEET);
            var adversaries = (ToggleButton)browser.controls().get("encounter.adversaries");
            var environments = (ToggleButton)browser.controls().get("encounter.environments");
            var selector = (javafx.scene.layout.HBox)adversaries.getParent();
            assertTrue(selector.getStyleClass().contains("token-section-switch"));
            assertNotNull(adversaries.getGraphic());
            assertNotNull(environments.getGraphic());
            assertTrue(adversaries.isSelected());
            assertFalse(environments.isSelected());
            for (double width : new double[] {200, 270})
            {
                browser.resize(width, 600);
                browser.applyCss();
                browser.layout();
                assertEquals(adversaries.getWidth(), environments.getWidth(), 1.01);
                assertEquals(browser.getWidth() - browser.getInsets().getLeft() - browser.getInsets().getRight(),
                        selector.getWidth(), .01);
                for (var button : java.util.List.of(adversaries, environments))
                {
                    var text = (javafx.scene.text.Text)button.lookup(".text");
                    assertTrue(button.getWidth() >= text.getLayoutBounds().getWidth()
                                    + button.getGraphic().getLayoutBounds().getWidth()
                                    + button.getGraphicTextGap() + button.getInsets().getLeft() + button.getInsets().getRight(),
                            button.getText() + " must fit at sidebar width " + width);
                }
            }
            assertEquals(Color.web("#e8a33d"), adversaries.getTextFill());
            assertEquals(Color.web("#8d94a1"), environments.getTextFill());
            environments.fire();
            browser.applyCss();
            assertFalse(adversaries.isSelected());
            assertTrue(environments.isSelected());
            assertEquals(Color.web("#8d94a1"), adversaries.getTextFill());
            assertEquals(Color.web("#e8a33d"), environments.getTextFill());
            environments.fire();
            assertTrue(environments.isSelected(), "The active section cannot be deselected");
            var visibility = new ControlVisibility();
            browser.controls().forEach(visibility::register);
            var api = new DmControlApi(visibility);
            visibility.apply(Set.of("encounter.adversaries"));
            browser.layout();
            assertFalse(adversaries.isManaged());
            assertEquals(selector.getWidth() - selector.getInsets().getLeft() - selector.getInsets().getRight(),
                    environments.getWidth(), .01);
            api.execute("encounter.adversaries", Map.of());
            assertTrue(adversaries.isSelected(), "The hidden control remains available through the API");
        });
    }

    @Test
    void browserSearchIncludesFolderDescendantsAndControlsRemainAvailableWhenHidden() throws Exception
    {
        Fx.run(() -> {
            TokenLibraryService library = new TokenLibraryService(temp);
            library.createFolder(TokenLibraryService.Section.IMAGES, "", "Party");
            library.createFolder(TokenLibraryService.Section.IMAGES, "Party", "Heroes");
            library.createFolder(TokenLibraryService.Section.IMAGES, "", "Monsters");
            library.put(TokenDefinition.builder().id("hero").name("Ranger").build(), "Party/Heroes");
            library.put(TokenDefinition.builder().id("orc").name("Orc").build(), "Monsters");
            TokenBrowser browser = new TokenBrowser(library, token -> {
            });
            new Scene(browser);
            TreeView<?> tree = (TreeView<?>)browser.getChildren().stream().filter(TreeView.class::isInstance).findFirst().orElseThrow();
            TextField search = (TextField)browser.lookup("#token-search");
            search.setText("party ranger");
            assertEquals(1, tree.getRoot().getChildren().size());
            assertEquals(1, tree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().size());
            search.setText("no match");
            assertTrue(tree.getRoot().getChildren().isEmpty());
            search.setText("monsters");
            assertEquals(1, tree.getRoot().getChildren().size());
            assertEquals(1, tree.getRoot().getChildren().getFirst().getChildren().size());
            ControlVisibility visibility = new ControlVisibility();
            browser.controls().forEach((id, node) -> visibility.register(id, node));
            DmControlApi api = new DmControlApi(visibility);
            visibility.apply(browser.controls().keySet());
            assertTrue(browser.controls().values().stream().noneMatch(javafx.scene.Node::isVisible));
            assertEquals(browser.controls().size(), api.describe().size());
            api.execute("tokens.refresh", Map.of());
            assertTrue(api.keyImage("tokens.create", null).length > 100);
            visibility.apply(Set.of());
            assertTrue(browser.controls().values().stream().allMatch(javafx.scene.Node::isManaged));
        });
    }

    @Test
    void adversaryClipboardImportEditsArtworkAndPersistsInItsOwnSearchableSection() throws Exception
    {
        Fx.run(() -> {
            var clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
            var previous = new javafx.scene.input.ClipboardContent();
            for (var format : clipboard.getContentTypes())
            {
                var data = clipboard.getContent(format);
                if (data != null) previous.put(format, data);
            }
            try
            {
                var service = new TokenLibraryService(temp);
                service.createFolder(TokenLibraryService.Section.IMAGES, "", "Monsters");
                service.createFolder(TokenLibraryService.Section.IMAGES, "Monsters", "Caves");
                service.createFolder(TokenLibraryService.Section.IMAGES, "", "Portraits");
                service.createFolder(TokenLibraryService.Section.ADVERSARIES, "", "Monsters");
                service.createFolder(TokenLibraryService.Section.ADVERSARIES, "Monsters", "Caves");
                service.put(TokenDefinition.builder().id("image").name("Cave image").build(), "Monsters/Caves");
                AtomicReference<TokenDefinition> changed = new AtomicReference<>();
                var images = new TokenBrowser(service, ignored -> {});
                new Scene(images);
                var imageTree = (TreeView<?>)images.getChildren().stream().filter(TreeView.class::isInstance)
                        .findFirst().orElseThrow();
                assertEquals(2, imageTree.getRoot().getChildren().size());
                var browser = encounter(service, changed::set);
                new Scene(browser);
                var tree = (TreeView<?>)browser.getChildren().stream().filter(TreeView.class::isInstance)
                        .findFirst().orElseThrow();
                var search = (TextField)browser.lookup("#encounter-search");
                var visibility = new ControlVisibility();
                browser.controls().forEach(visibility::register);
                var api = new DmControlApi(visibility);
                assertEquals(1, tree.getRoot().getChildren().size(), "Images folders are not Adversaries folders");
                tree.getRoot().getChildren().getFirst().setExpanded(true);
                tree.getSelectionModel().select(2);
                var content = new javafx.scene.input.ClipboardContent();
                content.putString("""
                        {"format":"daggerheart-companion/adversary","version":1,"system":"daggerheart",
                         "adversary":{"name":"Burrower","tier":1,"difficulty":14,"maxHp":8,"maxStress":3,
                          "features":[{"name":"Claws","classification":"Action","description":"Attack"}]},
                         "token":{"name":"Burrower","color":"#000000"},
                         "state":{"markedHp":7,"dead":true}}
                        """);
                clipboard.setContent(content);
                Platform.runLater(() -> {
                    DialogPane pane = openTokenDialog();
                    ((TextField)pane.lookup("#token-name")).setText("Cave Burrower");
                    var color = (ColorPicker)pane.lookup("#token-color");
                    color.setValue(Color.BLUE);
                    color.fireEvent(new javafx.event.ActionEvent());
                    @SuppressWarnings("unchecked")
                    Spinner<Double> size = (Spinner<Double>)pane.lookup("#token-size");
                    size.getValueFactory().setValue(2.5);
                    var image = new javafx.scene.input.ClipboardContent();
                    image.putImage(new WritableImage(70, 40));
                    clipboard.setContent(image);
                    javafx.event.Event.fireEvent(pane, new javafx.scene.input.KeyEvent(
                            javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.V,
                            false, true, false, false));
                    ButtonType save = pane.getButtonTypes().stream().filter(b -> b != ButtonType.CANCEL).findFirst().orElseThrow();
                    ((Button)pane.lookupButton(save)).fire();
                });
                visibility.apply(Set.of("encounter.adversaries.import"));
                api.execute("encounter.adversaries.import", Map.of());
                var imported = changed.get();
                assertNotNull(imported);
                assertEquals("Cave Burrower", imported.getName());
                assertEquals("Claws", imported.getAdversary().getFeatures().getFirst().getName());
                assertEquals("#0000FF", imported.getColor());
                assertEquals(2.5, imported.getSizeTiles());
                assertEquals(70, TokenArt.decode(imported.getSourceImage()).getWidth());
                assertEquals(40, TokenArt.decode(imported.getSourceImage()).getHeight());
                assertEquals(256, TokenArt.decode(imported.getImage()).getWidth());
                assertEquals("Monsters/Caves", service.load().getEntries().stream()
                        .filter(e -> imported.getId().equals(e.getToken().getId()))
                        .findFirst().orElseThrow().getFolder());
                browser.refresh();
                search.setText("monsters burrower");
                assertEquals(1, tree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().size());
                api.execute("encounter.environments", Map.of());
                assertTrue(tree.getRoot().getChildren().isEmpty(), "Adversaries never appear as environments");
                api.execute("encounter.adversaries", Map.of());
                images.refresh();
                var imageSearch = (TextField)images.lookup("#token-search");
                imageSearch.setText("monsters burrower");
                assertTrue(imageTree.getRoot().getChildren().isEmpty(), "Adversaries never leak into Images");
                imageSearch.setText("cave image");
                assertEquals(1, imageTree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().size());
                search.setText("cave image");
                assertTrue(tree.getRoot().getChildren().isEmpty(), "Ordinary images never appear as adversaries");
                var reloaded = new TokenLibraryService(temp).load().getEntries().stream()
                        .filter(e -> e.getToken().getId().equals(imported.getId())).findFirst().orElseThrow();
                assertEquals("Monsters/Caves", reloaded.getFolder());
                assertEquals(imported.getAdversary(), reloaded.getToken().getAdversary());
                assertEquals(imported.getSizeTiles(), reloaded.getToken().getSizeTiles());
            }
            finally
            {
                clipboard.setContent(previous);
            }
        });
    }

    @Test
    void environmentClipboardImportSavesWithoutAnEditorAndOpensStatblocksInsteadOfTheEditor() throws Exception
    {
        Fx.run(() -> {
            var clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
            var previous = new javafx.scene.input.ClipboardContent();
            for (var format : clipboard.getContentTypes())
            {
                var data = clipboard.getContent(format);
                if (data != null) previous.put(format, data);
            }
            try
            {
                var service = new TokenLibraryService(temp);
                service.createFolder(TokenLibraryService.Section.ENVIRONMENTS, "", "Tier 2");
                service.put(TokenDefinition.builder().id("foe").name("Test Foe")
                        .adversary(dmmt.model.DaggerheartAdversary.builder().name("Test Foe").tier(1).build()).build(), "");
                AtomicReference<TokenDefinition> opened = new AtomicReference<>();
                AtomicReference<TokenDefinition> changed = new AtomicReference<>();
                var browser = new TokenBrowser(service, changed::set, TokenBrowser.Mode.ENCOUNTER, new TokenBrowser.Hooks()
                {
                    @Override public void openStatblock(TokenDefinition token) { opened.set(token); }
                    @Override public String activeEnvironmentId() { return null; }
                });
                new Scene(browser);
                var tree = (TreeView<?>)browser.getChildren().stream().filter(TreeView.class::isInstance)
                        .findFirst().orElseThrow();
                ((ToggleButton)browser.controls().get("encounter.environments")).fire();
                assertEquals(1, tree.getRoot().getChildren().size(), "Only the Environments tree is shown");
                tree.getSelectionModel().select(1);
                var content = new javafx.scene.input.ClipboardContent();
                content.putString("""
                        {"format":"daggerheart-companion/environment","version":1,"system":"daggerheart",
                         "environment":{"name":"Test Hall","tier":2,"category":"Exploration","difficulty":12,
                          "features":[{"name":"Test Gust","classification":"Action","description":"Countdown (3)."}]},
                         "token":{"name":"Test Hall","imageUrl":null},"state":{"tokens":5}}
                        """);
                clipboard.setContent(content);
                ((Button)browser.controls().get("encounter.environments.import")).fire();
                var imported = changed.get();
                assertNotNull(imported, "Environments are saved without opening the token editor");
                assertEquals("Test Hall", imported.getName());
                assertEquals(12, imported.getEnvironment().getDifficulty());
                assertEquals(dmmt.model.DmProject.TokenShape.SQUARE, imported.getShape());
                var entry = service.load().getEntries().stream()
                        .filter(e -> imported.getId().equals(e.getToken().getId())).findFirst().orElseThrow();
                assertEquals("Tier 2", entry.getFolder());
                assertEquals(TokenLibraryService.Section.ENVIRONMENTS, entry.section());
                tree.getRoot().getChildren().getFirst().setExpanded(true);
                tree.getSelectionModel().select(2);
                javafx.event.Event.fireEvent(tree, new javafx.scene.input.KeyEvent(
                        javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.ENTER,
                        false, false, false, false));
                assertEquals(imported.getId(), opened.get().getId(), "Enter opens the statblock, not the editor");
                ((ToggleButton)browser.controls().get("encounter.adversaries")).fire();
                assertEquals(1, tree.getRoot().getChildren().size(),
                        "Only the adversary shows; the environment and its folder stay in Environments");
                tree.getSelectionModel().select(1);
                javafx.event.Event.fireEvent(tree, new javafx.scene.input.KeyEvent(
                        javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.ENTER,
                        false, false, false, false));
                assertEquals("foe", opened.get().getId(), "Adversaries open their statblock too");
                assertEquals("foe", browser.findAdversary("test foe").getId());
                assertNull(browser.findAdversary("Test Hall"));
            }
            finally
            {
                clipboard.setContent(previous);
            }
        });
    }

    private static DialogPane openTokenDialog()
    {
        return (DialogPane)javafx.stage.Window.getWindows().stream()
                .filter(w -> w.getScene() != null && w.getScene().lookup("#token-name") != null)
                .findFirst().orElseThrow().getScene().getRoot();
    }

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpeg", "tiff"})
    void adversaryImportDownloadsExportedArtworkAndCancelDoesNotCreateATemplate(String imageFormat) throws Exception
    {
        var image = new java.awt.image.BufferedImage(120, 60, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(image, imageFormat, bytes));
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/adversary.png", exchange -> {
            try (exchange)
            {
                exchange.getResponseHeaders().set("Content-Type", "image/" + imageFormat);
                exchange.sendResponseHeaders(200, bytes.size());
                exchange.getResponseBody().write(bytes.toByteArray());
            }
        });
        server.start();
        var previous = new javafx.scene.input.ClipboardContent();
        AtomicReference<TokenBrowser> browser = new AtomicReference<>();
        AtomicReference<TokenDefinition> accepted = new AtomicReference<>();
        var service = new TokenLibraryService(temp);
        try
        {
            Fx.run(() -> {
                var clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
                for (var format : clipboard.getContentTypes())
                {
                    var data = clipboard.getContent(format);
                    if (data != null) previous.put(format, data);
                }
                var content = new javafx.scene.input.ClipboardContent();
                content.putString("""
                        {"format":"daggerheart-companion/adversary","version":1,"system":"daggerheart",
                         "adversary":{"name":"Artwork import","tier":1,"difficulty":14,"maxHp":8,"maxStress":3},
                         "token":{"imageUrl":"http://127.0.0.1:%d/adversary.png"}}
                        """.formatted(server.getAddress().getPort()));
                clipboard.setContent(content);
                browser.set(encounter(service, accepted::set));
                new Scene(browser.get());
                ((Button)browser.get().controls().get("encounter.adversaries.import")).fire();
            });
            awaitFx(() -> {
                if (javafx.stage.Window.getWindows().stream().noneMatch(w ->
                        w.getScene() != null && w.getScene().lookup("#token-name") != null))
                    return false;
                var pane = openTokenDialog();
                var save = pane.getButtonTypes().stream().filter(b -> b != ButtonType.CANCEL).findFirst().orElseThrow();
                ((Button)pane.lookupButton(save)).fire();
                return true;
            });
            awaitFx(() -> accepted.get() != null);
            var imported = service.load().getEntries().getFirst().getToken();
            assertEquals("#D64545", imported.getColor());
            assertEquals("Artwork import", imported.getAdversary().getName());
            Fx.run(() -> {
                assertEquals(120, TokenArt.decode(imported.getSourceImage()).getWidth());
                assertEquals(60, TokenArt.decode(imported.getSourceImage()).getHeight());
                assertEquals(256, TokenArt.decode(imported.getImage()).getWidth());
                assertEquals(256, TokenArt.decode(imported.getImage()).getHeight());
                assertEquals(1, imported.getZoom());
                assertEquals(.5, imported.getCenterX());
                assertEquals(.5, imported.getCenterY());
                var content = new javafx.scene.input.ClipboardContent();
                content.putString("""
                        {"format":"daggerheart-companion/adversary","version":1,"system":"daggerheart",
                         "adversary":{"name":"Cancelled","tier":1,"difficulty":14,"maxHp":8,"maxStress":3}}
                        """);
                javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
                ((ToggleButton)browser.get().controls().get("encounter.adversaries")).fire();
                Platform.runLater(() -> ((Button)openTokenDialog().lookupButton(ButtonType.CANCEL)).fire());
                var tree = browser.get().getChildren().stream().filter(TreeView.class::isInstance).findFirst().orElseThrow();
                javafx.event.Event.fireEvent(tree, new javafx.scene.input.KeyEvent(
                        javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.V,
                        false, true, false, false));
            });
            assertEquals(1, service.load().getEntries().size());
        }
        finally
        {
            server.stop(0);
            Fx.run(() -> javafx.scene.input.Clipboard.getSystemClipboard().setContent(previous));
        }
    }

    @Test
    void remoteBrowserCreatesAgainstHostAndNeverReadsOrWritesTheClientLibraryWhileConnected() throws Exception
    {
        TokenLibraryService local = new TokenLibraryService(temp);
        local.put(TokenDefinition.builder().id("local").name("Local only").build(), "");
        byte[] originalFile = java.nio.file.Files.readAllBytes(temp.resolve("tokens.json"));
        AtomicReference<TokenBrowser> browser = new AtomicReference<>();
        AtomicReference<RemoteTokens.State> state = new AtomicReference<>(new RemoteTokens.State(0,
                java.util.List.of("Host folder"), java.util.List.of(new RemoteTokens.Entry("Host folder",
                new RemoteTokens.Definition("host", "Host only", "#123456", 1, dmmt.model.DmProject.TokenShape.SQUARE,
                        false, 1, .5, .5, null, null)))));
        AtomicInteger queries = new AtomicInteger();
        AtomicInteger commands = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean connected = new java.util.concurrent.atomic.AtomicBoolean(true);
        RemoteOperations.Connection connection = new RemoteOperations.Connection()
        {
            @Override public boolean connected() { return connected.get(); }
            @Override public CompletableFuture<com.fasterxml.jackson.databind.JsonNode> query(
                    String domain, String action, com.fasterxml.jackson.databind.JsonNode payload)
            {
                assertTrue(Platform.isFxApplicationThread());
                assertEquals("tokens", domain);
                assertEquals("list", action);
                queries.incrementAndGet();
                return CompletableFuture.completedFuture(RemoteTokens.json(state.get()));
            }
            @Override public CompletableFuture<com.fasterxml.jackson.databind.JsonNode> command(
                    String domain, String action, com.fasterxml.jackson.databind.JsonNode payload)
            {
                assertTrue(Platform.isFxApplicationThread());
                assertEquals("tokens", domain);
                assertEquals("change", action);
                commands.incrementAndGet();
                try
                {
                    var request = dmmt.service.JsonMappers.create().treeToValue(payload, RemoteTokens.Request.class);
                    assertEquals(RemoteTokens.Operation.PUT, request.operation());
                    assertEquals(0, request.revision());
                    assertEquals("Created on host", request.token().name());
                    var entries = new java.util.ArrayList<>(state.get().entries());
                    entries.add(new RemoteTokens.Entry(request.folder(), request.token()));
                    state.set(new RemoteTokens.State(1, state.get().folders(), entries));
                    return CompletableFuture.completedFuture(RemoteTokens.json(state.get()));
                }
                catch (java.io.IOException error)
                {
                    return CompletableFuture.failedFuture(error);
                }
            }
            @Override public CompletableFuture<RemoteAssetStore.AssetDescriptor> upload(Path file)
            {
                return CompletableFuture.failedFuture(new AssertionError("Image-free tokens need no upload"));
            }
            @Override public CompletableFuture<Path> download(RemoteAssetStore.AssetDescriptor asset)
            {
                return CompletableFuture.failedFuture(new AssertionError("Image-free tokens need no download"));
            }
        };
        Fx.run(() -> {
            browser.set(new TokenBrowser(local, ignored -> fail("B must not optimistically update host map definitions")));
            new Scene(browser.get());
            browser.get().beginRemote(connection);
        });
        awaitFx(() -> browser.get().find("host") != null);
        Fx.run(() -> {
            assertNull(browser.get().find("local"));
            var copied = browser.get().find("host");
            copied.setName("Not a library mutation");
            assertEquals("Host only", browser.get().find("host").getName());
            assertFalse(browser.get().find("host").isBorder());
        });
        java.nio.file.Files.writeString(temp.resolve("tokens.json"), "invalid local library: remote mode must never load this");
        Fx.run(() -> {
            Platform.runLater(() -> {
                var dialog = javafx.stage.Window.getWindows().stream()
                        .filter(window -> window.getScene() != null && window.getScene().lookup("#token-name") != null)
                        .findFirst().orElseThrow();
                ((TextField)dialog.getScene().lookup("#token-name")).setText("Created on host");
                DialogPane pane = (DialogPane)dialog.getScene().getRoot();
                var save = pane.getButtonTypes().stream().filter(button -> button != ButtonType.CANCEL).findFirst().orElseThrow();
                ((Button)pane.lookupButton(save)).fire();
            });
            ((Button)browser.get().controls().get("tokens.create")).fire();
        });
        awaitFx(() -> commands.get() == 1 && browser.get().find(state.get().entries().getLast().token().id()) != null);
        assertEquals("invalid local library: remote mode must never load this",
                java.nio.file.Files.readString(temp.resolve("tokens.json")));
        connected.set(false);
        Fx.run(() -> {
            int before = queries.get();
            browser.get().refresh();
            browser.get().tickRemote();
            assertEquals(before, queries.get(), "Disconnected clients must not poll or load local data");
        });
        java.nio.file.Files.write(temp.resolve("tokens.json"), originalFile);
        Fx.run(() -> {
            browser.get().endRemote();
            assertNotNull(browser.get().find("local"));
            assertNull(browser.get().find("host"));
        });
        assertEquals(1, commands.get());
    }

    private static void awaitFx(java.util.function.BooleanSupplier condition) throws Exception
    {
        Fx.await(Duration.ofSeconds(30), "The remote token browser did not finish synchronization.", condition);
    }

    @Test
    void editorRetainsOriginalForLaterRealignmentAndSavesImageFreeTokens() throws Exception
    {
        Fx.run(() -> {
            WritableImage source = new WritableImage(120, 80);
            for (int y = 0; y < 80; y++)
                for (int x = 0; x < 120; x++)
                    source.getPixelWriter().setColor(x, y, Color.RED);
            TokenDefinition original = TokenDefinition.builder().id("hero").name("Hero").build();
            Dialog<TokenDefinition> dialog = TokenEditor.create(null, original, source);
            assertNull(original.getSourceImage(), "Cancel/edit staging does not mutate the original");
            Slider zoom = (Slider)dialog.getDialogPane().lookup("#token-zoom");
            zoom.setValue(2);
            ButtonType save = dialog.getDialogPane().getButtonTypes().stream().filter(b -> b != ButtonType.CANCEL).findFirst().orElseThrow();
            ((Button)dialog.getDialogPane().lookupButton(save)).fire();
            TokenDefinition result = dialog.getResultConverter().call(save);
            assertNotNull(result.getImage());
            assertNotNull(result.getSourceImage());
            assertEquals(2, result.getZoom());
            assertEquals(120, TokenArt.decode(result.getSourceImage()).getWidth());
            assertEquals(256, TokenArt.decode(result.getImage()).getWidth());
            Dialog<TokenDefinition> reopened = TokenEditor.create(null, result, null);
            assertEquals(2, ((Slider)reopened.getDialogPane().lookup("#token-zoom")).getValue());
            Dialog<TokenDefinition> plain = TokenEditor.create(null, original, null);
            ButtonType plainSave = plain.getDialogPane().getButtonTypes().stream().filter(b -> b != ButtonType.CANCEL).findFirst().orElseThrow();
            ((Button)plain.getDialogPane().lookupButton(plainSave)).fire();
            TokenDefinition colorOnly = plain.getResultConverter().call(plainSave);
            assertNull(colorOnly.getImage());
            assertEquals(1, colorOnly.getSizeTiles());
        });
    }

    @Test
    void editorShapeAndBorderChangeTheCropPreviewAndSurviveReopening() throws Exception
    {
        Fx.run(() -> {
            WritableImage source = new WritableImage(100, 100);
            for (int y = 0; y < 100; y++)
                for (int x = 0; x < 100; x++)
                    source.getPixelWriter().setColor(x, y, x < 50 ? Color.RED : Color.TRANSPARENT);
            var original = TokenDefinition.builder().id("shape").name("Shape").build();
            Dialog<TokenDefinition> dialog = TokenEditor.create(null, original, source);
            var pane = dialog.getDialogPane();
            CheckBox border = (CheckBox)pane.lookup("#token-border");
            @SuppressWarnings("unchecked")
            ComboBox<dmmt.model.DmProject.TokenShape> shape =
                    (ComboBox<dmmt.model.DmProject.TokenShape>)pane.lookup("#token-shape");
            var canvas = (javafx.scene.canvas.Canvas)pane.lookup("#token-preview");
            var transparent = new javafx.scene.SnapshotParameters();
            transparent.setFill(Color.TRANSPARENT);
            assertTrue(border.isSelected());
            assertEquals(dmmt.model.DmProject.TokenShape.CIRCLE, shape.getValue());
            assertEquals(0, canvas.snapshot(transparent, null).getPixelReader().getColor(15, 15).getOpacity());
            shape.setValue(dmmt.model.DmProject.TokenShape.SQUARE);
            assertEquals(Color.RED, canvas.snapshot(transparent, null).getPixelReader().getColor(15, 15));
            assertTrue(canvas.snapshot(transparent, null).getPixelReader().getColor(230, 140).getOpacity() > 0);
            border.setSelected(false);
            assertEquals(0, canvas.snapshot(transparent, null).getPixelReader().getColor(230, 140).getOpacity(),
                    "Border off also removes the added background");
            assertEquals(0, canvas.snapshot(transparent, null).getPixelReader().getColor(277, 140).getOpacity(),
                    "No outline remains");
            ButtonType save = pane.getButtonTypes().stream().filter(b -> b != ButtonType.CANCEL).findFirst().orElseThrow();
            ((Button)pane.lookupButton(save)).fire();
            var result = dialog.getResultConverter().call(save);
            assertFalse(result.isBorder());
            assertEquals(dmmt.model.DmProject.TokenShape.SQUARE, result.getShape());
            assertEquals(0, TokenArt.decode(result.getImage()).getPixelReader().getColor(200, 128).getOpacity(),
                    "Saved artwork never bakes in a background");
            var reopened = TokenEditor.create(null, result, null);
            assertFalse(((CheckBox)reopened.getDialogPane().lookup("#token-border")).isSelected());
            assertEquals(result.getShape(), ((ComboBox<?>)reopened.getDialogPane().lookup("#token-shape")).getValue());
            assertTrue(original.isBorder());
            assertEquals(dmmt.model.DmProject.TokenShape.CIRCLE, original.getShape(), "Editing is staged until save");
        });
    }

    @Test
    void editorCtrlVPastesAnImageAndLeavesOrdinaryTextPasteAlone() throws Exception
    {
        Fx.run(() -> {
            var clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
            var previous = new javafx.scene.input.ClipboardContent();
            for (var format : clipboard.getContentTypes())
            {
                var data = clipboard.getContent(format);
                if (data != null) previous.put(format, data);
            }
            try
            {
                var content = new javafx.scene.input.ClipboardContent();
                content.putImage(new WritableImage(37, 29));
                clipboard.setContent(content);
                var original = TokenDefinition.builder().id("hero").name("Hero").build();
                Dialog<TokenDefinition> dialog = TokenEditor.create(null, original, null);
                var pane = dialog.getDialogPane();
                javafx.event.Event.fireEvent(pane, new javafx.scene.input.KeyEvent(
                        javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.V,
                        false, true, false, false));
                ButtonType save = pane.getButtonTypes().stream().filter(b -> b != ButtonType.CANCEL).findFirst().orElseThrow();
                ((Button)pane.lookupButton(save)).fire();
                var token = dialog.getResultConverter().call(save);
                assertEquals(37, TokenArt.decode(token.getSourceImage()).getWidth());
                assertEquals(29, TokenArt.decode(token.getSourceImage()).getHeight());
                content.putString("pasted name");
                clipboard.setContent(content);
                var plain = TokenEditor.create(null, original, null);
                try
                {
                    plain.show();
                    plain.getDialogPane().applyCss();
                    var name = (TextField)plain.getDialogPane().lookup("#token-name");
                    name.selectAll();
                    javafx.event.Event.fireEvent(name, new javafx.scene.input.KeyEvent(
                            javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.V,
                            false, true, false, false));
                    assertEquals("pasted name", name.getText());
                    ButtonType plainSave = plain.getDialogPane().getButtonTypes().stream().filter(b -> b != ButtonType.CANCEL).findFirst().orElseThrow();
                    assertNull(plain.getResultConverter().call(plainSave).getSourceImage());
                }
                finally
                {
                    plain.close();
                }
            }
            finally
            {
                clipboard.setContent(previous);
            }
        });
    }

    @Test
    void imageImportAcceptsTiffThroughImageIoAndReportsUnsupportedFiles() throws Exception
    {
        var image = new java.awt.image.BufferedImage(12, 8, java.awt.image.BufferedImage.TYPE_INT_RGB);
        Path file = temp.resolve("token.tiff");
        assertTrue(javax.imageio.ImageIO.write(image, "tiff", file.toFile()));
        Fx.run(() -> assertEquals(12, TokenEditor.readImage(file.toFile()).getWidth()));
        Path webp = temp.resolve("token.webp");
        java.nio.file.Files.write(webp, java.util.Base64.getDecoder().decode("UklGRh4AAABXRUJQVlA4TBEAAAAvAAAAEAcQERGIiP4HAA=="));
        Fx.run(() -> assertEquals(1, TokenEditor.readImage(webp.toFile()).getWidth()));
        java.nio.file.Files.writeString(temp.resolve("invalid.txt"), "not an image");
        Fx.run(() -> assertThrows(java.io.IOException.class, () -> TokenEditor.readImage(temp.resolve("invalid.txt").toFile())));
    }

}
