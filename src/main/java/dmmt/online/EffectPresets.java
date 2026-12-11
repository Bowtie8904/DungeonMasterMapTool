package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.service.JsonMappers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The DM's effect presets of a campaign: named buffs and debuffs stored in {@code effect-presets.json} in the campaign's
 * folder (docs/ONLINE_PLAY.md, "Effects"). Each preset is an effect definition as {@link DmCustomEffects#create} takes it
 * ({@code name, kind, until, text, uses, consumeOn, parts}) plus an {@code id}, so the file can be copied to another campaign
 * or edited by hand. The Effects window reads the file each time it opens; an entry with an error is kept as written (and
 * saved back unchanged) and listed with its problem, while the other presets still load.
 */
public final class EffectPresets {
    public static final String FILE = "effect-presets.json";
    public static final int VERSION = 1;
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;

    private EffectPresets() {
    }

    /**
     * One entry of the file: its id, name and kind, the entry as written, and the reason it cannot be used (null when it
     * can).
     */
    public record Preset(String id, String name, String kind, ObjectNode entry, String problem) {
        public boolean valid() {
            return problem == null;
        }

        /** The effect definition {@link DmCustomEffects#create} takes: the entry without its id. */
        public ObjectNode definition() {
            ObjectNode definition = entry.deepCopy();
            definition.remove("id");
            return definition;
        }
    }

    /** The presets of a file, and a problem of the whole file (unreadable JSON, no list), or null. */
    public record Loaded(List<Preset> presets, String problem) {
    }

    /** The presets file of a campaign, or null for an unsafe campaign id. */
    public static Path file(CampaignStore store, String campaignId) {
        if (store == null || !CampaignStore.safeId(campaignId)) return null;
        return store.root().resolve(campaignId).resolve(FILE);
    }

    /** The presets in the file; a missing file has none. */
    public static Loaded read(Path file) {
        if (file == null || !Files.isRegularFile(file)) return new Loaded(List.of(), null);
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return new Loaded(List.of(), "Could not read " + FILE + ": " + e.getMessage());
        }
    }

    /** The presets of a file's text; ids missing or used twice are made unique. */
    public static Loaded parse(String text) {
        JsonNode root;
        try {
            root = MAPPER.readTree(text);
        } catch (IOException e) {
            return new Loaded(List.of(), FILE + " is not valid JSON: " + (e instanceof com.fasterxml.jackson.core.JsonProcessingException j ? j.getOriginalMessage() : e.getMessage()));
        }
        JsonNode list = root == null ? null : root.get("presets");
        if (list == null || !list.isArray()) return new Loaded(List.of(), FILE + " needs a \"presets\" list.");
        List<Preset> presets = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode node : list) {
            if (!(node instanceof ObjectNode entry)) {
                presets.add(new Preset(uniqueId("preset", ids), "?", "buff", MAPPER.createObjectNode().put("broken", node.toString()),
                        "An entry is not an object."));
                continue;
            }
            presets.add(of(entry.deepCopy(), ids));
        }
        return new Loaded(List.copyOf(presets), null);
    }

    /** A preset for an entry, checked by building its effect; the entry's id is made unique among {@code ids}. */
    private static Preset of(ObjectNode entry, Set<String> ids) {
        String name = entry.path("name").asText("").strip();
        String id = uniqueId(entry.path("id").asText("").isBlank() ? slug(name) : entry.path("id").asText().strip(), ids);
        entry.put("id", id);
        String problem = null;
        try {
            DmCustomEffects.create(withoutId(entry));
        } catch (IllegalArgumentException e) {
            problem = e.getMessage();
        }
        String kind = "debuff".equals(entry.path("kind").asText()) ? "debuff" : "buff";
        return new Preset(id, name.isEmpty() ? "?" : name, kind, entry, problem);
    }

    /**
     * A new or changed preset: {@code definition} is checked by building its effect (an invalid one throws with the reason).
     * {@code id} is kept when not null; a new preset gets an id from its name, unique in {@code existing}.
     */
    public static Preset create(String id, ObjectNode definition, List<Preset> existing) {
        DmCustomEffects.create(definition);
        ObjectNode entry = MAPPER.createObjectNode();
        Set<String> ids = new HashSet<>();
        for (Preset preset : existing) if (!preset.id().equals(id)) ids.add(preset.id());
        String name = definition.path("name").asText("").strip();
        entry.put("id", id != null ? id : uniqueId(slug(name), ids));
        definition.fields().forEachRemaining(field -> entry.set(field.getKey(), field.getValue().deepCopy()));
        entry.put("name", name);
        return new Preset(entry.path("id").asText(), name, entry.path("kind").asText("buff"), entry, null);
    }

    /** Writes the presets (broken entries as they were read) to the file, replacing it in one move. */
    public static void write(Path file, List<Preset> presets) throws IOException {
        if (file == null) throw new IOException("No campaign folder for the effect presets.");
        ObjectNode root = MAPPER.createObjectNode().put("version", VERSION);
        ArrayNode list = root.putArray("presets");
        for (Preset preset : presets) list.add(preset.entry());
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(FILE + ".tmp");
        Files.writeString(temp, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + System.lineSeparator(),
                StandardCharsets.UTF_8);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static ObjectNode withoutId(ObjectNode entry) {
        ObjectNode copy = entry.deepCopy();
        copy.remove("id");
        return copy;
    }

    /** A file-friendly id from a name: lower case letters and digits joined by dashes. */
    static String slug(String name) {
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return slug.isEmpty() ? "preset" : slug.length() > 40 ? slug.substring(0, 40) : slug;
    }

    private static String uniqueId(String base, Set<String> ids) {
        String id = base;
        for (int n = 2; !ids.add(id); n++) id = base + "-" + n;
        return id;
    }
}
