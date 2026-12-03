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

    @Test
    void deleteButtonIsAPlainIconLikeTheNativeChatNotABlueChip() throws Exception {
        OnlineSessionServer server = host("delete");
        DmChatView chat = fx(() -> new DmChatView(false, value -> { }));
        fx(() -> { stage(new StackPane(chat), 320, 600); chat.syncUrl(server.dmChatUrl()); return null; });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChat))")), "page loads");
        server.dmChat("Delete me", null);
        await(() -> "true".equals(call(chat, "String(document.querySelector('.message-delete') !== null)")), "card with delete");
        String style = "getComputedStyle(document.querySelector('.message-delete'))";
        // Before the fix `.entry button:not(.share-icon)` won: background rgba(79, 195, 247, 0.1) and a solid border.
        assertEquals("rgba(0, 0, 0, 0)", call(chat, style + ".backgroundColor"));
        assertEquals("0px", call(chat, style + ".borderTopWidth"));
        assertEquals("0.4", call(chat, style + ".opacity"));
        assertEquals("rgb(157, 169, 185)", call(chat, style + ".color"), "the native chat's #9da9b9 icon");
        assertEquals("14px", call(chat, "getComputedStyle(document.querySelector('.message-delete svg')).width"));
    }

    @Test
    void enterSendsAndOtherKeysEditTheInputDockedAndPoppedOut() throws Exception {
        OnlineSessionServer server = host("enter");
        DmChatView chat = fx(() -> new DmChatView(false, value -> { }));
        AtomicInteger mapShortcuts = new AtomicInteger();
        Scene docked = fx(() -> {
            // Like the rail flyout: the view inside a ScrollPane, under a key filter guarded like the DM scene's.
            javafx.scene.control.ScrollPane scroll = new javafx.scene.control.ScrollPane(new VBox(chat));
            scroll.setFitToWidth(true);
            scroll.setFitToHeight(true);
            Stage stage = stage(scroll, 320, 600);
            stage.getScene().addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                if (!chat.containsFocus(stage.getScene())) mapShortcuts.incrementAndGet();
            });
            chat.syncUrl(server.dmChatUrl());
            return stage.getScene();
        });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChat))")), "page loads");
        server.dmChat("Socket ready", null);
        await(() -> call(chat, "document.querySelector('.log').textContent").contains("Socket ready"), "connected");
        typeAndSend(chat, docked, "Sent from the flyout");
        assertEquals(0, mapShortcuts.get(), "keys typed in the chat never reach map shortcuts");

        Scene popped = fx(() -> {
            ((VBox) chat.getParent()).getChildren().remove(chat);
            return stage(new VBox(chat), 380, 640).getScene();
        });
        typeAndSend(chat, popped, "Sent from the pop-out");
    }

    /** Real JavaFX key events through the scene's focus owner (the WebView), as typing does. */
    private void typeAndSend(DmChatView chat, Scene scene, String message) throws Exception {
        fx(() -> { chat.focusInput(); return null; });
        await(() -> fx(() -> chat.containsFocus(scene)), "the WebView owns the focus");
        call(chat, "document.querySelector('.composer input').value = '', ''");
        // Letters including the pause key letter, Backspace, Left, then Ctrl+A so the message replaces everything.
        keys(scene, "a", "p", "BACK_SPACE", "LEFT", "x");
        await(() -> "xa".equals(call(chat, "document.querySelector('.composer input').value")), "letters, Backspace and arrows edit");
        fx(() -> { press(scene, KeyCode.A, "a", false, true); return null; });
        keys(scene, message.split(""));
        await(() -> message.equals(call(chat, "document.querySelector('.composer input').value")), "Ctrl+A selects all");
        fx(() -> { press(scene, KeyCode.ENTER, "\r", false, false); return null; });
        await(() -> call(chat, "document.querySelector('.log').textContent").contains(message), "Enter sent dmChat: " + message);
        await(() -> "".equals(call(chat, "document.querySelector('.composer input').value")), "input cleared by dmResult");
        call(chat, "document.querySelector('.composer input').value = 'Shift and Enter', ''");
        fx(() -> { press(scene, KeyCode.ENTER, "\r", true, false); return null; });
        await(() -> call(chat, "document.querySelector('.log').textContent").contains("Shift and Enter"),
                "Shift+Enter sends, as in the player chat");
    }

    private static void keys(Scene scene, String... keys) throws Exception {
        fx(() -> {
            for (String key : keys) {
                switch (key) {
                    case "BACK_SPACE" -> press(scene, KeyCode.BACK_SPACE, "\b", false, false);
                    case "LEFT" -> press(scene, KeyCode.LEFT, "", false, false);
                    case " " -> press(scene, KeyCode.SPACE, " ", false, false);
                    default -> press(scene, KeyCode.getKeyCode(key.toUpperCase()), key, key.equals(key.toUpperCase())
                            && !key.equals(key.toLowerCase()), false);
                }
            }
            return null;
        });
    }

    private static void press(Scene scene, KeyCode code, String text, boolean shift, boolean control) {
        javafx.scene.Node target = scene.getFocusOwner();
        KeyCode key = code == null ? KeyCode.UNDEFINED : code;
        KeyEvent.fireEvent(target, new KeyEvent(KeyEvent.KEY_PRESSED, "", text, key, shift, control, false, false));
        if (!control && key != KeyCode.LEFT && key != KeyCode.BACK_SPACE)
            KeyEvent.fireEvent(target, new KeyEvent(KeyEvent.KEY_TYPED, text, "", KeyCode.UNDEFINED, shift, control, false, false));
        KeyEvent.fireEvent(target, new KeyEvent(KeyEvent.KEY_RELEASED, "", text, key, shift, control, false, false));
    }

    @Test
    void sourcePreviewsShowBesideTheChatOutsideTheWebViewDockedAndPoppedOut() throws Exception {
        OnlineSessionServer server = host("preview");
        DmChatView chat = fx(() -> new DmChatView(false, value -> { }));
        javafx.geometry.Rectangle2D screen = fx(() -> javafx.stage.Screen.getPrimary().getVisualBounds());
        StackPane dock = fx(() -> {
            StackPane pane = new StackPane(chat);
            Stage stage = stage(pane, 320, 600);
            // Docked: the rail flyout at the right edge of the screen.
            stage.setX(screen.getMaxX() - 330);
            stage.setY(screen.getMinY() + 20);
            chat.syncUrl(server.dmChatUrl());
            chat.setShown(true);
            return pane;
        });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChatHost))")), "bridge injected");
        String request = "JSON.stringify({ source: 'Bard', name: 'Rally', text: 'Rally your **allies**.', left: 10, top: 200,"
                + " right: 300, bottom: 230, focus: %s })";

        call(chat, "window.dmChatHost.showPreview(" + request.formatted("false") + "), ''");
        assertFalse(fx(() -> chat.sourcePreview().isShowing()), "the hover delay comes first");
        await(() -> fx(() -> chat.sourcePreview().isShowing()), "shown after the tooltip delay");
        assertLeftOfTheChat(chat, 200);
        javafx.scene.control.Tooltip tooltip = fx(() -> chat.sourcePreview().tooltip());
        assertTrue(fx(() -> tooltip.getGraphic().getStyleClass().contains("source-preview")));
        assertEquals("Rally", fx(() -> ((javafx.scene.control.Label) ((VBox) tooltip.getGraphic()).getChildren().get(1)).getText()));

        call(chat, "window.dmChatHost.hidePreview(false), ''");
        assertTrue(fx(() -> chat.sourcePreview().isShowing()), "hides after a short delay");
        await(() -> !fx(() -> chat.sourcePreview().isShowing()), "hidden");
        call(chat, "window.dmChatHost.showPreview(" + request.formatted("true") + "), ''");
        assertTrue(fx(() -> chat.sourcePreview().isShowing()), "keyboard focus shows at once");
        call(chat, "window.dmChatHost.hidePreview(true), ''");
        assertFalse(fx(() -> chat.sourcePreview().isShowing()), "Escape or a click hides at once");

        call(chat, "window.dmChatHost.showPreview(" + request.formatted("true") + "), ''");
        assertTrue(fx(() -> chat.sourcePreview().isShowing()));
        fx(() -> { chat.setShown(false); return null; });
        assertFalse(fx(() -> chat.sourcePreview().isShowing()), "closing the flyout hides it");

        // Popped out near the right edge too: the preview follows the pop-out window.
        Stage popout = fx(() -> {
            dock.getChildren().clear();
            Stage window = stage(new VBox(chat), 380, 640);
            window.setX(screen.getMaxX() - 400);
            window.setY(screen.getMinY() + 60);
            chat.setShown(true);
            return window;
        });
        call(chat, "window.dmChatHost.showPreview(" + request.formatted("true") + "), ''");
        assertTrue(fx(() -> chat.sourcePreview().isShowing()));
        assertLeftOfTheChat(chat, 200);
        assertSame(popout, fx(tooltip::getOwnerWindow), "owned by the pop-out window");
        fx(() -> { ((VBox) chat.getParent()).getChildren().clear(); return null; });
        assertFalse(fx(() -> chat.sourcePreview().isShowing()), "re-parenting hides it");
    }

    private static void assertLeftOfTheChat(DmChatView chat, double rowTop) throws Exception {
        javafx.geometry.Bounds web = fx(() -> chat.webView().localToScreen(chat.webView().getBoundsInLocal()));
        javafx.scene.control.Tooltip tooltip = fx(() -> chat.sourcePreview().tooltip());
        double right = fx(() -> tooltip.getAnchorX() + tooltip.getWidth());
        assertTrue(right <= web.getMinX(), "preview ends at " + right + ", left of the chat at " + web.getMinX());
        assertTrue(fx(tooltip::getWidth) > 320, "wider than the chat, as the native preview");
        assertEquals(web.getMinY() + rowTop, fx(tooltip::getAnchorY), 1, "level with the hovered row");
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
