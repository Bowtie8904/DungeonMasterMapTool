package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.websocket.WsContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The hosted campaign's dice presets ({@link DicePresets}), kept in memory and stored in {@code dice-presets.json} in the
 * campaign's folder. The file is read once when first needed (a missing file is created with {@code /coin}), and again
 * only when its size or time changes ({@link #checkFile}, every few seconds), so a hand edit while hosting reaches everyone
 * and typing a preset command never reads the disk. A file with an error keeps the last good presets and blocks saves
 * until it is fixed (the list names the {@code problem}).
 *
 * <p>Every change is announced as {@code dicePresets} to the players and the DM chat pages; the DM presets page polls
 * {@code GET /api/dice-presets}. Players save and delete their own presets, the DM every preset
 * ({@code POST /api/dice-presets}, {@code DELETE /api/dice-presets/{command}}).
 *
 * <p>Guarded by the shared lock: every field.
 */
final class DicePresetService extends SessionService {
    static final String FILE = "dice-presets.json";

    private String campaignId;
    private List<DicePresets.Preset> presets = List.of();
    private String problem;
    private long revision;
    private long fileTime = -1, fileSize = -1;

    DicePresetService(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/dice-presets", this::handleList);
        app.post("/api/dice-presets", this::handleSave);
        app.delete("/api/dice-presets/{command}", this::handleDelete);
        app.get("/api/dice-presets/items", this::handleItems);
        app.post("/api/dice-presets/claim", ctx -> sheets().withSheetOperation(ctx, this::handleClaim));
    }

    /** The compendium categories an item side may name, with the shared card category each becomes. */
    static final Map<String, String> ITEM_CATEGORIES = Map.of("weapons", "weapon", "armor", "armor", "items", "item",
            "consumables", "item");

    /** A compendium entry an item side names: its category ({@code weapons}, ...), the category's document and the entry. */
    record CatalogItem(String category, JsonNode document, JsonNode entry) {
    }

    /** The weapon, armor, item or consumable named {@code name} (any letter case), or null. */
    CatalogItem findItem(String name) throws IOException {
        HostCatalog.Snapshot snapshot = sheets().catalogs();
        for (String category : List.of("weapons", "armor", "items", "consumables")) {
            JsonNode document = snapshot.document(category);
            if (document == null) continue;
            for (JsonNode entry : document.path("entries"))
                if (name.strip().equalsIgnoreCase(entry.path("name").asText("").strip()))
                    return new CatalogItem(category, document, entry);
        }
        return null;
    }

    /** Every name an item side may use, for the editor's suggestions: {@code {items: [{name, category}]}}. */
    void handleItems(Context ctx) {
        synchronized (lock) {
            if (requester(ctx) == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                HostCatalog.Snapshot snapshot = sheets().catalogs();
                java.util.TreeMap<String, ObjectNode> names = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                for (String category : List.of("weapons", "armor", "items", "consumables")) {
                    JsonNode document = snapshot.document(category);
                    if (document == null) continue;
                    for (JsonNode entry : document.path("entries")) {
                        String name = entry.path("name").asText("").strip();
                        if (!name.isEmpty() && name.length() <= DicePresets.MAX_FACE)
                            names.putIfAbsent(name, MAPPER.createObjectNode().put("name", name).put("category", category));
                    }
                }
                ObjectNode body = MAPPER.createObjectNode();
                names.values().forEach(body.putArray("items")::add);
                json(ctx, 200, body);
            } catch (IOException e) {
                json(ctx, 500, errorBody(e.getMessage() == null ? "Could not read the compendium." : e.getMessage()));
            }
        }
    }

    /** A preset whose item sides all name a compendium entry, spelled as the compendium does. */
    private DicePresets.Preset checkItems(DicePresets.Preset preset) throws IOException {
        Map<String, String> canonical = new java.util.HashMap<>();
        for (String name : DicePresets.itemNames(preset)) {
            CatalogItem item = findItem(name);
            if (item == null) throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.error.unknownItem", Map.of("item", name)));
            canonical.put(name, item.entry().path("name").asText().strip());
        }
        return canonical.isEmpty() ? preset : DicePresets.withItemNames(preset, name -> canonical.getOrDefault(name, name));
    }

    /**
     * A player claims an item a preset roll came up with ({@code {id, ts, item, actorId}}: the roll, the item's index in its
     * card's {@code items}, the receiving character): the item is added to the character as the DM's compendium "add" would,
     * and the roll's card marks it claimed ({@code claimedBy}) for everyone. Each item is claimed once, by a player who sees the
     * roll (not a DM secret roll).
     */
    void handleClaim(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid claim request.");
                ObjectNode roll = dice().findHistoryRoll(request);
                String to = roll.path("toId").asText("");
                if (roll.path("secret").asBoolean(false) || !to.isEmpty() && !playerId.equals(to)
                        && !playerId.equals(roll.path("fromId").asText()))
                    throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.item.notVisible"));
                int index = request.path("item").asInt(-1);
                JsonNode item = roll.path("preset").path("items").path(index);
                if (!item.isObject()) throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.item.notVisible"));
                String name = item.path("name").asText();
                if (item.has("claimedBy"))
                    throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.item.claimed",
                            Map.of("item", name, "name", item.path("claimedBy").path("name").asText())));
                Campaign.Actor actor = sheets().ownedActor(playerId, request.path("actorId").asText());
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                if (sheet.isEmpty()) throw new IllegalArgumentException("Create and save the receiving character first.");
                CatalogItem entry = findItem(name);
                if (entry == null) throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.item.unavailable", Map.of("item", name)));
                ObjectNode before = sheet.deepCopy();
                CompendiumEntries.add(sheet, entry.category(), entry.entry());
                sheets().refreshCatalogSheet(sheet, before);
                sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
                ObjectNode updated = roll.deepCopy();
                ((ObjectNode) updated.path("preset").path("items").get(index)).putObject("claimedBy")
                        .put("actorId", actor.getId()).put("name", actor.getName());
                store.saveSheetsAndRoll(campaign().getId(), Map.of(actor.getId(), sheet), updated);
                commits().inventoryChanged(actor, sheet);
                dice().broadcastRollUpdate(updated);
                LOG.info("{} claimed {} from a /{} roll for {}", players().playerName(playerId), name,
                        roll.path("preset").path("command").asText(), actor.getName());
                json(ctx, 200, MAPPER.createObjectNode().put("claimed", true).put("target", actor.getName()));
            } catch (IllegalArgumentException e) {
                json(ctx, 409, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not add the item to the character."));
            }
        }
    }

    private Path file() {
        Campaign c = campaign();
        if (c == null || !CampaignStore.safeId(c.getId())) return null;
        return store.root().resolve(c.getId()).resolve(FILE);
    }

    /** The presets of the hosted campaign, read from the file the first time (or after the campaign changed). */
    List<DicePresets.Preset> presets() {
        synchronized (lock) {
            Campaign c = campaign();
            if (c == null) return List.of();
            if (!c.getId().equals(campaignId)) {
                campaignId = c.getId();
                presets = List.of();
                problem = null;
                fileTime = fileSize = -1;
                load();
            }
            return presets;
        }
    }

    /** Re-reads the file when its time or size changed since it was last read or written, and announces a change. */
    void checkFile() {
        try {
            checkFileLocked();
        } catch (RuntimeException e) {
            // A failure must not end the repeating check.
            LOG.warn("Could not check the dice presets file: {}", e.toString());
        }
    }

    private void checkFileLocked() {
        synchronized (lock) {
            if (campaign() == null || campaignId == null || !campaignId.equals(campaign().getId())) return;
            Path path = file();
            try {
                if (path == null || !Files.isRegularFile(path)) return;
                if (Files.getLastModifiedTime(path).toMillis() == fileTime && Files.size(path) == fileSize) return;
            } catch (IOException e) {
                return;
            }
            List<DicePresets.Preset> before = presets;
            String problemBefore = problem;
            load();
            if (!before.equals(presets) || !java.util.Objects.equals(problemBefore, problem)) {
                revision++;
                announce();
            }
        }
    }

    private void load() {
        Path path = file();
        if (path == null) return;
        try {
            if (!Files.isRegularFile(path)) {
                presets = List.of(DicePresets.coin(), DicePresets.coins());
                problem = null;
                write();
                return;
            }
            String text = Files.readString(path, StandardCharsets.UTF_8);
            remember(path);
            presets = parseFile(text);
            problem = null;
        } catch (IllegalArgumentException e) {
            problem = e.getMessage();
            LOG.warn("Dice presets file {} has an error, keeping the last good presets: {}", path, e.getMessage());
        } catch (IOException e) {
            problem = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            LOG.warn("Could not read the dice presets file {}: {}", path, problem);
        }
    }

    /** The presets of a file's text; a preset's problem names its command. */
    static List<DicePresets.Preset> parseFile(String text) {
        JsonNode root;
        try {
            root = MAPPER.readTree(text);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid JSON: " + e.getMessage());
        }
        JsonNode list = root == null ? null : root.get("presets");
        if (list == null || !list.isArray()) throw new IllegalArgumentException("The file needs a \"presets\" list.");
        if (list.size() > DicePresets.MAX_PRESETS) throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.error.tooManyPresets"));
        List<DicePresets.Preset> out = new ArrayList<>();
        Set<String> commands = new HashSet<>();
        for (JsonNode entry : list) {
            String label = "/" + entry.path("command").asText("?");
            DicePresets.Preset preset;
            try {
                preset = DicePresets.parse(entry, null);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(label + ": " + e.getMessage());
            }
            if (!commands.add(preset.command())) throw new IllegalArgumentException(label + ": the command is used twice.");
            out.add(preset);
        }
        return List.copyOf(out);
    }

    private void remember(Path path) throws IOException {
        fileTime = Files.getLastModifiedTime(path).toMillis();
        fileSize = Files.size(path);
    }

    private void write() throws IOException {
        Path path = file();
        if (path == null) throw new IOException("No campaign");
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode list = root.putArray("presets");
        for (DicePresets.Preset preset : presets) list.add(preset.toJson());
        Files.createDirectories(path.getParent());
        Path temp = path.resolveSibling(FILE + ".tmp");
        Files.writeString(temp, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + System.lineSeparator(),
                StandardCharsets.UTF_8);
        Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        remember(path);
    }

    /** The name the presets list shows for an owner: the player's name, or the chat's name for the DM. */
    String ownerName(String owner) {
        if (DicePresets.DM.equals(owner)) return TextCatalog.sharedText("chat.gmName");
        Campaign c = campaign();
        Campaign.Player player = c == null ? null : c.player(owner);
        return player == null ? owner : player.getName();
    }

    /** The {@code dicePresets} message: the revision, every preset with its owner's name, and a file problem if any. */
    ObjectNode listMessage() {
        synchronized (lock) {
            ArrayNode list = MAPPER.createArrayNode();
            for (DicePresets.Preset preset : presets()) list.add(preset.toJson().put("ownerName", ownerName(preset.owner())));
            return messageTree(new dmmt.online.protocol.ServerMessage.DicePresets(revision, list, problem));
        }
    }

    /** Sends the list to one player or DM chat connection (when it connects). */
    void sendTo(WsContext ctx) {
        channels().sendTo(ctx, listMessage().toString());
    }

    private void announce() {
        String json = listMessage().toString();
        channels().broadcast(json);
        channels().sendToDmChat(json);
    }

    /** The preset a roll names ({@code preset}) with its typed arguments ({@code args}), resolved for throwing. */
    DicePresets.Resolved resolveRoll(JsonNode msg) {
        String command = DicePresets.command(msg.path("preset").asText(""));
        DicePresets.Preset preset = command == null ? null : find(command);
        if (preset == null)
            throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.roll.unknown",
                    Map.of("command", msg.path("preset").asText(""))));
        return DicePresets.resolve(preset, DicePresets.typedArguments(msg.get("args")));
    }

    private DicePresets.Preset find(String command) {
        for (DicePresets.Preset preset : presets()) if (preset.command().equals(command)) return preset;
        return null;
    }

    private String requester(Context ctx) {
        return players().isDmChat(ctx) ? DicePresets.DM : players().requirePlayer(ctx);
    }

    void handleList(Context ctx) {
        synchronized (lock) {
            if (requester(ctx) == null) return;
            ctx.header("Cache-Control", "no-store");
            json(ctx, 200, listMessage());
        }
    }

    /**
     * Creates or replaces a preset: {@code {preset, previous?}} ({@code previous}: the command of the preset it replaces). A
     * player may only replace their own and always owns what they save; the DM keeps a replaced preset's owner.
     */
    void handleSave(Context ctx) {
        synchronized (lock) {
            String requester = requester(ctx);
            if (requester == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                JsonNode body = MAPPER.readTree(ctx.body());
                List<DicePresets.Preset> current = presets();
                if (problem != null) throw new IllegalArgumentException(
                        TextCatalog.sharedText("dicePresets.error.fileInvalid", Map.of("problem", problem)));
                String previousCommand = DicePresets.command(body.path("previous").asText(""));
                DicePresets.Preset previous = previousCommand == null ? null : find(previousCommand);
                if (previousCommand != null && previous == null) throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.error.notFound"));
                if (previous != null && !mayChange(requester, previous))
                    throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.error.notOwner"));
                String owner = previous != null && DicePresets.DM.equals(requester) ? previous.owner() : requester;
                DicePresets.Preset preset = checkItems(DicePresets.parse(body.get("preset"), owner));
                DicePresets.checkCommand(preset, previous == null ? null : previous.command(), current, this::ownerName);
                if (previous == null && current.size() >= DicePresets.MAX_PRESETS)
                    throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.error.tooManyPresets"));
                List<DicePresets.Preset> next = new ArrayList<>();
                boolean replaced = false;
                for (DicePresets.Preset other : current) {
                    if (previous != null && other.command().equals(previous.command())) {
                        next.add(preset);
                        replaced = true;
                    } else next.add(other);
                }
                if (!replaced) next.add(preset);
                commit(next);
                LOG.info("Dice preset /{} saved by {}", preset.command(), ownerName(requester));
                json(ctx, 200, listMessage());
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                LOG.warn("Could not save the dice presets: {}", e.getMessage());
                json(ctx, 500, errorBody(TextCatalog.sharedText("dicePresets.error.unavailable")));
            }
        }
    }

    void handleDelete(Context ctx) {
        synchronized (lock) {
            String requester = requester(ctx);
            if (requester == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                List<DicePresets.Preset> current = presets();
                if (problem != null) throw new IllegalArgumentException(
                        TextCatalog.sharedText("dicePresets.error.fileInvalid", Map.of("problem", problem)));
                String command = DicePresets.command(ctx.pathParam("command"));
                DicePresets.Preset preset = command == null ? null : find(command);
                if (preset == null) throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.error.notFound"));
                if (!mayChange(requester, preset)) throw new IllegalArgumentException(TextCatalog.sharedText("dicePresets.error.notOwner"));
                commit(current.stream().filter(other -> !other.command().equals(command)).toList());
                LOG.info("Dice preset /{} deleted by {}", command, ownerName(requester));
                json(ctx, 200, listMessage());
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                LOG.warn("Could not save the dice presets: {}", e.getMessage());
                json(ctx, 500, errorBody(TextCatalog.sharedText("dicePresets.error.unavailable")));
            }
        }
    }

    /** The DM changes every preset, a player only their own. */
    static boolean mayChange(String requester, DicePresets.Preset preset) {
        return DicePresets.DM.equals(requester) || requester.equals(preset.owner());
    }

    private void commit(List<DicePresets.Preset> next) throws IOException {
        List<DicePresets.Preset> before = presets;
        presets = List.copyOf(next);
        try {
            write();
        } catch (IOException e) {
            presets = before;
            throw e;
        }
        revision++;
        announce();
    }
}
