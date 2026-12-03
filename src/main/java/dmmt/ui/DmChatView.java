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
 * The DM's chat: the browser chat page ({@code /?dm-chat=1#token}, docs/dm-chat/protocol.md) in a WebView.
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
    private boolean secretRoll;
    private boolean shown;
    private String url;

    /**
     * @param secretRoll      the stored {@code ui.chat.secretRoll} setting
     * @param secretRollSaver stores a toggle change made in the page
     */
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
        sceneProperty().addListener((o, before, scene) -> preview.hideNow());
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

    /** Converts the row from page coordinates to the screen and shows the preview beside it (left of a chat at the right edge). */
    private void showPreview(String json) {
        try {
            JsonNode request = JSON.readTree(json);
            double zoom = web.getZoom();
            double left = request.path("left").asDouble(), top = request.path("top").asDouble();
            Bounds row = web.localToScreen(new BoundingBox(left * zoom, top * zoom,
                    Math.max(0, request.path("right").asDouble() - left) * zoom,
                    Math.max(0, request.path("bottom").asDouble() - top) * zoom));
            if (row == null || !isLoaded()) return;
            preview.show(new HostedSourcePreview.Content(request.path("source").asText(""), request.path("name").asText(""),
                    request.path("text").asText(""), request.path("detail").asText(null)), row, request.path("focus").asBoolean());
        } catch (java.io.IOException | RuntimeException e) {
            preview.hideNow();
        }
    }

    /** The source preview popup (tests). */
    HostedSourcePreview sourcePreview() { return preview; }

    /** Loads {@code url} (a new {@code dmChatUrl()}), or shows the "not hosting" placeholder for {@code null}. Same URL: no reload. */
    public void syncUrl(String url) {
        if (Objects.equals(this.url, url)) return;
        if (url == null) {
            unload();
            return;
        }
        this.url = url;
        preview.hideNow();
        unread.set(false);
        web.setVisible(true);
        placeholder.setVisible(false);
        web.getEngine().load(url);
    }

    /** Drops the page (closing its socket) and shows the placeholder. */
    public void unload() {
        url = null;
        preview.hideNow();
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
            // WebKit can report SUCCEEDED while the deferred module script has not run yet (readyState "interactive"):
            // then window.dmChat appears before the window's load event.
            web.getEngine().executeScript("""
                    if (window.dmChat) window.dmChatHost.pageReady();
                    else window.addEventListener('load', () => window.dmChatHost && window.dmChatHost.pageReady(), { once: true });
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
        if (!shown) preview.hideNow();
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
