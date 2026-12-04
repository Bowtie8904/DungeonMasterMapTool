package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * The catalog folder layout: one folder per category with one file per entry.
 *
 * <pre>
 *   &lt;catalog root&gt;/&lt;category&gt;/_category.json   optional: the envelope fields and "order"
 *   &lt;catalog root&gt;/&lt;category&gt;/&lt;stem&gt;.json      one entry object
 * </pre>
 *
 * A category is served as one combined envelope, exactly the format the single {@code <category>.json} file had: the
 * {@code _category.json} fields (without {@code order}) followed by {@code entries}, whose elements are the entry files' own
 * texts in order ({@link #assemble}). The order is {@code order} (the entry stems that exist, first occurrence), then every
 * unlisted entry file by name, case-insensitively, then exactly. A new entry file's stem comes from its id ({@link #stem}).
 * An old single file is converted to its folder on first read, with a backup ({@link #convertLegacy}); when a folder and a
 * single file of the same category both exist, the folder wins and the file is reported, never read. The Node tooling
 * implements the same rules (web/src/automation/catalog-folders.ts); both are pinned by the shared fixture
 * {@code src/test/resources/daggerheart/catalog-entry-file-names.json}.
 */
final class CatalogFolders {
    static final String CATEGORY_FILE = "_category.json";
    static final String ORDER = "order";
    /** Suffix of an old single-file catalog kept after its conversion ({@code <category>.json.single-file.bak}). */
    static final String LEGACY_BACKUP = ".single-file.bak";
    /** Held by every catalog write and conversion, so a conversion never races a Customize copy. */
    static final Object LOCK = new Object();
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9_-]");
    private static final Pattern RESERVED = Pattern.compile("(?i)con|prn|aux|nul|com[0-9]|lpt[0-9]");
    private static final int MAX_STEM = 100;
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final ObjectReader STRICT = MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Logger LOG = Logger.getLogger(CatalogFolders.class.getName());
    private static final Map<String, String> LABELS = Map.of("ancestries", "Ancestries", "armor", "Armor", "classes", "Classes",
            "communities", "Communities", "consumables", "Consumables", "domain-cards", "Domain cards", "items", "Items",
            "transformations", "Transformations", "weapons", "Weapons");

    private CatalogFolders() { }

    /**
     * A category name a folder or old single file may have; not {@code texts}, whose {@code texts.json} at the catalog
     * root is the shared texts file (TextCatalog).
     */
    static boolean isCategoryName(String name) {
        return NAME.matcher(name).matches() && !TextCatalog.FILE.equals(name + ".json");
    }

    /** An entry file of a category folder: {@code *.json}, not {@code _category.json}, not hidden. */
    static boolean isEntryFile(String name) {
        return name.endsWith(".json") && !CATEGORY_FILE.equals(name) && !name.startsWith(".");
    }

    /** A category folder: a maintained category's name, or any folder holding {@code _category.json}. */
    static boolean isCategoryFolder(Path root, String name) {
        Path folder = root.resolve(name);
        return isCategoryName(name) && Files.isDirectory(folder)
                && (CatalogFiles.CATEGORIES.contains(name) || Files.isRegularFile(folder.resolve(CATEGORY_FILE)));
    }

    /**
     * The file name stem of a new entry file: the id with every character (Unicode code point) outside
     * {@code A-Z a-z 0-9 _ -} replaced by {@code _}, {@code entry} when empty, at most 100 characters; a Windows device name or {@code _category} gets a trailing
     * {@code _}; a stem already in {@code takenLower} (lower case) gets {@code -2}, {@code -3}, ... and is added to it.
     */
    static String stem(String id, Set<String> takenLower) {
        String base = UNSAFE.matcher(id == null ? "" : id).replaceAll("_");
        if (base.length() > MAX_STEM) base = base.substring(0, MAX_STEM);
        if (base.isEmpty()) base = "entry";
        if (RESERVED.matcher(base).matches() || "_category".equalsIgnoreCase(base)) base += "_";
        String stem = base;
        for (int n = 2; takenLower.contains(stem.toLowerCase(Locale.ROOT)); n++) stem = base + "-" + n;
        takenLower.add(stem.toLowerCase(Locale.ROOT));
        return stem;
    }

    private static final Comparator<String> BY_NAME = Comparator.<String, String>comparing(s -> s.toLowerCase(Locale.ROOT))
            .thenComparing(Comparator.naturalOrder());

    /** The combined-list order of {@code stems}: the listed ones in {@code order}, then the rest by name. */
    static List<String> order(JsonNode order, Collection<String> stems) {
        Set<String> present = new HashSet<>(stems);
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (order != null && order.isArray())
            for (JsonNode stem : order) if (stem.isTextual() && present.contains(stem.asText())) result.add(stem.asText());
        List<String> rest = new ArrayList<>();
        for (String stem : stems) if (!result.contains(stem)) rest.add(stem);
        rest.sort(BY_NAME);
        List<String> ordered = new ArrayList<>(result);
        ordered.addAll(rest);
        return ordered;
    }

    static ObjectNode defaultHeader(String category) {
        return MAPPER.createObjectNode().put("format", "dmmap-daggerheart").put("version", 2).put("category", category)
                .put("label", LABELS.getOrDefault(category, category));
    }

    /**
     * A category assembled from its files: the combined envelope, the bytes served for it (and their revision), the entry
     * stems in combined order and the raw files it was built from.
     */
    record Assembled(ObjectNode file, byte[] bytes, String revision, List<String> stems, Map<String, byte[]> entries,
                     byte[] header, ObjectNode headerFile) {
        /** The stem of the first entry with this id, or null. */
        String stemOf(String id) {
            ArrayNode list = (ArrayNode) file.path("entries");
            for (int i = 0; i < list.size(); i++) if (id.equals(list.get(i).path("id").asText(null))) return stems.get(i);
            return null;
        }
    }

    /**
     * Assembles a category from its {@code _category.json} bytes (null when absent) and its entry files (file name to bytes).
     * A malformed file fails the whole category with an {@link IOException} naming it, as a malformed single file did.
     */
    static Assembled assemble(String category, byte[] header, Map<String, byte[]> files) throws IOException {
        ObjectNode envelope;
        ObjectNode headerFile = null;
        JsonNode order = null;
        if (header != null) {
            JsonNode parsed = parse(category + "/" + CATEGORY_FILE, header);
            if (!(parsed instanceof ObjectNode object))
                throw new IOException(category + "/" + CATEGORY_FILE + " must be a JSON object with the catalog's envelope fields.");
            headerFile = object;
            envelope = object.deepCopy();
            order = envelope.remove(ORDER);
            if (envelope.remove("entries") != null)
                LOG.warning("Catalog " + category + "/" + CATEGORY_FILE + ": \"entries\" is ignored there; each entry is its own file.");
        } else envelope = defaultHeader(category);
        Map<String, byte[]> byStem = new LinkedHashMap<>();
        files.forEach((name, bytes) -> byStem.put(name.substring(0, name.length() - 5), bytes));
        List<String> stems = order(order, byStem.keySet());
        ObjectNode file = envelope.deepCopy();
        ArrayNode list = file.putArray("entries");
        String head = MAPPER.writeValueAsString(envelope);
        StringBuilder text = new StringBuilder(head.substring(0, head.length() - 1));
        text.append(envelope.isEmpty() ? "" : ",").append("\"entries\":[");
        for (int i = 0; i < stems.size(); i++) {
            String stem = stems.get(i);
            byte[] bytes = byStem.get(stem);
            list.add(parse(category + "/" + stem + ".json", bytes));
            text.append(i == 0 ? "\n" : ",\n").append(trimmed(bytes));
        }
        text.append(stems.isEmpty() ? "]}\n" : "\n]}\n");
        byte[] combined = text.toString().getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> ordered = new LinkedHashMap<>();
        for (String stem : stems) ordered.put(stem, byStem.get(stem));
        return new Assembled(file, combined, CampaignStore.sha256(combined), List.copyOf(stems), ordered, header, headerFile);
    }

    private static String trimmed(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == 0xFEFF) text = text.substring(1);
        return text.strip();
    }

    /** Parses one catalog file strictly (one JSON value); a malformed or empty file is reported with its name and position. */
    static JsonNode parse(String name, byte[] bytes) throws IOException {
        JsonNode node;
        try {
            node = STRICT.readTree(bytes);
        } catch (JsonProcessingException e) {
            throw new IOException(CatalogFiles.syntaxError(name, e), e);
        }
        if (node == null || node.isMissingNode()) throw new IOException(name + " is empty. Fix the file, then reload.");
        return node;
    }

    /** Reads a category folder's files (fresh, uncached). */
    static Assembled readFolder(Path folder, String category) throws IOException {
        byte[] header = null;
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
            for (Path path : stream) {
                String name = path.getFileName().toString();
                if (!Files.isRegularFile(path)) continue;
                if (CATEGORY_FILE.equals(name)) header = Files.readAllBytes(path);
                else if (isEntryFile(name)) files.put(name, Files.readAllBytes(path));
            }
        }
        return assemble(category, header, files);
    }

    /** What {@link #read} found: a category folder ({@code assembled}) or an old single file that stays one ({@code legacy}). */
    record Read(Path path, Assembled assembled, byte[] legacy) {
        boolean folder() { return assembled != null; }
    }

    /**
     * Reads one category fresh from disk for a write path: its folder, converting an old single file first; null when the
     * category does not exist. An old single file that cannot be converted is returned as it is ({@code legacy}).
     */
    static Read read(Path root, String category) throws IOException {
        synchronized (LOCK) {
            if (!isCategoryName(category)) return null;
            Path folder = root.resolve(category);
            Path single = root.resolve(category + ".json");
            if (!isCategoryFolder(root, category) && Files.isRegularFile(single)) {
                String reason = convertLegacy(root, category);
                if (reason != null) {
                    LOG.warning(reason);
                    return new Read(single, null, Files.readAllBytes(single));
                }
            }
            if (!isCategoryFolder(root, category)) return null;
            return new Read(folder, readFolder(folder, category), null);
        }
    }

    /**
     * Converts the old single file {@code <root>/<category>.json} to its folder. The folder is written beside it under a hidden
     * temporary name, read back and compared with the file's content (same envelope fields, same entries in the same order),
     * then renamed into place; the old file is then renamed to {@code <category>.json.single-file.bak}. Each entry keeps its
     * text (moved to column 0). Returns null on success, else why the file stays a single file (nothing changed): not an
     * envelope, an entry without a text id, duplicate ids, a folder already there, or a write failure.
     */
    static String convertLegacy(Path root, String category) {
        synchronized (LOCK) {
            Path file = root.resolve(category + ".json");
            Path folder = root.resolve(category);
            String name = category + ".json";
            if (!isCategoryName(category)) return name + " is not a category name; it is served as a single file.";
            if (Files.exists(folder)) return name + " is ignored: the folder " + category + " is the catalog (the folder wins). Move " + name + " aside.";
            Path staging = root.resolve("." + category + ".converting-" + UUID.randomUUID());
            try {
                byte[] bytes = Files.readAllBytes(file);
                if (bytes.length > CatalogFiles.MAX_BYTES) return CatalogFiles.tooLarge(name);
                JsonNode parsed;
                try {
                    parsed = parse(name, bytes);
                } catch (IOException e) {
                    return "Catalog " + name + " is not converted to a folder: " + e.getMessage();
                }
                if (!(parsed instanceof ObjectNode envelope) || !parsed.path("entries").isArray())
                    return "Catalog " + name + " is not converted to a folder: it must be a JSON object with an \"entries\" list.";
                Set<String> ids = new HashSet<>();
                int index = 0;
                for (JsonNode entry : envelope.path("entries")) {
                    if (!entry.isObject() || !entry.path("id").isTextual() || entry.path("id").asText().isEmpty())
                        return "Catalog " + name + " is not converted to a folder: entries[" + index + "] has no text id. Fix it, then reload.";
                    if (!ids.add(entry.path("id").asText()))
                        return "Catalog " + name + " is not converted to a folder: duplicate id \"" + entry.path("id").asText() + "\". Fix it, then reload.";
                    index++;
                }
                String text = new String(bytes, StandardCharsets.UTF_8);
                String linefeed = text.contains("\r\n") ? "\r\n" : "\n";
                List<int[]> spans = CatalogFiles.entrySpans(text.charAt(0) == 0xFEFF ? text.substring(1) : text);
                String body = text.charAt(0) == 0xFEFF ? text.substring(1) : text;
                Files.createDirectory(staging);
                Set<String> taken = new HashSet<>(Set.of("_category"));
                ArrayNode order = MAPPER.createArrayNode();
                ArrayNode entries = (ArrayNode) envelope.path("entries");
                for (int i = 0; i < entries.size(); i++) {
                    String stem = stem(entries.get(i).path("id").asText(), taken);
                    order.add(stem);
                    String entryText = spans.size() == entries.size() ? columnZero(body, spans.get(i), linefeed) : null;
                    byte[] entryBytes = entryText != null && sameEntry(entryText, entries.get(i))
                            ? entryText.getBytes(StandardCharsets.UTF_8) : entryBytes(entries.get(i), " ", linefeed);
                    Files.write(staging.resolve(stem + ".json"), entryBytes);
                }
                ObjectNode header = envelope.deepCopy();
                header.remove("entries");
                header.set(ORDER, order);
                Files.write(staging.resolve(CATEGORY_FILE), entryBytes(header, " ", linefeed));
                Assembled written = readFolder(staging, category);
                if (!written.file().equals(envelope))
                    return "Catalog " + name + " is not converted to a folder: the written folder does not read back as the file.";
                Files.move(staging, folder);
                Path backup = root.resolve(name + LEGACY_BACKUP);
                for (int n = 2; Files.exists(backup); n++) backup = root.resolve(name + ".single-file-" + n + LEGACY_BACKUP.substring(".single-file".length()));
                Files.move(file, backup);
                LOG.info("Converted catalog " + name + " to the folder " + category + " (" + entries.size() + " entr"
                        + (entries.size() == 1 ? "y" : "ies") + ", one file each); the old file is kept as " + backup.getFileName() + ".");
                return null;
            } catch (IOException | RuntimeException e) {
                return "Catalog " + name + " is not converted to a folder: " + e;
            } finally {
                deleteTree(staging);
            }
        }
    }

    private static boolean sameEntry(String text, JsonNode entry) {
        try {
            return STRICT.readTree(text).equals(entry);
        } catch (IOException e) {
            return false;
        }
    }

    /** The text of one array element moved to column 0: each following line loses the element's own indentation. */
    private static String columnZero(String text, int[] span, String linefeed) {
        int lineStart = text.lastIndexOf('\n', span[0] - 1) + 1;
        String prefix = text.substring(lineStart, span[0]);
        String lead = prefix.substring(prefix.replaceAll("[ \\t]+$", "").length());
        String[] lines = text.substring(span[0], span[1]).split("\r?\n", -1);
        StringBuilder result = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++)
            result.append(linefeed).append(lines[i].startsWith(lead) ? lines[i].substring(lead.length()) : lines[i]);
        return result.append(linefeed).toString();
    }

    /** An entry file's (or {@code _category.json}'s) bytes: compact hand-written JSON style, final line break. */
    static byte[] entryBytes(JsonNode value, String indent, String linefeed) throws IOException {
        return (MAPPER.writer(new CatalogFiles.CatalogPrinter(indent, linefeed)).writeValueAsString(value) + linefeed)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static void deleteTree(Path path) {
        if (!Files.exists(path)) return;
        try (var files = Files.walk(path)) {
            for (Path item : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(item);
        } catch (IOException e) {
            // A leftover hidden staging folder is never read as a category.
            LOG.log(Level.FINE, "Could not delete " + path, e);
        }
    }
}
