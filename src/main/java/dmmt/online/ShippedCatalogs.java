package dmmt.online;

import dmmt.online.text.TextCatalog;
import dmmt.service.JsonMappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.service.AppSettings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * How the shipped catalogs reach the catalog folder the host reads, without an app update ever replacing an entry the
 * DM saved.
 *
 * <p>An app image ships the maintained catalogs as {@value #SHIPPED_FOLDER} beside the settings file (read-only for the app;
 * an update replaces it). The host reads and writes {@value #DEFAULT_FOLDER} there (the working folder), which no package
 * contains, so extracting a new version over an old one never touches it. When the Daggerheart folder setting is empty and the
 * shipped folder exists, the first use in each run brings the working folder up to the shipped version ({@link #update}), file
 * by file, as a three-way comparison against the shipped version last applied (recorded in {@value #MANIFEST}):
 * <ul>
 *   <li>a shipped file the working folder lacks is copied (first start: every file), unless it was shipped before (the DM
 *       deleted it) or a different entry file already uses its id;</li>
 *   <li>a working file still identical to the last shipped version takes the new shipped version;</li>
 *   <li>a working file that differs from the last shipped version (saved by the DM, a Customize copy target, a direct edit,
 *       or of unknown origin because no manifest exists yet) is kept and reported in the log and in {@value #REPORT};</li>
 *   <li>{@code _category.json} takes the new shipped order followed by the working folder's own extra entries, and keeps the
 *       DM's envelope fields when they were changed.</li>
 *   <li>the shared texts file {@code texts.json} at the root follows the entry file rules.</li>
 * </ul>
 * Entries that are no longer shipped stay in the working folder. When the setting names a folder, that folder is used as it is
 * (the DM maintains it). A working folder that cannot be created (read-only installation) falls back to reading the shipped
 * folder; saves then fail with the "folder is writable" error.
 */
public final class ShippedCatalogs {
    public static final String DEFAULT_FOLDER = "dmmap-daggerheart";
    public static final String SHIPPED_FOLDER = "dmmap-daggerheart-shipped";
    /** In the working folder: the shipped version last applied (file hashes, headers and the shipped folder's listing stamp). */
    static final String MANIFEST = ".shipped-manifest";
    /** In the working folder: the files the last update kept because they differ from the shipped version. */
    static final String REPORT = ".shipped-update-report.txt";
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final Logger LOG = Logger.getLogger(ShippedCatalogs.class.getName());
    private static final Set<Path> UPDATED = new HashSet<>();

    private ShippedCatalogs() { }

    /** What an update did, as catalog-relative paths ({@code <category>/<file>.json}); {@code kept} entries carry the reason. */
    public record Report(List<String> added, List<String> updated, List<String> kept) {
        static Report none() { return new Report(List.of(), List.of(), List.of()); }
    }

    /** Hears how far an update is: {@code done} of {@code total} shipped files compared (called on the updating thread). */
    @FunctionalInterface
    public interface Listener {
        Listener NONE = (done, total) -> { };

        void progress(int done, int total);
    }

    /**
     * The catalog folder the host uses for the configured setting: the configured folder, or (setting empty) the working
     * folder beside the settings file, updated from the shipped folder once per run when one is installed.
     */
    public static Path compendiumFolder(Path settingsFile, String configured) {
        return compendiumFolder(settingsFile, configured, Listener.NONE);
    }

    /**
     * {@link #compendiumFolder(Path, String)} reporting the once-per-run update to {@code listener}; a later call in the same
     * run returns at once. Hosting calls it off the JavaFX thread first, so the first start of a fresh install shows progress.
     */
    public static Path compendiumFolder(Path settingsFile, String configured, Listener listener) {
        Path working = AppSettings.resolveConfiguredFolder(settingsFile, configured, DEFAULT_FOLDER);
        if (configured != null && !configured.isBlank()) return working;
        Path shipped = AppSettings.resolveConfiguredFolder(settingsFile, "", SHIPPED_FOLDER);
        if (!Files.isDirectory(shipped)) return working;
        updateOnce(shipped, working, listener);
        return Files.isDirectory(working) ? working : shipped;
    }

    private static void updateOnce(Path shipped, Path working, Listener listener) {
        synchronized (UPDATED) {
            if (!UPDATED.add(working)) return;
            try {
                Report report = update(shipped, working, listener);
                if (!report.added().isEmpty() || !report.updated().isEmpty())
                    LOG.info("Catalog update from " + shipped.getFileName() + ": " + report.added().size() + " new and "
                            + report.updated().size() + " updated files in " + working + ".");
            } catch (IOException | RuntimeException e) {
                LOG.warning("Could not update the catalog folder " + working + " from " + shipped + ": " + e
                        + (Files.isDirectory(working) ? "" : ". The shipped catalogs are read instead; saving entries needs a writable folder."));
            }
        }
    }

    /** Brings {@code working} up to the shipped catalogs in {@code shipped}; see the class comment. Nothing to do: an empty report. */
    static Report update(Path shipped, Path working) throws IOException {
        return update(shipped, working, Listener.NONE);
    }

    static Report update(Path shipped, Path working, Listener listener) throws IOException {
        synchronized (CatalogFolders.LOCK) {
            Map<String, Path> files = shippedFiles(shipped);
            String stamp = stamp(files);
            ObjectNode manifest = readManifest(working);
            if (stamp.equals(manifest.path("stamp").asText(null)) && Files.isDirectory(working)) return Report.none();
            Progress progress = new Progress(manifest.path("files"), listener, files.size());
            progress.report();
            JsonNode baseHeaders = manifest.path("headers");
            ObjectNode nextHeaders = MAPPER.createObjectNode();
            Files.createDirectories(working);
            Set<String> categories = new LinkedHashSet<>();
            for (String relative : files.keySet()) if (relative.indexOf('/') > 0) categories.add(relative.substring(0, relative.indexOf('/')));
            // The shared texts file at the root updates by the same rules as an entry file.
            Path shippedTexts = files.get(TextCatalog.FILE);
            if (shippedTexts != null) {
                updateTextsFile(shippedTexts, working, progress);
                progress.step();
            }
            for (String category : categories)
                updateCategory(category, files, shipped, working, baseHeaders.get(category), nextHeaders, progress);
            writeManifestAndReport(shipped, working, stamp, progress, nextHeaders);
            return new Report(List.copyOf(progress.added), List.copyOf(progress.updated), List.copyOf(progress.kept));
        }
    }

    /** What an update collects: the manifest's last shipped hashes, the next hashes and the report lists. */
    private static final class Progress {
        final JsonNode base;
        final ObjectNode nextFiles = MAPPER.createObjectNode();
        final List<String> added = new ArrayList<>();
        final List<String> updated = new ArrayList<>();
        final List<String> kept = new ArrayList<>();
        private final Listener listener;
        private final int total;
        private int done;

        Progress(JsonNode base, Listener listener, int total) {
            this.base = base;
            this.listener = listener;
            this.total = total;
        }

        /** Counts one shipped file as compared. */
        void step() {
            done++;
            report();
        }

        void report() {
            listener.progress(Math.min(done, total), total);
        }
    }

    private static void updateTextsFile(Path shippedTexts, Path working, Progress progress) throws IOException {
        String relative = TextCatalog.FILE;
        byte[] bytes = Files.readAllBytes(shippedTexts);
        String hash = CampaignStore.sha256(bytes);
        Path target = working.resolve(relative);
        String conflict = relative + " changed while the catalogs were being updated.";
        if (!Files.exists(target)) {
            if (progress.base.has(relative)) progress.nextFiles.put(relative, hash);
            else {
                CatalogFiles.createFile(target, bytes, conflict);
                progress.nextFiles.put(relative, hash);
                progress.added.add(relative);
            }
        } else {
            updateExistingFile(target, relative, bytes, hash, conflict, progress);
        }
    }

    /** Updates one category folder's entry files and its {@code _category.json}. */
    private static void updateCategory(String category, Map<String, Path> files, Path shipped, Path working,
                                       JsonNode baseHeader, ObjectNode nextHeaders, Progress progress) throws IOException {
        Path folder = working.resolve(category);
        if (!Files.isDirectory(folder) && Files.isRegularFile(working.resolve(category + ".json"))) {
            String reason = CatalogFolders.convertLegacy(working, category);
            if (reason != null) {
                progress.kept.add(category + ".json: not updated, it could not be converted to a folder (" + reason + ")");
                return;
            }
        }
        Files.createDirectories(folder);
        Set<String> ids = null;
        for (var file : files.entrySet()) {
            String relative = file.getKey();
            if (!relative.startsWith(category + "/") || relative.endsWith("/" + CatalogFolders.CATEGORY_FILE)) continue;
            progress.step();
            byte[] bytes = Files.readAllBytes(file.getValue());
            String hash = CampaignStore.sha256(bytes);
            Path target = working.resolve(relative);
            String conflict = relative + " changed while the catalogs were being updated.";
            if (!Files.exists(target)) {
                if (progress.base.has(relative)) {
                    progress.nextFiles.put(relative, hash);
                    continue;
                }
                if (ids == null) ids = ids(folder);
                String id = idOf(bytes);
                if (id != null && ids.contains(id)) {
                    progress.kept.add(relative + ": not added, another entry file in " + category + " already uses its id \"" + id + "\"");
                    continue;
                }
                CatalogFiles.createFile(target, bytes, conflict);
                if (id != null) ids.add(id);
                progress.nextFiles.put(relative, hash);
                progress.added.add(relative);
                continue;
            }
            updateExistingFile(target, relative, bytes, hash, conflict, progress);
        }
        Path header = shipped.resolve(category).resolve(CatalogFolders.CATEGORY_FILE);
        if (!files.containsKey(category + "/" + CatalogFolders.CATEGORY_FILE)) return;
        progress.step();
        if (Files.isRegularFile(header))
            header(category, Files.readAllBytes(header), folder, baseHeader, nextHeaders, progress.updated, progress.kept);
    }

    /**
     * A working file that exists: it takes the shipped version when it is still the last shipped one, and is kept (and
     * reported) when it differs from it.
     */
    private static void updateExistingFile(Path target, String relative, byte[] bytes, String hash, String conflict,
                                           Progress progress) throws IOException {
        String current = CampaignStore.sha256(Files.readAllBytes(target));
        if (current.equals(hash)) progress.nextFiles.put(relative, hash);
        else if (current.equals(progress.base.path(relative).asText(null))) {
            CatalogFiles.replaceFile(target, current, bytes, conflict, null);
            progress.nextFiles.put(relative, hash);
            progress.updated.add(relative);
        } else {
            progress.kept.add(relative + ": kept your version, it differs from the shipped one");
            if (progress.base.has(relative)) progress.nextFiles.set(relative, progress.base.get(relative));
        }
    }

    /** Records the applied shipped version in {@value #MANIFEST} and lists the kept files in {@value #REPORT}. */
    private static void writeManifestAndReport(Path shipped, Path working, String stamp, Progress progress,
                                               ObjectNode nextHeaders) throws IOException {
        ObjectNode next = MAPPER.createObjectNode().put("format", "dmmap-daggerheart-shipped").put("stamp", stamp)
                .put("note", "The shipped catalog version last applied to this folder (task CE3). Delete it only to treat every "
                        + "differing entry as your own on the next update.");
        next.set("files", progress.nextFiles);
        next.set("headers", nextHeaders);
        CatalogFiles.writeDurably(working.resolve(MANIFEST), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(next),
                Files.exists(working.resolve(MANIFEST)));
        Path report = working.resolve(REPORT);
        List<String> kept = progress.kept;
        if (kept.isEmpty()) Files.deleteIfExists(report);
        else {
            String text = "The app update kept these catalog files because they differ from the shipped version (your saved "
                    + "entries, Customize copies or direct edits). To take a shipped version instead, copy the file from "
                    + shipped + " over yours.\r\n\r\n" + String.join("\r\n", kept) + "\r\n";
            CatalogFiles.writeDurably(report, text.getBytes(StandardCharsets.UTF_8), Files.exists(report));
            LOG.warning("Catalog update kept " + kept.size() + " file" + (kept.size() == 1 ? "" : "s") + " that differ from the shipped "
                    + "version (listed in " + report + "): " + String.join("; ", kept.subList(0, Math.min(10, kept.size())))
                    + (kept.size() > 10 ? "; ..." : ""));
        }
    }

    /**
     * Updates one category's {@code _category.json}: the new shipped order followed by the working folder's own extra entries;
     * the shipped envelope fields unless the DM changed them since the last shipped version (then theirs are kept).
     */
    private static void header(String category, byte[] shippedBytes, Path folder, JsonNode baseHeader, ObjectNode nextHeaders,
                               List<String> updated, List<String> kept) throws IOException {
        String relative = category + "/" + CatalogFolders.CATEGORY_FILE;
        Path target = folder.resolve(CatalogFolders.CATEGORY_FILE);
        JsonNode parsed = MAPPER.readTree(shippedBytes);
        if (!(parsed instanceof ObjectNode shippedHeader)) return;
        nextHeaders.set(category, shippedHeader);
        if (!Files.exists(target)) {
            CatalogFiles.createFile(target, shippedBytes, relative + " changed while the catalogs were being updated.");
            updated.add(relative);
            return;
        }
        byte[] currentBytes = Files.readAllBytes(target);
        if (Arrays.equals(currentBytes, shippedBytes)) return;
        JsonNode current;
        try {
            current = MAPPER.readTree(currentBytes);
        } catch (IOException e) {
            current = null;
        }
        if (!(current instanceof ObjectNode currentHeader)) {
            kept.add(relative + ": kept your version, it is not a JSON object");
            return;
        }
        byte[] result;
        if (currentHeader.equals(baseHeader)) result = shippedBytes;
        else {
            ObjectNode fields = withoutOrder(currentHeader);
            boolean ownFields = baseHeader == null || !fields.equals(withoutOrder(baseHeader));
            ObjectNode merged = ownFields ? fields : withoutOrder(shippedHeader);
            if (ownFields && !fields.equals(withoutOrder(shippedHeader)))
                kept.add(relative + ": kept your envelope fields (label and others), they differ from the shipped ones");
            LinkedHashSet<String> order = new LinkedHashSet<>();
            for (JsonNode stem : shippedHeader.path(CatalogFolders.ORDER)) if (stem.isTextual()) order.add(stem.asText());
            for (JsonNode stem : currentHeader.path(CatalogFolders.ORDER)) if (stem.isTextual()) order.add(stem.asText());
            ArrayNode list = merged.putArray(CatalogFolders.ORDER);
            order.forEach(list::add);
            String text = new String(currentBytes, StandardCharsets.UTF_8);
            result = CatalogFolders.entryBytes(merged, " ", text.contains("\r\n") ? "\r\n" : "\n");
        }
        if (Arrays.equals(result, currentBytes)) return;
        CatalogFiles.replaceFile(target, CampaignStore.sha256(currentBytes), result, relative + " changed while the catalogs were being updated.", null);
        updated.add(relative);
    }

    private static ObjectNode withoutOrder(JsonNode header) {
        ObjectNode copy = (ObjectNode) header.deepCopy();
        copy.remove(CatalogFolders.ORDER);
        return copy;
    }

    /**
     * The shipped catalog files ({@code <category>/<file>.json}, entry files and {@code _category.json}, and the root
     * {@code texts.json}) by relative path.
     */
    private static Map<String, Path> shippedFiles(Path shipped) throws IOException {
        Map<String, Path> files = new TreeMap<>();
        if (Files.isRegularFile(shipped.resolve(TextCatalog.FILE))) files.put(TextCatalog.FILE, shipped.resolve(TextCatalog.FILE));
        try (DirectoryStream<Path> categories = Files.newDirectoryStream(shipped)) {
            for (Path folder : categories) {
                String category = folder.getFileName().toString();
                if (!CatalogFolders.isCategoryFolder(shipped, category)) continue;
                try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
                    for (Path file : entries) {
                        String name = file.getFileName().toString();
                        if (Files.isRegularFile(file) && (CatalogFolders.CATEGORY_FILE.equals(name) || CatalogFolders.isEntryFile(name)))
                            files.put(category + "/" + name, file);
                    }
                }
            }
        }
        return files;
    }

    /** A cheap fingerprint of the shipped folder (names, sizes, times): an unchanged installation skips the comparison. */
    private static String stamp(Map<String, Path> files) throws IOException {
        StringBuilder text = new StringBuilder();
        for (var file : files.entrySet()) {
            BasicFileAttributes attributes = Files.readAttributes(file.getValue(), BasicFileAttributes.class);
            text.append(file.getKey()).append('\t').append(attributes.size()).append('\t')
                    .append(attributes.lastModifiedTime().toMillis()).append('\n');
        }
        return CampaignStore.sha256(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static ObjectNode readManifest(Path working) {
        Path file = working.resolve(MANIFEST);
        try {
            if (Files.isRegularFile(file) && MAPPER.readTree(Files.readAllBytes(file)) instanceof ObjectNode manifest) return manifest;
        } catch (IOException e) {
            LOG.warning("Ignoring the unreadable " + file + "; differing catalog files are kept as your own: " + e.getMessage());
        }
        return MAPPER.createObjectNode();
    }

    private static Set<String> ids(Path folder) throws IOException {
        Set<String> ids = new HashSet<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
            for (Path file : stream) {
                String name = file.getFileName().toString();
                if (Files.isRegularFile(file) && CatalogFolders.isEntryFile(name)) {
                    String id = idOf(Files.readAllBytes(file));
                    if (id != null) ids.add(id);
                }
            }
        }
        return ids;
    }

    private static String idOf(byte[] bytes) {
        try {
            JsonNode id = MAPPER.readTree(bytes).path("id");
            return id.isTextual() ? id.asText() : null;
        } catch (IOException e) {
            return null;
        }
    }
}
