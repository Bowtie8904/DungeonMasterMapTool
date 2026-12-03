package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Content-revision cache. Snapshots pin one operation's catalog data, never its mutable sheets. */
final class HostCatalog {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Logger LOG = Logger.getLogger(HostCatalog.class.getName());
    private final Map<Path, Document> cached = new LinkedHashMap<>();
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

    synchronized Snapshot snapshot(Path directory) throws IOException {
        Map<String, Document> documents = new LinkedHashMap<>();
        if (directory != null && Files.isDirectory(directory)) {
            try (var files = Files.list(directory)) {
                for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                    Path key = file.toAbsolutePath().normalize();
                    Document document;
                    try {
                        byte[] bytes = Files.readAllBytes(file);
                        fileReads++;
                        document = cached.get(key);
                        if (document == null || !Arrays.equals(document.bytes, bytes)) {
                            document = new Document(file.getFileName().toString(), bytes, validation, directory);
                            parses++;
                            cached.put(key, document);
                        }
                    } catch (IOException e) {
                        cached.remove(key);
                        document = new Document(e);
                    }
                    documents.put(file.getFileName().toString(), document);
                }
            }
        }
        cached.keySet().removeIf(path -> directory == null
                || !path.getParent().equals(directory.toAbsolutePath().normalize())
                || !documents.containsKey(path.getFileName().toString()));
        return new Snapshot(documents);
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

        Document(String name, byte[] bytes, Validation validation, Path directory) {
            this.bytes = bytes;
            this.revision = CampaignStore.sha256(bytes);
            JsonNode parsed = null;
            IOException failure = null;
            try {
                parsed = MAPPER.readTree(bytes);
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

        void refresh(ObjectNode sheet, JsonNode previous) throws IOException {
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
            SheetReferences.resolve(sheet, files);
            CatalogSheets.refresh(sheet, files, previous);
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
