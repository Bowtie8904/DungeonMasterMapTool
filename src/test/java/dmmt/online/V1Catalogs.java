package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Map;

/**
 * Test support (automation v2 task R3): the maintained catalogs as they were before R3 rewrote their converting entries as
 * v2. The rewrite script (web/src/automation-v2/rewrite-catalogs.ts) keeps each rewritten source's v1 original in
 * catalog-v1-sources.json; this restores them ({@code restoreV1Catalog} in TypeScript). Host tests of the v1 feature-action
 * paths read these; the live host reads {@code dmmap-daggerheart} as it is.
 */
final class V1Catalogs {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static Path directory;

    private V1Catalogs() { }

    /** A temporary folder holding every restored v1 catalog file, written once per test JVM. */
    static synchronized Path directory() {
        if (directory != null) return directory;
        try {
            Path out = Files.createTempDirectory("dmmt-v1-catalogs");
            out.toFile().deleteOnExit();
            try (var files = Files.list(Path.of("dmmap-daggerheart"))) {
                for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".json")).toList()) {
                    Path target = out.resolve(file.getFileName().toString());
                    JSON.writerWithDefaultPrettyPrinter().writeValue(target.toFile(), catalog(file.getFileName().toString()));
                    target.toFile().deleteOnExit();
                }
            }
            directory = out;
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** One restored v1 catalog file, parsed. */
    static ObjectNode catalog(String fileName) {
        try {
            ObjectNode file = (ObjectNode) JSON.readTree(Path.of("dmmap-daggerheart", fileName).toFile());
            JsonNode archive = archive().path("files").path(fileName);
            if (!archive.isObject()) return file;
            for (JsonNode entry : (ArrayNode) file.path("entries")) {
                JsonNode records = archive.path(entry.path("id").asText());
                for (Iterator<Map.Entry<String, JsonNode>> it = records.fields(); it.hasNext(); ) {
                    Map.Entry<String, JsonNode> record = it.next();
                    // Keys name nested sources by identity (rewrite-catalogs.ts archiveKey): /features/name=X/automation.
                    String[] parts = record.getKey().substring(1).split("/");
                    JsonNode holder = entry;
                    for (int i = 0; i < parts.length - 1; i++) {
                        String part = parts[i].replace("~1", "/").replace("~0", "~");
                        if (holder.isArray()) {
                            JsonNode match = null;
                            int count = 0;
                            for (JsonNode child : holder)
                                if (part.equals("id=" + child.path("_catalogFeatureId").asText("\0"))
                                        || part.startsWith("name=") && part.substring(5).equals(child.path("name").asText())) {
                                    match = child;
                                    count++;
                                }
                            if (count != 1) throw new IllegalStateException(fileName + " entry " + entry.path("id").asText()
                                    + ": archive record " + record.getKey() + " matches " + count + " sources");
                            holder = match;
                        } else holder = holder.path(part);
                    }
                    if (holder instanceof ObjectNode object && object.path("automation").has("rules"))
                        object.set("automation", record.getValue().deepCopy());
                }
            }
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static JsonNode archive() throws IOException {
        try (InputStream in = V1Catalogs.class.getResourceAsStream("/daggerheart/automation-v2/catalog-v1-sources.json")) {
            if (in == null) throw new IOException("catalog-v1-sources.json is missing");
            return JSON.readTree(in);
        }
    }
}
