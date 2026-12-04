package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Content-revision cache of the catalog folder (task C1: one folder per category, one file per entry, {@link CatalogFolders}).
 * Each category is read once and kept in memory; a snapshot lists each category folder (names, sizes and modification times,
 * no file contents) and re-reads only the files whose size or time changed, so direct edits are picked up on the next request
 * as before. A file modified within {@value #RACY_MILLIS} ms of the scan that read it is "racy" (a later edit could keep its
 * size and time on a coarse file system) and is re-read and compared byte for byte until it settles. A category is
 * reassembled, revalidated and reindexed only when a file's bytes changed. The host's own writes {@link #invalidate} it.
 * An old single {@code <category>.json} is converted to its folder on first read; one that cannot be converted keeps being
 * served as a single file; one next to a folder of the same category is ignored (the folder wins) and reported once.
 * Snapshots pin one operation's catalog data, never its mutable sheets.
 */
final class HostCatalog {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Logger LOG = Logger.getLogger(HostCatalog.class.getName());
    static final long RACY_MILLIS = 3000;
    private final Map<Path, Cached> cached = new HashMap<>();
    /** Old single files reported (ignored beside a folder, or not convertible), by path, with the size and time reported. */
    private final Map<Path, String> reported = new HashMap<>();
    private final Validation validation;
    private long fileReads;
    private long parses;

    record Diagnostics(long fileReads, long parses) { }

    /** File validation run on each newly read catalog; replaceable so tests can simulate a validator failure. */
    @FunctionalInterface
    interface Validation {
        void validate(ObjectNode file, String category, byte[] bytes);
    }

    HostCatalog() {
        this(CatalogFiles::validate);
    }

    HostCatalog(Validation validation) {
        this.validation = validation;
    }

    /** The warning a catalog file with version-1 sources logs on load (task M5): which sources, and the one way to convert them. */
    static String legacyWarning(String name, Path directory, List<String> legacy) {
        String folder = directory == null ? "<catalog folder>" : directory.toAbsolutePath().normalize().toString();
        return "Catalog " + name + ": " + legacy.size() + " source" + (legacy.size() == 1 ? " still uses" : "s still use")
                + " version-1 automation, which neither this host nor the browser runs (" + String.join(", ", legacy.subList(0, Math.min(5, legacy.size())))
                + (legacy.size() > 5 ? ", ..." : "") + "). To convert them, close the app and run from the project's web folder:"
                + " npm run automation:migrate-data -- \"<data folder>\" --catalogs \"" + folder + "\" --dry-run, then the same command"
                + " without --dry-run (it backs up every file it changes). Entries it cannot convert are listed in its report;"
                + " rewrite those as v2 by hand. See docs/DAGGERHEART_DATA.md, \"Migrating your data to v2\".";
    }

    synchronized Diagnostics diagnostics() {
        return new Diagnostics(fileReads, parses);
    }

    /** Drops the cached category (after the host's own write), so the next snapshot reads it again. */
    synchronized void invalidate(Path directory, String category) {
        if (directory == null) return;
        Path root = directory.toAbsolutePath().normalize();
        cached.remove(root.resolve(category));
        cached.remove(root.resolve(category + ".json"));
    }

    /** One file as last read: its size and time when read, its bytes, and whether it was racy then. */
    private record FileState(long size, FileTime modified, byte[] bytes, boolean racy) { }

    /** A category's files as last read and the document built from them. */
    private static final class Cached {
        Map<String, FileState> files = Map.of();
        Document document;
    }

    synchronized Snapshot snapshot(Path directory) throws IOException {
        Map<String, Document> documents = new TreeMap<>();
        Set<Path> seen = new HashSet<>();
        if (directory != null && Files.isDirectory(directory)) {
            Path root = directory.toAbsolutePath().normalize();
            List<String> folders = new ArrayList<>();
            List<String> singles = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
                for (Path path : stream) {
                    String name = path.getFileName().toString();
                    if (CatalogFolders.isCategoryFolder(root, name)) folders.add(name);
                    // Task TX2a: texts.json is the shared texts file (TextCatalog), not an old single-file catalog.
                    else if (name.endsWith(".json") && !TextCatalog.FILE.equals(name) && Files.isRegularFile(path)) singles.add(name);
                }
            }
            for (String name : singles) {
                String category = name.substring(0, name.length() - 5);
                Path file = root.resolve(name);
                if (folders.contains(category)) {
                    report(file, "Catalog " + name + " is ignored: the folder " + category + " is that catalog (the folder wins). Move "
                            + name + " aside; it may be an old copy.");
                    continue;
                }
                if (CatalogFolders.isCategoryName(category) && (!reported.containsKey(file) || changedSince(file))) {
                    String reason = CatalogFolders.convertLegacy(root, category);
                    if (reason == null) {
                        reported.remove(file);
                        folders.add(category);
                        continue;
                    }
                    report(file, reason);
                }
                seen.add(file);
                documents.put(name, single(root, file, name));
            }
            for (String category : folders) {
                Path folder = root.resolve(category);
                seen.add(folder);
                documents.put(category + ".json", folder(root, folder, category));
            }
        }
        cached.keySet().retainAll(seen);
        return new Snapshot(new LinkedHashMap<>(documents));
    }

    /** Logs a problem with an old single file once per version of that file. */
    private void report(Path file, String message) {
        String key = stamp(file);
        if (key.equals(reported.get(file))) return;
        reported.put(file, key);
        LOG.warning(message);
    }

    private boolean changedSince(Path file) {
        String key = reported.get(file);
        return key != null && !key.equals(stamp(file));
    }

    private static String stamp(Path file) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return attributes.size() + "/" + attributes.lastModifiedTime();
        } catch (IOException e) {
            return "unreadable";
        }
    }

    /**
     * The current state of {@code files} (name to path): unchanged files keep their cached bytes; new, changed and racy ones
     * are read. Returns null when no file's bytes changed and the set of files is the same.
     */
    private Map<String, FileState> scan(Cached cache, Map<String, Path> files, Map<String, BasicFileAttributes> listed) throws IOException {
        long now = System.currentTimeMillis();
        Map<String, FileState> current = new HashMap<>();
        boolean changed = cache.document == null || !files.keySet().equals(cache.files.keySet());
        for (var file : files.entrySet()) {
            BasicFileAttributes attributes = listed.containsKey(file.getKey()) ? listed.get(file.getKey())
                    : Files.readAttributes(file.getValue(), BasicFileAttributes.class);
            FileState old = cache.files.get(file.getKey());
            if (old != null && !old.racy() && old.size() == attributes.size() && old.modified().equals(attributes.lastModifiedTime())) {
                current.put(file.getKey(), old);
                continue;
            }
            byte[] bytes = Files.readAllBytes(file.getValue());
            fileReads++;
            FileState state = new FileState(attributes.size(), attributes.lastModifiedTime(), bytes,
                    attributes.lastModifiedTime().toMillis() >= now - RACY_MILLIS);
            current.put(file.getKey(), state);
            changed |= old == null || !Arrays.equals(old.bytes(), bytes);
        }
        cache.files = current;
        return changed ? current : null;
    }

    private Document folder(Path root, Path folder, String category) {
        Cached cache = cached.computeIfAbsent(folder, key -> new Cached());
        try {
            // One directory listing; on Windows the listing itself carries each file's size and time (walkFileTree hands them
            // over without a call per file), which keeps a warm snapshot of a thousand entry files cheap.
            Map<String, Path> files = new HashMap<>();
            Map<String, BasicFileAttributes> attributes = new HashMap<>();
            Files.walkFileTree(folder, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), 1, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
                    String name = path.getFileName().toString();
                    if (attrs.isRegularFile() && (CatalogFolders.CATEGORY_FILE.equals(name) || CatalogFolders.isEntryFile(name))) {
                        files.put(name, path);
                        attributes.put(name, attrs);
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path path, IOException e) throws IOException {
                    throw e;
                }
            });
            Map<String, FileState> changed = scan(cache, files, attributes);
            if (changed == null) return cache.document;
            FileState header = changed.get(CatalogFolders.CATEGORY_FILE);
            Map<String, byte[]> entries = new HashMap<>();
            changed.forEach((name, state) -> { if (!CatalogFolders.CATEGORY_FILE.equals(name)) entries.put(name, state.bytes()); });
            parses++;
            try {
                CatalogFolders.Assembled assembled = CatalogFolders.assemble(category, header == null ? null : header.bytes(), entries);
                cache.document = new Document(category + ".json", assembled.bytes(), assembled.file(), validation, root);
            } catch (IOException e) {
                cache.document = new Document(e);
            }
        } catch (IOException e) {
            cached.remove(folder);
            return new Document(e);
        }
        return cache.document;
    }

    private Document single(Path root, Path file, String name) {
        Cached cache = cached.computeIfAbsent(file, key -> new Cached());
        try {
            Map<String, FileState> changed = scan(cache, Map.of(name, file), Map.of());
            if (changed == null) return cache.document;
            parses++;
            cache.document = new Document(name, changed.get(name).bytes(), null, validation, root);
        } catch (IOException e) {
            cached.remove(file);
            return new Document(e);
        }
        return cache.document;
    }

    private static final class Document {
        final byte[] bytes;
        final String revision;
        final JsonNode file;
        final IOException error;
        final Map<String, JsonNode> automation = new LinkedHashMap<>();
        final Map<String, JsonNode> cards = new LinkedHashMap<>();
        final Map<String, JsonNode> spells = new LinkedHashMap<>();

        Document(IOException error) {
            this.bytes = null;
            this.revision = null;
            this.file = null;
            this.error = error;
        }

        /** {@code tree}: the assembled folder category, or null to parse {@code bytes} (an old single file). */
        Document(String name, byte[] bytes, JsonNode tree, Validation validation, Path directory) {
            this.bytes = bytes;
            this.revision = CampaignStore.sha256(bytes);
            JsonNode parsed = null;
            IOException failure = null;
            try {
                parsed = tree != null ? tree : MAPPER.readTree(bytes);
                indexAutomation(parsed);
                warnLegacy(name, directory);
                if (parsed != null) for (String problem : TextTemplates.diagnostics(name, parsed))
                    LOG.warning("Catalog text warning: " + problem);
                warnIfInvalid(name, parsed, bytes, validation);
                if (parsed != null) for (JsonNode card : parsed.path("entries")) {
                    cards.putIfAbsent(card.path("name").asText(), card);
                    for (JsonNode spell : card.path("spells"))
                        spells.putIfAbsent(card.path("name").asText() + "/" + spell.path("name").asText(),
                                spell.path("automation"));
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                failure = new IOException(CatalogFiles.syntaxError(name, e), e);
            } catch (IOException e) {
                failure = e;
            }
            file = parsed;
            error = failure;
        }

        /**
         * Direct file edits are not blocked here; validation problems, including invalid automation v2 sources, are
         * logged with file, entry and field context. A failure of the validator itself is logged with the file name
         * and never stops the catalog from loading, since validation does not change what the host serves.
         */
        private static void warnIfInvalid(String name, JsonNode parsed, byte[] bytes, Validation validation) {
            String category = name.endsWith(".json") ? name.substring(0, name.length() - 5) : name;
            if (!CatalogFiles.CATEGORIES.contains(category) || !(parsed instanceof ObjectNode file)) return;
            try {
                validation.validate(file, category, bytes);
            } catch (CatalogFiles.Rejected e) {
                LOG.warning("Catalog validation warning: " + e.getMessage());
            } catch (RuntimeException | StackOverflowError e) {
                LOG.log(Level.WARNING, "Catalog validation failed unexpectedly for " + name
                        + "; the file stays loaded without validation: " + e, e);
            }
        }

        /**
         * Indexes every {@code automation} object by its owner's name, v2 sources included (mixed loading, task R2):
         * host reads resolve the catalog copy through {@code SourceAutomation.resolve}, so a source migrated to v2 in the
         * catalog wins over a stale v1 copy stored on a sheet, and lookups fall back to the stored copy only for a name
         * the catalog does not index.
         */
        private void indexAutomation(JsonNode node) {
            if (node == null) return;
            if (node.isObject()) {
                if (node.path("automation").isObject())
                    automation.putIfAbsent(node.path("name").asText(), node.path("automation"));
                node.elements().forEachRemaining(this::indexAutomation);
            } else if (node.isArray()) node.forEach(this::indexAutomation);
        }

        /**
         * Task M3: the host no longer runs v1 automation, so a catalog file whose sources are still in v1 form is reported once per
         * load (each such source fails visibly when the host reads it: SourceAutomation.requireCurrent and the stat fold's problems).
         * Task M5: the browser does not convert them on load either (catalog-loader.ts V1_CATALOG_SOURCE), so the warning names the
         * one fix: the one-time data migration, which converts every entry the converter can convert and reports the rest.
         */
        private void warnLegacy(String name, Path directory) {
            List<String> legacy = new ArrayList<>();
            automation.forEach((owner, value) -> {
                if (dmmt.online.automation.SourceAutomation.of(value).isLegacy()) legacy.add(owner);
            });
            if (legacy.isEmpty()) return;
            LOG.warning(legacyWarning(name, directory, legacy));
        }

        void readable() throws IOException {
            if (error != null) throw error;
        }
    }

    static final class Snapshot {
        private final Map<String, Document> documents;

        Snapshot(Map<String, Document> documents) {
            this.documents = documents;
        }

        void refresh(ObjectNode sheet) throws IOException {
            refresh(sheet, null);
        }

        /** Resolves and refreshes the sheet's catalog rows; returns the learned features it lost because the GM removed them. */
        List<RemovedFeatures.Removed> refresh(ObjectNode sheet, JsonNode previous) throws IOException {
            List<ObjectNode> files = new ArrayList<>();
            for (String category : CatalogFiles.CATEGORIES) {
                String name = category + ".json";
                Document document = documents.get(name);
                if (document == null) continue;
                document.readable();
                if (document.bytes.length > CatalogFiles.MAX_BYTES)
                    throw new CatalogFiles.Rejected(413, CatalogFiles.tooLarge(name));
                files.add(CatalogFiles.requireEnvelope(name, document.file));
            }
            List<RemovedFeatures.Removed> removed = new ArrayList<>(SheetReferences.resolve(sheet, files));
            CatalogSheets.refresh(sheet, files, previous, removed);
            return removed;
        }

        /**
         * The catalog copy of a source's automation by its usage key and name (the action-scope read of
         * {@code SourceAutomation.resolve}), or {@code fallback} when no catalog indexes the name. Task R2 (P4 carried
         * item 1): a category catalog file (one {@link #refresh} reads, {@code CatalogFiles.CATEGORIES}) that cannot be read
         * fails the lookup instead of silently falling back to the stored copy, since it may hold a newer (v2) copy of the
         * source. Any other unreadable {@code *.json} file in the folder keeps the pre-R2 rule (the stored copy is used).
         *
         * @throws IOException naming the unreadable category catalog file
         */
        JsonNode automation(String key, String name, JsonNode fallback) throws IOException {
            if (key.startsWith("card:Copycat/") || name.isBlank()) return fallback;
            String preferred = key.startsWith("card:") ? "domain-cards.json"
                    : key.startsWith("item:") ? "items.json"
                    : key.startsWith("weapon:") ? "weapons.json"
                    : key.startsWith("armor:") ? "armor.json" : "";
            List<String> ordered = new ArrayList<>(documents.keySet());
            if (ordered.remove(preferred)) ordered.addFirst(preferred);
            for (String category : ordered) {
                Document document = documents.get(category);
                if (document.error != null) {
                    if (CatalogFiles.CATEGORIES.contains(category.substring(0, category.length() - 5))) document.readable();
                    return fallback;
                }
                if (key.startsWith("card:") && key.contains("/") && category.equals(preferred)) {
                    JsonNode spell = document.spells.get(key.substring(5));
                    if (spell != null) return spell.deepCopy();
                }
                JsonNode automation = document.automation.get(name);
                if (automation != null) return automation.deepCopy();
            }
            return fallback;
        }

        void requireReadable() throws IOException {
            for (Document document : documents.values()) document.readable();
        }

        /** The first catalog copy of {@code name} in file order (callers check {@link #requireReadable} first). */
        JsonNode automation(String name) {
            for (Document document : documents.values()) {
                JsonNode automation = document.automation.get(name);
                if (automation != null) return automation.deepCopy();
            }
            return null;
        }

        JsonNode card(String name) throws IOException {
            Document document = documents.get("domain-cards.json");
            if (document == null) return null;
            document.readable();
            JsonNode card = document.cards.get(name);
            return card == null ? null : card.deepCopy();
        }

        JsonNode document(String category) throws IOException {
            Document document = documents.get(category + ".json");
            if (document == null) return null;
            document.readable();
            return document.file == null ? null : document.file.deepCopy();
        }

        ObjectNode summary(String category) throws IOException {
            Document document = documents.get(category + ".json");
            if (document == null) return null;
            document.readable();
            if (document.file == null) return null;
            return MAPPER.createObjectNode().put("category", category)
                    .put("label", document.file.path("label").asText(category))
                    .put("count", document.file.path("entries").size()).put("revision", document.revision);
        }

        byte[] bytes(String category) throws IOException {
            Document document = documents.get(category + ".json");
            if (document == null) return null;
            if (document.bytes == null) document.readable();
            return document.bytes.clone();
        }

        String revision(String category) throws IOException {
            Document document = documents.get(category + ".json");
            if (document == null) return null;
            if (document.bytes == null) document.readable();
            return document.revision;
        }

        List<String> categories() {
            return documents.keySet().stream().map(name -> name.substring(0, name.length() - 5)).toList();
        }
    }
}
