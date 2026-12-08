package dmmt.app.dice;

import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * The number fonts of the dice, as the browser draws them ({@code web/src/dice3d/view/fonts.ts}): the default heavy sans,
 * a bold serif, and the bundled Pirata One ({@code medieval}) and Road Rage ({@code roadrage}), loaded from the web client
 * on the classpath ({@code /web/fonts}, from {@code web/public/fonts}) the first time a die uses them. A font that cannot
 * be loaded falls back to the default. JavaFX application thread only.
 */
final class DiceFonts {
    /** How a font draws: family, weight, size relative to the default, and the bundled file (null for system fonts). */
    record Look(String family, FontWeight weight, double scale, String resource) {
    }

    static final Look DEFAULT = new Look("Segoe UI", FontWeight.EXTRA_BOLD, 1, null);
    static final Map<String, Look> LOOKS = Map.of(
            "serif", new Look("Times New Roman", FontWeight.BOLD, 1.05, null),
            "medieval", new Look("Pirata One", FontWeight.NORMAL, 1.12, "/web/fonts/PirataOne-Regular.ttf"),
            "roadrage", new Look("Road Rage", FontWeight.NORMAL, 1.18, "/web/fonts/RoadRage-Regular.ttf"));

    /** The family each bundled file was registered under, or null when it could not be loaded. */
    private static final Map<String, String> LOADED = new HashMap<>();

    private DiceFonts() {
    }

    /** Whether {@code font} is a number font of a die design ({@code null} and unknown names are the default). */
    static boolean known(String font) {
        return font != null && LOOKS.containsKey(font);
    }

    /** How numbers in {@code font} look (the default for null or unknown names). */
    static Look look(String font) {
        return font == null ? DEFAULT : LOOKS.getOrDefault(font, DEFAULT);
    }

    /** The JavaFX font of numbers {@code size} pixels high in {@code font} (its scale applied). */
    static Font font(String font, double size) {
        Look look = look(font);
        if (look.resource() == null) return Font.font(look.family(), look.weight(), size * look.scale());
        if (!LOADED.containsKey(look.resource())) LOADED.put(look.resource(), load(look.resource()));
        String family = LOADED.get(look.resource());
        if (family == null) return Font.font(DEFAULT.family(), DEFAULT.weight(), size);
        return Font.font(family, look.weight(), size * look.scale());
    }

    /** Registers a bundled font file with JavaFX; its family name, or null when it is missing or broken. */
    private static String load(String resource) {
        try (InputStream in = DiceFonts.class.getResourceAsStream(resource)) {
            if (in == null) return null;
            Font loaded = Font.loadFont(in, 12);
            return loaded == null ? null : loaded.getFamily();
        } catch (IOException e) {
            return null;
        }
    }
}
