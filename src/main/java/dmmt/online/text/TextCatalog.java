package dmmt.online.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.service.JsonMappers;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Task TX2a: the shared player-visible texts file {@code texts.json} at the root of the catalog folder ({@code dmmap-daggerheart}).
 * Mirrors {@code web/src/daggerheart/text-catalog.ts}; the browser reads the same file from {@code GET /api/texts}. Format
 * (docs/DAGGERHEART_DATA.md, "Shared texts"):
 * <pre>{"format": "dmmap-daggerheart-texts", "version": 1, "texts": {"&lt;key&gt;": "&lt;template&gt;", ...}}</pre>
 * Keys are flat dotted names. A template key holds one template with {@code {placeholder}}s ({@code {{}} and {@code }}} are literal
 * braces, as in {@link TextTemplates#format}); a plural key {@code k} is stored as {@code k.one} (for exactly 1) and
 * {@code k.many}; a join key holds a separator used verbatim (may be empty, no placeholders). Every key the code knows
 * ({@link #KEYS}) must be present, no other key may be, and each template may use only its key's placeholders. A malformed file
 * or a missing or malformed key is an error: the host refuses to start hosting, it never falls back to wording in code. Task
 * TX2c: a catalog folder without the file gets a copy of the shipped one when hosting starts ({@link #ensureFile}), and every
 * host phrase is read from {@link #current()}.
 */
public final class TextCatalog {
    public static final String FILE = "texts.json";
    public static final String FORMAT = "dmmap-daggerheart-texts";
    public static final int VERSION = 1;
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final Pattern KEY = Pattern.compile("[a-z][A-Za-z0-9]*(?:\\.[a-z0-9][A-Za-z0-9]*)*");

    /** How a key's text is stored and used. */
    public enum Kind { TEMPLATE, PLURAL, JOIN }

    /** A key the code reads: its kind and the placeholders its template may use. */
    public record Spec(Kind kind, List<String> placeholders) {
        public Spec {
            placeholders = List.copyOf(placeholders);
        }
    }

    /** The classpath resource listing the keys the code reads: the single key list of host and browser. */
    public static final String KEYS_RESOURCE = "/daggerheart/texts-keys.json";

    /**
     * The keys the code reads, with their kind and allowed placeholders, read once from {@link #KEYS_RESOURCE}
     * ({@code src/main/resources/daggerheart/texts-keys.json}). text-catalog.ts imports the same file as {@code TEXT_KEYS}.
     */
    public static final Map<String, Spec> KEYS = specs(readKeysResource().path("keys"));

    private static JsonNode readKeysResource() {
        try (var in = TextCatalog.class.getResourceAsStream(KEYS_RESOURCE)) {
            if (in == null) throw new IllegalStateException("The text key list " + KEYS_RESOURCE + " is missing from the application.");
            return MAPPER.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("The text key list " + KEYS_RESOURCE + " cannot be read: " + e.getMessage(), e);
        }
    }

    /**
     * A key list's {@code keys} object ({@code {"<key>": {"kind": "template" | "plural" | "join", "placeholders": [...]}}}) as
     * specs. A malformed entry is an error.
     */
    static Map<String, Spec> specs(JsonNode keys) {
        if (!(keys instanceof ObjectNode object)) throw new IllegalStateException("A text key list needs a \"keys\" object");
        Map<String, Spec> specs = new LinkedHashMap<>();
        object.fields().forEachRemaining(field -> {
            JsonNode kind = field.getValue().path("kind");
            JsonNode placeholders = field.getValue().path("placeholders");
            if (!kind.isTextual() || !List.of("template", "plural", "join").contains(kind.asText()) || !placeholders.isArray())
                throw new IllegalStateException("Text key \"" + field.getKey() + "\" needs a kind (template, plural, join) and a placeholders array");
            List<String> names = new ArrayList<>();
            placeholders.forEach(name -> {
                if (!name.isTextual()) throw new IllegalStateException("Text key \"" + field.getKey() + "\" has a placeholder that is not a string");
                names.add(name.asText());
            });
            specs.put(field.getKey(), new Spec(Kind.valueOf(kind.asText().toUpperCase(Locale.ROOT)), names));
        });
        return Collections.unmodifiableMap(specs);
    }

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
        for (var entry : new TreeMap<>(keys).entrySet()) {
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

    // ---- Task TX2c: the texts in use ----

    /** The classpath copy of the shipped texts file, packaged from {@code dmmap-daggerheart/texts.json} (pom.xml resources). */
    public static final String SHIPPED_RESOURCE = "/daggerheart/" + FILE;
    private static final Logger LOG = Logger.getLogger(TextCatalog.class.getName());
    private static volatile TextCatalog hosting;
    private static TextCatalog shipped;

    /**
     * Task TX2c: the hosting session's texts, read once when hosting starts ({@link #forHosting}) and served unchanged by
     * {@code GET /api/texts}, so every page and the host use the same texts for the whole session; an edit of the file or another
     * catalog folder counts from the next hosting start. Set by OnlineSessionServer.
     */
    public static void useHosting(TextCatalog snapshot) {
        hosting = snapshot;
    }

    /** Ends {@link #useHosting} for {@code snapshot} (hosting stopped); another server's snapshot stays in use. */
    public static void releaseHosting(TextCatalog snapshot) {
        if (hosting == snapshot) hosting = null;
    }

    /**
     * The texts of a hosting session for the catalog folder {@code folder}: its {@code texts.json} (copied from the shipped file
     * first when the folder has none, see {@link #ensureFile}), or the shipped texts without a catalog folder. Throws
     * {@link InvalidTexts} when the folder's file is invalid.
     */
    public static TextCatalog forHosting(Path folder) {
        if (folder == null || !Files.isDirectory(folder)) return shipped();
        ensureFile(folder);
        return load(folder);
    }

    /**
     * The texts every host phrase is read from: the hosting session's snapshot, or the shipped texts when not hosting. Never reads a
     * file per phrase and never falls back to wording in code.
     */
    public static TextCatalog current() {
        TextCatalog snapshot = hosting;
        return snapshot != null ? snapshot : shipped();
    }

    /** {@link #current()}'s template text. */
    public static String sharedText(String key, Map<String, ?> vars) {
        return current().text(key, vars);
    }

    /** {@link #current()}'s template text without placeholders. */
    public static String sharedText(String key) {
        return current().text(key, Map.of());
    }

    /** {@link #current()}'s plural text for {@code n}. */
    public static String sharedPlural(String key, long n, Map<String, ?> vars) {
        return current().plural(key, n, vars);
    }

    /** {@link #current()}'s join separator. */
    public static String sharedJoin(String key) {
        return current().join(key);
    }

    /** The shipped texts file's bytes (the classpath copy). */
    public static byte[] shippedBytes() {
        try (var in = TextCatalog.class.getResourceAsStream(SHIPPED_RESOURCE)) {
            if (in == null) throw new InvalidTexts("The shipped texts file " + SHIPPED_RESOURCE + " is missing from the application.", List.of("missing"));
            return in.readAllBytes();
        } catch (IOException e) {
            throw new InvalidTexts("The shipped texts file " + SHIPPED_RESOURCE + " cannot be read: " + e.getMessage(), List.of("unreadable"));
        }
    }

    /** The shipped texts, parsed once. */
    public static synchronized TextCatalog shipped() {
        if (shipped == null) shipped = parse(shippedBytes(), "(shipped) " + FILE);
        return shipped;
    }

    /**
     * A catalog folder without {@code texts.json} (the working folder or a custom folder chosen in Settings) gets a copy of the
     * shipped file, which is logged; a file that exists is never replaced, even when it is invalid.
     * Returns true when it copied the file.
     */
    public static boolean ensureFile(Path folder) {
        Path file = folder.resolve(FILE);
        if (Files.exists(file)) return false;
        synchronized (CACHE) {
            if (Files.exists(file)) return false;
            try {
                Files.write(file, shippedBytes(), StandardOpenOption.CREATE_NEW);
            } catch (FileAlreadyExistsException e) {
                return false;
            } catch (IOException e) {
                throw new InvalidTexts("The shared texts file " + file.toAbsolutePath().normalize() + " is missing and the shipped one cannot be copied there: "
                        + e.getMessage(), List.of("missing"));
            }
        }
        LOG.info("The catalog folder " + folder.toAbsolutePath().normalize() + " had no " + FILE + "; copied the shipped one there.");
        return true;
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
