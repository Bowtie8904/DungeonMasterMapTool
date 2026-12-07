package dmmt.ui;

import java.time.Duration;
import dmmt.testkit.Await;
import dmmt.testkit.Fx;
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

/** DC4: the DM chat page embedded in JavaFX (docs/DM_CHAT.md, "Bridge for the DM app"). */
class DmChatViewTest {
    @TempDir Path temp;
    private final List<OnlineSessionServer> servers = new ArrayList<>();
    private final List<Stage> stages = new ArrayList<>();

    @BeforeAll
    static void startFx() throws Exception {
        Fx.start();
    }

    @AfterEach
    void cleanUp() throws Exception {
        Fx.call(() -> { stages.forEach(Stage::close); return null; });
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
        DmChatView chat = Fx.call(() -> new DmChatView(true, saved::add));
        StackPane dock = Fx.call(() -> {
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
        assertFalse(Fx.call(chat::secretRoll), "Adversary rolls read the toggle the page changed");
        Fx.call(() -> { chat.setSecretRoll(true); return null; });
        assertEquals("true", call(chat, "String(window.dmChat.secretRoll())"));
        assertEquals(List.of(false), saved);

        // The server registers the DM-chat socket, then sends dmChatHello (title) before dmHistory. A message sent
        // before that arrives only in dmHistory, which is not a live message and never marks unread. The composer
        // is enabled on the client's socket open, which can come before the server registered it.
        await(() -> "Chat - one".equals(call(chat, "document.title")), "the server registered the DM-chat socket (dmChatHello)");
        // Flyout closed: the node leaves the scene, the page stays loaded and keeps counting unread.
        Fx.call(() -> { chat.setShown(false); dock.getChildren().clear(); return null; });
        call(chat, "window.__dc4Marker = 'still here', ''");
        server.dmChat("Hello while hidden", null);
        await(() -> Fx.call(() -> chat.unreadProperty().get()), "unreadChanged(true) reaches Java while the flyout is closed");
        Fx.call(() -> { dock.getChildren().add(chat); chat.setShown(true); return null; });
        assertFalse(Fx.call(() -> chat.unreadProperty().get()), "opening the flyout marks read");
        assertEquals("false", call(chat, "String(window.dmChat.isUnread())"));

        // Pop-out: re-parent the same view into its own window. WebKit keeps the page (no reload) and renders it.
        Stage popout = Fx.call(() -> {
            dock.getChildren().clear();
            VBox box = new VBox(chat);
            return stage(box, 380, 640);
        });
        assertEquals("still here", call(chat, "String(window.__dc4Marker)"), "re-parenting must not reload the page");
        await(() -> call(chat, "document.body.textContent").contains("Hello while hidden"), "log survives");
        await(() -> Fx.call(() -> distinctColors(chat.webView().snapshot(null, null))) > 8, "re-parented WebView renders content");
        assertSame(popout.getScene(), Fx.call(chat::getScene));

        // Bring it back.
        Fx.call(() -> { ((VBox) chat.getParent()).getChildren().clear(); dock.getChildren().add(chat); popout.close(); return null; });
        assertEquals("still here", call(chat, "String(window.__dc4Marker)"));
        await(() -> Fx.call(() -> distinctColors(chat.webView().snapshot(null, null))) > 8, "docked again and rendered");
    }

    @Test
    void loadsWithHostingShowsPlaceholderWhenStoppedAndLoadsTheNewSessionUrl() throws Exception {
        OnlineSessionServer first = host("first");
        DmChatView chat = Fx.call(() -> new DmChatView(false, value -> { }));
        Fx.call(() -> { stage(new StackPane(chat), 320, 600); return null; });
        assertFalse(Fx.call(chat::isLoaded));
        assertTrue(Fx.call(() -> placeholderVisible(chat)), "not hosting: placeholder");

        String firstUrl = first.dmChatUrl();
        Fx.call(() -> { chat.syncUrl(firstUrl); return null; });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChatHost))")), "first page loads");
        assertFalse(Fx.call(() -> placeholderVisible(chat)));
        call(chat, "window.__dc4Marker = 1, ''");
        Fx.call(() -> { chat.syncUrl(firstUrl); return null; });
        assertEquals("1", call(chat, "String(window.__dc4Marker)"), "same URL: no reload on every changed()");

        Fx.call(() -> { chat.syncUrl(null); return null; });
        assertTrue(Fx.call(() -> placeholderVisible(chat)));
        assertFalse(Fx.call(() -> chat.unreadProperty().get()));
        first.stop();

        OnlineSessionServer second = host("second");
        String secondUrl = second.dmChatUrl();
        assertNotEquals(firstUrl, secondUrl);
        Fx.call(() -> { chat.syncUrl(secondUrl); return null; });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChatHost))")), "new session page loads");
        assertEquals(secondUrl, Fx.call(chat::url));
        second.dmChat("New session", null);
        await(() -> call(chat, "document.body.textContent").contains("New session"), "connected to the new session");
    }

    @Test
    void unreadFollowsTheBridgeAndSecretChangesAreSaved() throws Exception {
        List<Boolean> saved = new ArrayList<>();
        DmChatView chat = Fx.call(() -> new DmChatView(false, saved::add));
        Fx.call(() -> {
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
        DmChatView chat = Fx.call(() -> new DmChatView(false, value -> { }));
        TextField other = new TextField();
        AtomicInteger shortcuts = new AtomicInteger();
        Scene scene = Fx.call(() -> {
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
        Fx.call(() -> { chat.focusInput(); return null; });
        await(() -> Fx.call(() -> chat.containsFocus(scene)), "the WebView owns the focus");
        assertEquals("true", call(chat, "String(document.activeElement === document.querySelector('.dm-chat input[type=text]')"
                + " || document.activeElement?.tagName === 'INPUT')"));
        Fx.call(() -> {
            KeyEvent.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "p", "p", KeyCode.P,
                    false, false, false, false));
            KeyEvent.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "1", "1", KeyCode.DIGIT1,
                    false, false, false, false));
            return null;
        });
        assertEquals(0, shortcuts.get(), "keys typed in the chat must not reach map shortcuts");

        Fx.call(() -> { other.requestFocus(); return null; });
        await(() -> !Fx.call(() -> chat.containsFocus(scene)), "focus moved away");
        Fx.call(() -> {
            KeyEvent.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "p", "p", KeyCode.P,
                    false, false, false, false));
            return null;
        });
        assertEquals(1, shortcuts.get());

        // Popped out: the chat is in another scene, so the main scene's guard does not see its focus.
        Scene popScene = Fx.call(() -> {
            ((VBox) chat.getParent()).getChildren().remove(chat);
            return stage(new VBox(chat), 380, 640).getScene();
        });
        Fx.call(() -> { chat.focusInput(); return null; });
        await(() -> Fx.call(() -> chat.containsFocus(popScene)), "pop-out focus");
        assertFalse(Fx.call(() -> chat.containsFocus(scene)));
    }

    @Test
    void deleteButtonIsAPlainIconLikeTheNativeChatNotABlueChip() throws Exception {
        OnlineSessionServer server = host("delete");
        DmChatView chat = Fx.call(() -> new DmChatView(false, value -> { }));
        Fx.call(() -> { stage(new StackPane(chat), 320, 600); chat.syncUrl(server.dmChatUrl()); return null; });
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
        DmChatView chat = Fx.call(() -> new DmChatView(false, value -> { }));
        AtomicInteger mapShortcuts = new AtomicInteger();
        Scene docked = Fx.call(() -> {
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

        Scene popped = Fx.call(() -> {
            ((VBox) chat.getParent()).getChildren().remove(chat);
            return stage(new VBox(chat), 380, 640).getScene();
        });
        typeAndSend(chat, popped, "Sent from the pop-out");
    }

    /** Real JavaFX key events through the scene's focus owner (the WebView), as typing does. */
    private void typeAndSend(DmChatView chat, Scene scene, String message) throws Exception {
        Fx.call(() -> { chat.focusInput(); return null; });
        await(() -> Fx.call(() -> chat.containsFocus(scene)), "the WebView owns the focus");
        call(chat, "document.querySelector('.composer input').value = '', ''");
        // Letters including the pause key letter, Backspace, Left, then Ctrl+A so the message replaces everything.
        keys(scene, "a", "p", "BACK_SPACE", "LEFT", "x");
        await(() -> "xa".equals(call(chat, "document.querySelector('.composer input').value")), "letters, Backspace and arrows edit");
        Fx.call(() -> { press(scene, KeyCode.A, "a", false, true); return null; });
        keys(scene, message.split(""));
        await(() -> message.equals(call(chat, "document.querySelector('.composer input').value")), "Ctrl+A selects all");
        Fx.call(() -> { press(scene, KeyCode.ENTER, "\r", false, false); return null; });
        await(() -> call(chat, "document.querySelector('.log').textContent").contains(message), "Enter sent dmChat: " + message);
        await(() -> "".equals(call(chat, "document.querySelector('.composer input').value")), "input cleared by dmResult");
        call(chat, "document.querySelector('.composer input').value = 'Shift and Enter', ''");
        Fx.call(() -> { press(scene, KeyCode.ENTER, "\r", true, false); return null; });
        await(() -> call(chat, "document.querySelector('.log').textContent").contains("Shift and Enter"),
                "Shift+Enter sends, as in the player chat");
    }

    private static void keys(Scene scene, String... keys) throws Exception {
        Fx.call(() -> {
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
        DmChatView chat = Fx.call(() -> new DmChatView(false, value -> { }));
        javafx.geometry.Rectangle2D screen = Fx.call(() -> javafx.stage.Screen.getPrimary().getVisualBounds());
        StackPane dock = Fx.call(() -> {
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
        assertFalse(Fx.call(() -> chat.sourcePreview().isShowing()), "the hover delay comes first");
        await(() -> Fx.call(() -> chat.sourcePreview().isShowing()), "shown after the tooltip delay");
        assertLeftOfTheChat(chat, 200);
        javafx.scene.control.Tooltip tooltip = Fx.call(() -> chat.sourcePreview().tooltip());
        assertTrue(Fx.call(() -> tooltip.getGraphic().getStyleClass().contains("source-preview")));
        assertEquals("Rally", Fx.call(() -> ((javafx.scene.control.Label) ((VBox) tooltip.getGraphic()).getChildren().get(1)).getText()));

        call(chat, "window.dmChatHost.hidePreview(false), ''");
        assertTrue(Fx.call(() -> chat.sourcePreview().isShowing()), "hides after a short delay");
        await(() -> !Fx.call(() -> chat.sourcePreview().isShowing()), "hidden");
        call(chat, "window.dmChatHost.showPreview(" + request.formatted("true") + "), ''");
        assertTrue(Fx.call(() -> chat.sourcePreview().isShowing()), "keyboard focus shows at once");
        call(chat, "window.dmChatHost.hidePreview(true), ''");
        assertFalse(Fx.call(() -> chat.sourcePreview().isShowing()), "Escape or a click hides at once");

        call(chat, "window.dmChatHost.showPreview(" + request.formatted("true") + "), ''");
        assertTrue(Fx.call(() -> chat.sourcePreview().isShowing()));
        Fx.call(() -> { chat.setShown(false); return null; });
        assertFalse(Fx.call(() -> chat.sourcePreview().isShowing()), "closing the flyout hides it");

        // Popped out near the right edge too: the preview follows the pop-out window.
        Stage popout = Fx.call(() -> {
            dock.getChildren().clear();
            Stage window = stage(new VBox(chat), 380, 640);
            window.setX(screen.getMaxX() - 400);
            window.setY(screen.getMinY() + 60);
            chat.setShown(true);
            return window;
        });
        call(chat, "window.dmChatHost.showPreview(" + request.formatted("true") + "), ''");
        assertTrue(Fx.call(() -> chat.sourcePreview().isShowing()));
        assertLeftOfTheChat(chat, 200);
        assertSame(popout, Fx.call(tooltip::getOwnerWindow), "owned by the pop-out window");
        Fx.call(() -> { ((VBox) chat.getParent()).getChildren().clear(); return null; });
        assertFalse(Fx.call(() -> chat.sourcePreview().isShowing()), "re-parenting hides it");
    }

    @Test
    void rollBreakdownsStayBesideTheChatUntilThePageOrEscapeClosesThem() throws Exception {
        OnlineSessionServer server = host("breakdown");
        DmChatView chat = Fx.call(() -> new DmChatView(false, value -> { }));
        // Windows of parallel test JVMs can take OS focus, which would close the breakdown as switching apps does.
        Fx.call(() -> { chat.setCloseBreakdownOnFocusLoss(false); return null; });
        javafx.geometry.Rectangle2D screen = Fx.call(() -> javafx.stage.Screen.getPrimary().getVisualBounds());
        Fx.call(() -> {
            Stage stage = stage(new StackPane(chat), 320, 600);
            stage.setX(screen.getMaxX() - 330);
            stage.setY(screen.getMinY() + 20);
            chat.syncUrl(server.dmChatUrl());
            chat.setShown(true);
            return null;
        });
        await(() -> "true".equals(call(chat, "String(Boolean(window.dmChatHost && window.dmChat))")), "bridge injected");
        String request = "JSON.stringify({ title: 'Attack - Shortbow', total: '20', formula: '2d12+4', rows: ["
                + "{ label: 'Hope die', lines: ['1d12: [9]'], value: '+9' },"
                + "{ label: 'Shortbow - Accurate', lines: [], value: '+1', source: { source: 'Weapon', name: 'Shortbow', text: '**Accurate**' } },"
                + "{ label: 'Weakened', lines: [], value: '-1', negative: true },"
                + "{ label: 'Note', lines: [], value: 'Applied', note: true },"
                + "{ label: 'Result', lines: [], value: '20', total: true }],"
                + " left: 10, top: 200, right: 300, bottom: 260 })";

        call(chat, "window.dmChatHost.showBreakdown(" + request + "), ''");
        assertTrue(Fx.call(() -> chat.rollBreakdown().isShowing()), "shown at once");
        javafx.scene.control.Tooltip tooltip = Fx.call(() -> chat.rollBreakdown().tooltip());
        VBox view = Fx.call(() -> (VBox) tooltip.getGraphic());
        assertTrue(Fx.call(() -> view.getStyleClass().contains("roll-breakdown")));
        assertEquals(7, Fx.call(() -> view.getChildren().size()), "head, formula and five rows");
        javafx.geometry.Bounds web = Fx.call(() -> chat.webView().localToScreen(chat.webView().getBoundsInLocal()));
        assertTrue(Fx.call(() -> tooltip.getAnchorX() + tooltip.getWidth()) <= web.getMinX(), "left of the chat");
        // A row with its own source shows it in the chat's source preview popup beside the row, not as a nested tooltip.
        javafx.scene.Node sourceRow = Fx.call(() -> view.getChildren().get(3));
        assertNull(Fx.call(() -> sourceRow.getProperties().get("javafx.scene.control.Tooltip")), "no tooltip nested in the popup");
        Fx.call(() -> {
            sourceRow.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_ENTERED, 0, 0, 0, 0,
                    javafx.scene.input.MouseButton.NONE, 0, false, false, false, false, false, false, false, false, false, false, null));
            return null;
        });
        assertTrue(Fx.call(() -> chat.sourcePreview().isShowing()), "the row's source shows at once");
        javafx.scene.control.Tooltip rowSource = Fx.call(() -> chat.sourcePreview().tooltip());
        assertEquals("Shortbow", Fx.call(() -> ((javafx.scene.control.Label) ((VBox) rowSource.getGraphic()).getChildren().get(1)).getText()));
        assertTrue(Fx.call(() -> chat.rollBreakdown().isShowing()), "the breakdown stays open beside it");
        Fx.call(() -> {
            sourceRow.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_EXITED, 0, 0, 0, 0,
                    javafx.scene.input.MouseButton.NONE, 0, false, false, false, false, false, false, false, false, false, false, null));
            return null;
        });
        await(() -> !Fx.call(() -> chat.sourcePreview().isShowing()), "the row's source hides after the pointer leaves");

        call(chat, "window.dmChatHost.hidePreview(false), ''");
        Thread.sleep(400);
        assertTrue(Fx.call(() -> chat.rollBreakdown().isShowing()), "the pointer leaving does not close it");

        call(chat, "window.dmChatHost.hideBreakdown(), ''");
        assertFalse(Fx.call(() -> chat.rollBreakdown().isShowing()), "the page closes it");

        // A press elsewhere in the DM window (outside the chat page) closes it; one in the page is left to the page.
        call(chat, "window.dmChatHost.showBreakdown(" + request + "), ''");
        assertTrue(Fx.call(() -> chat.rollBreakdown().isShowing()));
        Fx.call(() -> { chat.webView().fireEvent(press()); return null; });
        assertTrue(Fx.call(() -> chat.rollBreakdown().isShowing()), "a press in the page is the page's");
        Fx.call(() -> { ((StackPane) chat.getParent()).fireEvent(press()); return null; });
        assertFalse(Fx.call(() -> chat.rollBreakdown().isShowing()), "a press outside the chat closes it");

        call(chat, "window.dmChatHost.showBreakdown(" + request + "), ''");
        assertTrue(Fx.call(() -> chat.rollBreakdown().isShowing()));
        Fx.call(() -> { chat.setShown(false); return null; });
        assertFalse(Fx.call(() -> chat.rollBreakdown().isShowing()), "closing the flyout closes it");
    }

    private static javafx.scene.input.MouseEvent press() {
        return new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_PRESSED, 5, 5, 5, 5,
                javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, false, null);
    }

    private static void assertLeftOfTheChat(DmChatView chat, double rowTop) throws Exception {
        javafx.geometry.Bounds web = Fx.call(() -> chat.webView().localToScreen(chat.webView().getBoundsInLocal()));
        javafx.scene.control.Tooltip tooltip = Fx.call(() -> chat.sourcePreview().tooltip());
        double right = Fx.call(() -> tooltip.getAnchorX() + tooltip.getWidth());
        assertTrue(right <= web.getMinX(), "preview ends at " + right + ", left of the chat at " + web.getMinX());
        assertTrue(Fx.call(tooltip::getWidth) > 320, "wider than the chat, as the native preview");
        assertEquals(web.getMinY() + rowTop, Fx.call(tooltip::getAnchorY), 1, "level with the hovered row");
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
            return Fx.call(() -> String.valueOf(chat.webView().getEngine().executeScript(script)));
        } catch (Exception e) {
            return "";
        }
    }

    private static void await(Callable<Boolean> check, String what) throws Exception {
        Await.until(Duration.ofSeconds(30), "Timed out: " + what, check);
    }

}
