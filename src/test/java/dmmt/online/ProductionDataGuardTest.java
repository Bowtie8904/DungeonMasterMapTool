package dmmt.online;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No test may depend on the production data in {@code dmmap-daggerheart/} (its catalogs or its {@code texts.json} wording): tests
 * use {@link TestCatalogs} and the test texts. The only exception is {@link ProductionDataValidityTest}, which checks that the
 * production files are valid and nothing about their content.
 * <p>
 * {@code src/test/resources/production-data-allowlist.txt} lists, by simple class name, the test classes not yet moved off the
 * production data; a listed class still gets the shipped texts ({@link TestTextsExtension}). The list only shrinks: remove a class
 * once it no longer reads the production data and passes with the test texts. The guard reports in report-only mode while the list
 * is being emptied; set {@link #STRICT} when it is empty.
 */
class ProductionDataGuardTest {
    private static final boolean STRICT = false;
    private static final Logger LOG = Logger.getLogger(ProductionDataGuardTest.class.getName());
    private static final Path TESTS = Path.of("src", "test", "java");
    private static final Path ALLOW_LIST = Path.of("src", "test", "resources", "production-data-allowlist.txt");
    /** Classes allowed to read the production data: the validity test, this guard and the deprecated production helper. */
    private static final Set<String> EXEMPT = Set.of("ProductionDataValidityTest", "ProductionDataGuardTest", "LiveCatalogs");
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

    private static List<String> listed() throws IOException {
        return Files.readAllLines(ALLOW_LIST, StandardCharsets.UTF_8).stream().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
    }

    @Test
    void theAllowListIsSortedWithoutDuplicates() throws Exception {
        List<String> listed = listed();
        assertEquals(new ArrayList<>(new TreeSet<>(listed)), listed);
    }

    @Test
    void onlyAllowListedTestClassesReadTheProductionData() throws Exception {
        List<String> listed = listed();
        Set<String> classes = new TreeSet<>();
        Set<String> referencing = new TreeSet<>();
        try (var files = Files.walk(TESTS)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                String name = file.getFileName().toString().replace(".java", "");
                classes.add(name);
                if (!EXEMPT.contains(name) && referencesProductionData(Files.readString(file))) referencing.add(name);
            }
        }
        List<String> report = new ArrayList<>();
        for (String name : referencing) if (!listed.contains(name)) report.add("reads the production data but is not in " + ALLOW_LIST + ": " + name);
        for (String name : listed) if (!classes.contains(name)) report.add("listed in " + ALLOW_LIST + " but missing (renamed or deleted?): " + name);
        if (!STRICT) {
            if (!report.isEmpty()) LOG.warning("Production data guard (report only):\n" + String.join("\n", report));
            LOG.info("Production data guard: " + listed.size() + " test classes still allow-listed, " + referencing.size() + " reference the production data.");
            return;
        }
        assertEquals(List.of(), report);
        assertEquals(List.of(), listed);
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
