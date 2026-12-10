package dmmt.online;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CatalogSources;
import dmmt.online.automation.CatalogValidationException;
import dmmt.online.automation.Diagnostic;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextTemplates;
import dmmt.service.AtomicFiles;
import dmmt.service.JsonMappers;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import dmmt.log.Log;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The maintained Daggerheart catalogs: reading, validation with file/entry context, learned-feature
 * identities and the DM's entry saves. each category is a folder with one file per entry
 * ({@link CatalogFolders}); every write is one entry file (plus the order in {@code _category.json}), atomic and rechecked
 * against that file's bytes. The DM saves an existing entry in place ({@link #overwriteEntry}, revision-checked,
 * with a backup of the replaced file) or as a new entry ({@link #createEntry}, which Customize copy uses).
 */
final class CatalogFiles {
    static final List<String> CATEGORIES = List.of("ancestries", "armor", "classes", "communities",
            "consumables", "domain-cards", "items", "transformations", "weapons");
    /** Categories whose compendium rows offer "Customize copy". */
    static final List<String> COPY_CATEGORIES = List.of("armor", "weapons", "consumables", "items");
    static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final Log LOG = Log.of(CatalogFiles.class);
    private static final Pattern ENTRY_PATH = Pattern.compile("^/entries/(\\d+)(?:/|$)");
    /** Field paths of explicit automation sources: entries and their nested features[]/spells[]. */
    private static final Pattern SOURCE_PATH = Pattern.compile("^(\\.(features|spells)\\[\\])*$");

    private CatalogFiles() { }

    record Document(ObjectNode file, String revision, byte[] bytes) {
        Document(ObjectNode file, String revision) { this(file, revision, new byte[0]); }
    }

    static final class Rejected extends IllegalArgumentException {
        private final int status;
        private final ArrayNode diagnostics;
        Rejected(int status, String message) { this(status, message, null); }
        /** {@code diagnostics}: validation findings as {@code {entryId, entryName, path, message}} ({@code path} inside the entry). */
        Rejected(int status, String message, ArrayNode diagnostics) {
            super(message);
            this.status = status;
            this.diagnostics = diagnostics;
        }
        int status() { return status; }
        /** The validator's findings when a validation rejected the write, else null. */
        ArrayNode diagnostics() { return diagnostics; }
    }

    /** Pretty printer that mimics compact hand-written JSON: "key": value and [] / {} for empty containers. */
    static final class CatalogPrinter extends DefaultPrettyPrinter {
        CatalogPrinter(String indent, String linefeed) {
            DefaultIndenter indenter = new DefaultIndenter(indent, linefeed);
            indentArraysWith(indenter);
            indentObjectsWith(indenter);
        }

        private CatalogPrinter(CatalogPrinter base) { super(base); }

        @Override public DefaultPrettyPrinter createInstance() { return new CatalogPrinter(this); }

        @Override public void writeObjectFieldValueSeparator(JsonGenerator g) throws IOException { g.writeRaw(": "); }

        @Override public void writeEndArray(JsonGenerator g, int values) throws IOException {
            if (values == 0) { _nesting--; g.writeRaw(']'); } else super.writeEndArray(g, values);
        }

        @Override public void writeEndObject(JsonGenerator g, int fields) throws IOException {
            if (fields == 0) { _nesting--; g.writeRaw('}'); } else super.writeEndObject(g, fields);
        }
    }

    private static void requireCategory(Path directory, String category) {
        if (directory == null) throw new Rejected(404, "Configure the Daggerheart data directory first.");
        if (!CATEGORIES.contains(category)) throw new Rejected(404, "Unknown Daggerheart catalog.");
    }

    /**
     * Reads one category fresh from disk (its folder, converting an old single file first). The document holds the
     * combined envelope the compendium serves, its bytes and their revision; an old single file that cannot be converted is
     * read as it is (it is still served, but the app does not write to it).
     */
    static Document read(Path directory, String category) throws IOException {
        return document(category, folder(directory, category));
    }

    private static CatalogFolders.Read folder(Path directory, String category) throws IOException {
        requireCategory(directory, category);
        CatalogFolders.Read read;
        try {
            read = CatalogFolders.read(directory, category);
        } catch (IOException e) {
            if (e.getCause() instanceof JsonProcessingException) throw new Rejected(400, e.getMessage());
            throw e;
        }
        if (read == null)
            throw new Rejected(404, "The " + category + " catalog is missing. Restore the " + category
                    + " folder in the configured Daggerheart data folder.");
        return read;
    }

    private static Document document(String category, CatalogFolders.Read read) throws IOException {
        if (read.folder()) {
            if (read.assembled().bytes().length > MAX_BYTES) throw new Rejected(413, tooLarge(category));
            return new Document(read.assembled().file(), read.assembled().revision(), read.assembled().bytes());
        }
        String name = category + ".json";
        if (read.legacy().length > MAX_BYTES) throw new Rejected(413, tooLarge(name));
        return new Document(parse(name, read.legacy()), CampaignStore.sha256(read.legacy()), read.legacy());
    }

    /** Parses one catalog file; a malformed file is reported with its name and JSON position. */
    static ObjectNode parse(String name, byte[] bytes) throws IOException {
        try {
            return requireEnvelope(name, MAPPER.readTree(bytes));
        } catch (JsonProcessingException e) {
            throw new Rejected(400, syntaxError(name, e));
        }
    }

    static String syntaxError(String name, JsonProcessingException e) {
        JsonLocation location = e.getLocation();
        String where = location == null || location.getLineNr() < 1 ? ""
                : " at line " + location.getLineNr() + ", column " + location.getColumnNr();
        return name + " is not valid JSON" + where + ": " + e.getOriginalMessage() + ". Fix the file, then reload.";
    }

    static ObjectNode requireEnvelope(String name, JsonNode file) {
        if (!(file instanceof ObjectNode object) || !file.path("entries").isArray())
            throw new Rejected(400, name + " must be a JSON object with an \"entries\" list.");
        return object;
    }

    static String tooLarge(String name) {
        return name + " exceeds the " + MAX_BYTES / (1024 * 1024) + " MB catalog size limit.";
    }

    /** Reads a catalog that offers "Customize copy"; other catalogs are only edited as files. */
    static Document readCopyable(Path directory, String category) throws IOException {
        requireCopyable(category);
        return read(directory, category);
    }

    private static void requireCopyable(String category) {
        if (CATEGORIES.contains(category) && !COPY_CATEGORIES.contains(category))
            throw new Rejected(404, "Only armor, weapons, consumables and items offer Customize copy. Edit the "
                    + category + " entry files directly.");
    }

    /** A write needs the folder layout; an old single file the host could not convert is only served. */
    private static CatalogFolders.Assembled writable(String category, CatalogFolders.Read read) {
        if (!read.folder())
            throw new Rejected(409, category + ".json could not be converted to the catalog folder layout (the host log says why). "
                    + "Fix it, then reload the compendium.");
        return read.assembled();
    }

    /** Folder beside the categories (never read as a category) that keeps the previous text of every overwritten entry file. */
    static final String BACKUP_FOLDER = ".entry-backups";
    /** How many backups each entry file keeps; older ones are removed after a successful overwrite. */
    static final int MAX_ENTRY_BACKUPS = 20;
    /** Longest entry name Save as new accepts (the compendium's limit for a customized copy). */
    static final int MAX_NAME = 100;
    private static final DateTimeFormatter BACKUP_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'").withZone(ZoneOffset.UTC);

    /** One entry as stored: its object, its file relative to the catalog folder ({@code <category>/<stem>.json}) and revision. */
    record Entry(ObjectNode entry, String file, String revision) { }

    /**
     * The result of a save: the entry's id, its file and new revision (sha256 of the file), the backup of the replaced text
     * (relative to the catalog folder, or null) and the category after the write.
     */
    record Saved(String id, String file, String revision, String backup, Document document) { }

    /**
     * One entry of any category as its file holds it, with that file's revision (sha256 of its bytes): the revision
     * an overwrite must name.
     */
    static Entry readEntry(Path directory, String category, String id) throws IOException {
        synchronized (CatalogFolders.LOCK) {
            CatalogFolders.Assembled assembled = writable(category, folder(directory, category));
            String stem = assembled.stemOf(id);
            if (stem == null) throw missing(category, id);
            return new Entry((ObjectNode) assembled.file().path("entries").get(assembled.stems().indexOf(stem)),
                    category + "/" + stem + ".json", CampaignStore.sha256(assembled.entries().get(stem)));
        }
    }

    private static Rejected missing(String category, String id) {
        return new Rejected(404, "The " + category + " catalog has no entry \"" + id + "\" (it may have been removed). Reload the compendium.");
    }

    /**
     * "Save": replaces an existing entry in place, in its own file (file name and id unchanged). {@code revision} is the
     * sha256 of the entry file the edit started from; a file changed since (another save, a direct edit) is refused (409). The
     * whole category is validated with the new entry first (the real validator; any error rejects the save with its
     * diagnostics). The previous file text is backed up to {@value #BACKUP_FOLDER}{@code /<category>/<stem>/<UTC time>.json}
     * (the newest {@value #MAX_ENTRY_BACKUPS} are kept) and flushed before the atomic replace, which rechecks the file's bytes
     * right before the move. A text identical to the file writes nothing (no backup).
     */
    static Saved overwriteEntry(Path directory, String category, String id, String revision, ObjectNode entry) throws IOException {
        synchronized (CatalogFolders.LOCK) {
            CatalogFolders.Read read = folder(directory, category);
            CatalogFolders.Assembled before = writable(category, read);
            String stem = before.stemOf(id);
            if (stem == null) throw missing(category, id);
            if (!id.equals(entry.path("id").asText(null)))
                throw new Rejected(400, "Save keeps the entry's id \"" + id + "\". To make a separate entry, use Save as new.");
            String relative = category + "/" + stem + ".json";
            byte[] old = before.entries().get(stem);
            String conflict = relative + " changed since you opened it (saved from another window or edited directly). Nothing was saved: "
                    + "reload the entry and make your changes again.";
            if (revision == null || !CampaignStore.sha256(old).equals(revision)) throw new Rejected(409, conflict);
            ObjectNode saved = entry.deepCopy();
            saved.remove(EDITOR_ORIGINAL);
            JsonNode snapshot = editorOriginal(before.file().path("entries").get(before.stems().indexOf(stem)), saved);
            if (snapshot != null) saved.set(EDITOR_ORIGINAL, snapshot);
            ObjectNode file = before.file().deepCopy();
            file.withArray("entries").set(before.stems().indexOf(stem), saved);
            validate(file, category);
            for (String problem : TextTemplates.diagnostics(relative, saved)) LOG.warn("Catalog text warning: " + problem);
            byte[] bytes = entryText(old, saved);
            if (before.bytes().length - old.length + bytes.length > MAX_BYTES) throw new Rejected(413, tooLarge(category));
            if (Arrays.equals(bytes, old)) return new Saved(id, relative, revision, null, read(directory, category));
            Path backups = directory.resolve(BACKUP_FOLDER).resolve(category).resolve(stem);
            Path[] backup = new Path[1];
            replaceFile(read.path().resolve(stem + ".json"), revision, bytes, conflict, replaced -> {
                Files.createDirectories(backups);
                // Names are UTC times and sort by age: a name never precedes the newest existing backup.
                Instant time = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                Instant newest = newestBackup(backups);
                if (newest != null && !time.isAfter(newest)) time = newest.plusMillis(1);
                Path target = backups.resolve(BACKUP_TIME.format(time) + ".json");
                writeDurably(target, replaced, false);
                backup[0] = target;
            });
            pruneBackups(backups);
            String kept = directory.relativize(backup[0]).toString().replace('\\', '/');
            LOG.info("Saved catalog entry " + relative + "; its previous text is kept as " + kept + ".");
            return new Saved(id, relative, CampaignStore.sha256(bytes), kept, read(directory, category));
        }
    }

    /**
     * The hidden snapshot of an entry's earlier version, written by the removed in-app editor. {@link CatalogSheets} uses it to
     * relink what an id link cannot reach: sheet rows and selections (class, subclass, ancestry, community, weapon and armor
     * names) still named after the entry's pre-rename name, and legacy unlinked rows still holding the earlier values.
     */
    static final String EDITOR_ORIGINAL = "_editorOriginal";

    /**
     * The {@value #EDITOR_ORIGINAL} snapshot an overwrite of {@code previous} (the entry as its file holds it) with {@code saved}
     * keeps, or null for none. The file's snapshot is always kept as it is (the one in the request is ignored: it is hidden,
     * and the editor only carries it along), so a save never loses relink data and a save without edits writes the file's very
     * bytes. A save that renames an entry without a snapshot records the entry as it was before the save,
     * so sheets still carrying the old name follow the rename. Other edits need none: linked rows keep their own baseline
     * ({@code catalog.values}) and follow by id.
     */
    static JsonNode editorOriginal(JsonNode previous, ObjectNode saved) {
        if (previous.has(EDITOR_ORIGINAL)) return previous.get(EDITOR_ORIGINAL).deepCopy();
        if (previous.path("name").equals(saved.path("name"))) return null;
        ObjectNode snapshot = previous.deepCopy();
        snapshot.remove(EDITOR_ORIGINAL);
        return snapshot;
    }

    /** The time of the newest backup in {@code backups} (by its name), or null. */
    private static Instant newestBackup(Path backups) throws IOException {
        Instant newest = null;
        try (var files = Files.list(backups)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".json")) continue;
                try {
                    Instant time = Instant.from(BACKUP_TIME.parse(name.substring(0, name.length() - 5)));
                    if (newest == null || time.isAfter(newest)) newest = time;
                } catch (DateTimeParseException ignored) {
                    // Not a backup this code wrote.
                }
            }
        }
        return newest;
    }

    /** Keeps the newest {@value #MAX_ENTRY_BACKUPS} backups of one entry (names sort by time). A failure only leaves extra files. */
    private static void pruneBackups(Path backups) {
        try (var files = Files.list(backups)) {
            List<Path> list = new ArrayList<>(files.filter(path -> path.getFileName().toString().endsWith(".json")).toList());
            list.sort(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed());
            for (Path old : list.subList(Math.min(MAX_ENTRY_BACKUPS, list.size()), list.size())) Files.deleteIfExists(old);
        } catch (IOException e) {
            LOG.warn("Could not remove old catalog entry backups in " + backups + ": " + e.getMessage());
        }
    }

    /** The id Save as new derives from a name: lower case, accents dropped, every run of other characters one {@code -}. */
    static String idFromName(String name) {
        String plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        String slug = plain.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return slug.length() > 100 ? slug.substring(0, 100).replaceAll("-+$", "") : slug;
    }

    /**
     * "Save as new": creates a separate entry from {@code entry} under {@code name}, which is required (trimmed, at most
     * {@value #MAX_NAME} characters) and must be unique in the category ignoring case (409 otherwise). The new id (and file
     * name) is derived from the name ({@link #idFromName}) with the folder file-name rules ({@link CatalogFolders#stem}): an empty
     * result is {@code entry}, a Windows device name gets {@code _}, and an id or file name already taken (ignoring case) gets
     * {@code -2}, {@code -3}, ...; an id in the request is replaced. A {@code variantOf} must name an existing entry. The
     * category is validated with the new entry first. The new stem is appended to {@code _category.json}'s order (an atomic
     * replace that rechecks that file's bytes), then the entry file is created atomically; an existing file is never replaced.
     * A stem left in the order by a failed create names no file and is ignored.
     */
    static Saved createEntry(Path directory, String category, String name, ObjectNode entry) throws IOException {
        synchronized (CatalogFolders.LOCK) {
            String trimmed = name == null ? "" : name.strip();
            if (trimmed.isEmpty()) throw new Rejected(400, "Enter a name for the new entry.");
            if (trimmed.length() > MAX_NAME) throw new Rejected(400, "Use at most " + MAX_NAME + " characters for the name.");
            CatalogFolders.Read read = folder(directory, category);
            CatalogFolders.Assembled before = writable(category, read);
            Set<String> taken = new HashSet<>(Set.of("_category"));
            for (JsonNode existing : before.file().path("entries")) {
                if (existing.path("name").asText("").strip().equalsIgnoreCase(trimmed))
                    throw new Rejected(409, "\"" + trimmed + "\" already exists in the " + category + " catalog. Choose another name.");
                taken.add(existing.path("id").asText("").toLowerCase(Locale.ROOT));
            }
            String base = entry.path("variantOf").asText("");
            if (!base.isBlank() && before.stemOf(base) == null)
                throw new Rejected(400, "A customized copy must name an existing " + category + " entry ID in variantOf.");
            Path folder = read.path();
            try (var files = Files.list(folder)) {
                for (Path existing : files.toList()) {
                    String fileName = existing.getFileName().toString();
                    if (fileName.endsWith(".json")) taken.add(fileName.substring(0, fileName.length() - 5).toLowerCase(Locale.ROOT));
                }
            }
            String stem = CatalogFolders.stem(idFromName(trimmed), taken);
            ObjectNode saved = entry.deepCopy();
            saved.remove("_editorOriginal");
            saved.put("id", stem);
            saved.put("name", trimmed);
            ObjectNode file = before.file().deepCopy();
            file.withArray("entries").add(saved);
            validate(file, category);
            String relative = category + "/" + stem + ".json";
            for (String problem : TextTemplates.diagnostics(relative, saved)) LOG.warn("Catalog text warning: " + problem);
            String linefeed = linefeed(before);
            byte[] bytes = CatalogFolders.entryBytes(saved, " ", linefeed);
            if (before.bytes().length + bytes.length > MAX_BYTES) throw new Rejected(413, tooLarge(category));
            ObjectNode header = before.headerFile() != null ? before.headerFile().deepCopy() : CatalogFolders.defaultHeader(category);
            ArrayNode order = header.putArray(CatalogFolders.ORDER);
            before.stems().forEach(order::add);
            order.add(stem);
            Path headerPath = folder.resolve(CatalogFolders.CATEGORY_FILE);
            byte[] headerBytes = CatalogFolders.entryBytes(header, " ", linefeed);
            String conflict = "The " + category + " catalog changed while the new entry was being saved. Reload the compendium before retrying.";
            if (before.header() != null) replaceFile(headerPath, CampaignStore.sha256(before.header()), headerBytes, conflict, null);
            else createFile(headerPath, headerBytes, conflict);
            createFile(folder.resolve(stem + ".json"), bytes, conflict);
            return new Saved(stem, relative, CampaignStore.sha256(bytes), null, read(directory, category));
        }
    }

    /** The line break of a folder's files: that of {@code _category.json}, else of the first entry file, else CRLF. */
    private static String linefeed(CatalogFolders.Assembled assembled) {
        byte[] sample = assembled.header() != null ? assembled.header()
                : assembled.entries().isEmpty() ? null : assembled.entries().values().iterator().next();
        if (sample == null) return "\r\n";
        return new String(sample, StandardCharsets.UTF_8).contains("\r\n") ? "\r\n" : "\n";
    }

    /** Writes a backup of the bytes a catalog write is about to replace. */
    @FunctionalInterface
    interface BackupWriter {
        void write(byte[] replaced) throws IOException;
    }

    /**
     * Replaces a catalog file atomically and durably: the new bytes are staged in a temporary file beside it and flushed to disk,
     * then the file is re-read and its revision rechecked immediately before the atomic move, so an external edit is never
     * knowingly overwritten. With a {@code backup}, the backup is written (and flushed) from exactly the bytes that are about to
     * be replaced, and the revision is checked once more right before the move.
     */
    static void replaceFile(Path target, String revision, byte[] bytes, String conflict, BackupWriter backup) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName() + "-", ".tmp");
        try {
            writeSynced(temporary, bytes);
            byte[] replaced = Files.readAllBytes(target);
            if (!CampaignStore.sha256(replaced).equals(revision)) throw new Rejected(409, conflict);
            if (backup != null) {
                backup.write(replaced);
                if (!CampaignStore.sha256(Files.readAllBytes(target)).equals(revision)) throw new Rejected(409, conflict);
            }
            AtomicFiles.moveAtomically(temporary, target, true);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Creates a new catalog file atomically and durably: the flushed temporary file is renamed to {@code target}, which fails
     * (409, {@code conflict}) when a file of that name appeared meanwhile; an existing file is never replaced.
     */
    static void createFile(Path target, byte[] bytes, String conflict) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName() + "-", ".tmp");
        try {
            writeSynced(temporary, bytes);
            if (Files.exists(target)) throw new Rejected(409, conflict);
            try {
                Files.move(temporary, target);
            } catch (FileAlreadyExistsException e) {
                throw new Rejected(409, conflict);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Writes {@code bytes} to an existing file and forces its content and metadata to the storage device. */
    private static void writeSynced(Path file, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(file,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    /** Writes a file durably (flushed temporary file, then an atomic move), replacing it when {@code replace}. */
    static void writeDurably(Path target, byte[] bytes, boolean replace) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName() + "-", ".tmp");
        try {
            writeSynced(temporary, bytes);
            AtomicFiles.moveAtomically(temporary, target, replace);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** An entry file's new text in the style of its old one (indentation unit and line break), with a final line break. */
    static byte[] entryText(byte[] old, JsonNode entry) throws IOException {
        String text = new String(old, StandardCharsets.UTF_8);
        String linefeed = text.contains("\r\n") ? "\r\n" : "\n";
        Matcher indent = Pattern.compile("\\n([ \\t]+)\\S").matcher(text);
        String unit = indent.find() ? indent.group(1).contains("\t") ? "\t" : indent.group(1) : " ";
        return CatalogFolders.entryBytes(entry, unit, linefeed);
    }

    /** Character offsets [start, end) of each element of the top-level "entries" array. */
    static List<int[]> entrySpans(String text) throws IOException {
        List<int[]> spans = new ArrayList<>();
        try (JsonParser parser = MAPPER.getFactory().createParser(text)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) return spans;
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                boolean entries = "entries".equals(parser.getCurrentName());
                JsonToken value = parser.nextToken();
                if (entries && value == JsonToken.START_ARRAY) {
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        int start = (int) parser.getTokenLocation().getCharOffset();
                        parser.skipChildren();
                        spans.add(new int[]{start, (int) parser.getCurrentLocation().getCharOffset()});
                    }
                    return spans;
                }
                parser.skipChildren();
            }
        }
        return spans;
    }

    /**
     * Stable learned-feature identity: an explicit {@code _catalogFeatureId}, otherwise derived from the entry ID,
     * list, position and feature name.
     */
    static String featureId(JsonNode entry, JsonNode feature, String field, int index) {
        String id = feature.path("_catalogFeatureId").asText();
        return id.isBlank() ? UUID.nameUUIDFromBytes((entry.path("id").asText() + ":" + field + ":" + index
                + ":" + feature.path("name").asText()).getBytes(StandardCharsets.UTF_8)).toString() : id;
    }

    /** Validates one catalog file; errors name the file, entry index/ID/name and field path. */
    static void validate(ObjectNode file, String category) {
        validate(file, category, null);
    }

    /**
     * Validates one catalog file. The entry checks run first: envelope, ids, names, category fields, and a refusal of any
     * leftover version-1 automation source ({@link SourceAutomation#legacyProblem}). Then automation v2 validation follows the
     * TypeScript loader: in a version-1 envelope only the explicit v2 sources ({@code automation.rules}) are validated; a
     * version-2 envelope is validated in full. With the file's {@code bytes}, duplicate JSON keys are rejected where that
     * validation applies.
     */
    static void validate(ObjectNode file, String category, byte[] bytes) {
        String name = category + ".json";
        JsonNode version = file.path("version");
        boolean v2 = version.isNumber() && version.doubleValue() == 2;
        // A version-1 envelope's version is read leniently (asInt), as the browser reads it.
        if (!"dmmap-daggerheart".equals(file.path("format").asText()) || !v2 && version.asInt() != 1
                || !category.equals(file.path("category").asText()))
            throw new Rejected(400, name + ": expected \"format\": \"dmmap-daggerheart\", \"version\": 1 or 2 and \"category\": \""
                    + category + "\".");
        if (!file.path("entries").isArray()) throw new Rejected(400, name + ": \"entries\" must be a list.");
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        int index = 0;
        for (JsonNode entry : file.path("entries")) {
            try {
                validateEntry(entry, category, ids, names);
            } catch (Rejected e) {
                ArrayNode details = MAPPER.createArrayNode();
                details.add(finding(entry, "", e.getMessage()));
                throw new Rejected(e.status(), describe(name, index, entry) + ": " + e.getMessage(), details);
            }
            index++;
        }
        try {
            String text = null;
            if (bytes != null) {
                text = new String(bytes, StandardCharsets.UTF_8);
                if (!text.isEmpty() && text.charAt(0) == 0xFEFF) text = text.substring(1);
            }
            if (v2) {
                if (text != null) CatalogSources.parse(text);
                CatalogSources.validate(file, CatalogSources.Options.NONE);
            } else {
                List<String> sources = CatalogSources.v2SourcePaths(file);
                if (text != null && !sources.isEmpty())
                    CatalogSources.checkText(text, at -> sources.stream().anyMatch(source -> at.equals(source) || at.startsWith(source + "/")));
                CatalogSources.validateV2Sources(file, category, CatalogSources.Options.NONE);
            }
        } catch (CatalogValidationException e) {
            ArrayNode details = MAPPER.createArrayNode();
            for (Diagnostic diagnostic : e.diagnostics()) {
                Matcher entry = ENTRY_PATH.matcher(diagnostic.path());
                if (entry.find()) {
                    int at = Integer.parseInt(entry.group(1));
                    details.add(finding(file.path("entries").path(at),
                            diagnostic.path().substring(("/entries/" + at).length()), diagnostic.message()));
                } else details.add(finding(null, diagnostic.path(), diagnostic.message()));
            }
            throw new Rejected(400, describe(name, file, e.diagnostics()), details);
        }
    }

    /** One structured validation finding: the entry's id and name (when inside an entry), a JSON Pointer inside it, the reason. */
    private static ObjectNode finding(JsonNode entry, String path, String message) {
        ObjectNode finding = MAPPER.createObjectNode();
        if (entry != null && entry.path("id").isTextual()) finding.put("entryId", entry.path("id").asText());
        if (entry != null && entry.path("name").isTextual()) finding.put("entryName", entry.path("name").asText());
        return finding.put("path", path).put("message", message);
    }

    /** One line per diagnostic: file, entry index/ID/name when the path is inside an entry, JSON Pointer and reason. */
    static String describe(String name, JsonNode file, List<Diagnostic> diagnostics) {
        if (diagnostics.isEmpty()) return name + ": the automation v2 schema rejected the catalog without a specific field.";
        List<String> lines = new ArrayList<>();
        for (Diagnostic diagnostic : diagnostics) {
            Matcher entry = ENTRY_PATH.matcher(diagnostic.path());
            String where = name;
            if (entry.find()) {
                int index = Integer.parseInt(entry.group(1));
                where = describe(name, index, file.path("entries").path(index));
            }
            lines.add(where + ": " + (diagnostic.path().isEmpty() ? "/" : diagnostic.path()) + ": " + diagnostic.message());
        }
        return String.join("\n", lines);
    }

    private static String describe(String name, int index, JsonNode entry) {
        List<String> identity = new ArrayList<>();
        for (String key : List.of("id", "name"))
            if (entry.path(key).isTextual() && !entry.path(key).asText().isBlank())
                identity.add(key + " \"" + entry.path(key).asText() + "\"");
        return name + " entries[" + index + "]" + (identity.isEmpty() ? "" : " (" + String.join(", ", identity) + ")");
    }

    private static void validateEntry(JsonNode entry, String category, Set<String> ids, Set<String> names) {
        if (!entry.isObject()) throw new Rejected(400, "Every catalog entry must be an object.");
        text(entry, "", "id"); text(entry, "", "name");
        if (entry.has("image") && (!entry.get("image").isTextual()
                || !entry.path("image").asText().isEmpty() && ItemArtwork.resource(entry.path("image").asText()) == null))
            throw new Rejected(400, "image must be empty or reference an existing bundled /item-icons/<author>/<icon-name>.svg.");
        if (!entry.path("id").asText().matches("[a-zA-Z0-9_-]{1,128}"))
            throw new Rejected(400, "id must use 1-128 letters, digits, underscores or hyphens.");
        if (!ids.add(entry.path("id").asText()))
            throw new Rejected(400, "Duplicate id; entry IDs must be unique within the file.");
        String nameKey = entry.path("name").asText() + ("classes".equals(category) ? ":" + entry.path("stage").asText() : "");
        if (!names.add(nameKey))
            throw new Rejected(400, "Duplicate name; entry names must be unique within the file (subclasses may repeat at different stages).");
        switch (category) {
            case "armor" -> {
                object(entry, "", "armor");
                integer(entry.path("armor"), "armor.", "score", 0, 100);
                integer(entry.path("armor"), "armor.", "major", 0, 1000);
                integer(entry.path("armor"), "armor.", "severe", 0, 1000);
                if (entry.path("armor").path("severe").asInt() < entry.path("armor").path("major").asInt())
                    throw new Rejected(400, "armor.severe cannot be below armor.major.");
            }
            case "weapons" -> {
                JsonNode weapon = entry.path("weapon");
                object(entry, "", "weapon"); object(weapon, "weapon.", "damage");
                oneOf(weapon, "weapon.", "slot", "primary", "secondary");
                oneOf(weapon.path("damage"), "weapon.damage.", "type", "physical", "magic");
                text(weapon, "weapon.", "trait"); text(weapon, "weapon.", "range");
                text(weapon, "weapon.", "burden"); text(weapon.path("damage"), "weapon.damage.", "dice");
                integer(weapon.path("damage"), "weapon.damage.", "bonus", -1000, 1000);
                if (weapon.has("throwable") && !weapon.path("throwable").isBoolean())
                    throw new Rejected(400, "weapon.throwable must be true or false.");
                // A throw (Finesse, Very Close) is only better than a Melee attack: any other range gains nothing from it.
                if (weapon.path("throwable").asBoolean(false) && !"Melee".equals(weapon.path("range").asText()))
                    throw new Rejected(400, "weapon.throwable fits only Melee weapons: a throw attacks within Very Close range, no farther than this weapon already reaches.");
                classifiers(weapon.path("classifiers"), "weapon.classifiers");
            }
            case "domain-cards" -> {
                text(entry, "", "domain"); oneOf(entry, "", "cardType", "Ability", "Spell", "Grimoire");
                integer(entry, "", "level", 1, 10); integer(entry, "", "recall", 0, 100);
            }
            case "classes" -> {
                oneOf(entry, "", "kind", "class", "subclass");
                if ("class".equals(entry.path("kind").asText())) {
                    integer(entry, "", "startingHp", 1, 100); integer(entry, "", "startingEvasion", 0, 100);
                    if (!entry.path("domains").isArray()) throw new Rejected(400, "domains must be a list.");
                    if (entry.has("backgroundFields")) {
                        JsonNode fields = entry.path("backgroundFields");
                        boolean valid = fields.isArray();
                        for (JsonNode field : fields) valid &= field.isTextual() && !field.asText().isBlank();
                        if (!valid) throw new Rejected(400, "backgroundFields must be a list of non-empty text labels.");
                    }
                    if (entry.has("guide")) ClassGuideCheck.validate(entry.path("guide"));
                } else {
                    text(entry, "", "parent"); oneOf(entry, "", "stage", "foundation", "specialization", "mastery");
                }
            }
            default -> { }
        }
        validateTree(entry, "", 0);
    }

    /**
     * Structural checks of an entry and its nested sources. {@code path} is "" for the entry itself, otherwise a dot-prefixed
     * field path such as ".features[]". An {@code automation} of the entry or of a nested feature or spell must be a v2 group
     * (with {@code rules}, checked by the automation v2 validator) or empty; anything else is a leftover version-1 source.
     */
    private static void validateTree(JsonNode node, String path, int depth) {
        if (depth > 40) throw new Rejected(400, "Automation nesting is too deep at " + path.substring(1) + ".");
        if (node.isObject()) {
            boolean source = SOURCE_PATH.matcher(path).matches();
            String where = path.isEmpty() ? "" : path.substring(1) + ".";
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String key = field.getKey();
                JsonNode value = field.getValue();
                if ("_editorOriginal".equals(key)) continue;
                if (List.of("__proto__", "prototype", "constructor").contains(key))
                    throw new Rejected(400, where + key + " uses a reserved field name.");
                if (source && "automation".equals(key)) {
                    if (!value.isObject()) throw new Rejected(400, where + "automation must be a group.");
                    if (SourceAutomation.of(value).isLegacy())
                        throw new Rejected(400, where + "automation: " + SourceAutomation.legacyProblem(node.path("name").asText(null)));
                    continue;
                }
                if (source && List.of("actions", "steps", "modifiers", "resources", "rollOptions", "rollTriggers", "features", "spells",
                        "mitigation", "stances", "beastforms", "manual", "domains", "grantsFeatures").contains(key) && !value.isArray())
                    throw new Rejected(400, where + key + " must be a list.");
                validateTree(value, path + "." + key, depth + 1);
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) validateTree(child, path + "[]", depth + 1);
        }
    }


    /** Pattern of one weapon classifier ID (as the automation schema's `id`). */
    static final Pattern CLASSIFIER = Pattern.compile("^[A-Za-z0-9_-]{1,128}$");

    /**
     * An optional weapon classifier list ({@code weapon.classifiers}): distinct IDs such as {@code arrows}, {@code ammunition} or
     * {@code firearm} that roll triggers select by ({@code weaponClassifiers}). A missing node is valid.
     */
    static void classifiers(JsonNode list, String field) {
        if (list.isMissingNode()) return;
        if (!list.isArray() || list.size() > 16)
            throw new Rejected(400, field + " must be a list of at most 16 classifier IDs.");
        Set<String> seen = new HashSet<>();
        for (JsonNode id : list)
            if (!id.isTextual() || !CLASSIFIER.matcher(id.asText()).matches() || !seen.add(id.asText()))
                throw new Rejected(400, field + " must hold distinct IDs of letters, digits, '-' and '_'.");
    }
    private static void text(JsonNode node, String where, String key) {
        if (!node.path(key).isTextual() || node.path(key).asText().isBlank())
            throw new Rejected(400, where + key + " must be nonblank text.");
    }

    private static void object(JsonNode node, String where, String key) {
        if (!node.path(key).isObject()) throw new Rejected(400, where + key + " must be a group.");
    }

    private static void integer(JsonNode node, String where, String key, int min, int max) {
        JsonNode value = node.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < min || value.asInt() > max)
            throw new Rejected(400, where + key + " must be a whole number between " + min + " and " + max + ".");
    }

    private static void oneOf(JsonNode node, String where, String key, String... choices) {
        if (!List.of(choices).contains(node.path(key).asText()))
            throw new Rejected(400, where + key + " must be one of: " + String.join(", ", choices) + ".");
    }
}
