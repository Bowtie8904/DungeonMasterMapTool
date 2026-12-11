package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Worker;
import javafx.geometry.BoundingBox;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.web.WebView;
import netscape.javascript.JSObject;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * The DM's chat: the browser chat page ({@code /?dm-chat=1#token}, docs/DM_CHAT.md) in a WebView.
 * The page stays loaded while the flyout is closed, so unread tracking keeps working; the same node is moved
 * between the rail flyout and the pop-out window. Without hosting it shows a placeholder instead.
 */
public final class DmChatView extends StackPane {
    static final String NOT_HOSTING = "Not hosting. The chat appears when you host an Online Play session.";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final WebView web = new WebView();
    private final Label placeholder = new Label(NOT_HOSTING);
    private final BooleanProperty unread = new SimpleBooleanProperty(this, "unread", false);
    /** Strong reference: WebKit holds the bridge weakly, so without this it could be collected while the page runs. */
    private final Bridge bridge = new Bridge();
    private final Consumer<Boolean> secretRollSaver;
    /** Source previews: the page is only 320 px wide, so they are drawn beside it by JavaFX, as the native chat did. */
    private final HostedSourcePreview preview = new HostedSourcePreview(web);
    /** Roll breakdowns, drawn beside the chat like the previews; Escape in the popup tells the page it closed. */
    private final HostedRollBreakdown breakdown = new HostedRollBreakdown(web, () -> callPage("closeBreakdown()"), preview);
    /** A press elsewhere in the chat's window (the map, the toolbars) closes the breakdown; presses in the page are the page's. */
    private final javafx.event.EventHandler<MouseEvent> outsidePress = event -> {
        if (!breakdown.isShowing()) return;
        for (Object node = event.getTarget(); node instanceof Node n; node = n.getParent())
            if (n == web) return;
        closeBreakdown();
    };
    /**
     * Switching to another window or app closes the breakdown. Focus moving to one of the chat's own popups (a breakdown
     * row's source preview opening beside it) does not: some window managers hand focus to a popup as it shows. Checked a
     * pulse later, once the window that took focus reports it.
     */
    private final javafx.beans.value.ChangeListener<Boolean> windowFocus = (o, was, focused) -> {
        if (!focused && this.closeBreakdownOnFocusLoss) Platform.runLater(() -> {
            if (!ownWindowFocused()) closeBreakdown();
        });
    };
    private boolean closeBreakdownOnFocusLoss = true;
    private javafx.stage.Window focusWindow;
    private boolean secretRoll;
    private boolean shown;
    private String url;

    /**
     * @param secretRoll      the stored {@code ui.chat.secretRoll} setting
     * @param secretRollSaver stores a toggle change made in the page
     */
    /** Opens the Apply damage window for a request from the page (outside the chat's narrow WebView). */
    private Consumer<String> applyDamageOpener = request -> { };

    public void setOnApplyDamage(Consumer<String> opener) {
        applyDamageOpener = Objects.requireNonNull(opener);
    }

    public DmChatView(boolean secretRoll, Consumer<Boolean> secretRollSaver) {
        this.secretRoll = secretRoll;
        this.secretRollSaver = Objects.requireNonNull(secretRollSaver);
        getStyleClass().add("dm-chat-view");
        setMinSize(0, 0);
        VBox.setVgrow(this, Priority.ALWAYS);
        web.setContextMenuEnabled(false);
        web.setMinSize(0, 0);
        web.setVisible(false);
        placeholder.setWrapText(true);
        placeholder.setPadding(new Insets(8));
        StackPane.setAlignment(placeholder, Pos.TOP_LEFT);
        getChildren().addAll(web, placeholder);
        // Leaving the chat (or a row removed under the pointer) hides the preview unless the pointer moves onto it.
        web.addEventHandler(MouseEvent.MOUSE_EXITED, event -> preview.hide(false));
        // Docking, popping out or closing: the popup belongs to the old window.
        sceneProperty().addListener((o, before, scene) -> {
            preview.hideNow();
            closeBreakdown();
            if (before != null) before.removeEventFilter(MouseEvent.MOUSE_PRESSED, outsidePress);
            if (scene != null) scene.addEventFilter(MouseEvent.MOUSE_PRESSED, outsidePress);
        });
        web.getEngine().getLoadWorker().stateProperty().addListener((o, before, state) -> {
            if (url == null) return;
            if (state == Worker.State.SUCCEEDED) connectPage();
            else if (state == Worker.State.FAILED) showPlaceholder("Could not load the chat. Stop and restart hosting to try again.");
        });
    }

    /** JS to Java: injected as {@code window.dmChatHost}. Called on the FX thread by WebKit. */
    public final class Bridge {
        /** The page script ran ({@code window.dmChat} exists): mirror the setting and the shown state into it. */
        public void pageReady() {
            if (Platform.isFxApplicationThread()) DmChatView.this.pageReady();
            else Platform.runLater(DmChatView.this::pageReady);
        }

        public void unreadChanged(Object value) {
            boolean next = truthy(value);
            if (Platform.isFxApplicationThread()) unread.set(next);
            else Platform.runLater(() -> unread.set(next));
        }

        /** A source preview row is hovered or focused: a JSON {@code SourcePreviewRequest} (web/src/chat.ts). */
        public void showPreview(Object request) {
            String json = String.valueOf(request);
            if (Platform.isFxApplicationThread()) DmChatView.this.showPreview(json);
            else Platform.runLater(() -> DmChatView.this.showPreview(json));
        }

        public void hidePreview(Object immediate) {
            boolean now = truthy(immediate);
            if (Platform.isFxApplicationThread()) preview.hide(now);
            else Platform.runLater(() -> preview.hide(now));
        }

        /** A roll was clicked: a JSON {@code RollBreakdownRequest} (web/src/chat.ts), shown until {@link #hideBreakdown}. */
        public void showBreakdown(Object request) {
            String json = String.valueOf(request);
            if (Platform.isFxApplicationThread()) DmChatView.this.showBreakdown(json);
            else Platform.runLater(() -> DmChatView.this.showBreakdown(json));
        }

        public void hideBreakdown() {
            if (Platform.isFxApplicationThread()) breakdown.hideNow();
            else Platform.runLater(breakdown::hideNow);
        }

        /** Apply damage on a player damage roll: a JSON {@code ApplyDamageRequest} (web/src/dm-apply-damage.ts). */
        public void openApplyDamage(Object request) {
            String json = String.valueOf(request);
            if (Platform.isFxApplicationThread()) applyDamageOpener.accept(json);
            else Platform.runLater(() -> applyDamageOpener.accept(json));
        }

        public void secretRollChanged(Object value) {
            boolean next = truthy(value);
            Runnable apply = () -> {
                secretRoll = next;
                secretRollSaver.accept(next);
            };
            if (Platform.isFxApplicationThread()) apply.run();
            else Platform.runLater(apply);
        }
    }

    private static boolean truthy(Object value) {
        return value instanceof Boolean b ? b : "true".equals(String.valueOf(value));
    }

    /** The row a page request names ({@code left, top, right, bottom} in page CSS pixels) on the screen; null when not shown. */
    private Bounds screenBounds(JsonNode request) {
        double zoom = web.getZoom();
        double left = request.path("left").asDouble(), top = request.path("top").asDouble();
        return web.localToScreen(new BoundingBox(left * zoom, top * zoom,
                Math.max(0, request.path("right").asDouble() - left) * zoom,
                Math.max(0, request.path("bottom").asDouble() - top) * zoom));
    }

    /** Converts the row from page coordinates to the screen and shows the preview beside it (left of a chat at the right edge). */
    private void showPreview(String json) {
        try {
            JsonNode request = JSON.readTree(json);
            Bounds row = screenBounds(request);
            if (row == null || !isLoaded()) return;
            preview.show(new HostedSourcePreview.Content(request.path("source").asText(""), request.path("name").asText(""),
                    request.path("text").asText(""), request.path("detail").asText(null), request.path("hint").asText(null)),
                    row, request.path("focus").asBoolean());
        } catch (java.io.IOException | RuntimeException e) {
            preview.hideNow();
        }
    }

    /** Shows a clicked roll's breakdown beside it, as the previews; the source preview gives way to it. */
    private void showBreakdown(String json) {
        try {
            JsonNode request = JSON.readTree(json);
            Bounds roll = screenBounds(request);
            if (roll == null || !isLoaded()) return;
            preview.hideNow();
            breakdown.show(HostedRollBreakdown.parse(request), roll);
            javafx.stage.Window window = web.getScene() == null ? null : web.getScene().getWindow();
            if (window != focusWindow) {
                if (focusWindow != null) focusWindow.focusedProperty().removeListener(windowFocus);
                focusWindow = window;
                if (window != null) window.focusedProperty().addListener(windowFocus);
            }
        } catch (java.io.IOException | RuntimeException e) {
            closeBreakdown();
        }
    }

    /** Whether the chat's window or a popup it owns (directly or through other popups) has focus. */
    private boolean ownWindowFocused() {
        if (focusWindow == null) return false;
        for (javafx.stage.Window window : javafx.stage.Window.getWindows()) {
            if (!window.isFocused()) continue;
            for (javafx.stage.Window w = window; w != null;
                 w = w instanceof javafx.stage.PopupWindow popup ? popup.getOwnerWindow() : null)
                if (w == focusWindow) return true;
        }
        return false;
    }

    /** Hides the breakdown popup and clears the page's open roll (the chat is hidden, moved or unloaded). */
    private void closeBreakdown() {
        if (!breakdown.isShowing()) return;
        breakdown.hideNow();
        callPage("closeBreakdown()");
    }

    /** The source preview popup (tests). */
    HostedSourcePreview sourcePreview() { return preview; }

    /** The roll breakdown popup (tests). */
    HostedRollBreakdown rollBreakdown() { return breakdown; }

    /** Tests: OS focus is not under a test's control (other test JVMs share the desktop), so focus loss can be ignored. */
    void setCloseBreakdownOnFocusLoss(boolean close) { closeBreakdownOnFocusLoss = close; }

    /** Loads {@code url} (a new {@code dmChatUrl()}), or shows the "not hosting" placeholder for {@code null}. Same URL: no reload. */
    public void syncUrl(String url) {
        if (Objects.equals(this.url, url)) return;
        if (url == null) {
            unload();
            return;
        }
        this.url = url;
        preview.hideNow();
        breakdown.hideNow();
        unread.set(false);
        web.setVisible(true);
        placeholder.setVisible(false);
        web.getEngine().load(url);
    }

    /** Drops the page (closing its socket) and shows the placeholder. */
    public void unload() {
        url = null;
        preview.hideNow();
        breakdown.hideNow();
        web.getEngine().load(null);
        showPlaceholder(NOT_HOSTING);
    }

    private void showPlaceholder(String text) {
        unread.set(false);
        placeholder.setText(text);
        placeholder.setVisible(true);
        web.setVisible(false);
    }

    public String url() { return url; }

    public boolean isLoaded() { return url != null; }

    private void connectPage() {
        try {
            ((JSObject) web.getEngine().executeScript("window")).setMember("dmChatHost", bridge);
            // The page's code loads on demand, so window.dmChat can appear well after SUCCEEDED and the load event: the
            // page then dispatches "dmchatready" (DM_CHAT_READY_EVENT in dm-chat.ts).
            web.getEngine().executeScript("""
                    if (window.dmChat) window.dmChatHost.pageReady();
                    else window.addEventListener('dmchatready', () => window.dmChatHost && window.dmChatHost.pageReady(), { once: true });
                    """);
        } catch (RuntimeException e) {
            // The page went away (unloaded or navigated); the next load connects again.
        }
    }

    private void pageReady() {
        callPage("setSecretRoll(" + secretRoll + ")");
        callPage("setVisible(" + shown + ")");
        if (shown) callPage("markRead()");
        Object pageUnread = callPage("isUnread()");
        unread.set(Boolean.TRUE.equals(pageUnread));
    }

    private Object callPage(String call) {
        if (url == null) return null;
        try {
            return web.getEngine().executeScript("window.dmChat ? window.dmChat." + call + " : undefined");
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The flyout or pop-out was shown ({@code true}, which also marks read) or hidden. */
    public void setShown(boolean shown) {
        this.shown = shown;
        if (!shown) {
            preview.hideNow();
            closeBreakdown();
        }
        callPage("setVisible(" + shown + ")");
        if (shown) markRead();
    }

    public boolean isShown() { return shown; }

    /** Clears unread and jumps to the latest message (flyout opened, pop-out focused). */
    public void markRead() {
        callPage("markRead()");
        unread.set(false);
    }

    public void focusInput() {
        web.requestFocus();
        callPage("focusInput()");
    }

    /** The {@code ui.chat.secretRoll} setting as last set here or in the page; adversary statblock rolls use it. */
    public boolean secretRoll() { return secretRoll; }

    /** Mirrors a setting change made outside the page into its toggle. */
    public void setSecretRoll(boolean secret) {
        secretRoll = secret;
        callPage("setSecretRoll(" + secret + ")");
    }

    /** True while the page has unread live messages; drives the dot on the rail button. */
    public ReadOnlyBooleanProperty unreadProperty() { return unread; }

    /** Whether the focus owner of {@code scene} is this chat (so typing must not trigger map shortcuts). */
    public boolean containsFocus(Scene scene) {
        if (scene == null || getScene() != scene) return false;
        for (Node node = scene.getFocusOwner(); node != null; node = node.getParent())
            if (node == this) return true;
        return false;
    }

    public WebView webView() { return web; }

    /** The object injected as {@code window.dmChatHost} (also used by tests as a fake page). */
    public Bridge bridge() { return bridge; }
}
