package dmmt.online;

import dmmt.online.text.TextCatalog;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Makes the test texts ({@link TestCatalogs#texts()}) the texts every host phrase reads when no hosting session is running, so a
 * change of the shipped wording never breaks a test. Registered for every test class (META-INF/services, auto-detection).
 * <p>
 * A test class listed in {@code production-data-allowlist.txt} (not yet moved off the production data) still gets the shipped
 * texts. The extension replaces {@code TextCatalog}'s cached shipped texts for the class; the classpath copy itself
 * ({@link TextCatalog#shippedBytes()}, which {@link TextCatalog#ensureFile} copies into a catalog folder without texts) stays the
 * shipped file. A test that hosts a catalog folder gets that folder's own {@code texts.json}: use {@link TestCatalogs#copyAll}.
 */
public final class TestTextsExtension implements BeforeAllCallback {
    /** The allow-list of test classes (simple names) not yet moved off the production data. */
    public static final String ALLOW_LIST = "/production-data-allowlist.txt";
    private static Set<String> allowed;
    private static TextCatalog production;

    @Override
    public void beforeAll(ExtensionContext context) {
        Class<?> type = context.getRequiredTestClass();
        while (type.getEnclosingClass() != null) type = type.getEnclosingClass();
        install(allowList().contains(type.getSimpleName()) ? production() : TestCatalogs.texts());
    }

    /** The simple names of the allow-listed test classes. */
    public static synchronized Set<String> allowList() {
        if (allowed == null) {
            try (InputStream in = Objects.requireNonNull(TestTextsExtension.class.getResourceAsStream(ALLOW_LIST), ALLOW_LIST)) {
                allowed = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#")).collect(Collectors.toUnmodifiableSet());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return allowed;
    }

    private static synchronized TextCatalog production() {
        if (production == null) production = TextCatalog.parse(TextCatalog.shippedBytes(), "(shipped) " + TextCatalog.FILE);
        return production;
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
