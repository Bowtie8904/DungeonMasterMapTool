package dmmt.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.log.Log;
import dmmt.model.DaggerheartAdversary;
import dmmt.model.DaggerheartEnvironment;
import dmmt.model.DmProject.TokenDefinition;
import dmmt.model.DmProject;
import lombok.Data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Library identity and artwork are separate from independently saved map instances.
 */
public final class TokenLibraryService
{
    private static final Log LOG = Log.of(TokenLibraryService.class);
    private static final ObjectMapper COPY_MAPPER = JsonMappers.create();

    /** The browser sections. Each has its own folder tree; an entry belongs to the section of its token's kind. */
    public enum Section
    {
        IMAGES, ADVERSARIES, ENVIRONMENTS;

        public static Section of(TokenDefinition token)
        {
            return token.getEnvironment() != null ? ENVIRONMENTS : token.getAdversary() != null ? ADVERSARIES : IMAGES;
        }
    }

    @Data
    public static class Entry
    {
        private TokenDefinition token;
        private String folder = "";
        private boolean deleted;

        @JsonIgnore
        public Section section()
        {
            return Section.of(token);
        }
    }

    @Data
    public static class Library
    {
        /** Folder tree of the Images tab. */
        private List<String> folders = new ArrayList<>();
        /** Folder tree of the Adversaries tab; absent in libraries saved before the tabs had separate trees. */
        private List<String> adversaryFolders = new ArrayList<>();
        /** Folder tree of the Environments section. */
        private List<String> environmentFolders = new ArrayList<>();
        private List<Entry> entries = new ArrayList<>();

        public List<String> folders(Section section)
        {
            return switch (section)
            {
                case ADVERSARIES -> adversaryFolders;
                case ENVIRONMENTS -> environmentFolders;
                case IMAGES -> folders;
            };
        }
    }

    private final Path file;
    private final ObjectMapper mapper = JsonMappers.create();
    private volatile long revision;

    public TokenLibraryService(Path root)
    {
        file = root.resolve("tokens.json");
    }

    public static TokenLibraryService configured()
    {
        return new TokenLibraryService(AppSettings.resolveFile().toAbsolutePath().getParent().resolve("dmmap-tokens"));
    }

    /** Session-local mutation stamp, shared by the local and remote library surfaces. */
    public long revision()
    {
        return revision;
    }

    public synchronized Library load() throws IOException
    {
        Library library = new Library();
        if (Files.exists(file))
        {
            var json = mapper.readTree(file.toFile());
            library = mapper.treeToValue(json, Library.class);
            if (!json.has("adversaryFolders"))
                splitSharedFolders(library);
        }
        for (Entry entry : library.entries)
            TokenAssets.read(entry.token, file.getParent());
        LOG.debug("Loaded token library {} ({} token(s), {} image, {} adversary and {} environment folder(s))", file,
                library.entries.size(), library.folders.size(), library.adversaryFolders.size(),
                library.environmentFolders.size());
        return library;
    }

    /**
     * Libraries saved before Images and Adversaries had separate folder trees kept one shared list. Each folder goes to
     * the tab(s) whose tokens it or its subfolders hold. A folder without tokens follows its nearest ancestor that has
     * some, and goes to both tabs when no ancestor has any, so no folder the DM made is lost. Nothing is written until
     * the next library change, which then saves both trees.
     */
    static void splitSharedFolders(Library library)
    {
        var images = new LinkedHashSet<String>();
        var adversaries = new LinkedHashSet<String>();
        for (String folder : library.folders)
        {
            boolean image = false;
            boolean adversary = false;
            for (String scope = folder; !scope.isEmpty() && !image && !adversary; scope = parentOf(scope))
            {
                String path = scope;
                image = library.entries.stream().anyMatch(e -> e.section() == Section.IMAGES && within(e.folder, path));
                adversary = library.entries.stream().anyMatch(e -> e.section() == Section.ADVERSARIES && within(e.folder, path));
            }
            if (image || !adversary)
                images.add(folder);
            if (adversary || !image)
                adversaries.add(folder);
        }
        library.folders = new ArrayList<>(images);
        library.adversaryFolders = new ArrayList<>(adversaries);
        LOG.info("Split the shared token folders: {} for Images, {} for Adversaries", images.size(), adversaries.size());
    }

    private static String parentOf(String folder)
    {
        int slash = folder.lastIndexOf('/');
        return slash < 0 ? "" : folder.substring(0, slash);
    }

    private void save(Library library) throws IOException
    {
        library.entries.removeIf(Entry::isDeleted);
        Files.createDirectories(file.getParent());
        Path staging = Files.createTempFile(file.getParent(), "tokens-", ".tmp");
        try
        {
            Library stored = mapper.convertValue(library, Library.class);
            for (Entry entry : stored.entries)
                TokenAssets.write(entry.token, file.getParent(), "images");
            mapper.writerWithDefaultPrettyPrinter().writeValue(staging.toFile(), stored);
            Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING);
            revision++;
            LOG.debug("Saved token library {} ({} token(s))", file, stored.entries.size());
            var referenced = new HashSet<Path>();
            for (Entry entry : stored.entries)
            {
                if (entry.token.getSourceImage() != null)
                    referenced.add(file.getParent().resolve(entry.token.getSourceImage()).toAbsolutePath().normalize());
                if (entry.token.getImage() != null)
                    referenced.add(file.getParent().resolve(entry.token.getImage()).toAbsolutePath().normalize());
            }
            Path images = file.getParent().resolve("images");
            if (Files.isDirectory(images))
            {
                try (var files = Files.list(images))
                {
                    for (Path image : files.filter(Files::isRegularFile)
                            .filter(path -> path.getFileName().toString().matches("[0-9a-f]{64}\\.png")).toList())
                    {
                        if (!referenced.contains(image.toAbsolutePath().normalize()))
                        {
                            LOG.debug("Removing unreferenced token image {}", image);
                            Files.delete(image);
                        }
                    }
                }
            }
        }
        finally
        {
            Files.deleteIfExists(staging);
        }
    }

    public synchronized void put(TokenDefinition token, String folder) throws IOException
    {
        validate(token);
        Library library = load();
        requireFolder(library, Section.of(token), folder);
        Entry entry = library.entries.stream().filter(e -> e.token.getId().equals(token.getId())).findFirst().orElse(null);
        if (entry == null)
        {
            entry = new Entry();
            library.entries.add(entry);
        }
        entry.setToken(copy(token));
        entry.setFolder(folder);
        entry.setDeleted(false);
        save(library);
        LOG.info("Saved token \"{}\" ({}) to library folder \"{}\"", token.getName(), token.getId(), folder);
    }

    public synchronized void delete(String id) throws IOException
    {
        Library library = load();
        Entry entry = find(library, id);
        library.entries.remove(entry);
        save(library);
        LOG.info("Deleted token {} from the library", id);
    }

    public synchronized void move(String id, String folder) throws IOException
    {
        Library library = load();
        Entry entry = find(library, id);
        requireFolder(library, entry.section(), folder);
        entry.setFolder(folder);
        save(library);
        LOG.info("Moved token {} to library folder \"{}\"", id, folder);
    }

    public synchronized String createFolder(Section section, String parent, String name) throws IOException
    {
        Library library = load();
        requireFolder(library, section, parent);
        String folder = parent.isEmpty() ? validName(name) : parent + "/" + validName(name);
        List<String> folders = library.folders(section);
        if (folders.stream().anyMatch(f -> f.equalsIgnoreCase(folder)))
        {
            throw new IOException("A folder with that name already exists.");
        }
        folders.add(folder);
        save(library);
        LOG.info("Created {} token folder \"{}\"", section, folder);
        return folder;
    }

    public synchronized void moveFolder(Section section, String folder, String parent, String name) throws IOException
    {
        Library library = load();
        requireFolder(library, section, folder);
        requireFolder(library, section, parent);
        if (folder.isEmpty() || within(parent, folder))
        {
            throw new IOException("Cannot move a folder into itself or a subfolder.");
        }
        String target = parent.isEmpty() ? validName(name) : parent + "/" + validName(name);
        if (target.equals(folder))
        {
            return;
        }
        List<String> folders = library.folders(section);
        if (folders.stream().anyMatch(f -> f.equalsIgnoreCase(target) && !f.equals(folder)))
        {
            throw new IOException("A folder with that name already exists.");
        }
        folders.replaceAll(f -> within(f, folder) ? target + f.substring(folder.length()) : f);
        library.entries.forEach(e -> {
            if (e.section() == section && within(e.folder, folder))
                e.folder = target + e.folder.substring(folder.length());
        });
        save(library);
        LOG.info("Moved {} token folder \"{}\" to \"{}\"", section, folder, target);
    }

    public synchronized void deleteFolder(Section section, String folder) throws IOException
    {
        if (folder.isEmpty())
            throw new IOException("Cannot delete the library root.");
        Library library = load();
        requireFolder(library, section, folder);
        library.folders(section).removeIf(f -> within(f, folder));
        library.entries.removeIf(e -> e.section() == section && within(e.folder, folder));
        save(library);
        LOG.info("Deleted {} token folder \"{}\"", section, folder);
    }

    public void resolve(DmProject project) throws IOException
    {
        if (project.getTokens().isEmpty() && project.getEnvironment() == null)
            return;
        Library library = load();
        if (project.getEnvironment() != null)
            library.entries.stream().filter(e -> !e.deleted && e.token.getEnvironment() != null
                            && e.token.getId().equals(project.getEnvironment().getLibraryId()))
                    .findFirst().ifPresent(e -> refreshEnvironment(project.getEnvironment(), e.token));
        for (Entry entry : library.entries)
        {
            if (project.getTokenDefinitions().containsKey(entry.token.getId()))
            {
                project.getTokenDefinitions().put(entry.token.getId(), copy(entry.token));
            }

        }
    }

    /** A map environment taken from the library entry {@code token}, without tokens. */
    public static DmProject.MapEnvironment environmentOf(TokenDefinition token)
    {
        DmProject.MapEnvironment environment = new DmProject.MapEnvironment();
        environment.setLibraryId(token.getId());
        refreshEnvironment(environment, token);
        return environment;
    }

    /**
     * Brings a map's copy of an environment up to date with its library entry (name and statblock); its tokens stay.
     * Returns whether anything changed.
     */
    public static boolean refreshEnvironment(DmProject.MapEnvironment environment, TokenDefinition token)
    {
        String name = adversaryName(token);
        DaggerheartEnvironment statblock = COPY_MAPPER.convertValue(token.getEnvironment(), DaggerheartEnvironment.class);
        if (java.util.Objects.equals(name, environment.getName()) && statblock.equals(environment.getStatblock()))
            return false;
        environment.setName(name);
        environment.setStatblock(statblock);
        return true;
    }

    public byte[] embedLatest(Path mapFile) throws IOException
    {
        var json = mapper.readTree(ProjectService.readMapFile(mapFile));
        if (json instanceof ObjectNode object
                && object.path("tokenDefinitions").isObject() && !object.path("tokenDefinitions").isEmpty())
        {
            var definitions = (ObjectNode)object.get("tokenDefinitions");
            var fields = definitions.fields();
            while (fields.hasNext())
            {
                var field = fields.next();
                TokenDefinition token = mapper.treeToValue(field.getValue(), TokenDefinition.class);
                TokenAssets.read(token, mapFile.toAbsolutePath().getParent());
                definitions.set(field.getKey(), mapper.valueToTree(token));
            }
            for (Entry entry : load().entries)
            {
                if (definitions.has(entry.token.getId()))
                {
                    definitions.set(entry.token.getId(), mapper.valueToTree(entry.token));
                }
            }
            var storedFields = definitions.fields();
            while (storedFields.hasNext())
            {
                var field = storedFields.next();
                TokenDefinition token = mapper.treeToValue(field.getValue(), TokenDefinition.class);
                TokenAssets.write(token, mapFile.toAbsolutePath().getParent(), "assets\\tokens");
                definitions.set(field.getKey(), mapper.valueToTree(token));
            }
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(object);
        }
        return Files.readAllBytes(mapFile);
    }

    public static TokenDefinition copy(TokenDefinition token)
    {
        return TokenDefinition.builder().id(token.getId()).name(token.getName()).color(token.getColor())
                              .shape(token.getShape()).border(token.isBorder())
                              .sizeTiles(token.getSizeTiles()).sourceImage(token.getSourceImage()).image(token.getImage())
                              .zoom(token.getZoom()).centerX(token.getCenterX()).centerY(token.getCenterY())
                              .adversary(token.getAdversary() == null ? null
                                      : COPY_MAPPER.convertValue(token.getAdversary(), DaggerheartAdversary.class))
                              .environment(token.getEnvironment() == null ? null
                                      : COPY_MAPPER.convertValue(token.getEnvironment(), DaggerheartEnvironment.class))
                              .build();
    }

    public static TokenDefinition duplicate(TokenDefinition token)
    {
        TokenDefinition copy = copy(token);
        copy.setId(UUID.randomUUID().toString());
        copy.setName(token.getName() + " (Copy)");
        return copy;
    }

    public static void validate(TokenDefinition token) throws IOException
    {
        if (token.getId() == null || token.getId().isBlank())
            throw new IOException("Token identity is missing.");
        if (token.getName() == null || token.getName().isBlank() || token.getName().matches(".*\\p{Cntrl}.*"))
        {
            throw new IOException("Enter a non-empty token name without control characters.");
        }
        token.setName(token.getName().trim());
        syncAdversaryName(token);
        if (!Double.isFinite(token.getSizeTiles()) || token.getSizeTiles() < 0.5
                || token.getSizeTiles() * 2 != Math.rint(token.getSizeTiles() * 2))
        {
            throw new IOException("Token size must be a positive multiple of 0.5 tiles.");
        }
        if (token.getColor() == null || !token.getColor().matches("#[0-9A-Fa-f]{6}"))
        {
            throw new IOException("Token color must be #RRGGBB.");
        }
        if (token.getShape() == null)
            throw new IOException("Choose a token shape.");
    }

    /** The token name is leading: an imported adversary or environment statblock takes the name of its entry. */
    public static void syncAdversaryName(TokenDefinition token)
    {
        if (token.getName() == null || token.getName().isBlank())
            return;
        if (token.getAdversary() != null)
            token.getAdversary().setName(token.getName().trim());
        if (token.getEnvironment() != null)
            token.getEnvironment().setName(token.getName().trim());
    }

    /** The name an adversary token goes by in its statblock and the chat: the token name, else the statblock's. */
    public static String adversaryName(TokenDefinition token)
    {
        if (token.getName() != null && !token.getName().isBlank())
            return token.getName().trim();
        return token.getAdversary() == null ? null : token.getAdversary().getName();
    }

    private static String validName(String name) throws IOException
    {
        if (name == null || name.isBlank() || name.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*")
                || name.trim().equals(".") || name.trim().equals(".."))
        {
            throw new IOException("Enter a non-empty name without path separators or special filename characters.");
        }
        return name.trim();
    }

    private static void requireFolder(Library library, Section section, String folder) throws IOException
    {
        if (folder == null || (!folder.isEmpty() && !library.folders(section).contains(folder)))
        {
            throw new IOException("The token folder no longer exists.");
        }
    }

    private static Entry find(Library library, String id) throws IOException
    {
        return library.entries.stream().filter(e -> !e.deleted && e.token.getId().equals(id)).findFirst()
                              .orElseThrow(() -> new IOException("The token no longer exists in the library."));
    }

    public static boolean within(String folder, String parent)
    {
        return folder.equals(parent) || folder.startsWith(parent + "/");
    }

    public static boolean matches(String name, String folder, String query)
    {
        String text = (name + " " + folder.replace('/', ' ')).toLowerCase(Locale.ROOT);
        return Arrays.stream(query.toLowerCase(Locale.ROOT).trim().split("\\s+")).allMatch(text::contains);
    }
}
