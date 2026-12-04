package dmmt;

import javafx.application.Platform;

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
