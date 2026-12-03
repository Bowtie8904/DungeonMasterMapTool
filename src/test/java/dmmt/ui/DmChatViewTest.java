package dmmt.ui;

import dmmt.FxTestSupport;
import dmmt.online.AssetRegistry;
import dmmt.online.Campaign;
import dmmt.online.CampaignStore;
import dmmt.online.OnlineSessionServer;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.TextField;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** DC4: the DM chat page embedded in JavaFX (docs/dm-chat/protocol.md, "Bridge for the DM app"). */
class DmChatViewTest {
    @TempDir Path temp;
    private final List<OnlineSessionServer> servers = new ArrayList<>();
    private final List<Stage> stages = new ArrayList<>();

    @BeforeAll
    static void startFx() throws Exception {
        FxTestSupport.startJavaFx();
    }

    @AfterEach
    void cleanUp() throws Exception {
        fx(() -> { stages.forEach(Stage::close); return null; });
        servers.forEach(OnlineSessionServer::stop);
    }

    private OnlineSessionServer host(String name) throws Exception {
        CampaignStore store = new CampaignStore(temp.resolve(name));
        Campaign campaign = store.create(name);
        var host = new OnlineSessionServer.Host() {
            @Override public CompletableFuture<OnlineSessionServer.MoveResult> moveToken(String playerId, String tokenId, double x, double y) {
                return CompletableFuture.completedFuture(OnlineSessionServer.MoveResult.accepted());
            }
            @Override public void rosterChanged() { }
            @Override public void campaignChanged(Campaign c) { }
            @Override public void dmMessage(com.fasterxml.jackson.databind.JsonNode message) { }
        };
        var server = new OnlineSessionServer(new OnlineSessionServer.Config(0, name, 4, 65536, 50, 100, 3, 60),
                campaign, store, new AssetRegistry(temp.resolve(name + "-cache"), 2048, store), host);
        server.start();
        servers.add(server);
        return server;
    }

    private Stage stage(javafx.scene.Parent root, double width, double height) {
        Stage stage = new Stage();
        stage.setScene(new Scene(root, width, height));
        stage.show();
        stages.add(stage);
        return stage;
    }

    @Test
    void embeddedPageMirrorsTheSecretSettingTracksUnreadWhileHiddenAndSurvivesThePopOut() throws Exception {
        OnlineSessionServer server = host("one");
        List<Boolean> saved = new ArrayList<>();
        DmChatView chat = fx(() -> new DmChatView(true, saved::add));
        StackPane dock = fx(() -> {
            StackPane pane = new StackPane(chat);
            stage(pane, 320, 600);
            chat.syncUrl(server.dmChatUrl());
            return pane;
        });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChatHost))")), "page loads and the bridge is injected");
        await(() -> "true".equals(call(chat, "String(document.querySelector('.chat-secret-toggle') !== null)")),
                "DM composer rendered");
        await(() -> "true".equals(call(chat, "String(window.dmChat.secretRoll())")), "ui.chat.secretRoll is mirrored after load");
        assertTrue(saved.isEmpty(), "Mirroring the setting must not echo back");
        assertEquals("0", call(chat, "String(location.hash.length)"), "token stripped from the URL");

        // Page toggle -> Java setting.
        call(chat, "document.querySelector('.chat-secret-toggle').click(), ''");
        assertEquals(List.of(false), saved);
        assertFalse(fx(chat::secretRoll), "Adversary rolls read the toggle the page changed");
        fx(() -> { chat.setSecretRoll(true); return null; });
        assertEquals("true", call(chat, "String(window.dmChat.secretRoll())"));
        assertEquals(List.of(false), saved);

        // Flyout closed: the node leaves the scene, the page stays loaded and keeps counting unread.
        fx(() -> { chat.setShown(false); dock.getChildren().clear(); return null; });
        call(chat, "window.__dc4Marker = 'still here', ''");
        server.dmChat("Hello while hidden", null);
        await(() -> fx(() -> chat.unreadProperty().get()), "unreadChanged(true) reaches Java while the flyout is closed");
        fx(() -> { dock.getChildren().add(chat); chat.setShown(true); return null; });
        assertFalse(fx(() -> chat.unreadProperty().get()), "opening the flyout marks read");
        assertEquals("false", call(chat, "String(window.dmChat.isUnread())"));

        // Pop-out: re-parent the same view into its own window. WebKit keeps the page (no reload) and renders it.
        Stage popout = fx(() -> {
            dock.getChildren().clear();
            VBox box = new VBox(chat);
            return stage(box, 380, 640);
        });
        assertEquals("still here", call(chat, "String(window.__dc4Marker)"), "re-parenting must not reload the page");
        await(() -> call(chat, "document.body.textContent").contains("Hello while hidden"), "log survives");
        await(() -> fx(() -> distinctColors(chat.webView().snapshot(null, null))) > 8, "re-parented WebView renders content");
        assertSame(popout.getScene(), fx(chat::getScene));

        // Bring it back.
        fx(() -> { ((VBox) chat.getParent()).getChildren().clear(); dock.getChildren().add(chat); popout.close(); return null; });
        assertEquals("still here", call(chat, "String(window.__dc4Marker)"));
        await(() -> fx(() -> distinctColors(chat.webView().snapshot(null, null))) > 8, "docked again and rendered");
    }

    @Test
    void loadsWithHostingShowsPlaceholderWhenStoppedAndLoadsTheNewSessionUrl() throws Exception {
        OnlineSessionServer first = host("first");
        DmChatView chat = fx(() -> new DmChatView(false, value -> { }));
        fx(() -> { stage(new StackPane(chat), 320, 600); return null; });
        assertFalse(fx(chat::isLoaded));
        assertTrue(fx(() -> placeholderVisible(chat)), "not hosting: placeholder");

        String firstUrl = first.dmChatUrl();
        fx(() -> { chat.syncUrl(firstUrl); return null; });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChatHost))")), "first page loads");
        assertFalse(fx(() -> placeholderVisible(chat)));
        call(chat, "window.__dc4Marker = 1, ''");
        fx(() -> { chat.syncUrl(firstUrl); return null; });
        assertEquals("1", call(chat, "String(window.__dc4Marker)"), "same URL: no reload on every changed()");

        fx(() -> { chat.syncUrl(null); return null; });
        assertTrue(fx(() -> placeholderVisible(chat)));
        assertFalse(fx(() -> chat.unreadProperty().get()));
        first.stop();

        OnlineSessionServer second = host("second");
        String secondUrl = second.dmChatUrl();
        assertNotEquals(firstUrl, secondUrl);
        fx(() -> { chat.syncUrl(secondUrl); return null; });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChatHost))")), "new session page loads");
        assertEquals(secondUrl, fx(chat::url));
        second.dmChat("New session", null);
        await(() -> call(chat, "document.body.textContent").contains("New session"), "connected to the new session");
    }

    @Test
    void unreadFollowsTheBridgeAndSecretChangesAreSaved() throws Exception {
        List<Boolean> saved = new ArrayList<>();
        DmChatView chat = fx(() -> new DmChatView(false, saved::add));
        fx(() -> {
            chat.bridge().unreadChanged(true);
            assertTrue(chat.unreadProperty().get());
            chat.bridge().unreadChanged(false);
            assertFalse(chat.unreadProperty().get());
            chat.bridge().unreadChanged(true);
            chat.markRead();
            assertFalse(chat.unreadProperty().get(), "markRead clears the dot even without a page");
            chat.bridge().secretRollChanged(Boolean.TRUE);
            assertTrue(chat.secretRoll());
            return null;
        });
        assertEquals(List.of(true), saved);
    }

    @Test
    void focusInTheChatGuardsMapShortcuts() throws Exception {
        OnlineSessionServer server = host("focus");
        DmChatView chat = fx(() -> new DmChatView(false, value -> { }));
        TextField other = new TextField();
        AtomicInteger shortcuts = new AtomicInteger();
        Scene scene = fx(() -> {
            VBox root = new VBox(other, chat);
            Stage stage = stage(root, 400, 600);
            // The same shape as the DM scene's key guards (DungeonMasterMapToolApplication#embeddedContentHasFocus).
            stage.getScene().addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                if (chat.containsFocus(stage.getScene())) return;
                shortcuts.incrementAndGet();
            });
            chat.syncUrl(server.dmChatUrl());
            return stage.getScene();
        });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChat))")), "page loads");
        fx(() -> { chat.focusInput(); return null; });
        await(() -> fx(() -> chat.containsFocus(scene)), "the WebView owns the focus");
        assertEquals("true", call(chat, "String(document.activeElement === document.querySelector('.dm-chat input[type=text]')"
                + " || document.activeElement?.tagName === 'INPUT')"));
        fx(() -> {
            KeyEvent.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "p", "p", KeyCode.P,
                    false, false, false, false));
            KeyEvent.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "1", "1", KeyCode.DIGIT1,
                    false, false, false, false));
            return null;
        });
        assertEquals(0, shortcuts.get(), "keys typed in the chat must not reach map shortcuts");

        fx(() -> { other.requestFocus(); return null; });
        await(() -> !fx(() -> chat.containsFocus(scene)), "focus moved away");
        fx(() -> {
            KeyEvent.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "p", "p", KeyCode.P,
                    false, false, false, false));
            return null;
        });
        assertEquals(1, shortcuts.get());

        // Popped out: the chat is in another scene, so the main scene's guard does not see its focus.
        Scene popScene = fx(() -> {
            ((VBox) chat.getParent()).getChildren().remove(chat);
            return stage(new VBox(chat), 380, 640).getScene();
        });
        fx(() -> { chat.focusInput(); return null; });
        await(() -> fx(() -> chat.containsFocus(popScene)), "pop-out focus");
        assertFalse(fx(() -> chat.containsFocus(scene)));
    }

    private static boolean placeholderVisible(DmChatView chat) {
        return chat.getChildren().stream().anyMatch(node -> node instanceof javafx.scene.control.Label && node.isVisible())
                && !chat.webView().isVisible();
    }

    private static int distinctColors(WritableImage image) {
        Set<Integer> colors = new HashSet<>();
        var reader = image.getPixelReader();
        for (int y = 0; y < image.getHeight(); y += 4)
            for (int x = 0; x < image.getWidth(); x += 4)
                colors.add(reader.getArgb(x, y));
        return colors.size();
    }

    private static String call(DmChatView chat, String script) {
        try {
            return fx(() -> String.valueOf(chat.webView().getEngine().executeScript(script)));
        } catch (Exception e) {
            return "";
        }
    }

    private static void await(Check check, String what) throws Exception {
        for (int attempt = 0; attempt < 150; attempt++) {
            if (check.ok()) return;
            Thread.sleep(100);
        }
        fail("Timed out: " + what);
    }

    private interface Check { boolean ok() throws Exception; }

    private static <T> T fx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }
}
