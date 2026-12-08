package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import dmmt.online.text.TextTemplates;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;

/**
 * Death moves: the options a dying character has (from its sources), taking a death move, recovering from one, and the
 * checks a saved sheet must pass while its character is dying.
 *
 * <p>Locking: the handlers hold the shared lock.
 */
final class DeathMoveService extends SessionService {

    DeathMoveService(ServerContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.post("/api/death-move", ctx -> sheets().withSheetOperation(ctx, this::handleDeathMove));
        app.get("/api/death-move/{id}", ctx -> sheets().withSheetOperation(ctx, this::handleDeathOptions));
        app.post("/api/death-recovery", ctx -> sheets().withSheetOperation(ctx, this::handleDeathRecovery));
    }

    void validateDeathSave(ObjectNode saved, ObjectNode previous) {
        int permanent = previous.path("permanentHp").asInt();
        if (saved.has("permanentHp") && (!saved.path("permanentHp").isInt() || saved.path("permanentHp").asInt() != permanent))
            throw new IllegalArgumentException(TextCatalog.sharedText("sheet.blocked.permanentHp"));
        if (permanent > SheetTrack.HP.slots(saved))
            throw new IllegalArgumentException("The HP track cannot have fewer slots than permanently marked HP.");
        if (previous.has("permanentHp")) saved.set("permanentHp", previous.get("permanentHp"));
        if (previous.has("spectralBlocked")) saved.set("spectralBlocked", previous.get("spectralBlocked"));
        saved.remove("pendingDeathRoll");
        if (previous.path("pendingDeathRoll").isObject()
                && SheetTrack.HP.marked(saved) >= SheetTrack.HP.marked(previous)
                && SheetTrack.STRESS.marked(saved) >= SheetTrack.STRESS.marked(previous))
            saved.set("pendingDeathRoll", previous.get("pendingDeathRoll"));
        int rest = DeathMoves.integer(saved, "longRestRevision", previous.path("longRestRevision").asInt());
        int oldRest = previous.path("longRestRevision").asInt();
        if (rest < oldRest || (long) rest > (long) oldRest + 1)
            throw new IllegalArgumentException("Refresh the sheet before reporting another long rest.");
        if (saved.has("longRestRevision") || previous.has("longRestRevision")) saved.put("longRestRevision", rest);
        boolean completedRest = rest == oldRest + 1
                || saved.path("shortRestsInRow").asInt() == previous.path("shortRestsInRow").asInt() + 1
                && saved.path("shortRestsInRow").asInt() <= 3;
        if (!completedRest) {
            for (JsonNode effect : previous.path("effects")) {
                if (effect.path("lockedHp").asInt() <= 0) continue;
                boolean retained = false;
                for (JsonNode current : saved.path("effects"))
                    if (effect.path("id").equals(current.path("id")) && effect.equals(current)) retained = true;
                if (!retained) throw new IllegalArgumentException(TextCatalog.sharedText("sheet.blocked.lockedHp", Map.of("effect", effect.path("name").asText())));
            }
        }
        if (saved.path("resources").has("death-mask")) {
            int tokens = DeathMoves.integer(saved.path("resources"), "death-mask", 0);
            if (tokens > 4) throw new IllegalArgumentException(TextCatalog.sharedText("sheet.blocked.deathMask"));
        }
    }

    List<DeathMoves.Source> deathSources(ObjectNode sheet) throws IOException {
        return deathSources(sheet, new ArrayList<>());
    }

    /** The death-move sources; a source the host cannot use is left out and its problem logged and added to {@code problems}. */
    List<DeathMoves.Source> deathSources(ObjectNode sheet, List<String> problems) throws IOException {
        Path directory = host.compendiumDirectory();
        HostCatalog.Snapshot catalogs = directory == null ? null : sheets().catalogs();
        if (catalogs != null) catalogs.requireReadable();
        List<DeathMoves.Source> sources = deathSources(sheet, catalogs == null ? null : catalogs::automation, problems);
        JsonNode copycat = CopycatCards.activeBorrowing(sheet);
        if (copycat != null) {
            String name = copycat.path("borrowedCard").path("card").path("name").asText();
            String key = "card:Copycat/" + name;
            // A borrowed v2 card's death move too (its saved state is the Copycat row's `<instance>/borrowed` record).
            String instance = copycat.path("instanceId").asText("");
            DeathMoves.Source borrowed = DeathMoves.source(key, name, sheets().featureSource(sheet, key).path("automation"), copycat, "domain-cards",
                    instance.isEmpty() ? "" : instance + "/borrowed", "borrowed", problems);
            if (borrowed != null) sources.add(borrowed);
        }
        for (String problem : problems) LOG.warn("Death moves: " + problem);
        return sources;
    }

    /**
     * The sheet's death-move sources other than Copycat's borrowed card, read this way: with a
     * compendium folder only the catalog copy counts, found by name in file order ({@code catalogByName}, null without a
     * folder, when the stored copy is read), so a hand-added row's stored {@code deathMove} does not count. The copy is read
     * through SourceAutomation: a v2 copy's death-move declaration, which wins over a stored copy as any catalog copy
     * does ({@link DeathMoves#source}; an invalid v2 copy or a leftover version-1 copy is left out with its problem).
     */
    static List<DeathMoves.Source> deathSources(JsonNode sheet, Function<String, JsonNode> catalogByName) {
        return deathSources(sheet, catalogByName, new ArrayList<>());
    }

    static List<DeathMoves.Source> deathSources(JsonNode sheet, Function<String, JsonNode> catalogByName, List<String> problems) {
        List<DeathMoves.Source> sources = new ArrayList<>();
        for (String field : List.of("features", "heritage", "loadout", "activeArmor", "inventory")) {
            JsonNode values = sheet.path(field);
            Iterable<JsonNode> entries = values.isArray() ? values : values.isObject() ? List.of(values) : List.of();
            for (JsonNode entry : entries) {
                if ("inventory".equals(field) && entry.path("qty").asInt() <= 0) continue;
                String name = entry.path("name").asText();
                String kind = "loadout".equals(field) ? "card" : "activeArmor".equals(field) ? "armor"
                        : "inventory".equals(field) ? "item" : "feat";
                String category = "loadout".equals(field) ? "domain-cards" : "activeArmor".equals(field) ? "armor"
                        : "inventory".equals(field) ? ("consumable".equals(entry.path("type").asText()) ? "consumables" : "items")
                        : FeatureClaims.featureCategory(entry);
                String sourceKind = "loadout".equals(field) ? "card" : "activeArmor".equals(field) ? "armor"
                        : "inventory".equals(field) ? "item" : "heritage".equals(field) ? "heritage" : "feature";
                DeathMoves.Source source = DeathMoves.source(kind + ":" + name, name,
                        catalogByName == null ? entry.path("automation") : catalogByName.apply(name), entry, category,
                        entry.path("instanceId").asText(""), sourceKind, problems);
                if (source != null) sources.add(source);
            }
        }
        return sources;
    }

    void handleDeathOptions(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            try {
                Campaign.Actor actor = sheets().ownedActor(playerId, ctx.pathParam("id"));
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                List<String> problems = new ArrayList<>();
                List<DeathMoves.Source> sources = deathSources(sheet, problems);
                json(ctx, 200, DeathMoves.options(sheet, sources, problems));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not load death-move options. Check the host's Daggerheart configurations."));
            }
        }
    }

    void handleDeathRecovery(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Death recovery request is too large."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject() || !request.path("roll").isObject())
                    throw new IllegalArgumentException("Invalid death recovery request.");
                Campaign.Actor actor = sheets().ownedActor(playerId, request.path("actorId").asText());
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                ObjectNode roll = dice().findHistoryRoll(request.path("roll"));
                if (!playerId.equals(roll.path("fromId").asText()) || !actor.getId().equals(roll.path("actorId").asText()))
                    throw new IllegalArgumentException("Only the character who made this death roll can resolve it.");
                JsonNode pending = sheet.path("pendingDeathRoll");
                if (!pending.isObject() || pending.path("id").asLong(-1) != roll.path("id").asLong()
                        || pending.path("ts").asLong(-1) != roll.path("ts").asLong())
                    throw new IllegalArgumentException("That death roll is no longer pending.");
                DeathMoves.Source undying = deathSources(sheet).stream().filter(s -> "undying".equals(s.kind())).findFirst().orElse(null);
                DeathMoves.recover(sheet, roll, request, undying);
                commits().commitFeatureSheets(Map.of(actor.getId(), sheet), roll);
                commits().sendFeatureState(actor, sheet);
                dice().broadcastRollUpdate(roll);
                sheetApi().actionResponse(ctx, playerId, actor);
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid death recovery request."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not save the death recovery."));
            }
        }
    }

    void handleDeathMove(Context ctx) {
        deathMove(ctx, null);
    }

    /**
     * Takes a death move. A move that rolls (Avoid Death, Risk It All, a source's die) throws its dice first and is taken
     * again, re-checked, with their faces ({@code thrown}) once they stopped; the response waits for it.
     */
    private void deathMove(Context ctx, Random thrown) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Death move request is too large."));
                return;
            }
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject())
                    throw new IllegalArgumentException("Invalid death move request.");
                if (campaign() == null) throw new IllegalArgumentException("No online session is running.");
                Campaign.Actor actor = campaign().actor(request.path("actorId").asText());
                if (actor == null || !playerId.equals(actor.getOwnerId())) {
                    json(ctx, 403, errorBody("Not your actor."));
                    return;
                }
                ObjectNode sheet = sheets().storedSheet(actor.getId());
                String move = request.path("move").asText();
                Map<String, ObjectNode> normalized = new LinkedHashMap<>();
                normalized.put(actor.getId(), sheet);
                List<String> pendingReports = commits().normalizeDeathChanges(normalized);
                if (!pendingReports.isEmpty()) {
                    ObjectNode report = commits().deathStateMessage(playerId, campaign().player(playerId).getName(), actor.getName(), pendingReports);
                    commits().persistFeatureSheets(normalized, report, true);
                    for (var entry : normalized.entrySet()) commits().sendFeatureState(campaign().actor(entry.getKey()), entry.getValue());
                    chat().deliver(report, null, false);
                    if (SheetTrack.HP.marked(sheet) < SheetTrack.HP.slots(sheet)) {
                        sheetApi().actionResponse(ctx, playerId, actor);
                        return;
                    }
                }
                if (thrown == null) {
                    // The dice the move rolls, found on a copy (a refusal answers now, before any die is thrown).
                    ObjectNode copy = sheet.deepCopy();
                    List<DeathMoves.Source> copySources = deathSources(copy);
                    List<Integer> sides = PhysicalDice.sides(dry -> DeathMoves.take(copy, request, copySources, dry));
                    if (!sides.isEmpty()) {
                        List<String> roles = "risk".equals(move) ? List.of("hope", "fear") : "avoid".equals(move) ? List.of("hope") : null;
                        diceThrows().throwForRequest(ctx, playerId, sides, roles, faces -> deathMove(ctx, faces));
                        return;
                    }
                }
                DeathMoves.Result result = DeathMoves.take(sheet, request, deathSources(sheet), thrown == null ? dice().diceRandom : thrown);
                ObjectNode message;
                if (result.dice() == null) {
                    message = chat().chatMessage(playerId, campaign().player(playerId).getName(), null,
                            ChatReportMarkers.actionReport(TextCatalog.sharedText("death.reportTitle", Map.of("label", result.title())), actor.getName(),
                                    List.of(TextTemplates.otherActorLine(actor.getName(), result.consequence()))));
                    message.put(ChatReportMarkers.DEATH_MOVE_REPORT, true);
                } else {
                    ObjectNode source = MAPPER.createObjectNode().put("name", result.title())
                            .put("source", TextCatalog.sharedText("death.rollSource")).put("text", result.consequence());
                    message = steps().featureRollMessage(actor, source, TextCatalog.sharedText("death.rollLabel", Map.of("actor", actor.getName(), "label", result.title())), result.dice());
                    message.put("from", chat().chatName(playerId, campaign().player(playerId).getName()));
                    if (List.of("risk", "avoid").contains(move)) message.put("deathMove", move);
                    message.putObject("featureRoll").put("name", result.title()).put("result", result.dice().total())
                            .put("consequence", result.consequence());
                    message.set("breakdown", MAPPER.valueToTree(DiceRoller.breakdown(result.dice(), result.contributions(), 2)));
                    if (result.deathResult() != null) {
                        message.set("deathResult", result.deathResult());
                        message.put("outcome", result.deathResult().path("outcome").asText());
                        if (!"fear".equals(result.deathResult().path("outcome").asText()) || result.deathResult().path("undying").asBoolean())
                            sheet.putObject("pendingDeathRoll").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
                    }
                }
                commits().commitFeatureSheets(Map.of(actor.getId(), sheet), message, true);
                commits().sendFeatureState(actor, sheet);
                chat().deliver(message, null, false);
                sheetApi().actionResponse(ctx, playerId, actor);
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid death move request."));
            } catch (IllegalArgumentException e) {
                json(ctx, 400, errorBody(e.getMessage()));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not save the death move."));
            }
        }
    }
}
