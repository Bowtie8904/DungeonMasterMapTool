package dmmt.conventions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Reads an allow-list of the convention checks: one entry per line, {@code #} starts a comment line. */
final class AllowList {
    private AllowList() {
    }

    static List<String> read(Path file) throws IOException {
        List<String> entries = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String entry = line.strip();
            if (!entry.isEmpty() && !entry.startsWith("#")) entries.add(entry);
        }
        return entries;
    }

    /** The source path of {@code file} relative to the project root, with forward slashes. */
    static String key(Path file) {
        return file.toString().replace('\\', '/');
    }
}
