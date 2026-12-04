package dmmt.conventions;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Production Java files stay at or under {@value #FILE_LIMIT} lines and methods at or under {@value #METHOD_LIMIT} lines
 * (docs/DEVELOPMENT.md, "Code conventions"). A method is measured from the line of its name to its closing brace; see
 * {@link JavaSource}.
 * <p>
 * {@code src/test/resources/code-size-allowlist.txt} records the files and methods that were over the limit when the check was
 * introduced, each with its size then. The list only shrinks: a listed entry may not grow, and an entry that is back within the
 * limit (or gone) must be removed.
 */
class CodeSizeTest {
    static final int FILE_LIMIT = 800;
    static final int METHOD_LIMIT = 80;
    private static final Path SOURCES = Path.of("src", "main", "java");
    private static final Path ALLOW_LIST = Path.of("src", "test", "resources", "code-size-allowlist.txt");

    /** Every file and method over its limit: the file path, or {@code path#Type.method}, with its size in lines. */
    private static Map<String, Integer> oversized() throws Exception {
        Map<String, Integer> sizes = new TreeMap<>();
        try (var files = Files.walk(SOURCES)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                JavaSource source = new JavaSource(Files.readString(file));
                String key = AllowList.key(file);
                if (source.lines() > FILE_LIMIT) sizes.put(key, source.lines());
                for (JavaSource.Method method : source.methods()) {
                    if (method.lines() > METHOD_LIMIT) sizes.put(key + "#" + method.name(), method.lines());
                }
            }
        }
        return sizes;
    }

    private static Map<String, Integer> listed() throws Exception {
        Map<String, Integer> listed = new LinkedHashMap<>();
        for (String entry : AllowList.read(ALLOW_LIST)) {
            int space = entry.lastIndexOf(' ');
            listed.put(entry.substring(0, space), Integer.parseInt(entry.substring(space + 1)));
        }
        return listed;
    }

    @Test
    void theAllowListIsSortedWithoutDuplicates() throws Exception {
        List<String> keys = AllowList.read(ALLOW_LIST).stream().map(entry -> entry.substring(0, entry.lastIndexOf(' '))).toList();
        assertEquals(new ArrayList<>(new java.util.TreeSet<>(keys)), keys);
    }

    @Test
    void filesAndMethodsStayWithinTheSizeLimits() throws Exception {
        Map<String, Integer> sizes = oversized();
        Map<String, Integer> listed = listed();
        List<String> report = new ArrayList<>();
        sizes.forEach((key, size) -> {
            Integer allowed = listed.get(key);
            int limit = key.contains("#") ? METHOD_LIMIT : FILE_LIMIT;
            if (allowed == null) report.add("over the limit of " + limit + " lines, split it: " + key + " " + size);
            else if (size > allowed) report.add("grew from " + allowed + " to " + size + " lines, split it: " + key);
        });
        listed.forEach((key, allowed) -> {
            if (!sizes.containsKey(key)) report.add("within the limit (or gone) now, remove it from " + ALLOW_LIST + ": " + key);
        });
        assertEquals("", String.join("\n", report), "Code size check (docs/DEVELOPMENT.md, \"Code conventions\")");
    }

    @Test
    void measuresMethodsFromTheirNameToTheirClosingBrace() {
        JavaSource source = new JavaSource("""
                package p;

                /** A {brace} in a comment. */
                public class Outer {
                    private final Runnable task = new Runnable() {
                        public void run() {
                        }
                    };
                    static {
                        int x = 1;
                    }

                    @SuppressWarnings("unchecked")
                    public <T> T pick(
                            String a, String b) throws java.io.IOException {
                        String s = "}{";
                        char c = '}';
                        return null;
                    }

                    void pick(int a) { }

                    enum Mode {
                        A { void x() { } }, B;
                        Mode() {
                        }
                    }

                    record Point(int x, int y) {
                        Point {
                            if (x < 0) throw new IllegalArgumentException();
                        }
                    }
                }
                """);
        assertEquals(List.of(
                new JavaSource.Method("Outer.pick", 6),
                new JavaSource.Method("Outer.pick~2", 1),
                new JavaSource.Method("Outer.Mode.Mode", 2),
                new JavaSource.Method("Outer.Point.Point", 3)), source.methods());
        assertEquals(34, source.lines());
    }
}
