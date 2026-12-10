package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Brewing potions (docs/ONLINE_PLAY.md "Brewing potions"): a long-rest downtime move of a source with {@code restConfig.brew}
 * (the Potioncraft Kit) names a potion and the ingredients it uses. The host takes the ingredients, starts a campaign countdown
 * for the character and records the project ({@code Campaign.potionProjects}, linked by the countdown's id). The character's
 * action rolls tagged {@code potionProject} advance the countdown like an SRD progress countdown; when it reaches
 * 0 (by a roll or the GM's step) the finished potion ({@link PotionRecipe#inventoryRow}) goes into the character's inventory,
 * or the party inventory when they already carry 5. Deleting the countdown abandons the project and its ingredients.
 *
 * <p>A potion name stands for one set of effects: a name in use (any character's or the party's inventory, or a potion being
 * brewed) cannot be brewed with other effects, and a compendium name is never a potion name.
 *
 * <p>Guarded by the shared lock.
 */
final class PotionService extends SessionService {
    /** The source tag of a roll that works on its character's potion project. */
    static final String ROLL_TAG = "potionProject";
    /** The most a character carries of one consumable. */
    static final int CARRY_CAP = 5;

    PotionService(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.post("/api/potions/check", ctx -> sheets().withSheetOperation(ctx, this::handleCheck));
    }

    /** A brew is checked before the rest: {@code {name, recipe}} answers {@code {problem?, match?}}. */
    void handleCheck(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            ctx.header("Cache-Control", "no-store");
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid potion check.");
                PotionRecipe recipe = PotionRecipe.parse(request.path("recipe"));
                String name = request.path("name").asText("").strip();
                ObjectNode answer = MAPPER.createObjectNode();
                try {
                    String existing = checkName(name, recipe, Map.of());
                    if (existing != null) answer.put("match", existing);
                } catch (IllegalArgumentException e) {
                    answer.put("problem", e.getMessage());
                }
                json(ctx, 200, answer);
            } catch (IllegalArgumentException e) {
                json(ctx, 409, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not check the potion name."));
            }
        }
    }

    /**
     * Checks a new potion's name and effects: a valid name, no compendium entry's name, and no potion of that name with other
     * effects anywhere in the campaign. Returns the existing potion's spelling when the name is in use with the same effects
     * (the new potions stack with it), else null. {@code inFlight} holds sheets of the current transaction (actor id → sheet).
     */
    String checkName(String name, PotionRecipe recipe, Map<String, ObjectNode> inFlight) throws IOException {
        if (name.isBlank() || name.length() > PotionRecipe.MAX_NAME || name.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.name"));
        if (!recipe.hasEffect()) throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.noEffect"));
        HostCatalog.Snapshot catalogs = sheets().catalogs();
        for (String category : catalogs.categories()) {
            JsonNode document = catalogs.document(category);
            if (document == null) continue;
            for (JsonNode entry : document.path("entries"))
                if (name.equalsIgnoreCase(entry.path("name").asText("").strip()))
                    throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.catalogName", Map.of("potion", name)));
        }
        Map<String, String[]> used = potionsInUse(inFlight);
        String[] existing = used.get(name.toLowerCase(Locale.ROOT));
        if (existing == null) return null;
        if (!existing[1].equals(recipe.effectsKey()))
            throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.nameTaken", Map.of("potion", existing[0])));
        return existing[0];
    }

    /** Every potion name in use (lower case → {spelling, effects key}): inventories, the party inventory and projects. */
    private Map<String, String[]> potionsInUse(Map<String, ObjectNode> inFlight) throws IOException {
        Map<String, String[]> used = new LinkedHashMap<>();
        List<JsonNode> inventories = new ArrayList<>();
        for (Campaign.Actor actor : campaign().getActors()) {
            ObjectNode sheet = inFlight.containsKey(actor.getId()) ? inFlight.get(actor.getId()) : sheets().storedSheet(actor.getId());
            inventories.add(sheet.path("inventory"));
        }
        inventories.add(party().load().path("inventory"));
        for (JsonNode inventory : inventories)
            for (JsonNode row : inventory)
                if ("potion".equals(row.path("generated").asText()) && row.path("qty").asInt(1) > 0)
                    used.putIfAbsent(row.path("name").asText().toLowerCase(Locale.ROOT),
                            new String[] {row.path("name").asText(), row.path("potion").asText()});
        for (ObjectNode project : campaign().getPotionProjects())
            used.putIfAbsent(project.path("name").asText().toLowerCase(Locale.ROOT),
                    new String[] {project.path("name").asText(), PotionRecipe.parse(project.path("recipe")).effectsKey()});
        return used;
    }

    ObjectNode projectOf(String actorId) {
        for (ObjectNode project : campaign().getPotionProjects())
            if (actorId.equals(project.path("actorId").asText())) return project;
        return null;
    }

    /** A potion the rest starts, with its countdown. */
    record Started(ObjectNode project, Campaign.Countdown countdown) {
    }

    /**
     * The brew moves of a rest ({@code restConfig.brew} downtime actions of inventory rows the picks name): each pick with a
     * {@code brew} ({@code {name, recipe}}) starts a potion. The ingredients ({@code brew.ingredients}: kind → item name) are
     * taken from {@code next} by the host, checked against the stored sheet ({@code before}). A pick without {@code brew} works
     * on the potion in progress (its roll follows the rest). Returns the started potion, or null.
     */
    Started startBrew(Campaign.Actor actor, ObjectNode before, ObjectNode next, String kind, JsonNode picks, List<String> report,
                      Map<String, ObjectNode> inFlight, java.util.function.Function<JsonNode, Map<String, JsonNode>> brewMoves) throws IOException {
        Started started = null;
        for (JsonNode kit : before.path("inventory")) {
            if (kit.path("custom").asBoolean() || kit.path("qty").asInt() < 1) continue;
            for (Map.Entry<String, JsonNode> move : brewMoves.apply(kit).entrySet()) {
                for (JsonNode pick : picks) {
                    if (!move.getKey().equals(pick.path("move").asText()) || !pick.has("brew")) continue;
                    if (!"long".equals(kind)) throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.longRest"));
                    ObjectNode project = projectOf(actor.getId());
                    if (project != null || started != null)
                        throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.inProgress",
                                Map.of("potion", project != null ? project.path("name").asText() : started.project().path("name").asText())));
                    started = start(actor, kit, move.getValue(), pick.path("brew"), before, next, report, inFlight);
                }
            }
        }
        return started;
    }

    private Started start(Campaign.Actor actor, JsonNode kit, JsonNode config, JsonNode brew, ObjectNode before, ObjectNode next,
                          List<String> report, Map<String, ObjectNode> inFlight) throws IOException {
        PotionRecipe recipe = PotionRecipe.parse(brew.path("recipe"));
        int max = Math.max(1, CharacterSheetRules.proficiencyTotal(before, campaign()));
        if (recipe.ingredients() > max) throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.tooMany", Map.of("max", max)));
        String name = brew.path("name").asText("").strip();
        String existing = checkName(name, recipe, inFlight);
        if (existing != null) name = existing;
        for (String kind : PotionRecipe.KINDS) {
            int needed = recipe.count(kind);
            if (needed == 0) continue;
            String item = config.path("ingredients").path(kind).asText("");
            if (item.isBlank() || carried(before, item) < needed || carried(next, item) < needed)
                throw new IllegalArgumentException(TextCatalog.sharedText("potion.error.missing", Map.of("item", item.isBlank() ? kind : item)));
            take(next, item, needed);
        }
        next.put("inventoryRevision", next.path("inventoryRevision").asLong(0) + 1);
        String countdownName = ChatService.clip(TextCatalog.sharedText("potion.countdown.name", Map.of("potion", name, "character", actor.getName())));
        if (countdownName.length() > 100) countdownName = countdownName.substring(0, 100);
        Campaign.Countdown countdown = new Campaign.Countdown(UUID.randomUUID().toString(), countdownName, recipe.countdown(), recipe.countdown());
        ObjectNode project = MAPPER.createObjectNode().put("countdownId", countdown.id()).put("actorId", actor.getId())
                .put("name", name).put("difficulty", recipe.difficulty()).put("kit", kit.path("name").asText());
        project.set("recipe", recipe.toJson());
        report.add(TextCatalog.sharedText("potion.rest.started", Map.of("source", kit.path("name").asText(), "potion", name,
                "recipe", recipe.recipeText(), "delivery", recipe.deliveryText(), "countdown", recipe.countdown(), "difficulty", recipe.difficulty())));
        return new Started(project, countdown);
    }

    private static int carried(JsonNode sheet, String item) {
        int count = 0;
        for (JsonNode row : sheet.path("inventory"))
            if (!row.path("custom").asBoolean() && item.equals(row.path("name").asText())) count += Math.max(0, row.path("qty").asInt());
        return count;
    }

    private static void take(ObjectNode sheet, String item, int amount) {
        ArrayNode inventory = (ArrayNode) sheet.path("inventory");
        for (int i = inventory.size() - 1; i >= 0 && amount > 0; i--) {
            if (!(inventory.get(i) instanceof ObjectNode row) || row.path("custom").asBoolean() || !item.equals(row.path("name").asText())) continue;
            int qty = Math.max(0, row.path("qty").asInt());
            int used = Math.min(qty, amount);
            amount -= used;
            if (qty - used == 0) inventory.remove(i);
            else row.put("qty", qty - used);
        }
    }

    /** The campaign's countdowns and projects with `started` added. */
    CampaignChange withStarted(Started started) {
        List<Campaign.Countdown> countdowns = new ArrayList<>(campaign().getCountdowns());
        countdowns.add(started.countdown());
        List<ObjectNode> projects = copies(campaign().getPotionProjects());
        projects.add(started.project());
        return new CampaignChange(countdowns, projects);
    }

    /** The session's countdowns and potion projects a transaction saves. */
    record CampaignChange(List<Campaign.Countdown> countdowns, List<ObjectNode> projects) {
        ArrayNode projectsJson() {
            ArrayNode array = MAPPER.createArrayNode();
            projects.forEach(project -> array.add(project.deepCopy()));
            return array;
        }
    }

    /** Applies a saved change to the session and publishes it to every map and the DM's window. */
    void published(CampaignChange change) {
        Campaign c = campaign();
        c.setCountdowns(new ArrayList<>(change.countdowns()));
        c.setPotionProjects(copies(change.projects()));
        ArrayNode projects = change.projectsJson();
        maps().patchAllMaps(next -> {
            next.set("countdowns", MAPPER.valueToTree(change.countdowns()));
            next.set("potionProjects", projects.deepCopy());
        });
        host.campaignChanged(c);
    }

    private static List<ObjectNode> copies(List<ObjectNode> projects) {
        List<ObjectNode> copies = new ArrayList<>();
        projects.forEach(project -> copies.add(project.deepCopy()));
        return copies;
    }

    /**
     * A countdown change (the GM's step or delete, or a roll's advance): the countdowns become `next`. A project whose countdown
     * reached 0 hands out its potion and ends with its countdown; a project whose countdown is gone ends. Everything is saved in
     * one transaction with `replacement` (the advancing roll, or null) and announced. The chat reports are delivered, or added to
     * `later` (non-null) for the caller to deliver after its own message.
     */
    void changeCountdowns(List<Campaign.Countdown> next, ObjectNode replacement) throws IOException {
        changeCountdowns(next, replacement, null);
    }

    private void changeCountdowns(List<Campaign.Countdown> next, ObjectNode replacement, List<ObjectNode> later) throws IOException {
        List<Campaign.Countdown> countdowns = new ArrayList<>(next);
        List<ObjectNode> projects = new ArrayList<>();
        Map<String, ObjectNode> sheets = new LinkedHashMap<>();
        ObjectNode[] party = new ObjectNode[1];
        List<ObjectNode> messages = new ArrayList<>();
        for (ObjectNode project : campaign().getPotionProjects()) {
            Campaign.Countdown countdown = countdowns.stream().filter(c -> c.id().equals(project.path("countdownId").asText())).findFirst().orElse(null);
            if (countdown == null) continue;
            if (countdown.value() > 0) {
                projects.add(project.deepCopy());
                continue;
            }
            countdowns.remove(countdown);
            messages.add(brew(project, sheets, party));
        }
        Map<String, ObjectNode> saved = new LinkedHashMap<>(sheets);
        if (party[0] != null) {
            party[0].put("revision", PartyInventory.revision(party[0]) + 1);
            saved.put(PartyInventory.ID, party[0]);
        }
        CampaignChange change = new CampaignChange(countdowns, projects);
        Campaign c = campaign();
        if (saved.isEmpty() && messages.isEmpty() && replacement == null && projects.equals(c.getPotionProjects())) {
            // A countdown no potion depends on: saved with the campaign, and nothing changes when the save fails.
            List<Campaign.Countdown> previous = c.getCountdowns();
            c.setCountdowns(new ArrayList<>(countdowns));
            try {
                store.save(c);
            } catch (IOException e) {
                c.setCountdowns(previous);
                throw e;
            }
        } else store.saveSheetsResultsAndProjects(c.getId(), saved, replacement, messages, countdowns, change.projectsJson());
        published(change);
        for (var entry : sheets.entrySet()) {
            Campaign.Actor actor = campaign().actor(entry.getKey());
            if (actor != null) commits().inventoryChanged(actor, entry.getValue());
        }
        if (party[0] != null) commits().partyChanged(party[0]);
        if (later != null) later.addAll(messages);
        else for (ObjectNode message : messages) chat().deliver(message, null, false);
    }

    /**
     * Hands out a finished potion: into its character's inventory (stacking with a potion of that name), or the party inventory
     * when the character already carries 5 or is gone. Returns the chat report.
     */
    private ObjectNode brew(ObjectNode project, Map<String, ObjectNode> sheets, ObjectNode[] party) throws IOException {
        PotionRecipe recipe = PotionRecipe.parse(project.path("recipe"));
        String name = project.path("name").asText();
        Campaign.Actor actor = campaign().actor(project.path("actorId").asText());
        ObjectNode sheet = null;
        if (actor != null && !actor.isDisabled() && sheets().hasPlayerSheet(actor)) {
            sheet = sheets.containsKey(actor.getId()) ? sheets.get(actor.getId()) : sheets().storedSheet(actor.getId());
            if (carried(sheet, name) >= CARRY_CAP) sheet = null;
        }
        String line;
        String character = actor == null ? name : actor.getName();
        if (sheet != null) {
            addPotion(sheet, recipe, name);
            sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong(0) + 1);
            sheets.put(actor.getId(), sheet);
            line = TextCatalog.sharedText("potion.brewed.inventory", Map.of("character", character));
        } else {
            if (party[0] == null) party[0] = party().load();
            addPotion(party[0], recipe, name);
            line = TextCatalog.sharedText("potion.brewed.party", Map.of("character", character, "potion", name));
        }
        String text = ChatReportMarkers.actionReport(name, character, List.of(line));
        String owner = actor == null ? "dm" : actor.getOwnerId();
        var player = actor == null ? null : campaign().player(owner);
        ObjectNode message = chat().chatMessage(player == null ? "dm" : owner, player == null ? "DM" : player.getName(), null, ChatService.clip(text));
        if (actor != null) message.put("actorId", actor.getId());
        return message.put("potionBrewed", true);
    }

    /** Adds one potion `name` to an inventory: onto its stack when it carries one, else as a new row. */
    private static void addPotion(ObjectNode sheet, PotionRecipe recipe, String name) {
        ArrayNode inventory = sheet.withArray("inventory");
        for (JsonNode row : inventory)
            if (row instanceof ObjectNode stack && "potion".equals(stack.path("generated").asText()) && name.equals(stack.path("name").asText())) {
                stack.put("qty", Math.max(0, stack.path("qty").asInt()) + 1);
                return;
            }
        inventory.add(recipe.inventoryRow(name));
    }

    /**
     * A posted action roll that works on its character's potion (tag {@code potionProject}, rolled by the character's player, with
     * a Difficulty): the countdown advances by the SRD progress countdown (critical 3, success with Hope 2, success
     * with Fear 1, failure 0), shown on the roll as {@code projectProgress}. A potion it finishes is handed out. Later changes to
     * the roll do not move the countdown again. The report of a potion it hands out goes into `later`, delivered after the roll.
     */
    void afterRoll(String playerId, ObjectNode roll, List<ObjectNode> later) {
        if (campaign() == null || !List.of(roll.path("source").asText("").split(",")).contains(ROLL_TAG)
                || !"duality".equals(roll.path("kind").asText()) || !roll.path("difficulty").isInt()) return;
        Campaign.Actor actor = campaign().actor(roll.path("actorId").asText());
        ObjectNode project = actor == null || !playerId.equals(actor.getOwnerId()) ? null : projectOf(actor.getId());
        if (project == null) return;
        String id = project.path("countdownId").asText();
        String countdownId = id;
        Campaign.Countdown countdown = campaign().getCountdowns().stream().filter(c -> c.id().equals(id)).findFirst().orElse(null);
        if (countdown == null) return;
        // Success is read against the project's own Difficulty.
        ObjectNode slot = TagTeamRules.rollSlot(roll.deepCopy().put("difficulty", project.path("difficulty").asInt()), false);
        String outcome = slot.path("outcome").asText();
        int ticks = "crit".equals(outcome) ? 3 : !slot.path("success").asBoolean() ? 0 : "hope".equals(outcome) ? 2 : 1;
        int after = Math.max(0, countdown.value() - ticks);
        roll.putObject("projectProgress").put("name", project.path("name").asText()).put("before", countdown.value()).put("after", after);
        if (ticks == 0) return;
        List<Campaign.Countdown> next = new ArrayList<>(campaign().getCountdowns());
        next.set(next.indexOf(countdown), new Campaign.Countdown(countdown.id(), countdown.name(), countdown.initialValue(), after));
        try {
            changeCountdowns(next, null, later);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not advance the potion countdown {}", countdownId, e);
            roll.remove("projectProgress");
        }
    }
}
