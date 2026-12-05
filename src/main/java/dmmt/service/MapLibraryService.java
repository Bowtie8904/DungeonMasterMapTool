package dmmt.service;

import dmmt.log.Log;
import dmmt.model.DmProject;
import dmmt.model.MapTags;
import lombok.Getter;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The map library is a folder tree on disk. Every map is a "package" directory holding exactly one
 * {@code .dmmap} file plus its assets; every other directory is a user folder used for grouping.
 * Loose {@code .dmmap} files (older saves) are listed too and converted to packages when touched.
 */
public class MapLibraryService {
    private static final Log LOG = Log.of(MapLibraryService.class);
    public static final String EXTENSION = ".dmmap";

    private static final Pattern COPY_SUFFIX = Pattern.compile("^(.*) \\(Copy(?: \\d+)?\\)$");
    private static final Set<String> ASSET_FOLDERS = Set.of("assets", "imports");
    private static final Set<String> RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    @Getter
    private final Path root;
    private final ProjectService projectService;
    private MultiLevelService multiLevels;
    private MapTagService tags;

    public enum Kind { FOLDER, MAP }

    /** API identity; path is the current project file or multilevel manifest, never a caller-supplied path. */
    public record ApiMap(String id, Path path, String name, boolean multilevel) {
    }

    /** Lists only library maps, assigning and persisting legacy identities on first indexing. */
    public synchronized List<ApiMap> listApiMaps() throws IOException {
        List<ApiMap> result = new ArrayList<>();
        indexApiMaps(scan(), result);
        Set<String> identities = new HashSet<>();
        for (ApiMap map : result) {
            if (!identities.add(map.id().toLowerCase(Locale.ROOT))) {
                throw new IOException("Duplicate map UUID in the library: " + map.id());
            }
        }
        return List.copyOf(result);
    }

    private void indexApiMaps(Entry entry, List<ApiMap> result) throws IOException {
        if (entry.isMap()) {
            Path file = entry.mapFile().toAbsolutePath().normalize();
            if (file.toRealPath().startsWith(root.toRealPath())) {
                result.add(new ApiMap(projectService.ensureId(file), file, entry.name(), entry.isMultiLevel()));
            }
        } else {
            for (Entry child : entry.children()) {
                indexApiMaps(child, result);
            }
        }
    }

    /** Resolves a canonical UUID against a fresh library scan; duplicate identities fail indexing explicitly. */
    public Optional<ApiMap> resolveApiMap(String id) throws IOException {
        if (!ProjectService.isValidId(id)) {
            return Optional.empty();
        }
        List<ApiMap> matches = listApiMaps().stream().filter(map -> map.id().equalsIgnoreCase(id)).toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }

    /** Finds a library file for URL copying; arbitrary files and individual multilevel levels are rejected. */
    public Optional<ApiMap> findApiMap(Path mapFile) throws IOException {
        if (mapFile == null) {
            return Optional.empty();
        }
        Path file = mapFile.toAbsolutePath().normalize();
        if (!file.startsWith(root)) {
            return Optional.empty();
        }
        return listApiMaps().stream().filter(map -> map.path().equals(file)).findFirst();
    }

    /**
     * @param path    folder directory, map package directory, or loose map file
     * @param mapFile the {@code .dmmap} file for maps, {@code null} for folders
     * @param tags    the map's tags (for multilevel maps the union of the levels' tags); empty for folders
     */
    public record Entry(Kind kind, String name, Path path, Path mapFile, List<Entry> children, List<String> tags) {
        public Entry {
            tags = List.copyOf(MapTags.normalize(tags));
        }

        public Entry(Kind kind, String name, Path path, Path mapFile, List<Entry> children) {
            this(kind, name, path, mapFile, children, List.of());
        }

        public boolean isFolder() {
            return kind == Kind.FOLDER;
        }

        public boolean isMap() {
            return kind == Kind.MAP;
        }

        /** A multilevel map ({@code .dmlevels} package). */
        public boolean isMultiLevel() {
            return kind == Kind.MAP && MultiLevelService.isMultiLevelFile(mapFile);
        }

        /** The folder this entry lives in (for the library root: the root itself). */
        public Path containingFolder() {
            return path.getParent();
        }
    }

    /** Old map file -> new map file for every map whose location changed. */
    public record Result(Map<Path, Path> movedMaps, Path createdMap) {
        static Result moved(Map<Path, Path> moved) {
            return new Result(moved, null);
        }

        static Result none() {
            return new Result(Map.of(), null);
        }
    }

    public MapLibraryService(Path root, ProjectService projectService) {
        this.root = root.toAbsolutePath().normalize();
        this.projectService = projectService;
    }

    public synchronized MultiLevelService multiLevels() {
        if (multiLevels == null) {
            multiLevels = new MultiLevelService(this, projectService, new Dd2vttImportService());
        }
        return multiLevels;
    }

    public synchronized MapTagService tags() {
        if (tags == null) {
            tags = new MapTagService(this, projectService);
        }
        return tags;
    }

    public byte[] loadOrCreateThumbnail(Path mapFile) throws IOException {
        if (MultiLevelService.isMultiLevelFile(mapFile)) {
            return multiLevels().loadOrCreateThumbnail(mapFile);
        }
        return projectService.loadOrCreateThumbnail(mapFile);
    }

    // ---- Scanning ----

    public Entry scan() throws IOException {
        Files.createDirectories(root);
        return new Entry(Kind.FOLDER, "Library", root, null, scanChildren(root, true));
    }

    /** Metadata-only remote browsing: bounded traversal, no tag parsing, directory creation or map writes. */
    public Entry scanRemote() throws IOException {
        var budget = new ScanBudget();
        return new Entry(Kind.FOLDER, "Library", root, null,
                scanChildren(root, true, new HashSet<>(), budget, 0));
    }

    private static final class ScanBudget {
        private int inspected, entries = 1;

        void inspect() throws IOException {
            if (++inspected > 65536) throw new IOException("Host map library exceeds the 65536-entry scan limit.");
        }

        void entry() throws IOException {
            if (++entries > 1024) throw new IOException("Host map library exceeds the 1024-item catalog limit.");
        }
    }

    /** Folders only (for the location picker). */
    public Entry scanFolders() throws IOException {
        Files.createDirectories(root);
        return new Entry(Kind.FOLDER, "Library", root, null, scanChildren(root, false));
    }

    private List<Entry> scanChildren(Path dir, boolean includeMaps) throws IOException {
        return scanChildren(dir, includeMaps, new HashSet<>());
    }

    private List<Entry> scanChildren(Path dir, boolean includeMaps, Set<Path> visited) throws IOException {
        return scanChildren(dir, includeMaps, visited, null, 0);
    }

    private List<Entry> scanChildren(Path dir, boolean includeMaps, Set<Path> visited, ScanBudget budget,
                                     int depth) throws IOException {
        if (budget != null && depth > 24) throw new IOException("Host map library exceeds the 24-folder depth limit.");
        Path real = dir.toRealPath();
        if (!real.startsWith(root.toRealPath()) || !visited.add(real)) {
            return List.of();
        }
        List<Entry> folders = new ArrayList<>();
        List<Entry> maps = new ArrayList<>();
        boolean hasLooseMaps;
        try (DirectoryStream<Path> list = Files.newDirectoryStream(dir)) {
            hasLooseMaps = false;
            for (Path child : list) {
                if (budget != null) budget.inspect();
                if (isMapFile(child)) {
                    hasLooseMaps = true;
                    break;
                }
            }
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                if (budget != null) budget.inspect();
                if (Files.isSymbolicLink(child) || !child.toRealPath().startsWith(root.toRealPath())) {
                    continue;
                }
                String fileName = child.getFileName().toString();
                if (fileName.startsWith(".")) {
                    continue;
                }
                if (Files.isDirectory(child)) {
                    // Asset folders next to loose map files belong to those maps, not to the library structure.
                    if (hasLooseMaps && ASSET_FOLDERS.contains(fileName.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    Path multiLevel = budget == null ? MultiLevelService.findManifest(child) : findRemoteManifest(child, budget);
                    Path packagedMap = multiLevel != null ? multiLevel : findPackagedMap(child, budget);
                    if (packagedMap != null) {
                        if (includeMaps) {
                            if (budget != null) budget.entry();
                            maps.add(new Entry(Kind.MAP, fileName, child, packagedMap, List.of(),
                                    budget == null ? tags().readTagsForScan(packagedMap) : List.of()));
                        }
                    } else {
                        if (budget != null) budget.entry();
                        folders.add(new Entry(Kind.FOLDER, fileName, child, null,
                                scanChildren(child, includeMaps, visited, budget, depth + 1)));
                    }
                } else if (isMapFile(child) && includeMaps) {
                    if (budget != null) budget.entry();
                    maps.add(new Entry(Kind.MAP, stripExtension(fileName), child, child, List.of(),
                            budget == null ? tags().readTagsForScan(child) : List.of()));
                }
            }
        }
        Comparator<Entry> byName = Comparator.comparing(e -> e.name().toLowerCase(Locale.ROOT));
        folders.sort(byName);
        maps.sort(byName);
        List<Entry> all = new ArrayList<>(folders);
        if (includeMaps) {
            all.addAll(maps);
        }
        return all;
    }

    private static Path findRemoteManifest(Path dir, ScanBudget budget) throws IOException {
        Path found = null;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                budget.inspect();
                if (!Files.isSymbolicLink(child) && Files.isRegularFile(child) && MultiLevelService.isMultiLevelFile(child)) {
                    if (found != null) return null;
                    found = child;
                }
            }
        }
        return found;
    }

    /**
     * A directory is a map package if it directly contains exactly one {@code .dmmap} file and none of its
     * subdirectories contain maps (those would make it a user folder that happens to hold a loose map).
     */
    private Path findPackagedMap(Path dir, ScanBudget budget) throws IOException {
        Path found = null;
        List<Path> subdirectories = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                if (budget != null) {
                    budget.inspect();
                    if (Files.isSymbolicLink(child)) continue;
                }
                if (isMapFile(child)) {
                    if (found != null) {
                        return null;
                    }
                    found = child;
                } else if (Files.isDirectory(child)) {
                    subdirectories.add(child);
                }
            }
        }
        if (found == null) {
            return null;
        }
        for (Path sub : subdirectories) {
            try (Stream<Path> walk = Files.walk(sub, 4)) {
                var iterator = walk.iterator();
                while (iterator.hasNext()) {
                    Path path = iterator.next();
                    if (budget != null) budget.inspect();
                    if (isMapFile(path) || MultiLevelService.isMultiLevelFile(path)) return null;
                }
            }
        }
        return found;
    }

    public static boolean isMapFile(Path path) {
        return Files.isRegularFile(path) && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(EXTENSION);
    }

    public static int countMaps(Entry entry) {
        if (entry.isMap()) {
            return 1;
        }
        int count = 0;
        for (Entry child : entry.children()) {
            count += countMaps(child);
        }
        return count;
    }

    // ---- Names ----

    /** Validates a user-entered name and returns the trimmed version. */
    public static String cleanName(String raw) throws IOException {
        String name = raw == null ? "" : raw.trim();
        while (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1).trim();
        }
        if (name.isEmpty()) {
            throw new IOException("Please enter a name.");
        }
        if (name.length() > 100) {
            throw new IOException("The name is too long (max. 100 characters).");
        }
        for (char c : name.toCharArray()) {
            if (c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0) {
                throw new IOException("Names cannot contain < > : \" / \\ | ? *");
            }
        }
        String stem = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
        if (RESERVED.contains(stem.toUpperCase(Locale.ROOT))) {
            throw new IOException("\"" + name + "\" is reserved by Windows.");
        }
        return name;
    }

    private static boolean nameTaken(Path folder, String name) {
        return Files.exists(folder.resolve(name)) || Files.exists(folder.resolve(name + EXTENSION));
    }

    public String uniqueCopyName(Path folder, String name) {
        Matcher matcher = COPY_SUFFIX.matcher(name);
        String base = matcher.matches() ? matcher.group(1) : name;
        String candidate = base + " (Copy)";
        int n = 2;
        while (nameTaken(folder, candidate)) {
            candidate = base + " (Copy " + n++ + ")";
        }
        return candidate;
    }

    /** Where a new map named {@code name} inside {@code folder} is saved. Fails if the name is taken. */
    public Path newMapFile(Path folder, String name) throws IOException {
        String clean = cleanName(name);
        requireInsideLibrary(folder);
        if (nameTaken(folder, clean)) {
            throw new IOException("\"" + clean + "\" already exists in this folder.");
        }
        return folder.resolve(clean).resolve(clean + EXTENSION);
    }

    /** Where a new multilevel map named {@code name} inside {@code folder} is saved. Fails if the name is taken. */
    public Path newMultiLevelFile(Path folder, String name) throws IOException {
        Path mapFile = newMapFile(folder, name);
        String clean = mapFile.getParent().getFileName().toString();
        return mapFile.getParent().resolve(clean + MultiLevelService.EXTENSION);
    }

    /** Like {@link #newMapFile}, but a taken name becomes {@code Name (2)}, {@code Name (3)}, ...; invalid characters are replaced. */
    public Path uniqueNewMapFile(Path folder, String rawName) throws IOException {
        String name = cleanName(sanitizeName(rawName));
        String candidate = name;
        for (int n = 2; ; n++) {
            try {
                return newMapFile(folder, candidate);
            } catch (IOException taken) {
                if (n > 9999 || taken.getMessage() == null || !taken.getMessage().contains("already exists")) {
                    throw taken;
                }
                candidate = name + " (" + n + ")";
            }
        }
    }

    private static String sanitizeName(String raw) {
        StringBuilder out = new StringBuilder();
        for (char c : raw.toCharArray()) {
            out.append(c < 32 || "<>:\"/\\|?*".indexOf(c) >= 0 ? '_' : c);
        }
        String text = out.toString().trim();
        return text.length() > 100 ? text.substring(0, 100).trim() : text;
    }

    /** {@code .dmmap} or {@code .dmlevels}, depending on the kind of map. */
    private static String extensionOf(Path mapFile) {
        return MultiLevelService.isMultiLevelFile(mapFile) ? MultiLevelService.EXTENSION : EXTENSION;
    }

    // ---- Operations ----

    public Path createFolder(Path parent, String name) throws IOException {
        String clean = cleanName(name);
        requireInsideLibrary(parent);
        Path target = parent.resolve(clean);
        if (nameTaken(parent, clean)) {
            throw new IOException("\"" + clean + "\" already exists in this folder.");
        }
        Path created = Files.createDirectories(target);
        LOG.info("Created library folder {}", created);
        return created;
    }

    public Result move(Entry entry, Path targetFolder) throws IOException {
        requireNotRoot(entry);
        requireInsideLibrary(targetFolder);
        Path target = targetFolder.toAbsolutePath().normalize();
        if (target.equals(entry.containingFolder().toAbsolutePath().normalize())) {
            return Result.none();
        }
        if (entry.isFolder() && target.startsWith(entry.path().toAbsolutePath().normalize())) {
            throw new IOException("A folder cannot be moved into itself.");
        }
        if (entry.isMap() && !Files.isDirectory(entry.path())) {
            LOG.info("Moving loose map {} to {}", entry.path(), target);
            return relocateLooseMap(entry, target, entry.name(), true);
        }
        if (nameTaken(target, entry.name())) {
            throw new IOException("\"" + entry.name() + "\" already exists in the target folder.");
        }
        Path destination = target.resolve(entry.path().getFileName());
        Map<Path, Path> moved = mapFilesUnder(entry, entry.path(), destination);
        Files.move(entry.path(), destination);
        LOG.info("Moved {} to {}", entry.path(), destination);
        return Result.moved(moved);
    }

    public Result rename(Entry entry, String newName) throws IOException {
        requireNotRoot(entry);
        String clean = cleanName(newName);
        // String comparison on purpose: case-only renames must still happen.
        if (clean.equals(entry.name())) {
            return Result.none();
        }
        Path folder = entry.containingFolder();
        boolean caseOnly = clean.equalsIgnoreCase(entry.name());
        if (!caseOnly && nameTaken(folder, clean)) {
            throw new IOException("\"" + clean + "\" already exists in this folder.");
        }
        if (entry.isMap() && !Files.isDirectory(entry.path())) {
            LOG.info("Renaming loose map {} to \"{}\"", entry.path(), clean);
            return relocateLooseMap(entry, folder, clean, true);
        }
        Path destination = folder.resolve(clean);
        Map<Path, Path> moved = mapFilesUnder(entry, entry.path(), destination);
        moveAllowingCaseChange(entry.path(), destination);
        if (entry.isMap()) {
            Path oldFileInNewDir = destination.resolve(entry.mapFile().getFileName());
            Path renamedFile = destination.resolve(clean + extensionOf(entry.mapFile()));
            moveAllowingCaseChange(oldFileInNewDir, renamedFile);
            Map<Path, Path> renamed = new LinkedHashMap<>(moved);
            renamed.put(entry.mapFile(), renamedFile);
            moved = renamed;
        }
        LOG.info("Renamed {} to \"{}\"", entry.path(), clean);
        return Result.moved(moved);
    }

    public Result copy(Entry entry) throws IOException {
        if (!entry.isMap()) {
            throw new IOException("Only maps can be copied.");
        }
        Path folder = entry.containingFolder();
        String copyName = uniqueCopyName(folder, entry.name());
        if (!Files.isDirectory(entry.path())) {
            LOG.info("Copying loose map {} as \"{}\"", entry.path(), copyName);
            Result result = relocateLooseMap(entry, folder, copyName, false);
            return new Result(Map.of(), result.movedMaps().get(entry.mapFile()));
        }
        Path destination = folder.resolve(copyName);
        try {
            copyRecursive(entry.path(), destination);
            Path copiedFile = destination.resolve(entry.mapFile().getFileName());
            Path renamedFile = destination.resolve(copyName + extensionOf(entry.mapFile()));
            Files.move(copiedFile, renamedFile);
            regenerateCopyIds(renamedFile);
            LOG.info("Copied {} to {}", entry.path(), destination);
            return new Result(Map.of(), renamedFile);
        } catch (IOException | RuntimeException ex) {
            LOG.error("Could not copy {} to {}", entry.path(), destination, ex);
            try {
                if (Files.exists(destination)) {
                    deleteRecursive(destination);
                }
            } catch (IOException cleanup) {
                LOG.warn("Could not clean up partial copy {}", destination, cleanup);
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    /**
     * Writes a self-contained package directory for a loose map into {@code packageDir} (assets are copied in), so
     * it can be exported like any packaged map. Returns the map file inside {@code packageDir}.
     */
    public Path packageLooseMap(Entry entry, Path packageDir) throws IOException {
        Path newFile = packageDir.resolve(packageDir.getFileName() + EXTENSION);
        DmProject project = projectService.load(entry.mapFile());
        Path base = entry.mapFile().getParent();
        if (project.getMap() != null) {
            project.getMap().setImagePath(absolutize(base, project.getMap().getImagePath()));
        }
        for (DmProject.ImageLayer layer : project.getImageLayers()) {
            layer.setPath(absolutize(base, layer.getPath()));
        }
        projectService.save(newFile, project);
        return newFile;
    }

    /** Gives a map (and all levels of a multilevel map) fresh ids, as needed for an independent copy. */
    public void regenerateCopyIds(Path mapFile) throws IOException {
        if (MultiLevelService.isMultiLevelFile(mapFile)) {
            var manifest = multiLevels().loadManifest(mapFile);
            manifest.setId(UUID.randomUUID().toString());
            for (var level : manifest.getLevels()) {
                String oldId = level.getId();
                level.setId(UUID.randomUUID().toString());
                if (Objects.equals(oldId, manifest.getCurrentLevelId())) {
                    manifest.setCurrentLevelId(level.getId());
                }
                Path levelFile = MultiLevelService.levelFile(mapFile, level);
                if (!levelFile.toRealPath().startsWith(mapFile.getParent().toRealPath())) {
                    throw new IOException("A copied level points outside its map package.");
                }
                regenerateCopyIds(levelFile);
            }
            multiLevels().saveManifest(mapFile, manifest);
        } else {
            DmProject project = projectService.load(mapFile);
            project.setId(UUID.randomUUID().toString());
            projectService.save(mapFile, project);
        }
    }

    public void delete(Entry entry) throws IOException {
        requireNotRoot(entry);
        LOG.info("Deleting {}", entry.path());
        if (Files.isDirectory(entry.path())) {
            deleteRecursive(entry.path());
        } else {
            Files.deleteIfExists(entry.path());
        }
    }

    // ---- Helpers ----

    /**
     * Loose map files share their folder with other files, so they are re-saved as a proper package:
     * relative asset paths are made absolute and {@link ProjectService#save} copies them into the package.
     */
    private Result relocateLooseMap(Entry entry, Path targetFolder, String name, boolean deleteOriginal) throws IOException {
        String clean = cleanName(name);
        requireInsideLibrary(targetFolder);
        Path packageDir = targetFolder.resolve(clean);
        Path looseTwin = targetFolder.resolve(clean + EXTENSION);
        if (Files.exists(packageDir) || (Files.exists(looseTwin) && !Files.isSameFile(looseTwin, entry.mapFile()))) {
            throw new IOException("\"" + clean + "\" already exists in this folder.");
        }
        Path newFile = packageDir.resolve(clean + EXTENSION);
        DmProject project = projectService.load(entry.mapFile());
        if (!deleteOriginal) {
            project.setId(UUID.randomUUID().toString());
        }
        Path base = entry.mapFile().getParent();
        if (project.getMap() != null) {
            project.getMap().setImagePath(absolutize(base, project.getMap().getImagePath()));
        }
        for (DmProject.ImageLayer layer : project.getImageLayers()) {
            layer.setPath(absolutize(base, layer.getPath()));
        }
        projectService.save(newFile, project);
        if (deleteOriginal) {
            Files.delete(entry.mapFile());
        }
        return Result.moved(Map.of(entry.mapFile(), newFile));
    }

    private static String absolutize(Path base, String path) {
        if (path == null || path.isBlank()) {
            return path;
        }
        Path p = Path.of(path);
        if (p.isAbsolute()) {
            return path;
        }
        Path resolved = base.resolve(p).normalize();
        return Files.exists(resolved) ? resolved.toString() : path;
    }

    private Map<Path, Path> mapFilesUnder(Entry entry, Path from, Path to) throws IOException {
        Map<Path, Path> moved = new LinkedHashMap<>();
        if (entry.isMap() && !entry.isMultiLevel()) {
            moved.put(entry.mapFile(), to.resolve(from.relativize(entry.mapFile())));
            return moved;
        }
        // Folders and multilevel maps: every map file below (incl. the levels) moves along.
        try (Stream<Path> walk = Files.walk(from)) {
            walk.filter(path -> isMapFile(path) || MultiLevelService.isMultiLevelFile(path) && Files.isRegularFile(path))
                    .forEach(file -> moved.put(file, to.resolve(from.relativize(file))));
        }
        return moved;
    }

    /** Windows paths are case-insensitive, so a case-only rename goes through a temporary name. */
    private static void moveAllowingCaseChange(Path source, Path target) throws IOException {
        if (source.toString().equals(target.toString())) {
            return;
        }
        if (Files.exists(target) && Files.isSameFile(source, target)) {
            Path temp = source.resolveSibling(source.getFileName() + ".renaming-" + System.nanoTime());
            Files.move(source, temp);
            Files.move(temp, target);
            return;
        }
        Files.move(source, target);
    }

    static void copyRecursive(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, target.resolve(source.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static void deleteRecursive(Path dir) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                Files.delete(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Validates a previously resolved remote-library destination without creating it. */
    public void validateDirectory(Path folder) throws IOException {
        requireInsideLibrary(folder);
        Path normalized = folder.toAbsolutePath().normalize();
        Path realRoot = root.toRealPath();
        if (!normalized.toRealPath().startsWith(realRoot)) {
            throw new IOException("The destination resolves outside the map library.");
        }
        Path current = root;
        if (Files.isSymbolicLink(current)) throw new IOException("A remote library destination cannot use symbolic links.");
        for (Path component : root.relativize(normalized)) {
            current = current.resolve(component);
            if (Files.isSymbolicLink(current)) throw new IOException("A remote library destination cannot use symbolic links.");
        }
    }

    private void requireInsideLibrary(Path folder) throws IOException {
        Path normalized = folder.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || !Files.isDirectory(normalized)) {
            throw new IOException("The target folder is not part of the map library.");
        }
    }

    private void requireNotRoot(Entry entry) throws IOException {
        if (entry.path().toAbsolutePath().normalize().equals(root)) {
            throw new IOException("The library root cannot be changed.");
        }
    }

    public static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
