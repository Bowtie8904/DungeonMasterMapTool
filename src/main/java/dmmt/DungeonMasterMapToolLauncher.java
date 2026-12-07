package dmmt;

import dmmt.log.Log;
import dmmt.log.LogSetup;
import dmmt.service.AppSettings;
import dmmt.app.DungeonMasterMapToolApplication;
import javafx.application.Application;

import java.nio.file.Path;
import java.util.Locale;

public final class DungeonMasterMapToolLauncher {
    private DungeonMasterMapToolLauncher() {
    }

    public static void main(String[] args) {
        configureDisplayLocale();
        configureLogging();
        configureTextureMemory();
        Log log = Log.of(DungeonMasterMapToolLauncher.class);
        String version = DungeonMasterMapToolLauncher.class.getPackage().getImplementationVersion();
        log.info("Starting Dungeon Master Map Tool {} (Java {}, {} {}, log folder {}, log level {})",
                version == null ? "(development build)" : version, System.getProperty("java.version"),
                System.getProperty("os.name"), System.getProperty("os.arch"), LogSetup.logFolder(),
                System.getProperty(LogSetup.LEVEL_PROPERTY, LogSetup.DEFAULT_LEVEL));
        log.info("Settings file: {}; prism.maxvram={}", AppSettings.resolveFile(), System.getProperty("prism.maxvram"));
        Application.launch(DungeonMasterMapToolApplication.class, args);
    }

    static void configureLogging() {
        Path settings = AppSettings.resolveFile().getParent();
        LogSetup.configure(settings == null ? null : settings.resolve("logs"));
    }

    static void configureTextureMemory() {
        if (System.getProperty("prism.maxvram") == null) {
            System.setProperty("prism.maxvram", "1g");
        }
    }

    public static void configureDisplayLocale() {
        // JavaFX resource bundles use the general default, not just the DISPLAY category.
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.ENGLISH);
        Locale.setDefault(Locale.Category.FORMAT, format);
    }
}
