package dmmt.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.log.Log;
import dmmt.model.DmProject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class ProjectService
{
    private static final Log LOG = Log.of(ProjectService.class);
    /**
     * Guards reading and replacing map files (single maps and levels). On Windows a file that is open for reading cannot
     * be replaced, so a save waits for a read in progress instead of failing.
     */
    private static final Object MAP_FILES = new Object();
    private final ObjectMapper objectMapper = JsonMappers.create()
                                                         .enable(SerializationFeature.INDENT_OUTPUT)
                                                         .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final FogService fogService = new FogService();
    private final ThumbnailService thumbnailService = new ThumbnailService();

    /**
     * Lightweight read of just {@code map.originalFileName}, without parsing the rest of the project (fog mask,
     * lights, etc.); used for duplicate-import detection. Empty if the field is missing/blank (older saves) or the
     * file cannot be read.
     */
    public Optional<String> readOriginalFileName(Path projectFile)
    {
        try
        {
            JsonNode node = objectMapper.readTree(readMapFile(projectFile)).path("map").path("originalFileName");
            return node.isTextual() && !node.asText().isBlank() ? Optional.of(node.asText()) : Optional.empty();
        }
        catch (IOException | RuntimeException ex)
        {
            LOG.debug("Could not read original file name from {}", projectFile, ex);
            return Optional.empty();
        }
    }

    public DmProject load(Path projectFile) throws IOException
    {
        long startedAt = System.nanoTime();
        JsonNode json;
        DmProject project;
        try
        {
            json = objectMapper.readTree(readMapFile(projectFile));
            project = objectMapper.treeToValue(json, DmProject.class);
        }
        catch (IOException | RuntimeException ex)
        {
            LOG.error("Could not load project {}", projectFile, ex);
            throw ex;
        }
        project.setId(json.path("id").isTextual() ? json.path("id").asText() : null);
        for (var token : project.getTokenDefinitions().values())
            TokenAssets.read(token, projectFile.toAbsolutePath().getParent());
        TokenLibraryService.configured().resolve(project);
        fogService.ensureMask(project);
        LOG.info("Loaded project {} ({} image layer(s), {} ms)", projectFile, project.getImageLayers().size(),
                (System.nanoTime() - startedAt) / 1_000_000);
        return project;
    }

    /**
     * Deep copy via serialization; used to freeze what the players see.
     */
    public DmProject copy(DmProject project) throws IOException
    {
        DmProject copy = objectMapper.readValue(objectMapper.writeValueAsBytes(project), DmProject.class);
        fogService.ensureMask(copy);
        return copy;
    }

    /**
     * Content hash used to tell whether a project differs from what was last saved.
     */
    public String fingerprint(DmProject project) throws IOException
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                                                       .digest(objectMapper.writeValueAsBytes(project));
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException ex)
        {
            throw new IllegalStateException(ex);
        }
    }

    public void save(Path projectFile, DmProject project) throws IOException
    {
        long startedAt = System.nanoTime();
        try
        {
            WorkScheduler.shared().run(WorkScheduler.Kind.IMAGE, () -> {
                savePrepared(projectFile, project);
                return null;
            });
        }
        catch (IOException | RuntimeException ex)
        {
            LOG.error("Could not save project {}", projectFile, ex);
            throw ex;
        }
        LOG.info("Saved project {} ({} ms)", projectFile, (System.nanoTime() - startedAt) / 1_000_000);
    }

    private void savePrepared(Path projectFile, DmProject project) throws IOException
    {
        synchronized (this)
        {
            if (!isValidId(project.getId()))
            {
                project.setId(Files.isRegularFile(projectFile) ? ensureId(projectFile) : UUID.randomUUID().toString());
            }
            if (projectFile.getParent() != null)
            {
                Files.createDirectories(projectFile.getParent());
            }
            normalizeAssetPaths(projectFile, project);
            TokenLibraryService.configured().resolve(project);
            DmProject stored = objectMapper.convertValue(project, DmProject.class);
            for (var token : stored.getTokenDefinitions().values())
                TokenAssets.write(token, projectFile.toAbsolutePath().getParent(), "assets\\tokens");
            writeMapFile(projectFile, objectMapper.writeValueAsBytes(stored));
        }
        try
        {
            thumbnailService.write(projectFile, project);
        }
        catch (IOException | RuntimeException ex)
        {
            LOG.warn("Could not write thumbnail for {}; it will be regenerated lazily", projectFile, ex);
        }
    }

    /**
     * Reads a map file fully into memory under {@link #MAP_FILES}; parsing happens afterwards, so a read on a background
     * thread (the adjacent-level prefetch, previews, the library's tag scan) never holds the file while a save replaces
     * it.
     */
    static byte[] readMapFile(Path mapFile) throws IOException
    {
        synchronized (MAP_FILES)
        {
            return Files.readAllBytes(mapFile);
        }
    }

    /**
     * Moves {@code source} over the map file {@code target} under {@link #MAP_FILES}, so the move waits for a read in
     * progress instead of failing.
     */
    static void moveMapFile(Path source, Path target) throws IOException
    {
        synchronized (MAP_FILES)
        {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Replaces a map file atomically: the content goes to a temporary file {@code <name>.*.tmp} beside it, which is moved
     * over the map file under {@link #MAP_FILES}. A reader finds either the old or the new content, never a truncated
     * file, and a crash mid-save leaves the old file intact.
     */
    private static void writeMapFile(Path mapFile, byte[] bytes) throws IOException
    {
        Path parent = mapFile.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, mapFile.getFileName() + ".", ".tmp");
        try
        {
            Files.write(temporary, bytes);
            synchronized (MAP_FILES)
            {
                AtomicFiles.replace(temporary, mapFile);
            }
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Returns the map file's id. A legacy file without a valid id gets a new one, stored by replacing the file atomically
     * ({@link #writeMapFile}); its content is not migrated and no assets are copied.
     */
    public synchronized String ensureId(Path mapFile) throws IOException
    {
        JsonNode json = objectMapper.readTree(readMapFile(mapFile));
        if (!(json instanceof ObjectNode object))
        {
            throw new IOException("The map must contain a JSON object.");
        }
        String id = object.path("id").asText(null);
        if (!isValidId(id))
        {
            id = UUID.randomUUID().toString();
            LOG.info("Assigning new id {} to legacy map {}", id, mapFile);
            object.put("id", id);
            writeMapFile(mapFile, objectMapper.writeValueAsBytes(object));
        }
        return id;
    }

    static boolean isValidId(String id)
    {
        if (id == null)
        {
            return false;
        }
        try
        {
            return UUID.fromString(id).toString().equalsIgnoreCase(id);
        }
        catch (IllegalArgumentException ex)
        {
            return false;
        }
    }

    /**
     * Loads the map's thumbnail PNG, generating it (and storing it for packaged maps) if it is missing.
     */
    public byte[] loadOrCreateThumbnail(Path projectFile) throws IOException
    {
        Path thumbnail = ThumbnailService.thumbnailFile(projectFile);
        DmProject project = load(projectFile);
        if (ThumbnailService.isPackage(projectFile))
        {
            thumbnailService.write(projectFile, project);
            return Files.isRegularFile(thumbnail) ? Files.readAllBytes(thumbnail) : null;
        }
        return thumbnailService.renderPng(project, projectFile);
    }

    private void normalizeAssetPaths(Path projectFile, DmProject project) throws IOException
    {
        Path projectDir = projectFile.getParent();
        if (projectDir == null)
        {
            return;
        }

        if (project.getMap() != null)
        {
            String imagePath = project.getMap().getImagePath();
            if (imagePath != null && !imagePath.isBlank())
            {
                project.getMap().setImagePath(copyAssetIfExternal(projectDir, imagePath, "assets\\map"));
            }
        }

        List<DmProject.ImageLayer> updated = new ArrayList<>();
        for (DmProject.ImageLayer layer : project.getImageLayers())
        {
            if (layer.getPath() == null || layer.getPath().isBlank())
            {
                updated.add(layer);
                continue;
            }
            layer.setPath(copyAssetIfExternal(projectDir, layer.getPath(), "assets\\custom"));
            updated.add(layer);
        }
        project.setImageLayers(updated);
    }

    private String copyAssetIfExternal(Path projectDir, String originalPath, String destinationFolder) throws IOException
    {
        Path path = Path.of(originalPath);
        if (!path.isAbsolute())
        {
            return path.toString().replace('/', '\\');
        }

        Path targetDir = projectDir.resolve(destinationFolder);
        Files.createDirectories(targetDir);
        String originalName = path.getFileName().toString();
        Path target = targetDir.resolve(originalName);
        int suffix = 1;
        while (Files.exists(target) && !Files.isSameFile(path, target))
        {
            target = targetDir.resolve(withSuffix(originalName, suffix++));
        }
        if (!Files.exists(target))
        {
            Path destination = target;
            WorkScheduler.shared().run(WorkScheduler.Kind.COPY, () -> {
                Files.copy(path, destination, StandardCopyOption.COPY_ATTRIBUTES);
                return null;
            });
        }
        return projectDir.relativize(target).toString().replace('/', '\\');
    }

    private String withSuffix(String name, int suffix)
    {
        int dot = name.lastIndexOf('.');
        if (dot < 0)
        {
            return name + "-" + suffix;
        }
        return name.substring(0, dot) + "-" + suffix + name.substring(dot);
    }
}
