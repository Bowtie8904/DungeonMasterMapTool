package dmmt.online;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No test may depend on the production data in {@code dmmap-daggerheart/} (its catalogs or its {@code texts.json} wording): tests
 * use {@link TestCatalogs} and the test texts ({@link TestTextsExtension}). The only exception is {@link ProductionDataValidityTest},
 * which checks that the production files are valid and nothing about their content. Any other test class that refers to the
 * production folder (or to the removed production helper {@code LiveCatalogs}) fails here.
 */
class ProductionDataGuardTest {
    private static final Path TESTS = Path.of("src", "test", "java");
    /** Classes allowed to refer to the production data: the validity test and this guard. */
    private static final Set<String> EXEMPT = Set.of("ProductionDataValidityTest", "ProductionDataGuardTest");
    private static final Pattern REFERENCE = Pattern.compile("LiveCatalogs|dmmap-daggerheart(?![-\\w])");

    /** Whether {@code text} refers to the production data; the catalog format name ({@code "format": "dmmap-daggerheart"}) does not count. */
    static boolean referencesProductionData(String text) {
        Matcher matcher = REFERENCE.matcher(text);
        while (matcher.find()) {
            if (!matcher.group().startsWith("dmmap")) return true;
            String before = text.substring(Math.max(0, matcher.start() - 40), matcher.start());
            if (!before.contains("format")) return true;
        }
        return false;
    }

    @Test
    void onlyTheValidityTestReadsTheProductionData() throws Exception {
        Set<String> classes = new TreeSet<>();
        Set<String> referencing = new TreeSet<>();
        try (var files = Files.walk(TESTS)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                String name = file.getFileName().toString().replace(".java", "");
                classes.add(name);
                if (!EXEMPT.contains(name) && referencesProductionData(Files.readString(file))) referencing.add(name);
            }
        }
        assertTrue(classes.containsAll(EXEMPT), "the exempt classes exist");
        assertEquals(List.of(), List.copyOf(referencing), "test classes that refer to the production data");
    }

    @Test
    void recognisesReferencesButNotTheCatalogFormatName() {
        assertTrue(referencesProductionData("LiveCatalogs.read(\"items\")"));
        assertTrue(referencesProductionData("Path.of(\"dmmap-daggerheart\", \"items\")"));
        assertFalse(referencesProductionData("{\"format\":\"dmmap-daggerheart\",\"version\":2}"));
        assertFalse(referencesProductionData("put(\"format\", \"dmmap-daggerheart\")"));
        assertFalse(referencesProductionData("\"format\":\"dmmap-daggerheart-texts\""));
    }
}
