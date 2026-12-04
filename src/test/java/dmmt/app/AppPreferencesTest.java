package dmmt.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dmmt.service.AppSettings;
import dmmt.service.Tuning;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppPreferencesTest {
    @TempDir
    Path dir;

    @AfterEach
    void resetTuning() {
        Tuning.reset();
    }

    /** Users keep their settings file across versions, so the keys must never change. */
    @Test
    void keysMatchTheSettingsFile() {
        Set<String> keys = Arrays.stream(AppPreferences.class.getFields())
                .filter(field -> Modifier.isStatic(field.getModifiers()) && field.getType() == AppPreferences.Pref.class)
                .map(AppPreferencesTest::key)
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(new TreeSet<>(Set.of(
                "autosave.enabled", "autosave.minutes", "fog.cellsPerGrid", "fog.fadeAnimation", "fog.softness",
                "import.lastDirectory", "online.lastCampaign", "online.restoreLastCampaign", "player.screenIndex",
                "player.showGrid", "player.tileInches", "render.animationFps", "render.idleFps", "render.targetFps",
                "text.backgroundColor", "text.borderColor", "text.fontSize", "text.rotation", "text.textColor",
                "ui.effectAnimations", "ui.library.lastTab", "ui.lightFlicker", "ui.party.pinned",
                "ui.party.showDisabled", "ui.performanceMode", "ui.sidebarVisible")), keys);
        assertEquals("player.screenDiagonalInches.2", AppPreferences.screenDiagonalInches(2).key());
    }

    @Test
    void valuesAreStoredUnderTheirKeysAndReadBack() throws Exception {
        Path file = dir.resolve("settings.ini");
        AppSettings settings = new AppSettings(file);
        AppPreferences prefs = new AppPreferences(settings);
        prefs.set(AppPreferences.PLAYER_SCREEN_INDEX, 2);
        prefs.set(AppPreferences.screenDiagonalInches(2), 27.5);
        prefs.set(AppPreferences.AUTOSAVE_ENABLED, false);
        prefs.set(AppPreferences.LIBRARY_LAST_TAB, "tokens");

        assertEquals("2", settings.get("player.screenIndex", null));
        assertEquals("27.5", settings.get("player.screenDiagonalInches.2", null));
        assertEquals("false", settings.get("autosave.enabled", null));
        assertEquals("tokens", settings.get("ui.library.lastTab", null));

        AppPreferences reloaded = new AppPreferences(new AppSettings(file));
        assertEquals(2, reloaded.get(AppPreferences.PLAYER_SCREEN_INDEX));
        assertEquals(27.5, reloaded.get(AppPreferences.screenDiagonalInches(2)));
        assertEquals(false, reloaded.get(AppPreferences.AUTOSAVE_ENABLED));
    }

    private static String key(Field field) {
        try {
            return ((AppPreferences.Pref<?>) field.get(null)).key();
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
