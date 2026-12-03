package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Task TX2a: the shared player-visible texts file {@code texts.json} at the root of the catalog folder ({@code dmmap-daggerheart}).
 * Mirrors {@code web/src/daggerheart/text-catalog.ts}; the browser reads the same file from {@code GET /api/texts}. Format
 * (docs/DAGGERHEART_DATA.md, "Shared texts"):
 * <pre>{"format": "dmmap-daggerheart-texts", "version": 1, "texts": {"&lt;key&gt;": "&lt;template&gt;", ...}}</pre>
 * Keys are flat dotted names. A template key holds one template with {@code {placeholder}}s ({@code {{}} and {@code }}} are literal
 * braces, as in {@link TextTemplates#format}); a plural key {@code k} is stored as {@code k.one} (for exactly 1) and
 * {@code k.many}; a join key holds a separator used verbatim (may be empty, no placeholders). Every key the code knows
 * ({@link #KEYS}) must be present, no other key may be, and each template may use only its key's placeholders. A missing or
 * malformed file or key is an error: the host refuses to start hosting, it never falls back to wording in code.
 */
public final class TextCatalog {
    public static final String FILE = "texts.json";
    public static final String FORMAT = "dmmap-daggerheart-texts";
    public static final int VERSION = 1;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("[a-z][A-Za-z0-9]*(?:\\.[a-z0-9][A-Za-z0-9]*)*");

    /** How a key's text is stored and used. */
    public enum Kind { TEMPLATE, PLURAL, JOIN }

    /** A key the code reads: its kind and the placeholders its template may use. */
    public record Spec(Kind kind, List<String> placeholders) {
        public Spec {
            placeholders = List.copyOf(placeholders);
        }
    }

    /**
     * The keys the code reads, with their kind and allowed placeholders. Must equal the shared fixture
     * {@code src/test/resources/daggerheart/texts-keys.json} and {@code TEXT_KEYS} in text-catalog.ts (TextCatalogTest and
     * text-catalog.test.ts check both). Task TX2c moves the shared phrasing here.
     */
    public static final Map<String, Spec> KEYS = Map.of();

    /** A texts file that cannot be used, with every problem found. */
    public static final class InvalidTexts extends IllegalStateException {
        private final List<String> problems;

        InvalidTexts(String message, List<String> problems) {
            super(message);
            this.problems = List.copyOf(problems);
        }

        public List<String> problems() {
            return problems;
        }
    }

    private final Map<String, String> texts;
    private final Map<String, Spec> keys;
    private final byte[] bytes;

    private TextCatalog(Map<String, String> texts, Map<String, Spec> keys, byte[] bytes) {
        this.texts = Map.copyOf(texts);
        this.keys = Map.copyOf(keys);
        this.bytes = bytes.clone();
    }

    /** The file as read (what {@code GET /api/texts} serves). */
    public byte[] bytes() {
        return bytes.clone();
    }

    /** A template key's text with its placeholders filled. */
    public String text(String key, Map<String, ?> vars) {
        return TextTemplates.format(stored(key, Kind.TEMPLATE, key), vars);
    }

    /** A plural key's text for {@code n} ({@code .one} for exactly 1, {@code .many} otherwise), with its placeholders filled. */
    public String plural(String key, long n, Map<String, ?> vars) {
        return TextTemplates.format(stored(key, Kind.PLURAL, key + (n == 1 ? ".one" : ".many")), vars);
    }

    /** A join key's separator. */
    public String join(String key) {
        return stored(key, Kind.JOIN, key);
    }

    private String stored(String key, Kind kind, String storedKey) {
        Spec spec = keys.get(key);
        if (spec == null || spec.kind() != kind) throw new IllegalArgumentException("Unknown " + kind.name().toLowerCase() + " text key \"" + key + "\"");
        return texts.get(storedKey);
    }

    /** The problems of a texts file against {@code keys}; empty when it is valid. Mirrors {@code textsFileProblems} in TS. */
    public static List<String> problems(JsonNode file, Map<String, Spec> keys) {
        List<String> problems = new ArrayList<>();
        if (!(file instanceof ObjectNode object)) return List.of("must be a JSON object");
        if (!FORMAT.equals(object.path("format").asText(null))) problems.add("format must be \"" + FORMAT + "\"");
        if (!object.path("version").isInt() || object.path("version").asInt() != VERSION) problems.add("version must be " + VERSION);
        JsonNode texts = object.get("texts");
        if (!(texts instanceof ObjectNode values)) {
            problems.add("texts must be an object of keys and texts");
            return problems;
        }
        Map<String, String> expected = new LinkedHashMap<>();
        for (var entry : new java.util.TreeMap<>(keys).entrySet()) {
            String key = entry.getKey();
            if (!KEY.matcher(key).matches()) problems.add("key \"" + key + "\" is not a dotted name");
            if (entry.getValue().kind() == Kind.PLURAL) {
                expected.put(key + ".one", key);
                expected.put(key + ".many", key);
            } else expected.put(key, key);
        }
        Set<String> present = new TreeSet<>();
        values.fieldNames().forEachRemaining(present::add);
        for (String stored : present)
            if (!expected.containsKey(stored)) problems.add("unknown text \"" + stored + "\"");
        for (var entry : expected.entrySet()) {
            String stored = entry.getKey();
            Spec spec = keys.get(entry.getValue());
            JsonNode value = values.get(stored);
            if (value == null) {
                problems.add("missing text \"" + stored + "\"");
                continue;
            }
            if (!value.isTextual()) {
                problems.add("text \"" + stored + "\" must be a string");
                continue;
            }
            if (spec.kind() != Kind.JOIN && value.asText().isBlank()) problems.add("text \"" + stored + "\" must not be empty");
            for (String placeholder : TextTemplates.placeholders(value.asText()))
                if (spec.kind() == Kind.JOIN || !spec.placeholders().contains(placeholder))
                    problems.add("text \"" + stored + "\" uses unknown placeholder {" + placeholder + "}");
        }
        return problems;
    }

    /** Parses and validates a texts file's bytes against {@link #KEYS}; {@code where} names the file in the error. */
    public static TextCatalog parse(byte[] bytes, String where) {
        return parse(bytes, where, KEYS);
    }

    /** {@link #parse(byte[], String)} against other keys (tests). */
    static TextCatalog parse(byte[] bytes, String where, Map<String, Spec> keys) {
        JsonNode file;
        try {
            file = MAPPER.readTree(bytes);
        } catch (IOException e) {
            throw new InvalidTexts("The shared texts file " + where + " is not valid JSON: " + e.getMessage(), List.of("not valid JSON"));
        }
        List<String> problems = problems(file, keys);
        if (!problems.isEmpty())
            throw new InvalidTexts("The shared texts file " + where + " is invalid: " + String.join("; ", problems), problems);
        Map<String, String> texts = new HashMap<>();
        file.path("texts").fields().forEachRemaining(field -> texts.put(field.getKey(), field.getValue().asText()));
        return new TextCatalog(texts, keys, bytes);
    }

    private record Cached(long size, long modified, TextCatalog catalog) { }

    private static final Map<Path, Cached> CACHE = new HashMap<>();

    /**
     * The texts of a catalog folder ({@code <folder>/texts.json}), read once and cached until the file changes. Throws
     * {@link InvalidTexts} naming the file when it is missing or invalid.
     */
    public static TextCatalog load(Path folder) {
        Path file = folder.resolve(FILE).toAbsolutePath().normalize();
        synchronized (CACHE) {
            try {
                if (!Files.isRegularFile(file))
                    throw new InvalidTexts("The shared texts file " + file + " is missing. Every catalog folder needs it; copy "
                            + FILE + " from the shipped dmmap-daggerheart folder.", List.of("missing"));
                BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
                Cached cached = CACHE.get(file);
                if (cached != null && cached.size() == attributes.size() && cached.modified() == attributes.lastModifiedTime().toMillis())
                    return cached.catalog();
                TextCatalog catalog = parse(Files.readAllBytes(file), file.toString());
                CACHE.put(file, new Cached(attributes.size(), attributes.lastModifiedTime().toMillis(), catalog));
                return catalog;
            } catch (IOException e) {
                throw new InvalidTexts("The shared texts file " + file + " cannot be read: " + e.getMessage(), List.of("unreadable"));
            }
        }
    }
}
