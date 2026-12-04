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
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.CatalogSources;
import dmmt.online.automation.CatalogValidationException;
import dmmt.online.automation.Diagnostic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The maintained Daggerheart catalogs: reading, validation with file/entry context, learned-feature
 * identities and the DM's entry saves. Since task C1 each category is a folder with one file per entry
 * ({@link CatalogFolders}); every write is one entry file (plus the order in {@code _category.json}), atomic and rechecked
 * against that file's bytes. Task CE3: the DM saves an existing entry in place ({@link #overwriteEntry}, revision-checked,
 * with a backup of the replaced file) or as a new entry ({@link #createEntry}, which Customize copy uses); the one-time
 * automation v2 conversion of customized copies (task Q2, {@link #convertCopies}) keeps its own backups.
 */
final class CatalogFiles {
    static final List<String> CATEGORIES = List.of("ancestries", "armor", "classes", "communities",
            "consumables", "domain-cards", "items", "transformations", "weapons");
    /** Categories whose compendium rows offer "Customize copy". */
    static final List<String> COPY_CATEGORIES = List.of("armor", "weapons", "consumables", "items");
    static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Logger LOG = Logger.getLogger(CatalogFiles.class.getName());
    private static final Pattern ENTRY_PATH = Pattern.compile("^/entries/(\\d+)(?:/|$)");
    /** Field paths of explicit automation sources: entries and their nested features[]/spells[]. */
    private static final Pattern SOURCE_PATH = Pattern.compile("^(\\.(features|spells)\\[\\])*$");

    private CatalogFiles() { }

    record Document(ObjectNode file, String revision, byte[] bytes) {
        Document(ObjectNode file, String revision) { this(file, revision, new byte[0]); }
    }

    static final class Rejected extends IllegalArgumentException {
        private final int status;
        private final com.fasterxml.jackson.databind.node.ArrayNode diagnostics;
        Rejected(int status, String message) { this(status, message, null); }
        /** {@code diagnostics}: validation findings as {@code {entryId, entryName, path, message}} ({@code path} inside the entry). */
        Rejected(int status, String message, com.fasterxml.jackson.databind.node.ArrayNode diagnostics) {
            super(message);
            this.status = status;
            this.diagnostics = diagnostics;
        }
        int status() { return status; }
        /** The validator's findings when a validation rejected the write, else null. */
        com.fasterxml.jackson.databind.node.ArrayNode diagnostics() { return diagnostics; }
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
     * Reads one category fresh from disk (task C1: its folder, converting an old single file first). The document holds the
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
    private static final java.time.format.DateTimeFormatter BACKUP_TIME =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'").withZone(java.time.ZoneOffset.UTC);

    /** One entry as stored: its object, its file relative to the catalog folder ({@code <category>/<stem>.json}) and revision. */
    record Entry(ObjectNode entry, String file, String revision) { }

    /**
     * The result of a save: the entry's id, its file and new revision (sha256 of the file), the backup of the replaced text
     * (relative to the catalog folder, or null) and the category after the write.
     */
    record Saved(String id, String file, String revision, String backup, Document document) { }

    /**
     * Task CE3: one entry of any category as its file holds it, with that file's revision (sha256 of its bytes): the revision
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
     * Task CE3 "Save": replaces an existing entry in place, in its own file (file name and id unchanged). {@code revision} is the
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
            for (String problem : TextTemplates.diagnostics(relative, saved)) LOG.warning("Catalog text warning: " + problem);
            byte[] bytes = entryText(old, saved);
            if (before.bytes().length - old.length + bytes.length > MAX_BYTES) throw new Rejected(413, tooLarge(category));
            if (java.util.Arrays.equals(bytes, old)) return new Saved(id, relative, revision, null, read(directory, category));
            Path backups = directory.resolve(BACKUP_FOLDER).resolve(category).resolve(stem);
            Path[] backup = new Path[1];
            replaceFile(read.path().resolve(stem + ".json"), revision, bytes, conflict, replaced -> {
                Files.createDirectories(backups);
                // Names are UTC times and sort by age: a name never precedes the newest existing backup.
                java.time.Instant time = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
                java.time.Instant newest = newestBackup(backups);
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
     * bytes. A save that renames an entry without a snapshot records the entry as it was before the save, as the old editor
     * did, so sheets still carrying the old name follow the rename. Other edits need none: linked rows keep their own baseline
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
    private static java.time.Instant newestBackup(Path backups) throws IOException {
        java.time.Instant newest = null;
        try (var files = Files.list(backups)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".json")) continue;
                try {
                    java.time.Instant time = java.time.Instant.from(BACKUP_TIME.parse(name.substring(0, name.length() - 5)));
                    if (newest == null || time.isAfter(newest)) newest = time;
                } catch (java.time.format.DateTimeParseException ignored) {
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
            list.sort(java.util.Comparator.comparing((Path path) -> path.getFileName().toString()).reversed());
            for (Path old : list.subList(Math.min(MAX_ENTRY_BACKUPS, list.size()), list.size())) Files.deleteIfExists(old);
        } catch (IOException e) {
            LOG.warning("Could not remove old catalog entry backups in " + backups + ": " + e.getMessage());
        }
    }

    /** The id Save as new derives from a name: lower case, accents dropped, every run of other characters one {@code -}. */
    static String idFromName(String name) {
        String plain = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        String slug = plain.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return slug.length() > 100 ? slug.substring(0, 100).replaceAll("-+$", "") : slug;
    }

    /**
     * Task CE3 "Save as new": creates a separate entry from {@code entry} under {@code name}, which is required (trimmed, at most
     * {@value #MAX_NAME} characters) and must be unique in the category ignoring case (409 otherwise). The new id (and file
     * name) is derived from the name ({@link #idFromName}) with the C1 file-name rules ({@link CatalogFolders#stem}): an empty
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
                taken.add(existing.path("id").asText("").toLowerCase(java.util.Locale.ROOT));
            }
            String base = entry.path("variantOf").asText("");
            if (!base.isBlank() && before.stemOf(base) == null)
                throw new Rejected(400, "A customized copy must name an existing " + category + " entry ID in variantOf.");
            Path folder = read.path();
            try (var files = Files.list(folder)) {
                for (Path existing : files.toList()) {
                    String fileName = existing.getFileName().toString();
                    if (fileName.endsWith(".json")) taken.add(fileName.substring(0, fileName.length() - 5).toLowerCase(java.util.Locale.ROOT));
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
            for (String problem : TextTemplates.diagnostics(relative, saved)) LOG.warning("Catalog text warning: " + problem);
            String linefeed = linefeed(before);
            byte[] bytes = CatalogFolders.entryBytes(saved, " ", linefeed);
            if (before.bytes().length + bytes.length > MAX_BYTES) throw new Rejected(413, tooLarge(category));
            ObjectNode header = before.headerFile() != null ? before.headerFile().deepCopy() : CatalogFolders.defaultHeader(category);
            com.fasterxml.jackson.databind.node.ArrayNode order = header.putArray(CatalogFolders.ORDER);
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

    /** Writes a backup of the bytes a catalog write is about to replace (task Q2). */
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
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
            } catch (java.nio.file.FileAlreadyExistsException e) {
                throw new Rejected(409, conflict);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Writes {@code bytes} to an existing file and forces its content and metadata to the storage device. */
    private static void writeSynced(Path file, byte[] bytes) throws IOException {
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(file,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    /** Writes a file durably (flushed temporary file, then an atomic move), replacing it when {@code replace}. */
    static void writeDurably(Path target, byte[] bytes, boolean replace) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName() + "-", ".tmp");
        try {
            writeSynced(temporary, bytes);
            if (replace) Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** The most Customize copies one conversion request may name. */
    static final int MAX_COPY_CONVERSIONS = 500;

    /** The result of {@link #convertCopies}: the category after the writes and the IDs of the copies converted and refused. */
    record CopyConversion(Document document, List<String> converted, List<String> refused) { }

    /** Suffix of the exact entry file bytes before the first conversion of that entry (written once, never replaced). */
    static final String ORIGINAL_BACKUP = ".v1-original.bak";
    /** Suffix of the cumulative record of the v1 automation of every conversion of that entry. */
    static final String COPIES_BACKUP = ".v1-copies.bak";

    /**
     * Task Q2: replaces the v1 automation of Customize-copy entries ({@code variantOf}) with the v2 automation the DM compendium
     * converted (the host has no v1 converter; {@code customized-copies.ts} converts each copy whole, as the catalog rewrite and
     * the browser's on-load conversion do). Only the named copies' {@code automation} changes, and only when the category still
     * has {@code revision}. A copy that no longer holds the v1 automation the conversion started from ({@code from}, compared as
     * JSON values: numbers by value, so {@code 2.0} equals {@code 2}) is refused alone and stays v1; when every named copy is
     * refused, nothing is written (409). The result is validated as every catalog write is (the new v2 blocks by the v2
     * validator).
     *
     * <p>Task C1: each copy is its own entry file, replaced atomically on its own (its bytes rechecked right before the move, so
     * an edit of that file since the read refuses that copy alone). Two backups beside each converted entry file, never read as
     * entries (not {@code *.json}): the exact bytes before its first conversion ({@code <stem>.json}{@value #ORIGINAL_BACKUP},
     * written once; rename it back to restore the copy), and the v1 automation of every conversion of it
     * ({@code <stem>.json}{@value #COPIES_BACKUP}, a cumulative JSON record that only grows). Both are flushed to disk before the
     * entry file is replaced, from the bytes actually replaced.
     */
    static CopyConversion convertCopies(Path directory, String category, String revision, JsonNode conversions) throws IOException {
        synchronized (CatalogFolders.LOCK) {
            requireCopyable(category);
            CatalogFolders.Read read = folder(directory, category);
            CatalogFolders.Assembled before = writable(category, read);
            if (!before.revision().equals(revision))
                throw new Rejected(409, "The " + category + " catalog changed since the conversion was prepared. Reload the compendium.");
            if (!conversions.isArray() || conversions.isEmpty() || conversions.size() > MAX_COPY_CONVERSIONS)
                throw new Rejected(400, "Name between 1 and " + MAX_COPY_CONVERSIONS + " customized copies to convert.");
            ObjectNode file = before.file().deepCopy();
            com.fasterxml.jackson.databind.node.ArrayNode entries = file.withArray("entries");
            java.util.TreeMap<Integer, ObjectNode> changed = new java.util.TreeMap<>();
            java.util.Map<Integer, ObjectNode> originals = new java.util.HashMap<>();
            java.util.Set<Integer> named = new java.util.HashSet<>();
            List<String> refused = new ArrayList<>();
            for (JsonNode conversion : conversions) {
                String id = conversion.path("id").asText("");
                int index = -1;
                for (int i = 0; i < entries.size() && index < 0; i++)
                    if (!id.isEmpty() && id.equals(entries.get(i).path("id").asText())) index = i;
                if (index < 0) throw new Rejected(400, "The " + category + " catalog has no entry \"" + id + "\" to convert.");
                if (!(entries.get(index) instanceof ObjectNode entry) || entry.path("variantOf").asText("").isBlank())
                    throw new Rejected(400, "Only customized copies (variantOf) are converted: \"" + id + "\" is a maintained entry. Edit "
                            + category + "/" + before.stems().get(index) + ".json directly.");
                if (!named.add(index)) throw new Rejected(400, "\"" + id + "\" is named more than once.");
                if (nestedAutomation(entry))
                    throw new Rejected(400, "\"" + id + "\" has nested automation sources; a customized copy converts only as a whole entry.");
                if (!(conversion.get("automation") instanceof ObjectNode automation) || !CatalogSources.isV2(automation))
                    throw new Rejected(400, "The converted automation of \"" + id + "\" must be a v2 block (with rules).");
                JsonNode current = entry.get("automation");
                if (current == null || !current.isObject() || CatalogSources.isV2(current) || !sameJson(current, conversion.get("from"))) {
                    refused.add(id);
                    continue;
                }
                originals.put(index, MAPPER.createObjectNode().put("id", id).put("name", entry.path("name").asText())
                        .put("variantOf", entry.path("variantOf").asText()).put("revision", revision).set("automation", current.deepCopy()));
                ObjectNode replaced = entry.deepCopy();
                replaced.set("automation", automation.deepCopy());
                entries.set(index, replaced);
                changed.put(index, replaced);
            }
            if (changed.isEmpty())
                throw new Rejected(409, "The " + category + " catalog: " + String.join(", ", refused) + " changed since the conversion was prepared. Reload the compendium.");
            validate(file, category);
            // Every backup record must be readable before the first entry file is replaced.
            for (var change : changed.entrySet()) {
                String entryName = before.stems().get(change.getKey()) + ".json";
                copiesRecord(read.path().resolve(entryName + COPIES_BACKUP), category + "/" + entryName, MAPPER.createArrayNode());
            }
            List<String> converted = new ArrayList<>();
            List<String> kept = new ArrayList<>();
            for (var change : changed.entrySet()) {
                String stem = before.stems().get(change.getKey());
                String entryName = stem + ".json";
                byte[] old = before.entries().get(stem);
                String id = change.getValue().path("id").asText();
                byte[] bytes = entryText(old, change.getValue());
                if (bytes.length - old.length + before.bytes().length > MAX_BYTES) throw new Rejected(413, tooLarge(category));
                Path target = read.path().resolve(entryName);
                Path original = target.resolveSibling(entryName + ORIGINAL_BACKUP);
                Path copies = target.resolveSibling(entryName + COPIES_BACKUP);
                com.fasterxml.jackson.databind.node.ArrayNode record = MAPPER.createArrayNode().add(originals.get(change.getKey()));
                try {
                    replaceFile(target, CampaignStore.sha256(old), bytes, category + "/" + entryName + " changed while the conversion was being saved.",
                            replacedBytes -> {
                                if (!Files.exists(original)) writeDurably(original, replacedBytes, false);
                                writeDurably(copies, copiesRecord(copies, category + "/" + entryName, record), true);
                            });
                    converted.add(id);
                } catch (Rejected e) {
                    // This entry file changed since the read: it alone stays v1; the copies already written stay converted.
                    if (e.status() != 409) throw e;
                    kept.add(id);
                }
            }
            refused.addAll(kept);
            if (converted.isEmpty())
                throw new Rejected(409, "The " + category + " catalog: " + String.join(", ", refused) + " changed since the conversion was prepared. Reload the compendium.");
            LOG.info("Converted " + converted.size() + " customized cop" + (converted.size() == 1 ? "y" : "ies") + " in the " + category
                    + " catalog to automation v2; the v1 copies are kept beside each entry file (" + ORIGINAL_BACKUP + ", " + COPIES_BACKUP + ")."
                    + (refused.isEmpty() ? "" : " Changed since prepared, left v1: " + String.join(", ", refused) + "."));
            return new CopyConversion(read(directory, category), converted, refused);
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

    /**
     * The cumulative v1-copies record with {@code added} appended (each copy's v1 automation once). An unreadable existing record
     * fails the conversion instead of being replaced, so no recorded v1 copy is ever lost.
     */
    private static byte[] copiesRecord(Path path, String name, com.fasterxml.jackson.databind.node.ArrayNode added) throws IOException {
        ObjectNode record;
        if (Files.exists(path)) {
            JsonNode existing;
            try {
                existing = MAPPER.readTree(Files.readAllBytes(path));
            } catch (JsonProcessingException e) {
                existing = null;
            }
            if (!(existing instanceof ObjectNode object) || !object.path("copies").isArray())
                throw new Rejected(409, path.getFileName() + " is not a readable v1-copies record. Move it aside, then reload the compendium.");
            record = object;
        } else {
            record = MAPPER.createObjectNode().put("format", "dmmap-daggerheart-v1-copies").put("file", name)
                    .put("note", "Task Q2: the v1 automation of the customized copy " + name
                            + " each time it was converted to v2. To restore it, put its automation back into the entry file.");
            record.putArray("copies");
        }
        com.fasterxml.jackson.databind.node.ArrayNode list = (com.fasterxml.jackson.databind.node.ArrayNode) record.get("copies");
        for (JsonNode copy : added) {
            boolean known = false;
            for (JsonNode existing : list)
                known |= existing.path("id").equals(copy.path("id")) && sameJson(existing.path("automation"), copy.path("automation"));
            if (!known) list.add(copy);
        }
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(record);
    }

    /** JSON value equality: objects by key set and values, arrays in order, numbers by numeric value (2.0 == 2 == 2e0). */
    static boolean sameJson(JsonNode a, JsonNode b) {
        if (a == null || b == null) return a == b;
        if (a.isNumber() && b.isNumber()) return a.decimalValue().compareTo(b.decimalValue()) == 0;
        if (a.isObject() && b.isObject()) {
            if (a.size() != b.size()) return false;
            var fields = a.fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (!b.has(field) || !sameJson(a.get(field), b.get(field))) return false;
            }
            return true;
        }
        if (a.isArray() && b.isArray()) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) if (!sameJson(a.get(i), b.get(i))) return false;
            return true;
        }
        return a.getNodeType() == b.getNodeType() && a.equals(b);
    }

    private static boolean nestedAutomation(JsonNode entry) {
        for (String list : List.of("features", "spells"))
            for (JsonNode child : entry.path(list))
                if (child.has("automation") || nestedAutomation(child)) return true;
        return false;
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
     * Validates one catalog file. The v1 checks run first and are unchanged for version-1 envelopes. Then automation
     * v2 validation follows the TypeScript mixed loader: in a version-1 envelope only the explicit v2 sources
     * ({@code automation.rules}) are validated, so v1 envelopes and v1 sources keep exactly the old host checks; a
     * version-2 envelope is validated in full and may not contain v1 sources. With the file's {@code bytes}, duplicate
     * JSON keys are rejected where that validation applies. The host still interprets only v1 automation.
     */
    static void validate(ObjectNode file, String category, byte[] bytes) {
        String name = category + ".json";
        JsonNode version = file.path("version");
        boolean v2 = version.isNumber() && version.doubleValue() == 2;
        // A version-1 envelope keeps the historical lenient check (asInt), so existing files keep loading.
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
                com.fasterxml.jackson.databind.node.ArrayNode details = MAPPER.createArrayNode();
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
            com.fasterxml.jackson.databind.node.ArrayNode details = MAPPER.createArrayNode();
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
                } else {
                    text(entry, "", "parent"); oneOf(entry, "", "stage", "foundation", "specialization", "mastery");
                }
            }
            default -> { }
        }
        validateTree(entry, "", 0);
    }

    /** {@code path} is "" for the entry itself, otherwise a dot-prefixed field path such as ".automation.actions[]". */
    private static void validateTree(JsonNode node, String path, int depth) {
        if (depth > 40) throw new Rejected(400, "Automation nesting is too deep at " + path.substring(1) + ".");
        if (node.isObject()) {
            boolean namedMap = path.matches(".*\\.(cost|extraBenefitCost|usesOverrides|diceByLevel|diceByFeature|maxByLevel|traitBonusByFeature|maxBenefitsByFeature|actionBenefits)$");
            boolean ruleFields = !namedMap && (depth == 0 || path.contains(".automation")
                    || path.endsWith(".features[]") || path.endsWith(".spells[]"));
            String where = path.isEmpty() ? "" : path.substring(1) + ".";
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String key = field.getKey();
                JsonNode value = field.getValue();
                if ("_editorOriginal".equals(key)) continue;
                if (List.of("__proto__", "prototype", "constructor").contains(key))
                    throw new Rejected(400, where + key + " uses a reserved field name.");
                if (ruleFields && "automation".equals(key) && !value.isObject())
                    throw new Rejected(400, where + "automation must be a group.");
                // v2 sources are checked by the automation v2 validator, not by the v1 field rules below.
                if ("automation".equals(key) && SOURCE_PATH.matcher(path).matches() && CatalogSources.isV2(value)) continue;
                if (ruleFields && "tokenLightSettings".equals(key)) {
                    try {
                        ActorEquipmentLights.validateSettings(value);
                    } catch (IllegalArgumentException ex) {
                        throw new Rejected(400, (path.isEmpty() ? "" : path.substring(1) + ": ") + ex.getMessage());
                    }
                }
                if (ruleFields && List.of("actions", "steps", "modifiers", "resources", "rollOptions", "rollTriggers", "features", "spells",
                        "mitigation", "stances", "beastforms", "manual", "domains", "grantsFeatures").contains(key)
                        && !("features".equals(key) && path.endsWith(".hybrid")) && !value.isArray())
                    throw new Rejected(400, where + key + " must be a list.");
                if (ruleFields && List.of("actions", "rollOptions", "rollTriggers", "resources").contains(key) && value.isArray())
                    for (JsonNode child : value) {
                        if (!child.isObject()) throw new Rejected(400, where + key + " items must be groups.");
                        text(child, where + key + "[].", "id"); text(child, where + key + "[].", "label");
                    }
                if (ruleFields && "op".equals(key)) oneOf(node, where, "op", "clear", "gain", "mark", "effect");
                if (ruleFields && "uses".equals(key) && !"source".equals(value.asText())) {
                    object(node, where, key); integer(value, where + "uses.", "max", 1, 1000);
                    oneOf(value, where + "uses.", "per", "shortRest", "longRest", "rest", "scene", "session");
                }
                validateTree(value, path + "." + key, depth + 1);
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) validateTree(child, path + "[]", depth + 1);
        }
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
