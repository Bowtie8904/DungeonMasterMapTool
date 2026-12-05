package dmmt.online;

import dmmt.online.text.TextCatalog;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.lang.reflect.Field;

/**
 * Makes the test texts ({@link TestCatalogs#texts()}) the texts every host phrase reads when no hosting session is running, so a
 * change of the shipped wording never breaks a test. Registered for every test class (META-INF/services, auto-detection).
 * <p>
 * The extension resets {@code TextCatalog}'s cached shipped texts before each test class, so a test that installs other texts
 * does not leak them. On the test classpath the shipped file itself ({@link TextCatalog#shippedBytes()}, which
 * {@link TextCatalog#ensureFile} copies into a catalog folder without texts) is the test texts too (pom.xml testResources).
 * A test that hosts a catalog folder gets that folder's own {@code texts.json}: use {@link TestCatalogs#copyAll}.
 */
public final class TestTextsExtension implements BeforeAllCallback {
    @Override
    public void beforeAll(ExtensionContext context) {
        install(TestCatalogs.texts());
    }

    /** Sets {@code catalog} as {@link TextCatalog#shipped()}, which {@link TextCatalog#current()} returns while not hosting. */
    static void install(TextCatalog catalog) {
        try {
            Field shipped = TextCatalog.class.getDeclaredField("shipped");
            shipped.setAccessible(true);
            synchronized (TextCatalog.class) {
                shipped.set(null, catalog);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("TextCatalog has no field \"shipped\" to install the test texts into", e);
        }
    }
}
