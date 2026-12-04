package dmmt;

import javafx.application.Platform;
import javafx.scene.canvas.Canvas;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class FxTestSupport {
    private FxTestSupport() {
    }

    /**
     * The object that declares the field {@code name}: the application itself or one of the collaborators it holds in
     * its fields. For tests that toggle many state flags by name.
     */
    public static Object fieldOwner(Object app, String name) throws ReflectiveOperationException {
        Class<?> type = app.getClass();
        if (java.util.Arrays.stream(type.getDeclaredFields()).anyMatch(field -> field.getName().equals(name))) {
            return app;
        }
        for (java.lang.reflect.Field field : type.getDeclaredFields()) {
            if (field.getType().getPackageName().equals("dmmt") && field.getType() != type
                    && java.util.Arrays.stream(field.getType().getDeclaredFields()).anyMatch(f -> f.getName().equals(name))) {
                field.setAccessible(true);
                return field.get(app);
            }
        }
        throw new NoSuchFieldException(name);
    }

    /**
     * Gives the DM view the map canvas, the fog overlay canvas and fresh 400 x 300 canvases for the other render layers,
     * as {@code start} would.
     */
    static void installMapCanvases(DungeonMasterMapToolApplication app, Canvas mapCanvas, Canvas fogCanvas) {
        app.dmCanvas = mapCanvas;
        app.dmFogCanvas = fogCanvas;
        app.dmBaseCanvas = new Canvas(400, 300);
        app.dmForegroundCanvas = new Canvas(400, 300);
        DmMapView view = app.mapView;
        view.floorEffectsCanvas = new Canvas(400, 300);
        view.brightCoreCanvas = new Canvas(400, 300);
        view.ambientCanvas = new Canvas(400, 300);
        view.weatherCanvas = new Canvas(400, 300);
        view.lightningCanvas = new Canvas(400, 300);
        view.fogMaskCanvas = new Canvas(400, 300);
    }

    public static void startJavaFx() throws Exception {
        DungeonMasterMapToolLauncher.configureDisplayLocale();
        FutureTask<Void> ready = new FutureTask<>(() -> {
            Platform.setImplicitExit(false);
            return null;
        });
        try {
            Platform.startup(ready);
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(ready);
        }
        ready.get(10, TimeUnit.SECONDS);
    }
}
