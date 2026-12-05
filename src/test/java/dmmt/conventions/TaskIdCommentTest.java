package dmmt.conventions;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Comments in {@code src/main/java} and {@code src/test/java} carry no plan task IDs ("Task K8", "G3b2", "(3.35.2)"): a comment
 * describes the code, and the plan documents are not part of it (docs/DEVELOPMENT.md, "Code conventions"). Strings and data
 * are not checked.
 * <p>
 * {@code src/test/resources/task-id-allowlist.txt} lists the IDs that were left when the check was introduced, one line per
 * occurrence ({@code path token}). The list only shrinks: an ID that is not listed fails, and so does a listed one that is gone.
 */
class TaskIdCommentTest {
    private static final List<Path> ROOTS = List.of(Path.of("src", "main", "java"), Path.of("src", "test", "java"));
    private static final Path ALLOW_LIST = Path.of("src", "test", "resources", "task-id-allowlist.txt");

    /** "Task K8", "Task 3.2", bare codes such as "G3a" and "TX2c", and numbered plan steps in parentheses such as "(3.35.2)". */
    private static final Pattern ID = Pattern.compile(
            "(?<![A-Za-z0-9_.\\-#%{$/:\\\\])(?:[Tt]ask [A-Z]{0,3}[0-9]+(?:\\.[0-9]+)*[a-z0-9]*|[A-Z]{1,3}[0-9]+[a-z]?[0-9]?)(?![A-Za-z0-9_])"
                    + "|\\([0-9]+\\.[0-9]+\\.[0-9]+[a-z]?\\)");
    /** Real names with the shape of an ID: formats, hashes, function keys, ports and similar. */
    private static final Set<String> NAMES = Set.of("MP3", "ID3", "ID3v1", "ID3v2", "MD5", "SHA1", "SHA256", "UTF8", "UTF16", "X509", "COM1", "LPT1",
            "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12", "V1", "V2");
    /** SVG path data ("M12 2L2 7"): its commands have the shape of an ID. */
    private static final Pattern SVG_PATH = Pattern.compile("[MmLlHhVvCcSsQqTtAaZz]\\s*-?[0-9.]+(?:[\\s,]+-?[0-9.]+)*\\s*[MmLlHhVvCcSsQqTtAaZz]\\s*-?[0-9]");

    /** The task IDs in a comment. */
    static List<String> taskIds(String comment) {
        List<String> ids = new ArrayList<>();
        if (SVG_PATH.matcher(comment).find()) return ids;
        Matcher matcher = ID.matcher(comment);
        while (matcher.find()) if (!NAMES.contains(matcher.group())) ids.add(matcher.group());
        return ids;
    }

    @Test
    void theAllowListIsSorted() throws Exception {
        List<String> listed = AllowList.read(ALLOW_LIST);
        assertEquals(listed.stream().sorted().toList(), listed);
    }

    @Test
    void commentsCarryNoTaskIds() throws Exception {
        Map<String, List<String>> found = new TreeMap<>();
        List<Path> files = new ArrayList<>();
        for (Path root : ROOTS) try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(path -> path.toString().endsWith(".java") && !path.endsWith("TaskIdCommentTest.java")).forEach(files::add);
        }
        for (Path file : files) {
            String key = AllowList.key(file);
            String text = Files.readString(file);
            // Only a file with an ID-shaped token anywhere needs scanning for its comments; that is a small share of them.
            if (ID.matcher(text).results().allMatch(match -> NAMES.contains(match.group()))) continue;
            for (JavaSource.Comment comment : new JavaSource(text).comments()) {
                for (String id : taskIds(comment.text())) {
                    found.computeIfAbsent(key + " " + id, k -> new ArrayList<>()).add("line " + comment.line());
                }
            }
        }
        Map<String, Integer> listed = new TreeMap<>();
        for (String entry : AllowList.read(ALLOW_LIST)) listed.merge(entry, 1, Integer::sum);
        List<String> report = new ArrayList<>();
        found.forEach((entry, where) -> {
            int allowed = listed.getOrDefault(entry, 0);
            if (where.size() > allowed) report.add("task ID in a comment, describe the code instead: " + entry + " at " + where);
        });
        listed.forEach((entry, allowed) -> {
            int count = found.getOrDefault(entry, List.of()).size();
            if (count < allowed) report.add("gone, remove " + (allowed - count) + " line(s) from " + ALLOW_LIST + ": " + entry);
        });
        assertEquals("", String.join("\n", report), "Task ID check (docs/DEVELOPMENT.md, \"Code conventions\")");
    }

    @Test
    void recognisesTaskIdsButNotRealNames() {
        assertEquals(List.of("Task K8", "G3a", "TX2c", "(3.35.2)", "Task 3.2"),
                taskIds("// Task K8 adds this (G3a), see TX2c and (3.35.2); Task 3.2"));
        assertEquals(List.of(), taskIds("/** Reads ID3v2 tags of MP3 files, MD5 of the file, COM1, F2 to rename, colour #A1B2C3. */"));
        assertEquals(List.of(), taskIds("// icon path: M12 2L2 7l10 5 10-5-10-5z"));
        assertEquals(List.of(), taskIds("// version 1.2, a 3.5 ratio (0.5) and d12 dice"));
    }
}
