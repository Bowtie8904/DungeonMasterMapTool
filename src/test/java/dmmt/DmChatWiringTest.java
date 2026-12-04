package dmmt;

import dmmt.model.DmProject;
import dmmt.online.Campaign;
import dmmt.online.OnlineSessionController;
import dmmt.service.AppSettings;
import dmmt.service.FogService;
import dmmt.service.Tuning;
import dmmt.ui.ControlSection;
import dmmt.ui.DmChatView;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Circle;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** DC4: the DM window's chat wiring (rail flyout, pop-out, hosting lifecycle, secret setting, unread dot, focus guard). */
class DmChatWiringTest {
    @TempDir Path temp;

    @BeforeAll
    static void startFx() throws Exception {
        FxTestSupport.startJavaFx();
    }

    @Test
    void chatPageFollowsHostingTheRailThePopOutAndTheSecretSetting() throws Exception {
        String oldProperty = System.getProperty(AppSettings.SYSTEM_PROPERTY);
        Path ini = temp.resolve("chat.ini");
        System.setProperty(AppSettings.SYSTEM_PROPERTY, ini.toString());
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Tuning.apply(key -> "online.port".equals(key) ? Integer.toString(port) : null);
        Stage[] stage = new Stage[1];
        OnlineSessionController[] controller = new OnlineSessionController[1];
        try {
            onFx(() -> {
                DungeonMasterMapToolApplication app = new DungeonMasterMapToolApplication();
                DmProject project = DmProject.builder().build();
                new FogService().ensureMask(project);
                app.state.setProject(project);
                Method create = app.getClass().getDeclaredMethod("createControlsPanel", Stage.class);
                create.setAccessible(true);
                stage[0] = new Stage();
                Region controls = (Region) create.invoke(app, stage[0]);
                stage[0].setScene(new Scene(new StackPane(controls), 1000, 800));
                stage[0].show();
                set(app, "primaryStage", stage[0]);
                AppSettings settings = (AppSettings) get(app, "preferences");
                DmChatView chat = (DmChatView) get(app, "chatView");
                ControlSection chatSection = (ControlSection) get(app, "chatSection");
                var sections = (Map<?, ?>) get(app, "dmSections");
                assertSame(chat, chatSection.body().getChildren().getFirst(), "the WebView chat replaces the native panel");
                assertNull(chat.url(), "not hosting: placeholder");

                controller[0] = new OnlineSessionController(temp.resolve("campaigns"), new TestApp(project));
                set(app, "onlineController", controller[0]);
                Campaign campaign = controller[0].store().create("Chat");
                controller[0].start(campaign);
                call(app, "applySectionVisibility");
                String firstUrl = controller[0].server().dmChatUrl();
                assertEquals(firstUrl, chat.url(), "hosting loads dmChatUrl()");
                assertTrue(chatSection.railButton().isVisible());

                settings.setHiddenControls(Set.of("online.chat"));
                call(app, "applySectionVisibility");
                assertNull(chat.url(), "online.chat off: no page");
                assertFalse(chatSection.railButton().isVisible());
                settings.setHiddenControls(Set.of());
                call(app, "applySectionVisibility");
                assertEquals(firstUrl, chat.url());

                // Rail flyout: shown only while the chat section is open; the page stays loaded either way.
                chatSection.railButton().setSelected(true);
                assertTrue(chat.isShown());
                assertSame(stage[0].getScene(), chat.getScene());
                ((ControlSection) sections.get("lighting")).railButton().setSelected(true);
                assertFalse(chat.isShown());
                assertEquals(firstUrl, chat.url());

                // Unread dot on the rail button follows dmChatHost.unreadChanged.
                Circle dot = (Circle) ((Parent) chatSection.railButton().getGraphic()).getChildrenUnmodifiable().stream()
                        .filter(Circle.class::isInstance).findFirst().orElseThrow();
                chat.bridge().unreadChanged(true);
                assertTrue(dot.isVisible());
                chatSection.railButton().setSelected(true);
                assertFalse(dot.isVisible(), "opening the flyout marks read");

                // Focus guard: the chat's WebView owning the focus blocks the map shortcuts.
                Method guard = app.getClass().getDeclaredMethod("embeddedContentHasFocus", Scene.class);
                guard.setAccessible(true);
                chat.webView().requestFocus();
                assertTrue((Boolean) guard.invoke(app, stage[0].getScene()));

                // Pop-out re-parents the same view; Bring it back docks it again.
                call(app, "popOutChat");
                Stage popout = (Stage) get(app, "chatStage");
                assertNotNull(popout);
                assertSame(chat, popout.getScene().getRoot());
                assertEquals(380, popout.getScene().getWidth());
                assertEquals(640, popout.getScene().getHeight());
                assertTrue(chat.isShown());
                assertFalse((Boolean) guard.invoke(app, stage[0].getScene()), "a popped-out chat does not block the map window");
                chatSection.railButton().setSelected(false);
                assertTrue(chat.isShown(), "closing the flyout does not hide the pop-out");
                popout.close();
                assertNull(get(app, "chatStage"));
                assertSame(chat, chatSection.body().getChildren().getFirst());
                assertFalse(chat.isShown());
                assertEquals(firstUrl, chat.url(), "pop-out and back keep the same page");

                // Secret-roll toggle in the page is saved as ui.chat.secretRoll and used by adversary rolls.
                Method secret = app.getClass().getDeclaredMethod("adversaryRollsSecret");
                secret.setAccessible(true);
                assertFalse((Boolean) secret.invoke(app));
                chat.bridge().secretRollChanged(true);
                assertTrue(settings.getBoolean("ui.chat.secretRoll", false));
                assertTrue(new AppSettings(ini).getBoolean("ui.chat.secretRoll", false), "persisted");
                assertTrue((Boolean) secret.invoke(app));

                // Stop hosting: placeholder; a new session loads its new URL.
                controller[0].stop();
                call(app, "applySectionVisibility");
                assertNull(chat.url());
                controller[0].start(controller[0].store().create("Second"));
                call(app, "applySectionVisibility");
                assertNotNull(chat.url());
                assertNotEquals(firstUrl, chat.url());
                assertEquals(controller[0].server().dmChatUrl(), chat.url());
                return null;
            });
        } finally {
            onFx(() -> {
                if (controller[0] != null && controller[0].running()) controller[0].stop();
                if (stage[0] != null) stage[0].close();
                return null;
            });
            Tuning.reset();
            if (oldProperty == null) System.clearProperty(AppSettings.SYSTEM_PROPERTY);
            else System.setProperty(AppSettings.SYSTEM_PROPERTY, oldProperty);
        }
    }

    private record TestApp(DmProject project) implements OnlineSessionController.App {
        @Override public Path projectFile() { return null; }
        @Override public String mapId() { return project.getId(); }
        @Override public String levelId() { return project.getId(); }
        @Override public String mapName() { return "Test"; }
        @Override public boolean showGrid() { return true; }
        @Override public void applyMove(String id, double x, double y) { }
        @Override public void applyRotation(String id, double rotation) { }
        @Override public void togglePortal(DmProject.Interactable portal) { }
        @Override public void applyOverlay(String id, DmProject.OverlayShape shape) { }
        @Override public void measurementsChanged() { }
        @Override public void status(String text) { }
        @Override public dmmt.audio.AudioEngine audioEngine() { return null; }
        @Override public dmmt.audio.AudioLibraryService audioLibrary() { return null; }
        @Override public void changed() { }
    }

    private static void call(Object app, String name) throws Exception {
        Method method = DungeonMasterMapToolApplication.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(app);
    }

    private static Object get(Object app, String name) throws Exception {
        Field field = DungeonMasterMapToolApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(app);
    }

    private static void set(Object app, String name, Object value) throws Exception {
        Field field = DungeonMasterMapToolApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(app, value);
    }

    private static <T> T onFx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(45, TimeUnit.SECONDS);
    }
}
